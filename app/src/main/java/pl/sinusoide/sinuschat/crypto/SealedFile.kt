package pl.sinusoide.sinuschat.crypto

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object SealedFile {

    const val DEVICE = 1
    const val CHAT = 2
    const val TEMP = 3

    const val HEADER = 40
    const val KEY_ID = 16
    private const val SALT = 16
    private const val TAG = 16
    private const val CHUNK_LOG = 16
    private val MAGIC = byteArrayOf(0x53, 0x43, 0x46, 0x31)
    private val LABEL = "SinusChat file v1|".toByteArray(Charsets.UTF_8)

    class Header(private val raw: ByteArray) {
        val domain: Int get() = raw[4].toInt()
        val chunk: Int get() = 1 shl raw[5].toInt()
        val keyId: ByteArray get() = raw.copyOfRange(8, 8 + KEY_ID)

        fun bytes(): ByteArray = raw.copyOf()

        fun fileKey(base: ByteArray): SecretKeySpec = SecretKeySpec(Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(base, "HmacSHA256"))
            update(LABEL)
            doFinal(raw)
        }, "AES")

        fun chunks(fileLength: Long): Long {
            val body = fileLength - HEADER
            val full = (chunk + TAG).toLong()
            return if (body < TAG) 0 else (body + full - 1) / full
        }

        fun plainLength(fileLength: Long): Long {
            val n = chunks(fileLength)
            if (n == 0L) return -1
            val plain = fileLength - HEADER - n * TAG
            return if (plain < (n - 1) * chunk) -1 else plain
        }
    }

    fun parse(raw: ByteArray): Header? {
        if (raw.size < HEADER || MAGIC.indices.any { raw[it] != MAGIC[it] }) return null
        if (raw[4].toInt() !in DEVICE..TEMP || raw[5].toInt() !in 12..20 || raw[6].toInt() != 0 || raw[7].toInt() != 0) return null
        return Header(raw.copyOf(HEADER))
    }

    fun header(file: File): Header? = try {
        if (file.length() < HEADER) null
        else file.inputStream().use { inp ->
            val raw = ByteArray(HEADER)
            var at = 0
            while (at < HEADER) {
                val n = inp.read(raw, at, HEADER - at)
                if (n < 0) break
                at += n
            }
            if (at < HEADER) null else parse(raw)
        }
    } catch (_: IOException) { null }

    fun isSealed(file: File): Boolean = header(file) != null

    fun plainLength(file: File): Long = header(file)?.plainLength(file.length()) ?: file.length()

    private fun nonce(index: Long, last: Boolean): ByteArray {
        val iv = ByteArray(12)
        if (last) iv[0] = 1
        for (i in 0 until 8) iv[11 - i] = (index ushr (8 * i)).toByte()
        return iv
    }

    class Reader(file: File, base: ByteArray) : Closeable {
        private val raf = RandomAccessFile(file, "r")
        private val header: Header
        private val key: SecretKeySpec
        private val chunks: Long
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private val sealed: ByteArray
        private val plain: ByteArray
        private var at = -1L
        private var have = 0
        val length: Long

        init {
            try {
                val raw = ByteArray(HEADER)
                raf.readFully(raw)
                header = parse(raw) ?: throw IOException("To nie jest zaszyfrowany plik")
                val size = raf.length()
                length = header.plainLength(size)
                if (length < 0) throw IOException("Uszkodzony plik")
                chunks = header.chunks(size)
                key = header.fileKey(base)
                sealed = ByteArray(header.chunk + TAG)
                plain = ByteArray(header.chunk)
            } catch (e: Throwable) {
                try { raf.close() } catch (_: IOException) {}
                throw e
            }
        }

        private fun load(index: Long) {
            if (index == at) return
            at = -1
            val start = HEADER + index * (header.chunk + TAG).toLong()
            val size = minOf((header.chunk + TAG).toLong(), raf.length() - start).toInt()
            if (size < TAG) throw IOException("Uszkodzony plik")
            raf.seek(start)
            raf.readFully(sealed, 0, size)
            have = try {
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(index, index == chunks - 1)))
                cipher.doFinal(sealed, 0, size, plain, 0)
            } catch (e: GeneralSecurityException) { throw IOException("Uszkodzony plik", e) }
            at = index
        }

        @Synchronized
        fun read(position: Long, target: ByteArray, offset: Int, count: Int): Int {
            if (count == 0) return 0
            if (position < 0 || position >= length) return -1
            var done = 0
            while (done < count && position + done < length) {
                val p = position + done
                load(p / header.chunk)
                val from = (p % header.chunk).toInt()
                val n = minOf(count - done, have - from)
                if (n <= 0) break
                System.arraycopy(plain, from, target, offset + done, n)
                done += n
            }
            return if (done == 0) -1 else done
        }

        @Synchronized
        fun verify() {
            load(chunks - 1)
        }

        @Synchronized
        override fun close() {
            plain.fill(0)
            at = -1
            raf.close()
        }
    }

    class Input(private val reader: Reader) : InputStream() {
        private var pos = 0L
        private var marked = 0L
        private val one = ByteArray(1)

        override fun read(): Int = if (read(one, 0, 1) < 0) -1 else one[0].toInt() and 0xff

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = reader.read(pos, b, off, len)
            if (n > 0) pos += n
            return n
        }

        override fun skip(n: Long): Long {
            val step = n.coerceIn(0L, reader.length - pos)
            pos += step
            return step
        }

        override fun available(): Int = (reader.length - pos).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        override fun markSupported() = true
        override fun mark(readlimit: Int) { marked = pos }
        override fun reset() { pos = marked }
        override fun close() = reader.close()
    }

    class Writer(private val out: OutputStream, base: ByteArray, domain: Int, keyId: ByteArray) : OutputStream() {
        private val header: Header
        private val key: SecretKeySpec
        private val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        private val plain = ByteArray(1 shl CHUNK_LOG)
        private val sealed = ByteArray((1 shl CHUNK_LOG) + TAG)
        private val one = ByteArray(1)
        private var have = 0
        private var index = 0L
        private var finished = false

        init {
            require(keyId.size == KEY_ID)
            val salt = ByteArray(SALT).also { SecureRandom().nextBytes(it) }
            header = parse(MAGIC + byteArrayOf(domain.toByte(), CHUNK_LOG.toByte(), 0, 0) + keyId + salt)!!
            key = header.fileKey(base)
            out.write(header.bytes())
        }

        private fun emit(last: Boolean) {
            cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG * 8, nonce(index, last)))
            val n = cipher.doFinal(plain, 0, have, sealed, 0)
            out.write(sealed, 0, n)
            index++
            have = 0
        }

        override fun write(b: Int) {
            one[0] = b.toByte()
            write(one, 0, 1)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            if (finished) throw IOException("Plik już domknięty")
            var from = off
            var left = len
            while (left > 0) {
                if (have == plain.size) emit(false)
                val n = minOf(left, plain.size - have)
                System.arraycopy(b, from, plain, have, n)
                have += n
                from += n
                left -= n
            }
        }

        fun finish() {
            if (finished) return
            emit(true)
            finished = true
            plain.fill(0)
            out.flush()
        }

        override fun flush() = out.flush()

        override fun close() = out.close()
    }
}
