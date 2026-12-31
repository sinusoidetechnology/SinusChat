package pl.sinusoide.sinuschat.util

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.ViewGroup
import pl.sinusoide.sinuschat.crypto.sealedPrefs
import pl.sinusoide.sinuschat.ui.FireworksView
import java.time.Duration
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

object NewYear {

    private const val PREFS = "new_year"
    private const val KEY_SEEN = "seen"
    private const val SEEN_AFTER_MS = 3_000L
    private const val ATTACH_CHECK_MS = 100L
    private const val WAIT_MAX_MS = 24 * 3_600_000L

    private val main by lazy { Handler(Looper.getMainLooper()) }
    private var waiting: Runnable? = null
    private var view: FireworksView? = null
    private var seen = 0

    fun yearNow(now: ZonedDateTime): Int? =
        if (now.dayOfYear == 1 && now.hour == 0) now.year else null

    fun untilMidnight(now: ZonedDateTime): Long? {
        val start = now.toLocalDate().withDayOfYear(1).plusYears(1).atStartOfDay(now.zone)
        return Duration.between(now.truncatedTo(ChronoUnit.MILLIS), start).toMillis().takeIf { it in 0..WAIT_MAX_MS }
    }

    fun onResumed(a: Activity) {
        stop()
        if (a.isFinishing) return
        val now = ZonedDateTime.now()
        val year = yearNow(now)
        if (year != null) {
            if (seenYear(a) < year) whenDrawn(a) { show(a, year) }
            return
        }
        val wait = untilMidnight(now) ?: return
        val again = Runnable { onResumed(a) }
        waiting = again
        main.postDelayed(again, wait + 50)
    }

    fun onPaused() = stop()

    private fun whenDrawn(a: Activity, then: () -> Unit) {
        val decor = a.window?.decorView ?: return
        val task = object : Runnable {
            override fun run() {
                if (waiting !== this) return
                if (decor.isAttachedToWindow && decor.width > 0) {
                    waiting = null
                    then()
                } else main.postDelayed(this, ATTACH_CHECK_MS)
            }
        }
        waiting = task
        main.postDelayed(task, ATTACH_CHECK_MS)
    }

    private fun stop() {
        waiting?.let { main.removeCallbacks(it) }
        waiting = null
        view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
    }

    private fun seenYear(a: Activity): Int {
        if (seen == 0) seen = a.applicationContext.sealedPrefs(PREFS).getInt(KEY_SEEN, 0)
        return seen
    }

    private fun show(a: Activity, year: Int) {
        val decor = a.window?.decorView as? ViewGroup ?: return
        val app = a.applicationContext
        val v = FireworksView(a, year)
        fun remember() {
            if (seen >= year) return
            seen = year
            app.sealedPrefs(PREFS).edit().putInt(KEY_SEEN, year).apply()
        }
        v.onEnd = {
            remember()
            if (view === v) stop()
        }
        view = v
        decor.addView(v, ViewGroup.LayoutParams(-1, -1))
        v.postDelayed({ if (view === v) remember() }, SEEN_AFTER_MS)
    }
}
