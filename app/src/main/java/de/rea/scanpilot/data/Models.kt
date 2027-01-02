package de.rea.scanpilot.data

import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.ScanFilter
import org.json.JSONArray
import org.json.JSONObject

enum class ScanMode(val label: String) {
    /** Erkennt bei jeder Aufnahme selbst, ob es ein Blatt oder eine Buch-Doppelseite ist. */
    AUTO("Automatik"),
    DOCUMENT("Dokument"),
    WHITEBOARD("Whiteboard"),
    BOOK("Buch"),
    ID_CARD("Ausweis"),
    BUSINESS_CARD("Visitenkarte"),
    IMPORT("Import"),
}

/** Was eine KI-Funktion an Anthropic sendet; die Zustimmung gilt je Dokument und getrennt für Text und Bild. */
enum class AiContent { TEXT, IMAGE }

data class Page(
    val id: String,
    val filter: ScanFilter,
    val hasOverlay: Boolean = false,
    /** null = Texterkennung noch nicht gelaufen. */
    val ocrText: String? = null,
    /** Nutzer hat den erkannten Text von Hand korrigiert. */
    val textEdited: Boolean = false,
    /** Text stammt von Claude statt von Tesseract; unsichere Stellen sind mit [AiMarks] markiert. */
    val aiText: Boolean = false,
    /** Ändert sich bei jeder Bildänderung, damit Vorschauen neu laden. */
    val version: Long = System.currentTimeMillis(),
    /** Zuschnitt relativ zum unveränderten Ausgangsbild; null = nie nachträglich zugeschnitten. */
    val crop: Quad? = null,
    /** Feinabstimmung nach dem Filter, jeweils -100..100. */
    val brightness: Int = 0,
    val contrast: Int = 0,
) {
    /** Erkannter Text ohne Markierungen, für Suche und Exporte. */
    val plainText: String get() = AiMarks.strip(ocrText.orEmpty())

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("filter", filter.name)
        .put("hasOverlay", hasOverlay)
        .put("ocrText", ocrText ?: JSONObject.NULL)
        .put("textEdited", textEdited)
        .put("aiText", aiText)
        .put("version", version)
        .put("brightness", brightness)
        .put("contrast", contrast)
        .put("crop", crop?.let { q -> JSONArray().apply { q.points.forEach { put(it.x.toDouble()); put(it.y.toDouble()) } } } ?: JSONObject.NULL)

    companion object {
        private fun quadFrom(a: JSONArray): Quad {
            fun p(i: Int) = Pt(a.getDouble(i * 2).toFloat(), a.getDouble(i * 2 + 1).toFloat())
            return Quad(p(0), p(1), p(2), p(3))
        }

        fun fromJson(o: JSONObject) = Page(
            id = o.getString("id"),
            filter = runCatching { ScanFilter.valueOf(o.getString("filter")) }.getOrDefault(ScanFilter.ORIGINAL),
            hasOverlay = o.optBoolean("hasOverlay"),
            ocrText = if (o.isNull("ocrText")) null else o.getString("ocrText"),
            textEdited = o.optBoolean("textEdited"),
            aiText = o.optBoolean("aiText"),
            version = o.optLong("version"),
            crop = o.optJSONArray("crop")?.let { quadFrom(it) },
            brightness = o.optInt("brightness"),
            contrast = o.optInt("contrast"),
        )
    }
}

data class ScanDocument(
    val id: String,
    val title: String,
    val createdAt: Long,
    val updatedAt: Long,
    val mode: ScanMode,
    val pages: List<Page>,
    val starred: Boolean = false,
    /** null = in keinem Ordner. */
    val folder: String? = null,
    /** Inhalte, deren Versand an Anthropic der Nutzer für dieses Dokument zugestimmt hat. */
    val aiConsent: Set<AiContent> = emptySet(),
) {
    val fullText: String
        get() = pages.filter { it.ocrText != null }.joinToString("\n\n") { it.plainText }

    val ocrPending: Boolean
        get() = pages.any { it.ocrText == null }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("createdAt", createdAt)
        .put("updatedAt", updatedAt)
        .put("mode", mode.name)
        .put("starred", starred)
        .put("folder", folder ?: JSONObject.NULL)
        .put("aiConsent", JSONArray(aiConsent.map { it.name }))
        .put("pages", JSONArray().apply { pages.forEach { put(it.toJson()) } })

    companion object {
        fun fromJson(o: JSONObject): ScanDocument {
            val arr = o.getJSONArray("pages")
            return ScanDocument(
                id = o.getString("id"),
                title = o.getString("title"),
                createdAt = o.getLong("createdAt"),
                updatedAt = o.getLong("updatedAt"),
                mode = runCatching { ScanMode.valueOf(o.getString("mode")) }.getOrDefault(ScanMode.DOCUMENT),
                starred = o.optBoolean("starred"),
                folder = if (o.isNull("folder")) null else o.optString("folder").ifEmpty { null },
                aiConsent = o.optJSONArray("aiConsent")?.let { a ->
                    AiContent.entries.filter { c -> (0 until a.length()).any { a.optString(it) == c.name } }.toSet()
                }.orEmpty(),
                pages = (0 until arr.length()).map { Page.fromJson(arr.getJSONObject(it)) },
            )
        }
    }
}
