package pl.sinusoide.sinuschat.ui

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.VectorDrawable
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.view.WindowCompat
import androidx.vectordrawable.graphics.drawable.VectorDrawableCompat
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.util.ThemeManager
import kotlin.math.max
import kotlin.math.min

object GlassCorners {
    @Volatile var maxDp: Float = Float.MAX_VALUE

    fun cap(px: Float, density: Float): Float = min(px, maxDp * density)

    fun cap(radii: FloatArray, density: Float): FloatArray =
        if (maxDp == Float.MAX_VALUE) radii else FloatArray(radii.size) { cap(radii[it], density) }
}

object RetroUi {

    const val ACCENT = 0xFF3C9BEA.toInt()
    const val NAVY = 0xFF1B2B40.toInt()
    const val INK = 0xFF0B3B78.toInt()
    const val GLASS_TOP = 0xFF8DB7E8.toInt()
    const val GLASS_MID = 0xFF4C84CB.toInt()
    const val GLASS_LOW = 0xFF3F77C1.toInt()
    const val FIELD = 0xFFABADB3.toInt()
    const val FOCUS = 0xFF3C7FB1.toInt()
    const val TASKBAR_LOW = 0xF20C1A2E.toInt()
    const val PANEL = 0xD90E2A52.toInt()
    const val PANEL_LINE = 0xFF5A7AA6.toInt()
    const val LINK = 0xFF8CC8FF.toInt()
    const val SKY = 0xFFCDE9FF.toInt()

    fun active(ctx: Context): Boolean = ThemeManager.isRetro(ctx)

    fun titleBar(ctx: Context, radiusDp: Float = 0f): Drawable =
        AeroGlassDrawable(ctx.resources.displayMetrics.density, radiusDp)

    fun sunken(ctx: Context): Drawable = GradientDrawable().apply {
        val d = ctx.resources.displayMetrics.density
        setColor(Color.WHITE)
        cornerRadius = 3f * d
        setStroke(d.toInt().coerceAtLeast(1), FIELD)
    }

    fun panel(ctx: Context): Drawable = GradientDrawable().apply {
        val d = ctx.resources.displayMetrics.density
        setColor(PANEL)
        setStroke(d.toInt().coerceAtLeast(1), PANEL_LINE)
    }

    fun button(ctx: Context): Drawable = Win7ButtonDrawable(ctx.resources.displayMetrics.density, false)

    fun pressed(ctx: Context): Drawable = Win7ButtonDrawable(ctx.resources.displayMetrics.density, true)

    private val NORMAL_STOPS = intArrayOf(0xFFF2F2F2.toInt(), 0xFFEBEBEB.toInt(), 0xFFDDDDDD.toInt(), 0xFFCFCFCF.toInt())
    private val PRESSED_STOPS = intArrayOf(0xFFE5F4FC.toInt(), 0xFFC4E5F6.toInt(), 0xFF98D1EF.toInt(), 0xFF68B3DB.toInt())
    private val SPLIT = floatArrayOf(0f, 0.5f, 0.5f, 1f)

    fun drawButton(canvas: Canvas, box: RectF, pressed: Boolean, density: Float, fill: Paint, rim: Paint) {
        val r = 3f * density
        val sw = density.coerceAtLeast(1f)
        fill.style = Paint.Style.FILL
        fill.alpha = 255
        fill.shader = LinearGradient(0f, box.top, 0f, box.bottom,
            if (pressed) PRESSED_STOPS else NORMAL_STOPS, SPLIT, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, fill)
        fill.shader = null
        rim.style = Paint.Style.STROKE
        rim.shader = null
        rim.strokeWidth = sw
        rim.color = 0xCCFFFFFF.toInt()
        val inner = RectF(box.left + sw, box.top + sw, box.right - sw, box.bottom - sw)
        canvas.drawRoundRect(inner, r - sw, r - sw, rim)
        rim.color = if (pressed) 0xFF2C628B.toInt() else 0xFF707070.toInt()
        canvas.drawRoundRect(box, r, r, rim)
    }

