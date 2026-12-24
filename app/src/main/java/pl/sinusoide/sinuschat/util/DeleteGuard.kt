package pl.sinusoide.sinuschat.util

import android.content.Context
import org.json.JSONObject
import java.security.MessageDigest
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object DeleteGuard {

    private const val PREFS = "sinuschat_delete_guard"
    private const val TOMB_TTL_MS = 14L * 24 * 3600 * 1000
    private const val MAX_TOMBS = 1000
    private const val MAX_QUEUE = 500

    private val cancelled = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun cancelSend(id: String) { cancelled.add(id) }
    fun resumeSend(id: String) { cancelled.remove(id) }
    fun isCancelled(id: String): Boolean = id in cancelled

    private fun prefs(ctx: Context) = ctx.applicationContext.sealedPrefs(PREFS)

    private fun h(vararg parts: String): String {
        val d = MessageDigest.getInstance("SHA-256").digest(parts.joinToString("|").toByteArray(Charsets.UTF_8))
        return d.take(16).joinToString("") { "%02x".format(it) }
    }

    @Synchronized
    fun tombstone(ctx: Context, convId: String, senderHash: String, messageId: String) {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        val e = p.edit()
        val tombs = p.all.filter { it.key.startsWith("t_") }
        tombs.forEach { (k, v) -> if ((v as? Long ?: 0L) < now - TOMB_TTL_MS) e.remove(k) }
        if (tombs.size >= MAX_TOMBS) tombs.entries.sortedBy { it.value as? Long ?: 0L }
            .take(tombs.size - MAX_TOMBS + 1).forEach { e.remove(it.key) }
        e.putLong("t_" + h(convId, senderHash, messageId), now).apply()
    }

    fun isTombstoned(ctx: Context, convId: String, senderHash: String, messageId: String): Boolean {
        val at = prefs(ctx).getLong("t_" + h(convId, senderHash, messageId), 0L)
        return at > 0L && at > System.currentTimeMillis() - TOMB_TTL_MS
    }

    @Synchronized
    fun queueDelete(ctx: Context, convId: String, myHash: String, recipientHash: String, targetId: String) {
        val p = prefs(ctx)
        if (p.all.count { it.key.startsWith("d_") } >= MAX_QUEUE) return
        val o = JSONObject().put("c", convId).put("m", myHash).put("r", recipientHash).put("t", targetId)
        p.edit().putString("d_" + h(convId, targetId), o.toString()).apply()
    }

    fun queuedDeletes(ctx: Context): List<Pair<String, JSONObject>> =
        prefs(ctx).all.filter { it.key.startsWith("d_") }.mapNotNull { (k, v) ->
            runCatching { k to JSONObject(v as String) }.getOrNull()
        }

    fun dropQueued(ctx: Context, key: String) { prefs(ctx).edit().remove(key).apply() }
}
