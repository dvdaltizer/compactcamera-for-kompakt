package app.kompakt.cameraplus.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size as GSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import app.kompakt.cameraplus.Immich
import app.kompakt.cameraplus.KameraPlusApp
import app.kompakt.cameraplus.Shot
import app.kompakt.cameraplus.Shots
import app.kompakt.cameraplus.Thumbs
import kotlinx.coroutines.launch
import app.kompakt.cameraplus.Words
import com.mudita.mmd.components.text.TextMMD
import androidx.compose.ui.unit.sp
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.runtime.mutableLongStateOf
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import androidx.compose.ui.composed
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.draw.alpha
import app.kompakt.cameraplus.Albums
import app.kompakt.cameraplus.Locked
import app.kompakt.cameraplus.QrReader
import kotlin.math.roundToInt
import app.kompakt.cameraplus.QrCode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import app.kompakt.cameraplus.R

internal const val COLUMNS = 3
internal const val ROWS = 4

/** For tests: photos and videos to show instead of asking the phone. */
internal var galleryOverride: List<Shot>? = null
internal var lockedOverride: List<Shot>? = null

/** Seeing other cameras' photos and videos too; without it Android shows the app only its own. */
private val mediaPermissions =
    if (Build.VERSION.SDK_INT >= 33) arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    else arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)

/**
 * The Gallery, as in Mudita's: everything in DCIM/Camera newest first, three across and four down, edge to edge;
 * a sideways swipe (or ◀ ▶) turns the page. Videos carry a play mark. Tap one to see it whole.
 * With [album], one album's photos instead (an album's id, Albums.IMPORTED, or LOCKED, which opens with the fingerprint).
 */
