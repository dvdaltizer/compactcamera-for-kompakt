package app.kompakt.cameraplus

import android.app.KeyguardManager
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.hardware.biometrics.BiometricManager
import android.hardware.biometrics.BiometricPrompt
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.provider.MediaStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The Locked album, as Google Photos' Locked Folder: photos and videos moved out of the shared library into
 * Kamera+'s own private storage, where no other app, and no computer's import, can see them. It has a PIN of its
 * own (4 to 8 digits, kept only as a salted PBKDF2 hash) and opens with the fingerprint too; a forgotten PIN can be
 * set again with the phone's own lock. Moved back out, photos return to DCIM/Camera. Removing Kamera+ removes them too.
 */
object Locked {
    private class Item(val file: String, val video: Boolean, val taken: Long, val mime: String)

    private val dir by lazy { File(KameraPlusApp.ctx.filesDir, "locked").apply { mkdirs() } }
    private val indexFile by lazy { File(KameraPlusApp.ctx.filesDir, "locked.json") }
    private var items: MutableList<Item> = load()

    /** Whether the album is open now; it locks again when it's left or the app goes to the background. */
    val open = MutableStateFlow(false)

    private fun load(): MutableList<Item> {
        val listed = runCatching {
            val a = JSONArray(File(KameraPlusApp.ctx.filesDir, "locked.json").readText())
            (0 until a.length()).map { i ->
                val o = a.getJSONObject(i)
                Item(o.getString("file"), o.getBoolean("video"), o.getLong("taken"), o.optString("mime", "image/jpeg"))
            }.toMutableList()
        }.getOrDefault(mutableListOf())
        // The photos are what matter: any in the folder that the list has lost come back from the folder itself.
        val known = listed.map { it.file }.toSet()
        for (f in dir.listFiles().orEmpty()) {
            if (!f.isFile || f.name in known) continue
            val mime = Import.mimeOf(f.name) ?: continue
            listed += Item(f.name, mime.startsWith("video"), f.lastModified(), mime)
        }
        return listed
    }

