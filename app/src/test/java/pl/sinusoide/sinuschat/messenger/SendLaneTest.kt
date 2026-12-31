package pl.sinusoide.sinuschat.messenger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import pl.sinusoide.sinuschat.messenger.SendLane.Push
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class SendLaneTest {

    private class Msg(val id: String, val at: Long)

    private val long = Msg("long", 10)
    private val short = Msg("short", 20)

    private fun before(waiting: List<Msg>, m: Msg) = SendLane.before(waiting, m.id, m.at, { it.id }, { it.at }).map { it.id }

    @Test
    fun secondMessageWaitsForTheFirst() {
        val sent = mutableListOf<String>()
        val done = SendLane.drain(listOf(long, short)) { sent += it.id; Push.WAIT }
        assertFalse(done)
        assertEquals(listOf("long"), sent)
    }

    @Test
    fun refusedMessageDoesNotHoldTheRest() {
        val sent = mutableListOf<String>()
        val done = SendLane.drain(listOf(long, short)) {
            if (it === long) Push.SKIP else { sent += it.id; Push.SENT }
        }
        assertTrue(done)
        assertEquals(listOf("short"), sent)
    }

    @Test
    fun earlierWaitingMessagesGoFirst() {
        assertEquals(listOf("long"), before(listOf(long, short), short))
        assertEquals(emptyList<String>(), before(listOf(long, short), long))
        assertEquals(listOf("long"), before(listOf(long), short))
    }

    @Test
    fun messagesFromTheSameMillisecondKeepTheirPlace() {
        val a = Msg("a", 5)
        val b = Msg("b", 5)
        assertEquals(listOf("a"), before(listOf(a, b), b))
        assertEquals(emptyList<String>(), before(listOf(a, b), a))
    }

    @Test
    fun oneChatSendsOneAtATimeAndOthersAreFree() {
        val order = Collections.synchronizedList(mutableListOf<String>())
        val inside = CountDownLatch(1)
        val free = CountDownLatch(1)
        val first = thread { SendLane.hold("a") { inside.countDown(); free.await(5, TimeUnit.SECONDS); order += "first" } }
        assertTrue(inside.await(5, TimeUnit.SECONDS))
        assertFalse(SendLane.tryHold("a") { order += "retry" })
        assertTrue(SendLane.tryHold("b") { order += "other" })
        val second = thread { SendLane.hold("a") { order += "second" } }
        free.countDown()
        first.join(5_000)
        second.join(5_000)
        assertEquals(listOf("other", "first", "second"), order)
    }
}
