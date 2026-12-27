package de.rea.scanpilot

import de.rea.scanpilot.imaging.DocumentDetector
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.Raster
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.random.Random

class DocumentDetectorTest {
    private val w = 240
    private val h = 320

    /** Helles Viereck (Blatt) auf dunklem, verrauschtem Grund, mit dunklen „Textzeilen“ darauf. */
    private fun scene(q: Quad, background: Int = 60, paper: Int = 225): IntArray {
        val rnd = Random(1)
        val corners = q.points.map { Pt(it.x * w, it.y * h) }
        return IntArray(w * h) { i ->
            val x = i % w + 0.5f
            val y = i / w + 0.5f
            val inside = corners.indices.all { k ->
                val a = corners[k]
                val b = corners[(k + 1) % 4]
                (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0
            }
            val textLine = inside && (i / w) % 14 < 3 && (i % w) % 50 < 38
            val base = if (textLine) 40 else if (inside) paper else background
            (base + rnd.nextInt(-12, 13)).coerceIn(0, 255)
        }
    }

    private fun assertClose(expected: Quad, actual: Quad?, tolerance: Float = 0.03f) {
        assertNotNull("kein Dokument erkannt", actual)
        val d = expected.maxDistance(actual!!)
        assertTrue("Ecken weichen um $d ab: $actual", d < tolerance)
    }

    @Test
    fun detectsTiltedPage() {
        val q = Quad(Pt(0.18f, 0.12f), Pt(0.86f, 0.18f), Pt(0.80f, 0.90f), Pt(0.12f, 0.84f))
        assertClose(q, DocumentDetector.detectLuma(scene(q), w, h))
    }

    @Test
    fun detectsPerspectivePage() {
        val q = Quad(Pt(0.30f, 0.15f), Pt(0.70f, 0.15f), Pt(0.92f, 0.88f), Pt(0.08f, 0.88f))
        assertClose(q, DocumentDetector.detectLuma(scene(q), w, h))
    }

    @Test
    fun quadRotationKeepsCornerOrder() {
        val q = Quad(Pt(0.1f, 0.2f), Pt(0.8f, 0.1f), Pt(0.9f, 0.9f), Pt(0.2f, 0.8f))
        assertTrue(q.rotated(90).rotated(90).rotated(90).rotated(90).maxDistance(q) < 1e-6f)
        assertTrue(q.rotated(90).rotated(-90).maxDistance(q) < 1e-6f)
        assertTrue(q.rotated(180).maxDistance(q.rotated(90).rotated(90)) < 1e-6f)
        // Im Uhrzeigersinn gedreht wird die bisherige linke untere Ecke zur oberen linken.
        val r = q.rotated(90)
        assertTrue(r.tl.x < 0.5f && r.tl.y < 0.5f && r.br.x > 0.5f && r.br.y > 0.5f)
    }

    @Test
    fun noDocumentOnPlainBackground() {
        assertNull(DocumentDetector.detectLuma(IntArray(w * h) { 90 + (it * 7919) % 9 }, w, h))
    }

    /** Testfoto als Graustufen-PGM (P5), bereits auf Arbeitsgröße verkleinert. */
    private fun photo(name: String): Triple<IntArray, Int, Int> {
        val bytes = javaClass.classLoader!!.getResourceAsStream(name)!!.readBytes()
        // Kopf: "P5", Breite, Höhe, Maximalwert – durch Leerraum getrennt
        val fields = ArrayList<String>()
        var i = 0
        while (fields.size < 4) {
            while (bytes[i].toInt().toChar().isWhitespace()) i++
            val start = i
            while (!bytes[i].toInt().toChar().isWhitespace()) i++
            fields += String(bytes, start, i - start)
        }
        i++
        val pw = fields[1].toInt()
        val ph = fields[2].toInt()
        return Triple(IntArray(pw * ph) { bytes[i + it].toInt() and 0xFF }, pw, ph)
    }

    @Test
    fun photoOfInvoiceOnTable() {
        val (luma, pw, ph) = photo("invoice_on_table.pgm")
        val expected = Quad(Pt(0.192f, 0.106f), Pt(0.842f, 0.163f), Pt(0.9f, 0.894f), Pt(0.117f, 0.856f))
        assertClose(expected, DocumentDetector.detectLuma(luma, pw, ph))
    }

    @Test
    fun roomWithoutDocumentIsIgnored() {
        val (luma, pw, ph) = photo("room.pgm")
        assertNull(DocumentDetector.detectLuma(luma, pw, ph))
        assertNull(DocumentDetector.detect(Raster(pw, ph, IntArray(luma.size) { Raster.argb(luma[it], luma[it], luma[it]) })))
    }

    /** Heller Holztisch: gleiche Helligkeit wie das Papier, nur die Farbe unterscheidet beide. */
    @Test
    fun paperOnEquallyBrightWood() {
        val q = Quad(Pt(0.18f, 0.12f), Pt(0.86f, 0.18f), Pt(0.80f, 0.90f), Pt(0.12f, 0.84f))
        val gray = scene(q, background = 0)
        val image = Raster(w, h, IntArray(w * h) { if (gray[it] < 20) Raster.argb(226, 200, 150) else Raster.argb(gray[it], gray[it], gray[it]).let { c -> if (Raster.red(c) > 200) Raster.argb(207, 204, 200) else c } })
        assertClose(q, DocumentDetector.detect(image))
    }

    @Test
    fun cameraFrameRotations() {
        // Aufrechtes Szenenbild h×w (Hochformat); daraus Sensorbilder erzeugen, wie die Kamera sie liefert.
        val q = Quad(Pt(0.15f, 0.10f), Pt(0.85f, 0.14f), Pt(0.82f, 0.92f), Pt(0.10f, 0.88f))
        val upright = scene(q)
        for (rotation in listOf(0, 90, 180, 270)) {
            val sensorW = if (rotation % 180 == 0) w else h
            val sensorH = if (rotation % 180 == 0) h else w
            val bytes = ByteArray(sensorW * sensorH)
            for (sy in 0 until sensorH) for (sx in 0 until sensorW) {
                // Sensorpixel → aufrechtes Pixel (Drehung um rotation° im Uhrzeigersinn)
                val (ux, uy) = when (rotation) {
                    90 -> (sensorH - 1 - sy) to sx
                    180 -> (sensorW - 1 - sx) to (sensorH - 1 - sy)
                    270 -> sy to (sensorW - 1 - sx)
                    else -> sx to sy
                }
                bytes[sy * sensorW + sx] = upright[uy * w + ux].toByte()
            }
            val y = Raster.Plane(ByteBuffer.wrap(bytes), sensorW, 1)
            val neutral = Raster.Plane(ByteBuffer.wrap(ByteArray(sensorW * sensorH / 2) { 128.toByte() }), sensorW, 2)
            val frame = Raster.fromCamera(y, neutral, neutral, sensorW, sensorH, rotation, DocumentDetector.WORK)
            assertClose(q, DocumentDetector.detect(frame), 0.04f)
        }
    }
}
