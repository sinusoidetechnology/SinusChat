package pl.sinusoide.sinuschat.messenger

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.locks.ReentrantLock

object SendLane {

    enum class Push { SENT, WAIT, SKIP }

    @PublishedApi internal val lanes = ConcurrentHashMap<String, ReentrantLock>()

    inline fun <T> hold(conversationId: String, block: () -> T): T {
        val lane = lanes.getOrPut(conversationId) { ReentrantLock(true) }
        lane.lock()
        try { return block() } finally { lane.unlock() }
    }

    inline fun tryHold(conversationId: String, block: () -> Unit): Boolean {
        val lane = lanes.getOrPut(conversationId) { ReentrantLock(true) }
        if (!lane.tryLock()) return false
        try { block() } finally { lane.unlock() }
        return true
    }

    fun <M> before(waiting: List<M>, id: String, at: Long, idOf: (M) -> String, timeOf: (M) -> Long): List<M> {
        val place = waiting.indexOfFirst { idOf(it) == id }
        return if (place >= 0) waiting.subList(0, place) else waiting.filter { timeOf(it) < at }
    }

    fun <M> drain(queue: List<M>, push: (M) -> Push): Boolean {
        for (m in queue) if (push(m) == Push.WAIT) return false
        return true
    }
}
