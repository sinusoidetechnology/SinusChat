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

        findViewById<Button>(R.id.btn_tor_done).setOnClickListener { finish() }

        sync = pl.sinusoide.sinuschat.ui.LinkSyncView(this).apply {
            progress = { TorCircuits.lastProgress?.let { it.coerceIn(0, 100) / 100f } }
        }
        findViewById<android.widget.FrameLayout>(R.id.tor_ring_slot)
            .addView(sync, android.widget.FrameLayout.LayoutParams(-1, -1))
        progressText = findViewById(R.id.tor_progress_text)
        TorCircuits.addListener(progressChanged)

        TorManager.start(this)

        if (TorManager.isReady) {
            showSuccess()
        } else {
            TorManager.onReady {
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) showSuccess()
                }
            }
        }
    }

    private var sync: pl.sinusoide.sinuschat.ui.LinkSyncView? = null
    private var progressText: android.widget.TextView? = null
    private var ready = false

    private val progressChanged: () -> Unit = {
        val p = TorCircuits.lastProgress
        if (!ready) progressText?.text = if (p == null) getString(R.string.tor_startup_building)
            else getString(R.string.tor_startup_progress, p.coerceIn(0, 100))
    }

    override fun onDestroy() {
        TorCircuits.removeListener(progressChanged)
        super.onDestroy()
    }

    private fun showSuccess() {
        if (ready) return
        ready = true
        sync?.succeed()
        val title = findViewById<android.widget.TextView>(R.id.tor_title)
        val desc = findViewById<android.widget.TextView>(R.id.tor_desc)
        val done = findViewById<View>(R.id.btn_tor_done)
        progressText?.visibility = View.GONE
        if (!android.animation.ValueAnimator.areAnimatorsEnabled()) {
            title.setText(R.string.tor_ready_title)
            desc.setText(R.string.tor_ready_desc)
            done.visibility = View.VISIBLE
        } else {
            title.animate().alpha(0f).setDuration(110).withEndAction {
                title.setText(R.string.tor_ready_title)
                desc.setText(R.string.tor_ready_desc)
                title.animate().alpha(1f).setDuration(170).start()
                desc.animate().alpha(1f).setDuration(170).start()
            }.start()
            desc.animate().alpha(0f).setDuration(110).start()
            done.alpha = 0f
            done.visibility = View.VISIBLE
            done.animate().alpha(1f).setStartDelay(420).setDuration(220).start()
        }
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
    }
}
