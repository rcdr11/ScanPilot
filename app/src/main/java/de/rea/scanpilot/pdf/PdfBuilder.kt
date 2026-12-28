package de.rea.scanpilot.pdf

import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.encryption.AccessPermission
import com.tom_roush.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType1Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import com.tom_roush.pdfbox.util.Matrix
import de.rea.scanpilot.data.DocumentStore
import de.rea.scanpilot.data.ScanDocument
import de.rea.scanpilot.imaging.BitmapIO
import de.rea.scanpilot.ocr.OcrResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

enum class CompressionLevel(val label: String, val maxSide: Int, val quality: Float) {
    HIGH("Hohe Qualität", 3508, 0.9f),
    MEDIUM("Ausgewogen", 2200, 0.72f),
    LOW("Kleinste Datei", 1400, 0.5f),
}

enum class PageSize(val label: String) {
    A4("A4"),
    LETTER("US Letter"),
    FIT("An Bild anpassen"),
}

data class PdfOptions(
    val compression: CompressionLevel = CompressionLevel.MEDIUM,
    val pageSize: PageSize = PageSize.A4,
    val password: String? = null,
    val searchable: Boolean = true,
)

/** Baut aus den Seitenbildern ein PDF mit unsichtbarer, durchsuchbarer Textebene. */
class PdfBuilder(private val store: DocumentStore) {

    suspend fun build(doc: ScanDocument, options: PdfOptions, out: File): File = withContext(Dispatchers.IO) {
        out.parentFile?.mkdirs()
        PDDocument().use { pd ->
            val font = PDType1Font.HELVETICA
            val encoder = SafeEncoder(font)
            for (page in doc.pages) {
                val bmp = BitmapIO.decodeFile(store.finalFile(doc.id, page.id), options.compression.maxSide)
                val landscape = bmp.width > bmp.height
                val rect = when (options.pageSize) {
                    PageSize.A4 -> if (landscape) PDRectangle(841.89f, 595.28f) else PDRectangle(595.28f, 841.89f)
                    PageSize.LETTER -> if (landscape) PDRectangle(792f, 612f) else PDRectangle(612f, 792f)
                    PageSize.FIT -> PDRectangle(595.28f, 595.28f * bmp.height / bmp.width)
                }
                val pdPage = PDPage(rect)
                pd.addPage(pdPage)
                val scale = minOf(rect.width / bmp.width, rect.height / bmp.height)
                val dw = bmp.width * scale
                val dh = bmp.height * scale
                val dx = (rect.width - dw) / 2f
                val dy = (rect.height - dh) / 2f
                val image = JPEGFactory.createFromImage(pd, bmp, options.compression.quality)
                bmp.recycle()
                PDPageContentStream(pd, pdPage).use { cs ->
                    cs.drawImage(image, dx, dy, dw, dh)
                    if (options.searchable) {
                        val ocr = OcrResult.read(store.ocrFile(doc.id, page.id))
                        if ((page.textEdited || page.aiText) && page.ocrText != null) {
                            writePlainTextLayer(cs, font, encoder, page.plainText, dx, dy, dw, dh)
                        } else if (ocr != null) {
                            writeTextLayer(cs, font, encoder, ocr, dx, dy, dw, dh)
                        }
                    }
                }
            }
            options.password?.takeIf { it.isNotEmpty() }?.let { pw ->
                val policy = StandardProtectionPolicy(pw, pw, AccessPermission())
                policy.encryptionKeyLength = 256
                pd.protect(policy)
            }
            pd.save(out)
        }
        out
    }

    private fun writeTextLayer(
        cs: PDPageContentStream, font: PDFont, encoder: SafeEncoder, ocr: OcrResult,
        dx: Float, dy: Float, dw: Float, dh: Float,
    ) {
        val sx = dw / ocr.width
        val sy = dh / ocr.height
        cs.beginText()
        cs.setRenderingMode(RenderingMode.NEITHER)
        for (line in ocr.lines) {
            val text = encoder.sanitize(line.text)
            if (text.isBlank()) continue
            val boxH = (line.bottom - line.top) * sy
            val boxW = (line.right - line.left) * sx
            val fontSize = (boxH * 0.85f).coerceAtLeast(1f)
            val textW = font.getStringWidth(text) / 1000f * fontSize
            cs.setFont(font, fontSize)
            cs.setHorizontalScaling(if (textW > 0f) boxW / textW * 100f else 100f)
            val x = dx + line.left * sx
            val baseline = dy + dh - line.bottom * sy + boxH * 0.2f
            cs.setTextMatrix(Matrix.getTranslateInstance(x, baseline))
            cs.showText(text)
        }
        cs.endText()
    }

    /** Für von Hand korrigierten oder von Claude gelesenen Text (ohne Positionen): zeilenweise von oben, ebenfalls unsichtbar. */
    private fun writePlainTextLayer(
        cs: PDPageContentStream, font: PDFont, encoder: SafeEncoder, text: String,
        dx: Float, dy: Float, dw: Float, dh: Float,
    ) {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.isEmpty()) return
        val lineH = (dh / (lines.size + 2)).coerceIn(4f, 14f)
        cs.beginText()
        cs.setRenderingMode(RenderingMode.NEITHER)
        cs.setFont(font, lineH * 0.8f)
        lines.forEachIndexed { i, raw ->
            val y = dy + dh - lineH * (i + 1)
            if (y < dy) return@forEachIndexed
            cs.setTextMatrix(Matrix.getTranslateInstance(dx + 8f, y))
            cs.showText(encoder.sanitize(raw).take(400))
        }
        cs.endText()
    }

    /** Standardschriften kennen nur WinAnsi; nicht darstellbare Zeichen werden ersetzt. */
    private class SafeEncoder(private val font: PDFont) {
        private val cache = HashMap<Char, Boolean>()
        fun sanitize(s: String): String = buildString {
            for (c in s) {
                if (c == '\t') { append(' '); continue }
                if (c.isISOControl()) continue
                val ok = cache.getOrPut(c) { runCatching { font.encode(c.toString()) }.isSuccess }
                append(if (ok) c else '?')
            }
        }
    }
}
