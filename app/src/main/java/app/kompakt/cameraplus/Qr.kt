package app.kompakt.cameraplus

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.net.wifi.WifiNetworkSuggestion
import android.os.Build
import android.provider.ContactsContract
import android.provider.Settings
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import kotlinx.coroutines.tasks.await

/** What a QR code holds, read the way a phone should act on it. */
sealed class QrCode(val raw: String) {
    /** The kind, as the sheet's title says it. */
    @get:androidx.annotation.StringRes abstract val kind: Int
    /** One short line for the pill over the picture. */
    abstract val short: String

    class Link(raw: String, val url: String) : QrCode(raw) {
        override val kind = R.string.qr_kind_website
        override val short: String get() = runCatching { Uri.parse(url).host?.removePrefix("www.") }.getOrNull() ?: url
    }
    class Wifi(raw: String, val ssid: String, val password: String?, val security: String?, val hidden: Boolean = false) : QrCode(raw) {
        override val kind = R.string.qr_kind_wifi
        override val short get() = ssid
    }
    class Phone(raw: String, val number: String) : QrCode(raw) {
        override val kind = R.string.qr_kind_phone
        override val short get() = number
    }
    class Sms(raw: String, val number: String, val body: String?) : QrCode(raw) {
        override val kind = R.string.qr_kind_message
        override val short get() = number
    }
    class Place(raw: String, val geo: String) : QrCode(raw) {
        override val kind = R.string.qr_kind_place
        override val short get() = geo.removePrefix("geo:").substringBefore('?')
    }
    class Contact(raw: String, val name: String?, val phone: String?, val email: String?) : QrCode(raw) {
        override val kind = R.string.qr_kind_contact
        override val short get() = name ?: phone ?: email ?: Words.of(R.string.qr_contact_unnamed)
    }
    class Text(raw: String) : QrCode(raw) {
        override val kind = R.string.qr_kind_text
        override val short get() = raw.lineSequence().first().take(60)
    }

    companion object {
        /** Reads the text a QR code held. */
        fun parse(text: String): QrCode {
            val t = text.trim()
            val lower = t.lowercase()
            return when {
                lower.startsWith("http://") || lower.startsWith("https://") -> Link(t, t)
                lower.startsWith("www.") && ' ' !in t -> Link(t, "https://$t")
                lower.startsWith("wifi:") -> wifi(t)
                lower.startsWith("tel:") -> Phone(t, t.substring(4))
                lower.startsWith("smsto:") || lower.startsWith("sms:") -> {
                    val rest = t.substringAfter(':')
                    Sms(t, rest.substringBefore(':').substringBefore('?'), rest.substringAfter(':', "").ifEmpty { null })
                }
                lower.startsWith("geo:") -> Place(t, t)
                lower.startsWith("mecard:") -> mecard(t)
                lower.startsWith("begin:vcard") -> vcard(t)
                else -> Text(t)
            }
        }

        /** WIFI:T:WPA;S:name;P:secret;H:false;; with \ escaping ; , : and \. */
        private fun wifi(t: String): QrCode {
            val fields = fields(t.substringAfter(':'))
            // A code with no network name is only text: there's nothing to join.
            val ssid = fields["S"]?.takeIf { it.isNotEmpty() } ?: return Text(t)
            return Wifi(t, ssid, fields["P"]?.takeIf { it.isNotEmpty() }, fields["T"]?.uppercase(),
                hidden = fields["H"].equals("true", ignoreCase = true))
        }

        private fun mecard(t: String): QrCode {
            val f = fields(t.substringAfter(':'))
            val name = f["N"]?.split(',')?.reversed()?.joinToString(" ")?.trim()
            return Contact(t, name, f["TEL"], f["EMAIL"])
        }

        private fun vcard(t: String): QrCode {
            var name: String? = null
            var phone: String? = null
            var email: String? = null
            for (line in t.lines()) {
                val key = line.substringBefore(':').substringBefore(';').uppercase()
                val value = line.substringAfter(':', "").trim()
                when {
                    key == "FN" && value.isNotEmpty() -> name = value
                    key == "N" && name == null -> name = value.split(';').filter { it.isNotBlank() }.reversed().joinToString(" ")
                    key == "TEL" && phone == null -> phone = value
                    key == "EMAIL" && email == null -> email = value
                }
            }
            return Contact(t, name, phone, email)
        }

        /** K:value;K:value;; with backslash escapes, as Wi-Fi and MECARD codes write them. */
        internal fun fields(s: String): Map<String, String> {
            val out = mutableMapOf<String, String>()
            val part = StringBuilder()
            var escaped = false
            fun flush() {
                val p = part.toString()
                val colon = p.indexOf(':')
                if (colon > 0) out.putIfAbsent(p.substring(0, colon).uppercase(), p.substring(colon + 1))
                part.clear()
            }
            for (c in s) {
                when {
                    escaped -> { part.append(c); escaped = false }
                    c == '\\' -> escaped = true
                    c == ';' -> flush()
                    else -> part.append(c)
                }
            }
            flush()
            return out
        }
    }
}

/** One thing to do with a code: its label, and the screen of another app that does it. */
class QrAction(val label: String, val intent: Intent)

