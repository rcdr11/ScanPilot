package de.rea.scanpilot.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Trennt Licht und Druck: Helligkeit, die sich weich ändert, ist Beleuchtung (Schatten, Lichtkegel, Farbstich) und wird
 * ausgeglichen. Flächen mit scharfem Rand sind gedruckt (Balken, Tabellenzeilen, Umschläge, Bilder) und behalten ihre
 * Farbe. Helle Schrift auf farbigem Grund verrät, dass das Papier selbst nicht weiß ist.
 */
internal object Illumination {
    /** Ab diesem Helligkeits- oder Farbsprung über [NEAR] Felder zu beiden Seiten beginnt eine gedruckte Fläche. */
    private const val EDGE = 0.048f
    private const val NEAR = 2
    /** Nimmt die Änderung bis hierher noch deutlich zu, ist es der weiche Rand eines Schattens. */
    private const val FAR = 11
    private const val EDGE_LABEL = -2
    private const val GAP = 3
    /** So weit reicht eine schwache Kante höchstens über das Ende einer klaren hinaus. */
    private const val HANG = 16
    /** So viel heller als der Grund ist weiße Schrift auf farbigem Papier mindestens. */
    private const val BRIGHTER = 1.12f

    /** [px]: ausgeglichene Seite, Papier bei 255. [ground]: Helligkeit des Grundes ohne Schrift (0..1) auf [gw]×[gh] Feldern. */
    class Even(val px: IntArray, val ground: FloatArray, val gw: Int, val gh: Int)

    fun normalize(src: Raster): Even {
        val w = src.w
        val h = src.h
        // Lange, schmale Bons nicht in voller Auflösung schätzen
        val f = max(1, max(min(w, h) / 420f, max(w, h) / 1300f).roundToInt())
        val sw = max(4, w / f)
        val sh = max(4, h / f)
        val small = src.resizeArea(sw, sh)
        val ground = ground(small, max(3, min(sw, sh) / 60))
        val paper = paperArea(ground, sw, sh)
        val light = spreadLight(ground, paper, sw, sh)
        whitePoint(small, ground, paper, light)

        val out = IntArray(w * h)
        forRows(h) { y ->
            val gy = ((y + 0.5f) * sh / h - 0.5f).coerceIn(0f, sh - 1f)
            val y0 = min(sh - 2, gy.toInt())
            val fy = gy - y0
            for (x in 0 until w) {
                val gx = ((x + 0.5f) * sw / w - 0.5f).coerceIn(0f, sw - 1f)
                val x0 = min(sw - 2, gx.toInt())
                val fx = gx - x0
                val k = y0 * sw + x0
                val c = src.px[y * w + x]
                var value = 0xFF
                for (p in 0..2) {
                    val l = light[p]
                    val white = (l[k] * (1 - fx) + l[k + 1] * fx) * (1 - fy) + (l[k + sw] * (1 - fx) + l[k + sw + 1] * fx) * fy
                    val v = (c shr (16 - 8 * p)) and 0xFF
                    value = (value shl 8) or min(255, (v * 255 / max(12f, white)).toInt())
                }
                out[y * w + x] = value
            }
        }
        clearRims(out, w, h)
        val level = FloatArray(sw * sh) { i -> min(1f, luma(ground, i) / max(12f, luma(light, i))) }
        return Even(out, level, sw, sh)
    }

    private fun luma(p: List<FloatArray>, i: Int) = p[0][i] * 0.299f + p[1][i] * 0.587f + p[2][i] * 0.114f

    /**
     * Farbe des Grundes ohne Schrift: in jedem Fenster die Farbe um das 65. Perzentil der Helligkeit. Anders als ein
     * Maximum übergeht das auch helle Schrift auf farbigem Grund, und Flächenkanten bleiben scharf.
     */
    private fun ground(img: Raster, r: Int): List<FloatArray> {
        val w = img.w
        val h = img.h
        val lum = IntArray(w * h) { Raster.luma(img.px[it]) }
        val out = List(3) { FloatArray(w * h) }
        forRows(h) { y ->
            val n = IntArray(256)
            val sum = Array(3) { IntArray(256) }
            val y0 = max(0, y - r)
            val y1 = min(h - 1, y + r)
            var count = 0
            fun column(x: Int, sign: Int) {
                if (x < 0 || x >= w) return
                for (yy in y0..y1) {
                    val i = yy * w + x
                    val v = lum[i]
                    val c = img.px[i]
                    n[v] += sign
                    sum[0][v] += sign * Raster.red(c); sum[1][v] += sign * Raster.green(c); sum[2][v] += sign * Raster.blue(c)
                }
                count += sign * (y1 - y0 + 1)
            }
            for (x in 0 until r) column(x, 1)
            for (x in 0 until w) {
                column(x + r, 1)
                column(x - r - 1, -1)
                var seen = 0
                var v = 0
                while (v < 255 && seen + n[v] < count * 0.65f) { seen += n[v]; v++ }
                var m = 0
                var a = 0; var b = 0; var c = 0
                for (k in max(0, v - 3)..min(255, v + 3)) { m += n[k]; a += sum[0][k]; b += sum[1][k]; c += sum[2][k] }
                val i = y * w + x
                out[0][i] = a.toFloat() / m; out[1][i] = b.toFloat() / m; out[2][i] = c.toFloat() / m
            }
        }
        return out
    }

