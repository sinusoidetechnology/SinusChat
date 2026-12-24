package pl.sinusoide.sinuschat.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.security.keystore.KeyProperties
import android.util.Log
import pl.sinusoide.sinuschat.util.AppProcess
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

object DeviceVault {

    private const val TAG = "DeviceVault"
    private const val ANDROID_KS = "AndroidKeyStore"
    private const val ALIAS = "sinus_device_vault"
    private const val DIR = "vault"
    private const val ROOT = "root"
    private const val ROOT_LEN = 32
    private const val IV_LEN = 12
    private const val TAG_BITS = 128
    private const val VERSION: Byte = 1
    private const val TRIES = 6
    private const val LOST_AFTER = 4
    private const val WAIT_MS = 150L

    class UnavailableException(cause: Throwable?) : IllegalStateException("Magazyn kluczy telefonu nie odpowiada", cause)

    @Volatile private var root: ByteArray? = null

    fun dir(ctx: Context): File = File(ctx.noBackupFilesDir, DIR)

    fun key(ctx: Context, label: String): ByteArray = mac(root(ctx), label)

    fun fileFor(ctx: Context, label: String): File =
        File(dir(ctx), key(ctx, "file|$label").copyOf(16).joinToString("") { "%02x".format(it) })

    fun seal(ctx: Context, label: String, plain: ByteArray): ByteArray {
        val iv = ByteArray(IV_LEN).also { SecureRandom().nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key(ctx, "data|$label"), "AES"), GCMParameterSpec(TAG_BITS, iv))
        c.updateAAD(label.toByteArray(Charsets.UTF_8))
        return byteArrayOf(VERSION) + iv + c.doFinal(plain)
    }

    fun open(ctx: Context, label: String, sealed: ByteArray): ByteArray? {
        if (sealed.size < 1 + IV_LEN + TAG_BITS / 8 || sealed[0] != VERSION) return null
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key(ctx, "data|$label"), "AES"), GCMParameterSpec(TAG_BITS, sealed, 1, IV_LEN))
        c.updateAAD(label.toByteArray(Charsets.UTF_8))
        return try { c.doFinal(sealed, 1 + IV_LEN, sealed.size - 1 - IV_LEN) } catch (_: AEADBadTagException) { null }
    }

    fun write(file: File, bytes: ByteArray) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        try {
            FileOutputStream(tmp).use { out ->
                out.write(bytes)
                out.flush()
                out.fd.sync()
            }
            if (!tmp.renameTo(file)) throw IOException("Nie udało się podmienić ${file.name}")
        } catch (e: Throwable) {
            tmp.delete()
            throw e
        }
    }

    @Synchronized
    fun wipe(ctx: Context) {
        dir(ctx).deleteRecursively()
        try {
            val ks = KeyStore.getInstance(ANDROID_KS).apply { load(null) }
            if (ks.containsAlias(ALIAS)) ks.deleteEntry(ALIAS)
        } catch (e: Throwable) { Log.w(TAG, "Klucz magazynu nie usunięty: ${e.message}") }
    }

    private fun root(ctx: Context): ByteArray = root ?: synchronized(this) {
        root ?: load(ctx).also { root = it }
    }

    private fun load(ctx: Context): ByteArray {
        val file = File(dir(ctx), ROOT)
        if (!file.exists()) return create(ctx, file)
        val raw = file.readBytes()
        var missing = 0
        var refused = 0
        var last: Throwable? = null
        for (n in 1..TRIES) {
            try {
                val key = keystoreKey()
                if (key != null) return unwrap(key, raw)
                missing++
            } catch (e: Throwable) {
                last = e
                if (e is AEADBadTagException || e is KeyPermanentlyInvalidatedException || e is IndexOutOfBoundsException) refused++
                Log.w(TAG, "Keystore, próba $n: ${e.javaClass.simpleName} ${e.message}")
            }
            if (missing >= LOST_AFTER || refused >= LOST_AFTER) {
                Log.e(TAG, "Klucz telefonu przepadł, zakładam nowy magazyn")
                return create(ctx, file)
            }
            try { Thread.sleep(WAIT_MS * n) } catch (_: InterruptedException) {}
        }
        throw UnavailableException(last)
    }

    private fun create(ctx: Context, file: File): ByteArray {
        if (!AppProcess.isMain(ctx)) throw UnavailableException(null)
        dir(ctx).listFiles()?.forEach { it.delete() }
        var last: Throwable? = null
        for (n in 1..TRIES) {
            try {
                val fresh = ByteArray(ROOT_LEN).also { SecureRandom().nextBytes(it) }
                KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KS).apply {
                    init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                        .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                        .setKeySize(256)
                        .build())
                }.generateKey()
                val key = keystoreKey() ?: throw IllegalStateException("brak klucza Keystore")
                val c = Cipher.getInstance("AES/GCM/NoPadding")
                c.init(Cipher.ENCRYPT_MODE, key)
                val iv = c.iv
                write(file, byteArrayOf(VERSION, iv.size.toByte()) + iv + c.doFinal(fresh))
                if (!unwrap(key, file.readBytes()).contentEquals(fresh)) throw IllegalStateException("klucz nie wraca")
                return fresh
            } catch (e: Throwable) {
                last = e
                Log.w(TAG, "Zakładanie magazynu, próba $n: ${e.javaClass.simpleName} ${e.message}")
                file.delete()
            }
            try { Thread.sleep(WAIT_MS * n) } catch (_: InterruptedException) {}
        }
        throw UnavailableException(last)
    }

    private fun unwrap(key: SecretKey, raw: ByteArray): ByteArray {
        if (raw.size < 2 || raw[0] != VERSION) throw IndexOutOfBoundsException("nagłówek")
        val ivLen = raw[1].toInt()
        if (ivLen !in 12..16 || raw.size < 2 + ivLen + ROOT_LEN) throw IndexOutOfBoundsException("rozmiar")
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, raw, 2, ivLen))
        return c.doFinal(raw, 2 + ivLen, raw.size - 2 - ivLen)
    }

    private fun keystoreKey(): SecretKey? =
        KeyStore.getInstance(ANDROID_KS).apply { load(null) }.getKey(ALIAS, null) as? SecretKey

    private fun mac(key: ByteArray, label: String): ByteArray = Mac.getInstance("HmacSHA256").run {
        init(SecretKeySpec(key, "HmacSHA256"))
        doFinal(label.toByteArray(Charsets.UTF_8))
    }
}
