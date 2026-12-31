package pl.sinusoide.sinuschat.util

import android.content.Context
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object ExperimentalFeatures {
    private const val PREFS = "sinuschat_experimental"
    private const val KEY_AI = "ai_mode"
    private const val KEY_PIP = "call_pip"
    private const val KEY_BUBBLES = "chat_bubbles"
    private const val KEY_NOTES = "own_notes"
    private const val KEY_NOTES_AT = "own_notes_at"

    private fun prefs(context: Context) =
        context.sealedPrefs(PREFS)

    fun isAiEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AI, false)

    fun setAiEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AI, enabled).commit()
    }

    fun isPipEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_PIP, false)

    fun setPipEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_PIP, enabled).apply()
    }

    fun isBubblesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_BUBBLES, false)

    fun setBubblesEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_BUBBLES, enabled).apply()
    }

    fun isNotesEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_NOTES, false)

    fun notesSince(context: Context): Long =
        prefs(context).getLong(KEY_NOTES_AT, 0L)

    fun setNotesEnabled(context: Context, enabled: Boolean) {
        val edit = prefs(context).edit().putBoolean(KEY_NOTES, enabled)
        if (enabled) edit.putLong(KEY_NOTES_AT, System.currentTimeMillis())
        edit.commit()
    }

    fun isPipSupported(context: Context): Boolean =
        android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O &&
            context.packageManager.hasSystemFeature(android.content.pm.PackageManager.FEATURE_PICTURE_IN_PICTURE)

    fun downloadedModelFiles(context: Context): List<java.io.File> =
        pl.sinusoide.sinuschat.SiniaOfflineFragment.MODELS
            .map { java.io.File(context.filesDir, it.filename) }
            .filter { it.isFile }

    fun downloadedModelsBytes(context: Context): Long =
        downloadedModelFiles(context).sumOf { it.length() }

    fun deleteDownloadedModels(context: Context): Long {
        val cutoff = System.currentTimeMillis() - 2 * 60_000L
        var freed = 0L
        for (f in downloadedModelFiles(context)) {
            if (f.lastModified() > cutoff) continue
            val len = f.length()
            if (f.delete()) freed += len
        }
        return freed
    }
}
