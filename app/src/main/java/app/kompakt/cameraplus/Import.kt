package app.kompakt.cameraplus

import android.content.ContentUris
import android.content.ContentValues
import android.net.Uri
import android.os.Environment
import android.os.storage.StorageManager
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Importing from a card or drive plugged into the phone: a USB-C card reader, a camera set to USB storage (mass
 * storage) mode, or the Kompakt's own microSD slot, copied into DCIM/Camera with their own names and dates. Only what
 * the phone can show is offered: no RAW.
 *
 * The microSD slot is mounted for apps to see, and its media store indexes it. A USB drive isn't (Android 11 on:
 * `mountFlags=0`, under /mnt/media_rw): apps reach it only through the system's folder picker, so Import asks for the
 * card there once (Android remembers it per card) and then walks its folders itself.
 */
object Import {
    /** A photo or video found on a card: as a [Shot] to show, and what's needed to copy it. */
    data class Found(val shot: Shot, val name: String, val size: Long, val mime: String, val already: Boolean)

    /** The kinds the Kompakt opens (camera RAW files such as .CR2, .NEF and .ARW are left out). */
    private val PHOTOS = setOf("image/jpeg", "image/png", "image/heic", "image/heif", "image/webp")
    private val VIDEOS = setOf("video/mp4", "video/3gpp", "video/quicktime", "video/mp2t")
    /** By name, for files a card's provider doesn't type (AVCHD's .MTS, say). */
    private val BY_EXTENSION = mapOf("jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "heic" to "image/heic",
        "heif" to "image/heif", "webp" to "image/webp", "mp4" to "video/mp4", "m4v" to "video/mp4", "mov" to "video/quicktime",
        "3gp" to "video/3gpp", "mts" to "video/mp2t", "m2ts" to "video/mp2t")

    /** The kind of file a name is, if the phone can show it (null for RAW and the rest). */
    fun mimeOf(name: String): String? = BY_EXTENSION[name.substringAfterLast('.', "").lowercase()]

    /** A USB storage device is plugged in (a card reader, or a camera in storage mode): it may need the folder picker. */
    fun usbStorage(): Boolean {
        val usb = KameraPlusApp.ctx.getSystemService(android.hardware.usb.UsbManager::class.java) ?: return false
        return usb.deviceList.values.any { d ->
            (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == android.hardware.usb.UsbConstants.USB_CLASS_MASS_STORAGE }
        }
    }

