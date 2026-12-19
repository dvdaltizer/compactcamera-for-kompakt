package app.kompakt.cameraplus

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Security check-up 2026-11-12, OFF-4: wrong PINs make the Locked album wait longer each time, whatever the clock says. */
@RunWith(RobolectricTestRunner::class)
class LockedWaitTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private class Fake(var sinceBoot: Long = 5_000_000L, var now: Long = 1_800_000_000_000L, var boot: Int = 40) : Locked.Clock {
        override fun sinceBoot() = sinceBoot
        override fun now() = now
        override fun boot() = boot
        fun pass(ms: Long) { sinceBoot += ms; now += ms }
    }

    private val clock = Fake()
    private lateinit var real: Locked.Clock

    @Before fun setUp() {
        context.getSharedPreferences("locked", Context.MODE_PRIVATE).edit().clear().commit()
        real = Locked.clock
        Locked.clock = clock
        Locked.setPin("2468")
    }

    @After fun tearDown() {
        Locked.clock = real
        Locked.open.value = false
    }

    private fun wrong(times: Int) = repeat(times) { assertFalse(Locked.tryPin("1111")) }

    @Test fun fiveWrongWaitThirtySeconds() {
        wrong(4)
        assertEquals(0L, Locked.waitMs())
        wrong(1)
        assertEquals(30_000L, Locked.waitMs())
        assertFalse("even the right PIN waits", Locked.tryPin("2468"))
        clock.pass(30_000L)
        assertEquals(0L, Locked.waitMs())
        assertTrue(Locked.tryPin("2468"))
    }

    @Test fun eachRoundWaitsLonger() {
        val waits = (1..6).map { wrong(5); Locked.waitMs().also { clock.pass(it) } }
        assertEquals(listOf(30_000L, 60_000L, 300_000L, 900_000L, 3_600_000L, 3_600_000L), waits)
    }

    @Test fun settingTheClockForwardDoesNotEndIt() {
        wrong(5)
        clock.now += 24 * 3_600_000L
        assertEquals(30_000L, Locked.waitMs())
        assertFalse(Locked.tryPin("2468"))
    }

    @Test fun duringAWaitNoPinIsChecked() {
        wrong(5)
        wrong(5)
        assertEquals("tries while it waits aren't checked or counted", 30_000L, Locked.waitMs())
    }

    @Test fun aRestartGoesByTheTimeOfDayButNeverLonger() {
        wrong(5)
        clock.pass(30_000L)
        wrong(5)
        assertEquals(60_000L, Locked.waitMs())
        // Switched off for 20 s and on again: the clock since switching on starts from nothing.
        clock.boot++; clock.sinceBoot = 3_000L; clock.now += 20_000L
        assertEquals(40_000L, Locked.waitMs())
        clock.pass(10_000L)
        assertEquals(30_000L, Locked.waitMs())
        // With the time of day set back an hour, the wait is still no longer than it was.
        clock.boot++; clock.sinceBoot = 2_000L; clock.now -= 3_600_000L
        assertEquals(60_000L, Locked.waitMs())
    }

    @Test fun theRightPinStartsTheCountAgain() {
        wrong(4)
        assertTrue(Locked.tryPin("2468"))
        wrong(4)
        assertEquals("four after the right one don't make a wait", 0L, Locked.waitMs())
    }

    @Test fun aNewPinClearsTheWait() {
        wrong(5)
        Locked.setPin("1357")
        assertEquals(0L, Locked.waitMs())
        assertTrue(Locked.tryPin("1357"))
    }
}
