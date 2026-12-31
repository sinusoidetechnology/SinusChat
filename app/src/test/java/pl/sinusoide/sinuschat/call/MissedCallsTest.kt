package pl.sinusoide.sinuschat.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MissedCallsTest {

    private val sentAt = 1_800_000_000_000L

    private fun notice(lasted: Long = 30_000, offset: Long = 0) = MissedCalls.notice("c", "f", false, sentAt, lasted, offset)

    @Test
    fun callIsPlacedWhenItReallyHappened() {
        val n = notice()
        assertEquals(sentAt - 30_000, n.startedAt)
        assertEquals(sentAt, n.endedAt)
    }

    @Test
    fun phoneClockDifferenceIsTakenIntoAccount() {
        val n = notice(offset = 60_000)
        assertEquals(sentAt - 60_000, n.endedAt)
        assertEquals(sentAt - 90_000, n.startedAt)
    }

    @Test
    fun absurdLengthIsCut() {
        assertEquals(sentAt - CallSignal.MISSED_MAX_MS, notice(lasted = Long.MAX_VALUE).startedAt)
        assertEquals(sentAt, notice(lasted = -5).startedAt)
    }

    @Test
    fun callThatRangHereIsNotReportedTwice() {
        val n = notice()
        assertTrue(MissedCalls.sameCall(n, sentAt - 29_000))
        assertTrue(MissedCalls.sameCall(n, sentAt + 2_000))
    }

    @Test
    fun otherCallsAreNotMistakenForThisOne() {
        val n = notice()
        assertFalse(MissedCalls.sameCall(n, sentAt - 5 * 60_000))
        assertFalse(MissedCalls.sameCall(n, sentAt + 60_000))
    }
}
