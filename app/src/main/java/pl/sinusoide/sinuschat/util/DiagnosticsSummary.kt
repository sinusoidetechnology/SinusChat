package pl.sinusoide.sinuschat.util

import android.content.Context
import android.os.Build
import androidx.core.app.NotificationManagerCompat
import pl.sinusoide.sinuschat.crypto.sealedPrefs

object DiagnosticsSummary {

    fun build(context: Context): String {
        val sb = StringBuilder()
        val version = try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "?"
        } catch (_: Exception) { "?" }
        sb.appendLine("SinusChat $version")
        sb.appendLine("${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        sb.appendLine("Lang: ${LocaleManager.getEffective(context)} · Theme: ${ThemeManager.getCurrent(context)} · " +
            "Tor: ${onOff(PrivacySettings.isTorEnabled(context))} · Wi-Fi only: ${onOff(NetworkSettings.isWifiOnly(context))}")
        sb.appendLine("Network: ${NetworkSettings.connection(context).name.lowercase()}")
        sb.appendLine()

        fun line(ok: Boolean, name: String) = sb.appendLine("[${if (ok) "OK" else "PROBLEM"}] $name")

        val svc = pl.sinusoide.sinuschat.messenger.MessageListenerService
        val onDemand = svc.onDemand(context)
        val mode = NotificationPrefs.pushMode(context)
        val modeName = when (mode) {
            NotificationPrefs.PushMode.FCM -> "FCM"
            NotificationPrefs.PushMode.UNIFIED -> "UnifiedPush"
            NotificationPrefs.PushMode.NO_GOOGLE -> "own service"
        }
        sb.appendLine("[INFO] push mode: $modeName")
        if (mode == NotificationPrefs.PushMode.UNIFIED) {
            val pm0 = context.packageManager
            val saved = pl.sinusoide.sinuschat.push.PushManager.savedDistributor(context)
            val ack = pl.sinusoide.sinuschat.push.PushManager.upDistributorName(context)
            line(ack != null, "UnifiedPush distributor: ${ack ?: saved ?: "none"}")
            if (saved != null) {
                val stopped = try { pm0.getApplicationInfo(saved, 0).flags and android.content.pm.ApplicationInfo.FLAG_STOPPED != 0 } catch (_: Exception) { false }
                if (stopped) line(false, "distributor app is force-stopped, open it once")
                val dpm = context.getSystemService(android.os.PowerManager::class.java)
                val exempt = dpm?.isIgnoringBatteryOptimizations(saved)
                if (exempt != null) sb.appendLine("[INFO] distributor battery optimization: ${if (exempt) "off" else "on (pushes may come late while the phone sleeps)"}")
            }
        }
        line(svc.isRunning || onDemand, if (onDemand) "background service (on demand, $modeName)" else "background service")
        val live = pl.sinusoide.sinuschat.network.WebSocketManager.isConnected()
        line(live || onDemand, if (onDemand && !live) "live connection (on demand, $modeName)" else "live connection")
        line(NotificationManagerCompat.from(context).areNotificationsEnabled(), "notifications")
        val pm = context.getSystemService(android.os.PowerManager::class.java)
        if (onDemand && BackgroundBlock.recent(context)) line(false, "background start blocked by system (autostart / battery saver)")
        else if (onDemand) line(true, "battery optimization (not needed with $modeName)")
        else line(pm?.isIgnoringBatteryOptimizations(context.packageName) ?: true, "battery optimization off")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(android.app.AlarmManager::class.java)
            if (onDemand) line(true, "exact alarms (not needed with $modeName)")
            else line(am?.canScheduleExactAlarms() ?: true, "exact alarms")
        }
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        if (cm != null) {
            line(cm.restrictBackgroundStatus != android.net.ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED,
                "background data allowed")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val am = context.getSystemService(android.app.ActivityManager::class.java)
            line(am?.isBackgroundRestricted != true, "background activity not restricted")
            val bucket = context.getSystemService(android.app.usage.UsageStatsManager::class.java)?.appStandbyBucket ?: 0
            val bucketName = when (bucket) {
                5 -> "exempted"; 10 -> "active"; 20 -> "working_set"; 30 -> "frequent"
                40 -> "rare"; 45 -> "restricted"; else -> bucket.toString()
            }
            line(bucket in 1..30, "standby bucket: $bucketName")
        }
        val msgChannel = try {
            NotificationManagerCompat.from(context).getNotificationChannel(MessageNotifier.channelId(context))
        } catch (_: Exception) { null }
        if (msgChannel != null) line(msgChannel.importance != android.app.NotificationManager.IMPORTANCE_NONE, "message notification channel")
        val maker = Build.MANUFACTURER.lowercase()
        if (maker in setOf("xiaomi", "redmi", "poco", "huawei", "honor", "oppo", "vivo", "realme", "oneplus")) {
            sb.appendLine("[INFO] ${Build.MANUFACTURER}: autostart / app launch settings cannot be read by the app, check them by hand")
        }
        pm?.let { sb.appendLine("[INFO] power saver: ${onOff(it.isPowerSaveMode)}") }
        fun at(ms: Long) = if (ms <= 0L) "never" else java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(ms))
        sb.appendLine("[INFO] last push wake: ${at(DeliveryTrace.last(context, "wake"))} · last live connection: ${at(DeliveryTrace.last(context, "ws up"))}")
        val receiptsWaiting = context.sealedPrefs("sinuschat_receipts").all.size
        sb.appendLine("[INFO] receipts waiting to resend: $receiptsWaiting · frames waiting for unlock: ${LockedInbox.size(context)}")
        if (pl.sinusoide.sinuschat.crypto.DbKeyManager.isEnabled(context)) {
            val unlocked = pl.sinusoide.sinuschat.crypto.DbKeyManager.cachedKey() != null
            sb.appendLine("[INFO] database PIN: on, ${if (unlocked) "unlocked" else "locked (messages and receipts wait until the PIN is entered)"}")
        }
        if (pl.sinusoide.sinuschat.crypto.DbKeyManager.isBlocked(context))
            line(false, "database key (${pl.sinusoide.sinuschat.crypto.DbKeyManager.trouble.name.lowercase()})")
        val dbError = pl.sinusoide.sinuschat.crypto.DbKeyManager.getMigrationError(context)
        val dbEncrypted = pl.sinusoide.sinuschat.crypto.DbCrypto.isDbEncrypted(context) ||
            !pl.sinusoide.sinuschat.crypto.DbCrypto.dbExists(context)
        line(dbError == null && dbEncrypted, "database encryption" + (dbError?.let { " ($it)" }.orEmpty()))
        LinkLog.lastCrash(context).takeIf { it.isNotEmpty() }?.let {
            sb.appendLine()
            sb.appendLine("Last app crash:")
            sb.appendLine(it)
        }
        AppExits.report(context).takeIf { it.isNotEmpty() }?.let {
            sb.appendLine()
            sb.appendLine("Recent app exits (Android):")
            sb.appendLine(it)
        }
        val traceBudget = minOf(6000, (REPORT_LIMIT - sb.length) / 2).coerceAtLeast(1000)
        DeliveryTrace.report(context, traceBudget).takeIf { it.isNotEmpty() }?.let {
            sb.appendLine()
            sb.appendLine("Delivery trace (last 48 h; ids are the first 6 characters of random message ids):")
            sb.appendLine(it)
        }
        LinkLog.report(context, (REPORT_LIMIT - sb.length - 64).coerceAtLeast(1000)).takeIf { it.isNotEmpty() }?.let {
            sb.appendLine()
            sb.appendLine("Events (last 3 days):")
            sb.appendLine(it)
        }
        return sb.toString().trim()
    }

    private const val REPORT_LIMIT = 15_500

    private fun onOff(b: Boolean) = if (b) "on" else "off"
}
