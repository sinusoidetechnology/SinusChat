package pl.sinusoide.sinuschat.util

import android.content.Context
import java.security.MessageDigest
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object ResendRequests {

    private const val PREFS = "sinuschat_resend_requests"
    private const val TTL_MS = 3 * 24 * 3600_000L
    private const val ANSWER_GAP_MS = 10 * 60_000L
    private const val DONE = "done"

    @Synchronized
    fun remember(ctx: Context, msgId: String, convId: String, senderHash: String): Boolean {
        val prefs = ctx.sealedPrefs(PREFS)
        val key = h(msgId)
        if (prefs.contains(key)) return false
        val now = System.currentTimeMillis()
        val edit = prefs.edit()
        for ((k, v) in prefs.all) {
            if (now - stampOf(v as? String) > TTL_MS) edit.remove(k)
        }
        edit.putString(key, h("$convId|$senderHash") + "|" + now).apply()
        return true
    }

    enum class Taken { FIRST, REPEAT, UNKNOWN }

    @Synchronized
    fun take(ctx: Context, origId: String, convId: String, senderHash: String): Taken {
        val prefs = ctx.sealedPrefs(PREFS)
        val key = h(origId)
        val owner = h("$convId|$senderHash")
        val taken = judge(prefs.getString(key, null), owner)
        if (taken == Taken.FIRST) prefs.edit().putString(key, done(owner, System.currentTimeMillis())).apply()
        return taken
    }

    internal fun judge(stored: String?, owner: String): Taken {
        val parts = stored?.split('|') ?: return Taken.UNKNOWN
        return when {
            parts[0] != owner -> Taken.UNKNOWN
            parts.getOrNull(2) == DONE -> Taken.REPEAT
            else -> Taken.FIRST
        }
    }

    internal fun done(owner: String, now: Long) = "$owner|$now|$DONE"

    internal fun stampOf(stored: String?): Long = stored?.split('|')?.getOrNull(1)?.toLongOrNull() ?: 0L

    @Synchronized
    fun answeredRecently(ctx: Context, msgId: String, to: String): Boolean {
        val at = stampOf(ctx.sealedPrefs(PREFS).getString(h("out|$msgId|$to"), null))
        return System.currentTimeMillis() - at in 0..ANSWER_GAP_MS
    }

    @Synchronized
    fun noteAnswered(ctx: Context, msgId: String, to: String) {
        ctx.sealedPrefs(PREFS).edit().putString(h("out|$msgId|$to"), "out|" + System.currentTimeMillis()).apply()
    }

    private fun h(s: String): String =
        MessageDigest.getInstance("SHA-256").digest(s.toByteArray())
            .joinToString("") { "%02x".format(it) }.take(32)
}
