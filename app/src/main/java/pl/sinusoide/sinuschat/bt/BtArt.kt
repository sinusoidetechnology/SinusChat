package pl.sinusoide.sinuschat.bt

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.view.View
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import pl.sinusoide.sinuschat.R
import pl.sinusoide.sinuschat.ui.IconDrawView
import pl.sinusoide.sinuschat.ui.ThemeUi
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

private val easeOut = PathInterpolator(0.23f, 1f, 0.32f, 1f)
private val easeInOut = PathInterpolator(0.45f, 0f, 0.2f, 1f)

private class IconPainter {
    private val m = Matrix()
    private val tmp = Path()
    private val box = RectF()
    val paint = Paint(Paint.ANTI_ALIAS_FLAG)

    fun draw(c: Canvas, src: Path, cx: Float, cy: Float, size: Float, color: Int, alpha: Float) {
        if (size <= 0f || alpha <= 0f) return
        src.computeBounds(box, true)
        val span = maxOf(box.width(), box.height())
        if (span <= 0f) return
        val k = size / span
        m.setTranslate(-box.centerX(), -box.centerY())
        m.postScale(k, k)
        m.postTranslate(cx, cy)
        tmp.reset()
        src.transform(m, tmp)
        paint.color = color
        paint.alpha = (255 * alpha.coerceIn(0f, 1f)).toInt()
        c.drawPath(tmp, paint)
    }
}

private fun animating() = ValueAnimator.areAnimatorsEnabled()

class BtLinkView(context: Context) : View(context) {

    enum class Mode { IDLE, SEARCHING, LINKED, OFF, APPROACH }

    private var ink = ThemeUi.textPrimary(context)
    private var accent = ThemeUi.accent(context)
    private val startNs = System.nanoTime()
    private var switchNs = 0L
    private var ampFrom = 0f
    private var lastAmp = 0f
    private val phone = IconDrawView.vectorPath(context, R.drawable.ic_new_phone) ?: Path()
    private var badge: Path? = null
    private val icons = IconPainter()
    private val wave = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val path = Path()
    private val pop = OvershootInterpolator(2.4f)

    var mode: Mode = Mode.IDLE
        set(v) {
            if (field == v) return
            ampFrom = lastAmp
            switchNs = System.nanoTime()
            field = v
            invalidate()
        }

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun setColors(inkColor: Int, accentColor: Int) {
        ink = inkColor; accent = accentColor; invalidate()
    }

    fun setBadge(res: Int) {
        badge = if (res == 0) null else IconDrawView.vectorPath(context, res)
        invalidate()
    }

    private fun targetAmp(h: Float, g: Float) = when (mode) {
        Mode.LINKED -> h * 0.15f
        Mode.IDLE -> h * 0.10f
        Mode.SEARCHING -> h * 0.08f
        Mode.OFF -> 0f
        Mode.APPROACH -> h * 0.06f * (1f - g)
    }

