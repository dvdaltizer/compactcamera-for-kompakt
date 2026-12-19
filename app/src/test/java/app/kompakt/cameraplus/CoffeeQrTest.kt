package app.kompakt.cameraplus

import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.LuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import org.junit.Assert.assertEquals
import org.junit.Test

/** The coffee page's QR code reads back as the address, drawn the way CoffeeScreen draws it. */
class CoffeeQrTest {
    @Test fun readsBack() {
        val url = app.kompakt.cameraplus.ui.COFFEE_URL
        val m = QRCodeWriter().encode(url, BarcodeFormat.QR_CODE, 0, 0,
            mapOf(EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M, EncodeHintType.MARGIN to 2))
        val scale = 6
        val w = m.width * scale
        val px = ByteArray(w * w) { i -> if (m.get((i % w) / scale, (i / w) / scale)) 0 else -1 }
        val source = object : LuminanceSource(w, w) {
            override fun getRow(y: Int, row: ByteArray?) = px.copyOfRange(y * w, (y + 1) * w)
            override fun getMatrix() = px
        }
        assertEquals("https://www.slowpixels.com/coffee", QRCodeReader().decode(BinaryBitmap(HybridBinarizer(source))).text)
    }
}