    /**
     * Cards the folder picker has given access to (kept by Android across restarts). A folder on the phone's own storage
     * isn't a card (its photos are in the Gallery already), so one picked by mistake is let go here.
     */
    private fun trees(): List<Uri> {
        val resolver = KameraPlusApp.ctx.contentResolver
        return resolver.persistedUriPermissions
            .filter { it.isReadPermission && android.provider.DocumentsContract.isTreeUri(it.uri) }.map { it.uri }
            .filter { tree ->
                val phone = onPhone(tree)
                if (phone) runCatching { resolver.releasePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
                !phone
            }
    }

    /** Whether a picked folder is on the phone's own storage rather than a card. */
    fun onPhone(tree: Uri): Boolean = runCatching {
        android.provider.DocumentsContract.getTreeDocumentId(tree).startsWith("primary:")
    }.getOrDefault(false)

    /** Keeps the folder picker's answer, so this card isn't asked about again; false when it's the phone's own storage. */
    fun allow(tree: Uri): Boolean {
        if (onPhone(tree)) return false
        runCatching { KameraPlusApp.ctx.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        return true
    }

    /** A USB card Android has mounted: its id, which the folder picker can open at, and its name ("LUMIX"). */
    data class Card(val id: String, val label: String?) {
        /** The card's top folder, for the folder picker to start at. */
        val start: Uri get() = android.provider.DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "$id:")
    }

    /**
     * The USB cards Android has mounted, from its own list of volumes (they aren't among the ones apps are shown).
     * A card is mounted a second or two after the reader is plugged in; empty if this list can't be read.
     */
    fun usbCards(): List<Card> = runCatching {
        val storage = KameraPlusApp.ctx.getSystemService(StorageManager::class.java)
        val volumes = StorageManager::class.java.getMethod("getVolumes").invoke(storage) as List<*>
        volumes.mapNotNull { v ->
            val c = v?.javaClass ?: return@mapNotNull null
            runCatching {
                val public = c.getField("type").getInt(v) == 0            // VolumeInfo.TYPE_PUBLIC
                val state = c.getField("state").getInt(v)                 // STATE_MOUNTED or STATE_MOUNTED_READ_ONLY
                val uuid = c.getField("fsUuid").get(v) as String?
                val disk = c.getMethod("getDisk").invoke(v)
                val usb = disk != null && disk.javaClass.getMethod("isUsb").invoke(disk) == true
                if (public && (state == 2 || state == 3) && uuid != null && usb) Card(uuid, c.getField("fsLabel").get(v) as String?) else null
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    /** Whether a card given through the folder picker is plugged in now. */
    suspend fun allowedCardIn(): Boolean = withContext(Dispatchers.IO) { trees().any { reachable(it) } }

    private fun reachable(tree: Uri): Boolean = runCatching {
        val root = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, android.provider.DocumentsContract.getTreeDocumentId(tree))
        KameraPlusApp.ctx.contentResolver.query(root, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID), null, null, null)?.use { true } ?: false
    }.getOrDefault(false)

    /** A card's photos and videos, walking its folders (hidden ones and the camera's own system folders aside). */
    private fun walk(tree: Uri, here: Set<Pair<String, Long>>, out: MutableList<Found>) {
        val resolver = KameraPlusApp.ctx.contentResolver
        fun visit(docId: String, depth: Int) {
            if (depth > 7 || out.size > 20000) return
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(tree, docId)
            val rows = runCatching {
                resolver.query(children, arrayOf(android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME, android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                    android.provider.DocumentsContract.Document.COLUMN_SIZE, android.provider.DocumentsContract.Document.COLUMN_LAST_MODIFIED),
                    null, null, null)
            }.getOrNull() ?: return
            val folders = mutableListOf<String>()
            rows.use { c ->
                while (c.moveToNext()) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val type = c.getString(2)?.lowercase()
                    if (name.startsWith(".")) continue
                    if (type == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) { folders += id; continue }
                    val mime = (type?.takeIf { it in PHOTOS || it in VIDEOS }) ?: BY_EXTENSION[name.substringAfterLast('.', "").lowercase()] ?: continue
                    val video = mime in VIDEOS
                    val size = c.getLong(3)
                    val modified = c.getLong(4)
                    val uri = android.provider.DocumentsContract.buildDocumentUriUsingTree(tree, id)
                    out += Found(Shot(uri, video, modified, modified, mine = false), name, size, mime, already = (name to size) in here)
                }
            }
            for (f in folders) visit(f, depth + 1)
        }
        visit(android.provider.DocumentsContract.getTreeDocumentId(tree), 0)
    }

    /** The cards and drives plugged in now, as the media store's volume names. */
    fun sources(): List<String> {
        val storage = KameraPlusApp.ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return storage.storageVolumes.filter { it.isRemovable && it.state == Environment.MEDIA_MOUNTED }
            .mapNotNull { it.mediaStoreVolumeName }
    }

    /**
     * Everything the cards (and, with [cameras], allowed cameras) hold that the phone can show, newest first, each
     * marked if it's already in the Gallery.
     */
    suspend fun find(cameras: Boolean = true, checkVideos: Boolean = true): List<Found> = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        // What's already here, by name and size.
        val here = HashSet<Pair<String, Long>>()
        resolver.query(MediaStore.Files.getContentUri("external"),
            arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE),
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?", arrayOf("${Shots.DIR}/%"), null)?.use { c ->
            while (c.moveToNext()) here += (c.getString(0) ?: "") to c.getLong(1)
        }
        val out = mutableListOf<Found>()
        // A card reader read directly; else USB cards given through the folder picker, when plugged in; cameras in PTP mode.
        val direct = if (cameras) runCatching { CardReader.find(here) }.getOrNull() else null
        if (direct != null) out += direct
        else for (tree in trees()) if (reachable(tree)) walk(tree, here, out)
        if (cameras) out += runCatching { Ptp.find(here) }.getOrDefault(emptyList())
        for (volume in sources()) {
            resolver.query(MediaStore.Files.getContentUri(volume),
                arrayOf(MediaStore.Files.FileColumns._ID, MediaStore.Files.FileColumns.MEDIA_TYPE, MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.MIME_TYPE, MediaStore.MediaColumns.DATE_TAKEN,
                    MediaStore.MediaColumns.DATE_MODIFIED),
                // Not the card's own DCIM/Camera: that's in the Gallery already (imports saved to the microSD card go there).
                "${MediaStore.Files.FileColumns.MEDIA_TYPE} IN (?, ?) AND ${MediaStore.MediaColumns.IS_PENDING} = 0 AND " +
                    "${MediaStore.MediaColumns.RELATIVE_PATH} NOT LIKE ?",
                arrayOf(MediaStore.Files.FileColumns.MEDIA_TYPE_IMAGE.toString(), MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO.toString(), "${Shots.DIR}/%"),
                "${MediaStore.MediaColumns.DATE_TAKEN} DESC, ${MediaStore.Files.FileColumns._ID} DESC")?.use { c ->
                while (c.moveToNext()) {
                    val video = c.getInt(1) == MediaStore.Files.FileColumns.MEDIA_TYPE_VIDEO
                    val mime = c.getString(4)?.lowercase() ?: continue
                    if (mime !in (if (video) VIDEOS else PHOTOS)) continue
                    val name = c.getString(2) ?: continue
                    val size = c.getLong(3)
                    val base = if (video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
                    val modified = c.getLong(6) * 1000
                    val shot = Shot(ContentUris.withAppendedId(base, c.getLong(0)), video, c.getLong(5).takeIf { it > 0 } ?: modified, modified, mine = false)
                    out += Found(shot, name, size, mime, already = (name to size) in here)
                }
            }
        }
        // Only videos the phone can play: a camera's 4K or 10-bit video is more than the Kompakt's decoder takes.
        // Without [checkVideos], only videos already known to play (so the photos show at once).
        out.filter { !it.shot.video || (if (checkVideos) playable(it) else checked[it.name to it.size] == true) }
            .sortedByDescending { it.shot.taken }
    }

