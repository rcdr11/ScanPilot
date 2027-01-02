package de.rea.scanpilot.imaging

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Misst, wie stark Textzeilen, Linien und Notensysteme auf der schon entzerrten Seite noch wandern: Benachbarte
 * senkrechte Streifen werden gegeneinander verschoben, bis ihre Zeilen übereinanderliegen. Daraus entsteht ein glattes
 * Feld senkrechter Verschiebungen.
 */
internal object LineStraightener {
    private const val COLS = 26
    private const val MAX_SHIFT = 4
    /** So viel deutlicher müssen sich die Zeilen danach trennen, sonst bleibt die Seite, wie sie ist. */
    private const val MIN_GAIN = 1.08f

    /** Verschiebung relativ zur Seitenhöhe auf einem Gitter aus [cols]×[rows] Stützstellen (Zellmitten). */
    class Field(private val cols: Int, private val rows: Int, val d: FloatArray) {
        /** Gleitend gemittelt: [r] Spalten und halb so viele Zeilen zu jeder Seite. */
        fun smoothed(r: Int): Field {
            val out = FloatArray(d.size)
            for (y in 0 until rows) for (x in 0 until cols) {
                var s = 0f
                var n = 0f
                for (dy in -r / 2..r / 2) for (dx in -r..r) {
                    val xx = x + dx
                    val yy = y + dy
                    if (xx !in 0 until cols || yy !in 0 until rows) continue
                    val k = (1 - abs(dx) / (r + 1f)) * (1 - abs(dy) / (r / 2 + 1f))
                    s += k * d[yy * cols + xx]; n += k
                }
                out[y * cols + x] = s / n
            }
            return Field(cols, rows, out)
        }

        fun at(u: Float, v: Float): Float {
            val x = (u * cols - 0.5f).coerceIn(0f, cols - 1f)
            val y = (v * rows - 0.5f).coerceIn(0f, rows - 1f)
            val x0 = min(cols - 2, x.toInt())
            val y0 = min(rows - 2, y.toInt())
            val fx = x - x0
            val fy = y - y0
            return (d[y0 * cols + x0] * (1 - fx) + d[y0 * cols + x0 + 1] * fx) * (1 - fy) +
                (d[(y0 + 1) * cols + x0] * (1 - fx) + d[(y0 + 1) * cols + x0 + 1] * fx) * fy
        }
    }

    fun measure(page: Raster): Field? {
        val w = page.w
        val h = page.h
        if (w < COLS * 5 || h < 120) return null
        val ink = ink(page)
        val rows = max(6, h / 24)
        val total = FloatArray(COLS * rows)
        var field = Field(COLS, rows, total)
        val before = lineEnergy(ink, w, h, null)
        var best = before
        var result: Field? = null
        repeat(7) {
            val step = solve(ink, w, h, rows, field)
            val next = FloatArray(total.size) { i -> (field.d[i] + step[i] / h).coerceIn(-0.05f, 0.05f) }
            field = Field(COLS, rows, next)
            val e = lineEnergy(ink, w, h, field)
            if (e > best) { best = e; result = field }
        }
        val found = result ?: return null
        // Die glatteste Verformung nehmen, die fast so viel bringt: Ein Blatt wellt sich großräumig. Was nur an einer
        // kleinen Stelle „hilft", verbiegt dort schräg Gedrucktes, Kästen oder Logos.
        for (r in listOf(8, 5, 3, 2)) {
            val smooth = found.smoothed(r)
            val e = lineEnergy(ink, w, h, smooth)
            if (e - before >= (best - before) * 0.8f) return smooth.takeIf { e > before * MIN_GAIN }
        }
        return found.takeIf { best > before * MIN_GAIN }
    }

    /** Liegen die Textzeilen senkrecht im Bild (quer fotografiert)? Nur bei klarem Befund. */
    fun linesAreVertical(page: Raster): Boolean {
        val ink = ink(page)
        val w = page.w
        val h = page.h
        // Streifenweise messen, damit leicht schräge oder gewellte Zeilen nicht verschwimmen.
        var across = 0.0
        var down = 0.0
        val n = 8
        for (s in 1 until n - 1) {
            val rows = FloatArray(h)
            for (x in s * w / n until (s + 1) * w / n) for (y in h / 20 until h - h / 20) rows[y] += ink[y * w + x] / (w / n.toFloat())
            val cols = FloatArray(w)
            for (y in s * h / n until (s + 1) * h / n) for (x in w / 20 until w - w / 20) cols[x] += ink[y * w + x] / (h / n.toFloat())
            for (y in 1 until h) { val d = rows[y] - rows[y - 1]; across += d * d / h }
            for (x in 1 until w) { val d = cols[x] - cols[x - 1]; down += d * d / w }
        }
        return down > across * 1.6
    }

