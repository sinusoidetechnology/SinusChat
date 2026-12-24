package pl.sinusoide.sinuschat.util

object KeyHistory {

    const val WINDOW_MS = 3600_000L
    private const val MAX = 6

    private fun parse(past: String?): List<Pair<String, Long>> =
        past.orEmpty().split(';').mapNotNull { e ->
            val at = e.substringAfterLast('@', "").toLongOrNull() ?: return@mapNotNull null
            e.substringBeforeLast('@').takeIf { it.isNotEmpty() }?.let { it to at }
        }

    fun isEcho(past: String?, key: String, now: Long): Boolean =
        parse(past).any { it.first == key && now - it.second in 0..WINDOW_MS }

    fun push(past: String?, replaced: String, now: Long): String =
        (parse(past).filter { it.first != replaced && now - it.second in 0..WINDOW_MS } + (replaced to now))
            .takeLast(MAX).joinToString(";") { "${it.first}@${it.second}" }
}
