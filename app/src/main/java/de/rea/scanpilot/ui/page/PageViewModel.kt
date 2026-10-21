package de.rea.scanpilot.ui.page

import android.graphics.Bitmap
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.imaging.ScanFilter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

class PageViewModel(private val c: AppContainer, private val docId: String) : ViewModel() {
    val working = MutableStateFlow(false)

    /** Filtervorschauen für die aktuell gezeigte Seite (Schlüssel: Seiten-ID + Version). */
    val previews = MutableStateFlow<Pair<String, Map<ScanFilter, Bitmap>>?>(null)

    fun loadPreviews(pageId: String, version: Long) {
        val key = "$pageId@$version"
        if (previews.value?.first == key) return
        viewModelScope.launch {
            val maps = runCatching { c.repository.filterPreviews(docId, pageId) }.getOrNull() ?: return@launch
            previews.value = key to maps
        }
    }

    fun setFilter(pageId: String, filter: ScanFilter) = work { c.repository.setFilter(docId, pageId, filter) }
    fun setAdjustments(pageId: String, brightness: Int, contrast: Int) =
        work { c.repository.setAdjustments(docId, pageId, brightness, contrast) }
    fun rotate(pageId: String, degrees: Int) = work { c.repository.rotate(docId, pageId, degrees) }
    fun move(pageId: String, delta: Int) = work { c.repository.movePage(docId, pageId, delta) }
    fun delete(pageId: String) = work { c.repository.deletePage(docId, pageId) }

    private fun work(block: suspend () -> Unit) = viewModelScope.launch {
        working.value = true
        try { block() } catch (_: Exception) { } finally { working.value = false }
    }
}
