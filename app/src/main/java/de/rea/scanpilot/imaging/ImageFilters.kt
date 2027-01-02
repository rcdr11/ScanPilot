package de.rea.scanpilot.imaging

import android.graphics.Bitmap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

enum class ScanFilter(val label: String) {
    ORIGINAL("Original"),
    AUTO("Auto-Farbe"),
    ENHANCED("Dokument"),
    GRAYSCALE("Graustufen"),
    BW("Schwarzweiß"),
    WHITEBOARD("Whiteboard"),
}

/**
 * Eigene Filter-Pipeline. Alle Filter arbeiten auf einem IntArray (ARGB) und
 * liefern eine neue Bitmap; die Quelle bleibt unverändert.
 */
object ImageFilters {

    /** Filter und anschließend Helligkeit/Kontrast (-100..100). */
    fun apply(src: Bitmap, filter: ScanFilter, brightness: Int, contrast: Int): Bitmap {
        val filtered = apply(src, filter)
        if (brightness == 0 && contrast == 0) return filtered
        val gain = 1f + contrast / 100f
        val offset = brightness * 1.28f
        val lut = IntArray(256) { (((it - 128) * gain) + 128 + offset).roundToInt().coerceIn(0, 255) }
        val w = filtered.width
        val h = filtered.height
        val px = pixels(filtered)
        for (i in px.indices) {
            val c = px[i]
            px[i] = rgb(lut[(c shr 16) and 0xFF], lut[(c shr 8) and 0xFF], lut[c and 0xFF])
        }
        filtered.setPixels(px, 0, w, 0, 0, w, h)
        return filtered
    }

    fun apply(src: Bitmap, filter: ScanFilter): Bitmap = when (filter) {
        ScanFilter.ORIGINAL -> src.copy(Bitmap.Config.ARGB_8888, true)
        ScanFilter.AUTO -> autoColor(src)
        ScanFilter.ENHANCED -> enhanced(src)
        ScanFilter.GRAYSCALE -> grayscale(src)
        ScanFilter.BW -> blackWhite(src)
        ScanFilter.WHITEBOARD -> whiteboard(src)
    }

    /** Tonwertkorrektur je Kanal (0,5 %–99,5 %) plus leichte Sättigung. */
    private fun autoColor(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = pixels(src)
        val hr = IntArray(256)
        val hg = IntArray(256)
        val hb = IntArray(256)
        for (c in px) {
            hr[(c shr 16) and 0xFF]++
            hg[(c shr 8) and 0xFF]++
            hb[c and 0xFF]++
        }
        val lr = levelsLut(hr, px.size)
        val lg = levelsLut(hg, px.size)
        val lb = levelsLut(hb, px.size)
        for (i in px.indices) {
            val c = px[i]
            val r = lr[(c shr 16) and 0xFF]
            val g = lg[(c shr 8) and 0xFF]
            val b = lb[c and 0xFF]
            px[i] = saturate(r, g, b, 1.15f)
        }
        return bitmap(px, w, h)
    }

    private fun grayscale(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = pixels(src)
        val hist = IntArray(256)
        for (i in px.indices) {
            val l = luma(px[i])
            px[i] = l
            hist[l]++
        }
        val lut = levelsLut(hist, px.size)
        for (i in px.indices) {
            val l = lut[px[i]]
            px[i] = gray(l)
        }
        return bitmap(px, w, h)
    }

    /** Schatten und Farbstich entfernen, Papier weiß, Schrift kräftig; gedruckte Farben und Flächen bleiben. */
    private fun enhanced(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = Illumination.normalize(Raster(src)).px
        val curve = inkCurve(px)
        forRows(h) { y ->
            for (i in y * w until (y + 1) * w) {
                val c = px[i]
                val l = luma(c)
                // Alle Kanäle gemeinsam ändern, damit der Farbton gleich bleibt.
                val k = if (l == 0) 0f else curve[l] / l
                px[i] = rgb(tone(c shr 16, k), tone(c shr 8, k), tone(c, k))
            }
        }
        return bitmap(px, w, h)
    }

    private fun tone(channel: Int, k: Float) = ((channel and 0xFF) * k).roundToInt().coerceAtMost(255)

    /**
     * Papierkorn verschwindet im Weiß, der Rest bleibt fast geradlinig. Der Schwarzpunkt richtet sich nach der Schrift:
     * Blasser Druck (Kassenbon) wird dunkler, kräftiger bleibt, wie er ist.
     */
    private fun inkCurve(px: IntArray): FloatArray {
        val hist = IntArray(256)
        for (c in px) hist[luma(c)]++
        var ink = 0
        for (v in 0 until 190) ink += hist[v]
        var black = 0
        var seen = 0
        while (black < 190 && seen + hist[black] < ink * 0.3f) { seen += hist[black]; black++ }
        val low = if (ink < px.size / 2000) 20 else (black * 0.8f).toInt().coerceIn(20, 80)
        return FloatArray(256) { ((it - low) * 255f / (WHITE_FROM - low)).coerceIn(0f, 255f) }
    }