    /**
     * What's been checked, by name and size, kept across visits: a check reads the video's header, about 0.6 s a
     * video over USB.
     */
    private val checkedFile by lazy { java.io.File(KameraPlusApp.ctx.filesDir, "import-videos.txt") }
    private val checked by lazy {
        java.util.concurrent.ConcurrentHashMap<Pair<String, Long>, Boolean>().also { map ->
            runCatching { checkedFile.readLines().forEach { line ->
                val p = line.split('\t')
                if (p.size == 3) p[1].toLongOrNull()?.let { map[p[0] to it] = p[2] == "1" }
            } }
        }
    }

    /**
     * Whether the phone has a decoder for this video as it is (its codec, profile, size and frame rate). A camera's
     * own videos over PTP are kept: they'd have to be copied off the camera to be looked at.
     */
    private fun playable(f: Found): Boolean {
        if (f.shot.uri.scheme == "ptp") return true
        return checked.getOrPut(f.name to f.size) {
            val ex = android.media.MediaExtractor()
            try {
                if (f.shot.uri.scheme == "usbcard") ex.setDataSource(CardReader.source(f.shot.uri))
                else ex.setDataSource(KameraPlusApp.ctx, f.shot.uri, null)
                val codecs = android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS)
                val video = (0 until ex.trackCount).map { ex.getTrackFormat(it) }
                    .filter { it.getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true }
                val ok = video.isNotEmpty() && video.all { codecs.findDecoderForFormat(it) != null }
                android.util.Log.i("KameraPlus", "import check ${f.name}: ${video.firstOrNull()} -> $ok")
                runCatching { checkedFile.appendText("${f.name}\t${f.size}\t${if (ok) 1 else 0}\n") }
                ok
            } catch (e: Exception) {
                android.util.Log.i("KameraPlus", "import check ${f.name}: $e")
                false
            } finally { ex.release() }
        }
    }

    /** Copies [item] into DCIM/Camera with its own name and date taken. */
    /** Where imports can be saved: the phone, and the microSD card when one is in. [free] in bytes. */
    data class Place(val volume: String, val title: String, val free: Long)

    fun places(): List<Place> {
        val storage = KameraPlusApp.ctx.getSystemService(StorageManager::class.java) ?: return emptyList()
        return storage.storageVolumes.filter { it.state == Environment.MEDIA_MOUNTED && it.mediaStoreVolumeName != null }
            .sortedBy { !it.isPrimary }
            .map { v -> Place(if (v.isPrimary) MediaStore.VOLUME_EXTERNAL_PRIMARY else v.mediaStoreVolumeName!!,
                Words.of(if (v.isPrimary) R.string.import_place_phone else R.string.import_place_sd), v.directory?.usableSpace ?: 0L) }
    }

    /** Copies [item] into DCIM/Camera on [volume] (the phone unless the microSD card is chosen). */
    suspend fun copy(item: Found, volume: String = MediaStore.VOLUME_EXTERNAL_PRIMARY): Uri = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        val collection = if (item.shot.video) MediaStore.Video.Media.getContentUri(volume) else MediaStore.Images.Media.getContentUri(volume)
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, item.name)
            put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, Shots.DIR)
            put(MediaStore.MediaColumns.DATE_TAKEN, item.shot.taken)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: throw java.io.IOException("Couldn't save.")
        try {
            if (item.shot.uri.scheme == "usbcard") {
                resolver.openOutputStream(uri)?.use { CardReader.copy(item.shot.uri, it) } ?: throw java.io.IOException("Couldn't save.")
            } else if (item.shot.uri.scheme == "ptp") {
                val ok = resolver.openFileDescriptor(uri, "w")?.use { Ptp.copy(item.shot.uri, it) } ?: false
                if (!ok) throw java.io.IOException("Couldn't read the camera.")
            } else resolver.openInputStream(item.shot.uri)?.use { input ->
                resolver.openOutputStream(uri)?.use { input.copyTo(it, 1 shl 16) } ?: throw java.io.IOException("Couldn't save.")
            } ?: throw java.io.IOException("Couldn't read the card.")
            // A photo is dated by when it was taken, from its EXIF, not by the card's file (which a computer or a
            // copy can change).
            val taken = if (item.shot.video) null
                else runCatching { resolver.openInputStream(uri)?.use { Exif.takenOf(androidx.exifinterface.media.ExifInterface(it)) } }.getOrNull()
            resolver.update(uri, ContentValues().apply {
                put(MediaStore.MediaColumns.IS_PENDING, 0)
                taken?.let { put(MediaStore.MediaColumns.DATE_TAKEN, it) }
            }, null, null)
            Albums.add(Albums.IMPORTED, listOf(ContentUris.parseId(uri)))
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        uri
    }
}
