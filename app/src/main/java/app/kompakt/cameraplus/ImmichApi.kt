package app.kompakt.cameraplus

import android.net.Network
import kotlinx.coroutines.suspendCancellableCoroutine
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.time.Instant
import kotlin.concurrent.thread
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The five calls to Immich's API the app makes, as version 4.0 documents them (version 3 takes them too). The key needs
 * asset.upload, asset.update to move photos that are locked after they were sent, and asset.delete to delete them there.
 */
class ImmichApi(private val server: String, private val key: String, private val network: Network? = null) {
    /** The server answered, but not with yes. */
    class Refusal(val code: Int, val words: String = "") : IOException("Immich answered $code")

    /** The same, over one network only. */
    fun over(network: Network) = ImmichApi(server, key, network)

    /**
     * Sends a photo or video: to the locked folder if [locked], else the library. True if it's new there, false if the
     * server had it already (it goes by the checksum, sent first so that nothing is sent twice).
     */
    suspend fun upload(name: String, video: Boolean, taken: Long, sha1: String, size: Long, locked: Boolean, open: () -> InputStream): Boolean {
        val edge = "CompactCamera" + java.util.UUID.randomUUID().toString().replace("-", "")
        val clean = name.filter { it != '"' && it >= ' ' }
        val time = Instant.ofEpochMilli(taken).toString()
        val head = buildString {
            for ((k, v) in listOf("fileCreatedAt" to time, "fileModifiedAt" to time, "filename" to clean, "visibility" to if (locked) "locked" else "timeline"))
                append("--$edge\r\nContent-Disposition: form-data; name=\"$k\"\r\n\r\n$v\r\n")
            append("--$edge\r\nContent-Disposition: form-data; name=\"assetData\"; filename=\"$clean\"\r\n")
            append("Content-Type: ${if (video) "video/mp4" else "image/jpeg"}\r\n\r\n")
        }.toByteArray()
        val tail = "\r\n--$edge--\r\n".toByteArray()
        return call("POST", "/assets", "multipart/form-data; boundary=$edge", mapOf("x-immich-checksum" to sha1), head.size + size + tail.size, {
            it.write(head)
            open().use { input -> input.copyTo(it, 1 shl 16) }
            it.write(tail)
        }) { code, body ->
            // A Wi-Fi sign-in page can answer "OK" too: only the photo's id from the server counts.
            if (JSONObject(body).getString("id").isEmpty()) throw IOException("No id")
            code == 201
        }
    }

    /** What the server says of a checksum: its [id] there (null: it doesn't have it), and whether it's in the bin. */
    class Found(val id: String?, val binned: Boolean)

    /** Which of these checksums the server has, in its bin included, each with its id there. */
    suspend fun check(sha1s: List<String>): Map<String, String> =
        look(sha1s).mapNotNull { (sha1, found) -> found.id?.let { sha1 to it } }.toMap()

    /** The server's answer for each of these checksums. One it says nothing clear about is left out. */
    suspend fun look(sha1s: List<String>): Map<String, Found> {
        val assets = JSONArray()
        for (s in sha1s) assets.put(JSONObject().put("id", s).put("checksum", s))
        return json("POST", "/assets/bulk-upload-check", JSONObject().put("assets", assets)) { _, body ->
            val results = JSONObject(body).getJSONArray("results")
            (0 until results.length()).map { results.getJSONObject(it) }.mapNotNull {
                val id = it.optString("assetId")
                val found = when (it.getString("action")) {
                    "accept" -> Found(null, false)
                    "reject" -> if (it.optString("reason") == "duplicate" && id.isNotEmpty()) Found(id, it.optBoolean("isTrashed")) else null
                    else -> null
                }
                found?.let { f -> it.getString("id") to f }
            }.toMap()
        }
    }

