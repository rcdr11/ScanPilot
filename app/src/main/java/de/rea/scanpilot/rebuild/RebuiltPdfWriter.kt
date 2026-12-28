package de.rea.scanpilot.rebuild

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import de.rea.scanpilot.rebuild.Block.Kind
import java.io.File

/**
 * Setzt das neu erstellte Dokument als PDF auf A4. Android bettet die Systemschriften ein, der Text bleibt
 * auswählbar und durchsuchbar, auch mit Zeichen außerhalb der PDF-Standardschriften.
 */
object RebuiltPdfWriter {
    private const val PAGE_W = 595
    private const val PAGE_H = 842
    private const val MARGIN = 56f
    private const val BOTTOM = PAGE_H - MARGIN
    private const val CONTENT_W = PAGE_W - 2 * MARGIN
    private const val CELL_PAD = 4f

    fun write(blocks: List<Block>, style: RebuiltDocument.Style, out: File) {
        out.parentFile?.mkdirs()
        val pdf = PdfDocument()
        try {
            Setter(pdf, style).run {
                blocks.forEach { if (it is Block.Text) text(it) else table(it as Block.Table) }
                finish()
            }
            out.outputStream().use { pdf.writeTo(it) }
        } finally {
            pdf.close()
        }
    }

    private class Setter(private val pdf: PdfDocument, private val style: RebuiltDocument.Style) {
        private val regular = Typeface.create(style.pdfFont, Typeface.NORMAL)
        private val bold = Typeface.create(style.pdfFont, Typeface.BOLD)
        private val line = Paint().apply { color = Color.GRAY; strokeWidth = 0.5f }
        private val shade = Paint().apply { color = 0xFFEDEDED.toInt() }
        private var number = 0
        private lateinit var page: PdfDocument.Page
        private lateinit var canvas: Canvas
        private var y = MARGIN

        init { newPage() }

