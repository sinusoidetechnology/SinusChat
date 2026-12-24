package pl.sinusoide.sinuschat.util

import android.content.Context
import okhttp3.Request
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.link.LinkTrackers
import pl.sinusoide.sinuschat.network.ApiClient
import java.util.concurrent.TimeUnit

object LinkCleaner {

    private const val PREFS = "sinuschat_link_cleaner"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_REMEMBER = "remember_yes"

    fun isEnabled(ctx: Context) = prefs(ctx).getBoolean(KEY_ENABLED, true)
    fun setEnabled(ctx: Context, on: Boolean) {
        val ed = prefs(ctx).edit().putBoolean(KEY_ENABLED, on)
        if (!on) ed.remove(KEY_REMEMBER)
        ed.apply()
    }
    fun remembersYes(ctx: Context) = prefs(ctx).getBoolean(KEY_REMEMBER, false)
    fun rememberYes(ctx: Context) { prefs(ctx).edit().putBoolean(KEY_REMEMBER, true).apply() }

    private fun prefs(ctx: Context) = ctx.sealedPrefs(PREFS)

    fun urls(text: String): List<String> = LinkTrackers.urls(text)

    fun needsNetwork(text: String): Boolean = LinkTrackers.needsNetwork(text)

    fun cleanUrl(url: String): String = LinkTrackers.cleanUrl(url)

    fun resolveShort(ctx: Context, url: String): String? {
        if (!LinkTrackers.isShort(url)) return null
        return try {
            val client = ApiClient.httpClient(ctx).newBuilder()
                .followRedirects(false).followSslRedirects(false)
                .callTimeout(if (PrivacySettings.isTorEnabled(ctx)) 30 else 8, TimeUnit.SECONDS)
                .build()
            val req = Request.Builder().url(url).head().header("User-Agent", "Mozilla/5.0").build()
            client.newCall(req).execute().use { resp -> LinkTrackers.acceptRedirect(resp.header("Location")) }
        } catch (_: Exception) { null }
    }

    fun clean(ctx: Context?, text: String, network: Boolean): String =
        LinkTrackers.clean(text, if (network && ctx != null) { u -> resolveShort(ctx, u) } else null)
}
