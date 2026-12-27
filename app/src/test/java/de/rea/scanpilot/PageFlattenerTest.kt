package de.rea.scanpilot

import de.rea.scanpilot.imaging.Illumination
import de.rea.scanpilot.imaging.PageFlattener
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.Raster
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sin

/** Gerechnete Blätter auf Holz; prüft Glätten, Finger- und Schattenentfernung. */
class PageFlattenerTest {
    private val wood = Raster.argb(120, 85, 50)
    private val paper = Raster.argb(225, 222, 216)
    private val ink = Raster.argb(40, 40, 42)
    private val skin = Raster.argb(205, 140, 115)

    private val w = 900
    private val h = 1200
    private val quad = Quad(Pt(100f / w, 100f / h), Pt(800f / w, 100f / h), Pt(800f / w, 1100f / h), Pt(100f / w, 1100f / h))

    /** Blatt mit waagrechten Linien; [bend] ist die Höhe der Wölbung in Pixeln. */
    private fun sheet(bend: Float, finger: Boolean = false) = Raster(w, h, IntArray(w * h) { i ->
        val x = i % w
        val y = i / w
        val lift = bend * sin(PI * (x - 100) / 700).toFloat()
        val v = y + lift
        when {
            finger && hypot((x - 800f) / 90f, (y - 600f) / 40f) < 1 -> skin
            x < 100 || x >= 800 || v < 100 || v >= 1100 -> wood
            x in 160..740 && v > 160 && v < 1040 && (v - 100) % 40 < 5 -> ink
            else -> paper
        }
    })

    /** Größte senkrechte Abweichung der Linien zwischen Seitenmitte und Seitenrand, als Anteil der Höhe. */
    private fun waviness(page: Raster): Float {
        fun lines(x: Int): List<Int> {
            val dark = (0 until page.h).map { Raster.luma(page.px[it * page.w + x]) < 130 }
            return (1 until page.h).filter { dark[it] && !dark[it - 1] }
        }
        val reference = lines(page.w / 2)
        assertTrue("Linien nicht gefunden: ${reference.size}", reference.size >= 18)
        return listOf(0.15f, 0.3f, 0.7f, 0.85f).maxOf { f ->
            val other = lines((page.w * f).toInt())
            reference.maxOf { y -> other.minOf { abs(it - y) } }
        } / page.h.toFloat()
    }

    @Test
    fun bentSheetBecomesStraight() {
        val src = sheet(bend = 16f)
        val before = waviness(PageFlattener.flatten(src, quad, 1200, PageFlattener.Options(unbend = false)))
        val after = waviness(PageFlattener.flatten(src, quad, 1200))
        assertTrue("vorher $before", before > 0.008f)
        assertTrue("nachher $after", after < 0.004f)
    }

    @Test
    fun flatSheetStaysFlat() {
        assertTrue(waviness(PageFlattener.flatten(sheet(0f), quad, 1200)) < 0.003f)
    }

    @Test
    fun fingerAtTheEdgeIsReplacedByPaper() {
        fun skinShare(p: Raster) = p.px.count { Raster.isSkin(it) && Raster.luma(it) > 90 } / p.px.size.toFloat()
        val with = PageFlattener.flatten(sheet(0f, finger = true), quad, 1200)
        val without = PageFlattener.flatten(sheet(0f, finger = true), quad, 1200, PageFlattener.Options(removeFingers = false))
        assertTrue("Finger fehlt im Vergleichsbild", skinShare(without) > 0.004f)
        assertTrue("Finger noch da: ${skinShare(with)}", skinShare(with) < 0.0004f)
    }

    /** Aufgeschlagenes Buch mit dunklem Falz; die linke Seite trägt [ink]-Balken oben, die rechte unten. */
    private fun book() = Raster(1400, 1000, IntArray(1400 * 1000) { i ->
        val x = i % 1400
        val y = i / 1400
        when {
            x < 100 || x >= 1300 || y < 100 || y >= 900 -> wood
            abs(x - 720) < 5 -> Raster.argb(110, 108, 105)
            x in 200..600 && y in 200..300 || x in 850..1200 && y in 700..800 -> ink
            else -> paper
        }
    })