        private fun newPage() {
            if (number > 0) pdf.finishPage(page)
            page = pdf.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, ++number).create())
            canvas = page.canvas
            y = MARGIN
        }

        fun finish() = pdf.finishPage(page)

        private fun paint(size: Float, isBold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.BLACK
            textSize = size * this@Setter.style.scale
            typeface = if (isBold) bold else regular
            isLinearText = true
            isSubpixelText = true
            // Ligaturen der Schreibschrift lassen sich im PDF nicht als einzelne Buchstaben suchen und kopieren.
            fontFeatureSettings = "'liga' 0, 'clig' 0, 'dlig' 0, 'calt' 0"
        }

        private fun layout(text: String, paint: TextPaint, width: Float, right: Boolean = false): StaticLayout =
            StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(1))
                .setLineSpacing(0f, 1.12f)
                .setAlignment(if (right) Layout.Alignment.ALIGN_OPPOSITE else Layout.Alignment.ALIGN_NORMAL)
                .build()

        private fun draw(layout: StaticLayout, x: Float, top: Float) {
            canvas.save()
            canvas.translate(x, top)
            layout.draw(canvas)
            canvas.restore()
        }

        /** Zahl der Zeilen, die in [height] passen. */
        private fun fitting(layout: StaticLayout, height: Float) =
            (0 until layout.lineCount).count { layout.getLineBottom(it) <= height }

        fun text(block: Block.Text) {
            val paint = when (block.kind) {
                Kind.TITLE -> paint(18f, isBold = true)
                Kind.HEADING -> paint(13f, isBold = true)
                else -> paint(11f)
            }
            val atTop = y == MARGIN
            val before = if (atTop) 0f else if (block.kind == Kind.HEADING) 10f else if (block.kind == Kind.TITLE) 6f else 0f
            val after = if (block.kind == Kind.LIST) 3f else 8f
            val markerWidth = if (block.kind == Kind.LIST) maxOf(16f * style.scale, paint.measureText(block.marker) + 6f) else 0f
            val x = MARGIN + block.level * 18f + markerWidth
            val width = MARGIN + CONTENT_W - x

            y += before
            var rest = block.text
            var current = layout(rest, paint, width)
            // Überschriften nicht allein am Seitenende stehen lassen, Absätze nicht mit nur einer Zeile beginnen.
            val keep = if (block.kind == Kind.TITLE || block.kind == Kind.HEADING) current.height + 40f
            else current.getLineBottom(minOf(1, current.lineCount - 1)).toFloat()
            if (!atTop && y + keep > BOTTOM) newPage()
            if (block.kind == Kind.LIST) draw(layout(block.marker, paint, markerWidth + 2f), x - markerWidth, y)

            while (true) {
                val lines = fitting(current, BOTTOM - y).coerceAtLeast(if (y == MARGIN) 1 else 0)
                if (lines >= current.lineCount) break
                if (lines > 0) {
                    val end = current.getLineEnd(lines - 1)
                    draw(layout(rest.substring(0, end).trimEnd('\n'), paint, width), x, y)
                    rest = rest.substring(end)
                }
                newPage()
                current = layout(rest, paint, width)
            }
            draw(current, x, y)
            y += current.height + after
        }

        fun table(table: Block.Table) {
            if (table.columns == 0) return
            val size = if (table.columns > 6) 8f else 10f
            val normal = paint(size)
            val strong = paint(size, isBold = true)
            val widths = columnWidths(table, normal, strong)
            val numeric = List(table.columns) { table.isNumeric(it) }
            y += 2f
            table.rows.forEachIndexed { r, row -> row(row, widths, numeric, if (table.header && r == 0) strong else normal, table.header && r == 0) }
            y += 10f
        }

        private fun row(cells: List<String>, widths: List<Float>, numeric: List<Boolean>, paint: TextPaint, header: Boolean) {
            fun layouts(texts: List<String>) = texts.mapIndexed { c, t -> layout(t, paint, widths[c] - 2 * CELL_PAD, numeric[c]) }
            var rest = cells
            var current = layouts(rest)
            var height = current.maxOf { it.height } + 2 * CELL_PAD
            if (y + height > BOTTOM && y > MARGIN) newPage()
            // Zeile höher als eine ganze Seite: jede Zelle für sich umbrechen.
            while (y + height > BOTTOM) {
                val room = BOTTOM - y - 2 * CELL_PAD
                val ends = current.map { l -> l.getLineEnd(fitting(l, room).coerceIn(1, l.lineCount) - 1) }
                val heads = rest.mapIndexed { c, t -> t.substring(0, ends[c]).trimEnd('\n') }
                box(layouts(heads), widths, BOTTOM - y, header)
                rest = rest.mapIndexed { c, t -> t.substring(ends[c]) }
                newPage()
                current = layouts(rest)
                height = current.maxOf { it.height } + 2 * CELL_PAD
            }
            box(current, widths, height, header)
            y += height
        }

        private fun box(cells: List<StaticLayout>, widths: List<Float>, height: Float, header: Boolean) {
            val right = MARGIN + widths.sum()
            if (header) canvas.drawRect(MARGIN, y, right, y + height, shade)
            canvas.drawLine(MARGIN, y, right, y, line)
            canvas.drawLine(MARGIN, y + height, right, y + height, line)
            var x = MARGIN
            canvas.drawLine(x, y, x, y + height, line)
            cells.forEachIndexed { c, cell ->
                draw(cell, x + CELL_PAD, y + CELL_PAD)
                x += widths[c]
                canvas.drawLine(x, y, x, y + height, line)
            }
        }

        /** Breite nach Inhalt; schmale Spalten behalten ihr längstes Wort, den Platz geben die breiten Spalten ab. */
        private fun columnWidths(table: Block.Table, normal: TextPaint, strong: TextPaint): List<Float> {
            fun widest(c: Int, split: (String) -> List<String>) = table.rows.withIndex().maxOf { (r, row) ->
                val p = if (table.header && r == 0) strong else normal
                split(row[c]).maxOfOrNull { p.measureText(it) } ?: 0f
            } + 2 * CELL_PAD + 2f

            val wanted = List(table.columns) { c -> widest(c) { it.lines() } }
            if (wanted.sum() <= CONTENT_W) return wanted.map { it * CONTENT_W / wanted.sum() }
            val least = List(table.columns) { c -> minOf(widest(c) { it.split(Regex("""\s+""")) }, CONTENT_W / table.columns) }
            val spare = CONTENT_W - least.sum()
            val extra = wanted.mapIndexed { c, w -> (w - least[c]).coerceAtLeast(0f) }
            return least.mapIndexed { c, w -> w + spare * extra[c] / extra.sum().coerceAtLeast(1f) }
        }
    }
}
