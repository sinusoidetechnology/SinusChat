package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.SecurePrefs

object GroupInvites {

    private const val PREFS = "group_invites"
    private const val MAX_PENDING = 50
    private const val TTL_MS = 30L * 24 * 3600_000L

    data class Pending(val groupId: String, val master: ByteArray, val secret: String, val from: String,
                       val name: String, val kind: String, val at: Long) {
        fun token(): String = "grp_" + groupId.removePrefix("g_") + "_" + secret + "#k=" +
            Base64.encodeToString(master, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    data class Blocked(val groupId: String, val name: String, val at: Long)

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)

    private fun refresh(ctx: Context) {
        ctx.sendBroadcast(android.content.Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(ctx.packageName))
    }

    @Synchronized
    fun add(ctx: Context, groupId: String, master: ByteArray, secret: String, from: String, name: String, kind: String): Boolean {
        if (isBlocked(ctx, groupId)) return false
        val p = prefs(ctx)
        val fresh = !p.contains("p_$groupId")
        val all = pending(ctx)
        if (fresh && all.size >= MAX_PENDING) {
            all.minByOrNull { it.at }?.let { p.edit().remove("p_${it.groupId}").apply() }
        }
        p.edit().putString("p_$groupId", JSONObject()
            .put("mk", Base64.encodeToString(master, Base64.NO_WRAP)).put("s", secret).put("from", from)
            .put("n", name.take(80)).put("kind", kind).put("at", System.currentTimeMillis()).toString()).apply()
        return fresh
    }

    fun get(ctx: Context, groupId: String): Pending? {
        val raw = try { prefs(ctx).getString("p_$groupId", null) } catch (_: Exception) { null } ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        val mk = runCatching { Base64.decode(o.optString("mk"), Base64.NO_WRAP) }.getOrNull()?.takeIf { it.size == 32 } ?: return null
        val at = o.optLong("at")
        if (System.currentTimeMillis() - at > TTL_MS) { remove(ctx, groupId, notify = false); return null }
        return Pending(groupId, mk, o.optString("s"), o.optString("from"), o.optString("n"), o.optString("kind"), at)
    }

    fun pending(ctx: Context): List<Pending> = try {
        prefs(ctx).all.keys.filter { it.startsWith("p_") }.mapNotNull { get(ctx, it.removePrefix("p_")) }
    } catch (_: Exception) { emptyList() }

    fun isPending(ctx: Context, groupId: String): Boolean =
        try { prefs(ctx).contains("p_$groupId") } catch (_: Exception) { false }

    fun remove(ctx: Context, groupId: String, notify: Boolean = true) {
        try { prefs(ctx).edit().remove("p_$groupId").apply() } catch (_: Exception) {}
        if (notify) refresh(ctx)
    }

    fun block(ctx: Context, groupId: String, name: String) {
        try {
            prefs(ctx).edit().remove("p_$groupId").putString("b_$groupId",
                JSONObject().put("n", name.take(80)).put("at", System.currentTimeMillis()).toString()).apply()
        } catch (_: Exception) {}
        refresh(ctx)
    }

    fun unblock(ctx: Context, groupId: String) {
        try { prefs(ctx).edit().remove("b_$groupId").apply() } catch (_: Exception) {}
    }

    fun isBlocked(ctx: Context, groupId: String): Boolean =
        try { prefs(ctx).contains("b_$groupId") } catch (_: Exception) { false }

    fun blocked(ctx: Context): List<Blocked> = try {
        prefs(ctx).all.filterKeys { it.startsWith("b_") }.mapNotNull { (k, v) ->
            val o = runCatching { JSONObject(v as String) }.getOrNull() ?: return@mapNotNull null
            Blocked(k.removePrefix("b_"), o.optString("n"), o.optLong("at"))
        }.sortedByDescending { it.at }
    } catch (_: Exception) { emptyList() }

    fun openSheet(activity: android.app.Activity, groupId: String) {
        pl.sinusoide.sinuschat.util.MessageNotifier.dismissGroupInvite(activity, groupId)
        val p = get(activity, groupId) ?: return
        GroupJoinSheet(activity, p.token(), invite = p).show()
    }

    fun inviterName(ctx: Context, p: Pending): String =
        pl.sinusoide.sinuschat.util.ContactCache.getNick(ctx, p.from)
            ?: pl.sinusoide.sinuschat.util.ContactCache.realName(ctx, p.from)?.takeIf { it.isNotBlank() }
            ?: ctx.getString(R.string.group_invite_someone)

    fun appendRows(ctx: Context, arr: JSONArray): JSONArray {
        val list = pending(ctx)
        if (list.isEmpty()) return arr
        val active = HiddenGroups.joined(ctx)
        val rows = ArrayList<JSONObject>()
        val replaced = HashSet<String>()
        for (p in list) {
            if (p.groupId in active && HiddenGroups.endedReason(ctx, p.groupId) == null &&
                pl.sinusoide.sinuschat.util.GroupEnded.reason(ctx, p.groupId) == null) {
                remove(ctx, p.groupId, notify = false)
                continue
            }
            replaced.add(p.groupId)
            rows.add(JSONObject().put("id", p.groupId).put("is_group", true).put("invite", true)
                .put("group_name", p.name.ifEmpty { ctx.getString(R.string.group) })
                .put("group_avatar_color", "#5288C1").put("avatar_url", JSONObject.NULL)
                .put("other_hash", JSONObject.NULL).put("unread_count", 1).put("last_message_at", p.at))
        }
        if (rows.isEmpty()) return arr
        val all = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.filter { it.optString("id") !in replaced } + rows
        return JSONArray().apply { all.sortedByDescending { it.optLong("last_message_at", 0L) }.forEach { put(it) } }
    }
}
