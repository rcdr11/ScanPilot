package de.rea.scanpilot.imaging

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Macht aus dem Foto eines Blattes eine glatte Seite:
 * 1. Perspektive über die vier Ecken ausgleichen.
 * 2. Die tatsächlichen Blattkanten nachfahren und die Fläche dazwischen glattziehen (Knicke, gewölbte Buchseiten).
 * 3. Restliche Wellen an Textzeilen und Linien ausrichten.
 * 4. Finger, die vom Rand hereinragen, und Reste der Unterlage durch Papier ersetzen.
 */
object PageFlattener {
    private const val ANALYSIS = 900
    /** Mindestunterschied zwischen Blatt und Unterlage, ab dem einer Kante getraut wird. */
    private const val MIN_STEP = 22f
    /** So viel dunkler als die Seiten ist der Buchfalz mindestens auf vier Fünfteln seiner Länge. */
    private const val MIN_FOLD = 13
    private const val COVER = 9
    private const val INSET = 1.5f
    /** Markierung für Stellen außerhalb des Fotos (Deckkraft 0, kommt im Foto nicht vor). */
    private const val OUTSIDE = 0

    /** Seiten in der Reihenfolge oben, rechts, unten, links. */
    const val TOP = 0
    const val RIGHT = 1
    const val BOTTOM = 2
    const val LEFT = 3

    data class Options(val unbend: Boolean = true, val removeFingers: Boolean = true)

    /** [openSide]: Seite ohne eigene Blattkante (Buchfalz); sie bleibt gerade. */
    fun flatten(src: Raster, quad: Quad, maxSide: Int, options: Options = Options(), openSide: Int = -1): Raster {
        if (quad.isFullFrame()) return src.shrink(maxSide)
        val view = View(src, quad)
        val patch = if (options.unbend) Patch.along(view, openSide) else Patch.straight(view)
        val flat = render(view, patch, null, view.w, view.h, view.small)
        if (options.unbend && LineStraightener.linesAreVertical(flat)) {
            // Quer fotografiert: gedreht rechnen, damit die Zeilen waagrecht liegen, danach zurückdrehen.
            val side = if (openSide < 0) -1 else (openSide + 3) % 4
            return flattenUpright(src, turned(quad), maxSide, options, side).rotated(90)
        }
        return finish(src, view, patch, flat, maxSide, options, openSide)
    }

    private fun flattenUpright(src: Raster, quad: Quad, maxSide: Int, options: Options, openSide: Int): Raster {
        val view = View(src, quad)
        val patch = if (options.unbend) Patch.along(view, openSide) else Patch.straight(view)
        return finish(src, view, patch, render(view, patch, null, view.w, view.h, view.small), maxSide, options, openSide)
    }

    private fun finish(src: Raster, view: View, patch: Patch, flat: Raster, maxSide: Int, options: Options, openSide: Int): Raster {
        val waves = if (options.unbend) LineStraightener.measure(flat) else null
        val clean = if (options.removeFingers) {
            EdgeCleaner.analyse(if (waves == null) flat else render(view, patch, waves, view.w, view.h, view.small), openSide)
        } else null
        val (ow, oh) = outputSize(view, patch, maxSide)
        val out = render(view, patch, waves, ow, oh, src)
        clean?.apply(out)
        return out
    }

    /** Dieselbe Fläche, um 90 Grad gegen den Uhrzeigersinn gedreht betrachtet. */
    private fun turned(q: Quad) = Quad(q.tr, q.br, q.bl, q.tl)

    /** Geglättete Buchseiten; [sideways]: Das Buch lag quer im Foto, oben und unten sind noch zu bestimmen. */
    class Spread(val pages: List<Raster>, val sideways: Boolean)

