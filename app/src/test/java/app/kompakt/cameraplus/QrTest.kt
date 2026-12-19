package app.kompakt.cameraplus

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrTest {
    /** A QR code drawn into a 640 × 480 grey frame, as the camera's analysis stream would see it, slightly off centre. */
    private fun frame(text: String): ByteArray {
        val w = 640
        val h = 480
        val bytes = ByteArray(w * h) { 200.toByte() }
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 260, 260)
        for (y in 0 until m.height) for (x in 0 until m.width) {
            bytes[(y + 120) * w + x + 230] = if (m[x, y]) 20.toByte() else 230.toByte()
        }
        return bytes
    }

    @Test fun readsACodeFromAFrame() {
        val scanner = QrScanner {}
        assertEquals("https://mudita.com/kompakt", scanner.decode(frame("https://mudita.com/kompakt"), 640, 640, 480))
    }

    @Test fun blankFrameHasNoCode() {
        assertNull(QrScanner {}.decode(ByteArray(640 * 480) { 128.toByte() }, 640, 640, 480))
    }

    @Test fun links() {
        assertTrue(QrCode.parse("https://example.com/a") is QrCode.Link)
        assertEquals("https://www.example.com", (QrCode.parse("www.example.com") as QrCode.Link).url)
        assertTrue(QrCode.parse("hello world") is QrCode.Text)
    }

    @Test fun wifi() {
        val w = QrCode.parse("WIFI:T:WPA;S:Home\\;Net;P:pa\\:ss;H:false;;") as QrCode.Wifi
        assertEquals("Home;Net", w.ssid)
        assertEquals("pa:ss", w.password)
        assertEquals("WPA", w.security)
        val open = QrCode.parse("WIFI:S:Cafe;T:nopass;P:;;") as QrCode.Wifi
        assertNull(open.password)
    }

    @Test fun phoneAndMessages() {
        assertEquals("+15551234", (QrCode.parse("tel:+15551234") as QrCode.Phone).number)
        val sms = QrCode.parse("SMSTO:5551234:Hello there") as QrCode.Sms
        assertEquals("5551234", sms.number)
        assertEquals("Hello there", sms.body)
    }

    @Test fun contacts() {
        val m = QrCode.parse("MECARD:N:Altizer,David;TEL:5551234;EMAIL:d@x.com;;") as QrCode.Contact
        assertEquals("David Altizer", m.name)
        assertEquals("5551234", m.phone)
        val v = QrCode.parse("BEGIN:VCARD\nVERSION:3.0\nFN:Les Moore\nTEL;TYPE=CELL:555 0000\nEND:VCARD") as QrCode.Contact
        assertEquals("Les Moore", v.name)
        assertEquals("555 0000", v.phone)
    }

    @Test fun places() { assertTrue(QrCode.parse("geo:40.7,-74.0") is QrCode.Place) }

    /** A small code in a big photo-sized picture, as the Gallery reads it. */
    @Test fun readsACodeFromAPhoto() {
        val w = 1600
        val h = 1200
        val px = IntArray(w * h) { 0xFFC8C8C8.toInt() }
        val m = QRCodeWriter().encode("WIFI:T:WPA;S:Cafe;P:latte;;", BarcodeFormat.QR_CODE, 180, 180)
        for (y in 0 until m.height) for (x in 0 until m.width) px[(y + 900) * w + x + 1300] = if (m[x, y]) 0xFF141414.toInt() else 0xFFF0F0F0.toInt()
        assertEquals("WIFI:T:WPA;S:Cafe;P:latte;;", QrReader.read(px, w, h))
    }

    /** Up to 1.0.1 these crashed Camera the moment their sheet opened (security check-up OFF-5). */
    @Test fun oddWifiCodesAreReadSafely() {
        assertTrue("no name is just text", QrCode.parse("WIFI:T:WPA;S:;P:secret12;;") is QrCode.Text)
        val accents = QrCode.parse("WIFI:T:WPA;S:Café Mossy;P:pässwörd123;;") as QrCode.Wifi
        assertEquals("Café Mossy", accents.ssid)
        assertTrue("a password Android can't take isn't offered to join", !QrActions.joinable(accents))
        assertTrue(!QrActions.joinable(QrCode.parse("WIFI:T:WEP;S:Old;P:abcde;;") as QrCode.Wifi))
        assertTrue(!QrActions.joinable(QrCode.parse("WIFI:T:WPA;S:Short;P:1234567;;") as QrCode.Wifi))
        assertTrue(!QrActions.joinable(QrCode.parse("WIFI:T:WPA;S:${"x".repeat(33)};P:12345678;;") as QrCode.Wifi))
    }

    @Test fun ordinaryWifiCodesCanBeJoined() {
        assertTrue(QrActions.joinable(QrCode.parse("WIFI:T:WPA;S:Lazy Snail Café;P:slow and steady;;") as QrCode.Wifi))
        assertTrue(QrActions.joinable(QrCode.parse("WIFI:S:Cafe;T:nopass;P:;;") as QrCode.Wifi))
        assertTrue(QrActions.joinable(QrCode.parse("WIFI:T:SAE;S:Home;P:${"ab12".repeat(16)};;") as QrCode.Wifi))
        assertTrue((QrCode.parse("WIFI:T:WPA;S:Hidden;P:12345678;H:true;;") as QrCode.Wifi).hidden)
    }
}
