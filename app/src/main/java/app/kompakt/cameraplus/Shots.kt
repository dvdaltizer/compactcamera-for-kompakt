package app.kompakt.cameraplus

import android.app.RecoverableSecurityException
import android.content.ContentUris
import android.content.ContentValues
import android.content.IntentSender
import android.location.Location
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * A photo or video: in DCIM/Camera from this app or any other camera, or (for the folder albums) anywhere else on the
 * phone. [folder] is where it is, as MediaStore says ("Pictures/Screenshots/"), when known.
 */
data class Shot(val uri: Uri, val video: Boolean, val taken: Long, val modified: Long, val mine: Boolean, val folder: String? = null)

/**
 * Saving and finding photos and videos. Both go to DCIM/Camera through MediaStore, as Mudita's Camera does, so
 * Mudita's Gallery and a cable import see them. Photos are the camera's own full-size JPEG, never re-encoded.
 */
object Shots {
    const val DIR = "DCIM/Camera"

    /** Filled in when the camera opens. */
    @Volatile var lens: Lens? = null

    /** Whether the camera can stabilize video; null until it has opened once. */
    val stabilizes = kotlinx.coroutines.flow.MutableStateFlow<Boolean?>(null)

    /** A scratch file for the next photo, in the app's private cache (no importer can see it). */
    fun scratch(): File = File(KameraPlusApp.ctx.cacheDir, "shot_${System.currentTimeMillis()}.jpg")

    private fun name(prefix: String, taken: Long, ext: String) =
        "${prefix}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(taken))}.$ext"

    fun software(): String {
        val ctx = KameraPlusApp.ctx
        @Suppress("DEPRECATION")
        val version = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull()
        return listOfNotNull("CompactCamera", version).joinToString(" ")
    }

    /** Completes the photo's EXIF in place (the scratch file), before it's saved anywhere. */
    suspend fun finish(shot: File, taken: Long, where: Location?, facts: Facts?) = withContext(Dispatchers.IO) {
        Exif.complete(ExifInterface(shot.path), taken, where, facts, lens, software())
    }

