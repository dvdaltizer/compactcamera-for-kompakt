package app.kompakt.cameraplus.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.QrActions
import app.kompakt.cameraplus.QrCode

/** A QR code found in the picture, as one line in a pill ("QR  example.com  ›"); tapping it opens [QrSheet]. */
@Composable
fun QrPill(code: QrCode, modifier: Modifier = Modifier, onOpen: () -> Unit) {
    val openLabel = stringResource(R.string.qr_open_action)
    val described = stringResource(R.string.qr_pill_description, stringResource(code.kind), code.short)
    Box(modifier.widthIn(max = 320.dp).tap(openLabel, onClick = onOpen)
        .semantics { contentDescription = described }) { Pill("QR  ${code.short}  ›") }
}

/**
 * What a QR code holds and what the phone can do with it (Open, Join, Call, Message, Add contact, Map), then Copy,
 * then Cancel, as one of Mudita's bottom sheets. [note] gets a short word to show afterwards ("COPIED").
 */
@Composable
fun QrSheet(code: QrCode, onClose: () -> Unit, note: (String) -> Unit) {
    val context = LocalContext.current
    // Whatever a code holds, the sheet opens: at worst with Copy alone.
    val actions = remember(code) { runCatching { QrActions.of(context, code) }.getOrDefault(emptyList()) }
    val cantOpen = stringResource(R.string.qr_cant_open)
    val copied = stringResource(R.string.qr_copied)
    val password = (code as? QrCode.Wifi)?.password?.let { stringResource(R.string.qr_wifi_password, it) }
    BottomSheet(stringResource(code.kind), onDismiss = onClose, line = when (code) {
        is QrCode.Wifi -> code.ssid + (password?.let { "\n$it" } ?: "")
        else -> code.raw
    }) {
        for (a in actions) SheetButton(a.label, filled = false) {
            onClose()
            runCatching { context.startActivity(a.intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { note(cantOpen) }
        }
        SheetButton(stringResource(if (code is QrCode.Wifi && code.password != null) R.string.qr_copy_password else R.string.qr_copy), filled = false) {
            QrActions.copy(context, code)
            onClose()
            note(copied)
        }
        SheetButton(stringResource(R.string.qr_cancel), filled = true, onClick = onClose)
    }
}
