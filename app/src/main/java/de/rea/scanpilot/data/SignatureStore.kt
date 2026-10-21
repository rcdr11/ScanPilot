package de.rea.scanpilot.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import de.rea.scanpilot.imaging.BitmapIO
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/** Gespeicherte Unterschrift (transparentes PNG) für „Ausfüllen & Unterschreiben“. */
class SignatureStore(context: Context) {
    private val file = File(context.filesDir, "signature.png")
    private val _version = MutableStateFlow(if (file.exists()) file.lastModified() else 0L)

    /** 0 = keine Unterschrift hinterlegt. */
    val version: StateFlow<Long> = _version.asStateFlow()

    fun load(): Bitmap? = if (file.exists()) BitmapFactory.decodeFile(file.absolutePath) else null

    fun save(bitmap: Bitmap) {
        BitmapIO.savePng(bitmap, file)
        _version.value = System.currentTimeMillis()
    }

    fun delete() {
        file.delete()
        _version.value = 0L
    }
}
