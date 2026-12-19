package app.kompakt.cameraplus

import android.graphics.Bitmap
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.media.MediaDataSource
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.InputStream
import java.io.OutputStream

/**
 * A USB-C card reader (or a camera in USB storage mode) read by Kamera+ itself: Android only asks "Allow Kamera+ to
 * access …?" (or nothing, when Kamera+ was opened for the reader), with no folder picker. Android hides USB drives from
 * apps (Android 11 on), so the reader is read as a computer would (UsbDisk.kt) and the card's FAT32 or exFAT is read
 * here (CardFs.kt). Taking the reader from Android unmounts the card for Android until it's plugged in again.
 *
 * Files are named `usbcard://<device>/<n>` inside the app, one card at a time; every read is made in turn.
 */
object CardReader {
    private val usb get() = KameraPlusApp.ctx.getSystemService(UsbManager::class.java)

    /** USB storage plugged in: card readers, cameras in storage mode. */
    fun readers(): List<UsbDevice> = usb?.deviceList?.values?.filter { d ->
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_MASS_STORAGE }
    }.orEmpty()

    /** A reader plugged in that Kamera+ may not use yet. */
    fun waiting(): UsbDevice? = readers().firstOrNull { usb?.hasPermission(it) != true }

    internal const val MOST_FILES = 20000
    internal const val MOST_FOLDERS = 5000
    /** How long a card's listing may take: a card of a few thousand photos lists in about 4 s. */
    private const val LOOK_MS = 90_000L

    private var openId = -1
    private var disk: UsbDisk? = null
    private var files = listOf<Pair<CardFs, CardFs.Entry>>()
    private var listed: List<Import.Found>? = null

    /** What the last look found: the card's name, or whether it couldn't be read (so the folder picker is the way). */
    @Volatile var label: String? = null
        private set
    @Volatile var failed = false
        private set

    /** Lets the reader go. */
    @Synchronized fun close() {
        runCatching { disk?.close() }
        disk = null
        openId = -1
        files = emptyList()
        listed = null
    }

    /**
     * Everything on the allowed readers' cards that the phone can show, each marked if it's already [here] (by name
     * and size). Null when no reader is plugged in and allowed.
     */
    @Synchronized fun find(here: Set<Pair<String, Long>>): List<Import.Found>? {
        val d = readers().firstOrNull { usb?.hasPermission(it) == true }
        if (d == null) { close(); failed = false; return null }
        if (d.deviceId == openId) listed?.let { return it.map { f -> f.copy(already = (f.name to f.size) in here) } }
        close()
        val began = System.currentTimeMillis()
        val opened = runCatching { usb?.let { UsbDisk.open(it, d) } }.getOrNull()
        android.util.Log.i("KameraPlus", "card reader opened in ${System.currentTimeMillis() - began} ms: ${opened != null}")
        if (opened == null) { failed = true; return null }
        val volumes = runCatching { CardFs.mount(opened) }.getOrDefault(emptyList())
        if (volumes.isEmpty()) { opened.close(); failed = true; return null }
        disk = opened
        openId = d.deviceId
        label = volumes.firstNotNullOfOrNull { it.label }
        val all = walk(volumes, began)
        val out = all.mapIndexed { i, (_, e) ->
            val mime = Import.mimeOf(e.name)!!
            val shot = Shot(Uri.parse("usbcard://${d.deviceId}/$i"), mime.startsWith("video/"), e.modified, e.modified, mine = false)
            Import.Found(shot, e.name, e.size, mime, already = (e.name to e.size) in here)
        }
        files = all
        listed = out
        android.util.Log.i("KameraPlus", "card read in ${System.currentTimeMillis() - began} ms: ${out.size} files")
        failed = false
        return out
    }

    /**
     * The photos and videos on a card's [volumes] (whatever [keep] takes, by name), folder by folder from the top.
     * A damaged card can't keep Import busy: each folder is read once (a folder that lists itself or one above it is
     * skipped), at most MOST_FOLDERS of them, for at most LOOK_MS from [began], and three folders that can't be read
     * end it. Up to 1.0.1 such a card could keep Camera reading for ever (security check-up OFF-6).
     */
    internal fun walk(
        volumes: List<CardFs>, began: Long, now: () -> Long = System::currentTimeMillis,
        keep: (String) -> Boolean = { Import.mimeOf(it) != null },
    ): List<Pair<CardFs, CardFs.Entry>> {
        val all = mutableListOf<Pair<CardFs, CardFs.Entry>>()
        var folders = 0
        var unreadable = 0
        fun enough() = all.size > MOST_FILES || folders > MOST_FOLDERS || unreadable >= 3 || now() - began > LOOK_MS
        for (fs in volumes) {
            val visited = HashSet<Long>()
            fun visit(dir: CardFs.Entry, depth: Int) {
                if (depth > 7 || enough() || !visited.add(dir.cluster)) return
                folders++
                val entries = runCatching { fs.list(dir) }.getOrElse { unreadable++; emptyList() }
                for (e in entries) {
                    if (enough()) return
                    if (e.name.startsWith(".")) continue
                    if (e.dir) {
                        // Not the card's own system folders.
                        if (depth == 0 && e.name.equals("System Volume Information", true)) continue
                        visit(e, depth + 1)
                        continue
                    }
                    if (keep(e.name)) all += fs to e
                }
            }
            visit(fs.root, 0)
        }
        return all
    }

    private fun fileOf(uri: Uri): Pair<CardFs, CardFs.Entry>? {
        if (uri.host?.toIntOrNull() != openId) return null
        return uri.lastPathSegment?.toIntOrNull()?.let { files.getOrNull(it) }
    }

    @Synchronized private fun readAt(uri: Uri, pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        val (fs, e) = fileOf(uri) ?: return -1
        return fs.readAt(e, pos, buf, off, len)
    }

    @Synchronized private fun sizeOf(uri: Uri): Long = fileOf(uri)?.second?.size ?: -1

    /** A file on the card to read from the start (buffered: each read is a trip to the reader). */
    fun stream(uri: Uri): InputStream = java.io.BufferedInputStream(object : InputStream() {
        var pos = 0L
        val one = ByteArray(1)
        override fun read(): Int = if (read(one, 0, 1) <= 0) -1 else one[0].toInt() and 0xFF
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val n = readAt(uri, pos, b, off, len)
            if (n <= 0) return -1
            pos += n
            return n
        }
        override fun skip(n: Long): Long {
            val size = sizeOf(uri)
            val s = n.coerceIn(0, (size - pos).coerceAtLeast(0))
            pos += s
            return s
        }
    }, 1 shl 16)

    /** The card's file as a source for Android's video readers (they ask for pieces from their own threads). */
    fun source(uri: Uri): MediaDataSource = object : MediaDataSource() {
        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int =
            if (size == 0) 0 else this@CardReader.readAt(uri, position, buffer, offset, size)
        override fun getSize(): Long = sizeOf(uri)
        override fun close() {}
    }

    /** The photo's own preview, or the video's first frame, at about [side] px. */
    fun thumbnail(uri: Uri, side: Int, video: Boolean): Bitmap? {
        if (!video) return Thumbs.photoFrom(side) { stream(uri) }
        val r = MediaMetadataRetriever()
        try {
            r.setDataSource(source(uri))
            r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side * 2, side * 2)?.let { return it }
            // The phone can't decode it (a 4K video, say): say what it is instead.
            val w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            val tall = maxOf(w, h)
            val kind = when {
                tall >= 3800 -> Words.of(R.string.import_tile_4k_video)
                tall > 0 -> Words.of(R.string.import_tile_p_video, minOf(w, h))
                else -> Words.of(R.string.import_tile_video)
            }
            return Thumbs.words(kind, side)
        } finally { r.release() }
    }

    /** Copies the card's file into [out], a megabyte at a time. */
    fun copy(uri: Uri, out: OutputStream) {
        val size = sizeOf(uri)
        if (size < 0) throw java.io.IOException("The card reader was unplugged.")
        val buf = ByteArray(1 shl 20)
        var pos = 0L
        while (pos < size) {
            val n = readAt(uri, pos, buf, 0, buf.size)
            if (n <= 0) throw java.io.IOException("Couldn't read the card.")
            out.write(buf, 0, n)
            pos += n
        }
    }
}
