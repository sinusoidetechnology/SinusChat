package pl.sinusoide.sinuschat.util

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.RecoveryKeyActivity
import pl.sinusoide.sinuschat.ScreenLockActivity
import pl.sinusoide.sinuschat.bt.BtChatActivity
import pl.sinusoide.sinuschat.messenger.ChatActivity
import pl.sinusoide.sinuschat.messenger.MediaGalleryActivity
import pl.sinusoide.sinuschat.messenger.ViewOnceActivity
import pl.sinusoide.sinuschat.ui.PeekCover
import java.util.WeakHashMap

object PeekGuard {

    private const val CARRY_MS = 10_000L
    private const val SHOT_GAP_MS = 250L
    private const val SHOT_KEEP_MS = 1_500L
    private const val SHOT_WAIT_MS = 2_000L

    private val main = Handler(Looper.getMainLooper())
    private val guards = WeakHashMap<Activity, Guard>()
    private var toldBlocked = false
    private var carried: Carried? = null
    private val open = WeakHashMap<Activity, String>()
    private var restingIn: String? = null

    fun isSupported(context: Context): Boolean =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_FRONT)

    fun hasPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

    fun isOn(context: Context): Boolean =
        PrivacySettings.isPeekGuardChosen(context) && hasPermission(context) && isSupported(context)

    private fun guarded(a: Activity): Boolean =
        a is ChatActivity || a is BtChatActivity || a is ViewOnceActivity || a is MediaGalleryActivity || asksSecret(a)

    private fun asksSecret(a: Activity): Boolean = a is ScreenLockActivity || a is RecoveryKeyActivity

    fun onResumed(a: Activity) {
        if (!guarded(a) || a.isFinishing) return
        val kept = carried
        carried = null
        val place = place(a)
        open[a] = place
        if (restingIn != place) restingIn = null
        if (restingIn != null || !isOn(a)) {
            guards.remove(a)?.end()
            return
        }
        guards.getOrPut(a) { Guard(a, kept?.takeIf { it.screen == a.javaClass && SystemClock.elapsedRealtime() - it.at < CARRY_MS }) }.resume()
    }

    private fun place(a: Activity): String = when {
        asksSecret(a) -> a.javaClass.name
        a is BtChatActivity -> "bt:" + a.intent?.getStringExtra(BtChatActivity.EXTRA_HASH)
        else -> "chat:" + a.intent?.getStringExtra("conversationId")
    }

    fun wake() {
        restingIn = null
    }

    private fun rest(a: Activity) {
        val place = place(a)
        restingIn = place
        guards.keys.filter { open[it] == place }.forEach { guards.remove(it)?.end() }
        PopupHelper.show(a, a.getString(if (asksSecret(a)) R.string.peek_off_done_screen else R.string.peek_off_done))
    }

    private fun left(a: Activity) {
        val place = open.remove(a) ?: return
        if (place == restingIn && place !in open.values) restingIn = null
    }

    fun onPaused(a: Activity) {
        guards[a]?.pause()
        if (a.isFinishing) left(a)
    }

    fun onDestroyed(a: Activity) {
        if (!a.isChangingConfigurations) left(a) else open.remove(a)
        val guard = guards.remove(a) ?: return
        if (a.isChangingConfigurations && guard.locked) carried = Carried(a.javaClass, guard.shot, SystemClock.elapsedRealtime())
        guard.end()
    }

    private class Carried(val screen: Class<*>, val shot: PeekShot?, val at: Long)

    private class Guard(activity: Activity, kept: Carried?) {
        private val ref = java.lang.ref.WeakReference(activity)
        private val decider = PeekDecider(startCovered = kept != null)
        private var watch: PeekWatch? = null
        private var cover: PeekCover? = null
        private var active = false
        private var needsFocus = false
        private var shotAt = 0L
        @Volatile var shot: PeekShot? = kept?.shot
            private set

        val locked: Boolean get() = decider.covered

        init {
            if (activity is ScreenLockActivity) {
                needsFocus = true
                activity.window.decorView.viewTreeObserver.addOnWindowFocusChangeListener { onFocus(it) }
            }
        }

        private fun onFocus(has: Boolean) {
            if (!active || decider.covered) return
            if (!has) stopWatch() else if (watch == null) startWatch()
        }

        private val rest = Runnable { stopWatch() }

        private val listener = object : PeekWatch.Listener {
            override fun onFaces(count: Int): Boolean {
                val at = SystemClock.elapsedRealtime()
                val before = decider.covered
                if (decider.sample(count, at) != before) main.post { sync() }
                val wanted = decider.wantsPhoto(count, shot != null) && at - shotAt >= SHOT_GAP_MS
                if (wanted) shotAt = at
                else if (count < 2 && shot != null && !decider.covered && at - shotAt >= SHOT_KEEP_MS) shot = null
                return wanted
            }
            override fun onShot(taken: PeekShot) {
                main.post {
                    if (watch == null) return@post
                    shot = taken
                    if (cover != null) {
                        cover?.photo(taken)
                        stopWatch()
                    }
                }
            }
            override fun onBlocked() {
                main.post { tellBlocked() }
            }
        }

        fun resume() {
            active = true
            stopWatch()
            decider.resume(SystemClock.elapsedRealtime())
            if (decider.covered) sync() else startWatch()
        }

        fun pause() {
            active = false
            stopWatch()
            if (!decider.covered) shot = null
        }

        fun end() {
            pause()
            shot = null
            cover?.dismiss()
            cover = null
        }

        private fun startWatch() {
            val a = ref.get() ?: return
            if (needsFocus && !a.hasWindowFocus()) return
            watch = PeekWatch(a, asksSecret(a), ::displayDegrees, listener).also { it.start() }
        }

        private fun stopWatch() {
            main.removeCallbacks(rest)
            watch?.stop()
            watch = null
        }

        private fun sync() {
            val a = ref.get() ?: return
            if (!active || !decider.covered || cover != null || a.isFinishing || a.isDestroyed) return
            val screen = PeekCover(a, if (asksSecret(a)) R.string.peek_show_screen else R.string.peek_show, { rest(a) }) { showAgain() }
            shot?.let { screen.photo(it) }
            if (!screen.show()) return
            cover = screen
            if (shot != null) stopWatch() else main.postDelayed(rest, SHOT_WAIT_MS)
        }

        private fun showAgain() {
            decider.allow(SystemClock.elapsedRealtime())
            cover?.dismiss()
            cover = null
            shot = null
            stopWatch()
            if (active) startWatch()
        }

        private fun tellBlocked() {
            val a = ref.get() ?: return
            if (toldBlocked || watch == null || a.isFinishing) return
            toldBlocked = true
            PopupHelper.show(a, a.getString(R.string.peek_blocked))
        }

        private fun displayDegrees(): Int {
            val a = ref.get() ?: return 0
            @Suppress("DEPRECATION")
            val display = if (Build.VERSION.SDK_INT >= 30) a.display else a.windowManager.defaultDisplay
            return when (display?.rotation) {
                Surface.ROTATION_90 -> 90
                Surface.ROTATION_180 -> 180
                Surface.ROTATION_270 -> 270
                else -> 0
            }
        }
    }
}
