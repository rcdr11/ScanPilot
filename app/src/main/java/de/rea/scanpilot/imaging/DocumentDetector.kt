package de.rea.scanpilot.imaging

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class Pt(val x: Float, val y: Float)

/** Dokumentecken, relativ zur Bildgröße (0..1), im Uhrzeigersinn ab oben links. */
data class Quad(val tl: Pt, val tr: Pt, val br: Pt, val bl: Pt) {
    val points get() = listOf(tl, tr, br, bl)

    fun maxDistance(other: Quad): Float =
        points.zip(other.points).maxOf { (a, b) -> hypot(a.x - b.x, a.y - b.y) }

    fun isFullFrame(): Boolean = points.zip(FULL.points).all { (a, b) -> abs(a.x - b.x) < 0.005f && abs(a.y - b.y) < 0.005f }

    /** Dasselbe Viereck in einem um [degrees] (±90, 180) im Uhrzeigersinn gedrehten Bild. */
    fun rotated(degrees: Int): Quad {
        val turn = ((degrees % 360) + 360) % 360
        val m: (Pt) -> Pt = when (turn) {
            90 -> { p -> Pt(1f - p.y, p.x) }
            180 -> { p -> Pt(1f - p.x, 1f - p.y) }
            270 -> { p -> Pt(p.y, 1f - p.x) }
            else -> return this
        }
        return when (turn) {
            90 -> Quad(m(bl), m(tl), m(tr), m(br))
            180 -> Quad(m(br), m(bl), m(tl), m(tr))
            else -> Quad(m(tr), m(br), m(bl), m(tl))
        }
    }

    fun with(index: Int, p: Pt): Quad = when (index) {
        0 -> copy(tl = p)
        1 -> copy(tr = p)
        2 -> copy(br = p)
        else -> copy(bl = p)
    }

    companion object {
        val FULL = Quad(Pt(0f, 0f), Pt(1f, 0f), Pt(1f, 1f), Pt(0f, 1f))
        val INSET = Quad(Pt(0.06f, 0.06f), Pt(0.94f, 0.06f), Pt(0.94f, 0.94f), Pt(0.06f, 0.94f))
    }
}

/**
 * Findet ein Dokument im Bild, ohne externe Bibliotheken:
 * Weichzeichnen → Otsu-Schwellwert → größte helle Fläche → konvexe Hülle → Viereck maximaler Fläche.
 * Läuft auf einer ~256 px kleinen Graustufenkopie und ist damit schnell genug für die Live-Vorschau.
 */
object DocumentDetector {
    private const val WORK = 256
    private const val MIN_CONTRAST = 40.0
    private const val MIN_EDGE = 60
    /** Halbe Breite des Kantensaums (Sobel + Dilatation) in Arbeitspixeln, entlang der Eckdiagonale. */
    private const val EDGE_BAND = 4f

