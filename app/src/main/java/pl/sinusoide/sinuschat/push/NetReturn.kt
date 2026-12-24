package pl.sinusoide.sinuschat.push

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.messenger.MessageListenerService
import pl.sinusoide.sinuschat.network.ApiClient
import pl.sinusoide.sinuschat.network.WebSocketManager
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.DeliveryTrace
import pl.sinusoide.sinuschat.util.MessageNotifier
import pl.sinusoide.sinuschat.util.NotificationPrefs

object NetReturn {

    private const val TAG = "NetReturn"
    private const val REQ = 47
    private const val PREFS = "sinuschat_net_return"
    private const val KEY_LAST = "last"
    private const val MIN_GAP_MS = 30_000L

    private fun wanted(ctx: Context): Boolean =
        NotificationPrefs.pushMode(ctx) == NotificationPrefs.PushMode.UNIFIED &&
            SetupActivity.isSetupDone(ctx) && SetupActivity.getUserPhoneHash(ctx).isNotEmpty()

    private fun intent(ctx: Context, flags: Int): PendingIntent? = PendingIntent.getBroadcast(
        ctx, REQ, Intent(ctx, NetReturnReceiver::class.java), flags or PendingIntent.FLAG_MUTABLE)

    private fun online(cm: ConnectivityManager): Boolean = try {
        val n = cm.activeNetwork
        val caps = n?.let { cm.getNetworkCapabilities(it) }
        caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    } catch (_: Exception) { true }

    fun sync(ctx: Context) {
        val app = ctx.applicationContext
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return
        val existing = intent(app, PendingIntent.FLAG_NO_CREATE)
        if (!wanted(app)) {
            if (existing != null) {
                try { cm.unregisterNetworkCallback(existing) } catch (_: Exception) {}
                existing.cancel()
            }
            return
        }
        if (online(cm)) return
        val pi = intent(app, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            .build()
        try {
            cm.registerNetworkCallback(request, pi)
            DeliveryTrace.add(app, "net armed")
        } catch (e: Exception) {
            Log.w(TAG, "rejestracja: ${e.message}")
            pi.cancel()
        }
    }

    internal fun onNetwork(ctx: Context) {
        if (!wanted(ctx)) return
        if (pl.sinusoide.sinuschat.SinusApp.isForeground) return
        if (MessageListenerService.isRunning && WebSocketManager.isConnected()) return
        if (!ApiClient.isAuthenticated(ctx)) return
        val prefs = ctx.sealedPrefs(PREFS)
        val now = System.currentTimeMillis()
        if (now - prefs.getLong(KEY_LAST, 0L) in 0 until MIN_GAP_MS) return
        val waiting = ApiClient.getObject("/api/messages/waiting", ctx)?.optInt("count", -1) ?: -1
        if (waiting < 0) {
            DeliveryTrace.add(ctx, "net back waiting=?")
            return
        }
        prefs.edit().putLong(KEY_LAST, now).apply()
        DeliveryTrace.add(ctx, "net back waiting=$waiting")
        if (waiting == 0) return
        if (MessageListenerService.startChecked(ctx)) {
            MessageListenerService.pollNow(ctx)
            DeliveryTrace.add(ctx, "net wake svc=started")
            return
        }
        if (MessageListenerService.pollByAlarm(ctx)) {
            DeliveryTrace.add(ctx, "net wake alarm")
            return
        }
        pl.sinusoide.sinuschat.util.BackgroundBlock.note(ctx)
        DeliveryTrace.add(ctx, "net wake blocked summary")
        MessageNotifier.showPendingSummary(ctx, waiting)
    }
}

class NetReturnReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val pending = goAsync()
        AppExecutor.io {
            try {
                NetReturn.onNetwork(app)
            } catch (e: Exception) {
                Log.w("NetReturn", "sprawdzanie: ${e.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