    /** Saves a finished photo to DCIM/Camera; the scratch file is removed. */
    suspend fun keepPhoto(shot: File, taken: Long): Uri = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name("IMG", taken, "jpg"))
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, DIR)
            put(MediaStore.Images.Media.DATE_TAKEN, taken)
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }
        val uri = publish(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) { out -> shot.inputStream().use { it.copyTo(out) } }
        shot.delete()
        uri
    }

    /** Copies a finished photo to where another app asked for it (a capture request's EXTRA_OUTPUT). */
    suspend fun copyTo(shot: File, target: Uri) = withContext(Dispatchers.IO) {
        KameraPlusApp.ctx.contentResolver.openOutputStream(target, "w")?.use { out -> shot.inputStream().use { it.copyTo(out) } }
            ?: throw IOException("The photo couldn't be handed over.")
    }

    private fun publish(collection: Uri, values: ContentValues, write: (java.io.OutputStream) -> Unit): Uri {
        val resolver = KameraPlusApp.ctx.contentResolver
        val uri = resolver.insert(collection, values) ?: throw IOException("Couldn't save.")
        try {
            resolver.openOutputStream(uri)?.use(write) ?: throw IOException("Couldn't save.")
            resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    /** Where a new video goes: DCIM/Camera, named like the photos. */
    fun videoValues(taken: Long) = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, name("VID", taken, "mp4"))
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.RELATIVE_PATH, DIR)
        put(MediaStore.Video.Media.DATE_TAKEN, taken)
    }

    /**
     * Every photo and video in DCIM/Camera, newest first: the Gallery. With photo access that's every camera's;
     * without it, Android shows the app only its own.
     */
    suspend fun all(): List<Shot> = query("${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", "$DIR/%")

    /** Every photo and video on the phone, wherever it is (for albums, which can hold screenshots and downloads too). */
    suspend fun everywhere(): List<Shot> = query(null, null)

    /** The photos and videos in one folder ([path] as MediaStore writes it, "Pictures/Screenshots/"). */
    suspend fun inFolder(path: String): List<Shot> = query("${MediaStore.MediaColumns.RELATIVE_PATH} = ?", path)

    /**
     * What a folder is called in Albums: its own name, with Download made "Downloads" as people say it, and
     * Screenshots, Downloads and the top of the storage in the phone's language. Only the name shown; [path] stays.
     */
    fun folderName(path: String): String {
        val last = path.trimEnd('/').substringAfterLast('/')
        return when (folderKind(path)) {
            "screenshots" -> Words.of(R.string.details_folder_screenshots)
            "downloads" -> Words.of(R.string.details_folder_downloads)
            "" -> Words.of(R.string.details_folder_phone)
            else -> last
        }
    }

    /** The folder's own last name in lower case, Download made "downloads": the same whatever the phone's language. */
    private fun folderKind(path: String): String =
        when (val last = path.trimEnd('/').substringAfterLast('/').lowercase(Locale.US)) { "download" -> "downloads"; else -> last }

    /**
     * The folders outside the camera's that hold photos or videos (Screenshots, Downloads, Pictures, a messaging
     * app's), from [everything]: Screenshots first, then Downloads, then the rest by their newest picture.
     */
    fun folders(everything: List<Shot>): List<Pair<String, List<Shot>>> {
        val byFolder = everything.filter { it.folder != null && !it.folder.startsWith("$DIR/") }.groupBy { it.folder!! }
        fun rank(path: String) = when (folderKind(path)) { "screenshots" -> 0; "downloads" -> 1; else -> 2 }
        return byFolder.entries.sortedWith(compareBy<Map.Entry<String, List<Shot>>> { rank(it.key) }.thenByDescending { e -> e.value.maxOf { it.taken } })
            .map { it.key to it.value }
    }

    private suspend fun query(where: String?, arg: String?): List<Shot> = withContext(Dispatchers.IO) {
        val out = mutableListOf<Shot>()
        val files = MediaStore.Files.getContentUri("external")
        val me = KameraPlusApp.ctx.packageName
        val selection = "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.MediaColumns.IS_PENDING} = 0" +
            (where?.let { " AND $it" } ?: "")
        val args = listOfNotNull(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(), MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(), arg)
        KameraPlusApp.ctx.contentResolver.query(files,
            arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DATE_TAKEN,
                MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.OWNER_PACKAGE_NAME, MediaStore.MediaColumns.RELATIVE_PATH,
                MediaStore.MediaColumns.MIME_TYPE),
            selection, args.toTypedArray(),
            "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.Files.FileColumns._ID} DESC",
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                val base = if (video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val uri = ContentUris.withAppendedId(base, id)
                val modified = c.getLong(3) * 1000
                // Android leaves the date taken out when a photo's EXIF has no time zone (copied in, downloaded); the
                // photo's own date is read then, once, rather than showing when the file was copied.
                val taken = c.getLong(2).takeIf { it > 0 }
                    ?: (if (!video && c.getString(6) in DATED) undated.getOrPut("$id:$modified") { exifTakenNow(uri) ?: 0L } else 0L).takeIf { it > 0 }
                    ?: modified
                out += Shot(uri, video, taken, modified, c.getString(4) == me, c.getString(5))
            }
        }
        // Those with no date taken come last from the index; by their own date they go where it puts them.
        out.sortedByDescending { it.taken }
    }

    /** The kinds of photo that carry EXIF and are cheap to read it from (the header only). */
    private val DATED = setOf("image/jpeg", "image/heic", "image/heif")

    /** Dates read from photos Android left undated, by id and file date, so each is read once while the app runs. */
    private val undated = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun exifTakenNow(uri: Uri): Long? =
        runCatching { KameraPlusApp.ctx.contentResolver.openInputStream(uri)?.use { Exif.takenOf(ExifInterface(it)) } }.getOrNull()

    /** When a photo was taken, by the date in the photo itself; null for a video or a photo with none. */
    suspend fun exifTaken(shot: Shot): Long? = if (shot.video) null else withContext(Dispatchers.IO) { exifTakenNow(shot.uri) }

    /**
     * Once, for photos saved before 1.0.8: this app's own photos (its imports above all, which were dated by the
     * card's file) get the date taken in their EXIF as their date in Android's index, so they sort where they belong.
     * Other apps' photos can't be changed; the Gallery reads their EXIF when one is opened.
     */
    suspend fun redateOwn() = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        val found = mutableListOf<Pair<Uri, Long>>()
        resolver.query(images, arrayOf(MediaStore.Images.Media._ID, MediaStore.Images.Media.DATE_TAKEN),
            "${MediaStore.MediaColumns.OWNER_PACKAGE_NAME} = ?", arrayOf(KameraPlusApp.ctx.packageName), null)?.use { c ->
            while (c.moveToNext()) found += ContentUris.withAppendedId(images, c.getLong(0)) to c.getLong(1)
        }
        for ((uri, indexed) in found) runCatching {
            val taken = exifTakenNow(uri) ?: return@runCatching
            if (kotlin.math.abs(taken - indexed) >= 60_000) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.DATE_TAKEN, taken) }, null, null)
            }
        }
    }

    /**
     * Deletes a photo or video. The app may delete its own; for another camera's, Android asks first, so this
     * returns the request to show (or null when it's gone). [everywhere]: from the user's Immich server too.
     */
    suspend fun delete(shot: Shot, everywhere: Boolean = false): IntentSender? = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        if (Locked.isLocked(shot)) { Locked.delete(listOf(shot), everywhere); return@withContext null }
        Albums.idOf(shot)?.let { Albums.forget(listOf(it)) }
        try {
            resolver.delete(shot.uri, null, null)
            Immich.forget(listOf(shot.uri), everywhere)
            null
        } catch (e: SecurityException) {
            when {
                Build.VERSION.SDK_INT >= 30 -> MediaStore.createDeleteRequest(resolver, listOf(shot.uri)).intentSender
                e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                else -> throw e
            }
        }
    }

    /**
     * Deletes several at once: this app's own straight away, and for other cameras' a single request for Android to
     * confirm (returned; null when there's nothing left to ask about).
     */
    suspend fun deleteAll(shots: List<Shot>, everywhere: Boolean = false): IntentSender? = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        val ask = mutableListOf<Uri>()
        Locked.delete(shots.filter { Locked.isLocked(it) }, everywhere)
        Albums.forget(shots.mapNotNull { Albums.idOf(it) })
        val gone = mutableListOf<Uri>()
        for (s in shots) {
            if (Locked.isLocked(s)) continue
            try { resolver.delete(s.uri, null, null); gone += s.uri } catch (_: SecurityException) { ask += s.uri }
        }
        Immich.forget(gone, everywhere)
        if (ask.isEmpty() || Build.VERSION.SDK_INT < 30) null else MediaStore.createDeleteRequest(resolver, ask).intentSender
    }

    /** One line in a photo's or video's details: a label and its value. */
    data class Detail(val label: String, val value: String)

    /** The details worth reading about a photo or video, from its EXIF or its MP4 header. */
    suspend fun details(shot: Shot): List<Detail> = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        val out = mutableListOf<Detail>()
        var name: String? = null
        var bytes = 0L
        if (shot.uri.scheme == "file") shot.uri.path?.let { java.io.File(it) }?.let { name = it.name; bytes = it.length() }
        runCatching {
            resolver.query(shot.uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) { name = c.getString(0); bytes = c.getLong(1) }
            }
        }
        out += Detail(Words.of(R.string.details_taken), Words.dateTime(exifTaken(shot) ?: shot.taken))
        if (shot.video) {
            runCatching {
                MediaMetadataRetriever().run {
                    try {
                        resolver.openFileDescriptor(shot.uri, "r")?.use { setDataSource(it.fileDescriptor) }
                        val w = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull()
                        val h = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull()
                        val turn = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull() ?: 0
                        val ms = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
                        val frames = extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)?.toLongOrNull()
                        ms?.let { out += Detail(Words.of(R.string.details_length), Words.duration(it)) }
                        if (w != null && h != null) {
                            val (a, b) = if (turn % 180 == 0) w to h else h to w
                            val fps = if (frames != null && ms != null && ms > 0) " · ${Math.round(frames * 1000.0 / ms)} fps" else ""
                            out += Detail(Words.of(R.string.details_size), "$a × $b$fps")
                        }
                        extractMetadata(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toLongOrNull()?.takeIf { it > 0 }?.let {
                            out += Detail(Words.of(R.string.details_bitrate), "%.1f Mb/s".format(Locale.US, it / 1_000_000.0))
                        }
                        extractMetadata(MediaMetadataRetriever.METADATA_KEY_LOCATION)?.let { Words.iso6709(it) }?.let { out += Detail(Words.of(R.string.details_place), it) }
                    } finally { release() }
                }
            }
            // The codecs, from the file's tracks.
            runCatching {
                val ex = android.media.MediaExtractor()
                try {
                    ex.setDataSource(KameraPlusApp.ctx, shot.uri, null)
                    val kinds = (0 until ex.trackCount).mapNotNull { ex.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME) }
                    kinds.firstOrNull { it.startsWith("video/") }?.let { out += Detail(Words.of(R.string.details_video), Words.codec(it)) }
                    (0 until ex.trackCount).map { ex.getTrackFormat(it) }.firstOrNull { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("audio/") == true }?.let { f ->
                        val ch = runCatching { f.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT) }.getOrNull()
                        val hz = runCatching { f.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE) }.getOrNull()
                        out += Detail(Words.of(R.string.details_sound), listOfNotNull(Words.codec(f.getString(android.media.MediaFormat.KEY_MIME)!!),
                            ch?.let { if (it == 1) Words.of(R.string.details_sound_mono) else if (it == 2) Words.of(R.string.details_sound_stereo)
                                else Words.plural(R.plurals.details_sound_channels, it) },
                            hz?.let { "%.1f kHz".format(Locale.US, it / 1000.0).replace(".0 ", " ") }).joinToString(" · "))
                    }
                } finally { ex.release() }
            }
        } else {
            runCatching {
                resolver.openInputStream(shot.uri)?.use { stream ->
                    val e = ExifInterface(stream)
                    val w = e.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0).takeIf { it > 0 } ?: e.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
                    val h = e.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0).takeIf { it > 0 } ?: e.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
                    Words.camera(e)?.let { out += Detail(Words.of(R.string.details_camera), it) }
                    e.getAttribute(ExifInterface.TAG_LENS_MODEL)?.trim()?.takeIf { it.isNotEmpty() }?.let { out += Detail(Words.of(R.string.details_lens), it) }
                    Words.lens(e)?.let { out += Detail(Words.of(R.string.details_focal_length), it) }
                    Words.exposure(e)?.let { out += Detail(Words.of(R.string.details_exposure), it) }
                    Words.settings(e).forEach { (label, value) -> out += Detail(label, value) }
                    e.getAttributeInt(ExifInterface.TAG_FLASH, -1).takeIf { it >= 0 }?.let { out += Detail(Words.of(R.string.details_flash),
                        Words.of(if (it and 1 == 1) R.string.details_flash_fired else R.string.details_flash_off)) }
                    if (w > 0 && h > 0) {
                        val (a, b) = if (e.rotationDegrees % 180 == 0) w to h else h to w
                        out += Detail(Words.of(R.string.details_size), "$a × $b · ${"%.1f".format(Locale.US, a * b / 1_000_000.0)} MP")
                    }
                    e.latLong?.let { out += Detail(Words.of(R.string.details_place), Words.place(it[0], it[1])) }
                    e.getAttribute(ExifInterface.TAG_ARTIST)?.trim()?.takeIf { it.isNotEmpty() }?.let { out += Detail(Words.of(R.string.details_by), it) }
                    e.getAttribute(ExifInterface.TAG_COPYRIGHT)?.trim()?.takeIf { it.isNotEmpty() }?.let { out += Detail(Words.of(R.string.details_copyright), it) }
                    e.getAttribute(ExifInterface.TAG_SOFTWARE)?.takeIf { it.isNotBlank() }?.let { out += Detail(Words.of(R.string.details_software), it.trim()) }
                }
            }
        }
        name?.let { out += Detail(Words.of(R.string.details_file), if (bytes > 0) "$it · ${Words.bytes(bytes)}" else it) }
        out
    }
}
