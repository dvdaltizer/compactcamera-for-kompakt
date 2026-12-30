package app.kompakt.cameraplus.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.util.Range
import android.view.MotionEvent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.camera.camera2.interop.Camera2CameraInfo
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.camera2.interop.ExperimentalCamera2Interop
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.FileDescriptorOutputOptions
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.draw.alpha
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import app.kompakt.cameraplus.Immich
import app.kompakt.cameraplus.KameraPlusApp
import app.kompakt.cameraplus.CaptureActivity
import app.kompakt.cameraplus.Facts
import app.kompakt.cameraplus.Flash
import app.kompakt.cameraplus.Gravity
import app.kompakt.cameraplus.Lens
import app.kompakt.cameraplus.Mode
import app.kompakt.cameraplus.QrCode
import app.kompakt.cameraplus.QrScanner
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Request
import app.kompakt.cameraplus.Shots
import app.kompakt.cameraplus.Steadiness
import app.kompakt.cameraplus.Steady
import app.kompakt.cameraplus.SteadyLens
import app.kompakt.cameraplus.Thumbs
import app.kompakt.cameraplus.Tilt
import app.kompakt.cameraplus.VideoFocus
import app.kompakt.cameraplus.VideoSize
import app.kompakt.cameraplus.Where
import app.kompakt.cameraplus.Words
import com.mudita.mmd.components.text.TextMMD
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import app.kompakt.cameraplus.TIMERS
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

private fun granted(context: android.content.Context, permission: String) =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED

/**
 * The camera, laid out like Mudita's: the picture to the edges with no status bar, and under it Gallery, the
 * shutter and the flash. Above the picture, Photo and Video and the settings. With a [request] from another
 * app it takes one photo or video, shows it with ✓ to hand it over, and calls [done].
 */
@Composable
fun CameraScreen(nav: Nav?, request: Request? = null, done: (CaptureActivity.Result?) -> Unit = {}) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    // First run asks only for the camera. The microphone is asked at the first video, and the location when Location is
    // turned on in Settings, each when it's clear what it's for.
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = granted(context, Manifest.permission.CAMERA)
    }
    val all = arrayOf(Manifest.permission.CAMERA)
    LaunchedEffect(Unit) { if (!allowed) ask.launch(all) }
    if (!allowed) {
        BackHandler(request != null) { done(null) }
        Column(Modifier.fillMaxSize().background(Color.White)) {
            Header("CompactCamera", onBack = if (request != null) ({ done(null) }) else null) {
                if (nav != null) TopIcon(Glyph.Sliders, stringResource(R.string.camera_settings)) { nav.open(Screen.Settings) }
            }
            Centred(Glyph.Camera, stringResource(R.string.camera_off_title), stringResource(R.string.camera_off_line)) {
                SheetButton(stringResource(R.string.camera_allow), filled = true) { ask.launch(all) }
            }
        }
        return
    }
    Camera(nav, request, done)
}

/** For tests: a QR code already in view, and whether its sheet is open. */
internal var qrOverride: QrCode? = null
internal var qrSheetOverride = false

/** For tests: hold the phone this way instead of asking the sensor. */
internal var tiltOverride: Tilt? = null

/** For the layout shots: the screen as just after a tap there (the lock's square and pill). */
internal var lockOverride: Offset? = null

/** Remembers what the camera reported for the last still photo (its exposure, ISO and so on). */
private class StillFacts : CameraCaptureSession.CaptureCallback() {
    @Volatile var last: Facts? = null
    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
        if (request.get(CaptureRequest.CONTROL_CAPTURE_INTENT) != CaptureRequest.CONTROL_CAPTURE_INTENT_STILL_CAPTURE) return
        last = Facts(
            exposureNs = result.get(CaptureResult.SENSOR_EXPOSURE_TIME),
            iso = result.get(CaptureResult.SENSOR_SENSITIVITY),
            aperture = result.get(CaptureResult.LENS_APERTURE),
            focalMm = result.get(CaptureResult.LENS_FOCAL_LENGTH),
            flashFired = result.get(CaptureResult.FLASH_STATE)?.let { it == CaptureResult.FLASH_STATE_FIRED },
        )
    }
}

/**
 * The exposure time and ISO the camera chose for its latest frame, while filming (from the viewfinder's stream and the
 * video's), passing each result on to [then] too (Smooth's frame facts share the video's one callback).
 */
private class LiveExposure(private val then: CameraCaptureSession.CaptureCallback? = null) : CameraCaptureSession.CaptureCallback() {
    @Volatile var exposureNs: Long? = null
    @Volatile var iso: Int? = null
    @Volatile private var frames = 0
    @Volatile private var flowing: (() -> Unit)? = null
    /** Calls [then] once, when the stream has sent a third of a second of frames from now: it's really running. */
    fun watch(then: () -> Unit) { frames = 0; flowing = then }
    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
        result.get(CaptureResult.SENSOR_EXPOSURE_TIME)?.let { exposureNs = it }
        result.get(CaptureResult.SENSOR_SENSITIVITY)?.let { iso = it }
        if (++frames == 10) flowing?.let { flowing = null; it() }
        then?.onCaptureCompleted(session, request, result)
    }
}

/** The slowest shutter for video, 1/60 s: slower smears every step when walking indoors. */
private const val SLOWEST_VIDEO_NS = 16_666_667L

/** The lens and sensor facts Smooth's geometry needs, from the camera (the Kompakt's where it doesn't say). */
@OptIn(ExperimentalCamera2Interop::class)
private fun steadyLens(info: androidx.camera.core.CameraInfo): SteadyLens = runCatching {
    val c = Camera2CameraInfo.from(info)
    val d = SteadyLens()
    val active = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_ACTIVE_ARRAY_SIZE)
    SteadyLens(
        focalMm = c.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull()?.toDouble() ?: d.focalMm,
        sensorWidthMm = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)?.width?.toDouble() ?: d.sensorWidthMm,
        pixelWidth = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PIXEL_ARRAY_SIZE)?.width ?: d.pixelWidth,
        activeWidth = active?.width() ?: d.activeWidth,
        activeHeight = active?.height() ?: d.activeHeight,
        orientation = c.getCameraCharacteristic(CameraCharacteristics.SENSOR_ORIENTATION) ?: d.orientation,
    )
}.getOrDefault(SteadyLens())

@OptIn(ExperimentalCamera2Interop::class)
private fun lensOf(camera: Camera): Lens? = runCatching {
    val info = Camera2CameraInfo.from(camera.cameraInfo)
    val focal = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_FOCAL_LENGTHS)?.firstOrNull() ?: return null
    val aperture = info.getCameraCharacteristic(CameraCharacteristics.LENS_INFO_AVAILABLE_APERTURES)?.firstOrNull() ?: 0f
    val sensor = info.getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_PHYSICAL_SIZE)
    Lens(focal, aperture, sensor?.width ?: 0f, sensor?.height ?: 0f)
}.getOrNull()