    /** Größte helle Fläche, in der sich die Farbe nirgends sprunghaft ändert, samt gleichartiger Flächen daneben. */
    private fun paperArea(g: List<FloatArray>, w: Int, h: Int): BooleanArray {
        fun step(i: Int, j: Int): Float {
            var s = 0f
            for (p in g) s = max(s, abs(p[i] - p[j]) / max(20f, max(p[i], p[j])))
            return s
        }
        // Flächenkanten sind nie ganz scharf; über ein paar Felder gemessen bleiben sie trotzdem lückenlos.
        fun sharp(i: Int, pos: Int, size: Int, stride: Int): Boolean {
            fun at(d: Int) = i + ((pos + d).coerceIn(0, size - 1) - pos) * stride
            val near = step(at(-NEAR), at(NEAR))
            return near > EDGE && near > 0.5f * step(at(-FAR), at(FAR))
        }
        val edge = BooleanArray(w * h) { i -> sharp(i, i % w, w, 1) || sharp(i, i / w, h, w) }
        // Schrift, die eine Kante kreuzt, schwächt sie ab: schwächere Stellen zählen mit, wenn sie an einer klaren hängen.
        fun weak(i: Int): Boolean {
            val x = i % w
            val y = i / w
            return step(y * w + max(0, x - NEAR), y * w + min(w - 1, x + NEAR)) > EDGE * 0.45f ||
                step(max(0, y - NEAR) * w + x, min(h - 1, y + NEAR) * w + x) > EDGE * 0.45f
        }
        repeat(HANG) {
            val was = edge.copyOf()
            for (y in 1 until h - 1) for (x in 1 until w - 1) {
                val i = y * w + x
                if (!was[i] && (was[i - 1] || was[i + 1] || was[i - w] || was[i + w]) && weak(i)) edge[i] = true
            }
        }
        // Die Kanten verdicken, damit eine Fläche nicht durch eine winzige Lücke im Rand mit dem Papier verschmilzt.
        val thick = PageFlattener.blur(IntArray(w * h) { if (edge[it]) 1000 else 0 }, w, h, GAP)
        val label = IntArray(w * h) { if (thick[it] > 0) EDGE_LABEL else -1 }
        val sizes = ArrayList<Int>()
        val colors = ArrayList<DoubleArray>()
        val filled = ArrayList<Float>()
        val stripe = ArrayList<Boolean>()
        val stack = IntArray(w * h)
        for (start in 0 until w * h) {
            if (label[start] != -1) continue
            val id = sizes.size
            val color = DoubleArray(3)
            var top = 0
            var n = 0
            var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
            stack[top++] = start
            label[start] = id
            while (top > 0) {
                val i = stack[--top]
                n++
                for (p in 0..2) color[p] += g[p][i].toDouble()
                val x = i % w
                val y = i / w
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                if (x > 0 && label[i - 1] == -1) { label[i - 1] = id; stack[top++] = i - 1 }
                if (x < w - 1 && label[i + 1] == -1) { label[i + 1] = id; stack[top++] = i + 1 }
                if (y > 0 && label[i - w] == -1) { label[i - w] = id; stack[top++] = i - w }
                if (y < h - 1 && label[i + w] == -1) { label[i + w] = id; stack[top++] = i + w }
            }
            sizes += n
            colors += DoubleArray(3) { color[it] / n }
            // Tabellenzeilen sind lange Streifen im Blatt; Knicke laufen schräg oder bis an den Rand.
            val bw = x1 - x0 + 1
            val bh = y1 - y0 + 1
            val inset = GAP * 3
            stripe += (bw > 4 * bh && x0 > inset && x1 < w - inset) || (bh > 4 * bw && y0 > inset && y1 < h - inset)
            filled += n.toFloat() / ((x1 - x0 + 1) * (y1 - y0 + 1))
        }
        if (sizes.isEmpty()) return BooleanArray(w * h) { true }
        fun bright(c: DoubleArray) = c[0] * 0.299 + c[1] * 0.587 + c[2] * 0.114
        val main = sizes.indices.maxBy { sizes[it] * bright(colors[it]).let { b -> b * b * b } }
        val paper = BooleanArray(sizes.size) { it == main }
        val far = 2 * (GAP + NEAR) + 2
        // Von der Hauptfläche aus weiter: Hinter einem Knick geht das Papier oft in anderem Licht weiter.
        for (pass in 1..4) {
            // Helligkeit beiderseits der Grenze zum Papier: Ein Knick dunkelt das Papier daneben mit ab, Druck nicht.
            val own = DoubleArray(sizes.size)
            val beside = DoubleArray(sizes.size)
            for (i in label.indices) {
                val id = label[i]
                if (id < 0 || paper[id]) continue
                val x = i % w
                val y = i / w
                // Breite Knicke: weiter draußen nach dem Papier suchen, aber nur bis zur nächsten Fläche.
                fun look(room: Int, stride: Int) {
                    for (k in 1..3) {
                        if (far * k > room) return
                        val j = i + far * k * stride
                        if (label[j] < 0) continue
                        if (paper[label[j]]) { own[id] += luma(g, i).toDouble(); beside[id] += luma(g, j).toDouble() }
                        return
                    }
                }
                look(x, -1)
                look(w - 1 - x, 1)
                look(y, -w)
                look(h - 1 - y, w)
            }
            var changed = false
            for (id in sizes.indices) {
                if (paper[id]) continue
                val r = DoubleArray(3) { colors[id][it] / max(1.0, colors[main][it]) }
                val lo = r.min()
                val tint = (r.max() - lo) / r.max()
                val level = if (beside[id] > 0) own[id] / beside[id] else 0.0
                paper[id] = when {
                    tint < 0.1 && lo > 0.5 && level > 0.97 -> true
                    // Die andere Buchseite liegt oft in anderem Licht.
                    sizes[id] > w * h * 0.12 -> lo > 0.65 && (tint < 0.035 || (tint < 0.1 && level > 0.93))
                    // Gedruckte Flächen sind meist Rechtecke, Knickschatten haben unregelmäßige Formen.
                    else -> !stripe[id] && filled[id] < 0.5f && tint < 0.15 && lo > 0.6
                }
                changed = changed || paper[id]
            }
            if (!changed) break
        }
        // Die verdickten Kanten wieder der Fläche daneben zuschlagen, nur die Kante selbst bleibt offen.
        val out = BooleanArray(w * h) { label[it] >= 0 && paper[label[it]] }
        repeat(GAP) {
            val was = out.copyOf()
            for (i in out.indices) {
                if (was[i] || edge[i] || label[i] != EDGE_LABEL) continue
                val x = i % w
                val y = i / w
                out[i] = (x > 0 && was[i - 1]) || (x < w - 1 && was[i + 1]) || (y > 0 && was[i - w]) || (y < h - 1 && was[i + w])
            }
        }
        return out
    }

