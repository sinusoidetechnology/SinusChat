package pl.sinusoide.sinuschat.call

import android.content.Context
import android.util.Base64
import pl.sinusoide.sinuschat.crypto.E2EManager
import pl.sinusoide.sinuschat.crypto.PqKem
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.PeerKeyCache
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object CallFrameKeys {

    const val FIELD_KEY = "fk"
    const val FIELD_KEM = "fkq"
    const val FIELD_ACK = "fke"
    private const val KEY_LEN = 32
    private val SALT = "SinusChat call frame pq v1".toByteArray()

    class Wrapped(val key: ByteArray, val seed: ByteArray, val ciphertext: ByteArray)

    private val pending = ConcurrentHashMap<String, Pair<ByteArray, Long>>()

    fun newKey(): ByteArray = ByteArray(KEY_LEN).also { SecureRandom().nextBytes(it) }

    fun encode(key: ByteArray): String = Base64.encodeToString(key, Base64.NO_WRAP)

    fun decode(value: String?): ByteArray? = value?.takeIf { it.isNotEmpty() }?.let {
        runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()?.takeIf { k -> k.size == KEY_LEN }
    }

    private fun derive(seed: ByteArray, secret: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(SALT, "HmacSHA256"))
        val prk = mac.doFinal(seed + secret)
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        return mac.doFinal(byteArrayOf(1)).copyOf(KEY_LEN)
    }

    fun wrap(ctx: Context, peer: String): Wrapped? {
        val app = ctx.applicationContext
        val id = PeerKeyCache.getKey(app, peer)
        val kem = id?.let { PqKem.peerKey(app, peer, it) }
        if (kem == null) {
            AppExecutor.io { runCatching { E2EManager.fetchAndCacheKey(app, peer) } }
            return null
        }
        val enc = PqKem.encapsulate(kem) ?: return null
        val seed = newKey()
        return Wrapped(derive(seed, enc.secret), seed, enc.ciphertext)
    }

    fun unwrap(ctx: Context, seedB64: String?, ciphertextB64: String?): ByteArray? {
        val seed = decode(seedB64) ?: return null
        val ct = ciphertextB64?.takeIf { it.isNotEmpty() }?.let {
            runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
        }?.takeIf { it.size == PqKem.CT_LEN } ?: return null
        val secret = PqKem.decapsulate(ctx.applicationContext, ct) ?: return null
        return derive(seed, secret)
    }

    fun put(conversationId: String, key: ByteArray) {
        val now = System.currentTimeMillis()
        pending.entries.removeAll { now - it.value.second > 120_000L }
        pending[conversationId] = key to now
    }

    fun take(conversationId: String): ByteArray? = pending.remove(conversationId)?.first

    fun peek(conversationId: String): ByteArray? = pending[conversationId]?.first
}
