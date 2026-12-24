package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONObject
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object MediaVault {

    private const val TAG = "MediaVault"
    private const val PREFS = "sinuschat_media_vault"
    private const val K_ROOT = "root"
    private const val K_DECOY = "decoy"
    private const val K_DECOY_TAG = "decoy_tag"
    private const val K_FORMER = "former_"
    private const val L_ROOT = "SinusChat media root v1"
    private const val L_DECOY = "SinusChat media decoy v1"
    private const val L_DEVICE = "files v1"

    val NO_ID = ByteArray(SealedFile.KEY_ID)
    val tempKey: ByteArray by lazy { ByteArray(32).also { SecureRandom().nextBytes(it) } }
    private val sealedName = Regex("^x[0-9a-f]{32}$")
    private val unsafe = Regex("[^A-Za-z0-9_-]")

    class Room(val dir: String, val keyId: ByteArray, val key: ByteArray)

    private class State(val owner: ByteArray, val root: ByteArray?, val listed: Map<String, Room>) {
        val rooms = ConcurrentHashMap<String, Room>()
        val keys: Map<String, ByteArray> = listed.values.associate { hex(it.keyId) to it.key }
    }

    @Volatile private var current: State? = null

    private fun prefs(ctx: Context) = ctx.sealedPrefs(PREFS)

    fun safe(conv: String): String = conv.replace(unsafe, "_")

    fun isSealedDir(name: String): Boolean = sealedName.matches(name)

    fun forget() { current = null }

    fun isOpen(ctx: Context): Boolean = state(ctx) != null

    fun room(ctx: Context, conv: String): Room? {
        val s = state(ctx) ?: return null
        val id = safe(conv)
        if (id.isEmpty()) return null
        if (s.root == null) return s.listed[id] ?: former(ctx, id).firstNotNullOfOrNull { s.listed[it] }
        return s.rooms.getOrPut(id) { derive(s.root, id) }
    }

    fun rooms(ctx: Context, conv: String): List<Room> =
        (listOf(safe(conv)) + former(ctx, safe(conv))).mapNotNull { room(ctx, it) }.distinctBy { it.dir }

    fun baseKey(ctx: Context, header: SealedFile.Header): ByteArray? {
        if (header.domain == SealedFile.DEVICE) return deviceKey(ctx)
        if (header.domain == SealedFile.TEMP) return tempKey
        val s = state(ctx) ?: return null
        val id = hex(header.keyId)
        return if (s.root == null) s.keys[id] else mac(s.root, "key|$id")
    }

    fun deviceKey(ctx: Context): ByteArray = DeviceVault.key(ctx, L_DEVICE)

    fun former(ctx: Context, conv: String): List<String> =
        prefs(ctx).getStringSet(K_FORMER + safe(conv), null)?.toList().orEmpty()

    @Synchronized
    fun renamed(ctx: Context, old: String, new: String) {
        val from = safe(old)
        val to = safe(new)
        if (from == to || from.isEmpty() || to.isEmpty()) return
        val all = former(ctx, from).toMutableSet().apply { add(from); addAll(former(ctx, to)); remove(to) }
        prefs(ctx).edit().putStringSet(K_FORMER + to, all).commit()
    }

    fun syncDecoy(ctx: Context, decoyKey: ByteArray, chats: Set<String>): Boolean {
        val s = state(ctx) ?: return false
        val root = s.root ?: return false
        val ids = chats.flatMap { listOf(safe(it)) + former(ctx, it) }.filter { it.isNotEmpty() }.toSortedSet()
        val tag = hex(mac(mac(root, "decoy|" + hex(mac(decoyKey, L_DECOY))), ids.joinToString("|")))
        val p = prefs(ctx)
        if (p.contains(K_DECOY) && p.getString(K_DECOY_TAG, null) == tag) return true
        val out = JSONObject()
        for (id in ids) {
            val r = derive(root, id)
            out.put(id, JSONObject().put("d", r.dir).put("i", hex(r.keyId)).put("k", Base64.encodeToString(r.key, Base64.NO_WRAP)))
        }
        val sealed = DbKeyManager.sealUnder(decoyKey, L_DECOY, out.toString().toByteArray(Charsets.UTF_8)) ?: return false
        return p.edit().putString(K_DECOY, sealed).putString(K_DECOY_TAG, tag).commit()
    }

    fun hasDecoy(ctx: Context): Boolean = prefs(ctx).contains(K_DECOY)

    fun dropDecoy(ctx: Context) {
        prefs(ctx).edit().remove(K_DECOY).remove(K_DECOY_TAG).apply()
    }

    private fun state(ctx: Context): State? {
        val real = DbKeyManager.realKey()
        val owner = real ?: DbKeyManager.cachedKey() ?: return null
        current?.let { if (it.owner === owner) return it }
        return synchronized(this) {
            current?.takeIf { it.owner === owner }
                ?: (if (real != null) openReal(ctx, real) else openDecoy(ctx, owner))?.also { current = it }
        }
    }

    private fun openReal(ctx: Context, owner: ByteArray): State? {
        val p = prefs(ctx)
        val stored = p.getString(K_ROOT, null)
        if (stored != null) {
            val root = DbKeyManager.unseal(L_ROOT, stored)
            if (root != null && root.size == 32) return State(owner, root, emptyMap())
            if (DbKeyManager.realKey() !== owner) return null
            Log.e(TAG, "Klucz multimediów nie pasuje do bazy, zakładam nowy")
            p.edit().putString("old_${System.currentTimeMillis()}", stored).commit()
        }
        val fresh = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val sealed = DbKeyManager.seal(L_ROOT, fresh) ?: return null
        if (DbKeyManager.unseal(L_ROOT, sealed)?.contentEquals(fresh) != true) return null
        if (!p.edit().putString(K_ROOT, sealed).commit()) return null
        return State(owner, fresh, emptyMap())
    }

    private fun openDecoy(ctx: Context, owner: ByteArray): State? = try {
        prefs(ctx).getString(K_DECOY, null)?.let { DbKeyManager.openForSession(L_DECOY, it) }?.let { raw ->
            val o = JSONObject(raw.toString(Charsets.UTF_8))
            State(owner, null, o.keys().asSequence().associateWith { id ->
                val r = o.getJSONObject(id)
                Room(r.getString("d"), unhex(r.getString("i")), Base64.decode(r.getString("k"), Base64.NO_WRAP))
            })
        }
    } catch (e: Exception) {
        Log.w(TAG, "Lista kluczy zmyłki nieczytelna: ${e.message}")
        null
    }

    private fun derive(root: ByteArray, id: String): Room {
        val keyId = mac(root, "id|$id").copyOf(SealedFile.KEY_ID)
        return Room("x" + hex(mac(root, "dir|$id").copyOf(16)), keyId, mac(root, "key|" + hex(keyId)))
    }

    private fun mac(key: ByteArray, label: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(label.toByteArray(Charsets.UTF_8))
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}
