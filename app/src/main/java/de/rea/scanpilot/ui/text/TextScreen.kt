package de.rea.scanpilot.ui.text

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.container
import de.rea.scanpilot.ui.common.ShareUtil
import kotlinx.coroutines.launch

/** Erkannten Text ansehen, kopieren, teilen und korrigieren (fließt in PDF-Textebene und Exporte ein). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextScreen(docId: String, onBack: () -> Unit) {
    val context = LocalContext.current
    val c = context.container
    val doc by remember { c.store.observe(docId) }.collectAsState(c.store.get(docId))
    val running by c.repository.ocrRunning.collectAsState()
    val scope = rememberCoroutineScope()

    LaunchedEffect(docId) { if (doc?.ocrPending == true) c.repository.recognizeTextAsync(docId) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Erkannter Text") },
                actions = {
                    IconButton(onClick = { copy(context, doc?.fullText.orEmpty()) }) { Icon(Icons.Default.ContentCopy, "Alles kopieren") }
                    IconButton(onClick = { ShareUtil.shareText(context, doc?.fullText.orEmpty()) }) { Icon(Icons.Default.Share, "Teilen") }
                    IconButton(onClick = { scope.launch { c.repository.recognizeText(docId, force = true) } }) {
                        Icon(Icons.Default.FindInPage, "Neu erkennen")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (docId in running) LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                itemsIndexed(doc?.pages.orEmpty(), key = { _, p -> p.id }) { index, page ->
                    var text by remember(page.id, page.ocrText) { mutableStateOf(page.ocrText.orEmpty()) }
                    val changed = text != page.ocrText.orEmpty()
                    Column {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "Seite ${index + 1}" + if (page.textEdited) " · korrigiert" else "",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { copy(context, text) }) { Text("Kopieren") }
                            if (changed) {
                                TextButton(onClick = { scope.launch { c.repository.updatePageText(docId, page.id, text) } }) {
                                    Text("Speichern")
                                }
                            }
                        }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { text = it },
                            placeholder = { Text(if (page.ocrText == null) "Text wird erkannt …" else "Kein Text gefunden") },
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                        )
                    }
                }
            }
        }
    }
}

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Text", text))
    Toast.makeText(context, "In die Zwischenablage kopiert", Toast.LENGTH_SHORT).show()
}
