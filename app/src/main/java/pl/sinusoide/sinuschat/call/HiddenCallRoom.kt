package pl.sinusoide.sinuschat.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.SealedSender
import pl.sinusoide.sinuschat.messenger.HiddenGroups
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.AppExecutor
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

object HiddenCallRoom {

    const val KIND = "gcall"
    private const val MEMBER_TTL_MS = 60_000L
    private const val SMALL_GROUP = 30
    private const val TICK_MS = 15_000L

    private class Call(val kind: String, val startedBy: String, val startedAt: Long) {
        val members = ConcurrentHashMap<String, Long>()
    }

    private val calls = ConcurrentHashMap<String, Call>()
    private val handler = Handler(Looper.getMainLooper())
    private var ticking = false

    private fun app(): Context? = pl.sinusoide.sinuschat.SinusApp.appContext

    private fun b64(s: String) = Base64.encodeToString(s.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    fun send(type: String, groupId: String, extra: JSONObject?): Boolean {
        val c = app() ?: return false
        val me = SetupActivity.getUserPhoneHash(c)
        val now = System.currentTimeMillis()
        when (type) {
            "gcall_query", "gcall_ack" -> emit(c, groupId)
            "gcall_start", "gcall_join" -> {
                val call = calls[groupId]
                if (call == null) {
                    if (type == "gcall_join") { emit(c, groupId); return true }
                    val st = HiddenGroups.cached(c, groupId)
                    val role = st?.roleOf(me)
                    val allowed = role != null && (role >= HiddenGroups.ROLE_ADMIN ||
                        (st.kind != HiddenGroups.KIND_COMMUNITY && st.perm("callGroup")))
                    if (!allowed) {
                        GroupCallHub.onServerMessage(c, JSONObject().put("type", "gcall_error")
                            .put("conversationId", groupId).put("reason", "group_call_forbidden"))
                        return true
                    }
                    val kind = if (extra?.optString("kind") == GroupCallHub.KIND_VIDEO) GroupCallHub.KIND_VIDEO else GroupCallHub.KIND_AUDIO
                    val fresh = Call(kind, me, now).also { it.members[me] = now }
                    calls[groupId] = fresh
                    broadcast(c, groupId, JSONObject().put("t", "start").put("kind", kind).put("at", now), everyone = true, ephemeral = false)
                } else {
                    call.members[me] = now
                    broadcast(c, groupId, describe(call, "join"), everyone = true, ephemeral = true)
                }
                emit(c, groupId)
            }
            "gcall_leave" -> {
                calls[groupId]?.let { call ->
                    call.members.remove(me)
                    if (call.members.isEmpty()) calls.remove(groupId)
                }
                broadcast(c, groupId, JSONObject().put("t", "leave"), everyone = true, ephemeral = true)
                emit(c, groupId)
            }
            "gcall_ping" -> {
                val call = calls[groupId] ?: return true
                if (!call.members.containsKey(me)) { emit(c, groupId); return true }
                call.members[me] = now
                broadcast(c, groupId, describe(call, "ping"), everyone = false, ephemeral = true)
            }
            "gcall_signal" -> {
                val to = extra?.optString("to").orEmpty()
                val payload = extra?.optString("payload").orEmpty()
                if (to.isEmpty() || payload.isEmpty()) return false
                AppExecutor.io {
                    SealedSender.postMulti(c, groupId, UUID.randomUUID().toString(), KIND,
                        b64(JSONObject().put("t", "signal").put("p", payload).toString()), listOf(to), ephemeral = true)
                }
            }
        }
        return true
    }

    fun onRemote(c: Context, groupId: String, from: String, inner: JSONObject) {
        val now = System.currentTimeMillis()
        when (inner.optString("t")) {
            "start" -> {
                val at = inner.optLong("at", now).coerceIn(now - MEMBER_TTL_MS, now)
                calls[groupId] = Call(inner.optString("kind", GroupCallHub.KIND_AUDIO), from, at).also { it.members[from] = now }
                emit(c, groupId)
            }
            "join", "ping" -> {
                val call = calls.getOrPut(groupId) {
                    Call(inner.optString("kind", GroupCallHub.KIND_AUDIO), inner.optString("by", from),
                        inner.optLong("at", now).coerceIn(now - 24 * 3600_000L, now))
                }
                call.members[from] = now
                emit(c, groupId)
            }
            "leave" -> {
                calls[groupId]?.let { call ->
                    call.members.remove(from)
                    if (call.members.isEmpty()) calls.remove(groupId)
                }
                emit(c, groupId)
            }
            "signal" -> GroupCallHub.onServerMessage(c, JSONObject().put("type", "gcall_signal")
                .put("conversationId", groupId).put("from", from).put("payload", inner.optString("p")))
        }
    }

    private fun describe(call: Call, t: String) =
        JSONObject().put("t", t).put("kind", call.kind).put("by", call.startedBy).put("at", call.startedAt)

    private fun broadcast(c: Context, groupId: String, body: JSONObject, everyone: Boolean, ephemeral: Boolean) {
        AppExecutor.io {
            val me = SetupActivity.getUserPhoneHash(c)
            val st = HiddenGroups.cached(c, groupId) ?: return@io
            val members = st.memberHashes() - me
            val inCall = calls[groupId]?.members?.keys?.filter { it != me }.orEmpty()
            val targets = when {
                !ephemeral -> members
                everyone && members.size <= SMALL_GROUP -> members
                members.size <= SMALL_GROUP -> members
                else -> inCall.filter { it in members }
            }
            if (targets.isEmpty()) return@io
            for (chunk in targets.chunked(SMALL_GROUP)) {
                SealedSender.postMulti(c, groupId, UUID.randomUUID().toString(), KIND, b64(body.toString()),
                    if (ephemeral) chunk else targets, ephemeral = ephemeral)
                if (!ephemeral) break
            }
        }
    }

    private fun sweep(groupId: String) {
        val call = calls[groupId] ?: return
        val cutoff = System.currentTimeMillis() - MEMBER_TTL_MS
        call.members.entries.removeIf { it.value < cutoff }
        if (call.members.isEmpty()) calls.remove(groupId)
    }

    private fun emit(c: Context, groupId: String) {
        sweep(groupId)
        val call = calls[groupId]
        val state = JSONObject().put("type", "gcall_state").put("conversationId", groupId).put("now", System.currentTimeMillis())
        if (call == null) state.put("active", false)
        else state.put("active", true).put("kind", call.kind).put("startedBy", call.startedBy)
            .put("startedAt", call.startedAt).put("members", JSONArray(call.members.keys.toList()))
        GroupCallHub.onServerMessage(c, state)
        tick()
    }

    private fun tick() {
        synchronized(this) {
            if (ticking || calls.isEmpty()) return
            ticking = true
        }
        handler.postDelayed({
            synchronized(this) { ticking = false }
            val c = app() ?: return@postDelayed
            for (gid in calls.keys.toList()) {
                val before = calls[gid]?.members?.size
                sweep(gid)
                if (calls[gid]?.members?.size != before) emit(c, gid)
            }
            tick()
        }, TICK_MS)
    }
}
