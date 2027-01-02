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
    private const val MIN_FOLD = 0.38f
    private const val COVER = 9
    private const val INSET = 1.5f
    /** Kantenverlauf so weit mitteln: Ein Sprung um ein Pixel stellte sonst die Schrift daneben schräg. */
    private const val EASE = 7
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

    /** Grob gefundene Ecken auf die Stelle ziehen, an der sich die nachgefahrenen Blattkanten wirklich treffen. */
    fun refine(src: Raster, quad: Quad): Quad {
        val view = View(src, quad)
        val p = Patch.along(view, -1).corners.map(view::toSource)
            .map { Pt((it.x / src.w).coerceIn(0f, 1f), (it.y / src.h).coerceIn(0f, 1f)) }
        return Quad(p[0], p[1], p[2], p[3])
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
     * Ein Hochformat ohne erkennbaren Falz bleibt eine Seite, außer mit [force].
     */
    fun flattenSpread(src: Raster, quad: Quad, maxSide: Int, options: Options = Options(), force: Boolean = false): Spread {
        val (halves, sideways) = splitSpread(src, quad, force) ?: return Spread(listOf(flatten(src, quad, maxSide, options)), false)
        return Spread(
            halves.map { (q, open) ->
                if (sideways) flattenUpright(src, turned(q), maxSide, options, if (open == BOTTOM) RIGHT else LEFT)
                else flatten(src, q, maxSide, options, open)
            },
            sideways,
        )
    }

    /**
     * Falz einer aufgeschlagenen Doppelseite in der Blattansicht, von [s0] am Anfang bis [s1] am Ende.
     * [score]: wie durchgehend dunkel er ist (0..1), [ink]: Druck quer über den Falz, [lines]: über 1, wenn die
     * Textzeilen quer zum Falz laufen wie in einem Buch, unter 1, wenn sie ihm folgen wie bei einem gefalteten Brief.
     */
    internal class Fold(val vertical: Boolean, val s0: Float, val s1: Float, val score: Float, val ink: Float, val lines: Float)

    internal fun fold(v: View): Fold {
        val vertical = v.w >= v.h // Der Falz teilt immer die längere Seite
        val length = if (vertical) v.h else v.w
        val across = if (vertical) v.w else v.h
        val lum = blur(IntArray(v.ana.px.size) { Raster.luma(v.ana.px[it]) }, v.ana.w, v.ana.h, 1)
        fun at(along: Int, pos: Int) = if (vertical) lum[(v.m + along) * v.ana.w + v.m + pos] else lum[(v.m + pos) * v.ana.w + v.m + along]
        val from = (across * 0.4f).toInt()
        val n = (across * 0.2f).toInt()
        // Zwischen den Seiten liegt ein durchgehender dunkler Strich, bei dicken Büchern eine breite Mulde.
        val near = max(3, across / 110)
        val wide = max(6, across / 35)
        val dark = Array(length) { i ->
            FloatArray(n) { k ->
                val p = from + k
                val c = at(i, p)
                val side = { r: Int -> (min(at(i, p - r), at(i, p + r)) - c) / max(40f, c.toFloat()) }
                (max(side(near), side(wide)) / 0.08f).coerceIn(-0.5f, 1f)
            }
        }
        var best = -9f
        var b0 = n / 2
        var b1 = n / 2
        val tilt = max(2, across / 25)
        for (p0 in 0 until n) for (p1 in max(0, p0 - tilt)..min(n - 1, p0 + tilt)) {
            var sum = 0f
            for (i in length / 50 until length - length / 50 step 2) {
                // Der Falz ist leicht gebogen: ein Feld Spielraum nach beiden Seiten
                val p = p0 + ((p1 - p0) * i.toFloat() / length).roundToInt()
                sum += max(dark[i][p], max(dark[i][max(0, p - 1)], dark[i][min(n - 1, p + 1)]))
            }
            val off = abs((p0 + p1) / 2f - n / 2f) / (n / 2f)
            val value = sum / ((length - 2 * (length / 50)) / 2f) - 0.15f * off * off
            if (value > best) { best = value; b0 = p0; b1 = p1 }
        }
        // Druck, der über den Falz läuft: starke Helligkeitswechsel entlang zweier Linien dicht daneben
        var ink = 0
        var seen = 0
        for (i in 2 until length - 2) {
            val p = from + b0 + ((b1 - b0) * i.toFloat() / length).roundToInt()
            for (q in intArrayOf(p - wide, p + wide)) { seen++; if (abs(at(i + 2, q) - at(i - 2, q)) > 14) ink++ }
        }
        return Fold(vertical, (from + b0).toFloat(), (from + b1).toFloat(), best, ink.toFloat() / seen, lineRatio(length, across) { i, p -> at(i, p) })
    }

    /** Zeilen erzeugen über kurze Strecken gemittelt viel Wechsel quer zu ihrer Richtung und wenig entlang. */
    private inline fun lineRatio(length: Int, across: Int, at: (Int, Int) -> Int): Float {
        val run = max(12, across / 25)
        var along = 0f
        var cross = 0f
        for (i in length / 12 until length * 11 / 12 - run - 2 step 3) for (p in across / 12 until across * 11 / 12 - run - 2 step run / 2) {
            var a = 0
            var b = 0
            for (k in 0 until run) { a += at(i + 2, p + k) - at(i, p + k); b += at(i + k, p + 2) - at(i + k, p) }
            along += abs(a).toFloat() / run
            cross += abs(b).toFloat() / run
        }
        return along / max(0.001f, cross)
    }

    /** Liegt im Rahmen eine aufgeschlagene Doppelseite (Buch, Heft) und kein einzelnes Blatt? */
    fun isSpread(src: Raster, quad: Quad): Boolean = isSpread(fold(View(src, quad)))

    private fun isSpread(f: Fold) = f.score > MIN_FOLD && f.ink < 0.13f && f.lines > 1f

    /** Die zwei Hälften mit ihrer offenen (Falz-)Seite; zweiter Wert: Der Falz liegt im Foto waagrecht. */
    private fun splitSpread(src: Raster, quad: Quad, force: Boolean): Pair<List<Pair<Quad, Int>>, Boolean>? {
        val v = View(src, quad)
        val f = fold(v)
        // Hochformat ohne Falz ist keine quer liegende Doppelseite, sondern ein einzelnes Blatt.
        if (!force && !f.vertical && !isSpread(f)) return null
        val top = edgeCurve(v, if (f.vertical) TOP else LEFT)
        val bottom = edgeCurve(v, if (f.vertical) BOTTOM else RIGHT)
        val e0 = top[f.s0.roundToInt()] - v.m
        val e1 = bottom[f.s1.roundToInt()] - v.m
        fun back(x: Float, y: Float) = v.toSource(Pt(v.m + x, v.m + y)).let { Pt((it.x / src.w).coerceIn(0f, 1f), (it.y / src.h).coerceIn(0f, 1f)) }
        return if (f.vertical) {
            val a = back(f.s0, e0)
            val b = back(f.s1, v.h - e1)
            listOf(Quad(quad.tl, a, b, quad.bl) to RIGHT, Quad(a, quad.tr, quad.br, b) to LEFT) to false
        } else {
            val a = back(e0, f.s0)
            val b = back(v.w - e1, f.s1)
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

    /** Richtung im Farbraum, in der sich Blatt und Unterlage am deutlichsten unterscheiden. */
    private class Axis(private val r: Float, private val g: Float, private val b: Float, val paper: Int) {
        fun of(c: Int) = (r * Raster.red(c) + g * Raster.green(c) + b * Raster.blue(c)).roundToInt()
    }

    /** Mittlere Papierfarbe entlang einer Seite: Median je Kanal innerhalb des Blattes. */
    private inline fun paperTone(a: Raster, length: Int, m: Int, refDepth: Int, index: (Int, Int) -> Int): Int {
        val hist = Array(3) { IntArray(256) }
        var n = 0
        for (i in 0 until length step 3) for (d in m + m / 3 until refDepth step 3) {
            val c = a.px[index(i, d)]
            if (c == OUTSIDE) continue
            hist[0][Raster.red(c)]++; hist[1][Raster.green(c)]++; hist[2][Raster.blue(c)]++
            n++
        }
        return if (n == 0) -1 else Raster.argb(Raster.median(hist[0], n), Raster.median(hist[1], n), Raster.median(hist[2], n))
    }

    /**
     * Lernt die Trennrichtung aus den Streifen innen und außen entlang einer Seite (Fisher-Diskriminante). So zählt bei
     * weißem Papier auf Holz die Helligkeit, bei einem hellblauen Umschlag auf hellem Holz der Farbton.
     */
    private inline fun paperAxis(a: Raster, length: Int, m: Int, refDepth: Int, index: (Int, Int) -> Int): Axis {
        val tone = paperTone(a, length, m, refDepth, index)
        val n = IntArray(2)
        val mean = Array(2) { DoubleArray(3) }
        val cov = Array(2) { Array(3) { DoubleArray(3) } }
        val rgb = DoubleArray(3)
        for (i in 0 until length step 2) for (d in 0 until refDepth) {
            val side = if (d < m * 2 / 3) 0 else if (d >= m + m / 3) 1 else continue
            val c = a.px[index(i, d)]
            if (c == OUTSIDE || (side == 1 && Raster.isSkin(c, tone))) continue
            rgb[0] = Raster.red(c).toDouble(); rgb[1] = Raster.green(c).toDouble(); rgb[2] = Raster.blue(c).toDouble()
            n[side]++
            for (j in 0..2) { mean[side][j] += rgb[j]; for (k in 0..2) cov[side][j][k] += rgb[j] * rgb[k] }
        }
        if (n.any { it < length }) return Axis(0.3f, 0.59f, 0.11f, tone)
        for (s in 0..1) {
            for (j in 0..2) mean[s][j] /= n[s].toDouble()
            for (j in 0..2) for (k in 0..2) cov[s][j][k] = cov[s][j][k] / n[s] - mean[s][j] * mean[s][k]
        }
        val q = Array(3) { j -> DoubleArray(4) { k -> if (k == 3) mean[1][j] - mean[0][j] else cov[0][j][k] + cov[1][j][k] + if (j == k) 150.0 else 0.0 } }
        for (c in 0..2) for (r in 0..2) if (r != c) { val f = q[r][c] / q[c][c]; for (k in c..3) q[r][k] -= f * q[c][k] }
        val x = DoubleArray(3) { q[it][3] / q[it][it] }
        val size = sqrt(x.sumOf { it * it })
        if (size < 1e-6) return Axis(0.3f, 0.59f, 0.11f, tone)
        return Axis((x[0] / size).toFloat(), (x[1] / size).toFloat(), (x[2] / size).toFloat(), tone)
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
        val axis = paperAxis(a, length, v.m, refDepth, ::index)
        fun value(i: Int, d: Int) = axis.of(a.px[index(i, d)])
        // Papier- und Unterlagenwert entlang der Seite (gleitend, damit Schrift und Maserung nicht stören)
        val paper = FloatArray(length)
        val table = FloatArray(length)
        val line = IntArray(refDepth)
        for (i in 0 until length) {
            for (d in 0 until refDepth) line[d] = value(i, d)
            paper[i] = percentile(line, v.m + v.m / 3, refDepth, 0.75f)
            // Nur Stellen im Foto sagen etwas über die Unterlage aus.
            val seen = (0 until v.m * 2 / 3).filter { a.px[index(i, it)] != OUTSIDE }.map { line[it] }.sorted()
            table[i] = if (seen.size >= 4) seen[seen.size / 2].toFloat() else Float.NaN
        }
        val p = mean(paper, 12)
        val known = table.filter { !it.isNaN() }.sorted()
        for (i in 0 until length) if (table[i].isNaN()) table[i] = if (known.isEmpty()) p[i] - 2 * MIN_STEP else known[known.size / 2]
        val t = mean(table, 12)
        // Wo ein Finger über die Kante ragt, ist sie nicht zu sehen; dort später gerade verbinden. Gezählt wird nur
        // innerhalb des Blattes: Draußen hat auch eine Holzplatte die Farbe von Haut.
        val covered = BooleanArray(length)
        for (i in 0 until length) {
            var skin = 0
            for (d in v.m + v.m / 6 until depth) if (Raster.isSkin(a.px[index(i, d)], axis.paper)) skin++
            if (skin >= max(4, v.m / 7)) for (k in max(0, i - COVER)..min(length - 1, i + COVER)) covered[k] = true
        }
        val sums = Array(length) { i ->
            val step = p[i] - t[i]
            val prefix = FloatArray(depth + 1)
            for (d in 0 until depth) {
                val value = if (a.px[index(i, d)] == OUTSIDE) -1f else if (step < MIN_STEP || covered[i]) 0f else ((value(i, d) - (p[i] + t[i]) / 2) / (step * 0.25f)).coerceIn(-1f, 1f)
                prefix[d + 1] = prefix[d] + value
            }
            prefix
        }
        // Alles außerhalb soll Unterlage, alles innerhalb Papier sein; ohne klaren Unterschied zieht es zur geraden Linie.
        val path = bestPath(length, depth, 1.5f) { i, d ->
            val s = sums[i]
            3f * (s[depth] - 2 * s[d]) / v.m - 0.1f * abs(d - v.m) / v.m
        }
        val raw = FloatArray(length) { path[it].toFloat() }
        markDents(raw, covered)
        var i = 0
        while (i < length) {
            if (!covered[i]) { i++; continue }
            var end = i
            while (end < length && covered[end]) end++
            // Eine großflächig rötliche Unterlage ist kein Finger.
            val before = if (i > 0) raw[i - 1] else if (end < length) raw[end] else return mean(raw, EASE)
            val after = if (end < length) raw[end] else before
            for (j in i until end) raw[j] = before + (after - before) * (j - i + 1) / (end - i + 1)
            i = end
        }
        // Knapp innerhalb der Kante bleiben, damit kein Saum der Unterlage mitkommt.
        return mean(raw, EASE).also { for (k in it.indices) it[k] += INSET }
    }

    /**
     * Neben der aufgeschlagenen Buchseite liegen die Kanten der Seiten darunter. Sie haben die Farbe von Papier, verraten
     * sich aber durch eine Stufe am Seitenrand und viele gleichlaufende Linien dahinter. Ein gedruckter Randstreifen
     * hat diese Linien nicht und bleibt erhalten.
     */
    private fun withoutBlock(v: View, side: Int, curve: FloatArray): FloatArray {
        val a = v.ana
        val across = side == TOP || side == BOTTOM
        val length = curve.size
        val depth = ((if (across) v.h else v.w) * 0.13f).toInt()
        val lum = blur(IntArray(a.px.size) { Raster.luma(a.px[it]) }, a.w, a.h, 1)
        fun at(i: Int, d: Int) = lum[when (side) {
            TOP -> d * a.w + v.m + i
            BOTTOM -> (a.h - 1 - d) * a.w + v.m + i
            LEFT -> (v.m + i) * a.w + d
            else -> (v.m + i) * a.w + a.w - 1 - d
        }]
        fun step(i: Int, d: Int): Float { val inner = at(i, d + 2); return (inner - at(i, d - 2)) / max(30f, inner.toFloat()) }
        var best = curve
        var from = curve
        repeat(8) {
            // Der Block ist oft nur auf einem Teil der Länge zu sehen: Zustand 0 bleibt auf der bisherigen Kante liegen.
            val path = bestPath(length, depth, 0.4f) { i, k ->
                val d = from[i].toInt() + 2 + k
                if (k == 0) 0f else if (d >= v.m + depth) -1f else (step(i, d) - 0.04f).coerceIn(-0.1f, 0.25f) * 8
            }
            val edge = FloatArray(length) { if (path[it] == 0) from[it] else from[it].toInt() + 2f + path[it] }
            val moved = (0 until length).filter { path[it] > 0 }
            if (moved.size < length * 0.15f || moved.count { step(it, edge[it].toInt()) > 0.05f } < moved.size * 0.7f) return best
            from = edge
            val rows = (0 until length).filter { edge[it] - curve[it] >= 5 }
            if (rows.size < length * 0.15f) return@repeat
            val width = rows.map { edge[it] - curve[it] }.sorted()[rows.size / 4].toInt()
            // Mittlerer Querschnitt hinter der Kante: dunkler als die Seite und mit Linien durchzogen
            val profile = FloatArray(width) { j -> rows.sumOf { at(it, edge[it].toInt() - 1 - j).toDouble() }.toFloat() / rows.size }
            val page = rows.sumOf { at(it, edge[it].toInt() + 4).toDouble() }.toFloat() / rows.size
            // Im Schatten einer Hand ist auch das Blatt dahinter noch dunkel; ohne deutliche Linien ist das keine Kante.
            val inside = rows.map { at(it, v.m + 2 * depth) }.sorted()[rows.size * 3 / 4]
            val lines = (1 until width).sumOf { abs(profile[it] - profile[it - 1]).toDouble() } - (profile.max() - profile.min())
            val dips = (1 until width - 1).count { profile[it] < profile[it - 1] && profile[it] <= profile[it + 1] }
            if (dips >= 3 || page > inside * 0.8f && profile.average() < page * 0.95f && lines > page * 0.012f) best = edge
        }
        return best
    }

    /** Steil nach innen und wieder zurück läuft keine Blattkante; dort liegt etwas auf dem Blatt (Finger, Stift). */
    private fun markDents(c: FloatArray, covered: BooleanArray) {
        val slope = 0.35f
        val free = c.copyOf()
        for (i in 1 until c.size) free[i] = min(free[i], free[i - 1] + slope)
        for (i in c.size - 2 downTo 0) free[i] = min(free[i], free[i + 1] + slope)
        var i = 0
        while (i < c.size) {
            if (c[i] - free[i] < 2f) { i++; continue }
            var end = i
            while (end < c.size && c[end] - free[end] >= 2f) end++
            // Am Ende der Seite ist es eher eine geknickte Ecke.
            if (i > 0 && end < c.size) for (k in max(0, i - COVER)..min(c.size - 1, end + COVER)) covered[k] = true
            i = end
        }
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
                    if (side == openSide) FloatArray(if (side == TOP || side == BOTTOM) v.w else v.h) { v.m.toFloat() } else edgeCurve(v, side).let { c ->
                        if (openSide < 0) c else smoothCurve(if (side == (openSide + 2) % 4) withoutBlock(v, side, c) else c)
                    }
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
