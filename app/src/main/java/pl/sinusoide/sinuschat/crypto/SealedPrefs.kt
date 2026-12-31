package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import pl.sinusoide.sinuschat.util.AppProcess
import java.io.File
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

fun Context.sealedPrefs(name: String): SharedPreferences = SealedPrefs.of(this, name)

class SealedPrefs private constructor(private val app: Context, private val name: String) : SharedPreferences {

    private val lock = Any()
    private val diskLock = Any()
    private val label = "prefs|$name"
    private val file by lazy { DeviceVault.fileFor(app, label) }
    private val writable = AppProcess.isMain(app)
    private val queued = AtomicBoolean(false)
    private val listeners = WeakHashMap<SharedPreferences.OnSharedPreferenceChangeListener, Any>()
    private val values: HashMap<String, Any>
    private var version = 0L
    private var saved = 0L

    init {
        values = load()
    }

    private fun load(): HashMap<String, Any> {
        if (!writable) return peek()
        val sealed = if (file.exists()) read() else null
        if (sealed != null) {
            if (hasPlain()) app.deleteSharedPreferences(name)
            return sealed
        }
        if (!hasPlain()) return HashMap()
        val old = HashMap<String, Any>()
        for ((k, v) in app.getSharedPreferences(name, Context.MODE_PRIVATE).all) if (v != null) old[k] = v
        try {
            if (old.isNotEmpty()) {
                DeviceVault.write(file, DeviceVault.seal(app, label, PrefCodec.encode(old)))
                if (read() != old) throw IllegalStateException("zapis się nie zgadza")
            }
            app.deleteSharedPreferences(name)
        } catch (e: Exception) {
            Log.e(TAG, "Ustawienia $name nieprzeniesione: ${e.message}")
            file.delete()
        }
        return old
    }

    private fun peek(): HashMap<String, Any> = try {
        (if (file.exists()) read() else null) ?: HashMap()
    } catch (e: Exception) {
        Log.w(TAG, "Ustawienia $name niedostępne w tym procesie")
        HashMap()
    }

    private fun read(): HashMap<String, Any>? {
        val plain = DeviceVault.open(app, label, file.readBytes())
        val out = plain?.let { try { PrefCodec.decode(it) } catch (_: Exception) { null } }
        if (out == null) Log.e(TAG, "Ustawienia $name nieczytelne")
        return out
    }

    private fun plainFile() = File(app.dataDir, "shared_prefs/$name.xml")

    private fun hasPlain(): Boolean = plainFile().let { it.exists() || File(it.path + ".bak").exists() }

    override fun getAll(): MutableMap<String, *> = synchronized(lock) {
        HashMap<String, Any>(values).also { m -> for ((k, v) in m) if (v is Set<*>) m[k] = HashSet(v) }
    }

    override fun getString(key: String?, defValue: String?): String? = synchronized(lock) { values[key.orEmpty()] as String? } ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
        synchronized(lock) { values[key.orEmpty()] as Set<String>? }?.let { HashSet(it) } ?: defValues

    override fun getInt(key: String?, defValue: Int): Int = synchronized(lock) { values[key.orEmpty()] as Int? } ?: defValue

    override fun getLong(key: String?, defValue: Long): Long = synchronized(lock) { values[key.orEmpty()] as Long? } ?: defValue

    override fun getFloat(key: String?, defValue: Float): Float = synchronized(lock) { values[key.orEmpty()] as Float? } ?: defValue

    override fun getBoolean(key: String?, defValue: Boolean): Boolean =
        synchronized(lock) { values[key.orEmpty()] as Boolean? } ?: defValue

    override fun contains(key: String?): Boolean = synchronized(lock) { values.containsKey(key.orEmpty()) }

    override fun edit(): SharedPreferences.Editor = Ed()

