package de.rea.scanpilot.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Ersetzt auf der geglätteten Seite, was nicht zum Blatt gehört und vom Rand hereinragt: Finger und schmale Reste der
 * Unterlage. Verdeckter Text lässt sich nicht zurückholen, die Stelle bekommt die Papierfarbe ihrer Umgebung.
 */
internal class EdgeCleaner private constructor(
    private val w: Int, private val h: Int,
    /** Wie stark eine Stelle ersetzt wird, und womit. */
    private val alpha: FloatArray, private val fill: Array<FloatArray>,
    /** Aufhellung im Schattensaum neben Fingern; dort bleibt die Schrift stehen. */
    private val gain: Array<FloatArray>?,
    private val grain: Grain?,
) {
    /** Sauberes Stück Papier ([x], [y], Kantenlänge [size]), dessen Körnung die ersetzten Stellen bekommen. */
    private class Grain(val x: Int, val y: Int, val size: Int, val ground: FloatArray)

    fun apply(page: Raster) {
        val used = BooleanArray(h) { y -> (0 until w).any { alpha[y * w + it] > 0f || gain != null && gain.any { g -> g[y * w + it] != 1f } } }
        val sx = (w - 1f) / (page.w - 1f)
        val sy = (h - 1f) / (page.h - 1f)
        val tile = grain?.let { paperGrain(page, it, 1 / sx, 1 / sy) }
        forRows(page.h) { y ->
            val v = y * sy
            val row = v.toInt()
            if (!used[row] && !used[min(h - 1, row + 1)]) return@forRows
            for (x in 0 until page.w) {
                val u = x * sx
                val a = bilinear(alpha, w, h, u, v)
                val lit = gain != null && gain.any { g -> bilinear(g, w, h, u, v) != 1f }
                if (a < 0.02f && !lit) continue
                val i = y * page.w + x
                val c = page.px[i]
                val rough = if (a < 0.02f || tile == null) 1f else roughness(tile, x, y)
                fun channel(k: Int, was: Int): Int {
                    val kept = if (lit) was * bilinear(gain!![k], w, h, u, v) else was.toFloat()
                    return (kept * (1 - a) + bilinear(fill[k], w, h, u, v) * rough * a).toInt().coerceIn(0, 255)
                }
                page.px[i] = Raster.argb(channel(0, Raster.red(c)), channel(1, Raster.green(c)), channel(2, Raster.blue(c)))
            }
        }
    }

    /** Helligkeit des Papierstücks im Verhältnis zu seiner Umgebung, in Tausendsteln. */
    private fun paperGrain(page: Raster, g: Grain, kx: Float, ky: Float): Raster {
        val x0 = (g.x * kx).toInt()
        val y0 = (g.y * ky).toInt()
        val tw = min(page.w - x0, (g.size * kx).toInt())
        val th = min(page.h - y0, (g.size * ky).toInt())
        val rough = IntArray(tw * th) {
            val x = x0 + it % tw
            val y = y0 + it / tw
            (Raster.luma(page.px[y * page.w + x]) / max(1f, bilinear(g.ground, w, h, x / kx, y / ky)) * 1000).toInt().coerceIn(930, 1070)
        }
        val mean = rough.average().toInt()
        return Raster(tw, th, IntArray(tw * th) { rough[it] - mean + 1000 })
    }

    /** Zwei schräg gegeneinander versetzte Lagen der Körnung, damit sich kein Kachelmuster zeigt. */
    private fun roughness(tile: Raster, x: Int, y: Int): Float {
        fun at(u: Int, v: Int) = tile.px[mirror(v, tile.h) * tile.w + mirror(u, tile.w)] / 1000f - 1
        return 1 + 0.6f * (at(x + y / 3, y + x / 5) + at(y + 17 + x / 4, x + 5 + y / 7))
    }

    private fun mirror(v: Int, n: Int) = (v % (2 * n)).let { if (it < n) it else 2 * n - 1 - it }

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

            val fingers = BooleanArray(w * h)
            markFingers(neutral, foreign, { i, share -> white[i] < share * paperAt(i % w, i / w) }, fingers, w, h)
            markRims(foreign, mask, w, h, openSide)
            markCorners(foreign, mask, w, h)
            val hasFingers = fingers.any { it }
            if (!hasFingers && mask.none { it }) return null

            val grown = grow(mask, w, h, max(2, w / 160))
            val all = BooleanArray(w * h) { grown[it] || fingers[it] }
            val cells = paperColors(page, all, foreign, gw, gh)
            val fill = Array(3) { k -> FloatArray(w * h) { if (grown[it]) bilinear(cells[k], gw, gh, (it % w) / (w - 1f) * gw - 0.5f, (it / w) / (h - 1f) * gh - 0.5f) else 0f } }
            val gain = if (hasFingers) healFingers(page, fingers, all, cells, gw, gh, fill) else null
            val soft = PageFlattener.blur(IntArray(w * h) { if (grown[it]) 1000 else 0 }, w, h, 2)
            val tight = PageFlattener.blur(IntArray(w * h) { if (fingers[it]) 1000 else 0 }, w, h, 1)
            spread(fill, all, w, h)
            val alpha = FloatArray(w * h) { min(1f, max(soft[it] / 1000f * 1.5f, tight[it] / 1000f * 1.5f)) }
            return EdgeCleaner(w, h, alpha, fill, gain, findGrain(page, white, all, w, h))
        }

        /** Füllfarben ein paar Pixel über den Rand hinaus fortsetzen, damit der weiche Übergang nicht ins Leere greift. */
        private fun spread(fill: Array<FloatArray>, known: BooleanArray, w: Int, h: Int) {
            var have = known
            repeat(4) {
                val next = have.copyOf()
                for (i in 0 until w * h) {
                    if (have[i]) continue
                    val x = i % w
                    val y = i / w
                    val from = when {
                        x > 0 && have[i - 1] -> i - 1
                        x < w - 1 && have[i + 1] -> i + 1
                        y > 0 && have[i - w] -> i - w
                        y < h - 1 && have[i + w] -> i + w
                        else -> continue
                    }
                    for (f in fill) f[i] = f[from]
                    next[i] = true
                }
                have = next
            }
        }

        /**
         * Papier unter den Fingern: je Zeile oder Spalte zwischen beiden Seiten überblenden, so laufen Farbstreifen einer
         * Tabelle durch. Füllt [fill] unter den Fingern und liefert die Aufhellung für den Schatten ringsum.
         */
        private fun healFingers(
            page: Raster, fingers: BooleanArray, all: BooleanArray, cells: Array<FloatArray>, gw: Int, gh: Int, fill: Array<FloatArray>,
        ): Array<FloatArray> {
            val w = page.w
            val h = page.h
            val reach = max(8, w / 22)
            val halo = grow(fingers, w, h, reach)
            val depth = PageFlattener.blur(IntArray(w * h) { if (fingers[it]) 1000 else 0 }, w, h, reach)
            val ground = Array(3) { FloatArray(w * h) }
            // Grundfarbe ohne dünne Schrift: oberes Drittel der Nachbarschaft
            val near = grow(halo, w, h, 14)
            forRows(h) { y ->
                val hist = Array(3) { IntArray(49) }
                for (x in 0 until w) {
                    val i = y * w + x
                    if (!near[i] || all[i]) continue
                    var n = 0
                    for (dy in -3..3) for (dx in -3..3) {
                        val xx = x + dx
                        val yy = y + dy
                        if (xx !in 0 until w || yy !in 0 until h || all[yy * w + xx]) continue
                        val c = page.px[yy * w + xx]
                        hist[0][n] = Raster.red(c); hist[1][n] = Raster.green(c); hist[2][n] = Raster.blue(c)
                        n++
                    }
                    for (k in 0..2) { hist[k].sort(0, n); ground[k][i] = hist[k][min(n - 1, n * 65 / 100)].toFloat() }
                }
            }
            val target = Array(3) { FloatArray(w * h) }
            // Dunkelste Farbe ringsum: So hell darf der Schattensaum höchstens werden, sonst verblassen farbige Flächen.
            val limit = Array(3) { FloatArray(w * h) }
            // Mittlere Grundfarbe hinter dem Saum, von (x, y) aus in Richtung (dx, dy); null am Seitenrand
            fun probe(x: Int, y: Int, dx: Int, dy: Int, out: FloatArray): Int {
                var d = 0
                while (true) {
                    val xx = x + dx * d
                    val yy = y + dy * d
                    if (xx !in 0 until w || yy !in 0 until h) return -1
                    if (!halo[yy * w + xx]) break
                    d++
                }
                out.fill(0f)
                var n = 0
                for (e in d until d + 10) {
                    val xx = x + dx * e
                    val yy = y + dy * e
                    if (xx !in 0 until w || yy !in 0 until h || all[yy * w + xx] || !near[yy * w + xx]) break
                    for (k in 0..2) out[k] += ground[k][yy * w + xx]
                    n++
                }
                if (n < 4) return -1
                for (k in 0..2) out[k] /= n
                return d + 1
            }
            forRows(h) { y ->
                val ends = Array(4) { FloatArray(3) }
                for (x in 0 until w) {
                    val i = y * w + x
                    if (!halo[i]) continue
                    val dist = intArrayOf(probe(x, y, -1, 0, ends[0]), probe(x, y, 1, 0, ends[1]), probe(x, y, 0, -1, ends[2]), probe(x, y, 0, 1, ends[3]))
                    fun gap(a: Int, b: Int) = if (dist[a] < 0 || dist[b] < 0) Float.MAX_VALUE else (0..2).maxOf { abs(ends[a][it] - ends[b][it]) } + (dist[a] + dist[b]) * 0.02f
                    val across = gap(0, 1)
                    val down = gap(2, 3)
                    val weight = FloatArray(4) { if (dist[it] < 0) 0f else 1f / dist[it] }
                    if (min(across, down) < 40f) { if (across <= down) { weight[2] = 0f; weight[3] = 0f } else { weight[0] = 0f; weight[1] = 0f } }
                    // Fehlt eine Seite, zählt die Zeile mehr als die Spalte: Tabellen sind meist zeilenweise eingefärbt.
                    else { weight[0] *= 4f; weight[1] *= 4f }
                    val sum = weight.sum()
                    val darkest = (0..3).filter { dist[it] >= 0 }.minByOrNull { ends[it].sum() }
                    for (k in 0..2) {
                        target[k][i] = if (sum > 0f) (0..3).sumOf { (ends[it][k] * weight[it]).toDouble() }.toFloat() / sum
                        else bilinear(cells[k], gw, gh, x / (w - 1f) * gw - 0.5f, y / (h - 1f) * gh - 0.5f)
                        limit[k][i] = if (darkest != null) ends[darkest][k] else target[k][i]
                    }
                }
            }
            fun smooth(from: Array<FloatArray>) = Array(3) { k ->
                FloatArray(w * h) { i ->
                    if (!halo[i]) return@FloatArray 0f
                    var sum = 0f
                    var n = 0
                    for (dy in -2..2) for (dx in -2..2) {
                        val xx = i % w + dx
                        val yy = i / w + dy
                        if (xx in 0 until w && yy in 0 until h && halo[yy * w + xx]) { sum += from[k][yy * w + xx]; n++ }
                    }
                    sum / n
                }
            }
            val even = smooth(target)
            val most = smooth(limit)
            val gain = Array(3) { k ->
                val raw = FloatArray(w * h) { i ->
                    if (!halo[i] || all[i] || ground[k][i] < 1f) 1f
                    else 1f + ((most[k][i] / ground[k][i]).coerceIn(1f, 4f) - 1f) * min(1f, depth[i] / 60f)
                }
                spread(arrayOf(raw), BooleanArray(w * h) { !all[it] }, w, h)
                raw
            }
            // Naht schließen: den Unterschied am Rand nach innen auslaufen lassen, damit kein Umriss stehen bleibt.
            val ring = grow(all, w, h, 3)
            val seam = (0 until w * h).filter { i ->
                ring[i] && !all[i] && halo[i] && ground[0][i] >= 1f && (i % w + i / w * 2) % 5 == 0
            }.toIntArray()
            val offset = Array(3) { k -> FloatArray(seam.size) { gain[k][seam[it]] * ground[k][seam[it]] - even[k][seam[it]] } }
            forRows(h) { y ->
                for (x in 0 until w) {
                    val i = y * w + x
                    if (!fingers[i]) continue
                    var sum = 1e-9f
                    val add = FloatArray(3)
                    for (n in seam.indices) {
                        val dx = seam[n] % w - x
                        val dy = seam[n] / w - y
                        val d = (dx * dx + dy * dy).toFloat()
                        val share = 1f / (d * sqrt(d))
                        sum += share
                        for (k in 0..2) add[k] += share * offset[k][n]
                    }
                    for (k in 0..2) fill[k][i] = even[k][i] + add[k] / sum
                }
            }
            return gain
        }

        /** Ein Stück leeres Papier mit gewöhnlicher Körnung. */
        private fun findGrain(page: Raster, white: IntArray, covered: BooleanArray, w: Int, h: Int): Grain? {
            val size = max(16, w / 14)
            val ground = FloatArray(w * h)
            val lum = IntArray(w * h) { Raster.luma(page.px[it]) }
            PageFlattener.blur(lum, w, h, 4).forEachIndexed { i, v -> ground[i] = v.toFloat() }
            val found = ArrayList<Pair<Float, Int>>()
            for (y in size / 2 until h - size - size / 2 step size / 2) for (x in size / 2 until w - size - size / 2 step size / 2) {
                var worst = 0f
                for (yy in y until y + size step 2) for (xx in x until x + size step 2) {
                    val i = yy * w + xx
                    worst = if (covered[i]) 1f else max(worst, abs(lum[i] - ground[i]) / max(1f, ground[i]))
                }
                if (worst < 0.07f) found += worst to y * w + x
            }
            val (_, at) = found.sortedBy { it.first }.getOrNull(found.size / 10) ?: return null
            return Grain(at % w, at / w, size, ground)
        }

        /** Hautfarbene Flecken, die den Seitenrand berühren und ringsum von Papier umgeben sind. */
        private inline fun markFingers(page: Raster, foreign: BooleanArray, darker: (Int, Float) -> Boolean, mask: BooleanArray, w: Int, h: Int) {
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
                // Bis an die Fingerkante wachsen, aber nur über rötliche Pixel: Schrift direkt daneben bleibt stehen.
                val blob = BooleanArray(w * h)
                members.forEach { blob[it] = true }
                var edge: List<Int> = members
                repeat(max(4, w / 40)) {
                    val next = ArrayList<Int>()
                    for (i in edge) for (j in intArrayOf(i - 1, i + 1, i - w, i + w)) {
                        if (j !in 0 until w * h || abs(j % w - i % w) > 1 || blob[j] || !darker(j, 0.85f) || !Raster.isReddish(page.px[j])) continue
                        blob[j] = true
                        next += j
                    }
                    edge = next
                }
                for (i in edge) { x0 = min(x0, i % w); x1 = max(x1, i % w); y0 = min(y0, i / w); y1 = max(y1, i / w) }
                encloseNail(blob, w, h)
                addShadow(blob, foreign, w, h)
                val wide = grow(blob, w, h, 1)
                // Im schmalen Saum daneben alles glätten, was keine Schrift ist.
                val seam = grow(blob, w, h, 5)
                val dark = BooleanArray(w * h) { !wide[it] && darker(it, 0.72f) && !Raster.isReddish(page.px[it]) }
                val outline = grow(dropOutline(dark, grow(blob, w, h, 10), w, h), w, h, 2)
                val ink = grow(BooleanArray(w * h) { seam[it] && dark[it] }, w, h, 1)
                for (i in 0 until w * h) if (wide[i] || outline[i] || seam[i] && !ink[i]) mask[i] = true
            }
        }

        /** Ein langer dunkler Strich, der nur dicht am Finger entlangläuft, ist dessen Umriss und keine Schrift. */
        private fun dropOutline(dark: BooleanArray, seam: BooleanArray, w: Int, h: Int): BooleanArray {
            val outline = BooleanArray(w * h)
            val seen = BooleanArray(w * h)
            for (start in 0 until w * h) {
                if (!dark[start] || !seam[start] || seen[start]) continue
                val part = arrayListOf(start)
                seen[start] = true
                var k = 0
                while (k < part.size) {
                    val i = part[k++]
                    for (dy in -1..1) for (dx in -1..1) {
                        val x = i % w + dx
                        val y = i / w + dy
                        val j = y * w + x
                        if (x !in 0 until w || y !in 0 until h || seen[j] || !dark[j]) continue
                        seen[j] = true
                        part += j
                    }
                }
                val long = max(part.maxOf { it % w } - part.minOf { it % w }, part.maxOf { it / w } - part.minOf { it / w })
                if (long > w / 30 && part.count { seam[it] } > part.size * 0.9f) for (i in part) { dark[i] = false; outline[i] = true }
            }
            return outline
        }

        /** Harter Schlagschatten am Finger: ein dunkler Fleck, dicker als Schrift, der nicht weit vom Finger wegführt. */
        private fun addShadow(blob: BooleanArray, foreign: BooleanArray, w: Int, h: Int) {
            val around = grow(blob, w, h, w / 10)
            val beside = grow(blob, w, h, 4)
            fun solid(i: Int): Boolean {
                for (dy in -2..2) for (dx in -2..2) {
                    val x = i % w + dx
                    val y = i / w + dy
                    if (x in 0 until w && y in 0 until h && !foreign[y * w + x] && !blob[y * w + x]) return false
                }
                return true
            }
            val core = BooleanArray(w * h) { foreign[it] && !blob[it] && solid(it) }
            val seen = BooleanArray(w * h)
            for (start in 0 until w * h) {
                if (!core[start] || seen[start] || !beside[start]) continue
                val part = arrayListOf(start)
                seen[start] = true
                var k = 0
                while (k < part.size) {
                    val i = part[k++]
                    for (j in intArrayOf(i - 1, i + 1, i - w, i + w)) {
                        if (j !in 0 until w * h || abs(j % w - i % w) > 1 || seen[j] || !core[j]) continue
                        seen[j] = true
                        part += j
                    }
                }
                if (part.any { !around[it] }) continue
                val own = BooleanArray(w * h)
                part.forEach { own[it] = true }
                val whole = grow(own, w, h, 4)
                for (i in 0 until w * h) if (whole[i] && foreign[i]) blob[i] = true
            }
        }

        /** Nagel und Glanzlicht: was zu beiden Seiten und zur Blattmitte hin von Finger umgeben ist, gehört dazu. */
        private fun encloseNail(blob: BooleanArray, w: Int, h: Int) {
            val first = IntArray(4)
            for (i in 0 until w * h) if (blob[i]) {
                if (i % w < 2) first[PageFlattener.LEFT]++
                if (i % w >= w - 2) first[PageFlattener.RIGHT]++
                if (i / w < 2) first[PageFlattener.TOP]++
                if (i / w >= h - 2) first[PageFlattener.BOTTOM]++
            }
            val side = first.indices.maxBy { first[it] }
            val across = side == PageFlattener.TOP || side == PageFlattener.BOTTOM
            val lines = if (across) h else w
            val length = if (across) w else h
            fun index(line: Int, i: Int): Int {
                val l = if (side == PageFlattener.TOP || side == PageFlattener.LEFT) lines - 1 - line else line
                return if (across) l * w + i else i * w + l
            }
            // Von der Blattmitte zum Rand: innen liegende Lücken füllen
            val seen = BooleanArray(length)
            val was = blob.copyOf()
            for (line in 0 until lines) {
                var lo = -1
                var hi = -1
                for (i in 0 until length) if (was[index(line, i)]) { if (lo < 0) lo = i; hi = i; seen[i] = true }
                if (lo >= 0) for (i in lo..hi) if (seen[i]) blob[index(line, i)] = true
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