    /**
     * Aufgeschlagenes Buch: am Falz trennen und beide Seiten einzeln glätten. Quer fotografierte Bücher werden um
     * 90 Grad gegen den Uhrzeigersinn aufgerichtet; liegen sie dann auf dem Kopf, muss der Aufrufer sie wenden.
     */
    fun flattenSpread(src: Raster, quad: Quad, maxSide: Int, options: Options = Options()): Spread {
        val (halves, sideways) = splitSpread(src, quad) ?: return Spread(listOf(flatten(src, quad, maxSide, options)), false)
        return Spread(
            halves.map { (q, open) ->
                if (sideways) flattenUpright(src, turned(q), maxSide, options, if (open == BOTTOM) RIGHT else LEFT)
                else flatten(src, q, maxSide, options, open)
            },
            sideways,
        )
    }

    /** Die zwei Hälften mit ihrer offenen (Falz-)Seite; zweiter Wert: Der Falz liegt im Foto waagrecht. */
    private fun splitSpread(src: Raster, quad: Quad): Pair<List<Pair<Quad, Int>>, Boolean>? {
        val v = View(src, quad)
        val vertical = v.w >= v.h // Falz verläuft senkrecht, wenn die Doppelseite breiter als hoch ist
        val length = if (vertical) v.h else v.w
        val across = if (vertical) v.w else v.h
        val lum = blur(IntArray(v.ana.px.size) { Raster.luma(v.ana.px[it]) }, v.ana.w, v.ana.h, 1)
        fun at(along: Int, pos: Int) = if (vertical) lum[(v.m + along) * v.ana.w + v.m + pos] else lum[(v.m + pos) * v.ana.w + v.m + along]
        val from = (across * 0.38f).toInt()
        val n = (across * 0.24f).toInt()
        // Der Falz ist ein durchgehender dunkler Strich zwischen zwei hellen Seiten.
        val reach = max(4, across / 60)
        val path = bestPath(length, n, 0.6f) { i, k ->
            val p = from + k
            (min(at(i, p - reach), at(i, p + reach)) - at(i, p)).coerceIn(-20, 60) / 20f
        }
        // Hochformat ohne durchgehenden Falz ist keine quer liegende Doppelseite, sondern ein einzelnes Blatt. Anders als
        // eine gedruckte Linie reicht der Falz bis an beide Blattränder.
        val depth = IntArray(length) { i -> (from + path[i]).let { min(at(i, it - reach), at(i, it + reach)) - at(i, it) } }
        fun median(a: Double, b: Double) = depth.copyOfRange((length * a).toInt(), (length * b).toInt()).sorted().let { it[it.size / 2] }
        if (!vertical && (depth.sorted()[length / 5] < MIN_FOLD || min(median(0.02, 0.1), median(0.9, 0.98)) < MIN_FOLD / 2)) return null
        val top = edgeCurve(v, if (vertical) TOP else LEFT)
        val bottom = edgeCurve(v, if (vertical) BOTTOM else RIGHT)
        val s0 = from + path.copyOfRange(length / 20, length / 5).average().toFloat()
        val s1 = from + path.copyOfRange(length * 4 / 5, length * 19 / 20).average().toFloat()
        val e0 = top[s0.roundToInt()] - v.m
        val e1 = bottom[s1.roundToInt()] - v.m
        fun back(x: Float, y: Float) = v.toSource(Pt(v.m + x, v.m + y)).let { Pt((it.x / src.w).coerceIn(0f, 1f), (it.y / src.h).coerceIn(0f, 1f)) }
        return if (vertical) {
            val a = back(s0, e0)
            val b = back(s1, v.h - e1)
            listOf(Quad(quad.tl, a, b, quad.bl) to RIGHT, Quad(a, quad.tr, quad.br, b) to LEFT) to false
        } else {
            val a = back(e0, s0)
            val b = back(v.w - e1, s1)
            listOf(Quad(quad.tl, quad.tr, b, a) to BOTTOM, Quad(a, b, quad.br, quad.bl) to TOP) to true
        }
    }

