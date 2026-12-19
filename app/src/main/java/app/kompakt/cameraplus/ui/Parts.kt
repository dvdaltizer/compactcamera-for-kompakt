package app.kompakt.cameraplus.ui

import android.app.Activity
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.layout
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Shot
import app.kompakt.cameraplus.Thumbs
import com.mudita.mmd.components.text.TextMMD

/** Mudita Camera's white bar under the picture: 152 px. */
val CameraBar = 114.dp

/** Mudita Camera's side keys: a 76 px outlined circle with a line glyph. */
@Composable
fun CircleKey(glyph: Glyph, description: String, state: String? = null, enabled: Boolean = true, onClick: () -> Unit) {
    // White inside, so it also reads over the picture.
    val turn = LocalTurn.current
    Box(Modifier.size(57.dp).alpha(if (enabled) 1f else 0.3f).background(Color.White, CircleShape).border(2.25.dp, Color.Black, CircleShape)
        .tap(description, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = description; if (state != null) stateDescription = state },
        contentAlignment = Alignment.Center) { Box(Modifier.graphicsLayer { rotationZ = turn }) { GlyphIcon(glyph, 28.dp) } }
}

/**
 * The self-timer key: the stopwatch when it's off, else its seconds ("3s", "10s"), in a round key like the others.
 * Each tap steps to the next setting.
 */
@Composable
fun TimerKey(seconds: Int, onClick: () -> Unit) {
    val turn = LocalTurn.current
    val said = if (seconds == 0) stringResource(R.string.common_timer_off) else pluralStringResource(R.plurals.common_timer_seconds, seconds, seconds)
    Box(Modifier.size(57.dp).background(Color.White, CircleShape).border(2.25.dp, Color.Black, CircleShape)
        .tap(said, onClick = onClick).semantics { contentDescription = said },
        contentAlignment = Alignment.Center) {
        Box(Modifier.graphicsLayer { rotationZ = turn }) {
            if (seconds == 0) GlyphIcon(Glyph.Timer, 28.dp)
            else TextMMD("${seconds}s", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 20.sp)
        }
    }
}

/** The seconds left before the timer takes the shot, large in a white circle in the middle of the picture. */
@Composable
fun Countdown(seconds: Int, modifier: Modifier = Modifier) {
    val turn = LocalTurn.current
    Box(modifier.size(136.dp).background(Color.White, CircleShape).border(3.dp, Color.Black, CircleShape)
        .semantics { contentDescription = "$seconds"; liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite },
        contentAlignment = Alignment.Center) {
        TextMMD("$seconds", modifier = Modifier.graphicsLayer { rotationZ = turn }, style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold, fontSize = 72.sp)
    }
}

/**
 * How far the camera's controls are turned so they read upright to someone holding the phone sideways (degrees, see
 * Tilt.turn): keys' glyphs and pills turn in place, the layout stays, as on an iPhone. 0 elsewhere.
 */
val LocalTurn = androidx.compose.runtime.staticCompositionLocalOf { 0f }

/** Lays the content out turned by [degrees] (0 or ±90), taking the turned shape's room, so it lines up along a side. */
fun Modifier.quarterTurn(degrees: Float): Modifier = if (degrees == 0f) this else layout { m, c ->
    val p = m.measure(androidx.compose.ui.unit.Constraints(maxWidth = c.maxHeight, maxHeight = c.maxWidth))
    layout(p.height, p.width) { p.placeWithLayer((p.height - p.width) / 2, (p.width - p.height) / 2) { rotationZ = degrees } }
}

enum class ShutterKind { Photo, Record, Stop, Review }

/**
 * Mudita Camera's shutter: a thick ring around a black disc (112 and 86 px). For video the disc carries a white
 * dot, and while recording it's a black square (stop). After a shot it becomes an outlined circle with ✓.
 */
@Composable
fun Shutter(kind: ShutterKind, description: String, enabled: Boolean, onClick: () -> Unit) {
    Box(Modifier.size(84.dp).alpha(if (enabled) 1f else 0.3f).tap(description, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(84.dp)) {
            val ring = 4.5.dp.toPx()
            // White underneath, so it also reads over the picture in Video.
            drawCircle(Color.White, radius = size.minDimension / 2)
            drawCircle(Color.Black, radius = size.minDimension / 2 - ring / 2, style = Stroke(ring))
            val inner = 64.5.dp.toPx() / 2
            when (kind) {
                ShutterKind.Photo -> drawCircle(Color.Black, radius = inner)
                ShutterKind.Record -> {
                    drawCircle(Color.Black, radius = inner)
                    drawCircle(Color.White, radius = inner * 0.34f)
                }
                ShutterKind.Stop -> {
                    val side = inner * 1.05f
                    drawRoundRect(Color.Black, topLeft = androidx.compose.ui.geometry.Offset(center.x - side / 2, center.y - side / 2),
                        size = androidx.compose.ui.geometry.Size(side, side), cornerRadius = androidx.compose.ui.geometry.CornerRadius(5.dp.toPx()))
                }
                ShutterKind.Review -> drawCircle(Color.Black, radius = inner - 1.dp.toPx(), style = Stroke(2.25.dp.toPx()))
            }
        }
        if (kind == ShutterKind.Review) GlyphIcon(Glyph.Check, 34.dp)
    }
}

