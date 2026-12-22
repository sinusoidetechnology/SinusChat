package pl.sinusoide.sinuschat.bt

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import androidx.core.content.ContextCompat
import org.json.JSONObject
import pl.sinusoide.sinuschat.crypto.SecurePrefs

object BtStore {

    const val CONV_PREFIX = "bt_"
    const val ID_PREFIX = "bt_"
    private const val PREFS = "bt_peers"

    class Peer(
        val hash: String,
        val pairKey: ByteArray?,
        val active: Boolean,
        val pairedAt: Long,
        val seenAt: Long
    ) {
        val paired: Boolean get() = pairKey != null
    }

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)

    private fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.NO_WRAP)

    private fun parse(hash: String, raw: String?): Peer? {
        val o = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return null
        val key = o.optString("k").takeIf { it.isNotEmpty() }?.let {
            runCatching { Base64.decode(it, Base64.NO_WRAP) }.getOrNull()
        }?.takeIf { it.size == 32 }
        return Peer(hash, key, o.optBoolean("a", false) && key != null, o.optLong("p", 0L), o.optLong("s", 0L))
    }

    fun peer(ctx: Context, hash: String): Peer? =
        if (hash.isEmpty()) null else parse(hash, prefs(ctx).getString(hash, null))

    fun peers(ctx: Context): List<Peer> =
        prefs(ctx).all.mapNotNull { (k, v) -> parse(k, v as? String) }

    @Synchronized
    private fun edit(ctx: Context, hash: String, block: (JSONObject) -> Unit) {
        val p = prefs(ctx)
        val o = p.getString(hash, null)?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
        block(o)
        p.edit().putString(hash, o.toString()).apply()
    }

    fun setPaired(ctx: Context, hash: String, key: ByteArray) =
        edit(ctx, hash) { it.put("k", b64(key)).put("p", System.currentTimeMillis()).put("a", true) }

    fun setActive(ctx: Context, hash: String, on: Boolean) = edit(ctx, hash) { it.put("a", on) }

    fun setSeen(ctx: Context, hash: String) {
        if (prefs(ctx).contains(hash)) edit(ctx, hash) { it.put("s", System.currentTimeMillis()) }
    }

    fun remove(ctx: Context, hash: String) {
        prefs(ctx).edit().remove(hash).apply()
    }

    fun convId(myHash: String, other: String): String =
        if (myHash < other) "${myHash}_${other}" else "${other}_${myHash}"

    fun separateConv(myHash: String, other: String): String = CONV_PREFIX + convId(myHash, other)

    fun isSeparate(convId: String): Boolean = convId.startsWith(CONV_PREFIX)

    fun deviceName(ctx: Context): String =
        runCatching { android.provider.Settings.Global.getString(ctx.contentResolver, android.provider.Settings.Global.DEVICE_NAME) }
            .getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(Build.MANUFACTURER?.replaceFirstChar { it.uppercase() }, Build.MODEL)
                .joinToString(" ").let { full -> if (Build.MODEL?.startsWith(Build.MANUFACTURER ?: "", true) == true) Build.MODEL else full }

    fun supported(ctx: Context): Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
            ctx.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    fun permissions(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.BLUETOOTH_ADVERTISE
        ) else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)

    fun hasPermissions(ctx: Context): Boolean = permissions().all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }
}
