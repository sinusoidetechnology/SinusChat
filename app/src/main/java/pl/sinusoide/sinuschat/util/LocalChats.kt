package pl.sinusoide.sinuschat.util

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.data.SinusChatDatabase

object LocalChats {

    private const val PREFS = "local_chats"
    private const val MARKS_READY = "__marks_ready"
    private const val GROUP_MARKS_READY = "__gmarks_ready"

    private fun isGroup(convId: String) = convId.startsWith("g_")

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx, PREFS)

    fun isDirect(convId: String) = convId.contains('_') && !convId.startsWith("g_") && !convId.startsWith("group:")

    fun add(ctx: Context, convId: String, otherHash: String) {
        if (!isDirect(convId) || otherHash.isEmpty()) return
        try {
            val p = prefs(ctx)
            if (p.contains("c_$convId")) return
            p.edit().putString("c_$convId",
                JSONObject().put("o", otherHash).put("t", System.currentTimeMillis()).toString()).apply()
        } catch (_: Exception) {}
    }

    fun remove(ctx: Context, convId: String) {
        try { prefs(ctx).edit().remove("c_$convId").remove("r_$convId").remove("a_$convId").apply() } catch (_: Exception) {}
    }

    fun keepPlace(ctx: Context, convId: String, ts: Long) {
        if ((!isDirect(convId) && !isGroup(convId)) || ts <= 0) return
        if (isDirect(convId)) otherOf(convId, pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(ctx), emptyMap())
            ?.let { add(ctx, convId, it) }
        try {
            val p = prefs(ctx)
            if (ts > p.getLong("a_$convId", 0L)) p.edit().putLong("a_$convId", ts).commit()
        } catch (_: Exception) {}
    }

    private fun lastAt(ctx: Context, dao: pl.sinusoide.sinuschat.data.MessageDao?, convId: String): Long {
        val stored = try { dao?.getLastTimestamp(convId) } catch (_: Exception) { null } ?: 0L
        val kept = try { prefs(ctx).getLong("a_$convId", 0L) } catch (_: Exception) { 0L }
        return maxOf(stored, kept)
    }

    fun setReadMark(ctx: Context, convId: String, ts: Long) {
        if ((!isDirect(convId) && !isGroup(convId)) || ts <= 0) return
        try {
            val p = prefs(ctx)
            if (ts > p.getLong("r_$convId", 0L)) p.edit().putLong("r_$convId", ts).apply()
        } catch (_: Exception) {}
    }

    fun readMark(ctx: Context, convId: String): Long =
        try { prefs(ctx).getLong("r_$convId", 0L) } catch (_: Exception) { 0L }

    private fun explicit(ctx: Context): Map<String, JSONObject> = try {
        prefs(ctx).all.filterKeys { it.startsWith("c_") }.mapNotNull { (k, v) ->
            val o = runCatching { JSONObject(v as String) }.getOrNull() ?: return@mapNotNull null
            k.removePrefix("c_") to o
        }.toMap()
    } catch (_: Exception) { emptyMap() }

    private fun otherOf(convId: String, me: String, known: Map<String, JSONObject>): String? {
        known[convId]?.optString("o")?.takeIf { it.isNotEmpty() }?.let { return it }
        val parts = convId.split('_')
        if (parts.size != 2 || me !in parts) return null
        return parts.firstOrNull { it != me }?.takeIf { it.isNotEmpty() }
    }

    fun contacts(ctx: Context, me: String): List<String> {
        val known = explicit(ctx)
        val ids = known.keys + (dbIds(ctx).filter { isDirect(it) })
        return ids.mapNotNull { otherOf(it, me, known) }.distinct()
    }

    private fun dbIds(ctx: Context): List<String> = try {
        if (pl.sinusoide.sinuschat.crypto.DbKeyManager.isClosed()) emptyList()
        else SinusChatDatabase.getInstance(ctx).messageDao().getConversationIds()
    } catch (_: Exception) { emptyList() }

    private fun openDao(ctx: Context) = try {
        if (pl.sinusoide.sinuschat.crypto.DbKeyManager.isClosed()) null else SinusChatDatabase.getInstance(ctx).messageDao()
    } catch (_: Exception) { null }

    fun merge(ctx: Context, me: String, server: JSONArray): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        val dao = openDao(ctx)
        val previousGroups = ConversationCache.load(ctx)?.let { arr ->
            (0 until arr.length()).mapNotNull { arr.optJSONObject(it)?.optString("id")?.takeIf { id -> isGroup(id) } }
        } ?: emptyList()
        initGroupReadMarks(ctx, me, server)
        for (i in 0 until server.length()) {
            val o = server.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty()) continue
            if (isDirect(id)) o.optString("other_hash").takeIf { it.isNotEmpty() && it != "null" }?.let { add(ctx, id, it) }
            if (isGroup(id)) {
                if (GroupEnded.reason(ctx, id) != null) GroupEnded.clear(ctx, id)
                fillGroup(ctx, dao, me, o)
            }
            seen.add(id)
            out.put(o)
        }
        for (row in pl.sinusoide.sinuschat.messenger.HiddenGroups.rows(ctx)) {
            val id = row.optString("id")
            if (!seen.add(id)) continue
            fillGroup(ctx, dao, me, row)
            out.put(row)
        }
        GroupEnded.checkMissing(ctx, previousGroups, seen)
        GroupEnded.recheckKicked(ctx)
        for (row in GroupEnded.rows(ctx)) {
            val id = row.optString("id")
            if (id.isEmpty() || !seen.add(id)) continue
            fillGroup(ctx, dao, me, row)
            out.put(row)
        }
        initReadMarks(ctx)
        val local = localRows(ctx, me, seen, dao)
        fillPresence(ctx, local)
        fillMissingNames(ctx, local)
        val notes = Notes.row(ctx, lastAt(ctx, dao, Notes.ID))
        val all = (0 until out.length()).map { out.getJSONObject(it) } + local + listOfNotNull(notes)
        val sorted = all.sortedByDescending { it.optLong("last_message_at", 0L) }
        return JSONArray().apply { sorted.forEach { put(it) } }
    }

    fun offline(ctx: Context, me: String, cached: JSONArray?): JSONArray {
        val rows = ArrayList<JSONObject>()
        val seen = HashSet<String>()
        val dao = openDao(ctx)
        if (cached != null) for (i in 0 until cached.length()) {
            val o = cached.optJSONObject(i) ?: continue
            val id = o.optString("id")
            if (id.isEmpty() || Notes.isNotes(id) || !seen.add(id)) continue
            if (isGroup(id)) fillGroup(ctx, dao, me, o)
            rows.add(o)
        }
        for (row in GroupEnded.rows(ctx) + pl.sinusoide.sinuschat.messenger.HiddenGroups.rows(ctx)) {
            val id = row.optString("id")
            if (id.isEmpty() || !seen.add(id)) continue
            fillGroup(ctx, dao, me, row)
            rows.add(row)
        }
        rows.addAll(localRows(ctx, me, seen, dao))
        Notes.row(ctx, lastAt(ctx, dao, Notes.ID))?.let { rows.add(it) }
        val sorted = rows.sortedByDescending { it.optLong("last_message_at", 0L) }
        return JSONArray().apply { sorted.forEach { put(it) } }
    }

    private fun localRows(
        ctx: Context,
        me: String,
        seen: Set<String>,
        dao: pl.sinusoide.sinuschat.data.MessageDao?
    ): List<JSONObject> {
        val known = explicit(ctx)
        val ids = LinkedHashSet<String>().apply { addAll(known.keys); addAll(dbIds(ctx).filter { isDirect(it) }) }
        val local = ArrayList<JSONObject>()
        for (id in ids) {
            if (id in seen) continue
            val other = otherOf(id, me, known) ?: continue
            val last = lastAt(ctx, dao, id).takeIf { it > 0L } ?: known[id]?.optLong("t", 0L) ?: 0L
            val unread = try { dao?.countIncomingSince(id, me, readMark(ctx, id)) ?: 0 } catch (_: Exception) { 0 }
            local.add(JSONObject()
                .put("id", id)
                .put("other_hash", other)
                .put("other_name", ContactCache.realName(ctx, other) ?: JSONObject.NULL)
                .put("avatar_url", ContactCache.getAvatarUrl(ctx, other) ?: JSONObject.NULL)
                .put("e2e_public_key", PeerKeyCache.getKey(ctx, other) ?: JSONObject.NULL)
                .put("is_group", false)
                .put("last_message_at", last)
                .put("unread_count", unread)
                .put("is_online", false)
                .put("last_heartbeat_ms", 0)
                .put("last_seen_ms", 0))
        }
        return local
    }

    private fun initReadMarks(ctx: Context) {
        try {
            val p = prefs(ctx)
            if (p.getBoolean(MARKS_READY, false)) return
            val dao = SinusChatDatabase.getInstance(ctx).messageDao()
            val e = p.edit()
            for (id in dbIds(ctx).filter { isDirect(it) }) {
                dao.getLastTimestamp(id)?.let { e.putLong("r_$id", it) }
            }
            e.putBoolean(MARKS_READY, true).apply()
        } catch (_: Exception) {}
    }

    private fun fillGroup(ctx: Context, dao: pl.sinusoide.sinuschat.data.MessageDao?, me: String, o: JSONObject) {
        val id = o.optString("id")
        val p = try { prefs(ctx) } catch (_: Exception) { return }
        val firstSeen = p.getLong("gs_$id", 0L).takeIf { it > 0 }
            ?: System.currentTimeMillis().also { t -> try { p.edit().putLong("gs_$id", t).apply() } catch (_: Exception) {} }
        o.put("last_message_at", maxOf(o.optLong("last_message_at", 0L), lastAt(ctx, dao, id), firstSeen))
        val unread = try { dao?.countIncomingSince(id, me, readMark(ctx, id)) ?: 0 } catch (_: Exception) { 0 }
        o.put("unread_count", unread)
    }

    private fun initGroupReadMarks(ctx: Context, me: String, server: JSONArray) {
        try {
            val p = prefs(ctx)
            if (p.getBoolean(GROUP_MARKS_READY, false)) return
            val dao = SinusChatDatabase.getInstance(ctx).messageDao()
            val e = p.edit()
            for (i in 0 until server.length()) {
                val id = server.optJSONObject(i)?.optString("id") ?: continue
                if (!isGroup(id)) continue
                val unread = server.optJSONObject(i)?.optInt("unread_count", 0) ?: 0
                val mark = if (unread > 0) {
                    val msgs = try { dao.getLastIncoming(id, me, unread + 1) } catch (_: Exception) { emptyList() }
                    if (msgs.size > unread) msgs[unread].timestampMs else 0L
                } else dao.getLastTimestamp(id) ?: 0L
                if (mark > 0) e.putLong("r_$id", mark)
            }
            e.putBoolean(GROUP_MARKS_READY, true).apply()
        } catch (_: Exception) {}
    }

    private fun fillPresence(ctx: Context, rows: List<JSONObject>) {
        if (rows.isEmpty()) return
        val hashes = rows.take(200).map { it.optString("other_hash") }
        val resp = try {
            pl.sinusoide.sinuschat.network.ApiClient.post("/api/presence",
                pl.sinusoide.sinuschat.network.ApiClient.presenceBody(ctx, hashes), ctx)
        } catch (_: Exception) { null } ?: return
        for (r in rows) {
            val p = resp.optJSONObject(r.optString("other_hash")) ?: continue
            r.put("is_online", p.optBoolean("online", false))
            PresenceCache.put(r.optString("other_hash"), p.optBoolean("online", false))
            r.put("last_seen_ms", p.optLong("seen", 0L))
        }
    }

    private fun fillMissingNames(ctx: Context, rows: List<JSONObject>) {
        for (r in rows.filter { it.isNull("other_name") }.take(10)) {
            val hash = r.optString("other_hash")
            val user = try { pl.sinusoide.sinuschat.network.ApiClient.getObject("/api/user/$hash", ctx) } catch (_: Exception) { null } ?: continue
            pl.sinusoide.sinuschat.crypto.ProfileCrypto.openName(ctx, hash, user.optString("display_name"))?.let {
                ContactCache.saveName(ctx, hash, it)
                r.put("other_name", it)
            }
            user.optString("avatar_url").takeIf { it.isNotBlank() && it != "null" }?.let {
                ContactCache.saveAvatarUrl(ctx, hash, it)
                ContactCache.getAvatarUrl(ctx, hash)?.let { shown -> r.put("avatar_url", shown) }
            }
        }
    }

    fun rename(ctx: Context, oldId: String, newId: String, newOther: String) {
        try {
            val p = prefs(ctx)
            val e = p.edit()
            val known = p.getString("c_$oldId", null)
            if (known != null) {
                val o = runCatching { JSONObject(known) }.getOrNull() ?: JSONObject().put("t", System.currentTimeMillis())
                e.remove("c_$oldId").putString("c_$newId", o.put("o", newOther).toString())
            }
            val mark = p.getLong("r_$oldId", -1L)
            if (mark >= 0) e.remove("r_$oldId").putLong("r_$newId", mark)
            val place = p.getLong("a_$oldId", -1L)
            if (place >= 0) e.remove("a_$oldId").putLong("a_$newId", place)
            e.apply()
        } catch (_: Exception) {}
    }
}