    override fun onDraw(canvas: Canvas) {
        val anim = animating()
        val now = System.nanoTime()
        val t = if (anim) (now - startNs) / 1e9f else 1.3f
        val intro = if (anim) easeOut.getInterpolation(((now - startNs) / 1e6f / 750f).coerceIn(0f, 1f)) else 1f
        val w = width.toFloat()
        val h = height.toFloat()
        val cx = w / 2f
        val size = min(h * 0.5f, w * 0.2f)
        val cy = if (mode == Mode.APPROACH) h / 2f + size * 0.16f else h / 2f

        var g = 0f
        var spread = w * 0.3f
        if (mode == Mode.APPROACH) {
            val p = (t % 2.8f) / 2.8f
            g = when {
                p < 0.38f -> easeInOut.getInterpolation(p / 0.38f)
                p < 0.62f -> 1f
                else -> 1f - easeInOut.getInterpolation((p - 0.62f) / 0.38f)
            }
            spread = w * 0.3f - (w * 0.3f - size * 0.36f) * g
        }
        val slide = (1f - intro) * w * 0.07f
        val left = cx - spread - slide
        val right = cx + spread + slide

        val switchK = if (anim && switchNs != 0L) easeOut.getInterpolation(((now - switchNs) / 1e6f / 450f).coerceIn(0f, 1f)) else 1f
        val amp = ampFrom + (targetAmp(h, g) - ampFrom) * switchK
        lastAmp = amp

        val b = badge
        val showBadge = b != null && mode != Mode.APPROACH
        val gap = if (showBadge) size * 0.36f else 0f
        val x0 = left + size * 0.42f
        val x1 = right - size * 0.42f
        if (x1 - x0 > size * 0.3f) {
            val speed = if (mode == Mode.LINKED) 1.1f else 0.55f
            path.reset()
            fun segment(a: Float, z: Float, phase: Float) {
                if (z - a < 2f) return
                val steps = 48
                var started = false
                for (i in 0..steps) {
                    val k = i / steps.toFloat()
                    val x = a + (z - a) * k
                    val reach = (x - x0) / (x1 - x0)
                    if (reach > intro) break
                    val env = sin(PI.toFloat() * k)
                    val y = cy + amp * env * sin(2f * PI.toFloat() * (1.25f * k + phase - t * speed))
                    if (!started) { path.moveTo(x, y); started = true } else path.lineTo(x, y)
                }
            }
            if (gap > 0f) {
                segment(x0, cx - gap, 0f)
                segment(cx + gap, x1, 0.5f)
            } else segment(x0, x1, 0f)
            wave.strokeWidth = size * 0.075f
            when (mode) {
                Mode.OFF -> {
                    wave.color = ink; wave.alpha = 70
                    wave.pathEffect = DashPathEffect(floatArrayOf(size * 0.12f, size * 0.16f), 0f)
                }
                Mode.SEARCHING -> {
                    wave.color = accent; wave.alpha = 200
                    wave.pathEffect = DashPathEffect(floatArrayOf(size * 0.16f, size * 0.14f), -t * size * 0.6f)
                }
                else -> {
                    wave.color = accent; wave.alpha = 255; wave.pathEffect = null
                }
            }
            canvas.drawPath(path, wave)
        }

        if (showBadge && b != null) {
            val popK = if (anim) pop.getInterpolation((((now - startNs) / 1e6f - 280f) / 460f).coerceIn(0f, 1f)) else 1f
            if (popK > 0f) {
                ring.strokeWidth = size * 0.05f
                ring.color = if (mode == Mode.OFF) ink else accent
                ring.alpha = if (mode == Mode.OFF) 60 else 120
                canvas.drawCircle(cx, cy, gap * 0.92f * popK, ring)
                if (mode == Mode.LINKED && anim) {
                    val p = (t % 1.9f) / 1.9f
                    ring.alpha = (110 * (1f - p)).toInt()
                    canvas.drawCircle(cx, cy, gap * (0.92f + 0.9f * easeOut.getInterpolation(p)), ring)
                }
                val tint = if (mode == Mode.OFF) ink else accent
                icons.draw(canvas, b, cx, cy, gap * 1.0f * popK, tint, if (mode == Mode.OFF) 0.45f else 1f)
            }
        }

        if (mode == Mode.APPROACH) {
            val nb = badge
            if (nb != null) {
                val lift = cy - size * 0.76f - size * 0.06f * g
                icons.draw(canvas, nb, cx, lift, size * (0.34f + 0.08f * g), accent, 0.35f + 0.65f * g)
            }
            if (g > 0.98f && anim) {
                val p = ((t % 2.8f) / 2.8f - 0.38f) / 0.24f
                ring.strokeWidth = size * 0.04f
                ring.color = accent
                for (i in 0..1) {
                    val q = (p - i * 0.35f).coerceIn(0f, 1f)
                    ring.alpha = (150 * (1f - q)).toInt()
                    canvas.drawCircle(cx, cy, size * (0.3f + 0.7f * easeOut.getInterpolation(q)), ring)
                }
            }
        }

        val rightAlpha = when (mode) {
            Mode.OFF -> 0.35f
            Mode.SEARCHING -> 0.45f + 0.55f * (0.5f + 0.5f * sin(t * 2.6f))
            else -> 1f
        }
        icons.draw(canvas, phone, left, cy, size, ink, intro)
        icons.draw(canvas, phone, right, cy, size, ink, intro * rightAlpha)
        if (anim && isAttachedToWindow) postInvalidateOnAnimation()
    }
}

class BtRadarView(context: Context) : View(context) {

    private class Peer(var level: Int, var dist: Float, val bornNs: Long, var goneNs: Long = 0L)

    private var ink = ThemeUi.textPrimary(context)
    private var accent = ThemeUi.accent(context)
    private val startNs = System.nanoTime()
    private var lastNs = 0L
    private val phone = IconDrawView.vectorPath(context, R.drawable.ic_new_phone) ?: Path()
    private val icons = IconPainter()
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val pop = OvershootInterpolator(2.2f)
    private val peers = LinkedHashMap<String, Peer>()

