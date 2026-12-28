package de.rea.scanpilot

import de.rea.scanpilot.rebuild.Block
import de.rea.scanpilot.rebuild.Block.Kind
import de.rea.scanpilot.rebuild.RebuiltDocument
import de.rea.scanpilot.rebuild.RebuiltDocxWriter
import de.rea.scanpilot.rebuild.RebuiltParser
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class RebuildTest {
    private fun p(text: String) = Block.Text(Kind.PARAGRAPH, text)

    private val sample = """
        # Vereinsfest

        Liebe Mitglieder,
        z. B. am **Samstag** & Sonntag.

        ## Einkauf
        - Brot
          - Vollkorn
        2. Käse
        - [x] Wein

        | Artikel | Preis |
        |---|---:|
        | Saft \| Wasser | 1.234,50 € |
        | Tee | ⟦3,20⟧ |

        ---
        Unterschrift: ________
    """.trimIndent()

    @Test
    fun parsesStructure() = assertEquals(
        listOf(
            Block.Text(Kind.TITLE, "Vereinsfest"),
            p("Liebe Mitglieder,\nz. B. am Samstag & Sonntag."),
            Block.Text(Kind.HEADING, "Einkauf"),
            Block.Text(Kind.LIST, "Brot", "•"),
            Block.Text(Kind.LIST, "Vollkorn", "•", 1),
            Block.Text(Kind.LIST, "Käse", "2."),
            Block.Text(Kind.LIST, "Wein", "☒"),
            Block.Table(listOf(listOf("Artikel", "Preis"), listOf("Saft | Wasser", "1.234,50 €"), listOf("Tee", "⟦3,20⟧")), header = true),
            p("Unterschrift: ________"),
        ),
        RebuiltParser.parse(sample),
    )

    @Test
    fun tableWithoutHeaderAndUnevenRows() = assertEquals(
        listOf(Block.Table(listOf(listOf("a", "b", ""), listOf("c", "d", "e")), header = false)),
        RebuiltParser.parse("| a | b |\n| c | d | e |"),
    )

    @Test
    fun joinsParagraphsAcrossPages() {
        fun join(a: String, b: String) = RebuiltParser.join(listOf(listOf(p(a)), listOf(p(b))))
        assertEquals(listOf(p("Wir treffen uns am alten Tor.")), join("Wir treffen uns am", "alten Tor."))
        assertEquals(listOf(p("die Versicherung")), join("die Versiche-", "rung"))
        assertEquals(listOf(p("Ende."), p("neuer Satz")), join("Ende.", "neuer Satz"))
        assertEquals(listOf(p("Zeile"), p("Anderer")), join("Zeile", "Anderer"))
    }

    @Test
    fun jsonRoundTripKeepsEditedText() {
        val doc = RebuiltDocument(RebuiltParser.parse(sample) + p("# kein Titel\n\n- | bleibt Text"), RebuiltDocument.Style.HANDWRITING)
        assertEquals(doc, RebuiltDocument.fromJson(JSONObject(doc.toJson().toString())))
    }

    @Test
    fun numericColumns() {
        val table = Block.Table(listOf(listOf("Name", "Preis"), listOf("Tee", "3,20 (?)"), listOf("A4", "1.234,50 €")), header = true)
        assertFalse(table.isNumeric(0))
        assertTrue(table.isNumeric(1))
    }

    @Test
    fun docxIsValidOoxml() {
        val out = File.createTempFile("rebuild", ".docx").apply { deleteOnExit() }
        RebuiltDocxWriter.write(RebuiltParser.parse(sample), RebuiltDocument.Style.CLASSIC, out)
        ZipFile(out).use { zip ->
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            val docs = zip.entries().toList().associate { e -> e.name to zip.getInputStream(e).use { factory.newDocumentBuilder().parse(it) } }
            val body = docs.getValue("word/document.xml")
            assertEquals(1, body.getElementsByTagName("w:tbl").length)
            assertEquals(6, body.getElementsByTagName("w:tc").length)
            assertTrue(body.documentElement.textContent.contains("Samstag & Sonntag"))
            assertTrue("word/styles.xml" in docs)
        }
    }
}
