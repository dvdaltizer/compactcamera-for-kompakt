package app.kompakt.cameraplus.ui

import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.storage.StorageManager
import android.os.storage.StorageVolume
import android.provider.MediaStore
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.Import
import app.kompakt.cameraplus.Ptp
import app.kompakt.cameraplus.KameraPlusApp
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Words
import com.mudita.mmd.components.text.TextMMD
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** For the layout shots: what the cards hold, without a card. */
internal var importOverride: List<Import.Found>? = null
internal var placesOverride: List<Import.Place>? = null

/**
 * Whether the Gallery should offer Import: something on a plugged-in card isn't in the Gallery yet, or a USB card
 * reader or a camera is plugged in (which may first need Android's say-so). The camera itself isn't opened for this.
 * Kept up to date as cards come and go and as Android reads them.
 */
@Composable
internal fun rememberCardsToImport(): Boolean {
    val version = rememberCardChanges()
    val state by produceState(false, version) {
        value = importOverride?.any { !it.already }
            ?: (Import.usbStorage() || Ptp.cameras().isNotEmpty() ||
                runCatching { Import.find(cameras = false) }.getOrDefault(emptyList()).any { !it.already })
    }
    return state
}

/**
 * A number that goes up whenever a card or drive is plugged in or out, or Android finds more on one as it reads it
 * (a big card takes a while), a moment after the last change.
 */
