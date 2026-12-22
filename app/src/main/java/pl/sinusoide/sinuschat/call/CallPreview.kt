package pl.sinusoide.sinuschat.call

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.json.JSONObject
import org.webrtc.EglBase
import org.webrtc.IceCandidate
import org.webrtc.PeerConnection
import org.webrtc.SessionDescription
import org.webrtc.VideoTrack
import pl.sinusoide.sinuschat.network.WebSocketManager
import pl.sinusoide.sinuschat.util.AppExecutor

object CallPreview {

    private const val TAG = "CallPreview"
    private const val MAX_LIFE_MS = 45_000L

    interface Viewer {
        fun onTrack(track: VideoTrack, egl: EglBase.Context)
        fun onClosed()
    }

    class Session internal constructor(val conv: String, val peer: String) {
        var rtc: WebRTCManager? = null
            internal set
        var channel: CallCrypto.Channel? = null
            internal set
        var frameKey: ByteArray? = null
            internal set
        var remoteTrack: VideoTrack? = null
            internal set
        var ice: PeerConnection.IceConnectionState = PeerConnection.IceConnectionState.NEW
            internal set
        internal var answered = false
        internal var closed = false
        internal var adopted = false
        internal var remoteSet = false
        internal val pendingIce = mutableListOf<JSONObject>()
        internal val seen = mutableListOf<JSONObject>()
        internal var viewer: Viewer? = null
        internal var handler: ((JSONObject) -> Unit)? = null
    }

    private val main = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private val expire = Runnable { session?.let { close(it) } }

    @Volatile var liveConv: String? = null
        private set

    fun start(ctx: Context, conv: String, peer: String, offer: String): Boolean {
        session?.let { if (it.conv == conv && !it.closed) return true; close(it) }
        val app = ctx.applicationContext
        if (offer.isEmpty() || peer.isEmpty()) return false
        if (WebSocketManager.onCallEvent != null || CallActivity.activeConversationId != null) return false
        if (GroupCallSession.current?.ended == false) return false
        val torCall = pl.sinusoide.sinuschat.util.PrivacySettings.isCallTorEnabled(app)
        if (pl.sinusoide.sinuschat.util.PrivacySettings.isTorEnabled(app) && !torCall) return false
        if (pl.sinusoide.sinuschat.pclink.PcLinkCalls.ringing(conv)) return false
        val key = CallFrameKeys.peek(conv) ?: return false
        val s = Session(conv, peer)
        s.frameKey = key
        session = s
        val handler: (JSONObject) -> Unit = { msg -> onSignal(s, msg) }
        s.handler = handler
        WebSocketManager.onCallEvent = handler
        main.removeCallbacks(expire)
        main.postDelayed(expire, MAX_LIFE_MS)
        AppExecutor.io {
            val creds = runCatching { CallPrep.turn(app) }.getOrNull()
            val channel = runCatching { CallPrep.channel(app, peer) }.getOrNull()
            val ready = creds != null && runCatching { CallSignal.ready(app, peer) }.getOrDefault(false)
            val servers = if (creds == null || !ready) null
                else if (torCall) runCatching { TorTurn.iceServers(app, creds) }.getOrNull()
                else iceServers(creds)
            AppExecutor.main {
                if (s.closed) return@main
                if (servers.isNullOrEmpty()) { close(s); return@main }
                s.channel = channel
                try {
                    connect(app, s, servers, offer)
                } catch (e: Exception) {
                    Log.w(TAG, "Podgląd nieudany: ${e.message}")
                    close(s)
                }
            }
        }
        return true
    }

    fun watch(conv: String, viewer: Viewer) {
        val s = session?.takeIf { it.conv == conv && !it.closed } ?: return
        s.viewer = viewer
        val track = s.remoteTrack ?: return
        val egl = s.rtc?.rootEglBase?.eglBaseContext ?: return
        viewer.onTrack(track, egl)
    }

    fun unwatch(conv: String, viewer: Viewer) {
        val s = session?.takeIf { it.conv == conv } ?: return
        if (s.viewer === viewer) s.viewer = null
    }

    fun handOver(conv: String) {
        val s = session?.takeIf { it.conv == conv } ?: return
        s.viewer = null
        main.removeCallbacks(expire)
    }

    fun take(conv: String): Session? {
        val s = session?.takeIf { it.conv == conv } ?: return null
        if (!s.answered || s.rtc == null || s.closed) { close(s); return null }
        session = null
        main.removeCallbacks(expire)
        s.viewer = null
        s.adopted = true
        liveConv = null
        if (WebSocketManager.onCallEvent === s.handler) WebSocketManager.onCallEvent = null
        return s
    }

    fun stop(conv: String) {
        session?.takeIf { it.conv == conv }?.let { close(it) }
    }

