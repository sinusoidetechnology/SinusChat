package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetDialog
import pl.sinusoide.sinuschat.R

object InfoSheet {

    class Action(val text: String, val onClick: () -> Unit)

    fun show(
        activity: Activity,
        icon: Int,
        title: String,
        desc: String?,
        primary: Action? = null,
        secondary: Action? = null,
        cancel: String? = null,
        content: View? = null,
        onDismiss: (() -> Unit)? = null,
    ): BottomSheetDialog? {
        if (activity.isFinishing || activity.isDestroyed) return null
        val ctx = activity
        val dp = ctx.resources.displayMetrics.density
        val sheet = BottomSheetDialog(ctx, R.style.Theme_SinusChat_BottomSheet)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((24 * dp).toInt(), (12 * dp).toInt(), (24 * dp).toInt(), (20 * dp).toInt())
        }
        root.addView(View(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = 3 * dp; setColor(ThemeUi.handle(ctx)) }
        }, LinearLayout.LayoutParams((36 * dp).toInt(), (4 * dp).toInt()).apply { bottomMargin = (20 * dp).toInt() })
        root.addView(ImageView(ctx).apply {
            setImageResource(icon)
            setColorFilter(ThemeUi.accent(ctx))
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor((ThemeUi.accent(ctx) and 0x00FFFFFF) or 0x26000000)
            }
            val p = (16 * dp).toInt(); setPadding(p, p, p, p)
        }, LinearLayout.LayoutParams((64 * dp).toInt(), (64 * dp).toInt()).apply { bottomMargin = (16 * dp).toInt() })
        root.addView(TextView(ctx).apply {
            text = title; textSize = 20f
            setTextColor(ThemeUi.textPrimary(ctx))
            typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        })
        if (!desc.isNullOrEmpty()) root.addView(TextView(ctx).apply {
            text = desc; textSize = 14.5f
            setTextColor(ThemeUi.textSecondary(ctx))
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.2f)
        }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (8 * dp).toInt(); bottomMargin = (18 * dp).toInt() })
        if (content != null) root.addView(content, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = (12 * dp).toInt() })
        primary?.let { a ->
            root.addView(TextView(ctx).apply {
                text = a.text; textSize = 16f
                setTextColor(Color.WHITE); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = ThemeUi.rounded(ctx, ThemeUi.accent(ctx), 26f)
                setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
                setOnClickListener { sheet.dismiss(); a.onClick() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        secondary?.let { a ->
            root.addView(TextView(ctx).apply {
                text = a.text; textSize = 15f
                setTextColor(ThemeUi.accent(ctx)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    cornerRadius = 26 * dp
                    setStroke((1.5f * dp).toInt().coerceAtLeast(1), ThemeUi.accent(ctx))
                }
                setPadding(0, (13 * dp).toInt(), 0, (13 * dp).toInt())
                setOnClickListener { sheet.dismiss(); a.onClick() }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = (10 * dp).toInt() })
        }
        cancel?.let { t ->
            root.addView(TextView(ctx).apply {
                text = t; textSize = 14.5f
                setTextColor(ThemeUi.textSecondary(ctx)); typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setPadding(0, (16 * dp).toInt(), 0, (6 * dp).toInt())
                setOnClickListener { sheet.dismiss() }
            }, LinearLayout.LayoutParams(-1, -2))
        }
        val scroll = android.widget.ScrollView(ctx).apply { addView(root) }
        sheet.setContentView(scroll)
        onDismiss?.let { d -> sheet.setOnDismissListener { d() } }
        FlowGlass.show(sheet)
        sheet.show()
        return sheet
    }
}