@OptIn(ExperimentalCamera2Interop::class)
@SuppressLint("ClickableViewAccessibility", "MissingPermission")
@Composable
private fun Camera(nav: Nav?, request: Request?, done: (CaptureActivity.Result?) -> Unit) {
    val context = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val density = LocalDensity.current
    val savedMode by KameraPlusApp.prefs.mode.collectAsState()
    val mode = when (request) { is Request.Photo -> Mode.Photo; is Request.Video -> Mode.Video; null -> savedMode }
    val flash by KameraPlusApp.prefs.flash.collectAsState()
    val videoSize by KameraPlusApp.prefs.videoSize.collectAsState()
    val grid by KameraPlusApp.prefs.grid.collectAsState()
    val level by KameraPlusApp.prefs.level.collectAsState()
    val reviewOn by KameraPlusApp.prefs.review.collectAsState()
    val locationOn by KameraPlusApp.prefs.location.collectAsState()
    val steadiness by KameraPlusApp.prefs.steady.collectAsState()
    val pauseViewfinder by KameraPlusApp.prefs.pauseViewfinder.collectAsState()
    // The status pill's words, read here: they're set from callbacks and coroutines, which can't look them up.
    val saySmoothUnavailable = stringResource(R.string.camera_smooth_unavailable)
    val sayCouldNotStart = stringResource(R.string.camera_could_not_start)
    val sayPhotoSaved = stringResource(R.string.camera_photo_saved)
    val sayPhotoNotSaved = stringResource(R.string.camera_photo_not_saved)
    val sayPhotoNotTaken = stringResource(R.string.camera_photo_not_taken)
    val sayGettingReady = stringResource(R.string.camera_getting_ready)
    val sayVideoNotSaved = stringResource(R.string.camera_video_not_saved)
    val sayVideoSaved = stringResource(R.string.camera_video_saved)
    val sayFocusing = stringResource(R.string.camera_focusing)
    val sayNotReady = stringResource(R.string.camera_not_ready)
    val sayNotHandedOver = stringResource(R.string.camera_not_handed_over)

    var camera by remember { mutableStateOf<Camera?>(null) }
    var ready by remember { mutableStateOf(false) }
    // Video can start only once the camera is really streaming and the recorder's side is set up, which on the Kompakt
    // (with Smooth especially) comes a few seconds after the camera says it's open. A recording started before that
    // was lost. videoReady waits for the viewfinder's frames, a second more to settle, and with Smooth for its
    // connection to the recorder; never more than 8 s in all.
    var videoFlowing by remember { mutableStateOf(false) }
    var videoReady by remember { mutableStateOf(false) }
    // The camera couldn't be set up at all (said once, when it happens).
    var broken by remember { mutableStateOf(false) }
    val canRecord = ready && videoReady
    // The shutter pressed before the camera was ready: the photo is taken, or the recording started, as soon as it is.
    var shotWaiting by remember { mutableStateOf(false) }
    var recordWaiting by remember { mutableStateOf(false) }
    // A recording that failed before it saved anything is started again once, by itself.
    var retried by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    // The first video asks for the microphone (for its sound), then records, with sound or without.
    var micAnswered by remember { mutableIntStateOf(0) }
    val askMic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { micAnswered++ }
    // The self-timer (the key at the top left): 0, 3 or 10 seconds, and the seconds left while it counts down.
    val timer by KameraPlusApp.prefs.timer.collectAsState()
    var countdown by remember { mutableIntStateOf(0) }
    val countScope = androidx.compose.runtime.rememberCoroutineScope()
    val countJob = remember { arrayOfNulls<kotlinx.coroutines.Job>(1) }
    var torch by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var seconds by remember { mutableLongStateOf(0L) }
    // The lock: a tap (or starting to record) sets focus and exposure for a spot and holds both until LOCKED is tapped.
    // focusAt is where its square is drawn; lockSpot where the camera was asked to look, in the view's own terms.
    var focusAt by remember { mutableStateOf(lockOverride) }
    var focusLocked by remember(mode) { mutableStateOf(lockOverride != null) }
    // Exposure is held once it has settled on the spot, a moment after focus.
    var exposureHeld by remember(mode) { mutableStateOf(lockOverride != null) }
    var lockSpot by remember(mode) { mutableStateOf<Offset?>(null) }
    // Whether the lock came from a tap (kept between clips) rather than from starting to record (let go after it).
    var lockedByTap by remember(mode) { mutableStateOf(lockOverride != null) }
    // Each lock is numbered, so one still settling when a newer tap comes is ignored.
    val lockCount = remember { IntArray(1) }
    // Video's held exposure when the camera chose slower than 1/60 s: 1/60 s with the ISO raised to match, set by hand.
    var manual by remember(mode) { mutableStateOf<Pair<Long, Int>?>(null) }
    val live = remember { LiveExposure() }
    var videoLive by remember { mutableStateOf<LiveExposure?>(null) }
    var maxIso by remember { mutableIntStateOf(2400) }
    // The viewfinder's levels for E Ink (see Viewfinder), smoothed so the panel isn't redrawn for every flicker.
    var levels by remember(mode) { mutableStateOf(Viewfinder.fixed) }
    // The photo or video just taken, shown with ✓ and the bin (always for a request, else when Settings say so).
    var review by remember { mutableStateOf<Review?>(null) }
    // The bin under it asks first, as the Gallery does: on E Ink a late redraw makes it easy to tap by mistake.
    var askDelete by remember { mutableStateOf(false) }
    LaunchedEffect(review) { askDelete = false }

    val view = remember {
        PreviewView(context).apply {
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
            scaleType = PreviewView.ScaleType.FILL_CENTER
            setBackgroundColor(android.graphics.Color.WHITE)
            Viewfinder.follow(this)
        }
    }
    val facts = remember { StillFacts() }
    // The sensor's full 8 MP (3264 × 2448), as the camera's own JPEG: it's saved as it comes, never re-encoded.
    val capture = remember {
        val builder = ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            // The light held on while the photo is taken: about 2 s with the flash, where the flash's own metering
            // sequence took 7 s on the Kompakt.
            .setFlashType(ImageCapture.FLASH_TYPE_USE_TORCH_AS_FLASH)
            .setJpegQuality(95)
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY).build())
        Camera2Interop.Extender(builder).setSessionCaptureCallback(facts)
        builder.build()
    }
    val recorder = remember(videoSize) {
        val quality = if (videoSize == VideoSize.FullHd) Quality.FHD else Quality.HD
        Recorder.Builder().setQualitySelector(QualitySelector.from(quality, FallbackStrategy.lowerQualityOrHigherThan(Quality.HD))).build()
    }
    // QR codes, read from small frames beside the photo stream: the code in view (kept 3 s after it's last seen, so
    // the pill doesn't flicker), and whether its sheet is open.
    var qr by remember { mutableStateOf(qrOverride) }
    var qrOpen by remember { mutableStateOf(qrOverride != null && qrSheetOverride) }
    val qrSeen = remember { longArrayOf(0L) }
    val qrThread = remember { java.util.concurrent.Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { qrThread.shutdown() } }
    val analysis = remember {
        ImageAnalysis.Builder()
            .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(android.util.Size(640, 480),
                ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)).build())
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build().also { a ->
                val main = ContextCompat.getMainExecutor(context)
                val scanner = QrScanner { text ->
                    main.execute {
                        qrSeen[0] = android.os.SystemClock.elapsedRealtime()
                        if (qr?.raw != text.trim() && !qrOpen) qr = QrCode.parse(text)
                    }
                }
                var measured = 0L
                a.setAnalyzer(qrThread) { image ->
                    image.use {
                        val now = android.os.SystemClock.elapsedRealtime()
                        if (now - measured >= 400) {
                            measured = now
                            val l = Viewfinder.measure(it)
                            main.execute {
                                // Not while a saved photo covers the viewfinder: nobody would see it, and it redraws.
                                if (review != null) return@execute
                                // Eased toward the scene, and only redrawn for a real change.
                                val next = Viewfinder.Levels((levels.low * 3 + l.low) / 4, (levels.high * 3 + l.high) / 4)
                                if (kotlin.math.abs(next.low - levels.low) > 3 || kotlin.math.abs(next.high - levels.high) > 3) levels = next
                            }
                        }
                        if (KameraPlusApp.prefs.qr.value && request == null) scanner.scan(it)
                    }
                }
            }
    }
    LaunchedEffect(qr) {
        while (qr != null) {
            delay(500)
            if (!qrOpen && qrOverride == null && android.os.SystemClock.elapsedRealtime() - qrSeen[0] > 3000) qr = null
        }
    }
    // Made when the camera opens, once it's known whether it can stabilize.
    var video by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    // Smooth's stabilizer while Video uses it, and whether it couldn't start (then the camera's own steadies video).
    var steady by remember { mutableStateOf<Steady?>(null) }
    var smoothFailed by remember { mutableStateOf(false) }
    // The viewfinder's stream, paused while Smooth records: redrawing the E Ink panel 30 times a second takes the
    // phone's time from the camera, the GPU and the sound. Smooth's small pictures stand in for it a few times a second,
    // unless the viewfinder is to pause altogether (blind; Settings → Video → Pause viewfinder).
    var viewfinder by remember { mutableStateOf<Preview?>(null) }
    var paused by remember { mutableStateOf(false) }
    var blind by remember { mutableStateOf(false) }
    var picture by remember { mutableStateOf<ImageBitmap?>(null) }
    val pictureGrey = remember(levels) {
        androidx.compose.ui.graphics.ColorFilter.colorMatrix(androidx.compose.ui.graphics.ColorMatrix(Viewfinder.matrix(levels).array))
    }

    // Which way the phone is held, so sideways photos and videos save as landscape.
    var tilt by remember { mutableStateOf(tiltOverride ?: Tilt.Upright) }
    DisposableEffect(context, owner) {
        if (tiltOverride != null) return@DisposableEffect onDispose {}
        // The accelerometer as it comes, by OrientationEventListener's own sum, and only while Camera is on screen
        // (see Gravity).
        val gravity = Gravity(context) { g ->
            val next = Tilt.next(tilt, Gravity.degrees(g))
            if (next != tilt) tilt = next
        }
        gravity.start(owner)
        onDispose { gravity.stop() }
    }
    LaunchedEffect(tilt) {
        capture.targetRotation = tilt.surfaceRotation
        if (recording == null) video?.targetRotation = tilt.surfaceRotation
    }
    LaunchedEffect(flash) {
        capture.flashMode = when (flash) {
            Flash.Off -> ImageCapture.FLASH_MODE_OFF
            Flash.Auto -> ImageCapture.FLASH_MODE_AUTO
            Flash.On -> ImageCapture.FLASH_MODE_ON
        }
    }
    LaunchedEffect(camera, torch, mode) { camera?.cameraControl?.enableTorch(torch && mode == Mode.Video) }

    // Location only while the camera is on screen: stopped as soon as the app leaves the screen (onStop), started again
    // when it's back.
    DisposableEffect(locationOn, owner) {
        val watch = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_START -> if (locationOn) Where.start(context)
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> Where.stop(context)
                else -> {}
            }
        }
        if (locationOn && owner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) Where.start(context)
        owner.lifecycle.addObserver(watch)
        onDispose { owner.lifecycle.removeObserver(watch); Where.stop(context) }
    }

    DisposableEffect(owner, mode, recorder, steadiness, smoothFailed) {
        ready = false
        videoFlowing = false
        broken = false
        var disposed = false
        var stabilizer: Steady? = null
        val main = ContextCompat.getMainExecutor(context)
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (disposed) return@addListener
            runCatching {
                val provider = future.get()
                val info = provider.availableCameraInfos.firstOrNull()
                // Smooth: Kamera+'s own stabilization on the video stream, fed each frame's exposure and readout time.
                // Not for another app's video with a length or size limit: the recorder stops that by itself, without
                // telling Smooth first (see Steady's stopping).
                val limited = (request as? Request.Video)?.let { it.limitMs > 0 || it.limitBytes > 0 } == true
                stabilizer = if (mode == Mode.Video && steadiness == Steadiness.Smooth && !smoothFailed && !limited &&
                    android.os.Build.VERSION.SDK_INT >= 31)
                    runCatching { Steady(context).also { s -> info?.let { s.lens = steadyLens(it) } } }.getOrNull() else null
                // Both fill the screen: photos in 4:3, video in 16:9 with a sliver of its top and bottom cut off the screen
                // (still recorded), rather than white bars at the sides.
                val previewBuilder = Preview.Builder().setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(
                    if (mode == Mode.Video) androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_16_9_FALLBACK_AUTO_STRATEGY
                    else androidx.camera.core.resolutionselector.AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build())
                if (mode == Mode.Video) {
                    Camera2Interop.Extender(previewBuilder).setSessionCaptureCallback(live)
                    // The viewfinder's frames say when the camera is really streaming (the video's own stream runs only
                    // while recording).
                    live.watch { main.execute { if (!disposed) videoFlowing = true } }
                }
                maxIso = info?.let { runCatching { Camera2CameraInfo.from(it).getCameraCharacteristic(CameraCharacteristics.SENSOR_INFO_SENSITIVITY_RANGE)?.upper }.getOrNull() } ?: 2400
                val preview = previewBuilder.build().also { it.setSurfaceProvider(view.surfaceProvider) }
                viewfinder = preview
                paused = false
                view.scaleType = PreviewView.ScaleType.FILL_CENTER
                provider.unbindAll()
                // 30 frames a second, the most the Kompakt's camera does. Standard is the camera's own electronic
                // stabilization, which also stands in for Smooth if that can't start.
                val canStabilize = info?.let { runCatching { Recorder.getVideoCapabilities(it).isStabilizationSupported }.getOrNull() } ?: false
                Shots.stabilizes.value = canStabilize
                val cameraSteadies = canStabilize && (steadiness == Steadiness.Standard || (steadiness == Steadiness.Smooth && stabilizer == null))
                val videoBuilder = VideoCapture.Builder(recorder).setTargetFrameRate(Range(30, 30))
                    .setVideoStabilizationEnabled(cameraSteadies)
                // Smooth's frame facts (exposure and readout time) come from the video's own stream: the viewfinder's
                // pauses while Smooth records.
                Camera2Interop.Extender(videoBuilder).setSessionCaptureCallback(LiveExposure(stabilizer?.facts).also { videoLive = it })
                val made = videoBuilder.build().also { it.targetRotation = tilt.surfaceRotation }
                video = made
                // Photo and video each get the camera to themselves: the Kompakt can't give full-size photos while
                // it's also set up to record.
                // In Photo, the QR reader rides along on a small third stream, which the Kompakt allows beside full-size
                // photos; if it ever won't, the camera opens without it.
                val bound = when {
                    mode == Mode.Video && stabilizer != null -> {
                        val s = stabilizer!!
                        s.onError = { main.execute { if (!disposed) { smoothFailed = true; status = saySmoothUnavailable } } }
                        runCatching {
                            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA,
                                UseCaseGroup.Builder().addUseCase(preview).addUseCase(made).addEffect(s.effect).build())
                        }.getOrElse {
                            // Then the camera's own stabilization, on the next pass.
                            s.release()
                            stabilizer = null
                            provider.unbindAll()
                            main.execute { if (!disposed) smoothFailed = true }
                            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, made)
                        }
                    }
                    mode == Mode.Video -> provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, made)
                    // The small frames also measure the viewfinder's levels, so they're on even without QR scanning.
                    else -> runCatching {
                        provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture, analysis)
                    }.getOrElse {
                        provider.unbindAll()
                        provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, capture)
                    }
                }
                camera = bound
                Shots.lens = lensOf(bound)
                steady = stabilizer
                // Smooth records the middle of the picture (it needs room around it to steady it): the preview is
                // zoomed to match, so what's framed is what's recorded.
                val zoom = if (stabilizer != null) Steady.ZOOM else 1f
                view.scaleX = zoom
                view.scaleY = zoom
                // The shutter works once the camera is really running (it can take a few seconds).
                bound.cameraInfo.cameraState.observe(owner) { ready = it.type == androidx.camera.core.CameraState.Type.OPEN }
            }.onFailure { android.util.Log.w("CompactCamera", "The camera couldn't start", it); broken = true; status = sayCouldNotStart }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            // Mid-recording, the frames Smooth still holds go to the recording before the camera closes.
            if (recording != null) stabilizer?.stopping(now = true)
            recording?.stop()
            recording = null
            runCatching { future.get().unbindAll() }
            stabilizer?.release()
            steady = null
            picture = null
            view.scaleX = 1f
            view.scaleY = 1f
        }
    }

    // "Photo saved" and the like stay two seconds: one redraw to show, one to clear.
    LaunchedEffect(status, review, recordWaiting) { if (status != null && recording == null && review == null && !recordWaiting) { delay(2000); status = null } }
    // Smooth's last picture stays until the live viewfinder is back (the camera restarts its stream).
    LaunchedEffect(paused, picture) { if (!paused && picture != null) { delay(1200); picture = null } }
    // Under "PHOTO SAVED" the saved photo covers the viewfinder, which kept streaming behind it (about 30 redraws a
    // second on the emulator for a picture nobody sees). Its stream stops while the review shows and comes back after.
    var heldForReview by remember { mutableStateOf(false) }
    LaunchedEffect(review != null, viewfinder) {
        val v = viewfinder ?: return@LaunchedEffect
        if (review != null && !paused) { v.setSurfaceProvider(null); heldForReview = true }
        else if (review == null && heldForReview) { heldForReview = false; if (!paused) v.setSurfaceProvider(view.surfaceProvider) }
    }
    LaunchedEffect(focusAt, focusLocked) { if (focusAt != null && !focusLocked) { delay(1500); focusAt = null } }
    // Video: the gentler continuous focus that films use, unless a tap has locked it; and plain auto exposure, as the
    // photo flash setting otherwise carries over into video as "always flash".
    // Until a tap chooses a spot, focus and exposure follow faces (the camera's face priority), so people come out
    // right even when the E Ink viewfinder is hard to judge.
    LaunchedEffect(camera, mode, focusLocked, exposureHeld, manual) {
        val cam = camera ?: return@LaunchedEffect
        androidx.camera.camera2.interop.Camera2CameraControl.from(cam.cameraControl)
            .setCaptureRequestOptions(cameraOptions(mode, locked = focusLocked, held = exposureHeld, manual = manual))
    }
    // No exposure compensation: a tap meters the spot and holds that.
    LaunchedEffect(camera) { camera?.cameraControl?.setExposureCompensationIndex(0) }
    // The viewfinder for E Ink follows the scene, in Photo and Video alike. Applied again once the preview's view exists.
    LaunchedEffect(levels, mode, ready) { Viewfinder.apply(view, levels) }
    // Video has no small analysis frames to measure, so its levels come from the viewfinder's own picture, a few times
    // a second, read small. Only redrawn for a real change, as in Photo.
    LaunchedEffect(mode, ready, review != null, paused) {
        if (mode != Mode.Video || !ready || review != null || paused) return@LaunchedEffect
        while (true) {
            delay(400)
            val tv = (0 until view.childCount).firstNotNullOfOrNull { view.getChildAt(it) as? android.view.TextureView } ?: continue
            val small = runCatching { tv.getBitmap(90, 160) }.getOrNull() ?: continue
            val l = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { Viewfinder.measure(small).also { small.recycle() } }
            val next = Viewfinder.Levels((levels.low * 3 + l.low) / 4, (levels.high * 3 + l.high) / 4)
            if (kotlin.math.abs(next.low - levels.low) > 3 || kotlin.math.abs(next.high - levels.high) > 3) levels = next
        }
    }
    // Keep the screen on while recording.
    DisposableEffect(recording) {
        view.keepScreenOn = recording != null
        onDispose { view.keepScreenOn = false }
    }

    /**
     * Focus and exposure set for a spot ([x], [y] in the view's terms) and held: the camera's continuous focus and face
     * priority are lifted, it focuses and meters there, and once that has settled (0.6 s at least, so exposure has caught
     * up; 1.5 s at most) exposure is locked as well. Then [then].
     */
    fun lock(x: Float, y: Float, then: () -> Unit = {}) {
        val cam = camera ?: return then()
        val mine = ++lockCount[0]
        focusLocked = true
        exposureHeld = false
        manual = null
        lockSpot = Offset(x, y)
        val action = FocusMeteringAction.Builder(view.meteringPointFactory.createPoint(x, y),
            FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE).disableAutoCancel().build()
        val main = ContextCompat.getMainExecutor(context)
        val later = android.os.Handler(android.os.Looper.getMainLooper())
        val began = android.os.SystemClock.elapsedRealtime()
        val control = androidx.camera.camera2.interop.Camera2CameraControl.from(cam.cameraControl)
        var went = false
        val hold = {
            if (!went) {
                went = true
                // Held before [then], so a recording starts with its exposure already locked.
                if (mine == lockCount[0] && focusLocked) {
                    exposureHeld = true
                    // Video held slower than 1/60 s: 1/60 s instead, with the ISO raised by as much, but only when the ISO
                    // can make all of it up. In a dim room it can't (it's already near the top), and 1/60 s would make
                    // the video darker than the camera's own choice, so that's kept as it is.
                    if (mode == Mode.Video) {
                        val from = if (paused) videoLive else live
                        val e = from?.exposureNs ?: live.exposureNs
                        val iso = from?.iso ?: live.iso
                        if (e != null && iso != null) {
                            val needed = (iso.toDouble() * e / SLOWEST_VIDEO_NS).roundToInt()
                            if (e > SLOWEST_VIDEO_NS && needed <= maxIso) manual = SLOWEST_VIDEO_NS to needed
                            android.util.Log.i("CompactCamera", "Video exposure held: ${e / 1000} µs at ISO $iso" +
                                (manual?.let { ", set to ${it.first / 1000} µs at ISO ${it.second}" } ?: ", kept"))
                        }
                    }
                    control.setCaptureRequestOptions(cameraOptions(mode, locked = true, held = true, manual = manual)).addListener({ then() }, main)
                } else then()
            }
        }
        // Lift the continuous-focus and face overrides first, or they would win over the lock.
        control.setCaptureRequestOptions(cameraOptions(mode, locked = true, held = false))
            .addListener({
                cam.cameraControl.startFocusAndMetering(action).addListener({
                    later.postDelayed({ hold() }, maxOf(0L, 600 - (android.os.SystemClock.elapsedRealtime() - began)))
                }, main)
            }, main)
        later.postDelayed({ hold() }, 1500)
    }

    // A tap anywhere on the picture locks focus and exposure there (a new tap moves the lock), in Photo and Video alike.
    fun tapped(x: Float, y: Float, shown: Offset = Offset(x, y)) {
        if (camera == null) return
        focusAt = shown
        lockedByTap = true
        lock(x, y)
    }

    // LOCKED ✕: back to automatic focus and exposure.
    fun unlock() {
        lockCount[0]++
        camera?.cameraControl?.cancelFocusAndMetering()
        focusLocked = false
        exposureHeld = false
        manual = null
        lockedByTap = false
        lockSpot = null
        focusAt = null
    }

    fun shoot() {
        if (busy || !ready) return
        busy = true
        val taken = System.currentTimeMillis()
        val where = Where.now()
        val file = Shots.scratch()
        facts.last = null
        // The flash needs exposure free to meet it: a held exposure is let go for the shot and taken again after.
        val relock = if (exposureHeld && flash != Flash.Off) lockSpot else null
        val again = { relock?.let { if (focusLocked) lock(it.x, it.y) } }
        val main = ContextCompat.getMainExecutor(context)
        val take = { capture.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), main,
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    busy = false
                    again()
                    KameraPlusApp.scope.launch {
                        runCatching {
                            Shots.finish(file, taken, where, facts.last)
                            if (request != null) review = Review(file, taken, video = false, uri = null)
                            else {
                                val uri = Shots.keepPhoto(file, taken)
                                Immich.add(uri, video = false, taken = taken, held = reviewOn)
                                if (reviewOn) review = Review(null, taken, video = false, uri = uri)
                                status = sayPhotoSaved
                            }
                        }.onFailure { file.delete(); status = sayPhotoNotSaved }
                    }
                }
                override fun onError(e: ImageCaptureException) { file.delete(); status = sayPhotoNotTaken; busy = false; again() }
            }) }
        val cam = camera
        if (relock != null && cam != null) {
            exposureHeld = false
            androidx.camera.camera2.interop.Camera2CameraControl.from(cam.cameraControl)
                .setCaptureRequestOptions(cameraOptions(mode, locked = true, held = false)).addListener({ take() }, main)
        } else take()
    }

    LaunchedEffect(ready, shotWaiting) { if (ready && shotWaiting) { shotWaiting = false; if (mode == Mode.Photo) shoot() } }
    LaunchedEffect(ready, videoFlowing, steady, mode) {
        if (app.kompakt.cameraplus.BuildConfig.DEBUG) android.util.Log.d("CompactCamera", "video: ready=$ready flowing=$videoFlowing smooth=${steady != null} connected=${steady?.connected}")
        videoReady = false
        if (mode != Mode.Video || !ready) return@LaunchedEffect
        val opened = android.os.SystemClock.elapsedRealtime()
        var flowingAt: Long? = null
        while (true) {
            val now = android.os.SystemClock.elapsedRealtime()
            if (videoFlowing && flowingAt == null) flowingAt = now
            val settled = flowingAt != null && now - flowingAt >= 1000 && steady?.connected != false
            if (settled || now - opened >= 8000) break
            delay(100)
        }
        videoReady = true
        if (app.kompakt.cameraplus.BuildConfig.DEBUG) android.util.Log.d("CompactCamera", "video: can record (flowing=$videoFlowing connected=${steady?.connected})")
    }
    LaunchedEffect(mode) { recordWaiting = false; retried = false }

    fun begin() {
        if (recording != null) return
        val video = video ?: return
        val taken = System.currentTimeMillis()
        val req = request as? Request.Video
        // A request with somewhere to put the video gets it there; otherwise it goes to DCIM/Camera.
        val pfd: ParcelFileDescriptor? = req?.output?.let { runCatching { context.contentResolver.openFileDescriptor(it, "rw") }.getOrNull() }
        val pending = if (pfd != null) {
            recorder.prepareRecording(context, FileDescriptorOutputOptions.Builder(pfd).apply {
                Where.now()?.let { setLocation(it) }
                if (req.limitMs > 0) setDurationLimitMillis(req.limitMs)
                if (req.limitBytes > 0) setFileSizeLimit(req.limitBytes)
            }.build())
        } else {
            recorder.prepareRecording(context, MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
                .setContentValues(Shots.videoValues(taken)).apply {
                    Where.now()?.let { setLocation(it) }
                    if (req != null && req.limitMs > 0) setDurationLimitMillis(req.limitMs)
                    if (req != null && req.limitBytes > 0) setFileSizeLimit(req.limitBytes)
                }.build())
        }
        // Without the microphone, videos are silent rather than not at all.
        val withSound = if (granted(context, Manifest.permission.RECORD_AUDIO)) pending.withAudioEnabled() else pending
        video.targetRotation = tilt.surfaceRotation
        seconds = 0
        status = null
        steady?.recording(true)
        // With Smooth, the viewfinder's stream pauses while recording (the video's doesn't), so the E Ink screen isn't
        // redrawn 30 times a second; Smooth's pictures show instead, unless the viewfinder is to pause altogether.
        steady?.let { s ->
            viewfinder?.setSurfaceProvider(null)
            paused = true
            blind = pauseViewfinder
            if (!blind) {
                val main = ContextCompat.getMainExecutor(context)
                s.onPicture = { bitmap -> val next = bitmap.asImageBitmap(); main.execute { if (paused) picture = next } }
            }
        }
        recording = withSound.start(ContextCompat.getMainExecutor(context)) { event ->
            when (event) {
                is VideoRecordEvent.Status -> {
                    val s = TimeUnit.NANOSECONDS.toSeconds(event.recordingStats.recordedDurationNanos)
                    if (s != seconds) seconds = s
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    steady?.onPicture = null
                    steady?.recording(false)
                    if (paused) { viewfinder?.setSurfaceProvider(view.surfaceProvider); paused = false }
                    // A lock made for the clip ends with it; a tapped one stays.
                    if (!lockedByTap && focusLocked) unlock()
                    runCatching { pfd?.close() }
                    val ok = event.error == VideoRecordEvent.Finalize.ERROR_NONE ||
                        event.error == VideoRecordEvent.Finalize.ERROR_DURATION_LIMIT_REACHED ||
                        event.error == VideoRecordEvent.Finalize.ERROR_FILE_SIZE_LIMIT_REACHED
                    if (ok) retried = false
                    if (!ok) android.util.Log.w("CompactCamera", "Recording failed: error ${event.error} after " +
                        "${event.recordingStats.recordedDurationNanos / 1_000_000} ms", event.cause)
                    // Nothing recorded at all (the camera wasn't quite ready after all): try again once, by itself.
                    val nothing = event.error == VideoRecordEvent.Finalize.ERROR_NO_VALID_DATA ||
                        event.error == VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE ||
                        (event.error == VideoRecordEvent.Finalize.ERROR_ENCODING_FAILED && event.recordingStats.recordedDurationNanos == 0L)
                    val saved = event.outputResults.outputUri.takeIf { it != Uri.EMPTY } ?: req?.output
                    when {
                        !ok && nothing && !retried && pfd == null -> { retried = true; status = sayGettingReady; recordWaiting = true }
                        !ok -> status = sayVideoNotSaved
                        request != null -> review = Review(null, taken, video = true, uri = saved)
                        else -> {
                            saved?.let { Immich.add(it, video = true, taken = taken, held = reviewOn) }
                            if (reviewOn) review = Review(null, taken, video = true, uri = saved)
                            status = sayVideoSaved
                        }
                    }
                }
                else -> {}
            }
        }
    }

    // Smooth is told first: its encoder wants the frames up to the stop and none after.
    fun stop() { steady?.stopping(); recording?.stop() }

    // Video: Locked sets focus and exposure for the middle as recording starts (unless a tap already chose a spot) and
    // holds them for the clip; recording starts once they've settled, 0.6–1.5 s.
    fun record() {
        if (busy || !canRecord || recording != null) return
        if (KameraPlusApp.prefs.videoFocus.value == VideoFocus.Locked && !lockedByTap) {
            busy = true
            status = sayFocusing
            lock(view.width / 2f, view.height / 2f) { busy = false; status = null; begin() }
        } else begin()
    }
    // Never left waiting: if the camera can't start, or isn't ready within 10 s, say so.
    LaunchedEffect(recordWaiting, broken) {
        if (!recordWaiting) return@LaunchedEffect
        if (!broken) delay(10_000)
        if (recordWaiting && !canRecord) { recordWaiting = false; status = if (broken) sayCouldNotStart else sayNotReady }
    }
    // Waits until the camera can record (saying GETTING READY if it can't yet), then records.
    fun recordWhenReady() { if (canRecord) record() else { recordWaiting = true; status = sayGettingReady } }

    // The self-timer counts down a second at a time, the flash light blinking once each second so the people in front
    // can see it's coming, then takes the photo or starts the video. Tapping the shutter again stops it.
    fun cancelCountdown() { countJob[0]?.cancel(); countJob[0] = null; countdown = 0 }
    fun afterCountdown(then: () -> Unit) {
        val wait = timer
        if (wait <= 0) return then()
        status = null
        countJob[0] = countScope.launch {
            try {
                for (s in wait downTo 1) {
                    countdown = s
                    camera?.cameraControl?.enableTorch(true)
                    delay(150)
                    camera?.cameraControl?.enableTorch(torch && mode == Mode.Video)
                    delay(850)
                }
            } finally {
                countdown = 0
                camera?.cameraControl?.enableTorch(torch && mode == Mode.Video)
            }
            countJob[0] = null
            then()
        }
    }
    LaunchedEffect(micAnswered) { if (micAnswered > 0) afterCountdown { recordWhenReady() } }
    LaunchedEffect(mode, review != null) { cancelCountdown() }
    LaunchedEffect(canRecord, recordWaiting) {
        if (canRecord && recordWaiting && mode == Mode.Video) {
            // A moment more after a failed start, so the camera has settled.
            if (retried) delay(1000)
            recordWaiting = false
            status = null
            record()
        }
    }
    LaunchedEffect(view) {
        view.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_UP) {
                // The view may be zoomed (Smooth): the camera gets the point in the view's own terms, and the square
                // is drawn where the finger was.
                val s = v.scaleX
                tapped(e.x, e.y, Offset(v.pivotX + (e.x - v.pivotX) * s, v.pivotY + (e.y - v.pivotY) * s))
                v.performClick()
            }
            true
        }
    }

    // ✓: keep it and carry on, or for a request, hand it over.
    fun accept(r: Review) {
        if (request == null) { review = null; status = null; return }
        if (busy) return
        busy = true
        KameraPlusApp.scope.launch {
            runCatching {
                if (r.video) done(CaptureActivity.Result(r.uri, null))
                else {
                    val out = request?.output
                    val file = r.file!!
                    if (out != null) {
                        Shots.copyTo(file, out)
                        file.delete()
                        done(CaptureActivity.Result(out, null))
                    } else {
                        // Nowhere to send it: it's kept in the Gallery, and the asking app gets a small copy too.
                        val small = Thumbs.photo(Uri.fromFile(file), 320)?.let { Bitmap.createScaledBitmap(it, 320, 320 * it.height / it.width, true) }
                        val saved = Shots.keepPhoto(file, r.taken)
                        done(CaptureActivity.Result(saved, small))
                    }
                }
            }.onFailure { busy = false; status = sayNotHandedOver }
        }
    }
    // The bin: throw away what was just taken (it's this app's own, so no need to ask Android).
    fun retake(r: Review) {
        r.file?.delete()
        r.uri?.let { Immich.forget(listOf(it)) }
        if (request?.output == null) r.uri?.let { u -> KameraPlusApp.scope.launch { runCatching { context.contentResolver.delete(u, null, null) } } }
        review = null
        status = null
    }
    BackHandler(request != null && !qrOpen) { review?.let { retake(it) }; done(null) }
    BackHandler(askDelete) { askDelete = false }
    BackHandler(countdown > 0) { cancelCountdown() }
    BackHandler(qrOpen) { qrOpen = false; qr = null }

    val shown = review
    // The shutter, pressed on screen or with a volume key: ✓ while a shot is shown, else take, start or stop.
    val canPress = when {
        shown != null -> !busy
        countdown > 0 -> true
        mode == Mode.Photo -> !busy
        recording != null -> true
        else -> !busy && !recordWaiting
    }
    fun press() {
        when {
            shown != null -> accept(shown)
            countdown > 0 -> cancelCountdown()
            // Pressed before the camera is running (just after opening), the photo is taken the moment it is.
            mode == Mode.Photo -> afterCountdown { if (ready) shoot() else shotWaiting = true }
            recording != null -> stop()
            // Pressed while the camera is still getting ready, "GETTING READY" shows and recording starts the moment
            // it can.
            !granted(context, Manifest.permission.RECORD_AUDIO) && !KameraPlusApp.prefs.micAsked -> {
                KameraPlusApp.prefs.setMicAsked()
                askMic.launch(Manifest.permission.RECORD_AUDIO)
            }
            else -> afterCountdown { recordWhenReady() }
        }
    }
    // Under an open sheet the shutter is covered, so the keys do nothing.
    val pressKey by androidx.compose.runtime.rememberUpdatedState { if (canPress && !askDelete && !qrOpen) press() }
    DisposableEffect(context) {
        val keys = context as? app.kompakt.cameraplus.ShutterKeysActivity
        keys?.shutterKey = { pressKey() }
        onDispose { keys?.shutterKey = null }
    }
    // However the review closes (✓, the Gallery, leaving the camera), the shot may now go to Immich; the bin has already
    // taken it off the list.
    androidx.compose.runtime.DisposableEffect(shown) { onDispose { shown?.uri?.let { Immich.release(it) } } }
    // Video fills the whole screen, with the keys over the picture; Photo keeps Mudita's white bar under it.
    val full = mode == Mode.Video
    // Held sideways, the keys' glyphs and the pills turn to read upright (see LocalTurn).
    androidx.compose.runtime.CompositionLocalProvider(LocalTurn provides tilt.turn) {
    Box(Modifier.fillMaxSize().background(Color.White)) {
        Column(Modifier.fillMaxSize()) {
            // The picture to the top edge, as in Mudita's Camera, with Photo and Video and Settings over it. Any room the
            // picture leaves is white, like the rest of the app.
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.White).clipToBounds()) {
                AndroidView({ view }, Modifier.fillMaxSize())
                // While Smooth records: its pictures, a few a second, in the viewfinder's grey.
                picture?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop, colorFilter = pictureGrey) }
                if (shown == null) {
                    // In Video the grid sits on the whole 16:9 frame being recorded, which runs a little past the top and bottom.
                    if (grid) Box(if (mode == Mode.Video) Modifier.align(Alignment.Center).wrapContentHeight(unbounded = true).fillMaxWidth().aspectRatio(9f / 16f) else Modifier.fillMaxSize()) { Thirds() }
                    if (level) Level()
                }
                focusAt?.let { at ->
                    val half = with(density) { 28.dp.toPx() }
                    Box(Modifier.offset { IntOffset((at.x - half).roundToInt(), (at.y - half).roundToInt()) }.size(56.dp)
                        .border(3.dp, Color.White).padding(3.dp).border(1.5.dp, Color.Black))
                }
                if (shown != null) {
                    Box(Modifier.fillMaxSize().background(Color.White))
                    val still by reviewPicture(shown)
                    val stillWords = stringResource(if (shown.video) R.string.camera_video_just_taken else R.string.camera_photo_just_taken)
                    still?.let { Image(it, stillWords, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                }
                // Held sideways the pills go to the side that's up (or down) for the holder, turned to read.
                val sideways = tilt.turn != 0f
                val upEdge = if (tilt.turn < 0f) Alignment.CenterStart else Alignment.CenterEnd
                val downEdge = if (tilt.turn < 0f) Alignment.CenterEnd else Alignment.CenterStart
                fun Modifier.atEdge(up: Boolean, inset: androidx.compose.ui.unit.Dp) =
                    align(if (up) upEdge else downEdge).padding(start = inset, end = inset)
                val recordingWords = stringResource(R.string.camera_recording_described, Words.duration(seconds * 1000))
                if (sideways && recording != null) Pill("● " + Words.duration(seconds * 1000), Modifier.atEdge(up = true, 16.dp)
                    .semantics { contentDescription = recordingWords })
                Box(Modifier.fillMaxWidth().padding(top = 16.dp, start = 16.dp, end = 16.dp).align(Alignment.TopCenter)) {
                    when {
                        recording != null && sideways -> {}
                        recording != null -> Pill("● " + Words.duration(seconds * 1000), Modifier.align(Alignment.Center)
                            .semantics { contentDescription = recordingWords })
                        shown != null -> {}
                        countdown > 0 -> {}
                        request != null -> Pill(stringResource(if (mode == Mode.Photo) R.string.camera_pill_photo else R.string.camera_pill_video),
                            Modifier.align(Alignment.Center))
                        else -> ModeSwitch(mode, Modifier.align(Alignment.Center))
                    }
                    if (recording == null && shown == null && countdown == 0) {
                        Box(Modifier.align(Alignment.CenterStart)) {
                            TimerKey(timer) { KameraPlusApp.prefs.setTimer(TIMERS[(TIMERS.indexOf(timer) + 1) % TIMERS.size]) }
                        }
                    }
                    if (nav != null && recording == null && shown == null && countdown == 0) {
                        Box(Modifier.align(Alignment.CenterEnd)) { CircleKey(Glyph.Sliders, stringResource(R.string.camera_settings)) { nav.open(Screen.Settings) } }
                    }
                }
                if (countdown > 0) Countdown(countdown, Modifier.align(Alignment.Center))
                // The lock: one pill, and tapping it goes back to automatic.
                if (focusLocked && shown == null) {
                    val lockedWords = stringResource(R.string.camera_locked_described)
                    Box((if (sideways) Modifier.atEdge(up = true, 72.dp) else Modifier.align(Alignment.TopCenter).padding(top = 76.dp))
                        .tap(stringResource(R.string.camera_unlock)) { unlock() }
                        .semantics { contentDescription = lockedWords }) { Pill(stringResource(R.string.camera_locked) + "  ✕") }
                }
                val code = qr
                when {
                    status != null -> Pill(status!!, if (sideways) Modifier.atEdge(up = false, 16.dp)
                        else Modifier.align(Alignment.BottomCenter).padding(bottom = if (full) CameraBar else 14.dp))
                    // While Smooth records with the viewfinder paused, it holds its last picture.
                    paused && blind && recording != null && shown == null ->
                        Pill(stringResource(R.string.camera_viewfinder_paused), if (sideways) Modifier.atEdge(up = false, 16.dp)
                            else Modifier.align(Alignment.BottomCenter).padding(bottom = if (full) CameraBar else 14.dp))
                    // A code in view: what it is, as one line; tapping it shows what can be done with it.
                    code != null && mode == Mode.Photo && shown == null ->
                        QrPill(code, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)) { qrOpen = true }
                }
            }
            if (!full) Box(Modifier.fillMaxWidth().height(CameraBar))
        }
        Row(Modifier.fillMaxWidth().height(CameraBar).align(Alignment.BottomCenter), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    request != null && shown == null -> CircleKey(Glyph.Close, stringResource(R.string.camera_cancel), enabled = recording == null && countdown == 0) { done(null) }
                    request != null -> {}
                    else -> CircleKey(Glyph.Photo, stringResource(R.string.camera_gallery), enabled = recording == null && countdown == 0) { review = null; status = null; nav?.open(Screen.Gallery) }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    shown != null -> Shutter(ShutterKind.Review, stringResource(when {
                        request == null -> R.string.camera_done
                        shown.video -> R.string.camera_use_video
                        else -> R.string.camera_use_photo
                    }), enabled = canPress) { press() }
                    countdown > 0 -> Shutter(ShutterKind.Stop, stringResource(R.string.camera_stop_timer), enabled = canPress) { press() }
                    mode == Mode.Photo -> Shutter(ShutterKind.Photo, if (timer > 0) pluralStringResource(R.plurals.camera_take_photo_in, timer, timer) else stringResource(R.string.camera_take_photo), enabled = canPress) { press() }
                    recording != null -> Shutter(ShutterKind.Stop, stringResource(R.string.camera_stop_recording), enabled = canPress) { press() }
                    else -> Shutter(ShutterKind.Record, if (timer > 0) pluralStringResource(R.plurals.camera_record_video_in, timer, timer) else stringResource(R.string.camera_record_video), enabled = canPress) { press() }
                }
            }
            Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                when {
                    shown != null -> CircleKey(Glyph.Trash, stringResource(when {
                        request != null -> if (shown.video) R.string.camera_record_again else R.string.camera_take_again
                        shown.video -> R.string.camera_delete_video
                        else -> R.string.camera_delete_photo
                    })) { askDelete = true }
                    // For video the flash is a steady light, on or off.
                    // Named with what they're set to, so a screen reader says "Flash, Auto".
                    mode == Mode.Video -> CircleKey(if (torch) Glyph.Flash else Glyph.FlashOff, stringResource(if (torch) R.string.camera_light_on else R.string.camera_light_off)) { torch = !torch }
                    else -> CircleKey(when (flash) { Flash.Off -> Glyph.FlashOff; Flash.Auto -> Glyph.FlashAuto; Flash.On -> Glyph.Flash },
                        stringResource(when (flash) { Flash.Off -> R.string.camera_flash_off; Flash.Auto -> R.string.camera_flash_auto; Flash.On -> R.string.camera_flash_on })) { KameraPlusApp.prefs.setFlash(Flash.entries[(flash.ordinal + 1) % Flash.entries.size]) }
                }
            }
        }
        val code = qr
        if (qrOpen && code != null) QrSheet(code, onClose = { qrOpen = false; qr = null }, note = { status = it })
        if (askDelete && shown != null) {
            val again = request != null
            BottomSheet(stringResource(when {
                again -> if (shown.video) R.string.camera_ask_record_again else R.string.camera_ask_take_again
                shown.video -> R.string.camera_ask_delete_video
                else -> R.string.camera_ask_delete_photo
            }), onDismiss = { askDelete = false }) {
                SheetButton(stringResource(if (again) (if (shown.video) R.string.camera_record_again else R.string.camera_take_again) else R.string.camera_delete), filled = false) {
                    askDelete = false
                    retake(shown)
                }
                SheetButton(stringResource(R.string.camera_sheet_cancel), filled = true) { askDelete = false }
            }
        }
    }
    }
}

