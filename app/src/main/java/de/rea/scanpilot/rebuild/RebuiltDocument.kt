package de.rea.scanpilot.rebuild

import org.json.JSONArray
import org.json.JSONObject

/** Baustein eines neu erstellten Dokuments. */
sealed interface Block {
    fun mapText(transform: (String) -> String): Block

    /** [marker] ist das Aufzählungszeichen oder die Nummer aus dem Original, [level] die Einrückung. */
    data class Text(val kind: Kind, val text: String, val marker: String = "", val level: Int = 0) : Block {
        override fun mapText(transform: (String) -> String) = copy(text = transform(text))
    }

    /** Alle Zeilen haben gleich viele Spalten. */
    data class Table(val rows: List<List<String>>, val header: Boolean) : Block {
        val columns: Int get() = rows.firstOrNull()?.size ?: 0

        override fun mapText(transform: (String) -> String) = copy(rows = rows.map { row -> row.map(transform) })

        /** Spalten, die nur Zahlen oder Beträge enthalten, werden rechtsbündig gesetzt. */
        fun isNumeric(column: Int): Boolean {
            val cells = rows.drop(if (header) 1 else 0).map { it[column].trim() }.filter { it.isNotEmpty() }
            return cells.isNotEmpty() && cells.all { NUMBER.matches(it) }
        }
    }

    enum class Kind(val label: String) {
        TITLE("Titel"), HEADING("Überschrift"), PARAGRAPH("Absatz"), LIST("Aufzählung")
    }

    companion object {
        private val NUMBER = Regex("""^[-+–]?\s?[€$]?\s?\d[\d.,' ]*\s?(€|EUR|CHF|%|\$)?(,-)?(\s\(\?\))?$""")
    }
}

data class RebuiltDocument(val blocks: List<Block>, val style: Style) {
    enum class Style(val label: String, val pdfFont: String, val wordFont: String, val scale: Float) {
        PLAIN("Klar", "sans-serif", "Calibri", 1f),
        CLASSIC("Klassisch", "serif", "Times New Roman", 1.05f),
        HANDWRITING("Schönschrift", "cursive", "Segoe Script", 1.3f),
    }

    fun toJson(): JSONObject = JSONObject()
        .put("style", style.name)
        .put("blocks", JSONArray().apply { blocks.forEach { put(toJson(it)) } })

    private fun toJson(block: Block): JSONObject = when (block) {
        is Block.Text -> JSONObject()
            .put("kind", block.kind.name).put("text", block.text).put("marker", block.marker).put("level", block.level)
        is Block.Table -> JSONObject()
            .put("rows", JSONArray().apply { block.rows.forEach { put(JSONArray(it)) } }).put("header", block.header)
    }

    companion object {
        fun fromJson(o: JSONObject): RebuiltDocument {
            val arr = o.getJSONArray("blocks")
            return RebuiltDocument(
                blocks = (0 until arr.length()).map { blockFrom(arr.getJSONObject(it)) },
                style = Style.entries.find { it.name == o.optString("style") } ?: Style.PLAIN,
            )
        }

        private fun blockFrom(o: JSONObject): Block {
            val rows = o.optJSONArray("rows")
                ?: return Block.Text(Block.Kind.valueOf(o.getString("kind")), o.getString("text"), o.optString("marker"), o.optInt("level"))
            return Block.Table(
                (0 until rows.length()).map { r -> rows.getJSONArray(r).let { row -> (0 until row.length()).map { row.getString(it) } } },
                o.optBoolean("header"),
            )
        }
    }
}
