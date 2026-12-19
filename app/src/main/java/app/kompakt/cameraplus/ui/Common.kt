package app.kompakt.cameraplus.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.selection.selectable
import androidx.compose.ui.res.stringResource
import app.kompakt.cameraplus.R
import com.mudita.mmd.components.text.TextMMD

/** No ripple: Mudita's own apps show nothing while a control is held, and act when the finger lifts. */
@Composable
fun Modifier.tap(label: String? = null, enabled: Boolean = true, onClick: () -> Unit): Modifier =
    clickable(remember { MutableInteractionSource() }, indication = null, enabled = enabled, role = Role.Button, onClickLabel = label, onClick = onClick)

/**
 * The header, as in Mudita's own apps (SMS, Notes, Phone): a bold title on the left, plain icons on the right,
 * and a thick rule underneath. Sub-screens get ← at the left.
 */
@Composable
fun Header(title: String, onBack: (() -> Unit)? = null, close: Boolean = false, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(Space.Header).padding(start = if (onBack != null) 0.dp else Space.Margin, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        // Multi-select swaps ← for ✕, as in Mudita's Notes.
        val backLabel = stringResource(if (close) R.string.common_done_selecting else R.string.common_back)
        if (onBack != null) Box(Modifier.width(Space.BackSlot).fillMaxHeight().tap(backLabel, onClick = onBack)
            .semantics { contentDescription = backLabel }, contentAlignment = Alignment.CenterStart) {
            if (close) Box(Modifier.padding(start = 18.dp)) { GlyphIcon(Glyph.Close, 28.dp) } else BackArrow()
        }
        TextMMD(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontSize = 26.sp,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }
    Box(Modifier.fillMaxWidth().height(Space.Rule).background(Color.Black))
}

/** MuditaOS's ←: a long, thin arrow (35 × 31 px, 3 px lines), 25 px from the edge. */
@Composable
private fun BackArrow() {
    Canvas(Modifier.padding(start = 19.dp).size(width = 26.dp, height = 23.dp)) {
        val w = 2.25.dp.toPx()
        val mid = size.height / 2
        drawLine(Color.Black, Offset(w / 2, mid), Offset(size.width, mid), w, StrokeCap.Square)
        drawLine(Color.Black, Offset(w / 2, mid), Offset(mid, w / 2), w, StrokeCap.Square)
        drawLine(Color.Black, Offset(w / 2, mid), Offset(mid, size.height - w / 2), w, StrokeCap.Square)
    }
}

enum class Glyph { Albums, Lock, Fingerprint, Sliders, History, Mic, Send, Stop, Plus, Photo, Camera, Close, Check, Trash, Flash, FlashOff, FlashAuto, Search, Pencil, Video, Info, Play, Pause, TextScan, Share, Timer }

/** A header icon: 48 dp target, 28 dp glyph. */
@Composable
fun TopIcon(glyph: Glyph, description: String, ink: Color = Color.Black, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).tap(description, onClick = onClick).semantics { contentDescription = description },
        contentAlignment = Alignment.Center) { GlyphIcon(glyph, 28.dp, ink) }
}

/** Mudita's "add" button: a white plus on a black rounded square, in a 48 dp target. */
@Composable
fun AddSquare(label: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).tap(label, onClick = onClick).semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Box(Modifier.size(32.dp).background(Color.Black, RoundedCornerShape(7.dp)), contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(16.dp)) {
                val w = 2.25.dp.toPx()
                drawLine(Color.White, Offset(size.width / 2, 0f), Offset(size.width / 2, size.height), w)
                drawLine(Color.White, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), w)
            }
        }
    }
}

