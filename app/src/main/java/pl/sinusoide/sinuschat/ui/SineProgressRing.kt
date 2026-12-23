package pl.sinusoide.sinuschat.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.min

open class SineProgressRing @JvmOverloads constructor(
    context: Context, attrs: android.util.AttributeSet? = null
) : View(context, attrs) {

    var progress: () -> Float? = { null }
    var color: Int = Color.WHITE
        set(value) { field = value; invalidate() }
    var disc: Int = 0x73000000
    var stopColor: Int = 0
        set(value) { field = value; invalidate() }
    var showCancel = true
        set(value) {
            field = value
            contentDescription = if (value) context.getString(pl.sinusoide.sinuschat.R.string.cancel) else null
            invalidate()
        }

    private val arc = SineArc(resources.displayMetrics.density)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val cross = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val start = System.nanoTime()

    init {
        isClickable = true
        contentDescription = context.getString(pl.sinusoide.sinuschat.R.string.cancel)
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f; val cy = h / 2f
        val size = min(w, h)

        if (Color.alpha(disc) > 0) {
            fill.color = disc
            canvas.drawCircle(cx, cy, size / 2f, fill)
        }
        arc.draw(canvas, cx, cy, size, color, (System.nanoTime() - start) / 1e9f, progress())

        if (stopColor != 0) {
            val k = size * 0.12f
            fill.color = stopColor
            canvas.drawRoundRect(cx - k, cy - k, cx + k, cy + k, k * 0.3f, k * 0.3f, fill)
        } else if (showCancel) {
            val k = size * 0.13f
            cross.color = color
            cross.strokeWidth = arc.stroke(size) * 0.9f
            canvas.drawLine(cx - k, cy - k, cx + k, cy + k, cross)
            canvas.drawLine(cx - k, cy + k, cx + k, cy - k, cross)
        }
        if (isShown) postInvalidateOnAnimation()
    }
}
