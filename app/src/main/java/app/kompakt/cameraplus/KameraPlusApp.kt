package app.kompakt.cameraplus

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class KameraPlusApp : Application(), androidx.camera.core.CameraXConfig.Provider {
    /**
     * Only the back camera. MuditaOS reports a front camera the Kompakt doesn't have, and CameraX otherwise
     * spends about six seconds retrying to find it every time the camera opens.
     */
    override fun getCameraXConfig(): androidx.camera.core.CameraXConfig =
        androidx.camera.core.CameraXConfig.Builder.fromConfig(androidx.camera.camera2.Camera2Config.defaultConfig())
            .setAvailableCamerasLimiter(androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA)
            .setMinimumLoggingLevel(android.util.Log.ERROR)
            .build()

    override fun onCreate() {
        super.onCreate()
        ctx = this
        val stored = getSharedPreferences("camera", Context.MODE_PRIVATE)
        // Location is off until it's turned on in Settings. Before 1.0.4 it was asked for at first start and on by
        // default: whoever allowed it then keeps it on.
        if (!stored.contains("location")) stored.edit().putBoolean("location", Where.allowed(this)).apply()
        prefs = Prefs(stored)
        // CameraX starts setting up now, while the window and the screen are still being made, so the camera opens sooner.
        androidx.camera.lifecycle.ProcessCameraProvider.getInstance(this)
        // Earlier versions kept a log of each Smooth recording (the phone's movement, no pictures or sound) in the app's
        // own folder. The released app keeps none, and clears any left behind.
        if (!BuildConfig.DEBUG) Thread {
            runCatching { getExternalFilesDir(null)?.resolve("steady")?.takeIf { it.exists() }?.deleteRecursively() }
        }.start()
        // Once: photos this app saved before 1.0.8 (imports dated by the card's file) take the date in their EXIF.
        if (!stored.getBoolean("redated", false)) scope.launch {
            runCatching { Shots.redateOwn() }.onSuccess { stored.edit().putBoolean("redated", true).apply() }
        }
    }

    companion object {
        lateinit var ctx: Context
            private set
        lateinit var prefs: Prefs
            private set
        /** Work that outlives a screen: a photo keeps saving while you open the Gallery. */
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    }
}

enum class Flash { Off, Auto, On }

enum class Mode { Photo, Video }

/**
 * The video sizes worth offering: the Kompakt records both at 30 frames a second. [title] and [detail] are the same in
 * every language; the screen adds the frame rate ("1920 × 1080 · 30 fps") in the phone's language.
 */
enum class VideoSize(val title: String, val detail: String) {
    FullHd("1080p", "1920 × 1080"),
    Hd("720p", "1280 × 720"),
}

/**
 * How video focuses and exposes when no tap has chosen a spot. The Kompakt's continuous video focus drifts and hunts
 * mid-clip (it took 4–5 s to settle in the user's clips), its small 3.3 mm f/2.8 lens keeps most of a scene sharp once
 * focused, and its exposure swung with whatever moved through the picture (a child on a swing), so the default sets both
 * for the middle as recording starts and holds them.
 */
enum class VideoFocus(@androidx.annotation.StringRes val title: Int, @androidx.annotation.StringRes val detail: Int) {
    Locked(R.string.settings_focus_locked, R.string.settings_focus_locked_detail),
    Continuous(R.string.settings_focus_continuous, R.string.settings_focus_continuous_detail),
}

/**
 * How video is steadied. The camera's own stabilization only takes out small, quick shake; Smooth is Kamera+'s own,
 * from the gyroscope, looking ahead along the clip, so footsteps and sway are steadied too (see Steady.kt).
 */
enum class Steadiness(@androidx.annotation.StringRes val title: Int, @androidx.annotation.StringRes val detail: Int) {
    Smooth(R.string.settings_steady_smooth, R.string.settings_steady_smooth_detail),
    Standard(R.string.settings_steady_standard, R.string.settings_steady_standard_detail),
    Off(R.string.settings_steady_off, R.string.settings_steady_off_detail),
}