@Composable
private fun rememberCardChanges(): Int {
    val context = LocalContext.current
    var version by remember { mutableIntStateOf(0) }
    var dirty by remember { mutableStateOf(false) }
    var volumes by remember { mutableStateOf(Import.sources()) }
    DisposableEffect(Unit) {
        val storage = context.getSystemService(StorageManager::class.java)
        val callback = object : StorageManager.StorageVolumeCallback() {
            override fun onStateChanged(volume: StorageVolume) { volumes = Import.sources(); dirty = true }
        }
        storage?.registerStorageVolumeCallback(context.mainExecutor, callback)
        // A USB drive coming or going (its card is mounted a second or two after it's plugged in, so look again then).
        val main = Handler(Looper.getMainLooper())
        val usb = object : android.content.BroadcastReceiver() {
            override fun onReceive(c: android.content.Context, i: android.content.Intent) {
                dirty = true
                for (ms in longArrayOf(2000, 4000, 7000)) main.postDelayed({ version++ }, ms)
            }
        }
        val filter = android.content.IntentFilter().apply {
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(android.hardware.usb.UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        // System broadcasts (USB plugged in or out), so exported; below Android 13 that is the plain registration.
        androidx.core.content.ContextCompat.registerReceiver(context, usb, filter, androidx.core.content.ContextCompat.RECEIVER_EXPORTED)
        onDispose {
            storage?.unregisterStorageVolumeCallback(callback)
            runCatching { context.unregisterReceiver(usb) }
            main.removeCallbacksAndMessages(null)
        }
    }
    DisposableEffect(volumes) {
        val watcher = object : ContentObserver(Handler(Looper.getMainLooper())) { override fun onChange(self: Boolean) { dirty = true } }
        for (v in volumes) runCatching {
            context.contentResolver.registerContentObserver(MediaStore.Files.getContentUri(v), true, watcher)
        }
        onDispose { context.contentResolver.unregisterContentObserver(watcher) }
    }
    LaunchedEffect(dirty) { if (dirty) { delay(1200); dirty = false; version++ } }
    return version
}

/**
 * Import, as the Gallery looks: what the plugged-in cards and drives hold (a USB-C card reader, a camera in USB storage
 * mode, the microSD slot), newest first, three across and four down. Everything not yet in the Gallery starts ticked;
 * what's already here is dimmed. One button copies the ticked ones into DCIM/Camera with their own names and dates.
 */
@Composable
fun ImportScreen(nav: Nav) {
    val changes = rememberCardChanges()
    var allowed by remember { mutableIntStateOf(0) }
    // The photos first; then the videos, once each is checked to play on the phone.
    var checking by remember { mutableStateOf(false) }
    val found by produceState<List<Import.Found>?>(null, changes, allowed) {
        importOverride?.let { value = it; return@produceState }
        val quick = runCatching { Import.find(checkVideos = false) }.getOrDefault(emptyList())
        value = quick
        checking = true
        value = runCatching { Import.find() }.getOrDefault(quick)
        checking = false
    }
    // A USB card isn't open to apps: Android's folder picker asks for it once (choose the card, then Use this folder).
    // A folder on the phone itself picked by mistake (the picker can open on the phone's own storage) is turned down.
    var wrongPick by remember { mutableStateOf(false) }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { tree ->
        if (tree != null) { wrongPick = !Import.allow(tree); allowed++ }
    }
    // The card itself, once Android has mounted it: the picker opens on it, and it's named in the words.
    val needsPicker by produceState(false, changes, allowed, found) {
        // Only when Kamera+ couldn't read the reader itself (a file system it doesn't know, say).
        value = importOverride == null && found != null && Import.usbStorage() && app.kompakt.cameraplus.CardReader.failed &&
            !Import.allowedCardIn()
    }
    val card by produceState<Import.Card?>(null, changes, allowed, needsPicker) {
        for (i in 0 until 25) {
            if (!needsPicker) break
            value = Import.usbCards().firstOrNull()
            if (value != null || !Import.usbStorage()) break
            delay(400)
        }
    }
    fun choose() { runCatching { pick.launch(card?.start) } }
    // A camera in PTP mode, or a card reader: Android's "Allow Kamera+ to access …?" once, no file picker.
    val camera = remember(changes, allowed) { if (importOverride == null) Ptp.waiting() ?: app.kompakt.cameraplus.CardReader.waiting() else null }
    val isCamera = camera != null && camera in Ptp.cameras()
    var cameraAsked by remember { mutableStateOf(false) }
    LaunchedEffect(camera) {
        val c = camera ?: return@LaunchedEffect
        if (!cameraAsked) { cameraAsked = true; Ptp.ask(c) { allowed++ } }
    }
    // The camera is let go when Import closes, off the main thread: closing waits for a listing still reading the card,
    // and up to 1.0.1 a slow or damaged card held the screen until Android called Camera not responding.
    DisposableEffect(Unit) {
        onDispose { kotlin.concurrent.thread(name = "KameraPlus-letgo") { Ptp.close(); app.kompakt.cameraplus.CardReader.close() } }
    }
    var picked by remember { mutableStateOf(setOf<Uri>()) }
    // The days on the card, newest first. With one day, its new ones start ticked (including those Android finds while
    // the screen is open); with more, nothing is ticked until a day or a photo is.
    val days = remember(found) { found.orEmpty().groupBy { dayOf(it.shot.taken) }.toList() }
    var seen by remember { mutableStateOf(setOf<Uri>()) }
    LaunchedEffect(found) {
        val list = found ?: return@LaunchedEffect
        val fresh = list.filter { it.shot.uri !in seen }
        val oneDay = list.map { dayOf(it.shot.taken) }.distinct().size <= 1
        if (oneDay) picked = picked + fresh.filter { !it.already }.map { it.shot.uri }
        seen = seen + fresh.map { it.shot.uri }
    }
    // The day opened, to tick its photos one by one; null shows the days.
    var day by remember { mutableStateOf<java.time.LocalDate?>(null) }
    var page by remember { mutableIntStateOf(0) }
    var daysPage by remember { mutableIntStateOf(0) }
    // While copying: how many are done of how many, and whether Back asked it to stop.
    var progress by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var stop by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<String?>(null) }
    fun back() { when { progress != null -> stop = true; day != null -> day = null; else -> nav.back() } }
    BackHandler { back() }

    // Where to save, asked when there's a microSD card in the phone.
    var places by remember { mutableStateOf<List<Import.Place>?>(null) }
    BackHandler(enabled = places != null) { places = null }
    fun start(volume: String = android.provider.MediaStore.VOLUME_EXTERNAL_PRIMARY) {
        places = null
        val chosen = found.orEmpty().filter { it.shot.uri in picked }.reversed()  // oldest first, as they were taken
        if (chosen.isEmpty()) return
        stop = false
        progress = 0 to chosen.size
        KameraPlusApp.scope.launch {
            var done = 0
            var failed = 0
            for (item in chosen) {
                if (stop) break
                runCatching { Import.copy(item, volume) }.onSuccess { done++ }.onFailure { failed++ }
                progress = (done + failed) to chosen.size
            }
            progress = null
            status = when {
                failed > 0 -> Words.plural(R.plurals.import_done_some_failed, failed, done, failed)
                stop -> Words.plural(R.plurals.import_done_stopped, done)
                else -> Words.plural(R.plurals.import_done, done)
            }
            delay(1500)
            nav.back()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.White)) {
        Column(Modifier.fillMaxSize()) {
            val everything = found.orEmpty()
            // One day's photos when a day is open (or the card holds only one day), else the days.
            val showDays = day == null && days.size > 1
            val list = day?.let { d -> days.firstOrNull { it.first == d }?.second } ?: everything
            val title = when {
                day != null -> dayWords(day!!, short = true)
                picked.isEmpty() -> stringResource(R.string.import_title)
                else -> stringResource(R.string.import_title_count, picked.size)
            }
            Header(title, onBack = { back() }) {
                if (list.isNotEmpty() && progress == null) {
                    val all = list.filter { !it.already }.map { it.shot.uri }.toSet().ifEmpty { list.map { it.shot.uri }.toSet() }
                    HeaderButton(stringResource(if (all.isNotEmpty() && picked.containsAll(all)) R.string.import_select_none else R.string.import_select_all)) {
                        picked = if (all.isNotEmpty() && picked.containsAll(all)) picked - all else picked + all
                    }
                }
            }
            when {
                found == null -> Column(Modifier.weight(1f).fillMaxWidth()) {
                    Centred(app.kompakt.cameraplus.ui.Glyph.Photo, stringResource(R.string.import_reading_title), stringResource(R.string.import_reading_line))
                }
                everything.isEmpty() && camera != null -> Column(Modifier.weight(1f).fillMaxWidth()) {
                    val allow = stringResource(if (isCamera) R.string.import_allow_camera else R.string.import_allow_reader)
                    Centred(if (isCamera) app.kompakt.cameraplus.ui.Glyph.Camera else app.kompakt.cameraplus.ui.Glyph.Photo, allow,
                        stringResource(R.string.import_allow_line)) {
                        Box(Modifier.padding(top = 20.dp)) { SheetButton(allow, filled = true) { Ptp.ask(camera) { allowed++ } } }
                    }
                }
                everything.isEmpty() && needsPicker -> Column(Modifier.weight(1f).fillMaxWidth()) {
                    val name = card?.label?.takeIf { it.isNotBlank() }
                    val how = when {
                        wrongPick && name != null -> stringResource(R.string.import_wrong_pick_named, name)
                        wrongPick -> stringResource(R.string.import_wrong_pick)
                        card != null && name != null -> stringResource(R.string.import_picker_opens_named, name)
                        card != null -> stringResource(R.string.import_picker_opens)
                        else -> stringResource(R.string.import_picker_choose)
                    }
                    Centred(app.kompakt.cameraplus.ui.Glyph.Photo,
                        stringResource(if (wrongPick) R.string.import_wrong_pick_title else R.string.import_one_step_title), how) {
                        val open = if (name != null) stringResource(R.string.import_open_named, name) else stringResource(R.string.import_open_card)
                        Box(Modifier.padding(top = 20.dp)) { SheetButton(open, filled = true) { choose() } }
                    }
                }
                everything.isEmpty() -> Column(Modifier.weight(1f).fillMaxWidth()) {
                    Centred(app.kompakt.cameraplus.ui.Glyph.Photo, stringResource(R.string.import_nothing_title),
                        stringResource(R.string.import_nothing_line))
                }
                showDays -> {
                    val pages = (days.size + DAY_ROWS - 1) / DAY_ROWS
                    val shownPage = daysPage.coerceIn(0, pages - 1)
                    val shown = days.drop(shownPage * DAY_ROWS).take(DAY_ROWS)
                    val next by rememberUpdatedState { if (shownPage < pages - 1) daysPage = shownPage + 1 }
                    val back by rememberUpdatedState { if (shownPage > 0) daysPage = shownPage - 1 }
                    Column(Modifier.weight(1f).fillMaxWidth().sideSwipes(next, back)) {
                        for (r in 0 until DAY_ROWS) Box(Modifier.weight(1f).fillMaxWidth()) {
                            shown.getOrNull(r)?.let { (d, items) ->
                                DayRow(d, items, picked, enabled = progress == null,
                                    onTick = { all -> picked = if (all.all { it in picked }) picked - all else picked + all },
                                    onOpen = { day = d; page = 0 })
                            }
                        }
                    }
                    if (pages > 1) SideBar(shownPage, pages, onBack = back, onNext = next) else Box(Modifier.fillMaxWidth().height(53.dp))
                }
                else -> {
                    val pages = (list.size + COLUMNS * ROWS - 1) / (COLUMNS * ROWS)
                    val shownPage = page.coerceIn(0, pages - 1)
                    val shown = list.drop(shownPage * COLUMNS * ROWS).take(COLUMNS * ROWS)
                    val next by rememberUpdatedState { if (shownPage < pages - 1) page = shownPage + 1 }
                    val back by rememberUpdatedState { if (shownPage > 0) page = shownPage - 1 }
                    Column(Modifier.weight(1f).fillMaxWidth().sideSwipes(next, back).padding(top = 2.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        for (r in 0 until ROWS) Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                            for (c in 0 until COLUMNS) Box(Modifier.weight(1f).fillMaxHeight()) {
                                shown.getOrNull(r * COLUMNS + c)?.let { item ->
                                    val thumb by picture(item.shot, 160)
                                    val ticked = item.shot.uri in picked
                                    val action = stringResource(if (ticked) R.string.import_leave_out_action else R.string.import_import_this_action)
                                    val description = stringResource(when {
                                        item.shot.video && item.already -> R.string.import_video_already_desc
                                        item.shot.video -> R.string.import_video_desc
                                        item.already -> R.string.import_photo_already_desc
                                        else -> R.string.import_photo_desc
                                    }, item.name)
                                    val state = stringResource(if (ticked) R.string.import_photo_state_ticked else R.string.import_photo_state_left_out)
                                    Box(Modifier.fillMaxSize()
                                        .tap(action) {
                                            if (progress == null) picked = if (ticked) picked - item.shot.uri else picked + item.shot.uri
                                        }
                                        .semantics {
                                            contentDescription = description
                                            stateDescription = state
                                        }) {
                                        thumb?.let {
                                            Image(it, null, Modifier.fillMaxSize().alpha(if (item.already && !ticked) 0.35f else 1f),
                                                contentScale = ContentScale.Crop)
                                        }
                                        if (item.shot.video) PlayMark(Modifier.align(Alignment.Center))
                                        Tick(ticked, Modifier.align(Alignment.TopStart).padding(6.dp))
                                    }
                                }
                            }
                        }
                    }
                    if (pages > 1) SideBar(shownPage, pages, onBack = back, onNext = next) else Box(Modifier.fillMaxWidth().height(53.dp))
                }
            }
            // The one action, or how far it's got.
            Box(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 6.dp, bottom = 12.dp), contentAlignment = Alignment.Center) {
                val p = progress
                when {
                    p != null -> TextMMD(stringResource(R.string.import_progress, p.first + 1, p.second), style = MaterialTheme.typography.titleMedium,
                        fontSize = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.height(48.dp).padding(top = 10.dp))
                    picked.isNotEmpty() -> {
                        val items = everything.filter { it.shot.uri in picked }
                        SheetButton(stringResource(R.string.import_button, countWords(items)), filled = true) {
                            val all = placesOverride ?: Import.places()
                            if (all.size > 1) places = all else start()
                        }
                    }
                    everything.isNotEmpty() -> TextMMD(stringResource(when { checking -> R.string.import_checking_videos; showDays -> R.string.import_hint_days; else -> R.string.import_hint_photos }), style = MaterialTheme.typography.bodyLarge, fontSize = 20.sp,
                        modifier = Modifier.height(48.dp).padding(top = 12.dp))
                }
            }
        }
        status?.let { Pill(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 80.dp)) }
        places?.let { all ->
            val context = LocalContext.current
            val items = found.orEmpty().filter { it.shot.uri in picked }
            val bytes = items.sumOf { it.size }
            BottomSheet(stringResource(R.string.import_save_where), onDismiss = { places = null },
                line = stringResource(R.string.import_save_line, countWords(items), android.text.format.Formatter.formatShortFileSize(context, bytes))) {
                for (p in all) {
                    val room = p.free > bytes + (200L shl 20)
                    val free = android.text.format.Formatter.formatShortFileSize(context, p.free)
                    val after = if (room) stringResource(R.string.import_free_space, free) else stringResource(R.string.import_not_enough_room)
                    SheetButton("${p.title} · $after", filled = false) {
                        if (room) start(p.volume)
                    }
                }
                SheetButton(stringResource(R.string.import_cancel), filled = true) { places = null }
            }
        }
    }
}