    fun detect(bitmap: Bitmap): Quad? {
        val s = WORK.toFloat() / max(bitmap.width, bitmap.height)
        val w = max(8, (bitmap.width * s).roundToInt())
        val h = max(8, (bitmap.height * s).roundToInt())
        val small = Bitmap.createScaledBitmap(bitmap, w, h, true)
        val px = IntArray(w * h)
        small.getPixels(px, 0, w, 0, 0, w, h)
        if (small !== bitmap) small.recycle()
        val luma = IntArray(px.size) { i ->
            val c = px[i]
            (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
        }
        return detectLuma(luma, w, h)
    }

    /**
     * Kamera-Einzelbild (Y-Ebene): verkleinern und aufrecht drehen.
     * [rotation] ist die Drehung im Uhrzeigersinn, die das Bild aufrecht macht.
     */
    fun detectYPlane(buffer: ByteBuffer, rowStride: Int, width: Int, height: Int, rotation: Int): Quad? {
        val step = max(1, ceil(max(width, height) / WORK.toFloat()).toInt())
        val sw = width / step
        val sh = height / step
        val src = IntArray(sw * sh)
        for (y in 0 until sh) {
            val row = y * step * rowStride
            for (x in 0 until sw) src[y * sw + x] = buffer.get(row + x * step).toInt() and 0xFF
        }
        return when (rotation) {
            90 -> detectLuma(IntArray(sw * sh) { i -> val x = i % sh; val y = i / sh; src[(sh - 1 - x) * sw + y] }, sh, sw)
            180 -> detectLuma(IntArray(sw * sh) { i -> val x = i % sw; val y = i / sw; src[(sh - 1 - y) * sw + (sw - 1 - x)] }, sw, sh)
            270 -> detectLuma(IntArray(sw * sh) { i -> val x = i % sh; val y = i / sh; src[x * sw + (sw - 1 - y)] }, sh, sw)
            else -> detectLuma(src, sw, sh)
        }
    }

    fun detectLuma(input: IntArray, w: Int, h: Int): Quad? {
        val luma = blur(blur(input, w, h), w, h)
        // Zwei unabhängige Verfahren; das größere plausible Ergebnis gewinnt.
        val best = listOfNotNull(byBrightness(luma, w, h), byEdges(luma, w, h)).maxByOrNull { polygonArea(it) }
            ?: return null
        return order(best).let { q ->
            fun n(p: Pt) = Pt((p.x / (w - 1)).coerceIn(0f, 1f), (p.y / (h - 1)).coerceIn(0f, 1f))
            Quad(n(q[0]), n(q[1]), n(q[2]), n(q[3]))
        }
    }

    /** Helles Blatt auf dunklerem Grund: Otsu-Schwellwert, dann größte passende helle Fläche. */
    private fun byBrightness(luma: IntArray, w: Int, h: Int): List<Pt>? {
        val (threshold, contrast) = otsu(luma)
        // Ohne deutlichen Helligkeitsunterschied zwischen Blatt und Hintergrund gibt es nichts zu erkennen.
        if (contrast < MIN_CONTRAST) return null
        val mask = BooleanArray(luma.size) { luma[it] > threshold }
        return bestRegion(mask, w, h)
    }

    /**
     * Kantenbasiert und damit unempfindlich gegen Schatten auf dem Blatt: Alles, was vom Bildrand aus
     * erreichbar ist, ohne eine starke Kante zu überqueren, ist Hintergrund; die eingeschlossene Fläche ist das Blatt.
     */
    private fun byEdges(luma: IntArray, w: Int, h: Int): List<Pt>? {
        val mag = IntArray(luma.size)
        for (y in 1 until h - 1) for (x in 1 until w - 1) {
            val i = y * w + x
            val gx = luma[i - w + 1] + 2 * luma[i + 1] + luma[i + w + 1] - luma[i - w - 1] - 2 * luma[i - 1] - luma[i + w - 1]
            val gy = luma[i + w - 1] + 2 * luma[i + w] + luma[i + w + 1] - luma[i - w - 1] - 2 * luma[i - w] - luma[i - w + 1]
            mag[i] = abs(gx) + abs(gy)
        }
        val threshold = max(MIN_EDGE, mag.sorted()[(mag.size * 0.9).toInt()] / 2)
        val edge = BooleanArray(mag.size) { mag[it] >= threshold }
        // Kleine Lücken in der Blattkante schließen (Dilatation um 1 px).
        val thick = BooleanArray(edge.size) { i ->
            val x = i % w
            val y = i / w
            edge[i] || (x > 0 && edge[i - 1]) || (x < w - 1 && edge[i + 1]) || (y > 0 && edge[i - w]) || (y < h - 1 && edge[i + w])
        }
        val outside = reachableFromBorder(w, h) { !thick[it] }
        val enclosed = BooleanArray(thick.size) { !outside[it] && !thick[it] }
        val quad = bestRegion(enclosed, w, h) ?: return null
        // Die eingeschlossene Fläche endet innen am Kantensaum; um dessen halbe Breite nach außen schieben.
        val cx = quad.sumOf { it.x.toDouble() }.toFloat() / 4
        val cy = quad.sumOf { it.y.toDouble() }.toFloat() / 4
        return quad.map { p ->
            val dx = p.x - cx
            val dy = p.y - cy
            val len = hypot(dx, dy).coerceAtLeast(1f)
            Pt(
                (p.x + dx / len * EDGE_BAND).coerceIn(0f, w - 1f),
                (p.y + dy / len * EDGE_BAND).coerceIn(0f, h - 1f),
            )
        }
    }

    /** Größte Fläche der Maske, die als vollständig sichtbares Blatt durchgeht, als Viereck. */
    private fun bestRegion(mask: BooleanArray, w: Int, h: Int): List<Pt>? {
        val (labels, sizes) = components(mask, w, h)
        val total = w * h
        return sizes.indices
            .filter { sizes[it] >= total * 0.1f }
            .sortedByDescending { sizes[it] }
            .firstNotNullOfOrNull { label -> quadOf(labels, label, w, h) }
    }

    private fun quadOf(labels: IntArray, label: Int, w: Int, h: Int): List<Pt>? {
        val boundary = ArrayList<Pt>()
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x
            if (labels[i] != label) continue
            val edge = x == 0 || y == 0 || x == w - 1 || y == h - 1 ||
                labels[i - 1] != label || labels[i + 1] != label || labels[i - w] != label || labels[i + w] != label
            if (edge) boundary += Pt(x.toFloat(), y.toFloat())
        }
        val hull = convexHull(boundary)
        if (hull.size < 4) return null
        val quad = maxAreaQuad(hull) ?: return null
        if (polygonArea(quad) < w * h * 0.1f) return null
        // Ein Objekt, das an zwei Ecken vom Bildrand abgeschnitten wird, ist kein vollständig sichtbares Blatt.
        val margin = 1.5f
        val cornersOnBorder = quad.count { it.x <= margin || it.y <= margin || it.x >= w - 1 - margin || it.y >= h - 1 - margin }
        if (cornersOnBorder >= 2) return null
        if (!isPaperShaped(labels, label, quad, w, h)) return null
        return quad
    }