@Composable
fun GalleryScreen(nav: Nav, album: String? = null) {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { version++ }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        if (galleryOverride == null && mediaPermissions.any { ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED }) {
            ask.launch(mediaPermissions)
        }
    }
    val albums by Albums.all.collectAsState()
    val unlocked by Locked.open.collectAsState()
    val shots by produceState<List<Shot>?>(null, version, albums, unlocked, album) {
        // An album can hold photos from anywhere on the phone (a screenshot, a download), not only DCIM/Camera.
        suspend fun everything() = galleryOverride ?: runCatching { Shots.everywhere() }.getOrDefault(emptyList())
        value = when {
            album == null -> galleryOverride ?: runCatching { Shots.all() }.getOrDefault(emptyList())
            album == LOCKED -> if (unlocked) (lockedOverride ?: Locked.shots()) else emptyList()
            album.startsWith(FOLDER) -> galleryOverride ?: runCatching { Shots.inFolder(album.removePrefix(FOLDER)) }.getOrDefault(emptyList())
            else -> {
                val members = Albums.get(album)?.members.orEmpty().toSet()
                withContext(Dispatchers.IO) { everything() }.filter { Albums.idOf(it) in members }
            }
        }
    }
    // The Locked album: its PIN pad (fingerprint first) until it opens; locked again when it's left.
    val locked = album == LOCKED && !unlocked
    androidx.compose.runtime.DisposableEffect(album) { onDispose { if (album == LOCKED) Locked.open.value = false } }
    // Photos waiting to be locked while the first PIN is chosen; and the PIN being changed.
    var lockAfterPin by remember { mutableStateOf<List<Shot>?>(null) }
    var changingPin by remember { mutableStateOf(false) }
    // The phone's own lock has said it's the owner, for a Locked album whose PIN went missing.
    var ownerChecked by remember { mutableStateOf(false) }
    // Putting the selected ones in an album, or Locked; and the album's own Rename and Delete.
    var choosing by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var page by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<Int?>(null) }
    // Photos and videos on a plugged-in card or drive that aren't here yet.
    val cards = rememberCardsToImport()
    // Selecting (after the pencil): the photos and videos ticked, by address.
    var selecting by remember { mutableStateOf(false) }
    var picked by remember { mutableStateOf(setOf<android.net.Uri>()) }
    var asking by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(problem) { if (problem != null) { delay(2000); problem = null } }
    val pillLocked = stringResource(R.string.gallery_pill_locked)
    val pillNotLocked = stringResource(R.string.gallery_pill_not_locked)
    val errorLock = stringResource(R.string.gallery_error_lock)
    val pillTakenOut = stringResource(R.string.gallery_pill_taken_out)
    val pillAddedToAlbum = stringResource(R.string.gallery_pill_added_to_album)
    val pillBackInGallery = stringResource(R.string.gallery_pill_back_in_gallery)
    val pillStillLocked = stringResource(R.string.immich_pill_still_locked)
    val errorMove = stringResource(R.string.gallery_error_move)
    val errorDeleteAll = stringResource(R.string.gallery_error_delete_all)
    val lockedTitle = stringResource(R.string.gallery_locked_title)
    val nextPage = stringResource(R.string.gallery_next_page)
    val previousPage = stringResource(R.string.gallery_previous_page)
    fun stopSelecting() { selecting = false; picked = emptySet(); asking = false }
    fun deleted(gone: Collection<Shot>) { gone.forEach { Thumbs.forget(it) }; stopSelecting(); version++ }
    // Other cameras' photos: Android asks once for all of them.
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        deleted(shots.orEmpty().filter { s -> s.uri in picked })
    }
    // The same when other cameras' photos move into Locked: if Android isn't allowed to remove them, they stay put.
    val lockConfirm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        Locked.confirmed(it.resultCode == Activity.RESULT_OK)
        problem = if (it.resultCode == Activity.RESULT_OK) pillLocked else pillNotLocked
        stopSelecting(); version++
    }
    // Copies were just deleted because of Immich (deleted there, or sent long enough ago): look again, once no photo is
    // open or being selected.
    val cleared by Immich.cleared.collectAsState()
    var seen by remember { mutableIntStateOf(cleared) }
    LaunchedEffect(cleared, open == null, selecting) { if (open == null && !selecting && cleared != seen) { seen = cleared; version++ } }
    BackHandler(selecting && open == null) { if (asking) asking = false else stopSelecting() }
    var sharing by remember { mutableStateOf<List<Shot>?>(null) }
    sharing?.let { chosen -> ShareScreen(chosen, onDone = { sharing = null; stopSelecting() }); return }
    fun lockThem(chosen: List<Shot>) {
        KameraPlusApp.scope.launch {
            runCatching { Locked.lock(chosen) }
                .onSuccess { ask -> if (ask == null) { problem = pillLocked; stopSelecting(); version++ } else lockConfirm.launch(IntentSenderRequest.Builder(ask).build()) }
                .onFailure { problem = errorLock; version++ }
        }
    }
    lockAfterPin?.let { chosen ->
        if (Locked.pinMissing() && !ownerChecked) { PinMissing(onBack = { lockAfterPin = null }) { ownerChecked = true }; return }
        PinPad(set = true, title = lockedTitle, onBack = { lockAfterPin = null }) {
            lockAfterPin = null
            Locked.open.value = false
            lockThem(chosen)
        }
        return
    }
    if (changingPin) { PinPad(set = true, title = stringResource(R.string.gallery_new_pin_title), onBack = { changingPin = false }) { changingPin = false }; return }
    if (album == LOCKED && locked && Locked.pinMissing() && !ownerChecked && lockedOverride == null) {
        PinMissing(onBack = { nav.back() }) { ownerChecked = true }
        return
    }
    if (album == LOCKED && (locked || !Locked.hasPin()) && lockedOverride == null) {
        PinPad(set = !Locked.hasPin(), title = lockedTitle, onBack = { nav.back() }) { version++ }
        return
    }
    if (choosing) {
        val chosen = shots.orEmpty().filter { it.uri in picked }
        AlbumPicker(chosen.size, album, onCancel = { choosing = false }) { target ->
            choosing = false
            val ids = chosen.mapNotNull { Albums.idOf(it) }
            when (target) {
                null -> { album?.let { Albums.remove(it, ids) }; problem = pillTakenOut; stopSelecting() }
                LOCKED -> if (!Locked.hasPin()) lockAfterPin = chosen else lockThem(chosen)
                else -> { Albums.add(target, ids); problem = Albums.get(target)?.name?.let { Words.of(R.string.gallery_pill_added_to, it.uppercase()) } ?: pillAddedToAlbum; stopSelecting() }
            }
        }
        return
    }
    if (renaming) {
        NameEntry(stringResource(R.string.gallery_rename_album_title), Albums.get(album ?: "")?.name.orEmpty(), stringResource(R.string.gallery_rename_save), onCancel = { renaming = false }) { name ->
            album?.let { Albums.rename(it, name) }; renaming = false
        }
        return
    }

    val list = shots
    val at = open
    if (at != null && list != null && at in list.indices) {
        Viewer(list, at, onMove = { open = it }, onClose = { open = null }, onDeleted = { open = null; version++ })
        return
    }

    Box(Modifier.fillMaxSize().background(Color.White)) {
        Column(Modifier.fillMaxSize()) {
            if (selecting) Header(if (picked.isEmpty()) stringResource(R.string.gallery_select_title) else pluralStringResource(R.plurals.gallery_selected_count, picked.size, picked.size), onBack = { stopSelecting() }, close = true) {
                val all = list.orEmpty()
                HeaderButton(if (all.isNotEmpty() && picked.size == all.size) stringResource(R.string.gallery_select_none) else stringResource(R.string.gallery_select_all)) {
                    picked = if (picked.size == all.size) emptySet() else all.map { it.uri }.toSet()
                }
            } else Header(when {
                album == null -> stringResource(R.string.gallery_title)
                album == LOCKED -> lockedTitle
                album.startsWith(FOLDER) -> Shots.folderName(album.removePrefix(FOLDER))
                else -> Albums.get(album)?.name ?: stringResource(R.string.gallery_album_fallback)
            }, onBack = { nav.back() }) {
                // A card or drive plugged in (a USB-C reader, a camera in storage mode, the microSD slot): Import.
                if (album == null && cards) HeaderButton(stringResource(R.string.gallery_import)) { nav.open(Screen.Import) }
                if (album == null) TopIcon(Glyph.Albums, stringResource(R.string.gallery_albums)) { nav.open(Screen.Albums) }
                if (album != null && album != LOCKED && album != Albums.IMPORTED && !album.startsWith(FOLDER)) HeaderButton(stringResource(R.string.gallery_edit)) { editing = true }
                if (album == LOCKED) HeaderButton(stringResource(R.string.gallery_pin_button)) { changingPin = true }
                if (!list.isNullOrEmpty()) TopIcon(Glyph.Pencil, stringResource(R.string.gallery_select_action)) { selecting = true }
            }
            when {
                list == null -> {}
                list.isEmpty() -> Column(Modifier.fillMaxSize()) {
                    when (album) {
                        null -> Centred(Glyph.Photo, stringResource(R.string.gallery_empty_title), stringResource(R.string.gallery_empty_line))
                        LOCKED -> Centred(Glyph.Lock, stringResource(R.string.gallery_locked_empty_title), stringResource(R.string.gallery_locked_empty_line))
                        Albums.IMPORTED -> Centred(Glyph.Albums, stringResource(R.string.gallery_imported_empty_title), stringResource(R.string.gallery_imported_empty_line))
                        else -> Centred(Glyph.Albums, stringResource(R.string.gallery_album_empty_title), stringResource(R.string.gallery_album_empty_line))
                    }
                }
                else -> {
                    val pages = (list.size + COLUMNS * ROWS - 1) / (COLUMNS * ROWS)
                    val shownPage = page.coerceIn(0, pages - 1)
                    val shown = list.drop(shownPage * COLUMNS * ROWS).take(COLUMNS * ROWS)
                    val swipeNext by rememberUpdatedState { if (shownPage < pages - 1) page = shownPage + 1 }
                    val swipeBack by rememberUpdatedState { if (shownPage > 0) page = shownPage - 1 }
                    Column(Modifier.weight(1f).fillMaxWidth().sideSwipes(swipeNext, swipeBack).semantics {
                        customActions = listOf(
                            CustomAccessibilityAction(nextPage) { swipeNext(); true },
                            CustomAccessibilityAction(previousPage) { swipeBack(); true },
                        )
                    }.padding(top = 2.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (r in 0 until ROWS) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (c in 0 until COLUMNS) Box(Modifier.weight(1f).fillMaxHeight()) {
                                val index = shownPage * COLUMNS * ROWS + r * COLUMNS + c
                                shown.getOrNull(r * COLUMNS + c)?.let { shot ->
                                    val thumb by picture(shot, 160)
                                    val ticked = shot.uri in picked
                                    val tileName = if (shot.video) stringResource(R.string.gallery_tile_video, index + 1) else stringResource(R.string.gallery_tile_photo, index + 1)
                                    val tileState = if (ticked) stringResource(R.string.gallery_tile_selected) else stringResource(R.string.gallery_tile_not_selected)
                                    Box(Modifier.fillMaxSize()
                                        .tap(when { selecting -> if (ticked) stringResource(R.string.gallery_tile_unselect) else stringResource(R.string.gallery_tile_select); shot.video -> stringResource(R.string.gallery_tile_open_video); else -> stringResource(R.string.gallery_tile_open_photo) }) {
                                            if (selecting) picked = if (ticked) picked - shot.uri else picked + shot.uri else open = index
                                        }
                                        .semantics {
                                            contentDescription = tileName
                                            if (selecting) stateDescription = tileState
                                        }) {
                                        thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                                        if (shot.video) PlayMark(Modifier.align(Alignment.Center))
                                        if (selecting) Tick(ticked, Modifier.align(Alignment.TopStart).padding(6.dp))
                                    }
                                }
                            }
                        }
                    }
                    // While selecting, what to do with them (and ◀ ▶ at its ends); else the page bar. No bar when everything
                    // fits on one page; its room stays, so the grid doesn't change size.
                    val moveOut = stringResource(R.string.gallery_move_out)
                    val share = stringResource(R.string.gallery_share)
                    val toAlbum = stringResource(R.string.gallery_album_button)
                    val delete = stringResource(R.string.gallery_delete)
                    // Share only when some app can take what's picked (a mix needs one that takes both): never a
                    // button that leads nowhere.
                    val pickedKinds = list.filter { it.uri in picked }.let { c -> c.any { it.video } to c.any { !it.video } }
                    val shareable = remember(pickedKinds) {
                        val sample = list.filter { it.uri in picked }
                        sample.isEmpty() || canShare(context, sample)
                    }
                    if (selecting) SelectBar(shownPage, pages, swipeBack, swipeNext, buildList {
                        val any = picked.isNotEmpty()
                        if (album == LOCKED) {
                            add(Triple(moveOut, any) {
                                val chosen = list.filter { it.uri in picked }
                                // Immich keeps them in its locked folder: only its own PIN takes them out.
                                val locked = Immich.staysLocked(chosen)
                                KameraPlusApp.scope.launch {
                                    val moved = runCatching { Locked.unlock(chosen) }.getOrDefault(0)
                                    problem = if (moved != chosen.size) errorMove else if (locked) pillStillLocked else pillBackInGallery
                                    stopSelecting(); version++
                                }
                            })
                        } else {
                            if (shareable) add(Triple(share, any) { sharing = list.filter { it.uri in picked } })
                            add(Triple(toAlbum, any) { choosing = true })
                        }
                        add(Triple(delete, any) { asking = true })
                    })
                    else if (pages > 1) SideBar(shownPage, pages, onBack = swipeBack, onNext = swipeNext) else Box(Modifier.fillMaxWidth().height(53.dp))
                }
            }
        }
        problem?.let { Pill(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 64.dp)) }
        if (editing) {
            val name = Albums.get(album ?: "")?.name.orEmpty()
            BottomSheet(name, onDismiss = { editing = false }, line = stringResource(R.string.gallery_edit_sheet_line)) {
                SheetButton(stringResource(R.string.gallery_rename), filled = false) { editing = false; renaming = true }
                SheetButton(stringResource(R.string.gallery_delete_album), filled = false) { editing = false; album?.let { Albums.delete(it) }; nav.back() }
                SheetButton(stringResource(R.string.gallery_cancel), filled = true) { editing = false }
            }
        }
        if (asking) {
            val chosen = list.orEmpty().filter { it.uri in picked }
            val videos = chosen.count { it.video }
            val photos = chosen.size - videos
            val forGood = album == LOCKED
            val title = when {
                photos > 0 && videos > 0 -> stringResource(if (forGood) R.string.gallery_delete_both_forever else R.string.gallery_delete_both,
                    pluralStringResource(R.plurals.gallery_photo_count, photos, photos), pluralStringResource(R.plurals.gallery_video_count, videos, videos))
                videos > 0 -> pluralStringResource(if (forGood) R.plurals.gallery_delete_videos_forever else R.plurals.gallery_delete_videos, videos, videos)
                else -> pluralStringResource(if (forGood) R.plurals.gallery_delete_photos_forever else R.plurals.gallery_delete_photos, photos, photos)
            }
            BottomSheet(title, onDismiss = { asking = false }, line = deleteLine(chosen)) {
                DeleteButtons(chosen) { everywhere ->
                    asking = false
                    KameraPlusApp.scope.launch {
                        runCatching { Shots.deleteAll(chosen, everywhere) }
                            .onSuccess { ask -> if (ask == null) deleted(chosen) else confirm.launch(IntentSenderRequest.Builder(ask).build()) }
                            .onFailure { problem = errorDeleteAll; version++ }
                    }
                }
                SheetButton(stringResource(R.string.gallery_cancel), filled = true) { asking = false }
            }
        }
    }
}