    // ------------------------------------------------------------------ Ansicht

    /** Perspektivisch entzerrte, verkleinerte Ansicht des Blattes mit Rand [m] ringsum. */
    internal class View(src: Raster, quad: Quad) {
        val srcW = src.w.toFloat()
        val corners = quad.points.map { Pt(it.x * src.w, it.y * src.h) }
        val w: Int
        val h: Int
        val m: Int
        val ana: Raster
        val small: Raster
        private val toSrc: Homography

        init {
            val sw = max(dist(corners[0], corners[1]), dist(corners[3], corners[2])).coerceAtLeast(8f)
            val sh = max(dist(corners[0], corners[3]), dist(corners[1], corners[2])).coerceAtLeast(8f)
            val s = min(1f, ANALYSIS / max(sw, sh))
            w = max(32, (sw * s).roundToInt())
            h = max(32, (sh * s).roundToInt())
            m = max(12, ((w + h) * 0.045f).roundToInt())
            small = src.shrink((max(src.w, src.h) * s * 1.2f).roundToInt().coerceAtLeast(64))
            val rect = listOf(Pt(m.toFloat(), m.toFloat()), Pt(m + w - 1f, m.toFloat()), Pt(m + w - 1f, m + h - 1f), Pt(m.toFloat(), m + h - 1f))
            toSrc = Homography.between(rect, corners)
            val aw = w + 2 * m
            val ah = h + 2 * m
            val fx = small.w / src.w.toFloat()
            val fy = small.h / src.h.toFloat()
            ana = Raster(aw, ah, IntArray(aw * ah) { i ->
                val p = toSrc.map(Pt((i % aw).toFloat(), (i / aw).toFloat()))
                // Außerhalb des Fotos liegt sicher kein Papier.
                if (p.x < 0 || p.y < 0 || p.x > src.w || p.y > src.h) OUTSIDE else small.sample(p.x * fx - 0.5f, p.y * fy - 0.5f)
            })
        }

        fun toSource(p: Pt) = toSrc.map(p)
    }

    // ------------------------------------------------------------------ Blattkanten

    /** Glatter Linienzug größter Wertung: je Schritt höchstens eine Stelle Versatz, [cost] je Versatz. */
    private inline fun bestPath(length: Int, states: Int, cost: Float, score: (Int, Int) -> Float): IntArray {
        val from = Array(length) { ByteArray(states) }
        var prev = FloatArray(states)
        var cur = FloatArray(states)
        for (i in 0 until length) {
            for (k in 0 until states) {
                var best = prev[k]
                var step = 0
                if (k > 0 && prev[k - 1] - cost > best) { best = prev[k - 1] - cost; step = -1 }
                if (k < states - 1 && prev[k + 1] - cost > best) { best = prev[k + 1] - cost; step = 1 }
                from[i][k] = step.toByte()
                cur[k] = best + score(i, k)
            }
            val t = prev; prev = cur; cur = t
        }
        val path = IntArray(length)
        var k = prev.indices.maxBy { prev[it] }
        for (i in length - 1 downTo 0) {
            path[i] = k
            k += from[i][k]
        }
        return path
    }

