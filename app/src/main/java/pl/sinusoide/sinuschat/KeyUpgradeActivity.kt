package pl.sinusoide.sinuschat

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import pl.sinusoide.sinuschat.ui.IconDrawView
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.AnonPqGate
import pl.sinusoide.sinuschat.util.AppExecutor
import pl.sinusoide.sinuschat.util.LocaleManager
import pl.sinusoide.sinuschat.util.ThemeManager

class KeyUpgradeActivity : AppCompatActivity() {

    companion object {
        @Volatile var showing = false
            private set

        fun open(a: Activity) {
            if (showing || a is KeyUpgradeActivity) return
            showing = true
            try {
                a.startActivity(Intent(a, KeyUpgradeActivity::class.java))
            } catch (_: Exception) {
                showing = false
            }
        }
    }

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }

    private val dp by lazy { resources.displayMetrics.density }
    private var cPrimary = 0
    private var cSecondary = 0
    private var cAccent = 0
    private var busy = false

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeManager.applyTheme(this)
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        showing = true
        supportActionBar?.hide()

        cPrimary = ThemeUi.textPrimary(this)
        cSecondary = ThemeUi.attrOrNull(this, R.attr.sinuschat_text_secondary) ?: 0xFF7F91A4.toInt()
        cAccent = ThemeUi.accent(this)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { close() }
        })

        val root = FrameLayout(this)
        val scroll = ScrollView(this).apply { isFillViewport = true; clipToPadding = false }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (16 * dp).toInt(), (24 * dp).toInt(), (24 * dp).toInt())
        }
        scroll.addView(body, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        ViewCompat.setOnApplyWindowInsetsListener(root) { _, insets ->
            val b = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            scroll.setPadding(b.left, b.top + (12 * dp).toInt(), b.right, b.bottom)
            insets
        }
        setContentView(root)

        body.addView(android.widget.ImageView(this).apply {
            setImageResource(R.drawable.ic_key)
            imageTintList = android.content.res.ColorStateList.valueOf(IconDrawView.ink(this@KeyUpgradeActivity))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams((112 * dp).toInt(), (112 * dp).toInt()).apply {
            topMargin = (34 * dp).toInt(); bottomMargin = (34 * dp).toInt()
        })

        body.addView(text(getString(R.string.key_upgrade_title), 24f, cPrimary, true).apply {
            setPadding(0, (8 * dp).toInt(), 0, 0)
        })
        body.addView(text(getString(R.string.key_upgrade_desc), 15f, cSecondary, false).apply {
            setPadding(0, (10 * dp).toInt(), 0, 0)
        })
        body.addView(text(getString(R.string.key_upgrade_words), 13.5f, cAccent, true).apply {
            val ph = (14 * dp).toInt(); val pv = (8 * dp).toInt(); setPadding(ph, pv, ph, pv)
            background = GradientDrawable().apply {
                cornerRadius = 14 * dp
                setColor((cAccent and 0x00FFFFFF) or 0x22000000)
            }
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = (14 * dp).toInt() })

        val status = text("", 14f, cSecondary, false).apply {
            visibility = View.GONE
            setPadding(0, (14 * dp).toInt(), 0, 0)
        }
        body.addView(status)

        val progress = ProgressBar(this).apply {
            isIndeterminate = true
            indeterminateTintList = android.content.res.ColorStateList.valueOf(cAccent)
            visibility = View.GONE
        }
        body.addView(progress, LinearLayout.LayoutParams((36 * dp).toInt(), (36 * dp).toInt()).apply { topMargin = (14 * dp).toInt() })

        lateinit var upgrade: TextView
        upgrade = button(getString(R.string.key_upgrade_action), true) {
            if (busy) return@button
            busy = true
            upgrade.alpha = 0.45f
            progress.visibility = View.VISIBLE
            status.visibility = View.GONE
            AppExecutor.io {
                val r = AnonPqGate.upgrade(applicationContext)
                AppExecutor.main {
                    if (isFinishing || isDestroyed) return@main
                    busy = false
                    progress.visibility = View.GONE
                    upgrade.alpha = 1f
                    when (r) {
                        AnonPqGate.Upgrade.OK -> {
                            showing = false
                            finish()
                        }
                        AnonPqGate.Upgrade.NO_KEY -> {
                            status.text = getString(R.string.key_upgrade_no_key)
                            status.visibility = View.VISIBLE
                        }
                        AnonPqGate.Upgrade.FAILED -> {
                            status.text = getString(R.string.key_upgrade_failed)
                            status.visibility = View.VISIBLE
                        }
                    }
                }
            }
        }
        body.addView(upgrade, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (20 * dp).toInt() })

        body.addView(button(getString(R.string.key_upgrade_close), false) { close() },
            LinearLayout.LayoutParams(-1, -2).apply { topMargin = (6 * dp).toInt() })

        for (i in 0 until body.childCount) {
            val c = body.getChildAt(i)
            if (c.visibility != View.VISIBLE) continue
            c.alpha = 0f; c.translationY = 18 * dp
            c.animate().alpha(1f).translationY(0f).setStartDelay(60L + i * 45L).setDuration(320)
                .setInterpolator(DecelerateInterpolator()).start()
        }
    }

    private fun close() {
        if (busy) return
        showing = false
        finishAffinity()
    }

    override fun onDestroy() {
        if (isFinishing) showing = false
        super.onDestroy()
    }

    private fun text(value: CharSequence, size: Float, color: Int, bold: Boolean) = TextView(this).apply {
        text = value; textSize = size; setTextColor(color)
        gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setLineSpacing(2 * dp, 1f)
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = TextView(this).apply {
        text = label; textSize = 16f; gravity = Gravity.CENTER
        typeface = Typeface.DEFAULT_BOLD
        setTextColor(if (primary) Color.WHITE else cPrimary)
        val pv = (15 * dp).toInt(); setPadding((20 * dp).toInt(), pv, (20 * dp).toInt(), pv)
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(if (primary) 0x40FFFFFF else (cPrimary and 0x00FFFFFF) or 0x22000000),
            GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(if (primary) cAccent else Color.TRANSPARENT)
            }, null)
        isClickable = true
        setOnClickListener { onClick() }
    }
}