/**
 * What the camera is asked on top of CameraX. Unless a lock is on: face priority (the Kompakt finds up to 15 faces,
 * and focus and exposure follow them; unlike other scene modes it keeps CameraX's own focus, exposure and flash
 * settings) and, in Video, the gentler continuous video focus. Once a lock's exposure has settled it's [held]: the
 * camera's exposure lock, so it stops chasing whatever passes through the spot; or, for video the camera exposed slower
 * than 1/60 s, [manual] exposure (time, ISO) set by hand. Video also asks for plain auto exposure, as the photo flash
 * setting would otherwise carry over into video as "always flash".
 */
@OptIn(ExperimentalCamera2Interop::class)
private fun cameraOptions(mode: Mode, locked: Boolean, held: Boolean = false, manual: Pair<Long, Int>? = null) =
    androidx.camera.camera2.interop.CaptureRequestOptions.Builder().apply {
    if (!locked) {
        setCaptureRequestOption(CaptureRequest.CONTROL_MODE, CaptureRequest.CONTROL_MODE_USE_SCENE_MODE)
        setCaptureRequestOption(CaptureRequest.CONTROL_SCENE_MODE, CaptureRequest.CONTROL_SCENE_MODE_FACE_PRIORITY)
        setCaptureRequestOption(CaptureRequest.STATISTICS_FACE_DETECT_MODE, CaptureRequest.STATISTICS_FACE_DETECT_MODE_SIMPLE)
    }
    if (mode == Mode.Video) {
        if (manual != null) {
            setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_OFF)
            setCaptureRequestOption(CaptureRequest.SENSOR_EXPOSURE_TIME, manual.first)
            setCaptureRequestOption(CaptureRequest.SENSOR_SENSITIVITY, manual.second)
            setCaptureRequestOption(CaptureRequest.SENSOR_FRAME_DURATION, 33_333_333L)
        } else setCaptureRequestOption(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON)
        if (!locked) setCaptureRequestOption(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
    }
    if (manual == null) setCaptureRequestOption(CaptureRequest.CONTROL_AE_LOCK, held)
}.build()

