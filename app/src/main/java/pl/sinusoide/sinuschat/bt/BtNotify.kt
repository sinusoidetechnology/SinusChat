package pl.sinusoide.sinuschat.bt

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.MessageNotifier
import pl.sinusoide.sinuschat.util.NotificationPrefs

object BtNotify {

    fun message(c: Context, hash: String, conv: String, text: String) {
        if (pl.sinusoide.sinuschat.util.MuteSettings.isMuted(c, conv)) return
        val ctx = LocaleManager.wrap(c)
        MessageNotifier.createChannel(c)
        val name = ContactCache.getName(c, hash) ?: ctx.getString(R.string.user_generic)
        val mode = NotificationPrefs.preview(c)
        val title = if (mode == NotificationPrefs.Preview.HIDDEN) ctx.getString(R.string.app_name)
            else ctx.getString(R.string.bt_notif_title, name)
        val body = if (mode == NotificationPrefs.Preview.FULL) text else ctx.getString(R.string.new_message)
        val pi = PendingIntent.getActivity(
            c, conv.hashCode(), BtChatActivity.intent(c, hash).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val n = NotificationCompat.Builder(c, MessageNotifier.channelId(c))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setColor(0xFF5288C1.toInt())
            .setSilent(NotificationPrefs.silentMessage(c))
            .build()
        runCatching { NotificationManagerCompat.from(c).notify(conv.hashCode(), n) }
    }

    fun cancel(c: Context, conv: String) {
        runCatching { NotificationManagerCompat.from(c).cancel(conv.hashCode()) }
    }
}