    /**
     * Verlauf einer Blattkante: für jede Stelle entlang der Seite der Abstand vom äußeren Ansichtsrand.
     * [View.m] bedeutet „genau auf der Verbindungslinie der Ecken".
     */
    internal fun edgeCurve(v: View, side: Int): FloatArray {
        val a = v.ana
        val length = if (side == TOP || side == BOTTOM) v.w else v.h
        fun index(i: Int, d: Int) = when (side) {
            TOP -> d * a.w + v.m + i
            BOTTOM -> (a.h - 1 - d) * a.w + v.m + i
            LEFT -> (v.m + i) * a.w + d
            else -> (v.m + i) * a.w + a.w - 1 - d
        }
        val depth = 2 * v.m
        val refDepth = min(depth + v.m, (if (side == TOP || side == BOTTOM) a.h else a.w) - 1)
        // Papier- und Unterlagenhelligkeit entlang der Seite (gleitend, damit Schrift und Maserung nicht stören)
        val paper = FloatArray(length)
        val table = FloatArray(length)
        val line = IntArray(refDepth)
        for (i in 0 until length) {
            for (d in 0 until refDepth) line[d] = Raster.whiteness(a.px[index(i, d)])
            paper[i] = percentile(line, v.m + v.m / 3, refDepth, 0.75f)
            // Nur Stellen im Foto sagen etwas über die Unterlage aus.
            val seen = (0 until v.m * 2 / 3).filter { a.px[index(i, it)] != OUTSIDE }.map { line[it] }.sorted()
            table[i] = if (seen.size >= 4) seen[seen.size / 2].toFloat() else -1f
        }
        // Wo ein Finger über die Kante ragt, ist sie nicht zu sehen; dort später gerade verbinden.
        val covered = BooleanArray(length)
        for (i in 0 until length) {
            var skin = 0
            for (d in v.m / 2 until depth) if (Raster.isSkin(a.px[index(i, d)])) skin++
            if (skin >= max(5, v.m / 6)) for (k in max(0, i - COVER)..min(length - 1, i + COVER)) covered[k] = true
        }
        val p = mean(paper, 12)
        val known = table.filter { it >= 0 }.sorted()
        val fallback = if (known.isEmpty()) 40f else known[known.size / 2]
        for (i in 0 until length) if (table[i] < 0) table[i] = min(fallback, p[i] * 0.6f)
        val t = mean(table, 12)
        val sums = Array(length) { i ->
            val step = p[i] - t[i]
            val prefix = FloatArray(depth + 1)
            for (d in 0 until depth) {
                val value = if (a.px[index(i, d)] == OUTSIDE) -1f else if (step < MIN_STEP || covered[i]) 0f else ((Raster.whiteness(a.px[index(i, d)]) - (p[i] + t[i]) / 2) / (step * 0.25f)).coerceIn(-1f, 1f)
                prefix[d + 1] = prefix[d] + value
            }
            prefix
        }
        // Alles außerhalb soll Unterlage, alles innerhalb Papier sein; ohne klaren Unterschied zieht es zur geraden Linie.
        val path = bestPath(length, depth, 1f) { i, d ->
            val s = sums[i]
            3f * (s[depth] - 2 * s[d]) / v.m - 0.1f * abs(d - v.m) / v.m
        }
        val raw = FloatArray(length) { path[it].toFloat() }
        var i = 0
        while (i < length) {
            if (!covered[i]) { i++; continue }
            var end = i
            while (end < length && covered[end]) end++
            // Eine großflächig rötliche Unterlage ist kein Finger.
            val before = if (i > 0) raw[i - 1] else if (end < length) raw[end] else return mean(raw, 3)
            val after = if (end < length) raw[end] else before
            for (j in i until end) raw[j] = before + (after - before) * (j - i + 1) / (end - i + 1)
            i = end
        }
        // Knapp innerhalb der Kante bleiben, damit kein Saum der Unterlage mitkommt.
        return mean(raw, 3).also { for (k in it.indices) it[k] += INSET }
    }

