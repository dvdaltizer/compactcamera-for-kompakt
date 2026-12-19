package app.kompakt.cameraplus

import app.kompakt.cameraplus.ui.Tilting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LevelAndWordsTest {
    @Test fun uprightIsLevel() {
        assertEquals(0, Tilting.upAngle(0f, 9.8f, 0f))
        assertEquals(0, Tilting.offLevel(0))
    }

    @Test fun turningClockwiseTurnsTheHorizonBack() {
        // The phone's top leans right by 10°: its right side dips, so x reads negative.
        val a = Math.toRadians(10.0)
        val angle = Tilting.upAngle((-9.8 * Math.sin(a)).toFloat(), (9.8 * Math.cos(a)).toFloat(), 0f)!!
        assertEquals(-10, angle)
        assertEquals(-10, Tilting.offLevel(angle))
    }

    @Test fun sidewaysIsLevelToo() {
        assertEquals(0, Tilting.offLevel(Tilting.upAngle(-9.8f, 0f, 0f)!!))
        assertEquals(0, Tilting.offLevel(Tilting.upAngle(9.8f, 0f, 0f)!!))
        assertEquals(3, Tilting.offLevel(93))
        assertEquals(-2, Tilting.offLevel(-92))
    }

    @Test fun flatHasNoHorizon() { assertNull(Tilting.upAngle(0.3f, 0.2f, 9.8f)) }

    @Test fun aTremblingReadingKeepsItsDegree() {
        assertEquals(3, Tilting.shown(3, 3.6f))
        assertEquals(3, Tilting.shown(3, 2.3f))
        assertEquals(4, Tilting.shown(3, 3.9f))
        assertEquals(4, Tilting.shown(null, 3.6f))
        assertNull(Tilting.shown(3, null))
    }

    @Test fun shutterSpeeds() {
        assertEquals("1/17 s", Words.shutter(0.059999))
        assertEquals("1/1000 s", Words.shutter(0.001))
        assertEquals("0.4 s", Words.shutter(0.4))
        assertEquals("2 s", Words.shutter(2.0))
    }

    @Test fun durations() {
        assertEquals("0:07", Words.duration(7_000))
        assertEquals("2:15", Words.duration(135_000))
        assertEquals("1:02:03", Words.duration(3_723_000))
    }

    @Test fun videoPlace() { assertEquals("40.7128° N, 74.0060° W", Words.iso6709("+40.7128-074.0060/")) }

    @Test fun lensEquivalent() { assertEquals(24, Lens(3.3f, 2.8f, 4.71f, 3.49f).equivalentMm) }

    @Test fun rationals() { assertEquals("3300/1000", Exif.rational(3.3f)) }
}
