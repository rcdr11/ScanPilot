package de.rea.scanpilot.ui.rebuild

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.ai.AiTaskKind
import de.rea.scanpilot.rebuild.Block
import de.rea.scanpilot.rebuild.RebuiltDocument
import de.rea.scanpilot.ui.common.userText
import de.rea.scanpilot.ui.document.DocEvent
import de.rea.scanpilot.ui.document.DocumentViewModel
import de.rea.scanpilot.ui.document.ExportTarget
import java.io.File
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Baustein mit fester Kennung, damit Eingabefelder beim Löschen anderer Bausteine erhalten bleiben. */
data class EditBlock(val id: Int, val block: Block)

data class Draft(val blocks: List<EditBlock>, val style: RebuiltDocument.Style) {
    val uncertain: Int
        get() = blocks.sumOf { (_, b) ->
            when (b) {
                is Block.Text -> AiMarks.count(b.text)
                is Block.Table -> b.rows.sumOf { row -> row.sumOf { AiMarks.count(it) } }
            }
        }

    fun toDocument() = RebuiltDocument(blocks.map { it.block }, style)
}

@OptIn(FlowPreview::class)
class RebuildViewModel(private val c: AppContainer, private val docId: String) : ViewModel() {
    val doc = c.store.observe(docId).stateIn(viewModelScope, SharingStarted.Eagerly, c.store.get(docId))
    val task = c.aiTasks.running.map { it[docId] }.stateIn(viewModelScope, SharingStarted.Eagerly, c.aiTasks.running.value[docId])
    val outcome = c.aiTasks.outcomes.map { all -> all[docId]?.takeIf { it.kind == AiTaskKind.REBUILD } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val draft = MutableStateFlow<Draft?>(null)
    val loading = MutableStateFlow(true)
    val busy = MutableStateFlow<String?>(null)

    private val _events = MutableSharedFlow<DocEvent>(extraBufferCapacity = 4)
    val events = _events.asSharedFlow()
    var pendingSave: File? = null

    /** Stand auf der Platte; weicht der Entwurf davon ab, muss er gespeichert werden. */
    private var saved: Draft? = null

    init {
        // Bei Beginn und nach jedem Neuaufbau den Entwurf laden.
        viewModelScope.launch {
            c.aiTasks.running.map { it[docId]?.kind == AiTaskKind.REBUILD }.distinctUntilChanged().collect { rebuilding ->
                if (rebuilding) return@collect
                val loaded = c.repository.loadRebuild(docId)?.let { d -> Draft(d.blocks.mapIndexed { i, b -> EditBlock(i, b) }, d.style) }
                saved = loaded
                draft.value = loaded
                loading.value = false
            }
        }
        viewModelScope.launch { draft.debounce(500).collect { persist() } }
    }

    private suspend fun persist() {
        val current = draft.value ?: return
        if (current == saved) return
        saved = current
        c.repository.saveRebuild(docId, current.toDocument())
    }

    override fun onCleared() {
        val current = draft.value ?: return
        if (current != saved) c.appScope.launch { c.repository.saveRebuild(docId, current.toDocument()) }
    }

    /** Startet das Lesen; ein vorhandener Entwurf wird erst durch das fertige Ergebnis ersetzt. */
    fun rebuild() = viewModelScope.launch {
        persist()
        c.aiTasks.rebuild(docId)
    }

    fun cancel() = c.aiTasks.cancel(docId)
    fun dismissOutcome() = c.aiTasks.dismissOutcome(docId)

    fun setStyle(style: RebuiltDocument.Style) = edit { it.copy(style = style) }
    fun update(id: Int, block: Block) = edit { d -> d.copy(blocks = d.blocks.map { if (it.id == id) it.copy(block = block) else it }) }
    fun remove(id: Int) = edit { d -> d.copy(blocks = d.blocks.filterNot { it.id == id }) }

    private fun edit(change: (Draft) -> Draft) {
        draft.value = draft.value?.let(change)
    }

    fun export(word: Boolean, target: ExportTarget, keepMarks: Boolean) = work(if (word) "Word-Datei wird erstellt …" else "PDF wird erstellt …") {
        val current = draft.value ?: return@work
        val file = c.repository.exportRebuild(docId, current.toDocument(), word, keepMarks)
        val mime = if (word) DocumentViewModel.MIME_DOCX else DocumentViewModel.MIME_PDF
        _events.emit(
            when (target) {
                ExportTarget.SAVE -> DocEvent.Save(file, mime)
                ExportTarget.OPEN -> DocEvent.Open(file, mime)
                else -> DocEvent.Share(listOf(file), mime)
            },
        )
    }

    fun writePendingTo(uri: Uri) = work("Wird gespeichert …") {
        val file = pendingSave ?: return@work
        c.repository.copyToUri(file, uri)
        pendingSave = null
        _events.emit(DocEvent.Message("Gespeichert: ${file.name}"))
    }

    private fun work(message: String, block: suspend () -> Unit) = viewModelScope.launch {
        busy.value = message
        try {
            block()
        } catch (e: Exception) {
            _events.emit(DocEvent.Message(e.userText()))
        } finally {
            busy.value = null
        }
    }
}