    /**
     * Buchseiten wölben sich gleichmäßig und knicken nicht: Polynom 4. Grades durch die Kante legen und Ausreißer
     * (Finger, Einband, darunterliegende Seiten) schrittweise abwerten.
     */
    internal fun smoothCurve(c: FloatArray): FloatArray {
        val n = 5
        val weight = DoubleArray(c.size) { 1.0 }
        var fit = c
        repeat(12) {
            val a = Array(n) { DoubleArray(n + 1) }
            val b = DoubleArray(n)
            for (i in c.indices) {
                val x = 2.0 * i / (c.size - 1) - 1
                b[0] = 1.0
                for (k in 1 until n) b[k] = b[k - 1] * x
                for (r in 0 until n) {
                    for (k in 0 until n) a[r][k] += weight[i] * b[r] * b[k]
                    a[r][n] += weight[i] * b[r] * c[i]
                }
            }
            for (r in 0 until n) a[r][r] += 1e-3
            for (k in 0 until n) for (r in 0 until n) if (r != k) {
                val f = a[r][k] / a[k][k]
                for (j in k..n) a[r][j] -= f * a[k][j]
            }
            fit = FloatArray(c.size) { i ->
                val x = 2.0 * i / (c.size - 1) - 1
                var y = 0.0
                for (k in n - 1 downTo 0) y = y * x + a[k][n] / a[k][k]
                y.toFloat()
            }
            for (i in c.indices) { val d = (c[i] - fit[i]) / 2.0; weight[i] = 1 / (1 + d * d) }
        }
        return fit
    }

    /** Fläche zwischen vier Randkurven (Coons-Fläche) in Ansichtskoordinaten. */
    internal class Patch(
        private val c: List<Pt>,
        private val topY: (Float) -> Float, private val bottomY: (Float) -> Float,
        private val leftX: (Float) -> Float, private val rightX: (Float) -> Float,
    ) {
        class Edge(val fixed: FloatArray, val moving: FloatArray)

        /** Randkurven auf [n]+1 Stützstellen: x und y je Stelle. */
        fun top(n: Int) = curve(n, c[0].x, c[1].x, topY)
        fun bottom(n: Int) = curve(n, c[3].x, c[2].x, bottomY)
        fun left(n: Int) = curve(n, c[0].y, c[3].y, leftX)
        fun right(n: Int) = curve(n, c[1].y, c[2].y, rightX)
        val corners get() = c

        private fun curve(n: Int, a: Float, b: Float, f: (Float) -> Float): Edge {
            val fixed = FloatArray(n + 1) { a + (b - a) * it / n }
            return Edge(fixed, FloatArray(n + 1) { f(fixed[it]) })
        }

        companion object {
            fun straight(v: View): Patch {
                val m = v.m.toFloat()
                return Patch(listOf(Pt(m, m), Pt(m + v.w - 1, m), Pt(m + v.w - 1, m + v.h - 1), Pt(m, m + v.h - 1)), { m }, { m + v.h - 1 }, { m }, { m + v.w - 1 })
            }

            fun along(v: View, openSide: Int): Patch {
                val e = List(4) { side ->
                    if (side == openSide) FloatArray(if (side == TOP || side == BOTTOM) v.w else v.h) { v.m.toFloat() } else edgeCurve(v, side).let { if (openSide >= 0) smoothCurve(it) else it }
                }
                val m = v.m
                val far = floatArrayOf(0f, v.ana.w - 1f, v.ana.h - 1f, 0f)
                // Randkurve als Funktion der Ansichtskoordinate
                fun at(side: Int, pos: Float): Float {
                    val c = e[side]
                    val x = (pos - m).coerceIn(2f, c.size - 3f)
                    val i = x.toInt()
                    val d = c[i] + (c[i + 1] - c[i]) * (x - i)
                    return if (side == TOP || side == LEFT) d else far[side] - d
                }
                // Gerade durch das Kurvenende: Wert an [pos] fortgeschrieben
                fun line(side: Int, atEnd: Boolean): Pair<Float, Float> {
                    val n = e[side].size
                    val a = m + n * (if (atEnd) 0.88f else 0.02f)
                    val b = m + n * (if (atEnd) 0.98f else 0.12f)
                    var sx = 0f; var sy = 0f; var sxx = 0f; var sxy = 0f
                    val k = 20
                    for (i in 0..k) { val x = a + (b - a) * i / k; val y = at(side, x); sx += x; sy += y; sxx += x * x; sxy += x * y }
                    val cnt = k + 1f
                    val slope = (cnt * sxy - sx * sy) / (cnt * sxx - sx * sx)
                    return slope to (sy - slope * sx) / cnt
                }
                fun corner(h: Pair<Float, Float>, ve: Pair<Float, Float>, nominal: Pt): Pt {
                    // y = h.a*x + h.b ; x = ve.a*y + ve.b
                    val y = (h.first * ve.second + h.second) / (1 - h.first * ve.first)
                    val p = Pt(ve.first * y + ve.second, y)
                    return if (dist(p, nominal) > m * 0.95f) nominal else p
                }
                val r = m + v.w - 1f
                val b = m + v.h - 1f
                val tl = corner(line(TOP, false), line(LEFT, false), Pt(m.toFloat(), m.toFloat()))
                val tr = corner(line(TOP, true), line(RIGHT, false), Pt(r, m.toFloat()))
                val br = corner(line(BOTTOM, true), line(RIGHT, true), Pt(r, b))
                val bl = corner(line(BOTTOM, false), line(LEFT, true), Pt(m.toFloat(), b))
                // Kurvenenden weich in die Ecken führen
                fun joined(side: Int, p0: Float, v0: Float, p1: Float, v1: Float): (Float) -> Float {
                    val zone = abs(p1 - p0) * 0.04f
                    val d0 = v0 - at(side, p0)
                    val d1 = v1 - at(side, p1)
                    return { pos -> at(side, pos) + d0 * max(0f, 1 - abs(pos - p0) / zone) + d1 * max(0f, 1 - abs(pos - p1) / zone) }
                }
                return Patch(
                    listOf(tl, tr, br, bl),
                    joined(TOP, tl.x, tl.y, tr.x, tr.y), joined(BOTTOM, bl.x, bl.y, br.x, br.y),
                    joined(LEFT, tl.y, tl.x, bl.y, bl.x), joined(RIGHT, tr.y, tr.x, br.y, br.x),
                )
            }
        }
    }

