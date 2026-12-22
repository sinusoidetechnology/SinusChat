package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.app.Dialog
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.view.ViewTreeObserver
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.navigation.NavigationBarView
import com.google.android.material.shape.MaterialShapeDrawable
import com.google.android.material.shape.ShapeAppearanceModel
import com.google.android.material.shape.Shapeable
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ThemeManager

object RetroShape {

    private const val RADIUS_DP = 4f

    fun install(activity: Activity) {
        if (!ThemeManager.isRetro(activity)) return
        activity.window?.peekDecorView()?.let { attach(it, true) }
    }

    fun dialog(dialog: Dialog) {
        if (!ThemeManager.isRetro(dialog.context)) return
        dialog.window?.decorView?.let { attach(it, false) }
    }

    private fun attach(root: View, captions: Boolean) {
        if (root.getTag(R.id.retro_shape_root) == true) return
        root.setTag(R.id.retro_shape_root, true)
        val radius = RADIUS_DP * root.resources.displayMetrics.density
        var pending = true
        val layout = ViewTreeObserver.OnGlobalLayoutListener { pending = true }
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            if (pending && ThemeManager.isRetro(root.context)) {
                pending = false
                backLabels = if (captions) setOf(root.resources.getString(R.string.back),
                    root.resources.getString(R.string.action_back)) else emptySet()
                walk(root, radius)
                if (captions) captionCandidates.forEach { caption(it, root) }
                captionCandidates.clear()
            }
            true
        }
        root.viewTreeObserver.addOnGlobalLayoutListener(layout)
        root.viewTreeObserver.addOnPreDrawListener(preDraw)
        root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                v.viewTreeObserver.removeOnGlobalLayoutListener(layout)
                v.viewTreeObserver.removeOnPreDrawListener(preDraw)
                v.setTag(R.id.retro_shape_root, null)
            }
        })
        root.invalidate()
    }

    private fun isPicture(v: View): Boolean {
        if (v.id == View.NO_ID) return false
        val name = try { v.resources.getResourceEntryName(v.id) } catch (_: Exception) { return false }
        return name.contains("avatar") || name.contains("photo")
    }

    private var backLabels: Set<String> = emptySet()
    private val captionCandidates = mutableListOf<View>()

    private fun caption(back: View, decor: View) {
        val bar = back.parent as? ViewGroup ?: return
        if (bar.getTag(R.id.retro_caption) != null) return
        val bg = bar.background
        if (bg != null && bg !is android.graphics.drawable.ColorDrawable) return
        if (bar.width < decor.width * 0.9f) return
        val loc = IntArray(2)
        bar.getLocationInWindow(loc)
        val top = decor.rootWindowInsets?.let {
            androidx.core.view.WindowInsetsCompat.toWindowInsetsCompat(it)
                .getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars()).top
        } ?: 0
        if (loc[1] > top + 1) return
        RetroUi.styleTitleBar(bar)
    }

    private fun walk(v: View, radius: Float) {
        if (backLabels.isNotEmpty() && v is android.widget.ImageView &&
            v.contentDescription?.toString() in backLabels) captionCandidates.add(v)
        if (!isPicture(v)) {
            val bg = v.background
            if (bg != null && v.getTag(R.id.retro_shape_bg) !== bg) {
                v.setTag(R.id.retro_shape_bg, bg)
                square(bg, radius)
            }
            if ((v is Shapeable || v is NavigationBarView) && v.getTag(R.id.retro_shape_root) != true) {
                v.setTag(R.id.retro_shape_root, true)
                if (v is Shapeable) {
                    try {
                        v.shapeAppearanceModel = v.shapeAppearanceModel.withCornerSize(radius)
                    } catch (_: IllegalStateException) {
                    }
                }
                if (v is NavigationBarView) v.itemActiveIndicatorShapeAppearance =
                    ShapeAppearanceModel.builder().setAllCornerSizes(radius).build()
            }
            if (v is MaterialSwitch && v.getTag(R.id.retro_shape_root) != true) {
                v.setTag(R.id.retro_shape_root, true)
                checkbox(v)
            }
            if (v is MaterialCheckBox && v.getTag(R.id.retro_shape_root) != true) {
                v.setTag(R.id.retro_shape_root, true)
                v.buttonTintList = null
                v.isUseMaterialThemeColors = false
                v.buttonDrawable = RetroCheckDrawable(v.resources.displayMetrics.density)
            }
            if (v.clipToOutline && v.outlineProvider !== ViewOutlineProvider.BACKGROUND &&
                v.outlineProvider !== ViewOutlineProvider.BOUNDS && v.outlineProvider !== ViewOutlineProvider.PADDED_BOUNDS) {
                v.outlineProvider = ViewOutlineProvider.BOUNDS
            }
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), radius)
    }

    private fun checkbox(v: MaterialSwitch) {
        val density = v.resources.displayMetrics.density
        v.trackTintList = null
        v.thumbTintList = null
        v.trackDecorationTintList = null
        v.thumbIconDrawable = null
        v.trackDecorationDrawable = null
        v.thumbDrawable = GradientDrawable().apply {
            setColor(Color.TRANSPARENT)
            setSize((RetroCheckDrawable.SIZE / 2f * density).toInt(), (RetroCheckDrawable.SIZE * density).toInt())
        }
        v.trackDrawable = RetroCheckDrawable(density)
        v.switchMinWidth = (RetroCheckDrawable.SIZE * density).toInt()
        v.showText = false
        v.requestLayout()
        v.invalidate()
    }

    private fun square(d: Drawable, radius: Float) {
        when (d) {
            is GradientDrawable -> if (d.shape != GradientDrawable.OVAL &&
                (d.cornerRadius > radius || d.cornerRadii != null)) {
                d.mutate()
                d.cornerRadius = radius
            }
            is MaterialShapeDrawable -> d.shapeAppearanceModel = d.shapeAppearanceModel.withCornerSize(radius)
            is LayerDrawable -> for (i in 0 until d.numberOfLayers) d.getDrawable(i)?.let { square(it, radius) }
            is DrawableContainer -> (d.constantState as? DrawableContainer.DrawableContainerState)
                ?.children?.forEach { child -> child?.let { square(it, radius) } }
            is DrawableWrapper -> d.drawable?.let { square(it, radius) }
        }
    }
}
