package pl.sinusoide.sinuschat.util

import android.content.Context
import java.math.BigInteger
import java.security.MessageDigest
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object SecurityUtils {

    private const val PREFS  = "sinuschat_key_tracker"
    private const val LEGACY = "ekey_"
    private const val SEEN = "seen_"
    private const val VERIFIED = "ver_"
    private const val PAST = "past_"
    private const val HELD = "held_"
    private const val HELD_MAX = 200

    private fun prefs(context: Context) = context.sealedPrefs(PREFS)

    fun seenKey(context: Context, contactHash: String): String? {
        val p = prefs(context)
        return p.getString(SEEN + contactHash, null)?.takeIf { it.isNotEmpty() }
            ?: p.getString(LEGACY + contactHash, null)?.takeIf { it.isNotEmpty() }
    }

    fun storeSeenKey(context: Context, contactHash: String, publicKeyBase64: String) {
        prefs(context).edit().putString(SEEN + contactHash, publicKeyBase64).remove(LEGACY + contactHash).commit()
    }

    fun isRecentKey(context: Context, contactHash: String, key: String): Boolean =
        KeyHistory.isEcho(prefs(context).getString(PAST + contactHash, null), key, System.currentTimeMillis())

    fun rememberReplacedKey(context: Context, contactHash: String, key: String) {
        val p = prefs(context)
        p.edit().putString(PAST + contactHash,
            KeyHistory.push(p.getString(PAST + contactHash, null), key, System.currentTimeMillis())).commit()
    }

    fun verifiedKey(context: Context, contactHash: String): String? =
        prefs(context).getString(VERIFIED + contactHash, null)?.takeIf { it.isNotEmpty() }

    fun setVerified(context: Context, contactHash: String, publicKeyBase64: String?) {
        val e = prefs(context).edit()
        if (publicKeyBase64.isNullOrEmpty()) e.remove(VERIFIED + contactHash) else e.putString(VERIFIED + contactHash, publicKeyBase64)
        e.apply()
        if (!publicKeyBase64.isNullOrEmpty()) KeyGate.onConfirmed(context, contactHash)
    }

    internal fun mergeHeld(old: String?, ids: List<String>): String =
        (old.orEmpty().split('\n').filter { it.isNotEmpty() } + ids.filter { it.isNotEmpty() && '\n' !in it })
            .distinct().takeLast(HELD_MAX).joinToString("\n")

    @Synchronized
    fun holdResend(context: Context, contactHash: String, ids: List<String>) {
        val p = prefs(context)
        p.edit().putString(HELD + contactHash, mergeHeld(p.getString(HELD + contactHash, null), ids)).commit()
    }

    fun heldResends(context: Context): List<String> =
        prefs(context).all.keys.filter { it.startsWith(HELD) }.map { it.removePrefix(HELD) }

    @Synchronized
    fun takeHeldResend(context: Context, contactHash: String): List<String> {
        val p = prefs(context)
        val ids = p.getString(HELD + contactHash, null).orEmpty().split('\n').filter { it.isNotEmpty() }
        p.edit().remove(HELD + contactHash).commit()
        return ids
    }

    class Safety(val rows: List<String>, val otherKey: String)

    fun safetyKey(identity: String, dsa: ByteArray): String =
        identity + "|" + MessageDigest.getInstance("SHA-256").digest(dsa).joinToString("") { "%02x".format(it) }

    private fun sideFingerprint(identity: String, dsa: ByteArray): ByteArray {
        val md = MessageDigest.getInstance("SHA-512")
        md.update("SinusChat-SN2".toByteArray(Charsets.UTF_8))
        md.update(android.util.Base64.decode(identity, android.util.Base64.DEFAULT))
        md.update(dsa)
        return md.digest()
    }

    fun generateSafetyNumber(myId: String, myDsa: ByteArray, otherId: String, otherDsa: ByteArray): List<String> {
        val a = sideFingerprint(myId, myDsa)
        val b = sideFingerprint(otherId, otherDsa)
        val (first, second) = if (BigInteger(1, a) <= BigInteger(1, b)) a to b else b to a
        val hash = MessageDigest.getInstance("SHA-512").digest(first + second)
        val groups = (0 until 12).map { i ->
            var v = 0L
            for (j in 0 until 5) v = (v shl 8) or (hash[i * 5 + j].toLong() and 0xff)
            String.format(java.util.Locale.ROOT, "%05d", v % 100000)
        }
        return groups.chunked(3).map { row -> row.joinToString("  ") }
    }

    fun loadSafety(context: Context, me: String, other: String): Safety? {
        if (me.isEmpty() || other.isEmpty()) return null
        val myId = pl.sinusoide.sinuschat.crypto.E2EManager.getMyPublicKey(context) ?: return null
        val myDsa = pl.sinusoide.sinuschat.crypto.PqSig.myPub(context) ?: return null
        val otherId = pl.sinusoide.sinuschat.crypto.E2EManager.fetchAndCacheKey(context, other) ?: return null
        val otherDsa = pl.sinusoide.sinuschat.crypto.PqSig.peerKey(context, other, otherId) ?: return null
        return Safety(generateSafetyNumber(myId, myDsa, otherId, otherDsa), safetyKey(otherId, otherDsa))
    }

    fun currentSafetyKey(context: Context, other: String): String? {
        val otherId = pl.sinusoide.sinuschat.crypto.E2EManager.fetchAndCacheKey(context, other) ?: return null
        val otherDsa = pl.sinusoide.sinuschat.crypto.PqSig.peerKey(context, other, otherId) ?: return null
        return safetyKey(otherId, otherDsa)
    }
}
