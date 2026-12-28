package de.rea.scanpilot.ai

/**
 * Unsichere Stellen in Texten von Claude: ⟦so gelesen⟧, völlig unlesbar ⟦…⟧.
 * Die Klammern kommen in echten Dokumenten praktisch nicht vor und lassen sich deshalb gefahrlos wieder entfernen.
 */
object AiMarks {
    private val mark = Regex("⟦([^⟦⟧]*)⟧")
    private const val UNREADABLE = "…"

    fun count(text: String) = mark.findAll(text).count()

    fun ranges(text: String): List<IntRange> = mark.findAll(text).map { it.range }.toList()

    fun strip(text: String) = mark.replace(text) { it.groupValues[1] }.replace("⟦", "").replace("⟧", "")

    /** Fassung für den Export: mit [keep] bleiben unsichere Stellen als „Wort (?)“ sichtbar. */
    fun render(text: String, keep: Boolean) = if (!keep) strip(text) else strip(
        mark.replace(text) { if (it.groupValues[1].trim() == UNREADABLE) "(unleserlich)" else it.groupValues[1] + " (?)" },
    )
}
