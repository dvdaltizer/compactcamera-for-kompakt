package app.kompakt.cameraplus

import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.TimeZone

/** The time a photo was taken, from its own EXIF rather than its file's date (from a review of 1.0.7). */
class ExifTakenTest {
    private val chicago = TimeZone.getTimeZone("America/Chicago")
    private fun taken(vararg tags: Pair<String, String>) = Exif.takenOf({ name -> tags.toMap()[name] }, chicago)

    // 2026-07-04 09:30:15 in Chicago (CDT, UTC-5) is 14:30:15 UTC.
    private val july4 = 1783175415000L

    @Test fun localTimeWithNoZone() = assertEquals(july4, taken(ExifInterface.TAG_DATETIME_ORIGINAL to "2026:07:04 09:30:15"))

    @Test fun itsOwnZoneWins() = assertEquals(july4 + 2 * 3_600_000,
        taken(ExifInterface.TAG_DATETIME_ORIGINAL to "2026:07:04 09:30:15", ExifInterface.TAG_OFFSET_TIME_ORIGINAL to "-07:00"))

    @Test fun fractionOfASecond() = assertEquals(july4 + 520,
        taken(ExifInterface.TAG_DATETIME_ORIGINAL to "2026:07:04 09:30:15", ExifInterface.TAG_SUBSEC_TIME_ORIGINAL to "52"))

    @Test fun dashesAndDigitizedAsBackup() {
        assertEquals(july4, taken(ExifInterface.TAG_DATETIME_ORIGINAL to "2026-07-04 09:30:15"))
        assertEquals(july4, taken(ExifInterface.TAG_DATETIME_ORIGINAL to "0000:00:00 00:00:00", ExifInterface.TAG_DATETIME_DIGITIZED to "2026:07:04 09:30:15"))
    }

    @Test fun noDate() {
        assertNull(taken())
        assertNull(taken(ExifInterface.TAG_DATETIME_ORIGINAL to "    :  :     :  :  "))
        // The file's date (TAG_DATETIME, changed by editors) is not when it was taken.
        assertNull(taken(ExifInterface.TAG_DATETIME to "2026:07:04 09:30:15"))
    }
}
