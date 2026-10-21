package de.rea.scanpilot

import de.rea.scanpilot.pdf.PptxWriter
import de.rea.scanpilot.pdf.XlsxWriter
import de.rea.scanpilot.pdf.XlsxWriter.Cell
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile
import javax.xml.parsers.DocumentBuilderFactory

class OfficeExportTest {
    /** Exporte zusätzlich hier ablegen, damit sie mit externen Werkzeugen geprüft werden können. */
    private val outDir = File(System.getProperty("java.io.tmpdir"), "scanpilot-office-test").apply { mkdirs() }

    @Test
    fun splitsInvoiceLinesIntoNumberCells() {
        assertEquals(
            listOf(Cell.Text("Strom Arbeitspreis"), Cell.Number(312.0), Cell.Text("kWh"), Cell.Number(98.28), Cell.Text("EUR")),
            XlsxWriter.splitLine("Strom Arbeitspreis 312 kWh 98,28 EUR"),
        )
        assertEquals(listOf(Cell.Text("Summe"), Cell.Number(1234.56)), XlsxWriter.splitLine("Summe 1.234,56"))
        // Kennungen bleiben Text: IBAN-Blöcke, Telefonnummern mit führender Null, PLZ, Kundennummern
        assertEquals(listOf(Cell.Text("Konto DE12 3456 7890 1234 5678 90")), XlsxWriter.splitLine("Konto DE12 3456 7890 1234 5678 90"))
        assertEquals(listOf(Cell.Text("Tel. 0800 123 4567")), XlsxWriter.splitLine("Tel. 0800 123 4567"))
        assertEquals(listOf(Cell.Text("Umsatzsteuer"), Cell.Number(19.0), Cell.Text("%"), Cell.Number(21.05), Cell.Text("EUR")), XlsxWriter.splitLine("Umsatzsteuer 19 % 21,05 EUR"))
        assertEquals(listOf(Cell.Text("Kundennummer: 778812")), XlsxWriter.splitLine("Kundennummer: 778812"))
        assertEquals(listOf(Cell.Text("Summe"), Cell.Number(0.5)), XlsxWriter.splitLine("Summe 0,50"))
        // Datum und Rechnungsnummer bleiben Text
        assertEquals(listOf(Cell.Text("Datum: 02.10.2026 Nr. 2026-10458")), XlsxWriter.splitLine("Datum: 02.10.2026 Nr. 2026-10458"))
    }

    @Test
    fun xlsxIsWellFormed() {
        val out = File(outDir, "test.xlsx")
        XlsxWriter.write(listOf("Rechnung <Test> & Co\nNettobetrag 110,78 EUR", "Seite 2\nMahngebühr 5,00"), out)
        assertAllXmlParses(out)
        ZipFile(out).use { zip ->
            val sheet = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml")).bufferedReader().readText()
            assertTrue(sheet.contains("<v>110.78</v>"))
            assertTrue(sheet.contains("Rechnung &lt;Test&gt; &amp; Co"))
            assertTrue(zip.getEntry("xl/worksheets/sheet2.xml") != null)
        }
    }

    @Test
    fun pptxIsWellFormed() {
        // Winziges, gültiges JPEG (1×1 px)
        val jpeg = File(outDir, "pixel.jpg").apply {
            writeBytes(
                java.util.Base64.getDecoder().decode(
                    "/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAP//////////////////////////////////////////////////////////////////////////////////////wgALCAABAAEBAREA/8QAFBABAAAAAAAAAAAAAAAAAAAAAP/aAAgBAQABPxA=",
                ),
            )
        }
        val out = File(outDir, "test.pptx")
        PptxWriter.write(
            listOf(PptxWriter.Slide(jpeg, 1000, 1414, "Zeile 1\nZeile <2>"), PptxWriter.Slide(jpeg, 1414, 1000, "")),
            out,
        )
        assertAllXmlParses(out)
        ZipFile(out).use { zip ->
            assertTrue(zip.getEntry("ppt/media/image2.jpeg") != null)
            val slide = zip.getInputStream(zip.getEntry("ppt/slides/slide1.xml")).bufferedReader().readText()
            assertTrue(slide.contains("Zeile &lt;2&gt;"))
        }
    }

    private fun assertAllXmlParses(file: File) {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        ZipFile(file).use { zip ->
            zip.entries().toList().filter { it.name.endsWith(".xml") || it.name.endsWith(".rels") }.forEach { e ->
                zip.getInputStream(e).use { factory.newDocumentBuilder().parse(it) }
            }
        }
    }
}
