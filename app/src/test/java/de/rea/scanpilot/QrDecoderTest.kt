package de.rea.scanpilot

import com.google.zxing.BarcodeFormat
import com.google.zxing.qrcode.QRCodeWriter
import de.rea.scanpilot.imaging.QrDecoder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.nio.ByteBuffer

class QrDecoderTest {
    @Test
    fun decodesQrCodeFromCameraLikeFrame() {
        val text = "https://example.org/rechnung?nr=2026-10458"
        val w = 640
        val h = 480
        val stride = 704 // Kamera-Zeilen sind oft breiter als das Bild
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 300, 300)
        val frame = ByteArray(stride * h) { 200.toByte() } // heller Hintergrund
        for (y in 0 until 300) for (x in 0 until 300) {
            if (matrix[x, y]) frame[(y + 90) * stride + (x + 170)] = 20
        }
        assertEquals(text, QrDecoder().decode(ByteBuffer.wrap(frame), stride, w, h))
    }

    @Test
    fun returnsNullWithoutCode() {
        val frame = ByteArray(640 * 480) { (it % 251).toByte() }
        assertNull(QrDecoder().decode(ByteBuffer.wrap(frame), 640, 640, 480))
    }
}
