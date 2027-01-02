package de.rea.scanpilot.imaging

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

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
    const val WORK = 256
    /** Auflösung, in der die gefundenen Ecken nachgezogen werden. */
    private const val FINE = 1000
    private const val MIN_CONTRAST = 40.0
    private const val MIN_EDGE = 60
    private val THRESHOLD_FACTORS = listOf(1f, 0.6f, 0.8f, 1.2f)
    /** Halbe Breite des Kantensaums (Sobel + Dilatation) in Arbeitspixeln, entlang der Eckdiagonale. */
    private const val EDGE_BAND = 4f

    fun detect(bitmap: Bitmap): Quad? = detect(Raster(bitmap))

    fun detect(image: Raster): Quad? {
        val small = image.shrink(WORK)
        val w = small.w
        val h = small.h
        val luma = smooth(IntArray(w * h) { Raster.luma(small.px[it]) }, w, h)
        val white = smooth(IntArray(w * h) { Raster.whiteness(small.px[it]) }, w, h)
        val planes = listOf(luma, white)
        val first = best(candidates(planes, w, h), planes, w, h)
        // Mit den Farben des ersten Treffers (sonst: der Bildmitte) nachlernen, was Blatt und was Unterlage ist.
        val seed = first ?: Quad.INSET.points.map { Pt((0.25f + it.x * 0.5f) * w, (0.25f + it.y * 0.5f) * h) }
        val learned = byColor(small, seed)
            .filter { q -> planes.maxOf { edgeSupport(q, it, w, h) } > 0.4f }
        val found = best(listOfNotNull(first) + learned, planes, w, h) ?: return null
        return PageFlattener.refine(image.shrink(FINE), normalized(refine(order(found), planes, purity(small), w, h), w, h))
    }

    /** Nur nach Helligkeit, für Graustufenbilder. */
    fun detectLuma(input: IntArray, w: Int, h: Int): Quad? {
        val planes = listOf(smooth(input, w, h))
        return best(candidates(planes, w, h), planes, w, h)?.let { normalized(it, w, h) }
    }

    private fun smooth(plane: IntArray, w: Int, h: Int) = blur(blur(plane, w, h), w, h)

    private fun candidates(planes: List<IntArray>, w: Int, h: Int): List<List<Pt>> =
        planes.flatMap { byBrightness(it, w, h) + listOfNotNull(byEdges(it, w, h)) }

    /** Unter allen plausiblen Vierecken gewinnt das, dessen Seiten am besten auf echten Blattkanten liegen. */
    private fun best(quads: List<List<Pt>>, planes: List<IntArray>, w: Int, h: Int): List<Pt>? =
        quads.maxByOrNull { score(it, planes, w, h) }

    private fun score(q: List<Pt>, planes: List<IntArray>, w: Int, h: Int): Float =
        planes.maxOf { edgeSupport(q, it, w, h) }.let { it * it } * sqrt(polygonArea(q))

    /**
     * Ein Knick, ein Schatten oder ein Strichcode kann wie das Blattende aussehen. Deshalb jede Seite probeweise nach
     * außen schieben und behalten, was besser auf einer Kante liegt; danach die Ecken einzeln nachziehen.
     */
    private fun refine(start: List<Pt>, planes: List<IntArray>, purity: IntArray, w: Int, h: Int): List<Pt> {
        var quad = start
        var top = score(quad, planes, w, h)
        fun consider(q: List<Pt>) {
            if (q.any { it.x < 0 || it.y < 0 || it.x > w - 1 || it.y > h - 1 } || !isConvex(q)) return
            val s = score(q, planes, w, h)
            if (s > top * 1.002f) { top = s; quad = q }
        }
        repeat(2) {
            for (side in 0..3) {
                val base = quad
                val a = side
                val b = (side + 1) % 4
                val a0 = base[(side + 3) % 4]
                val b0 = base[(side + 2) % 4]
                val len = max(1f, (dist(base[a], a0) + dist(base[b], b0)) / 2)
                val reach = (max(w, h) * 0.6f).toInt()
                for (d in 1..reach) {
                    val f = 1 + d / len
                    consider(base.mapIndexed { k, p ->
                        when (k) {
                            a -> Pt(a0.x + (p.x - a0.x) * f, a0.y + (p.y - a0.y) * f)
                            b -> Pt(b0.x + (p.x - b0.x) * f, b0.y + (p.y - b0.y) * f)
                            else -> p
                        }
                    })
                }
            }
            for (step in listOf(4f, 2f)) for (k in 0..3) for (dx in -2..2) for (dy in -2..2) {
                val p = quad[k]
                consider(quad.toMutableList().also { it[k] = Pt(p.x + dx * step, p.y + dy * step) })
            }
        }
        quad = extendIntoShadow(quad, planes, purity, w, h)
        // Feinschliff: jetzt zählt nur noch, wo der Helligkeitssprung am größten ist, nicht mehr die Fläche.
        fun sharp(q: List<Pt>) = planes.maxOf { edgeSupport(q, it, w, h, band = 2.5f, full = 140f) }
        top = sharp(quad)
        fun sharpen(q: List<Pt>) {
            if (q.any { it.x < 0 || it.y < 0 || it.x > w - 1 || it.y > h - 1 } || !isConvex(q)) return
            val s = sharp(q)
            if (s > top) { top = s; quad = q }
        }
        repeat(2) {
            for (side in 0..3) {
                val base = quad
                val a = base[side]
                val b = base[(side + 1) % 4]
                val len = dist(a, b).coerceAtLeast(1f)
                for (d in -6..6) {
                    val nx = -(b.y - a.y) / len * d
                    val ny = (b.x - a.x) / len * d
                    sharpen(base.mapIndexed { k, p -> if (k == side || k == (side + 1) % 4) Pt(p.x + nx, p.y + ny) else p })
                }
            }
            for (k in 0..3) for (dx in -2..2) for (dy in -2..2) {
                val p = quad[k]
                sharpen(quad.toMutableList().also { it[k] = Pt(p.x + dx, p.y + dy) })
            }
        }
        return quad
    }

    /**
     * Fehlender Warmstich unabhängig von der Helligkeit (0..255). Papier im Schatten bleibt farblos oder wird bläulich,
     * Holz und Haut bleiben auch im Schatten warm. Ein Blaustich zählt deshalb nicht als Farbe.
     */
    private fun purity(img: Raster): IntArray {
        val p = IntArray(img.px.size) {
            val c = img.px[it]
            val warm = max(Raster.red(c), Raster.green(c))
            (255 - (warm - Raster.blue(c)) * 510 / max(warm, 40)).coerceIn(0, 255)
        }
        return blur(p, img.w, img.h)
    }

    /** Endet das Viereck an einer Schattenkante, liegt dahinter weiter Papier. Dann bis zur echten Blattkante erweitern. */
    private fun extendIntoShadow(start: List<Pt>, planes: List<IntArray>, purity: IntArray, w: Int, h: Int): List<Pt> {
        val inside = ArrayList<Int>()
        val outside = ArrayList<Int>()
        for (y in 0 until h step 2) for (x in 0 until w step 2) {
            (if (insideConvex(start, x + 0.5f, y + 0.5f)) inside else outside) += purity[y * w + x]
        }
        if (inside.isEmpty() || outside.isEmpty()) return start
        val paper = inside.sorted()[inside.size / 2]
        val table = outside.sorted()[outside.size / 2]
        if (paper - table < 60) return start
        val limit = (paper + table) / 2
        var quad = start
        for (side in 0..3) {
            val base = quad
            val a = base[side]
            val b = base[(side + 1) % 4]
            val a0 = base[(side + 3) % 4]
            val b0 = base[(side + 2) % 4]
            val len = max(1f, (dist(a, a0) + dist(b, b0)) / 2)
            var bestSupport = 0.55f
            for (d in 1..(max(w, h) * 0.4f).toInt()) {
                val f = 1 + d / len
                val ra = Pt(a0.x + (a.x - a0.x) * f, a0.y + (a.y - a0.y) * f)
                val rb = Pt(b0.x + (b.x - b0.x) * f, b0.y + (b.y - b0.y) * f)
                // Am Bildrand entlang weitersuchen, solange die Seite im Wesentlichen noch im Bild liegt.
                val na = Pt(ra.x.coerceIn(0f, w - 1f), ra.y.coerceIn(0f, h - 1f))
                val nb = Pt(rb.x.coerceIn(0f, w - 1f), rb.y.coerceIn(0f, h - 1f))
                if (max(dist(ra, na), dist(rb, nb)) > max(w, h) * 0.04f) break
                val white = (1..20).count { i ->
                    val t = i / 21f
                    purity[(na.y + (nb.y - na.y) * t).toInt() * w + (na.x + (nb.x - na.x) * t).toInt()] > limit
                }
                if (white < 15) break
                if (d < 6) continue
                val support = planes.maxOf { edgeSupport(listOf(na, nb), it, w, h, inner = quad) }
                if (support > bestSupport) {
                    bestSupport = support
                    quad = base.mapIndexed { k, p -> if (k == side) na else if (k == (side + 1) % 4) nb else p }
                }
            }
        }
        return quad
    }

    private fun normalized(quad: List<Pt>, w: Int, h: Int): Quad {
        val q = order(quad).map { Pt((it.x / (w - 1)).coerceIn(0f, 1f), (it.y / (h - 1)).coerceIn(0f, 1f)) }
        return Quad(q[0], q[1], q[2], q[3])
    }

    /**
     * Lernt aus dem Startviereck die Farbverteilung von Blatt und Unterlage und ordnet danach jedes Pixel neu zu.
     * Einmal nur nach Farbton (hält Schatten aus), einmal mit Helligkeit (für farblose Tische).
     */
    private fun byColor(img: Raster, seed: List<Pt>): List<List<Pt>> {
        val w = img.w
        val h = img.h
        val bins = 24
        return listOf(false, true).flatMap { withLuma ->
            val lumaBins = if (withLuma) 8 else 1
            val key = IntArray(w * h) { i ->
                val c = img.px[i]
                val sum = Raster.red(c) + Raster.green(c) + Raster.blue(c) + 24f
                // Rot- und Blauanteil; unbunt liegt bei 1/3, der nutzbare Bereich ist klein.
                val r = (((Raster.red(c) + 8) / sum - 0.18f) / 0.34f * bins).toInt().coerceIn(0, bins - 1)
                val b = (((Raster.blue(c) + 8) / sum - 0.14f) / 0.34f * bins).toInt().coerceIn(0, bins - 1)
                (Raster.luma(c) * lumaBins / 256) * bins * bins + r * bins + b
            }
            val found = ArrayList<List<Pt>>()
            var quad = seed
            repeat(3) {
                val paper = FloatArray(bins * bins * lumaBins)
                val table = FloatArray(paper.size)
                for (y in 0 until h) for (x in 0 until w) {
                    val i = y * w + x
                    if (insideConvex(quad, x + 0.5f, y + 0.5f)) paper[key[i]]++ else table[key[i]]++
                }
                val np = paper.sum().coerceAtLeast(1f)
                val nt = table.sum().coerceAtLeast(1f)
                val p = spread(paper, bins, lumaBins)
                val t = spread(table, bins, lumaBins)
                val plane = IntArray(w * h) { i ->
                    val a = p[key[i]] / np + 1e-5f
                    val b = t[key[i]] / nt + 1e-5f
                    (255 * a / (a + b)).toInt()
                }
                val soft = blur(plane, w, h)
                val next = bestRegion(BooleanArray(w * h) { soft[it] > 127 }, w, h) ?: return@flatMap found
                found += next
                quad = next
            }
            found
        }
    }

    /** Farbhistogramm über Nachbarfächer verschmieren, damit kleine Farbabweichungen nicht zählen. */
    private fun spread(hist: FloatArray, bins: Int, layers: Int): FloatArray {
        val out = FloatArray(hist.size)
        for (l in 0 until layers) for (r in 0 until bins) for (b in 0 until bins) {
            var s = 0f
            for (dr in -1..1) for (db in -1..1) {
                val rr = r + dr
                val bb = b + db
                if (rr in 0 until bins && bb in 0 until bins) s += hist[(l * bins + rr) * bins + bb]
            }
            out[(l * bins + r) * bins + b] = s / 9
        }
        return out
    }

    /** Anteil des Umrisses, an dem es innen deutlich heller ist als außen (Bildrand zählt halb). Zwei Punkte = nur eine Seite. */
    private fun edgeSupport(quad: List<Pt>, plane: IntArray, w: Int, h: Int, band: Float = EDGE_BAND, full: Float = 30f, inner: List<Pt> = quad): Float {
        val cx = inner.sumOf { it.x.toDouble() }.toFloat() / 4
        val cy = inner.sumOf { it.y.toDouble() }.toFloat() / 4
        var score = 0f
        val steps = 24
        val sides = if (quad.size == 2) 1 else 4
        for (k in 0 until sides) {
            val a = quad[k]
            val b = quad[(k + 1) % quad.size]
            val len = dist(a, b).coerceAtLeast(1f)
            var nx = -(b.y - a.y) / len
            var ny = (b.x - a.x) / len
            if (nx * (cx - a.x) + ny * (cy - a.y) < 0) { nx = -nx; ny = -ny }
            for (i in 0 until steps) {
                val t = (i + 0.5f) / steps
                val x = a.x + (b.x - a.x) * t
                val y = a.y + (b.y - a.y) * t
                val ox = (x - nx * band).roundToInt()
                val oy = (y - ny * band).roundToInt()
                if (ox < 0 || oy < 0 || ox >= w || oy >= h) { score += 0.5f; continue }
                val ix = (x + nx * band).roundToInt().coerceIn(0, w - 1)
                val iy = (y + ny * band).roundToInt().coerceIn(0, h - 1)
                score += ((plane[iy * w + ix] - plane[oy * w + ox]) / full).coerceIn(-0.5f, 1f)
            }
        }
        return max(0.01f, score / (sides * steps))
    }

    /**
     * Helles Blatt auf dunklerem Grund: größte passende helle Fläche. Neben dem Otsu-Schwellwert werden Nachbarwerte
     * probiert, weil Schatten auf dem Blatt einen niedrigeren und Lichtflecken auf dem Tisch einen höheren brauchen.
     */
    private fun byBrightness(plane: IntArray, w: Int, h: Int): List<List<Pt>> {
        val (threshold, contrast) = otsu(plane)
        // Ohne deutlichen Helligkeitsunterschied zwischen Blatt und Hintergrund gibt es nichts zu erkennen.
        if (contrast < MIN_CONTRAST) return emptyList()
        return THRESHOLD_FACTORS.mapNotNull { f ->
            val t = threshold * f
            bestRegion(BooleanArray(plane.size) { plane[it] > t }, w, h)
        }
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
