package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyGateTest {

    private val dsa = ByteArray(32) { 1 }

    @Test
    fun onlyTheVerifiedKeyPasses() {
        val stored = SecurityUtils.safetyKey("AAAA", dsa)
        assertTrue(KeyGate.confirmed(stored, SecurityUtils.safetyKey("AAAA", dsa)))
        assertFalse(KeyGate.confirmed(stored, SecurityUtils.safetyKey("BBBB", dsa)))
        assertFalse(KeyGate.confirmed(stored, SecurityUtils.safetyKey("AAAA", ByteArray(32) { 2 })))
    }

    @Test
    fun missingKeyNeverPasses() {
        assertFalse(KeyGate.confirmed(null, null))
        assertFalse(KeyGate.confirmed("", ""))
        assertFalse(KeyGate.confirmed("a", null))
        assertFalse(KeyGate.confirmed(null, "a"))
    }

    @Test
    fun heldRequestsAreMergedAndLimited() {
        assertEquals("a\nb\nc", SecurityUtils.mergeHeld("a\nb", listOf("b", "c", "")))
        assertEquals(200, SecurityUtils.mergeHeld(null, (0 until 500).map { "$it" }).split("\n").size)
    }
}
