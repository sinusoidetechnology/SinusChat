package pl.sinusoide.sinuschat.crypto

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.SecretKeySpec

object PinTie {

    private const val TAG = "PinTie"
    private const val ANDROID_KS = "AndroidKeyStore"
    private const val ALIAS = "sinus_pin_mac"
    private val KEK = "kek:".toByteArray(Charsets.UTF_8)

    fun mac(message: ByteArray): ByteArray? = try {
        val ks = KeyStore.getInstance(ANDROID_KS).apply { load(null) }
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_HMAC_SHA256, ANDROID_KS)
                .apply { init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).build()) }
                .generateKey()
        }
        Mac.getInstance("HmacSHA256").run {
            init(ks.getKey(ALIAS, null) as SecretKey)
            doFinal(message)
        }
    } catch (e: Throwable) {
        Log.e(TAG, "Klucz PIN-u: ${e.javaClass.simpleName} ${e.message}")
        null
    }

    fun tie(key: SecretKey): SecretKey? = mac(KEK + key.encoded)?.let { SecretKeySpec(it, "AES") }
}
