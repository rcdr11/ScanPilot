package de.rea.scanpilot.ui.editor

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.imaging.BitmapIO
import de.rea.scanpilot.ocr.OcrResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class Tool(val label: String) {
    REPLACE("Text ändern"), PEN("Stift"), MARKER("Marker"), ERASER("Radierer"), TEXT("Text einfügen"), SIGNATURE("Unterschrift"),
}

/** Erkannte Textzeile, Koordinaten relativ zur Seite (0..1). */
data class TextLine(val index: Int, val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    fun contains(p: Offset, slack: Float) = p.x in left - slack..right + slack && p.y in top - slack..bottom + slack
}

/** Alle Koordinaten und Größen sind relativ zur Bildbreite/-höhe (0..1), damit sie auflösungsunabhängig sind. */
sealed interface Mark {
    data class Stroke(val points: List<Offset>, val color: Color, val width: Float, val tool: Tool) : Mark
    data class Label(val position: Offset, val text: String, val color: Color, val size: Float) : Mark
    data class Signature(val center: Offset, val width: Float) : Mark

    /** Vorhandene Textzeile im Scan ersetzen: Fläche in Papierfarbe abdecken, neuen Text in Schriftfarbe setzen. */
    data class Replace(val line: TextLine, val text: String, val background: Color, val ink: Color) : Mark
}

class EditorViewModel(private val c: AppContainer, private val docId: String, private val pageId: String) : ViewModel() {
    val image = MutableStateFlow<Bitmap?>(null)
    val signature = MutableStateFlow<Bitmap?>(null)
    val marks = MutableStateFlow<List<Mark>>(emptyList())
    val saving = MutableStateFlow(false)
    val hasExistingOverlay = c.store.get(docId)?.pages?.find { it.id == pageId }?.hasOverlay == true
    val lines = MutableStateFlow<List<TextLine>>(emptyList())

    init {
        viewModelScope.launch(Dispatchers.IO) {
            image.value = BitmapIO.decodeFile(c.store.finalFile(docId, pageId), maxSide = 2000)
            signature.value = c.signatures.load()
            OcrResult.read(c.store.ocrFile(docId, pageId))?.let { ocr ->
                lines.value = ocr.lines.mapIndexed { i, l ->
                    TextLine(i, l.text, l.left.toFloat() / ocr.width, l.top.toFloat() / ocr.height, l.right.toFloat() / ocr.width, l.bottom.toFloat() / ocr.height)
                }
            }
        }
    }

