package app.kompakt.cameraplus.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.Locked
import app.kompakt.cameraplus.R
import com.mudita.mmd.components.text.TextMMD
import kotlinx.coroutines.delay

/** For tests: whether the pad acts as if a fingerprint is set up. */
internal var fingerprintOverride: Boolean? = null

/**
 * The Locked album's PIN pad, as the phone's own: dots for the digits typed, then 1–9, 0 and ⌫ in big keys.
 * With [set], a new PIN is chosen (4 to 8 digits, Next, then the same again); otherwise the PIN opens the album,
 * checked as its last digit is typed, with the fingerprint asked for first and its key bottom left. "Forgot the
 * PIN?" lets the phone's own lock set a new one. [onDone] once the album is open.
 */
@Composable
internal fun PinPad(set: Boolean, title: String, onBack: () -> Unit, onDone: () -> Unit) {
    val context = LocalContext.current
    var setting by remember { mutableStateOf(set) }
    var digits by remember { mutableStateOf("") }
    var first by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var waiting by remember { mutableLongStateOf(Locked.waitMs()) }
    val fingerprint = !setting && (fingerprintOverride ?: Locked.fingerprint(context))
    LaunchedEffect(Unit) { if (fingerprint && fingerprintOverride == null) Locked.askFingerprint(context) { ok -> if (ok) onDone() } }
    // One redraw when the wait is over, not a countdown: the panel stays still meanwhile.
    LaunchedEffect(waiting) { if (waiting > 0) { delay(waiting); waiting = Locked.waitMs() } }
    BackHandler { onBack() }
    // Before the very first PIN: what Locked means for the photos, once, with a way out.
    var warned by remember { mutableStateOf(!set || Locked.hasPin()) }
    if (!warned) {
        Column(Modifier.fillMaxSize().background(Color.White)) {
            Header(title, onBack = onBack)
            Centred(Glyph.Lock, stringResource(R.string.locked_warning_title), stringResource(R.string.locked_warning_line)) {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    SheetButton(stringResource(R.string.locked_choose_pin_button), filled = false) { warned = true }
                    SheetButton(stringResource(R.string.locked_cancel), filled = true) { onBack() }
                }
            }
        }
        return
    }
    val length = if (setting) first?.length else Locked.pinLength()
    // Words set from the keys' handlers, read here while composing.
    val wrongPin = stringResource(R.string.locked_wrong_pin)
    val noMatch = stringResource(R.string.locked_no_match)
    val noPhoneLock = stringResource(R.string.locked_forgot_no_phone_lock)

    fun typed(d: Char) {
        if (waiting > 0 || digits.length >= (length ?: 8)) return
        digits += d
        note = null
        if (!setting && digits.length == length) {
            if (Locked.tryPin(digits)) onDone()
            else { digits = ""; waiting = Locked.waitMs(); note = wrongPin }
        } else if (setting && first != null && digits.length == first!!.length) {
            if (digits == first) { Locked.setPin(digits); Locked.open.value = true; onDone() }
            else { first = null; digits = ""; note = noMatch }
        }
    }

    val heading = stringResource(when { setting && first == null -> R.string.locked_choose_pin; setting -> R.string.locked_enter_again; else -> R.string.locked_enter_pin })
    val line = when {
        // Said once, never counted down (that would redraw the panel every second): seconds for a short wait, the
        // time of day for a long one.
        waiting in 1..60_000 -> ((waiting + 999) / 1000).toInt().let { pluralStringResource(R.plurals.locked_wait_seconds, it, it) }
        waiting > 0 -> stringResource(R.string.locked_wait_until,
            android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(System.currentTimeMillis() + waiting + 59_999)))
        note != null -> note!!
        setting && first == null -> stringResource(if (Locked.phoneLock(context)) R.string.locked_pin_rule_phone_lock else R.string.locked_pin_rule_no_phone_lock)
        setting -> stringResource(R.string.locked_same_again)
        fingerprint -> stringResource(R.string.locked_or_fingerprint)
        else -> " "
    }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(title, onBack = onBack)
        Column(Modifier.weight(1f).fillMaxWidth().padding(top = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            TextMMD(heading, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, fontSize = 26.sp)
            TextMMD(line, style = MaterialTheme.typography.bodyLarge, fontSize = 18.sp, textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp, start = 16.dp, end = 16.dp))
            // A dot for each digit: hollow ones still to type when the length is known.
            Row(Modifier.padding(top = 16.dp).height(20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically) {
                for (i in 0 until (length ?: digits.length.coerceAtLeast(4))) {
                    val filled = i < digits.length
                    Box(Modifier.size(16.dp).then(if (filled) Modifier.background(Color.Black, CircleShape)
                        else Modifier.border(2.dp, Color.Black, CircleShape)))
                }
            }
            Column(Modifier.padding(top = 18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                for (row in listOf("123", "456", "789")) Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (d in row) Key(d.toString()) { typed(d) }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    when {
                        setting && first == null -> Key(stringResource(R.string.locked_next), small = true, enabled = digits.length >= 4) {
                            if (digits.length >= 4) { first = digits; digits = "" }
                        }
                        fingerprint -> Key(null, glyph = Glyph.Fingerprint, label = stringResource(R.string.locked_use_fingerprint)) {
                            Locked.askFingerprint(context) { ok -> if (ok) onDone() }
                        }
                        else -> Box(Modifier.size(width = 96.dp, height = 62.dp))
                    }
                    Key("0") { typed('0') }
                    Key("⌫", label = stringResource(R.string.locked_delete_digit)) { digits = digits.dropLast(1) }
                }
            }
            if (!setting) Box(Modifier.padding(top = 14.dp).tap(stringResource(R.string.locked_forgot)) {
                if (Locked.phoneLock(context)) Locked.askPhone(context) { ok -> if (ok) { setting = true; first = null; digits = ""; note = null } }
                else note = noPhoneLock
            }.padding(8.dp)) {
                TextMMD(stringResource(R.string.locked_forgot), style = MaterialTheme.typography.bodyLarge, fontSize = 18.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
}

/** One key of the pad: a digit (or word, or glyph) in an outlined rounded box. */
@Composable
private fun Key(text: String?, small: Boolean = false, enabled: Boolean = true, glyph: Glyph? = null, label: String? = null, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(Modifier.size(width = 96.dp, height = 62.dp).border(2.25.dp, if (enabled) Color.Black else Color(0xFFAAAAAA), shape)
        .tap(label ?: text, onClick = onClick).semantics { contentDescription = label ?: text ?: "" },
        contentAlignment = Alignment.Center) {
        if (glyph != null) GlyphIcon(glyph, 32.dp)
        else TextMMD(text ?: "", style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            fontSize = if (small) 20.sp else 30.sp, color = if (enabled) Color.Black else Color(0xFFAAAAAA))
    }
}