    /** Schwärzung gegenüber dem Papier ringsum. */
    private fun ink(page: Raster): IntArray {
        val lum = IntArray(page.px.size) { Raster.luma(page.px[it]) }
        val around = PageFlattener.blur(lum, page.w, page.h, 12)
        return IntArray(lum.size) { (around[it] - lum[it] - 6).coerceIn(0, 60) }
    }

    /** Je gerader die Zeilen liegen, desto schärfer trennen sich im Zeilenprofil dunkle und helle Reihen. */
    private fun lineEnergy(ink: IntArray, w: Int, h: Int, f: Field?): Float {
        val profile = FloatArray(h)
        forRows(h) { y ->
            var s = 0f
            for (x in w / 40 until w - w / 40 step 2) {
                val yy = if (f == null) y.toFloat() else (y + f.at(x / (w - 1f), y / (h - 1f)) * h).coerceIn(0f, h - 2f)
                val y0 = min(h - 2, yy.toInt())
                val t = yy - y0
                s += ink[y0 * w + x] * (1 - t) + ink[(y0 + 1) * w + x] * t
            }
            profile[y] = s
        }
        var e = 0f
        for (y in 1 until h) { val d = (profile[y] - profile[y - 1]) / w; e += d * d }
        return e
    }

    private fun solve(ink: IntArray, w: Int, h: Int, rows: Int, f: Field): FloatArray {
        // Zeilenprofil je Streifen, bereits um das bisherige Feld verschoben
        val prof = Array(COLS) { c ->
            val x0 = c * w / COLS
            val x1 = (c + 1) * w / COLS
            FloatArray(h) { y ->
                val yy = (y + f.at((c + 0.5f) / COLS, y / (h - 1f)) * h).coerceIn(0f, h - 2f)
                val a = min(h - 2, yy.toInt())
                val t = yy - a
                var s = 0f
                for (x in x0 until x1) s += ink[a * w + x] * (1 - t) + ink[(a + 1) * w + x] * t
                s / (x1 - x0)
            }
        }
        val shift = FloatArray(COLS * rows)
        val trust = FloatArray(COLS * rows)
        val half = h * 3 / (2 * rows)
        for (c in 0 until COLS - 1) for (r in 0 until rows) {
            val mid = (r + 0.5f) * h / rows
            val a = max(MAX_SHIFT + 1, (mid - half).toInt())
            val b = min(h - MAX_SHIFT - 2, (mid + half).toInt())
            if (b - a < 12) continue
            val scores = FloatArray(2 * MAX_SHIFT + 1) { k -> correlation(prof[c], prof[c + 1], a, b, k - MAX_SHIFT) }
            val k = scores.indices.maxBy { scores[it] }
            if (scores[k] < 0.45f) continue
            val inner = k > 0 && k < scores.size - 1
            val den = if (inner) scores[k - 1] - 2 * scores[k] + scores[k + 1] else 0f
            val sub = if (abs(den) < 1e-6f) 0f else (0.5f * (scores[k - 1] - scores[k + 1]) / den).coerceIn(-0.5f, 0.5f)
            shift[r * COLS + c] = k - MAX_SHIFT + sub
            trust[r * COLS + c] = (scores[k] - 0.4f) * (if (inner) 2f else 0.7f)
        }
        // Glattes Feld, dessen waagrechte Differenzen den Messungen folgen (Gauß-Seidel)
        val d = FloatArray(COLS * rows)
        repeat(400) {
            for (r in 0 until rows) for (c in 0 until COLS) {
                val i = r * COLS + c
                // Ober- und Unterkante sind schon gerade gezogen; dort zählt der Anker stark.
                val anchor = if (r == 0 || r == rows - 1) 0.05f else 0.002f
                var num = 0f
                var den = anchor
                if (c > 0) { val t = trust[i - 1] + 0.05f; num += t * d[i - 1] + trust[i - 1] * shift[i - 1]; den += t }
                if (c < COLS - 1) { val t = trust[i] + 0.05f; num += t * d[i + 1] - trust[i] * shift[i]; den += t }
                if (r > 0) { num += 0.35f * d[i - COLS]; den += 0.35f }
                if (r < rows - 1) { num += 0.35f * d[i + COLS]; den += 0.35f }
                d[i] = num / den
            }
        }
        return d
    }

    private fun correlation(p: FloatArray, q: FloatArray, a: Int, b: Int, s: Int): Float {
        var mp = 0f
        var mq = 0f
        val n = b - a
        for (y in a until b) { mp += p[y]; mq += q[y + s] }
        mp /= n
        mq /= n
        var pq = 0f
        var pp = 0f
        var qq = 0f
        for (y in a until b) {
            val u = p[y] - mp
            val v = q[y + s] - mq
            pq += u * v; pp += u * u; qq += v * v
        }
        // Fast leere Bereiche liefern keine Aussage.
        if (pp < n * 0.8f || qq < n * 0.8f) return 0f
        return pq / sqrt(pp * qq)
    }
}
