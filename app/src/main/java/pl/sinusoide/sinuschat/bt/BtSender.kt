package pl.sinusoide.sinuschat.bt

import android.content.Context
import pl.sinusoide.sinuschat.data.MessageEntity
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.link.LinkCrypto
import pl.sinusoide.sinuschat.util.AppExecutor

object BtSender {

    fun newId(): String = BtStore.ID_PREFIX + LinkCrypto.randomBytes(12).joinToString("") { "%02x".format(it) }

    fun send(ctx: Context, myHash: String, hash: String, text: String, replyId: String? = null, replyText: String? = null) {
        val app = ctx.applicationContext
        val conv = BtStore.separateConv(myHash, hash)
        val msg = MessageEntity(
            id = newId(), conversationId = conv, senderHash = myHash, text = text,
            timestampMs = System.currentTimeMillis(), status = MessageEntity.STATUS_PENDING,
            replyToId = replyId, replyToText = replyText
        )
        AppExecutor.io {
            val dao = runCatching { SinusChatDatabase.getInstance(app).messageDao() }.getOrNull() ?: return@io
            dao.insert(msg)
            BtLink.init(app)
            if (BtLink.send(hash, msg)) {
                if (dao.getById(msg.id)?.status == MessageEntity.STATUS_PENDING) dao.updateStatus(msg.id, MessageEntity.STATUS_SENT)
            }
            else BtService.sync(app)
        }
    }
}
