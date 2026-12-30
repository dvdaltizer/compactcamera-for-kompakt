package app.kompakt.cameraplus.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.KameraPlusApp
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Shots
import app.kompakt.cameraplus.Steadiness
import app.kompakt.cameraplus.VideoFocus
import app.kompakt.cameraplus.VideoSize
import app.kompakt.cameraplus.Where
import com.mudita.mmd.components.switcher.SwitchMMD
import com.mudita.mmd.components.text.TextMMD

@Composable
internal fun Page(title: String, nav: Nav, content: PagedScope.() -> Unit) {
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(title, onBack = { nav.back() })
        PagedColumn(Modifier.fillMaxSize(), content = content)
    }
}

/**
 * A setting that's on or off, with Mudita's switch and an optional line under it. The whole row is the switch, so a
 * screen reader reads the label with On or Off; Mudita's switch is only its picture and takes no taps of its own.
 */
@Composable
internal fun SwitchRow(label: String, checked: Boolean, detail: String? = null, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = Space.Row)
        .toggleable(checked, remember { MutableInteractionSource() }, indication = null, role = Role.Switch, onValueChange = onChange)
        .semantics(mergeDescendants = true) {}
        .padding(start = Space.Margin, end = Space.Margin), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            TextMMD(label, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
            // Five lines: other languages say "Pause viewfinder"'s line in more words than English does.
            if (detail != null) TextMMD(detail, style = MaterialTheme.typography.bodyLarge, maxLines = 5, overflow = TextOverflow.Ellipsis)
        }
        SwitchMMD(checked = checked, onCheckedChange = null)
    }
    RowDivider()
}

/** The camera's settings: what's over the picture, what happens after a shot, video, and location. */
@Composable
fun SettingsScreen(nav: Nav) {
    val context = LocalContext.current
    val grid by KameraPlusApp.prefs.grid.collectAsState()
    val qr by KameraPlusApp.prefs.qr.collectAsState()
    val level by KameraPlusApp.prefs.level.collectAsState()
    val review by KameraPlusApp.prefs.review.collectAsState()
    val location by KameraPlusApp.prefs.location.collectAsState()
    val videoSize by KameraPlusApp.prefs.videoSize.collectAsState()
    val steady by KameraPlusApp.prefs.steady.collectAsState()
    // Redraw after the permission prompt.
    var asked by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        asked++
        if (Where.allowed(context)) KameraPlusApp.prefs.setLocation(true)
    }
    val locationAllowed = remember(asked) { Where.allowed(context) }
    Page(stringResource(R.string.settings_title), nav) {
        item { SwitchRow(stringResource(R.string.settings_grid), grid) { KameraPlusApp.prefs.setGrid(it) } }
        item { SwitchRow(stringResource(R.string.settings_level), level) { KameraPlusApp.prefs.setLevel(it) } }
        item { SwitchRow(stringResource(R.string.settings_show_each_shot), review) { KameraPlusApp.prefs.setReview(it) } }
        item { SwitchRow(stringResource(R.string.settings_scan_qr), qr) { KameraPlusApp.prefs.setQr(it) } }
        item {
            SwitchRow(stringResource(R.string.settings_location), location && locationAllowed,
                stringResource(if (location && locationAllowed) R.string.settings_location_on_detail
                else R.string.settings_location_off_detail)) { on ->
                if (on && !locationAllowed) ask.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                else KameraPlusApp.prefs.setLocation(on)
            }
        }
        item {
            SettingsLink(stringResource(R.string.settings_video),
                videoSize.title + " · " + stringResource(R.string.settings_fps, 30) + " · " + stringResource(steady.title)) { nav.open(Screen.Video) }
        }
        // "Immich" is the server software's name, the same in every language.
        item { SettingsLink("Immich", immichState()) { nav.open(Screen.Immich) } }
        item { SettingsLink(stringResource(R.string.settings_coffee), stringResource(R.string.settings_coffee_detail)) { nav.open(Screen.Coffee) } }
        item { SettingsLink(stringResource(R.string.settings_about), appVersion()) { nav.open(Screen.About) } }
    }
}

