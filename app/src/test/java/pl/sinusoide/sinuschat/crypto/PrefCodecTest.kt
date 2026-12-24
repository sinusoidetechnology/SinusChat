package pl.sinusoide.sinuschat.crypto

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

class PrefCodecTest {

    @Test
    fun roundTripKeepsEveryType() {
        val values = mapOf(
            "s" to "zażółć gęślą jaźń 繁體",
            "pusty" to "",
            "i" to -7,
            "l" to Long.MAX_VALUE,
            "f" to 1.5f,
            "b" to true,
            "set" to setOf("a", "b", ""),
            "" to "bez nazwy"
        )
        assertEquals(values, PrefCodec.decode(PrefCodec.encode(values)))
    }

    @Test
    fun longTextSurvives() {
        val values = mapOf("lista" to "x".repeat(300_000), "druga" to "ż".repeat(70_000))
        assertEquals(values, PrefCodec.decode(PrefCodec.encode(values)))
    }

    @Test
    fun emptyMapSurvives() {
        assertTrue(PrefCodec.decode(PrefCodec.encode(emptyMap())).isEmpty())
    }

    @Test
    fun unsupportedValuesAreSkipped() {
        val out = PrefCodec.decode(PrefCodec.encode(mapOf("ok" to "1", "zle" to null, "lista" to listOf("a"))))
        assertEquals(mapOf("ok" to "1"), out)
    }

    @Test
    fun sizeDoesNotFollowContent() {
        assertEquals(PrefCodec.encode(mapOf("a" to "b")).size, PrefCodec.encode(mapOf("a" to "b".repeat(500))).size)
        assertEquals(1024, PrefCodec.padded(1))
        assertEquals(1024, PrefCodec.padded(1024))
        assertEquals(2048, PrefCodec.padded(1025))
        assertEquals(24 * 1024, PrefCodec.padded(16 * 1024 + 1))
        assertEquals(320 * 1024, PrefCodec.padded(256 * 1024 + 1))
    }

    @Test
    fun brokenDataIsRefused() {
        val good = PrefCodec.encode(mapOf("a" to "b"))
        for (bad in listOf(byteArrayOf(), byteArrayOf(9), good.copyOf(6), good.copyOf().also { it[1] = 0x7f })) {
            try {
                PrefCodec.decode(bad)
                fail("Przyjęto uszkodzone dane")
            } catch (_: IOException) {}
        }
        assertFalse(good.isEmpty())
    }
}
