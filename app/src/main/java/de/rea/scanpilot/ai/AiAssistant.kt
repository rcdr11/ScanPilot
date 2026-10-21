package de.rea.scanpilot.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaCacheControlEphemeral
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.BetaTextBlockParam
import com.anthropic.models.beta.messages.MessageCreateParams
import de.rea.scanpilot.data.Settings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

data class ChatTurn(val fromUser: Boolean, val text: String)

class AiException(message: String) : Exception(message)

/**
 * Fragen an ein gescanntes Dokument (Zusammenfassen, Fakten suchen, Q&A) über die Claude API.
 * Der Nutzer hinterlegt seinen eigenen API-Schlüssel in den Einstellungen.
 */
class AiAssistant(private val settings: Settings) {
    private var cachedKey: String? = null
    private var cachedClient: AnthropicClient? = null

    private fun client(): AnthropicClient {
        val key = settings.apiKey ?: throw AiException("Bitte zuerst in den Einstellungen einen Claude-API-Schlüssel hinterlegen.")
        if (key != cachedKey || cachedClient == null) {
            cachedClient?.close()
            cachedClient = AnthropicOkHttpClient.builder().apiKey(key).build()
            cachedKey = key
        }
        return cachedClient!!
    }

    /**
     * Streamt die Antwort; [onPartial] erhält jeweils den bisher empfangenen Gesamttext.
     * [history] endet mit der aktuellen Nutzerfrage.
     */
    suspend fun ask(
        title: String,
        documentText: String,
        history: List<ChatTurn>,
        onPartial: (String) -> Unit,
    ): String = withContext(Dispatchers.IO) {
        if (documentText.isBlank()) throw AiException("Dieses Dokument enthält noch keinen erkannten Text. Bitte zuerst die Texterkennung ausführen.")

        val builder = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(16000L)
            // Abgelehnte Anfragen serverseitig auf dem empfohlenen Ausweichmodell wiederholen.
            .addBeta("server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
            .systemOfBetaTextBlockParams(
                listOf(
                    BetaTextBlockParam.builder().text(SYSTEM_PROMPT).build(),
                    // Der Dokumenttext bleibt über die ganze Unterhaltung gleich → Prompt-Caching.
                    BetaTextBlockParam.builder()
                        .text("<dokument titel=\"${title.replace("\"", "'")}\">\n$documentText\n</dokument>")
                        .cacheControl(BetaCacheControlEphemeral.builder().build())
                        .build(),
                ),
            )
        history.forEach { if (it.fromUser) builder.addUserMessage(it.text) else builder.addAssistantMessage(it.text) }

        val answer = StringBuilder()
        var stopReason: BetaStopReason? = null
        try {
            client().beta().messages().createStreaming(builder.build()).use { response ->
                response.stream().forEach { event ->
                    event.contentBlockDelta().ifPresent { delta ->
                        delta.delta().text().ifPresent {
                            answer.append(it.text())
                            onPartial(answer.toString())
                        }
                    }
                    event.messageDelta().ifPresent { md -> md.delta().stopReason().ifPresent { stopReason = it } }
                }
            }
        } catch (e: UnauthorizedException) {
            throw AiException("Der API-Schlüssel wurde abgelehnt. Bitte in den Einstellungen prüfen.")
        } catch (e: RateLimitException) {
            throw AiException("Zu viele Anfragen – bitte kurz warten und erneut versuchen.")
        } catch (e: AnthropicServiceException) {
            throw AiException("Claude-API-Fehler (${e.statusCode()}): ${e.message}")
        } catch (e: AnthropicIoException) {
            throw AiException("Keine Verbindung zur Claude API. Bitte Internetverbindung prüfen.")
        }

        when (stopReason) {
            BetaStopReason.REFUSAL -> throw AiException("Diese Anfrage kann der Assistent nicht beantworten.")
            BetaStopReason.MAX_TOKENS -> answer.append("\n\n… (Antwort gekürzt)")
            else -> Unit
        }
        answer.toString().trim()
    }

    companion object {
        const val MODEL = "claude-opus-5-5"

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
