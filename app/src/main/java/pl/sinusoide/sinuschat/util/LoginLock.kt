package pl.sinusoide.sinuschat.util

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Base64
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject
import pl.sinusoide.sinuschat.MainActivity
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.network.ApiClient

object LoginLock {

    private const val PREFS = "sinuschat_login_lock"
    private const val K_DAYS = "days"
    private const val LABEL = "SinusChat login lock v1"
    private const val NOTIF_ID = 9301
    const val ACTION_REJECT = "pl.sinusoide.sinuschat.LOGIN_REQUEST_REJECT"
    const val EXTRA_REQUEST = "login_request"
    val PERIODS = intArrayOf(7, 12, 30)

    private fun prefs(c: Context) = c.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun days(c: Context): Int = prefs(c).getInt(K_DAYS, 0)

    fun isOn(c: Context): Boolean = days(c) > 0

    fun adopt(c: Context, days: Int) {
        prefs(c).edit().putInt(K_DAYS, days.coerceAtLeast(0)).apply()
    }

    fun available(c: Context): Boolean = !pl.sinusoide.sinuschat.setup.AnonAccount.isCurrent(c)

    fun offered(c: Context): Boolean =
        available(c) && (isOn(c) || pl.sinusoide.sinuschat.network.WebSocketManager.serverHas("login_lock"))

    private fun token(key: RecoveryKey): String =
        Base64.encodeToString(key.proof(LABEL, ByteArray(0)), Base64.NO_WRAP)

    fun attach(c: Context, body: JSONObject) {
        val key = try { BackupPrefs.recoveryKey(c) } catch (_: Exception) { null } ?: return
        body.put("loginLock", token(key))
    }

    fun enable(c: Context, days: Int): Boolean {
        val key = BackupPrefs.recoveryKey(c) ?: return false
        val r = ApiClient.post("/api/user/login-lock", JSONObject().put("token", token(key)).put("days", days), c) ?: return false
        if (!r.optBoolean("on")) return false
        adopt(c, days)
        return true
    }

    fun disable(c: Context): Boolean {
        ApiClient.post("/api/user/login-lock", JSONObject().put("off", true), c) ?: return false
        adopt(c, 0)
        return true
    }

    fun choosePeriod(activity: android.app.Activity, current: Int, onPick: (Int) -> Unit, onCancel: () -> Unit) {
        val labels = PERIODS.map { activity.getString(R.string.login_lock_days, it) }.toTypedArray()
        var picked = PERIODS.indexOf(current).takeIf { it >= 0 } ?: 0
        var chosen = false
        com.google.android.material.dialog.MaterialAlertDialogBuilder(activity, R.style.Theme_SinusChat_Dialog)
            .setTitle(R.string.login_lock_wait_title)
            .setSingleChoiceItems(labels, picked) { _, which -> picked = which }
            .setPositiveButton(R.string.login_lock_save) { _, _ -> chosen = true; onPick(PERIODS[picked]) }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { if (!chosen) onCancel() }
            .show()
    }

    fun apply(activity: android.app.Activity, days: Int, done: (Boolean) -> Unit) {
        val app = activity.applicationContext
        AppExecutor.io {
            val ok = if (days > 0) enable(app, days) else disable(app)
            AppExecutor.main {
                if (!ok && !activity.isFinishing) {
                    PopupHelper.showError(activity, activity.getString(R.string.login_lock_failed))
                }
                done(ok)
            }
        }
    }

    fun onKeyChanged(c: Context) {
        val app = c.applicationContext
        if (!isOn(app) || !ApiClient.isAuthenticated(app)) return
        AppExecutor.io { enable(app, days(app)) }
    }

    fun saveWait(c: Context, email: String, readyAt: Long) {
        prefs(c).edit().putString("wait_email", email).putLong("wait_at", readyAt).apply()
    }

    fun pendingWait(c: Context): Pair<String, Long>? {
        val p = prefs(c)
        val email = p.getString("wait_email", null)?.takeIf { it.isNotEmpty() } ?: return null
        return email to p.getLong("wait_at", 0L)
    }

    fun clearWait(c: Context) {
        prefs(c).edit().remove("wait_email").remove("wait_at").apply()
    }

    fun check(c: Context, emailHash: String, startWait: Boolean): pl.sinusoide.sinuschat.setup.AccountRegistration.Result? {
        val proof = ApiClient.getAuthProof(c) ?: return null
        val body = JSONObject().put("emailHash", emailHash).put("authProof", proof)
        attach(c, body)
        if (startWait) body.put("startWait", true)
        val (code, text) = ApiClient.postWithCode("/api/login-lock/check", body) ?: return null
        if (code != 423) return null
        val r = runCatching { JSONObject(text) }.getOrNull() ?: return null
        return pl.sinusoide.sinuschat.setup.AccountRegistration.Result.Locked(
            r.optInt("days", 7), r.optLong("readyAt", 0L), r.optBoolean("rejected", false),
            r.optBoolean("badKey", false), r.optBoolean("tooMany", false))
    }

    fun pendingRequest(c: Context): Long? {
        val r = ApiClient.getObject("/api/user/login-lock", c) ?: return null
        adopt(c, if (r.optBoolean("on")) r.optInt("days", 7) else 0)
        return r.optLong("requestAt", 0L).takeIf { it > 0L }
    }

    fun reject(c: Context): Boolean {
        val ok = ApiClient.post("/api/user/login-request/reject", JSONObject(), c) != null
        if (ok) NotificationManagerCompat.from(c).cancel(NOTIF_ID)
        return ok
    }

    fun notifyRequest(c: Context) {
        val app = c.applicationContext
        MessageNotifier.createChannel(app)
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(app, NOTIF_ID,
            Intent(app, MainActivity::class.java).putExtra(EXTRA_REQUEST, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), flags)
        val reject = PendingIntent.getBroadcast(app, NOTIF_ID,
            Intent(app, RejectReceiver::class.java).setAction(ACTION_REJECT), flags)
        val text = app.getString(R.string.login_req_notif_text)
        val n = NotificationCompat.Builder(app, MessageNotifier.channelId(app))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(app.getString(R.string.login_req_notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(open)
            .addAction(0, app.getString(R.string.login_req_reject), reject)
            .setColor(0xFF5288C1.toInt())
            .build()
        try { NotificationManagerCompat.from(app).notify(NOTIF_ID, n) } catch (_: SecurityException) {}
    }

    private fun notifyResult(c: Context, ok: Boolean) {
        val text = c.getString(if (ok) R.string.login_req_rejected else R.string.login_req_reject_failed)
        val n = NotificationCompat.Builder(c, MessageNotifier.channelId(c))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(c.getString(R.string.login_req_notif_title))
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setAutoCancel(true)
            .setSilent(true)
            .setColor(0xFF5288C1.toInt())
            .build()
        try { NotificationManagerCompat.from(c).notify(NOTIF_ID, n) } catch (_: SecurityException) {}
    }

    class RejectReceiver : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_REJECT) return
            val app = context.applicationContext
            val pending = goAsync()
            AppExecutor.io {
                try { notifyResult(app, reject(app)) } finally { pending.finish() }
            }
        }
    }
}
