package app.kompakt.cameraplus

import android.view.KeyEvent
import androidx.activity.ComponentActivity

/**
 * An activity whose volume keys, either one, press the shutter while the camera is on screen. Everywhere else they set
 * the volume as usual.
 */
abstract class ShutterKeysActivity : ComponentActivity() {
    /** What a volume key does, set by the camera while it's shown. */
    var shutterKey: (() -> Unit)? = null

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val press = shutterKey
        if (press == null || (event.keyCode != KeyEvent.KEYCODE_VOLUME_UP && event.keyCode != KeyEvent.KEYCODE_VOLUME_DOWN))
            return super.dispatchKeyEvent(event)
        // Once for each press: a key held down repeats.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) press()
        return true
    }
}
