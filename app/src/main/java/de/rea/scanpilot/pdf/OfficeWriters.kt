package de.rea.scanpilot.pdf

import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Gemeinsame Hilfen für die OOXML-Exporte. */
internal object Ooxml {
    fun escape(s: String) = buildString {
        for (c in s) when {
            c == '&' -> append("&amp;")
            c == '<' -> append("&lt;")
            c == '>' -> append("&gt;")
            c == '"' -> append("&quot;")
            c.code < 0x20 && c != '\t' -> Unit
            else -> append(c)
        }
    }

    fun ZipOutputStream.text(name: String, content: String) {
        putNextEntry(ZipEntry(name))
        write(content.toByteArray(Charsets.UTF_8))
        closeEntry()
    }

    fun ZipOutputStream.file(name: String, source: File) {
        putNextEntry(ZipEntry(name))
        source.inputStream().use { it.copyTo(this) }
        closeEntry()
    }

    const val XML = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>"""
    const val REL_OFFICE = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
}

/**
 * Excel-Export des erkannten Texts: ein Arbeitsblatt je Seite, eine Zeile je Textzeile.
 * Zahlen (deutsches Format, z. B. 1.234,56) landen als echte Zahlen in eigenen Zellen,
 * damit Beträge aus Rechnungen direkt summiert werden können.
 */
object XlsxWriter {
    /** Beträge mit Komma, Zahlen mit Tausenderpunkt oder kurze Mengen (1–3 Stellen, ohne führende Null). */
    private val number = Regex("""^-?((\d{1,3}(\.\d{3})+|\d+),\d+|\d{1,3}(\.\d{3})+|[1-9]\d{0,2}|0)$""")

    sealed interface Cell {
        data class Text(val value: String) : Cell
        data class Number(val value: Double) : Cell
    }

    fun splitLine(line: String): List<Cell> {
        val cells = mutableListOf<Cell>()
        val text = StringBuilder()
        fun flush() {
            if (text.isNotBlank()) cells += Cell.Text(text.toString().trim())
            text.clear()
        }
        val tokens = line.trim().split(Regex("""\s+"""))
        // Mehrere reine Ziffernblöcke hintereinander (Telefon, IBAN, Codes) sind eine Kennung, keine Zahlen.
        val digits = tokens.map { it.all(Char::isDigit) }
        val inDigitRun = tokens.indices.map { i -> digits[i] && ((i > 0 && digits[i - 1]) || (i < tokens.lastIndex && digits[i + 1])) }
        for ((i, token) in tokens.withIndex()) {
            if (!inDigitRun[i] && number.matches(token)) {
                flush()
                cells += Cell.Number(token.replace(".", "").replace(',', '.').toDouble())
            } else {
                if (text.isNotEmpty()) text.append(' ')
                text.append(token)
            }
        }
        flush()
        return cells
    }

    fun write(pages: List<String>, out: File) {
        out.parentFile?.mkdirs()
        val sheets = pages.ifEmpty { listOf("") }
        ZipOutputStream(out.outputStream()).use { zip ->
            with(Ooxml) {
                zip.text("[Content_Types].xml", buildString {
                    append(XML)
                    append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                    append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
                    append("""<Default Extension="xml" ContentType="application/xml"/>""")
                    append("""<Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>""")
                    sheets.indices.forEach {
                        append("""<Override PartName="/xl/worksheets/sheet${it + 1}.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>""")
                    }
                    append("</Types>")
                })
                zip.text("_rels/.rels", """$XML<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_OFFICE/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
                zip.text("xl/workbook.xml", buildString {
                    append(XML)
                    append("""<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="$REL_OFFICE"><sheets>""")
                    sheets.indices.forEach { append("""<sheet name="Seite ${it + 1}" sheetId="${it + 1}" r:id="rId${it + 1}"/>""") }
                    append("</sheets></workbook>")
                })
                zip.text("xl/_rels/workbook.xml.rels", buildString {
                    append(XML)
                    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                    sheets.indices.forEach {
                        append("""<Relationship Id="rId${it + 1}" Type="$REL_OFFICE/worksheet" Target="worksheets/sheet${it + 1}.xml"/>""")
                    }
                    append("</Relationships>")
                })
                sheets.forEachIndexed { i, page -> zip.text("xl/worksheets/sheet${i + 1}.xml", sheet(page)) }
            }
        }
    }

    private fun sheet(page: String) = buildString {
        append(Ooxml.XML)
        append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        append("""<cols><col min="1" max="1" width="40" customWidth="1"/><col min="2" max="8" width="14" customWidth="1"/></cols><sheetData>""")
        page.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEachIndexed { r, line ->
            val row = r + 1
            append("""<row r="$row">""")
            splitLine(line).forEachIndexed { c, cell ->
                val ref = column(c) + row
                when (cell) {
                    is Cell.Number -> append("""<c r="$ref"><v>${cell.value}</v></c>""")
                    is Cell.Text -> append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${Ooxml.escape(cell.value)}</t></is></c>""")
                }
            }
            append("</row>")
        }
        append("</sheetData></worksheet>")
    }

    private fun column(index: Int): String {
        var n = index + 1
        val sb = StringBuilder()
        while (n > 0) {
            val rem = (n - 1) % 26
            sb.insert(0, 'A' + rem)
            n = (n - 1) / 26
        }
        return sb.toString()
    }
}

