package app.kompakt.cameraplus

import android.location.Location
import androidx.exifinterface.media.ExifInterface
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** The lens, read from the camera when it opens: 3.3 mm at f/2.8 on the Kompakt, about 24 mm on 35 mm film. */
data class Lens(val focalMm: Float, val aperture: Float, val sensorWidthMm: Float, val sensorHeightMm: Float) {
    /** The focal length a 35 mm camera would need for the same view (by the diagonal, as EXIF means it). */
    val equivalentMm: Int
        get() {
            val diagonal = sqrt(sensorWidthMm * sensorWidthMm + sensorHeightMm * sensorHeightMm)
            return if (diagonal > 0f) (focalMm * 43.27f / diagonal).roundToInt() else 0
        }
}

/** What the camera reported for one shot (from the capture result), for anything its own EXIF leaves out. */
data class Facts(val exposureNs: Long?, val iso: Int?, val aperture: Float?, val focalMm: Float?, val flashFired: Boolean?)

/**
 * Completes a photo's EXIF. The Kompakt's camera already writes the date, exposure, ISO, aperture, focal length,
 * flash and white balance; this keeps all of that and adds what it leaves out: the time zone, where it was taken,
 * the lens and its 35 mm equivalent, the app, and a unique ID. Anything missing from the camera's own EXIF is
 * filled from [facts].
 */
object Exif {
    /**
     * When a photo was taken, from its own EXIF: DateTimeOriginal (or DateTimeDigitized), with its fraction of a second
     * and its time zone when the file has them. Cameras write local time, so with no zone it's read in [zone], the
     * phone's. Null when the photo has no date. Android's own index often leaves this out (a photo imported or
     * copied in, with no zone), and then only the file's date is left, which is when it was copied, not taken.
     */
    fun takenOf(exif: ExifInterface, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): Long? = takenOf(exif::getAttribute, zone)

    /** The same, from any lookup of EXIF tags by name. */
    fun takenOf(tag: (String) -> String?, zone: java.util.TimeZone): Long? {
        val tags = listOf(
            Triple(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, ExifInterface.TAG_OFFSET_TIME_ORIGINAL),
            Triple(ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_SUBSEC_TIME_DIGITIZED, ExifInterface.TAG_OFFSET_TIME_DIGITIZED),
        )
        for ((date, sub, off) in tags) {
            val text = tag(date)?.trim()?.takeIf { it.length >= 19 } ?: continue
            // "2026:11:30 14:05:09", and some cameras' "2026-11-30 14:05:09".
            val stamp = text.substring(0, 19).toCharArray().also { it[4] = ':'; it[7] = ':' }.concatToString()
            if (stamp.startsWith("0000")) continue
            val offset = tag(off)?.trim()?.takeIf { Regex("[+-]\\d{2}:\\d{2}").matches(it) }
            val format = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).apply {
                isLenient = false
                timeZone = if (offset != null) java.util.TimeZone.getTimeZone("GMT$offset") else zone
            }
            val ms = runCatching { format.parse(stamp) }.getOrNull()?.time ?: continue
            val fraction = tag(sub)?.trim()?.takeWhile { it.isDigit() }?.take(3)?.padEnd(3, '0')?.toIntOrNull() ?: 0
            return ms + fraction
        }
        return null
    }

    fun complete(exif: ExifInterface, taken: Long, where: Location?, facts: Facts?, lens: Lens?, software: String) {
        fun missing(tag: String) = exif.getAttribute(tag).isNullOrBlank()
        fun zero(tag: String) = missing(tag) || exif.getAttributeDouble(tag, 0.0) == 0.0

        val date = Date(taken)
        val stamp = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(date)
        val offset = SimpleDateFormat("XXX", Locale.US).format(date)
        for (tag in listOf(ExifInterface.TAG_DATETIME_ORIGINAL, ExifInterface.TAG_DATETIME_DIGITIZED, ExifInterface.TAG_DATETIME)) {
            if (missing(tag)) exif.setAttribute(tag, stamp)
        }
        // The camera writes local time with no zone; without one, importers guess and photos land hours out of place.
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_DIGITIZED, offset)
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME, offset)
        if (missing(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL)) exif.setAttribute(ExifInterface.TAG_SUBSEC_TIME_ORIGINAL, "%03d".format(taken % 1000))

        if (missing(ExifInterface.TAG_MAKE)) exif.setAttribute(ExifInterface.TAG_MAKE, android.os.Build.MANUFACTURER)
        if (missing(ExifInterface.TAG_MODEL)) exif.setAttribute(ExifInterface.TAG_MODEL, android.os.Build.MODEL)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, software)

        if (facts != null) {
            facts.exposureNs?.let { if (zero(ExifInterface.TAG_EXPOSURE_TIME)) exif.setAttribute(ExifInterface.TAG_EXPOSURE_TIME, (it / 1e9).toString()) }
            facts.iso?.let { if (zero(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY)) exif.setAttribute(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, it.toString()) }
            facts.aperture?.let { if (zero(ExifInterface.TAG_F_NUMBER)) exif.setAttribute(ExifInterface.TAG_F_NUMBER, it.toString()) }
            facts.focalMm?.let { if (zero(ExifInterface.TAG_FOCAL_LENGTH)) exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, rational(it)) }
            facts.flashFired?.let {
                // 1 fired, 0 didn't.
                if (missing(ExifInterface.TAG_FLASH)) exif.setAttribute(ExifInterface.TAG_FLASH, if (it) "1" else "0")
            }
        }

        if (lens != null) {
            if (zero(ExifInterface.TAG_FOCAL_LENGTH)) exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH, rational(lens.focalMm))
            if (zero(ExifInterface.TAG_F_NUMBER)) exif.setAttribute(ExifInterface.TAG_F_NUMBER, lens.aperture.toString())
            // The camera writes 0 here, which importers read as "unknown".
            if (lens.equivalentMm > 0 && zero(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM)) {
                exif.setAttribute(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, lens.equivalentMm.toString())
            }
            val f = rational(lens.focalMm)
            val n = rational(lens.aperture)
            exif.setAttribute(ExifInterface.TAG_LENS_SPECIFICATION, "$f,$f,$n,$n")
            exif.setAttribute(ExifInterface.TAG_LENS_MAKE, android.os.Build.MANUFACTURER)
            exif.setAttribute(ExifInterface.TAG_LENS_MODEL, "${android.os.Build.MODEL} ${trim(lens.focalMm)}mm f/${trim(lens.aperture)}")
        }

        if (where != null) {
            exif.setGpsInfo(where)
            if (where.hasAccuracy()) exif.setAttribute(ExifInterface.TAG_GPS_H_POSITIONING_ERROR, rational(where.accuracy))
            // setGpsInfo writes the fix's own time; keep it, as GPS time is what the tag means.
        }

        exif.setAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID, UUID.randomUUID().toString().replace("-", ""))
        exif.saveAttributes()
    }

    /** A positive number as an EXIF rational, to a thousandth. */
    internal fun rational(v: Float) = "${(v * 1000).roundToInt()}/1000"

    private fun trim(v: Float): String = if (v == v.toInt().toFloat()) v.toInt().toString() else "%.1f".format(Locale.US, v)
}
