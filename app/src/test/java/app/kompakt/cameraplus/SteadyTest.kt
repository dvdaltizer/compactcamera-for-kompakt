package app.kompakt.cameraplus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class SteadyTest {
    private val w = 1920
    private val h = 1080
    private val f = Optics.focalPixels(3.3, 4.71, 3264, 3264, 2448, w, h)
    private val homs = DoubleArray((SteadyPath.ROWS + 1) * 9)
    private val p = DoubleArray(2)
    private fun optics(orientation: Int = 270) = Optics(w, h, f, orientation, 1.25)
    private fun all(o: Optics, turn: Quat) { for (r in 0..SteadyPath.ROWS) o.homography(turn, homs, r * 9) }
    private fun deg(d: Double) = d * PI / 180

    @Test fun theKompaktsLensIs1345VideoPixels() {
        // 3.3 mm across a 4.71 mm, 3264-pixel sensor, its full width scaled to 1920.
        assertEquals(1345.2, f, 0.5)
    }

    @Test fun standingStillIsJustTheZoom() {
        val o = optics()
        val path = SteadyPath(o, { Quat.none })
        all(o, Quat.none)
        path.map(0.0, 0.0, homs, p)
        assertEquals(960 - 960 / 1.25, p[0], 1e-6)
        assertEquals(540 - 540 / 1.25, p[1], 1e-6)
        path.map(960.0, 540.0, homs, p)
        assertEquals(960.0, p[0], 1e-6)
        assertEquals(540.0, p[1], 1e-6)
    }

    @Test fun tippingTheTopBackLooksHigher() {
        // The phone turns 1° about its x axis (top away): the camera looks higher, so what was straight ahead is
        // lower in the upright picture. The Kompakt's sensor sits at 270°, its rows running up the phone, so lower is
        // toward the start of a row; a sensor at 90° runs the other way.
        val tip = Quat.turn(deg(1.0), 0.0, 0.0)
        for ((orientation, sign) in listOf(270 to -1, 90 to 1)) {
            val o = optics(orientation)
            all(o, tip.inverse)
            SteadyPath(o, { Quat.none }).map(960.0, 540.0, homs, p)
            assertEquals(960 + sign * f * tan(deg(1.0)), p[0], 0.5)
            assertEquals(540.0, p[1], 0.5)
        }
    }

    @Test fun theGyroscopeIsFollowedBetweenReadings() {
        val spin = Spin()
        // Half a radian a second about z, for a second, 200 readings a second.
        for (i in 0..200) spin.add(i * 5_000_000L, 0.0, 0.0, 0.5)
        assertEquals(0.5, spin.at(1_000_000_000L)!!.angle, 1e-6)
        assertEquals(0.25, spin.at(500_000_000L)!!.angle, 1e-6)
        assertEquals(0.25125, spin.at(502_500_000L)!!.angle, 1e-6)
        // Past the last reading only a little; before the first, nothing.
        assertEquals(0.505, spin.at(1_010_000_000L)!!.angle, 1e-6)
        assertNull(spin.at(1_030_000_000L))
        assertNull(spin.at(-1L))
    }

    /** A clip at 30 fps with the phone turned by [turn] (seconds → orientation), warped. */
    private fun clip(seconds: Double, turn: (Double) -> Quat): List<Frame> {
        val o = optics()
        val path = SteadyPath(o, { t: Long -> turn(t / 1e9) })
        val frames = (0 until (seconds * 30).toInt()).map { i ->
            val start = (i * 1e9 / 30).toLong()
            Frame(start, start, 10_000_000L, 31_824_000L).also { path.add(it) }
        }
        // Each frame once a full window after it has arrived, as the effect does.
        for (fr in frames) if (fr.mid > SteadyPath.WINDOW && fr.mid < (seconds * 1e9).toLong() - SteadyPath.WINDOW) path.warp(fr, homs)
        return frames.filter { it.steadied != null }
    }

    /** The biggest frame-to-frame change in turning speed along [path] (degrees per frame per frame). */
    private fun jerk(path: List<Quat>): Double {
        fun step(a: Quat, b: Quat): DoubleArray { val d = (a.inverse * b).let { if (it.w < 0) Quat(-it.w, -it.x, -it.y, -it.z) else it }; return doubleArrayOf(2 * d.x, 2 * d.y, 2 * d.z) }
        var most = 0.0
        for (i in 1 until path.size - 1) {
            val s0 = step(path[i - 1], path[i])
            val s1 = step(path[i], path[i + 1])
            val dx = s1[0] - s0[0]; val dy = s1[1] - s0[1]; val dz = s1[2] - s0[2]
            most = maxOf(most, sqrt(dx * dx + dy * dy + dz * dz) * 180 / PI)
        }
        return most
    }

    @Test fun handShakeIsTakenOutAndAPanKept() {
        // Panning 15°/s while the hand shakes ±1° at 5 Hz one way and ±0.5° at 3.3 Hz the other.
        val shaky = { t: Double ->
            Quat.turn(0.0, deg(15 * t + sin(2 * PI * 5 * t)), 0.0) * Quat.turn(deg(0.5 * sin(2 * PI * 3.3 * t + 1)), 0.0, 0.0)
        }
        val frames = clip(4.0, shaky)
        assertTrue(frames.size > 60)
        val real = jerk(frames.map { it.middle!! })
        val steady = jerk(frames.map { it.steadied!! })
        assertTrue("real $real°", real > 0.8)
        assertTrue("steadied $steady°", steady < real / 20)
        // Small enough to be taken out entirely.
        assertTrue(frames.all { it.amount > 0.99 })
        // And the pan is still there: 15°/s is half a degree a frame.
        val first = frames.first().steadied!!
        val last = frames.last().steadied!!
        val seconds = (frames.last().mid - frames.first().mid) / 1e9
        assertEquals(15.0, (first.inverse * last).angle * 180 / PI / seconds, 1.0)
    }

    @Test fun aBigShakeNeverShowsAnEdge() {
        // ±8° at 2 Hz is more than the 1.25× zoom leaves room for: it's let through rather than showing past the frame.
        val frames = clip(3.0) { t -> Quat.turn(deg(3 * sin(2 * PI * 1.3 * t)), deg(8 * sin(2 * PI * 2 * t)), 0.0) }
        assertTrue(frames.any { it.amount < 0.9 })
        val o = optics()
        val path = SteadyPath(o, { Quat.none })
        for (fr in frames) {
            for (r in 0..SteadyPath.ROWS) o.homography(fr.rows!![r].inverse * fr.steadied!!, homs, r * 9)
            for ((x, y) in listOf(0.0 to 0.0, 1920.0 to 0.0, 0.0 to 1080.0, 1920.0 to 1080.0, 960.0 to 0.0, 0.0 to 540.0, 1920.0 to 540.0, 960.0 to 1080.0)) {
                path.map(x, y, homs, p)
                assertTrue("($x, $y) → (${p[0]}, ${p[1]})", p[0] >= -1e-6 && p[0] <= 1920 + 1e-6 && p[1] >= -1e-6 && p[1] <= 1080 + 1e-6)
            }
        }
    }

    @Test fun theCameraMatrixMatchesWhatTheKompaktReports() {
        // A SurfaceTexture on the Kompakt's camera reported u = t, v = s (its 270° sensor, turned by the camera service).
        val m = FloatArray(16)
        Steady.cameraMatrix(270, m)
        assertEquals(listOf(0f, 1f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), m.toList())
        // A 90° sensor, the usual way round: u = 1 - t, v = 1 - s.
        Steady.cameraMatrix(90, m)
        assertEquals(1f, m[0] * 0 + m[4] * 0 + m[12], 0f)
        assertEquals(0f, m[1] * 1 + m[5] * 0 + m[13], 0f)
    }

    /** Frames at 30 fps for [seconds], added to a path following [turn], each warped as the effect does. */
    private fun warped(seconds: Double, turn: (Double) -> Quat): Pair<SteadyPath, List<Frame>> {
        val path = SteadyPath(optics(), { t: Long -> turn(t / 1e9) })
        val frames = (0 until (seconds * 30).toInt()).map { i ->
            val start = (i * 1e9 / 30).toLong()
            Frame(start, start, 10_000_000L, 31_824_000L).also { path.add(it) }
        }
        for (fr in frames) if (fr.mid > SteadyPath.WINDOW && fr.mid < (seconds * 1e9).toLong() - SteadyPath.WINDOW) path.warp(fr, homs)
        return path to frames
    }

    @Test fun aMissedFrameIsFilledFurtherAlongThePan() {
        // Turning 30°/s: a frame filled in halfway to the next (1/60 s on) shows the same picture moved on by half a degree.
        val (path, frames) = warped(3.0) { t -> Quat.turn(0.0, deg(30 * t), 0.0) }
        val fr = frames[45]
        path.warp(fr, homs)
        path.map(960.0, 540.0, homs, p)
        val (x0, y0) = p[0] to p[1]
        assertTrue(path.fill(fr, frames[46], 0.5, homs) === fr)
        path.map(960.0, 540.0, homs, p)
        val moved = sqrt((p[0] - x0) * (p[0] - x0) + (p[1] - y0) * (p[1] - y0))
        assertEquals(f * tan(deg(0.5)), moved, 1.0)
    }

    @Test fun aTurnTooQuickToSteadyIsFilledAlongIt() {
        // Still, then whipped round 75° in half a second, then still: far more than the zoom leaves room for, so the
        // picture runs to the leading edge of each frame. A frame filled halfway between two in the turn points halfway
        // between them, drawn from the next frame's picture (the view isn't in the first's), never past its edge.
        val (path, frames) = warped(3.5) { t -> Quat.turn(0.0, deg(150 * (t - 1.5).coerceIn(0.0, 0.5)), 0.0) }
        val fr = frames.first { it.mid > 1_600_000_000L }
        val next = frames[frames.indexOf(fr) + 1]
        assertTrue("amount ${fr.amount}", fr.amount < 0.5)
        val from = path.fill(fr, next, 0.5, homs)
        assertTrue(from === next)
        val o = optics()
        val target = Quat.slerp(fr.steadied!!, next.steadied!!, 0.5)
        val want = DoubleArray(homs.size)
        for (r in 0..SteadyPath.ROWS) o.homography(next.rows!![r], target, want, r * 9)
        val q = DoubleArray(2)
        for ((x, y) in listOf(960.0 to 540.0, 0.0 to 0.0, 1920.0 to 1080.0)) {
            path.map(x, y, homs, p)
            path.map(x, y, want, q)
            assertEquals(q[0], p[0], 1e-6)
            assertEquals(q[1], p[1], 1e-6)
            assertTrue("($x, $y) → (${p[0]}, ${p[1]})", p[0] >= -1e-6 && p[0] <= 1920 + 1e-6 && p[1] >= -1e-6 && p[1] <= 1080 + 1e-6)
        }
        // A real step: the two frames' pictures point degrees apart.
        assertTrue((fr.steadied!!.inverse * next.steadied!!).angle > deg(2.0))
    }

    @Test fun aStoppedRecordingGetsTheFramesUpToItsStopAndOneMore() {
        val t = Take()
        assertTrue(t.wants(0L))
        t.sent(500_000_000L)
        assertTrue(t.wants(600_000_000L))
        t.stop(1_000_000_000L)
        t.sent(990_000_000L)
        assertTrue(t.wants(1_100_000_000L))
        // The recorder notes its stop a moment after the app tells Smooth: a frame in that moment doesn't end it.
        t.sent(1_001_000_000L)
        assertTrue(t.wants(1_100_000_000L))
        t.sent(1_020_000_000L)
        assertFalse(t.wants(1_100_000_000L))
    }

    @Test fun nothingIsDrawnOnceTheEncoderHasGivenUp() {
        // CameraX's encoder waits a second for the frames up to the stop, then stops by itself.
        val t = Take()
        t.stop(1_000_000_000L)
        assertTrue(t.wants(1_850_000_000L))
        assertFalse(t.wants(1_950_000_000L))
        assertFalse(t.wants(1_000_000_000L))
    }

    @Test fun theLastFramesLookLessFarAhead() {
        val t = Take()
        assertEquals(SteadyPath.WINDOW, t.lookAhead(5_000_000_000L, SteadyPath.WINDOW))
        t.stop(5_000_000_000L)
        assertEquals(SteadyPath.WINDOW, t.lookAhead(4_000_000_000L, SteadyPath.WINDOW))
        assertEquals(Take.END_AHEAD, t.lookAhead(5_000_000_000L, SteadyPath.WINDOW))
        assertEquals(0L, t.lookAhead(5_400_000_000L, SteadyPath.WINDOW))
        // The ramp at the start still wins where it's shorter.
        assertEquals(100_000_000L, t.lookAhead(4_900_000_000L, 100_000_000L))
    }

    @Test fun rowsReadLaterAreTurnedFurther() {
        // Tipping at a steady 20°/s: the frame's last row is read 24 ms after its first (three-quarters of 31.8 ms), by
        // which time the phone has turned 0.48° more. The steadied picture's top and bottom rows come from 80% of that
        // apart (it's zoomed 1.25×): 0.38°, 9 pixels of slant, which the warp takes out.
        val frames = clip(3.0) { t -> Quat.turn(deg(20 * t), 0.0, 0.0) }
        val fr = frames[frames.size / 2]
        val o = optics()
        for (r in 0..SteadyPath.ROWS) o.homography(fr.rows!![r].inverse * fr.steadied!!, homs, r * 9)
        val path = SteadyPath(o, { Quat.none })
        path.map(960.0, 0.0, homs, p)
        val top = p[0]
        path.map(960.0, 1080.0, homs, p)
        val bottom = p[0]
        val expected = f * tan(deg(20 * 0.031824 * 0.75 / 1.25))
        assertEquals(expected, top - bottom, 1.0)
        assertTrue(abs(top - 960) < 8 && abs(bottom - 960) < 8)
    }
}
