package pl.sinusoide.sinuschat.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import pl.sinusoide.sinuschat.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.min
import kotlin.math.sin
import kotlin.random.Random

@SuppressLint("ViewConstructor")
class FireworksView(context: Context, private val year: Int) : View(context) {

    private class Bit(val angle: Float, val reach: Float, val size: Float, val color: Int, val spin: Float, val life: Float)

    private class Rocket(
        val from: Float, val x: Float, val y: Float, val start: Float, val rise: Float,
        val color: Int, val radius: Float, val bits: List<Bit>
    )

    private class Cracker(val x: Float, val y: Float, val at: Float, val color: Int, val bits: List<Bit>)

    var onEnd: (() -> Unit)? = null

    private val dp = resources.displayMetrics.density
    private val moving = ValueAnimator.areAnimatorsEnabled()
    private val length = if (moving) SHOW_S else STILL_S
    private val random = Random(SystemClock.elapsedRealtime())
    private val colors = intArrayOf(
        ThemeUi.accent(context), 0xFFFFD54F.toInt(), 0xFFFF6E7F.toInt(), 0xFF7CE0A3.toInt(), 0xFFB59CFF.toInt(), 0xFFFFFFFF.toInt())
    private val stars = colors.map { stamp(biggestPiece(R.drawable.ic_spark), it) }
    private val flares = colors.map { stamp(whole(R.drawable.ic_flare), it) }
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val place = Matrix()
    private val rockets: List<Rocket>
    private val crackers: List<Cracker>
    private var cracked = 0
    private var startedAt = 0L
    private var ended = false

