package de.rea.scanpilot.imaging

import kotlin.math.max
import kotlin.math.min

/**
 * Ersetzt auf der geglätteten Seite, was nicht zum Blatt gehört und vom Rand hereinragt: Finger und schmale Reste der
 * Unterlage. Verdeckter Text lässt sich nicht zurückholen, die Stelle bekommt die Papierfarbe ihrer Umgebung.
 */
internal class EdgeCleaner private constructor(
    private val w: Int, private val h: Int, private val alpha: FloatArray,
    private val gw: Int, private val gh: Int, private val paper: Array<FloatArray>,
) {
    fun apply(page: Raster) {
        val used = BooleanArray(h) { y -> (0 until w).any { alpha[y * w + it] > 0f } }
        forRows(page.h) { y ->
            val v = y / (page.h - 1f)
            val row = (v * (h - 1)).toInt()
            if (!used[row] && !used[min(h - 1, row + 1)]) return@forRows
            for (x in 0 until page.w) {
                val u = x / (page.w - 1f)
                val a = bilinear(alpha, w, h, u * (w - 1), v * (h - 1))
                if (a < 0.02f) continue
                val gx = u * gw - 0.5f
                val gy = v * gh - 0.5f
                val i = y * page.w + x
                val c = page.px[i]
                page.px[i] = Raster.argb(
                    (Raster.red(c) * (1 - a) + bilinear(paper[0], gw, gh, gx, gy) * a).toInt(),
                    (Raster.green(c) * (1 - a) + bilinear(paper[1], gw, gh, gx, gy) * a).toInt(),
                    (Raster.blue(c) * (1 - a) + bilinear(paper[2], gw, gh, gx, gy) * a).toInt(),
                )
            }
        }
    }

    companion object {
        private const val CELL = 24

        fun analyse(page: Raster, openSide: Int): EdgeCleaner? {
            val w = page.w
            val h = page.h
            // Farben an der Papierfarbe messen, sonst verschwimmen Finger und Papier im blauen Tageslicht.
            val tone = page.tone()
            val neutral = Raster(w, h, IntArray(w * h) { Raster.balanced(page.px[it], tone) })
            val white = PageFlattener.blur(IntArray(w * h) { Raster.whiteness(neutral.px[it]) }, w, h, 1)
            val gw = max(2, w / CELL)
            val gh = max(2, h / CELL)
            // Papierhelligkeit je Feld: oberes Viertel, damit Schrift nicht zählt
            val level = FloatArray(gw * gh)
            for (gy in 0 until gh) for (gx in 0 until gw) level[gy * gw + gx] = cell(page, gx, gy, gw, gh) { white[it] }.let { it[(it.size * 3) / 4] }.toFloat()
            val typical = level.sorted()[level.size / 2]
            if (typical < 50) return null // kein helles Blatt
            // Dunkle Felder am Rand (Finger, Tisch) dürfen den Maßstab nicht setzen.
            val ref = FloatArray(level.size) { i ->
                val around = ArrayList<Float>()
                for (dy in -3..3) for (dx in -3..3) {
                    val x = i % gw + dx
                    val y = i / gw + dy
                    if (x in 0 until gw && y in 0 until gh) around += level[y * gw + x]
                }
                around.sort()
                max(max(level[i], around[around.size * 6 / 10]), typical * 0.35f)
            }
            fun paperAt(x: Int, y: Int) = ref[min(gh - 1, y * gh / h) * gw + min(gw - 1, x * gw / w)]
            val foreign = BooleanArray(w * h) { white[it] < 0.5f * paperAt(it % w, it / w) }
            val mask = BooleanArray(w * h)

            markFingers(neutral, foreign, mask, w, h)
            markRims(foreign, mask, w, h, openSide)
            markCorners(foreign, mask, w, h)
            if (mask.none { it }) return null

            val grown = grow(mask, w, h, max(2, w / 160))
            val paper = paperColors(page, grown, foreign, gw, gh)
            val soft = PageFlattener.blur(IntArray(w * h) { if (grown[it]) 1000 else 0 }, w, h, 2)
            return EdgeCleaner(w, h, FloatArray(w * h) { min(1f, soft[it] / 1000f * 1.5f) }, gw, gh, paper)
        }

        /** Hautfarbene Flecken, die den Seitenrand berühren und ringsum von Papier umgeben sind. */
        private fun markFingers(page: Raster, foreign: BooleanArray, mask: BooleanArray, w: Int, h: Int) {
            val skin = BooleanArray(w * h) { foreign[it] && Raster.isSkin(page.px[it]) }
            val near = grow(skin, w, h, 2)
            val seen = BooleanArray(w * h)
            val stack = IntArray(w * h)
            val rim = max(3, w / 100)
            for (start in 0 until w * h) {
                if (!near[start] || seen[start]) continue
                var top = 0
                var n = 0
                var real = 0
                var touches = false
                var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
                stack[top++] = start
                seen[start] = true
                val members = ArrayList<Int>()
                while (top > 0) {
                    val i = stack[--top]
                    val x = i % w
                    val y = i / w
                    n++
                    members += i
                    if (skin[i]) real++
                    if (x < rim || y < rim || x >= w - rim || y >= h - rim) touches = true
                    x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                    if (x > 0 && near[i - 1] && !seen[i - 1]) { seen[i - 1] = true; stack[top++] = i - 1 }
                    if (x < w - 1 && near[i + 1] && !seen[i + 1]) { seen[i + 1] = true; stack[top++] = i + 1 }
                    if (y > 0 && near[i - w] && !seen[i - w]) { seen[i - w] = true; stack[top++] = i - w }
                    if (y < h - 1 && near[i + w] && !seen[i + w]) { seen[i + w] = true; stack[top++] = i + w }
                }
                val share = n / (w * h.toFloat())
                val box = (x1 - x0 + 1) * (y1 - y0 + 1)
                // Kompakt, am Rand, weder Krümel noch halbseitiges Foto
                if (!touches || share < 0.0004f || share > 0.08f || real < n * 0.45f || n < box * 0.35f) continue
                // Fingernagel, Glanzlicht und Schattensaum mitnehmen
                val pad = max(3, w / 90)
                val blob = BooleanArray(w * h)
                members.forEach { blob[it] = true }
                val wide = grow(blob, w, h, pad)
                for (y in max(0, y0 - pad)..min(h - 1, y1 + pad)) for (x in max(0, x0 - pad)..min(w - 1, x1 + pad)) if (wide[y * w + x]) mask[y * w + x] = true
            }
        }

        /** Schmale Streifen der Unterlage am Rand, sofern die Seite dort überhaupt einen hellen Rand hat. */
        private fun markRims(foreign: BooleanArray, mask: BooleanArray, w: Int, h: Int, openSide: Int) {
            val limit = max(4, (min(w, h) * 0.03f).toInt())
            for (side in 0..3) {
                if (side == openSide) continue
                val length = if (side == PageFlattener.TOP || side == PageFlattener.BOTTOM) w else h
                fun index(i: Int, d: Int) = when (side) {
                    PageFlattener.TOP -> d * w + i
                    PageFlattener.BOTTOM -> (h - 1 - d) * w + i
                    PageFlattener.LEFT -> i * w + d
                    else -> i * w + w - 1 - d
                }
                var dark = 0
                for (i in 0 until length) if (foreign[index(i, limit + limit / 2)]) dark++
                if (dark > length / 4) continue
                for (i in 0 until length) {
                    var d = 0
                    while (d < limit && (foreign[index(i, d)] || (d < 2 && foreign[index(i, d + 1)]))) d++
                    if (d in 1 until limit) for (k in 0..d) mask[index(i, k)] = true
                }
            }
        }

        /** Unterlage hinter abgerundeten oder geknickten Ecken: Fleck, der beide Seiten der Ecke berührt. */
        private fun markCorners(foreign: BooleanArray, mask: BooleanArray, w: Int, h: Int) {
            val reach = (min(w, h) * 0.12f).toInt()
            for (corner in 0..3) {
                fun index(x: Int, y: Int) = (if (corner < 2) y else h - 1 - y) * w + (if (corner % 2 == 0) x else w - 1 - x)
                // Je Zeile vom Rand her, solange der Fleck nicht breiter wird als in der Zeile davor (Dreiecksform)
                var allowed = reach
                val rows = ArrayList<Int>()
                for (y in 0 until reach) {
                    var x = 0
                    while (x < allowed && (foreign[index(x, y)] || (x < 3 && foreign[index(x + 3, y)]))) x++
                    if (x == 0) break
                    rows += x
                    allowed = min(reach, x + 2)
                }
                if (rows.isEmpty() || rows[0] >= reach || rows.size >= reach) continue
                rows.forEachIndexed { y, n -> for (x in 0 until n) mask[index(x, y)] = true }
            }
        }

        private inline fun cell(page: Raster, gx: Int, gy: Int, gw: Int, gh: Int, value: (Int) -> Int): IntArray {
            val x0 = gx * page.w / gw
            val x1 = (gx + 1) * page.w / gw
            val y0 = gy * page.h / gh
            val y1 = (gy + 1) * page.h / gh
            val out = IntArray((x1 - x0) * (y1 - y0))
            var k = 0
            for (y in y0 until y1) for (x in x0 until x1) out[k++] = value(y * page.w + x)
            out.sort()
            return out
        }

        private fun paperColors(page: Raster, mask: BooleanArray, foreign: BooleanArray, gw: Int, gh: Int): Array<FloatArray> {
            val colors = Array(3) { FloatArray(gw * gh) }
            val known = BooleanArray(gw * gh)
            for (gy in 0 until gh) for (gx in 0 until gw) {
                val lum = cell(page, gx, gy, gw, gh) { if (mask[it] || foreign[it]) -1 else Raster.luma(page.px[it]) }
                val valid = lum.count { it >= 0 }
                if (valid < lum.size / 4) continue
                val cut = lum[lum.size - valid + valid / 2]
                var r = 0L; var g = 0L; var b = 0L; var n = 0
                for (y in gy * page.h / gh until (gy + 1) * page.h / gh) for (x in gx * page.w / gw until (gx + 1) * page.w / gw) {
                    val i = y * page.w + x
                    val c = page.px[i]
                    if (mask[i] || foreign[i] || Raster.luma(c) < cut) continue
                    r += Raster.red(c); g += Raster.green(c); b += Raster.blue(c); n++
                }
                if (n == 0) continue
                val i = gy * gw + gx
                colors[0][i] = r.toFloat() / n; colors[1][i] = g.toFloat() / n; colors[2][i] = b.toFloat() / n
                known[i] = true
            }
            // Verdeckte Felder von den Nachbarn her auffüllen
            while (known.any { it } && known.any { !it }) {
                val was = known.copyOf()
                for (i in known.indices) {
                    if (was[i]) continue
                    val x = i % gw
                    val y = i / gw
                    val from = listOfNotNull(
                        if (x > 0) i - 1 else null, if (x < gw - 1) i + 1 else null,
                        if (y > 0) i - gw else null, if (y < gh - 1) i + gw else null,
                    ).filter { was[it] }
                    if (from.isEmpty()) continue
                    for (c in colors) c[i] = from.map { c[it] }.average().toFloat()
                    known[i] = true
                }
            }
            return colors
        }

        private fun grow(mask: BooleanArray, w: Int, h: Int, r: Int): BooleanArray {
            val n = PageFlattener.blur(IntArray(w * h) { if (mask[it]) 100000 else 0 }, w, h, r)
            return BooleanArray(w * h) { n[it] > 0 }
        }

        private fun bilinear(f: FloatArray, w: Int, h: Int, x: Float, y: Float): Float {
            val cx = x.coerceIn(0f, w - 1f)
            val cy = y.coerceIn(0f, h - 1f)
            val x0 = min(w - 2, cx.toInt())
            val y0 = min(h - 2, cy.toInt())
            val fx = cx - x0
            val fy = cy - y0
            return (f[y0 * w + x0] * (1 - fx) + f[y0 * w + x0 + 1] * fx) * (1 - fy) + (f[(y0 + 1) * w + x0] * (1 - fx) + f[(y0 + 1) * w + x0 + 1] * fx) * fy
        }
    }
}
