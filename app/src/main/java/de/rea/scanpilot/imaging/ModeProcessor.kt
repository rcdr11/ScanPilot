package de.rea.scanpilot.imaging

import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import de.rea.scanpilot.data.ScanMode

/** Wandelt die Rohaufnahmen je nach Scan-Modus in die eigentlichen Seiten um. */
object ModeProcessor {

    fun process(mode: ScanMode, shots: List<Bitmap>): List<Bitmap> = when (mode) {
        ScanMode.ID_CARD -> shots.chunked(2).map { combineCard(it) }
        else -> shots
    }

    /** Vorder- und Rückseite eines Ausweises in Originalgröße auf eine A4-Seite setzen. */
    private fun combineCard(sides: List<Bitmap>): Bitmap {
        val pageW = 2480
        val pageH = 3508 // A4 @ 300 dpi
        val (page, canvas) = BitmapIO.whiteCanvas(pageW, pageH)
        val cardW = pageW * 85.6f / 210f // ID-1-Format 85,6 mm
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
        var top = pageH * 0.12f
        for (side in sides) {
            val bmp = if (side.height > side.width) BitmapIO.rotate(side, -90) else side
            val cardH = cardW * bmp.height / bmp.width
            val left = (pageW - cardW) / 2f
            canvas.drawBitmap(bmp, Rect(0, 0, bmp.width, bmp.height), RectF(left, top, left + cardW, top + cardH), paint)
            top += cardH + pageH * 0.08f
            if (bmp !== side) bmp.recycle()
            side.recycle()
        }
        return page
    }
}
