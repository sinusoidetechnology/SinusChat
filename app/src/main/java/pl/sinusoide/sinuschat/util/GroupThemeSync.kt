package pl.sinusoide.sinuschat.util

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Log
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.crypto.ProfileCrypto
import pl.sinusoide.sinuschat.crypto.SecurePrefs
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.messenger.HiddenGroups
import pl.sinusoide.sinuschat.messenger.MessageRepository
import java.io.File

object GroupThemeSync {

    private const val TAG = "GroupThemeSync"
    private const val PREFS = "group_theme_applied"
    private const val MAX_BYTES = 2_900_000
    private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

    private fun prefs(ctx: Context) = SecurePrefs.get(ctx.applicationContext, PREFS)

    private fun tagOf(info: JSONObject): String? {
        if (!info.has("theme")) return null
        val id = info.optString("theme")
        if (!ChatTheme.isValid(id)) return null
        return id + "|" + if (id == ChatTheme.CUSTOM) info.optString("themeImg") else ""
    }

    fun setForAll(ctx: Context, groupId: String, id: String, draft: File?): Boolean {
        val app = ctx.applicationContext
        if (!HiddenGroups.isHidden(groupId) || !ChatTheme.isValid(id)) return false
        val master = HiddenGroups.master(app, groupId) ?: return false
        var url = ""
        if (id == ChatTheme.CUSTOM) {
            val bytes = draft?.takeIf { it.exists() }?.let { MediaIo.readBytes(it) } ?: return false
            if (bytes.size > MAX_BYTES) return false
            url = FileUploader.uploadGroupBlobBlocking(app, ProfileCrypto.sealBlob(master, bytes)) ?: return false
        }
        val info = JSONObject().put("theme", id).put("themeImg", url)
        if (!HiddenGroups.setInfo(app, groupId, info)) return false
        synchronized(locks.getOrPut(groupId) { Any() }) {
            ChatTheme.setShared(app, groupId, id, draft)
            prefs(app).edit().putString(groupId, tagOf(info)).apply()
        }
        sys(app, groupId, app.getString(R.string.group_theme_set_sys, ChatThemeSync.reqLabel(app, id)))
        notifyChanged(app, groupId)
        return true
    }

    fun reconcileAsync(ctx: Context, groupId: String, info: JSONObject) {
        val tag = tagOf(info) ?: return
        val app = ctx.applicationContext
        if (prefs(app).getString(groupId, null) == tag) return
        val snapshot = JSONObject(info.toString())
        AppExecutor.io { reconcile(app, groupId, snapshot) }
    }

    private fun reconcile(app: Context, groupId: String, info: JSONObject) = synchronized(locks.getOrPut(groupId) { Any() }) {
        val tag = tagOf(info) ?: return@synchronized
        if (prefs(app).getString(groupId, null) == tag) return@synchronized
        val id = info.optString("theme")
        var file: File? = null
        if (id == ChatTheme.CUSTOM) {
            val master = HiddenGroups.master(app, groupId) ?: return@synchronized
            val url = info.optString("themeImg").takeIf { it.startsWith("https://") } ?: return@synchronized
            val target = ChatTheme.file(app, groupId, ChatTheme.Slot.INCOMING)
            val blob = try {
                pl.sinusoide.sinuschat.network.ApiClient.httpClient(app)
                    .newCall(okhttp3.Request.Builder().url(url).build()).execute().use { r ->
                        if (!r.isSuccessful) null else r.body?.bytes()
                    }
            } catch (e: Exception) { Log.w(TAG, "Pobieranie motywu: ${e.message}"); null } ?: return@synchronized
            if (blob.size > MAX_BYTES + 64) return@synchronized
            val plain = ProfileCrypto.openBlob(master, blob) ?: return@synchronized
            MediaIo.sealForDevice(target) { it.write(plain) }
            if (!isImage(target)) { target.delete(); return@synchronized }
            file = target
        }
        ChatTheme.setShared(app, groupId, id, file)
        prefs(app).edit().putString(groupId, tag).apply()
        notifyChanged(app, groupId)
    }

    fun forget(ctx: Context, groupId: String) {
        prefs(ctx).edit().remove(groupId).apply()
    }

    private fun isImage(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        MediaIo.decode(f, o)
        return o.outWidth in 1..8000 && o.outHeight in 1..8000
    }

    private fun sys(ctx: Context, conv: String, text: String) {
        MessageRepository.insertIncomingMessageBlocking(ctx, MessageEntity(
            id = "sys_theme_${System.currentTimeMillis()}_${(0..9999).random()}",
            conversationId = conv, senderHash = "",
            text = text,
            timestampMs = System.currentTimeMillis(),
            type = ChatThemeSync.SYS_TYPE,
            isSystemMessage = true, status = MessageEntity.STATUS_READ
        ))
    }

    private fun notifyChanged(ctx: Context, conv: String) {
        ctx.sendBroadcast(Intent(ChatThemeSync.ACTION).setPackage(ctx.packageName).putExtra("conversationId", conv))
    }
}
