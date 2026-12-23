package pl.sinusoide.sinuschat.link

object SiteLink {

    const val MAX = 500

    private val address = Regex("^(https?)://([^/?#]+)([/?#].*)?$", RegexOption.IGNORE_CASE)
    private val name = Regex("^[\\p{L}\\p{N}_]([\\p{L}\\p{N}_-]*[\\p{L}\\p{N}_])?$")

    fun normalize(raw: String): String? {
        val text = PlainText.line(raw).trim()
        if (text.isEmpty() || text.length > MAX || text.any { it.isWhitespace() }) return null
        val typed = text.contains("://")
        val m = address.find(if (typed) text else "https://$text") ?: return null
        val (scheme, authority, rest) = m.destructured
        if (authority.contains('@') || authority.contains('\\')) return null
        val host = authority.substringBefore(':').lowercase()
        if (authority.contains(':') && authority.substringAfter(':').toIntOrNull()?.takeIf { it in 1..65535 } == null) return null
        if (!hostLooksReal(host, typed)) return null
        val port = if (authority.contains(':')) ":" + authority.substringAfter(':') else ""
        return (scheme.lowercase() + "://" + host + port + rest).takeIf { it.length <= MAX }
    }

    private fun hostLooksReal(host: String, typed: Boolean): Boolean {
        val parts = host.split('.')
        if (host.length > 253 || parts.any { it.length > 63 || !name.matches(it) }) return false
        if (parts.size == 1) return typed
        if (parts.all { p -> p.all { it in '0'..'9' } }) return parts.size == 4 && parts.all { it.length <= 3 && it.toInt() <= 255 }
        return parts.last().length >= 2 && parts.last().any { it.isLetter() }
    }

    fun host(url: String): String = address.find(url)?.groupValues?.get(2)?.substringBefore(':').orEmpty()
}

internal object PlainText {

    private fun hidden(c: Char): Boolean = c.isISOControl() || c == '\u061C' || c == '\uFEFF' ||
        c in '\u200B'..'\u200F' || c in '\u2028'..'\u202E' || c in '\u2060'..'\u206F'

    fun line(text: String): String = text.filterNot(::hidden)

    fun words(text: String, max: Int): String =
        line(text.map { if (it.isWhitespace()) ' ' else it }.joinToString("")).trim().take(max).trim()
}
