package de.rea.scanpilot.pdf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Minimaler, von Word/LibreOffice/Google Docs lesbarer DOCX-Export des erkannten Texts. */
object DocxWriter {

    fun write(title: String, pages: List<String>, out: File) {
        out.parentFile?.mkdirs()
        val body = StringBuilder()
        body.append(paragraph(title, bold = true, sizeHalfPt = 32))
        pages.forEachIndexed { index, text ->
            if (index > 0) body.append("""<w:p><w:r><w:br w:type="page"/></w:r></w:p>""")
            // Eine Zeile des Scans = ein Absatz; so bleiben Listen, Adressen und Tabellenzeilen erhalten.
            text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { body.append(paragraph(it)) }
        }
        val document = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1417" w:right="1417" w:bottom="1134" w:left="1417" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr></w:body></w:document>"""

        ZipOutputStream(out.outputStream()).use { zip ->
            zip.entry("[Content_Types].xml", CONTENT_TYPES)
            zip.entry("_rels/.rels", RELS)
            zip.entry("word/document.xml", document)
        }
    }

    private fun paragraph(text: String, bold: Boolean = false, sizeHalfPt: Int = 22): String {
        val rPr = buildString {
            append("<w:rPr>")
            if (bold) append("<w:b/>")
            append("""<w:sz w:val="$sizeHalfPt"/></w:rPr>""")
        }
        return """<w:p><w:pPr><w:spacing w:after="160"/></w:pPr><w:r>$rPr<w:t xml:space="preserve">${escape(text)}</w:t></w:r></w:p>"""
    }

    private fun escape(s: String) = buildString {
        for (c in s) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c.code < 0x20 && c != '\t' -> Unit
            else -> append(c)
        }
    }

    private fun ZipOutputStream.entry(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    private const val CONTENT_TYPES = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>"""

    private const val RELS = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>"""
}
