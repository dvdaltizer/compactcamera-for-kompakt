package app.kompakt.cameraplus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import kotlinx.coroutines.tasks.await

/** Something useful in a photo's text: a phone number, an address, a link or an email. */
data class Find(val kind: Kind, val text: String) {
    /** [title] names the kind on its row and sheet. */
    enum class Kind(@androidx.annotation.StringRes val title: Int) {
        Phone(R.string.finds_kind_phone), Address(R.string.finds_kind_address), Link(R.string.finds_kind_link), Email(R.string.finds_kind_email)
    }

    /** What the phone can do with it, keeping only what an installed app can open (Copy is always offered too). */
    fun actions(context: Context): List<QrAction> {
        val list = when (kind) {
            Kind.Phone -> {
                val n = text.filter { it.isDigit() || it == '+' }
                listOf(
                    QrAction(context.getString(R.string.finds_action_call), Intent(Intent.ACTION_DIAL, Uri.parse("tel:$n"))),
                    QrAction(context.getString(R.string.finds_action_message), Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:$n"))),
                    QrAction(context.getString(R.string.finds_action_add_contact), Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                        .putExtra(ContactsContract.Intents.Insert.PHONE, text)),
                )
            }
            Kind.Address -> listOf(QrAction(context.getString(R.string.finds_action_map), Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=" + Uri.encode(text)))))
            Kind.Link -> listOf(QrAction(context.getString(R.string.finds_action_open), Intent(Intent.ACTION_VIEW,
                Uri.parse(if (text.startsWith("http", ignoreCase = true)) text else "https://$text"))))
            Kind.Email -> listOf(
                QrAction(context.getString(R.string.finds_action_add_contact), Intent(Intent.ACTION_INSERT, ContactsContract.Contacts.CONTENT_URI)
                    .putExtra(ContactsContract.Intents.Insert.EMAIL, text)),
            )
        }
        return list.filter { context.packageManager.resolveActivity(it.intent, 0) != null }
    }
}

/**
 * Finds phone numbers, street addresses, links and emails in text read from a photo. Written for how they appear
 * in the US (where the phone is used), and forgiving of what text recognition gets slightly wrong: extra spaces,
 * an address split over two lines.
 */
object Finds {
    private val email = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val link = Regex("""(?i)\b(?:https?://|www\.)[^\s<>"]+|\b[a-z0-9-]+(?:\.[a-z0-9-]+)*\.(?:com|org|net|edu|gov|io|co|us|app|dev|info|me)\b(?:/[^\s<>"]*)?""")
    private val phone = Regex("""(?<![\w.])(?:\+?1[\s.-]?)?(?:\(\d{3}\)\s?|\d{3}[\s.-])\d{3}[\s.-]?\d{4}(?![\w])|(?<![\w.])\+\d[\d\s.-]{7,16}\d(?![\w])""")
    private const val SUFFIX = "Street|St|Avenue|Ave|Road|Rd|Boulevard|Blvd|Drive|Dr|Lane|Ln|Way|Court|Ct|Place|Pl|Highway|Hwy|" +
        "Parkway|Pkwy|Circle|Cir|Trail|Trl|Pike|Terrace|Ter|Square|Sq|Loop|Run|Row|Alley|Plaza|Broadway"
    // A house number, the street (a few words) ending in a street type, then maybe a unit, a city, a state and a ZIP.
    private val address = Regex(
        """(?i)\b\d{1,6}\s+(?:[NSEW]\.?\s+)?(?:[A-Za-z0-9'.-]+\s+){0,4}(?:$SUFFIX)\b\.?""" +
            """(?:\s*,?\s*(?:Apt|Suite|Ste|Unit|#)\.?\s*[\w-]+)?""" +
            """(?:\s*,?\s*[A-Za-z][A-Za-z .'-]{1,30}?\s*,\s*[A-Z]{2}\b(?:\s+\d{5}(?:-\d{4})?)?|\s*,?\s*[A-Z]{2}\s+\d{5}(?:-\d{4})?)?""")

    fun all(text: String): List<Find> {
        // Lines of one block joined with spaces, so an address split over two lines is still found.
        val flat = text.replace(Regex("""\s*\n\s*"""), ", ").replace(Regex(""",\s*,"""), ",")
        val out = mutableListOf<Find>()
        val emails = email.findAll(flat).map { it.value }.toList()
        emails.forEach { out += Find(Find.Kind.Email, it) }
        address.findAll(flat).forEach { out += Find(Find.Kind.Address, it.value.trim().trimEnd(',')) }
        phone.findAll(flat).forEach { m ->
            val digits = m.value.count { it.isDigit() }
            if (digits in 10..15) out += Find(Find.Kind.Phone, m.value.trim())
        }
        link.findAll(flat).forEach { m ->
            val v = m.value.trimEnd('.', ',', ')', ';')
            // An email's domain isn't a link.
            if (emails.none { v in it }) out += Find(Find.Kind.Link, v)
        }
        return out.distinctBy { it.kind to it.text.lowercase() }
    }
}

/** Reads the text in a photo with ML Kit, on the phone. Its blocks come in reading order, a blank line between. */
object TextReader {
    private val recognizer by lazy {
        com.google.mlkit.vision.text.TextRecognition.getClient(com.google.mlkit.vision.text.latin.TextRecognizerOptions.DEFAULT_OPTIONS)
    }

    suspend fun read(bitmap: android.graphics.Bitmap): String {
        val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap, 0)
        val result = recognizer.process(image).await()
        return result.textBlocks.joinToString("\n\n") { it.text.trim() }.trim()
    }
}
