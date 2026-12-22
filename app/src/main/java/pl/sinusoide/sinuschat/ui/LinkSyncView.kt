package pl.sinusoide.sinuschat.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.TimeInterpolator
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.view.View
import android.view.animation.PathInterpolator
import androidx.core.content.ContextCompat
import pl.sinusoide.sinuschat.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

class LinkSyncView(context: Context) : View(context) {

    private enum class Mode { CONNECTING, SUCCESS, FAILED }

    private val segments = 60
    private val ax = 182.5f
    private val ay = 463.5f
    private val vx = 382f
    private val vy = 663f
    private val bx = 777.5f
    private val by = 267.5f
    private val iconStroke = 57f * sqrt(2f)

    var accent: Int = ThemeUi.accent(context)
    var success: Int = ContextCompat.getColor(context, R.color.sinuschat_success)
    var muted: Int = ThemeUi.textSecondary(context)
    var progress: () -> Float? = { null }

    private val d = resources.displayMetrics.density
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path()
    private val trackPath = Path()
    private val check = ContextCompat.getDrawable(context, R.drawable.ic_check)?.mutate()

    private var mode = Mode.CONNECTING
    private var morph = 0f
    private var flat = 0f
    private var pop = 0f
    private var angle = 0f
    private var phase = 0f
    private var last = 0L
    private var frozen = false
    private var determinate = false
    private var shown = 0f
    private var awaitingFull = false
    private var pendingDone: (() -> Unit)? = null
    private var anim: ValueAnimator? = null
    private var popAnim: ValueAnimator? = null
    private val motion get() = ValueAnimator.areAnimatorsEnabled()

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun connecting() {
        mode = Mode.CONNECTING
        frozen = false
        awaitingFull = false; pendingDone = null
        popAnim?.cancel(); pop = 0f
        morph = 0f
        animateTo(flat, 0f, 380L) { flat = it }
    }

    fun succeed(onDone: (() -> Unit)? = null) {
        if (mode == Mode.SUCCESS) return
        mode = Mode.SUCCESS
        flat = 0f
        if (!motion) {
            morph = 1f; frozen = true
            invalidate()
            onDone?.invoke()
            return
        }
        if (determinate && shown < 1f) {
            awaitingFull = true
            pendingDone = onDone
            invalidate()
            return
        }
        morphToCheck(onDone)
    }