/** Mudita Camera's "Photo saved": bold words in a white pill with a black outline, over the picture. */
@Composable
fun Pill(text: String, modifier: Modifier = Modifier) {
    val turn = LocalTurn.current
    Box(modifier.quarterTurn(turn).background(Color.White, RoundedCornerShape(50)).border(2.25.dp, Color.Black, RoundedCornerShape(50))
        .padding(horizontal = 14.dp, vertical = 6.dp)) {
        TextMMD(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** For tests: draws pictures without the phone's photo store. */
internal var pictureLoader: ((Shot, Int) -> ImageBitmap?)? = null

/** A photo or a video's first frame, loaded off the main thread at about [side] px (see [Thumbs]). */
@Composable
fun picture(shot: Shot, side: Int): State<ImageBitmap?> = produceState<ImageBitmap?>(null, shot, side) {
    // produceState keeps its value across keys: clear it, or a new shot shows the last one until it loads.
    value = null
    pictureLoader?.let { value = it(shot, side); return@produceState }
    value = Thumbs.of(shot, side)?.asImageBitmap()
}

/**
 * Mudita's finished and empty state (Software Update's "up to date"): a 64 dp tile, a bold headline, a plain line,
 * then whatever comes next, all centred.
 */
@Composable
fun Centred(glyph: Glyph, title: String, line: String?, more: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxWidth().padding(horizontal = Space.Margin), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(40.dp))
        Box(Modifier.size(64.dp).border(2.25.dp, Color.Black, RoundedCornerShape(14.dp)), contentAlignment = Alignment.Center) { GlyphIcon(glyph, 36.dp) }
        Spacer(Modifier.height(32.dp))
        TextMMD(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontSize = 26.sp, textAlign = TextAlign.Center)
        if (line != null) TextMMD(line, style = MaterialTheme.typography.bodyLarge, fontSize = 22.sp, lineHeight = 28.sp,
            textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp))
        Spacer(Modifier.height(24.dp))
        more()
    }
}

/** A full-width sheet button: outlined for the action, filled black for the safe choice (Cancel). */
@Composable
fun SheetButton(text: String, filled: Boolean, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.fillMaxWidth().height(48.dp)
        .then(if (filled) Modifier.background(Color.Black, shape) else Modifier.border(2.25.dp, Color.Black, shape))
        .tap(text, onClick = onClick).semantics { contentDescription = text }, contentAlignment = Alignment.Center) {
        TextMMD(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 22.sp,
            color = if (filled) Color.White else Color.Black)
    }
}

/**
 * Mudita's confirmation sheet (Notes' "Create new"): a thick rule over a white sheet at the bottom, the screen
 * above still showing; tapping it closes the sheet. A centred bold title, then the buttons, Cancel last.
 */
@Composable
fun BottomSheet(title: String, onDismiss: () -> Unit, line: String? = null, buttons: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        // The screen above stays visible, and tapping it closes the sheet, as in Mudita's; named for a screen reader.
        val close = stringResource(R.string.common_close)
        Box(Modifier.weight(1f).fillMaxWidth().tap(close, onClick = onDismiss).semantics { contentDescription = close })
        Box(Modifier.fillMaxWidth().height(Space.Rule).background(Color.Black))
        Column(Modifier.fillMaxWidth().background(Color.White).padding(start = 12.dp, end = 12.dp, top = 28.dp, bottom = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
            TextMMD(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontSize = 26.sp,
                textAlign = TextAlign.Center, modifier = Modifier.padding(bottom = if (line == null) 8.dp else 0.dp))
            if (line != null) TextMMD(line, style = MaterialTheme.typography.bodyLarge, fontSize = 22.sp, lineHeight = 28.sp,
                textAlign = TextAlign.Center, maxLines = 3, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(bottom = 8.dp))
            buttons()
        }
    }
}

/**
 * A word in an outlined box at the right of a header, as Mudita's App Layout has ("Preview"): drawn 36 dp high, a 3 px
 * line, 9 dp corners, bold. It takes taps over 48 dp, the box centred in it.
 */
@Composable
fun HeaderButton(text: String, enabled: Boolean = true, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(Modifier.padding(end = 4.dp).height(48.dp).tap(text, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = text }, contentAlignment = Alignment.Center) {
        Box(Modifier.height(36.dp).border(2.25.dp, Color.Black, shape).padding(horizontal = 10.dp), contentAlignment = Alignment.Center) {
            TextMMD(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 18.sp)
        }
    }
}
