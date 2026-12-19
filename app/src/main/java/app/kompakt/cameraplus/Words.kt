package app.kompakt.cameraplus

import androidx.exifinterface.media.ExifInterface
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** How numbers read in the app: short, as a photographer would say them. */
object Words {
    /** A phrase in the phone's language, for code with no screen to ask. */
    fun of(@androidx.annotation.StringRes id: Int, vararg args: Any): String = KameraPlusApp.ctx.getString(id, *args)

    /** "1 photo", "3 photos": the plural form the phone's language wants for [n]. */
    fun plural(@androidx.annotation.PluralsRes id: Int, n: Int, vararg args: Any): String =
        KameraPlusApp.ctx.resources.getQuantityString(id, n, *(if (args.isEmpty()) arrayOf<Any>(n) else args))

    fun dateTime(ms: Long): String =
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

    /** 0:07, 2:15, 1:02:03. */
    fun duration(ms: Long): String {
        val s = (ms + 500) / 1000
        val h = s / 3600
        val m = s % 3600 / 60
        val sec = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, sec) else "%d:%02d".format(m, sec)
    }

    fun bytes(n: Long): String = when {
        n >= 1_000_000 -> "%.1f MB".format(Locale.US, n / 1_000_000.0)
        n >= 1_000 -> "${(n / 1_000.0).roundToInt()} KB"
        else -> plural(R.plurals.details_bytes, n.toInt())
    }

    /** 1/60 s, 1/4 s, 0.4 s or 2 s, as a camera shows a shutter speed. */
    fun shutter(seconds: Double): String = when {
        seconds <= 0 -> "?"
        seconds < 0.3 -> "1/${(1 / seconds).roundToInt()} s"
        seconds < 1 -> "%.1f s".format(Locale.US, seconds)
        else -> "${seconds.roundToInt()} s"
    }

    /** 1/17 s · f/2.8 · ISO 940, from what the photo's EXIF holds. */
    fun exposure(e: ExifInterface): String? {
        val parts = mutableListOf<String>()
        e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_TIME, 0.0).takeIf { it > 0 }?.let { parts += shutter(it) }
        e.getAttributeDouble(ExifInterface.TAG_F_NUMBER, 0.0).takeIf { it > 0 }?.let { parts += "f/" + trim(it) }
        e.getAttributeInt(ExifInterface.TAG_PHOTOGRAPHIC_SENSITIVITY, 0).takeIf { it > 0 }?.let { parts += "ISO $it" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
    }

    /** "Panasonic DC-S5M2", without the maker twice ("Canon Canon EOS R6" → "Canon EOS R6"). */
    fun camera(e: ExifInterface): String? {
        val make = e.getAttribute(ExifInterface.TAG_MAKE)?.trim().orEmpty()
        val model = e.getAttribute(ExifInterface.TAG_MODEL)?.trim().orEmpty()
        val brand = make.split(' ').firstOrNull().orEmpty()
        val name = when {
            model.isEmpty() -> make
            brand.isNotEmpty() && model.startsWith(brand, ignoreCase = true) -> model
            else -> "$make $model".trim()
        }
        return name.takeIf { it.isNotEmpty() }
    }

    /** The camera's settings for the shot, each as (label, value): mode, compensation, metering, white balance. */
    fun settings(e: ExifInterface): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        when (e.getAttributeInt(ExifInterface.TAG_EXPOSURE_PROGRAM, 0)) {
            1 -> R.string.details_mode_manual; 2 -> R.string.details_mode_program; 3 -> R.string.details_mode_aperture
            4 -> R.string.details_mode_shutter; 5 -> R.string.details_mode_creative; 6 -> R.string.details_mode_action
            7 -> R.string.details_mode_portrait; 8 -> R.string.details_mode_landscape; else -> null
        }?.let { out += of(R.string.details_mode) to of(it) }
        e.getAttributeDouble(ExifInterface.TAG_EXPOSURE_BIAS_VALUE, 0.0).takeIf { kotlin.math.abs(it) >= 0.05 }?.let {
            out += of(R.string.details_compensation) to (if (it > 0) "+" else "−") + "%.1f".format(Locale.US, abs(it)).removeSuffix(".0") + " EV"
        }
        when (e.getAttributeInt(ExifInterface.TAG_METERING_MODE, 0)) {
            1 -> R.string.details_metering_average; 2 -> R.string.details_metering_centre; 3 -> R.string.details_metering_spot
            4 -> R.string.details_metering_multi_spot; 5 -> R.string.details_metering_multi_zone; 6 -> R.string.details_metering_partial
            else -> null
        }?.let { out += of(R.string.details_metering) to of(it) }
        val light = when (e.getAttributeInt(ExifInterface.TAG_LIGHT_SOURCE, 0)) {
            1 -> R.string.details_light_daylight; 2 -> R.string.details_light_fluorescent; 3 -> R.string.details_light_tungsten
            4 -> R.string.details_light_flash; 9 -> R.string.details_light_fine_weather; 10 -> R.string.details_light_cloudy
            11 -> R.string.details_light_shade; else -> null
        }
        if (e.hasAttribute(ExifInterface.TAG_WHITE_BALANCE)) {
            val wb = if (e.getAttributeInt(ExifInterface.TAG_WHITE_BALANCE, 0) == 0) R.string.details_white_balance_auto
                else light ?: R.string.details_white_balance_by_hand
            out += of(R.string.details_white_balance) to of(wb)
        }
        return out
    }

    /** "HEVC", "H.264", "AAC" for a codec's MIME type. */
    fun codec(mime: String): String = when (mime.lowercase()) {
        "video/hevc" -> "HEVC (H.265)"; "video/avc" -> "H.264"; "video/mp4v-es" -> "MPEG-4"; "video/x-vnd.on2.vp9" -> "VP9"
        "video/av01" -> "AV1"; "audio/mp4a-latm" -> "AAC"; "audio/raw" -> "PCM"; "audio/3gpp" -> "AMR"; "audio/opus" -> "Opus"
        else -> mime.substringAfter('/').uppercase()
    }

    /** 3.3 mm (24 mm equivalent). */
    fun lens(e: ExifInterface): String? {
        val mm = e.getAttributeDouble(ExifInterface.TAG_FOCAL_LENGTH, 0.0).takeIf { it > 0 } ?: return null
        val eq = e.getAttributeInt(ExifInterface.TAG_FOCAL_LENGTH_IN_35MM_FILM, 0)
        return if (eq > 0) of(R.string.details_lens_equivalent, trim(mm), eq) else "${trim(mm)} mm"
    }

    /** 40.7128° N, 74.0060° W. */
    fun place(lat: Double, lon: Double): String =
        "%.4f° %s, %.4f° %s".format(Locale.US, abs(lat), if (lat >= 0) "N" else "S", abs(lon), if (lon >= 0) "E" else "W")

    /** A video's place, as MP4 stores it ("+40.7128-074.0060/"). */
    fun iso6709(s: String): String? {
        val m = Regex("""([+-]\d+(?:\.\d+)?)([+-]\d+(?:\.\d+)?)""").find(s) ?: return null
        val lat = m.groupValues[1].toDoubleOrNull() ?: return null
        val lon = m.groupValues[2].toDoubleOrNull() ?: return null
        return place(lat, lon)
    }

    private fun trim(v: Double): String = if (v == v.toLong().toDouble()) v.toLong().toString() else "%.1f".format(Locale.US, v)
}
