package pl.sinusoide.sinuschat.util

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.messenger.MessageRepository
import pl.sinusoide.sinuschat.setup.SetupActivity
import java.io.File
import java.util.UUID

object ChatThemeSync {

    const val KIND = "chat_theme"
    const val ACTION = "pl.sinusoide.sinuschat.CHAT_THEME"
    const val SYS_TYPE = "sys_theme_change"

    private const val A_PROPOSE = "propose"
    private const val A_ACCEPT = "accept"
    private const val A_DECLINE = "decline"

    fun propose(ctx: Context, conv: String, other: String, theme: String, draft: File?): Boolean {
        val app = ctx.applicationContext
        if (other.isEmpty() || !ChatTheme.isValid(theme)) return false
        val id = UUID.randomUUID().toString()
        val payload = JSONObject().put("a", A_PROPOSE).put("id", id).put("t", theme)
        ChatTheme.clearOutgoing(app, conv)
        if (theme == ChatTheme.CUSTOM) {
            val out = ChatTheme.file(app, conv, ChatTheme.Slot.OUTGOING)
            if (draft == null || !draft.exists()) return false
            draft.copyTo(out, overwrite = true)
            val up = FileUploader.uploadEncryptedFileBlocking(app, out, "theme.jpg", 1) ?: run { out.delete(); return false }
            payload.put("f", up.fileId).put("k", up.fileKey)
        }
        if (!send(app, conv, other, payload)) return false
        ChatTheme.setOutgoing(app, conv, ChatTheme.Request(id, theme, SetupActivity.getUserPhoneHash(app)))
        sys(app, conv, app.getString(R.string.chat_theme_req_sent_sys, reqLabel(app, theme)))
        return true
    }

    fun respond(ctx: Context, conv: String, other: String, accept: Boolean): Boolean {
        val app = ctx.applicationContext
        val r = ChatTheme.incoming(app, conv) ?: return false
        if (!send(app, conv, other, JSONObject().put("a", if (accept) A_ACCEPT else A_DECLINE).put("id", r.id))) return false
        val label = reqLabel(app, r.theme)
        if (accept) {
            ChatTheme.setShared(app, conv, r.theme, ChatTheme.file(app, conv, ChatTheme.Slot.INCOMING))
            sys(app, conv, app.getString(R.string.chat_theme_req_accepted_sys, label))
        } else {
            sys(app, conv, app.getString(R.string.chat_theme_req_declined_sys, label))
        }
        ChatTheme.clearIncoming(app, conv)
        notifyChanged(app, conv)
        return true
    }

    fun onSignal(ctx: Context, conv: String, from: String, payload: JSONObject) {
        val app = ctx.applicationContext
        if (conv.startsWith("g_") || from.isEmpty()) return
        if (conv != MessageRepository.conversationId(SetupActivity.getUserPhoneHash(app), from)) return
        val id = payload.optString("id")
        if (id.isEmpty() || id.length > 64) return
        when (payload.optString("a")) {
            A_PROPOSE -> {
                val theme = payload.optString("t")
                if (!ChatTheme.isValid(theme)) return
                ChatTheme.clearIncoming(app, conv)
                if (theme == ChatTheme.CUSTOM) {
                    val fid = payload.optString("f")
                    val fkey = payload.optString("k")
                    if (fid.isEmpty() || fkey.isEmpty()) return
                    val target = ChatTheme.file(app, conv, ChatTheme.Slot.INCOMING)
                    if (!FileUploader.downloadDecryptToFile(app, fid, fkey, target, MediaIo::sealForDevice) || !isImage(target)) {
                        target.delete(); return
                    }
                }
                ChatTheme.setIncoming(app, conv, ChatTheme.Request(id, theme, from))
                val name = ContactCache.getName(app, from) ?: app.getString(R.string.chat_partner)
                sys(app, conv, app.getString(R.string.chat_theme_req_received_sys, name, reqLabel(app, theme)))
                MessageNotifier.showDecision(app, conv, from, app.getString(R.string.notif_decision_theme))
                notifyChanged(app, conv)
            }
            A_ACCEPT, A_DECLINE -> {
                val out = ChatTheme.outgoing(app, conv) ?: return
                if (out.id != id) return
                val label = reqLabel(app, out.theme)
                val text = if (payload.optString("a") == A_ACCEPT) {
                    ChatTheme.setShared(app, conv, out.theme, ChatTheme.file(app, conv, ChatTheme.Slot.OUTGOING))
                    app.getString(R.string.chat_theme_req_accepted_sys, label)
                } else app.getString(R.string.chat_theme_req_declined_sys, label)
                sys(app, conv, text)
                MessageNotifier.showChatInfo(app, conv, from, text)
                ChatTheme.clearOutgoing(app, conv)
                notifyChanged(app, conv)
            }
        }
    }

    fun reqLabel(ctx: Context, id: String): String =
        if (id == ChatTheme.NONE) ctx.getString(R.string.chat_theme_default) else ChatTheme.label(ctx, id)

    private fun isImage(f: File): Boolean {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        MediaIo.decode(f, o)
        return o.outWidth in 1..8000 && o.outHeight in 1..8000
    }

    private fun send(ctx: Context, conv: String, other: String, payload: JSONObject): Boolean {
        val body = JSONObject()
            .put("conversationId", conv)
            .put("messageId", UUID.randomUUID().toString())
            .put("kind", KIND)
            .put("recipientHash", other)
            .put("payloadB64", Base64.encodeToString(payload.toString().toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
        return pl.sinusoide.sinuschat.crypto.SealedSender.post(ctx, body) != null
    }

    private fun sys(ctx: Context, conv: String, text: String) {
        MessageRepository.insertIncomingMessageBlocking(ctx, MessageEntity(
            id = "sys_theme_${System.currentTimeMillis()}_${(0..9999).random()}",
            conversationId = conv, senderHash = "",
            text = text,
            timestampMs = System.currentTimeMillis(),
            type = SYS_TYPE,
            isSystemMessage = true, status = MessageEntity.STATUS_READ
        ))
    }

    private fun notifyChanged(ctx: Context, conv: String) {
        ctx.sendBroadcast(Intent(ACTION).setPackage(ctx.packageName).putExtra("conversationId", conv))
    }
}
