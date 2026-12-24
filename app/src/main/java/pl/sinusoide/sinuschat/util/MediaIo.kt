package pl.sinusoide.sinuschat.util

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaDataSource
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import pl.sinusoide.sinuschat.SinusApp
import pl.sinusoide.sinuschat.crypto.MediaVault
import pl.sinusoide.sinuschat.crypto.SealedFile
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

object MediaIo {

    class LockedException : IOException("Plik jest zablokowany")

    private const val BUFFER = 256 * 1024

    private val app: Context get() = SinusApp.appContext ?: throw IllegalStateException("Aplikacja nie wystartowała")

    private fun settle(file: File): File = if (file.exists()) file else MediaManager.relocated(app, file) ?: file

    fun isSealed(file: File): Boolean = SealedFile.isSealed(settle(file))

    fun length(file: File): Long = SealedFile.plainLength(settle(file))

    fun hasContent(file: File): Boolean = settle(file).let { it.isFile && it.length() > 0L && SealedFile.plainLength(it) > 0L }

    fun isWhole(file: File): Boolean = try {
        val r = reader(file)
        if (r == null) settle(file).isFile else r.use { it.verify(); true }
    } catch (_: IOException) { false }

    private fun reader(at: File): SealedFile.Reader? {
        val file = settle(at)
        val header = SealedFile.header(file) ?: return null
        val base = MediaVault.baseKey(app, header) ?: throw LockedException()
        return SealedFile.Reader(file, base)
    }

    fun open(file: File): InputStream = reader(file)?.let { SealedFile.Input(it) } ?: FileInputStream(settle(file))

    fun openReader(file: File): SealedFile.Reader? = reader(file)

    fun readBytes(file: File): ByteArray = open(file).use { it.readBytes() }

    fun readText(file: File): String = readBytes(file).toString(Charsets.UTF_8)

    fun source(file: File): MediaDataSource? = reader(file)?.let { Source(it) }

    private class Source(private val reader: SealedFile.Reader) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int = reader.read(position, buffer, offset, size)
        override fun getSize(): Long = reader.length
        override fun close() = reader.close()
    }

    class Bytes(private val data: ByteArray) : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            if (size == 0) return 0
            if (position < 0 || position >= data.size) return -1
            val n = minOf(size.toLong(), data.size - position).toInt()
            System.arraycopy(data, position.toInt(), buffer, offset, n)
            return n
        }
        override fun getSize(): Long = data.size.toLong()
        override fun close() {}
    }

    fun attach(player: MediaPlayer, file: File) {
        val s = source(file)
        if (s != null) player.setDataSource(s) else player.setDataSource(settle(file).absolutePath)
    }

    fun attach(retriever: MediaMetadataRetriever, file: File) {
        val s = source(file)
        if (s != null) retriever.setDataSource(s) else retriever.setDataSource(settle(file).absolutePath)
    }

    fun attach(extractor: MediaExtractor, file: File) {
        val s = source(file)
        if (s != null) extractor.setDataSource(s) else extractor.setDataSource(settle(file).absolutePath)
    }

    fun decode(file: File, options: BitmapFactory.Options? = null): Bitmap? =
        if (!isSealed(file)) BitmapFactory.decodeFile(settle(file).absolutePath, options)
        else open(file).use { BitmapFactory.decodeStream(it, null, options) }

    fun localFile(uri: Uri): File? =
        if (uri.scheme == ContentResolver.SCHEME_FILE) uri.path?.let { File(it) } else null

    fun open(ctx: Context, uri: Uri): InputStream? =
        localFile(uri)?.let { open(it) } ?: ctx.contentResolver.openInputStream(uri)

    fun copy(from: File, to: OutputStream): Long = open(from).use { it.copyTo(to, BUFFER) }

    fun replace(target: File, durable: Boolean = true, write: (OutputStream) -> Unit) {
        target.parentFile?.mkdirs()
        val part = File(target.path + ".part")
        try {
            FileOutputStream(part).use { out ->
                write(out)
                out.flush()
                if (durable) out.fd.sync()
            }
            if (!part.renameTo(target)) {
                target.delete()
                if (!part.renameTo(target)) throw IOException("Nie udało się zapisać pliku")
            }
        } finally {
            part.delete()
        }
    }

    private fun seal(target: File, key: ByteArray, domain: Int, id: ByteArray, write: (OutputStream) -> Unit) = replace(target, domain != SealedFile.TEMP) { raw ->
        val out = SealedFile.Writer(raw, key, domain, id)
        write(out)
        out.finish()
    }

    fun sealTo(target: File, room: MediaVault.Room, write: (OutputStream) -> Unit) =
        seal(target, room.key, SealedFile.CHAT, room.keyId, write)

    fun sealForDevice(target: File, write: (OutputStream) -> Unit) =
        seal(target, MediaVault.deviceKey(app), SealedFile.DEVICE, MediaVault.NO_ID, write)

    fun sealTemp(target: File, write: (OutputStream) -> Unit) =
        seal(target, MediaVault.tempKey, SealedFile.TEMP, MediaVault.NO_ID, write)

    fun sealDeviceInPlace(file: File) {
        if (!file.isFile || SealedFile.isSealed(file)) return
        val at = file.lastModified()
        sealForDevice(file) { out -> FileInputStream(file).use { it.copyTo(out, BUFFER) } }
        file.setLastModified(at)
    }

    fun sealTempInPlace(file: File) {
        if (!file.isFile || SealedFile.isSealed(file)) return
        sealTemp(file) { out -> FileInputStream(file).use { it.copyTo(out, BUFFER) } }
    }
}
