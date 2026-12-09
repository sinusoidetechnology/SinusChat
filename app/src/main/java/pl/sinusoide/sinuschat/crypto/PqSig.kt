package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.util.Base64
import android.util.Log
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAKeyPairGenerator
import org.bouncycastle.pqc.crypto.mldsa.MLDSAParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSAPublicKeyParameters
import org.bouncycastle.pqc.crypto.mldsa.MLDSASigner
import org.json.JSONObject
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import pl.sinusoide.sinuschat.network.ApiClient
import java.security.MessageDigest
import java.security.SecureRandom

object PqSig {

    private const val TAG = "PqSig"
    private const val PREFS = "pq_sig"
    private const val PEERS = "pq_sig_peers"
    private val LINK = "SinusChat dsa v1|".toByteArray()
    private val BIND = "SinusChat dsa bind v1|".toByteArray()
    const val PUB_LEN = 1952
    const val SIG_LEN = 3309

    private val params: MLDSAParameters get() = MLDSAParameters.ml_dsa_65

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)
    private fun peers(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PEERS)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String?): ByteArray? = s?.takeIf { it.isNotEmpty() }?.let {
        runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
    }

    fun generate(): Pair<ByteArray, ByteArray> {
        val gen = MLDSAKeyPairGenerator()
        gen.init(MLDSAKeyGenerationParameters(SecureRandom(), params))
        val kp = gen.generateKeyPair()
        return (kp.public as MLDSAPublicKeyParameters).encoded to (kp.private as MLDSAPrivateKeyParameters).encoded
    }

    fun fromSeed(seed: ByteArray): Pair<ByteArray, ByteArray> {
        require(seed.size == 32)
        val priv = MLDSAPrivateKeyParameters(params, seed)
        return priv.publicKeyParameters.encoded to priv.encoded
    }

    fun signRaw(priv: ByteArray, data: ByteArray): ByteArray? = try {
        MLDSASigner().run {
            init(true, MLDSAPrivateKeyParameters(params, priv))
            update(data, 0, data.size)
            generateSignature()
        }
    } catch (e: Throwable) {
        Log.e(TAG, "Podpis ML-DSA nieudany: ${e.message}")
        null
    }

    fun verifyRaw(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean = try {
        pub.size == PUB_LEN && sig.size == SIG_LEN && MLDSASigner().run {
            init(false, MLDSAPublicKeyParameters(params, pub))
            update(data, 0, data.size)
            verifySignature(sig)
        }
    } catch (_: Throwable) { false }

    fun linkText(dsaPub: ByteArray): ByteArray = LINK + dsaPub
    fun bindText(identity: ByteArray): ByteArray = BIND + identity

    @Synchronized
    private fun ensureKeys(ctx: Context): Pair<ByteArray, ByteArray>? {
        val p = prefs(ctx)
        val pub = unb64(p.getString("pub", null))
        val priv = unb64(p.getString("priv", null))
        if (pub != null && priv != null && pub.size == PUB_LEN) return pub to priv
        return try {
            val (newPub, newPriv) = generate()
            p.edit().putString("pub", b64(newPub)).putString("priv", b64(newPriv)).remove("published").commit()
            newPub to newPriv
        } catch (e: Throwable) {
            Log.e(TAG, "Generowanie klucza ML-DSA nieudane: ${e.message}")
            null
        }
    }

    fun myPub(ctx: Context): ByteArray? = ensureKeys(ctx.applicationContext)?.first

    fun sign(ctx: Context, data: ByteArray): ByteArray? {
        val (_, priv) = ensureKeys(ctx.applicationContext) ?: return null
        return signRaw(priv, data)
    }

    fun publishIfNeeded(ctx: Context) {
        val app = ctx.applicationContext
        if (!ApiClient.isAuthenticated(app)) return
        val (pub, priv) = ensureKeys(app) ?: return
        val idPriv = E2EManager.myPrivateKeyBytes(app) ?: return
        val idPubB64 = E2EManager.getMyPublicKey(app) ?: return
        val idPub = unb64(idPubB64) ?: return
        val tag = sha(pub + idPub + "v2".toByteArray())
        if (prefs(app).getString("published", null) == tag) return
        val link = try { ECPrivateKey(idPriv).calculateSignature(linkText(pub)) } catch (_: Exception) { return }
        val bind = signRaw(priv, bindText(idPub)) ?: return
        val ok = ApiClient.post("/api/user/update", JSONObject()
            .put("dsaPublicKey", b64(pub)).put("dsaSig", b64(link)).put("dsaBind", b64(bind)), app) != null
        if (ok && serverHas(app, "dsa_public_key", b64(pub))) prefs(app).edit().putString("published", tag).apply()
    }

    fun serverHas(ctx: Context, field: String, expected: String?): Boolean {
        val me = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(ctx)
        if (me.isEmpty()) return false
        val stored = ApiClient.getObject("/api/user/$me", ctx)?.optString(field, "").orEmpty()
        return if (expected != null) stored == expected else stored.isNotEmpty() && stored != "null"
    }

    fun checkBinding(identity: ByteArray, dsa: ByteArray, link: ByteArray, bind: ByteArray): Boolean {
        val classical = try { ECPublicKey(identity).verifySignature(linkText(dsa), link) } catch (_: Exception) { false }
        return classical && verifyRaw(dsa, bindText(identity), bind)
    }

    fun rememberPeer(ctx: Context, hash: String, identityB64: String?, dsaB64: String?, linkB64: String?, bindB64: String?) {
        if (hash.isEmpty() || identityB64 == null) return
        val id = unb64(identityB64) ?: return
        val dsa = unb64(dsaB64) ?: return
        val link = unb64(linkB64) ?: return
        val bind = unb64(bindB64) ?: return
        if (!checkBinding(id, dsa, link, bind)) {
            Log.w(TAG, "Klucz ML-DSA ${hash.take(8)} nie jest powiązany z tożsamością — pomijam")
            return
        }
        val p = peers(ctx)
        val known = p.getString(hash, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        if (known != null && known.optString("id") == identityB64 && known.optString("dsa") != dsaB64) {
            Log.w(TAG, "Inny klucz ML-DSA dla tej samej tożsamości ${hash.take(8)} — zostawiam zapamiętany")
            return
        }
        p.edit().putString(hash, JSONObject().put("id", identityB64).put("dsa", dsaB64).toString()).apply()
        Log.d(TAG, "Klucz ML-DSA ${hash.take(8)} przyjęty")
    }

    fun peerKey(ctx: Context, hash: String, identityB64: String): ByteArray? {
        val raw = peers(ctx).getString(hash, null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.optString("id") != identityB64) return null
        return unb64(o.optString("dsa"))?.takeIf { it.size == PUB_LEN }
    }

    fun renamePeer(ctx: Context, oldHash: String, newHash: String) {
        val p = peers(ctx)
        val raw = p.getString(oldHash, null) ?: return
        p.edit().putString(newHash, raw).remove(oldHash).apply()
    }

    private fun sha(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(32)
}
