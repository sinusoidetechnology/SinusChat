package pl.sinusoide.sinuschat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import pl.sinusoide.sinuschat.crypto.DbKeyManager
import pl.sinusoide.sinuschat.crypto.DbSwap
import pl.sinusoide.sinuschat.data.SinusChatDatabase
import pl.sinusoide.sinuschat.messenger.MessageListenerService
import pl.sinusoide.sinuschat.setup.SetupActivity
import pl.sinusoide.sinuschat.ui.IconDrawView
import pl.sinusoide.sinuschat.ui.SineSpinner
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.MediaUpkeep
import pl.sinusoide.sinuschat.util.SafeEngine
import pl.sinusoide.sinuschat.util.ThemeManager

class StorageBlockedActivity : AppCompatActivity() {

    companion object {
        private const val TRIES_BEFORE_FRESH = 2

        fun open(a: Activity) {
            a.startActivity(Intent(a, StorageBlockedActivity::class.java))
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    private val dp by lazy { resources.displayMetrics.density }
    private lateinit var message: TextView
    private lateinit var status: TextView
    private lateinit var progress: SineSpinner
    private lateinit var retry: TextView
    private lateinit var fresh: TextView
    private var busy = false
    private var failures = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        supportActionBar?.hide()
        val primary = ThemeUi.textPrimary(this)
        val secondary = ThemeUi.textSecondary(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { if (!busy) finishAffinity() }
        })

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(24), px(16), px(24), px(24))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            clipToPadding = false
            addView(body, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        val root = FrameLayout(this)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            scroll.setPadding(b.left, b.top + px(12), b.right, b.bottom)
            insets
        }
        setContentView(root)

        body.addView(ImageView(this).apply {
            setImageResource(R.drawable.ic_encryptionerror)
            imageTintList = ColorStateList.valueOf(IconDrawView.ink(this@StorageBlockedActivity))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(96), px(96)).apply { topMargin = px(34); bottomMargin = px(26) })
        body.addView(text(getString(R.string.db_blocked_title), 24f, primary, true))
        message = text("", 15f, secondary, false)
        body.addView(message, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(10) })
        status = text(getString(R.string.db_blocked_still), 14f, primary, true).apply { visibility = View.GONE }
        body.addView(status, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(14) })
        progress = SineSpinner(this).apply {
            color = ThemeUi.accent(this@StorageBlockedActivity)
            visibility = View.GONE
        }
        body.addView(progress, LinearLayout.LayoutParams(px(36), px(36)).apply { topMargin = px(14) })
        retry = button(getString(R.string.safe_mode_retry), true, primary) { work(byHand = true) { DbKeyManager.initTransparent(it) != null } }
        body.addView(retry, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(22) })
        fresh = button(getString(R.string.db_blocked_fresh), false, primary) { confirmFresh() }
        body.addView(fresh, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(6) })
        describe()
    }

    override fun onResume() {
        super.onResume()
        work(byHand = false) { DbKeyManager.initTransparent(it) != null }
    }

    private fun describe() {
        val trouble = DbKeyManager.trouble
        message.text = getString(when (trouble) {
            DbSwap.Trouble.SPACE -> R.string.db_blocked_space
            DbSwap.Trouble.LOST -> R.string.db_blocked_lost
            DbSwap.Trouble.DAMAGED -> R.string.db_blocked_damaged
            else -> R.string.db_blocked_busy
        })
        val hopeless = trouble == DbSwap.Trouble.LOST || trouble == DbSwap.Trouble.DAMAGED
        fresh.visibility = if (hopeless || (failures >= TRIES_BEFORE_FRESH && trouble != DbSwap.Trouble.SPACE)) View.VISIBLE else View.GONE
    }

    private fun work(byHand: Boolean, block: (Context) -> Boolean) {
        if (busy) return
        busy = true
        retry.isEnabled = false
        fresh.isEnabled = false
        status.visibility = View.GONE
        progress.visibility = if (byHand) View.VISIBLE else View.GONE
        val app = applicationContext
        AppExecutor.io {
            val open = !DbKeyManager.isBlocked(app) || try { block(app) } catch (_: Throwable) { false }
            AppExecutor.main {
                if (isFinishing || isDestroyed) return@main
                busy = false
                retry.isEnabled = true
                fresh.isEnabled = true
                progress.visibility = View.GONE
                if (open) goOn() else {
                    if (byHand) {
                        failures++
                        status.visibility = View.VISIBLE
                    }
                    describe()
                }
            }
        }
    }

    private fun goOn() {
        SinusChatDatabase.warmUp(this)
        MediaUpkeep.unlocked(this)
        if (SetupActivity.isSetupDone(this)) MessageListenerService.pollNow(this)
        startActivity(Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        finish()
    }

    private fun confirmFresh() {
        if (busy) return
        SafeEngine.notice(this, getString(R.string.db_blocked_fresh_title), getString(R.string.db_blocked_fresh_msg), listOf(
            SafeEngine.Action(getString(R.string.cancel), filled = true) {},
            SafeEngine.Action(getString(R.string.db_blocked_fresh_yes)) { work(byHand = true) { app -> DbKeyManager.startFresh(app).also { if (it) MediaUpkeep.dropAll(app) } } }
        ))
    }

    private fun px(v: Int) = (v * dp).toInt()

    private fun text(value: CharSequence, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value
        textSize = size
        setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(2 * dp, 1f)
    }

    private fun button(label: String, filled: Boolean, primary: Int, onClick: () -> Unit) = TextView(this).apply {
        text = label
        textSize = 16f
        gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (filled) ThemeUi.onAccent(this@StorageBlockedActivity) else primary)
        setPadding(px(20), px(15), px(20), px(15))
        background = RippleDrawable(ColorStateList.valueOf((primary and 0x00FFFFFF) or 0x22000000),
            GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(if (filled) ThemeUi.accent(this@StorageBlockedActivity) else Color.TRANSPARENT)
            }, null)
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }
}
