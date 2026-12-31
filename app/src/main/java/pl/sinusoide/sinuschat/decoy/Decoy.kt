package pl.sinusoide.sinuschat.decoy

import android.content.Context
import android.os.SystemClock
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.LockManager
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.MediaVault
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.AppExecutor
import java.io.File
import java.io.RandomAccessFile
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object Decoy {

    private const val TAG = "Decoy"
    private const val PREFS = "sinuschat_decoy"
    private const val K_WRAP = "wrap"
    private const val K_REAL = "real"
    private const val K_SET = "set"
    private const val K_SYNCED = "synced_at"
    private const val K_DIRTY = "dirty"
    private const val L_REAL = "SinusChat decoy key v1"
    private const val L_SET = "SinusChat decoy set v1"
    private const val SYNC_GAP_MS = 60_000L
    private const val FORMER_DB = "sinuschat_decoy.db"
    private const val PAGE = 4096
    private const val SALT = 16
    private val EPHEMERAL = setOf("presence", "typing", "typing_stop", "pong", "read_receipt_live")

    @Volatile private var ids: Set<String> = emptySet()
    @Volatile private var lastSync = 0L

    val active: Boolean get() = DbKeyManager.isDecoySession()

    private fun prefs(ctx: Context) = ctx.applicationContext.sealedPrefs(PREFS)

    fun adoptFormerNames(ctx: Context) {
        val from = ctx.getDatabasePath(FORMER_DB)
        if (from.exists()) {
            val to = ctx.getDatabasePath(SinusChatDatabase.DECOY_NAME)
            if (to.exists()) ctx.deleteDatabase(SinusChatDatabase.DECOY_NAME)
            for (end in listOf("-journal", "-wal", "-shm", "")) {
                val part = File(from.path + end)
                if (part.exists() && !part.renameTo(File(to.path + end))) Log.w(TAG, "Zmiana nazwy bazy nieudana")
            }
        }
        DecoyVault.adoptFormerDir(ctx)
    }

    fun keepStandIn(ctx: Context, refresh: Boolean = false) {
        val app = ctx.applicationContext
        if (!SetupActivity.isSetupDone(app)) return
        synchronized(DecoyVault) {
            DecoyVault.keepDir(app)
            if (active || isConfigured(app) || prefs(app).contains(K_REAL)) return
            val file = app.getDatabasePath(SinusChatDatabase.DECOY_NAME)
            if (file.exists() && !refresh) return
            val rnd = SecureRandom()
            try {
                file.parentFile?.mkdirs()
                RandomAccessFile(file, "rw").use { f ->
                    val page = ByteArray(PAGE)
                    val had = (f.length() / PAGE).toInt()
                    val pages = if (had > 0) had else 24 + rnd.nextInt(40)
                    for (i in 0 until pages) {
                        if (had > 0 && i > 0 && rnd.nextInt(4) != 0) continue
                        rnd.nextBytes(page)
                        val skip = if (had > 0 && i == 0) SALT else 0
                        f.seek(i.toLong() * PAGE + skip)
                        f.write(page, skip, PAGE - skip)
                    }
                    f.setLength(pages.toLong() * PAGE)
                }
            } catch (e: Exception) {
                Log.w(TAG, "Drugi plik bazy: ${e.javaClass.simpleName}")
            }
        }
    }

    fun isConfigured(ctx: Context): Boolean = prefs(ctx).contains(K_WRAP) && LockManager.hasDecoyPin(ctx)

    fun isHidden(ctx: Context, convId: String?): Boolean {
        if (!active || convId.isNullOrEmpty()) return false
        val set = ids
        if (convId in set) return false
        val me = SetupActivity.getUserPhoneHash(ctx)
        val now = runCatching { pl.sinusoide.sinuschat.util.AccountMove.currentConvId(ctx, convId, me) }.getOrDefault(convId)
        return now !in set
    }

    fun showForSession(convId: String, shown: Boolean) {
        if (active) ids = if (shown) ids + convId else ids - convId
    }

    fun filter(ctx: Context, arr: JSONArray?): JSONArray? {
        if (arr == null || !active) return arr
        val out = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (!isHidden(ctx, o.optString("id"))) out.put(o)
        }
        return out
    }

    fun divert(ctx: Context, frame: JSONObject, json: JSONObject): Boolean {
        if (!active) return false
        val conv = json.optString("conversationId").ifEmpty { json.optString("groupId") }
        if (conv.isEmpty() || !isHidden(ctx, conv)) return false
        val type = json.optString("type")
        val kind = json.optString("kind")
        val call = type.startsWith("call_") || kind.startsWith("call_") || type.startsWith("gcall") ||
            kind.startsWith("gcall") || kind == pl.sinusoide.sinuschat.call.CallSignal.KIND
        val passing = frame.optBoolean("eph", false) || type in EPHEMERAL || kind in EPHEMERAL
        if (!call && !passing && !DecoyVault.add(ctx, frame.toString())) Log.w(TAG, "Ramka ukrytego czatu nie trafiła do skrytki")
        return true
    }

    private fun hmac(key: ByteArray, label: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(label.toByteArray(Charsets.UTF_8))
    }

    private fun sealSet(key: ByteArray, set: Set<String>): String {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(hmac(key, L_SET), "AES"), GCMParameterSpec(128, iv))
        val plain = JSONArray(set.sorted()).toString().toByteArray(Charsets.UTF_8)
        return Base64.encodeToString(iv + c.doFinal(plain), Base64.NO_WRAP)
    }

    private fun openSet(key: ByteArray, sealed: String?): Set<String>? = try {
        if (sealed == null) null else {
            val raw = Base64.decode(sealed, Base64.NO_WRAP)
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(hmac(key, L_SET), "AES"), GCMParameterSpec(128, raw, 0, 12))
            val arr = JSONArray(String(c.doFinal(raw, 12, raw.size - 12), Charsets.UTF_8))
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }
    } catch (e: Throwable) { null }

    private fun realDecoyKey(ctx: Context): ByteArray? =
        if (DbKeyManager.realKey() == null) null
        else prefs(ctx).getString(K_REAL, null)?.let { DbKeyManager.unseal(L_REAL, it) }

    fun chats(ctx: Context): Set<String> {
        if (active) return ids.filterTo(HashSet()) { !it.startsWith(pl.sinusoide.sinuschat.bt.BtStore.CONV_PREFIX) }
        val key = realDecoyKey(ctx) ?: return emptySet()
        return openSet(key, prefs(ctx).getString(K_SET, null)).orEmpty()
            .filterTo(HashSet()) { !it.startsWith(pl.sinusoide.sinuschat.bt.BtStore.CONV_PREFIX) }.also { key.fill(0) }
    }

    private fun syncDown(app: Context, key: ByteArray, set: Set<String>): Boolean {
        MediaVault.syncDecoy(app, key, set)
        if (prefs(app).getBoolean(K_DIRTY, false)) return false
        val ok = DecoySync.mainToDecoy(app, key, set)
        if (ok) prefs(app).edit().putLong(K_SYNCED, System.currentTimeMillis()).commit()
        return ok
    }

    fun configure(ctx: Context, pin: String, picked: Set<String>): Boolean {
        val chosen = expand(picked)
        val app = ctx.applicationContext
        if (active || DbKeyManager.realKey() == null || !DbKeyManager.isEnabled(app)) return false
        return synchronized(DecoyVault) { configureLocked(app, pin, chosen) }
    }

    private fun configureLocked(app: Context, pin: String, chosen: Set<String>): Boolean {
        return try {
            mergeIfDirty(app)
            val existing = realDecoyKey(app)
            if (existing == null) deleteDb(app)
            val key = existing ?: ByteArray(32).also { SecureRandom().nextBytes(it) }
            val real = DbKeyManager.seal(L_REAL, key) ?: return false
            if (!DecoyVault.ensureKeys(app)) return false
            val wrap = DbKeyManager.wrapWithPin(key, pin)
            if (!DecoySync.mainToDecoy(app, key, chosen)) return false
            MediaVault.syncDecoy(app, key, chosen)
            val ok = prefs(app).edit()
                .putString(K_WRAP, wrap)
                .putString(K_REAL, real)
                .putString(K_SET, sealSet(key, chosen))
                .putLong(K_SYNCED, System.currentTimeMillis())
                .remove(K_DIRTY)
                .commit()
            key.fill(0)
            if (ok) {
                LockManager.setDecoyPin(app, pin)
                pl.sinusoide.sinuschat.util.ShareTargets.clear(app)
                pl.sinusoide.sinuschat.util.ShareTargets.request(app)
            }
            ok
        } catch (e: Throwable) {
            Log.e(TAG, "Ustawienie zmyłki nieudane", e)
            false
        }
    }

    private fun expand(chosen: Set<String>): Set<String> =
        chosen + chosen.filter { !it.startsWith(pl.sinusoide.sinuschat.bt.BtStore.CONV_PREFIX) &&
            !pl.sinusoide.sinuschat.messenger.GroupRepository.isGroup(it) }
            .map { pl.sinusoide.sinuschat.bt.BtStore.CONV_PREFIX + it }

    fun setChats(ctx: Context, picked: Set<String>): Boolean {
        val chosen = expand(picked)
        val app = ctx.applicationContext
        if (active) return false
        mergeIfDirty(app)
        val key = realDecoyKey(app) ?: return false
        return try {
            if (!syncDown(app, key, chosen)) false
            else prefs(app).edit().putString(K_SET, sealSet(key, chosen)).commit().also {
                pl.sinusoide.sinuschat.util.ShareTargets.clear(app)
                pl.sinusoide.sinuschat.util.ShareTargets.request(app)
            }
        } finally { key.fill(0) }
    }

    fun changePin(ctx: Context, pin: String): Boolean {
        val app = ctx.applicationContext
        val key = (if (active) DbKeyManager.cachedKey()?.copyOf() else realDecoyKey(app)) ?: return false
        return try {
            val ok = prefs(app).edit().putString(K_WRAP, DbKeyManager.wrapWithPin(key, pin)).commit()
            if (ok) LockManager.setDecoyPin(app, pin)
            ok
        } catch (e: Throwable) {
            Log.e(TAG, "Zmiana kodu zmyłki nieudana", e)
            false
        } finally { key.fill(0) }
    }

    private fun dropPrefs(app: Context) {
        pl.sinusoide.sinuschat.crypto.SealedPrefs.delete(app, PREFS)
    }

    fun disable(ctx: Context): Boolean {
        val app = ctx.applicationContext
        if (active) return false
        mergeIfDirty(app)
        synchronized(DecoyVault) {
            LockManager.removeDecoyPin(app)
            dropPrefs(app)
            deleteDb(app)
            MediaVault.dropDecoy(app)
            ids = emptySet()
            keepStandIn(app)
        }
        DecoyVault.retireIfUnused(app)
        pl.sinusoide.sinuschat.util.ShareTargets.request(app)
        return true
    }

    private fun deleteDb(app: Context) {
        runCatching { app.deleteDatabase(SinusChatDatabase.DECOY_NAME) }
    }

    fun enter(ctx: Context, pin: String): Boolean {
        val app = ctx.applicationContext
        val wrap = prefs(app).getString(K_WRAP, null) ?: return false
        val key = DbKeyManager.unwrapWithPin(wrap, pin) ?: return false
        if (!DbKeyManager.isTied(wrap)) runCatching { prefs(app).edit().putString(K_WRAP, DbKeyManager.wrapWithPin(key, pin)).commit() }
        val set = openSet(key, prefs(app).getString(K_SET, null)).orEmpty()
        if (DbKeyManager.realKey() != null) {
            mergeIfDirty(app)
            DecoyVault.ensureKeys(app)
            runCatching { syncDown(app, key, set) }
        }
        ids = set
        prefs(app).edit().putBoolean(K_DIRTY, true).commit()
        DbKeyManager.enterDecoySession(key)
        key.fill(0)
        SinusChatDatabase.reset()
        scrub(app)
        return true
    }

    private fun scrub(app: Context) {
        runCatching { androidx.core.app.NotificationManagerCompat.from(app).cancelAll() }
        runCatching { pl.sinusoide.sinuschat.util.ChatBubbles.clear(app) }
        runCatching {
            pl.sinusoide.sinuschat.util.ConversationCache.load(app)?.let { pl.sinusoide.sinuschat.util.ConversationCache.save(app, it) }
        }
        pl.sinusoide.sinuschat.util.LastPreviews.clear()
    }

    fun onRealUnlock(ctx: Context) {
        val app = ctx.applicationContext
        if (active) return
        ids = emptySet()
        mergeIfDirty(app)
        if (isConfigured(app)) {
            DecoyVault.ensureKeys(app)
            if (!MediaVault.hasDecoy(app)) realDecoyKey(app)?.let { key ->
                try { MediaVault.syncDecoy(app, key, openSet(key, prefs(app).getString(K_SET, null)).orEmpty()) }
                finally { key.fill(0) }
            }
        }
        pl.sinusoide.sinuschat.util.MediaUpkeep.unlocked(app)
        if (DecoyVault.count(app) > 0) pl.sinusoide.sinuschat.messenger.MessageListenerService.pollNow(app)
    }

    private fun mergeIfDirty(app: Context) {
        val p = prefs(app)
        if (!p.getBoolean(K_DIRTY, false) || DbKeyManager.realKey() == null) return
        val key = realDecoyKey(app) ?: run { p.edit().remove(K_DIRTY).commit(); return }
        try {
            if (DecoySync.decoyToMain(app, key)) p.edit().remove(K_DIRTY).commit()
        } finally { key.fill(0) }
    }

    fun onBackground(ctx: Context) {
        val app = ctx.applicationContext
        if (active || DbKeyManager.realKey() == null) return
        val now = SystemClock.elapsedRealtime()
        if (lastSync != 0L && now - lastSync < SYNC_GAP_MS) return
        lastSync = now
        AppExecutor.io {
            if (!isConfigured(app)) { keepStandIn(app, refresh = true); return@io }
            mergeIfDirty(app)
            DecoyVault.ensureKeys(app)
            val key = realDecoyKey(app) ?: return@io
            try { syncDown(app, key, openSet(key, prefs(app).getString(K_SET, null)).orEmpty()) }
            finally { key.fill(0) }
        }
    }
}
