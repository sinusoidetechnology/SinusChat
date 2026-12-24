package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import kotlin.random.Random

class FileCompressionTest {

    private fun temp(name: String) = File.createTempFile("sc_$name", ".bin").apply { deleteOnExit() }

    @Test
    fun pakujeIRozpakowujeTenSamPlik() {
        val text = buildString { repeat(20_000) { append("linia logu numer ").append(it).append('\n') } }.toByteArray()
        val packed = temp("packed")
        assertTrue(packed.outputStream().use { FileCompression.pack(ByteArrayInputStream(text), it, limit = text.size.toLong()) })
        assertTrue(packed.length() < text.size / 4)
        assertTrue(FileCompression.isPacked(packed.inputStream()))
        val back = java.io.ByteArrayOutputStream()
        assertTrue(FileCompression.unpack(packed.inputStream(), back))
        assertArrayEquals(text, back.toByteArray())
    }

    @Test
    fun nieRozpakowujePonadLimit() {
        val packed = temp("bomb")
        assertTrue(packed.outputStream().use { FileCompression.pack(ByteArrayInputStream(ByteArray(5_000_000)), it, limit = 5_000_000) })
        val back = java.io.ByteArrayOutputStream()
        assertFalse(FileCompression.unpack(packed.inputStream(), back, limit = 1_000_000))
        assertTrue(back.size() <= 1_000_000)
    }

    @Test
    fun przerwanePakowanieNieUdajeCalosci() {
        val packed = temp("stop")
        assertFalse(packed.outputStream().use { FileCompression.pack(ByteArrayInputStream(ByteArray(900_000)), it, limit = 900_000, isCancelled = { true }) })
    }

    @Test
    fun przerywaGdyPoKompresjiZaDuzy() {
        val noise = Random(5).nextBytes(400_000)
        val packed = temp("noise")
        assertFalse(packed.outputStream().use { FileCompression.pack(ByteArrayInputStream(noise), it, limit = 200_000) })
    }

    @Test
    fun zwyklyPlikNieJestSpakowany() {
        val plain = temp("plain").apply { writeBytes("zwykły dokument".toByteArray()) }
        assertFalse(FileCompression.isPacked(plain.inputStream()))
        val tiny = temp("tiny").apply { writeBytes(byteArrayOf(1, 2)) }
        assertFalse(FileCompression.isPacked(tiny.inputStream()))
    }

    @Test
    fun zwyklyZipZostajeZipem() {
        val zip = temp("zip").apply {
            java.util.zip.ZipOutputStream(outputStream()).use { z ->
                z.putNextEntry(java.util.zip.ZipEntry("a.txt"))
                z.write("treść".toByteArray())
                z.closeEntry()
            }
        }
        assertFalse(FileCompression.isPacked(zip.inputStream()))
    }
}
