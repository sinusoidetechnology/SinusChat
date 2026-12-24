package pl.sinusoide.sinuschat.util

import java.io.BufferedInputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream

object FileCompression {

    val MARKER = "SCGZIP01".toByteArray(Charsets.US_ASCII)

    const val MAX_UNPACKED = 4L * 1024 * 1024 * 1024
    private const val BUFFER = 256 * 1024

    private class LimitReached : IOException()

    private class Limited(out: OutputStream, private val limit: Long) : FilterOutputStream(out) {
        private var written = 0L

        override fun write(b: Int) {
            if (++written > limit) throw LimitReached()
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            written += len
            if (written > limit) throw LimitReached()
            out.write(b, off, len)
        }
    }

    fun pack(input: InputStream, target: OutputStream, limit: Long, totalHint: Long = -1L,
             isCancelled: () -> Boolean = { false }, onProgress: ((Float) -> Unit)? = null): Boolean = try {
        val limited = Limited(target, limit)
        limited.write(MARKER)
        val gz = object : GZIPOutputStream(limited, BUFFER) {
            init { def.setLevel(Deflater.DEFAULT_COMPRESSION) }
        }
        val buf = ByteArray(BUFFER)
        var read = 0L
        var whole = false
        val src = BufferedInputStream(input, BUFFER)
        while (!isCancelled()) {
            val n = src.read(buf)
            if (n < 0) { whole = true; break }
            gz.write(buf, 0, n)
            read += n
            if (totalHint > 0) onProgress?.invoke((read.toFloat() / totalHint).coerceIn(0f, 1f))
        }
        if (whole) {
            gz.finish()
            gz.flush()
        }
        whole
    } catch (_: Exception) {
        false
    }

    private fun startsPacked(input: InputStream): Boolean {
        val head = ByteArray(MARKER.size)
        var got = 0
        while (got < head.size) {
            val n = input.read(head, got, head.size - got)
            if (n < 0) return false
            got += n
        }
        return head.contentEquals(MARKER)
    }

    fun isPacked(input: InputStream): Boolean = input.use { startsPacked(it) }

    fun unpack(source: InputStream, target: OutputStream, limit: Long = MAX_UNPACKED): Boolean = try {
        source.use { raw ->
            if (!startsPacked(raw)) false else {
                val limited = Limited(target, limit)
                GZIPInputStream(BufferedInputStream(raw, BUFFER), BUFFER).use { it.copyTo(limited, BUFFER) }
                true
            }
        }
    } catch (_: Exception) {
        false
    }
}
