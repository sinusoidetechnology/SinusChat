package pl.sinusoide.sinuschat.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

class SineArc(private val density: Float) {

    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.BUTT; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val trackPath = Path()
    private var shown = 0f

    fun stroke(size: Float): Float =
        if (small(size)) max(1.4f * density, size * 0.085f) else max(2f * density, size * 0.055f)

    private fun small(size: Float) = size < 24f * density

    fun draw(canvas: Canvas, cx: Float, cy: Float, size: Float, color: Int, t: Float, progress: Float?) {
        val small = small(size)
        val stroke = stroke(size)
        val amp = size * if (small) 0.065f else 0.05f
        val r = size / 2f - amp - if (small) stroke / 2f else stroke + 1f
        val start: Float
        val sweep: Float
        if (progress == null) {
            start = (t * 280f) % 360f - 90f
            sweep = if (small) 110f else 80f
        } else {
            val goal = progress.coerceIn(0f, 1f)
            shown += (goal - shown) * 0.12f
            if (kotlin.math.abs(goal - shown) < 0.002f) shown = goal
            start = -90f
            sweep = max(14f, 360f * shown)
        }
        val close = ease((sweep - 300f) / 60f)
        val waves = if (small) 6f else 9f
        val phase = t * 7f

        if (sweep < 359f) {
            track.color = (color and 0x00FFFFFF) or 0x38000000
            track.strokeWidth = stroke
            trackPath.reset()
            trackPath.addArc(cx - r, cy - r, cx + r, cy + r, start + sweep, 360f - sweep)
            canvas.drawPath(trackPath, track)
        }

        val steps = max(28, (sweep / 3f).toInt())
        path.reset()
        for (i in 0..steps) {
            val u = i.toFloat() / steps
            val rad = Math.toRadians((start + sweep * u).toDouble()).toFloat()
            val env = ease(min(u, 1f - u) / 0.2f)
            val rr = r + amp * (env + (1f - env) * close) * sin(rad * waves - phase)
            val x = cx + rr * cos(rad)
            val y = cy + rr * sin(rad)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (sweep >= 359.9f) path.close()
        wave.color = color
        wave.strokeWidth = stroke
        canvas.drawPath(path, wave)
    }

    private fun ease(v: Float): Float {
        val k = v.coerceIn(0f, 1f)
        return k * k * (3f - 2f * k)
    }
}
