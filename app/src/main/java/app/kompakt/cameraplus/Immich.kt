package app.kompakt.cameraplus

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileNotFoundException

/**
 * Sending what's taken here to the user's own Immich server (immich.app). Off until an address and an API key are typed
 * in Settings, and the app contacts nothing but that server.
 *
 * Each photo and video taken from then on is listed in immich.json and sent by a job of Android's, which waits for the
 * network the settings allow and goes on after the app is closed. What's in the Locked album goes to Immich's locked
 * folder. What's deleted on the server is deleted here too, and what's moved into its locked folder or out of it moves
 * into the Locked album or out of it: the app asks as it opens and every few seconds while it's on screen. With Delete
 * after sending, copies the server has are deleted when the app is next opened. Nothing wakes the app for any of it.
 */
object Immich {
    /**
     * One photo or video taken here. [held] while it's still being reviewed; [sent] is when the server took it (0: not
     * yet), with its [sha1] and [size] as sent; [sentLocked] is whether it went to the server's locked folder. [removing]:
     * deleted here, and to be deleted from the server too. [seen]: the server and key in Settings now are known to have it,
     * so if it's missing there later, it was deleted.
     */
    internal data class Item(
        val id: Long, val uri: String, val video: Boolean, val taken: Long, val locked: Boolean = false, val held: Boolean = false,
        val sent: Long = 0L, val sentLocked: Boolean = false, val sha1: String = "", val size: Long = 0L, val removing: Boolean = false,
        val seen: Boolean = false,
    ) {
        /** Still to send, to delete from the server, or (locked after it was sent) to move to the server's locked folder. */
        val waiting get() = !held && (sent == 0L || removing || (locked && !sentLocked))
    }

    /** What deleting a photo or video that's on the server too does. Its copy there goes to Immich's bin. */
    enum class Deleting(@androidx.annotation.StringRes val title: Int) {
        Ask(R.string.immich_deleting_ask), Phone(R.string.immich_deleting_phone), Both(R.string.immich_deleting_both),
    }

    /** Why the last try didn't work, said in Settings. */
    enum class Trouble(@androidx.annotation.StringRes val words: Int) {
        Unreachable(R.string.immich_unreachable), Key(R.string.immich_key_refused),
        Permission(R.string.immich_key_permission), Refused(R.string.immich_refused),
    }

    private val file by lazy { File(KameraPlusApp.ctx.filesDir, "immich.json") }
    private val stored by lazy { KameraPlusApp.ctx.getSharedPreferences("immich", Context.MODE_PRIVATE) }
    private var items: List<Item> = load()

    /** How many are waiting to be sent. */
    val waiting = MutableStateFlow(items.count { it.waiting })
    val trouble = MutableStateFlow<Trouble?>(null)
    /** Counts up when copies have been deleted, locked or unlocked here by themselves, for the Gallery to look again. */
    val cleared = MutableStateFlow(0)

    // The settings.
    val server = MutableStateFlow(stored.getString("server", "") ?: "")
    val key = MutableStateFlow(stored.getString("key", "") ?: "")
    val photosOnMobile = MutableStateFlow(stored.getBoolean("photosOnMobile", false))
    val videosOnMobile = MutableStateFlow(stored.getBoolean("videosOnMobile", false))
    val deleteAfter = MutableStateFlow(stored.getBoolean("deleteAfter", false))
    val days = MutableStateFlow(stored.getInt("days", 30))

    val deleting = MutableStateFlow(runCatching { Deleting.valueOf(stored.getString("deleting", "") ?: "") }.getOrDefault(Deleting.Ask))

