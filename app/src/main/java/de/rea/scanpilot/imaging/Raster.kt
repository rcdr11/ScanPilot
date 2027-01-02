package de.rea.scanpilot.imaging

import android.graphics.Bitmap
import java.nio.ByteBuffer
import java.util.stream.IntStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Zeilen auf alle Kerne verteilt bearbeiten; [row] darf nur in seine eigene Zeile schreiben. */
internal fun forRows(count: Int, row: (Int) -> Unit) = IntStream.range(0, count).parallel().forEach { row(it) }

/** Farbbild als ARGB-Feld; Grundlage der Bildverarbeitung, damit sie ohne Android-Klassen testbar bleibt. */
class Raster(val w: Int, val h: Int, val px: IntArray) {

    constructor(bmp: Bitmap) : this(
        bmp.width, bmp.height,
        IntArray(bmp.width * bmp.height).also { bmp.getPixels(it, 0, bmp.width, 0, 0, bmp.width, bmp.height) },
    )

    fun toBitmap(): Bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { it.setPixels(px, 0, w, 0, 0, w, h) }

    /** Bilineare Abtastung; Koordinaten beziehen sich auf Pixelmitten. Außerhalb zählt der Randpixel. */
    fun sample(x: Float, y: Float): Int {
        val cx = x.coerceIn(0f, w - 1f)
        val cy = y.coerceIn(0f, h - 1f)
        val x0 = cx.toInt()
        val y0 = cy.toInt()
        val x1 = min(w - 1, x0 + 1)
        val y1 = min(h - 1, y0 + 1)
        val fx = ((cx - x0) * 256).toInt()
        val fy = ((cy - y0) * 256).toInt()
        val a = px[y0 * w + x0]
        val b = px[y0 * w + x1]
        val c = px[y1 * w + x0]
        val d = px[y1 * w + x1]
        val wa = (256 - fx) * (256 - fy)
        val wb = fx * (256 - fy)
        val wc = (256 - fx) * fy
        val wd = fx * fy
        val r = (red(a) * wa + red(b) * wb + red(c) * wc + red(d) * wd + 32768) shr 16
        val g = (green(a) * wa + green(b) * wb + green(c) * wc + green(d) * wd + 32768) shr 16
        val bl = (blue(a) * wa + blue(b) * wb + blue(c) * wc + blue(d) * wd + 32768) shr 16
        return argb(r, g, bl)
    }

    /** Mittlere Farbe (Median je Kanal); bei einer Textseite die des Papiers. */
    fun tone(): Int {
        val hist = Array(3) { IntArray(256) }
        for (c in px) { hist[0][red(c)]++; hist[1][green(c)]++; hist[2][blue(c)]++ }
        return argb(median(hist[0], px.size), median(hist[1], px.size), median(hist[2], px.size))
    }

    private val overview by lazy { shrink(OVERVIEW) }

    /** Flächentreu auf höchstens [maxSide] verkleinern (Mittelung statt Abtastung, damit nichts flimmert). */
    fun shrink(maxSide: Int): Raster {
        val longest = max(w, h)
        if (longest <= maxSide) return this
        // Mehrere kleine Ansichten desselben Fotos entstehen aus einer gemeinsamen Zwischenstufe.
        if (longest > OVERVIEW * 1.4f && maxSide < OVERVIEW * 0.75f) return overview.shrink(maxSide)
        val nw = max(1, (w.toLong() * maxSide / longest).toInt())
        val nh = max(1, (h.toLong() * maxSide / longest).toInt())
        return resizeArea(nw, nh)
    }

    /** Im Uhrzeigersinn um 90, 180 oder 270 Grad gedreht. */
    fun rotated(degrees: Int): Raster = when (degrees) {
        90 -> Raster(h, w, IntArray(w * h) { i -> px[(h - 1 - i % h) * w + i / h] })
        180 -> Raster(w, h, IntArray(w * h) { px[w * h - 1 - it] })
        270 -> Raster(h, w, IntArray(w * h) { i -> px[(i % h) * w + w - 1 - i / h] })
        else -> this
    }

    fun resizeArea(nw: Int, nh: Int): Raster {
        val out = IntArray(nw * nh)
        forRows(nh) { y ->
            val y0 = (y.toLong() * h / nh).toInt()
            val y1 = max(y0 + 1, ((y + 1L) * h / nh).toInt())
            for (x in 0 until nw) {
                val x0 = (x.toLong() * w / nw).toInt()
                val x1 = max(x0 + 1, ((x + 1L) * w / nw).toInt())
                var r = 0
                var g = 0
                var b = 0
                for (yy in y0 until y1) for (xx in x0 until x1) {
                    val c = px[yy * w + xx]
                    r += red(c); g += green(c); b += blue(c)
                }
                val n = (y1 - y0) * (x1 - x0)
                out[y * nw + x] = argb(r / n, g / n, b / n)
            }
        }
        return Raster(nw, nh, out)
    }

    /** Eine Farbebene des Kamerabilds; [step] ist der Abstand benachbarter Werte in Byte. */
    class Plane(val data: ByteBuffer, val rowStride: Int, val step: Int) {
        operator fun get(x: Int, y: Int) = data.get(y * rowStride + x * step).toInt() and 0xFF
    }

