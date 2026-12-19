package app.kompakt.cameraplus

import android.app.Activity
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import app.kompakt.cameraplus.ui.CameraScreen
import com.mudita.mmd.ThemeMMD

/**
 * What another app asked for: a photo or a video, sent to [output] when it says where, else saved to the
 * Gallery and handed back.
 */
sealed interface Request {
    val output: Uri?
    data class Photo(override val output: Uri?) : Request
    data class Video(override val output: Uri?, val limitMs: Long, val limitBytes: Long) : Request
}

/**
 * Takes one photo or video for another app ("Take photo" in Messages, a contact's picture). Mudita's Camera
 * doesn't answer these requests, so with Camera Plus installed they come here.
 */
class CaptureActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        hideStatusBar()
        val request = requestFrom(intent, this)
        setContent { ThemeMMD { CameraScreen(nav = null, request = request, done = ::done) } }
    }

    override fun onResume() {
        super.onResume()
        hideStatusBar()
    }

    /** Hands the result back: null cancels. */
    private fun done(result: Result?) {
        if (result == null) { setResult(Activity.RESULT_CANCELED); finish(); return }
        val data = Intent()
        result.saved?.let {
            data.data = it
            data.clipData = ClipData.newRawUri(null, it)
            data.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        result.small?.let { data.putExtra("data", it) }
        setResult(Activity.RESULT_OK, data)
        finish()
    }

    /** What a finished request returns: where the photo or video is, and (for a photo with nowhere to go) a small copy. */
    class Result(val saved: Uri?, val small: Bitmap?)

    companion object {
        fun requestFrom(intent: Intent, context: Context): Request {
            @Suppress("DEPRECATION")
            val asked = intent.getParcelableExtra<Uri>(MediaStore.EXTRA_OUTPUT)
                ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
            val output = safeOutput(context, asked)
            return if (intent.action == MediaStore.ACTION_VIDEO_CAPTURE) {
                Request.Video(output,
                    limitMs = intent.getIntExtra(MediaStore.EXTRA_DURATION_LIMIT, 0).toLong() * 1000,
                    limitBytes = intent.getLongExtra(MediaStore.EXTRA_SIZE_LIMIT, 0L))
            } else Request.Photo(output)
        }

        /**
         * Where another app may have its photo or video written, or null to save it to the Gallery and hand that back
         * (security check-up 2026-11-12, OFF-1). Only a content: address the asking app owns: never a file: path,
         * which could point into Camera's own storage (the Locked album's PIN), and never one of Camera's own photos.
         */
        fun safeOutput(context: Context, uri: Uri?): Uri? {
            if (uri == null || uri.scheme != ContentResolver.SCHEME_CONTENT) return null
            val authority = uri.authority ?: return null
            if (authority.startsWith(context.packageName)) return null
            val own = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
                    .flatMap { it.authority.orEmpty().split(';') }
            }.getOrDefault(emptyList())
            if (authority in own) return null
            if (authority == MediaStore.AUTHORITY) {
                // A row in the shared library: fine if the asking app made it, never one of Camera's own photos.
                val owner = runCatching {
                    context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.OWNER_PACKAGE_NAME), null, null, null)
                        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
                }.getOrNull()
                if (owner == context.packageName) return null
            }
            return uri
        }
    }
}