    fun drawTaskButton(canvas: Canvas, box: RectF, glow: Int, density: Float, fill: Paint, rim: Paint) {
        val r = 3f * density
        val px = density.coerceAtLeast(1f)
        fill.style = Paint.Style.FILL
        fill.alpha = 255
        fill.shader = LinearGradient(0f, box.top, 0f, box.bottom,
            intArrayOf(0x52FFFFFF, 0x24FFFFFF, 0x0FFFFFFF, 0x29FFFFFF), SPLIT, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, fill)
        val rgb = glow and 0x00FFFFFF
        fill.shader = RadialGradient(box.centerX(), box.bottom, max(box.width() * 0.62f, box.height()),
            intArrayOf(rgb or 0xD9000000.toInt(), rgb or 0x59000000, rgb), floatArrayOf(0f, 0.45f, 1f), Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, fill)
        fill.shader = LinearGradient(0f, box.top, 0f, box.top + box.height() * 0.5f,
            0x40FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawRoundRect(box, r, r, fill)
        fill.shader = null
        rim.style = Paint.Style.STROKE
        rim.shader = null
        rim.strokeWidth = px
        rim.color = 0x80FFFFFF.toInt()
        val inner = RectF(box.left + px * 1.5f, box.top + px * 1.5f, box.right - px * 1.5f, box.bottom - px * 1.5f)
        canvas.drawRoundRect(inner, r - px, r - px, rim)
        rim.color = 0xD90A1424.toInt()
        val outer = RectF(box.left + px / 2f, box.top + px / 2f, box.right - px / 2f, box.bottom - px / 2f)
        canvas.drawRoundRect(outer, r, r, rim)
    }

    fun styleTitleBar(bar: View, radiusDp: Float = 0f) {
        bar.setTag(R.id.flow_glass_keep, true)
        bar.backgroundTintList = null
        bar.background = titleBar(bar.context, radiusDp)
        caption(bar, true)
        if (bar.getTag(R.id.retro_caption) != null) return
        val listener = android.view.ViewTreeObserver.OnGlobalLayoutListener { caption(bar, true) }
        bar.setTag(R.id.retro_caption, listener)
        bar.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnGlobalLayoutListener(listener) }
            override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnGlobalLayoutListener(listener) }
        })
        if (bar.isAttachedToWindow) bar.viewTreeObserver.addOnGlobalLayoutListener(listener)
    }

    private fun caption(v: View, root: Boolean) {
        val bg = v.background
        if (!root && bg != null && bg !is RippleDrawable) return
        if (!root && v.getTag(R.id.flow_glass_keep) == true) return
        when (v) {
            is EditText -> return
            is TextView -> if (v.shadowRadius == 0f || isLight(v.currentTextColor)) glowText(v)
            is ImageView -> if (!isPicture(v)) glossIcon(v, null)
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) caption(v.getChildAt(i), false)
    }

    fun isLight(c: Int): Boolean = androidx.core.graphics.ColorUtils.calculateLuminance(c or 0xFF000000.toInt()) > 0.3

    fun glowText(tv: TextView) {
        if (isLight(tv.currentTextColor)) tv.setTextColor(Color.BLACK)
        tv.setShadowLayer(7f * tv.resources.displayMetrics.density, 0f, 0f, 0xF2FFFFFF.toInt())
    }

    fun glossIcon(iv: ImageView, base: Int?) {
        val src = iv.drawable ?: return
        if (src is AeroIconDrawable || src is BitmapDrawable) return
        if (src !is VectorDrawable && src !is VectorDrawableCompat) return
        iv.imageTintList = null
        iv.setColorFilter(Color.WHITE)
        iv.setImageDrawable(AeroIconDrawable(src.mutate(), base ?: Color.WHITE))
    }

    fun icon(ctx: Context, res: Int, base: Int): Drawable? {
        val src = androidx.core.content.ContextCompat.getDrawable(ctx, res)?.mutate() ?: return null
        return AeroIconDrawable(src, base)
    }

    private fun isPicture(v: View): Boolean {
        if (v.id == View.NO_ID) return false
        val name = try { v.resources.getResourceEntryName(v.id) } catch (_: Exception) { return false }
        return name.contains("avatar") || name.contains("photo") || name.contains("image")
    }

    fun tabColor(iconRes: Int): Int = when (iconRes) {
        R.drawable.ic_chat -> 0xFF3A9BF0.toInt()
        R.drawable.ic_call_answer -> 0xFF3DB14B.toInt()
        R.drawable.ic_sinia -> 0xFFF5B82E.toInt()
        R.drawable.ic_settings -> 0xFF9DB4CE.toInt()
        else -> 0xFF6FB5F2.toInt()
    }

    fun lightStatusIcons(activity: Activity) {
        WindowCompat.getInsetsController(activity.window, activity.window.decorView)
            .isAppearanceLightStatusBars = false
    }
}

