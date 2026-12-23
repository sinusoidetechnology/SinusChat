package pl.sinusoide.sinuschat.util

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.FileProvider
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.bt.BtStore
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.GroupMeta
import pl.sinusoide.sinuschat.decoy.Decoy
import pl.sinusoide.sinuschat.messenger.GroupRepository
import pl.sinusoide.sinuschat.setup.SetupActivity
import java.io.File
import java.util.UUID

object ShareTargets {

    private const val TAG = "ShareTargets"
    private const val CATEGORY = "pl.sinusoide.sinuschat.category.SHARE_CHAT"
    private const val PREFS = "sinuschat_share_targets"
    private const val K_SIG = "signature"
    private const val K_IDS = "ids"
    private const val DIR = "shared_in"
    private const val MAX = 8
    private const val DELAY_MS = 1_500L
    private const val COPY_TTL_MS = 24 * 3600_000L

    private class Entry(val id: String, val hash: String, val name: String, val isGroup: Boolean, val avatar: String)

    private val main = Handler(Looper.getMainLooper())
    private var waiting: Runnable? = null

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q

    fun mark(builder: ShortcutInfoCompat.Builder): ShortcutInfoCompat.Builder =
        builder.setCategories(setOf(CATEGORY))

    fun isPublished(ctx: Context, conversationId: String): Boolean =
        isSupported() && prefs(ctx).getStringSet(K_IDS, null)?.contains(conversationId) == true

    fun request(ctx: Context) {
        if (!isSupported()) return
        val app = ctx.applicationContext
        synchronized(main) {
            waiting?.let { main.removeCallbacks(it) }
            waiting = Runnable { AppExecutor.io { sync(app) } }.also { main.postDelayed(it, DELAY_MS) }
        }
    }

    fun clear(ctx: Context) {
        if (!isSupported()) return
        synchronized(main) { waiting?.let { main.removeCallbacks(it) }; waiting = null }
        synchronized(this) { drop(ctx.applicationContext) }
    }


    private fun drop(app: Context) {
        val ids = prefs(app).getStringSet(K_IDS, null).orEmpty().toList()
        try { if (ids.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(app, ids) } catch (_: Exception) {}
        prefs(app).edit().clear().commit()
    }

    private fun sync(app: Context) = synchronized(this) {
        cleanCopies(app)
        try {
            if (!SetupActivity.isSetupDone(app) || !PrivacySettings.isShareTargetsEnabled(app)) { drop(app); return@synchronized }
            if (DbKeyManager.needsPinUnlock(app)) return@synchronized
            val list = entries(app)
            val signature = "2:" + list.joinToString("\n") { listOf(it.id, it.name, it.avatar).joinToString("\t") }.hashCode().toString()
            if (signature == prefs(app).getString(K_SIG, null)) return@synchronized
            val ids = list.map { it.id }
            val gone = prefs(app).getStringSet(K_IDS, null).orEmpty() - ids.toSet()
            if (gone.isNotEmpty()) ShortcutManagerCompat.removeLongLivedShortcuts(app, gone.toList())
            prefs(app).edit().putStringSet(K_IDS, ids.toSet()).commit()
            list.asReversed().forEach { e ->
                if (e.isGroup) ChatBubbles.publishGroupShortcut(app, e.id, e.name, ChatBubbles.groupIcon(app, e.id, e.name))
                else ChatBubbles.publishShortcut(app, e.id, e.hash, e.name, ChatBubbles.person(app, e.hash, e.name))
            }
            val live = ShortcutManagerCompat.getDynamicShortcuts(app).map { it.id }.toSet()
            if (live.containsAll(ids)) prefs(app).edit().putString(K_SIG, signature).commit()
            else Log.w(TAG, "System przyjął ${ids.count { it in live }} z ${ids.size}")
        } catch (e: Exception) {
            Log.w(TAG, "Lista osób do udostępniania: ${e.javaClass.simpleName}")
        }
    }

    private fun entries(app: Context): List<Entry> {
        val arr = ConversationCache.load(app) ?: return emptyList()
        val allowed = if (Decoy.isConfigured(app) && !Decoy.active) Decoy.chats(app) else null
        val out = ArrayList<Entry>()
        for (i in 0 until arr.length()) {
            if (out.size >= MAX) break
            val j = arr.optJSONObject(i) ?: continue
            entry(app, j)?.takeIf { allowed == null || it.id in allowed }?.let { out += it }
        }
        return out
    }

    private fun entry(app: Context, j: JSONObject): Entry? {
        val id = j.optString("id")
        if (id.isEmpty() || id.startsWith(BtStore.CONV_PREFIX)) return null
        if (j.optBoolean("is_group", false) || GroupRepository.isGroup(id)) {
            if (GroupEnded.reason(app, id) != null) return null
            val name = GroupMeta.open(app, id, j.optString("group_name", ""), app.getString(R.string.group))
            return Entry(id, "", name, true, j.optString("avatar_url"))
        }
        val hash = j.optString("other_hash")
        if (hash.length != 64 || BlockList.isBlocked(app, hash)) return null
        val name = ContactCache.bestName(app, hash, j.optStringOrNull("other_name"))
        if (name.isBlank()) return null
        return Entry(id, hash, name, false, ContactCache.getAvatarUrl(app, hash).orEmpty())
    }

    private fun root(ctx: Context) = File(ctx.cacheDir, DIR)

    fun copyIn(ctx: Context, source: Uri, name: String, maxBytes: Long): Uri? {
        val dir = File(root(ctx), UUID.randomUUID().toString()).apply { mkdirs() }
        val clean = name.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").takeLast(120).trimStart('.').ifBlank { "plik" }
        val out = File(dir, clean)
        return try {
            var total = 0L
            val input = ctx.contentResolver.openInputStream(source) ?: throw java.io.FileNotFoundException()
            input.use { src ->
                out.outputStream().use { dst ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = src.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw java.io.IOException("size")
                        dst.write(buf, 0, n)
                    }
                }
            }
            FileProvider.getUriForFile(ctx, "${ctx.packageName}.fileprovider", out)
        } catch (e: Exception) {
            Log.w(TAG, "Kopia udostępnionego pliku: ${e.javaClass.simpleName}")
            dir.deleteRecursively()
            null
        }
    }

    fun dropCopy(ctx: Context, uri: Uri) {
        if (uri.scheme != "content" || uri.authority != "${ctx.packageName}.fileprovider") return
        val parts = uri.pathSegments
        val at = parts.indexOf(DIR)
        if (at < 0 || parts.size != at + 3) return
        val dir = File(root(ctx), parts[at + 1])
        if (dir.canonicalFile.parentFile == root(ctx).canonicalFile) dir.deleteRecursively()
    }

    private fun cleanCopies(ctx: Context) {
        val old = System.currentTimeMillis() - COPY_TTL_MS
        root(ctx).listFiles()?.forEach { if (it.lastModified() < old) it.deleteRecursively() }
    }
}
