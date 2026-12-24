package pl.sinusoide.sinuschat.crypto

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.Random

class SealedFileTest {

    @get:Rule val tmp = TemporaryFolder()

    private val base = ByteArray(32) { it.toByte() }
    private val id = ByteArray(SealedFile.KEY_ID) { (it * 3).toByte() }

    private fun seal(data: ByteArray, step: Int = 7001): File {
        val f = tmp.newFile()
        SealedFile.Writer(f.outputStream(), base, SealedFile.CHAT, id).use { w ->
            var at = 0
            while (at < data.size) {
                val n = minOf(step, data.size - at)
                w.write(data, at, n)
                at += n
            }
            w.finish()
        }
        return f
    }

    private fun data(size: Int) = ByteArray(size).also { Random(size.toLong()).nextBytes(it) }

    private fun refuses(f: File, key: ByteArray = base) {
        try {
            SealedFile.Input(SealedFile.Reader(f, key)).use { it.readBytes() }
            fail("Przyjęto uszkodzony plik")
        } catch (_: IOException) {}
    }

    @Test
    fun everySizeComesBack() {
        for (size in listOf(0, 1, 15, 65535, 65536, 65537, 131072, 200_001, 1_000_000)) {
            val d = data(size)
            val f = seal(d)
            assertTrue(SealedFile.isSealed(f))
            assertEquals(size.toLong(), SealedFile.plainLength(f))
            assertArrayEquals(d, SealedFile.Input(SealedFile.Reader(f, base)).use { it.readBytes() })
        }
    }

    @Test
    fun randomAccessMatches() {
        val d = data(300_000)
        val rnd = Random(4)
        SealedFile.Reader(seal(d), base).use { r ->
            repeat(400) {
                val from = rnd.nextInt(d.size)
                val want = 1 + rnd.nextInt(90_000)
                val buf = ByteArray(want + 3)
                val n = r.read(from.toLong(), buf, 3, want)
                assertEquals(minOf(want, d.size - from), n)
                assertArrayEquals(d.copyOfRange(from, from + n), buf.copyOfRange(3, 3 + n))
            }
            assertEquals(-1, r.read(d.size.toLong(), ByteArray(1), 0, 1))
        }
    }

    @Test
    fun streamSkipsAndRewinds() {
        val d = data(150_000)
        SealedFile.Input(SealedFile.Reader(seal(d), base)).use { s ->
            assertEquals(d.size, s.available())
            assertEquals(70_000L, s.skip(70_000))
            s.mark(0)
            assertEquals(d[70_000].toInt() and 0xff, s.read())
            s.reset()
            assertArrayEquals(d.copyOfRange(70_000, d.size), s.readBytes())
            assertEquals(-1, s.read())
        }
    }

    @Test
    fun contentIsNotVisible() {
        val text = "SinusChat ".repeat(20_000).toByteArray()
        val raw = seal(text).readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(raw.contains("SinusChat"))
    }

    @Test
    fun changedOrShortenedFilesAreRefused() {
        val d = data(200_000)
        val good = seal(d).readBytes()
        for (at in listOf(5, 10, 30, 41, 70_000, good.size - 1)) {
            val f = tmp.newFile()
            f.writeBytes(good.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() })
            refuses(f)
        }
        val chunk = 65536 + 16
        for (size in listOf(SealedFile.HEADER, SealedFile.HEADER + 8, SealedFile.HEADER + chunk, SealedFile.HEADER + 2 * chunk, good.size - 1)) {
            val f = tmp.newFile()
            f.writeBytes(good.copyOf(size))
            refuses(f)
        }
        val swapped = good.copyOf()
        System.arraycopy(good, SealedFile.HEADER, swapped, SealedFile.HEADER + chunk, chunk)
        System.arraycopy(good, SealedFile.HEADER + chunk, swapped, SealedFile.HEADER, chunk)
        refuses(tmp.newFile().also { it.writeBytes(swapped) })
        refuses(tmp.newFile().also { it.writeBytes(good) }, ByteArray(32))
    }

    @Test
    fun unfinishedWriteIsRefused() {
        val f = tmp.newFile()
        SealedFile.Writer(f.outputStream(), base, SealedFile.CHAT, id).use { it.write(data(100_000)) }
        refuses(f)
    }

    @Test
    fun ordinaryFilesAreNotSealed() {
        val f = tmp.newFile()
        assertNull(SealedFile.header(f))
        f.writeBytes(data(500))
        assertFalse(SealedFile.isSealed(f))
        assertEquals(500L, SealedFile.plainLength(f))
    }

    @Test
    fun sameContentLooksDifferent() {
        val d = data(1000)
        assertFalse(seal(d).readBytes().contentEquals(seal(d).readBytes()))
    }
}