/** Days a page shows in Import. */
private const val DAY_ROWS = 6

private fun dayOf(taken: Long): java.time.LocalDate =
    java.time.Instant.ofEpochMilli(taken).atZone(java.time.ZoneId.systemDefault()).toLocalDate()

/** "Sat 31 October" (with the year when it isn't this year), or "Sat 31 Oct" for a header; Today and Yesterday. */
@Composable
private fun dayWords(d: java.time.LocalDate, short: Boolean = false): String {
    val today = java.time.LocalDate.now()
    if (!short) when (d) {
        today -> return stringResource(R.string.import_day_today)
        today.minusDays(1) -> return stringResource(R.string.import_day_yesterday)
    }
    val pattern = (if (short) "EEE d MMM" else "EEE d MMMM") + if (d.year != today.year) " yyyy" else ""
    return d.format(java.time.format.DateTimeFormatter.ofPattern(pattern, java.util.Locale.getDefault()))
}

/** "48 photos and 3 videos". */
@Composable
private fun countWords(items: List<Import.Found>): String {
    val videos = items.count { it.shot.video }
    val photos = items.size - videos
    val photoWords = pluralStringResource(R.plurals.import_photos_count, photos, photos)
    val videoWords = pluralStringResource(R.plurals.import_videos_count, videos, videos)
    return when {
        photos > 0 && videos > 0 -> stringResource(R.string.import_photos_and_videos, photoWords, videoWords)
        videos > 0 -> videoWords
        photos > 0 -> photoWords
        else -> ""
    }
}

