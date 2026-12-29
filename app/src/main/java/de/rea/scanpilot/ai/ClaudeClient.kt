package de.rea.scanpilot.ai

import com.anthropic.client.AnthropicClient
import com.anthropic.client.okhttp.AnthropicOkHttpClient
import com.anthropic.core.JsonValue
import com.anthropic.errors.AnthropicIoException
import com.anthropic.errors.AnthropicServiceException
import com.anthropic.errors.RateLimitException
import com.anthropic.errors.UnauthorizedException
import com.anthropic.models.beta.messages.BetaOutputConfig
import com.anthropic.models.beta.messages.BetaStopReason
import com.anthropic.models.beta.messages.MessageCreateParams
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

class AiException(message: String) : Exception(message)

/** Antworttext und ob er am Längenlimit abgeschnitten wurde. */
data class AiReply(val text: String, val truncated: Boolean)

/** Gemeinsamer Zugang zur Claude API mit dem Schlüssel des Nutzers. [baseUrl] ist nur für Tests. */
class ClaudeClient(private val apiKey: () -> String?, private val baseUrl: String? = null) {
    private var cachedKey: String? = null
    private var cachedClient: AnthropicClient? = null

    @Synchronized
    private fun client(): AnthropicClient {
        val key = apiKey() ?: throw AiException("Bitte zuerst in den Einstellungen einen Claude-API-Schlüssel hinterlegen.")
        if (key != cachedKey || cachedClient == null) {
            cachedClient?.close()
            cachedClient = AnthropicOkHttpClient.builder().apiKey(key).apply { baseUrl?.let { baseUrl(it) } }.build()
            cachedKey = key
        }
        return cachedClient!!
    }

    /** Streamt die Antwort; [onPartial] erhält jeweils den bisher empfangenen Gesamttext. Abbrechen beendet die Verbindung. */
    suspend fun stream(
        maxTokens: Long,
        onPartial: (String) -> Unit = {},
        request: MessageCreateParams.Builder.() -> Unit,
    ): AiReply = withContext(Dispatchers.IO) {
        val params = MessageCreateParams.builder()
            .model(MODEL)
            .maxTokens(maxTokens)
            // Abgelehnte Anfragen serverseitig auf dem empfohlenen Ausweichmodell wiederholen.
            .addBeta("server-side-fallback-2026-07-01")
            .putAdditionalBodyProperty("fallbacks", JsonValue.from("default"))
            .outputConfig(BetaOutputConfig.builder().effort(BetaOutputConfig.Effort.MEDIUM).build())
            .apply(request)
            .build()

        val answer = StringBuilder()
        var stopReason: BetaStopReason? = null
        try {
            client().beta().messages().createStreaming(params).use { response ->
                response.stream().forEach { event ->
                    ensureActive()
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
            throw AiException(serviceError(e.statusCode(), e.message.orEmpty()))
        } catch (e: AnthropicIoException) {
            throw AiException("Keine Verbindung zur Claude API. Bitte Internetverbindung prüfen.")
        }

        when (stopReason) {
            null -> throw AiException("Die Verbindung zur Claude API ist abgebrochen. Bitte erneut versuchen.")
            BetaStopReason.REFUSAL -> throw AiException("Claude hat diese Anfrage abgelehnt.")
            else -> AiReply(answer.toString().trim(), truncated = stopReason == BetaStopReason.MAX_TOKENS)
        }
    }

    private fun serviceError(status: Int, detail: String): String = when {
        detail.contains("credit balance", ignoreCase = true) -> "Das Guthaben des Claude-Kontos ist aufgebraucht."
        status == 403 -> "Der API-Schlüssel darf diese Funktion nicht nutzen."
        status == 413 -> "Das Bild ist zu groß für die Claude API."
        status >= 500 -> "Die Claude API ist gerade überlastet oder gestört. Bitte später erneut versuchen."
        else -> "Claude-API-Fehler ($status): $detail"
    }

    companion object {
        const val MODEL = "claude-opus-5-5"
    }
}
