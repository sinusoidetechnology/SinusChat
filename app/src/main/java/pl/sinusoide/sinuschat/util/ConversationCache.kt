package pl.sinusoide.sinuschat.util

import android.content.Context
import org.json.JSONArray
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object ConversationCache {

    private const val PREFS = "sinuschat_conv_cache"
    private const val KEY = "last_conversations"

    fun save(context: Context, arr: JSONArray) {
        try {
            val shown = pl.sinusoide.sinuschat.decoy.Decoy.filter(context, arr) ?: arr
            context.sealedPrefs(PREFS)
                .edit().putString(KEY, shown.toString()).apply()
            ShareTargets.request(context)
        } catch (_: Exception) {}
    }

    fun load(context: Context): JSONArray? = Notes.inList(context, stored(context))

    private fun stored(context: Context): JSONArray? = try {
        context.sealedPrefs(PREFS)
            .getString(KEY, null)
            ?.let { pl.sinusoide.sinuschat.decoy.Decoy.filter(context, JSONArray(it)) }
    } catch (_: Exception) { null }

    fun clear(context: Context) {
        context.sealedPrefs(PREFS).edit().remove(KEY).apply()
        ShareTargets.clear(context)
    }

    fun remove(context: Context, conversationId: String) {
        try {
            val arr = load(context) ?: return
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("id") != conversationId) out.put(o)
            }
            save(context, out)
        } catch (_: Exception) {}
    }
}
