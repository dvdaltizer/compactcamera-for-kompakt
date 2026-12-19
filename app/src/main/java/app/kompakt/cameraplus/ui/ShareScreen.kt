package app.kompakt.cameraplus.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import app.kompakt.cameraplus.R
import app.kompakt.cameraplus.Shot
import app.kompakt.cameraplus.Sharing
import com.mudita.mmd.components.text.TextMMD
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** For tests: apps to list instead of asking the phone. */
internal var shareTargetsOverride: List<Sharing.Target>? = null

/**
 * Whether any app on the phone can take [shots]. Share is offered only then, so it never leads to an app that drops
 * them (the reviews were of exactly that: "you can't send them even though that shows as an option").
 */
internal fun canShare(context: android.content.Context, shots: List<Shot>): Boolean =
    shareTargetsOverride?.isNotEmpty() ?: runCatching { Sharing.targets(context, shots).isNotEmpty() }.getOrDefault(false)

/**
 * Where to send photos and videos: the phone's apps that take them, listed as Mudita lists apps (App Layout,
 * Contacts): the app's icon in a 48 dp tile 16 dp from the edge, its name from 80 dp, rows 74 dp apart. Tapping one
 * opens it with the files; ← comes back without sending.
 */
@Composable
fun ShareScreen(shots: List<Shot>, onDone: () -> Unit) {
    val context = LocalContext.current
    BackHandler(onBack = onDone)
    val targets by produceState<List<Sharing.Target>?>(shareTargetsOverride, shots) {
        if (value == null) value = withContext(Dispatchers.IO) { runCatching { Sharing.targets(context, shots) }.getOrDefault(emptyList()) }
    }
    val videos = shots.count { it.video }
    val photos = shots.size - videos
    val title = when {
        shots.size == 1 -> stringResource(if (videos == 1) R.string.share_video else R.string.share_photo)
        videos == 0 -> pluralStringResource(R.plurals.share_photos, photos, photos)
        photos == 0 -> pluralStringResource(R.plurals.share_videos, videos, videos)
        else -> pluralStringResource(R.plurals.share_items, shots.size, shots.size)
    }
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(title, onBack = onDone)
        val list = targets
        when {
            list == null -> {}
            list.isEmpty() -> Centred(Glyph.Share, stringResource(R.string.share_none_title), stringResource(R.string.share_none_line))
            else -> PagedColumn(Modifier.fillMaxSize()) {
                for (t in list) item(t.component.flattenToString()) {
                    Row(Modifier.fillMaxWidth().height(74.dp).tap(t.label) {
                        runCatching { context.startActivity(Sharing.intent(shots, t.component)) }
                        onDone()
                    }.semantics(mergeDescendants = true) { contentDescription = t.label }, verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.padding(start = Space.Margin).size(48.dp), contentAlignment = Alignment.Center) {
                            t.icon?.let { d ->
                                val bitmap = androidx.compose.runtime.remember(t) { runCatching { d.toBitmap(96, 96).asImageBitmap() }.getOrNull() }
                                bitmap?.let { Image(it, null, Modifier.size(48.dp)) }
                            }
                        }
                        TextMMD(t.label, style = MaterialTheme.typography.titleMedium, fontSize = 22.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 16.dp, end = Space.Margin))
                    }
                    RowDivider(start = 80.dp)
                }
            }
        }
    }
}