    fun setServer(typed: String) { val t = address(typed); if (t != server.value) unseen(); server.value = t; stored.edit().putString("server", server.value).apply(); changed() }
    fun setKey(typed: String) { val t = typed.filterNot { it.isWhitespace() }; if (t != key.value) unseen(); key.value = t; stored.edit().putString("key", key.value).apply(); changed() }
    fun setPhotosOnMobile(on: Boolean) { photosOnMobile.value = on; stored.edit().putBoolean("photosOnMobile", on).apply(); schedule() }
    fun setVideosOnMobile(on: Boolean) { videosOnMobile.value = on; stored.edit().putBoolean("videosOnMobile", on).apply(); schedule() }
    fun setDeleteAfter(on: Boolean) { deleteAfter.value = on; stored.edit().putBoolean("deleteAfter", on).apply() }
    fun setDays(n: Int) { days.value = n.coerceIn(1, 3650); stored.edit().putInt("days", days.value).apply() }

    fun setDeleting(d: Deleting) { deleting.value = d; stored.edit().putString("deleting", d.name).apply() }

    fun on() = server.value.isNotEmpty() && key.value.isNotEmpty()
    private fun api() = ImmichApi(server.value, key.value)
    private fun changed() { trouble.value = null; schedule(); watch() }
    /** Another server or account may never have had them, which mustn't look like they were deleted there. */
    private fun unseen() = change { list -> list.map { it.copy(seen = false) } }