    /** Licht dort, wo Papier zu sehen ist, und dazwischen glatt ergänzt (grob nach fein, damit es schnell geht). */
    private fun spreadLight(g: List<FloatArray>, paper: BooleanArray, w: Int, h: Int): List<FloatArray> {
        val known = FloatArray(w * h) { if (paper[it]) 1f else 0f }
        return g.map { p -> fill(FloatArray(w * h) { p[it] * known[it] }, known, w, h) }
    }

    private fun fill(sum: FloatArray, weight: FloatArray, w: Int, h: Int): FloatArray {
        if (w <= 2 || h <= 2 || weight.all { it > 0f }) {
            val mean = sum.sum() / max(1e-6f, weight.sum())
            return FloatArray(sum.size) { if (weight[it] > 0f) sum[it] / weight[it] else mean }
        }
        val cw = (w + 1) / 2
        val ch = (h + 1) / 2
        val cs = FloatArray(cw * ch)
        val cn = FloatArray(cw * ch)
        for (y in 0 until h) for (x in 0 until w) {
            val k = y / 2 * cw + x / 2
            cs[k] += sum[y * w + x]; cn[k] += weight[y * w + x]
        }
        // Volle Felder zählen nicht stärker als halbe, sonst zieht eine Seite das Loch zu sich.
        for (k in cs.indices) if (cn[k] > 1f) { cs[k] /= cn[k]; cn[k] = 1f }
        val coarse = fill(cs, cn, cw, ch)
        val out = FloatArray(w * h) { i ->
            if (weight[i] > 0f) sum[i] / weight[i] else {
                val x = ((i % w) / 2f - 0.25f).coerceIn(0f, cw - 1f)
                val y = ((i / w) / 2f - 0.25f).coerceIn(0f, ch - 1f)
                val x0 = min(cw - 2, x.toInt()).coerceAtLeast(0)
                val y0 = min(ch - 2, y.toInt()).coerceAtLeast(0)
                val x1 = min(cw - 1, x0 + 1)
                val y1 = min(ch - 1, y0 + 1)
                val fx = x - x0
                val fy = y - y0
                (coarse[y0 * cw + x0] * (1 - fx) + coarse[y0 * cw + x1] * fx) * (1 - fy) + (coarse[y1 * cw + x0] * (1 - fx) + coarse[y1 * cw + x1] * fx) * fy
            }
        }
        repeat(6) {
            for (i in out.indices) {
                if (weight[i] > 0f) continue
                val x = i % w
                val y = i / w
                out[i] = (out[if (x > 0) i - 1 else i] + out[if (x < w - 1) i + 1 else i] + out[if (y > 0) i - w else i] + out[if (y < h - 1) i + w else i]) / 4
            }
        }
        return out
    }

