package de.rea.scanpilot.ai

import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.data.DocumentRepository
import de.rea.scanpilot.data.Page
import de.rea.scanpilot.rebuild.RebuiltDocument
import de.rea.scanpilot.rebuild.RebuiltParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class AiTaskKind { READ_TEXT, REBUILD }

/** Laufende KI-Aufgabe eines Dokuments; [page] zählt ab 1. */
data class AiTask(val kind: AiTaskKind, val page: Int, val total: Int)

/** Ergebnis, das der Nutzer noch nicht gesehen hat. */
data class AiOutcome(val kind: AiTaskKind, val message: String, val failed: Boolean)

/**
 * Liest Seitenbilder mit Claude. Läuft unabhängig vom geöffneten Bildschirm, damit bezahlte Ergebnisse beim
 * Zurückgehen nicht verloren gehen.
 */
class AiTasks(
    private val reader: PageReader,
    private val repository: DocumentRepository,
    private val scope: CoroutineScope,
) {
    private val _running = MutableStateFlow<Map<String, AiTask>>(emptyMap())
    val running: StateFlow<Map<String, AiTask>> = _running.asStateFlow()

    private val _outcomes = MutableStateFlow<Map<String, AiOutcome>>(emptyMap())
    val outcomes: StateFlow<Map<String, AiOutcome>> = _outcomes.asStateFlow()

    private val jobs = ConcurrentHashMap<String, Job>()

    /** Schon gelesene Seiten eines abgebrochenen Neuaufbaus, damit ein zweiter Versuch sie nicht erneut bezahlt. */
    private val readPages = ConcurrentHashMap<String, String>()

    /** Texterkennung mit Claude, für alle oder ausgewählte Seiten. Jede fertige Seite wird sofort gespeichert. */
    fun readText(docId: String, pageIds: Set<String>? = null) = start(docId, AiTaskKind.READ_TEXT) {
        var skipped = 0
        var uncertain = 0
        eachPage(docId, AiTaskKind.READ_TEXT, pageIds) { page ->
            val text = reader.readText(repository.aiImage(docId, page))
            if (repository.setAiText(docId, page.id, page.version, text)) uncertain += AiMarks.count(text) else skipped++
        }
        when {
            skipped > 0 -> "Fertig. $skipped Seite(n) wurden währenddessen verändert und nicht übernommen."
            uncertain == 1 -> "Fertig. Eine unsichere Stelle ist gelb markiert."
            uncertain > 1 -> "Fertig. $uncertain unsichere Stellen sind gelb markiert."
            else -> "Fertig. Bitte lies den Text trotzdem kurz gegen."
        }
    }

    /** Liest alle Seiten gegliedert und legt daraus den Entwurf des neuen Dokuments an. */
    fun rebuild(docId: String) = start(docId, AiTaskKind.REBUILD) {
        val keys = mutableListOf<String>()
        val pages = eachPage(docId, AiTaskKind.REBUILD, null) { page ->
            val key = "$docId/${page.id}@${page.version}".also { keys += it }
            readPages[key] ?: reader.readStructure(repository.aiImage(docId, page)).also { readPages[key] = it }
        }
        val blocks = RebuiltParser.join(pages.map { RebuiltParser.parse(it) })
        if (blocks.isEmpty()) {
            // Leere Ergebnisse nicht aufheben, sonst fragt ein zweiter Versuch gar nicht mehr nach.
            keys.forEach { readPages.remove(it) }
            throw AiException("Auf den Seiten wurde kein Text gefunden.")
        }
        val style = repository.loadRebuild(docId)?.style ?: RebuiltDocument.Style.PLAIN
        repository.saveRebuild(docId, RebuiltDocument(blocks, style))
        keys.forEach { readPages.remove(it) }
        "Fertig. Bitte prüfe den Text, bevor du ihn speicherst."
    }

    fun cancel(docId: String) {
        jobs[docId]?.cancel()
    }

    fun dismissOutcome(docId: String) = _outcomes.update { it - docId }

    private suspend fun <T> eachPage(docId: String, kind: AiTaskKind, pageIds: Set<String>?, block: suspend (Page) -> T): List<T> {
        val ids = repository.store.get(docId)?.pages?.map { it.id }?.filter { pageIds == null || it in pageIds }.orEmpty()
        return ids.mapIndexedNotNull { i, id ->
            _running.update { it + (docId to AiTask(kind, i + 1, ids.size)) }
            // Vor jeder Seite neu prüfen: Dokument oder Zustimmung können sich inzwischen geändert haben.
            val doc = repository.store.get(docId) ?: throw AiException("Das Dokument wurde gelöscht.")
            doc.requireConsent(AiContent.IMAGE)
            doc.pages.find { it.id == id }?.let { block(it) }
        }
    }

    private fun start(docId: String, kind: AiTaskKind, work: suspend () -> String) {
        synchronized(this) {
            if (docId in _running.value) return
            _running.update { it + (docId to AiTask(kind, 1, repository.store.get(docId)?.pages?.size ?: 1)) }
        }
        dismissOutcome(docId)
        val job = scope.launch {
            val outcome = try {
                AiOutcome(kind, work(), failed = false)
            } catch (e: CancellationException) {
                null
            } catch (e: Exception) {
                AiOutcome(kind, e.message ?: "Unbekannter Fehler", failed = true)
            } catch (e: OutOfMemoryError) {
                AiOutcome(kind, "Zu wenig Arbeitsspeicher für dieses Bild.", failed = true)
            }
            if (outcome != null) _outcomes.update { it + (docId to outcome) }
        }
        jobs[docId] = job
        // Auch wenn vor dem ersten Schritt abgebrochen wurde.
        job.invokeOnCompletion {
            jobs.remove(docId, job)
            _running.update { it - docId }
        }
    }
}
