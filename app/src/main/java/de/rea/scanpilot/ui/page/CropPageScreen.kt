package de.rea.scanpilot.ui.page

import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import de.rea.scanpilot.ui.common.isLandscape
import android.graphics.Bitmap
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.imaging.BitmapIO
import de.rea.scanpilot.imaging.DocumentDetector
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.scan.CropEditor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class CropPageViewModel(private val c: AppContainer, private val docId: String, private val pageId: String) : ViewModel() {
    val preview = MutableStateFlow<Bitmap?>(null)
    val quad = MutableStateFlow(Quad.FULL)
    val working = MutableStateFlow(true)
    val done = MutableStateFlow(false)

    init {
        viewModelScope.launch {
            val page = c.store.get(docId)?.pages?.find { it.id == pageId }
            preview.value = withContext(Dispatchers.IO) { BitmapIO.decodeFile(c.repository.cropSource(docId, pageId), maxSide = 1600) }
            // Bereits zugeschnitten: bisherigen Zuschnitt zeigen; sonst ist die Seite selbst das ganze Bild.
            quad.value = page?.crop ?: Quad.FULL
            working.value = false
        }
    }

    fun detect() = viewModelScope.launch {
        val bmp = preview.value ?: return@launch
        working.value = true
        withContext(Dispatchers.Default) { DocumentDetector.detect(bmp) }?.let { quad.value = it }
        working.value = false
    }

    fun apply() = viewModelScope.launch {
        working.value = true
        c.repository.recropPage(docId, pageId, quad.value)
        working.value = false
        done.value = true
    }

    override fun onCleared() { preview.value?.recycle() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CropPageScreen(docId: String, pageId: String, onDone: () -> Unit) {
    val vm = appViewModel(key = "crop-$pageId") { CropPageViewModel(it, docId, pageId) }
    val preview by vm.preview.collectAsState()
    val quad by vm.quad.collectAsState()
    val working by vm.working.collectAsState()
    val done by vm.done.collectAsState()
    LaunchedEffect(done) { if (done) onDone() }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onDone) { Icon(Icons.Default.Close, "Abbrechen") } },
                title = { Text("Zuschneiden") },
                actions = {
                    IconButton(onClick = { vm.detect() }) { Icon(Icons.Default.AutoFixHigh, "Kanten automatisch erkennen") }
                    IconButton(onClick = { vm.quad.value = Quad.FULL }) { Icon(Icons.Default.CropFree, "Ganzes Bild verwenden") }
                    IconButton(onClick = { vm.apply() }, enabled = !working) { Icon(Icons.Default.Check, "Übernehmen") }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            val hint = @Composable { modifier: Modifier ->
                Text(
                    "Ziehe die Ecken auf die Kanten des Dokuments. Anmerkungen auf dieser Seite werden dabei entfernt.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            val editor = @Composable { modifier: Modifier ->
                preview?.let { bmp -> CropEditor(bmp, quad, onChange = { vm.quad.value = it }, modifier = modifier.padding(16.dp)) }
            }
            if (isLandscape()) {
                Row(Modifier.fillMaxSize()) {
                    hint(Modifier.width(180.dp))
                    editor(Modifier.weight(1f).fillMaxHeight())
                }
            } else {
                hint(Modifier)
                editor(Modifier.fillMaxSize())
            }
        }
    }
}
