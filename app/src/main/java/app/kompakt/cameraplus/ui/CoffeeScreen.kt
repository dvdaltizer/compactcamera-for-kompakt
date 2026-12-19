package app.kompakt.cameraplus.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import app.kompakt.cameraplus.R
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.mudita.mmd.components.text.TextMMD

/**
 * The tip page, slowpixels.com/coffee. The site forwards it to wherever tips go, so the address can change in one
 * place without a new version of the app.
 */
const val COFFEE_URL = "https://www.slowpixels.com/coffee"

/**
 * Buy me a coffee: a few plain words, the page as a QR code to scan with another phone, and its address in plain words.
 * Nothing here can be tapped: people who pressed the button it once had were surprised to land in a web browser. Only
 * ever opened from Settings or About; nothing in the app asks for a tip, and nothing depends on one.
 */
@Composable
fun CoffeeScreen(nav: Nav) {
    val qrDescription = stringResource(R.string.coffee_qr_description)
    Column(Modifier.fillMaxSize().background(Color.White)) {
        Header(stringResource(R.string.coffee_title), onBack = { nav.back() })
        Column(Modifier.fillMaxSize().padding(horizontal = Space.Margin), horizontalAlignment = Alignment.CenterHorizontally) {
            TextMMD(stringResource(R.string.coffee_body),
                style = reading(), textAlign = TextAlign.Center, modifier = Modifier.padding(top = 20.dp))
            // The code takes the room that's left, so the page fits in every language at any text size.
            Box(Modifier.fillMaxWidth().weight(1f).padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                QrImage(COFFEE_URL, Modifier.sizeIn(maxWidth = 225.dp, maxHeight = 225.dp).fillMaxSize()
                    .semantics { contentDescription = qrDescription })
            }
            // Plain words to type elsewhere, never a link.
            TextMMD("slowpixels.com/coffee", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold,
                fontSize = 20.sp, modifier = Modifier.padding(bottom = 48.dp))
        }
    }
}

/** [text] as a black-and-white QR code, drawn square by square with a quiet white border round it. */
@Composable
private fun QrImage(text: String, modifier: Modifier) {
    val matrix = remember(text) {
        QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
    }
    Canvas(modifier.background(Color.White)) {
        val cells = matrix.width
        // Whole pixels a square, so every edge is sharp on E Ink.
        val cell = kotlin.math.floor(size.minDimension / cells)
        val left = kotlin.math.floor((size.width - cell * cells) / 2)
        val top = kotlin.math.floor((size.height - cell * cells) / 2)
        for (y in 0 until cells) for (x in 0 until cells) if (matrix.get(x, y)) {
            drawRect(Color.Black, Offset(left + x * cell, top + y * cell), Size(cell, cell))
        }
    }
}
