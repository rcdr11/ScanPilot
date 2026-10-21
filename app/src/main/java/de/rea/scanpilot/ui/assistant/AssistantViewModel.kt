package de.rea.scanpilot.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.ai.ChatTurn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class AssistantViewModel(private val c: AppContainer, private val docId: String) : ViewModel() {
    val turns = MutableStateFlow<List<ChatTurn>>(emptyList())
    val streaming = MutableStateFlow<String?>(null)
    val error = MutableStateFlow<String?>(null)
    val preparing = MutableStateFlow(false)
    val settings = c.settings.state

    val busy: Boolean get() = streaming.value != null || preparing.value

    fun send(question: String) {
        val q = question.trim()
        if (q.isEmpty() || busy) return
        error.value = null
        val history = turns.value + ChatTurn(fromUser = true, text = q)
        turns.value = history
        viewModelScope.launch {
            try {
                preparing.value = true
                c.repository.recognizeText(docId)
                preparing.value = false
                val doc = c.store.get(docId) ?: return@launch
                val pagedText = doc.pages.mapIndexed { i, p -> "[Seite ${i + 1}]\n${p.ocrText.orEmpty()}" }.joinToString("\n\n")
                streaming.value = ""
                val answer = c.assistant.ask(doc.title, if (doc.fullText.isBlank()) "" else pagedText, history) { partial ->
                    streaming.value = partial
                }
                turns.value = history + ChatTurn(fromUser = false, text = answer)
            } catch (e: Exception) {
                // Frage zurücknehmen, damit der Verlauf abwechselnd Nutzer/Assistent bleibt.
                turns.value = history.dropLast(1)
                error.value = e.message ?: "Unbekannter Fehler"
            } finally {
                preparing.value = false
                streaming.value = null
            }
        }
    }

    fun reset() {
        if (busy) return
        turns.value = emptyList()
        error.value = null
    }
}