class Win7ButtonDrawable(private val density: Float, private val pressed: Boolean) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG)
    private val box = RectF()

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val sw = density.coerceAtLeast(1f)
        box.set(b.left + sw / 2f, b.top + sw / 2f, b.right - sw / 2f, b.bottom - sw / 2f)
        RetroUi.drawButton(canvas, box, pressed, density, fill, rim)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class AeroGlassDrawable(private val density: Float, private val radiusDp: Float = 0f) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val streak = Paint(Paint.ANTI_ALIAS_FLAG)
    private val sheen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val clip = Path()
    private val box = RectF()
    private var streaks: List<Pair<Path, Float>> = emptyList()
    private var builtW = -1
    private var builtH = -1

    private fun build(w: Float, h: Float) {
        if (w.toInt() == builtW && h.toInt() == builtH) return
        builtW = w.toInt(); builtH = h.toInt()
        val lean = 0.62f * h
        val period = max(w, 360f * density)
        val out = ArrayList<Pair<Path, Float>>()
        var base = -lean
        while (base < w + lean) {
            for (s in STREAKS) {
                val x = base + s[0] * period
                val sw = s[1] * density * 0.7f
                out += Path().apply {
                    moveTo(x, 0f); lineTo(x + sw, 0f); lineTo(x + sw - lean, h); lineTo(x - lean, h); close()
                } to s[2]
            }
            base += period
        }
        streaks = out
        fill.shader = LinearGradient(0f, 0f, 0f, h, intArrayOf(RetroUi.GLASS_TOP, RetroUi.GLASS_MID, RetroUi.GLASS_LOW),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
        val sh = min(h * 0.45f, 26f * density)
        sheen.shader = LinearGradient(0f, 0f, 0f, sh, 0x80FFFFFF.toInt(), 0x00FFFFFF, Shader.TileMode.CLAMP)
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        build(w, h)
        val r = radiusDp * density
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        if (r > 0f) {
            clip.reset()
            box.set(0f, 0f, w, h)
            clip.addRoundRect(box, r, r, Path.Direction.CW)
            canvas.clipPath(clip)
        }
        canvas.drawRect(0f, 0f, w, h, fill)
        for ((path, a) in streaks) {
            streak.color = Color.argb((255 * min(1f, a * 1.6f)).toInt(), 255, 255, 255)
            canvas.drawPath(path, streak)
        }
        canvas.drawRect(0f, 0f, w, min(h * 0.45f, 26f * density), sheen)
        val px = density.coerceAtLeast(1f)
        if (r > 0f) {
            line.style = Paint.Style.STROKE
            line.strokeWidth = px
            line.color = 0x99FFFFFF.toInt()
            box.set(px * 1.5f, px * 1.5f, w - px * 1.5f, h - px * 1.5f)
            canvas.drawRoundRect(box, r - px, r - px, line)
            line.color = 0xD91B3A63.toInt()
            box.set(px / 2f, px / 2f, w - px / 2f, h - px / 2f)
            canvas.drawRoundRect(box, r, r, line)
        } else {
            line.style = Paint.Style.FILL
            line.color = 0x66FFFFFF
            canvas.drawRect(0f, h - 2 * px, w, h - px, line)
            line.color = 0xCC1B3A63.toInt()
            canvas.drawRect(0f, h - px, w, h, line)
        }
        canvas.restore()
    }

    override fun getOutline(outline: Outline) {
        if (radiusDp > 0f) outline.setRoundRect(bounds, radiusDp * density) else outline.setRect(bounds)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = if (radiusDp > 0f) PixelFormat.TRANSLUCENT else PixelFormat.OPAQUE

    private companion object {
        val STREAKS = arrayOf(
            floatArrayOf(0.02f, 26f, 0.10f), floatArrayOf(0.09f, 9f, 0.16f), floatArrayOf(0.15f, 54f, 0.06f),
            floatArrayOf(0.27f, 14f, 0.13f), floatArrayOf(0.33f, 34f, 0.07f), floatArrayOf(0.46f, 7f, 0.18f),
            floatArrayOf(0.52f, 46f, 0.06f), floatArrayOf(0.63f, 18f, 0.12f), floatArrayOf(0.71f, 30f, 0.08f),
            floatArrayOf(0.82f, 10f, 0.15f), floatArrayOf(0.88f, 40f, 0.06f), floatArrayOf(0.97f, 16f, 0.11f)
        )
    }
}

class TaskbarDrawable(private val density: Float) : Drawable() {
    private val fill = Paint()
    private val sheen = Paint()
    private val line = Paint()
    private var builtH = -1

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val top = b.top.toFloat()
        val h = b.height().toFloat()
        if (builtH != b.height()) {
            builtH = b.height()
            fill.shader = LinearGradient(0f, top, 0f, top + h,
                intArrayOf(0xD92B4466.toInt(), 0xE61A2C47.toInt(), RetroUi.TASKBAR_LOW), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            sheen.shader = LinearGradient(0f, top, 0f, top + h * 0.5f, 0x1FFFFFFF, 0x05FFFFFF, Shader.TileMode.CLAMP)
        }
        canvas.drawRect(b, fill)
        canvas.drawRect(b.left.toFloat(), top, b.right.toFloat(), top + h * 0.5f, sheen)
        val px = density.coerceAtLeast(1f)
        line.color = 0x8CC8DEFA.toInt()
        canvas.drawRect(b.left.toFloat(), top, b.right.toFloat(), top + px, line)
        line.color = 0x59000000
        canvas.drawRect(b.left.toFloat(), top + px, b.right.toFloat(), top + 2 * px, line)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class AeroOrbDrawable(private val density: Float, private val base: Int, private val icon: Drawable? = null) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rim = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val oval = RectF()
    private var pressed = false

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val r = min(b.width(), b.height()) / 2f
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val px = density.coerceAtLeast(1f)
        val top = LockPalette.blend(base, Color.WHITE, 0.62f)
        val mid = if (pressed) LockPalette.blend(base, Color.BLACK, 0.25f) else base
        val low = LockPalette.blend(base, Color.BLACK, if (pressed) 0.55f else 0.42f)
        val glow = LockPalette.blend(base, Color.WHITE, 0.35f)
        paint.shader = null
        paint.color = 0xAA06193A.toInt()
        canvas.drawCircle(cx, cy, r, paint)
        paint.shader = LinearGradient(0f, cy - r, 0f, cy + r, intArrayOf(top, mid, low, glow),
            floatArrayOf(0f, 0.48f, 0.52f, 1f), Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r - px, paint)
        val g = glow and 0x00FFFFFF
        paint.shader = RadialGradient(cx, cy + r, r * 0.95f, intArrayOf(g or 0xD9000000.toInt(), g), null, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r - px, paint)
        oval.set(cx - r * 0.8f, cy - r * 0.89f, cx + r * 0.8f, cy - r * 0.01f)
        paint.shader = LinearGradient(0f, oval.top, 0f, oval.bottom, 0xC7FFFFFF.toInt(), 0x14FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawOval(oval, paint)
        paint.shader = null
        rim.strokeWidth = px
        rim.color = 0xD9FFFFFF.toInt()
        canvas.drawCircle(cx, cy, r - px * 1.5f, rim)
        icon?.let {
            val s = 12f * density
            it.setBounds((cx - s).toInt(), (cy - s).toInt(), (cx + s).toInt(), (cy + s).toInt())
            it.draw(canvas)
        }
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val now = state.contains(android.R.attr.state_pressed)
        if (now == pressed) return false
        pressed = now
        invalidateSelf()
        return true
    }

    override fun getOutline(outline: Outline) {
        outline.setOval(bounds)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class AeroIconDrawable(private val src: Drawable, private val base: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadowFilter = PorterDuffColorFilter(0xFF000A1C.toInt(), PorterDuff.Mode.SRC_IN)
    private val outlineFilter = PorterDuffColorFilter(LockPalette.blend(base, 0xFF00102A.toInt(), 0.62f), PorterDuff.Mode.SRC_IN)
    private var mask: Bitmap? = null
    private var fill: Bitmap? = null
    private var level = 255

    override fun getIntrinsicWidth(): Int = src.intrinsicWidth
    override fun getIntrinsicHeight(): Int = src.intrinsicHeight

    private fun build(w: Int, h: Int) {
        val m0 = mask
        if (m0 != null && m0.width == w && m0.height == h) return
        val m = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        src.setBounds(0, 0, w, h)
        src.colorFilter = PorterDuffColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN)
        src.draw(Canvas(m))
        val f = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val fc = Canvas(f)
        fc.drawBitmap(m, 0f, 0f, null)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_IN)
        p.shader = LinearGradient(0f, 0f, 0f, h.toFloat(),
            intArrayOf(LockPalette.blend(base, Color.WHITE, 0.55f), base, LockPalette.blend(base, Color.BLACK, 0.22f)),
            floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
        fc.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.xfermode = PorterDuffXfermode(PorterDuff.Mode.SRC_ATOP)
        p.shader = LinearGradient(0f, 0f, 0f, h * 0.48f, 0xBFFFFFFF.toInt(), 0x1FFFFFFF, Shader.TileMode.CLAMP)
        fc.drawRect(0f, 0f, w.toFloat(), h * 0.48f, p)
        mask = m
        fill = f
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.width() <= 0 || b.height() <= 0) return
        build(b.width(), b.height())
        val m = mask ?: return
        val f = fill ?: return
        val u = min(b.width(), b.height()) / 24f
        val x = b.left.toFloat()
        val y = b.top.toFloat()
        paint.colorFilter = shadowFilter
        paint.alpha = (0.40f * level).toInt()
        canvas.drawBitmap(m, x, y + 1.1f * u, paint)
        paint.colorFilter = outlineFilter
        paint.alpha = level
        val o = 0.75f * u
        for (i in OFFSETS.indices step 2) canvas.drawBitmap(m, x + OFFSETS[i] * o, y + OFFSETS[i + 1] * o, paint)
        paint.colorFilter = null
        canvas.drawBitmap(f, x, y, paint)
    }

    override fun setAlpha(alpha: Int) {
        if (level == alpha) return
        level = alpha
        invalidateSelf()
    }

    override fun getAlpha(): Int = level
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    private companion object {
        val OFFSETS = floatArrayOf(-1f, 0f, 1f, 0f, 0f, -1f, 0f, 1f, -0.7f, -0.7f, 0.7f, 0.7f, -0.7f, 0.7f, 0.7f, -0.7f)
    }
}

class AeroWallpaperDrawable : Drawable() {
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        canvas.drawBitmap(bitmapFor(b.width(), b.height()), null, b, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE

    companion object {
        private class Ribbon(val p: FloatArray, val color: Int, val strength: Float, val width: Float)

        private val RIBBONS = listOf(
            Ribbon(floatArrayOf(-0.10f, 0.80f, 0.22f, 0.74f, 0.52f, 0.40f, 1.10f, 0.33f), 0xFF8FE9FF.toInt(), 1.00f, 1.00f),
            Ribbon(floatArrayOf(-0.10f, 0.86f, 0.30f, 0.80f, 0.62f, 0.47f, 1.10f, 0.43f), 0xFFE2F6FF.toInt(), 0.85f, 0.80f),
            Ribbon(floatArrayOf(-0.10f, 0.72f, 0.18f, 0.64f, 0.46f, 0.31f, 1.10f, 0.22f), 0xFFA6F2CF.toInt(), 0.55f, 0.70f),
            Ribbon(floatArrayOf(-0.10f, 0.93f, 0.36f, 0.88f, 0.72f, 0.58f, 1.10f, 0.55f), 0xFFFFFFFF.toInt(), 0.45f, 0.60f),
            Ribbon(floatArrayOf(0.05f, 1.06f, 0.40f, 0.84f, 0.80f, 0.71f, 1.10f, 0.68f), 0xFFFFE2A6.toInt(), 0.32f, 0.55f),
            Ribbon(floatArrayOf(-0.10f, 0.62f, 0.24f, 0.56f, 0.44f, 0.24f, 1.10f, 0.12f), 0xFF7FD6FF.toInt(), 0.40f, 0.65f)
        )

        private val BOKEH = arrayOf(
            floatArrayOf(0.16f, 0.58f, 9f, 0.20f), floatArrayOf(0.27f, 0.50f, 4f, 0.35f), floatArrayOf(0.41f, 0.43f, 15f, 0.10f),
            floatArrayOf(0.63f, 0.37f, 5f, 0.30f), floatArrayOf(0.71f, 0.47f, 12f, 0.12f), floatArrayOf(0.84f, 0.31f, 3f, 0.40f),
            floatArrayOf(0.90f, 0.40f, 8f, 0.16f), floatArrayOf(0.33f, 0.77f, 6f, 0.14f), floatArrayOf(0.77f, 0.62f, 10f, 0.09f)
        )

        private val STROKES = arrayOf(floatArrayOf(26f, 0.07f), floatArrayOf(9f, 0.16f), floatArrayOf(3f, 0.34f), floatArrayOf(1f, 0.85f))

        private val cache = object : LinkedHashMap<Long, Bitmap>(4, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Bitmap>?): Boolean = size > 3
        }

        @Synchronized
        fun bitmapFor(w: Int, h: Int): Bitmap {
            val sw = max(1, w / 2)
            val sh = max(1, h / 2)
            val key = (sw.toLong() shl 32) or sh.toLong()
            cache[key]?.let { if (!it.isRecycled) return it }
            val bmp = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
            paint(Canvas(bmp), sw.toFloat(), sh.toFloat())
            cache[key] = bmp
            return bmp
        }

        private fun paint(c: Canvas, w: Float, h: Float) {
            val big = max(w, h)
            val small = min(w, h)
            val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.DITHER_FLAG)
            p.shader = LinearGradient(0f, 0f, 0f, h,
                intArrayOf(0xFF0A2F66.toInt(), 0xFF1158AA.toInt(), 0xFF1462B5.toInt(), 0xFF072656.toInt()),
                floatArrayOf(0f, 0.40f, 0.62f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            val bx = w * 0.56f
            val by = h * 0.44f
            p.shader = RadialGradient(bx, by, big * 0.62f,
                intArrayOf(0x995FC0FF.toInt(), 0x4D3A9BE8, 0x003A9BE8), floatArrayOf(0f, 0.32f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
            val unit = small / 420f
            val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
            val path = Path()
            for (r in RIBBONS) {
                path.reset()
                path.moveTo(r.p[0] * w, r.p[1] * h)
                path.cubicTo(r.p[2] * w, r.p[3] * h, r.p[4] * w, r.p[5] * h, r.p[6] * w, r.p[7] * h)
                val rgb = r.color and 0x00FFFFFF
                stroke.shader = LinearGradient(0f, 0f, w, 0f,
                    intArrayOf(rgb, rgb or 0xFF000000.toInt(), rgb or 0xFF000000.toInt(), rgb),
                    floatArrayOf(0f, 0.22f, 0.78f, 1f), Shader.TileMode.CLAMP)
                for (s in STROKES) {
                    stroke.alpha = (255 * min(1f, s[1] * r.strength)).toInt()
                    stroke.strokeWidth = 1.4f * r.width * unit * s[0]
                    c.drawPath(path, stroke)
                }
            }
            for (b in BOKEH) {
                val cx = w * b[0]
                val cy = h * b[1]
                val radius = b[2] * big / 1200f * 2f
                val a = (255 * b[3]).toInt()
                p.shader = RadialGradient(cx, cy, radius,
                    intArrayOf(Color.argb(a, 255, 255, 255), Color.argb((a * 0.4f).toInt(), 255, 255, 255), 0x00FFFFFF),
                    floatArrayOf(0f, 0.7f, 1f), Shader.TileMode.CLAMP)
                c.drawCircle(cx, cy, radius, p)
            }
            p.shader = RadialGradient(bx, by, small * 0.42f,
                intArrayOf(0x66E8F7FF, 0x1AB8E4FF, 0x00B8E4FF), floatArrayOf(0f, 0.5f, 1f), Shader.TileMode.CLAMP)
            c.drawCircle(bx, by, small * 0.42f, p)
            p.shader = RadialGradient(w * 0.5f, h * 0.46f, big * 0.80f,
                intArrayOf(0x0000081C, 0x0000081C, 0x9900081C.toInt()), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            c.drawRect(0f, 0f, w, h, p)
        }
    }
}
