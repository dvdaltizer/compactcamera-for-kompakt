package app.kompakt.cameraplus

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import app.kompakt.cameraplus.ui.AboutScreen
import app.kompakt.cameraplus.ui.CameraScreen
import app.kompakt.cameraplus.ui.GalleryScreen
import app.kompakt.cameraplus.ui.Nav
import app.kompakt.cameraplus.ui.Screen
import app.kompakt.cameraplus.ui.SettingsScreen
import app.kompakt.cameraplus.ui.VideoScreen
import com.mudita.mmd.ThemeMMD

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // No status bar anywhere in the app, as on Mudita's Camera. Hiding it only on the camera made the whole
        // screen jump (and the E Ink panel flash) on the way to Settings and back.
        hideStatusBar()
        // Opened as the video camera (from another app or a shortcut), start in Video.
        if (intent?.action == android.provider.MediaStore.INTENT_ACTION_VIDEO_CAMERA) KameraPlusApp.prefs.setMode(Mode.Video)
        usbOpened(intent)
        setContent { ThemeMMD { App(remember { Nav() }) } }
    }

    // A camera or card reader plugged in (Android asked whether to open Kamera+ for it): straight to Import.
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        usbOpened(intent)
    }

    private fun usbOpened(intent: android.content.Intent?) {
        if (intent?.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED) openImport.value = true
    }

    // Photos and videos for the user's Immich server, if there's one: what's left to send, and old copies to delete.
    override fun onStart() {
        super.onStart()
        Immich.opened()
    }

    // The Locked album closes when Kamera+ goes to the background.
    override fun onStop() {
        super.onStop()
        Locked.open.value = false
        // Left while a shot was still shown: it's kept, so it's sent.
        Immich.release(null)
        // Location is read only while the camera is on screen (the camera also stops it itself).
        Where.stop(this)
    }

    // Again on return, since the permission prompt or another app can bring the bar back.
    override fun onResume() {
        super.onResume()
        hideStatusBar()
    }
}

fun ComponentActivity.hideStatusBar() = WindowCompat.getInsetsController(window, window.decorView).run {
    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    hide(WindowInsetsCompat.Type.statusBars())
}

/** Set when Kamera+ was opened for a plugged-in camera or card: the next screen is Import, over the Gallery. */
val openImport = androidx.compose.runtime.mutableStateOf(false)

@Composable
fun App(nav: Nav) {
    BackHandler(enabled = nav.stack.size > 1) { nav.back() }
    androidx.compose.runtime.LaunchedEffect(openImport.value) {
        if (openImport.value) {
            openImport.value = false
            if (nav.top != Screen.Import) { nav.stack.clear(); nav.stack += listOf(Screen.Camera, Screen.Gallery, Screen.Import) }
        }
    }
    Box(Modifier.fillMaxSize()) {
        when (nav.top) {
            Screen.Camera -> CameraScreen(nav)
            Screen.Gallery -> GalleryScreen(nav)
            Screen.Settings -> SettingsScreen(nav)
            Screen.Video -> VideoScreen(nav)
            Screen.Immich -> app.kompakt.cameraplus.ui.ImmichScreen(nav)
            Screen.About -> AboutScreen(nav)
            Screen.Coffee -> app.kompakt.cameraplus.ui.CoffeeScreen(nav)
            Screen.Import -> app.kompakt.cameraplus.ui.ImportScreen(nav)
            Screen.Albums -> app.kompakt.cameraplus.ui.AlbumsScreen(nav)
            Screen.Album -> GalleryScreen(nav, nav.album)
            Screen.Privacy -> app.kompakt.cameraplus.ui.DocScreen(app.kompakt.cameraplus.ui.Document.Privacy, nav)
            Screen.Terms -> app.kompakt.cameraplus.ui.DocScreen(app.kompakt.cameraplus.ui.Document.Terms, nav)
            Screen.Licences -> app.kompakt.cameraplus.ui.DocScreen(app.kompakt.cameraplus.ui.Document.Licences, nav)
        }
    }
}
