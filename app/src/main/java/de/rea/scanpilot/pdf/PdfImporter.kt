package de.rea.scanpilot.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import kotlin.math.min
import kotlin.math.roundToInt

/** Rendert vorhandene PDFs seitenweise zu Bildern, damit sie wie Scans bearbeitet werden können. */
object PdfImporter {

    class ProtectedPdfException : Exception("Das PDF ist passwortgeschützt und kann nicht importiert werden.")

    fun render(context: Context, uri: Uri, onPage: (Bitmap) -> Unit): Int {
        val pfd = context.contentResolver.openFileDescriptor(uri, "r")
            ?: error("PDF konnte nicht geöffnet werden.")
        val renderer = try {
            PdfRenderer(pfd)
        } catch (e: SecurityException) {
            pfd.close()
            throw ProtectedPdfException()
        }
        renderer.use { r ->
            for (i in 0 until r.pageCount) {
                r.openPage(i).use { page ->
                    // ~200 dpi, gedeckelt auf die längste Seite von 2800 px
                    val scale = min(200f / 72f, 2800f / maxOf(page.width, page.height))
                    val w = (page.width * scale).roundToInt()
                    val h = (page.height * scale).roundToInt()
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.eraseColor(Color.WHITE)
                    page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                    onPage(bmp)
                }
            }
            return r.pageCount
        }
    }
}