/**
 * PowerPoint-Export: eine Folie je Seite mit dem Seitenbild; der erkannte Text liegt als Textfeld
 * hinter dem Bild – unsichtbar, aber durchsuchbar und über den Auswahlbereich bearbeitbar.
 */
object PptxWriter {
    private const val EMU_PER_MM = 36000L

    data class Slide(val image: File, val width: Int, val height: Int, val text: String)

    fun write(slides: List<Slide>, out: File) {
        require(slides.isNotEmpty()) { "Keine Seiten" }
        out.parentFile?.mkdirs()
        val landscape = slides.first().width > slides.first().height
        val cx = (if (landscape) 297 else 210) * EMU_PER_MM
        val cy = (if (landscape) 210 else 297) * EMU_PER_MM
        val n = slides.size
        ZipOutputStream(out.outputStream()).use { zip ->
            with(Ooxml) {
                zip.text("[Content_Types].xml", buildString {
                    append(XML)
                    append("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">""")
                    append("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
                    append("""<Default Extension="xml" ContentType="application/xml"/>""")
                    append("""<Default Extension="jpeg" ContentType="image/jpeg"/>""")
                    append("""<Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>""")
                    append("""<Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>""")
                    append("""<Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>""")
                    append("""<Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>""")
                    (1..n).forEach {
                        append("""<Override PartName="/ppt/slides/slide$it.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>""")
                    }
                    append("</Types>")
                })
                zip.text("_rels/.rels", """$XML<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_OFFICE/officeDocument" Target="ppt/presentation.xml"/></Relationships>""")
                zip.text("ppt/presentation.xml", buildString {
                    append(XML)
                    append("""<p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$REL_OFFICE" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">""")
                    append("""<p:sldMasterIdLst><p:sldMasterId id="2147483648" r:id="rId1"/></p:sldMasterIdLst><p:sldIdLst>""")
                    (1..n).forEach { append("""<p:sldId id="${255 + it}" r:id="rId${it + 1}"/>""") }
                    append("""</p:sldIdLst><p:sldSz cx="$cx" cy="$cy"/><p:notesSz cx="$cy" cy="$cx"/></p:presentation>""")
                })
                zip.text("ppt/_rels/presentation.xml.rels", buildString {
                    append(XML)
                    append("""<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">""")
                    append("""<Relationship Id="rId1" Type="$REL_OFFICE/slideMaster" Target="slideMasters/slideMaster1.xml"/>""")
                    (1..n).forEach { append("""<Relationship Id="rId${it + 1}" Type="$REL_OFFICE/slide" Target="slides/slide$it.xml"/>""") }
                    append("""<Relationship Id="rId${n + 2}" Type="$REL_OFFICE/theme" Target="theme/theme1.xml"/>""")
                    append("</Relationships>")
                })
                zip.text("ppt/slideMasters/slideMaster1.xml", """$XML<p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$REL_OFFICE" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree>$GROUP</p:spTree></p:cSld><p:clrMap bg1="lt1" tx1="dk1" bg2="lt2" tx2="dk2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/><p:sldLayoutIdLst><p:sldLayoutId id="2147483649" r:id="rId1"/></p:sldLayoutIdLst></p:sldMaster>""")
                zip.text("ppt/slideMasters/_rels/slideMaster1.xml.rels", """$XML<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_OFFICE/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$REL_OFFICE/theme" Target="../theme/theme1.xml"/></Relationships>""")
                zip.text("ppt/slideLayouts/slideLayout1.xml", """$XML<p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="$REL_OFFICE" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main" type="blank" preserve="1"><p:cSld name="Leer"><p:spTree>$GROUP</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sldLayout>""")
                zip.text("ppt/slideLayouts/_rels/slideLayout1.xml.rels", """$XML<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_OFFICE/slideMaster" Target="../slideMasters/slideMaster1.xml"/></Relationships>""")
                zip.text("ppt/theme/theme1.xml", THEME)
                slides.forEachIndexed { i, slide ->
                    val k = i + 1
                    zip.file("ppt/media/image$k.jpeg", slide.image)
                    zip.text("ppt/slides/_rels/slide$k.xml.rels", """$XML<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="$REL_OFFICE/slideLayout" Target="../slideLayouts/slideLayout1.xml"/><Relationship Id="rId2" Type="$REL_OFFICE/image" Target="../media/image$k.jpeg"/></Relationships>""")
                    zip.text("ppt/slides/slide$k.xml", slideXml(slide, cx, cy))
                }
            }
        }
    }

    private fun slideXml(slide: Slide, cx: Long, cy: Long): String {
        // Bild einpassen und zentrieren
        val scale = minOf(cx.toDouble() / slide.width, cy.toDouble() / slide.height)
        val w = (slide.width * scale).toLong()
        val h = (slide.height * scale).toLong()
        val x = (cx - w) / 2
        val y = (cy - h) / 2
        val paragraphs = slide.text.lines().filter { it.isNotBlank() }.ifEmpty { listOf("") }
            .joinToString("") { """<a:p><a:r><a:rPr lang="de-DE" sz="1000"/><a:t>${Ooxml.escape(it)}</a:t></a:r></a:p>""" }
        return """${Ooxml.XML}<p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:r="${Ooxml.REL_OFFICE}" xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"><p:cSld><p:spTree>$GROUP""" +
            """<p:sp><p:nvSpPr><p:cNvPr id="2" name="Erkannter Text"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr><p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom><a:noFill/></p:spPr><p:txBody><a:bodyPr wrap="square"/><a:lstStyle/>$paragraphs</p:txBody></p:sp>""" +
            """<p:pic><p:nvPicPr><p:cNvPr id="3" name="Seite"/><p:cNvPicPr><a:picLocks noChangeAspect="1"/></p:cNvPicPr><p:nvPr/></p:nvPicPr><p:blipFill><a:blip r:embed="rId2"/><a:stretch><a:fillRect/></a:stretch></p:blipFill><p:spPr><a:xfrm><a:off x="$x" y="$y"/><a:ext cx="$w" cy="$h"/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></p:spPr></p:pic>""" +
            """</p:spTree></p:cSld><p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr></p:sld>"""
    }

    private const val GROUP = """<p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr><p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>"""

    private val THEME = """${Ooxml.XML}<a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="ScanPilot"><a:themeElements>""" +
        """<a:clrScheme name="ScanPilot"><a:dk1><a:srgbClr val="000000"/></a:dk1><a:lt1><a:srgbClr val="FFFFFF"/></a:lt1><a:dk2><a:srgbClr val="1F2937"/></a:dk2><a:lt2><a:srgbClr val="F3F4F6"/></a:lt2>""" +
        """<a:accent1><a:srgbClr val="1E5EFF"/></a:accent1><a:accent2><a:srgbClr val="FFC83D"/></a:accent2><a:accent3><a:srgbClr val="2E7D32"/></a:accent3><a:accent4><a:srgbClr val="D32F2F"/></a:accent4><a:accent5><a:srgbClr val="6A1B9A"/></a:accent5><a:accent6><a:srgbClr val="00838F"/></a:accent6>""" +
        """<a:hlink><a:srgbClr val="1E5EFF"/></a:hlink><a:folHlink><a:srgbClr val="6A1B9A"/></a:folHlink></a:clrScheme>""" +
        """<a:fontScheme name="ScanPilot"><a:majorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont><a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont></a:fontScheme>""" +
        """<a:fmtScheme name="ScanPilot"><a:fillStyleLst>${"<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>".repeat(3)}</a:fillStyleLst>""" +
        """<a:lnStyleLst>${"<a:ln w=\"9525\"><a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill></a:ln>".repeat(3)}</a:lnStyleLst>""" +
        """<a:effectStyleLst>${"<a:effectStyle><a:effectLst/></a:effectStyle>".repeat(3)}</a:effectStyleLst>""" +
        """<a:bgFillStyleLst>${"<a:solidFill><a:schemeClr val=\"phClr\"/></a:solidFill>".repeat(3)}</a:bgFillStyleLst></a:fmtScheme>""" +
        """</a:themeElements></a:theme>"""
}
