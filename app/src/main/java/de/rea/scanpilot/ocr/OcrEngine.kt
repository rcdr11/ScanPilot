package de.rea.scanpilot.ocr

import android.content.Context
import android.graphics.Bitmap
import android.system.Os
import com.googlecode.tesseract.android.TessBaseAPI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

data class OcrLine(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int)

/** Erkannter Text einer Seite samt Zeilenpositionen (für die unsichtbare PDF-Textebene). */
data class OcrResult(val width: Int, val height: Int, val lines: List<OcrLine>, val text: String) {
    fun toJson(): JSONObject = JSONObject()
        .put("w", width)
        .put("h", height)
        .put("text", text)
        .put("lines", JSONArray().apply {
            lines.forEach {
                put(JSONObject().put("t", it.text).put("l", it.left).put("tp", it.top).put("r", it.right).put("b", it.bottom))
            }
        })

    companion object {
        fun read(file: File): OcrResult? = runCatching {
            val o = JSONObject(file.readText())
            val arr = o.getJSONArray("lines")
            OcrResult(
                width = o.getInt("w"),
                height = o.getInt("h"),
                text = o.getString("text"),
                lines = (0 until arr.length()).map {
                    val l = arr.getJSONObject(it)
                    OcrLine(l.getString("t"), l.getInt("l"), l.getInt("tp"), l.getInt("r"), l.getInt("b"))
                },
            )
        }.getOrNull()
    }
}

/**
 * On-device-Texterkennung mit Tesseract (Deutsch + Englisch), ohne Google-Dienste.
 * Nicht threadsicher – Aufrufe werden im Repository über einen Mutex serialisiert.
 */
class OcrEngine(private val context: Context, private val languages: List<String> = LANGUAGES) {
    private var api: TessBaseAPI? = null

    private fun api(): TessBaseAPI = api ?: run {
        val root = File(context.filesDir, "ocr")
        val tessdata = File(root, "tessdata").apply { mkdirs() }
        for (lang in languages) {
            val target = File(tessdata, "$lang.traineddata")
            if (!target.exists()) {
                val tmp = File(tessdata, "$lang.traineddata.tmp")
                context.assets.open("tessdata/$lang.traineddata").use { input -> tmp.outputStream().use { input.copyTo(it) } }
                tmp.renameTo(target)
            }
        }
        // Die Rechenkerne von Tesseract warten sonst mit voller Last aufeinander, das bremst auf ausgelasteten Geräten stark.
        // Muss gesetzt sein, bevor die Bibliothek geladen wird.
        Os.setenv("OMP_THREAD_LIMIT", "1", true)
        TessBaseAPI().also {
            check(it.init(root.absolutePath, languages.joinToString("+"))) { "Texterkennung konnte nicht gestartet werden" }
            it.setPageSegMode(TessBaseAPI.PageSegMode.PSM_AUTO)
            api = it
        }
    }

    suspend fun recognize(bitmap: Bitmap): OcrResult = withContext(Dispatchers.Default) {
        val tess = api()
        tess.setImage(bitmap)
        // getUTF8Text() startet die Erkennung; danach liefert der Iterator Zeilen mit Positionen.
        tess.getUTF8Text()
        val lines = mutableListOf<OcrLine>()
        val text = StringBuilder()
        val iterator = tess.resultIterator
        if (iterator != null) {
            try {
                iterator.begin()
                do {
                    val line = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)?.trim().orEmpty()
                    val confidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    val box = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE)
                    // Sehr unsichere Zeilen stammen meist von Bildern, Linien oder Rauschen.
                    if (line.isNotEmpty() && confidence >= MIN_CONFIDENCE && box != null) {
                        if (text.isNotEmpty()) text.append('\n')
                        text.append(line)
                        lines += OcrLine(line, box.left, box.top, box.right, box.bottom)
                    }
                } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE))
            } finally {
                iterator.delete()
            }
        }
        tess.clear()
        OcrResult(bitmap.width, bitmap.height, lines, text.toString())
    }

    /** Wie viel lesbarer Text im Bild steht: Zeichen, gewichtet mit der Sicherheit. Zum Vergleich zweier Drehungen. */
    suspend fun readability(bitmap: Bitmap): Float = withContext(Dispatchers.Default) {
        val tess = api()
        tess.setImage(bitmap)
        val text = tess.getUTF8Text().orEmpty()
        val score = text.count { it.isLetterOrDigit() } * tess.meanConfidence() / 100f
        tess.clear()
        score
    }

    fun close() {
        api?.recycle()
        api = null
    }

    companion object {
        private val LANGUAGES = listOf("deu", "eng")
        private const val MIN_CONFIDENCE = 35f
    }
}
