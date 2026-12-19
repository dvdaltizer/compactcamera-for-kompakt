package app.kompakt.cameraplus

import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable

/**
 * Handing photos and videos to other apps (Messages, OpenBubbles, Beeper, Bluetooth…): the apps that take them, and
 * the share itself, which lets the chosen app read just those files.
 */
object Sharing {
    /** An app that takes these files: its name, its icon and the screen that receives them. */
    class Target(val label: String, val icon: Drawable?, val component: ComponentName)

    private fun action(shots: List<Shot>) = if (shots.size == 1) Intent.ACTION_SEND else Intent.ACTION_SEND_MULTIPLE

    /** The concrete types present, since apps declare image/jpeg or video/mp4 rather than a mix. */
    private fun types(shots: List<Shot>) = shots.map { if (it.video) "video/mp4" else "image/jpeg" }.distinct()

    /** What's sent: photos alone as images, videos alone as videos, a mix as anything. */
    private fun type(shots: List<Shot>) = when {
        shots.all { it.video } -> "video/*"
        shots.none { it.video } -> "image/*"
        else -> "*/*"
    }

    /**
     * Apps that say they take photos and videos but drop them. Mudita's Messages (1.3.3) opens a conversation with
     * nothing attached when a photo or a video is shared to it, and its own album button lists pictures only, so
     * offering it only ever failed (tried on the author's Kompakt, Dec 1, 2026). It comes back here once Mudita fixes it.
     */
    private val DROPS_SHARES = setOf("com.mudita.messages")

    /** Apps that take every kind of file being shared, by name; this app itself is left out, and so are apps that drop them. */
    fun targets(context: Context, shots: List<Shot>): List<Target> {
        val pm = context.packageManager
        val perType = types(shots).map { t ->
            pm.queryIntentActivities(Intent(action(shots)).setType(t), PackageManager.MATCH_DEFAULT_ONLY)
        }
        val first = perType.firstOrNull().orEmpty()
        return first.filter { r ->
            r.activityInfo.packageName != context.packageName && r.activityInfo.packageName !in DROPS_SHARES &&
                perType.drop(1).all { list -> list.any { it.activityInfo.name == r.activityInfo.name && it.activityInfo.packageName == r.activityInfo.packageName } }
        }.map { r ->
            Target(r.loadLabel(pm).toString(), runCatching { r.loadIcon(pm) }.getOrNull(),
                ComponentName(r.activityInfo.packageName, r.activityInfo.name))
        }.distinctBy { it.component }.sortedBy { it.label.lowercase() }
    }

    /** The share itself, for one target: the files go as content addresses the app may read once. */
    fun intent(shots: List<Shot>, target: ComponentName? = null): Intent {
        val uris = ArrayList(shots.map { it.uri })
        return Intent(action(shots)).apply {
            type = type(shots)
            if (uris.size == 1) putExtra(Intent.EXTRA_STREAM, uris[0]) else putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            clipData = ClipData.newRawUri(null, uris[0]).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            component = target
        }
    }
}