    companion object {
        private const val OVERVIEW = 1800

        /**
         * Kamera-Einzelbild (YUV 4:2:0) auf höchstens [maxSide] verkleinern und aufrecht drehen.
         * [rotation] ist die Drehung im Uhrzeigersinn, die das Bild aufrecht macht.
         */
        fun fromCamera(y: Plane, u: Plane, v: Plane, width: Int, height: Int, rotation: Int, maxSide: Int): Raster {
            val step = max(1, (max(width, height) + maxSide - 1) / maxSide)
            val w = width / step
            val h = height / step
            return Raster(w, h, IntArray(w * h) { i ->
                val px = i % w * step
                val py = i / w * step
                val l = y[px, py]
                val cb = u[px / 2, py / 2] - 128
                val cr = v[px / 2, py / 2] - 128
                argb(
                    (l + 1.402f * cr).toInt().coerceIn(0, 255),
                    (l - 0.344f * cb - 0.714f * cr).toInt().coerceIn(0, 255),
                    (l + 1.772f * cb).toInt().coerceIn(0, 255),
                )
            }).rotated(rotation)
        }

        fun median(hist: IntArray, n: Int): Int {
            var seen = 0
            for (v in hist.indices) { seen += hist[v]; if (seen * 2 > n) return v }
            return hist.size - 1
        }

        fun red(c: Int) = (c shr 16) and 0xFF
        fun green(c: Int) = (c shr 8) and 0xFF
        fun blue(c: Int) = c and 0xFF
        fun argb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
        fun luma(c: Int) = (red(c) * 299 + green(c) * 587 + blue(c) * 114) / 1000

        /**
         * „Papierähnlichkeit": hell UND farblos ergibt hohe Werte. Holz, Haut und farbige Tische fallen damit
         * deutlich unter Papier, auch wenn sie genauso hell sind.
         */
        fun whiteness(c: Int): Int {
            val hi = max(red(c), max(green(c), blue(c)))
            val lo = min(red(c), min(green(c), blue(c)))
            return max(0, 2 * lo - hi)
        }

        /** Hauttypischer Farbton (rötlich); Holz liegt gelblicher. */
        fun isSkin(c: Int): Boolean {
            val r = red(c)
            val g = green(c)
            val b = blue(c)
            val hi = max(r, max(g, b))
            val lo = min(r, min(g, b))
            if (r != hi || hi < 35 || (hi - lo) * 100 < hi * 20) return false
            // Farbton: Abstand zu Rot höchstens etwa 24 Grad.
            return abs(g - b) * 100 < (hi - lo) * 40
        }

        /** Schwacher Hautton, wie am Rand eines Fingers, wo sich Haut und Papier mischen. */
        fun isReddish(c: Int): Boolean {
            val r = red(c)
            val hi = max(r, max(green(c), blue(c)))
            val lo = min(r, min(green(c), blue(c)))
            return r == hi && (hi - lo) * 100 >= hi * 9 && abs(green(c) - blue(c)) * 100 < (hi - lo) * 65
        }

        /** Farbe unter neutralem Licht: [paper] ist, was das leere Papier im selben Licht zeigt. */
        fun balanced(c: Int, paper: Int): Int {
            val top = max(red(paper), max(green(paper), blue(paper))).coerceAtLeast(1)
            fun scale(v: Int, white: Int) = min(255, v * top / max(white, top / 3).coerceAtLeast(1))
            return argb(scale(red(c), red(paper)), scale(green(c), green(paper)), scale(blue(c), blue(paper)))
        }

        /** Hautton, gemessen an der Papierfarbe: Im blauen Tageslicht wirkt Haut sonst grau, im Lampenlicht Papier rötlich. */
        fun isSkin(c: Int, paper: Int) = isSkin(balanced(c, paper))
    }
}

/** Projektive Abbildung zwischen zwei Vierecken. */
class Homography private constructor(private val m: DoubleArray) {
    fun x(px: Double, py: Double) = (m[0] * px + m[1] * py + m[2]) / (m[6] * px + m[7] * py + 1)
    fun y(px: Double, py: Double) = (m[3] * px + m[4] * py + m[5]) / (m[6] * px + m[7] * py + 1)
    fun map(p: Pt) = Pt(x(p.x.toDouble(), p.y.toDouble()).toFloat(), y(p.x.toDouble(), p.y.toDouble()).toFloat())

    companion object {
        fun between(from: List<Pt>, to: List<Pt>): Homography {
            val a = Array(8) { DoubleArray(9) }
            for (i in 0..3) {
                val x = from[i].x.toDouble()
                val y = from[i].y.toDouble()
                val u = to[i].x.toDouble()
                val v = to[i].y.toDouble()
                a[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
                a[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
            }
            for (c in 0..7) {
                val p = (c..7).maxBy { abs(a[it][c]) }
                val t = a[p]; a[p] = a[c]; a[c] = t
                require(abs(a[c][c]) > 1e-12) { "Entartetes Viereck" }
                for (r in 0..7) if (r != c) {
                    val f = a[r][c] / a[c][c]
                    if (f != 0.0) for (k in c..8) a[r][k] -= f * a[c][k]
                }
            }
            return Homography(DoubleArray(8) { a[it][8] / a[it][it] })
        }
    }
}
