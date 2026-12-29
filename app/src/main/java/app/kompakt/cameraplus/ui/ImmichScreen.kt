package app.kompakt.cameraplus.ui

import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import app.kompakt.cameraplus.Immich
import app.kompakt.cameraplus.R

private enum class Typing { Server, Key, Days }

/** How sending to Immich is going, in a few words: off, all sent, how many are waiting, or what's wrong. */
@Composable
internal fun immichState(): String {
    val server by Immich.server.collectAsState()
    val key by Immich.key.collectAsState()
    val waiting by Immich.waiting.collectAsState()
    val trouble by Immich.trouble.collectAsState()
    return when {
        server.isEmpty() || key.isEmpty() -> stringResource(R.string.immich_off)
        trouble != null -> stringResource(trouble!!.words)
        waiting > 0 -> pluralStringResource(R.plurals.immich_waiting, waiting, waiting)
        else -> stringResource(R.string.immich_all_sent)
    }
}

/**
 * Sending to the user's own Immich server: its address and an API key turn it on. The rest shows once both are there:
 * what may use mobile data, and what's deleted where.
 */
@Composable
fun ImmichScreen(nav: Nav) {
    val server by Immich.server.collectAsState()
    val key by Immich.key.collectAsState()
    val photos by Immich.photosOnMobile.collectAsState()
    val videos by Immich.videosOnMobile.collectAsState()
    val deleteAfter by Immich.deleteAfter.collectAsState()
    val days by Immich.days.collectAsState()
    val deleting by Immich.deleting.collectAsState()
    var typing by remember { mutableStateOf<Typing?>(null) }
    // The address and key are tried as soon as both are typed, and again when the state is tapped.
    var tries by remember { mutableIntStateOf(0) }
    var trying by remember { mutableStateOf(false) }
    LaunchedEffect(tries) { if (tries > 0) { trying = true; Immich.test(); trying = false } }

    val save = stringResource(R.string.gallery_rename_save)
    val plain = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri)
    when (typing) {
        Typing.Server -> return NameEntry(stringResource(R.string.immich_server), server, save, onCancel = { typing = null },
            label = stringResource(R.string.immich_server_label), limit = 200, keyboard = plain, blank = true) { Immich.setServer(it); typing = null; tries++ }
        Typing.Key -> return NameEntry(stringResource(R.string.immich_key), key, save, onCancel = { typing = null },
            label = stringResource(R.string.immich_key_label), limit = 200, keyboard = plain, blank = true) { Immich.setKey(it); typing = null; tries++ }
        Typing.Days -> return NameEntry(stringResource(R.string.immich_days), "$days", save, onCancel = { typing = null },
            label = stringResource(R.string.immich_days_label), limit = 4, keyboard = KeyboardOptions(keyboardType = KeyboardType.Number)) { typed ->
            typed.toIntOrNull()?.let { Immich.setDays(it) }; typing = null
        }
        null -> {}
    }

    Page("Immich", nav) {
        item("server") { SettingsLink(stringResource(R.string.immich_server), server.ifEmpty { stringResource(R.string.immich_server_detail) }) { typing = Typing.Server } }
        item("key") {
            SettingsLink(stringResource(R.string.immich_key), if (key.isEmpty()) stringResource(R.string.immich_key_detail) else "•••• " + key.takeLast(4)) { typing = Typing.Key }
        }
        if (server.isNotEmpty() && key.isNotEmpty()) {
            item("state") {
                SettingsLink(stringResource(R.string.immich_state), if (trying) stringResource(R.string.immich_trying) else immichState()) { if (!trying) tries++ }
            }
            item("photos") { SwitchRow(stringResource(R.string.immich_photos_mobile), photos, stringResource(if (photos) R.string.immich_mobile_on else R.string.immich_mobile_off)) { Immich.setPhotosOnMobile(it) } }
            item("videos") { SwitchRow(stringResource(R.string.immich_videos_mobile), videos, stringResource(if (videos) R.string.immich_mobile_on else R.string.immich_mobile_off)) { Immich.setVideosOnMobile(it) } }
            item("after") { SwitchRow(stringResource(R.string.immich_delete_after), deleteAfter, stringResource(R.string.immich_delete_after_detail)) { Immich.setDeleteAfter(it) } }
            if (deleteAfter) item("days") { SettingsLink(stringResource(R.string.immich_days), pluralStringResource(R.plurals.immich_days_count, days, days)) { typing = Typing.Days } }
            item("deleting") { SectionTitle(stringResource(R.string.immich_deleting)) }
            for (d in Immich.Deleting.entries) item(d.name) { ChoiceRow(stringResource(d.title), d == deleting) { Immich.setDeleting(d) } }
        }
    }
}
