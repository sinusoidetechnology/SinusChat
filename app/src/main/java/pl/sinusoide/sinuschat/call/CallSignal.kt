package pl.sinusoide.sinuschat.call

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.ProfileCrypto
import pl.sinusoide.sinuschat.crypto.SealedSender
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.ServerTime
import java.util.concurrent.Executors

object CallSignal {

    const val KIND = "call"
    const val CAP = "call_sealed"
    private const val PREFS = "call_sealed_peers"
    private const val OFFER_MAX_AGE_MS = 45_000L
    private const val PERSIST_TTL_S = 60
    private const val LIVE_MAX_B64 = 3_000
    private const val MISSED = "call_missed"
    private const val MISSED_RETRY_MS = 5_000L
    const val MISSED_MAX_MS = 120_000L
    private val TYPES = setOf("call_offer", "call_answer", "call_ice", "call_reject", "call_end",
        "call_reoffer", "call_reanswer", "call_screen", "call_accept")
    private val PERSIST = setOf("call_offer", "call_end", "call_reject")
    private val CONTROL = setOf("call_end", "call_reject")
    val PROTECTED = TYPES - CONTROL
    private val HEX = Regex("^[a-f0-9]{64}$")

    private val worker = Executors.newSingleThreadExecutor()

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)

    fun markCapable(ctx: Context, peer: String, capable: Boolean) {
        if (!HEX.matches(peer)) return
        val p = prefs(ctx)
        if (capable && !p.getBoolean(peer, false)) p.edit().putBoolean(peer, true).apply()
    }

    private fun peerOf(ctx: Context, conv: String): String? {
        if (conv.startsWith("g_") || conv.startsWith("group:")) return null
        val parts = conv.split("_")
        if (parts.size != 2 || !parts.all { HEX.matches(it) }) return null
        val me = SetupActivity.getUserPhoneHash(ctx)
        if (me !in parts) return null
        return parts.firstOrNull { it != me }
    }

    fun trySend(ctx: Context, json: JSONObject): Boolean {
        val type = json.optString("type")
        if (type !in TYPES) return false
        val app = ctx.applicationContext
        val conv = json.optString("conversationId")
        val to = peerOf(app, conv) ?: return false
        if (!prefs(app).getBoolean(to, false) || ProfileCrypto.contactKey(app, to) == null) {
            if (type in CONTROL) return false
            pl.sinusoide.sinuschat.util.LinkLog.addThrottled(app, "call", "brak koperty postkwantowej, nie wysyłam $type")
            return true
        }
        val frame = JSONObject(json.toString())
        val payload = Base64.encodeToString(frame.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
        val persist = type in PERSIST || payload.length > LIVE_MAX_B64
        worker.execute {
            val ok = SealedSender.postCall(app, conv, to, payload, persist, if (persist) PERSIST_TTL_S else 0)
            if (!ok) {
                pl.sinusoide.sinuschat.util.LinkLog.addThrottled(app, "call", "koperta nieudana: $type")
                if (type in CONTROL) pl.sinusoide.sinuschat.network.WebSocketManager.sendRaw(frame)
            }
        }
        return true
    }

    fun sendMissed(ctx: Context, conv: String, isVideo: Boolean, startedAt: Long) {
        val app = ctx.applicationContext
        val to = peerOf(app, conv) ?: return
        val from = android.os.SystemClock.elapsedRealtime() - (System.currentTimeMillis() - startedAt).coerceIn(0L, MISSED_MAX_MS)
        pl.sinusoide.sinuschat.util.AppExecutor.io {
            if (!prefs(app).getBoolean(to, false) || ProfileCrypto.contactKey(app, to) == null) return@io
            for (attempt in 0..1) {
                if (attempt > 0) Thread.sleep(MISSED_RETRY_MS)
                val body = JSONObject().put("type", MISSED).put("conversationId", conv).put("isVideo", isVideo)
                    .put("lasted", android.os.SystemClock.elapsedRealtime() - from)
                val payload = Base64.encodeToString(body.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
                if (SealedSender.postCall(app, conv, to, payload, true, 0)) return@io
            }
            pl.sinusoide.sinuschat.util.LinkLog.addThrottled(app, "call", "wiadomość o nieodebranym połączeniu nieudana")
        }
    }

    fun missedNotice(ctx: Context, conv: String, from: String, payloadB64: String, createdAt: Long): MissedCalls.Notice? {
        if (peerOf(ctx, conv) != from) return null
        val msg = runCatching {
            JSONObject(String(Base64.decode(payloadB64, Base64.NO_WRAP), Charsets.UTF_8))
        }.getOrNull() ?: return null
        if (msg.optString("type") != MISSED || msg.optString("conversationId") != conv) return null
        return MissedCalls.notice(conv, from, msg.optBoolean("isVideo", false), createdAt, msg.optLong("lasted", 0L),
            ServerTime.now() - System.currentTimeMillis())
    }

    fun ready(ctx: Context, peer: String): Boolean {
        val app = ctx.applicationContext
        fun ok() = prefs(app).getBoolean(peer, false) && ProfileCrypto.contactKey(app, peer) != null &&
            pl.sinusoide.sinuschat.util.PeerKeyCache.getKey(app, peer)
                ?.let { pl.sinusoide.sinuschat.crypto.PqKem.peerKey(app, peer, it) } != null
        if (ok()) return true
        runCatching { pl.sinusoide.sinuschat.crypto.E2EManager.fetchAndCacheKey(app, peer) }
        return ok()
    }

    fun onEnvelope(ctx: Context, conv: String, from: String, payloadB64: String, createdAt: Long): JSONObject? {
        if (peerOf(ctx, conv) != from) return null
        val msg = runCatching {
            JSONObject(String(Base64.decode(payloadB64, Base64.NO_WRAP), Charsets.UTF_8))
        }.getOrNull() ?: return null
        val type = msg.optString("type")
        if (type !in TYPES || msg.optString("conversationId") != conv) return null
        if (type in PERSIST && createdAt > 0 && ServerTime.now() - createdAt > OFFER_MAX_AGE_MS) return null
        markCapable(ctx, from, true)
        if (type == "call_offer") MissedCalls.noteRinging(conv)
        msg.put("fromHash", from).put("senderHash", from).put("_sealed", true)
        return msg
    }
}