    /** Moves a photo or video to the locked folder. (An API key can't take it out again: Immich wants its PIN for that.) */
    suspend fun lock(id: String) {
        val body = JSONObject().put("ids", JSONArray().put(id)).put("visibility", "locked")
        // PATCH from version 4 on; earlier ones know it as PUT.
        try { json("PATCH", "/assets", body) { _, _ -> } }
        catch (e: Refusal) { if (e.code == 404 || e.code == 405) json("PUT", "/assets", body) { _, _ -> } else throw e }
    }

    /**
     * Which of these (by their ids there) are in the server's locked folder. A key isn't shown what's in it, but it's
     * refused a change to it, by name; so a change is asked for that's never made: the same one twice, which the server
     * turns down once it has looked at whether each may be changed. One refusal stands for all, so they're halved until
     * it's known which.
     */
    suspend fun locked(ids: List<String>): Set<String> {
        if (ids.isEmpty()) return emptySet()
        val items = JSONArray()
        for (id in ids + ids.first()) items.put(JSONObject().put("assetId", id).put("key", "compactcamera").put("value", JSONObject()))
        val refused = try { json("PUT", "/assets/metadata", JSONObject().put("items", items)) { _, _ -> false } }
        catch (e: Refusal) {
            when {
                e.code == 400 && "asset.update access" in e.words -> true
                // Turned down for being asked twice: each may be changed, so none is locked. Anything else says neither.
                e.code == 400 && "Duplicate items" in e.words -> false
                else -> throw e
            }
        }
        if (!refused) return emptySet()
        if (ids.size == 1) return ids.toSet()
        return locked(ids.take(ids.size / 2)) + locked(ids.drop(ids.size / 2))
    }

    /** Puts a photo or video in the server's bin. */
    suspend fun delete(id: String) = json("DELETE", "/assets", JSONObject().put("ids", JSONArray().put(id))) { _, _ -> }

    private suspend fun <T> json(method: String, path: String, body: JSONObject, read: (Int, String) -> T): T {
        val bytes = body.toString().toByteArray()
        return call(method, path, "application/json", emptyMap(), bytes.size.toLong(), { it.write(bytes) }, read)
    }

    /** One request. Cancelling it closes the connection, so a stopped job stops at once. */
    private suspend fun <T> call(method: String, path: String, type: String, headers: Map<String, String>, length: Long,
                                 write: (java.io.OutputStream) -> Unit, read: (Int, String) -> T): T = suspendCancellableCoroutine { done ->
        val connection = try {
            val url = URL("$server/api$path")
            (if (network != null) network.openConnection(url) else url.openConnection()) as HttpURLConnection
        } catch (e: Exception) { done.resumeWithException(e as? IOException ?: IOException(e)); return@suspendCancellableCoroutine }
        done.invokeOnCancellation { thread { runCatching { connection.disconnect() } } }
        thread(name = "immich") {
            try {
                connection.requestMethod = method
                connection.connectTimeout = 15_000
                connection.readTimeout = 120_000
                // The key goes to the address that was typed and nowhere else.
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.setRequestProperty("x-api-key", key)
                connection.setRequestProperty("Accept", "application/json")
                connection.setRequestProperty("User-Agent", "CompactCamera")
                connection.setRequestProperty("Content-Type", type)
                for ((k, v) in headers) connection.setRequestProperty(k, v)
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(length)
                val code = try {
                    connection.outputStream.use(write)
                    connection.responseCode
                } catch (e: FileNotFoundException) { throw e } catch (e: IOException) {
                    // A server that turns a file down (too big) can answer and hang up before it's all sent.
                    val early = runCatching { connection.responseCode }.getOrDefault(-1)
                    if (early >= 400) early else throw e
                }
                if (code !in 200..299) throw Refusal(code, runCatching { connection.errorStream?.bufferedReader()?.use { it.readText() } }.getOrNull().orEmpty())
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                val result = try { read(code, body) } catch (e: JSONException) { throw IOException(e) }
                if (done.isActive) done.resume(result)
            } catch (e: Throwable) {
                if (done.isActive) done.resumeWithException(if (e is IOException) e else IOException(e))
            } finally { connection.disconnect() }
        }
    }
}
