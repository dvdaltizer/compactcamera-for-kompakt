package app.kompakt.cameraplus

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowSensor

/**
 * The tilt is read only while Camera is on screen. On the user's phone, 2026-11-14, the first build of 1.0.2 went on
 * reading the accelerometer 50 times a second from behind the home screen, as 1.0.1's orientation listener had.
 */
@RunWith(RobolectricTestRunner::class)
class GravityFollowsTheScreenTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val sensors = shadowOf(context.getSystemService(SensorManager::class.java))

    private class Screen(state: Lifecycle.State) : LifecycleOwner {
        val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = state }
        override val lifecycle: Lifecycle get() = registry
    }

    @Before fun accelerometer() = sensors.addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))

    @Test fun readsOnlyWhileOnScreen() {
        val screen = Screen(Lifecycle.State.RESUMED)
        val gravity = Gravity(context) {}
        gravity.start(screen)
        assertTrue("on screen", sensors.hasListener(gravity))
        screen.registry.currentState = Lifecycle.State.CREATED // the home screen, or the screen asleep
        assertFalse("behind the home screen", sensors.hasListener(gravity))
        screen.registry.currentState = Lifecycle.State.RESUMED
        assertTrue("back on screen", sensors.hasListener(gravity))
    }

    @Test fun waitsForTheScreenToShow() {
        val screen = Screen(Lifecycle.State.CREATED)
        val gravity = Gravity(context) {}
        gravity.start(screen)
        assertFalse(sensors.hasListener(gravity))
        screen.registry.currentState = Lifecycle.State.STARTED
        assertTrue(sensors.hasListener(gravity))
    }

    @Test fun stoppedStaysStopped() {
        val screen = Screen(Lifecycle.State.RESUMED)
        val gravity = Gravity(context) {}
        gravity.start(screen)
        gravity.stop()
        assertFalse(sensors.hasListener(gravity))
        screen.registry.currentState = Lifecycle.State.CREATED
        screen.registry.currentState = Lifecycle.State.RESUMED
        assertFalse("a closed screen doesn't start it again", sensors.hasListener(gravity))
    }
}
