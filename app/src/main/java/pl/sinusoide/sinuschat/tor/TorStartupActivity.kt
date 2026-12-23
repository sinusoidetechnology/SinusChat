package pl.sinusoide.sinuschat.tor

import android.app.NotificationChannel
import android.app.NotificationManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.Button
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationCompat
import pl.sinusoide.sinuschat.R
import androidx.activity.enableEdgeToEdge

class TorStartupActivity : AppCompatActivity() {

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(pl.sinusoide.sinuschat.util.LocaleManager.wrap(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_tor_startup)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener((findViewById<android.view.ViewGroup>(android.R.id.content)).getChildAt(0)) { v, insets ->
            val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or androidx.core.view.WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        doneButton = findViewById(R.id.btn_tor_done)
        doneButton.setOnClickListener { if (failed) attempt() else finish() }
        val d = resources.displayMetrics.density
        closeLink = android.widget.TextView(this).apply {
            text = getString(R.string.action_close); textSize = 14.5f
            setTextColor(pl.sinusoide.sinuschat.ui.ThemeUi.textSecondary(context))
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            gravity = android.view.Gravity.CENTER
            setPadding((24 * d).toInt(), (16 * d).toInt(), (24 * d).toInt(), (8 * d).toInt())
            visibility = View.GONE
            setOnClickListener { finish() }
        }
        (doneButton.parent as android.widget.LinearLayout).addView(closeLink, android.widget.LinearLayout.LayoutParams(-2, -2))

        sync = pl.sinusoide.sinuschat.ui.LinkSyncView(this).apply {
            progress = { TorCircuits.lastProgress?.let { it.coerceIn(0, 100) / 100f } }
        }
        findViewById<android.widget.FrameLayout>(R.id.tor_ring_slot)
            .addView(sync, android.widget.FrameLayout.LayoutParams(-1, -1))
        progressText = findViewById(R.id.tor_progress_text)
        TorCircuits.addListener(progressChanged)

        TorManager.start(this)
        attempt()
    }

    private lateinit var doneButton: Button
    private lateinit var closeLink: android.widget.TextView
    private var failed = false
    private var round = 0

    private fun attempt() {
        val mine = ++round
        if (failed) {
            failed = false
            sync?.connecting()
            closeLink.visibility = View.GONE
            doneButton.visibility = View.GONE
            say(R.string.tor_startup_title, R.string.tor_startup_desc)
            progressText?.setText(R.string.tor_startup_building)
            progressText?.visibility = View.VISIBLE
            TorManager.start(this)
            TorCircuits.restartNetwork()
        }
        TorManager.onReady {
            runOnUiThread { if (mine == round && !isFinishing && !isDestroyed && TorManager.bootstrapped && !failed) verify(mine, 0L) }
        }
        verify(mine, android.os.SystemClock.elapsedRealtime() + TIMEOUT_MS)
    }

    private fun verify(mine: Int, deadline: Long) {
        if (mine != round || ready || failed || isFinishing || isDestroyed) return
        if (TorManager.viaOrbot && TorManager.isReady) { showSuccess(); return }
        val left = deadline - android.os.SystemClock.elapsedRealtime()
        TorCircuits.awaitBootstrap(left.coerceAtLeast(0L)) { ok ->
            if (mine != round || ready || failed || isFinishing || isDestroyed) return@awaitBootstrap
            when {
                ok -> showSuccess()
                deadline == 0L -> Unit
                android.os.SystemClock.elapsedRealtime() < deadline -> verify(mine, deadline)
                else -> showFailure()
            }
        }
    }

    private fun say(head: Int, body: Int) {
        val title = findViewById<android.widget.TextView>(R.id.tor_title)
        val desc = findViewById<android.widget.TextView>(R.id.tor_desc)
        title.animate().cancel(); desc.animate().cancel()
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            title.setText(head); desc.setText(body)
            title.alpha = 1f; desc.alpha = 1f
            return
        }
        title.animate().alpha(0f).setDuration(110).withEndAction {
            title.setText(head); desc.setText(body)
            title.animate().alpha(1f).setDuration(170).start()
            desc.animate().alpha(1f).setDuration(170).start()
        }.start()
        desc.animate().alpha(0f).setDuration(110).start()
    }

    private fun reveal(v: View) {
        v.animate().cancel()
        v.visibility = View.VISIBLE
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) { v.alpha = 1f; return }
        v.alpha = 0f
        v.animate().alpha(1f).setStartDelay(420).setDuration(220).start()
    }

    private fun showFailure() {
        failed = true
        sync?.fail()
        progressText?.visibility = View.GONE
        say(R.string.tor_failed_title, R.string.tor_failed_desc)
        doneButton.setText(R.string.pclink_connect_retry)
        reveal(doneButton)
        reveal(closeLink)
    }

    private var sync: pl.sinusoide.sinuschat.ui.LinkSyncView? = null
    private var progressText: android.widget.TextView? = null
    private var ready = false

    private val progressChanged: () -> Unit = {
        val p = TorCircuits.lastProgress
        if (!ready && !failed) progressText?.text = if (p == null) getString(R.string.tor_startup_building)
            else getString(R.string.tor_startup_progress, p.coerceIn(0, 100))
    }

    override fun onDestroy() {
        round++
        TorCircuits.removeListener(progressChanged)
        super.onDestroy()
    }

    private fun showSuccess() {
        if (ready) return
        ready = true
        sync?.succeed()
        progressText?.visibility = View.GONE
        closeLink.visibility = View.GONE
        say(R.string.tor_ready_title, R.string.tor_ready_desc)
        doneButton.setText(R.string.tor_done)
        reveal(doneButton)
        notifyTorReady()
    }

    private fun notifyTorReady() {
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.tor_channel_name),
                NotificationManager.IMPORTANCE_LOW
            )
            mgr.createNotificationChannel(ch)
        }
        val notif = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_name)
            .setContentTitle(getString(R.string.tor_notif_title))
            .setContentText(getString(R.string.tor_notif_text))
            .setAutoCancel(true)
            .build()
        runCatching { mgr.notify(NOTIF_ID, notif) }
    }

    companion object {
        private const val CHANNEL_ID = "tor_status"
        private const val NOTIF_ID = 4711
        private const val TIMEOUT_MS = 90_000L
    }
}