/**
 * One day in Import: its tick (all of the day's new ones, or none), the day and what it holds, and a picture from it.
 * The tick takes the whole day; the rest of the row opens the day to tick photos one by one.
 */
@Composable
private fun DayRow(d: java.time.LocalDate, items: List<Import.Found>, picked: Set<Uri>, enabled: Boolean,
                   onTick: (Set<Uri>) -> Unit, onOpen: () -> Unit) {
    val fresh = items.filter { !it.already }.map { it.shot.uri }.toSet().ifEmpty { items.map { it.shot.uri }.toSet() }
    val ticked = items.count { it.shot.uri in picked }
    val all = fresh.all { it in picked }
    val here = items.count { it.already }
    val line = when {
        ticked in 1 until items.size && !all -> pluralStringResource(R.plurals.import_day_ticked, items.size, ticked, items.size)
        here == items.size -> pluralStringResource(R.plurals.import_day_all_imported, items.size, items.size)
        here > 0 -> pluralStringResource(R.plurals.import_day_some_imported, here, items.size - here, here)
        else -> countWords(items)
    }
    val tickAction = stringResource(if (all) R.string.import_day_leave_out_action else R.string.import_day_import_action)
    val tickState = stringResource(when {
        all -> R.string.import_day_state_ticked
        ticked > 0 -> R.string.import_day_state_partly
        else -> R.string.import_day_state_left_out
    })
    val openAction = stringResource(R.string.import_day_open_action)
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.weight(1f).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(64.dp).fillMaxHeight().tap(tickAction, enabled) { onTick(fresh) }
                .semantics { stateDescription = tickState },
                contentAlignment = Alignment.Center) { Tick(all) }
            Row(Modifier.weight(1f).fillMaxHeight().tap(openAction, enabled, onOpen), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    TextMMD(dayWords(d), style = MaterialTheme.typography.titleMedium, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold,
                        fontSize = 22.sp, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    TextMMD(line, style = MaterialTheme.typography.bodyLarge, fontSize = 17.sp, maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
                val first = items.firstOrNull { !it.shot.video } ?: items.first()
                val thumb by picture(first.shot, 160)
                Box(Modifier.padding(start = 8.dp, end = 12.dp).size(width = 76.dp, height = 57.dp).background(Color(0xFFEEEEEE))) {
                    thumb?.let { Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(Color.Black))
    }
}