/**
 * The button that deletes [shots]. When some are on the user's Immich server too, there's one for the phone alone and
 * one for both, or only the one chosen in Settings.
 */
@Composable
private fun DeleteButtons(shots: List<Shot>, onDelete: (everywhere: Boolean) -> Unit) {
    val choice = if (Immich.canDelete(shots)) Immich.deleting.value else null
    if (choice == null) SheetButton(stringResource(R.string.gallery_confirm_delete), filled = false) { onDelete(false) }
    if (choice == Immich.Deleting.Ask || choice == Immich.Deleting.Phone) SheetButton(stringResource(R.string.immich_delete_phone), filled = false) { onDelete(false) }
    if (choice == Immich.Deleting.Ask || choice == Immich.Deleting.Both) SheetButton(stringResource(R.string.immich_delete_both), filled = false) { onDelete(true) }
}

/** Said over those buttons when Immich keeps some whatever is chosen: they're in its locked folder. */
@Composable
private fun deleteLine(shots: List<Shot>): String? = if (Immich.staysLocked(shots)) stringResource(R.string.immich_stays_locked) else null

/** Mudita's square checkbox, in a tile's corner while selecting: white with a black edge, black with ✓ when ticked. */
@Composable
internal fun Tick(on: Boolean, modifier: Modifier = Modifier) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(5.dp)
    Box(modifier.size(28.dp).background(if (on) Color.Black else Color.White, shape).border(2.25.dp, Color.Black, shape),
        contentAlignment = Alignment.Center) {
        if (on) GlyphIcon(Glyph.Check, 20.dp, Color.White)
    }
}

/** A video's mark: ▶ in a white circle, small in the grid and big in the middle of a paused video. */
@Composable
internal fun PlayMark(modifier: Modifier = Modifier, big: Boolean = false) {
    Box(modifier.size(if (big) 76.dp else 36.dp).background(Color.White, CircleShape).border(if (big) 3.dp else 2.dp, Color.Black, CircleShape),
        contentAlignment = Alignment.Center) {
        GlyphIcon(Glyph.Play, if (big) 40.dp else 20.dp)
    }
}

/**
 * One photo or video, laid out as Mudita's Gallery: ✕, the date and time it was taken (tap them for its details),
 * Share and the bin over the picture as large as it fits, and under it the zoom (− 100% + and 1:1 once zoomed) or, for
 * a video, its timeline. Photos pinch and double-tap to zoom as on an iPhone; a sideways swipe with one finger at 100%
 * moves to the next or previous one. A video plays and pauses with a tap; ▶ in the middle shows while it's paused.
 */
