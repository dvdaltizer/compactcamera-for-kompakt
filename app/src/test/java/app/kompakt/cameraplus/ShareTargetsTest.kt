package app.kompakt.cameraplus

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Share lists only apps that keep what's shared: Mudita's Messages drops it, so it's never offered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [31])
class ShareTargetsTest {
    private val context = ApplicationProvider.getApplicationContext<android.app.Application>()
    private val video = Shot(Uri.parse("content://test/video/1"), video = true, taken = 0, modified = 0, mine = true)
    private val photo = Shot(Uri.parse("content://test/image/2"), video = false, taken = 0, modified = 0, mine = true)

    private fun app(pkg: String, activity: String, vararg types: String) {
        val pm = shadowOf(context.packageManager)
        val component = ComponentName(pkg, activity)
        pm.addActivityIfNotPresent(component)
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            pm.addIntentFilterForActivity(component, IntentFilter(action).apply { addCategory(Intent.CATEGORY_DEFAULT); types.forEach { addDataType(it) } })
        }
    }

    @Test fun `Mudita's Messages is left out, other apps stay`() {
        app("com.mudita.messages", "com.android.messaging.ui.conversationlist.ShareIntentActivity", "image/*", "video/*")
        app("com.whatsapp", "com.whatsapp.ContactPicker", "image/*", "video/*")
        for (shots in listOf(listOf(video), listOf(photo), listOf(video, photo))) {
            val names = Sharing.targets(context, shots).map { it.component.packageName }
            assertEquals(listOf("com.whatsapp"), names)
        }
    }

    @Test fun `with only Mudita's Messages there's nothing to share to`() {
        app("com.mudita.messages", "com.android.messaging.ui.conversationlist.ShareIntentActivity", "image/*", "video/*")
        assertTrue(Sharing.targets(context, listOf(video)).isEmpty())
        assertFalse(app.kompakt.cameraplus.ui.canShare(context, listOf(video)))
        assertFalse(app.kompakt.cameraplus.ui.canShare(context, listOf(photo)))
    }
}
