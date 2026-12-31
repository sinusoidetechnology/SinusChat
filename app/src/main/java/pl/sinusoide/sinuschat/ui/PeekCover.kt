package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.PeekShot

class PeekCover(private val activity: Activity, private val backLabel: Int, private val onOff: () -> Unit, private val onShowChat: () -> Unit) {

    private val d = activity.resources.displayMetrics.density
    private var dialog: Dialog? = null
    private var typingIn: View? = null
    private var shot: PeekShot? = null
    private var opened = false
    private lateinit var eye: View
    private lateinit var photoBox: LinearLayout
    private lateinit var photoButton: TextView

    fun show(): Boolean {
        val accent = ThemeUi.accent(activity)
        val back = ThemeUi.backgroundSolid(activity) or 0xFF000000.toInt()
        val decor = activity.window.decorView
        if (ViewCompat.getRootWindowInsets(decor)?.isVisible(WindowInsetsCompat.Type.ime()) == true) {
            typingIn = activity.currentFocus
            WindowCompat.getInsetsController(activity.window, decor).hide(WindowInsetsCompat.Type.ime())
        }
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(px(28), px(24), px(28), px(12))
        }
        eye = ImageView(activity).apply {
            setImageResource(R.drawable.ic_visibility)
            setColorFilter(accent)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((accent and 0x00FFFFFF) or 0x2E000000) }
            setPadding(px(22), px(22), px(22), px(22))
        }
        column.addView(eye, LinearLayout.LayoutParams(px(92), px(92)).apply { bottomMargin = px(22) })
        column.addView(TextView(activity).apply {
            text = activity.getString(R.string.peek_cover_title)
            textSize = 21f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
            setTextColor(ThemeUi.textPrimary(activity))
            ViewCompat.setAccessibilityHeading(this, true)
        })
        column.addView(TextView(activity).apply {
            text = activity.getString(R.string.peek_cover_text)
            textSize = 15f; gravity = Gravity.CENTER
            setTextColor(ThemeUi.textSecondary(activity))
            setLineSpacing(0f, 1.15f)
            setPadding(0, px(10), 0, px(18))
        })
        photoBox = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            visibility = View.GONE
        }
        column.addView(photoBox, LinearLayout.LayoutParams(-1, -2))
        val actions = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(28), px(8), px(28), px(12))
        }
        photoButton = button(accent, (accent and 0x00FFFFFF) or 0x24000000).apply {
            text = activity.getString(R.string.peek_photo_show)
            visibility = View.GONE
            setOnClickListener { togglePhoto() }
        }
        actions.addView(photoButton, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = px(12) })
        actions.addView(button(ThemeUi.onAccent(activity), accent).apply {
            text = activity.getString(backLabel)
            setOnClickListener { onShowChat() }
        }, LinearLayout.LayoutParams(-1, -2))
        actions.addView(button(ThemeUi.textSecondary(activity), 0).apply {
            text = activity.getString(R.string.peek_off_once)
            textSize = 15f
            setOnClickListener { onOff() }
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = px(4) })

        val holder = FrameLayout(activity).apply {
            addView(column, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER))
        }
        val scroll = ScrollView(activity).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            addView(holder, FrameLayout.LayoutParams(-1, -1))
        }
        val root = object : LinearLayout(activity) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                arrange(MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight, MeasureSpec.getSize(heightSpec))
                super.onMeasure(widthSpec, heightSpec)
            }

            private fun arrange(w: Int, h: Int) {
                val beside = w > h && h < px(520)
                orientation = if (beside) HORIZONTAL else VERTICAL
                gravity = if (beside) Gravity.CENTER_VERTICAL else Gravity.CENTER_HORIZONTAL
                (scroll.layoutParams as LayoutParams).apply { width = if (beside) 0 else -1; height = if (beside) -1 else 0; weight = 1f }
                (actions.layoutParams as LayoutParams).apply { width = if (beside) w * 2 / 5 else minOf(w, px(460)); height = -2; weight = 0f }
                column.layoutParams.width = minOf(if (beside) w - w * 2 / 5 else w, px(460))
            }
        }.apply {
            setBackgroundColor(back)
            addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(actions, LinearLayout.LayoutParams(-1, -2))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        dialog = Dialog(activity, android.R.style.Theme_Translucent_NoTitleBar).apply {
            setCancelable(false)
            setTitle(R.string.peek_cover_title)
            setContentView(root)
            window?.apply {
                setWindowAnimations(0)
                setBackgroundDrawable(ColorDrawable(back))
                addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
                addFlags(activity.window.attributes.flags and
                    (WindowManager.LayoutParams.FLAG_SECURE or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON))
                statusBarColor = 0
                navigationBarColor = 0
                WindowCompat.setDecorFitsSystemWindows(this, false)
                if (Build.VERSION.SDK_INT >= 28) attributes = attributes.apply {
                    layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                    else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
                }
                setLayout(-1, -1)
                WindowCompat.getInsetsController(this, decorView).apply {
                    val light = !ThemeUi.isDark(activity)
                    isAppearanceLightStatusBars = light
                    isAppearanceLightNavigationBars = light
                }
            }
            try {
                show()
            } catch (_: Exception) {
                dialog = null
                return false
            }
            PaperUi.dialog(this)
        }
        root.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        shot?.let { photo(it) }
        return true
    }

    fun photo(taken: PeekShot) {
        shot = taken
        if (dialog == null || opened) return
        photoButton.visibility = View.VISIBLE
    }

    private fun togglePhoto() {
        val taken = shot ?: return
        opened = !opened
        photoButton.text = activity.getString(if (opened) R.string.peek_photo_hide else R.string.peek_photo_show)
        photoBox.removeAllViews()
        photoBox.visibility = if (opened) View.VISIBLE else View.GONE
        eye.visibility = if (opened) View.GONE else View.VISIBLE
        if (!opened) return
        photoBox.addView(PeekPhotoView(activity, taken, ThemeUi.accent(activity)).apply {
            contentDescription = activity.getString(R.string.peek_photo_desc)
        }, LinearLayout.LayoutParams(-1, -2).apply { gravity = Gravity.CENTER_HORIZONTAL })
        photoBox.addView(TextView(activity).apply {
            text = activity.getString(R.string.peek_photo_note)
            textSize = 13f; gravity = Gravity.CENTER
            setTextColor(ThemeUi.textSecondary(activity))
            setPadding(0, px(10), 0, px(4))
        })
    }

    private fun button(ink: Int, fill: Int) = TextView(activity).apply {
        textSize = 16f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setTextColor(ink)
        minHeight = px(52)
        setPadding(px(20), px(12), px(20), px(12))
        background = GradientDrawable().apply { cornerRadius = 26 * d; setColor(fill) }
        isClickable = true; isFocusable = true
    }

    private fun px(dp: Int) = (dp * d).toInt()

    fun dismiss() {
        try { dialog?.dismiss() } catch (_: Exception) {}
        dialog = null
        shot = null
        val field = typingIn ?: return
        typingIn = null
        if (!activity.isFinishing && field.isAttachedToWindow) field.post {
            if (field.requestFocus()) WindowCompat.getInsetsController(activity.window, field).show(WindowInsetsCompat.Type.ime())
        }
    }
}
