package pl.sinusoide.sinuschat.link

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class LinkConnectionTest {

    private class Pair(val pcSocket: Socket, val pc: LinkChannel, val phoneSocket: Socket, val phone: LinkChannel)

    private fun pair(): Pair {
        val token = LinkCrypto.randomBytes(LinkHandshake.PSK_BYTES)
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { server ->
            val accepted = AtomicReference<kotlin.Pair<Socket, LinkChannel>>()
            val t = thread {
                val s = server.accept()
                accepted.set(s to LinkHandshake.accept(s, LinkIdentity.generate(), { listOf(token) }) { _, _ -> LinkAuthorization.Accept(token) })
            }
            val pcSocket = Socket(server.inetAddress, server.localPort)
            val pc = LinkHandshake.connect(pcSocket, LinkIdentity.generate(), LinkMode.Pair(token))
            t.join(5_000)
            val (s, c) = accepted.get()
            return Pair(pcSocket, pc, s, c)
        }
    }

    private class Recorder(private val delayMs: Long = 0) : LinkConnection.Listener {
        val closed = CountDownLatch(1)
        val bye = AtomicReference<String>()
        val byeSeen = CountDownLatch(1)
        override fun onFrame(connection: LinkConnection, frame: LinkFrame) {
            if (delayMs > 0) Thread.sleep(delayMs)
            if (frame is LinkFrame.Bye) { bye.set(frame.reason); byeSeen.countDown() }
        }
        override fun onClosed(connection: LinkConnection, error: Throwable?) = closed.countDown()
    }

    @Test
    fun closeReturnsWhenPeerStoppedReading() {
        val p = pair()
        val events = Recorder()
        val conn = LinkConnection(p.phoneSocket, p.phone, events)
        val big = LinkFrame.Hello("x".repeat(1_000_000), "t")
        val writer = thread(isDaemon = true) { while (conn.send(big)) Unit }
        Thread.sleep(800)
        assertTrue(writer.isAlive)
        val start = System.nanoTime()
        val closer = thread(isDaemon = true) { conn.close(LinkFrame.BYE_PAUSED) }
        closer.join(5_000)
        assertFalse(closer.isAlive)
        assertTrue(TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start) < 3_000)
        assertFalse(conn.isOpen)
        assertTrue(events.closed.await(1, TimeUnit.SECONDS))
        p.pcSocket.close()
    }

    @Test
    fun goodbyeStillReachesHealthyPeer() {
        val p = pair()
        val pcEvents = Recorder()
        val pc = LinkConnection(p.pcSocket, p.pc, pcEvents).also { it.start() }
        val phone = LinkConnection(p.phoneSocket, p.phone, Recorder()).also { it.start() }
        phone.close(LinkFrame.BYE_PAUSED)
        assertTrue(pcEvents.byeSeen.await(3, TimeUnit.SECONDS))
        assertEquals(LinkFrame.BYE_PAUSED, pcEvents.bye.get())
        pc.close()
    }

    @Test
    fun goodbyeReachesBusyPeer() {
        repeat(5) {
            val p = pair()
            val pcEvents = Recorder(delayMs = 40)
            val pc = LinkConnection(p.pcSocket, p.pc, pcEvents).also { it.start() }
            val phone = LinkConnection(p.phoneSocket, p.phone, Recorder()).also { it.start() }
            val chatter = thread(isDaemon = true) { while (pc.send(LinkFrame.Hello("x".repeat(400), "t"))) Thread.sleep(2) }
            repeat(5) { phone.send(LinkFrame.Hello("phone", "t")) }
            phone.close(LinkFrame.BYE_PAUSED)
            assertFalse(phone.isOpen)
            assertTrue(pcEvents.byeSeen.await(3, TimeUnit.SECONDS))
            assertEquals(LinkFrame.BYE_PAUSED, pcEvents.bye.get())
            pc.close()
            chatter.join(3_000)
        }
    }

    @Test
    fun goodbyeWaitsForSlowPeer() {
        val p = pair()
        val pcEvents = Recorder()
        val pc = LinkConnection(p.pcSocket, p.pc, pcEvents)
        val phone = LinkConnection(p.phoneSocket, p.phone, Recorder()).also { it.start() }
        val big = LinkFrame.Hello("x".repeat(1_000_000), "t")
        val writer = thread(isDaemon = true) { while (phone.send(big)) Unit }
        Thread.sleep(500)
        assertTrue(writer.isAlive)
        phone.close(LinkFrame.BYE_PAUSED)
        assertFalse(phone.isOpen)
        Thread.sleep(300)
        pc.start()
        assertTrue(pcEvents.byeSeen.await(5, TimeUnit.SECONDS))
        assertEquals(LinkFrame.BYE_PAUSED, pcEvents.bye.get())
        pc.close()
    }

    @Test
    fun socketClosesWhenPeerNeverReads() {
        val p = pair()
        val phone = LinkConnection(p.phoneSocket, p.phone, Recorder()).also { it.start() }
        val big = LinkFrame.Hello("x".repeat(1_000_000), "t")
        val writer = thread(isDaemon = true) { while (phone.send(big)) Unit }
        Thread.sleep(500)
        assertTrue(writer.isAlive)
        phone.close(LinkFrame.BYE_PAUSED)
        assertFalse(phone.isOpen)
        writer.join(8_000)
        assertFalse(writer.isAlive)
        assertTrue(p.phoneSocket.isClosed)
        p.pcSocket.close()
    }

    @Test
    fun staysOpenWhilePeersPing() {
        val p = pair()
        val pc = LinkConnection(p.pcSocket, p.pc, Recorder()).also { it.start() }
        val phone = LinkConnection(p.phoneSocket, p.phone, Recorder()).also { it.start() }
        Thread.sleep(LinkProtocol.READ_TIMEOUT_MS + 3_000L)
        assertTrue(pc.isOpen)
        assertTrue(phone.isOpen)
        pc.close()
        phone.close()
    }
}