/** The few things the app remembers. */
class Prefs(private val p: SharedPreferences) {
    private inline fun <reified E : Enum<E>> read(key: String, default: E): E =
        runCatching { enumValueOf<E>(p.getString(key, null) ?: "") }.getOrDefault(default)

    val flash = MutableStateFlow(read("flash", Flash.Off))
    fun setFlash(f: Flash) { flash.value = f; p.edit().putString("flash", f.name).apply() }

    val mode = MutableStateFlow(read("mode", Mode.Photo))
    fun setMode(m: Mode) { mode.value = m; p.edit().putString("mode", m.name).apply() }

    val videoFocus = MutableStateFlow(read("videoFocus", VideoFocus.Locked))
    fun setVideoFocus(v: VideoFocus) { videoFocus.value = v; p.edit().putString("videoFocus", v.name).apply() }

    val videoSize = MutableStateFlow(read("videoSize", VideoSize.FullHd))
    fun setVideoSize(v: VideoSize) { videoSize.value = v; p.edit().putString("videoSize", v.name).apply() }

    /** Where each photo and video was taken, written into it. On unless turned off (it also needs permission). */
    /** Whether Android has been asked for the microphone yet: once, at the first video. */
    val micAsked get() = p.getBoolean("micAsked", false)
    fun setMicAsked() { p.edit().putBoolean("micAsked", true).apply() }
    val location = MutableStateFlow(p.getBoolean("location", false))
    fun setLocation(on: Boolean) { location.value = on; p.edit().putBoolean("location", on).apply() }

    /** How video is steadied: Smooth unless chosen otherwise (or the old Stabilization switch was turned off). */
    val steady = MutableStateFlow(
        if (p.contains("steady")) read("steady", Steadiness.Smooth)
        else if (p.getBoolean("stabilize", true)) Steadiness.Smooth else Steadiness.Off
    )
    fun setSteady(s: Steadiness) { steady.value = s; p.edit().putString("steady", s.name).apply() }

    /**
     * With Smooth, pause the viewfinder while recording: redrawing the E Ink screen 30 times a second takes the phone's
     * time from the camera and the sound, so a busy scene can lose frames. Off unless chosen, as it's hard to film blind.
     */
    val pauseViewfinder = MutableStateFlow(p.getBoolean("pauseViewfinder", false))
    fun setPauseViewfinder(on: Boolean) { pauseViewfinder.value = on; p.edit().putBoolean("pauseViewfinder", on).apply() }

    /** Recognise QR codes in Photo and offer what to do with them, as iPhones do. */
    val qr = MutableStateFlow(p.getBoolean("qr", true))
    fun setQr(on: Boolean) { qr.value = on; p.edit().putBoolean("qr", on).apply() }

    /** Lines of thirds over the picture. */
    /** The countdown before a photo or a video starts: 0 (off), 3 or 10 seconds. */
    val timer = MutableStateFlow(p.getInt("timer", 0).takeIf { it in TIMERS } ?: 0)
    fun setTimer(s: Int) { timer.value = s; p.edit().putInt("timer", s).apply() }

    val grid = MutableStateFlow(p.getBoolean("grid", false))
    fun setGrid(on: Boolean) { grid.value = on; p.edit().putBoolean("grid", on).apply() }

    /** A level across the middle of the picture, from the phone's gravity sensor. */
    val level = MutableStateFlow(p.getBoolean("level", false))
    fun setLevel(on: Boolean) { level.value = on; p.edit().putBoolean("level", on).apply() }

    /** Show each photo or video once it's saved, with ✓ and the bin, as Mudita's Camera does; off goes straight back. */
    val review = MutableStateFlow(p.getBoolean("review", true))
    fun setReview(on: Boolean) { review.value = on; p.edit().putBoolean("review", on).apply() }
}

/** The timer key steps through these, in seconds (0 is off). */
val TIMERS = listOf(0, 3, 10)