    @Synchronized private fun save() {
        val a = JSONArray()
        for (it in items) a.put(JSONObject().put("file", it.file).put("video", it.video).put("taken", it.taken).put("mime", it.mime))
        runCatching {
            val tmp = File(indexFile.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(indexFile)
        }
    }

    private fun shotOf(it: Item): Shot {
        val f = File(dir, it.file)
        return Shot(Uri.fromFile(f), it.video, it.taken, f.lastModified(), mine = true)
    }

    @Synchronized fun count() = items.size

    /** What's locked, newest first. */
    @Synchronized fun shots(): List<Shot> = items.sortedByDescending { it.taken }.map(::shotOf)

    /** Whether a Gallery photo is a locked one. */
    fun isLocked(shot: Shot) = shot.uri.scheme == "file" && shot.uri.path?.startsWith(dir.path) == true

    // The album's own PIN.
    private val pins by lazy { KameraPlusApp.ctx.getSharedPreferences("locked", Context.MODE_PRIVATE) }
    fun hasPin() = pins.contains("hash")
    /**
     * Photos are locked but no PIN is stored: the PIN store was lost or overwritten (security check-up 2026-11-12,
     * OFF-1). A new PIN then needs the phone's own lock first, so whoever wiped it can't simply choose one.
     */
    fun pinMissing() = !hasPin() && (count() > 0 || dir.listFiles().orEmpty().any { it.isFile })
    /** How many digits the PIN has, so it's checked as soon as the last is typed. */
    fun pinLength() = pins.getInt("length", 4)

    private fun hash(pin: String, salt: ByteArray): String {
        val spec = javax.crypto.spec.PBEKeySpec(pin.toCharArray(), salt, 20000, 256)
        val key = javax.crypto.SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        return android.util.Base64.encodeToString(key, android.util.Base64.NO_WRAP)
    }

    fun setPin(pin: String) {
        val salt = ByteArray(16).also { java.security.SecureRandom().nextBytes(it) }
        pins.edit().putString("salt", android.util.Base64.encodeToString(salt, android.util.Base64.NO_WRAP))
            .putString("hash", hash(pin, salt)).putInt("length", pin.length).also { clearTries(it) }.commit()
    }

    /**
     * Opens the album if [pin] is right. Every fifth wrong PIN in a row makes it wait before it checks again, longer
     * each time ([waitFor]); [waitMs] says how long is left. The count is written before the answer comes back, so
     * closing Camera between tries doesn't wipe it.
     */
    fun tryPin(pin: String): Boolean {
        if (waitMs() > 0) return false
        val salt = android.util.Base64.decode(pins.getString("salt", "") ?: "", android.util.Base64.NO_WRAP)
        val ok = java.security.MessageDigest.isEqual(hash(pin, salt).toByteArray(), (pins.getString("hash", "") ?: "").toByteArray())
        if (ok) { pins.edit().also { clearTries(it) }.commit(); open.value = true }
        else {
            val wrong = pins.getInt("wrong", 0) + 1
            pins.edit().putInt("wrong", wrong).apply {
                if (wrong % 5 == 0) {
                    val ms = waitFor(wrong)
                    putLong("waitFor", ms).putLong("waitFrom", clock.sinceBoot()).putInt("boot", clock.boot())
                        .putLong("waitUntil", clock.now() + ms)
                }
            }.commit()
        }
        return ok
    }

    /**
     * How long is left before another PIN is checked, in ms. Timed by the clock that counts from switching on, which
     * changing the time and date can't move: up to 1.0.1 it was the time of day, and setting the clock forward ended the
     * wait (security check-up OFF-4). After a restart that clock starts again from 0, so the time of day says whether
     * the wait has run out, and never makes it longer than it was.
     */
    fun waitMs(): Long {
        val length = pins.getLong("waitFor", 0L)
        if (length <= 0L) return 0L
        val now = clock.sinceBoot()
        val from = pins.getLong("waitFrom", 0L)
        val left = if (pins.getInt("boot", -1) == clock.boot() && from <= now) from + length - now
        else (pins.getLong("waitUntil", 0L) - clock.now()).coerceIn(0L, length).also { l ->
            // Counted from here on by this start's clock.
            pins.edit().putLong("waitFrom", now - (length - l)).putInt("boot", clock.boot()).commit()
        }
        if (left <= 0L) { pins.edit().remove("waitFor").remove("waitFrom").remove("waitUntil").remove("boot").commit(); return 0L }
        return left
    }

    /** After the 5th wrong PIN in a row 30 seconds, the 10th 1 minute, the 15th 5, the 20th 15, then an hour each time. */
    internal fun waitFor(wrong: Int): Long = when (wrong / 5) {
        0 -> 0L
        1 -> 30_000L
        2 -> 60_000L
        3 -> 5 * 60_000L
        4 -> 15 * 60_000L
        else -> 60 * 60_000L
    }

    private fun clearTries(e: android.content.SharedPreferences.Editor) {
        e.putInt("wrong", 0).remove("until").remove("waitFor").remove("waitFrom").remove("waitUntil").remove("boot")
    }

    /** The clocks the wait goes by; tests put their own in. */
    internal interface Clock {
        /** ms since the phone was switched on, deep sleep included. */
        fun sinceBoot(): Long
        /** The time of day, ms. */
        fun now(): Long
        /** Which start of the phone this is. */
        fun boot(): Int
    }

    internal var clock: Clock = object : Clock {
        override fun sinceBoot() = android.os.SystemClock.elapsedRealtime()
        override fun now() = System.currentTimeMillis()
        override fun boot() = runCatching {
            android.provider.Settings.Global.getInt(KameraPlusApp.ctx.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1)
        }.getOrDefault(-1)
    }

    /** A fingerprint is set up on the phone. */
    fun fingerprint(context: Context): Boolean = Build.VERSION.SDK_INT >= 30 && runCatching {
        context.getSystemService(BiometricManager::class.java)
            ?.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) == BiometricManager.BIOMETRIC_SUCCESS
    }.getOrDefault(false)

    /** The phone has a lock of its own (a PIN, pattern or password), which can set a forgotten PIN again. */
    fun phoneLock(context: Context): Boolean = context.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true