    init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO }

    fun setColors(inkColor: Int, accentColor: Int) {
        ink = inkColor; accent = accentColor; invalidate()
    }

    fun setPeers(list: List<Pair<String, Int>>) {
        val now = System.nanoTime()
        val ids = list.map { it.first }.toSet()
        for ((id, level) in list) {
            val p = peers[id]
            if (p == null || p.goneNs != 0L) peers[id] = Peer(level, distFor(level), now)
            else p.level = level
        }
        for ((id, p) in peers) if (id !in ids && p.goneNs == 0L) p.goneNs = now
        invalidate()
    }

    private fun distFor(level: Int) = when (level) { 3 -> 0.48f; 2 -> 0.68f; else -> 0.86f }

    private fun closedSine(cx: Float, cy: Float, r: Float, amp: Float, lobes: Int, rot: Float) {
        path.reset()
        val steps = 120
        for (j in 0..steps) {
            val a = 2f * PI.toFloat() * j / steps
            val rr = r + amp * sin(lobes * a + rot)
            val x = cx + rr * cos(a)
            val y = cy + rr * sin(a)
            if (j == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
    }

    override fun onDraw(canvas: Canvas) {
        val anim = animating()
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 0f else ((now - lastNs) / 1e9f).coerceAtMost(0.1f)
        lastNs = now
        val t = if (anim) (now - startNs) / 1e9f else 0.9f
        val cx = width / 2f
        val cy = height / 2f
        val big = min(width, height) / 2f * 0.96f
        val r0 = big * 0.24f

        stroke.color = ink
        stroke.alpha = 18
        stroke.strokeWidth = big * 0.008f
        canvas.drawCircle(cx, cy, big * 0.58f, stroke)
        canvas.drawCircle(cx, cy, big * 0.86f, stroke)

        stroke.color = accent
        for (i in 0..2) {
            val p = ((t / 2.9f) + i / 3f) % 1f
            val r = r0 + (big - r0) * easeOut.getInterpolation(p)
            stroke.alpha = (150 * (1f - p).pow(1.6f)).toInt()
            stroke.strokeWidth = big * (0.022f - 0.012f * p)
            closedSine(cx, cy, r, r * 0.035f * (1f - p), 10, t * 0.6f + i * 2.1f)
            canvas.drawPath(path, stroke)
        }

        val breathe = 1f + 0.04f * sin(t * 2.2f)
        disc.color = accent
        disc.alpha = 40
        canvas.drawCircle(cx, cy, r0 * breathe, disc)
        icons.draw(canvas, phone, cx, cy, r0 * 1.05f, ink, 1f)

        val it = peers.entries.iterator()
        while (it.hasNext()) {
            val (id, p) = it.next()
            val fade = if (p.goneNs == 0L) 1f else 1f - ((now - p.goneNs) / 1e6f / 320f).coerceIn(0f, 1f)
            if (fade <= 0f) { it.remove(); continue }
            p.dist += (distFor(p.level) - p.dist) * (1f - exp(-dt * 2.5f))
            val angle = Math.toRadians(((id.hashCode().toLong() and 0x7FFFFFFF) % 360).toDouble() - 90.0)
            val x = cx + big * p.dist * cos(angle).toFloat()
            val y = cy + big * p.dist * sin(angle).toFloat()
            val popK = if (anim) pop.getInterpolation(((now - p.bornNs) / 1e6f / 480f).coerceIn(0f, 1f)) else 1f
            val rr = r0 * 0.56f * popK
            disc.color = accent
            disc.alpha = (60 * fade).toInt()
            canvas.drawCircle(x, y, rr, disc)
            stroke.alpha = (220 * fade).toInt()
            stroke.strokeWidth = big * 0.012f
            canvas.drawCircle(x, y, rr, stroke)
            icons.draw(canvas, phone, x, y, rr * 1.15f, accent, fade)
        }
        if (anim && isAttachedToWindow) postInvalidateOnAnimation()
    }
}

class BtSignalView(context: Context) : View(context) {

    private var accent = ThemeUi.accent(context)
    private val bars = IconDrawView.shapesInside(context, R.drawable.ic_signal_bars, RectF(-1f, -1f, 25f, 25f))
    private val shown = FloatArray(3) { 0.22f }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val m = Matrix()
    private val tmp = Path()
    private var lastNs = 0L

    var level: Int = 0
        set(v) { if (field != v) { field = v; invalidate() } }

    fun setColor(color: Int) { accent = color; invalidate() }

    override fun onDraw(canvas: Canvas) {
        val now = System.nanoTime()
        val dt = if (lastNs == 0L) 1f else ((now - lastNs) / 1e9f).coerceAtMost(0.1f)
        lastNs = now
        val k = if (animating()) 1f - exp(-dt * 12f) else 1f
        val s = min(width, height) / 24f
        m.setScale(s, s)
        m.postTranslate((width - 24f * s) / 2f, (height - 24f * s) / 2f)
        var moving = false
        bars.forEachIndexed { i, p ->
            if (i > 2) return@forEachIndexed
            val target = if (i < level) 1f else 0.22f
            shown[i] += (target - shown[i]) * k
            if (kotlin.math.abs(target - shown[i]) > 0.01f) moving = true else shown[i] = target
            tmp.reset()
            p.transform(m, tmp)
            paint.color = accent
            paint.alpha = (255 * shown[i]).toInt()
            canvas.drawPath(tmp, paint)
        }
        if (moving) postInvalidateOnAnimation() else lastNs = 0L
    }
}
