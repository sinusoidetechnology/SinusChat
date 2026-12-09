package pl.sinusoide.sinuschat.push

import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import pl.sinusoide.sinuschat.util.LinkLog
import pl.sinusoide.sinuschat.util.NotificationPrefs

class FcmService : FirebaseMessagingService() {

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(base))
    }

    override fun onNewToken(token: String) {
        PushManager.onNewToken(this, token)
    }

    override fun onMessageReceived(message: RemoteMessage) {
        if (NotificationPrefs.pushMode(this) != NotificationPrefs.PushMode.FCM) return
        Log.d("FcmService", "FCM wake")
        if (message.priority != message.originalPriority) LinkLog.addThrottled(this, "fcm", "Google obniżył priorytet")
        val prio = when (message.priority) {
            RemoteMessage.PRIORITY_HIGH -> "high"
            RemoteMessage.PRIORITY_NORMAL -> "normal"
            else -> "?"
        }
        val lateSec = if (message.sentTime > 0L) (System.currentTimeMillis() - message.sentTime) / 1000 else -1L
        PushWake.handle(this, "fcm", message.data["w"] != "0", prio + if (lateSec > 5) " late ${lateSec}s" else "")
    }
}
