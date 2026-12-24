package pl.sinusoide.sinuschat.util

import android.content.Context
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.data.MessageEntity

object KeyChangeNotice {

    private val noticeAt = ThreadLocal<Long?>()
    private val lock = Any()

    fun <T> at(timeMs: Long, block: () -> T): T {
        val prev = noticeAt.get()
        noticeAt.set(timeMs.takeIf { it > 0L })
        try { return block() } finally { noticeAt.set(prev) }
    }

    fun note(context: Context, hash: String, key: String) {
        if (hash.isEmpty() || key.isEmpty()) return
        val app = context.applicationContext
        val stamp = noticeAt.get() ?: System.currentTimeMillis()
        val replaced = synchronized(lock) {
            val shown = SecurityUtils.seenKey(app, hash)
            if (shown == key) return
            val echo = SecurityUtils.isRecentKey(app, hash, key)
            SecurityUtils.storeSeenKey(app, hash, key)
            if (shown == null) return
            SecurityUtils.rememberReplacedKey(app, hash, shown)
            if (echo) return
            shown
        }
        val me = pl.sinusoide.sinuschat.setup.SetupActivity.getUserPhoneHash(app)
        if (me.isEmpty() || me == hash) return
        val convId = pl.sinusoide.sinuschat.messenger.MessageRepository.conversationId(me, hash)
        DeliveryTrace.add(app, "key-change notice")
        AppExecutor.local {
            try {
                val dao = pl.sinusoide.sinuschat.data.SinusChatDatabase.getInstance(app).messageDao()
                if (dao.getLastMessage(convId, System.currentTimeMillis())?.type == "sys_key_change") return@local
                dao.insert(MessageEntity(
                    id = "sys_keychange_${hash}_$stamp",
                    conversationId = convId, senderHash = "",
                    text = app.getString(R.string.safety_number_changed_sys_msg),
                    timestampMs = stamp, type = "sys_key_change",
                    isSystemMessage = true, status = MessageEntity.STATUS_READ))
            } catch (_: Exception) {
                synchronized(lock) {
                    if (SecurityUtils.seenKey(app, hash) == key) SecurityUtils.storeSeenKey(app, hash, replaced)
                }
                return@local
            }
            try {
                app.sendBroadcast(android.content.Intent("pl.sinusoide.sinuschat.REFRESH_CONVERSATIONS").setPackage(app.packageName))
                MessageNotifier.showChatInfo(app, convId, hash, app.getString(R.string.notif_info_key_changed))
            } catch (_: Exception) {}
        }
    }
}
