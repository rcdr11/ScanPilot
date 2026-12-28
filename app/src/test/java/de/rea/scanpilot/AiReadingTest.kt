package de.rea.scanpilot

import de.rea.scanpilot.ai.AiAssistant
import de.rea.scanpilot.ai.AiException
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.ai.ChatTurn
import de.rea.scanpilot.ai.ClaudeClient
import de.rea.scanpilot.ai.PageReader
import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.data.Page
import de.rea.scanpilot.data.ScanDocument
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.data.replaceSimilarLine
import de.rea.scanpilot.imaging.ScanFilter
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import kotlin.concurrent.thread

/** Prüft Anfrage und Auswertung gegen einen kleinen lokalen Server statt der echten Claude API. */
class AiReadingTest {
    private val requests = mutableListOf<JSONObject>()

    private fun <T> withServer(text: String, stopReason: String?, block: suspend (ClaudeClient) -> T): T =
        ServerSocket(0, 5, InetAddress.getLoopbackAddress()).use { server ->
            thread(isDaemon = true) {
                runCatching {
                    while (true) server.accept().use { socket ->
                        val input = socket.getInputStream()
                        val head = StringBuilder()
                        while (!head.endsWith("\r\n\r\n")) head.append(input.read().toChar())
                        val length = Regex("(?i)content-length: (\\d+)").find(head)!!.groupValues[1].toInt()
                        requests += JSONObject(String(input.readNBytes(length), Charsets.UTF_8))
                        val events = buildString {
                            fun event(json: JSONObject) = append("event: ${json.getString("type")}\ndata: $json\n\n")
                            event(JSONObject("""{"type":"message_start","message":{"id":"m","type":"message","role":"assistant","model":"x","content":[],"stop_reason":null,"stop_sequence":null,"usage":{"input_tokens":1,"output_tokens":1}}}"""))
                            event(JSONObject("""{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""))
                            text.chunked(7).forEach {
                                event(JSONObject().put("type", "content_block_delta").put("index", 0).put("delta", JSONObject().put("type", "text_delta").put("text", it)))
                            }
                            event(JSONObject("""{"type":"content_block_stop","index":0}"""))
                            if (stopReason != null) {
                                event(JSONObject("""{"type":"message_delta","delta":{"stop_reason":"$stopReason","stop_sequence":null},"usage":{"output_tokens":5}}"""))
                                event(JSONObject("""{"type":"message_stop"}"""))
                            }
                        }.toByteArray()
                        socket.getOutputStream().apply {
                            write("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nContent-Length: ${events.size}\r\nConnection: close\r\n\r\n".toByteArray())
                            write(events)
                            flush()
                        }
                    }
                }
            }
            runBlocking { block(ClaudeClient({ "test" }, "http://127.0.0.1:${server.localPort}")) }
        }

    private fun doc(consent: Set<AiContent>) = ScanDocument(
        "d", "Brief", 1, 1, ScanMode.DOCUMENT, listOf(Page("p", ScanFilter.AUTO, ocrText = "Hallo ⟦Welt⟧", aiText = true)), aiConsent = consent,
    )

    @Test
    fun sendsPageImageAndReturnsText() {
        val jpeg = byteArrayOf(1, 2, 3)
        assertEquals("Liebe Oma,\n⟦Grüße⟧", withServer("Liebe Oma,\n⟦Grüße⟧\n", "end_turn") { PageReader(it).readText(jpeg) })
        val content = requests.single().getJSONArray("messages").getJSONObject(0).getJSONArray("content")
        val source = content.getJSONObject(0).getJSONObject("source")
        assertEquals("image/jpeg", source.getString("media_type"))
        assertEquals(Base64.getEncoder().encodeToString(jpeg), source.getString("data"))
        assertEquals("text", content.getJSONObject(1).getString("type"))
        assertEquals("default", requests.single().getString("fallbacks"))
    }

    @Test
    fun emptyPageGivesEmptyText() = assertEquals("", withServer(PageReader.EMPTY, "end_turn") { PageReader(it).readStructure(byteArrayOf(1)) })

    @Test
    fun incompleteAnswersAreNeverTakenAsPageText() {
        for (stop in listOf("max_tokens", "refusal", null)) {
            assertThrows("$stop", AiException::class.java) { withServer("halber Te", stop) { PageReader(it).readText(byteArrayOf(1)) } }
        }
    }

    @Test
    fun assistantSendsOnlyWithTextConsent() {
        val question = listOf(ChatTurn(true, "Worum geht es?"))
        for (consent in listOf(emptySet(), setOf(AiContent.IMAGE))) {
            assertThrows(AiException::class.java) { withServer("x", "end_turn") { AiAssistant(it).ask(doc(consent), question) {} } }
        }
        assertTrue(requests.isEmpty())
        assertEquals("Ein Gruß.", withServer("Ein Gruß.", "end_turn") { AiAssistant(it).ask(doc(setOf(AiContent.TEXT)), question) {} })
        val sent = requests.single().toString()
        assertTrue(sent.contains("Hallo Welt"))
        assertFalse(sent.contains("image"))
    }

    @Test
    fun consentAndAiTextSurviveSaving() {
        val doc = doc(setOf(AiContent.TEXT))
        assertEquals(doc, ScanDocument.fromJson(doc.toJson()))
        // Dokumente aus älteren Versionen haben noch keine Zustimmung.
        assertEquals(emptySet<AiContent>(), ScanDocument.fromJson(doc.toJson().apply { remove("aiConsent") }).aiConsent)
    }

    @Test
    fun marks() {
        val text = "Betrag ⟦12,50⟧ an ⟦…⟧"
        assertEquals(2, AiMarks.count(text))
        assertEquals("Betrag 12,50 an …", AiMarks.strip(text))
        assertEquals("Betrag 12,50 (?) an (unleserlich)", AiMarks.render(text, keep = true))
    }

    @Test
    fun editedLineReplacesMostSimilarLine() {
        val text = "Rechnung Nr. 17\nBetrag: 120,00 €\nDanke"
        assertEquals("Rechnung Nr. 17\nBetrag: 99,00 €\nDanke", replaceSimilarLine(text, "Betrag: l20,00 €", "Betrag: 99,00 €"))
        assertEquals(text, replaceSimilarLine(text, "völlig andere Zeile hier", "neu"))
    }
}