@Composable
private fun Viewer(list: List<Shot>, at: Int, onMove: (Int) -> Unit, onClose: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    var asking by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val shot = list[at]
    // A QR code in the photo: looked for in the whole photo when it opens, and in the part being zoomed into.
    var code by remember(shot) { mutableStateOf<QrCode?>(null) }
    var codeOpen by remember(shot) { mutableStateOf(false) }
    // The text in the photo: the part zoomed into when zoomed, else the whole photo at full size.
    var reading by remember(shot) { mutableStateOf<Boolean?>(null) }
    val zoomPart = remember(shot) { arrayOfNulls<() -> android.graphics.Bitmap?>(1) }
    LaunchedEffect(shot) {
        if (shot.video || !KameraPlusApp.prefs.qr.value) return@LaunchedEffect
        val photo = withContext(Dispatchers.IO) { runCatching { Thumbs.photo(shot.uri, 1600) }.getOrNull() }
        val text = photo?.let { runCatching { QrReader.find(it) }.getOrNull() }
        if (text != null && code == null) code = QrCode.parse(text)
    }
    LaunchedEffect(problem) { if (problem != null) { delay(2000); problem = null } }
    // Another camera's photo: Android asks before it's deleted.
    val confirm = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
        if (it.resultCode == Activity.RESULT_OK) { Thumbs.forget(shot); onDeleted() }
    }
    BackHandler { when { reading != null -> reading = null; codeOpen -> codeOpen = false; asking -> asking = false; details -> details = false; else -> onClose() } }
    if (details) { Details(shot, onBack = { details = false }); return }
    reading?.let { zoomed ->
        TextScreen(zoomed, source = {
            withContext(Dispatchers.Default) { (if (zoomed) zoomPart[0]?.invoke() else null) ?: Thumbs.photo(shot.uri, 2448) }
        }, onBack = { reading = null })
        return
    }

    val next by rememberUpdatedState { if (at < list.size - 1) onMove(at + 1) }
    val back by rememberUpdatedState { if (at > 0) onMove(at - 1) }
    // A video: its player (kept while the video is open), and whether it has started at all.
    val video = remember(shot) { if (shot.video) VideoState(shot) else null }
    val zoom = remember(shot) { ZoomState() }
    DisposableEffect(video) { onDispose { video?.release() } }
    LaunchedEffect(video) { video?.load() }
    // Back from a full-screen video goes to the whole view first.
    BackHandler(enabled = video?.watching == true) { video?.pause(); video?.watching = false; video?.controls = false }
    var sharing by remember(shot) { mutableStateOf(false) }
    if (sharing) { ShareScreen(listOf(shot), onDone = { sharing = false }); return }
    // When it was taken by the photo's own EXIF, where Android's index has only the file's date.
    val taken by produceState(shot.taken, shot) { Shots.exifTaken(shot)?.let { value = it } }
    val nextLabel = stringResource(R.string.gallery_next)
    val previousLabel = stringResource(R.string.gallery_previous)
    val videoFailed = stringResource(R.string.gallery_error_video_play)
    val errorDelete = stringResource(R.string.gallery_error_delete)
    Box(Modifier.fillMaxSize().background(Color.White)) {
        Column(Modifier.fillMaxSize()) {
            // Watching a video it has the whole screen; a tap shows ⓧ and the timeline over it, and ⓧ (or its end)
            // brings the rest back.
            val full = video?.watching == true
            if (!full) WhenHeader(taken, onClose = onClose, onDetails = { video?.pause(); details = true }) {
                TopIcon(Glyph.Info, stringResource(R.string.gallery_details)) { video?.pause(); details = true }
                // Share only when some app can take it: never a button that leads nowhere.
                val shareable = remember(shot.video) { canShare(context, listOf(shot)) }
                if (!Locked.isLocked(shot) && shareable) TopIcon(Glyph.Share, if (shot.video) stringResource(R.string.gallery_share_video) else stringResource(R.string.gallery_share_photo)) { video?.pause(); sharing = true }
                TopIcon(Glyph.Trash, if (shot.video) stringResource(R.string.gallery_delete_video) else stringResource(R.string.gallery_delete_photo)) { asking = true }
            }
            Box(Modifier.weight(1f).fillMaxWidth().background(Color.White).clipToBounds().semantics {
                customActions = listOf(
                    CustomAccessibilityAction(nextLabel) { next(); true },
                    CustomAccessibilityAction(previousLabel) { back(); true },
                )
            }, contentAlignment = Alignment.Center) {
                if (video != null) {
                    // Held sideways, a landscape video turns to fill the screen the long way, with its controls.
                    val tilt = rememberTilt(active = full)
                    val turn = if (full && (video.aspect ?: 0f) > 1f) tilt.turn else 0f
                    Box(Modifier.fillMaxSize().turned(turn)) {
                        VideoPlayer(video, zoom, next, back, onFailed = { problem = videoFailed })
                        if (full && video.controls) WatchControls(video, zoom)
                    }
                }
                else Zoomable(shot, stringResource(R.string.gallery_viewer_photo, at + 1), zoom, next, back, zoomPart, onCode = { text ->
                    if (code?.raw != text.trim() && KameraPlusApp.prefs.qr.value) code = QrCode.parse(text)
                })
                val found = code
                when {
                    problem != null -> Pill(problem!!, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp))
                    found != null -> QrPill(found, Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)) { codeOpen = true }
                }
            }
            if (!full) Box(Modifier.fillMaxWidth().height(Space.Rule).background(Color.Black))
            if (video != null) {
                if (!full) Row(Modifier.fillMaxWidth().height(ViewerBar), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { Timeline(video) }
                    if (zoom.scale > 1f) Box(Modifier.padding(end = 12.dp)) { WholeKey(stringResource(R.string.gallery_whole_video)) { zoom.zoomTo(1f) } }
                }
                // Into or out of full screen the picture changes size: it starts again whole (zoom in again there).
                LaunchedEffect(full) { zoom.zoomTo(1f) }
            }
            else ZoomBar(zoom, onText = { reading = zoomPart[0]?.invoke() != null })
        }
        if (asking) BottomSheet(if (shot.video) stringResource(R.string.gallery_delete_this_video) else stringResource(R.string.gallery_delete_this_photo), onDismiss = { asking = false }, line = deleteLine(listOf(shot))) {
            DeleteButtons(listOf(shot)) { everywhere ->
                asking = false
                KameraPlusApp.scope.launch {
                    runCatching { Shots.delete(shot, everywhere) }
                        .onSuccess { ask -> if (ask == null) { Thumbs.forget(shot); onDeleted() } else confirm.launch(IntentSenderRequest.Builder(ask).build()) }
                        .onFailure { problem = errorDelete }
                }
            }
            SheetButton(stringResource(R.string.gallery_cancel), filled = true) { asking = false }
        }
        val found = code
        if (codeOpen && found != null) QrSheet(found, onClose = { codeOpen = false }, note = { problem = it })
    }
}

/**
 * One video's playback. The player is made once the video opens and kept until it closes, so playing, pausing,
 * scrubbing and reaching the end never reload it. Before it first plays, the video's first frame stands in.
 */
private class VideoState(val shot: Shot) {
    val player = android.media.MediaPlayer()
    /** Width over height as it's meant to be seen; null until read. */
    var aspect by mutableStateOf<Float?>(null)
    var durationMs by mutableLongStateOf(0L)
    /** Where playback is (or where the finger has scrubbed to). */
    var positionMs by mutableLongStateOf(0L)
    var playing by mutableStateOf(false)
    /** Full screen: from the first Play until ⓧ or the end. */
    var watching by mutableStateOf(false)
    /** ⓧ and the timeline showing over the full-screen picture. */
    var controls by mutableStateOf(false)
    /** Moves made on the timeline, so the controls stay while it's being used. */
    var seeks by mutableIntStateOf(0)
    var prepared by mutableStateOf(false)
    /** The first frame has been drawn by the player (until then, the still shows). */
    var showing by mutableStateOf(false)
    /** The player should exist: once Play is pressed or the timeline touched. */
    var started by mutableStateOf(false)
    var sourceSet = false
    private var wanted: Long? = null
    private var lastFast = 0L

    suspend fun load() {
        val (a, d) = withContext(Dispatchers.IO) { videoInfo(shot) }
        aspect = a
        if (durationMs == 0L) durationMs = d
    }

    fun play() {
        started = true
        watching = true
        playing = true
        if (prepared) runCatching { player.start() }
    }

    fun pause() {
        playing = false
        if (prepared) runCatching { if (player.isPlaying) player.pause() }
    }

    /**
     * Moves to [ms]. While the finger is moving, to the nearest key frame and no more than ten times a second, so the
     * picture keeps up; where it's let go, to the exact frame.
     */
    fun seek(ms: Long, exact: Boolean) {
        started = true
        seeks++
        positionMs = ms.coerceIn(0L, maxOf(durationMs, 0L))
        if (!prepared) { wanted = positionMs; return }
        val now = android.os.SystemClock.elapsedRealtime()
        if (!exact && now - lastFast < 100) return
        lastFast = now
        runCatching {
            player.seekTo(positionMs, if (exact) android.media.MediaPlayer.SEEK_CLOSEST else android.media.MediaPlayer.SEEK_CLOSEST_SYNC)
        }
    }

    fun onPrepared() {
        prepared = true
        player.duration.takeIf { it > 0 }?.let { durationMs = it.toLong() }
        wanted?.let { runCatching { player.seekTo(it, android.media.MediaPlayer.SEEK_CLOSEST) } }
        wanted = null
        if (playing) runCatching { player.start() }
    }

    /** At the end: back to the start, paused there, as a phone's player does. */
    fun onEnded() {
        playing = false
        watching = false
        controls = false
        positionMs = 0L
        runCatching { player.seekTo(0L, android.media.MediaPlayer.SEEK_CLOSEST) }
    }

    fun release() { runCatching { player.release() } }
}

/**
 * The video, inside the window on a TextureView. Android's VideoView draws on a SurfaceView, a hole cut through the
 * window, and the screen's white background covered it: the sound played but the picture stayed white. The frame
 * keeps the video's own shape, turned as it was filmed.
 */
