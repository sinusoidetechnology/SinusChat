package pl.sinusoide.sinuschat.bt

import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import pl.sinusoide.sinuschat.ui.PaperSheetDialog
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ui.FlowGlass
import pl.sinusoide.sinuschat.ui.SineProgressRing
import pl.sinusoide.sinuschat.ui.ThemeUi

class BtCodeSheet(
    private val activity: Activity,
    title: String,
    message: String,
    code: String?,
    positive: String?,
    negative: String,
    private val onPositive: () -> Unit,
    private val onNegative: () -> Unit
) {
    private val d = activity.resources.displayMetrics.density
    private val sheet = PaperSheetDialog(activity, R.style.Theme_SinusChat_BottomSheet)
    private val accent = ThemeUi.accent(activity)
    private val primary = ThemeUi.textPrimary(activity)
    private val secondary = ThemeUi.textSecondary(activity)
    private val ease = PathInterpolator(0.23f, 1f, 0.32f, 1f)
    private var answered = false
    private val messageView: TextView
    private val codeRow: LinearLayout
    private val loader: SineProgressRing
    private val breathe: ObjectAnimator

    init {
        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * d).toInt(), (12 * d).toInt(), (24 * d).toInt(), (20 * d).toInt())
        }
        root.addView(View(activity).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * d; setColor(ThemeUi.handle(activity)) }
        }, LinearLayout.LayoutParams((36 * d).toInt(), (4 * d).toInt()).apply { bottomMargin = (22 * d).toInt() })

        val halo = LinearLayout(activity).apply {
            gravity = Gravity.CENTER
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((accent and 0x00FFFFFF) or 0x14000000) }
        }
        halo.addView(ImageView(activity).apply {
            setImageResource(R.drawable.ic_new_phone)
            setColorFilter(accent)
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor((accent and 0x00FFFFFF) or 0x2E000000) }
            val p = (15 * d).toInt(); setPadding(p, p, p, p)
        }, LinearLayout.LayoutParams((58 * d).toInt(), (58 * d).toInt()))
        root.addView(halo, LinearLayout.LayoutParams((84 * d).toInt(), (84 * d).toInt()).apply { bottomMargin = (14 * d).toInt() })
        breathe = ObjectAnimator.ofPropertyValuesHolder(halo,
            PropertyValuesHolder.ofFloat(View.SCALE_X, 1f, 1.07f, 1f),
            PropertyValuesHolder.ofFloat(View.SCALE_Y, 1f, 1.07f, 1f)).apply {
            duration = 1600; repeatCount = ObjectAnimator.INFINITE
            start()
        }

        root.addView(TextView(activity).apply {
            text = title
            textSize = 20f; setTextColor(primary); typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })
        messageView = TextView(activity).apply {
            text = message
            textSize = 14f; setTextColor(secondary); gravity = Gravity.CENTER
            setLineSpacing(0f, 1.15f)
            setPadding(0, (8 * d).toInt(), 0, (18 * d).toInt())
        }
        root.addView(messageView)

        val stage = FrameLayout(activity)
        loader = SineProgressRing(activity).apply {
            color = accent; disc = 0; showCancel = false; isClickable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        stage.addView(loader, FrameLayout.LayoutParams((44 * d).toInt(), (44 * d).toInt(), Gravity.CENTER))
        codeRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            visibility = View.INVISIBLE
        }
        stage.addView(codeRow, FrameLayout.LayoutParams(-2, -2, Gravity.CENTER))
        root.addView(stage, LinearLayout.LayoutParams(-1, (62 * d).toInt()).apply { bottomMargin = (22 * d).toInt() })

        if (positive != null) {
            root.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = 26 * d; setColor(accent) }
                setPadding(0, (14 * d).toInt(), 0, (14 * d).toInt())
                isClickable = true
                addView(ImageView(activity).apply {
                    setImageResource(R.drawable.ic_bluetooth)
                    setColorFilter(Color.WHITE)
                }, LinearLayout.LayoutParams((20 * d).toInt(), (20 * d).toInt()).apply { marginEnd = (8 * d).toInt() })
                addView(TextView(activity).apply {
                    text = positive
                    textSize = 16f; setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD
                })
                setOnClickListener {
                    answered = true
                    sheet.dismiss()
                    onPositive()
                }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        root.addView(TextView(activity).apply {
            text = negative
            textSize = 15f; setTextColor(secondary); gravity = Gravity.CENTER
            setPadding(0, (14 * d).toInt(), 0, (4 * d).toInt())
            isClickable = true
            setOnClickListener { sheet.dismiss() }
        }, LinearLayout.LayoutParams(-1, -2))

        sheet.setOnDismissListener {
            breathe.cancel()
            if (!answered) { answered = true; onNegative() }
        }
        sheet.setContentView(root)
        if (code != null) setCode(code, animate = false)
    }

    fun show() {
        if (activity.isFinishing || activity.isDestroyed) return
        FlowGlass.show(sheet)
    }

    fun setMessage(text: String) { messageView.text = text }

    fun setCode(sas: String, animate: Boolean = true) {
        codeRow.removeAllViews()
        val digits = sas.filter { it.isDigit() }
        digits.forEachIndexed { i, ch ->
            if (i == 3) codeRow.addView(View(activity), LinearLayout.LayoutParams((14 * d).toInt(), 1))
            val cell = TextView(activity).apply {
                text = ch.toString()
                textSize = 28f; setTextColor(primary); typeface = Typeface.DEFAULT_BOLD
                fontFeatureSettings = "tnum"
                gravity = Gravity.CENTER
                background = GradientDrawable().apply { cornerRadius = 12 * d; setColor((accent and 0x00FFFFFF) or 0x22000000) }
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
            codeRow.addView(cell, LinearLayout.LayoutParams((40 * d).toInt(), (54 * d).toInt()).apply {
                marginStart = (3 * d).toInt(); marginEnd = (3 * d).toInt()
            })
            if (animate) {
                cell.alpha = 0f; cell.translationY = 10 * d
                cell.animate().alpha(1f).translationY(0f).setStartDelay(60L + i * 45L).setDuration(260)
                    .setInterpolator(ease).start()
            }
        }
        codeRow.contentDescription = digits.chunked(3).joinToString(" ")
        codeRow.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
        codeRow.visibility = View.VISIBLE
        if (animate) loader.animate().alpha(0f).setDuration(160).withEndAction { loader.visibility = View.GONE }.start()
        else loader.visibility = View.GONE
    }

    fun dismiss() {
        if (sheet.isShowing) sheet.dismiss()
    }

    fun close() {
        answered = true
        dismiss()
    }
}
