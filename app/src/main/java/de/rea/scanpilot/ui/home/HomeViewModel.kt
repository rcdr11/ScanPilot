package de.rea.scanpilot.ui.home

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.data.ScanDocument
import de.rea.scanpilot.data.ScanMode
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed interface HomeFilter {
    data object All : HomeFilter
    data object Starred : HomeFilter
    data class Folder(val name: String) : HomeFilter
}

data class DocListItem(val doc: ScanDocument, val snippet: String?)

sealed interface HomeEvent {
    data class Open(val docId: String) : HomeEvent
    data class Message(val text: String) : HomeEvent
}

class HomeViewModel(private val c: AppContainer) : ViewModel() {
    val query = MutableStateFlow("")
    val filter = MutableStateFlow<HomeFilter>(HomeFilter.All)
    val folders = c.store.folders
    val busy = MutableStateFlow<String?>(null)
    val ocrRunning = c.repository.ocrRunning
    val incoming = c.incoming

    private val _events = MutableSharedFlow<HomeEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()

    val items: StateFlow<List<DocListItem>> = combine(c.store.documents, query, filter) { docs, q, f ->
        docs.asSequence()
            .filter {
                when (f) {
                    HomeFilter.All -> true
                    HomeFilter.Starred -> it.starred
                    is HomeFilter.Folder -> it.folder == f.name
                }
            }
            .mapNotNull { doc -> match(doc, q.trim()) }
            .sortedByDescending { it.doc.updatedAt }
            .toList()
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private fun match(doc: ScanDocument, q: String): DocListItem? {
        if (q.isEmpty() || doc.title.contains(q, ignoreCase = true)) return DocListItem(doc, null)
        val text = doc.fullText
        val idx = text.indexOf(q, ignoreCase = true)
        if (idx < 0) return null
        val start = (idx - 30).coerceAtLeast(0)
        val end = (idx + q.length + 50).coerceAtMost(text.length)
        val snippet = (if (start > 0) "…" else "") + text.substring(start, end).replace('\n', ' ') + if (end < text.length) "…" else ""
        return DocListItem(doc, snippet)
    }

    fun create(uris: List<Uri>, mode: ScanMode) = work("Seiten werden verarbeitet …") {
        _events.emit(HomeEvent.Open(c.repository.createFromImages(uris, mode)))
    }

    fun importPdf(uri: Uri) = work("PDF wird importiert …") {
        _events.emit(HomeEvent.Open(c.repository.importPdf(uri)))
    }

    fun consumeIncoming() {
        val share = c.incoming.value ?: return
        c.incoming.value = null
        if (share.isPdf) share.uris.firstOrNull()?.let { importPdf(it) } else create(share.uris, ScanMode.DOCUMENT)
    }

    fun merge(ids: List<String>, title: String) = work("Dateien werden kombiniert …") {
        _events.emit(HomeEvent.Open(c.repository.merge(ids, title)))
    }

    fun delete(ids: Set<String>) = viewModelScope.launch {
        c.repository.deleteDocuments(ids)
        _events.emit(HomeEvent.Message(if (ids.size == 1) "Dokument gelöscht" else "${ids.size} Dokumente gelöscht"))
    }

    fun moveToFolder(ids: Set<String>, folder: String?) = viewModelScope.launch {
        c.repository.moveToFolder(ids, folder)
        _events.emit(HomeEvent.Message(if (folder == null) "Aus dem Ordner entfernt" else "Nach „$folder“ verschoben"))
    }

    fun addFolder(name: String) = viewModelScope.launch {
        c.store.addFolder(name)
        filter.value = HomeFilter.Folder(name.trim())
    }

    fun renameFolder(name: String, newName: String?) = viewModelScope.launch {
        c.store.renameFolder(name, newName)
        filter.value = newName?.trim()?.ifEmpty { null }?.let { HomeFilter.Folder(it) } ?: HomeFilter.All
    }

    fun toggleStar(id: String) = viewModelScope.launch { c.repository.toggleStar(id) }

    private fun work(message: String, block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = message
        try {
            block()
        } catch (e: Exception) {
            _events.emit(HomeEvent.Message(e.message ?: "Unbekannter Fehler"))
        } catch (e: OutOfMemoryError) {
            _events.emit(HomeEvent.Message("Zu wenig Arbeitsspeicher – bitte weniger Seiten auf einmal verarbeiten."))
        } finally {
            busy.value = null
        }
    }
}