@Composable
private fun VideoPlayer(state: VideoState, zoom: ZoomState, onNext: () -> Unit, onBack: () -> Unit, onFailed: () -> Unit) {
    val onNextNow by rememberUpdatedState(onNext)
    val onBackNow by rememberUpdatedState(onBack)
    val failed by rememberUpdatedState(onFailed)
    val playLabel = stringResource(R.string.gallery_play)
    val pauseLabel = stringResource(R.string.gallery_pause)
    // While playing, the timeline follows a few times a second (the picture is redrawing anyway).
    LaunchedEffect(state.playing, state.prepared) {
        while (state.playing && state.prepared) {
            runCatching { state.positionMs = state.player.currentPosition.toLong() }
            delay(200)
        }
    }
    Box(Modifier.fillMaxSize().onSizeChanged { zoom.area = it }
        .zoomGestures(zoom, state, { onNextNow() }, { onBackNow() }, onTap = {
            // Full screen, a tap shows or hides the controls; otherwise it plays.
            if (state.watching) state.controls = !state.controls else { state.controls = false; state.play() }
        })
        .semantics {
        customActions = listOf(CustomAccessibilityAction(if (state.playing) pauseLabel else playLabel) {
            if (state.playing) state.pause() else state.play(); true
        })
    }, contentAlignment = Alignment.Center) {
        val ratio = state.aspect ?: return@Box
        // Playing (full screen), the video covers the whole screen, its sides cropped a little, rather than leaving
        // white slivers; paused, the whole frame shows.
        // Only when the video's shape is near the screen's: a landscape video held upright stays whole.
        val screen = if (zoom.area.height > 0) zoom.area.width.toFloat() / zoom.area.height else 0f
        val near = screen > 0f && maxOf(ratio, screen) / minOf(ratio, screen) < 1.25f
        val cover = if (state.watching && near) {
            val w = maxOf(zoom.area.width.toFloat(), zoom.area.height * ratio)
            with(androidx.compose.ui.platform.LocalDensity.current) {
                Modifier.wrapContentSize(unbounded = true).size((w).toDp(), (w / ratio).toDp())
            }
        } else Modifier.aspectRatio(ratio)
        Box(cover.graphicsLayer {
            scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.offset.x; translationY = zoom.offset.y
        }) {
            if (state.started) AndroidView({ ctx ->
                android.view.TextureView(ctx).apply {
                    surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
                        override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, w: Int, h: Int) {
                            runCatching {
                                state.player.setSurface(android.view.Surface(texture))
                                if (state.sourceSet) return@runCatching
                                state.sourceSet = true
                                state.player.setDataSource(ctx, state.shot.uri)
                                state.player.setOnPreparedListener { state.onPrepared() }
                                state.player.setOnCompletionListener { state.onEnded() }
                                state.player.setOnErrorListener { _, _, _ -> state.playing = false; failed(); true }
                                state.player.setOnInfoListener { _, what, _ ->
                                    if (what == android.media.MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START) state.showing = true
                                    false
                                }
                                state.player.setOnSeekCompleteListener { if (!state.showing) state.showing = true }
                                state.player.prepareAsync()
                            }.onFailure { failed() }
                        }
                        override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, w: Int, h: Int) {}
                        override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture) = true
                        override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) {}
                    }
                }
            }, Modifier.fillMaxSize())
            if (!state.showing) {
                val still by picture(state.shot, 1000)
                still?.let { Image(it, stringResource(R.string.gallery_video_still), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
            }
        }
        // The one play key, in the middle while it isn't playing: over the picture, not zoomed with it.
        if (!state.watching) PlayMark(Modifier.align(Alignment.Center), big = true)
    }
}

/**
 * Over a full-screen video: ⓧ at the top left (back to the whole view) and, at the bottom, a pill with play or pause
 * and the timeline. While it plays they go again 5 s after the last touch.
 */
@Composable
private fun WatchControls(state: VideoState, zoom: ZoomState) {
    LaunchedEffect(state.controls, state.playing, state.seeks) { if (state.playing) { delay(5000); state.controls = false } }
    val closeVideo = stringResource(R.string.gallery_close_video)
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.align(Alignment.TopStart).padding(12.dp).size(52.dp).background(Color.White, CircleShape).border(2.25.dp, Color.Black, CircleShape)
            .tap(closeVideo) { state.pause(); state.watching = false; state.controls = false }
            .semantics { contentDescription = closeVideo }, contentAlignment = Alignment.Center) { GlyphIcon(Glyph.Close, 24.dp) }
        val shape = androidx.compose.foundation.shape.RoundedCornerShape(30.dp)
        Row(Modifier.align(Alignment.BottomCenter).padding(12.dp).fillMaxWidth().height(60.dp).background(Color.White, shape)
            .border(2.25.dp, Color.Black, shape).padding(start = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            val playing = state.playing
            val playKey = if (playing) stringResource(R.string.gallery_pause) else stringResource(R.string.gallery_play)
            Box(Modifier.size(48.dp).tap(playKey) { if (playing) state.pause() else state.play() }
                .semantics { contentDescription = playKey }, contentAlignment = Alignment.Center) {
                GlyphIcon(if (playing) Glyph.Pause else Glyph.Play, 26.dp)
            }
            Box(Modifier.weight(1f)) { Timeline(state) }
            if (zoom.scale > 1f) Box(Modifier.padding(end = 8.dp)) { WholeKey(stringResource(R.string.gallery_whole_video)) { zoom.zoomTo(1f) } }
        }
    }
}

/** How the phone is held, while [active]: for turning a full-screen landscape video. */
@Composable
private fun rememberTilt(active: Boolean): app.kompakt.cameraplus.Tilt {
    val context = LocalContext.current
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    var tilt by remember { mutableStateOf(app.kompakt.cameraplus.Tilt.Upright) }
    DisposableEffect(active, owner) {
        if (!active) { tilt = app.kompakt.cameraplus.Tilt.Upright; return@DisposableEffect onDispose {} }
        val gravity = app.kompakt.cameraplus.Gravity(context) { g ->
            val next = app.kompakt.cameraplus.Tilt.next(tilt, app.kompakt.cameraplus.Gravity.degrees(g))
            if (next != tilt) tilt = next
        }
        gravity.start(owner)
        onDispose { gravity.stop() }
    }
    return tilt
}

/** Turns the content by [degrees] (0 or ±90); a quarter turn lays it out the other way round, filling the space. */
private fun Modifier.turned(degrees: Float): Modifier = if (degrees == 0f) this else layout { m, c ->
    val p = m.measure(androidx.compose.ui.unit.Constraints(minWidth = c.minHeight, maxWidth = c.maxHeight, minHeight = c.minWidth, maxHeight = c.maxWidth))
    layout(c.maxWidth, c.maxHeight) { p.placeWithLayer((c.maxWidth - p.width) / 2, (c.maxHeight - p.height) / 2) { rotationZ = degrees } }
}

/**
 * The video's timeline, as Clearcast's: the time so far, a white bar filled black for what's played, and the length.
 * A tap jumps there; a sideways drag scrubs, the picture following, and settles where it's let go.
 */
