package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.MediaController
import android.widget.VideoView
import pl.sinusoide.sinuschat.util.ThemeManager

interface ClipView : MediaController.MediaPlayerControl {
    val view: View
    fun stopPlayback()
    fun setVideoURI(uri: Uri)
    fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener?)
    fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener?)
    fun setOnErrorListener(l: MediaPlayer.OnErrorListener?)
    fun attachControls(controls: MediaController)

    companion object {
        fun of(ctx: Context): ClipView = if (ThemeManager.isPaper(ctx)) TextureClipView(ctx) else SurfaceClipView(ctx)
    }
}

class SurfaceClipView(context: Context) : VideoView(context), ClipView {
    override val view: View get() = this
    override fun attachControls(controls: MediaController) = setMediaController(controls)
}

class TextureClipView(context: Context) : TextureView(context), ClipView, TextureView.SurfaceTextureListener {

    override val view: View get() = this

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).build()

    private var uri: Uri? = null
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ready = false
    private var playWhenReady = false
    private var seekWhenReady = -1
    private var buffered = 0
    private var videoW = 0
    private var videoH = 0

    private var controls: MediaController? = null
    private var onPrepared: MediaPlayer.OnPreparedListener? = null
    private var onCompletion: MediaPlayer.OnCompletionListener? = null
    private var onError: MediaPlayer.OnErrorListener? = null

    init { surfaceTextureListener = this }

    override fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener?) { onPrepared = l }
    override fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener?) { onCompletion = l }
    override fun setOnErrorListener(l: MediaPlayer.OnErrorListener?) { onError = l }

    override fun setVideoURI(uri: Uri) {
        this.uri = uri
        seekWhenReady = -1
        open()
    }

    override fun attachControls(controls: MediaController) {
        this.controls = controls
        controls.setMediaPlayer(this)
        controls.setAnchorView(this)
        controls.isEnabled = true
        isClickable = true
        setOnClickListener { if (controls.isShowing) controls.hide() else controls.show() }
    }

    override fun onDetachedFromWindow() {
        controls?.hide()
        super.onDetachedFromWindow()
    }

    private fun open() {
        val source = uri ?: return
        val target = surface ?: return
        release()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(context, source)
            mp.setSurface(target)
            mp.setOnVideoSizeChangedListener { _, w, h ->
                if (w > 0 && h > 0 && (w != videoW || h != videoH)) { videoW = w; videoH = h; requestLayout() }
            }
            mp.setOnBufferingUpdateListener { _, p -> buffered = p }
            mp.setOnPreparedListener {
                ready = true
                if (it.videoWidth > 0 && it.videoHeight > 0) { videoW = it.videoWidth; videoH = it.videoHeight; requestLayout() }
                onPrepared?.onPrepared(it)
                if (seekWhenReady >= 0) { it.seekTo(seekWhenReady); seekWhenReady = -1 }
                if (playWhenReady) start()
            }
            mp.setOnCompletionListener {
                playWhenReady = false
                audio.abandonAudioFocusRequest(focus)
                onCompletion?.onCompletion(it)
            }
            mp.setOnErrorListener { p, what, extra ->
                ready = false
                onError?.onError(p, what, extra) ?: true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            ready = false
            post { onError?.onError(mp, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0) }
        }
    }

    private fun release() {
        ready = false
        buffered = 0
        player?.let { p ->
            try { p.reset() } catch (_: Exception) {}
            try { p.release() } catch (_: Exception) {}
        }
        player = null
    }

    override fun stopPlayback() {
        playWhenReady = false
        release()
        audio.abandonAudioFocusRequest(focus)
    }

    override fun start() {
        playWhenReady = true
        if (!ready) return
        audio.requestAudioFocus(focus)
        try { player?.start() } catch (_: Exception) {}
    }

    override fun pause() {
        playWhenReady = false
        if (ready) try { player?.takeIf { it.isPlaying }?.pause() } catch (_: Exception) {}
    }

    override fun getDuration(): Int = if (ready) try { player?.duration ?: -1 } catch (_: Exception) { -1 } else -1
    override fun getCurrentPosition(): Int = if (ready) try { player?.currentPosition ?: 0 } catch (_: Exception) { 0 } else 0
    override fun isPlaying(): Boolean = ready && try { player?.isPlaying == true } catch (_: Exception) { false }
    override fun getBufferPercentage(): Int = buffered
    override fun canPause(): Boolean = true
    override fun canSeekBackward(): Boolean = true
    override fun canSeekForward(): Boolean = true
    override fun getAudioSessionId(): Int = player?.audioSessionId ?: 0

    override fun seekTo(pos: Int) {
        if (ready) try { player?.seekTo(pos) } catch (_: Exception) {} else seekWhenReady = pos
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        if (videoW <= 0 || videoH <= 0 || w <= 0) { setMeasuredDimension(w, h); return }
        val tall = MeasureSpec.getMode(heightMeasureSpec) == MeasureSpec.UNSPECIFIED || h <= 0
        val scale = if (tall) w.toFloat() / videoW else minOf(w.toFloat() / videoW, h.toFloat() / videoH)
        setMeasuredDimension((videoW * scale).toInt(), (videoH * scale).toInt())
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture)
        open()
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        if (ready) seekWhenReady = currentPosition
        release()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}
