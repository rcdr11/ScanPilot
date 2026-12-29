package de.rea.scanpilot.ui.rebuild

import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.rebuild.Block
import de.rea.scanpilot.rebuild.Block.Kind
import de.rea.scanpilot.rebuild.RebuiltDocument
import de.rea.scanpilot.ui.common.AiOutcomeCard
import de.rea.scanpilot.ui.common.AiProgress
import de.rea.scanpilot.ui.common.BusyOverlay
import de.rea.scanpilot.ui.common.MarkHighlight
import de.rea.scanpilot.ui.common.ReplaceTextDialog
import de.rea.scanpilot.ui.common.ShareUtil
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.common.rememberAiGate
import de.rea.scanpilot.ui.document.DocEvent
import de.rea.scanpilot.ui.document.DocumentViewModel
import de.rea.scanpilot.ui.document.ExportTarget
import kotlinx.coroutines.launch

private data class ExportRequest(val word: Boolean, val target: ExportTarget)

/** Neues Dokument aus dem Scan: Claude schreibt die Seiten ab, der Nutzer prüft und speichert sie als PDF oder Word-Datei. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RebuildScreen(docId: String, onBack: () -> Unit, onSettings: () -> Unit) {
    val vm = appViewModel(key = "rebuild-$docId") { RebuildViewModel(it, docId) }
    val doc by vm.doc.collectAsState()
    val task by vm.task.collectAsState()
    val outcome by vm.outcome.collectAsState()
    val draft by vm.draft.collectAsState()
    val loading by vm.loading.collectAsState()
    val busy by vm.busy.collectAsState()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    val gate = rememberAiGate(docId, onSettings)
    var confirmRestart by remember { mutableStateOf(false) }
    var marksDialog by remember { mutableStateOf<ExportRequest?>(null) }

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_PDF)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    val saveDocx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_DOCX)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is DocEvent.Share -> ShareUtil.share(context, e.files, e.mime)
                is DocEvent.Open -> ShareUtil.openWith(context, e.file, e.mime)
                is DocEvent.Save -> {
                    vm.pendingSave = e.file
                    (if (e.mime == DocumentViewModel.MIME_PDF) savePdf else saveDocx).launch(e.file.name)
                }
                is DocEvent.Message -> launch { snackbar.showSnackbar(e.text) }
                else -> Unit
            }
        }
    }

    val current = draft
    val export: (ExportRequest) -> Unit = { request ->
        if ((current?.uncertain ?: 0) > 0) marksDialog = request else vm.export(request.word, request.target, keepMarks = false)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Neues Dokument") },
                actions = {
                    if (current != null && task == null) {
                        IconButton(onClick = { confirmRestart = true }) { Icon(Icons.Default.RestartAlt, "Noch einmal mit KI erstellen") }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            if (current != null && task == null) {
                Surface(tonalElevation = 3.dp) {
                    Row(
                        Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        val enabled = current.blocks.isNotEmpty()
                        ExportButton("Als PDF", word = false, enabled, Modifier.weight(1f), export)
                        ExportButton("Als Word", word = true, enabled, Modifier.weight(1f), export)
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).fillMaxSize().imePadding()) {
            task?.let { AiProgress(it, vm::cancel) }
            outcome?.let { AiOutcomeCard(it, vm::dismissOutcome) }
            when {
                task != null || loading -> Unit
                current == null -> Intro(doc?.pages?.size ?: 0) { gate.run(AiContent.IMAGE) { vm.rebuild() } }
                else -> Editor(current, vm)
            }
        }
        BusyOverlay(busy)
    }

    if (confirmRestart) {
        ReplaceTextDialog(
            "Claude liest alle Seiten noch einmal. Der jetzige Entwurf und deine Änderungen daran werden ersetzt. Das kostet wieder etwas.",
            onDismiss = { confirmRestart = false },
        ) {
            confirmRestart = false
            gate.run(AiContent.IMAGE) { vm.rebuild() }
        }
    }

    marksDialog?.let { request ->
        val finish = { keep: Boolean -> marksDialog = null; vm.export(request.word, request.target, keep) }
        AlertDialog(
            onDismissRequest = { marksDialog = null },
            title = { Text("Noch unsichere Stellen") },
            text = {
                Text(
                    (if (current?.uncertain == 1) "Claude war sich an einer Stelle nicht sicher, sie ist gelb markiert. " else "Claude war sich an ${current?.uncertain ?: 0} Stellen nicht sicher, sie sind gelb markiert. ") +
                        "Du kannst das in der Datei mit (?) kennzeichnen oder den Text ohne Hinweis übernehmen.",
                )
            },
            confirmButton = { TextButton(onClick = { finish(true) }) { Text("Mit (?) kennzeichnen") } },
            dismissButton = { TextButton(onClick = { finish(false) }) { Text("Ohne Hinweis") } },
        )
    }
}

@Composable
private fun ExportButton(label: String, word: Boolean, enabled: Boolean, modifier: Modifier, onExport: (ExportRequest) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Button(onClick = { open = true }, enabled = enabled, modifier = Modifier.fillMaxWidth()) { Text(label) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            listOf("Speichern unter …" to ExportTarget.SAVE, "Teilen" to ExportTarget.SHARE, "Ansehen" to ExportTarget.OPEN).forEach { (text, target) ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; onExport(ExportRequest(word, target)) })
            }
        }
    }
}

@Composable
private fun Intro(pages: Int, onStart: () -> Unit) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text("Aus dem Scan ein neues Dokument machen", style = MaterialTheme.typography.titleLarge)
        Text(
            "Claude schreibt die Seiten sauber ab, auch Handschrift, mit Überschriften, Listen und Tabellen. " +
                "Danach prüfst du den Text und speicherst ihn als neue PDF oder Word-Datei. Dein Scan bleibt unverändert.",
        )
        Text(
            "Claude kann sich verlesen. Unsichere Stellen werden gelb markiert.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onStart, enabled = pages > 0, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp))
            Text(if (pages == 1) "  Seite neu erstellen" else "  $pages Seiten neu erstellen")
        }
    }
}

@Composable
private fun Editor(draft: Draft, vm: RebuildViewModel) {
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item(key = "style") {
            Column {
                Text("Schrift", style = MaterialTheme.typography.titleSmall)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RebuiltDocument.Style.entries.forEach { s ->
                        FilterChip(selected = draft.style == s, onClick = { vm.setStyle(s) }, label = { Text(s.label) })
                    }
                }
                HorizontalDivider(Modifier.padding(top = 8.dp))
            }
        }
        items(draft.blocks, key = { it.id }) { (id, block) ->
            when (block) {
                is Block.Text -> TextBlock(block, onChange = { vm.update(id, it) }, onRemove = { vm.remove(id) })
                is Block.Table -> TableBlock(block, onChange = { vm.update(id, it) }, onRemove = { vm.remove(id) })
            }
        }
    }
}

@Composable
private fun TextBlock(block: Block.Text, onChange: (Block) -> Unit, onRemove: () -> Unit) {
    val style = when (block.kind) {
        Kind.TITLE -> MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold)
        Kind.HEADING -> MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold)
        else -> MaterialTheme.typography.bodyLarge
    }
    Row(Modifier.padding(start = (block.level * 16).dp), verticalAlignment = Alignment.CenterVertically) {
        if (block.kind == Kind.LIST) Text(block.marker, Modifier.padding(end = 8.dp))
        Column(Modifier.weight(1f)) {
            OutlinedTextField(
                value = block.text,
                onValueChange = { onChange(block.copy(text = it)) },
                textStyle = style,
                visualTransformation = MarkHighlight,
                modifier = Modifier.fillMaxWidth(),
            )
            if (AiMarks.count(block.text) > 0) {
                TextButton(onClick = { onChange(block.mapText(AiMarks::strip)) }) { Text("Stimmt so") }
            }
        }
        BlockMenu(onRemove) { close ->
            Kind.entries.filter { it != block.kind }.forEach { kind ->
                DropdownMenuItem(
                    text = { Text("Als ${kind.label}") },
                    onClick = {
                        close()
                        onChange(block.copy(kind = kind, marker = if (kind == Kind.LIST) "•" else "", level = 0))
                    },
                )
            }
        }
    }
}

@Composable
private fun TableBlock(table: Block.Table, onChange: (Block) -> Unit, onRemove: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Column(Modifier.horizontalScroll(rememberScrollState())) {
                table.rows.forEachIndexed { r, row ->
                    Row {
                        row.forEachIndexed { c, cell ->
                            OutlinedTextField(
                                value = cell,
                                onValueChange = { new ->
                                    onChange(table.copy(rows = table.rows.mapIndexed { i, old -> if (i == r) old.mapIndexed { j, t -> if (j == c) new else t } else old }))
                                },
                                textStyle = MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (table.header && r == 0) FontWeight.Bold else FontWeight.Normal,
                                ),
                                visualTransformation = MarkHighlight,
                                modifier = Modifier.width(if (table.columns <= 2) 160.dp else 130.dp),
                            )
                        }
                    }
                }
            }
            if (table.rows.any { row -> row.any { AiMarks.count(it) > 0 } }) {
                TextButton(onClick = { onChange(table.mapText(AiMarks::strip)) }) { Text("Stimmt so") }
            }
        }
        BlockMenu(onRemove) {}
    }
}

@Composable
private fun BlockMenu(onRemove: () -> Unit, items: @Composable (close: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) { Icon(Icons.Default.MoreVert, "Baustein ändern") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            items { open = false }
            DropdownMenuItem(text = { Text("Löschen") }, onClick = { open = false; onRemove() })
        }
    }
}