@Composable
private fun Timeline(state: VideoState) {
    var drag by remember(state) { mutableStateOf<Float?>(null) }
    val length = maxOf(state.durationMs, 1L)
    val frac = drag ?: (state.positionMs.toFloat() / length).coerceIn(0f, 1f)
    val shownMs = drag?.let { (it * length).toLong() } ?: state.positionMs
    // Paused while scrubbing (and back to playing after), so the picture shows where the finger is.
    var wasPlaying by remember(state) { mutableStateOf(false) }
    val position = stringResource(R.string.gallery_timeline_position, Words.duration(shownMs), Words.duration(state.durationMs))
    val back10 = stringResource(R.string.gallery_back_10)
    val forward10 = stringResource(R.string.gallery_forward_10)
    Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = Space.Margin).semantics(mergeDescendants = true) {
        contentDescription = position
        customActions = listOf(
            CustomAccessibilityAction(back10) { state.seek(state.positionMs - 10_000, exact = true); true },
            CustomAccessibilityAction(forward10) { state.seek(state.positionMs + 10_000, exact = true); true },
        )
    }, verticalAlignment = Alignment.CenterVertically) {
        TextMMD(Words.duration(shownMs), style = MaterialTheme.typography.bodyLarge, fontSize = 18.sp,
            modifier = Modifier.width(52.dp))
        Box(Modifier.weight(1f).fillMaxHeight().scrub(
            onMove = { f ->
                if (drag == null) { wasPlaying = state.playing; if (state.playing) state.pause() }
                drag = f
                state.seek((f * length).toLong(), exact = false)
            },
            onEnd = { done ->
                val f = drag
                drag = null
                if (done && f != null) state.seek((f * length).toLong(), exact = true)
                if (wasPlaying) state.play()
                wasPlaying = false
            }), contentAlignment = Alignment.Center) {
            Canvas(Modifier.fillMaxWidth().height(10.dp)) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(Color.Black, size = GSize(size.width * frac, size.height), cornerRadius = r)
                drawRoundRect(Color.Black, cornerRadius = r, style = Stroke(1.5.dp.toPx()))
            }
        }
        TextMMD(Words.duration(state.durationMs), style = MaterialTheme.typography.bodyLarge, fontSize = 18.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.width(52.dp))
    }
}

/**
 * Clearcast's scrub (PlayingScreen.kt): a tap seeks to that spot; a horizontal drag scrubs, then seeks where it's let
 * go; a mostly vertical swipe does neither. Wobble under twice the system's slop, for a fingertip on E Ink, is a tap.
 */
private fun Modifier.scrub(onMove: (Float) -> Unit, onEnd: (Boolean) -> Unit) = composed {
    // The newest ones: after a swipe to another video, the first ones would seek the last video's player.
    val move by rememberUpdatedState(onMove)
    val end by rememberUpdatedState(onEnd)
    Modifier.pointerInput(Unit) {
        val slop = viewConfiguration.touchSlop * 2
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            var dragging = false
            var released = false
            while (true) {
                val change = awaitPointerEvent().changes.firstOrNull { it.id == down.id } ?: break
                if (!change.pressed) { released = true; break }
                val dx = change.position.x - down.position.x
                val dy = change.position.y - down.position.y
                if (!dragging) {
                    if (kotlin.math.abs(dy) > slop && kotlin.math.abs(dy) > kotlin.math.abs(dx)) break
                    if (kotlin.math.abs(dx) > slop) dragging = true
                }
                if (dragging) { change.consume(); move((change.position.x / size.width).coerceIn(0f, 1f)) }
            }
            if (released && dragging) end(true)
            else if (released) {
                move((down.position.x / size.width).coerceIn(0f, 1f))
                end(true)
            } else end(false)
        }
    }
}

/** A video's width over height as it's meant to be seen (turned by its rotation), and its length in ms. */
private fun videoInfo(shot: Shot): Pair<Float, Long> {
    val r = android.media.MediaMetadataRetriever()
    return try {
        KameraPlusApp.ctx.contentResolver.openFileDescriptor(shot.uri, "r")?.use { r.setDataSource(it.fileDescriptor) }
        val w = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toFloatOrNull() ?: 0f
        val h = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toFloatOrNull() ?: 0f
        val turn = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
        val ms = r.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
        val aspect = when {
            w <= 0f || h <= 0f -> 9f / 16f
            turn % 180 == 0 -> w / h
            else -> h / w
        }
        aspect to ms
    } catch (_: Exception) {
        9f / 16f to 0L
    } finally { r.release() }
}

/** How far a photo is zoomed (1 is the whole photo, up to [MOST]) and moved: shared by its gestures and the zoom bar. */
private class ZoomState {
    var scale by mutableFloatStateOf(1f)
    var offset by mutableStateOf(Offset.Zero)
    var area by mutableStateOf(IntSize.Zero)
    /** When two fingers last let go (uptime ms): a one-finger swipe straight after is the end of a pinch, not a swipe. */
    var lastPinch = 0L

    fun clamp(o: Offset, s: Float = scale): Offset {
        val maxX = area.width * (s - 1) / 2
        val maxY = area.height * (s - 1) / 2
        return Offset(o.x.coerceIn(-maxX, maxX), o.y.coerceIn(-maxY, maxY))
    }

    /** Zooms to [to] about the middle of the screen, keeping the same spot there. */
    fun zoomTo(to: Float) {
        val next = to.coerceIn(1f, MOST)
        offset = if (next == 1f) Offset.Zero else clamp(offset * (next / scale), next)
        scale = next
    }

    companion object { const val MOST = 5f }
}

/**
 * A photo that pinches to zoom (up to 5×), pans with a finger once zoomed, and double-taps in and out, as on an iPhone.
 * At 100% a sideways swipe with one finger moves to the next or previous photo; a pinch never does, even as its fingers
 * let go one at a time. Past 1.5× it swaps to the full 8 MP decode so detail stays sharp.
 */
@Composable
private fun Zoomable(shot: Shot, label: String, zoom: ZoomState, onNext: () -> Unit, onBack: () -> Unit,
                     part: Array<(() -> android.graphics.Bitmap?)?>, onCode: (String) -> Unit) {
    val scale = zoom.scale
    val offset = zoom.offset
    val area = zoom.area
    val sharpWanted = scale > 1.5f
    val base by picture(shot, 1000)
    // The full decode, this photo's own (produceState would keep the last photo's and show it once zoomed).
    var sharp by remember(shot) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(shot, sharpWanted) { if (sharpWanted && sharp == null) sharp = Thumbs.of(shot, 2448)?.asImageBitmap() }
    val onCodeNow by rememberUpdatedState(onCode)
    // What's on screen now, at full detail, while zoomed in (for reading its text).
    androidx.compose.runtime.SideEffect {
        part[0] = { sharp?.asAndroidBitmap()?.takeIf { zoom.scale >= 1.3f && zoom.area.width > 0 }?.let { visiblePart(it, zoom.area, zoom.scale, zoom.offset) } }
    }
    // Once zoomed in and still for a moment, read the part on screen for a QR code: a small one far off in the photo
    // shows up here when it's too small to read in the whole.
    LaunchedEffect(shot, scale, offset, sharp, area) {
        val full = sharp?.asAndroidBitmap() ?: return@LaunchedEffect
        if (scale < 1.3f || area.width == 0) return@LaunchedEffect
        delay(400)
        val text = withContext(Dispatchers.Default) { visiblePart(full, area, scale, offset) }?.let { runCatching { QrReader.find(it) }.getOrNull() }
        text?.let(onCodeNow)
    }
    val onNextNow by rememberUpdatedState(onNext)
    val onBackNow by rememberUpdatedState(onBack)
    val zoomed = stringResource(R.string.gallery_zoomed, (scale * 100).roundToInt())
    val zoomIn = stringResource(R.string.gallery_zoom_in)
    val zoomOut = stringResource(R.string.gallery_zoom_out)
    Box(Modifier.fillMaxSize().onSizeChanged { zoom.area = it }
        .zoomGestures(zoom, shot, onNextNow, onBackNow)
        .semantics {
            stateDescription = zoomed
            customActions = listOf(
                CustomAccessibilityAction(zoomIn) { zoom.zoomTo(zoom.scale * 2f); true },
                CustomAccessibilityAction(zoomOut) { zoom.zoomTo(1f); true },
            )
        }) {
        (sharp.takeIf { sharpWanted } ?: base)?.let {
            Image(it, label, Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale; scaleY = zoom.scale; translationX = zoom.offset.x; translationY = zoom.offset.y
            }, contentScale = ContentScale.Fit)
        }
    }
}

