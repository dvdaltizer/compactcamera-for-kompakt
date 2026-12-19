package app.kompakt.cameraplus

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlin.math.atan2
import kotlin.math.roundToInt

/**
 * Which way the phone is held, from its degrees as [Gravity.degrees] counts them (0 upright, 90 with its left side
 * up, 270 with its right side up). The screen stays portrait; the camera turns its controls to face the holder and
 * saves the photo the right way round. It changes only well past 45°, so a phone held near the edge doesn't keep
 * flipping (each flip redraws the E Ink panel).
 */
enum class Tilt(val degrees: Int) {
    Upright(0), LeftUp(90), RightUp(270);

    /** How far to turn the controls on screen so they read upright to the holder. */
    val turn: Float get() = when (this) { Upright -> 0f; LeftUp -> -90f; RightUp -> 90f }

    /** CameraX's target rotation for a photo taken held this way. */
    val surfaceRotation: Int get() = when (this) {
        Upright -> android.view.Surface.ROTATION_0
        LeftUp -> android.view.Surface.ROTATION_270
        RightUp -> android.view.Surface.ROTATION_90
    }

    companion object {
        /** The next tilt for a reading in degrees, given the current one; unknown readings (lying flat) keep it. */
        fun next(current: Tilt, orientation: Int): Tilt {
            if (orientation < 0) return current
            val o = orientation % 360
            fun near(target: Int) = minOf((o - target + 360) % 360, (target - o + 360) % 360) <= 30
            return when {
                near(0) || near(180) -> Upright
                near(90) -> LeftUp
                near(270) -> RightUp
                else -> current
            }
        }
    }
}

/**
 * Gravity as the phone feels it, in Android's terms (x toward the right edge, y up the phone, z out of the screen),
 * read straight from the accelerometer, taken as it comes and smoothed a little. [onChange] gets each new reading on the
 * main thread. [degrees] is Android's OrientationEventListener's own sum, so the camera turns exactly as 1.0.1 did.
 *
 * Don't turn the readings round on the Kompakt. Notes from Desk (2026-11-13) said its accelerometer reports its axes a
 * quarter turn off, and the first build of 1.0.2 turned them back: on the user's phone, held in the hand, every way
 * then came out wrong (upright, left side up and right side up), where 1.0.1 had been right (2026-11-14). Those notes
 * may have been taken on his magnetic phone holder, which does fool the accelerometer by a quarter turn.
 */
class Gravity(
    context: Context,
    private val onChange: (FloatArray) -> Unit,
) : SensorEventListener {
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val accel = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val g = FloatArray(3)
    private var samples = 0
    private var listening = false
    private var lifecycle: Lifecycle? = null
    private val follow = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> listen()
            Lifecycle.Event.ON_STOP -> quiet()
            else -> Unit
        }
    }

    /**
     * Reads while [owner]'s screen is in front, and not while the app is behind another or the screen is asleep. Up to
     * the first build of 1.0.2 the tilt was read for as long as the camera screen existed: on the user's phone,
     * 2026-11-14, Camera went on reading the accelerometer 50 times a second from behind the home screen.
     */
    fun start(owner: LifecycleOwner) {
        stop()
        // Adding the observer replays ON_START at once if the screen is already in front.
        lifecycle = owner.lifecycle.also { it.addObserver(follow) }
    }

    fun stop() {
        lifecycle?.removeObserver(follow)
        lifecycle = null
        quiet()
    }

    private fun listen() {
        val a = accel ?: return
        if (listening) return
        samples = 0
        listening = sensors?.registerListener(this, a, SensorManager.SENSOR_DELAY_UI) == true
    }

    private fun quiet() {
        if (!listening) return
        sensors?.unregisterListener(this)
        listening = false
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit

    override fun onSensorChanged(e: SensorEvent) = reading(e.values[0], e.values[1], e.values[2])

    /** One reading as the sensor gave it, in m/s². */
    internal fun reading(rx: Float, ry: Float, rz: Float) {
        val v = floatArrayOf(rx, ry, rz)
        // The first reading is taken as it is, so the camera knows the way at once; after that a knock barely counts.
        if (samples == 0) v.copyInto(g) else for (i in 0..2) g[i] += SMOOTH * (v[i] - g[i])
        samples++
        onChange(g.copyOf())
    }

    companion object {
        /** How much of each new reading goes in: about a fifth of a second to settle at the UI rate. */
        private const val SMOOTH = 0.3f

        /**
         * The angle the phone is turned, 0–359, by OrientationEventListener's own rule: 0 upright, 90 with its left
         * side at the top, 180 upside down, 270 with its right side at the top; −1 while it lies too flat to tell.
         */
        fun degrees(g: FloatArray): Int {
            val (x, y, z) = g
            if ((x * x + y * y) * 4 < z * z) return -1
            val a = Math.toDegrees(atan2(y.toDouble(), -x.toDouble())).roundToInt()
            return Math.floorMod(90 - a, 360)
        }
    }
}
