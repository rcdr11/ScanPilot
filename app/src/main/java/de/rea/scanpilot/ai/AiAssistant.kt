package de.rea.scanpilot.ai

import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaTextBlockParam
import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.data.ScanDocument

data class ChatTurn(val fromUser: Boolean, val text: String)

/**
 * Fragen an ein gescanntes Dokument (Zusammenfassen, Fakten suchen, Q&A) über die Claude API.
 * Der Nutzer hinterlegt seinen eigenen API-Schlüssel in den Einstellungen.
 */
class AiAssistant(private val claude: ClaudeClient) {
    /**
     * Streamt die Antwort; [onPartial] erhält jeweils den bisher empfangenen Gesamttext.
     * [history] endet mit der aktuellen Nutzerfrage.
     */
    suspend fun ask(doc: ScanDocument, history: List<ChatTurn>, onPartial: (String) -> Unit): String {
        doc.requireConsent(AiContent.TEXT)
        if (doc.fullText.isBlank()) throw AiException("Dieses Dokument enthält noch keinen erkannten Text. Bitte zuerst die Texterkennung ausführen.")
        val documentText = doc.pages.mapIndexed { i, p -> "[Seite ${i + 1}]\n${p.plainText}" }.joinToString("\n\n")

        val reply = claude.stream(maxTokens = 16000L, onPartial = onPartial) {
            systemOfBetaTextBlockParams(
                listOf(
                    BetaTextBlockParam.builder().text(SYSTEM_PROMPT).build(),
                    // Der Dokumenttext bleibt über die ganze Unterhaltung gleich → Prompt-Caching.
                    BetaTextBlockParam.builder()
                        .text("<dokument titel=\"${doc.title.replace("\"", "'")}\">\n$documentText\n</dokument>")
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build(),
                ),
            )
            history.forEach { if (it.fromUser) addUserMessage(it.text) else addAssistantMessage(it.text) }
        }
        return if (reply.truncated) reply.text + "\n\n… (Antwort gekürzt)" else reply.text
    }

    companion object {
        private val SYSTEM_PROMPT = """
            Du bist der Dokument-Assistent der Scanner-App ScanPilot. Der Nutzer hat ein Dokument gescannt;
            dessen per Texterkennung gewonnener Text steht unten im Element <dokument>. Die Texterkennung kann
            einzelne Zeichen falsch gelesen haben – gleiche offensichtliche Fehler stillschweigend aus.

            Beantworte Fragen ausschließlich auf Grundlage dieses Dokuments. Wenn etwas nicht im Dokument steht,
            sag das klar, statt zu raten. Nenne bei Fakten wie Beträgen, Fristen, Namen oder Vertragsdetails die
            genaue Angabe aus dem Dokument. Antworte in der Sprache, in der der Nutzer fragt (standardmäßig Deutsch),
            knapp und gut lesbar auf einem Smartphone-Bildschirm: kurze Absätze, Aufzählungen nur bei Listen,
            keine Tabellen.
        """.trimIndent()
    }
}

/** Letzte Sperre vor dem Senden: ohne Zustimmung für genau diese Art von Inhalt verlässt nichts das Gerät. */
fun ScanDocument.requireConsent(content: AiContent) {
    if (content !in aiConsent) throw AiException("Für dieses Dokument fehlt die Zustimmung zum Senden an Anthropic.")
}
