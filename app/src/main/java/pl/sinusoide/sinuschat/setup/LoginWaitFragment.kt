package pl.sinusoide.sinuschat.setup

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ui.ThemeUi
import pl.sinusoide.sinuschat.util.LoginLock

class LoginWaitFragment : Fragment() {

    private val handler = Handler(Looper.getMainLooper())
    private val values = ArrayList<TextView>()
    private var readyAt = 0L
    private var email = ""
    private var leaving = false

    private val tick = object : Runnable {
        override fun run() {
            if (!isAdded || leaving) return
            val left = ((readyAt - System.currentTimeMillis()) / 1000L).coerceAtLeast(0L)
            if (values.size == 4) {
                values[0].text = (left / 86400L).toString()
                values[1].text = String.format(java.util.Locale.ROOT, "%02d", left / 3600L % 24L)
                values[2].text = String.format(java.util.Locale.ROOT, "%02d", left / 60L % 60L)
                values[3].text = String.format(java.util.Locale.ROOT, "%02d", left % 60L)
            }
            if (System.currentTimeMillis() < readyAt + 15_000L) handler.postDelayed(this, 1000L)
            else continueLogin()
        }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val ctx = requireContext()
        val wait = LoginLock.pendingWait(ctx)
        email = wait?.first.orEmpty()
        readyAt = wait?.second ?: 0L
        val dp = resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(24), px(48), px(24), px(24))
        }
        root.addView(ImageView(ctx).apply {
            setImageResource(R.drawable.ic_key)
            setColorFilter(ThemeUi.accent(ctx))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((ThemeUi.accent(ctx) and 0x00FFFFFF) or 0x26000000)
            }
            setPadding(px(22), px(22), px(22), px(22))
        }, LinearLayout.LayoutParams(px(88), px(88)).apply { bottomMargin = px(20) })
        root.addView(TextView(ctx).apply {
            text = getString(R.string.login_wait_title); textSize = 24f
            setTextColor(ThemeUi.textPrimary(ctx)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })
        root.addView(TextView(ctx).apply {
            text = email; textSize = 14f
            setTextColor(ThemeUi.textSecondary(ctx)); gravity = Gravity.CENTER
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4); bottomMargin = px(28) })

        val units = intArrayOf(R.string.login_wait_days, R.string.login_wait_hours,
            R.string.login_wait_minutes, R.string.login_wait_seconds)
        values.clear()
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        units.forEachIndexed { i, unit ->
            val value = TextView(ctx).apply {
                textSize = 30f
                typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
                setTextColor(ThemeUi.textPrimary(ctx)); gravity = Gravity.CENTER
            }
            values.add(value)
            row.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = ThemeUi.rounded(ctx, ThemeUi.card(ctx), 18f)
                setPadding(0, px(16), 0, px(12))
                addView(value)
                addView(TextView(ctx).apply {
                    text = getString(unit); textSize = 12.5f
                    setTextColor(ThemeUi.textSecondary(ctx)); gravity = Gravity.CENTER
                })
            }, LinearLayout.LayoutParams(0, -2, 1f).apply { if (i > 0) marginStart = px(8) })
        }
        root.addView(row, LinearLayout.LayoutParams(-1, -2))

        val at = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)
            .format(java.util.Date(readyAt))
        root.addView(TextView(ctx).apply {
            text = getString(R.string.login_wait_desc, at); textSize = 14.5f
            setTextColor(ThemeUi.textSecondary(ctx)); gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(24); bottomMargin = px(32) })

        root.addView(TextView(ctx).apply {
            text = getString(R.string.login_wait_have_key); textSize = 16f
            setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            background = ThemeUi.rounded(ctx, ThemeUi.accent(ctx), 26f)
            setPadding(0, px(15), 0, px(15))
            setOnClickListener { haveKey() }
        }, LinearLayout.LayoutParams(-1, -2))
        root.addView(TextView(ctx).apply {
            text = getString(R.string.login_wait_cancel); textSize = 14.5f
            setTextColor(ThemeUi.textSecondary(ctx)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setPadding(0, px(18), 0, px(8))
            setOnClickListener { cancelWait() }
        }, LinearLayout.LayoutParams(-1, -2))

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            addView(root, FrameLayout.LayoutParams(-1, -2))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(0, bars.top, 0, bars.bottom)
            insets
        }
        return scroll
    }

    override fun onResume() {
        super.onResume()
        if (email.isEmpty()) { leaveTo(); return }
        handler.removeCallbacks(tick)
        tick.run()
    }

    override fun onPause() {
        handler.removeCallbacks(tick)
        super.onPause()
    }

    private fun haveKey() {
        val act = activity as? SetupActivity ?: return
        act.askRecoveryKey { key -> if (key != null && isAdded) continueLogin() }
    }

    private fun continueLogin() {
        if (leaving || !isAdded) return
        leaving = true
        handler.removeCallbacks(tick)
        (activity as? SetupActivity)?.resumeLogin(email)
    }

    private fun cancelWait() {
        LoginLock.clearWait(requireContext())
        leaveTo()
    }

    private fun leaveTo() {
        leaving = true
        handler.removeCallbacks(tick)
        (activity as? SetupActivity)?.startWizard(SetupStepFragment.Step.WELCOME)
    }
}
