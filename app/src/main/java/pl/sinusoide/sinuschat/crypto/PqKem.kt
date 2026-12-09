package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.util.Base64
import android.util.Log
import org.bouncycastle.pqc.crypto.mlkem.MLKEMExtractor
import org.bouncycastle.pqc.crypto.mlkem.MLKEMGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyGenerationParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMKeyPairGenerator
import org.bouncycastle.pqc.crypto.mlkem.MLKEMParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPrivateKeyParameters
import org.bouncycastle.pqc.crypto.mlkem.MLKEMPublicKeyParameters
import org.json.JSONObject
import org.signal.libsignal.protocol.ecc.ECPrivateKey
import org.signal.libsignal.protocol.ecc.ECPublicKey
import pl.sinusoide.sinuschat.network.ApiClient
import java.security.MessageDigest
import java.security.SecureRandom

object PqKem {

    private const val TAG = "PqKem"
    private const val PREFS = "pq_kem"
    private const val PEERS = "pq_kem_peers"
    private val LABEL = "SinusChat kem v1|".toByteArray()
    const val PUB_LEN = 1568
    const val CT_LEN = 1568

    private val params: MLKEMParameters get() = MLKEMParameters.ml_kem_1024

    class Encapsulated(val ciphertext: ByteArray, val secret: ByteArray)

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)
    private fun peers(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PEERS)
    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String?): ByteArray? = s?.takeIf { it.isNotEmpty() }?.let {
        runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
    }

    @Synchronized
    private fun ensureKeys(ctx: Context): Pair<ByteArray, ByteArray>? {
        val p = prefs(ctx)
        val pub = unb64(p.getString("pub", null))
        val priv = unb64(p.getString("priv", null))
        if (pub != null && priv != null && pub.size == PUB_LEN) return pub to priv
        return try {
            val gen = MLKEMKeyPairGenerator()
            gen.init(MLKEMKeyGenerationParameters(SecureRandom(), params))
            val kp = gen.generateKeyPair()
            val newPub = (kp.public as MLKEMPublicKeyParameters).encoded
            val newPriv = (kp.private as MLKEMPrivateKeyParameters).encoded
            p.edit().putString("pub", b64(newPub)).putString("priv", b64(newPriv)).remove("published").commit()
            newPub to newPriv
        } catch (e: Throwable) {
            Log.e(TAG, "Generowanie klucza ML-KEM nieudane: ${e.message}")
            null
        }
    }

    fun myPublic(ctx: Context): ByteArray? = ensureKeys(ctx)?.first

    private fun signedText(kemPub: ByteArray): ByteArray = LABEL + kemPub

    fun publishIfNeeded(ctx: Context) {
        val app = ctx.applicationContext
        if (!ApiClient.isAuthenticated(app)) return
        val (pub, _) = ensureKeys(app) ?: return
        val idPriv = E2EManager.myPrivateKeyBytes(app) ?: return
        val idPub = E2EManager.getMyPublicKey(app) ?: return
        val tag = sha(pub + idPub.toByteArray() + "pq2".toByteArray())
        if (prefs(app).getString("published", null) == tag) return
        val sig = try { ECPrivateKey(idPriv).calculateSignature(signedText(pub)) } catch (_: Exception) { return }
        val pqSig = PqSig.sign(app, signedText(pub)) ?: return
        val ok = ApiClient.post("/api/user/update", JSONObject()
            .put("kemPublicKey", b64(pub)).put("kemSig", b64(sig)).put("kemPqSig", b64(pqSig)), app) != null
        if (ok && PqSig.serverHas(app, "kem_pq_sig", b64(pqSig))) prefs(app).edit().putString("published", tag).apply()
    }

    fun rememberPeer(ctx: Context, hash: String, identityB64: String?, kemB64: String?, sigB64: String?, pqSigB64: String? = null) {
        if (hash.isEmpty()) return
        val kem = unb64(kemB64)
        val sig = unb64(sigB64)
        val id = unb64(identityB64)
        val p = peers(ctx)
        if (kem == null || sig == null || id == null || kem.size != PUB_LEN) return
        val valid = try { ECPublicKey(id).verifySignature(signedText(kem), sig) } catch (_: Exception) { false }
        if (!valid) {
            Log.w(TAG, "Podpis klucza ML-KEM ${hash.take(8)} nieprawidłowy — pomijam")
            return
        }
        val dsa = identityB64?.let { PqSig.peerKey(ctx, hash, it) }
        if (dsa == null) {
            Log.w(TAG, "Brak klucza ML-DSA ${hash.take(8)}, klucz ML-KEM nieprzyjęty")
            return
        }
        val pq = unb64(pqSigB64)
        if (pq == null || !PqSig.verifyRaw(dsa, signedText(kem), pq)) {
            Log.w(TAG, "Podpis ML-DSA klucza ML-KEM ${hash.take(8)} nieprawidłowy — pomijam")
            return
        }
        Log.d(TAG, "Klucz ML-KEM ${hash.take(8)} potwierdzony podpisem ML-DSA")
        p.edit().putString(hash, JSONObject().put("id", identityB64).put("kem", kemB64).toString()).apply()
    }

    fun peerKey(ctx: Context, hash: String, identityB64: String): ByteArray? {
        val raw = peers(ctx).getString(hash, null) ?: return null
        val o = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (o.optString("id") != identityB64) return null
        return unb64(o.optString("kem"))?.takeIf { it.size == PUB_LEN }
    }

    fun encapsulate(theirPub: ByteArray): Encapsulated? = try {
        val enc = MLKEMGenerator(SecureRandom()).generateEncapsulated(MLKEMPublicKeyParameters(params, theirPub))
        Encapsulated(enc.encapsulation, enc.secret)
    } catch (e: Throwable) {
        Log.e(TAG, "Enkapsulacja nieudana: ${e.message}")
        null
    }

    fun decapsulate(ctx: Context, ciphertext: ByteArray): ByteArray? = try {
        val priv = ensureKeys(ctx)?.second ?: return null
        MLKEMExtractor(MLKEMPrivateKeyParameters(params, priv)).extractSecret(ciphertext)
    } catch (e: Throwable) {
        Log.w(TAG, "Dekapsulacja nieudana: ${e.message}")
        null
    }

    private fun sha(b: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }.take(32)
}
