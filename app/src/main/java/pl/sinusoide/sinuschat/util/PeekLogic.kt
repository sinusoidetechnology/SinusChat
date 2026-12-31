package pl.sinusoide.sinuschat.util

class PeekDecider(
    private val needMs: Long = 500L,
    private val gapMs: Long = 900L,
    private val allowMs: Long = 10_000L,
    private val needSightings: Int = 3,
    startCovered: Boolean = false
) {
    private var since = NONE
    private var sightings = 0
    private var last = NONE
    private var allowed = false
    private var isCovered = startCovered

    val covered: Boolean
        @Synchronized get() = isCovered

    @Synchronized
    fun sample(faces: Int, now: Long): Boolean {
        val gone = if (last == NONE) Long.MAX_VALUE else now - last
        if (allowed && gone >= allowMs) allowed = false
        if (faces >= 2) {
            if (gone > gapMs) { since = now; sightings = 0 }
            last = now
            sightings++
            if (!allowed && sightings >= needSightings && now - since >= needMs) isCovered = true
        }
        return isCovered
    }

    @Synchronized
    fun wantsPhoto(faces: Int, have: Boolean): Boolean = faces >= 2 && !allowed && !(isCovered && have)

    @Synchronized
    fun allow(now: Long) {
        isCovered = false
        allowed = true
        last = now
    }

    @Synchronized
    fun resume(now: Long) {
        since = now
        sightings = 0
    }

    companion object {
        private const val NONE = Long.MIN_VALUE
    }
}

class FaceBox(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val width get() = right - left
    val height get() = bottom - top
    val centerX get() = (left + right) / 2
    val centerY get() = (top + bottom) / 2

    private fun holds(x: Float, y: Float) = x in left..right && y in top..bottom

    fun sameFace(other: FaceBox): Boolean =
        holds(other.centerX, other.centerY) || other.holds(centerX, centerY)
}

class PeekFallback(private val hardware: Boolean, private var proven: Boolean = false) {

    private var broken = false
    private var doubts = 0
    private var last = 0
    private var trialGap = FIRST_TRIAL_MS
    private var nextAt = 0L

    val usesHardware: Boolean get() = hardware && !broken

    fun begin(now: Long) {
        nextAt = if (usesHardware) now + trialGap else now
    }

    fun hardwareSawFace() {
        proven = true
        broken = false
        doubts = 0
    }

    fun due(now: Long): Boolean = !(hardware && proven) && now >= nextAt

    fun software(count: Int, now: Long): Boolean {
        last = count
        if (usesHardware) {
            if (count > 0) {
                if (++doubts >= DOUBTS) broken = true
            } else {
                doubts = 0
                trialGap = (trialGap * 2).coerceAtMost(MAX_TRIAL_MS)
            }
        }
        nextAt = now + when {
            usesHardware && doubts == 0 -> trialGap
            last > 0 -> BUSY_MS
            else -> IDLE_MS
        }
        return !usesHardware
    }

    companion object {
        const val FIRST_TRIAL_MS = 1_500L
        const val MAX_TRIAL_MS = 15_000L
        const val BUSY_MS = 500L
        const val IDLE_MS = 1_200L
        const val DOUBTS = 2
    }
}

object PeekFaces {

    const val MIN_SHARE = 0.05f

    fun distinct(boxes: List<FaceBox>, longSide: Float): List<FaceBox> {
        if (longSide <= 0f) return emptyList()
        val kept = ArrayList<FaceBox>()
        boxes.filter { maxOf(it.width, it.height) >= longSide * MIN_SHARE }
            .sortedByDescending { it.width * it.height }
            .forEach { box -> if (kept.none { it.sameFace(box) }) kept += box }
        return kept
    }

    fun place(box: FaceBox, areaWidth: Float, areaHeight: Float, frameWidth: Int, frameHeight: Int, rotation: Int, mirror: Boolean): FaceBox {
        val scale = minOf(areaWidth / frameWidth, areaHeight / frameHeight)
        val seenW = frameWidth * scale
        val seenH = frameHeight * scale
        fun turned(px: Float, py: Float): Pair<Float, Float> {
            val x = ((px - (areaWidth - seenW) / 2) / seenW).coerceIn(0f, 1f)
            val y = ((py - (areaHeight - seenH) / 2) / seenH).coerceIn(0f, 1f)
            val (tx, ty) = when (rotation) {
                90 -> 1 - y to x
                180 -> 1 - x to 1 - y
                270 -> y to 1 - x
                else -> x to y
            }
            return (if (mirror) 1 - tx else tx) to ty
        }
        val (ax, ay) = turned(box.left, box.top)
        val (bx, by) = turned(box.right, box.bottom)
        return FaceBox(minOf(ax, bx), minOf(ay, by), maxOf(ax, bx), maxOf(ay, by))
    }

    class Plane(val data: java.nio.ByteBuffer, val rowStride: Int, val pixelStride: Int)

    fun color(luma: Plane, cb: Plane, cr: Plane, width: Int, height: Int, rotation: Int, mirror: Boolean, step: Int): Gray {
        val w = width / step
        val h = height / step
        val turned = rotation == 90 || rotation == 270
        val outW = if (turned) h else w
        val outH = if (turned) w else h
        val out = IntArray(outW * outH)
        for (y in 0 until outH) for (col in 0 until outW) {
            val x = if (mirror) outW - 1 - col else col
            val sx: Int
            val sy: Int
            when (rotation) {
                90 -> { sx = y * step; sy = (h - 1 - x) * step }
                180 -> { sx = (w - 1 - x) * step; sy = (h - 1 - y) * step }
                270 -> { sx = (w - 1 - y) * step; sy = x * step }
                else -> { sx = x * step; sy = y * step }
            }
            val l = (luma.data.get(sy * luma.rowStride + sx * luma.pixelStride).toInt() and 0xFF) shl 10
            val u = (cb.data.get(sy / 2 * cb.rowStride + sx / 2 * cb.pixelStride).toInt() and 0xFF) - 128
            val v = (cr.data.get(sy / 2 * cr.rowStride + sx / 2 * cr.pixelStride).toInt() and 0xFF) - 128
            val r = ((l + 1436 * v) shr 10).coerceIn(0, 255)
            val g = ((l - 352 * u - 731 * v) shr 10).coerceIn(0, 255)
            val b = ((l + 1815 * u) shr 10).coerceIn(0, 255)
            out[y * outW + col] = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Gray(out, outW, outH)
    }

    fun rotation(sensor: Int, display: Int): Int = ((sensor + display) % 360 + 360) % 360

    fun upright(luma: java.nio.ByteBuffer, rowStride: Int, pixelStride: Int, width: Int, height: Int, rotation: Int, step: Int): Gray {
        val w = width / step
        val h = height / step
        val turned = rotation == 90 || rotation == 270
        val full = if (turned) h else w
        val outW = full and 1.inv()
        val outH = if (turned) w else h
        val out = IntArray(outW * outH)
        for (y in 0 until outH) for (x in 0 until outW) {
            val sx: Int
            val sy: Int
            when (rotation) {
                90 -> { sx = y; sy = h - 1 - x }
                180 -> { sx = w - 1 - x; sy = h - 1 - y }
                270 -> { sx = w - 1 - y; sy = x }
                else -> { sx = x; sy = y }
            }
            val v = luma.get(sy * step * rowStride + sx * step * pixelStride).toInt() and 0xFF
            out[y * outW + x] = (0xFF shl 24) or (v shl 16) or (v shl 8) or v
        }
        return Gray(out, outW, outH)
    }

    class Gray(val pixels: IntArray, val width: Int, val height: Int)
}
