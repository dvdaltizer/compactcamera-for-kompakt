package app.kompakt.cameraplus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.LruCache
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Small pictures of photos and videos for the Gallery, made by the app itself and kept in its private cache.
 *
 * Android's own thumbnails (ContentResolver.loadThumbnail) are saved as small JPEGs in Pictures/.thumbnails, and
 * Apple Photos imports those beside the real photos. Nothing here ever asks for one, so browsing the Gallery
 * adds nothing a cable import can see.
 */
object Thumbs {
    private val memory = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
    }
    private val dir by lazy { File(KameraPlusApp.ctx.cacheDir, "thumbs").apply { mkdirs() } }

    /** A picture of [shot] at least [side] px on its short side (or as close as the source allows). */
    suspend fun of(shot: Shot, side: Int): Bitmap? = withContext(Dispatchers.IO) {
        // By the whole address: a card's numbers start again from 1, like the phone's.
        val key = "${Integer.toHexString(shot.uri.toString().hashCode())}_${shot.modified}_$side" + if (shot.uri.scheme == "usbcard") "c2" else ""
        memory.get(key)?.let { return@withContext it }
        val file = File(dir, "$key.jpg")
        val cached = if (file.exists()) BitmapFactory.decodeFile(file.path) else null
        val made = cached ?: runCatching {
            when {
                shot.uri.scheme == "ptp" -> Ptp.thumbnail(shot.uri)  // a camera's own small picture
                shot.uri.scheme == "usbcard" -> CardReader.thumbnail(shot.uri, side, shot.video)
                shot.video -> videoFrame(shot.uri, side)
                else -> photo(shot.uri, side)
            }
        }.getOrNull()
        if (made != null) {
            memory.put(key, made)
            // Only small pictures are kept on disk; a full-screen one is quicker to decode again than to store.
            if (cached == null && side <= 400) runCatching { file.outputStream().use { made.compress(Bitmap.CompressFormat.JPEG, 85, it) } }
        }
        made
    }

    /** A photo decoded at about [side] px: the camera's embedded preview when it's big enough, else a scaled decode. */
    fun photo(uri: Uri, side: Int): Bitmap? = photoFrom(side) { KameraPlusApp.ctx.contentResolver.openInputStream(uri) }

    /** The same, from wherever [open] reads the photo (each call starts it again from the top). */
    fun photoFrom(side: Int, open: () -> java.io.InputStream?): Bitmap? {
        var turn = 0
        var small: Bitmap? = null
        runCatching { open()?.use {
            val exif = ExifInterface(it)
            turn = exif.rotationDegrees
            if (side <= 200) small = exif.thumbnailBitmap?.let { t ->
                // A camera's preview is 4:3 even for a 16:9 photo, with black bands: cut it to the photo's shape.
                val w = exif.getAttributeInt(ExifInterface.TAG_PIXEL_X_DIMENSION, 0)
                val h = exif.getAttributeInt(ExifInterface.TAG_PIXEL_Y_DIMENSION, 0)
                if (w > 0 && h > 0) shaped(t, w.toFloat() / h) else t
            }
        } }
        small?.let { if (minOf(it.width, it.height) >= side * 3 / 4) return turned(it, turn) }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        open()?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        var sample = 1
        while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= side) sample *= 2
        val decoded = open()?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            ?: return null
        return turned(decoded, turn)
    }

    private fun videoFrame(uri: Uri, side: Int): Bitmap? {
        val r = MediaMetadataRetriever()
        try {
            KameraPlusApp.ctx.contentResolver.openFileDescriptor(uri, "r")?.use { r.setDataSource(it.fileDescriptor) } ?: return null
            return r.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, side * 2, side * 2)
        } finally { r.release() }
    }

    /** The middle of [b] at [aspect] (width over height), when it's clearly a different shape. */
    private fun shaped(b: Bitmap, aspect: Float): Bitmap {
        val now = b.width.toFloat() / b.height
        if (kotlin.math.abs(now - aspect) / aspect < 0.05f) return b
        return if (aspect > now) {
            val h = (b.width / aspect).toInt().coerceIn(1, b.height)
            Bitmap.createBitmap(b, 0, (b.height - h) / 2, b.width, h)
        } else {
            val w = (b.height * aspect).toInt().coerceIn(1, b.width)
            Bitmap.createBitmap(b, (b.width - w) / 2, 0, w, b.height)
        }
    }

    /** A plain tile with words on it, for a video the phone can't make a picture of ("4K video"). */
    fun words(text: String, side: Int): Bitmap {
        val w = side * 4 / 3
        val b = Bitmap.createBitmap(w, side, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(b)
        c.drawColor(0xFFE6E6E6.toInt())
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK; textSize = side / 7f; textAlign = android.graphics.Paint.Align.CENTER
            typeface = android.graphics.Typeface.DEFAULT_BOLD
        }
        c.drawText(text, w / 2f, side * 0.28f, paint)
        return b
    }

    private fun turned(b: Bitmap, degrees: Int): Bitmap {
        if (degrees == 0) return b
        val t = Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
        if (t !== b) b.recycle()
        return t
    }

    /** Drops what's cached for a photo or video that's been deleted. */
    fun forget(shot: Shot) {
        val prefix = "${Integer.toHexString(shot.uri.toString().hashCode())}_"
        memory.snapshot().keys.filter { it.startsWith(prefix) }.forEach { memory.remove(it) }
        dir.listFiles { f -> f.name.startsWith(prefix) }?.forEach { it.delete() }
    }
}
