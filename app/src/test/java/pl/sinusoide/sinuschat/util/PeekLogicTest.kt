package pl.sinusoide.sinuschat.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

class PeekLogicTest {

    private fun PeekDecider.run(faces: Int, from: Long, to: Long, step: Long = 66L): Boolean {
        var t = from
        var out = covered
        while (t <= to) { out = sample(faces, t); t += step }
        return out
    }

    private fun count(boxes: List<FaceBox>, longSide: Float) = PeekFaces.distinct(boxes, longSide).size

    @Test
    fun ownFaceNeverCovers() {
        val d = PeekDecider()
        assertFalse(d.run(1, 0, 60_000))
        assertFalse(d.run(0, 60_000, 90_000))
    }

    @Test
    fun secondFaceCoversAfterHalfASecond() {
        val d = PeekDecider()
        assertFalse(d.run(2, 0, 400))
        assertTrue(d.run(2, 400, 600))
    }

    @Test
    fun singleFalseFrameIsIgnored() {
        val d = PeekDecider()
        for (i in 0..20) {
            assertFalse(d.sample(2, i * 5_000L))
            assertFalse(d.run(1, i * 5_000L + 66, i * 5_000L + 4_900))
        }
    }

    @Test
    fun flickeringSecondFaceStillCovers() {
        val d = PeekDecider()
        d.sample(2, 0); d.sample(1, 66); d.sample(2, 400); d.sample(1, 466)
        assertTrue(d.sample(3, 800))
    }

    @Test
    fun coverStaysUntilTheButton() {
        val d = PeekDecider()
        d.run(2, 0, 1_000, 100)
        assertTrue(d.run(1, 1_100, 60_000, 100))
        d.allow(60_000)
        assertFalse(d.covered)
    }

    @Test
    fun twoFalseFramesAreNotEnough() {
        val d = PeekDecider()
        d.sample(2, 0)
        assertFalse(d.sample(2, 800))
        assertTrue(d.sample(2, 900))
    }

    @Test
    fun coverSurvivesRotation() {
        val d = PeekDecider(startCovered = true)
        d.resume(5_000)
        assertTrue(d.covered)
        d.allow(6_000)
        assertFalse(d.covered)
    }

    @Test
    fun photoIsTakenOnlyWhenNeeded() {
        val d = PeekDecider()
        assertFalse(d.wantsPhoto(1, false))
        assertTrue(d.wantsPhoto(2, false))
        assertTrue(d.wantsPhoto(2, true))
        d.run(2, 0, 1_000, 100)
        assertTrue(d.wantsPhoto(2, false))
        assertFalse(d.wantsPhoto(2, true))
        d.allow(1_100)
        assertFalse(d.wantsPhoto(2, false))
    }

    @Test
    fun showAnywayHoldsWhileTheFaceIsThereAndRearmsLater() {
        val d = PeekDecider()
        d.run(2, 0, 1_000, 100)
        d.allow(1_000)
        assertFalse(d.run(2, 1_100, 60_000, 100))
        assertFalse(d.run(1, 60_100, 65_000, 100))
        assertFalse(d.run(2, 65_100, 67_000, 100))
        d.run(1, 67_100, 77_200, 100)
        assertTrue(d.run(2, 77_300, 78_000, 100))
    }

    @Test
    fun showAnywayDoesNotSurviveALongBreak() {
        val d = PeekDecider()
        d.run(2, 0, 1_000, 100)
        d.allow(1_000)
        d.resume(120_000)
        assertTrue(d.run(2, 120_100, 121_000, 100))
    }

    @Test
    fun coverSurvivesLeavingTheScreen() {
        val d = PeekDecider()
        d.run(2, 0, 1_000, 100)
        d.resume(100_000)
        assertTrue(d.run(1, 100_100, 200_000, 100))
    }

    @Test
    fun countsSeparateFacesOnly() {
        val me = FaceBox(100f, 100f, 400f, 400f)
        val sameAgain = FaceBox(120f, 90f, 390f, 420f)
        val behind = FaceBox(600f, 100f, 700f, 210f)
        val faraway = FaceBox(800f, 100f, 830f, 130f)
        assertEquals(1, count(listOf(me, sameAgain), 1000f))
        assertEquals(2, count(listOf(me, sameAgain, behind), 1000f))
        assertEquals(2, count(listOf(me, behind, faraway), 1000f))
        assertEquals(0, count(emptyList(), 1000f))
        assertEquals(0, count(listOf(me, behind), 0f))
    }

    @Test
    fun turnsTheFrameUpright() {
        val stride = 6
        val src = ByteArray(stride * 2) { 99 }
        val picture = arrayOf(intArrayOf(1, 2, 3, 4), intArrayOf(5, 6, 7, 8))
        for (y in 0..1) for (x in 0..3) src[y * stride + x] = picture[y][x].toByte()
        fun turned(deg: Int) = PeekFaces.upright(ByteBuffer.wrap(src), stride, 1, 4, 2, deg, 1).let { g -> Triple(g.width, g.height, g.pixels.map { it and 0xFF }) }
        assertEquals(Triple(4, 2, listOf(1, 2, 3, 4, 5, 6, 7, 8)), turned(0))
        assertEquals(Triple(2, 4, listOf(5, 1, 6, 2, 7, 3, 8, 4)), turned(90))
        assertEquals(Triple(4, 2, listOf(8, 7, 6, 5, 4, 3, 2, 1)), turned(180))
        assertEquals(Triple(2, 4, listOf(4, 8, 3, 7, 2, 6, 1, 5)), turned(270))
        assertEquals(270, PeekFaces.rotation(270, 0))
        assertEquals(0, PeekFaces.rotation(270, 90))
        assertEquals(180, PeekFaces.rotation(270, 270))
    }

