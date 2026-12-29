package app.kompakt.cameraplus.ui

import android.content.res.Resources
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.Albums
import app.kompakt.cameraplus.Locked
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Shot
import app.kompakt.cameraplus.Shots
import com.mudita.mmd.components.text.TextMMD

/** The Locked album's id, beside the user's albums and Albums.IMPORTED. */
const val LOCKED = "locked"

/** A folder album's id: the folder's path after this ("folder:Pictures/Screenshots/"). */
const val FOLDER = "folder:"

/** For tests: what the Gallery holds, for counting and covers. */
internal var albumsOverride: List<Shot>? = null

/** One album row's facts: what it's called, a line under it, and a photo for its cover. */
private class Row(val id: String?, val name: String, val line: String, val cover: Shot?, val glyph: Glyph? = null)

/** "12 photos and 3 videos", "12 photos", "3 videos" or "Empty", in the phone's language. */
private fun countLine(res: Resources, shots: List<Shot>): String {
    if (shots.isEmpty()) return res.getString(R.string.albums_empty)
    val videos = shots.count { it.video }
    val photos = shots.size - videos
    val photoWords = res.getQuantityString(R.plurals.albums_count_photos, photos, photos)
    val videoWords = res.getQuantityString(R.plurals.albums_count_videos, videos, videos)
    return when {
        videos == 0 -> photoWords
        photos == 0 -> videoWords
        else -> res.getString(R.string.albums_count_photos_and_videos, photoWords, videoWords)
    }
}

/** Every album's row: all photos, Imported (once something's imported), the user's albums, then Locked. */
@Composable
private fun rememberRows(): List<Row>? {
    val albums by Albums.all.collectAsState()
    val res = LocalContext.current.resources
    val rows by produceState<List<Row>?>(null, albums) {
        val everything = albumsOverride ?: runCatching { Shots.everywhere() }.getOrDefault(emptyList())
        val all = if (albumsOverride != null) everything else everything.filter { it.folder?.startsWith("${Shots.DIR}/") == true }
        val byId = everything.associateBy { Albums.idOf(it) }
        fun members(id: String) = Albums.get(id)?.members.orEmpty().mapNotNull { byId[it] }
        val out = mutableListOf(Row(null, res.getString(R.string.albums_all_photos), countLine(res, all), all.firstOrNull()))
        members(Albums.IMPORTED).takeIf { it.isNotEmpty() }?.let {
            out += Row(Albums.IMPORTED, res.getString(R.string.albums_imported), countLine(res, it), it.firstOrNull())
        }
        for (a in Albums.mine()) members(a.id).let { out += Row(a.id, a.name, countLine(res, it), it.firstOrNull()) }
        // The phone's other pictures, each folder an album of its own: screenshots, downloads and the like.
        for ((path, shots) in Shots.folders(everything)) out += Row(FOLDER + path, Shots.folderName(path), countLine(res, shots), shots.firstOrNull())
        val locked = Locked.count()
        val lockedLine = if (locked == 0) res.getString(R.string.locked_row_empty)
            else res.getQuantityString(R.plurals.albums_items, locked, locked) + " · " + res.getString(R.string.locked_pin_or_fingerprint)
        out += Row(LOCKED, res.getString(R.string.locked_name), lockedLine, null, Glyph.Lock)
        value = out
    }
    return rows
}

/** One album in a list: its cover (or a glyph), its name in bold and what it holds. */
@Composable
private fun AlbumRow(row: Row, label: String, onClick: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.weight(1f).fillMaxWidth().tap(label, onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.padding(start = Space.Margin, end = 14.dp).size(width = 76.dp, height = 57.dp)
                .then(if (row.cover == null) Modifier.border(2.dp, Color.Black) else Modifier), contentAlignment = Alignment.Center) {
                row.cover?.let { c ->
                    val thumb by picture(c, 160)
                    thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                } ?: GlyphIcon(row.glyph ?: Glyph.Albums, 28.dp)
            }
            Column(Modifier.weight(1f).padding(end = 12.dp)) {
                TextMMD(row.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, fontSize = 22.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                TextMMD(row.line, style = MaterialTheme.typography.bodyLarge, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.Black))
    }
}

/** Rows paged six at a time, with Mudita's page bar under them. */
@Composable
private fun <T> PagedRows(items: List<T>, modifier: Modifier, row: @Composable (T) -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    val per = 6
    val pages = ((items.size + per - 1) / per).coerceAtLeast(1)
    val shownPage = page.coerceIn(0, pages - 1)
    val next by rememberUpdatedState { if (shownPage < pages - 1) page = shownPage + 1 }
    val back by rememberUpdatedState { if (shownPage > 0) page = shownPage - 1 }
    Column(modifier) {
        Column(Modifier.weight(1f).fillMaxWidth().sideSwipes(next, back)) {
            val shown = items.drop(shownPage * per).take(per)
            for (r in 0 until per) Box(Modifier.weight(1f).fillMaxWidth()) { shown.getOrNull(r)?.let { row(it) } }
        }
        if (pages > 1) SideBar(shownPage, pages, onBack = back, onNext = next) else Box(Modifier.fillMaxWidth().height(53.dp))
    }
}

