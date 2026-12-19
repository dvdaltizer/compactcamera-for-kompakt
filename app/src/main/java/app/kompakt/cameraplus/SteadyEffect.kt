package app.kompakt.cameraplus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.hardware.HardwareBuffer
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLES30
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.camera.core.CameraEffect
import androidx.camera.core.ProcessingException
import androidx.camera.core.SurfaceOutput
import androidx.camera.core.SurfaceProcessor
import androidx.camera.core.SurfaceRequest
import androidx.opengl.EGLImageKHR
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import java.util.concurrent.Executor
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import androidx.opengl.EGLExt as EGLImages

/**
 * What the camera said about each recent frame: how long it was exposed and how long its rows took to read (ns), and
 * for the log its sensitivity (ISO) and auto-exposure state (3 is locked).
 */
class FrameFacts : CameraCaptureSession.CaptureCallback() {
    private val stamps = LongArray(64)
    private val exposures = LongArray(64)
    private val skews = LongArray(64)
    private val isos = IntArray(64)
    private val aeStates = IntArray(64)
    private var count = 0

    override fun onCaptureCompleted(session: CameraCaptureSession, request: CaptureRequest, result: TotalCaptureResult) {
        val stamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return
        synchronized(this) {
            val i = count % stamps.size
            stamps[i] = stamp
            exposures[i] = result.get(CaptureResult.SENSOR_EXPOSURE_TIME) ?: -1
            skews[i] = result.get(CaptureResult.SENSOR_ROLLING_SHUTTER_SKEW) ?: -1
            isos[i] = result.get(CaptureResult.SENSOR_SENSITIVITY) ?: -1
            aeStates[i] = result.get(CaptureResult.CONTROL_AE_STATE) ?: -1
            count++
        }
    }

    /** The frame stamped [stamp]'s place in the ring, or failing that the latest frame's; -1 before any. */
    private fun find(stamp: Long): Int {
        if (count == 0) return -1
        for (i in 0 until minOf(count, stamps.size)) if (stamps[i] == stamp) return i
        return (count - 1) % stamps.size
    }

    /** The exposure and skew for the frame stamped [stamp], or failing that the latest frame's; -1 where not known. */
    @Synchronized
    fun of(stamp: Long): Pair<Long, Long> = find(stamp).let { if (it < 0) -1L to -1L else exposures[it] to skews[it] }

    /** Its sensitivity and auto-exposure state, the same way. */
    @Synchronized
    fun exposureOf(stamp: Long): Pair<Int, Int> = find(stamp).let { if (it < 0) -1 to -1 else isos[it] to aeStates[it] }
}

/** The camera's lens and sensor, for the geometry: the Kompakt's unless told otherwise. */
data class SteadyLens(
    val focalMm: Double = 3.3,
    val sensorWidthMm: Double = 4.71,
    val pixelWidth: Int = 3264,
    val activeWidth: Int = 3264,
    val activeHeight: Int = 2448,
    val orientation: Int = 270,
)

/**
 * Smooth, Kamera+'s own video stabilization, as a CameraX effect on the video stream (see Steady.kt for the maths).
 *
 * The camera's frames are held as they come, in the camera's own buffers (nothing is copied: the Kompakt's GPU has no
 * time to spare), until the frames 0.67 s after them have arrived. Then each is drawn straight from its buffer through
 * a 16 × 16 mesh warped onto the smooth path, into the recording, with its own timestamp, and its buffer goes back to
 * the camera once the GPU has finished with it. The recording runs 0.67 s behind the camera, which CameraX's encoder
 * allows for (it waits up to a second for the last frames), and a hiccup only delays frames rather than losing them.
 * The preview isn't steadied; the camera screen zooms it to the same framing.
 *
 * The encoder takes frames only while it records. On the Kompakt (as on most phones) CameraX keeps one encoder surface
 * for every recording, and once a recording has stopped that surface takes no more frames: a frame drawn to it then
 * waits for room forever, and so would everything here. So nothing is drawn between recordings, and when a recording
 * is stopped ([stopping]) the frames up to the stop are hurried out (CameraX's encoder waits only a second for them),
 * the first frame past the stop ends it, and nothing is drawn after.
 *
 * Each recording also writes the gyroscope and the path it took to Android/data/…/files/steady (the last five), to
 * check and tune the timing against real clips.
 */
class Steady(context: Context) {
    /** The camera's lens and sensor. Set before binding. */
    @Volatile var lens = SteadyLens()

    /** Told (on any thread) when Smooth can't run, so the camera can fall back to its own stabilization. */
    @Volatile var onError: (Throwable) -> Unit = {}

    /**
     * While set, about three times a second while recording: a small upright picture of the camera's newest frame,
     * framed as it's recorded but not steadied, for the camera screen to show in place of its live viewfinder (whose 30
     * redraws a second on the E Ink screen take the phone's time from the recording). Called on Smooth's GL thread with
     * one of a few bitmaps that are reused in turn, so each should be drawn before the next two arrive.
     */
    @Volatile var onPicture: ((Bitmap) -> Unit)? = null

