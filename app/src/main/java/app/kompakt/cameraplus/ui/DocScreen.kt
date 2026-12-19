package app.kompakt.cameraplus.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.Doc
import app.kompakt.cameraplus.R
import com.mudita.mmd.components.text.TextMMD

/**
 * Where each of About's documents lives in the app: its name in About's row ([title]), in its own screen's header
 * ([header], kept short), and the file, which is in English whatever the phone's language.
 */
enum class Document(@androidx.annotation.StringRes val title: Int, @androidx.annotation.StringRes val header: Int, val asset: String) {
    Privacy(R.string.about_privacy_policy, R.string.about_privacy_policy_header, "docs/privacy-policy.md"),
    Terms(R.string.about_terms, R.string.about_terms_header, "docs/terms-of-use.md"),
    Licences(R.string.about_licences, R.string.about_licences_header, "licenses/NOTICES.txt"),
}

/**
 * One of the documents shipped inside the app, read offline a page at a time. It's running text, so it has no scroll
 * bar (it gets the full width); swipes, the side keys and a screen reader turn its pages.
 */
@Composable
fun DocScreen(doc: Document, nav: Nav) {
    val context = LocalContext.current
    val blocks = remember(doc) {
        Doc.parse(runCatching { context.assets.open(doc.asset).bufferedReader().use { it.readText() } }.getOrDefault(""))
    }
    // The documents are only in English: said first, in the phone's language, when that isn't English.
    val english = LocalConfiguration.current.locales[0].language == "en"
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(stringResource(doc.header), onBack = { nav.back() })
        SelectionContainer(Modifier.fillMaxSize()) {
            // Each page starts on a whole line, with nothing of the line above.
            PagedColumn(Modifier.fillMaxSize(), scrollBar = false, sliver = 0.dp) {
                if (!english) item("inEnglish") { DocBlock(Doc.Block.Para(stringResource(R.string.about_document_in_english))) }
                for ((i, b) in blocks.withIndex()) item("b$i") { DocBlock(b) }
            }
        }
    }
}

@Composable
private fun DocBlock(b: Doc.Block) {
    val text = buildAnnotatedString {
        for ((piece, bold) in Doc.spans(b.text)) if (bold) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(piece) } else append(piece)
    }
    when (b) {
        is Doc.Block.Heading -> TextMMD(b.text, style = reading(), fontWeight = FontWeight.Bold, fontSize = 22.sp,
            modifier = Modifier.fillMaxWidth().padding(start = Space.Margin, end = Space.Margin, top = 18.dp, bottom = 4.dp))
        is Doc.Block.Note -> androidx.compose.material3.Text(text, style = reading().copy(fontStyle = FontStyle.Italic, fontSize = 18.sp, lineHeight = 23.sp),
            modifier = Modifier.fillMaxWidth().padding(start = Space.Margin, end = Space.Margin, top = 12.dp, bottom = 6.dp))
        is Doc.Block.Bullet -> Row(Modifier.fillMaxWidth().padding(start = Space.Margin, end = Space.Margin, top = 4.dp, bottom = 6.dp)) {
            TextMMD("•", style = reading(), modifier = Modifier.width(18.dp))
            androidx.compose.material3.Text(text, style = reading())
        }
        is Doc.Block.Para -> androidx.compose.material3.Text(text, style = reading(),
            modifier = Modifier.fillMaxWidth().padding(start = Space.Margin, end = Space.Margin, top = 4.dp, bottom = 8.dp))
    }
}
