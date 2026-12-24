package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KeyChangeOnceTest {

    private val t = 1_800_000_000_000L

    @Test
    fun oldKeyComingBackIsNotASecondChange() {
        var past: String? = null
        assertFalse(KeyHistory.isEcho(past, "new/+=", t))
        past = KeyHistory.push(past, "old/+=", t)
        assertTrue(KeyHistory.isEcho(past, "old/+=", t + 500))
        past = KeyHistory.push(past, "new/+=", t + 500)
        assertTrue(KeyHistory.isEcho(past, "new/+=", t + 900))
        assertFalse(KeyHistory.isEcho(past, "third", t + 900))
    }

    @Test
    fun laterReturnIsAnnounced() {
        val past = KeyHistory.push(null, "old", t)
        assertFalse(KeyHistory.isEcho(past, "old", t + KeyHistory.WINDOW_MS + 1))
        assertFalse(KeyHistory.isEcho(past, "old", t - 1))
    }

    @Test
    fun secondCopyOfResentMessageIsRecognised() {
        val waiting = "owner|$t"
        assertEquals(ResendRequests.Taken.FIRST, ResendRequests.judge(waiting, "owner"))
        val done = ResendRequests.done("owner", t)
        assertEquals(ResendRequests.Taken.REPEAT, ResendRequests.judge(done, "owner"))
        assertEquals(ResendRequests.Taken.UNKNOWN, ResendRequests.judge(done, "stranger"))
        assertEquals(ResendRequests.Taken.UNKNOWN, ResendRequests.judge(null, "owner"))
        assertEquals(t, ResendRequests.stampOf(waiting))
        assertEquals(t, ResendRequests.stampOf(done))
    }
}