    @Test
    fun workingHardwareStopsTheFallback() {
        val f = PeekFallback(true)
        f.begin(0)
        assertFalse(f.due(1_000))
        f.hardwareSawFace()
        assertFalse(f.due(60_000))
        assertTrue(f.usesHardware)
    }

    @Test
    fun emptyRoomMakesTrialsRare() {
        val f = PeekFallback(true)
        f.begin(0)
        var runs = 0
        for (now in 0L..60_000L step 100) if (f.due(now)) {
            runs++
            assertFalse(f.software(0, now))
        }
        assertTrue("prob: $runs", runs in 3..7)
        assertTrue(f.usesHardware)
    }

    @Test
    fun silentHardwareIsReplacedAfterTwoSightings() {
        val f = PeekFallback(true)
        f.begin(0)
        assertTrue(f.due(1_500))
        assertFalse(f.software(1, 1_500))
        assertTrue(f.due(2_000))
        assertTrue(f.software(2, 2_000))
        assertFalse(f.usesHardware)
        assertTrue(f.due(2_500))
        f.hardwareSawFace()
        assertTrue(f.usesHardware)
        assertFalse(f.due(9_000))
    }

    @Test
    fun withoutHardwareEveryResultCounts() {
        val f = PeekFallback(false)
        f.begin(0)
        assertTrue(f.due(0))
        assertTrue(f.software(0, 0))
        assertFalse(f.due(1_100))
        assertTrue(f.due(1_200))
        assertTrue(f.software(2, 1_200))
        assertTrue(f.due(1_700))
    }

    @Test
    fun softwarePaceKeepsTheCoverOn() {
        val d = PeekDecider()
        d.resume(0)
        var now = 0L
        repeat(8) { d.sample(2, now); now += PeekFallback.BUSY_MS + 200 }
        assertTrue(d.covered)
    }

    private fun near(expected: List<Float>, box: FaceBox) =
        expected.zip(listOf(box.left, box.top, box.right, box.bottom)).forEach { (e, r) -> assertEquals(e, r, 0.001f) }

    @Test
    fun smallerFaceIsTheSuspect() {
        val me = FaceBox(100f, 100f, 400f, 400f)
        val behind = FaceBox(600f, 100f, 700f, 210f)
        assertEquals(listOf(behind), PeekFaces.distinct(listOf(behind, me), 1000f).drop(1))
    }

    @Test
    fun suspectIsPlacedOnTheTurnedPhoto() {
        val box = FaceBox(100f, 0f, 200f, 100f)
        near(listOf(0.25f, 0f, 0.5f, 0.5f), PeekFaces.place(box, 400f, 200f, 4, 2, 0, false))
        near(listOf(0.5f, 0.25f, 1f, 0.5f), PeekFaces.place(box, 400f, 200f, 4, 2, 90, false))
        near(listOf(0.5f, 0.5f, 0.75f, 1f), PeekFaces.place(box, 400f, 200f, 4, 2, 180, false))
        near(listOf(0f, 0.5f, 0.5f, 0.75f), PeekFaces.place(box, 400f, 200f, 4, 2, 270, false))
        near(listOf(0.5f, 0.5f, 1f, 0.75f), PeekFaces.place(box, 400f, 200f, 4, 2, 270, true))
        near(listOf(0f, 0f, 0.5f, 0.5f), PeekFaces.place(box, 400f, 200f, 2, 2, 0, false))
    }

    @Test
    fun photoKeepsColourAndMatchesTheMark() {
        val w = 8
        val h = 4
        val luma = ByteArray(w * h) { 60 }
        val chroma = ByteArray(w * h / 2) { 128.toByte() }
        for (y in 0..1) for (x in 2..3) luma[y * w + x] = 76
        chroma[2] = 85
        chroma[3] = 255.toByte()
        val cb = PeekFaces.Plane(ByteBuffer.wrap(chroma), w, 2)
        val cr = PeekFaces.Plane(ByteBuffer.wrap(chroma, 1, chroma.size - 1).slice(), w, 2)
        val mark = FaceBox(2f, 0f, 4f, 2f)
        for (turn in listOf(0, 90, 180, 270)) for (mirror in listOf(false, true)) {
            val photo = PeekFaces.color(PeekFaces.Plane(ByteBuffer.wrap(luma), w, 1), cb, cr, w, h, turn, mirror, 1)
            val at = PeekFaces.place(mark, w.toFloat(), h.toFloat(), w, h, turn, mirror)
            for (y in 0 until photo.height) for (x in 0 until photo.width) {
                val c = photo.pixels[y * photo.width + x]
                val red = (c shr 16 and 0xFF) > 200 && (c shr 8 and 0xFF) < 40 && (c and 0xFF) < 40
                val inside = (x + 0.5f) / photo.width in at.left..at.right && (y + 0.5f) / photo.height in at.top..at.bottom
                assertEquals("obrot $turn lustro $mirror punkt $x,$y", inside, red)
                if (!inside) assertEquals(0xFF3C3C3C.toInt(), c)
            }
        }
    }
}
