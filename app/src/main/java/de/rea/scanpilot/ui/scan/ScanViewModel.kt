package de.rea.scanpilot.ui.scan

import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.imaging.BitmapIO
import de.rea.scanpilot.imaging.DocumentDetector
import de.rea.scanpilot.imaging.PageFlattener
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.QuadTracker
import de.rea.scanpilot.imaging.Raster
import de.rea.scanpilot.ui.common.userText
import java.io.File
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Eine Aufnahme (Kamera oder Galerie) mit den gewählten Dokumentecken. */
data class Shot(
    val id: String,
    val source: Uri,
    /** Verkleinerte Vorschau für Anzeige und Zuschnitt. */
    val preview: Bitmap,
    val quad: Quad,
    /** true, solange die Ecken noch automatisch ermittelt werden. */
    val detecting: Boolean = false,
    /** Buch-Doppelseite: Beim Speichern entstehen daraus zwei Seiten. */
    val spread: Boolean = false,
)

enum class ScanPhase { CAMERA, REVIEW }

sealed interface ScanEvent {
    /** Kein einziges der gewählten Bilder war lesbar. */
    data object NothingImported : ScanEvent
    data class Done(val docId: String) : ScanEvent
    data class Message(val text: String) : ScanEvent
}

class ScanViewModel(
    private val c: AppContainer,
    initialMode: ScanMode,
    /** Seiten an ein bestehendes Dokument anhängen statt ein neues anzulegen. */
    private val targetDocId: String?,
    private val folder: String?,
) : ViewModel() {
    val mode = MutableStateFlow(initialMode)
    val phase = MutableStateFlow(ScanPhase.CAMERA)
    val shots = MutableStateFlow<List<Shot>>(emptyList())
    val liveQuad = MutableStateFlow<Quad?>(null)
    val autoCapture = MutableStateFlow(true)

    /** QR-Code-Modus: Kamera liest Codes statt Dokumente aufzunehmen. */
    val qrMode = MutableStateFlow(false)
    val qrResult = MutableStateFlow<String?>(null)

    /** Schon gezeigter Code: Solange er im Bild bleibt, ginge der Dialog sonst nach dem Schließen sofort wieder auf. */
    @Volatile private var shownQr: String? = null

    fun onQr(text: String) {
        if (qrResult.value != null || text == shownQr) return
        shownQr = text
        qrResult.value = text
    }

    fun toggleQrMode() {
        shownQr = null
        qrMode.value = !qrMode.value
    }

    /** Auto-Aufnahme startet erst, wenn der Nutzer einmal auf das Kamerabild tippt (verhindert Fehlauslösungen). */
    val autoStarted = MutableStateFlow(false)
    val saving = MutableStateFlow(false)

    /** Fortschritt der automatischen Aufnahme (0..1), solange ein Dokument ruhig im Bild ist. */
    val steadyProgress = MutableStateFlow(0f)

    private val _events = MutableSharedFlow<ScanEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    /** Signalisiert der Kamera, jetzt automatisch auszulösen. */
    private val _autoTrigger = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    val autoTrigger = _autoTrigger.asSharedFlow()

    private val captureDir = File(c.repository.exportDir.parentFile, "capture").apply { mkdirs() }
    private var steadySince = 0L
    private val tracker = QuadTracker()
    private var frameRotation = 0
    private var armed = true
    var capturing = false
        private set

    /** Wie viele Aufnahmen der Modus braucht (0 = beliebig viele). */
    val shotLimit: Int
        get() = when (mode.value) {
            ScanMode.ID_CARD -> 2
            ScanMode.BUSINESS_CARD -> 1
            else -> 0
        }

    fun newCaptureFile() = File(captureDir, "${UUID.randomUUID()}.jpg")

    /** Wird für jedes Analysebild aufgerufen (Hintergrund-Thread). */
    /** [rotation]: Lage des Kamerabilds; nach dem Drehen gilt der alte Rahmen nicht mehr. */
    fun onFrame(quad: Quad?, rotation: Int = frameRotation) {
        val now = System.currentTimeMillis()
        if (rotation != frameRotation) tracker.reset()
        frameRotation = rotation
        val state = tracker.update(quad)
        liveQuad.value = tracker.shown
        // Erst nach deutlicher Bewegung oder Verlust des Dokuments erneut automatisch auslösen.
        if (state == QuadTracker.State.LOST || state == QuadTracker.State.JUMPED) armed = true
        if (state != QuadTracker.State.STEADY) {
            steadySince = now
            steadyProgress.value = 0f
            return
        }
        if (!autoCapture.value || !autoStarted.value || !armed || capturing || phase.value != ScanPhase.CAMERA) {
            steadyProgress.value = 0f
            return
        }
        val progress = ((now - steadySince) / STEADY_MS.toFloat()).coerceIn(0f, 1f)
        steadyProgress.value = progress
        if (progress >= 1f) {
            armed = false
            steadyProgress.value = 0f
            _autoTrigger.tryEmit(Unit)
        }
    }

    fun onCaptureStarted() { capturing = true }

    fun onCaptureFailed(message: String) {
        capturing = false
        _events.tryEmit(ScanEvent.Message("Aufnahme fehlgeschlagen: $message"))
    }

    fun onCaptured(file: File) {
        capturing = false
        val added = addSource(Uri.fromFile(file), liveQuad.value)
        viewModelScope.launch {
            // Erst wenn die Aufnahme in der Liste steht, ist klar, ob Vorder- und Rückseite vollständig sind.
            added.join()
            val limit = shotLimit
            if (limit > 0 && shots.value.size >= limit) phase.value = ScanPhase.REVIEW
        }
    }

    fun addGallery(uris: List<Uri>) {
        if (uris.isEmpty()) return
        phase.value = ScanPhase.REVIEW
        // Nacheinander, damit die Seiten in der gewählten Reihenfolge ankommen.
        val room = if (shotLimit > 0) (shotLimit - shots.value.size).coerceAtLeast(0) else uris.size
        viewModelScope.launch {
            uris.take(room).forEach { addSource(it, null).join() }
            if (shots.value.isEmpty()) {
                phase.value = ScanPhase.CAMERA
                _events.emit(ScanEvent.NothingImported)
            }
        }
    }

    /** Der zurückgegebene Job endet, sobald die Aufnahme in der Liste steht; die Ecken folgen danach. */
    private fun addSource(uri: Uri, hint: Quad?): Job {
        val id = UUID.randomUUID().toString()
        return viewModelScope.launch {
            val preview = withContext(Dispatchers.IO) {
                runCatching { BitmapIO.decodeUri(c.context, uri, maxSide = PREVIEW_SIDE) }.getOrNull()
            }
            if (preview == null) {
                _events.emit(ScanEvent.Message("Bild konnte nicht gelesen werden"))
                return@launch
            }
            shots.update { it + Shot(id, uri, preview, hint ?: Quad.INSET, detecting = true) }
            // Auf dem eigentlichen Foto erneut erkennen – genauer als das Live-Vorschaubild.
            viewModelScope.launch {
                val (quad, spread) = withContext(Dispatchers.Default) {
                    val quad = DocumentDetector.detect(preview) ?: hint ?: if (uri.scheme == "file") Quad.INSET else Quad.FULL
                    quad to isSpread(preview, quad)
                }
                shots.update { list -> list.map { if (it.id == id) it.copy(quad = quad, spread = spread, detecting = false) else it } }
            }
        }
    }

    fun setQuad(id: String, quad: Quad) = shots.update { list -> list.map { if (it.id == id) it.copy(quad = quad) else it } }

    fun redetect(id: String) = viewModelScope.launch {
        val shot = shots.value.find { it.id == id } ?: return@launch
        val quad = withContext(Dispatchers.Default) { DocumentDetector.detect(shot.preview) }
        if (quad == null) {
            _events.emit(ScanEvent.Message("Keine Dokumentkanten gefunden"))
            return@launch
        }
        val spread = withContext(Dispatchers.Default) { isSpread(shot.preview, quad) }
        shots.update { list -> list.map { if (it.id == id) it.copy(quad = quad, spread = spread) else it } }
    }

    private fun isSpread(photo: Bitmap, quad: Quad) = when (mode.value) {
        ScanMode.BOOK -> true
        ScanMode.AUTO -> PageFlattener.isSpread(Raster(photo), quad)
        else -> false
    }

    fun setSpread(id: String, spread: Boolean) = shots.update { list -> list.map { if (it.id == id) it.copy(spread = spread) else it } }

    fun remove(id: String) {
        shots.update { list -> list.filterNot { it.id == id } }
        if (shots.value.isEmpty()) phase.value = ScanPhase.CAMERA
    }

    fun backToCamera() { phase.value = ScanPhase.CAMERA }

    fun review() { if (shots.value.isNotEmpty()) phase.value = ScanPhase.REVIEW }

    /** Entzerrt alle Aufnahmen in voller Auflösung und legt das Dokument an. */
    fun save() = viewModelScope.launch {
        if (shots.value.isEmpty() || saving.value) return@launch
        saving.value = true
        try {
            // Wer sofort speichert, bekäme sonst den groben Startrahmen statt der erkannten Kanten.
            val list = shots.first { all -> all.none { it.detecting } }
            val pages = withContext(Dispatchers.Default) {
                list.flatMapIndexed { i, shot ->
                    c.repository.flattenShot(shot.source, shot.quad, mode.value, shot.spread).mapIndexed { k, page ->
                        val out = File(captureDir, "page_${System.currentTimeMillis()}_${i}_$k.jpg")
                        BitmapIO.saveJpeg(page, out, 95)
                        page.recycle()
                        Uri.fromFile(out)
                    }
                }
            }
            val docId = if (targetDocId != null) {
                c.repository.addPages(targetDocId, pages)
                targetDocId
            } else {
                c.repository.createFromImages(pages, mode.value, folder = folder)
            }
            withContext(Dispatchers.IO) { captureDir.listFiles()?.forEach { it.delete() } }
            _events.emit(ScanEvent.Done(docId))
        } catch (e: Exception) {
            _events.emit(ScanEvent.Message(e.userText()))
        } catch (e: OutOfMemoryError) {
            _events.emit(ScanEvent.Message("Zu wenig Arbeitsspeicher – bitte weniger Seiten auf einmal speichern."))
        } finally {
            saving.value = false
        }
    }

    override fun onCleared() {
        shots.value.forEach { it.preview.recycle() }
    }

    companion object {
        private const val STEADY_MS = 1400L
        const val PREVIEW_SIDE = 1600
    }
}