/** For a request: what was just taken, before ✓. A photo is still a scratch file; a video is already saved. */
private class Review(val file: File?, val taken: Long, val video: Boolean, val uri: Uri?)

@Composable
private fun reviewPicture(r: Review): androidx.compose.runtime.State<ImageBitmap?> =
    androidx.compose.runtime.produceState<ImageBitmap?>(null, r) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                if (r.video) r.uri?.let { u ->
                    android.media.MediaMetadataRetriever().run {
                        try {
                            setDataSource(KameraPlusApp.ctx, u)
                            getScaledFrameAtTime(0, android.media.MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 1200, 1200)
                        } finally { release() }
                    }
                } else Thumbs.photo(r.uri ?: Uri.fromFile(r.file), 1000)
            }.getOrNull()?.asImageBitmap()
        }
    }

/**
 * Photo and Video, as one of Mudita Camera's pills over the picture: the chosen half filled black. Tapping either
 * half switches.
 */
@Composable
private fun ModeSwitch(mode: Mode, modifier: Modifier = Modifier) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(50)
    // A white pill with a black edge, so it shows over any scene; the chosen word sits in black inside it. Each half
    // takes taps over the pill's whole 48 dp height; the black fill is drawn inside that.
    Row(modifier.height(48.dp).background(Color.White, shape).border(2.25.dp, Color.Black, shape).padding(horizontal = 5.dp)) {
        for (m in Mode.entries) {
            val chosen = m == mode
            val label = stringResource(when (m) { Mode.Photo -> R.string.camera_mode_photo; Mode.Video -> R.string.camera_mode_video })
            val word = stringResource(when (m) { Mode.Photo -> R.string.camera_pill_photo; Mode.Video -> R.string.camera_pill_video })
            Box(Modifier.fillMaxHeight().width(88.dp)
                .tap(label) { KameraPlusApp.prefs.setMode(m) }.semantics { selected = chosen; contentDescription = label }
                .padding(vertical = 5.dp).then(if (chosen) Modifier.background(Color.Black, shape) else Modifier),
                contentAlignment = Alignment.Center) {
                TextMMD(word, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                    color = if (chosen) Color.White else Color.Black)
            }
        }
    }
}

/** Lines of thirds: white with a black edge, so they show over any scene. */
@Composable
private fun Thirds() {
    Canvas(Modifier.fillMaxSize()) {
        val w = 1.5.dp.toPx()
        for (i in 1..2) {
            val x = size.width * i / 3
            val y = size.height * i / 3
            drawLine(Color.Black, Offset(x, 0f), Offset(x, size.height), w * 2.4f)
            drawLine(Color.White, Offset(x, 0f), Offset(x, size.height), w)
            drawLine(Color.Black, Offset(0f, y), Offset(size.width, y), w * 2.4f)
            drawLine(Color.White, Offset(0f, y), Offset(size.width, y), w)
        }
    }
}