/** Line glyphs drawn to one stroke weight (8.5% of their size). */
@Composable
fun GlyphIcon(glyph: Glyph, size: Dp, ink: Color = Color.Black) {
    Canvas(Modifier.size(size)) {
        val w = this.size.width
        val line = w * 0.085f
        val stroke = Stroke(width = line, cap = StrokeCap.Round)
        // What's under the glyph, for the gaps cut into it (white ink is drawn on the black camera body).
        val paper = if (ink == Color.White) Color.Black else Color.White
        fun l(x1: Float, y1: Float, x2: Float, y2: Float) = drawLine(ink, Offset(w * x1, w * y1), Offset(w * x2, w * y2), line, StrokeCap.Round)
        when (glyph) {
            // Mudita's settings icon (not a gear), inset to match round glyphs' optical size.
            Glyph.Sliders -> for ((y, x) in listOf(0.24f to 0.64f, 0.50f to 0.36f, 0.76f to 0.60f)) {
                l(0.12f, y, 0.88f, y)
                drawCircle(paper, radius = w * 0.10f, center = Offset(w * x, w * y))
                drawCircle(ink, radius = w * 0.10f, center = Offset(w * x, w * y), style = Stroke(line))
            }
            // A clock face with an arrow turning back round it: earlier chats.
            Glyph.History -> {
                drawArc(ink, startAngle = 200f, sweepAngle = 300f, useCenter = false,
                    topLeft = Offset(w * 0.14f, w * 0.14f), size = Size(w * 0.72f, w * 0.72f), style = stroke)
                l(0.16f, 0.38f, 0.08f, 0.23f)
                l(0.16f, 0.38f, 0.32f, 0.34f)
                l(0.50f, 0.30f, 0.50f, 0.52f)
                l(0.50f, 0.52f, 0.64f, 0.62f)
            }
            Glyph.Mic -> {
                drawRoundRect(ink, topLeft = Offset(w * 0.36f, w * 0.08f), size = Size(w * 0.28f, w * 0.50f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.14f), style = stroke)
                drawArc(ink, startAngle = 0f, sweepAngle = 180f, useCenter = false,
                    topLeft = Offset(w * 0.22f, w * 0.22f), size = Size(w * 0.56f, w * 0.52f), style = stroke)
                l(0.50f, 0.74f, 0.50f, 0.90f)
                l(0.34f, 0.90f, 0.66f, 0.90f)
            }
            // The paper plane on Mudita's SMS send key.
            Glyph.Send -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.12f, w * 0.14f); lineTo(w * 0.90f, w * 0.50f); lineTo(w * 0.12f, w * 0.86f)
                    lineTo(w * 0.26f, w * 0.50f); close()
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                l(0.26f, 0.50f, 0.56f, 0.50f)
            }
            Glyph.Stop -> drawRect(ink, topLeft = Offset(w * 0.27f, w * 0.27f), size = Size(w * 0.46f, w * 0.46f))
            Glyph.Plus -> { l(0.50f, 0.14f, 0.50f, 0.86f); l(0.14f, 0.50f, 0.86f, 0.50f) }
            Glyph.Close -> { l(0.22f, 0.22f, 0.78f, 0.78f); l(0.78f, 0.22f, 0.22f, 0.78f) }
            // Notes' search: a round lens and a handle to the lower right.
            Glyph.Search -> {
                drawCircle(ink, radius = w * 0.30f, center = Offset(w * 0.43f, w * 0.43f), style = stroke)
                l(0.65f, 0.65f, 0.88f, 0.88f)
            }
            // Notes' pencil, leaning to the right, its tip at the lower left.
            Glyph.Pencil -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.70f, w * 0.10f); lineTo(w * 0.90f, w * 0.30f); lineTo(w * 0.34f, w * 0.86f)
                    lineTo(w * 0.10f, w * 0.90f); lineTo(w * 0.14f, w * 0.66f); close()
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                l(0.58f, 0.22f, 0.78f, 0.42f)
            }
            Glyph.Check -> { l(0.18f, 0.52f, 0.40f, 0.76f); l(0.40f, 0.76f, 0.84f, 0.22f) }
            // A bin with its lid and two lines, as on Mudita Camera's delete key.
            Glyph.Trash -> {
                l(0.16f, 0.24f, 0.84f, 0.24f)
                l(0.38f, 0.24f, 0.40f, 0.12f); l(0.40f, 0.12f, 0.60f, 0.12f); l(0.60f, 0.12f, 0.62f, 0.24f)
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.24f, w * 0.24f); lineTo(w * 0.29f, w * 0.88f); lineTo(w * 0.71f, w * 0.88f); lineTo(w * 0.76f, w * 0.24f)
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                l(0.43f, 0.40f, 0.44f, 0.72f); l(0.57f, 0.40f, 0.56f, 0.72f)
            }
            // A lightning bolt; crossed out when the flash is off, with a small A when it's automatic.
            Glyph.Flash, Glyph.FlashOff, Glyph.FlashAuto -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.58f, w * 0.08f); lineTo(w * 0.24f, w * 0.56f); lineTo(w * 0.48f, w * 0.56f)
                    lineTo(w * 0.42f, w * 0.92f); lineTo(w * 0.76f, w * 0.44f); lineTo(w * 0.52f, w * 0.44f); close()
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                if (glyph == Glyph.FlashOff) {
                    drawLine(paper, Offset(w * 0.14f, w * 0.14f), Offset(w * 0.86f, w * 0.86f), line * 2.6f)
                    l(0.14f, 0.14f, 0.86f, 0.86f)
                }
                if (glyph == Glyph.FlashAuto) {
                    l(0.68f, 0.94f, 0.81f, 0.62f); l(0.81f, 0.62f, 0.94f, 0.94f); l(0.72f, 0.84f, 0.90f, 0.84f)
                }
            }
            // A framed picture with a hill and the sun, like SMS's image key.
            Glyph.Photo -> {
                drawRoundRect(ink, topLeft = Offset(w * 0.12f, w * 0.12f), size = Size(w * 0.76f, w * 0.76f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.12f), style = stroke)
                drawCircle(ink, radius = w * 0.07f, center = Offset(w * 0.64f, w * 0.36f), style = stroke)
                l(0.14f, 0.72f, 0.38f, 0.50f)
                l(0.38f, 0.50f, 0.62f, 0.74f)
                l(0.54f, 0.66f, 0.66f, 0.56f)
                l(0.66f, 0.56f, 0.86f, 0.74f)
            }
            // A camera body with its lens and the bump on top.
            Glyph.Camera -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.10f, w * 0.30f); lineTo(w * 0.33f, w * 0.30f); lineTo(w * 0.40f, w * 0.18f)
                    lineTo(w * 0.60f, w * 0.18f); lineTo(w * 0.67f, w * 0.30f); lineTo(w * 0.90f, w * 0.30f)
                    lineTo(w * 0.90f, w * 0.82f); lineTo(w * 0.10f, w * 0.82f); close()
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                drawCircle(ink, radius = w * 0.15f, center = Offset(w * 0.50f, w * 0.55f), style = stroke)
            }
            // A video camera: a body with the lens hood opening to the right.
            Glyph.Video -> {
                drawRoundRect(ink, topLeft = Offset(w * 0.08f, w * 0.28f), size = Size(w * 0.56f, w * 0.44f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = stroke)
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.64f, w * 0.44f); lineTo(w * 0.92f, w * 0.30f); lineTo(w * 0.92f, w * 0.70f); lineTo(w * 0.64f, w * 0.56f)
                }
                drawPath(p, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
            }
            // Albums: two photos, one behind the other.
            Glyph.Albums -> {
                drawRoundRect(ink, topLeft = Offset(w * 0.24f, w * 0.10f), size = Size(w * 0.64f, w * 0.56f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = stroke)
                drawRoundRect(paper, topLeft = Offset(w * 0.10f, w * 0.30f), size = Size(w * 0.64f, w * 0.58f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f))
                drawRoundRect(ink, topLeft = Offset(w * 0.10f, w * 0.30f), size = Size(w * 0.64f, w * 0.58f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = stroke)
                l(0.14f, 0.80f, 0.34f, 0.60f); l(0.34f, 0.60f, 0.52f, 0.78f); l(0.46f, 0.72f, 0.56f, 0.64f); l(0.56f, 0.64f, 0.70f, 0.78f)
            }
            // A fingerprint: arcs one inside another.
            Glyph.Fingerprint -> {
                for ((i, r) in listOf(0.40f, 0.30f, 0.20f, 0.10f).withIndex()) {
                    val sweep = 200f - i * 20f
                    drawArc(ink, 270f - sweep / 2, sweep, false, topLeft = Offset(w * (0.5f - r), w * (0.56f - r)),
                        size = Size(w * 2 * r, w * 2 * r), style = stroke)
                }
                l(0.50f, 0.50f, 0.50f, 0.74f)
            }
            // A padlock.
            Glyph.Lock -> {
                drawRoundRect(ink, topLeft = Offset(w * 0.18f, w * 0.44f), size = Size(w * 0.64f, w * 0.46f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(w * 0.08f), style = stroke)
                drawArc(ink, 180f, 180f, false, topLeft = Offset(w * 0.30f, w * 0.10f), size = Size(w * 0.40f, w * 0.44f), style = stroke)
                l(0.30f, 0.32f, 0.30f, 0.44f); l(0.70f, 0.32f, 0.70f, 0.44f)
                l(0.50f, 0.60f, 0.50f, 0.74f)
            }
            // Details: an i in a circle.
            Glyph.Info -> {
                drawCircle(ink, radius = w * 0.38f, center = Offset(w * 0.5f, w * 0.5f), style = stroke)
                l(0.50f, 0.46f, 0.50f, 0.70f)
                drawCircle(ink, radius = line * 0.75f, center = Offset(w * 0.5f, w * 0.32f))
            }
            Glyph.Play -> {
                val p = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.30f, w * 0.18f); lineTo(w * 0.82f, w * 0.50f); lineTo(w * 0.30f, w * 0.82f); close()
                }
                drawPath(p, ink)
            }
            // Text in a photo: corner marks round three lines, like a viewfinder over a page.
            Glyph.TextScan -> {
                for ((x, y, dx, dy) in listOf(listOf(0.12f, 0.12f, 1f, 1f), listOf(0.88f, 0.12f, -1f, 1f),
                        listOf(0.12f, 0.88f, 1f, -1f), listOf(0.88f, 0.88f, -1f, -1f))) {
                    l(x, y, x + 0.2f * dx, y)
                    l(x, y, x, y + 0.2f * dy)
                }
                l(0.32f, 0.38f, 0.68f, 0.38f)
                l(0.32f, 0.50f, 0.68f, 0.50f)
                l(0.32f, 0.62f, 0.56f, 0.62f)
            }
            // Share: an arrow rising out of an open tray.
            Glyph.Share -> {
                val tray = androidx.compose.ui.graphics.Path().apply {
                    moveTo(w * 0.30f, w * 0.40f); lineTo(w * 0.18f, w * 0.40f); lineTo(w * 0.18f, w * 0.88f)
                    lineTo(w * 0.82f, w * 0.88f); lineTo(w * 0.82f, w * 0.40f); lineTo(w * 0.70f, w * 0.40f)
                }
                drawPath(tray, ink, style = Stroke(line, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round))
                l(0.50f, 0.10f, 0.50f, 0.62f)
                l(0.50f, 0.10f, 0.34f, 0.26f)
                l(0.50f, 0.10f, 0.66f, 0.26f)
            }
            // The self-timer: a stopwatch, its button on top and its hand at the start.
            Glyph.Timer -> {
                drawCircle(ink, radius = w * 0.34f, center = Offset(w * 0.50f, w * 0.57f), style = stroke)
                l(0.50f, 0.12f, 0.50f, 0.23f)
                l(0.40f, 0.12f, 0.60f, 0.12f)
                l(0.50f, 0.57f, 0.50f, 0.38f)
                l(0.76f, 0.26f, 0.82f, 0.20f)
            }
            Glyph.Pause -> {
                drawRect(ink, topLeft = Offset(w * 0.26f, w * 0.20f), size = Size(w * 0.16f, w * 0.60f))
                drawRect(ink, topLeft = Offset(w * 0.58f, w * 0.20f), size = Size(w * 0.16f, w * 0.60f))
            }
        }
    }
}

