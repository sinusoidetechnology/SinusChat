package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import pl.sinusoide.sinuschat.R

class LoginIconView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null, defStyle: Int = 0
) : View(context, attrs, defStyle) {

    private val frame = Path()
    private val arrow = Path()
    private val wing = Path().apply {
        addRect(PIVOT_X - WING_LEN, 440f, PIVOT_X, 520f, Path.Direction.CW)
    }
    private val band = Path()
    private val core = Path()
    private val turned = Path()
    private val shape = Path()
    private val spin = Matrix()
    private val content = RectF()
    private val iconToView = Matrix()

    private var ink = Color.WHITE
    private var startNs = 0L

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val glowMax = if (PaperUi.active(context)) 0 else 255
    private val pen = PathInterpolator(0.4f, 0f, 0.2f, 1f)
    private val swing = OvershootInterpolator(1.3f)

    init {
        val up = Matrix().apply { setScale(40f, 40f) }
        for (p in IconDrawView.shapesInside(context, R.drawable.ic_login, ARROW_24)) arrow.addPath(p, up)
        for (p in IconDrawView.shapesInside(context, R.drawable.ic_login, ARROW_24, outside = true)) frame.addPath(p, up)
        val all = Path(frame).apply { addPath(arrow) }
        all.computeBounds(content, true)
    }

    fun setColor(color: Int) {
        ink = color
        layoutGlow()
        invalidate()
    }

    fun replay() {
        startNs = 0L
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        val scale = minOf(w, h) * 0.6f / maxOf(content.width(), content.height())
        iconToView.setTranslate(-content.centerX(), -content.centerY())
        iconToView.postScale(scale, scale)
        iconToView.postTranslate(w / 2f, h / 2f)
        layoutGlow()
    }

    private fun layoutGlow() {
        if (width == 0) return
        glow.shader = RadialGradient(width / 2f, height / 2f, minOf(width, height) / 2f,
            intArrayOf(withAlpha(ink, 0.12f), withAlpha(ink, 0.035f), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
    }

    override fun onDraw(canvas: Canvas) {
        if (width == 0) return
        if (startNs == 0L) startNs = System.nanoTime()
        val ms = (System.nanoTime() - startNs) / 1_000_000f

        glow.alpha = (glowMax * ((ms - LOWER_FROM) / 600f).coerceIn(0f, 1f)).toInt()
        canvas.drawCircle(width / 2f, height / 2f, minOf(width, height) / 2f, glow)

        paint.color = ink
        val done = ms >= LOWER_FROM + WING_MS
        if (!done) {
            shape.rewind()
            val k = pen.getInterpolation(((ms - SHAFT_FROM) / SHAFT_MS).coerceIn(0f, 1f))
            if (k > 0f) {
                band.rewind()
                band.addRect(LEFT, 440f, LEFT + (RIGHT - LEFT) * k, 520f, Path.Direction.CW)
                core.set(arrow)
                core.op(band, Path.Op.INTERSECT)
                shape.set(core)
            }
            addWing(ms, UPPER_FROM, 45f)
            addWing(ms, LOWER_FROM, -45f)
        }

        canvas.save()
        canvas.concat(iconToView)
        canvas.drawPath(frame, paint)
        canvas.drawPath(if (done) arrow else shape, paint)
        canvas.restore()

        if (isShown && ms < LOWER_FROM + WING_MS + 600f) postInvalidateOnAnimation()
    }

    private fun addWing(ms: Float, from: Float, angle: Float) {
        val k = ((ms - from) / WING_MS).coerceIn(0f, 1f)
        if (k <= 0f) return
        spin.setRotate(angle * swing.getInterpolation(k), PIVOT_X, PIVOT_Y)
        wing.transform(spin, turned)
        shape.op(turned, Path.Op.UNION)
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) invalidate()
    }

    private fun withAlpha(color: Int, a: Float) =
        (color and 0x00FFFFFF) or ((255 * a).toInt() shl 24)

    private companion object {
        val ARROW_24 = RectF(2.5f, 6.5f, 15.5f, 17.5f)
        const val LEFT = 120f
        const val RIGHT = 600f
        const val PIVOT_X = 543.4f
        const val PIVOT_Y = 480f
        const val WING_LEN = 242f

        const val SHAFT_FROM = 300f
        const val SHAFT_MS = 560f
        const val UPPER_FROM = 860f
        const val LOWER_FROM = 1020f
        const val WING_MS = 440f
    }
}