    override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (l != null) synchronized(lock) { listeners[l] = PRESENT }
    }

    override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {
        if (l != null) synchronized(lock) { listeners.remove(l) }
    }

    private inner class Ed : SharedPreferences.Editor {

        private val changes = LinkedHashMap<String, Any?>()
        private var wipe = false

        private fun put(key: String?, value: Any?): SharedPreferences.Editor {
            synchronized(changes) { changes[key.orEmpty()] = value }
            return this
        }

        override fun putString(key: String?, value: String?) = put(key, value)
        override fun putStringSet(key: String?, values: MutableSet<String>?) = put(key, values?.let { HashSet(it) })
        override fun putInt(key: String?, value: Int) = put(key, value)
        override fun putLong(key: String?, value: Long) = put(key, value)
        override fun putFloat(key: String?, value: Float) = put(key, value)
        override fun putBoolean(key: String?, value: Boolean) = put(key, value)
        override fun remove(key: String?) = put(key, null)

        override fun clear(): SharedPreferences.Editor {
            synchronized(changes) { wipe = true }
            return this
        }

        override fun commit(): Boolean {
            val keys = merge()
            val ok = save()
            tell(keys)
            return ok
        }

        override fun apply() {
            val keys = merge()
            saveSoon()
            tell(keys)
        }

        private fun merge(): List<String> = synchronized(changes) {
            val touched = ArrayList<String>()
            synchronized(lock) {
                if (wipe && values.isNotEmpty()) {
                    touched += values.keys.filter { it !in changes }
                    values.clear()
                    version++
                }
                for ((k, v) in changes) {
                    if (v == null) {
                        if (values.remove(k) == null) continue
                    } else {
                        if (values[k] == v) continue
                        values[k] = v
                    }
                    touched += k
                    version++
                }
            }
            changes.clear()
            wipe = false
            touched
        }
    }

    private fun tell(keys: List<String>) {
        if (keys.isEmpty()) return
        val targets = synchronized(lock) { listeners.keys.toList() }
        if (targets.isEmpty()) return
        val run = { for (k in keys.asReversed()) for (l in targets) l.onSharedPreferenceChanged(this, k) }
        if (Looper.myLooper() == Looper.getMainLooper()) run() else Handler(Looper.getMainLooper()).post { run() }
    }

    private fun saveSoon() {
        if (synchronized(lock) { saved == version }) return
        if (queued.compareAndSet(false, true)) writer.schedule({
            queued.set(false)
            save()
        }, DELAY_MS, TimeUnit.MILLISECONDS)
    }

    private fun save(): Boolean = synchronized(diskLock) {
        val copy: HashMap<String, Any>
        val at: Long
        synchronized(lock) {
            if (saved == version) return true
            copy = HashMap(values)
            at = version
        }
        if (!writable) return false
        try {
            if (copy.isEmpty()) file.delete()
            else DeviceVault.write(file, DeviceVault.seal(app, label, PrefCodec.encode(copy)))
            synchronized(lock) { saved = at }
            true
        } catch (e: Throwable) {
            Log.e(TAG, "Zapis ustawień $name: ${e.message}")
            false
        }
    }

    private fun drop() {
        synchronized(diskLock) {
            synchronized(lock) {
                values.clear()
                version++
                saved = version
            }
            file.delete()
            if (hasPlain()) app.deleteSharedPreferences(name)
        }
    }

    companion object {
        private const val TAG = "SealedPrefs"
        private const val DELAY_MS = 60L
        private val PRESENT = Any()
        private val open = ConcurrentHashMap<String, SealedPrefs>()
        private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "sealed-prefs").apply { isDaemon = true } }

        val PLAIN = setOf("db_key_store", "sinuschat_theme_prefs", "sinuschat_locale_prefs")

        val NAMES = listOf(
            "anon_pq_gate", "delivery_trace", "external_backup", "group_pending_msgs", "link_log", "link_preview_state",
            "locked_inbox_spare", "pclink_state", "pq_update_notice", "profile_key_asked", "safe_mode", "sealed_state",
            "sinia_conversations", "sinia_offline", "sinuschat_accepted_convs", "sinuschat_account_deletion", "sinuschat_acks",
            "sinuschat_activity_day", "sinuschat_api", "sinuschat_auto_delete", "sinuschat_avatar_prefs", "sinuschat_backup",
            "sinuschat_bg_block", "sinuschat_blocked", "sinuschat_call_perms", "sinuschat_calls_badge", "sinuschat_chat_pins",
            "sinuschat_contact_cache", "sinuschat_conv_cache", "sinuschat_decoy", "sinuschat_decoy_vault", "sinuschat_delete_guard",
            "sinuschat_device", "sinuschat_disappearing", "sinuschat_experimental", "sinuschat_greetings", "sinuschat_key_tracker",
            "sinuschat_link_cleaner", "sinuschat_lock", "sinuschat_login_lock", "sinuschat_media_gone", "sinuschat_media_vault",
            "sinuschat_mute", "sinuschat_net_return", "sinuschat_network", "sinuschat_notif_marks", "sinuschat_notifications",
            "sinuschat_ntfy", "sinuschat_peer_keys", "sinuschat_prefs", "sinuschat_privacy", "sinuschat_push_sync",
            "sinuschat_reactions", "sinuschat_receipts", "sinuschat_receipts_sent", "sinuschat_resend_requests",
            "sinuschat_share_targets", "sinuschat_sounds", "sinuschat_sync_worker", "sinuschat_terms_gate", "sinuschat_tor_route",
            "sinuschat_translate", "sinuschat_unifiedpush", "sinuschat_update_check", "tor_manager", "walkie", "new_year"
        )

        fun of(ctx: Context, name: String): SharedPreferences {
            if (name in PLAIN) return ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
            open[name]?.let { return it }
            val app = ctx.applicationContext ?: ctx
            return open.computeIfAbsent(name) { SealedPrefs(app, name) }
        }

        fun adoptAll(ctx: Context) {
            val dir = File(ctx.dataDir, "shared_prefs")
            for (name in NAMES) {
                if (!File(dir, "$name.xml").exists() && !File(dir, "$name.xml.bak").exists()) continue
                try { of(ctx, name) } catch (e: Throwable) { Log.w(TAG, "Przenoszenie $name: ${e.message}") }
            }
        }

        fun flush() {
            for (p in open.values) p.save()
        }

        fun delete(ctx: Context, name: String) {
            (of(ctx, name) as? SealedPrefs)?.drop()
        }

        fun wipe(ctx: Context) {
            for (name in NAMES) try { delete(ctx, name) } catch (_: Throwable) {}
            DeviceVault.wipe(ctx)
        }
    }
}
