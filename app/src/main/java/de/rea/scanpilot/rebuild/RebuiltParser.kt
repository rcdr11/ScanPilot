package de.rea.scanpilot.rebuild

import de.rea.scanpilot.rebuild.Block.Kind

/** Liest das einfache Markdown, das PageReader.readStructure bei Claude anfordert. Unbekanntes bleibt als Text erhalten. */
object RebuiltParser {
    private val heading = Regex("""^(#{1,6})\s+(.+?)\s*#*$""")
    private val listItem = Regex("""^(\s*)([-*•]|\d{1,3}[.)]|[a-zA-Z]\))\s+(.*)$""")
    private val checkbox = Regex("""^\[([ xX])]\s*(.*)$""")
    private val rule = Regex("""^\s*([-*_])(\s*\1){2,}\s*$""")
    private val separatorRow = Regex("""^\s*\|?(\s*:?-+:?\s*\|)*\s*:?-+:?\s*\|?\s*$""")
    private val bold = Regex("""\*\*(\S(?:.*?\S)?)\*\*""")
    private val escaped = Regex("""\\([\\`*_{}\[\]()#+\-.!|])""")

    fun parse(markdown: String): List<Block> {
        val blocks = mutableListOf<Block>()
        /** Der letzte Baustein nimmt noch Folgezeilen auf (keine Leerzeile dazwischen). */
        var open = false
        val lines = markdown.lines()
        var i = 0
        while (i < lines.size) {
            val line = lines[i].trimEnd()
            val last = blocks.lastOrNull()
            val item = listItem.matchEntire(line)
            when {
                line.isBlank() || line.trim().startsWith("```") || rule.matches(line) -> open = false
                line.trimStart().startsWith("|") -> {
                    val end = (i until lines.size).firstOrNull { !lines[it].trimStart().startsWith("|") } ?: lines.size
                    table(lines.subList(i, end))?.let { blocks += it }
                    open = false
                    i = end
                    continue
                }
                heading.matches(line) -> {
                    val (hashes, text) = heading.matchEntire(line)!!.destructured
                    blocks += Block.Text(if (hashes.length == 1) Kind.TITLE else Kind.HEADING, inline(text))
                    open = false
                }
                item != null -> {
                    val (indent, sign, rest) = item.destructured
                    val box = checkbox.matchEntire(rest)
                    val marker = when {
                        box != null -> if (box.groupValues[1].isBlank()) "☐" else "☒"
                        sign.length == 1 -> "•"
                        else -> sign
                    }
                    val level = (indent.replace("\t", "    ").length / 2).coerceAtMost(3)
                    blocks += Block.Text(Kind.LIST, inline(box?.groupValues?.get(2) ?: rest), marker, level)
                    open = true
                }
                open && last is Block.Text -> blocks[blocks.lastIndex] = last.copy(text = last.text + "\n" + inline(line.trim()))
                else -> {
                    blocks += Block.Text(Kind.PARAGRAPH, inline(line.trim()))
                    open = true
                }
            }
            i++
        }
        return blocks
    }

    /** Hängt die Seiten aneinander; ein über den Seitenwechsel laufender Absatz wird wieder zusammengefügt. */
    fun join(pages: List<List<Block>>): List<Block> {
        val result = mutableListOf<Block>()
        for (page in pages) {
            val before = result.lastOrNull() as? Block.Text
            val after = page.firstOrNull() as? Block.Text
            if (before != null && after != null && after.kind == Kind.PARAGRAPH &&
                (before.kind == Kind.PARAGRAPH || before.kind == Kind.LIST) && continues(before.text, after.text)
            ) {
                val hyphen = before.text.endsWith("-") && before.text.dropLast(1).lastOrNull()?.isLetter() == true
                val text = if (hyphen) before.text.dropLast(1) + after.text else before.text + " " + after.text
                result[result.lastIndex] = before.copy(text = text)
                result += page.drop(1)
            } else {
                result += page
            }
        }
        return result
    }

    private fun continues(before: String, after: String) =
        after.firstOrNull()?.isLowerCase() == true && before.lastOrNull()?.let { it.isLetterOrDigit() || it in ",-⟧" } == true

    private fun table(lines: List<String>): Block.Table? {
        val header = lines.size > 1 && separatorRow.matches(lines[1])
        val rows = lines.filterNot { separatorRow.matches(it) }.map { cells(it) }.filter { row -> row.any { it.isNotBlank() } }
        val columns = rows.maxOfOrNull { it.size } ?: return null
        return Block.Table(rows.map { row -> row + List(columns - row.size) { "" } }, header)
    }

    private fun cells(line: String): List<String> {
        val inner = line.trim().removePrefix("|").let { if (it.endsWith("|") && !it.endsWith("\\|")) it.dropLast(1) else it }
        return inner.split(Regex("""(?<!\\)\|""")).map { inline(it.trim()).replace(Regex("""<br\s*/?>"""), "\n") }
    }

    private fun inline(text: String) = escaped.replace(bold.replace(text) { it.groupValues[1] }) { it.groupValues[1] }
}
