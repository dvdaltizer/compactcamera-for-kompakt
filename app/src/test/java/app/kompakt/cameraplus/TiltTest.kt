package app.kompakt.cameraplus

import org.junit.Assert.assertEquals
import org.junit.Test

class TiltTest {
    @Test fun snapsNearTheQuarters() {
        assertEquals(Tilt.Upright, Tilt.next(Tilt.LeftUp, 10))
        assertEquals(Tilt.Upright, Tilt.next(Tilt.LeftUp, 350))
        assertEquals(Tilt.LeftUp, Tilt.next(Tilt.Upright, 95))
        assertEquals(Tilt.RightUp, Tilt.next(Tilt.Upright, 265))
        assertEquals(Tilt.Upright, Tilt.next(Tilt.RightUp, 180))
    }

    @Test fun holdsNearTheEdges() {
        // Between the quarters nothing changes, so a phone held near 45° doesn't keep flipping.
        assertEquals(Tilt.Upright, Tilt.next(Tilt.Upright, 50))
        assertEquals(Tilt.LeftUp, Tilt.next(Tilt.LeftUp, 40))
        assertEquals(Tilt.RightUp, Tilt.next(Tilt.RightUp, 310))
    }

    @Test fun flatKeepsTheLastWay() = assertEquals(Tilt.LeftUp, Tilt.next(Tilt.LeftUp, -1))

    @Test fun controlsTurnAgainstThePhone() {
        assertEquals(-90f, Tilt.LeftUp.turn)
        assertEquals(90f, Tilt.RightUp.turn)
    }
}

/**
 * Readings are taken as the accelerometer gives them, in Android's terms, as 1.0.1 did through OrientationEventListener.
 * The first build of 1.0.2 turned them a quarter round for the Kompakt and, on the user's phone in the hand, got
 * upright, left side up and right side up all wrong (2026-11-14).
 */
class AccelerometerTiltTest {
    private fun degrees(x: Float, y: Float, z: Float) = Gravity.degrees(floatArrayOf(x, y, z))

    /** Android's OrientationEventListener, line for line, which 1.0.1 used and which was right on the phone. */
    private fun android(x: Float, y: Float, z: Float): Int {
        val ax = -x; val ay = -y; val az = -z
        if ((ax * ax + ay * ay) * 4 < az * az) return -1
        var o = 90 - Math.round(Math.atan2(-ay.toDouble(), ax.toDouble()) * 57.29577957855).toInt()
        while (o >= 360) o -= 360
        while (o < 0) o += 360
        return o
    }

    @Test fun uprightIsUpright() {
        assertEquals(Tilt.Upright, Tilt.next(Tilt.RightUp, degrees(0.2f, 9.6f, 0.3f)))
        assertEquals(Tilt.Upright, Tilt.next(Tilt.LeftUp, degrees(-0.2f, 9.6f, 0.3f)))
        // Leaning back, still upright.
        assertEquals(Tilt.Upright, Tilt.next(Tilt.LeftUp, degrees(0.0f, 6.2f, 7.6f)))
    }

    @Test fun leftSideUp() = assertEquals(Tilt.LeftUp, Tilt.next(Tilt.Upright, degrees(-9.3f, 0.3f, 0.1f)))

    @Test fun rightSideUp() = assertEquals(Tilt.RightUp, Tilt.next(Tilt.Upright, degrees(9.4f, -0.3f, 0.2f)))

    @Test fun lyingOnTheDeskKeepsTheWay() {
        // As the user's phone read lying on his desk, 2026-11-14.
        assertEquals(-1, degrees(0.09f, 0.09f, 9.54f))
        assertEquals(Tilt.LeftUp, Tilt.next(Tilt.LeftUp, degrees(0.09f, 0.09f, 9.54f)))
    }

    @Test fun turnsExactlyAsAndroidsOwnListener() {
        for (a in 0 until 360 step 3) for (lean in listOf(0.0, 0.5, 1.0)) {
            val r = Math.toRadians(a.toDouble())
            val x = (9.8 * kotlin.math.cos(lean) * kotlin.math.sin(r)).toFloat()
            val y = (9.8 * kotlin.math.cos(lean) * kotlin.math.cos(r)).toFloat()
            val z = (9.8 * kotlin.math.sin(lean)).toFloat()
            assertEquals("at $a°, leaning $lean", android(x, y, z), degrees(x, y, z))
        }
    }

    @Test fun theLevelIsAcrossTheScreenHeldUpright() {
        val up = app.kompakt.cameraplus.ui.Tilting.upAngle(0.2f, 9.6f, 0.3f)!!
        assertEquals(true, kotlin.math.abs(up) <= 2)
    }
}
