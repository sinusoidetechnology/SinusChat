package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.widget.MediaController
import pl.sinusoide.sinuschat.util.MediaIo
import pl.sinusoide.sinuschat.util.ThemeManager
import java.io.File

interface ClipView : MediaController.MediaPlayerControl {
    val view: View
    fun stopPlayback()
    fun setVideoFile(file: File)
    fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener?)
    fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener?)
    fun setOnErrorListener(l: MediaPlayer.OnErrorListener?)
    fun attachControls(controls: MediaController)

    companion object {
        fun of(ctx: Context): ClipView = if (ThemeManager.isPaper(ctx)) TextureClipView(ctx) else SurfaceClipView(ctx)
    }
}

class ClipPlayer(private val host: View) : MediaController.MediaPlayerControl {

    private val audio = host.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN).setAudioAttributes(attributes).build()

    private var file: File? = null
    private var player: MediaPlayer? = null
    private var surface: Surface? = null
    private var ready = false
    private var playWhenReady = false
    private var seekWhenReady = -1
    private var buffered = 0
    private var controls: MediaController? = null

    var width = 0
        private set
    var height = 0
        private set
    var onPrepared: MediaPlayer.OnPreparedListener? = null
    var onCompletion: MediaPlayer.OnCompletionListener? = null
    var onError: MediaPlayer.OnErrorListener? = null

    fun load(source: File) {
        file = source
        seekWhenReady = -1
        open()
    }

    fun show(target: Surface) {
        surface = target
        open()
    }

    fun hide() {
        if (ready) seekWhenReady = currentPosition
        controls?.hide()
        release()
        surface = null
    }

    fun control(with: MediaController) {
        controls = with
        with.setMediaPlayer(this)
        with.setAnchorView(host)
        with.isEnabled = true
        host.isClickable = true
        host.setOnClickListener { if (with.isShowing) with.hide() else with.show() }
    }

    fun detached() { controls?.hide() }

    private fun resized(w: Int, h: Int) {
        if (w <= 0 || h <= 0 || (w == width && h == height)) return
        width = w
        height = h
        host.requestLayout()
    }

    private fun open() {
        val source = file ?: return
        val target = surface ?: return
        release()
        val mp = MediaPlayer()
        player = mp
        try {
            mp.setAudioAttributes(attributes)
            MediaIo.attach(mp, source)
            mp.setSurface(target)
            mp.setOnVideoSizeChangedListener { _, w, h -> resized(w, h) }
            mp.setOnBufferingUpdateListener { _, p -> buffered = p }
            mp.setOnPreparedListener {
                ready = true
                resized(it.videoWidth, it.videoHeight)
                onPrepared?.onPrepared(it)
                if (seekWhenReady >= 0) { it.seekTo(seekWhenReady); seekWhenReady = -1 }
                if (playWhenReady) start()
            }
            mp.setOnCompletionListener {
                playWhenReady = false
                host.keepScreenOn = false
                audio.abandonAudioFocusRequest(focus)
                onCompletion?.onCompletion(it)
            }
            mp.setOnErrorListener { p, what, extra ->
                ready = false
                host.keepScreenOn = false
                onError?.onError(p, what, extra) ?: true
            }
            mp.prepareAsync()
        } catch (_: Exception) {
            ready = false
            host.post { onError?.onError(mp, MediaPlayer.MEDIA_ERROR_UNKNOWN, 0) }
        }
    }

    private fun release() {
        ready = false
        buffered = 0
        host.keepScreenOn = false
        player?.let { p ->
            try { p.reset() } catch (_: Exception) {}
            try { p.release() } catch (_: Exception) {}
        }
        player = null
    }

    fun stop() {
        playWhenReady = false
        release()
        audio.abandonAudioFocusRequest(focus)
    }

    override fun start() {
        playWhenReady = true
        if (!ready) return
        audio.requestAudioFocus(focus)
        host.keepScreenOn = true
        try { player?.start() } catch (_: Exception) {}
    }

    override fun pause() {
        playWhenReady = false
        host.keepScreenOn = false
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

    fun fit(widthSpec: Int, heightSpec: Int): Pair<Int, Int> {
        val w = View.MeasureSpec.getSize(widthSpec)
        val h = View.MeasureSpec.getSize(heightSpec)
        if (width <= 0 || height <= 0 || w <= 0) return w to h
        val tall = View.MeasureSpec.getMode(heightSpec) == View.MeasureSpec.UNSPECIFIED || h <= 0
        val scale = if (tall) w.toFloat() / width else minOf(w.toFloat() / width, h.toFloat() / height)
        return (width * scale).toInt() to (height * scale).toInt()
    }
}