    private val yearPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 84 * dp
    }
    private val wishPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
        textSize = 26 * dp
    }
    private val wish = context.getString(R.string.new_year_wish)
    private var wishLines: StaticLayout? = null

    init {
        isClickable = true
        elevation = 24 * dp
        contentDescription = "$wish $year"
        accessibilityLiveRegion = ACCESSIBILITY_LIVE_REGION_POLITE
        rockets = if (moving) List(ROCKETS) { rocket(it) } else emptyList()
        crackers = if (moving) List(STRINGS) { string(it) }.flatten().sortedBy { it.at } else emptyList()
        setOnClickListener { finish() }
    }

    private fun rocket(i: Int): Rocket {
        val x = if (i == 0) 0.5f else if (i % 2 == 0) random.between(0.12f, 0.45f) else random.between(0.55f, 0.88f)
        val color = random.nextInt(colors.size - 1)
        val second = random.nextInt(colors.size)
        val count = 44
        return Rocket(
            from = x + random.between(-0.12f, 0.12f), x = x, y = random.between(0.13f, 0.36f),
            start = i * (SHOW_S - 3.6f) / ROCKETS + random.between(0f, 0.25f), rise = random.between(0.75f, 1.0f),
            color = color, radius = random.between(0.30f, 0.46f),
            bits = List(count) { n ->
                val inner = n % 3 == 0
                Bit(angle = (2 * PI * n / count).toFloat() + random.between(-0.07f, 0.07f),
                    reach = if (inner) random.between(0.35f, 0.6f) else random.between(0.85f, 1.05f),
                    size = random.between(8f, 15f), color = if (inner) second else color,
                    spin = random.between(-160f, 160f), life = random.between(1.3f, 2.0f))
            })
    }

    private fun string(i: Int): List<Cracker> {
        val right = i % 2 == 1
        val start = 0.6f + i * (SHOW_S - 3f) / STRINGS
        return List(BANGS) { n ->
            val along = 0.08f + 0.84f * n / (BANGS - 1)
            Cracker(
                x = (if (right) 1f - along else along) + random.between(-0.02f, 0.02f),
                y = random.between(0.86f, 0.95f), at = start + n * 0.13f + random.between(0f, 0.05f),
                color = if (n % 2 == 0) 1 else 2,
                bits = List(9) {
                    Bit(angle = random.between(-PI.toFloat(), 0f), reach = random.between(0.4f, 1f), size = random.between(5f, 9f),
                        color = 1, spin = random.between(-300f, 300f), life = random.between(0.35f, 0.6f))
                })
        }
    }

    private fun Random.between(a: Float, b: Float) = a + nextFloat() * (b - a)

    private fun whole(icon: Int): Path = Path().apply {
        for (p in IconDrawView.shapesInside(context, icon, RectF(-1f, -1f, 25f, 25f))) addPath(p)
    }

    private fun biggestPiece(icon: Int): Path {
        val box = RectF()
        return IconDrawView.shapesInside(context, icon, RectF(-1f, -1f, 25f, 25f))
            .maxByOrNull { it.computeBounds(box, true); box.width() * box.height() } ?: Path()
    }

    private fun stamp(shape: Path, color: Int): Bitmap {
        val px = (STAMP_DP * dp).toInt()
        val box = RectF().also { shape.computeBounds(it, true) }
        val fit = Path(shape).apply {
            transform(Matrix().apply { setRectToRect(box, RectF(1f, 1f, px - 1f, px - 1f), Matrix.ScaleToFit.CENTER) })
        }
        return Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888).also {
            Canvas(it).drawPath(fit, Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color })
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        val room = (w - 48 * dp).toInt().coerceAtLeast(1)
        yearPaint.textSize = min(84 * dp, h * 0.2f)
        wishLines = StaticLayout.Builder.obtain(wish, 0, wish.length, wishPaint, room)
            .setAlignment(Layout.Alignment.ALIGN_CENTER).build()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        super.onTouchEvent(event)
        return true
    }

    private fun finish() {
        if (ended) return
        ended = true
        onEnd?.invoke()
    }

    override fun onDraw(canvas: Canvas) {
        val now = SystemClock.uptimeMillis()
        if (startedAt == 0L) startedAt = now
        val t = (now - startedAt) / 1000f
        if (t >= length) {
            post { finish() }
            return
        }
        val shown = (t / 0.5f).coerceIn(0f, 1f) * ((length - t) / 0.9f).coerceIn(0f, 1f)
        canvas.drawColor(Color.argb((205 * shown).toInt(), 5, 8, 20))
        for (r in rockets) drawRocket(canvas, r, t - r.start, shown)
        for (c in crackers) drawCracker(canvas, c, t - c.at, shown)
        drawWish(canvas, t, shown)
        val due = crackers.count { it.at <= t }
        if (due > cracked) {
            cracked = due
            performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        }
        if (moving) postInvalidateOnAnimation() else postInvalidateDelayed(50)
    }

    private fun drawRocket(canvas: Canvas, r: Rocket, t: Float, shown: Float) {
        if (t < 0f) return
        if (t < r.rise) {
            for (n in 0 until 9) {
                val back = t - n * 0.028f
                if (back < 0f) break
                val p = 1f - (1f - back / r.rise) * (1f - back / r.rise)
                put(canvas, stars[if (n == 0) WHITE else r.color],
                    width * (r.from + (r.x - r.from) * p), height * (1.02f + (r.y - 1.02f) * p),
                    (13f - n) * dp, 0f, shown * (1f - n / 9f))
            }
            return
        }
        val since = t - r.rise
        val size = min(width, height) * r.radius
        if (since < 0.28f) put(canvas, flares[r.color], width * r.x, height * r.y,
            size * (0.16f + since * 0.9f), 0f, shown * (1f - since / 0.28f) * 0.8f)
        val spread = 1f - exp(-3.2f * since)
        for (b in r.bits) {
            if (since >= b.life) continue
            val left = 1f - since / b.life
            put(canvas, stars[b.color],
                width * r.x + cos(b.angle) * size * b.reach * spread,
                height * r.y + sin(b.angle) * size * b.reach * spread + 46 * dp * since * since,
                b.size * dp * (0.45f + 0.55f * left), b.spin * since, shown * min(1f, left * 1.8f))
        }
    }

    private fun drawCracker(canvas: Canvas, c: Cracker, t: Float, shown: Float) {
        if (t < 0f || t > 0.6f) return
        val x = width * c.x
        val y = height * c.y
        if (t < 0.22f) put(canvas, flares[c.color], x, y, dp * (18 + 150 * t), 40f * t, shown * (1f - t / 0.22f))
        val spread = 1f - exp(-6f * t)
        for (b in c.bits) if (t < b.life) put(canvas, stars[b.color],
            x + cos(b.angle) * 58 * dp * b.reach * spread, y + sin(b.angle) * 58 * dp * b.reach * spread + 150 * dp * t * t,
            b.size * dp, b.spin * t, shown * (1f - t / b.life))
    }

    private fun drawWish(canvas: Canvas, t: Float, shown: Float) {
        val lines = wishLines ?: return
        val come = if (moving) ((t - 0.9f) / 0.45f).coerceIn(0f, 1f) else 1f
        if (come <= 0f) return
        val out = 1f - (1f - come) * (1f - come) * (1f - come)
        val alpha = (255 * shown * come).toInt()
        val middle = height * 0.56f
        canvas.save()
        canvas.scale(0.92f + 0.08f * out, 0.92f + 0.08f * out, width / 2f, middle)
        val shade = Color.argb(alpha * 6 / 10, 0, 0, 0)
        yearPaint.setShadowLayer(14 * dp, 0f, 0f, shade)
        wishPaint.setShadowLayer(10 * dp, 0f, 0f, shade)
        yearPaint.alpha = alpha
        canvas.drawText(year.toString(), width / 2f, middle, yearPaint)
        wishPaint.alpha = alpha
        canvas.translate((width - lines.width) / 2f, middle + 18 * dp)
        lines.draw(canvas)
        canvas.restore()
    }

    private fun put(canvas: Canvas, art: Bitmap, x: Float, y: Float, size: Float, turn: Float, alpha: Float) {
        if (alpha <= 0.02f) return
        val k = size / art.width
        place.setTranslate(-art.width / 2f, -art.height / 2f)
        place.postScale(k, k)
        if (turn != 0f) place.postRotate(turn)
        place.postTranslate(x, y)
        brush.alpha = (255 * alpha.coerceAtMost(1f)).toInt()
        canvas.drawBitmap(art, place, brush)
    }

    private companion object {
        const val SHOW_S = 14f
        const val STILL_S = 5f
        const val ROCKETS = 13
        const val STRINGS = 3
        const val BANGS = 14
        const val STAMP_DP = 64
        const val WHITE = 5
    }
}