    private fun reachableFromBorder(w: Int, h: Int, passable: (Int) -> Boolean): BooleanArray {
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h)
        var top = 0
        fun push(i: Int) {
            if (!seen[i] && passable(i)) { seen[i] = true; stack[top++] = i }
        }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (top > 0) {
            val i = stack[--top]
            val x = i % w
            val y = i / w
            if (x > 0) push(i - 1)
            if (x < w - 1) push(i + 1)
            if (y > 0) push(i - w)
            if (y < h - 1) push(i + w)
        }
        return seen
    }

    /** Entzerrt den Bereich innerhalb von [quad] zu einem geraden Rechteck. */
    fun warp(src: Bitmap, quad: Quad, maxSide: Int = BitmapIO.MAX_SIDE): Bitmap {
        if (quad.isFullFrame()) return src.copy(Bitmap.Config.ARGB_8888, true)
        val p = quad.points.map { Pt(it.x * src.width, it.y * src.height) }
        var outW = max(dist(p[0], p[1]), dist(p[3], p[2]))
        var outH = max(dist(p[0], p[3]), dist(p[1], p[2]))
        val scale = min(1f, maxSide / max(outW, outH))
        outW *= scale
        outH *= scale
        val out = Bitmap.createBitmap(max(1, outW.roundToInt()), max(1, outH.roundToInt()), Bitmap.Config.ARGB_8888)
        val matrix = Matrix()
        matrix.setPolyToPoly(
            floatArrayOf(p[0].x, p[0].y, p[1].x, p[1].y, p[2].x, p[2].y, p[3].x, p[3].y), 0,
            floatArrayOf(0f, 0f, outW, 0f, outW, outH, 0f, outH), 0,
            4,
        )
        Canvas(out).apply {
            drawColor(Color.WHITE)
            drawBitmap(src, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
        return out
    }

    // ------------------------------------------------------------------ Hilfen

    /**
     * Ein Blatt füllt sein Viereck fast vollständig (Textzeilen sind Löcher und zählen mit)
     * und ragt kaum darüber hinaus. Unregelmäßige helle Flächen wie Fenster oder Wände fallen so heraus.
     */
    private fun isPaperShaped(labels: IntArray, label: Int, quad: List<Pt>, w: Int, h: Int): Boolean {
        // Alles, was vom Rand aus ohne Überqueren der Fläche erreichbar ist, liegt außerhalb.
        val outside = reachableFromBorder(w, h) { labels[it] != label }
        var filledInside = 0
        var filledOutside = 0
        var quadPixels = 0
        for (y in 0 until h) for (x in 0 until w) {
            val inQuad = insideConvex(quad, x + 0.5f, y + 0.5f)
            val filled = !outside[y * w + x]
            if (inQuad) quadPixels++
            if (filled) { if (inQuad) filledInside++ else filledOutside++ }
        }
        if (quadPixels == 0) return false
        val coverage = filledInside.toFloat() / quadPixels
        val overflow = filledOutside.toFloat() / (filledInside + filledOutside)
        return coverage >= 0.9f && overflow <= 0.08f
    }

    private fun insideConvex(q: List<Pt>, x: Float, y: Float): Boolean {
        var sign = 0
        for (k in 0..3) {
            val a = q[k]
            val b = q[(k + 1) % 4]
            val c = (b.x - a.x) * (y - a.y) - (b.y - a.y) * (x - a.x)
            val s = if (c > 0) 1 else if (c < 0) -1 else 0
            if (s != 0) {
                if (sign == 0) sign = s else if (s != sign) return false
            }
        }
        return true
    }

    private fun blur(src: IntArray, w: Int, h: Int): IntArray {
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (d in -2..2) s += src[y * w + (x + d).coerceIn(0, w - 1)]
            tmp[y * w + x] = s / 5
        }
        for (y in 0 until h) for (x in 0 until w) {
            var s = 0
            for (d in -2..2) s += tmp[(y + d).coerceIn(0, h - 1) * w + x]
            out[y * w + x] = s / 5
        }
        return out
    }

    /** Liefert Schwellwert und Abstand der beiden Klassenmittelwerte (Kontrast). */
    private fun otsu(luma: IntArray): Pair<Int, Double> {
        val hist = IntArray(256)
        luma.forEach { hist[it]++ }
        val total = luma.size
        var sum = 0.0
        for (i in 0..255) sum += i * hist[i].toDouble()
        var sumB = 0.0
        var wB = 0
        var best = 0.0
        var threshold = 128
        var contrast = 0.0
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) { best = between; threshold = t; contrast = mF - mB }
        }
        return threshold to contrast
    }

    /** 4-Nachbarschaft; liefert Label je Pixel (-1 = Hintergrund) und Flächen je Label. */
    private fun components(mask: BooleanArray, w: Int, h: Int): Pair<IntArray, IntArray> {
        val labels = IntArray(mask.size) { -1 }
        val sizes = ArrayList<Int>()
        val stack = IntArray(mask.size)
        for (start in mask.indices) {
            if (!mask[start] || labels[start] != -1) continue
            val label = sizes.size
            var top = 0
            var size = 0
            stack[top++] = start
            labels[start] = label
            while (top > 0) {
                val i = stack[--top]
                size++
                val x = i % w
                val y = i / w
                if (x > 0 && mask[i - 1] && labels[i - 1] == -1) { labels[i - 1] = label; stack[top++] = i - 1 }
                if (x < w - 1 && mask[i + 1] && labels[i + 1] == -1) { labels[i + 1] = label; stack[top++] = i + 1 }
                if (y > 0 && mask[i - w] && labels[i - w] == -1) { labels[i - w] = label; stack[top++] = i - w }
                if (y < h - 1 && mask[i + w] && labels[i + w] == -1) { labels[i + w] = label; stack[top++] = i + w }
            }
            sizes += size
        }
        return labels to sizes.toIntArray()
    }

    private fun cross(o: Pt, a: Pt, b: Pt) = (a.x - o.x) * (b.y - o.y) - (a.y - o.y) * (b.x - o.x)

    /** Andrew's Monotone Chain. */
    private fun convexHull(points: List<Pt>): List<Pt> {
        val pts = points.distinct().sortedWith(compareBy({ it.x }, { it.y }))
        if (pts.size < 3) return pts
        val lower = ArrayList<Pt>()
        for (p in pts) {
            while (lower.size >= 2 && cross(lower[lower.size - 2], lower.last(), p) <= 0) lower.removeAt(lower.size - 1)
            lower += p
        }
        val upper = ArrayList<Pt>()
        for (p in pts.asReversed()) {
            while (upper.size >= 2 && cross(upper[upper.size - 2], upper.last(), p) <= 0) upper.removeAt(upper.size - 1)
            upper += p
        }
        return lower.dropLast(1) + upper.dropLast(1)
    }

    /** Viereck größter Fläche aus Hüllpunkten: Start an den Extrempunkten, dann lokal verbessern. */
    private fun maxAreaQuad(hull: List<Pt>): List<Pt>? {
        val start = listOf(
            hull.minBy { it.x + it.y }, hull.maxBy { it.x - it.y },
            hull.maxBy { it.x + it.y }, hull.minBy { it.x - it.y },
        )
        if (start.distinct().size < 4) return null
        val quad = start.toMutableList()
        var area = polygonArea(quad)
        repeat(8) {
            var improved = false
            for (k in 0..3) for (p in hull) {
                val old = quad[k]
                quad[k] = p
                val a = polygonArea(quad)
                if (a > area + 0.5f && isConvex(quad)) { area = a; improved = true } else quad[k] = old
            }
            if (!improved) return quad
        }
        return quad
    }

    private fun polygonArea(p: List<Pt>): Float {
        var s = 0f
        for (i in p.indices) {
            val a = p[i]
            val b = p[(i + 1) % p.size]
            s += a.x * b.y - b.x * a.y
        }
        return abs(s) / 2f
    }

    private fun isConvex(p: List<Pt>): Boolean {
        val signs = p.indices.map { cross(p[it], p[(it + 1) % 4], p[(it + 2) % 4]) }
        return signs.all { it > 0 } || signs.all { it < 0 }
    }

    /** Ecken als oben links, oben rechts, unten rechts, unten links sortieren. */
    private fun order(p: List<Pt>): List<Pt> {
        val cx = p.sumOf { it.x.toDouble() } / 4
        val cy = p.sumOf { it.y.toDouble() } / 4
        val sorted = p.sortedBy { kotlin.math.atan2(it.y - cy, it.x - cx) } // im Uhrzeigersinn (y nach unten)
        val first = sorted.indices.minBy { sorted[it].x + sorted[it].y }
        return List(4) { sorted[(first + it) % 4] }
    }

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)
}
