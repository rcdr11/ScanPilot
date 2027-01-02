package de.rea.scanpilot.data

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.provider.OpenableColumns
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.imaging.BitmapIO
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.ImageFilters
import de.rea.scanpilot.imaging.ModeProcessor
import de.rea.scanpilot.imaging.PageFlattener
import de.rea.scanpilot.imaging.Raster
import de.rea.scanpilot.imaging.ScanFilter
import de.rea.scanpilot.ocr.OcrEngine
import de.rea.scanpilot.ocr.OcrResult
import de.rea.scanpilot.pdf.DocxWriter
import de.rea.scanpilot.pdf.PdfBuilder
import de.rea.scanpilot.pdf.PdfImporter
import de.rea.scanpilot.pdf.PdfOptions
import de.rea.scanpilot.pdf.PptxWriter
import de.rea.scanpilot.pdf.XlsxWriter
import de.rea.scanpilot.rebuild.RebuiltDocument
import de.rea.scanpilot.rebuild.RebuiltDocxWriter
import de.rea.scanpilot.rebuild.RebuiltPdfWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import kotlin.math.abs

class DocumentRepository(
    private val context: Context,
    val store: DocumentStore,
    private val settings: Settings,
    private val appScope: CoroutineScope,
) {
    private val ocr = OcrEngine(context)
    private val pdfBuilder = PdfBuilder(store)
    private val ocrMutex = Mutex()

    private val _ocrRunning = MutableStateFlow<Set<String>>(emptySet())
    /** IDs der Dokumente, deren Texterkennung gerade läuft. */
    val ocrRunning: StateFlow<Set<String>> = _ocrRunning.asStateFlow()

    val exportDir: File get() = File(context.cacheDir, "exports").apply { mkdirs() }

    // ---------------------------------------------------------------- Anlegen

    suspend fun createFromImages(uris: List<Uri>, mode: ScanMode, title: String? = null, folder: String? = null): String {
        val docId = UUID.randomUUID().toString()
        val pages = withContext(Dispatchers.Default) { processShots(docId, uris, mode) }
        val now = System.currentTimeMillis()
        store.add(ScanDocument(docId, title ?: defaultTitle(mode), now, now, mode, pages, folder = folder))
        if (settings.current.autoOcr || mode == ScanMode.BUSINESS_CARD) recognizeTextAsync(docId)
        return docId
    }

    /**
     * Schneidet eine Aufnahme zu und rechnet sie glatt. Ein aufgeschlagenes Buch ergibt zwei Seiten in Lesereihenfolge.
     * Ausweise, Visitenkarten und Whiteboards werden nur entzerrt.
     */
    suspend fun flattenShot(source: Uri, quad: Quad, mode: ScanMode, spread: Boolean): List<Bitmap> = withContext(Dispatchers.Default) {
        val photo = BitmapIO.decodeUri(context, source, BitmapIO.PHOTO_SIDE).let { bmp -> Raster(bmp).also { bmp.recycle() } }
        if (!spread) {
            return@withContext listOf(PageFlattener.flatten(photo, quad, BitmapIO.MAX_SIDE, flattenOptions(mode)).toBitmap())
        }
        // Im Buchmodus darf auch ein einzelnes Blatt dabei sein; sonst steht schon fest, dass geteilt wird.
        val halves = PageFlattener.flattenSpread(photo, quad, BitmapIO.MAX_SIDE, flattenOptions(mode), force = mode != ScanMode.BOOK)
        val pages = if (halves.sideways && isUpsideDown(halves.pages)) halves.pages.reversed().map { it.rotated(180) } else halves.pages
        pages.map { it.toBitmap() }
    }

    private fun flattenOptions(mode: ScanMode): PageFlattener.Options {
        val paper = mode == ScanMode.AUTO || mode == ScanMode.DOCUMENT || mode == ScanMode.BOOK
        return PageFlattener.Options(unbend = paper && settings.current.unbend, removeFingers = paper && settings.current.removeFingers)
    }

    /**
     * Liest einen Streifen aus der Seitenmitte in beiden Lagen; ohne klaren Unterschied bleibt die Seite, wie sie ist.
     * Eigene Erkennung, damit das Speichern nicht auf die Texterkennung anderer Dokumente wartet.
     */
    private suspend fun isUpsideDown(pages: List<Raster>): Boolean {
        val probe = OcrEngine(context, listOf("deu"))
        return try {
            var upright = 0f
            var flipped = 0f
            for (page in pages) {
                val small = page.shrink(1400)
                val rows = small.h / 5
                val strip = Raster(small.w, rows, small.px.copyOfRange(2 * rows * small.w, 3 * rows * small.w))
                upright += strip.toBitmap().let { b -> probe.readability(b).also { b.recycle() } }
                flipped += strip.rotated(180).toBitmap().let { b -> probe.readability(b).also { b.recycle() } }
                if (abs(flipped - upright) > 40) break
            }
            flipped > upright * 1.2f + 5
        } catch (e: IllegalStateException) {
            false
        } finally {
            probe.close()
        }
    }

    suspend fun importPdf(uri: Uri, folder: String? = null): String {
        val docId = UUID.randomUUID().toString()
        val pages = withContext(Dispatchers.Default) {
            val result = mutableListOf<Page>()
            PdfImporter.render(context, uri) { bmp -> result += storePages(docId, listOf(bmp), ScanFilter.ORIGINAL) }
            result
        }
        val now = System.currentTimeMillis()
        val name = displayName(uri)?.removeSuffix(".pdf")?.removeSuffix(".PDF") ?: defaultTitle(ScanMode.IMPORT)
        store.add(ScanDocument(docId, name, now, now, ScanMode.IMPORT, pages, folder = folder))
        if (settings.current.autoOcr) recognizeTextAsync(docId)
        return docId
    }

    suspend fun addPages(docId: String, uris: List<Uri>) {
        val doc = store.get(docId) ?: return
        val newPages = withContext(Dispatchers.Default) { processShots(docId, uris, doc.mode) }
        // Die Zustimmung galt nur für die bisherigen Seiten.
        store.updateDoc(docId) { it.copy(pages = it.pages + newPages, aiConsent = emptySet()) }
        if (settings.current.autoOcr) recognizeTextAsync(docId)
    }

    /** Verarbeitet die Aufnahmen gruppenweise, damit nie alle Vollbilder gleichzeitig im Speicher liegen. */
    private fun processShots(docId: String, uris: List<Uri>, mode: ScanMode): List<Page> {
        val groupSize = if (mode == ScanMode.ID_CARD) 2 else 1
        return uris.chunked(groupSize).flatMap { group ->
            val shots = group.map { BitmapIO.decodeUri(context, it) }
            storePages(docId, ModeProcessor.process(mode, shots), filterFor(mode))
        }
    }

    private fun storePages(docId: String, bitmaps: List<Bitmap>, filter: ScanFilter): List<Page> = bitmaps.map { bmp ->
        val pageId = UUID.randomUUID().toString()
        BitmapIO.saveJpeg(bmp, store.originalFile(docId, pageId))
        val processed = ImageFilters.apply(bmp, filter)
        bmp.recycle()
        BitmapIO.saveJpeg(processed, store.processedFile(docId, pageId))
        processed.recycle()
        store.processedFile(docId, pageId).copyTo(store.finalFile(docId, pageId), overwrite = true)
        Page(id = pageId, filter = filter)
    }

    private fun filterFor(mode: ScanMode) = when (mode) {
        ScanMode.WHITEBOARD -> ScanFilter.WHITEBOARD
        ScanMode.IMPORT -> ScanFilter.ORIGINAL
        ScanMode.ID_CARD, ScanMode.BUSINESS_CARD -> ScanFilter.AUTO
        else -> settings.current.defaultFilter
    }

    // ---------------------------------------------------------------- Seiten bearbeiten

    suspend fun setFilter(docId: String, pageId: String, filter: ScanFilter) {
        val page = store.get(docId)?.pages?.find { it.id == pageId } ?: return
        reprocess(docId, pageId, filter, page.brightness, page.contrast)
    }

    suspend fun setAdjustments(docId: String, pageId: String, brightness: Int, contrast: Int) {
        val page = store.get(docId)?.pages?.find { it.id == pageId } ?: return
        reprocess(docId, pageId, page.filter, brightness, contrast)
    }

    /** Kleine Vorschau aller Filter für die Filterleiste. */
    suspend fun filterPreviews(docId: String, pageId: String): Map<ScanFilter, Bitmap> = withContext(Dispatchers.Default) {
        val small = BitmapIO.decodeFile(store.originalFile(docId, pageId), maxSide = 360)
        ScanFilter.entries.associateWith { ImageFilters.apply(small, it) }.also { small.recycle() }
    }

    private suspend fun reprocess(docId: String, pageId: String, filter: ScanFilter, brightness: Int, contrast: Int) {
        withContext(Dispatchers.Default) {
            val original = BitmapIO.decodeFile(store.originalFile(docId, pageId))
            val processed = ImageFilters.apply(original, filter, brightness, contrast)
            original.recycle()
            BitmapIO.saveJpeg(processed, store.processedFile(docId, pageId))
            processed.recycle()
            recomposite(docId, pageId)
        }
        store.updatePage(docId, pageId) {
            it.copy(filter = filter, brightness = brightness, contrast = contrast, version = System.currentTimeMillis())
        }
    }

    suspend fun rotate(docId: String, pageId: String, degrees: Int) {
        withContext(Dispatchers.IO) {
            BitmapIO.rotateFile(store.originalFile(docId, pageId), degrees)
            BitmapIO.rotateFile(store.sourceFile(docId, pageId), degrees)
            BitmapIO.rotateFile(store.processedFile(docId, pageId), degrees)
            BitmapIO.rotateFile(store.overlayFile(docId, pageId), degrees, png = true)
            recomposite(docId, pageId)
            store.ocrFile(docId, pageId).delete()
        }
        store.updatePage(docId, pageId) {
            val rotated = it.copy(crop = it.crop?.rotated(degrees), version = System.currentTimeMillis())
            // Text von Claude hängt nicht an der Lage und hat Geld gekostet, er bleibt erhalten.
            if (it.aiText) rotated else rotated.copy(ocrText = null, textEdited = false)
        }
        if (settings.current.autoOcr) recognizeTextAsync(docId)
    }

    /** Bild für den Zuschnitt-Editor: immer das unveränderte Ausgangsbild. */
    fun cropSource(docId: String, pageId: String): File =
        store.sourceFile(docId, pageId).takeIf { it.exists() } ?: store.originalFile(docId, pageId)

    /** Schneidet eine gespeicherte Seite neu zu; Anmerkungen und Texterkennung werden zurückgesetzt. */
    suspend fun recropPage(docId: String, pageId: String, quad: Quad) {
        val page = store.get(docId)?.pages?.find { it.id == pageId } ?: return
        withContext(Dispatchers.Default) {
            val source = store.sourceFile(docId, pageId)
            if (!source.exists()) store.originalFile(docId, pageId).copyTo(source)
            val photo = BitmapIO.decodeFile(source).let { bmp -> Raster(bmp).also { bmp.recycle() } }
            val mode = store.get(docId)?.mode ?: ScanMode.DOCUMENT
            val warped = PageFlattener.flatten(photo, quad, BitmapIO.MAX_SIDE, flattenOptions(mode)).toBitmap()
            BitmapIO.saveJpeg(warped, store.originalFile(docId, pageId))
            val processed = ImageFilters.apply(warped, page.filter, page.brightness, page.contrast)
            warped.recycle()
            BitmapIO.saveJpeg(processed, store.processedFile(docId, pageId))
            processed.recycle()
            store.overlayFile(docId, pageId).delete()
            store.ocrFile(docId, pageId).delete()
            recomposite(docId, pageId)
        }
        store.updatePage(docId, pageId) {
            it.copy(crop = quad, hasOverlay = false, ocrText = null, textEdited = false, aiText = false, version = System.currentTimeMillis())
        }
        if (settings.current.autoOcr) recognizeTextAsync(docId)
    }

    suspend fun saveOverlay(docId: String, pageId: String, overlay: Bitmap) {
        withContext(Dispatchers.IO) {
            BitmapIO.savePng(overlay, store.overlayFile(docId, pageId))
            recomposite(docId, pageId)
        }
        store.updatePage(docId, pageId) { it.copy(hasOverlay = true, version = System.currentTimeMillis()) }
    }

    suspend fun clearOverlay(docId: String, pageId: String) {
        withContext(Dispatchers.IO) {
            store.overlayFile(docId, pageId).delete()
            recomposite(docId, pageId)
        }
        store.updatePage(docId, pageId) { it.copy(hasOverlay = false, version = System.currentTimeMillis()) }
    }

    private fun recomposite(docId: String, pageId: String) {
        BitmapIO.composite(
            store.processedFile(docId, pageId),
            store.overlayFile(docId, pageId).takeIf { it.exists() },
            store.finalFile(docId, pageId),
        )
    }

    suspend fun movePage(docId: String, pageId: String, delta: Int) = store.updateDoc(docId) { doc ->
        val list = doc.pages.toMutableList()
        val from = list.indexOfFirst { it.id == pageId }
        val to = (from + delta).coerceIn(0, list.lastIndex)
        if (from >= 0 && from != to) list.add(to, list.removeAt(from))
        doc.copy(pages = list)
    }

    suspend fun deletePage(docId: String, pageId: String) {
        val doc = store.get(docId) ?: return
        if (doc.pages.size <= 1) {
            deleteDocuments(setOf(docId))
            return
        }
        store.updateDoc(docId) { d -> d.copy(pages = d.pages.filterNot { it.id == pageId }) }
        withContext(Dispatchers.IO) { store.pageFiles(docId, pageId).forEach { it.delete() } }
    }

    // ---------------------------------------------------------------- Dokumente

    suspend fun rename(docId: String, title: String) =
        store.updateDoc(docId) { it.copy(title = title.trim().ifEmpty { it.title }) }

    suspend fun toggleStar(docId: String) = store.updateDoc(docId) { it.copy(starred = !it.starred) }

    suspend fun deleteDocuments(ids: Set<String>) = store.remove(ids)

    suspend fun moveToFolder(ids: Set<String>, folder: String?) {
        folder?.let { store.addFolder(it) }
        store.mutateDocs(ids) { it.copy(folder = folder) }
    }

    /** Fasst mehrere Dokumente zu einem neuen zusammen; die Ausgangsdokumente bleiben erhalten. */
    suspend fun merge(ids: List<String>, title: String): String {
        val docId = UUID.randomUUID().toString()
        val sources = ids.mapNotNull { store.get(it) }
        val pages = withContext(Dispatchers.IO) {
            sources.flatMap { src ->
                src.pages.map { page ->
                    val newId = UUID.randomUUID().toString()
                    store.pageFiles(src.id, page.id).zip(store.pageFiles(docId, newId)).forEach { (from, to) ->
                        if (from.exists()) from.copyTo(to, overwrite = true)
                    }
                    page.copy(id = newId)
                }
            }
        }
        val now = System.currentTimeMillis()
        store.add(ScanDocument(docId, title, now, now, ScanMode.DOCUMENT, pages))
        return docId
    }

    // ---------------------------------------------------------------- Texterkennung

    fun recognizeTextAsync(docId: String, force: Boolean = false) {
        appScope.launch { runCatching { recognizeText(docId, force) } }
    }

    suspend fun recognizeText(docId: String, force: Boolean = false) = ocrMutex.withLock {
        val doc = store.get(docId) ?: return@withLock
        // Seiten mit Text von Claude brauchen Tesseract nur noch für die Zeilenpositionen („Text ändern“).
        val todo = doc.pages.filter { force || it.ocrText == null || (it.aiText && !store.ocrFile(docId, it.id).exists()) }
        if (todo.isEmpty()) return@withLock
        _ocrRunning.update { it + docId }
        try {
            for (page in todo) {
                val result = withContext(Dispatchers.Default) {
                    val bmp = BitmapIO.decodeFile(store.processedFile(docId, page.id), maxSide = 2600)
                    try { ocr.recognize(bmp) } finally { bmp.recycle() }
                }
                withContext(Dispatchers.IO) { store.ocrFile(docId, page.id).writeText(result.toJson().toString()) }
                store.updatePage(docId, page.id) {
                    if (it.aiText && !force) it else it.copy(ocrText = result.text, textEdited = false, aiText = false)
                }
            }
        } finally {
            _ocrRunning.update { it - docId }
        }
    }

    /** Ersetzt einzelne erkannte Zeilen (nach „Text ändern“ im Editor) in Textebene und Suchindex. */
    suspend fun replaceOcrLines(docId: String, pageId: String, replacements: Map<Int, String>) {
        val file = store.ocrFile(docId, pageId)
        val (old, updated) = withContext(Dispatchers.IO) {
            val ocr = OcrResult.read(file) ?: return@withContext null
            val lines = ocr.lines.mapIndexed { i, l -> replacements[i]?.let { l.copy(text = it) } ?: l }
            ocr to ocr.copy(lines = lines, text = lines.joinToString("\n") { it.text }).also { file.writeText(it.toJson().toString()) }
        } ?: return
        store.updatePage(docId, pageId) { page ->
            if (page.aiText) {
                val text = replacements.entries.fold(page.ocrText.orEmpty()) { text, (i, new) ->
                    old.lines.getOrNull(i)?.let { replaceSimilarLine(text, it.text, new) } ?: text
                }
                page.copy(ocrText = text)
            } else {
                page.copy(ocrText = updated.text, textEdited = false)
            }
        }
    }

    suspend fun updatePageText(docId: String, pageId: String, text: String) =
        store.updatePage(docId, pageId) { it.copy(ocrText = text, textEdited = true) }

    // ---------------------------------------------------------------- KI

    suspend fun grantAiConsent(docId: String, content: AiContent) =
        store.updateDoc(docId) { it.copy(aiConsent = it.aiConsent + content) }

    /** Übernimmt den von Claude gelesenen Text, sofern die Seite inzwischen nicht verändert wurde. */
    suspend fun setAiText(docId: String, pageId: String, version: Long, text: String): Boolean {
        var applied = false
        store.updatePage(docId, pageId) {
            if (it.version != version) return@updatePage it
            applied = true
            it.copy(ocrText = text, textEdited = false, aiText = true)
        }
        return applied
    }

    /**
     * Seitenbild für Claude: der ungefilterte Zuschnitt, weil Filter feine Schrift verschlucken können. Mit Anmerkungen
     * die fertige Seite, damit abgedeckte Stellen abgedeckt bleiben. Neu gespeichert, also ohne Metadaten der Kamera.
     */
    suspend fun aiImage(docId: String, page: Page): ByteArray = withContext(Dispatchers.Default) {
        val file = if (page.hasOverlay) store.finalFile(docId, page.id) else store.originalFile(docId, page.id)
        val bmp = BitmapIO.decodeFile(file, maxSide = AI_IMAGE_SIDE)
        try {
            ByteArrayOutputStream().also { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        } finally {
            bmp.recycle()
        }
    }

    suspend fun loadRebuild(docId: String): RebuiltDocument? = withContext(Dispatchers.IO) {
        if (store.get(docId) == null) return@withContext null
        store.rebuildFile(docId).takeIf { it.exists() }
            ?.let { file -> runCatching { RebuiltDocument.fromJson(JSONObject(file.readText())) }.getOrNull() }
    }

    suspend fun saveRebuild(docId: String, rebuilt: RebuiltDocument) = withContext(Dispatchers.IO) {
        // Nach dem Löschen des Dokuments nichts mehr anlegen.
        if (store.get(docId) == null) return@withContext
        val file = store.rebuildFile(docId)
        val tmp = File(file.parentFile, file.name + ".tmp")
        tmp.writeText(rebuilt.toJson().toString())
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    suspend fun exportRebuild(docId: String, rebuilt: RebuiltDocument, word: Boolean, keepMarks: Boolean): File {
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val out = File(exportDir, safeName(doc.title) + " (neu)" + if (word) ".docx" else ".pdf")
        val blocks = rebuilt.blocks.map { b -> b.mapText { AiMarks.render(it, keepMarks) } }
        withContext(Dispatchers.IO) {
            if (word) RebuiltDocxWriter.write(blocks, rebuilt.style, out) else RebuiltPdfWriter.write(blocks, rebuilt.style, out)
        }
        return out
    }

    // ---------------------------------------------------------------- Export

    suspend fun exportPdf(docId: String, options: PdfOptions): File {
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        if (options.searchable && doc.ocrPending) recognizeText(docId)
        val fresh = store.get(docId) ?: doc
        return pdfBuilder.build(fresh, options, File(exportDir, safeName(fresh.title) + ".pdf"))
    }

    suspend fun exportDocx(docId: String): File {
        recognizeText(docId)
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val out = File(exportDir, safeName(doc.title) + ".docx")
        withContext(Dispatchers.IO) { DocxWriter.write(doc.title, doc.pages.map { it.plainText }, out) }
        return out
    }

    suspend fun exportXlsx(docId: String): File {
        recognizeText(docId)
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val out = File(exportDir, safeName(doc.title) + ".xlsx")
        withContext(Dispatchers.IO) { XlsxWriter.write(doc.pages.map { it.plainText }, out) }
        return out
    }

    suspend fun exportPptx(docId: String): File {
        recognizeText(docId)
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val out = File(exportDir, safeName(doc.title) + ".pptx")
        withContext(Dispatchers.IO) {
            val slides = doc.pages.map { page ->
                val file = store.finalFile(docId, page.id)
                val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                android.graphics.BitmapFactory.decodeFile(file.absolutePath, bounds)
                PptxWriter.Slide(file, bounds.outWidth, bounds.outHeight, page.plainText)
            }
            PptxWriter.write(slides, out)
        }
        return out
    }

    suspend fun exportText(docId: String): File {
        recognizeText(docId)
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val out = File(exportDir, safeName(doc.title) + ".txt")
        withContext(Dispatchers.IO) {
            out.writeText(
                doc.pages.mapIndexed { i, p -> "--- Seite ${i + 1} ---\n${p.plainText}" }.joinToString("\n\n"),
            )
        }
        return out
    }

    suspend fun exportImages(docId: String): List<File> = withContext(Dispatchers.IO) {
        val doc = store.get(docId) ?: error("Dokument nicht gefunden")
        val base = safeName(doc.title)
        doc.pages.mapIndexed { i, page ->
            File(exportDir, "${base}_Seite_${i + 1}.jpg").also { store.finalFile(docId, page.id).copyTo(it, overwrite = true) }
        }
    }

    /** Kopiert eine Exportdatei an einen vom Nutzer gewählten Ort (Downloads, Drive, OneDrive …). */
    suspend fun copyToUri(file: File, target: Uri) = withContext(Dispatchers.IO) {
        context.contentResolver.openOutputStream(target)?.use { out -> file.inputStream().use { it.copyTo(out) } }
            ?: error("Ziel konnte nicht geschrieben werden")
    }

    // ---------------------------------------------------------------- Hilfen

    private fun defaultTitle(mode: ScanMode): String {
        val stamp = SimpleDateFormat("yyyy-MM-dd HH.mm", Locale.GERMANY).format(Date())
        return "${if (mode == ScanMode.AUTO) "Scan" else mode.label} $stamp"
    }

    private fun displayName(uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull()

    fun safeName(title: String) = title.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifEmpty { "Scan" }.take(80)

    companion object {
        /** Größte Kantenlänge, die Claude ohne Verkleinern auswertet. */
        private const val AI_IMAGE_SIDE = 2576
    }
}

/** Ersetzt die Zeile, die [old] am ähnlichsten ist; ohne ausreichend ähnliche Zeile bleibt der Text unverändert. */
internal fun replaceSimilarLine(text: String, old: String, new: String): String {
    val lines = text.lines()
    val best = lines.indices.maxByOrNull { similarity(AiMarks.strip(lines[it]), old) } ?: return text
    if (similarity(AiMarks.strip(lines[best]), old) < 0.6) return text
    return lines.toMutableList().also { it[best] = new }.joinToString("\n")
}

/** 1 = gleich, 0 = völlig verschieden (Levenshtein-Abstand relativ zur Länge). */
private fun similarity(a: String, b: String): Double {
    if (a.isEmpty() || b.isEmpty()) return 0.0
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val row = IntArray(b.length + 1)
        row[0] = i
        for (j in 1..b.length) {
            row[j] = minOf(prev[j] + 1, row[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
        }
        prev = row
    }
    return 1.0 - prev[b.length].toDouble() / maxOf(a.length, b.length)
}
