package de.rea.scanpilot.imaging

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.net.Uri
import java.io.File
import java.io.FileOutputStream
import kotlin.math.max
import kotlin.math.roundToInt

object BitmapIO {
    /** Obergrenze für gespeicherte Seiten: ~260 dpi auf A4, hält die Filter im Speicherrahmen. */
    const val MAX_SIDE = 3000

    /** Fotos vor dem Zuschnitt: höher aufgelöst, weil das Blatt nur einen Teil davon füllt. */
    const val PHOTO_SIDE = 4096

    fun decodeUri(context: Context, uri: Uri, maxSide: Int = MAX_SIDE): Bitmap {
        val source = ImageDecoder.createSource(context.contentResolver, uri)
        return ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.isMutableRequired = true
            val w = info.size.width
            val h = info.size.height
            val longest = max(w, h)
            if (longest > maxSide) {
                val s = maxSide.toFloat() / longest
                decoder.setTargetSize((w * s).roundToInt(), (h * s).roundToInt())
            }
        }.ensureArgb()
    }

    fun decodeFile(file: File, maxSide: Int = MAX_SIDE): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inMutable = true
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = BitmapFactory.decodeFile(file.absolutePath, opts)
            ?: error("Bild konnte nicht gelesen werden: ${file.name}")
        return scaleDown(bmp, maxSide)
    }

    fun scaleDown(bmp: Bitmap, maxSide: Int): Bitmap {
        val longest = max(bmp.width, bmp.height)
        if (longest <= maxSide) return bmp
        val s = maxSide.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(bmp, (bmp.width * s).roundToInt(), (bmp.height * s).roundToInt(), true)
        if (scaled !== bmp) bmp.recycle()
        return scaled
    }

    fun saveJpeg(bmp: Bitmap, file: File, quality: Int = 92) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        FileOutputStream(tmp).use { bmp.compress(Bitmap.CompressFormat.JPEG, quality, it) }
        if (!tmp.renameTo(file)) { tmp.copyTo(file, overwrite = true); tmp.delete() }
    }

    fun savePng(bmp: Bitmap, file: File) {
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    fun rotate(bmp: Bitmap, degrees: Int): Bitmap {
        if (degrees % 360 == 0) return bmp
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
    }

    fun rotateFile(file: File, degrees: Int, png: Boolean = false) {
        if (!file.exists()) return
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return
        val rotated = rotate(bmp, degrees)
        if (png) savePng(rotated, file) else saveJpeg(rotated, file)
        if (rotated !== bmp) rotated.recycle()
        bmp.recycle()
    }

    /** Bearbeitetes Bild + Anmerkungsebene → finale Seite. */
    fun composite(processed: File, overlay: File?, out: File) {
        val base = decodeFile(processed)
        if (overlay != null && overlay.exists()) {
            val ov = BitmapFactory.decodeFile(overlay.absolutePath)
            if (ov != null) {
                Canvas(base).drawBitmap(
                    ov, null, Rect(0, 0, base.width, base.height),
                    Paint(Paint.FILTER_BITMAP_FLAG),
                )
                ov.recycle()
            }
        }
        saveJpeg(base, out, 90)
        base.recycle()
    }

    fun whiteCanvas(w: Int, h: Int): Pair<Bitmap, Canvas> {
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        return bmp to canvas
    }

    private fun Bitmap.ensureArgb(): Bitmap =
        if (config == Bitmap.Config.ARGB_8888) this else copy(Bitmap.Config.ARGB_8888, true).also { recycle() }
}