    /** For the video stream's capture callbacks: each frame's exposure and readout time. */
    val facts = FrameFacts()

    private val thread = HandlerThread("steady").apply { start() }
    private val gl = Handler(thread.looper)
    private val run = Executor { gl.post(it) }
    // The camera's frames are taken off its queue at once, on a thread of their own (a frame left there is replaced by
    // the next one); the GL thread, which can be held up by the encoder, records them from the inbox in its own time.
    private val arrivals = HandlerThread("steady-in").apply { start() }
    private val inbound = Handler(arrivals.looper)

    /** Bind this with the video use case. */
    val effect: CameraEffect = object : CameraEffect(CameraEffect.VIDEO_CAPTURE, run, Processor(), { e -> onError(e) }) {}

    private val spin = Spin()
    private val sensors = context.getSystemService(SensorManager::class.java)
    private val gyroThread = HandlerThread("steady-gyro").apply { start() }
    @Volatile private var gyroToBoot: Long? = null
    private val gyro = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            val shift = gyroToBoot ?: toBoot(e.timestamp).also { gyroToBoot = it }
            spin.add(e.timestamp + shift, e.values[0].toDouble(), e.values[1].toDouble(), e.values[2].toDouble())
        }
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val logDir = if (app.kompakt.cameraplus.BuildConfig.DEBUG) context.getExternalFilesDir("steady") else null
    private val writer = Executors.newSingleThreadExecutor()
    @Volatile private var released = false
    /** Whether the recorder's surface has been handed over: before that, a recording can't start. */
    @Volatile var connected = false
        private set

    init {
        // 200 readings a second, the Kompakt's fastest.
        sensors?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(gyro, it, 5_000, Handler(gyroThread.looper)) }
    }

    /**
     * A recording is starting (call before the recorder's start), or has finished (its clip is saved): each recording
     * gets its own log.
     */
    fun recording(on: Boolean) {
        if (on) {
            openLog()
            gl.post { take = Take(); since = null; path = null }
        } else {
            closeLog()
            // The encoder takes nothing more: whatever still waits is let go.
            gl.post { take = null; runCatching { dropWaiting() } }
        }
    }

    /**
     * The recording is about to be stopped (call just before the recorder's stop): the encoder wants the frames up to
     * now and one after. With [now], the frames waiting are recorded at once rather than with their look-ahead, for
     * when the camera is about to close.
     */
    fun stopping(now: Boolean = false) {
        val at = SystemClock.elapsedRealtimeNanos()
        gl.post {
            runCatching {
                take?.stop(at)
                if (now) drain() else ready()
            }.onFailure { onError(it) }
        }
    }

    /** Stops the gyroscope and frees the GPU; late calls from CameraX are turned away. */
    fun release() {
        if (released) return
        released = true
        sensors?.unregisterListener(gyro)
        gyroThread.quitSafely()
        closeLog()
        gl.post {
            runCatching { tearDown() }
            writer.shutdown()
            // Keep answering CameraX a little longer, so the recording's surface is handed back properly.
            gl.postDelayed({ thread.quitSafely(); arrivals.quitSafely() }, 3000)
        }
    }

    // ---- GL, all on [thread] ----

    private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var context: EGLContext = EGL14.EGL_NO_CONTEXT
    private var config: EGLConfig? = null
    private var idle: EGLSurface = EGL14.EGL_NO_SURFACE
    private lateinit var warp: Program
    private var texture = 0

    /** The camera's stream: its frames arrive in [reader]; [held] of its buffers are kept from the camera. */
    private class Input(val reader: ImageReader, val width: Int, val height: Int) {
        val held = AtomicInteger()
        @Volatile var open = true
        /** Frames were left with the camera for want of buffers: take them as soon as one is free. */
        @Volatile var short = false
    }
    @Volatile private var input: Input? = null
    private val outputs = LinkedHashMap<SurfaceOutput, EGLSurface>()

    /** A frame taken from the camera, on its way to the GL thread: when it arrived and how long taking it took (ns, for the log). */
    private class Arrival(val from: Input, val frame: Frame, val image: Image, val arrived: Long, val takeNs: Long)
    private val inbox = ConcurrentLinkedQueue<Arrival>()
    /** A frame held for the frames after it. */
    private class Waiting(val from: Input, val frame: Frame, val image: Image, val egl: EGLImageKHR, val arrived: Long, val takeNs: Long)
    private val waiting = ArrayDeque<Waiting>()
    /** Frames drawn whose buffers go back to the camera once the GPU has finished reading them. */
    private class Retiring(val from: Input, val image: Image, val egl: EGLImageKHR, val fence: Long)
    private val retiring = ArrayDeque<Retiring>()

    /** The recording under way, as far as drawing goes: null between recordings, when frames are let go undrawn. */
    private var take: Take? = null

    private var path: SteadyPath? = null
    /** The first frame of this run of frames (on the gyroscope's clock), or null before it: the look-ahead grows from it. */
    private var since: Long? = null
    private val homs = DoubleArray((SteadyPath.ROWS + 1) * 9)
    private val ahead = DoubleArray((SteadyPath.ROWS + 1) * 9)
    private val xy = DoubleArray(2)
    private val original = FloatArray(16)
    private val texMatrix = FloatArray(16)

    private val corners = floats(*FloatArray((GRID + 1) * (GRID + 1) * 2) { k ->
        val v = k / 2
        val i = v % (GRID + 1)
        val j = v / (GRID + 1)
        if (k % 2 == 0) 2f * i / GRID - 1 else 2f * j / GRID - 1
    })
    private val uvs = floats(*FloatArray((GRID + 1) * (GRID + 1) * 2))

    // The viewfinder's pictures: drawn into a small framebuffer upside down (so they read back top row first).
    private val flipped = floats(*FloatArray((GRID + 1) * (GRID + 1) * 2) { k ->
        val v = k / 2
        val i = v % (GRID + 1)
        val j = v / (GRID + 1)
        if (k % 2 == 0) 2f * i / GRID - 1 else 1 - 2f * j / GRID
    })
    private var pictureFrame = 0
    private var pictureTexture = 0
    private val still = DoubleArray((SteadyPath.ROWS + 1) * 9)
    private val pixels: ByteBuffer by lazy { ByteBuffer.allocateDirect(PICTURE_WIDTH * PICTURE_HEIGHT * 4).order(ByteOrder.nativeOrder()) }
    private val pictures = arrayOfNulls<Bitmap>(3)
    private var pictureCount = 0
    private var lastPicture = 0L
    private val order: ShortBuffer = ByteBuffer.allocateDirect(GRID * GRID * 6 * 2).order(ByteOrder.nativeOrder()).asShortBuffer().apply {
        for (j in 0 until GRID) for (i in 0 until GRID) {
            val a = j * (GRID + 1) + i
            val c = a + GRID + 1
            put(a.toShort()); put((a + 1).toShort()); put(c.toShort())
            put((a + 1).toShort()); put((c + 1).toShort()); put(c.toShort())
        }
        position(0)
    }

    private inner class Processor : SurfaceProcessor {
        override fun onInputSurface(request: SurfaceRequest) {
            if (released) { request.willNotProvideSurface(); return }
            try { setUp() } catch (e: Throwable) { throw failure(e) }
            val size = request.resolution
            val reader = ImageReader.newInstance(size.width, size.height, ImageFormat.PRIVATE, SLOTS, HardwareBuffer.USAGE_GPU_SAMPLED_IMAGE)
            val next = Input(reader, size.width, size.height)
            // Whatever waits from before belonged to a recording that's over: finish it first.
            runCatching { drain() }
            input = next
            path = null
            since = null
            reader.setOnImageAvailableListener({ collect(next) }, inbound)
            request.provideSurface(reader.surface, run) { closeInput(next) }
        }

        override fun onOutputSurface(output: SurfaceOutput) {
            if (released) { output.close(); return }
            try { setUp() } catch (e: Throwable) { output.close(); throw failure(e) }
            val surface = output.getSurface(run) { event ->
                if (event.eventCode == SurfaceOutput.Event.EVENT_REQUEST_CLOSE) closeOutput(output)
            }
            val egl = EGL14.eglCreateWindowSurface(display, config, surface, intArrayOf(EGL14.EGL_NONE), 0)
            if (egl == EGL14.EGL_NO_SURFACE) { output.close(); throw failure(IllegalStateException("No EGL surface for the recording")) }
            outputs[output] = egl
            connected = true
        }
    }

    private fun setUp() {
        if (display != EGL14.EGL_NO_DISPLAY) return
        val d = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        val version = IntArray(2)
        check(EGL14.eglInitialize(d, version, 0, version, 1)) { "eglInitialize failed" }
        val attrs = intArrayOf(
            EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8, EGL14.EGL_ALPHA_SIZE, 8,
            EGL14.EGL_RENDERABLE_TYPE, EGLExt.EGL_OPENGL_ES3_BIT_KHR,
            EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT or EGL14.EGL_PBUFFER_BIT,
            EGLExt.EGL_RECORDABLE_ANDROID, 1, EGL14.EGL_NONE,
        )
        val configs = arrayOfNulls<EGLConfig>(1)
        val n = IntArray(1)
        check(EGL14.eglChooseConfig(d, attrs, 0, configs, 0, 1, n, 0) && n[0] > 0) { "No EGL config" }
        val ctx = EGL14.eglCreateContext(d, configs[0], EGL14.EGL_NO_CONTEXT, intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 3, EGL14.EGL_NONE), 0)
        check(ctx != EGL14.EGL_NO_CONTEXT) { "No GL context" }
        val pb = EGL14.eglCreatePbufferSurface(d, configs[0], intArrayOf(EGL14.EGL_WIDTH, 1, EGL14.EGL_HEIGHT, 1, EGL14.EGL_NONE), 0)
        check(EGL14.eglMakeCurrent(d, pb, pb, ctx)) { "eglMakeCurrent failed" }
        bound = pb
        display = d
        context = ctx
        config = configs[0]
        idle = pb
        warp = Program(VERTEX, WARP)
        val tex = IntArray(1)
        GLES20.glGenTextures(1, tex, 0)
        texture = tex[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        for ((k, v) in listOf(GLES20.GL_TEXTURE_MIN_FILTER to GLES20.GL_LINEAR, GLES20.GL_TEXTURE_MAG_FILTER to GLES20.GL_LINEAR,
            GLES20.GL_TEXTURE_WRAP_S to GLES20.GL_CLAMP_TO_EDGE, GLES20.GL_TEXTURE_WRAP_T to GLES20.GL_CLAMP_TO_EDGE))
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, k, v)
    }

    // Switching surfaces is the slowest GL call on the Kompakt (8–20 ms), so the context stays on the recording's
    // surface between frames; [idle] is only for when there's nothing to draw to.
    private var bound: EGLSurface = EGL14.EGL_NO_SURFACE

    private fun current(surface: EGLSurface): Boolean {
        if (surface == bound) return true
        val ok = EGL14.eglMakeCurrent(display, surface, surface, context)
        bound = if (ok) surface else EGL14.EGL_NO_SURFACE
        return ok
    }

    /** Any surface will do (for fences and GL images). */
    private fun anyCurrent() { if (bound == EGL14.EGL_NO_SURFACE) current(idle) }

    /** On the arrivals thread: takes every frame the camera has queued, while there are buffers to spare. */
    private fun collect(from: Input) {
        if (!from.open) return
        var took = false
        while (true) {
            // Always leave the camera a buffer to fill.
            if (from.held.get() >= SLOTS - 1) { from.short = true; break }
            val began = SystemClock.elapsedRealtimeNanos()
            val image = try { from.reader.acquireNextImage() } catch (e: IllegalStateException) { null } ?: break
            from.held.incrementAndGet()
            val stamp = image.timestamp
            val (exposure, skew) = facts.of(stamp)
            val (iso, aeState) = facts.exposureOf(stamp)
            val f = Frame(stamp, stamp + toBoot(stamp), if (exposure > 0) exposure else 20_000_000L, if (skew > 0) skew else 31_824_000L,
                iso, aeState)
            val now = SystemClock.elapsedRealtimeNanos()
            inbox.add(Arrival(from, f, image, now, now - began))
            took = true
        }
        if (took) gl.post(takeIn)
    }

    private val takeIn = Runnable { runCatching { takeIn() }.onFailure { onError(it) } }

    /** On the GL thread: takes in the frames that have arrived, and records those whose look-ahead is complete. */
    private fun takeIn() {
        if (released || display == EGL14.EGL_NO_DISPLAY) return
        anyCurrent()
        while (true) {
            val a = inbox.poll() ?: break
            val from = input
            // From a stream that has closed, or while nothing records (or the recording has had all it wants): back to
            // the camera.
            val t = take
            if (from == null || a.from !== from || t == null || t.done) { letGo(a); continue }
            val path = path ?: newPath(from.width, from.height).also { path = it }
            retire(wait = false)
            val egl = try { glImage(a.image) } catch (e: Throwable) { letGo(a); throw e }
            waiting.addLast(Waiting(from, a.frame, a.image, egl, a.arrived, a.takeNs))
            path.add(a.frame)
            if (since == null) since = a.frame.mid
            ready()
        }
        retire(wait = false)
        // A picture for the viewfinder fails quietly: the screen keeps the last one.
        runCatching { picture() }.onFailure { onPicture = null }
        // No new frames for a while (the camera has stopped sending them): finish the ones still waiting.
        gl.removeCallbacks(flush)
        gl.postDelayed(flush, FLUSH_MS)
    }

    /**
     * Records the waiting frames whose look-ahead is complete. Each frame waits for the frames 0.67 s after it, except
     * at the start of a run, where the look-ahead grows from nothing at half speed so the recording gets its first
     * frames at once (CameraX keeps only about 1.3 s of sound while it waits for the first video frame), and at a stop,
     * where it shrinks so the frames up to the stop reach the encoder well within its second ([Take.lookAhead]).
     */
    private fun ready() {
        val first = since ?: return
        while (waiting.size > 1) {
            val head = waiting.first().frame.mid
            val usual = minOf(SteadyPath.WINDOW, head - first)
            val need = take?.lookAhead(head, usual) ?: usual
            if (waiting.last().frame.mid - head < need) break
            next()
        }
    }

    private val flush = Runnable { runCatching { drain() }.onFailure { onError(it) } }

    /** Records everything still waiting (as far as the recording wants it), and hands every buffer back to the camera. */
    private fun drain() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        anyCurrent()
        while (waiting.isNotEmpty()) next()
        while (retiring.isNotEmpty()) retire(wait = true)
        since = null
    }

    /** Lets every waiting frame go undrawn. */
    private fun dropWaiting() {
        if (display == EGL14.EGL_NO_DISPLAY) return
        anyCurrent()
        while (waiting.isNotEmpty()) {
            val w = waiting.removeFirst()
            path?.forget(w.frame)
            release(w.from, w.image, w.egl)
        }
        while (retiring.isNotEmpty()) retire(wait = true)
        since = null
    }

    /** A frame that won't be recorded goes straight back to the camera. */
    private fun letGo(a: Arrival) {
        a.image.close()
        a.from.held.decrementAndGet()
        if (a.from.short) { a.from.short = false; inbound.post { collect(a.from) } }
    }

    /** Whether the encoder still takes frames: only while recording, and up to the one that ends it. */
    private fun wanted() = take?.wants(SystemClock.elapsedRealtimeNanos()) == true

    /** A GL image of [image]'s buffer, for as long as the frame is held (MuditaOS has no buffer ids to keep them by). */
    private fun glImage(image: Image): EGLImageKHR {
        val buffer = image.hardwareBuffer ?: error("The camera's frame has no buffer")
        try {
            return EGLImages.eglCreateImageFromHardwareBuffer(display, buffer) ?: error("Couldn't make a GL image of the camera's frame")
        } finally {
            buffer.close()
        }
    }

    /** Done with a frame: its GL image goes, and its buffer back to the camera (and any frame left waiting is taken). */
    private fun release(from: Input, image: Image, egl: EGLImageKHR) {
        EGLImages.eglDestroyImageKHR(display, egl)
        image.close()
        from.held.decrementAndGet()
        if (from.short) { from.short = false; inbound.post { collect(from) } }
    }

    private fun newPath(w: Int, h: Int): SteadyPath {
        val l = lens
        cameraMatrix(l.orientation, original)
        val focal = Optics.focalPixels(l.focalMm, l.sensorWidthMm, l.pixelWidth, l.activeWidth, l.activeHeight, w, h)
        return SteadyPath(Optics(w, h, focal, l.orientation, ZOOM.toDouble()), spin::at)
    }

    /** Records the oldest waiting frame, steadied, and fills in any frames the camera missed before the next. */
    private fun next() {
        val w = waiting.removeFirst()
        val path = path
        val began = SystemClock.elapsedRealtimeNanos()
        var drawn = false
        var filled = 0
        if (path != null) {
            if (outputs.isNotEmpty() && wanted()) {
                path.warp(w.frame, homs)
                for ((out, surface) in outputs) if (draw(out, surface, w, path, w.frame.stamp)) drawn = true
                if (drawn) take?.sent(w.frame.start)
                // The Kompakt's camera skips frames now and then while the GPU is busy with video: the steadied
                // picture carries on through the gap from this frame, turning from its way toward the next frame's, so
                // the recording keeps an even 30 fps rather than stuttering. Not while running late, though: each fill
                // costs as much as a frame, and filling then would only make it later (and the camera skip more).
                val after = waiting.firstOrNull()
                val late = began - w.arrived > SteadyPath.WINDOW + LATE_NS
                if (drawn && after != null && !late) {
                    val gap = after.frame.stamp - w.frame.stamp
                    val missed = minOf((gap / FRAME_NS.toDouble()).roundToInt() - 1, MOST_FILLED)
                    if (missed > 0) path.warp(after.frame, ahead)
                    for (k in 1..missed) {
                        val shift = gap * k / (missed + 1)
                        if (!wanted()) break
                        val from = if (path.fill(w.frame, after.frame, k.toDouble() / (missed + 1), homs) === after.frame) after else w
                        for ((out, surface) in outputs) draw(out, surface, from, path, w.frame.stamp + shift)
                        take?.sent(w.frame.start + shift)
                        filled++
                    }
                }
            }
            path.forget(w.frame)
        }
        if (drawn) {
            val fence = GLES30.glFenceSync(GLES30.GL_SYNC_GPU_COMMANDS_COMPLETE, 0)
            GLES20.glFlush()
            retiring.addLast(Retiring(w.from, w.image, w.egl, fence))
        } else {
            release(w.from, w.image, w.egl)
        }
        log?.frame(w.frame, w.takeNs, SystemClock.elapsedRealtimeNanos() - began, waiting.size, filled, (began - w.arrived) / 1_000_000,
            w.from.held.get())
    }

    /** Hands drawn frames' buffers back to the camera once the GPU is done with them; [wait] for at least one. */
    private fun retire(wait: Boolean) {
        while (retiring.isNotEmpty()) {
            val r = retiring.first()
            val done = GLES30.glClientWaitSync(r.fence, 0, if (wait) 100_000_000L else 0L) != GLES30.GL_TIMEOUT_EXPIRED
            if (!done && !wait) return
            GLES30.glDeleteSync(r.fence)
            release(r.from, r.image, r.egl)
            retiring.removeFirst()
            if (wait) return
        }
    }

    private fun draw(out: SurfaceOutput, surface: EGLSurface, w: Waiting, path: SteadyPath, stamp: Long): Boolean {
        if (!current(surface)) return false
        val size = out.size
        GLES20.glViewport(0, 0, size.width, size.height)
        // CameraX's own crop and turn for this output, then ours: each corner of the mesh goes to where that part
        // of the steadied picture is in the camera's frame.
        out.updateTransformMatrix(texMatrix, original)
        mesh(texMatrix, homs, path, uvs)
        sample(w, corners, uvs)
        EGLExt.eglPresentationTimeANDROID(display, surface, stamp)
        return EGL14.eglSwapBuffers(display, surface)
    }

    /** Each point of the mesh ([m] turning it into the camera's frame, then [homs]) as a place in [w]'s picture, into [out]. */
    private fun mesh(m: FloatArray, homs: DoubleArray, path: SteadyPath, out: FloatBuffer) {
        val width = path.width.toDouble()
        val height = path.height.toDouble()
        var k = 0
        for (j in 0..GRID) for (i in 0..GRID) {
            val s = i.toFloat() / GRID
            val t = j.toFloat() / GRID
            val u = m[0] * s + m[4] * t + m[12]
            val v = m[1] * s + m[5] * t + m[13]
            path.map(u * width, v * height, homs, xy)
            out.put(k++, (xy[0] / width).toFloat())
            out.put(k++, (xy[1] / height).toFloat())
        }
    }

    /** Draws [w]'s picture through the mesh ([positions] on the target, [coords] in the picture). */
    private fun sample(w: Waiting, positions: FloatBuffer, coords: FloatBuffer) {
        warp.use()
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
        EGLImages.glEGLImageTargetTexture2DOES(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, w.egl)
        GLES20.glUniform1i(warp.uniform("uTex"), 0)
        warp.attribs(positions, coords)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, GRID * GRID * 6, GLES20.GL_UNSIGNED_SHORT, order)
    }

    /**
     * Hands [onPicture] the newest frame, small and upright, if it's time for another: turned as the screen shows the
     * camera (not as the recording, which turns with the phone), zoomed as recorded, not steadied.
     */
    private fun picture() {
        val give = onPicture ?: return
        val w = waiting.lastOrNull() ?: return
        val path = path ?: return
        val now = SystemClock.elapsedRealtime()
        if (now - lastPicture < PICTURE_MS) return
        lastPicture = now
        if (pictureFrame == 0) {
            val ids = IntArray(1)
            GLES20.glGenTextures(1, ids, 0)
            pictureTexture = ids[0]
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, pictureTexture)
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, PICTURE_WIDTH, PICTURE_HEIGHT, 0, GLES20.GL_RGBA,
                GLES20.GL_UNSIGNED_BYTE, null)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glGenFramebuffers(1, ids, 0)
            pictureFrame = ids[0]
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pictureFrame)
            GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0, GLES20.GL_TEXTURE_2D, pictureTexture, 0)
            val ok = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) == GLES20.GL_FRAMEBUFFER_COMPLETE
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
            check(ok) { "No framebuffer for the viewfinder's pictures" }
        }
        path.unsteadied(still)
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, pictureFrame)
        try {
            GLES20.glViewport(0, 0, PICTURE_WIDTH, PICTURE_HEIGHT)
            mesh(original, still, path, uvs)
            sample(w, flipped, uvs)
            pixels.rewind()
            GLES20.glReadPixels(0, 0, PICTURE_WIDTH, PICTURE_HEIGHT, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixels)
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        }
        val slot = pictureCount++ % pictures.size
        val bitmap = pictures[slot] ?: Bitmap.createBitmap(PICTURE_WIDTH, PICTURE_HEIGHT, Bitmap.Config.ARGB_8888).also { pictures[slot] = it }
        pixels.rewind()
        bitmap.copyPixelsFromBuffer(pixels)
        give(bitmap)
    }

    private fun closeInput(which: Input) {
        which.open = false
        which.reader.setOnImageAvailableListener(null, null)
        if (input === which) {
            // The camera is going mid-recording (the screen was left): the recorder stops there, and its encoder takes
            // what's arrived and waiting for a second more, so record it now.
            take?.stop(SystemClock.elapsedRealtimeNanos())
            runCatching { takeIn() }
            runCatching { drain() }
            input = null
            path = null
        } else {
            // Another stream has taken over; this one's frames were finished then. Hand back any still held.
            runCatching { while (retiring.isNotEmpty()) retire(wait = true) }
        }
        inbox.removeIf { a -> (a.from === which).also { if (it) a.image.close() } }
        // Closed on the arrivals thread, once it's done with it.
        inbound.post { which.reader.close() }
    }

    private fun closeOutput(out: SurfaceOutput) {
        outputs.remove(out)?.let {
            if (it == bound) current(idle)
            EGL14.eglDestroySurface(display, it)
        }
        out.close()
    }

    private fun tearDown() {
        gl.removeCallbacks(flush)
        for (out in outputs.keys.toList()) closeOutput(out)
        input?.let { closeInput(it) }
        if (display == EGL14.EGL_NO_DISPLAY) return
        current(idle)
        GLES20.glDeleteTextures(1, intArrayOf(texture), 0)
        if (pictureFrame != 0) {
            GLES20.glDeleteFramebuffers(1, intArrayOf(pictureFrame), 0)
            GLES20.glDeleteTextures(1, intArrayOf(pictureTexture), 0)
            pictureFrame = 0
        }
        GLES20.glDeleteProgram(warp.id)
        EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
        EGL14.eglDestroySurface(display, idle)
        EGL14.eglDestroyContext(display, context)
        EGL14.eglReleaseThread()
        display = EGL14.EGL_NO_DISPLAY
    }

    // ---- The log ----

    /**
     * A recording's log, kept in memory while it records and written once the clip is saved: writing to shared storage
     * mid-recording (through Android's FUSE layer, the same way the video goes) held up the recorder enough to lose
     * sound. Numbers are whole (rates in µrad/s, turns in millionths) so logging makes no garbage for the collector.
     * The first eight minutes or so are kept. Written to on the GL thread, closed from any.
     */
    private inner class Log(private val file: File) {
        private val text = StringBuilder(1 shl 20)
        private var gyroUpTo = Long.MIN_VALUE
        private var headed = false

        /**
         * [f] as recorded: the time to take it from the camera and to warp and record it, how many frames still wait,
         * the frames filled after it, and how long it had waited since it arrived (ms) with how many buffers held.
         */
        @Synchronized
        fun frame(f: Frame, takeNs: Long, drawNs: Long, behind: Int, filled: Int, waitedMs: Long, held: Int) {
            if (text.length > LOG_CHARS) return
            val lines = text
            if (!headed) {
                headed = true
                val l = lens
                val p = path
                lines.append("kamera+ steady 5\n")
                lines.append("size,${p?.width ?: 0},${p?.height ?: 0}\n")
                lines.append("lens,${l.focalMm},${l.sensorWidthMm},${l.pixelWidth},${l.activeWidth},${l.activeHeight},${l.orientation}\n")
                lines.append("tuning,$ZOOM,${SteadyPath.WINDOW},${SteadyPath.readoutShare},${SteadyPath.firstRowFirst},${SteadyPath.gyroLag}\n")
                lines.append("clock,${toBoot(f.stamp)},${gyroToBoot}\n")
                lines.append("matrix,${original.joinToString(",")}\n")
                lines.append("output,${texMatrix.joinToString(",")}\n")
            }
            spin.readings(gyroUpTo) { t, x, y, z ->
                lines.append("g,").append(t).append(',').append(micro(x)).append(',').append(micro(y)).append(',').append(micro(z)).append('\n')
                gyroUpTo = t
            }
            lines.append("f,").append(f.stamp).append(',').append(f.start).append(',').append(f.exposure).append(',').append(f.skew)
                .append(',').append(micro(f.amount))
            quat(lines, f.steadied)
            quat(lines, f.middle)
            lines.append(',').append(takeNs / 1000).append(',').append(drawNs / 1000).append(',').append(behind).append(',').append(filled)
                .append(',').append(waitedMs).append(',').append(held).append(',').append(f.iso).append(',').append(f.aeState).append('\n')
        }

        private fun micro(v: Double) = Math.round(v * 1e6)
        private fun quat(lines: StringBuilder, q: Quat?) {
            lines.append(',').append(micro(q?.w ?: 0.0)).append(',').append(micro(q?.x ?: 0.0)).append(',').append(micro(q?.y ?: 0.0))
                .append(',').append(micro(q?.z ?: 0.0))
        }

        fun close() {
            val all = synchronized(this) { text.toString() }
            runCatching { writer.execute { runCatching { file.writeText(all) } } }
        }
    }

    @Volatile private var log: Log? = null

    private fun openLog() {
        closeLog()
        // Only in test builds: the released app keeps no log.
        if (!app.kompakt.cameraplus.BuildConfig.DEBUG) return
        val dir = logDir ?: return
        val name = java.text.SimpleDateFormat("yyyyMMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        log = Log(File(dir, "steady_$name.csv"))
        // The last five recordings' logs are plenty.
        runCatching {
            writer.execute {
                runCatching { dir.mkdirs(); dir.listFiles()?.sortedByDescending { it.name }?.drop(4)?.forEach { it.delete() } }
            }
        }
    }

    private fun closeLog() {
        val l = log ?: return
        log = null
        l.close()
    }

    /** A compiled vertex and fragment shader pair. */
    private class Program(vertex: String, fragment: String) {
        val id: Int = GLES20.glCreateProgram()
        private val pos: Int
        private val tc: Int
        private val uniforms = HashMap<String, Int>()

        init {
            GLES20.glAttachShader(id, shader(GLES20.GL_VERTEX_SHADER, vertex))
            GLES20.glAttachShader(id, shader(GLES20.GL_FRAGMENT_SHADER, fragment))
            GLES20.glLinkProgram(id)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(id, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader didn't link: " + GLES20.glGetProgramInfoLog(id) }
            pos = GLES20.glGetAttribLocation(id, "aPos")
            tc = GLES20.glGetAttribLocation(id, "aTc")
        }

        fun use() = GLES20.glUseProgram(id)
        fun uniform(name: String) = uniforms.getOrPut(name) { GLES20.glGetUniformLocation(id, name) }

        /** Points the attributes at [positions] and [coords] (two floats each). */
        fun attribs(positions: FloatBuffer, coords: FloatBuffer) {
            positions.position(0)
            coords.position(0)
            GLES20.glEnableVertexAttribArray(pos)
            GLES20.glVertexAttribPointer(pos, 2, GLES20.GL_FLOAT, false, 0, positions)
            GLES20.glEnableVertexAttribArray(tc)
            GLES20.glVertexAttribPointer(tc, 2, GLES20.GL_FLOAT, false, 0, coords)
        }

        private fun shader(type: Int, source: String): Int {
            val s = GLES20.glCreateShader(type)
            GLES20.glShaderSource(s, source)
            GLES20.glCompileShader(s)
            val ok = IntArray(1)
            GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0)
            check(ok[0] != 0) { "Shader didn't compile: " + GLES20.glGetShaderInfoLog(s) }
            return s
        }
    }

    companion object {
        /** How far the recording is zoomed in for room to steady it: it shows the middle 80% of the camera's frame. */
        const val ZOOM = 1.25f
        /** The camera's buffers held at most (3 MB each at 1080p): 0.67 s at 30 fps, those the GPU is still reading, and a few to spare. */
        private const val SLOTS = 26
        /** The mesh's squares across and down. */
        private const val GRID = 16
        /** A frame at 30 fps. */
        private const val FRAME_NS = 33_333_333L
        /** About eight minutes of log. */
        private const val LOG_CHARS = 6_000_000
        /** The most missed frames filled in one gap (a third of a second). */
        private const val MOST_FILLED = 10
        /** How far behind its look-ahead a frame can be drawn and still have the frames missed after it filled (ns). */
        private const val LATE_NS = 400_000_000L
        /** With no new frames for this long, the camera has stopped sending them: the frames waiting are recorded (ms). */
        private const val FLUSH_MS = 600L
        /** The viewfinder's pictures while recording: their size (9:16, upright) and how often (ms). */
        private const val PICTURE_WIDTH = 360
        private const val PICTURE_HEIGHT = 640
        private const val PICTURE_MS = 300L

        private fun failure(cause: Throwable) = ProcessingException().apply { initCause(cause) }

        /** What to add to a timestamp to put it on the boot clock: the camera and sensors may use the uptime clock. */
        private fun toBoot(stamp: Long): Long {
            val mono = System.nanoTime()
            val boot = SystemClock.elapsedRealtimeNanos()
            return if (abs(boot - stamp) <= abs(mono - stamp)) 0L else boot - mono
        }

        /**
         * The texture matrix a SurfaceTexture would report for the camera's frames, which CameraX builds its own on:
         * Android's camera service marks each frame to be turned by the sensor's orientation, and GL's rows run upward
         * (GLConsumer's arithmetic). For the Kompakt's 270° sensor that's u = t, v = s.
         */
        fun cameraMatrix(orientation: Int, out: FloatArray) {
            // u = a·s + b·t + c, v = d·s + e·t + f
            val (a, b, c, d, e, f) = when (((orientation % 360) + 360) % 360) {
                90 -> Six(0f, -1f, 1f, -1f, 0f, 1f)
                180 -> Six(-1f, 0f, 1f, 0f, 1f, 0f)
                270 -> Six(0f, 1f, 0f, 1f, 0f, 0f)
                else -> Six(1f, 0f, 0f, 0f, -1f, 1f)
            }
            out.fill(0f)
            out[0] = a; out[4] = b; out[12] = c
            out[1] = d; out[5] = e; out[13] = f
            out[10] = 1f; out[15] = 1f
        }

        private data class Six(val a: Float, val b: Float, val c: Float, val d: Float, val e: Float, val f: Float)

        private fun floats(vararg v: Float): FloatBuffer =
            ByteBuffer.allocateDirect(v.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply { put(v); position(0) }

        private const val VERTEX = """
attribute vec4 aPos;
attribute vec2 aTc;
varying highp vec2 vTc;
void main() { gl_Position = aPos; vTc = aTc; }
"""
        // Straight from the camera's buffer (the GPU turns its YUV into RGB as it reads).
        private const val WARP = """#extension GL_OES_EGL_image_external : require
precision mediump float;
uniform samplerExternalOES uTex;
varying highp vec2 vTc;
void main() { gl_FragColor = vec4(texture2D(uTex, vTc).rgb, 1.0); }
"""
    }
}
