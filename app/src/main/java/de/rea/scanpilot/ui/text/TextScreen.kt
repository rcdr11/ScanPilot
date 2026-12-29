package de.rea.scanpilot.ui.text

import androidx.compose.material3.AlertDialog
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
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
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.ai.AiTaskKind
import de.rea.scanpilot.container
import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.data.Page
import de.rea.scanpilot.ui.common.AiOutcomeCard
import de.rea.scanpilot.ui.common.AiProgress
import de.rea.scanpilot.ui.common.MarkHighlight
import de.rea.scanpilot.ui.common.ReplaceTextDialog
import de.rea.scanpilot.ui.common.ShareUtil
import de.rea.scanpilot.ui.common.rememberAiGate
import kotlinx.coroutines.launch

/** Erkannten Text ansehen, kopieren, teilen und korrigieren (fließt in PDF-Textebene und Exporte ein). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TextScreen(docId: String, onBack: () -> Unit, onSettings: () -> Unit) {
    val context = LocalContext.current
    val c = context.container
    val doc by remember { c.store.observe(docId) }.collectAsState(c.store.get(docId))
    val running by c.repository.ocrRunning.collectAsState()
    val aiRunning by c.aiTasks.running.collectAsState()
    val aiOutcomes by c.aiTasks.outcomes.collectAsState()
    val aiTask = aiRunning[docId]
    val scope = rememberCoroutineScope()
    val gate = rememberAiGate(docId, onSettings)
    val pages = doc?.pages.orEmpty()

    /** Nicht gespeicherte Eingaben je Seite, mit dem Text, auf dem sie beruhen. Hier statt in der Liste, damit Scrollen sie nicht verwirft. */
    val edits = remember { mutableStateMapOf<String, Pair<String?, String>>() }
    fun edited(page: Page) = edits[page.id]?.takeIf { it.first == page.ocrText }?.second
    val unsaved = pages.mapNotNull { p -> edited(p)?.takeIf { it != p.ocrText.orEmpty() }?.let { p.id to it } }
    var confirmLeave by remember { mutableStateOf(false) }
    val leave = { if (unsaved.isEmpty()) onBack() else confirmLeave = true }
    BackHandler(enabled = unsaved.isNotEmpty()) { confirmLeave = true }

    /** Wartet auf die Rückfrage, weil vorhandener Text überschrieben würde. */
    var replace by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }

    fun readOnDevice() {
        val action: () -> Unit = { scope.launch { c.repository.recognizeText(docId, force = true) } }
        if (pages.any { it.aiText }) replace = REPLACE_AI to action else action()
    }

    fun readWithAi(targets: List<Page>) {
        val action = { gate.run(AiContent.IMAGE) { c.aiTasks.readText(docId, targets.map { it.id }.toSet()) } }
        if (targets.any { it.textEdited }) replace = "Deine Korrekturen gehen dabei verloren." to action else action()
    }

    LaunchedEffect(docId) { if (doc?.ocrPending == true) c.repository.recognizeTextAsync(docId) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { leave() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Erkannter Text") },
                actions = {
                    IconButton(onClick = { copy(context, doc?.fullText.orEmpty()) }) { Icon(Icons.Default.ContentCopy, "Alles kopieren") }
                    IconButton(onClick = { ShareUtil.shareText(context, doc?.fullText.orEmpty()) }) { Icon(Icons.Default.Share, "Teilen") }
                    IconButton(onClick = ::readOnDevice, enabled = aiTask == null) {
                        Icon(Icons.Default.FindInPage, "Neu erkennen (auf dem Gerät)")
                    }
                },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize()) {
            if (aiTask != null) AiProgress(aiTask) { c.aiTasks.cancel(docId) }
            else if (docId in running) LinearProgressIndicator(Modifier.fillMaxWidth())
            aiOutcomes[docId]?.takeIf { it.kind == AiTaskKind.READ_TEXT }?.let { AiOutcomeCard(it) { c.aiTasks.dismissOutcome(docId) } }
            LazyColumn(
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "ai") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FilledTonalButton(onClick = { readWithAi(pages) }, enabled = aiTask == null, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
                            Text(if (pages.size > 1) "  Alle ${pages.size} Seiten mit KI lesen" else "  Mit KI lesen")
                        }
                        Text(
                            "Für Fotos und Handschrift, wenn die Erkennung auf dem Gerät nicht reicht. Sendet das Bild der Seite an Anthropic.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                itemsIndexed(pages, key = { _, p -> p.id }) { index, page ->
                    val text = edited(page) ?: page.ocrText.orEmpty()
                    val changed = text != page.ocrText.orEmpty()
                    val uncertain = AiMarks.count(text)
                    Column {
                        Text(
                            "Seite ${index + 1}" + (if (page.aiText) " · mit KI gelesen" else "") + if (page.textEdited) " · korrigiert" else "",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            TextButton(onClick = { copy(context, AiMarks.strip(text)) }) { Text("Kopieren") }
                            if (pages.size > 1) {
                                TextButton(onClick = { readWithAi(listOf(page)) }, enabled = aiTask == null) { Text("Mit KI lesen") }
                            }
                            if (changed) {
                                TextButton(onClick = { scope.launch { c.repository.updatePageText(docId, page.id, text) } }) {
                                    Text("Speichern")
                                }
                            }
                        }
                        OutlinedTextField(
                            value = text,
                            onValueChange = { edits[page.id] = page.ocrText to it },
                            placeholder = { Text(if (page.ocrText == null) "Text wird erkannt …" else "Kein Text gefunden") },
                            visualTransformation = MarkHighlight,
                            modifier = Modifier.fillMaxWidth(),
                            minLines = 3,
                        )
                        if (uncertain > 0) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    if (uncertain == 1) "1 unsichere Stelle" else "$uncertain unsichere Stellen",
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.weight(1f),
                                )
                                TextButton(onClick = { edits[page.id] = page.ocrText to AiMarks.strip(text) }) { Text("Stimmt so") }
                            }
                        }
                    }
                }
            }
        }
    }

    if (confirmLeave) {
        AlertDialog(
            onDismissRequest = { confirmLeave = false },
            title = { Text("Änderungen speichern?") },
            text = { Text("Du hast den Text geändert, aber noch nicht gespeichert.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmLeave = false
                    scope.launch {
                        unsaved.forEach { (id, text) -> c.repository.updatePageText(docId, id, text) }
                        onBack()
                    }
                }) { Text("Speichern") }
            },
            dismissButton = { TextButton(onClick = { confirmLeave = false; onBack() }) { Text("Verwerfen") } },
        )
    }

    replace?.let { (message, action) ->
        ReplaceTextDialog(message, onDismiss = { replace = null }) { replace = null; action() }
    }
}

const val REPLACE_AI = "Der mit KI gelesene Text wird durch die Erkennung auf dem Gerät ersetzt. Ihn erneut mit KI zu lesen, kostet wieder etwas."

private fun copy(context: Context, text: String) {
    val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    cm.setPrimaryClip(ClipData.newPlainText("Text", text))
    Toast.makeText(context, "In die Zwischenablage kopiert", Toast.LENGTH_SHORT).show()
}