/**
 * Pinch to zoom (to 500%), pan with a finger once zoomed, double-tap to 250% and back to the whole picture, [onTap] for a
 * single tap, and at 100% a sideways swipe to [onNext] or [onBack]: one finger all along, at 100% from the start,
 * clearly sideways, and not just after a pinch (whose fingers letting go one at a time once read as a swipe).
 */
private fun Modifier.zoomGestures(zoom: ZoomState, key: Any, onNext: () -> Unit, onBack: () -> Unit, onTap: (() -> Unit)? = null): Modifier =
    pointerInput(key) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            var dx = 0f
            var dy = 0f
            var pinched = false
            val zoomedAtStart = zoom.scale > 1f
            do {
                val event = awaitPointerEvent()
                if (event.changes.count { it.pressed } > 1) pinched = true
                val change = event.calculateZoom()
                val pan = event.calculatePan()
                if (pinched || zoom.scale > 1f) {
                    val next = (zoom.scale * change).coerceIn(1f, ZoomState.MOST)
                    zoom.scale = if (next < 1.03f) 1f else next
                    zoom.offset = if (zoom.scale == 1f) Offset.Zero else zoom.clamp(zoom.offset + pan, zoom.scale)
                    // Only a real move is taken, so a tap (or double tap) still gets through.
                    if (pinched || pan.getDistance() > 0.5f) event.changes.forEach { it.consume() }
                } else { dx += pan.x; dy += pan.y }
            } while (event.changes.any { it.pressed })
            val now = android.os.SystemClock.uptimeMillis()
            if (pinched) zoom.lastPinch = now
            val swipe = !pinched && !zoomedAtStart && zoom.scale == 1f && now - zoom.lastPinch > 500 &&
                kotlin.math.abs(dx) > 48.dp.toPx() && kotlin.math.abs(dx) > 2 * kotlin.math.abs(dy)
            if (swipe) { if (dx < 0) onNext() else onBack() }
        }
    }.pointerInput(key) {
        detectTapGestures(onTap = onTap?.let { t -> { _: Offset -> t() } }, onDoubleTap = { p ->
            if (zoom.scale > 1f) zoom.zoomTo(1f)
            else {
                zoom.scale = 2.5f
                zoom.offset = zoom.clamp(Offset((zoom.area.width / 2f - p.x) * 1.5f, (zoom.area.height / 2f - p.y) * 1.5f), 2.5f)
            }
        })
    }

/** The bar under a photo, as Mudita's: Text at the left, ⊖ 100% ⊕ in the middle, and 1:1 back to the whole photo once zoomed. */
@Composable
private fun ZoomBar(zoom: ZoomState, onText: () -> Unit) {
    val scale = zoom.scale
    Row(Modifier.fillMaxWidth().height(ViewerBar), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f).padding(start = 8.dp), contentAlignment = Alignment.CenterStart) { TopIcon(Glyph.TextScan, stringResource(R.string.gallery_text_in_photo), onClick = onText) }
        // Steps of 100%: + to the next, − to the one below.
        ZoomKey(plus = false, enabled = scale > 1f) { zoom.zoomTo(kotlin.math.ceil(zoom.scale - 0.01f) - 1f) }
        TextMMD("${(scale * 100).roundToInt()}%", style = MaterialTheme.typography.titleMedium, fontSize = 22.sp,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.width(84.dp))
        ZoomKey(plus = true, enabled = scale < ZoomState.MOST) { zoom.zoomTo(kotlin.math.floor(zoom.scale + 0.01f) + 1f) }
        Box(Modifier.weight(1f).padding(end = 12.dp), contentAlignment = Alignment.CenterEnd) {
            if (scale > 1f) WholeKey(stringResource(R.string.gallery_whole_photo)) { zoom.zoomTo(1f) }
        }
    }
}

/** 1:1: back to the whole picture, once zoomed. */
@Composable
private fun WholeKey(description: String, onClick: () -> Unit) {
    val shape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)
    Box(Modifier.size(width = 60.dp, height = 44.dp).background(Color.White, shape).border(2.25.dp, Color.Black, shape).tap(description, onClick = onClick)
        .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
        TextMMD("1:1", style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = 20.sp)
    }
}

/** Mudita's zoom keys: − or + in a thin circle, grey when there's no further to go. */
@Composable
private fun ZoomKey(plus: Boolean, enabled: Boolean, onClick: () -> Unit) {
    val label = if (plus) stringResource(R.string.gallery_zoom_in) else stringResource(R.string.gallery_zoom_out)
    Box(Modifier.size(48.dp).tap(label, enabled = enabled, onClick = onClick).semantics { contentDescription = label },
        contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(30.dp)) {
            val ink = if (enabled) Color.Black else Color.Black.copy(alpha = 0.3f)
            val w = 2.dp.toPx()
            drawCircle(ink, radius = size.minDimension / 2 - w / 2, style = Stroke(w))
            val arm = size.width * 0.27f
            val c = center
            drawLine(ink, Offset(c.x - arm, c.y), Offset(c.x + arm, c.y), w)
            if (plus) drawLine(ink, Offset(c.x, c.y - arm), Offset(c.x, c.y + arm), w)
        }
    }
}

