package app.kompakt.cameraplus.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.kompakt.cameraplus.R
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** How the phone leans, from gravity: [degrees] off level (whole degrees), or null lying flat. */
object Tilting {
    /** Counts as level within this many degrees. */
    const val LEVEL = 1

    /**
     * The angle of the true horizon on the screen, in whole degrees clockwise (0 held upright and level; turning
     * the phone clockwise turns the horizon the other way), from the gravity sensor's x and y; null when the phone
     * is near flat and there's no horizon to show.
     */
    fun upAngle(x: Float, y: Float, z: Float): Int? = upDegrees(x, y, z)?.roundToInt()

    /** [upAngle] before rounding. */
    fun upDegrees(x: Float, y: Float, z: Float): Float? {
        val g = sqrt(x * x + y * y + z * z)
        if (g < 1f || sqrt(x * x + y * y) < g * 0.35f) return null
        // The sensor reads positive along whichever axis points up (x to the phone's right, y to its top).
        return Math.toDegrees(atan2(x.toDouble(), y.toDouble())).toFloat()
    }

    /**
     * The whole degree to show for a reading of [degrees], given the one shown: it moves only once the reading is
     * [STICK] past it, so a reading trembling at the half degree doesn't redraw the panel back and forth.
     */
    fun shown(shown: Int?, degrees: Float?): Int? = when {
        degrees == null -> null
        shown != null && abs(degrees - shown) < STICK -> shown
        else -> degrees.roundToInt()
    }

    private const val STICK = 0.8f

    /** How far [up] is from the nearest way of holding the phone (upright, sideways, upside down): −45 to 45. */
    fun offLevel(up: Int): Int {
        var d = ((up % 90) + 90) % 90
        if (d > 45) d -= 90
        return d
    }
}

/**
 * A level across the middle of the picture: a fixed mark at each side and a line through the centre that leans
 * as the phone does. When it's level the line runs straight into the marks and turns solid black on white.
 * Turning a degree at a time keeps the E Ink panel from redrawing for every tremble.
 */
@Composable
fun Level() {
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var up by remember { mutableStateOf<Int?>(null) }
    DisposableEffect(context, owner) {
        // The accelerometer as it comes, smoothed a little, and only while Camera is on screen (see Gravity).
        val gravity = app.kompakt.cameraplus.Gravity(context) { g ->
            val next = Tilting.shown(up, Tilting.upDegrees(g[0], g[1], g[2]))
            if (next != up) up = next
        }
        gravity.start(owner)
        onDispose { gravity.stop() }
    }
    val angle = up ?: return
    val off = Tilting.offLevel(angle)
    val level = abs(off) <= Tilting.LEVEL
    // The horizon runs across whichever way the phone is held: across for upright, down the screen for sideways.
    val base = angle - off
    val words = if (level) stringResource(R.string.camera_level) else pluralStringResource(R.plurals.camera_off_level, abs(off), abs(off))
    Canvas(Modifier.fillMaxSize().semantics { contentDescription = words }) {
        val c = Offset(size.width / 2, size.height / 2)
        val half = minOf(size.width, size.height) * 0.30f
        val gap = 10.dp.toPx()
        val mark = 22.dp.toPx()
        fun dir(deg: Int): Offset {
            val r = Math.toRadians(deg.toDouble())
            // A line at right angles to "up".
            return Offset(cos(r).toFloat(), sin(r).toFloat())
        }
        fun line(a: Offset, b: Offset, w: Float, ink: Color) = drawLine(ink, a, b, w, StrokeCap.Round)
        val thin = 2.dp.toPx()
        val thick = 4.dp.toPx()
        // The fixed marks at each side, where level is.
        val f = dir(base)
        for (s in listOf(-1f, 1f)) {
            val a = c + f * (s * (half + gap))
            val b = c + f * (s * (half + gap + mark))
            line(a, b, thick + 2.dp.toPx(), Color.Black)
            line(a, b, thick, Color.White)
        }
        // The line that leans with the phone.
        val m = dir(angle)
        val w = if (level) thick else thin
        line(c - m * half, c + m * half, w + 2.dp.toPx(), if (level) Color.White else Color.Black)
        line(c - m * half, c + m * half, w, if (level) Color.Black else Color.White)
    }
}
