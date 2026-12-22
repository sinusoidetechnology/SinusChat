package pl.sinusoide.sinuschat.link

import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

class LinkConnection(
    private val socket: Socket,
    val channel: LinkChannel,
    private val listener: Listener
) {
    interface Listener {
        fun onFrame(connection: LinkConnection, frame: LinkFrame)
        fun onClosed(connection: LinkConnection, error: Throwable?)
    }

    private val closed = AtomicBoolean(false)
    private val closing = AtomicBoolean(false)
    private val pingId = AtomicLong()
    private val pongs = LinkedBlockingQueue<Long>()
    @Volatile private var pinger: Thread? = null
    @Volatile private var reader: Thread? = null

    val peerKey: ByteArray get() = channel.peerKey
    val peerId: String get() = channel.peerId
    val isOpen: Boolean get() = !closed.get()
    val remoteAddress: String get() = socket.inetAddress?.hostAddress ?: ""

    fun start() {
        reader = thread(isDaemon = true, name = "link-read") { readLoop() }
        pinger = thread(isDaemon = true, name = "link-ping") { pingLoop() }
    }

    private fun readLoop() {
        var error: Throwable? = null
        try {
            while (true) {
                val frame = channel.read()
                if (closed.get()) {
                    if (frame is LinkFrame.Bye) break
                    continue
                }
                when (frame) {
                    null -> Unit
                    is LinkFrame.Ping -> pongs.offer(frame.id)
                    is LinkFrame.Pong -> Unit
                    else -> listener.onFrame(this, frame)
                }
            }
        } catch (e: Throwable) {
            error = e
        }
        finish(error)
    }

    private fun pingLoop() {
        try {
            var nextPing = System.nanoTime() + PING_NANOS
            while (!closed.get()) {
                val answer = pongs.poll(nextPing - System.nanoTime(), TimeUnit.NANOSECONDS)
                if (answer != null) {
                    if (!send(LinkFrame.Pong(answer))) break
                } else {
                    nextPing = System.nanoTime() + PING_NANOS
                    if (!send(LinkFrame.Ping(pingId.incrementAndGet()))) break
                }
            }
        } catch (_: InterruptedException) {
        }
    }

    fun send(frame: LinkFrame): Boolean {
        if (closing.get() || closed.get()) return false
        return try {
            channel.write(frame)
            true
        } catch (e: Exception) {
            finish(e)
            false
        }
    }

    fun close(reason: String? = null) {
        if (closed.get() || !closing.compareAndSet(false, true)) return
        val goodbye = reason?.let {
            thread(isDaemon = true, name = "link-bye") { runCatching { channel.write(LinkFrame.Bye(it)) } }
        }
        try {
            goodbye?.join(BYE_WAIT_MS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        finish(null, goodbye)
    }

    private fun finish(error: Throwable?, goodbye: Thread? = null) {
        if (!closed.compareAndSet(false, true)) return
        val listening = reader
        if (goodbye != null && listening != null) {
            thread(isDaemon = true, name = "link-linger") { linger(goodbye, listening) }
        } else {
            runCatching { socket.close() }
        }
        pinger?.interrupt()
        listener.onClosed(this, if (closing.get()) null else error)
    }

    private fun linger(goodbye: Thread, listening: Thread) {
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LINGER_MS)
        runCatching { goodbye.join(LINGER_MS) }
        if (!goodbye.isAlive) {
            runCatching { socket.shutdownOutput() }
            runCatching { listening.join(TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()).coerceAtLeast(1L)) }
        }
        runCatching { socket.close() }
    }

    private companion object {
        const val BYE_WAIT_MS = 1_000L
        const val LINGER_MS = 5_000L
        val PING_NANOS: Long = TimeUnit.MILLISECONDS.toNanos(LinkProtocol.PING_INTERVAL_MS)
    }
}
