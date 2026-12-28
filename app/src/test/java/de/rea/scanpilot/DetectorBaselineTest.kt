package de.rea.scanpilot

import de.rea.scanpilot.imaging.DocumentDetector
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.Raster
import org.junit.Test
import kotlin.math.hypot
import kotlin.random.Random

/** Misst die Kantenerkennung auf gerechneten Szenen (kein Ersatz für echte Fotos). */
class DetectorBaselineTest {
    private val w = 192
    private val h = 256
    private val ss = 4

    private class Case(val name: String, val bg: Int, val paper: Int, val shadow: Float = 0f, val cut: Boolean = false, val grain: Int = 0)

    private fun render(q: Quad, c: Case, rnd: Random): IntArray {
        val p = q.points.map { Pt(it.x * w, it.y * h) }
        val phase = rnd.nextFloat() * 10
        return IntArray(w * h) { i ->
            var sum = 0f
            for (sy in 0 until ss) for (sx in 0 until ss) {
                val x = i % w + (sx + 0.5f) / ss
                val y = i / w + (sy + 0.5f) / ss
                val inside = p.indices.all { k ->
                    val a = p[k]; val b = p[(k + 1) % 4]
                    (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x) >= 0
                }
                val margin = p.minOf { hypot(it.x - x, it.y - y) } > 25
                var v = if (inside) (if (margin && (y.toInt() % 9) < 2 && (x.toInt() % 37) < 30) c.paper * 0.55f else c.paper.toFloat())
                else c.bg + c.grain * kotlin.math.sin(y * 0.8f + phase + kotlin.math.sin(x * 0.05f) * 3)
                // Handyschatten: weiche Kante quer über das Bild
                val t = ((x / w + y / h - 0.9f) * 6).coerceIn(0f, 1f)
                v *= 1f - c.shadow * t
                sum += v
            }
            (sum / (ss * ss) + rnd.nextInt(-5, 6)).toInt().coerceIn(0, 255)
        }
    }

    @Test
    fun report() {
        val cases = listOf(
            Case("dunkler Tisch", 60, 225),
            Case("Holz mit Maserung", 120, 225, grain = 22),
            Case("mittelheller Tisch", 165, 225),
            Case("heller Tisch", 195, 228),
            Case("fast weisser Tisch", 212, 230),
            Case("dunkler Tisch + Handyschatten", 60, 225, shadow = 0.5f),
            Case("heller Tisch + Handyschatten", 165, 225, shadow = 0.4f),
            Case("Blatt unten angeschnitten", 60, 225, cut = true),
        )
        cases.parallelStream().forEach { c ->
            val rnd = Random(7)
            val errs = ArrayList<Float>()
            var bad = 0
            val n = 60
            repeat(n) {
                fun j() = (rnd.nextFloat() - 0.5f) * 0.1f
                val bottom = if (c.cut) 1.05f else 0.9f
                val q = Quad(Pt(0.13f + j(), 0.1f + j()), Pt(0.87f + j(), 0.1f + j()), Pt(0.87f + j(), bottom + j() / 2), Pt(0.13f + j(), bottom + j() / 2))
                val d = DocumentDetector.detect(Raster(w, h, render(q, c, rnd).let { g -> IntArray(g.size) { Raster.argb(g[it], g[it], g[it]) } }))
                if (d != null) {
                    // Größter Eckfehler in Pixeln eines 3000x4000-Fotos
                    val e = q.points.zip(d.points).maxOf { (a, b) -> hypot((a.x - b.x) * 3000, (a.y - b.y) * 4000) }
                    if (e > 200) bad++ else errs += e
                }
            }
            errs.sort()
            println("BASE|${c.name}|richtig ${errs.size}/$n|falsch $bad|nicht gefunden ${n - errs.size - bad}|Median ${errs.getOrNull(errs.size / 2)?.toInt()} px|90% ${errs.getOrNull(errs.size * 9 / 10)?.toInt()} px")
        }
    }
}
