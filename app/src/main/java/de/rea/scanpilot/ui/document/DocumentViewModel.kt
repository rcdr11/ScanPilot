package de.rea.scanpilot.ui.document

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.data.ScanDocument
import de.rea.scanpilot.ocr.BusinessCardParser
import de.rea.scanpilot.ocr.ContactCard
import de.rea.scanpilot.pdf.PdfOptions
import de.rea.scanpilot.ui.common.ShareUtil
import de.rea.scanpilot.ui.common.userText
import java.io.File
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

enum class ExportTarget { SHARE, SAVE, PRINT, OPEN }

sealed interface DocEvent {
    data class Share(val files: List<File>, val mime: String) : DocEvent
    data class Save(val file: File, val mime: String) : DocEvent
    data class Print(val file: File, val name: String, val pages: Int) : DocEvent
    data class Open(val file: File, val mime: String) : DocEvent
    data class Message(val text: String) : DocEvent
    data object Deleted : DocEvent
}

class DocumentViewModel(private val c: AppContainer, val docId: String) : ViewModel() {
    val store = c.store
    val doc: StateFlow<ScanDocument?> = c.store.observe(docId)
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.store.get(docId))
    val ocrRunning = c.repository.ocrRunning.map { docId in it }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)
    /** Claude liest weiter, auch wenn man den KI-Bildschirm verlassen hat. */
    val aiTask = c.aiTasks.running.map { it[docId] }
        .stateIn(viewModelScope, SharingStarted.Eagerly, c.aiTasks.running.value[docId])
    fun cancelAi() = c.aiTasks.cancel(docId)
    val settings = c.settings.state
    val busy = MutableStateFlow<String?>(null)

    private val _events = MutableSharedFlow<DocEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    /** Datei, die nach Auswahl eines Speicherorts (SAF) geschrieben wird. */
    var pendingSave: File? = null

    fun defaultPdfOptions() = PdfOptions(compression = c.settings.current.compression, pageSize = c.settings.current.pageSize)

    fun exportPdf(options: PdfOptions, target: ExportTarget) = work("PDF wird erstellt …") {
        val file = c.repository.exportPdf(docId, options)
        val d = doc.value
        when (target) {
            ExportTarget.SHARE -> _events.emit(DocEvent.Share(listOf(file), MIME_PDF))
            ExportTarget.SAVE -> _events.emit(DocEvent.Save(file, MIME_PDF))
            ExportTarget.PRINT -> _events.emit(DocEvent.Print(file, d?.title ?: file.name, d?.pages?.size ?: 1))
            ExportTarget.OPEN -> _events.emit(DocEvent.Open(file, MIME_PDF))
        }
        val info = buildString {
            append("PDF: ${ShareUtil.formatSize(file.length())}")
            if (!options.password.isNullOrEmpty()) append(" · passwortgeschützt (AES-256)")
        }
        _events.emit(DocEvent.Message(info))
    }

    fun exportDocx(target: ExportTarget) = work("Word-Datei wird erstellt …") {
        val file = c.repository.exportDocx(docId)
        _events.emit(if (target == ExportTarget.SAVE) DocEvent.Save(file, MIME_DOCX) else DocEvent.Share(listOf(file), MIME_DOCX))
    }

    fun exportXlsx(target: ExportTarget) = work("Excel-Datei wird erstellt …") {
        val file = c.repository.exportXlsx(docId)
        _events.emit(if (target == ExportTarget.SAVE) DocEvent.Save(file, MIME_XLSX) else DocEvent.Share(listOf(file), MIME_XLSX))
    }

    fun exportPptx(target: ExportTarget) = work("PowerPoint-Datei wird erstellt …") {
        val file = c.repository.exportPptx(docId)
        _events.emit(if (target == ExportTarget.SAVE) DocEvent.Save(file, MIME_PPTX) else DocEvent.Share(listOf(file), MIME_PPTX))
    }

    fun exportText(target: ExportTarget) = work("Text wird exportiert …") {
        val file = c.repository.exportText(docId)
        _events.emit(if (target == ExportTarget.SAVE) DocEvent.Save(file, MIME_TXT) else DocEvent.Share(listOf(file), MIME_TXT))
    }

    fun shareImages() = work("Bilder werden vorbereitet …") {
        _events.emit(DocEvent.Share(c.repository.exportImages(docId), "image/jpeg"))
    }

    fun writePendingTo(uri: Uri) = work("Wird gespeichert …") {
        val file = pendingSave ?: return@work
        c.repository.copyToUri(file, uri)
        pendingSave = null
        _events.emit(DocEvent.Message("Gespeichert: ${file.name}"))
    }

    fun recognizeText(force: Boolean) = viewModelScope.launch {
        try {
            c.repository.recognizeText(docId, force)
            _events.emit(DocEvent.Message("Texterkennung abgeschlossen – das Dokument ist durchsuchbar."))
        } catch (e: Exception) {
            _events.emit(DocEvent.Message("Texterkennung fehlgeschlagen: ${e.userText()}"))
        }
    }

    val folders = c.store.folders

    fun moveToFolder(folder: String?) = viewModelScope.launch {
        c.repository.moveToFolder(setOf(docId), folder)
        _events.emit(DocEvent.Message(if (folder == null) "Aus dem Ordner entfernt" else "Nach „$folder“ verschoben"))
    }

    fun rename(title: String) = viewModelScope.launch { c.repository.rename(docId, title) }

    fun toggleStar() = viewModelScope.launch { c.repository.toggleStar(docId) }

    fun delete() = viewModelScope.launch {
        c.repository.deleteDocuments(setOf(docId))
        _events.emit(DocEvent.Deleted)
    }

    fun addPages(uris: List<Uri>) = work("Seiten werden hinzugefügt …") { c.repository.addPages(docId, uris) }

    suspend fun contactCard(): ContactCard {
        c.repository.recognizeText(docId)
        return BusinessCardParser.parse(c.store.get(docId)?.fullText.orEmpty())
    }

    private fun work(message: String, block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = message
        try {
            block()
        } catch (e: Exception) {
            _events.emit(DocEvent.Message(e.userText()))
        } catch (e: OutOfMemoryError) {
            _events.emit(DocEvent.Message("Zu wenig Arbeitsspeicher – bitte eine stärkere Komprimierung wählen."))
        } finally {
            busy.value = null
        }
    }

    companion object {
        const val MIME_PDF = "application/pdf"
        const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
        const val MIME_TXT = "text/plain"
        const val MIME_XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"
        const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
    }
}