@Composable
fun VideoScreen(nav: Nav) {
    val size by KameraPlusApp.prefs.videoSize.collectAsState()
    val focus by KameraPlusApp.prefs.videoFocus.collectAsState()
    val steady by KameraPlusApp.prefs.steady.collectAsState()
    val canStabilize by Shots.stabilizes.collectAsState()
    val pause by KameraPlusApp.prefs.pauseViewfinder.collectAsState()
    Page(stringResource(R.string.settings_video_title), nav) {
        for (v in VideoSize.entries) item(v.name) {
            ChoiceRow(v.title, v == size, v.detail + " · " + stringResource(R.string.settings_fps, 30)) { KameraPlusApp.prefs.setVideoSize(v) }
        }
        item("steadyTitle") { SectionTitle(stringResource(R.string.settings_stabilization)) }
        // Standard only when the camera has said it can.
        for (s in Steadiness.entries) if (s != Steadiness.Standard || canStabilize != false) item(s.name) {
            ChoiceRow(stringResource(s.title), s == steady, stringResource(s.detail)) { KameraPlusApp.prefs.setSteady(s) }
        }
        if (steady == Steadiness.Smooth) item("pause") {
            SwitchRow(stringResource(R.string.settings_pause_viewfinder), pause, stringResource(R.string.settings_pause_viewfinder_detail)) {
                KameraPlusApp.prefs.setPauseViewfinder(it)
            }
        }
        item("focusTitle") { SectionTitle(stringResource(R.string.settings_focus_exposure)) }
        for (f in VideoFocus.entries) item(f.name) {
            ChoiceRow(stringResource(f.title), f == focus, stringResource(f.detail)) { KameraPlusApp.prefs.setVideoFocus(f) }
        }
    }
}

@Composable
internal fun SectionTitle(text: String) {
    TextMMD(text, style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
        fontSize = 22.sp, modifier = Modifier.padding(start = Space.Margin, top = Space.Section, bottom = 4.dp))
}

@Composable
fun AboutScreen(nav: Nav) {
    // The privacy policy, terms and licences are all here in full, readable with no connection.
    Page(stringResource(R.string.about_title), nav) {
        // The app's name, its maker and the address are the same in every language.
        item { ValueRow(stringResource(R.string.about_app), "CompactCamera") }
        item { ValueRow(stringResource(R.string.about_version), appVersion()) }
        item { ValueRow(stringResource(R.string.about_made_by), "Slow Pixels (David Altizer)") }
        item { ValueRow(stringResource(R.string.about_questions), "david@slowpixels.com") }
        item { ValueRow(stringResource(R.string.about_photos), stringResource(R.string.about_photos_value)) }
        item { ValueRow(stringResource(R.string.about_privacy), stringResource(R.string.about_privacy_value)) }
        item { SettingsLink(stringResource(Document.Privacy.title), null) { nav.open(Screen.Privacy) } }
        item { SettingsLink(stringResource(Document.Terms.title), null) { nav.open(Screen.Terms) } }
        item { SettingsLink(stringResource(Document.Licences.title), null) { nav.open(Screen.Licences) } }
        item { SettingsLink(stringResource(R.string.settings_coffee), null) { nav.open(Screen.Coffee) } }
        item {
            Column(Modifier.fillMaxWidth().padding(horizontal = Space.Margin, vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                for (line in listOf(stringResource(R.string.about_made_with_love), stringResource(R.string.about_bible_verse), "2026")) {
                    TextMMD(line, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(4.dp))
                }
            }
        }
    }
}

@Composable
private fun appVersion(): String {
    val context = LocalContext.current
    return remember {
        @Suppress("DEPRECATION")
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
    }
}
