package app.kompakt.cameraplus

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.hardware.usb.UsbConstants
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.mtp.MtpConstants
import android.mtp.MtpDevice
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat

/**
 * A camera plugged in by USB-C in its PTP mode ("PC", "PTP" or "PictBridge" in its USB menu), read through Android's
 * own PTP support: no file picker, only Android's "Allow Kamera+ to access …?" once. Photos and videos are listed
 * from the camera, shown by the camera's own small thumbnails, and copied straight into DCIM/Camera. Each is named
 * `ptp://<device>/<handle>` inside the app. One camera at a time; every call to it is made in turn.
 */
object Ptp {
    private val usb get() = KameraPlusApp.ctx.getSystemService(UsbManager::class.java)

    /** Cameras plugged in that speak PTP (USB's still-image class). */
    fun cameras(): List<UsbDevice> = usb?.deviceList?.values?.filter { d ->
        (0 until d.interfaceCount).any { d.getInterface(it).interfaceClass == UsbConstants.USB_CLASS_STILL_IMAGE }
    }.orEmpty()

    fun allowed(d: UsbDevice) = usb?.hasPermission(d) == true

    /** A camera plugged in that Kamera+ may not use yet. */
    fun waiting(): UsbDevice? = cameras().firstOrNull { !allowed(it) }

    /** Android's "Allow Kamera+ to access …?" for [d]; [done] with the answer, on the main thread. */
    fun ask(d: UsbDevice, done: (Boolean) -> Unit) {
        val ctx = KameraPlusApp.ctx
        val action = "${ctx.packageName}.USB_PERMISSION"
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) {
                runCatching { ctx.unregisterReceiver(this) }
                done(i.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false) || allowed(d))
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Mutable: Android adds the answer to it.
        val pending = PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName),
            PendingIntent.FLAG_MUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        usb?.requestPermission(d, pending) ?: done(false)
    }

    private var openId = -1
    private var device: MtpDevice? = null

    @Synchronized private fun open(d: UsbDevice): MtpDevice? {
        if (openId == d.deviceId) device?.let { return it }
        close()
        val connection = usb?.openDevice(d) ?: return null
        val m = MtpDevice(d)
        if (!m.open(connection)) { connection.close(); return null }
        device = m
        openId = d.deviceId
        return m
    }

    /** Lets the camera go (it's opened again when needed). */
    @Synchronized fun close() {
        runCatching { device?.close() }
        device = null
        openId = -1
    }

    private fun handleOf(uri: Uri): Pair<UsbDevice, Int>? {
        val id = uri.host?.toIntOrNull() ?: return null
        val d = cameras().firstOrNull { it.deviceId == id } ?: return null
        val h = uri.lastPathSegment?.toIntOrNull() ?: return null
        return d to h
    }

    /** Everything on the allowed cameras that the phone can show, each marked if it's already [here] (by name and size). */
    @Synchronized fun find(here: Set<Pair<String, Long>>): List<Import.Found> {
        val out = mutableListOf<Import.Found>()
        val began = System.currentTimeMillis()
        for (d in cameras()) {
            if (!allowed(d)) continue
            val m = open(d) ?: continue
            for (storage in m.storageIds ?: continue) {
                // Every object at once where the camera allows it, else folder by folder from the top.
                // At most MOST_FILES, and no longer than LOOK_MS: up to 1.0.1 a camera listing a million things kept
                // Import asking about each one (security check-up OFF-6).
                val all = runCatching { m.getObjectHandles(storage, 0, -1) }.getOrNull()
                val handles: List<Int> = all?.take(MOST_FILES) ?: walk(m, storage, began)
                for (h in handles) {
                    if (out.size > MOST_FILES || System.currentTimeMillis() - began > LOOK_MS) break
                    val info = runCatching { m.getObjectInfo(h) }.getOrNull() ?: continue
                    if (info.format == MtpConstants.FORMAT_ASSOCIATION) continue
                    val name = info.name ?: continue
                    val mime = Import.mimeOf(name) ?: continue
                    val size = info.compressedSizeLong
                    val taken = info.dateCreated.takeIf { it > 0 } ?: info.dateModified
                    val shot = Shot(Uri.parse("ptp://${d.deviceId}/$h"), mime.startsWith("video/"), taken, taken, mine = false)
                    out += Import.Found(shot, name, size, mime, already = (name to size) in here)
                }
            }
        }
        return out
    }

    /** Folder by folder from the top: each folder once, at most MOST_FOLDERS of them, within LOOK_MS of [began]. */
    private fun walk(m: MtpDevice, storage: Int, began: Long): List<Int> {
        val out = mutableListOf<Int>()
        val visited = HashSet<Int>()
        fun enough() = out.size > MOST_FILES || visited.size > MOST_FOLDERS || System.currentTimeMillis() - began > LOOK_MS
        fun visit(parent: Int, depth: Int) {
            if (depth > 6 || enough() || !visited.add(parent)) return
            for (h in runCatching { m.getObjectHandles(storage, 0, parent) }.getOrNull() ?: return) {
                if (enough()) return
                val info = runCatching { m.getObjectInfo(h) }.getOrNull() ?: continue
                if (info.format == MtpConstants.FORMAT_ASSOCIATION) visit(h, depth + 1) else out += h
            }
        }
        visit(0, 0)
        return out
    }

    private const val MOST_FILES = 20000
    private const val MOST_FOLDERS = 5000
    private const val LOOK_MS = 90_000L

    /** The camera's own small picture of a photo or video. */
    @Synchronized fun thumbnail(uri: Uri): Bitmap? {
        val (d, h) = handleOf(uri) ?: return null
        val bytes = open(d)?.getThumbnail(h) ?: return null
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
    }

    /** Copies the camera's file into [out]. */
    @Synchronized fun copy(uri: Uri, out: ParcelFileDescriptor): Boolean {
        val (d, h) = handleOf(uri) ?: return false
        return open(d)?.importFile(h, out) == true
    }
}
