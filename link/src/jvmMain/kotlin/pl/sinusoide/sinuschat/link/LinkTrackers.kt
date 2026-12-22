package pl.sinusoide.sinuschat.link

import java.net.URI

object LinkTrackers {

    private val URL = Regex("""https?://[^\s<>"'`]+""", RegexOption.IGNORE_CASE)
    private val TRAIL = charArrayOf('.', ',', ';', ':', '!', '?', ')', ']', '}', '\'', '"')

    private val GLOBAL = setOf(
        "fbclid", "gclid", "gclsrc", "dclid", "gbraid", "wbraid", "msclkid", "yclid", "twclid", "ttclid",
        "li_fat_id", "mc_cid", "mc_eid", "igshid", "igsh", "mibextid", "_hsenc", "_hsmi", "__hssc", "__hstc",
        "__hsfp", "hsctatracking", "vero_id", "vero_conv", "oly_anon_id", "oly_enc_id", "rb_clickid", "s_cid",
        "ncid", "ocid", "sr_share", "srsltid", "_branch_match_id", "_branch_referrer", "wickedid", "epik",
        "ref_src", "ref_url", "share_id", "sharer_id", "mkt_tok", "trk", "trackingid", "_ga", "_gl", "spm", "scm"
    )
    private val GLOBAL_PREFIX = listOf("utm_", "pk_", "mtm_", "hsa_", "ga_", "oly_", "__s")

    private val PER_HOST: List<Pair<(String) -> Boolean, Set<String>>> = listOf(
        { h: String -> h.endsWith("youtube.com") || h == "youtu.be" || h.endsWith("music.youtube.com") } to
            setOf("si", "feature", "pp", "ab_channel", "embeds_referring_euri", "embeds_referring_origin", "source_ve_path"),
        { h: String -> h.endsWith("spotify.com") || h == "spotify.link" } to setOf("si", "context", "nd", "dlsi", "utm_source"),
        { h: String -> h == "x.com" || h.endsWith(".x.com") || h.endsWith("twitter.com") } to setOf("s", "t", "ref", "src"),
        { h: String -> h.endsWith("instagram.com") } to setOf("igsh", "igshid", "img_index", "hl"),
        { h: String -> h.endsWith("facebook.com") || h == "fb.watch" } to setOf("mibextid", "rdid", "share_url", "sfnsn", "ref", "app"),
        { h: String -> h.endsWith("reddit.com") } to setOf("share_id", "context", "rdt", "utm_name", "ref", "ref_source"),
        { h: String -> h.endsWith("linkedin.com") } to setOf("trk", "trackingId", "lipi", "midToken", "midSig", "rcm"),
        { h: String -> h.endsWith("aliexpress.com") || h.endsWith("aliexpress.us") } to setOf("spm", "scm", "pvid", "algo_pvid", "aff_platform", "aff_trace_key", "sk", "aff_fcid", "terminal_id", "afSmartRedirect", "gatewayAdapt", "_randl_shipto", "src", "pdp_npi", "pdp_ext_f", "utparam-url"),
        { h: String -> h.contains("amazon.") } to setOf("ref", "ref_", "pd_rd_w", "pd_rd_r", "pd_rd_wg", "pd_rd_i", "pf_rd_p", "pf_rd_r", "psc", "content-id", "linkCode", "tag", "linkId", "creativeASIN", "sprefix", "crid", "qid", "sr", "dib", "dib_tag"),
        { h: String -> h.endsWith("allegro.pl") } to setOf("reco_id", "sid", "bi_s", "bi_m", "bi_c", "bi_term", "snapshot")
    )

    private fun isTikTok(h: String) = h == "tiktok.com" || h.endsWith(".tiktok.com")
    private fun isShortTikTok(h: String, path: String) =
        h == "vm.tiktok.com" || h == "vt.tiktok.com" || (isTikTok(h) && path.startsWith("/t/"))

    fun urls(text: String): List<String> = URL.findAll(text).map { it.value.trimEnd(*TRAIL) }.filter { it.length > 10 }.toList()

    fun isShort(url: String): Boolean {
        val uri = parse(url) ?: return false
        return isShortTikTok(uri.host.orEmpty().lowercase(), uri.rawPath.orEmpty())
    }

    fun needsNetwork(text: String): Boolean = urls(text).any { isShort(it) }

    fun acceptRedirect(location: String?): String? {
        val target = location?.let { parse(it) } ?: return null
        val h = target.host.orEmpty().lowercase()
        return if (target.scheme != "https" || !isTikTok(h) || isShortTikTok(h, target.rawPath.orEmpty())) null else location
    }

    fun cleanUrl(url: String): String {
        val uri = parse(url) ?: return url
        val host = uri.host?.lowercase() ?: return url
        val query = uri.rawQuery
        if (query.isNullOrEmpty()) return url
        val keep: List<String> = if (isTikTok(host)) emptyList() else {
            val extra = PER_HOST.filter { it.first(host) }.flatMap { it.second }.map { it.lowercase() }.toSet()
            query.split('&').filter { part ->
                if (part.isEmpty()) return@filter false
                val key = runCatching { java.net.URLDecoder.decode(part.substringBefore('='), "UTF-8") }
                    .getOrDefault(part.substringBefore('=')).lowercase()
                key !in GLOBAL && key !in extra && GLOBAL_PREFIX.none { key.startsWith(it) }
            }
        }
        val base = url.substringBefore('?')
        val fragment = url.substringAfter('#', "").let { if (it.isEmpty()) "" else "#$it" }
        val cleanFragment = if (fragment.contains("utm_", true) || fragment.startsWith("#:~:")) "" else fragment
        return if (keep.isEmpty()) base + cleanFragment else base + "?" + keep.joinToString("&") + cleanFragment
    }

    fun clean(text: String, resolve: ((String) -> String?)? = null): String {
        var out = text
        for (u in urls(text).distinct()) {
            val resolved = if (resolve != null && isShort(u)) resolve(u) else null
            val cleaned = cleanUrl(resolved ?: u)
            if (cleaned != u) out = out.replace(u, cleaned)
        }
        return out
    }

    private fun parse(u: String): URI? = try { URI(u) } catch (_: Exception) { null }
}
