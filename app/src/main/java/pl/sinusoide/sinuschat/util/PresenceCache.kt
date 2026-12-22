package pl.sinusoide.sinuschat.util

object PresenceCache {

    private const val FRESH_MS = 5L * 60 * 1000

    private class Entry(val online: Boolean, val at: Long)

    private val map = java.util.concurrent.ConcurrentHashMap<String, Entry>()

    fun put(hash: String, online: Boolean) {
        if (hash.isEmpty()) return
        map[hash] = Entry(online, System.currentTimeMillis())
    }

    fun activeAmong(hashes: Collection<String>): Int {
        val now = System.currentTimeMillis()
        return hashes.count { h -> map[h]?.let { it.online && now - it.at < FRESH_MS } == true }
    }
}
