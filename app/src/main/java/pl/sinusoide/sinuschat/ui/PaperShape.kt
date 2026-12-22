package pl.sinusoide.sinuschat.ui

import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.DrawableContainer
import android.graphics.drawable.DrawableWrapper
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.VectorDrawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import androidx.appcompat.widget.SwitchCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.shape.MaterialShapeDrawable
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ThemeManager
import kotlin.math.abs

object PaperShape {

    fun attach(root: View) {
        if (root.getTag(R.id.paper_shape) == true) return
        root.setTag(R.id.paper_shape, true)
        val line = root.resources.displayMetrics.density.toInt().coerceAtLeast(1)
        var pending = true
        val layout = ViewTreeObserver.OnGlobalLayoutListener { pending = true }
        val preDraw = ViewTreeObserver.OnPreDrawListener {
            if (pending && ThemeManager.isPaper(root.context)) {
                pending = false
                walk(root, root.resources.displayMetrics.widthPixels, line)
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
                v.setTag(R.id.paper_shape, null)
            }
        })
        root.invalidate()
    }

    fun keep(v: View) = v.setTag(R.id.paper_keep, true)

    private fun walk(v: View, screen: Int, line: Int) {
        if (v.getTag(R.id.paper_keep) == true || v.getTag(R.id.flow_glass_keep) == true) return
        if (v.elevation > 0.5f) flatten(v, screen, line)
        val bg = v.background
        if (bg != null && v.getTag(R.id.paper_shape_bg) !== bg) {
            v.setTag(R.id.paper_shape_bg, bg)
            val sheet = if (screen > 0 && v.width >= screen) sheetRadius(bg) else 0f
            if (sheet > 0f) { if (v.foreground == null) v.foreground = PaperSheetEdge(line.toFloat(), sheet) }
            else outline(bg, v.backgroundTintList?.defaultColor, line)
            if (!isPicture(v)) blacken(bg)
            if (!darkBehind(v)) wash(bg, v.isClickable, line)
            if (v.isClickable && !isPicture(v)) fill(v, bg)
        }
        when (v) {
            is EditText -> {}
            is SwitchCompat -> toggle(v)
            is android.widget.Switch -> toggle(v)
            is TextView -> if (vivid(v.currentTextColor) && lightBehind(v)) v.setTextColor(PaperUi.INK)
            is ImageView -> icon(v)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i), screen, line)
    }

    private fun states(on: Int, off: Int) =
        ColorStateList(arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(on, off))

    private fun toggle(v: SwitchCompat) {
        if (v.getTag(R.id.paper_icon) == true) return
        v.setTag(R.id.paper_icon, true)
        v.trackTintList = states(PaperUi.INK, if (v is MaterialSwitch) Color.WHITE else 0xFF8A8A8A.toInt())
        v.thumbTintList = states(Color.WHITE, if (v is MaterialSwitch) PaperUi.INK else Color.WHITE)
        (v as? MaterialSwitch)?.trackDecorationTintList = states(PaperUi.INK, PaperUi.LINE)
    }

    private fun toggle(v: android.widget.Switch) {
        if (v.getTag(R.id.paper_icon) == true) return
        v.setTag(R.id.paper_icon, true)
        v.trackTintList = states(PaperUi.INK, 0xFF8A8A8A.toInt())
        v.thumbTintList = states(PaperUi.INK, Color.WHITE)
    }

    private fun flatten(v: View, screen: Int, line: Int) {
        v.stateListAnimator = null
        v.elevation = v.elevation * 0.001f
        v.translationZ = 0f
        if (v.background == null || v.foreground != null) return
        if (screen <= 0 || v.width < screen || v.height >= screen || divided(v, line)) return
        v.foreground = PaperRuleDrawable(line, bottom = v.top < v.height * 2)
    }

    private fun divided(v: View, line: Int): Boolean {
        val p = v.parent as? ViewGroup ?: return false
        for (i in p.indexOfChild(v) + 1 until p.childCount) {
            val next = p.getChildAt(i)
            if (next.visibility != View.VISIBLE) continue
            return next !is ViewGroup && next.height in 1..line * 2
        }
        return false
    }

    private fun isPicture(v: View): Boolean {
        if (v.id == View.NO_ID) return false
        val name = try { v.resources.getResourceEntryName(v.id) } catch (_: Exception) { return false }
        return name.contains("avatar") || name.contains("photo")
    }

    private fun vivid(c: Int): Boolean {
        if (Color.alpha(c) < 0x80) return false
        val hi = maxOf(Color.red(c), Color.green(c), Color.blue(c))
        val lo = minOf(Color.red(c), Color.green(c), Color.blue(c))
        return hi - lo > 60
    }

    private fun light(c: Int): Boolean =
        Color.alpha(c) >= 0xD0 && minOf(Color.red(c), Color.green(c), Color.blue(c)) >= 0xE4

    private fun luma(c: Int): Int = (Color.red(c) * 30 + Color.green(c) * 50 + Color.blue(c) * 20) / 100

    private fun lightBehind(start: View): Boolean {
        var v: View? = start
        while (v != null) {
            val d = v.background
            if (d != null) {
                val c = solid(d, v.backgroundTintList?.defaultColor) ?: return false
                if (Color.alpha(c) > 0x90) return luma(c) > 0x98
            }
            v = v.parent as? View
        }
        return true
    }

    private fun darkBehind(v: View): Boolean {
        var p = v.parent as? View
        while (p != null) {
            val d = p.background
            if (d != null) {
                val c = solid(d, p.backgroundTintList?.defaultColor) ?: return false
                if (Color.alpha(c) > 0x90) return luma(c) < 0x50
            }
            p = p.parent as? View
        }
        return false
    }

    private fun solid(d: Drawable, tint: Int?): Int? = when (d) {
        is ColorDrawable -> d.color
        is GradientDrawable -> tint ?: d.color?.defaultColor ?: d.colors?.let { c -> c.minByOrNull { luma(it) } } ?: 0
        is MaterialShapeDrawable -> d.fillColor?.defaultColor ?: 0
        is RippleDrawable -> (0 until d.numberOfLayers).firstOrNull { d.getId(it) != android.R.id.mask }
            ?.let { solid(d.getDrawable(it), tint) } ?: 0
        is LayerDrawable -> if (d.numberOfLayers == 0) 0 else d.getDrawable(0)?.let { solid(it, tint) } ?: 0
        is DrawableContainer -> d.current.let { if (it === d) 0 else solid(it, tint) }
        is DrawableWrapper -> d.drawable?.let { solid(it, tint) } ?: 0
        else -> null
    }

    private fun fill(v: View, d: Drawable) {
        if (v is MaterialButton) {
            val c = v.backgroundTintList?.defaultColor ?: return
            if (Color.alpha(c) > 0xD0 && vivid(c)) v.backgroundTintList = ColorStateList.valueOf(PaperUi.INK)
            return
        }
        val shape = (d as? GradientDrawable) ?: (d as? RippleDrawable)?.takeIf { it.numberOfLayers > 0 }?.getDrawable(0) as? GradientDrawable ?: return
        val c = v.backgroundTintList?.defaultColor ?: shape.color?.defaultColor ?: return
        if (Color.alpha(c) <= 0xD0 || !vivid(c)) return
        if (v.backgroundTintList != null) v.backgroundTintList = ColorStateList.valueOf(PaperUi.INK)
        else { shape.mutate(); (shape as GradientDrawable).setColor(PaperUi.INK) }
    }

    private fun sheetRadius(d: Drawable): Float = when (d) {
        is GradientDrawable -> (try { d.cornerRadii } catch (_: Exception) { null })
            ?.let { if (it[0] > 0f && it[4] == 0f && it[6] == 0f) it[0] else 0f } ?: 0f
        is MaterialShapeDrawable -> if (d.bottomLeftCornerResolvedSize == 0f) d.topLeftCornerResolvedSize else 0f
        else -> 0f
    }

    private fun blacken(d: Drawable) {
        if (d !is GradientDrawable) return
        val c = d.colors ?: return
        if (c.any { Color.alpha(it) < 0xD0 } || c.none { vivid(it) }) return
        d.mutate()
        d.colors = IntArray(c.size) { PaperUi.INK }
    }

    private fun wash(d: Drawable, button: Boolean, line: Int) {
        if (d !is GradientDrawable || d.shape == GradientDrawable.LINE) return
        val c = d.color?.defaultColor ?: return
        if (Color.alpha(c) !in 0x10..0x48) return
        d.mutate()
        d.setColor((PaperUi.INK and 0x00FFFFFF) or 0x14000000)
        if (button && d.cornerRadius > 0f) d.setStroke(line, PaperUi.LINE)
    }

    private val inkFilter = PorterDuffColorFilter(PaperUi.INK, PorterDuff.Mode.SRC_ATOP)
    private const val PROBE = 24
    private val probe by lazy { Bitmap.createBitmap(PROBE, PROBE, Bitmap.Config.ARGB_8888) }
    private val pixels = IntArray(PROBE * PROBE)

    private fun render(d: Drawable) {
        probe.eraseColor(Color.TRANSPARENT)
        d.draw(Canvas(probe))
        probe.getPixels(pixels, 0, PROBE, 0, 0, PROBE, PROBE)
    }

    private fun icon(v: ImageView) {
        val d = v.drawable ?: return
        if (d !is VectorDrawable && d !is VectorDrawableCompat) {
            if (v.colorFilter === inkFilter) v.colorFilter = null
            return
        }
        val seen = v.getTag(R.id.paper_icon) as? Pair<*, *>
        if (seen != null && seen.first === d && seen.second === v.colorFilter) return
        val copy = d.constantState?.newDrawable(v.resources)?.mutate()
        if (copy != null) {
            copy.colorFilter = v.colorFilter
            v.imageTintList?.let { copy.setTintList(it) }
            copy.setBounds(0, 0, PROBE, PROBE)
            render(copy)
            if (pixels.any { Color.alpha(it) > 0xB0 && vivid(it) } && lightBehind(v)) v.colorFilter = inkFilter
        }
        v.setTag(R.id.paper_icon, Pair(d, v.colorFilter))
    }

    private fun framed(d: GradientDrawable, fill: Int): Boolean {
        val old = d.copyBounds()
        d.setBounds(0, 0, PROBE, PROBE)
        render(d)
        d.bounds = old
        val edge = pixels[PROBE / 2 * PROBE]
        return Color.alpha(edge) > 0x60 && abs(luma(edge) - luma(fill)) > 40
    }

    private fun outline(d: Drawable, tint: Int?, line: Int) {
        when (d) {
            is GradientDrawable -> {
                val fill = tint ?: d.color?.defaultColor ?: return
                val round = d.shape == GradientDrawable.OVAL || d.cornerRadius > 0f ||
                    (try { d.cornerRadii } catch (_: Exception) { null }) != null
                if (round && light(fill) && !framed(d, fill)) {
                    d.mutate()
                    d.setStroke(line, PaperUi.LINE)
                }
            }
            is MaterialShapeDrawable -> {
                val fill = d.fillColor?.defaultColor ?: return
                if (light(fill) && d.strokeWidth == 0f) d.setStroke(line.toFloat(), PaperUi.LINE)
            }
            is LayerDrawable -> for (i in 0 until d.numberOfLayers)
                if (d.getId(i) != android.R.id.mask) d.getDrawable(i)?.let { outline(it, null, line) }
            is DrawableContainer -> (d.constantState as? DrawableContainer.DrawableContainerState)
                ?.children?.forEach { child -> child?.let { outline(it, null, line) } }
            is DrawableWrapper -> d.drawable?.let { outline(it, null, line) }
        }
    }
}

class PaperSheetEdge(private val line: Float, private val radius: Float) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = PaperUi.LINE; style = Paint.Style.STROKE; strokeWidth = line }
    private val path = android.graphics.Path()

    override fun draw(canvas: Canvas) {
        val h = line / 2f
        val w = bounds.width().toFloat()
        path.rewind()
        path.moveTo(h, radius + h)
        path.arcTo(h, h, 2 * radius + h, 2 * radius + h, 180f, 90f, false)
        path.arcTo(w - 2 * radius - h, h, w - h, 2 * radius + h, 270f, 90f, false)
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class PaperRuleDrawable(private val line: Int, private val bottom: Boolean) : Drawable() {
    private val paint = Paint().apply { color = PaperUi.LINE }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val y = if (bottom) b.bottom - line else b.top
        canvas.drawRect(b.left.toFloat(), y.toFloat(), b.right.toFloat(), (y + line).toFloat(), paint)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
