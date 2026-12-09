package pl.sinusoide.sinuschat.push

import android.content.Context
import android.net.ConnectivityManager
import pl.sinusoide.sinuschat.messenger.MessageListenerService
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.network.WebSocketManager
import pl.sinusoide.sinuschat.util.DeliveryTrace
import pl.sinusoide.sinuschat.util.LinkLog
import pl.sinusoide.sinuschat.util.MessageNotifier

object PushWake {

    fun handle(ctx: Context, source: String, urgent: Boolean, detail: String) {
        val wasRunning = MessageListenerService.isRunning
        val started = MessageListenerService.startChecked(ctx)
        WebSocketManager.forceReconnect()
        MessageListenerService.pollNow(ctx)
        DeliveryTrace.add(ctx, "wake $source ${if (urgent) "urgent" else "quiet"}" +
            (if (detail.isNotEmpty()) " $detail" else "") +
            " svc=${if (wasRunning) "running" else if (started) "started" else "blocked"}")
        if (backgroundDataBlocked(ctx)) {
            LinkLog.addThrottled(ctx, source, "dane w tle wyłączone, wiadomość czeka na serwerze")
            MessageNotifier.showBackgroundDataOff(ctx)
            return
        }
        if (started || !urgent) return
        pl.sinusoide.sinuschat.util.BackgroundBlock.note(ctx)
        val waiting = ApiClient.getObject("/api/messages/waiting", ctx)?.optInt("count", -1) ?: -1
        LinkLog.addThrottled(ctx, source, "system zablokował start w tle, w kolejce: ${if (waiting < 0) "?" else waiting}")
        DeliveryTrace.add(ctx, "wake waiting=${if (waiting < 0) "?" else waiting} summary=${waiting != 0}")
        if (waiting != 0) MessageNotifier.showPendingSummary(ctx, waiting)
    }

    private fun backgroundDataBlocked(ctx: Context): Boolean = try {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        cm != null && cm.isActiveNetworkMetered &&
            cm.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
    } catch (_: Exception) { false }
}