    private fun close(s: Session) {
        if (s.closed || s.adopted) return
        s.closed = true
        if (session === s) { session = null; main.removeCallbacks(expire) }
        if (liveConv == s.conv) liveConv = null
        val v = s.viewer
        s.viewer = null
        runCatching { v?.onClosed() }
        if (WebSocketManager.onCallEvent === s.handler) WebSocketManager.onCallEvent = null
        if (!s.answered && s.seen.isNotEmpty()) WebSocketManager.rebufferCall(s.seen.toList())
        val rtc = s.rtc
        s.rtc = null
        s.remoteTrack = null
        rtc?.close()
    }

    private fun connect(app: Context, s: Session, servers: List<PeerConnection.IceServer>, offer: String) {
        val rtc = WebRTCManager(
            context = app,
            isVideoCall = true,
            onIceCandidate = { c ->
                AppExecutor.main {
                    if (s.adopted) s.rtc?.onIceCandidate?.invoke(c)
                    else if (!s.closed) send(app, s, "call_ice", JSONObject()
                        .put("sdpMid", c.sdpMid)
                        .put("sdpMLineIndex", c.sdpMLineIndex)
                        .put("candidate", c.sdp))
                }
            },
            onIceConnectionChange = { st ->
                AppExecutor.main {
                    if (s.adopted) s.rtc?.onIceConnectionChange?.invoke(st)
                    else if (!s.closed) s.ice = st
                }
            },
            onRemoteVideoTrack = { track ->
                AppExecutor.main {
                    if (s.adopted) { s.rtc?.onRemoteVideoTrack?.invoke(track); return@main }
                    if (s.closed) return@main
                    s.remoteTrack = track
                    val egl = s.rtc?.rootEglBase?.eglBaseContext ?: return@main
                    s.viewer?.onTrack(track, egl)
                }
            },
            onError = { e ->
                AppExecutor.main {
                    Log.w(TAG, "WebRTC: $e")
                    if (s.adopted) s.rtc?.onError?.invoke(e) else if (!s.answered) close(s)
                }
            }
        )
        s.rtc = rtc
        rtc.initialize(servers, preview = true)
        rtc.answerPreview(SessionDescription(SessionDescription.Type.OFFER, offer)) { sdp ->
            AppExecutor.main {
                if (s.closed || s.adopted) return@main
                val key = s.frameKey
                if (key == null || !rtc.enableFrameEncryption(key)) { close(s); return@main }
                s.remoteSet = true
                s.pendingIce.forEach { addIce(rtc, it) }
                s.pendingIce.clear()
                s.answered = true
                liveConv = s.conv
                send(app, s, "call_answer", JSONObject()
                    .put("sdpType", sdp.type.canonicalForm())
                    .put("sdpDescription", sdp.description)
                    .put(CallFrameKeys.FIELD_ACK, true)
                    .put("pv", true))
            }
        }
    }

    private fun onSignal(s: Session, msg: JSONObject) {
        val type = msg.optString("type")
        val ending = type == "call_end" || type == "call_reject"
        val conv = msg.optString("conversationId")
        if (conv.isNotEmpty() && conv != s.conv) {
            if (ending) WebSocketManager.onMessage?.invoke(msg)
            return
        }
        when {
            type == "call_ice" -> {
                s.seen.add(msg)
                val rtc = s.rtc
                if (s.remoteSet && rtc != null) addIce(rtc, msg) else s.pendingIce.add(msg)
            }
            ending -> {
                close(s)
                WebSocketManager.onMessage?.invoke(msg)
            }
        }
    }

    private fun addIce(rtc: WebRTCManager, m: JSONObject) {
        rtc.addIceCandidate(IceCandidate(m.optString("sdpMid"), m.optInt("sdpMLineIndex"), m.optString("candidate")))
    }

    private fun send(app: Context, s: Session, type: String, extra: JSONObject): Boolean {
        val ch = s.channel
        val body = when {
            ch != null -> CallCrypto.seal(app, ch, s.conv, type, extra)
            type in CallCrypto.SEALED && CallCrypto.isPinned(app, s.peer) -> null
            else -> extra
        } ?: return false
        return WebSocketManager.send(JSONObject(body.toString()).put("type", type).put("conversationId", s.conv))
    }

    private fun iceServers(creds: JSONObject): List<PeerConnection.IceServer> {
        val urls = creds.optJSONArray("urls") ?: return emptyList()
        val user = creds.optString("username")
        val pass = creds.optString("credential")
        return (0 until urls.length()).mapNotNull { i ->
            var url = urls.optString(i)
            if (url.isEmpty()) return@mapNotNull null
            if (url.startsWith("turns:")) url = url.substringBefore("?")
            val b = PeerConnection.IceServer.builder(url)
            if ((url.startsWith("turn:") || url.startsWith("turns:")) && user.isNotEmpty()) b.setUsername(user).setPassword(pass)
            runCatching { b.createIceServer() }.getOrNull()
        }
    }
}