/** The fine dotted line Mudita's lists use between rows: black, 3 px on, 2 px off. */
@Composable
fun Dotted(modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(1.dp)) {
        drawLine(Color.Black, Offset(0f, 0.5f), Offset(size.width, 0.5f), strokeWidth = 1f,
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3f, 2f)))
    }
}

/** A row's dotted divider: from under its text to just short of the scroll bar. */
@Composable
fun RowDivider(start: Dp = Space.Margin) = Dotted(Modifier.padding(start = start, end = Space.DividerEnd))

/** The title, the current value under it, and ›. One row, so a page never splits it. */
@Composable
fun SettingsLink(title: String, value: String?, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.Row).tap(title, onClick = onClick).padding(start = Space.Margin, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(top = 10.dp, bottom = 10.dp, end = 8.dp)) {
            // Two lines each, for languages that say it in more words and for larger text.
            TextMMD(title, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!value.isNullOrBlank()) TextMMD(value, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        TextMMD("›", style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(end = 8.dp))
    }
    RowDivider()
}

/**
 * One choice, measured from Mudita's System Language list: a 35 px circle (3 px ring, 19 px dot) from the 16 dp margin,
 * the label at 80 px, the dotted line from 76 px. The row is the control, so a screen reader reads the label and
 * whether it's chosen; the circle is only a picture (MMD's RadioButtonMMD is smaller, and took taps of its own).
 */
