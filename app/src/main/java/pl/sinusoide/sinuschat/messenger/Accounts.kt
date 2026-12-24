package pl.sinusoide.sinuschat.messenger

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle
import org.json.JSONObject
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.link.AccountCard
import pl.sinusoide.sinuschat.util.DownloadsSaver
import java.io.File
import java.util.UUID

object Accounts {

    private const val WIRE = "acct"
    const val KEY_MIME = "application/octet-stream"

    fun of(m: MessageEntity): AccountCard? =
        if (m.type == MessageEntity.TYPE_ACCOUNT) AccountCard.read(m.account) else null

    fun entity(
        ctx: Context, conversationId: String, myHash: String, card: AccountCard,
        replyToId: String? = null, replyToText: String? = null, id: String? = null
    ) = MessageEntity(
        id = id ?: UUID.randomUUID().toString(),
        conversationId = conversationId,
        senderHash = myHash,
        text = ctx.getString(R.string.acct_title),
        timestampMs = System.currentTimeMillis(),
        status = MessageEntity.STATUS_PENDING,
        type = MessageEntity.TYPE_ACCOUNT,
        replyToId = replyToId,
        replyToText = replyToText,
        account = card.toJson()
    )

    fun wireType(m: MessageEntity): String = if (m.type == MessageEntity.TYPE_ACCOUNT) MessageEntity.TYPE_TEXT else m.type

    fun wireText(ctx: Context, m: MessageEntity): String =
        if (m.type == MessageEntity.TYPE_ACCOUNT) ctx.getString(R.string.acct_update) else m.text

    fun wire(m: MessageEntity): JSONObject? = of(m)?.let { JSONObject(it.toJson()) }

    fun putInto(o: JSONObject, m: MessageEntity) {
        wire(m)?.let { o.put(WIRE, it) }
        SitePreviews.putInto(o, m)
    }

    fun receive(ctx: Context, m: MessageEntity, from: JSONObject?): MessageEntity {
        if (m.type != MessageEntity.TYPE_TEXT) return m
        val card = AccountCard.parse(from?.optJSONObject(WIRE)?.toString()) ?: return SitePreviews.receive(m, from)
        return m.copy(type = MessageEntity.TYPE_ACCOUNT, text = ctx.getString(R.string.acct_title), account = card.toJson(),
            trOrig = null, trLocal = null, trFrom = null, trTo = null)
    }

    fun receive(ctx: Context, m: MessageEntity, side: String?): MessageEntity =
        receive(ctx, m, side?.let { runCatching { JSONObject(it) }.getOrNull() })

    fun kindLabel(kind: String): Int = when (kind) {
        AccountCard.EMAIL -> R.string.acct_email
        AccountCard.PHONE -> R.string.acct_phone
        AccountCard.ID -> R.string.acct_id
        else -> R.string.acct_name
    }

    fun saveKey(ctx: Context, card: AccountCard): Boolean {
        val data = card.fileBytes() ?: return false
        val file = File(ctx.cacheDir, "key_" + UUID.randomUUID())
        return try {
            pl.sinusoide.sinuschat.util.MediaIo.sealTemp(file) { it.write(data) }
            DownloadsSaver.save(ctx, file, AccountCard.safeName(card.fileName), KEY_MIME) != null
        } catch (_: Exception) {
            false
        } finally {
            file.delete()
        }
    }

    fun copySecret(ctx: Context, text: String) {
        val clip = ClipData.newPlainText("SinusChat", text)
        clip.description.extras = PersistableBundle().apply {
            putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE
                else "android.content.extra.IS_SENSITIVE", true)
        }
        ctx.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }
}