/** The viewer's header, as Mudita's: ✕, then the day and the time it was taken (tap for the details), then [actions]. */
@Composable
private fun WhenHeader(taken: Long, onClose: () -> Unit, onDetails: () -> Unit, actions: @Composable () -> Unit) {
    val context = LocalContext.current
    val day = remember(taken) { java.text.SimpleDateFormat("dd MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(taken)) }
    val time = remember(taken) { android.text.format.DateFormat.getTimeFormat(context).format(java.util.Date(taken)) }
    val close = stringResource(R.string.gallery_close)
    val detailsLabel = stringResource(R.string.gallery_details)
    val takenDescription = stringResource(R.string.gallery_taken_details, day, time)
    Row(Modifier.fillMaxWidth().height(Space.Header).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(Space.BackSlot).fillMaxHeight().tap(close, onClick = onClose).semantics { contentDescription = close },
            contentAlignment = Alignment.CenterStart) {
            Box(Modifier.padding(start = 18.dp)) { GlyphIcon(Glyph.Close, 28.dp) }
        }
        Column(Modifier.weight(1f).tap(detailsLabel, onClick = onDetails).semantics(mergeDescendants = true) { contentDescription = takenDescription }) {
            // Some languages' months run longer ("14 Okt. 2026"); then the day steps down a size rather than lose its year.
            androidx.compose.foundation.layout.BoxWithConstraints {
                val measurer = androidx.compose.ui.text.rememberTextMeasurer()
                val bold = MaterialTheme.typography.titleLarge.copy(fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                val size = remember(day, constraints.maxWidth) {
                    listOf(26, 23, 20).firstOrNull { measurer.measure(day, bold.copy(fontSize = it.sp)).size.width <= constraints.maxWidth } ?: 20
                }
                TextMMD(day, style = MaterialTheme.typography.titleLarge, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, fontSize = size.sp, maxLines = 1)
            }
            TextMMD(time, style = MaterialTheme.typography.bodyLarge, fontSize = 17.sp, maxLines = 1)
        }
        Row(verticalAlignment = Alignment.CenterVertically) { actions() }
    }
    Box(Modifier.fillMaxWidth().height(Space.Rule).background(Color.Black))
}

/** The viewer's bar under the picture, slim as Mudita's so the picture gets the room. */
private val ViewerBar = 56.dp

/**
 * The part of [image] on screen, shown fitted in [area] and then zoomed by [scale] about the middle and moved by
 * [offset]; no more than 1600 px a side, which is plenty to read a code.
 */
private fun visiblePart(image: android.graphics.Bitmap, area: IntSize, scale: Float, offset: Offset): android.graphics.Bitmap? {
    val fit = minOf(area.width / image.width.toFloat(), area.height / image.height.toFloat())
    val left = (area.width - image.width * fit) / 2
    val top = (area.height - image.height * fit) / 2
    fun toImage(screen: Float, middle: Float, move: Float, start: Float) = ((middle + (screen - middle - move) / scale) - start) / fit
    val x0 = toImage(0f, area.width / 2f, offset.x, left).coerceIn(0f, image.width.toFloat()).toInt()
    val x1 = toImage(area.width.toFloat(), area.width / 2f, offset.x, left).coerceIn(0f, image.width.toFloat()).toInt()
    val y0 = toImage(0f, area.height / 2f, offset.y, top).coerceIn(0f, image.height.toFloat()).toInt()
    val y1 = toImage(area.height.toFloat(), area.height / 2f, offset.y, top).coerceIn(0f, image.height.toFloat()).toInt()
    if (x1 - x0 < 40 || y1 - y0 < 40) return null
    val part = android.graphics.Bitmap.createBitmap(image, x0, y0, x1 - x0, y1 - y0)
    val longest = maxOf(part.width, part.height)
    return if (longest <= 1600) part
    else android.graphics.Bitmap.createScaledBitmap(part, part.width * 1600 / longest, part.height * 1600 / longest, true)
}

/** A photo's or video's details, as Mudita's About lists facts: a small bold label over each value. */
@Composable
private fun Details(shot: Shot, onBack: () -> Unit) {
    val facts by produceState<List<Shots.Detail>?>(null, shot) { value = runCatching { Shots.details(shot) }.getOrDefault(emptyList()) }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(stringResource(R.string.gallery_details_title), onBack = onBack)
        facts?.let { list -> PagedColumn(Modifier.fillMaxSize()) { for (d in list) item(d.label) { ValueRow(d.label, d.value) } } }
    }
}

/**
 * One page (or photo) per sideways swipe, decided when the finger lifts. The gesture is set up once, so it calls
 * the newest [next] and [back]: holding on to the first ones turned every later swipe into "page 2" again.
 */
internal fun Modifier.sideSwipes(next: () -> Unit, back: () -> Unit): Modifier = composed {
    val onNext by rememberUpdatedState(next)
    val onBack by rememberUpdatedState(back)
    pointerInput(Unit) {
        var dx = 0f
        detectHorizontalDragGestures(onDragStart = { dx = 0f }, onDragEnd = {
            if (dx < -32.dp.toPx()) onNext() else if (dx > 32.dp.toPx()) onBack()
        }) { change, d -> change.consume(); dx += d }
    }
}

/** Mudita Gallery's page bar: ◀, an outlined track with a black thumb (one page's share), ▶; hatched at the ends. */
@Composable
internal fun SideBar(page: Int, pages: Int, onBack: () -> Unit, onNext: () -> Unit) {
    Row(Modifier.fillMaxWidth().height(53.dp).padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SideArrow(left = true, enabled = page > 0, onBack)
        Box(Modifier.weight(1f).height(8.dp).padding(horizontal = 4.dp)) {
            Canvas(Modifier.fillMaxSize()) {
                val r = CornerRadius(size.height / 2)
                drawRoundRect(Color.Black, cornerRadius = r, style = Stroke(1.5.dp.toPx()))
                val span = size.width / pages.coerceAtLeast(1)
                drawRoundRect(Color.Black, topLeft = Offset(span * page, 0f), size = GSize(span, size.height), cornerRadius = r)
            }
        }
        SideArrow(left = false, enabled = page < pages - 1, onNext)
    }
}

@Composable
private fun SideArrow(left: Boolean, enabled: Boolean, onClick: () -> Unit, width: androidx.compose.ui.unit.Dp = 48.dp) {
    val label = if (left) stringResource(R.string.gallery_previous) else stringResource(R.string.gallery_next)
    Box(Modifier.size(width = width, height = 48.dp).tap(label, enabled = enabled, onClick = onClick)
        .semantics { contentDescription = label }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(width = 11.dp, height = 18.dp)) {
            val p = Path().apply {
                if (left) { moveTo(size.width, 0f); lineTo(0f, size.height / 2); lineTo(size.width, size.height) }
                else { moveTo(0f, 0f); lineTo(size.width, size.height / 2); lineTo(0f, size.height) }
                close()
            }
            if (enabled) drawPath(p, Color.Black)
            else clipPath(p) {
                // Nowhere to go: fine hatching, as on Mudita's bars.
                var y = 0f
                while (y < size.height) { drawLine(Color.Black.copy(alpha = 0.45f), Offset(0f, y), Offset(size.width, y), strokeWidth = 1f); y += 2.5f }
            }
        }
    }
}

/** The bar under the grid while selecting: ◀, what to do with the selected ones, ▶. Each key is (word, enabled, action). */
@Composable
private fun SelectBar(page: Int, pages: Int, onBack: () -> Unit, onNext: () -> Unit, keys: List<Triple<String, Boolean, () -> Unit>>) {
    // With several pages the arrows are narrower and closer to the edges, to leave room for three words.
    Row(Modifier.fillMaxWidth().height(53.dp).padding(horizontal = if (pages > 1) 4.dp else 8.dp), verticalAlignment = Alignment.CenterVertically) {
        if (pages > 1) SideArrow(left = true, enabled = page > 0, onBack, width = 40.dp)
        Row(Modifier.weight(1f).shrinkToFit(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            for ((word, on, act) in keys) Box(Modifier.alpha(if (on) 1f else 0.35f)) { HeaderButton(word, enabled = on) { act() } }
        }
        if (pages > 1) SideArrow(left = false, enabled = page < pages - 1, onNext, width = 40.dp)
    }
}

/** Draws a row smaller when it's wider than its room (long words, large text), rather than breaking its last word. */
private fun Modifier.shrinkToFit() = layout { row, room ->
    // A few pixels more than it asks for, so rounding never wraps a word.
    val width = maxOf(row.maxIntrinsicWidth(room.maxHeight) + 4, room.maxWidth)
    val placed = row.measure(room.copy(minWidth = width, maxWidth = width))
    val scale = room.maxWidth / width.toFloat()
    layout(room.maxWidth, placed.height) {
        placed.placeWithLayer((room.maxWidth - width) / 2, 0) { scaleX = scale; scaleY = scale }
    }
}

/** The Locked album has photos but its PIN is gone: the phone's own lock first, then a new PIN. */
@Composable
private fun PinMissing(onBack: () -> Unit, onOwner: () -> Unit) {
    val context = LocalContext.current
    val canAsk = Locked.phoneLock(context)
    androidx.activity.compose.BackHandler { onBack() }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(stringResource(R.string.gallery_locked_title), onBack = onBack)
        Centred(Glyph.Lock, stringResource(R.string.gallery_pin_missing_title),
            if (canAsk) stringResource(R.string.gallery_pin_missing_unlock_line) else stringResource(R.string.gallery_pin_missing_settings_line)) {
            if (canAsk) Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                SheetButton(stringResource(R.string.gallery_unlock_with_phone_lock), filled = false) { Locked.askPhone(context) { ok -> if (ok) onOwner() } }
            }
        }
    }
}