    /** Seite in Zielgröße berechnen; jedes Pixel wird genau einmal aus dem Foto abgetastet, damit die Schrift scharf bleibt. */
    private fun render(v: View, patch: Patch, waves: LineStraightener.Field?, ow: Int, oh: Int, from: Raster): Raster {
        val top = patch.top(ow - 1)
        val bottom = patch.bottom(ow - 1)
        val left = patch.left(oh - 1)
        val right = patch.right(oh - 1)
        val c = patch.corners
        val full = v.corners
        val rect = listOf(Pt(v.m.toFloat(), v.m.toFloat()), Pt(v.m + v.w - 1f, v.m.toFloat()), Pt(v.m + v.w - 1f, v.m + v.h - 1f), Pt(v.m.toFloat(), v.m + v.h - 1f))
        val scale = from.w / v.srcW
        val hom = Homography.between(rect, full.map { Pt(it.x * scale, it.y * scale) })
        val out = IntArray(ow * oh)
        forRows(oh) { y ->
            for (x in 0 until ow) {
                val a = x / (ow - 1f)
                val fy = if (waves == null) y.toFloat() else (y + waves.at(a, y / (oh - 1f)) * oh).coerceIn(0f, oh - 1f)
                val yi = min(oh - 2, fy.toInt())
                val yf = fy - yi
                val b = fy / (oh - 1f)
                val lx = left.moving[yi] + (left.moving[yi + 1] - left.moving[yi]) * yf
                val ly = left.fixed[yi] + (left.fixed[yi + 1] - left.fixed[yi]) * yf
                val rx = right.moving[yi] + (right.moving[yi + 1] - right.moving[yi]) * yf
                val ry = right.fixed[yi] + (right.fixed[yi + 1] - right.fixed[yi]) * yf
                val px = (1 - b) * top.fixed[x] + b * bottom.fixed[x] + (1 - a) * lx + a * rx -
                    ((1 - a) * (1 - b) * c[0].x + a * (1 - b) * c[1].x + a * b * c[2].x + (1 - a) * b * c[3].x)
                val py = (1 - b) * top.moving[x] + b * bottom.moving[x] + (1 - a) * ly + a * ry -
                    ((1 - a) * (1 - b) * c[0].y + a * (1 - b) * c[1].y + a * b * c[2].y + (1 - a) * b * c[3].y)
                out[y * ow + x] = from.sample(hom.x(px.toDouble(), py.toDouble()).toFloat() - 0.5f, hom.y(px.toDouble(), py.toDouble()).toFloat() - 0.5f)
            }
        }
        return Raster(ow, oh, out)
    }

