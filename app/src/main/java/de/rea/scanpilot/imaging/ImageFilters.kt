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

    /** Schatten/ungleichmäßige Beleuchtung entfernen, Farbe behalten, Kontrast anheben. */
    private fun enhanced(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = normalizeIllumination(src)
        for (i in px.indices) {
            val c = px[i]
            px[i] = rgb(
                paperContrast((c shr 16) and 0xFF),
                paperContrast((c shr 8) and 0xFF),
                paperContrast(c and 0xFF),
            )
        }
        return bitmap(px, w, h)
    }

    /** Hintergrund weiß, Markerfarben kräftig. */
    private fun whiteboard(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = normalizeIllumination(src)
        for (i in px.indices) {
            val c = px[i]
            var r = (c shr 16) and 0xFF
            var g = (c shr 8) and 0xFF
            var b = c and 0xFF
            if (min(r, min(g, b)) > 215) {
                r = 255; g = 255; b = 255
                px[i] = rgb(r, g, b)
            } else {
                px[i] = saturate(contrast(r), contrast(g), contrast(b), 1.6f)
            }
        }
        return bitmap(px, w, h)
    }

    /** Adaptiver Schwellwert (Bradley) auf beleuchtungskorrigierter Helligkeit. */
    private fun blackWhite(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val px = normalizeIllumination(src)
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
            for (x in 0 until w) {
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

    /**
     * Schätzt den Papierhintergrund (stark verkleinert, Schrift per Maximumfilter entfernt,
     * weichgezeichnet) und teilt jedes Pixel dadurch. Ergebnis: gleichmäßig helles Papier.
     */
    private fun normalizeIllumination(src: Bitmap): IntArray {
        val w = src.width
        val h = src.height
        val sw = max(4, w / 24)
        val sh = max(4, h / 24)
        val small = Bitmap.createScaledBitmap(src, sw, sh, true)
        var sp = pixels(small)
        small.recycle()
        repeat(2) { sp = dilate(sp, sw, sh) }
        sp = boxBlur(sp, sw, sh)
        val bgSmall = bitmap(sp, sw, sh)
        val bg = Bitmap.createScaledBitmap(bgSmall, w, h, true)
        bgSmall.recycle()
        val bgPx = pixels(bg)
        bg.recycle()
        val px = pixels(src)
        for (i in px.indices) {
            val c = px[i]
            val b = bgPx[i]
            px[i] = rgb(
                divide((c shr 16) and 0xFF, (b shr 16) and 0xFF),
                divide((c shr 8) and 0xFF, (b shr 8) and 0xFF),
                divide(c and 0xFF, b and 0xFF),
            )
        }
        return px
    }

    private fun divide(v: Int, bg: Int): Int = min(255, v * 255 / max(bg, 40))

    private fun dilate(src: IntArray, w: Int, h: Int): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val yy = (y + dy).coerceIn(0, h - 1)
                val c = src[yy * w + xx]
                r = max(r, (c shr 16) and 0xFF)
                g = max(g, (c shr 8) and 0xFF)
                b = max(b, c and 0xFF)
            }
            out[y * w + x] = rgb(r, g, b)
        }
        return out
    }

    private fun boxBlur(src: IntArray, w: Int, h: Int, radius: Int = 2): IntArray {
        val out = IntArray(src.size)
        for (y in 0 until h) for (x in 0 until w) {
            var r = 0; var g = 0; var b = 0; var n = 0
            for (dy in -radius..radius) for (dx in -radius..radius) {
                val xx = (x + dx).coerceIn(0, w - 1)
                val yy = (y + dy).coerceIn(0, h - 1)
                val c = src[yy * w + xx]
                r += (c shr 16) and 0xFF; g += (c shr 8) and 0xFF; b += c and 0xFF; n++
            }
            out[y * w + x] = rgb(r / n, g / n, b / n)
        }
        return out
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

    private fun contrast(v: Int): Int = ((v - 28) * 255 / 210).coerceIn(0, 255)

    /** Für Dokumente: alles ab ~220 wird reines Papierweiß, damit auch leichte Schattenreste verschwinden. */
    private fun paperContrast(v: Int): Int = ((v - 35) * 255 / 185).coerceIn(0, 255)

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

    private const val BLACK = 0xFF000000.toInt()
    private const val WHITE = 0xFFFFFFFF.toInt()
}
