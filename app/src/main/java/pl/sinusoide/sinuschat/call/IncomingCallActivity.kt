package pl.sinusoide.sinuschat.call

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager
import androidx.appcompat.app.AppCompatActivity
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.AvatarHelper
import androidx.activity.enableEdgeToEdge

class IncomingCallActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }


    companion object {
        const val ACTION_CALL_CANCELLED = "pl.sinusoide.sinuschat.CALL_CANCELLED"

        fun show(ctx: Context, conversationId: String, fromHash: String, fromName: String, isVideo: Boolean, offerSDP: String) {
            CallNotifier.showIncomingCall(ctx, conversationId, fromHash, fromName, isVideo, offerSDP)
        }
    }

    private val handler = Handler(Looper.getMainLooper())

    private var conversationId = ""
    private var fromHash = ""
    private var fromName = ""
    private var isVideo = false
    private var offerSDP = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        showOverLockScreen()
        CallNotifier.cancel(this, stopRinging = false)

        readIntent(intent)
        masked = CallPrivacy.hiddenNow(this)
        if (isVideo && preview && !masked && !CallNotifier.isCancelled(conversationId) && !intent.getBooleanExtra("autoAnswer", false))
            previewOn = CallPreview.start(this, conversationId, fromHash, offerSDP)
        buildUI()

        val filter = android.content.IntentFilter(ACTION_CALL_CANCELLED).apply { addAction(Intent.ACTION_USER_PRESENT) }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(callCancelledReceiver, filter, android.content.Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            registerReceiver(callCancelledReceiver, filter)
        }

        if (CallNotifier.isCancelled(conversationId)) {
            CallNotifier.clearCancelled(conversationId)
            CallNotifier.cancel(this)
            finish()
            return
        }

        if (intent.getBooleanExtra("autoAnswer", false)) {
            answer(); return
        }

        startRinging()

        handler.postDelayed({
            if (CallNotifier.timeout(this, conversationId)) finish() else reject(declined = false)
        }, 37_000)
    }

    private val callCancelledReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(c: android.content.Context?, i: Intent?) {
            if (i?.action == Intent.ACTION_USER_PRESENT) {
                unmask()
                return
            }
            val convId = i?.getStringExtra("conversationId")
            if (convId == null || convId == conversationId) {
                CallPreview.stop(conversationId)
                stopRinging()
                CallNotifier.cancel(this@IncomingCallActivity)
                finish()
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readIntent(intent)
        if (intent.getBooleanExtra("autoAnswer", false)) answer()
    }

    private fun readIntent(i: Intent) {
        conversationId = i.getStringExtra("conversationId") ?: conversationId
        fromHash = i.getStringExtra("fromHash") ?: fromHash
        fromName = i.getStringExtra("fromName") ?: fromName
        isVideo = i.getBooleanExtra("isVideo", isVideo)
        offerSDP = i.getStringExtra("offerSDP") ?: offerSDP
        preview = i.getBooleanExtra("preview", preview)
    }

    private var preview = false
    private var previewOn = false
    private var handedOver = false
    private var built: IncomingCallScreen.Built? = null
    @Volatile private var previewRenderer: TextureVideoRenderer? = null
    private var previewTrack: org.webrtc.VideoTrack? = null
    @Volatile private var previewShown = false
    @Volatile private var previewFrames = 0

    private val previewSink = org.webrtc.VideoSink { frame ->
        previewRenderer?.onFrame(frame)
        if (!previewShown && previewFrames++ % 5 == 0 && !BlackFrames.isBlack(frame)) {
            previewShown = true
            handler.post { if (!isFinishing) built?.reveal?.run() }
        }
    }

    private val viewer = object : CallPreview.Viewer {
        override fun onTrack(track: org.webrtc.VideoTrack, egl: org.webrtc.EglBase.Context) {
            val r = previewRenderer ?: return
            r.init(egl)
            if (previewTrack === track) return
            previewTrack?.let { runCatching { it.removeSink(previewSink) } }
            previewTrack = track
            track.addSink(previewSink)
        }

        override fun onClosed() {
            detachPreview()
            previewShown = false
            built?.conceal?.run()
        }
    }

    private fun detachPreview() {
        previewTrack?.let { runCatching { it.removeSink(previewSink) } }
        previewTrack = null
        val r = previewRenderer
        previewRenderer = null
        r?.release()
    }

    private var phoneLocked = false
    private var masked = false

    private fun unmask() {
        if (!masked || isFinishing || CallPrivacy.hiddenNow(this)) return
        masked = false
        phoneLocked = false
        rebuild()
    }

    override fun onResume() {
        super.onResume()
        unmask()
    }

    private fun showOverLockScreen() {
        phoneLocked = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onDestroy() {
        super.onDestroy()
        detachPreview()
        if (previewOn && !handedOver) CallPreview.stop(conversationId)
        handler.removeCallbacksAndMessages(null)
        stopRinging()
        CallNotifier.cancel(this)
        try { unregisterReceiver(callCancelledReceiver) } catch (_: Exception) {}
    }

    private fun startRinging() {
        CallRinger.start(this, conversationId, pl.sinusoide.sinuschat.util.NotificationPrefs.silentCall(this))
    }

    private fun stopRinging() {
        CallRinger.stop(conversationId)
    }

    private fun answer() {
        if (CallNotifier.isCancelled(conversationId)) {
            CallPreview.stop(conversationId)
            stopRinging()
            CallNotifier.cancel(this)
            finish()
            return
        }
        stopRinging()
        CallNotifier.answered(conversationId)
        CallNotifier.cancel(this)
        if (previewOn) {
            handedOver = true
            detachPreview()
            CallPreview.handOver(conversationId)
        }
        CallActivity.startAsCallee(this, conversationId, fromHash, fromName, isVideo, offerSDP)
        finish()
    }

    private fun reject(declined: Boolean = true) {
        CallPreview.stop(conversationId)
        pl.sinusoide.sinuschat.pclink.PcLinkCalls.onRingStopped(conversationId,
            if (declined) pl.sinusoide.sinuschat.link.LinkFrame.CALL_DECLINED else pl.sinusoide.sinuschat.link.LinkFrame.CALL_NO_ANSWER)
        stopRinging()
        CallNotifier.cancel(this)
        if (fromHash.isNotEmpty()) CallNotifier.showMissedCall(this, conversationId, fromHash, fromName, isVideo, declined)
        pl.sinusoide.sinuschat.network.WebSocketManager.send(
            org.json.JSONObject().put("type", "call_reject").put("conversationId", conversationId)
                .put("reason", if (declined) "declined" else "timeout")
        )
        finish()
    }

    private var bounce: Runnable? = null

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        rebuild()
    }

    private fun rebuild() {
        bounce?.let { handler.removeCallbacks(it) }
        bounce = null
        buildUI()
    }

    private fun buildUI() {
        detachPreview()
        val dp = resources.displayMetrics.density
        if (fromName.isEmpty()) fromName = getString(R.string.caller_unknown)
        val app = getString(R.string.app_name)
        val size = (150 * dp).toInt()
        val letter = if (masked) CallPrivacy.coverFace(this, size)
            else AvatarHelper.createLetterBitmap(AvatarHelper.initialOf(fromName), AvatarHelper.getContactColor(this, fromHash), size)
        val built = IncomingCallScreen.build(
            this, handler, phoneLocked, isVideo,
            getString(if (isVideo) R.string.incoming_video_call else R.string.incoming_voice_call),
            if (masked) app else fromName, if (masked) getString(R.string.call_hidden_caller) else app, letter,
            loadAvatar = { img ->
                if (!masked) pl.sinusoide.sinuschat.util.ContactCache.getAvatarUrl(this, fromHash)?.takeIf { it.isNotEmpty() }?.let { url ->
                    com.bumptech.glide.Glide.with(this).load(url).circleCrop()
                        .placeholder(android.graphics.drawable.BitmapDrawable(resources, letter))
                        .into(img)
                }
            },
            onAnswer = { answer() },
            onDecline = { reject() },
            videoPreview = previewOn)
        setContentView(built.root)
        bounce = built.bounce
        this.built = built
        val slot = built.videoSlot
        if (previewOn && slot != null) {
            val r = TextureVideoRenderer(this, "ring")
            slot.addView(r, 0, android.widget.FrameLayout.LayoutParams(-1, -1))
            previewRenderer = r
            previewShown = false
            CallPreview.watch(conversationId, viewer)
        }
    }
}