    /**
     * The server's address as typed, made whole: https unless http:// is typed (a server at home without a certificate),
     * and without a slash or /api at the end.
     */
    fun address(typed: String): String {
        val t = typed.filterNot { it.isWhitespace() }
        if (t.isEmpty()) return ""
        val scheme = if (t.startsWith("http://", ignoreCase = true)) "http://" else "https://"
        val rest = t.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "").trimEnd('/').removeSuffix("/api").trimEnd('/')
        return if (rest.isEmpty()) "" else scheme + rest
    }

    // The list.
    private fun load(): List<Item> = runCatching {
        val a = JSONArray(File(KameraPlusApp.ctx.filesDir, "immich.json").readText())
        (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            Item(o.getLong("id"), o.getString("uri"), o.getBoolean("video"), o.getLong("taken"), o.optBoolean("locked"), o.optBoolean("held"),
                o.optLong("sent"), o.optBoolean("sentLocked"), o.optString("sha1"), o.optLong("size"), o.optBoolean("removing"), o.optBoolean("seen"))
        }
    }.getOrDefault(emptyList())

    @Synchronized private fun change(edit: (List<Item>) -> List<Item>) {
        val next = edit(items)
        if (next == items) return
        items = next
        waiting.value = next.count { it.waiting }
        val a = JSONArray()
        for (it in next) a.put(JSONObject().put("id", it.id).put("uri", it.uri).put("video", it.video).put("taken", it.taken)
            .put("locked", it.locked).put("held", it.held).put("sent", it.sent).put("sentLocked", it.sentLocked)
            .put("sha1", it.sha1).put("size", it.size).put("removing", it.removing).put("seen", it.seen))
        runCatching {
            val tmp = File(file.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(file)
        }
    }

    @Synchronized internal fun listed(): List<Item> = items
    private fun find(id: Long) = listed().firstOrNull { it.id == id }

    /** A photo or video just taken. [held] while it's shown for ✓ or the bin: it's sent once that closes ([release]). */
    fun add(uri: Uri, video: Boolean, taken: Long, held: Boolean) {
        if (!on()) return
        change { list -> list + Item((list.maxOfOrNull { it.id } ?: 0L) + 1, uri.toString(), video, taken, held = held) }
        if (!held) schedule()
    }

    /** The review of [uri] closed without the bin (null: every review, as the app is left). */
    fun release(uri: Uri?) {
        if (listed().none { it.held && (uri == null || it.uri == uri.toString()) }) return
        change { list -> list.map { if (it.held && (uri == null || it.uri == uri.toString())) it.copy(held = false) else it } }
        schedule()
    }

    /**
     * Deleted on the phone: not sent if it hasn't been. What the server already has stays there, unless [everywhere]: then
     * it's deleted there too, at the next network.
     */
    fun forget(uris: Collection<Uri>, everywhere: Boolean = false) {
        val gone = uris.map { it.toString() }.toSet()
        change { list -> list.mapNotNull { if (it.uri !in gone) it else if (everywhere && deletable(it)) it.copy(removing = true) else null } }
        if (everywhere) schedule()
    }

    /** On the server (or on its way), and not in its locked folder, where an API key can't delete anything. */
    private fun deletable(it: Item) = if (it.sent > 0L) !it.sentLocked else it.id == underWay && !it.locked

    /** Whether any of these can be deleted from the server too. */
    fun canDelete(shots: Collection<Shot>) = on() && records(shots).any(::deletable)

    /** Whether any of these is in the server's locked folder, and so stays there when it's deleted here. */
    fun staysLocked(shots: Collection<Shot>) = on() && records(shots).any { it.sentLocked }

    private fun records(shots: Collection<Shot>): List<Item> {
        val uris = shots.map { it.uri.toString() }.toSet()
        return listed().filter { it.uri in uris }
    }

    /** Moved into the Locked album or back out of it, so it has another address. */
    fun moved(from: Uri, to: Uri, locked: Boolean) {
        change { list -> list.map { if (it.uri == from.toString()) it.copy(uri = to.toString(), locked = locked) else it } }
        schedule()
    }

    // Sending.
    private const val WIFI_JOB = 1
    private const val ANY_JOB = 2
    /** How many of Android's jobs are running now; changed on the main thread only. */
    private var running = 0
    /** Something was added while a job ran: look again once it's done. Asking for a job that's running would stop it. */
    private var again = false
    private val sending = Mutex()
    /** The one being sent now. */
    @Volatile private var underWay = 0L

    /** Whether it may go over mobile data: only sending waits for Wi-Fi, moving and deleting are a few bytes. */
    private fun mobile(it: Item) = it.sent > 0L || it.removing || if (it.video) videosOnMobile.value else photosOnMobile.value

    /** Asks Android to run a job as soon as there's a network that what's waiting may use. */
    fun schedule() {
        KameraPlusApp.scope.launch {
            if (running > 0) { again = true; return@launch }
            val list = if (on()) listed().filter { it.waiting } else emptyList()
            ask(WIFI_JOB, list.any { !mobile(it) })
            ask(ANY_JOB, list.any { mobile(it) })
        }
    }

    private fun ask(id: Int, wanted: Boolean) {
        val jobs = KameraPlusApp.ctx.getSystemService(JobScheduler::class.java) ?: return
        if (!wanted) { jobs.cancel(id); return }
        // Through a VPN too: its network says what it runs over.
        val network = NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .apply { if (id == WIFI_JOB) addTransportType(NetworkCapabilities.TRANSPORT_WIFI) }.build()
        runCatching {
            jobs.schedule(JobInfo.Builder(id, ComponentName(KameraPlusApp.ctx, ImmichJob::class.java))
                .setRequiredNetwork(network).setPersisted(true).build())
        }
    }

    internal fun started() { running++ }
    internal fun finished() { running--; if (running == 0 && again) { again = false; schedule() } }

    /** The network in use, and whether it's Wi-Fi (or a cable); null with none. */
    private fun network(): Pair<Network, Boolean>? {
        val m = KameraPlusApp.ctx.getSystemService(ConnectivityManager::class.java) ?: return null
        val n = m.activeNetwork ?: return null
        val can = m.getNetworkCapabilities(n) ?: return null
        return n to (can.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) || can.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
    }

    /**
     * Sends what's waiting, oldest first, one at a time. The network is looked at again before each, and each goes over
     * that very network, so a video never slips onto mobile data when Wi-Fi ends. Returns whether to try again later.
     */
    internal suspend fun send(): Boolean = sending.withLock {
        val tried = mutableSetOf<Long>()
        var refused: Trouble? = null
        while (on()) {
            val (network, wifi) = network() ?: return true
            val item = listed().firstOrNull { it.waiting && it.id !in tried && (wifi || mobile(it)) } ?: break
            tried += item.id
            try {
                underWay = item.id
                if (item.removing) removeOne(item, api().over(network)) else sendOne(item, api().over(network))
            } catch (e: ImmichApi.Refusal) {
                when (e.code) {
                    401 -> { trouble.value = Trouble.Key; return false }
                    // Not allowed to send; or only to move or delete, and then the others still go.
                    403 -> { if (item.sent == 0L) { trouble.value = Trouble.Permission; return false }; refused = Trouble.Permission }
                    // This one isn't taken (too big for the server, or the account is full): the others still go.
                    in 400..499 -> refused = Trouble.Refused
                    else -> { trouble.value = Trouble.Unreachable; return true }
                }
            } catch (e: FileNotFoundException) {
                // Gone from the phone (deleted in another app); if it only moved into Locked meanwhile, it's tried there.
                if (find(item.id)?.uri == item.uri) change { list -> list.filter { it.id != item.id } } else tried -= item.id
            } catch (e: SecurityException) {
                // Android won't let the app read this one now: it's passed over, and the others still go.
                refused = Trouble.Refused
            } catch (e: java.io.IOException) {
                trouble.value = Trouble.Unreachable
                return true
            } finally { underWay = 0L }
        }
        if (tried.isNotEmpty()) trouble.value = refused
        false
    }

    /** Deletes from the server what was deleted here. */
    private suspend fun removeOne(item: Item, api: ImmichApi) {
        fun drop() = change { list -> list.filter { it.id != item.id } }
        // Sending it was cut short, and the phone's copy is gone: there's nothing to delete.
        if (item.sent == 0L) return drop()
        try { api.check(listOf(item.sha1))[item.sha1]?.let { api.delete(it) } }
        catch (e: ImmichApi.Refusal) { if (e.code == 400) drop(); throw e }
        drop()
    }

    private suspend fun sendOne(item: Item, api: ImmichApi) {
        if (item.sent == 0L) {
            val media = Media(Uri.parse(item.uri))
            val sha1 = media.sha1()
            val to = server.value to key.value
            val name = media.name() ?: if (item.video) "video.mp4" else "photo.jpg"
            val new = api.upload(name, item.video, item.taken, sha1, media.size, item.locked) { media.open() }
            // Already there (sent by another app, say): it's in the library, not the locked folder, unless it's moved.
            change { list -> list.map { if (it.id == item.id) it.copy(sent = System.currentTimeMillis(), sentLocked = item.locked && new, sha1 = sha1, size = media.size,
                seen = to == (server.value to key.value)) else it } }
        }
        // Locked since it was sent, or while it was being sent.
        val now = find(item.id) ?: return
        if (now.removing) return removeOne(now, api)
        if (now.locked && !now.sentLocked) {
            // 400: it's in the locked folder already, out of a key's reach.
            try { api.check(listOf(now.sha1))[now.sha1]?.let { api.lock(it) } }
            catch (e: ImmichApi.Refusal) { if (e.code != 400) throw e }
            change { list -> list.map { if (it.id == now.id) it.copy(sentLocked = true) else it } }
        }
    }

    /** Whether the address and key work, said by [trouble]: asked when they're typed, and from Settings. */
    suspend fun test() {
        if (!on()) return
        trouble.value = try {
            // A checksum nothing has: the answer needs the same permission as sending.
            api().check(listOf("0".repeat(40)))
            null
        } catch (e: ImmichApi.Refusal) {
            when (e.code) { 401 -> Trouble.Key; 403 -> Trouble.Permission; else -> Trouble.Unreachable }
        } catch (e: Exception) { Trouble.Unreachable }
        if (trouble.value == null) schedule()
    }

    // While the app is open.
    private var visible = false
    private var watching: Job? = null

    /** The app came on screen: whatever is left goes, and the server is asked what changed there. */
    fun opened() {
        visible = true
        release(null)
        if (on()) schedule()
        watch()
    }

    /** The app left the screen: a shot still shown is kept, so it's sent, and the server isn't asked anything more. */
    fun closed() {
        visible = false
        watching?.cancel()
        release(null)
    }

    /**
     * Asks the server what was deleted or locked there, now and every few seconds until the app leaves the screen. (Immich can also
     * say so by itself, but only to a key that's allowed everything.) Old copies are deleted once, when the camera is up.
     */
    private fun watch() {
        if (!visible || !on() || watching?.isActive == true) return
        watching = KameraPlusApp.scope.launch {
            delay(1000)
            var first = true
            while (on()) {
                runCatching { follow() }
                runCatching { followLocked() }
                if (first) {
                    first = false
                    delay(4000)
                    if (deleteAfter.value) runCatching { clear() }
                }
                delay(pace(listed().count { it.sent > 0L }, network()?.second == true))
            }
        }
    }

    /** How long to wait between two questions: longer over mobile data, and the more there is to ask about. */
    internal fun pace(count: Int, wifi: Boolean) = (if (wifi) 10_000L else 60_000L) * (1 + count / 100)

    /**
     * Deletes here what was deleted on the server: what's in its bin, and what it had and no longer has (the locked folder
     * has no bin). Without a clear answer nothing is deleted.
     */
    internal suspend fun follow() = withContext(Dispatchers.IO) {
        val asked = server.value to key.value
        val api = api().over((network() ?: return@withContext).first)
        for (some in listed().filter { it.sent > 0L && !it.removing }.chunked(100)) {
            val answers = api.look(some.map { it.sha1 })
            if (asked != (server.value to key.value)) return@withContext
            val gone = some.filter { item -> answers[item.sha1]?.let { if (it.id == null) item.seen else it.binned } == true }
            val there = some.filter { !it.seen && answers[it.sha1]?.id != null }.map { it.id }.toSet() - gone.map { it.id }.toSet()
            if (there.isNotEmpty()) change { list -> list.map { if (it.id in there) it.copy(seen = true) else it } }
            deleteHere(gone)
        }
    }

    /**
     * Moves to the Locked album what was moved to the server's locked folder, and back to the Gallery what was moved out
     * of it. What was locked or unlocked on the phone alone is left as it is.
     */
    internal suspend fun followLocked() = withContext(Dispatchers.IO) {
        val asked = server.value to key.value
        val api = api().over((network() ?: return@withContext).first)
        for (some in listed().filter { it.sent > 0L && !it.removing && it.locked == it.sentLocked }.chunked(100)) {
            val there = api.look(some.map { it.sha1 }).filterValues { it.id != null && !it.binned }.mapValues { it.value.id!! }
            val locked = api.locked(there.values.distinct())
            if (asked != (server.value to key.value)) return@withContext
            lockHere(some.filter { !it.locked && there[it.sha1] in locked })
            unlockHere(some.filter { it.locked && it.sha1 in there && there[it.sha1] !in locked })
        }
    }

    /** Moves these to the Locked album. Once begun, it's finished. */
    private suspend fun lockHere(some: List<Item>) = withContext(NonCancellable) {
        var moved = 0
        for (item in some) {
            // Moved or deleted since the list was read: left alone.
            if (find(item.id) != item) continue
            val uri = Uri.parse(item.uri)
            try { Media(uri).size } catch (_: FileNotFoundException) { forget(listOf(uri)); continue } catch (_: Exception) { continue }
            fun there(yes: Boolean) = change { list -> list.map { if (it.id == item.id) it.copy(sentLocked = yes) else it } }
            // It's in the server's locked folder already, so there's nothing to ask for once it's locked here.
            there(true)
            val ask = runCatching { Locked.lock(listOf(Shot(uri, item.video, item.taken, item.taken, mine = true))) }
            // Android would want to ask, which nobody is waiting for: it stays where it was.
            if (ask.getOrNull() != null) Locked.confirmed(false)
            if (find(item.id)?.locked == true) moved++ else there(false)
        }
        if (moved > 0) cleared.value++
    }

    /** Moves these back to the Gallery. Once begun, it's finished. */
    private suspend fun unlockHere(some: List<Item>) = withContext(NonCancellable) {
        var moved = 0
        for (item in some) {
            // Moved or deleted since the list was read: left alone.
            if (find(item.id) != item) continue
            runCatching { Locked.unlock(listOf(Shot(Uri.parse(item.uri), item.video, item.taken, item.taken, mine = true))) }
            if (find(item.id)?.locked != false) continue
            change { list -> list.map { if (it.id == item.id) it.copy(sentLocked = false) else it } }
            moved++
        }
        if (moved > 0) cleared.value++
    }

    /** What was sent at least [days] days ago, and is where it belongs on the server. */
    internal fun due(list: List<Item>, days: Int, now: Long) =
        list.filter { it.sent > 0L && !it.waiting && now - it.sent >= days * 86_400_000L }

    /**
     * Deletes the phone's copies that are due, each only if the server says now that it has that very file (in its bin
     * counts) and the phone's is still the size it was when sent. Without an answer nothing is deleted.
     */
    internal suspend fun clear() = withContext(Dispatchers.IO) {
        for (some in due(listed(), days.value, System.currentTimeMillis()).chunked(100)) {
            val there = api().check(some.map { it.sha1 })
            if (deleteAfter.value) deleteHere(some.filter { it.sha1 in there })
        }
    }

    /** Deletes the phone's copies of these, each only if it's still the size it was when sent. Once begun, it's finished. */
    private suspend fun deleteHere(some: List<Item>) = withContext(NonCancellable) {
        var gone = 0
        for (item in some) {
            // Moved or deleted since the list was read: left alone.
            if (find(item.id) != item) continue
            val uri = Uri.parse(item.uri)
            val size = try { Media(uri).size } catch (_: FileNotFoundException) { forget(listOf(uri)); continue } catch (_: Exception) { continue }
            if (size != item.size) continue
            val shot = Shot(uri, item.video, item.taken, item.taken, mine = true)
            // Null: deleted. Otherwise Android would want to ask, which nobody is waiting for.
            if (runCatching { Shots.delete(shot) == null }.getOrDefault(false)) { Thumbs.forget(shot); gone++ }
        }
        if (gone > 0) cleared.value++
    }

    /** A photo or video's bytes, from the shared library or the Locked album. */
    private class Media(private val uri: Uri) {
        private val resolver = KameraPlusApp.ctx.contentResolver
        val size: Long = resolver.openFileDescriptor(uri, "r")?.use { it.statSize } ?: throw FileNotFoundException()
        fun open() = resolver.openInputStream(uri) ?: throw FileNotFoundException()
        fun sha1(): String {
            val digest = java.security.MessageDigest.getInstance("SHA-1")
            open().use { input ->
                val buffer = ByteArray(1 shl 16)
                while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
        fun name(): String? = if (uri.scheme == "file") uri.lastPathSegment else runCatching {
            resolver.query(uri, arrayOf(android.provider.MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull()
    }
}

/** Android runs this when there's a network for what's waiting, whether or not the app is open. */
class ImmichJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val works = mutableMapOf<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        Immich.started()
        works[params.jobId] = scope.launch {
            try {
                val retry = withContext(Dispatchers.IO) { runCatching { Immich.send() }.getOrDefault(true) }
                jobFinished(params, retry)
            } finally { Immich.finished() }
        }
        return true
    }

    /** The network went, or Android wants its time back: what was being sent starts over next time. */
    override fun onStopJob(params: JobParameters): Boolean {
        works.remove(params.jobId)?.cancel()
        return true
    }

    override fun onDestroy() { works.values.forEach { it.cancel() }; super.onDestroy() }
}
