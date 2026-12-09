package pl.sinusoide.sinuschat.push

import org.json.JSONObject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushEndpoint
import org.unifiedpush.android.connector.data.PushMessage
import pl.sinusoide.sinuschat.util.LinkLog
import pl.sinusoide.sinuschat.util.NotificationPrefs

class UpService : PushService() {

    override fun attachBaseContext(base: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(base))
    }

    override fun onNewEndpoint(endpoint: PushEndpoint, instance: String) {
        PushManager.onUpEndpoint(this, endpoint.url, endpoint.pubKeySet?.pubKey, endpoint.pubKeySet?.auth)
    }

    override fun onMessage(message: PushMessage, instance: String) {
        if (NotificationPrefs.pushMode(this) != NotificationPrefs.PushMode.UNIFIED) return
        if (!message.decrypted) {
            LinkLog.addThrottled(this, "up", "nie udało się odszyfrować powiadomienia")
            return
        }
        val urgent = runCatching { JSONObject(String(message.content, Charsets.UTF_8)).optString("w") != "0" }.getOrDefault(true)
        PushWake.handle(this, "up", urgent, "")
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        PushManager.onUpLost(this, "rejestracja nieudana: ${reason.name}")
    }

    override fun onUnregistered(instance: String) {
        PushManager.onUpLost(this, "dystrybutor wyrejestrował apkę")
    }
}