object QrActions {
    /** What the phone can do with [code], keeping only what an installed app can open. */
    fun of(context: Context, code: QrCode): List<QrAction> {
        val list = when (code) {
            is QrCode.Link -> listOf(QrAction(context.getString(R.string.qr_action_open), Intent(Intent.ACTION_VIEW, Uri.parse(code.url))))
            is QrCode.Phone -> listOf(QrAction(context.getString(R.string.qr_action_call), Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + code.number))))
            is QrCode.Sms -> listOf(QrAction(context.getString(R.string.qr_action_message), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + code.number))
                .apply { code.body?.let { putExtra("sms_body", it) } }))
            is QrCode.Place -> listOf(QrAction(context.getString(R.string.qr_action_map), Intent(Intent.ACTION_VIEW, Uri.parse(code.geo))))
            is QrCode.Contact -> listOf(QrAction(context.getString(R.string.qr_action_add_contact), Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI).apply {
                code.name?.let { putExtra(ContactsContract.Intents.Insert.NAME, it) }
                code.phone?.let { putExtra(ContactsContract.Intents.Insert.PHONE, it) }
                code.email?.let { putExtra(ContactsContract.Intents.Insert.EMAIL, it) }
            }))
            // Only a network Android will take: anything else (a WEP network, a password with letters outside plain
            // English, a name over 32 bytes) offers Copy password alone. Up to 1.0.1 such a code crashed Camera.
            is QrCode.Wifi -> listOfNotNull(suggestion(code)?.let { s ->
                QrAction(context.getString(R.string.qr_action_join), Intent(Settings.ACTION_WIFI_ADD_NETWORKS).apply {
                    putParcelableArrayListExtra(Settings.EXTRA_WIFI_NETWORK_LIST, arrayListOf(s))
                })
            })
            is QrCode.Text -> emptyList()
        }
        return list.filter { context.packageManager.resolveActivity(it.intent, 0) != null }
    }

    /**
     * Whether Android can be asked to join [w]: a name of 1 to 32 bytes; an open network, or a WPA password of 8 to 63
     * plain characters (or 64 hex digits). WEP networks can't be suggested at all.
     */
    internal fun joinable(w: QrCode.Wifi): Boolean {
        if (w.ssid.isEmpty() || w.ssid.toByteArray(Charsets.UTF_8).size > 32) return false
        if (w.security == "WEP") return false
        val p = w.password ?: return true
        if (w.security == "NOPASS") return true
        val plain = p.all { it.code in 0x20..0x7e }
        val hex = p.length == 64 && p.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }
        return (plain && p.length in 8..63) || hex
    }

    /** The network to hand Wi-Fi settings, or null when it can't be joined that way (Android's own checks included). */
    private fun suggestion(w: QrCode.Wifi): WifiNetworkSuggestion? {
        if (Build.VERSION.SDK_INT < 30 || !joinable(w)) return null
        return runCatching {
            WifiNetworkSuggestion.Builder().setSsid(w.ssid).setIsHiddenSsid(w.hidden).apply {
                val p = w.password
                when {
                    p == null || w.security == "NOPASS" -> {}
                    w.security == "SAE" -> setWpa3Passphrase(p)
                    else -> setWpa2Passphrase(p)
                }
            }.build()
        }.getOrNull()
    }

    fun copy(context: Context, code: QrCode) {
        val text = when (code) { is QrCode.Wifi -> code.password ?: code.ssid; else -> code.raw }
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(context.getString(R.string.qr_clip_label), text))
    }
}

/**
 * Reads a QR code from a photo (the whole of it, or the part being zoomed into), trying harder than the live scanner:
 * a saved photo can take a moment, and a small code far away may need it.
 */
object QrReader {
    private val mlkit by lazy {
        com.google.mlkit.vision.barcode.BarcodeScanning.getClient(com.google.mlkit.vision.barcode.BarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE).build())
    }

    /** ML Kit first (it copes with blur and angles), then ZXing. */
    suspend fun find(bitmap: android.graphics.Bitmap): String? {
        val viaMlkit = runCatching {
            mlkit.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)).await()
                .firstNotNullOfOrNull { it.rawValue?.takeIf { v -> v.isNotBlank() } }
        }.getOrNull()
        return viaMlkit ?: kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { read(bitmap) }
    }

    fun read(bitmap: android.graphics.Bitmap): String? {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 40 || h < 40) return null
        val px = IntArray(w * h)
        bitmap.getPixels(px, 0, w, 0, 0, w, h)
        return read(px, w, h)
    }

    /** The same, from ARGB pixels (for tests). */
    internal fun read(argb: IntArray, w: Int, h: Int): String? {
        val reader = MultiFormatReader()
        val hints = mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(RGBLuminanceSource(w, h, argb))), hints).text?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Looks for QR codes in the camera's small analysis frames, a few times a second at most, so the camera and the
 * shutter don't feel it. Codes are read from the brightness plane alone; QR codes read at any angle.
 */
class QrScanner(private val found: (String) -> Unit) : ImageAnalysis.Analyzer {
    private val reader = MultiFormatReader().apply {
        setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
    }
    private var last = 0L

    override fun analyze(image: ImageProxy) = image.use { scan(it) }

    /** Reads a code from [image], at most four times a second, leaving the frame open for others to read. */
    fun scan(image: ImageProxy) {
        image.let {
            val now = android.os.SystemClock.elapsedRealtime()
            if (now - last < 250) return
            last = now
            val plane = it.planes[0]
            val w = it.width
            val h = it.height
            val stride = plane.rowStride
            val buffer = plane.buffer
            val bytes = ByteArray(stride * h)
            buffer.rewind()
            buffer.get(bytes, 0, minOf(bytes.size, buffer.remaining()))
            decode(bytes, stride, w, h)?.let(found)
        }
    }

    /** The text of a QR code in a frame's brightness plane ([stride] bytes a row), or null when there's none. */
    internal fun decode(luma: ByteArray, stride: Int, w: Int, h: Int): String? {
        val source = PlanarYUVLuminanceSource(luma, stride, h, 0, 0, w, h, false)
        return try {
            reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text?.takeIf { it.isNotBlank() }
        } catch (_: NotFoundException) {
            null
        } catch (_: Exception) {
            null
        } finally {
            reader.reset()
        }
    }
}
