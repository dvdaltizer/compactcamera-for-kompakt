package app.kompakt.cameraplus

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * The maths of Smooth, Kamera+'s own video stabilization (the GL side is SteadyEffect.kt).
 *
 * The phone only turns while it shakes (moving it sideways a centimetre barely shifts anything beyond arm's length), so
 * each frame is turned back: the gyroscope says where the phone pointed for every row of the frame (the Kompakt's sensor
 * takes about 32 ms to read top to bottom, so rows differ), a smooth path is drawn through those directions looking
 * 0.67 s back and ahead, and each row is warped from where the phone really pointed to where the smooth path points.
 * The picture is zoomed in 1.25× to leave room to move it; when a shake is bigger than that room, it's let through
 * gently rather than showing an edge.
 */

/** A rotation, as a unit quaternion. */
class Quat(@JvmField val w: Double, @JvmField val x: Double, @JvmField val y: Double, @JvmField val z: Double) {
    operator fun times(o: Quat) = Quat(
        w * o.w - x * o.x - y * o.y - z * o.z,
        w * o.x + x * o.w + y * o.z - z * o.y,
        w * o.y - x * o.z + y * o.w + z * o.x,
        w * o.z + x * o.y - y * o.x + z * o.w,
    )

    val inverse: Quat get() = Quat(w, -x, -y, -z)
    fun dot(o: Quat) = w * o.w + x * o.x + y * o.y + z * o.z
    fun unit(): Quat { val n = sqrt(w * w + x * x + y * y + z * z); return Quat(w / n, x / n, y / n, z / n) }

    /** How far it turns, in radians. */
    val angle: Double get() = 2 * atan2(sqrt(x * x + y * y + z * z), abs(w))

    /** As a 3 × 3 matrix (turning vectors), row by row, into [out] from [at]. */
    fun matrix(out: DoubleArray, at: Int = 0) {
        out[at] = 1 - 2 * (y * y + z * z); out[at + 1] = 2 * (x * y - w * z); out[at + 2] = 2 * (x * z + w * y)
        out[at + 3] = 2 * (x * y + w * z); out[at + 4] = 1 - 2 * (x * x + z * z); out[at + 5] = 2 * (y * z - w * x)
        out[at + 6] = 2 * (x * z - w * y); out[at + 7] = 2 * (y * z + w * x); out[at + 8] = 1 - 2 * (x * x + y * y)
    }

    companion object {
        val none = Quat(1.0, 0.0, 0.0, 0.0)

        /** A turn by the rotation vector (its axis, times the angle in radians). */
        fun turn(rx: Double, ry: Double, rz: Double): Quat {
            val a = sqrt(rx * rx + ry * ry + rz * rz)
            if (a < 1e-9) return Quat(1.0, rx / 2, ry / 2, rz / 2).unit()
            val s = sin(a / 2) / a
            return Quat(cos(a / 2), rx * s, ry * s, rz * s)
        }

        /** From [a] (at 0) to [b] (at 1) by the shortest way; beyond 1 it carries on past [b]. */
        fun slerp(a: Quat, b0: Quat, t: Double): Quat {
            var b = b0
            var d = a.dot(b)
            if (d < 0) { b = Quat(-b.w, -b.x, -b.y, -b.z); d = -d }
            if (d > 0.99999) return Quat(a.w + (b.w - a.w) * t, a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t, a.z + (b.z - a.z) * t).unit()
            val th = acos(d)
            val s = sin(th)
            val wa = sin((1 - t) * th) / s
            val wb = sin(t * th) / s
            return Quat(wa * a.w + wb * b.w, wa * a.x + wb * b.x, wa * a.y + wb * b.y, wa * a.z + wb * b.z).unit()
        }
    }
}

/**
 * The phone's turning, from its gyroscope: where it pointed at each moment of the last ten seconds or so, relative to
 * where it pointed when this started. Times are nanoseconds on the boot clock (SystemClock.elapsedRealtimeNanos).
 * Filled from the sensor's thread and read from the video's.
 */
class Spin(private val size: Int = 2048) {
    private val times = LongArray(size)
    private val turns = arrayOfNulls<Quat>(size)
    private val rates = DoubleArray(size * 3)
    private var count = 0L
    private var now = Quat.none

    /** A gyroscope reading: turning at [wx], [wy], [wz] radians a second about the phone's axes at [time]. */
    @Synchronized
    fun add(time: Long, wx: Double, wy: Double, wz: Double) {
        if (count > 0) {
            val p = slot(count - 1)
            val dt = (time - times[p]) / 1e9
            if (dt <= 0) return
            // The two readings' average over the time between them; a gap of over 0.1 s (the sensor paused) counts as still.
            if (dt < 0.1) now = (now * Quat.turn((rates[p * 3] + wx) / 2 * dt, (rates[p * 3 + 1] + wy) / 2 * dt, (rates[p * 3 + 2] + wz) / 2 * dt)).unit()
        }
        val i = slot(count)
        times[i] = time
        turns[i] = now
        rates[i * 3] = wx; rates[i * 3 + 1] = wy; rates[i * 3 + 2] = wz
        count++
    }

    /** Where the phone pointed at [time]: null if that's older than what's kept, or more than 20 ms past the last reading. */
    @Synchronized
    fun at(time: Long): Quat? {
        if (count == 0L) return null
        val newest = count - 1
        val oldest = maxOf(0L, count - size)
        val n = slot(newest)
        if (time >= times[n]) {
            val dt = (time - times[n]) / 1e9
            if (dt > 0.02) return null
            return (turns[n]!! * Quat.turn(rates[n * 3] * dt, rates[n * 3 + 1] * dt, rates[n * 3 + 2] * dt)).unit()
        }
        if (time < times[slot(oldest)]) return null
        // The readings either side: times[lo] ≤ time < times[hi].
        var lo = oldest
        var hi = newest
        while (hi - lo > 1) {
            val mid = (lo + hi) / 2
            if (times[slot(mid)] <= time) lo = mid else hi = mid
        }
        val a = slot(lo)
        val b = slot(hi)
        return Quat.slerp(turns[a]!!, turns[b]!!, (time - times[a]).toDouble() / (times[b] - times[a]))
    }

    /** The newest reading's time, or null before the first. */
    val newest: Long? @Synchronized get() = if (count == 0L) null else times[slot(count - 1)]

    /** Each reading kept that's newer than [after], oldest first: its time and the three rates. */
    @Synchronized
    fun readings(after: Long, each: (Long, Double, Double, Double) -> Unit) {
        var i = maxOf(0L, count - size)
        while (i < count) {
            val s = slot(i)
            if (times[s] > after) each(times[s], rates[s * 3], rates[s * 3 + 1], rates[s * 3 + 2])
            i++
        }
    }

    private fun slot(i: Long) = (i % size).toInt()
}

/**
 * The video frame's geometry: [width] × [height] pixels as the sensor delivers them, the lens's [focal] length in those
 * pixels, how the sensor sits in the phone ([orientation], 270° on the Kompakt), and how far the steadied picture is
 * zoomed in ([zoom]) to leave room to move it.
 */
class Optics(val width: Int, val height: Int, val focal: Double, orientation: Int, val zoom: Double) {
    private val cx = width / 2.0
    private val cy = height / 2.0
    private val fv = focal * zoom
    // The camera's axes (x along the sensor's rows, y down it, z out through the lens) in the phone's (x right, y up,
    // z out of the screen), as the columns of c: the sensor's picture turned by its orientation to stand upright,
    // looking out of the back.
    // The sensor sits in quarter turns, so c is a signed permutation: camera axis j is phone axis axis[j] times sign[j].
    private val axis = IntArray(3)
    private val sign = DoubleArray(3)
    private val r = DoubleArray(9)
    private val a = DoubleArray(9)

    init {
        val t = Math.toRadians(orientation.toDouble())
        val co = cos(t).roundToLong().toDouble()
        val si = sin(t).roundToLong().toDouble()
        val c = doubleArrayOf(co, -si, 0.0, -si, -co, 0.0, 0.0, 0.0, -1.0)
        for (j in 0..2) for (k in 0..2) if (c[k * 3 + j] != 0.0) { axis[j] = k; sign[j] = c[k * 3 + j] }
    }

    /**
     * The homography from a point of the steadied picture to the same point of the real one, for a [turn] (in the
     * phone's axes) from the steadied phone to the real one, into [out] from [at].
     */
    fun homography(turn: Quat, out: DoubleArray, at: Int) = homography(Quat.none, turn, out, at)

    /** The same, when the phone really pointed [real] and the steadied picture points [steady] (turn = real⁻¹ · steady). */
    fun homography(real: Quat, steady: Quat, out: DoubleArray, at: Int) {
        val w = real.w * steady.w + real.x * steady.x + real.y * steady.y + real.z * steady.z
        val x = real.w * steady.x - real.x * steady.w - real.y * steady.z + real.z * steady.y
        val y = real.w * steady.y + real.x * steady.z - real.y * steady.w - real.z * steady.x
        val z = real.w * steady.z - real.x * steady.y + real.y * steady.x - real.z * steady.w
        r[0] = 1 - 2 * (y * y + z * z); r[1] = 2 * (x * y - w * z); r[2] = 2 * (x * z + w * y)
        r[3] = 2 * (x * y + w * z); r[4] = 1 - 2 * (x * x + z * z); r[5] = 2 * (y * z - w * x)
        r[6] = 2 * (x * z - w * y); r[7] = 2 * (y * z + w * x); r[8] = 1 - 2 * (x * x + y * y)
        // a = cᵀ · r · c: the turn in the camera's axes.
        for (i in 0..2) for (j in 0..2) a[i * 3 + j] = sign[i] * sign[j] * r[axis[i] * 3 + axis[j]]
        // out = K · a · K_v⁻¹, K the real camera, K_v the zoomed steady one (same centre).
        for (i in 0..2) {
            val b0 = a[i * 3] / fv
            val b1 = a[i * 3 + 1] / fv
            val b2 = a[i * 3 + 2] - (a[i * 3] * cx + a[i * 3 + 1] * cy) / fv
            when (i) {
                0 -> { out[at] = focal * b0; out[at + 1] = focal * b1; out[at + 2] = focal * b2 }
                1 -> { out[at + 3] = focal * b0; out[at + 4] = focal * b1; out[at + 5] = focal * b2 }
                else -> {
                    out[at + 6] = b0; out[at + 7] = b1; out[at + 8] = b2
                    // Add the centre's share to the first two rows: K's third column times this row.
                    out[at] += cx * b0; out[at + 1] += cx * b1; out[at + 2] += cx * b2
                    out[at + 3] += cy * b0; out[at + 4] += cy * b1; out[at + 5] += cy * b2
                }
            }
        }
    }

    companion object {
        /**
         * The lens's focal length in the video's pixels: [focalMm] across a sensor [sensorWidthMm] wide with
         * [pixelWidth] pixels, of which an [activeWidth] × [activeHeight] area is read, and the video takes the
         * largest centred part of that area with its own shape, scaled to [width] × [height].
         */
        fun focalPixels(focalMm: Double, sensorWidthMm: Double, pixelWidth: Int, activeWidth: Int, activeHeight: Int, width: Int, height: Int): Double {
            val perPixel = focalMm * pixelWidth / sensorWidthMm
            val scale = if (width.toDouble() / height >= activeWidth.toDouble() / activeHeight) width.toDouble() / activeWidth else height.toDouble() / activeHeight
            return perPixel * scale
        }
    }
}

/**
 * One video frame on its way through: its timestamp as the camera gave it ([stamp], kept for the recording), when its
 * first row began exposing on the gyroscope's clock ([start]), and its [exposure] and rolling-shutter [skew] (ns); for
 * the log, its sensitivity and the camera's auto-exposure state.
 */
class Frame(val stamp: Long, val start: Long, val exposure: Long, val skew: Long, val iso: Int = -1, val aeState: Int = -1) {
    /** When the row at [y] (0 the first row read out, 1 the last) was half exposed, on the gyroscope's clock. */
    fun time(y: Double): Long {
        val share = SteadyPath.readoutShare
        val yy = if (SteadyPath.firstRowFirst) y else 1 - y
        return start + exposure / 2 + (skew * ((1 - share) / 2 + share * yy)).toLong() + SteadyPath.gyroLag
    }

    /** Its middle row's time. */
    val mid: Long = time(0.5)

    /** Where the phone pointed for each band of rows, and at the middle, once the gyroscope has them. */
    internal var rows: Array<Quat>? = null
    internal var middle: Quat? = null

    /** Where the steadied picture points, and how much of the shake was taken out (1 all, 0 none). */
    var steadied: Quat? = null
        internal set
    var amount = 0.0
        internal set
}

/**
 * A recording as its encoder takes it while Smooth draws to it (times on the boot clock, ns). CameraX keeps one encoder
 * surface for every recording, and once a recording has stopped the surface takes no more frames: one drawn to it then
 * waits forever. So the encoder gets everything until the recording is asked to [stop], then the frames up to the stop
 * and the first one past it (which ends the recording), and nothing once CameraX's encoder has stopped by itself, a
 * second after the stop.
 */
class Take {
    /** When the recording was asked to stop, or null while it runs. */
    var stopAt: Long? = null
        private set

    /** The encoder has had all it wants: nothing more is drawn. */
    var done = false
        private set

    fun stop(at: Long) { if (stopAt == null) stopAt = at }

    /** Whether the encoder still takes frames, [now]. */
    fun wants(now: Long): Boolean {
        if (done) return false
        val stop = stopAt ?: return true
        if (now - stop > GIVE_UP) done = true
        return !done
    }

    /** A frame from [start] has gone to the encoder: the first one past the stop is its last. */
    fun sent(start: Long) {
        val stop = stopAt ?: return
        // A little past it, as the recorder notes its stop a moment after the app tells Smooth.
        if (start >= stop + 2_000_000L) done = true
    }

    /**
     * How far a frame at [mid] looks ahead, [usual] while recording: near the stop it shrinks to [END_AHEAD], so the
     * frames up to the stop reach the encoder well within its second.
     */
    fun lookAhead(mid: Long, usual: Long): Long {
        val stop = stopAt ?: return usual
        return minOf(usual, maxOf(0L, stop + END_AHEAD - mid))
    }

    companion object {
        /** How far the frame at the stop looks ahead. */
        const val END_AHEAD = 300_000_000L
        /** When CameraX's encoder has stopped by itself after the stop (it waits a second), less a margin. */
        const val GIVE_UP = 900_000_000L
    }
}

/**
 * The smooth path through the frames, and each frame's warp onto it. [spin] says where the phone pointed at a time
 * (null when it can't yet). Frames are [add]ed as they arrive and [warp]ed once frames [window] ns later have arrived.
 */
class SteadyPath(private val optics: Optics, private val spin: (Long) -> Quat?, private val window: Long = WINDOW) {
    /** The camera's frame size, in pixels. */
    val width get() = optics.width
    val height get() = optics.height

    private val frames = ArrayDeque<Frame>()
    private val scratch = DoubleArray((ROWS + 1) * 9)
    private val point = DoubleArray(2)

    fun add(f: Frame) { frames.addLast(f) }

    /** Forgets frames too old to matter to the frames after [f]. */
    fun forget(f: Frame) {
        while (frames.isNotEmpty() && frames.first().mid < f.mid - window) frames.removeFirst()
    }

    /**
     * [f]'s warp onto the smooth path: ROWS + 1 homographies, for rows 0, 1/ROWS … 1 of the frame, into [out]. Without
     * the gyroscope it's the zoom alone.
     */
    fun warp(f: Frame, out: DoubleArray) {
        val (v, amount) = steady(f, out) ?: (null to 0.0)
        f.steadied = v
        f.amount = amount
    }

    /**
     * A frame the camera missed between [f] and [next] (both [warp]ed), a [share] of the way from one to the other, into
     * [out]: the steadied picture pointing between where it points for [f] and for [next], so it carries on through the
     * gap (even in a turn too quick to steady, where it follows the phone) rather than standing still and then jumping.
     * It's drawn from the nearer frame's picture, or from the other's when that's where the view is: in a quick turn the
     * picture runs to the leading edge of each frame, so the way on from one is often only in the next. Returns the
     * frame to draw from.
     */
    fun fill(f: Frame, next: Frame, share: Double, out: DoubleArray): Frame {
        val a = f.steadied
        val b = next.steadied
        if (a == null || b == null || !rows(f) || !rows(next)) { steady(f, out); return f }
        val target = Quat.slerp(a, b, share)
        val (near, far) = if (share <= 0.5) f to next else next to f
        val nearReach = room(near.rows!!, near.steadied!!, target, 1.0)
        val (use, reach) = if (nearReach >= 1.0) near to 1.0 else {
            val farReach = room(far.rows!!, far.steadied!!, target, 1.0)
            // Neither reaches all the way: whichever leaves the picture nearer the view wanted.
            val nearMiss = (1 - nearReach) * (near.steadied!!.inverse * target).angle
            val farMiss = (1 - farReach) * (far.steadied!!.inverse * target).angle
            if (farMiss < nearMiss) far to farReach else near to nearReach
        }
        val v = Quat.slerp(use.steadied!!, target, reach)
        for (r in 0..ROWS) optics.homography(use.rows!![r], v, out, r * 9)
        return use
    }

    private fun steady(f: Frame, out: DoubleArray): Pair<Quat, Double>? {
        val rows = if (rows(f)) f.rows!! else null
        if (rows == null) {
            for (r in 0..ROWS) optics.homography(Quat.none, out, r * 9)
            return null
        }
        val here = f.middle!!
        // The smooth path: the directions of the frames around this moment, weighted by a raised cosine 0.67 s each
        // way, so shake and footsteps average out and deliberate turns still come through on time.
        var sw = 0.0; var sx = 0.0; var sy = 0.0; var sz = 0.0
        for (s in frames) {
            val d = (s.mid - f.mid).toDouble()
            if (abs(d) >= window || !rows(s)) continue
            val k = 0.5 * (1 + cos(PI * d / window))
            val m = s.middle!!
            val sign = if (m.dot(here) < 0) -k else k
            sw += sign * m.w; sx += sign * m.x; sy += sign * m.y; sz += sign * m.z
        }
        val smooth = if (sw == 0.0 && sx == 0.0 && sy == 0.0 && sz == 0.0) here else Quat(sw, sx, sy, sz).unit()
        // How far toward the smooth path the picture can go and still be inside the frame, as a share of the way
        // (more than 1: there's room to spare). Shakes using under SOFT of the room are taken out entirely; bigger
        // ones are eased off, so the picture slows to the edge rather than hitting it.
        val room = room(rows, here, smooth)
        val amount = if (room <= 0) 0.0 else soft(1 / room) * room
        val v = Quat.slerp(here, smooth, amount)
        for (r in 0..ROWS) optics.homography(rows[r], v, out, r * 9)
        return v to amount
    }

    /** The warp for a frame as recorded but not steadied (the zoom alone), into [out]: for the viewfinder's pictures. */
    fun unsteadied(out: DoubleArray) {
        for (r in 0..ROWS) optics.homography(Quat.none, out, r * 9)
    }

    /** Where a point ([x], [y] in pixels) of the steadied picture comes from in the real frame, by [homs], into [out]. */
    fun map(x: Double, y: Double, homs: DoubleArray, out: DoubleArray) {
        var row = y
        var px = x
        var py = y
        // The row it lands on decides which moment's turn applies: twice over is plenty (a row is 30 µs).
        repeat(2) {
            val r = (row / optics.height).coerceIn(0.0, 1.0) * ROWS
            val i = min(floor(r).toInt(), ROWS - 1)
            val t = r - i
            val a = i * 9
            val b = a + 9
            fun h(k: Int) = homs[a + k] + t * (homs[b + k] - homs[a + k])
            val w = h(6) * x + h(7) * y + h(8)
            px = (h(0) * x + h(1) * y + h(2)) / w
            py = (h(3) * x + h(4) * y + h(5)) / w
            row = py
        }
        out[0] = px
        out[1] = py
    }

    private fun rows(f: Frame): Boolean {
        if (f.rows != null) return true
        val middle = spin(f.mid) ?: return false
        val rows = arrayOfNulls<Quat>(ROWS + 1)
        for (r in 0..ROWS) rows[r] = spin(f.time(r.toDouble() / ROWS)) ?: return false
        @Suppress("UNCHECKED_CAST")
        f.rows = rows as Array<Quat>
        f.middle = middle
        return true
    }

    /** The furthest along from [here] toward [smooth] (up to [most] times the way) that keeps the whole picture inside the frame. */
    private fun room(rows: Array<Quat>, here: Quat, smooth: Quat, most: Double = 3.0): Double {
        fun fits(l: Double): Boolean {
            val v = Quat.slerp(here, smooth, l)
            for (r in 0..ROWS) optics.homography(rows[r], v, scratch, r * 9)
            return inside(scratch)
        }
        if (fits(most)) return most
        if (!fits(0.0)) return 0.0
        var lo = 0.0
        var hi = most
        repeat(12) {
            val m = (lo + hi) / 2
            if (fits(m)) lo = m else hi = m
        }
        return lo
    }

    /** Whether the steadied picture's edges all come from inside the real frame. */
    private fun inside(homs: DoubleArray): Boolean {
        val w = optics.width.toDouble()
        val h = optics.height.toDouble()
        fun at(x: Double, y: Double): Boolean {
            map(x, y, homs, point)
            return point[0] >= 0 && point[0] <= w && point[1] >= 0 && point[1] <= h
        }
        for (k in 0..EDGE) {
            val fx = w * k / EDGE
            val fy = h * k / EDGE
            if (!at(fx, 0.0) || !at(fx, h) || !at(0.0, fy) || !at(w, fy)) return false
        }
        return true
    }

    private fun soft(u: Double) = if (u <= SOFT) u else SOFT + (1 - SOFT) * tanh((u - SOFT) / (1 - SOFT))

    companion object {
        /** Bands of rows, each with its own moment's turn. */
        const val ROWS = 16
        /** How far back and ahead the smooth path looks, ns. */
        const val WINDOW = 666_666_667L
        /** Points tested along each edge of the picture (plus one). */
        private const val EDGE = 4
        /** The share of the room to move that's used before easing off. */
        private const val SOFT = 0.75

        /**
         * The share of the sensor's readout that the video's rows span: 16:9 video is the middle three-quarters of the
         * Kompakt's 4:3 sensor.
         */
        @Volatile var readoutShare = 0.75
        /** Whether the frame's first row (in memory) is read out first. */
        @Volatile var firstRowFirst = true
        /** How much later the gyroscope's clock runs than the camera's for the same moment, ns. */
        @Volatile var gyroLag = 0L
    }
}
