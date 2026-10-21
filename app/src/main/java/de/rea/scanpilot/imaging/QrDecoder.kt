package de.rea.scanpilot.imaging

import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.nio.ByteBuffer

/** Liest QR-Codes aus der Helligkeitsebene eines Kamerabilds (ZXing, läuft komplett auf dem Gerät). */
class QrDecoder {
    private val reader = QRCodeReader()
    private val hints = mapOf(DecodeHintType.TRY_HARDER to true)

    fun decode(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int): String? {
        val data = ByteArray(width * height)
        val buf = buffer.duplicate()
        for (y in 0 until height) {
            buf.position(y * rowStride)
            buf.get(data, y * width, width)
        }
        val source = PlanarYUVLuminanceSource(data, width, height, 0, 0, width, height, false)
        return try {
            reader.decode(BinaryBitmap(HybridBinarizer(source)), hints).text
        } catch (_: ReaderException) {
            null
        } finally {
            reader.reset()
        }
    }
}
