package pl.sinusoide.sinuschat.messenger

import android.content.Context
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.GroupMeta
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.BackupPrefs
import pl.sinusoide.sinuschat.util.RecoveryKey
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object GroupVault {

    private const val TAG = "GroupVault"
    private const val PREFS = "group_vault"
    private const val K_SYNCED = "synced"
    private const val K_DIGEST = "digest"
    private const val AUTH_LABEL = "SinusChat group vault auth v1"
    private const val KEY_LABEL = "SinusChat group vault key v1"
    private const val BLOCK = 4096
    private const val NONCE = 12
    private const val TAG_BITS = 128
    private val lock = Any()
    @Volatile private var pushQueued = false

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx, PREFS)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String) = Base64.decode(s, Base64.NO_WRAP)

    private fun key(ctx: Context): RecoveryKey? = try { BackupPrefs.recoveryKey(ctx) } catch (_: Exception) { null }

    private fun auth(rk: RecoveryKey) = b64(rk.proof(AUTH_LABEL, ByteArray(0)))

    private fun idOf(rk: RecoveryKey): String =
        MessageDigest.getInstance("SHA-256").digest(rk.proof(AUTH_LABEL, ByteArray(0))).joinToString("") { "%02x".format(it) }

    fun settled(ctx: Context): Boolean {
        val rk = key(ctx) ?: return true
        return prefs(ctx).getString(K_SYNCED, null) == idOf(rk)
    }

    private fun call(ctx: Context, path: String, body: JSONObject): JSONObject? {
        val (code, bytes) = ApiClient.rawPost(ctx, "${ApiClient.BASE_URL}$path",
            body.toString().toByteArray(Charsets.UTF_8), "application/json; charset=utf-8") ?: return null
        if (code != 200) return null
        return runCatching { JSONObject(String(bytes, Charsets.UTF_8)) }.getOrNull()
    }

    private fun seal(rk: RecoveryKey, json: JSONObject): ByteArray {
        val data = json.toString().toByteArray(Charsets.UTF_8)
        val total = ((NONCE + 4 + data.size + TAG_BITS / 8 + BLOCK - 1) / BLOCK) * BLOCK
        val plain = ByteBuffer.allocate(total - NONCE - TAG_BITS / 8).putInt(data.size).put(data).array()
        val nonce = ByteArray(NONCE).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(rk.proof(KEY_LABEL, ByteArray(0)), "AES"), GCMParameterSpec(TAG_BITS, nonce))
        return nonce + c.doFinal(plain)
    }

    private fun open(rk: RecoveryKey, blob: ByteArray): JSONObject? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(rk.proof(KEY_LABEL, ByteArray(0)), "AES"),
            GCMParameterSpec(TAG_BITS, blob, 0, NONCE))
        val plain = ByteBuffer.wrap(c.doFinal(blob, NONCE, blob.size - NONCE))
        val len = plain.int
        if (len < 0 || len > plain.remaining()) null
        else JSONObject(String(plain.array(), 4, len, Charsets.UTF_8))
    } catch (e: Exception) { Log.w(TAG, "Nie da się otworzyć sejfu: ${e.javaClass.simpleName}"); null }

    private fun snapshot(ctx: Context): JSONObject {
        val arr = JSONArray()
        for (g in HiddenGroups.joined(ctx).sorted()) {
            if (HiddenGroups.endedReason(ctx, g) != null) continue
            val mk = GroupMeta.profileKey(ctx, g) ?: continue
            val seed = HiddenGroups.seedB64(ctx, g) ?: continue
            arr.put(JSONObject().put("g", g).put("mk", b64(mk)).put("sd", seed))
        }
        return JSONObject().put("v", 1).put("groups", arr)
    }

    private fun pull(ctx: Context, rk: RecoveryKey): Boolean {
        val r = call(ctx, "/api/vault/get", JSONObject().put("auth", auth(rk)))
        if (r == null) { note(ctx, "odczyt nieudany"); return false }
        val blob = r.optString("blob").takeIf { it.isNotEmpty() && it != "null" }
        if (blob == null) note(ctx, "pusty")
        if (blob != null) {
            val json = open(rk, unb64(blob)) ?: run { note(ctx, "nie da się otworzyć"); return false }
            var restored = 0
            val arr = json.optJSONArray("groups") ?: JSONArray()
            val have = HiddenGroups.joined(ctx)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val g = o.optString("g").takeIf { HiddenGroups.isHidden(it) } ?: continue
                if (g in have && GroupMeta.profileKey(ctx, g) != null) continue
                val mk = runCatching { unb64(o.optString("mk")) }.getOrNull()?.takeIf { it.size == 32 } ?: continue
                val sd = runCatching { unb64(o.optString("sd")) }.getOrNull()?.takeIf { it.size == 32 } ?: continue
                try { HiddenGroups.restore(ctx, g, mk, sd); restored++ } catch (e: Exception) { Log.w(TAG, "Grupa z sejfu: ${e.message}") }
            }
            note(ctx, "w sejfie ${arr.length()}, odtworzono $restored")
        }
        prefs(ctx).edit().putString(K_SYNCED, idOf(rk)).commit()
        return true
    }

    private fun pushNow(ctx: Context) = synchronized(lock) {
        val rk = key(ctx) ?: return@synchronized
        if (prefs(ctx).getString(K_SYNCED, null) != idOf(rk)) return@synchronized
        val snap = snapshot(ctx)
        val digest = MessageDigest.getInstance("SHA-256").digest((idOf(rk) + snap.toString()).toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
        if (prefs(ctx).getString(K_DIGEST, null) == digest) return@synchronized
        val ok = call(ctx, "/api/vault/put", JSONObject().put("auth", auth(rk)).put("blob", b64(seal(rk, snap))))
            ?.optBoolean("ok") == true
        if (ok) prefs(ctx).edit().putString(K_DIGEST, digest).apply()
        note(ctx, if (ok) "zapisano ${snap.optJSONArray("groups")?.length() ?: 0}" else "zapis nieudany")
    }

    private fun note(ctx: Context, text: String) {
        Log.i(TAG, text)
        pl.sinusoide.sinuschat.util.LinkLog.add(ctx, "sejf", text)
    }

    fun schedulePush(ctx: Context) {
        val app = ctx.applicationContext
        if (pushQueued) return
        pushQueued = true
        AppExecutor.io {
            try { Thread.sleep(3_000L) } catch (_: InterruptedException) {}
            pushQueued = false
            try { pushNow(app) } catch (e: Exception) { Log.w(TAG, "Zapis sejfu: ${e.message}") }
        }
    }

    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        AppExecutor.io {
            try {
                synchronized(lock) {
                    val rk = key(app) ?: run { note(app, "brak 12 słów"); return@synchronized }
                    if (prefs(app).getString(K_SYNCED, null) != idOf(rk) && !pull(app, rk)) return@synchronized
                }
                pushNow(app)
            } catch (e: Exception) { Log.w(TAG, "Sejf grup: ${e.message}") }
        }
    }

    fun onKeyChanged(ctx: Context, old: RecoveryKey?) {
        val app = ctx.applicationContext
        AppExecutor.io {
            try {
                val rk = key(app) ?: return@io
                if (old != null && old.toStorage() != rk.toStorage() &&
                    prefs(app).getString(K_SYNCED, null) == idOf(old)) {
                    prefs(app).edit().putString(K_SYNCED, idOf(rk)).remove(K_DIGEST).commit()
                    pushNow(app)
                    if (prefs(app).getString(K_DIGEST, null) != null) call(app, "/api/vault/delete", JSONObject().put("auth", auth(old)))
                    return@io
                }
            } catch (e: Exception) { Log.w(TAG, "Nowe 12 słów: ${e.message}") }
            sync(app)
        }
    }

    fun reset(ctx: Context) {
        prefs(ctx).edit().clear().commit()
    }
}
