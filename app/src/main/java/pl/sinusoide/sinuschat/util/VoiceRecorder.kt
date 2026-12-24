package pl.sinusoide.sinuschat.util

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import android.util.Log
import java.io.File

class VoiceRecorder(private val context: Context) {

    private val TAG = "VoiceRecorder"
    private var recorder: MediaRecorder? = null
    private var outputFile: File? = null
    private var startTimeMs = 0L
    private var accumulatedMs = 0L

    @Volatile var paused = false
        private set

    val isActive: Boolean get() = recorder != null

    val durationMs: Long
        get() = accumulatedMs + if (startTimeMs > 0 && !paused) System.currentTimeMillis() - startTimeMs else 0L

    val durationSeconds: Int
        get() = (durationMs / 1000).toInt()

    fun pause(): Boolean {
        val r = recorder ?: return false
        if (paused) return true
        return try {
            r.pause()
            accumulatedMs += System.currentTimeMillis() - startTimeMs
            paused = true
            true
        } catch (e: Exception) { Log.e(TAG, "Pause error", e); false }
    }

    fun resume(): Boolean {
        val r = recorder ?: return false
        if (!paused) return true
        return try {
            r.resume()
            startTimeMs = System.currentTimeMillis()
            paused = false
            true
        } catch (e: Exception) { Log.e(TAG, "Resume error", e); false }
    }

    var lastDurationSeconds: Int = 0
        private set

    @Volatile var limitReached = false
        private set

    companion object {
        const val MAX_BYTES = 149L * 1024 * 1024
        const val PREFIX = "rec_"
        private const val SEAL_AT_ONCE = 8L * 1024 * 1024
    }

    private fun seal(file: File) {
        val work = {
            try { MediaIo.sealTempInPlace(file) } catch (e: Exception) { Log.w(TAG, "Nagranie nie zaszyfrowane: ${e.message}") }
        }
        if (file.length() <= SEAL_AT_ONCE) work() else AppExecutor.io { work() }
    }

    fun start(): Boolean {
        return try {
            val file = File(context.cacheDir, PREFIX + System.currentTimeMillis() + ".ogg")
            val rec = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                @Suppress("DEPRECATION")
                MediaRecorder()
            }
            rec.apply {
                setAudioSource(MediaRecorder.AudioSource.MIC)
                setOutputFormat(MediaRecorder.OutputFormat.OGG)
                setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
                setAudioSamplingRate(16000)
                setAudioEncodingBitRate(32000)
                setMaxFileSize(MAX_BYTES)
                setOnInfoListener { _, what, _ ->
                    if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED ||
                        what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_DURATION_REACHED) limitReached = true
                }
                setOutputFile(file.absolutePath)
                prepare()
                start()
            }
            recorder = rec
            outputFile = file
            limitReached = false
            accumulatedMs = 0L
            paused = false
            startTimeMs = System.currentTimeMillis()
            Log.d(TAG, "Recording started")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Start error", e)
            false
        }
    }

    fun getAmplitude(): Int {
        return try {
            val max = recorder?.maxAmplitude ?: 0
            (max / 327).coerceIn(0, 100)
        } catch (_: Exception) { 0 }
    }

    fun stop(): File? {
        if (limitReached) {
            lastDurationSeconds = durationSeconds
            try { recorder?.stop() } catch (_: Exception) {}
            try { recorder?.release() } catch (_: Exception) {}
            recorder = null
            startTimeMs = 0
            accumulatedMs = 0L
            paused = false
            val file = outputFile
            outputFile = null
            return file?.takeIf { it.exists() && it.length() > 0 }?.also { seal(it) }
        }
        return try {
            val duration = durationSeconds
            lastDurationSeconds = duration
            recorder?.stop()
            recorder?.release()
            recorder = null
            startTimeMs = 0
            accumulatedMs = 0L
            paused = false
            if (duration < 1) {
                outputFile?.delete()
                Log.d(TAG, "Recording too short, discarded")
                null
            } else {
                val file = outputFile
                outputFile = null
                Log.d(TAG, "Recording stopped, file: ${file?.length()} bytes, ${duration}s")
                file?.let { seal(it) }
                file
            }
        } catch (e: Exception) {
            Log.e(TAG, "Stop error", e)
            recorder?.release(); recorder = null
            outputFile?.delete(); outputFile = null
            null
        }
    }

    fun cancel() {
        try {
            recorder?.stop()
        } catch (_: Exception) {}
        recorder?.release()
        recorder = null
        outputFile?.delete()
        outputFile = null
        startTimeMs = 0
        accumulatedMs = 0L
        paused = false
        Log.d(TAG, "Recording cancelled")
    }
}
