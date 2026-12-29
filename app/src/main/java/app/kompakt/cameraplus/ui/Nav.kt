package app.kompakt.cameraplus.ui

import androidx.compose.runtime.mutableStateListOf

enum class Screen { Camera, Gallery, Settings, Video, Immich, About, Import, Albums, Album, Privacy, Terms, Licences, Coffee }

/** A plain back stack: ← and the phone's back key go back one step. */
class Nav(start: Screen = Screen.Camera) {
    val stack = mutableStateListOf(start)
    val top get() = stack.last()
    fun open(s: Screen) { stack += s }
    /** The album Screen.Album shows: an album's id, Albums.IMPORTED or LOCKED. */
    private val albumState = androidx.compose.runtime.mutableStateOf<String?>(null)
    var album: String?
        get() = albumState.value
        set(v) { albumState.value = v }
    fun back(): Boolean = if (stack.size > 1) { stack.removeAt(stack.lastIndex); true } else false
}
