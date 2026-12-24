package pl.sinusoide.sinuschat.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object BackgroundBlock {

    private const val PREFS = "sinuschat_bg_block"
    private const val K_AT = "blocked_at"
    private const val K_ASKED = "asked_at"
    private const val ASK_EVERY_MS = 3 * 24 * 3600_000L
    private const val RECENT_MS = 3 * 24 * 3600_000L

    private fun prefs(c: Context) = c.sealedPrefs(PREFS)

    fun note(c: Context) {
        prefs(c).edit().putLong(K_AT, System.currentTimeMillis()).apply()
    }

    fun recent(c: Context): Boolean =
        System.currentTimeMillis() - prefs(c).getLong(K_AT, 0L) < RECENT_MS

    fun shouldAsk(c: Context): Boolean {
        val p = prefs(c)
        val at = p.getLong(K_AT, 0L)
        val asked = p.getLong(K_ASKED, 0L)
        return at > asked && System.currentTimeMillis() - asked > ASK_EVERY_MS
    }

    fun asked(c: Context) {
        prefs(c).edit().putLong(K_ASKED, System.currentTimeMillis()).apply()
    }

    fun openSettings(c: Context) {
        try {
            c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (_: Exception) {}
    }
}
