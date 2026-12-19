package app.kompakt.cameraplus

import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Albums, as on an iPhone: names for sets of photos and videos that stay where they are, in DCIM/Camera (so a
 * computer's import, Mudita's Gallery and Kamera+'s own Gallery still see everything). A photo can be in several.
 * Kept in the app's own files as media store ids. "Imported" is filled by Import by itself.
 * Locked photos aren't here: they're moved out of the shared library altogether (Locked.kt).
 */
object Albums {
    data class Album(val id: String, val name: String, val members: List<Long>)

    const val IMPORTED = "imported"

    private val file by lazy { File(KameraPlusApp.ctx.filesDir, "albums.json") }
    val all = MutableStateFlow(load())

    private fun load(): List<Album> = runCatching {
        val a = JSONArray(File(KameraPlusApp.ctx.filesDir, "albums.json").readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val m = o.getJSONArray("members")
            Album(o.getString("id"), o.getString("name"), (0 until m.length()).map { m.getLong(it) })
        }
    }.getOrDefault(emptyList())

    @Synchronized private fun save(list: List<Album>) {
        all.value = list
        val a = JSONArray()
        for (al in list) a.put(JSONObject().put("id", al.id).put("name", al.name).put("members", JSONArray(al.members)))
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(file)
        }
    }

    /** The user's own albums, in the order they were made (Imported apart). */
    fun mine(): List<Album> = all.value.filter { it.id != IMPORTED }

    /** An album by its id. Imported is called by its name in the phone's language, whatever its file says. */
    fun get(id: String): Album? {
        val found = all.value.firstOrNull { it.id == id }
        if (id != IMPORTED) return found
        return (found ?: Album(IMPORTED, "", emptyList())).copy(name = Words.of(R.string.albums_imported))
    }

    @Synchronized fun create(name: String): Album {
        val a = Album("a" + System.currentTimeMillis().toString(36), name.trim(), emptyList())
        save(all.value + a)
        return a
    }

    @Synchronized fun rename(id: String, name: String) = save(all.value.map { if (it.id == id) it.copy(name = name.trim()) else it })

    /** Only the album goes; its photos stay in the Gallery. */
    @Synchronized fun delete(id: String) = save(all.value.filter { it.id != id })

    @Synchronized fun add(id: String, ids: Collection<Long>) {
        val list = all.value.toMutableList()
        val at = list.indexOfFirst { it.id == id }
        if (at < 0) {
            if (id == IMPORTED) list += Album(IMPORTED, "Imported", ids.distinct()) else return
        } else list[at] = list[at].copy(members = (list[at].members + ids).distinct())
        save(list)
    }

    @Synchronized fun remove(id: String, ids: Collection<Long>) {
        val gone = ids.toSet()
        save(all.value.map { if (it.id == id) it.copy(members = it.members.filter { m -> m !in gone }) else it })
    }

    /** Photos deleted or locked leave every album. */
    @Synchronized fun forget(ids: Collection<Long>) {
        val gone = ids.toSet()
        if (all.value.none { a -> a.members.any { it in gone } }) return
        save(all.value.map { it.copy(members = it.members.filter { m -> m !in gone }) })
    }

    /** A Gallery photo's media store id. */
    fun idOf(shot: Shot): Long? = if (shot.uri.scheme == "content") shot.uri.lastPathSegment?.toLongOrNull() else null
}
