package app.kompakt.cameraplus.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.Find
import app.kompakt.cameraplus.Finds
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.TextReader
import com.mudita.mmd.components.text.TextMMD
import kotlinx.coroutines.delay

/** For tests: text to show instead of reading a photo. */
internal var textOverride: String? = null

/**
 * The text in a photo (or the part zoomed into), read on the phone. What's useful in it comes first, each opening a
 * sheet of what can be done with it (Call, Message, Add to contacts, Map, Open); then all the text, which can be
 * selected and copied a piece at a time, or all at once with Copy all.
 */
@Composable
fun TextScreen(zoomed: Boolean, source: suspend () -> Bitmap?, onBack: () -> Unit) {
    val context = LocalContext.current
    val text by produceState<String?>(textOverride) {
        if (value == null) value = runCatching { source()?.let { TextReader.read(it) } }.getOrNull() ?: ""
    }
    val finds = remember(text) { text?.let { Finds.all(it) }.orEmpty() }
    var open by remember { mutableStateOf<Find?>(null) }
    val copiedNote = stringResource(R.string.text_copied_note)
    val cantOpen = stringResource(R.string.text_cant_open)
    val clipLabel = stringResource(R.string.text_clip_label)
    var note by remember { mutableStateOf<String?>(null) }
    // Counted, so copying again while "COPIED" still shows keeps it up for its full time.
    var noted by remember { mutableIntStateOf(0) }
    LaunchedEffect(note, noted) { if (note != null) { delay(3000); note = null } }
    // Android 12 says nothing when something is copied: Copy all turns to "Copied", where the eye already is, and the
    // pill says it too (and is read out by a screen reader).
    fun copy(t: String) {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(clipLabel, t))
        note = copiedNote
        noted++
    }
    Box(Modifier.fillMaxSize().background(Color.White)) {
        Column(Modifier.fillMaxSize()) {
            Header(stringResource(if (zoomed) R.string.text_title_in_view else R.string.text_title), onBack = onBack) {
                val t = text
                if (!t.isNullOrEmpty()) HeaderButton(stringResource(if (note == copiedNote) R.string.text_copied else R.string.text_copy_all)) { copy(t) }
            }
            val t = text
            when {
                t == null -> Centred(Glyph.TextScan, stringResource(R.string.text_reading), null)
                t.isEmpty() -> Centred(Glyph.TextScan, stringResource(R.string.text_none),
                    stringResource(if (zoomed) R.string.text_none_zoomed_hint else R.string.text_none_hint))
                else -> SelectionContainer(Modifier.fillMaxSize()) {
                    // The photo's text, read as one piece: no scroll bar, the words get the full width.
                    PagedColumn(Modifier.fillMaxSize(), scrollBar = false, sliver = 0.dp) {
                        for ((i, f) in finds.withIndex()) item("find$i") { SettingsLink(stringResource(f.kind.title), f.text) { open = f } }
                        item("all") {
                            TextMMD(stringResource(R.string.text_all), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 22.sp,
                                modifier = Modifier.padding(start = Space.Margin, top = if (finds.isEmpty()) 12.dp else Space.Section, bottom = 4.dp))
                        }
                        // One item a paragraph, so a page turn never cuts one in half.
                        for ((i, para) in t.split("\n\n").withIndex()) item("p$i") {
                            TextMMD(para, style = reading(), modifier = Modifier.fillMaxWidth()
                                .padding(start = Space.Margin, end = Space.Margin, top = 6.dp, bottom = 10.dp))
                        }
                    }
                }
            }
        }
        note?.let { Pill(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 24.dp)
            .semantics { liveRegion = androidx.compose.ui.semantics.LiveRegionMode.Polite }) }
        open?.let { f ->
            val actions = remember(f) { f.actions(context) }
            BottomSheet(stringResource(f.kind.title), onDismiss = { open = null }, line = f.text) {
                for (a in actions) SheetButton(a.label, filled = false) {
                    open = null
                    runCatching { context.startActivity(a.intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { note = cantOpen }
                }
                SheetButton(stringResource(R.string.text_copy), filled = false) { open = null; copy(f.text) }
                SheetButton(stringResource(R.string.text_cancel), filled = true) { open = null }
            }
        }
    }
}