    /** Wie „Dokument“, aber mit kräftigeren Markerfarben. */
    private fun whiteboard(src: Bitmap): Bitmap {
        val out = enhanced(src)
        val px = pixels(out)
        for (i in px.indices) {
            val c = px[i]
            px[i] = saturate((c shr 16) and 0xFF, (c shr 8) and 0xFF, c and 0xFF, 1.5f)
        }
        out.setPixels(px, 0, out.width, 0, 0, out.width, out.height)
        return out
    }

    /** Adaptiver Schwellwert (Bradley) auf beleuchtungskorrigierter Helligkeit. */
    private fun blackWhite(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val even = Illumination.normalize(Raster(src))
        val px = even.px
        val lum = IntArray(px.size) { luma(px[it]) }
        // Integralbild; Überläufe sind unkritisch, da jede Fenstersumme in Int passt.
        val integral = IntArray((w + 1) * (h + 1))
        for (y in 1..h) {
            var rowSum = 0
            for (x in 1..w) {
                rowSum += lum[(y - 1) * w + (x - 1)]
                integral[y * (w + 1) + x] = integral[(y - 1) * (w + 1) + x] + rowSum
            }
        }
        val s = max(8, w / 14) / 2
        val t = 0.13f
        for (y in 0 until h) {
            val y1 = max(0, y - s)
            val y2 = min(h - 1, y + s)
            val row = min(even.gh - 1, y * even.gh / h) * even.gw
            for (x in 0 until w) {
                // Dunkle Balken bleiben schwarz; helle Schrift auf farbigem Grund wird schwarz auf weiß lesbar.
                val ground = even.ground[row + min(even.gw - 1, x * even.gw / w)] * 255
                if (ground < DARK_GROUND) { px[y * w + x] = if (lum[y * w + x] < (ground + 255) / 2) BLACK else WHITE; continue }
                if (ground < LIGHT_GROUND && lum[y * w + x] > ground * 1.14f) { px[y * w + x] = BLACK; continue }
                val x1 = max(0, x - s)
                val x2 = min(w - 1, x + s)
                val count = (x2 - x1 + 1) * (y2 - y1 + 1)
                val sum = integral[(y2 + 1) * (w + 1) + (x2 + 1)] - integral[y1 * (w + 1) + (x2 + 1)] -
                    integral[(y2 + 1) * (w + 1) + x1] + integral[y1 * (w + 1) + x1]
                val v = lum[y * w + x]
                px[y * w + x] = if (v.toLong() * count < (sum.toLong() * (1f - t)).toLong()) BLACK else WHITE
            }
        }
        return bitmap(px, w, h)
    }

    private fun levelsLut(hist: IntArray, total: Int): IntArray {
        val cut = (total * 0.005f).toInt()
        var low = 0
        var acc = 0
        while (low < 255 && acc + hist[low] <= cut) { acc += hist[low]; low++ }
        var high = 255
        acc = 0
        while (high > 0 && acc + hist[high] <= cut) { acc += hist[high]; high-- }
        if (high - low < 32) return IntArray(256) { it }
        return IntArray(256) { ((it - low) * 255f / (high - low)).roundToInt().coerceIn(0, 255) }
    }


    private fun saturate(r: Int, g: Int, b: Int, amount: Float): Int {
        val l = (r * 299 + g * 587 + b * 114) / 1000f
        return rgb(
            (l + (r - l) * amount).roundToInt().coerceIn(0, 255),
            (l + (g - l) * amount).roundToInt().coerceIn(0, 255),
            (l + (b - l) * amount).roundToInt().coerceIn(0, 255),
        )
    }

    private fun luma(c: Int) =
        ((((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000)

    private fun rgb(r: Int, g: Int, b: Int) = (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    private fun gray(l: Int) = rgb(l, l, l)

    private fun pixels(b: Bitmap): IntArray {
        val a = IntArray(b.width * b.height)
        b.getPixels(a, 0, b.width, 0, 0, b.width, b.height)
        return a
    }

    private fun bitmap(px: IntArray, w: Int, h: Int): Bitmap =
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply { setPixels(px, 0, w, 0, 0, w, h) }

    /** Ab hier ist es Papier. */
    private const val WHITE_FROM = 244
    private const val DARK_GROUND = 125
    private const val LIGHT_GROUND = 205
    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}
