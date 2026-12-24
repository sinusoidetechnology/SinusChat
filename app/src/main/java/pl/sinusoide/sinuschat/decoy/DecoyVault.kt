package pl.sinusoide.sinuschat.decoy

import android.content.Context
import android.util.Base64
import android.util.Log
import org.bouncycastle.crypto.agreement.X25519Agreement
import org.bouncycastle.crypto.digests.SHA256Digest
import org.bouncycastle.crypto.generators.HKDFBytesGenerator
import org.bouncycastle.crypto.params.HKDFParameters
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters
import org.bouncycastle.crypto.params.X25519PublicKeyParameters
import org.bouncycastle.crypto.kems.MLKEMExtractor
import org.bouncycastle.crypto.kems.MLKEMGenerator
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator
import org.bouncycastle.crypto.params.MLKEMParameters
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object DecoyVault {

    private const val TAG = "DecoyVault"
    private const val PREFS = "sinuschat_decoy_vault"
    private const val K_PUB = "pub"
    private const val K_PRIV = "priv"
    private const val L_PRIV = "SinusChat decoy vault v1"
    private const val DIR = "pending"
    private const val FORMER_DIR = "decoy_vault"
    private const val MAX_FILES = 5000
    private const val BATCH = 200
    private const val X_LEN = 32
    private const val CT_LEN = 1568
    private const val IV_LEN = 12
    private const val VERSION: Byte = 1
    private val INFO = "SinusChat decoy vault frame v1".toByteArray(Charsets.UTF_8)
    private val params: MLKEMParameters get() = MLKEMParameters.ml_kem_1024
    private val seq = AtomicLong()

    private fun prefs(ctx: Context) = ctx.applicationContext.sealedPrefs(PREFS)
    private fun dir(ctx: Context) = File(ctx.applicationContext.filesDir, DIR)

    @Synchronized
    fun adoptFormerDir(ctx: Context) {
        val from = File(ctx.filesDir, FORMER_DIR)
        if (!from.exists()) return
        val to = dir(ctx).apply { mkdirs() }
        from.listFiles()?.forEach { it.renameTo(File(to, it.name)) }
        from.delete()
    }

    fun keepDir(ctx: Context) { dir(ctx).mkdirs() }

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)
    private fun unb64(s: String): ByteArray? = runCatching { Base64.decode(s, Base64.NO_WRAP) }.getOrNull()

    private fun privKeys(ctx: Context): ByteArray? =
        prefs(ctx).getString(K_PRIV, null)?.let { DbKeyManager.unseal(L_PRIV, it) }

    @Synchronized
    fun ensureKeys(ctx: Context): Boolean {
        val p = prefs(ctx)
        if (p.contains(K_PUB) && privKeys(ctx)?.also { it.fill(0) } != null) return true
        if (DbKeyManager.realKey() == null) return false
        if (count(ctx) > 0) return false
        return try {
            val rnd = SecureRandom()
            val x = X25519PrivateKeyParameters(rnd)
            val kp = MLKEMKeyPairGenerator().apply { init(MLKEMKeyGenerationParameters(rnd, params)) }.generateKeyPair()
            val pub = x.generatePublicKey().encoded + (kp.public as MLKEMPublicKeyParameters).encoded
            val priv = x.encoded + (kp.private as MLKEMPrivateKeyParameters).encoded
            val sealed = DbKeyManager.seal(L_PRIV, priv) ?: return false
            priv.fill(0)
            p.edit().putString(K_PUB, b64(pub)).putString(K_PRIV, sealed).commit()
        } catch (e: Throwable) {
            Log.e(TAG, "Klucze skrytki nieudane: ${e.message}")
            false
        }
    }

    fun count(ctx: Context): Int = dir(ctx).listFiles { f -> f.name.endsWith(".v") }?.size ?: 0

    @Synchronized
    fun add(ctx: Context, frame: String): Boolean {
        val pub = prefs(ctx).getString(K_PUB, null)?.let(::unb64) ?: return false
        if (pub.size != X_LEN + CT_LEN) return false
        val d = dir(ctx).apply { mkdirs() }
        if ((d.list()?.size ?: 0) >= MAX_FILES) {
            Log.w(TAG, "Skrytka pełna, ramka pominięta")
            return false
        }
        return try {
            val rnd = SecureRandom()
            val eph = X25519PrivateKeyParameters(rnd)
            val ephPub = eph.generatePublicKey().encoded
            val ss1 = ByteArray(32)
            X25519Agreement().apply { init(eph) }.calculateAgreement(X25519PublicKeyParameters(pub, 0), ss1, 0)
            val enc = MLKEMGenerator(rnd).generateEncapsulated(
                MLKEMPublicKeyParameters(params, pub.copyOfRange(X_LEN, pub.size)))
            val ct = enc.encapsulation
            val key = kdf(ss1, enc.secret, ephPub, ct)
            val iv = ByteArray(IV_LEN).also { rnd.nextBytes(it) }
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
            c.updateAAD(ephPub)
            val body = c.doFinal(frame.toByteArray(Charsets.UTF_8))
            key.fill(0); ss1.fill(0)
            val name = "%016d-%09d".format(System.currentTimeMillis(), seq.incrementAndGet() % 1_000_000_000L)
            val tmp = File(d, "$name.tmp")
            tmp.writeBytes(byteArrayOf(VERSION) + ephPub + ct + iv + body)
            tmp.renameTo(File(d, "$name.v"))
        } catch (e: Throwable) {
            Log.e(TAG, "Zapis do skrytki nieudany: ${e.message}")
            false
        }
    }

    @Synchronized
    fun drain(ctx: Context): List<String> {
        if (DbKeyManager.isDecoySession() || DbKeyManager.realKey() == null) return emptyList()
        val files = dir(ctx).listFiles { f -> f.name.endsWith(".v") }?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) { retireIfUnused(ctx); return emptyList() }
        val priv = privKeys(ctx) ?: return emptyList()
        val out = ArrayList<String>()
        try {
            val x = X25519PrivateKeyParameters(priv, 0)
            val kem = MLKEMPrivateKeyParameters(params, priv.copyOfRange(X_LEN, priv.size))
            for (f in files.take(BATCH)) {
                val text = try { open(f.readBytes(), x, kem) } catch (e: Throwable) { null }
                if (text != null) out += text else Log.w(TAG, "Ramka ze skrytki nieczytelna")
                f.delete()
            }
        } finally {
            priv.fill(0)
        }
        dir(ctx).listFiles { f -> f.name.endsWith(".tmp") }?.forEach { it.delete() }
        retireIfUnused(ctx)
        return out
    }

    private fun open(raw: ByteArray, x: X25519PrivateKeyParameters, kem: MLKEMPrivateKeyParameters): String? {
        if (raw.size < 1 + X_LEN + CT_LEN + IV_LEN + 16 || raw[0] != VERSION) return null
        var o = 1
        val ephPub = raw.copyOfRange(o, o + X_LEN); o += X_LEN
        val ct = raw.copyOfRange(o, o + CT_LEN); o += CT_LEN
        val iv = raw.copyOfRange(o, o + IV_LEN); o += IV_LEN
        val ss1 = ByteArray(32)
        X25519Agreement().apply { init(x) }.calculateAgreement(X25519PublicKeyParameters(ephPub, 0), ss1, 0)
        val ss2 = MLKEMExtractor(kem).extractSecret(ct)
        val key = kdf(ss1, ss2, ephPub, ct)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.updateAAD(ephPub)
        val plain = c.doFinal(raw, o, raw.size - o)
        key.fill(0); ss1.fill(0); ss2.fill(0)
        return String(plain, Charsets.UTF_8)
    }

    private fun kdf(ss1: ByteArray, ss2: ByteArray, ephPub: ByteArray, ct: ByteArray): ByteArray {
        val g = HKDFBytesGenerator(SHA256Digest())
        g.init(HKDFParameters(ss1 + ss2, MessageDigest.getInstance("SHA-256").digest(ephPub + ct), INFO))
        return ByteArray(32).also { g.generateBytes(it, 0, it.size) }
    }

    @Synchronized
    fun retireIfUnused(ctx: Context) {
        val p = prefs(ctx)
        val unused = !Decoy.isConfigured(ctx) && count(ctx) == 0
        if (unused) dir(ctx).listFiles()?.forEach { it.delete() }
        if (p.all.isNotEmpty() && unused) pl.sinusoide.sinuschat.crypto.SealedPrefs.delete(ctx, PREFS)
    }
}
