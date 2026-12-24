package pl.sinusoide.sinuschat.bt

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ContactCache
import pl.sinusoide.sinuschat.util.LocaleManager

class BtService : Service() {

    companion object {
        private const val TAG = "BtService"
        const val CHANNEL_ID = "sinuschat_bt"
        private const val NOTIF_ID = 9420
        private const val ACTION_SYNC = "pl.sinusoide.sinuschat.bt.SYNC"
        private const val ACTION_OFF = "pl.sinusoide.sinuschat.bt.OFF"

        private fun wanted(ctx: Context): Boolean =
            BtStore.supported(ctx) && BtStore.peers(ctx).any { it.active && it.paired }

        fun sync(ctx: Context) {
            val app = ctx.applicationContext
            BtLink.init(app)
            BtLink.refresh()
            if (!wanted(app) && instance == null) return
            if (!BtStore.hasPermissions(app)) return
            try {
                val i = Intent(app, BtService::class.java).setAction(ACTION_SYNC)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(i) else app.startService(i)
            } catch (e: Exception) {
                Log.w(TAG, "start: ${e.message}")
            }
        }

        @Volatile private var instance: BtService? = null
    }

    private val listener = object : BtLink.Listener {
        override fun onState() { refreshNotification() }
    }

    private val btState = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) { BtLink.refresh() }
    }

    @Volatile private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        createChannel(this)
        BtLink.init(this)
        BtLink.addListener(listener)
        ContextCompat.registerReceiver(this, btState, IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIF_ID, build(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            } else startForeground(NOTIF_ID, build())
        } catch (e: Exception) {
            Log.w(TAG, "startForeground: ${e.message}")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_OFF) {
            for (p in BtStore.peers(this)) if (p.active) {
                BtStore.setActive(this, p.hash, false)
                BtLink.disconnect(p.hash)
            }
        }
        BtLink.refresh()
        if (!wanted(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(startId)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        BtLink.removeListener(listener)
        runCatching { unregisterReceiver(btState) }
        if (instance === this) instance = null
        super.onDestroy()
    }

    private fun refreshNotification() {
        if (!wanted(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStartId)
            return
        }
        runCatching { getSystemService(NotificationManager::class.java)?.notify(NOTIF_ID, build()) }
    }

    private fun createChannel(c: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = c.getSystemService(NotificationManager::class.java) ?: return
        val ctx = LocaleManager.wrap(c)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, ctx.getString(R.string.bt_title), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
                lockscreenVisibility = Notification.VISIBILITY_SECRET
            }
        )
    }

    private fun build(): Notification {
        val ctx = LocaleManager.wrap(this)
        val peers = BtStore.peers(this).filter { it.active && it.paired }
        val connected = peers.filter { BtLink.isConnected(it.hash) }
        val text = if (connected.isNotEmpty()) ctx.getString(R.string.bt_fg_connected,
            connected.joinToString(", ") { ContactCache.getName(this, it.hash) ?: ctx.getString(R.string.user_generic) })
        else ctx.getString(R.string.bt_fg_waiting)
        val off = PendingIntent.getService(
            this, 1, Intent(this, BtService::class.java).setAction(ACTION_OFF),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(ctx.getString(R.string.bt_title))
            .setContentText(text)
            .addAction(R.drawable.ic_close, ctx.getString(R.string.bt_fg_off), off)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }
}