    /**
     * Papierfarbe um einen Punkt bzw. Bereich (Magic eraser): Median der helleren Hälfte der Pixel,
     * damit Text, Linien oder Flecken die Farbe nicht verfälschen.
     */
    fun paperColor(left: Float, top: Float, right: Float, bottom: Float): Color {
        val bmp = image.value ?: return Color.White
        val pad = 0.012f
        val x0 = ((left - pad) * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val x1 = ((right + pad) * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
        val y0 = ((top - pad) * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val y1 = ((bottom + pad) * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
        val px = IntArray((x1 - x0) * (y1 - y0))
        bmp.getPixels(px, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0)
        val sorted = px.sortedBy { luma(it) }
        val bright = sorted.subList(sorted.size / 2, sorted.size)
        return medianColor(bright)
    }

    /** Schriftfarbe einer Zeile: Median der dunkelsten Pixel im Zeilenrechteck. */
    fun inkColor(line: TextLine): Color {
        val bmp = image.value ?: return Color.Black
        val x0 = (line.left * bmp.width).toInt().coerceIn(0, bmp.width - 1)
        val x1 = (line.right * bmp.width).toInt().coerceIn(x0 + 1, bmp.width)
        val y0 = (line.top * bmp.height).toInt().coerceIn(0, bmp.height - 1)
        val y1 = (line.bottom * bmp.height).toInt().coerceIn(y0 + 1, bmp.height)
        val px = IntArray((x1 - x0) * (y1 - y0))
        bmp.getPixels(px, 0, x1 - x0, x0, y0, x1 - x0, y1 - y0)
        val sorted = px.sortedBy { luma(it) }
        return medianColor(sorted.subList(0, (sorted.size / 10).coerceAtLeast(1)))
    }

    private fun luma(c: Int) = ((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114

    private fun medianColor(px: List<Int>): Color {
        fun ch(shift: Int) = px.map { (it shr shift) and 0xFF }.sorted()[px.size / 2]
        return Color(ch(16), ch(8), ch(0))
    }

    fun reloadSignature() = viewModelScope.launch(Dispatchers.IO) { signature.value = c.signatures.load() }

    fun add(mark: Mark) { marks.value = marks.value + mark }
    fun undo() { marks.value = marks.value.dropLast(1) }

    fun clearAll(onDone: () -> Unit) = viewModelScope.launch {
        saving.value = true
        c.repository.clearOverlay(docId, pageId)
        saving.value = false
        onDone()
    }

    fun save(onDone: () -> Unit) = viewModelScope.launch {
        if (marks.value.isEmpty()) { onDone(); return@launch }
        saving.value = true
        val overlay = withContext(Dispatchers.Default) { renderOverlay() }
        c.repository.saveOverlay(docId, pageId, overlay)
        overlay.recycle()
        // Geänderte Zeilen auch in Textebene, Suche und Exporte übernehmen.
        val replaced = marks.value.filterIsInstance<Mark.Replace>().associate { it.line.index to it.text }
        if (replaced.isNotEmpty()) c.repository.replaceOcrLines(docId, pageId, replaced)
        saving.value = false
        onDone()
    }

    /** Zeichnet alle Markierungen in voller Auflösung auf die (ggf. vorhandene) Anmerkungsebene. */
    private fun renderOverlay(): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(c.store.processedFile(docId, pageId).absolutePath, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        val existing = c.store.overlayFile(docId, pageId).takeIf { it.exists() }?.let {
            BitmapFactory.decodeFile(it.absolutePath, BitmapFactory.Options().apply { inMutable = true })
        }
        val overlay = if (existing != null && existing.width == w && existing.height == h) existing
        else Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(overlay)
        val sig = signature.value
        for (mark in marks.value) when (mark) {
            is Mark.Stroke -> {
                val paint = strokePaint(mark, w.toFloat())
                val path = Path()
                mark.points.forEachIndexed { i, p ->
                    if (i == 0) path.moveTo(p.x * w, p.y * h) else path.lineTo(p.x * w, p.y * h)
                }
                if (mark.points.size == 1) path.lineTo(mark.points[0].x * w + 0.1f, mark.points[0].y * h)
                canvas.drawPath(path, paint)
            }
            is Mark.Label -> {
                val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = mark.color.toArgb()
                    textSize = mark.size * w
                }
                mark.text.lines().forEachIndexed { i, line ->
                    canvas.drawText(line, mark.position.x * w, mark.position.y * h + i * paint.textSize * 1.2f, paint)
                }
            }
            is Mark.Replace -> drawReplacement(canvas, mark, w.toFloat(), h.toFloat())
            is Mark.Signature -> if (sig != null) {
                val sw = mark.width * w
                val sh = sw * sig.height / sig.width
                val cx = mark.center.x * w
                val cy = mark.center.y * h
                canvas.drawBitmap(sig, null, RectF(cx - sw / 2, cy - sh / 2, cx + sw / 2, cy + sh / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            }
        }
        return overlay
    }

    companion object {
        /** Gemeinsam für Vorschau (Compose) und Speichern (volle Auflösung). */
        fun drawReplacement(canvas: Canvas, mark: Mark.Replace, w: Float, h: Float) {
            val l = mark.line
            val boxH = (l.bottom - l.top) * h
            val pad = boxH * 0.18f
            val rect = RectF(l.left * w - pad, l.top * h - pad, l.right * w + pad, l.bottom * h + pad)
            canvas.drawRect(rect, Paint().apply { color = mark.background.toArgb() })
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = mark.ink.toArgb()
                textSize = boxH * 0.92f
            }
            val available = (l.right - l.left) * w
            val measured = paint.measureText(mark.text)
            if (measured > available && measured > 0f) paint.textScaleX = available / measured
            canvas.drawText(mark.text, l.left * w, l.bottom * h - boxH * 0.18f, paint)
        }

        fun strokePaint(mark: Mark.Stroke, imageWidth: Float) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            strokeCap = if (mark.tool == Tool.MARKER) Paint.Cap.SQUARE else Paint.Cap.ROUND
            strokeWidth = mark.width * imageWidth
            color = mark.color.toArgb()
        }
    }
}