@Composable
fun ChoiceRow(label: String, selected: Boolean, detail: String? = null, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.Row)
        .selectable(selected, remember { MutableInteractionSource() }, indication = null, role = Role.RadioButton, onClick = onClick)
        .semantics(mergeDescendants = true) {}.padding(end = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(60.dp).padding(start = Space.Margin), contentAlignment = Alignment.CenterStart) { RadioCircle(selected) }
        Column(Modifier.padding(vertical = 10.dp)) {
            TextMMD(label, style = reading(), fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal)
            if (detail != null) TextMMD(detail, style = MaterialTheme.typography.bodyLarge)
        }
    }
    RowDivider(start = 57.dp)
}

/** Mudita's radio circle: 26 dp (35 px) with a 3 px ring, and a 19 px dot when chosen. */
@Composable
fun RadioCircle(selected: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier.size(26.dp)) {
        val ring = 2.25.dp.toPx()
        drawCircle(Color.Black, radius = (size.minDimension - ring) / 2, style = Stroke(ring))
        if (selected) drawCircle(Color.Black, radius = 7.dp.toPx())
    }
}

/** A fact, as in Mudita's About: a small bold label over the value. */
@Composable
fun ValueRow(label: String, value: String) {
    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}
        .padding(start = Space.Margin, end = Space.Margin, top = 12.dp, bottom = 10.dp)) {
        TextMMD(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        TextMMD(value, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 2.dp))
    }
    RowDivider()
}

