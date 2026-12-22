package pl.sinusoide.sinuschat.util

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

object LastPreviews {

    class Row(val text: String, val vanished: Boolean, val until: Long?)

    private const val OLD_FILE = "sinuschat_last_msg_cache"
    private val rows = ConcurrentHashMap<String, Row>()

    fun get(conv: String): Row? = rows[conv]?.takeIf { it.until == null || it.until > System.currentTimeMillis() }

    fun put(conv: String, text: String, vanished: Boolean, until: Long?) {
        rows[conv] = Row(text, vanished, until)
    }

    fun clear() = rows.clear()

    fun dropOldFile(ctx: Context) {
        try {
            val dir = java.io.File(ctx.applicationInfo.dataDir, "shared_prefs")
            if (java.io.File(dir, "$OLD_FILE.xml").exists()) ctx.deleteSharedPreferences(OLD_FILE)
        } catch (_: Exception) {}
    }
}
