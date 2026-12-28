package de.rea.scanpilot.rebuild

import de.rea.scanpilot.pdf.Ooxml
import de.rea.scanpilot.pdf.Ooxml.text
import de.rea.scanpilot.rebuild.Block.Kind
import java.io.File
import java.util.zip.ZipOutputStream
import kotlin.math.roundToInt

/** Schreibt das neu erstellte Dokument als bearbeitbare Word-Datei mit Überschriften, Listen und echten Tabellen. */
object RebuiltDocxWriter {
    private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
    private const val TYPES = "http://schemas.openxmlformats.org/package/2006"

    /** Nutzbare Breite in Twips: A4 abzüglich der Ränder. */
    private const val CONTENT_WIDTH = 11906 - 2 * 1304

    fun write(blocks: List<Block>, style: RebuiltDocument.Style, out: File) {
        out.parentFile?.mkdirs()
        val body = blocks.joinToString("") { if (it is Block.Text) paragraph(it) else table(it as Block.Table) }
        val document = """${Ooxml.XML}
<w:document xmlns:w="$W"><w:body>$body<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="1304" w:right="1304" w:bottom="1304" w:left="1304" w:header="708" w:footer="708" w:gutter="0"/></w:sectPr></w:body></w:document>"""

        ZipOutputStream(out.outputStream()).use { zip ->
            zip.text(
                "[Content_Types].xml",
                """${Ooxml.XML}
<Types xmlns="$TYPES/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/><Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/></Types>""",
            )
            zip.text(
                "_rels/.rels",
                """${Ooxml.XML}
<Relationships xmlns="$TYPES/relationships"><Relationship Id="rId1" Type="${Ooxml.REL_OFFICE}/officeDocument" Target="word/document.xml"/></Relationships>""",
            )
            zip.text(
                "word/_rels/document.xml.rels",
                """${Ooxml.XML}
<Relationships xmlns="$TYPES/relationships"><Relationship Id="rId1" Type="${Ooxml.REL_OFFICE}/styles" Target="styles.xml"/></Relationships>""",
            )
            zip.text("word/styles.xml", styles(style))
            zip.text("word/document.xml", document)
        }
    }

    private fun styles(style: RebuiltDocument.Style): String {
        fun size(pt: Int) = (pt * 2 * style.scale).roundToInt()
        fun heading(id: String, name: String, level: Int, pt: Int, before: Int) =
            """<w:style w:type="paragraph" w:styleId="$id"><w:name w:val="$name"/><w:basedOn w:val="Normal"/><w:next w:val="Normal"/><w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="$before" w:after="120"/><w:outlineLvl w:val="$level"/></w:pPr><w:rPr><w:b/><w:sz w:val="${size(pt)}"/></w:rPr></w:style>"""
        return """${Ooxml.XML}
<w:styles xmlns:w="$W"><w:docDefaults><w:rPrDefault><w:rPr><w:rFonts w:ascii="${style.wordFont}" w:hAnsi="${style.wordFont}" w:cs="${style.wordFont}"/><w:sz w:val="${size(11)}"/></w:rPr></w:rPrDefault></w:docDefaults><w:style w:type="paragraph" w:default="1" w:styleId="Normal"><w:name w:val="Normal"/><w:qFormat/><w:pPr><w:spacing w:after="140" w:line="269" w:lineRule="auto"/></w:pPr></w:style>${heading("Heading1", "heading 1", 0, 18, 0)}${heading("Heading2", "heading 2", 1, 13, 240)}</w:styles>"""
    }

    private fun paragraph(block: Block.Text): String {
        val props = when (block.kind) {
            Kind.TITLE -> """<w:pStyle w:val="Heading1"/>"""
            Kind.HEADING -> """<w:pStyle w:val="Heading2"/>"""
            Kind.PARAGRAPH -> ""
            Kind.LIST -> {
                val left = 425 * (block.level + 1)
                """<w:tabs><w:tab w:val="left" w:pos="$left"/></w:tabs><w:spacing w:after="60"/><w:ind w:left="$left" w:hanging="425"/>"""
            }
        }
        val marker = if (block.kind == Kind.LIST) """<w:r><w:t>${Ooxml.escape(block.marker)}</w:t><w:tab/></w:r>""" else ""
        return """<w:p><w:pPr>$props</w:pPr>$marker${run(block.text)}</w:p>"""
    }

    private fun table(table: Block.Table): String {
        val width = CONTENT_WIDTH / table.columns.coerceAtLeast(1)
        val borders = listOf("top", "left", "bottom", "right", "insideH", "insideV")
            .joinToString("") { """<w:$it w:val="single" w:sz="4" w:space="0" w:color="808080"/>""" }
        val rows = table.rows.mapIndexed { r, row ->
            val header = table.header && r == 0
            val cells = row.mapIndexed { c, text ->
                val align = if (table.isNumeric(c)) """<w:jc w:val="right"/>""" else ""
                val shade = if (header) """<w:shd w:val="clear" w:color="auto" w:fill="EDEDED"/>""" else ""
                """<w:tc><w:tcPr><w:tcW w:w="$width" w:type="dxa"/>$shade</w:tcPr><w:p><w:pPr><w:spacing w:before="40" w:after="40"/>$align</w:pPr>${run(text, bold = header)}</w:p></w:tc>"""
            }.joinToString("")
            """<w:tr>${if (header) "<w:trPr><w:tblHeader/></w:trPr>" else ""}$cells</w:tr>"""
        }.joinToString("")
        val grid = List(table.columns) { """<w:gridCol w:w="$width"/>""" }.joinToString("")
        // Word verbindet direkt aufeinanderfolgende Tabellen, deshalb folgt immer ein kleiner leerer Absatz.
        return """<w:tbl><w:tblPr><w:tblW w:w="5000" w:type="pct"/><w:tblBorders>$borders</w:tblBorders></w:tblPr><w:tblGrid>$grid</w:tblGrid>$rows</w:tbl><w:p><w:pPr><w:spacing w:after="60"/></w:pPr></w:p>"""
    }

    private fun run(text: String, bold: Boolean = false): String {
        val lines = text.lines().joinToString("<w:br/>") { """<w:t xml:space="preserve">${Ooxml.escape(it)}</w:t>""" }
        return "<w:r>${if (bold) "<w:rPr><w:b/></w:rPr>" else ""}$lines</w:r>"
    }
}