/**
 * Text to read, at the size of Mudita's Notes and SMS (about 20 sp on lines 34 px apart); the app's smaller body
 * style felt cramped on the Kompakt.
 */
@Composable
fun reading(): androidx.compose.ui.text.TextStyle =
    MaterialTheme.typography.bodyLarge.copy(fontSize = 20.sp, lineHeight = 25.5.sp, color = Color.Black)

@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    TextMMD(text, style = reading(), modifier = modifier.padding(horizontal = Space.Margin, vertical = 14.dp))
}

/**
 * A key in the composer, sized from Mudita's SMS app: a 48 dp target holding a borderless glyph, or (Send) a 39 dp
 * outlined rounded square; [filled] shows a toggle that's on (listening).
 */
@Composable
fun Key(glyph: Glyph, description: String, boxed: Boolean = false, filled: Boolean = false, state: String? = null,
        enabled: Boolean = true, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(9.dp)
    Box(modifier.size(48.dp).alpha(if (enabled) 1f else 0.3f)
        .tap(description, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = description; if (state != null) stateDescription = state },
        contentAlignment = Alignment.Center) {
        Box(Modifier.size(39.dp).then(when {
            filled -> Modifier.background(Color.Black, shape)
            boxed -> Modifier.border(1.5.dp, Color.Black, shape)
            else -> Modifier
        }), contentAlignment = Alignment.Center) {
            GlyphIcon(glyph, if (boxed) 24.dp else 26.dp, if (filled) Color.White else Color.Black)
        }
    }
}