    /** Asks for the fingerprint, with "Use PIN" to type the album's PIN instead; [done] with whether it opened. */
    fun askFingerprint(context: Context, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 30 || !fingerprint(context)) { done(false); return }
        runCatching {
            BiometricPrompt.Builder(context).setTitle(context.getString(R.string.locked_fingerprint_title))
                .setSubtitle(context.getString(R.string.locked_fingerprint_subtitle))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG)
                .setNegativeButton(context.getString(R.string.locked_use_pin), context.mainExecutor) { _, _ -> done(false) }
                .build().authenticate(CancellationSignal(), context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                        // The owner's finger: wrong PINs before it no longer count.
                        pins.edit().also { clearTries(it) }.commit()
                        open.value = true
                        done(true)
                    }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { done(false) }
                })
        }.onFailure { done(false) }
    }

    /** For a forgotten PIN: the phone's own lock (its PIN, pattern, password or fingerprint) says it's the owner. */
    fun askPhone(context: Context, done: (Boolean) -> Unit) {
        if (Build.VERSION.SDK_INT < 30 || !phoneLock(context)) { done(false); return }
        runCatching {
            BiometricPrompt.Builder(context).setTitle(context.getString(R.string.locked_new_pin_title))
                .setSubtitle(context.getString(R.string.locked_new_pin_subtitle))
                .setAllowedAuthenticators(BiometricManager.Authenticators.BIOMETRIC_STRONG or BiometricManager.Authenticators.DEVICE_CREDENTIAL)
                .build().authenticate(CancellationSignal(), context.mainExecutor, object : BiometricPrompt.AuthenticationCallback() {
                    override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) { done(true) }
                    override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { done(false) }
                })
        }.onFailure { done(false) }
    }

    /** Copies made for photos another app owns, kept until Android says whether they may be deleted from the library. */
    private var waiting = listOf<Item>()

    /**
     * Moves [shots] into the Locked album. Kamera+'s own leave the library at once; for other cameras' photos Android
     * asks first, and this returns that request (then call [confirmed] with the answer).
     */
    suspend fun lock(shots: List<Shot>): IntentSender? = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        val ask = mutableListOf<Uri>()
        val asked = mutableListOf<Item>()
        var failed = 0
        for (s in shots) {
            if (isLocked(s)) continue
            val (name, mime) = runCatching {
                resolver.query(s.uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.MIME_TYPE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) (c.getString(0) ?: "photo") to (c.getString(1) ?: "") else null
                }
            }.getOrNull() ?: ((if (s.video) "video.mp4" else "photo.jpg") to "")
            val file = unique(name)
            // A copy that fails (a full phone) leaves no half a file behind, and the photo stays in the Gallery.
            val copied = runCatching {
                resolver.openInputStream(s.uri)?.use { input -> File(dir, file).outputStream().use { input.copyTo(it, 1 shl 16) } } != null
            }.getOrDefault(false)
            if (!copied) { File(dir, file).delete(); failed++; continue }
            val item = Item(file, s.video, s.taken, mime.ifEmpty { Import.mimeOf(name) ?: if (s.video) "video/mp4" else "image/jpeg" })
            synchronized(this@Locked) { items += item; save() }
            Albums.idOf(s)?.let { Albums.forget(listOf(it)) }
            Thumbs.forget(s)
            // Before the original goes, so that it's never looked for where it no longer is.
            Immich.moved(s.uri, Uri.fromFile(File(dir, file)), locked = true)
            try { resolver.delete(s.uri, null, null) } catch (_: SecurityException) { ask += s.uri; asked += item }
        }
        waiting = asked
        if (failed > 0 && ask.isEmpty()) throw java.io.IOException("$failed couldn't be moved.")
        if (ask.isEmpty() || Build.VERSION.SDK_INT < 30) { if (ask.isNotEmpty()) confirmed(false); null }
        else MediaStore.createDeleteRequest(resolver, ask).intentSender
    }

    /** Android's answer about deleting other cameras' photos from the library: if no, the locked copies go. */
    @Synchronized fun confirmed(ok: Boolean) {
        if (!ok) for (it in waiting) { File(dir, it.file).delete(); items.remove(it) }
        waiting = emptyList()
        save()
    }

    /** Moves [shots] back to the Gallery, into DCIM/Camera on the phone. Returns how many made it. */
    suspend fun unlock(shots: List<Shot>): Int = withContext(Dispatchers.IO) {
        val resolver = KameraPlusApp.ctx.contentResolver
        var moved = 0
        for (s in shots) {
            val item = synchronized(this@Locked) { items.firstOrNull { File(dir, it.file).path == s.uri.path } } ?: continue
            val f = File(dir, item.file)
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, item.file)
                put(MediaStore.MediaColumns.MIME_TYPE, item.mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, Shots.DIR)
                put(MediaStore.MediaColumns.DATE_TAKEN, item.taken)
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
            val collection = if (item.video) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            val uri = resolver.insert(collection, values) ?: continue
            try {
                resolver.openOutputStream(uri)?.use { out -> f.inputStream().use { it.copyTo(out, 1 shl 16) } } ?: throw java.io.IOException()
                resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            } catch (e: Exception) { resolver.delete(uri, null, null); continue }
            Thumbs.forget(s)
            Immich.moved(s.uri, uri, locked = false)
            f.delete()
            synchronized(this@Locked) { items.remove(item); save() }
            moved++
        }
        moved
    }

    /** Deletes locked photos for good. */
    @Synchronized fun delete(shots: List<Shot>, everywhere: Boolean = false) {
        for (s in shots) {
            val item = items.firstOrNull { File(dir, it.file).path == s.uri.path } ?: continue
            File(dir, item.file).delete()
            Thumbs.forget(s)
            items.remove(item)
        }
        save()
        Immich.forget(shots.map { it.uri }, everywhere)
    }

    @Synchronized private fun unique(name: String): String {
        val clean = name.replace('/', '_')
        if (!File(dir, clean).exists() && items.none { it.file == clean }) return clean
        val base = clean.substringBeforeLast('.')
        val ext = clean.substringAfterLast('.', "")
        var n = 2
        while (true) {
            val c = "$base ($n)" + if (ext.isNotEmpty()) ".$ext" else ""
            if (!File(dir, c).exists()) return c
            n++
        }
    }
}