/** Albums: all photos, Imported, the user's own, the phone's other folders (Screenshots, Downloads…), and Locked; + makes a new one. */
@Composable
fun AlbumsScreen(nav: Nav) {
    var naming by remember { mutableStateOf(false) }
    if (naming) {
        NameEntry(stringResource(R.string.albums_new), "", stringResource(R.string.albums_create), onCancel = { naming = false }) { name ->
            naming = false
            nav.album = Albums.create(name).id
            nav.open(Screen.Album)
        }
        return
    }
    val rows = rememberRows()
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(stringResource(R.string.albums_title), onBack = { nav.back() }) { AddSquare(stringResource(R.string.albums_new)) { naming = true } }
        rows?.let { list ->
            PagedRows(list, Modifier.weight(1f).fillMaxWidth()) { row ->
                AlbumRow(row, stringResource(R.string.albums_open, row.name)) {
                    if (row.id == null) { nav.back() } else { nav.album = row.id; nav.open(Screen.Album) }
                }
            }
        }
    }
}

/**
 * Where to put [count] selected photos: a new album, one of the user's albums, or Locked; inside an album, also
 * out of it. [onPick] gets the album's id (LOCKED for Locked, null to take them out of [current]).
 */
@Composable
internal fun AlbumPicker(count: Int, current: String?, onCancel: () -> Unit, onPick: (String?) -> Unit) {
    var naming by remember { mutableStateOf(false) }
    BackHandler { if (naming) naming = false else onCancel() }
    if (naming) {
        NameEntry(stringResource(R.string.albums_new), "", stringResource(R.string.albums_create), onCancel = { naming = false }) { name ->
            onPick(Albums.create(name).id)
        }
        return
    }
    val albums by Albums.all.collectAsState()
    val res = LocalContext.current.resources
    val rows = remember(albums, current) {
        buildList {
            add(Row("new", res.getString(R.string.albums_new), res.getString(R.string.albums_new_detail), null, Glyph.Plus))
            current?.takeIf { it != LOCKED && !it.startsWith(FOLDER) }?.let { c ->
                val takeOut = Albums.get(c)?.name?.let { res.getString(R.string.albums_take_out_of, it) } ?: res.getString(R.string.albums_take_out_of_this)
                add(Row("out", takeOut, res.getString(R.string.albums_take_out_detail), null, Glyph.Close))
            }
            for (a in Albums.mine()) if (a.id != current) {
                add(Row(a.id, a.name, res.getQuantityString(R.plurals.albums_items, a.members.size, a.members.size), null, Glyph.Albums))
            }
            if (current != LOCKED) add(Row(LOCKED, res.getString(R.string.locked_name), res.getString(R.string.locked_picker_detail), null, Glyph.Lock))
        }
    }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(pluralStringResource(R.plurals.albums_put_in, count, count), onBack = onCancel, close = true)
        PagedRows(rows, Modifier.weight(1f).fillMaxWidth()) { row ->
            AlbumRow(row, row.name) {
                when (row.id) { "new" -> naming = true; "out" -> onPick(null); else -> onPick(row.id) }
            }
        }
    }
}

/**
 * A name to type, for a new album or a renamed one: the keyboard opens, and Done (or the button) keeps it. Settings use it
 * for other things too, with their own [label], [limit] and [keyboard], and [blank] where nothing is an answer.
 */
@Composable
internal fun NameEntry(title: String, initial: String, action: String, onCancel: () -> Unit, label: String = stringResource(R.string.albums_name_label),
                       limit: Int = 40, keyboard: KeyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                       blank: Boolean = false, onDone: (String) -> Unit) {
    var text by remember { mutableStateOf(initial) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    BackHandler { onCancel() }
    fun done() { if (blank || text.isNotBlank()) onDone(text.trim()) }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(title, onBack = onCancel)
        Column(Modifier.fillMaxWidth().padding(start = Space.Margin, end = Space.Margin, top = 24.dp)) {
            TextMMD(label, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
            BasicTextField(text, { text = it.take(limit) }, singleLine = true,
                textStyle = TextStyle(fontSize = 24.sp, color = Color.Black),
                keyboardOptions = keyboard.copy(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { done() }),
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp).focusRequester(focus))
            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(2.dp).background(Color.Black))
            Box(Modifier.padding(top = 28.dp)) { SheetButton(action, filled = true) { done() } }
        }
    }
}
