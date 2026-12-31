package pl.sinusoide.sinuschat.network

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import pl.sinusoide.sinuschat.MainActivity
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.SessionKickedActivity
import pl.sinusoide.sinuschat.SinusApp
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.MessageNotifier

object SessionLost {

    enum class Kind { MOVED, SIGN_IN }

    private const val NOTIF_ID = 9102

    @Volatile private var kind: Kind? = null

    fun report(ctx: Context, lost: Kind) {
        synchronized(this) {
            if (kind == lost) return
            kind = lost
        }
        val app = ctx.applicationContext
        AppExecutor.main {
            if (kind != lost) return@main
            if (SinusApp.isForeground) open(app, lost) else notify(app, lost)
        }
    }

    fun clear(lost: Kind? = null) {
        synchronized(this) {
            if (kind == null || (lost != null && kind != lost)) return
            kind = null
        }
        SinusApp.appContext?.let { try { NotificationManagerCompat.from(it).cancel(NOTIF_ID) } catch (_: Exception) {} }
    }

    fun offer(a: Activity): Boolean {
        val lost = kind ?: return false
        if (a !is SessionKickedActivity && a !is SetupActivity) open(a.applicationContext, lost)
        return true
    }

    private fun screen(app: Context, lost: Kind): Intent = when (lost) {
        Kind.MOVED -> Intent(app, SessionKickedActivity::class.java)
        Kind.SIGN_IN -> Intent(app, SetupActivity::class.java).putExtra(SetupActivity.EXTRA_REVERIFY, true)
    }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)

    private fun open(app: Context, lost: Kind) {
        try { NotificationManagerCompat.from(app).cancel(NOTIF_ID) } catch (_: Exception) {}
        try { app.startActivity(screen(app, lost)) } catch (e: Exception) { Log.w("SessionLost", "ekran: ${e.message}") }
    }

    private fun notify(app: Context, lost: Kind) {
        MessageNotifier.createChannel(app)
        val res = LocaleManager.wrap(app)
        val title = res.getString(if (lost == Kind.MOVED) R.string.session_moved_title else R.string.session_signin_title)
        val text = res.getString(if (lost == Kind.MOVED) R.string.session_moved_desc else R.string.session_signin_text)
        val pi = PendingIntent.getActivity(app, NOTIF_ID,
            Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val notif = NotificationCompat.Builder(app, MessageNotifier.channelId(app))
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(pi)
            .setColor(0xFF5288C1.toInt())
            .build()
        try { NotificationManagerCompat.from(app).notify(NOTIF_ID, notif) }
        catch (e: SecurityException) { Log.w("SessionLost", "powiadomienie: ${e.message}") }
    }
}