    private fun outputSize(v: View, patch: Patch, maxSide: Int): Pair<Int, Int> {
        fun length(e: Patch.Edge, horizontal: Boolean): Float {
            var s = 0f
            var last: Pt? = null
            for (i in e.fixed.indices) {
                val p = v.toSource(if (horizontal) Pt(e.fixed[i], e.moving[i]) else Pt(e.moving[i], e.fixed[i]))
                last?.let { s += dist(it, p) }
                last = p
            }
            return s
        }
        var w = max(length(patch.top(40), true), length(patch.bottom(40), true))
        var h = max(length(patch.left(40), false), length(patch.right(40), false))
        // Fast A4? Dann ist es A4: Schräge Blickwinkel und Knicke verkürzen eine Seite scheinbar.
        val ratio = max(w, h) / min(w, h)
        if (abs(ratio / A4 - 1) < 0.07f) if (h >= w) { if (ratio < A4) h = w * A4 else w = h / A4 } else { if (ratio < A4) w = h * A4 else h = w / A4 }
        val s = min(1f, maxSide / max(w, h))
        return max(16, (w * s).roundToInt()) to max(16, (h * s).roundToInt())
    }

    private val A4 = sqrt(2f)

    // ------------------------------------------------------------------ Hilfen

    private fun dist(a: Pt, b: Pt) = hypot(a.x - b.x, a.y - b.y)

    private fun percentile(values: IntArray, from: Int, to: Int, q: Float): Float {
        val part = values.copyOfRange(from, max(from + 1, to)).also { it.sort() }
        return part[((part.size - 1) * q).toInt()].toFloat()
    }

    internal fun mean(src: FloatArray, r: Int): FloatArray {
        val sum = DoubleArray(src.size + 1)
        for (i in src.indices) sum[i + 1] = sum[i] + src[i]
        return FloatArray(src.size) { i ->
            val a = max(0, i - r)
            val b = min(src.size - 1, i + r)
            ((sum[b + 1] - sum[a]) / (b - a + 1)).toFloat()
        }
    }

    internal fun blur(src: IntArray, w: Int, h: Int, r: Int): IntArray {
        val tmp = IntArray(src.size)
        val out = IntArray(src.size)
        forRows(h) { y ->
            var s = 0
            for (x in -r..r) s += src[y * w + x.coerceIn(0, w - 1)]
            for (x in 0 until w) {
                tmp[y * w + x] = s / (2 * r + 1)
                s += src[y * w + min(w - 1, x + r + 1)] - src[y * w + max(0, x - r)]
            }
        }
        // Senkrecht zeilenweise summieren, das schont den Zwischenspeicher.
        val sum = IntArray(w)
        for (y in -r..r) for (x in 0 until w) sum[x] += tmp[y.coerceIn(0, h - 1) * w + x]
        for (y in 0 until h) {
            val add = min(h - 1, y + r + 1) * w
            val drop = max(0, y - r) * w
            for (x in 0 until w) {
                out[y * w + x] = sum[x] / (2 * r + 1)
                sum[x] += tmp[add + x] - tmp[drop + x]
            }
        }
        return out
    }
}