    private fun morphToCheck(onDone: (() -> Unit)?) {
        animateTo(morph, 1f, 560L, PathInterpolator(0.77f, 0f, 0.175f, 1f), end = {
            frozen = true
            popAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 280L
                interpolator = PathInterpolator(0.23f, 1f, 0.32f, 1f)
                addUpdateListener { pop = it.animatedValue as Float; invalidate() }
                start()
            }
            onDone?.invoke()
        }) { morph = it }
    }

    fun fail() {
        if (mode == Mode.FAILED) return
        mode = Mode.FAILED
        awaitingFull = false; pendingDone = null
        morph = 0f
        animateTo(flat, 1f, 420L) { flat = it }
    }

    private fun animateTo(from: Float, to: Float, ms: Long,
                          ease: TimeInterpolator = PathInterpolator(0.23f, 1f, 0.32f, 1f),
                          end: (() -> Unit)? = null, apply: (Float) -> Unit) {
        anim?.cancel()
        if (!motion) {
            apply(to); invalidate(); end?.invoke(); return
        }
        anim = ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            interpolator = ease
            addUpdateListener { apply(it.animatedValue as Float); invalidate() }
            if (end != null) addListener(object : AnimatorListenerAdapter() {
                private var cancelled = false
                override fun onAnimationCancel(animation: Animator) { cancelled = true }
                override fun onAnimationEnd(animation: Animator) { if (!cancelled) end() }
            })
            start()
        }
        invalidate()
    }

    override fun onDetachedFromWindow() {
        anim?.cancel(); popAnim?.cancel()
        last = 0L
        super.onDetachedFromWindow()
    }

    private fun blend(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * u).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * u).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * u).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * u).toInt())
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val cx = w / 2f; val cy = h / 2f
        val size = min(w, h)
        val stroke = max(2f * d, size * 0.055f)
        val amp0 = size * 0.05f
        val r = size / 2f - stroke - amp0 - 1f

        val now = System.nanoTime()
        val dt = if (last == 0L) 0f else ((now - last) / 1e9f).coerceIn(0f, 0.05f)
        last = now
        if (!frozen) {
            val speed = 1f - flat
            angle = (angle + 280f * dt * speed) % 360f
            phase += 7f * dt * speed
        }

        val color = if (mode == Mode.SUCCESS) blend(accent, success, morph) else blend(accent, muted, flat)
        val scale = 1f + 0.07f * sin(PI.toFloat() * pop)
        canvas.save()
        canvas.scale(scale, scale, cx, cy)

        if (!frozen) {
            val goal: Float? = when (mode) {
                Mode.CONNECTING -> progress()?.coerceIn(0f, 1f)
                Mode.SUCCESS -> if (determinate) 1f else null
                Mode.FAILED -> null
            }
            if (goal != null) {
                if (!determinate) { determinate = true; shown = 0f }
                shown += (goal - shown) * 0.12f
                if (kotlin.math.abs(goal - shown) < 0.002f) shown = goal
            } else if (mode == Mode.CONNECTING) determinate = false
        }
        if (awaitingFull && (shown >= 1f || !determinate)) {
            awaitingFull = false
            val done = pendingDone
            pendingDone = null
            postDelayed({ if (mode == Mode.SUCCESS && morph == 0f) morphToCheck(done) }, if (determinate) 260L else 0L)
        }
        val start = if (determinate) -90f else angle - 90f
        val span = if (determinate) max(14f, 360f * shown) else 80f
        val close = ((span - 300f) / 60f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }

        val amp = amp0 * (1f - morph) * (1f - flat)
        trackPath.reset()
        if (morph > 0f) trackPath.addCircle(cx, cy, r, Path.Direction.CW)
        else if (span < 359f) trackPath.addArc(cx - r, cy - r, cx + r, cy + r, start + span, 360f - span)
        track.color = blend((color and 0x00FFFFFF) or 0x38000000, color, morph)
        track.strokeWidth = stroke * (1f - 0.4f * morph)
        track.strokeCap = if (morph > 0f) Paint.Cap.ROUND else Paint.Cap.BUTT
        canvas.drawPath(trackPath, track)

        val icon = r * 1.3f
        val unit = icon / 960f
        val left = cx - icon / 2f
        val top = cy - icon / 2f

        if (morph >= 1f && check != null) {
            check.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.SRC_IN)
            check.setBounds(left.toInt(), top.toInt(), (left + icon).toInt(), (top + icon).toInt())
            check.draw(canvas)
            canvas.restore()
            return
        }

        val n = max(segments, (span / 1.5f).toInt() / 3 * 3)
        val corner = n / 3
        path.reset()
        for (k in 0..n) {
            val u = k.toFloat() / n
            val rad = Math.toRadians((start + span * u).toDouble()).toFloat()
            val base = (min(u, 1f - u) / 0.2f).coerceIn(0f, 1f).let { it * it * (3f - 2f * it) }
            val env = base + (1f - base) * close
            val rr = r + amp * env * sin(rad * 9f - phase)
            val px = cx + rr * cos(rad)
            val py = cy + rr * sin(rad)
            val qx: Float
            val qy: Float
            if (k <= corner) {
                val t = k / corner.toFloat()
                qx = ax + (vx - ax) * t; qy = ay + (vy - ay) * t
            } else {
                val t = (k - corner) / (n - corner).toFloat()
                qx = vx + (bx - vx) * t; qy = vy + (by - vy) * t
            }
            val x = px + (left + qx * unit - px) * morph
            val y = py + (top + qy * unit - py) * morph
            if (k == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        if (span >= 359.9f && morph == 0f) path.close()
        val sharp = morph > 0.6f
        wave.strokeCap = if (sharp) Paint.Cap.BUTT else Paint.Cap.ROUND
        wave.strokeJoin = if (sharp) Paint.Join.MITER else Paint.Join.ROUND
        wave.color = color
        wave.strokeWidth = stroke + (iconStroke * unit - stroke) * morph
        canvas.drawPath(path, wave)
        canvas.restore()

        if (isShown && !frozen && (mode != Mode.FAILED || flat < 1f)) postInvalidateOnAnimation()
    }
}