    private val bookQuad = Quad(Pt(100f / 1400, 0.1f), Pt(1300f / 1400, 0.1f), Pt(1300f / 1400, 0.9f), Pt(100f / 1400, 0.9f))

    private fun inkCenter(p: Raster): Float {
        var sum = 0L
        var n = 0
        for (i in p.px.indices) if (Raster.luma(p.px[i]) < 70 && i % p.w in p.w / 5..p.w * 4 / 5) { sum += i / p.w; n++ }
        return sum / n.coerceAtLeast(1).toFloat() / p.h
    }

    @Test
    fun openBookIsSplitAtTheFold() {
        val spread = PageFlattener.flattenSpread(book(), bookQuad, 1200)
        assertEquals(2, spread.pages.size)
        assertTrue(!spread.sideways)
        assertTrue(inkCenter(spread.pages[0]) < 0.3f && inkCenter(spread.pages[1]) > 0.7f)
        // Der Falz liegt nicht in der Bildmitte: linke Seite 620, rechte 580 breit
        val (l, r) = spread.pages.map { it.w / it.h.toFloat() }
        assertEquals(620f / 800, l, 0.04f)
        assertEquals(580f / 800, r, 0.04f)
    }

    @Test
    fun sidewaysBookIsTurnedUpright() {
        // Um 90 Grad im Uhrzeigersinn gedreht fotografiert: Aufrichten gegen den Uhrzeigersinn stellt es wieder richtig.
        val spread = PageFlattener.flattenSpread(book().rotated(90), bookQuad.rotated(90), 1200)
        assertTrue(spread.sideways)
        assertEquals(2, spread.pages.size)
        assertTrue(inkCenter(spread.pages[0]) < 0.3f && inkCenter(spread.pages[1]) > 0.7f)
    }

    @Test
    fun singlePageInBookModeIsNotCut() {
        assertEquals(1, PageFlattener.flattenSpread(sheet(0f), quad, 1200).pages.size)
    }

    @Test
    fun shadowDisappearsAndTextStays() {
        val flat = Raster(600, 800, IntArray(600 * 800) { i ->
            val x = i % 600
            val y = i / 600
            // Weicher, bläulicher Schatten über der oberen linken Ecke
            val t = ((x + y - 500) / 80f).coerceIn(0f, 1f)
            val base = if (y % 40 in 10..13 && x % 12 < 8 && x in 60..540) 0.2f else 1f
            Raster.argb(((90 + 135 * t) * base).toInt(), ((105 + 115 * t) * base).toInt(), ((125 + 90 * t) * base).toInt())
        })
        val out = Illumination.normalize(flat)
        for ((x, y) in listOf(100 to 107, 300 to 187, 500 to 27, 500 to 707, 60 to 700)) {
            assertTrue("Papier bei $x,$y nicht weiß", Raster.luma(out[y * 600 + x]) > 240)
        }
        for ((x, y) in listOf(99 to 92, 303 to 172, 483 to 692)) {
            assertTrue("Schrift bei $x,$y verschwunden: ${Raster.luma(out[y * 600 + x])}", Raster.luma(out[y * 600 + x]) < 120)
        }
    }

    @Test
    fun leftoverStripAtTheRimIsClearedButPicturesStay() {
        val px = IntArray(500 * 700) { i ->
            val x = i % 500
            val y = i / 500
            if (x < 5 || (y > 500 && x > 300)) Raster.argb(60, 60, 60) else Raster.argb(255, 255, 255)
        }
        Illumination.clearRims(px, 500, 700)
        assertEquals(255, Raster.red(px[300 * 500 + 1]))
        assertEquals(60, Raster.red(px[699 * 500 + 499]))
    }
}