    /** Legt fest, was weiß ist, wenn das Papier es selbst nicht ist, und hebt [light] entsprechend an. */
    private fun whitePoint(img: Raster, g: List<FloatArray>, paper: BooleanArray, light: List<FloatArray>) {
        val area = paper.count { it }.coerceAtLeast(1)
        val bright = ArrayList<FloatArray>()
        for (i in img.px.indices) {
            // Am Blattrand kann die hellere Unterlage hereinragen.
            val x = i % img.w
            val y = i / img.w
            if (x < img.w / 25 || x >= img.w - img.w / 25 || y < img.h / 25 || y >= img.h - img.h / 25) continue
            // Nicht in dunklen Balken: Dort ist auch weiße Schrift nur so hell wie das Papier.
            val l = luma(light, i)
            if (luma(g, i) < l * 0.85f || Raster.luma(img.px[i]) < max(l, luma(g, i)) * BRIGHTER) continue
            val c = img.px[i]
            bright += floatArrayOf(Raster.red(c) / max(1f, light[0][i]), Raster.green(c) / max(1f, light[1][i]), Raster.blue(c) / max(1f, light[2][i]))
        }
        if (bright.size > area * 0.0005f) {
            // Die hellsten Stellen der Schrift; ihre Ränder sind mit dem Grund vermischt.
            val top = bright.sortedByDescending { it[0] * 0.3f + it[1] * 0.59f + it[2] * 0.11f }.take(max(1, bright.size / 4))
            for (p in 0..2) {
                val gain = top.map { it[p] }.sorted()[top.size / 2].coerceIn(1f, 2f)
                for (i in light[p].indices) light[p][i] *= gain
            }
            return
        }
        // Kräftig farbiges Papier ist keine Folge des Lichts: dann nur die Helligkeit ausgleichen.
        val mean = FloatArray(3) { p -> var s = 0f; for (i in paper.indices) if (paper[i]) s += g[p][i]; s / area }
        val hi = mean.max()
        val keep = (((hi - mean.min()) / max(1f, hi) - 0.36f) / 0.14f).coerceIn(0f, 1f)
        if (keep > 0f) for (i in light[0].indices) {
            val m = max(light[0][i], max(light[1][i], light[2][i]))
            for (p in light) p[i] += (m - p[i]) * keep
        }
    }

    /**
     * Schmale Streifen am Bildrand weiß machen: Reste von Unterlage, Buchblock oder Einband, die beim Aufhellen sichtbar
     * werden. Nur Flecken, die den Rand berühren, in einem schmalen Saum bleiben und deutlich länger als tief sind;
     * randabfallende Bilder und angeschnittene Schrift bleiben stehen.
     */
    fun clearRims(px: IntArray, w: Int, h: Int) {
        val limit = max(6, (min(w, h) * 0.035f).toInt())
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        fun tinted(i: Int) = min((px[i] shr 16) and 0xFF, min((px[i] shr 8) and 0xFF, px[i] and 0xFF)) < 238
        fun depth(x: Int, y: Int) = min(min(x, w - 1 - x), min(y, h - 1 - y))
        val near = max(1, limit / 8)
        for (start in 0 until w * h) {
            if (seen[start] || depth(start % w, start / w) > near || !tinted(start)) continue
            var top = 0
            var n = 0
            var deepest = 0
            var x0 = w; var x1 = 0; var y0 = h; var y1 = 0
            seen[start] = true
            stack[n++] = start
            while (top < n) {
                val i = stack[top++]
                val x = i % w
                val y = i / w
                deepest = max(deepest, depth(x, y))
                x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y)
                if (deepest > limit) break
                for (dy in -1..1) for (dx in -1..1) {
                    val nx = x + dx
                    val ny = y + dy
                    if (nx < 0 || ny < 0 || nx >= w || ny >= h) continue
                    val k = ny * w + nx
                    if (!seen[k] && tinted(k)) { seen[k] = true; stack[n++] = k }
                }
            }
            if (deepest > limit || max(x1 - x0, y1 - y0) < 3 * (deepest + 1)) continue
            for (k in 0 until n) px[stack[k]] = 0xFFFFFFFF.toInt()
        }
    }
}