class SurfaceClipView(context: Context) : SurfaceView(context), ClipView, SurfaceHolder.Callback {

    private val clip = ClipPlayer(this)

    init { holder.addCallback(this) }

    override val view: View get() = this
    override fun setVideoFile(file: File) = clip.load(file)
    override fun stopPlayback() = clip.stop()
    override fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener?) { clip.onPrepared = l }
    override fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener?) { clip.onCompletion = l }
    override fun setOnErrorListener(l: MediaPlayer.OnErrorListener?) { clip.onError = l }
    override fun attachControls(controls: MediaController) = clip.control(controls)

    override fun start() = clip.start()
    override fun pause() = clip.pause()
    override fun getDuration(): Int = clip.duration
    override fun getCurrentPosition(): Int = clip.currentPosition
    override fun seekTo(pos: Int) = clip.seekTo(pos)
    override fun isPlaying(): Boolean = clip.isPlaying
    override fun getBufferPercentage(): Int = clip.bufferPercentage
    override fun canPause(): Boolean = clip.canPause()
    override fun canSeekBackward(): Boolean = clip.canSeekBackward()
    override fun canSeekForward(): Boolean = clip.canSeekForward()
    override fun getAudioSessionId(): Int = clip.audioSessionId

    override fun onDetachedFromWindow() {
        clip.detached()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (w, h) = clip.fit(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = clip.show(holder.surface)
    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}
    override fun surfaceDestroyed(holder: SurfaceHolder) = clip.hide()
}

class TextureClipView(context: Context) : TextureView(context), ClipView, TextureView.SurfaceTextureListener {

    private val clip = ClipPlayer(this)
    private var surface: Surface? = null

    init { surfaceTextureListener = this }

    override val view: View get() = this
    override fun setVideoFile(file: File) = clip.load(file)
    override fun stopPlayback() = clip.stop()
    override fun setOnPreparedListener(l: MediaPlayer.OnPreparedListener?) { clip.onPrepared = l }
    override fun setOnCompletionListener(l: MediaPlayer.OnCompletionListener?) { clip.onCompletion = l }
    override fun setOnErrorListener(l: MediaPlayer.OnErrorListener?) { clip.onError = l }
    override fun attachControls(controls: MediaController) = clip.control(controls)

    override fun start() = clip.start()
    override fun pause() = clip.pause()
    override fun getDuration(): Int = clip.duration
    override fun getCurrentPosition(): Int = clip.currentPosition
    override fun seekTo(pos: Int) = clip.seekTo(pos)
    override fun isPlaying(): Boolean = clip.isPlaying
    override fun getBufferPercentage(): Int = clip.bufferPercentage
    override fun canPause(): Boolean = clip.canPause()
    override fun canSeekBackward(): Boolean = clip.canSeekBackward()
    override fun canSeekForward(): Boolean = clip.canSeekForward()
    override fun getAudioSessionId(): Int = clip.audioSessionId

    override fun onDetachedFromWindow() {
        clip.detached()
        super.onDetachedFromWindow()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val (w, h) = clip.fit(widthMeasureSpec, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
        surface = Surface(texture).also { clip.show(it) }
    }

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
        clip.hide()
        surface?.release()
        surface = null
        return true
    }

    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) {}
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) {}
}
