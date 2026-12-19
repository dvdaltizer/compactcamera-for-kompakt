package app.kompakt.cameraplus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.MediaStore
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File

/** Security check-up 2026-11-12, OFF-1: another app can't aim Camera at Camera's own files. */
@RunWith(RobolectricTestRunner::class)
class CaptureSafetyTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test fun aFilePathIsNeverWrittenTo() {
        val pins = Uri.fromFile(File(context.dataDir, "shared_prefs/locked.xml"))
        assertNull(CaptureActivity.safeOutput(context, pins))
        assertNull(CaptureActivity.safeOutput(context, Uri.parse("file:///sdcard/DCIM/x.jpg")))
    }

    @Test fun cameraOwnAddressesAreRefused() {
        assertNull(CaptureActivity.safeOutput(context, Uri.parse("content://${context.packageName}.files/locked/a.jpg")))
        assertNull(CaptureActivity.safeOutput(context, Uri.parse("content://${context.packageName}/x")))
    }

    @Test fun theAskingAppsOwnAddressIsKept() {
        val theirs = Uri.parse("content://com.mudita.messages.fileprovider/camera/IMG_1.jpg")
        assertEquals(theirs, CaptureActivity.safeOutput(context, theirs))
        assertNull(CaptureActivity.safeOutput(context, null))
    }

    @Test fun aRefusedAddressFallsBackToTheGallery() {
        val bad = Intent(MediaStore.ACTION_IMAGE_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, Uri.fromFile(File(context.filesDir, "locked.json")))
        assertNull(CaptureActivity.requestFrom(bad, context).output)
        val video = Intent(MediaStore.ACTION_VIDEO_CAPTURE).putExtra(MediaStore.EXTRA_OUTPUT, Uri.parse("file:///data/x.mp4"))
        val r = CaptureActivity.requestFrom(video, context)
        assertTrue(r is Request.Video)
        assertNull(r.output)
    }

    @Test fun aMissingPinWithLockedPhotosIsNoticed() {
        val dir = File(context.filesDir, "locked").apply { mkdirs() }
        context.getSharedPreferences("locked", Context.MODE_PRIVATE).edit().clear().commit()
        assertFalse("empty album, no PIN: a first PIN is fine", Locked.pinMissing())
        File(dir, "secret.jpg").writeBytes(byteArrayOf(1, 2, 3))
        assertTrue("photos but no PIN: the PIN store was wiped", Locked.pinMissing())
        Locked.setPin("1234")
        assertFalse(Locked.pinMissing())
    }
}
