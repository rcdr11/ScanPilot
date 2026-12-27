package de.rea.scanpilot.imaging

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Gleicht ungleichmäßiges Licht aus: schätzt je Farbkanal, wie hell das leere Papier an jeder Stelle ist, und teilt das
 * Bild dadurch. Schatten, Lichtkegel und Farbstiche verschwinden, Schrift und Farben bleiben.
 */
internal object Illumination {

    fun normalize(src: Raster): IntArray {
        val w = src.w
        val h = src.h
        // Lange, schmale Bons nicht in voller Auflösung schätzen
        val f = max(1, max(min(w, h) / 420f, max(w, h) / 1300f).roundToInt())
        val sw = max(4, w / f)
        val sh = max(4, h / f)
        val small = src.resizeArea(sw, sh)
        val planes = listOf(16, 8, 0).map { s -> IntArray(sw * sh) { (small.px[it] shr s) and 0xFF } }
        val size = min(sw, sh)
        // Grobe Schätzung: Schließen entfernt Schrift und Linien, ohne helles Papier in den Schatten zu ziehen.
        val coarse = planes.map { smooth(close(it, sw, sh, max(3, size / 50)), sw, sh, max(1, size / 160)) }
        // Feine Schätzung: folgt auch Knickschatten und harten Schattenkanten.
        val fine = planes.map { smooth(close(it, sw, sh, max(2, size / 170)), sw, sh, 1) }
        val floor = coarse.map { p -> p.sorted()[p.size * 3 / 4] * 0.3f }
        val light = List(3) { FloatArray(sw * sh) }
        for (i in 0 until sw * sh) {
            val r = FloatArray(3) { c -> fine[c][i] / max(1f, coarse[c][i]) }
            // Flächige, farblose, mäßige Abdunklung ist Schatten. Sehr Dunkles ist Druck, Buntes ist Farbe.
            val dark = min(r[0], min(r[1], r[2]))
            val tint = max(r[0], max(r[1], r[2])) - dark
            val shade = ((dark - 0.5f) / 0.12f).coerceIn(0f, 1f) * ((0.2f - tint) / 0.08f).coerceIn(0f, 1f)
            for (c in 0..2) light[c][i] = max(floor[c], coarse[c][i] * (1 - shade) + fine[c][i] * shade)
        }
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
                    val paper = (l[k] * (1 - fx) + l[k + 1] * fx) * (1 - fy) + (l[k + sw] * (1 - fx) + l[k + sw + 1] * fx) * fy
                    val v = (c shr (16 - 8 * p)) and 0xFF
                    value = (value shl 8) or min(255, (v * 255 / max(12f, paper)).toInt())
                }
                out[y * w + x] = value
            }
        }
        clearRims(out, w, h)
        return out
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

    /** Erst Maximum-, dann Minimumfilter mit Radius [r]. */
    private fun close(src: IntArray, w: Int, h: Int, r: Int) = extreme(extreme(src, w, h, r, true), w, h, r, false)

    /** Gleitendes Maximum oder Minimum; der Aufwand hängt nicht vom Radius ab (van Herk). */
    private fun extreme(src: IntArray, w: Int, h: Int, r: Int, largest: Boolean): IntArray {
        val sign = if (largest) 1 else -1
        val size = 2 * r + 1
        fun line(n: Int, get: (Int) -> Int, set: (Int, Int) -> Unit) {
            // Blockweise laufende Maxima von links und von rechts; das Fenster ist das Maximum zweier Werte.
            val len = (n + 2 * r + size - 1) / size * size
            val a = IntArray(len) { val k = it - r; if (k in 0 until n) sign * get(k) else Int.MIN_VALUE }
            val b = a.copyOf()
            for (k in 1 until len) if (k % size != 0) a[k] = max(a[k], a[k - 1])
            for (k in len - 2 downTo 0) if (k % size != size - 1) b[k] = max(b[k], b[k + 1])
            for (k in 0 until n) set(k, sign * max(b[k], a[k + size - 1]))
        }
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        forRows(h) { y -> line(w, { src[y * w + it] }) { x, v -> tmp[y * w + x] = v } }
        forRows(w) { x -> line(h, { tmp[it * w + x] }) { y, v -> out[y * w + x] = v } }
        return out
    }

    private fun smooth(src: IntArray, w: Int, h: Int, r: Int): FloatArray {
        val b = PageFlattener.blur(src, w, h, r)
        return FloatArray(b.size) { b[it].toFloat() }
    }
}
