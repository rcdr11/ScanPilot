package de.rea.scanpilot

import de.rea.scanpilot.data.Page
import de.rea.scanpilot.data.ScanDocument
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.ScanFilter
import de.rea.scanpilot.ocr.OcrLine
import de.rea.scanpilot.ocr.OcrResult
import de.rea.scanpilot.pdf.DocxWriter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class ExportAndModelTest {

    @Test
    fun documentJsonRoundTrip() {
        val doc = ScanDocument(
            id = "d1", title = "Rechnung \"März\"", createdAt = 1, updatedAt = 2, mode = ScanMode.BOOK, starred = true,
            folder = "Steuern 2026",
            pages = listOf(
                Page(
                    "p1", ScanFilter.BW, hasOverlay = true, ocrText = "Hallo\nWelt", textEdited = true, version = 7,
                    crop = Quad(Pt(0.1f, 0.2f), Pt(0.9f, 0.1f), Pt(0.8f, 0.9f), Pt(0.2f, 0.8f)), brightness = 15, contrast = -20,
                ),
                Page("p2", ScanFilter.AUTO, ocrText = null),
            ),
        )
        assertEquals(doc, ScanDocument.fromJson(doc.toJson()))
        assertTrue(doc.ocrPending)
    }

    @Test
    fun ocrJsonRoundTrip() {
        val result = OcrResult(100, 200, listOf(OcrLine("Zeile", 1, 2, 3, 4)), "Zeile")
        val file = File.createTempFile("ocr", ".json").apply { deleteOnExit() }
        file.writeText(result.toJson().toString())
        assertEquals(result, OcrResult.read(file))
    }

    @Test
    fun docxIsValidOoxml() {
        val out = File.createTempFile("export", ".docx").apply { deleteOnExit() }
        DocxWriter.write("Titel <&>", listOf("Absatz eins\nweiter\n\nAbsatz zwei", "Seite 2 – Ümlaute & \u0001Steuerzeichen"), out)

        ZipFile(out).use { zip ->
            val names = zip.entries().toList().map { it.name }.toSet()
            assertEquals(setOf("[Content_Types].xml", "_rels/.rels", "word/document.xml"), names)
            val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            names.forEach { name -> zip.getInputStream(zip.getEntry(name)).use { factory.newDocumentBuilder().parse(it) } }
            val xml = zip.getInputStream(zip.getEntry("word/document.xml")).bufferedReader().readText()
            assertTrue(xml.contains("Titel &lt;&amp;&gt;"))
            assertTrue(xml.contains(">Absatz eins<") && xml.contains(">weiter<"))
            assertTrue(xml.contains("""<w:br w:type="page"/>"""))
            assertTrue(xml.contains("Ümlaute &amp; Steuerzeichen"))
        }
    }
}
