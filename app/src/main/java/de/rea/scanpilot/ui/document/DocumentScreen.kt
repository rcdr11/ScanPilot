package de.rea.scanpilot.ui.document

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Compress
import androidx.compose.material.icons.filled.ContactPage
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.FindInPage
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Slideshow
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material.icons.filled.TableChart
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.ocr.ContactCard
import de.rea.scanpilot.pdf.CompressionLevel
import de.rea.scanpilot.pdf.PageSize
import de.rea.scanpilot.pdf.PdfOptions
import de.rea.scanpilot.ui.common.AiProgress
import de.rea.scanpilot.ui.common.BusyOverlay
import de.rea.scanpilot.ui.common.InputDialog
import de.rea.scanpilot.ui.common.MoveToFolderDialog
import de.rea.scanpilot.ui.common.PageImage
import de.rea.scanpilot.ui.common.ReplaceTextDialog
import de.rea.scanpilot.ui.common.ScreenMenu
import de.rea.scanpilot.ui.common.ShareUtil
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.text.REPLACE_AI
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DocumentScreen(
    docId: String,
    onBack: () -> Unit,
    onGone: () -> Unit,
    onOpenPage: (pageId: String) -> Unit,
    onText: () -> Unit,
    onAssistant: (summarize: Boolean) -> Unit,
    onRebuild: () -> Unit,
    onSign: (pageId: String) -> Unit,
    onScanMore: (gallery: Boolean) -> Unit,
) {
    val vm = appViewModel(key = docId) { DocumentViewModel(it, docId) }
    val doc by vm.doc.collectAsState()
    val busy by vm.busy.collectAsState()
    val ocrRunning by vm.ocrRunning.collectAsState()
    val aiTask by vm.aiTask.collectAsState()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val snackbar = remember { SnackbarHostState() }

    var menuOpen by remember { mutableStateOf(false) }
    var renameOpen by remember { mutableStateOf(false) }
    var deleteOpen by remember { mutableStateOf(false) }
    var exportDialog by remember { mutableStateOf<ExportPreset?>(null) }
    var contact by remember { mutableStateOf<ContactCard?>(null) }
    var moveOpen by remember { mutableStateOf(false) }
    var replaceOpen by remember { mutableStateOf(false) }
    val folders by vm.folders.collectAsState()

    val savePdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_PDF)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    val saveDocx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_DOCX)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    val saveTxt = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_TXT)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    val saveXlsx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_XLSX)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }
    val savePptx = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(DocumentViewModel.MIME_PPTX)) { uri ->
        uri?.let { vm.writePendingTo(it) }
    }

    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is DocEvent.Share -> ShareUtil.share(context, e.files, e.mime)
                is DocEvent.Open -> ShareUtil.openWith(context, e.file, e.mime)
                is DocEvent.Print -> ShareUtil.print(context, e.file, e.name, e.pages)
                is DocEvent.Save -> {
                    vm.pendingSave = e.file
                    when (e.mime) {
                        DocumentViewModel.MIME_PDF -> savePdf.launch(e.file.name)
                        DocumentViewModel.MIME_DOCX -> saveDocx.launch(e.file.name)
                        DocumentViewModel.MIME_XLSX -> saveXlsx.launch(e.file.name)
                        DocumentViewModel.MIME_PPTX -> savePptx.launch(e.file.name)
                        else -> saveTxt.launch(e.file.name)
                    }
                }
                is DocEvent.Message -> launch { snackbar.showSnackbar(e.text) }
                DocEvent.Deleted -> onGone()
            }
        }
    }

    val current = doc
    if (current == null) {
        LaunchedEffect(Unit) { onGone() }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = {
                    Text(
                        // Zwei Zeilen, sonst fehlt hochkant ausgerechnet das unterscheidende Ende (Tag und Uhrzeit).
                        current.title, maxLines = 2, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.clickable { renameOpen = true },
                    )
                },
                actions = {
                    IconButton(onClick = { onAssistant(false) }) { Icon(Icons.Default.AutoAwesome, "KI-Assistent") }
                    IconButton(onClick = { vm.exportPdf(vm.defaultPdfOptions(), ExportTarget.SHARE) }) {
                        Icon(Icons.Default.Share, "PDF teilen")
                    }
                    Box {
                        IconButton(onClick = { menuOpen = true }) { Icon(Icons.Default.MoreVert, "Mehr") }
                        ScreenMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                            MenuEntry(Icons.Default.Edit, "Umbenennen") { menuOpen = false; renameOpen = true }
                            MenuEntry(Icons.AutoMirrored.Filled.DriveFileMove, "In Ordner verschieben …") { menuOpen = false; moveOpen = true }
                            MenuEntry(if (current.starred) Icons.Default.Star else Icons.Default.StarBorder, if (current.starred) "Markierung entfernen" else "Markieren") {
                                menuOpen = false; vm.toggleStar()
                            }
                            HorizontalDivider()
                            MenuEntry(Icons.Default.Save, "PDF speichern unter …") { menuOpen = false; exportDialog = ExportPreset.SAVE }
                            MenuEntry(Icons.Default.Compress, "PDF komprimieren …") { menuOpen = false; exportDialog = ExportPreset.COMPRESS }
                            MenuEntry(Icons.Default.Lock, "PDF mit Passwort schützen …") { menuOpen = false; exportDialog = ExportPreset.PROTECT }
                            MenuEntry(Icons.AutoMirrored.Filled.OpenInNew, "PDF in anderer App öffnen") {
                                menuOpen = false; vm.exportPdf(vm.defaultPdfOptions(), ExportTarget.OPEN)
                            }
                            MenuEntry(Icons.Default.Print, "Drucken") { menuOpen = false; vm.exportPdf(vm.defaultPdfOptions(), ExportTarget.PRINT) }
                            HorizontalDivider()
                            MenuEntry(Icons.Default.Description, "Als Word-Datei (.docx) teilen") { menuOpen = false; vm.exportDocx(ExportTarget.SHARE) }
                            MenuEntry(Icons.Default.Description, "Als Word-Datei speichern …") { menuOpen = false; vm.exportDocx(ExportTarget.SAVE) }
                            MenuEntry(Icons.Default.TableChart, "Als Excel-Datei (.xlsx) teilen") { menuOpen = false; vm.exportXlsx(ExportTarget.SHARE) }
                            MenuEntry(Icons.Default.TableChart, "Als Excel-Datei speichern …") { menuOpen = false; vm.exportXlsx(ExportTarget.SAVE) }
                            MenuEntry(Icons.Default.Slideshow, "Als PowerPoint (.pptx) teilen") { menuOpen = false; vm.exportPptx(ExportTarget.SHARE) }
                            MenuEntry(Icons.Default.Slideshow, "Als PowerPoint speichern …") { menuOpen = false; vm.exportPptx(ExportTarget.SAVE) }
                            MenuEntry(Icons.AutoMirrored.Filled.TextSnippet, "Als Text (.txt) teilen") { menuOpen = false; vm.exportText(ExportTarget.SHARE) }
                            MenuEntry(Icons.Default.Image, "Seiten als JPG teilen") { menuOpen = false; vm.shareImages() }
                            HorizontalDivider()
                            MenuEntry(Icons.Default.FindInPage, "Text erneut erkennen") { menuOpen = false; if (current.pages.any { it.aiText }) replaceOpen = true else vm.recognizeText(force = true) }
                            MenuEntry(Icons.Default.AutoAwesome, "Text mit KI lesen …") { menuOpen = false; onText() }
                            MenuEntry(Icons.Default.AutoAwesome, "Neues Dokument mit KI …") { menuOpen = false; onRebuild() }
                            MenuEntry(Icons.Default.ContactPage, "Als Kontakt speichern") {
                                menuOpen = false
                                scope.launch { contact = vm.contactCard() }
                            }
                            HorizontalDivider()
                            MenuEntry(Icons.Default.Delete, "Löschen") { menuOpen = false; deleteOpen = true }
                        }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 8.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                ) {
                    BottomAction(Icons.Default.DocumentScanner, "Scannen") { onScanMore(false) }
                    BottomAction(Icons.Default.AddAPhoto, "Fotos") { onScanMore(true) }
                    BottomAction(Icons.Default.TextFields, "Text") { onText() }
                    BottomAction(Icons.Default.Draw, "Signieren") { current.pages.firstOrNull()?.let { onSign(it.id) } }
                    BottomAction(Icons.Default.PictureAsPdf, "Export") { exportDialog = ExportPreset.SHARE }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            aiTask?.let { AiProgress(it, vm::cancelAi) }
            if (ocrRunning) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(
                    "Text wird erkannt …", style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }
            LazyVerticalGrid(
                columns = GridCells.Adaptive(150.dp),
                contentPadding = PaddingValues(12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                if (current.mode == ScanMode.BUSINESS_CARD) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Card(Modifier.fillMaxWidth()) {
                            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Default.ContactPage, null, tint = MaterialTheme.colorScheme.primary)
                                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                    Text("Visitenkarte", style = MaterialTheme.typography.titleSmall)
                                    Text("Kontaktdaten prüfen und im Adressbuch speichern", style = MaterialTheme.typography.bodySmall)
                                }
                                FilledTonalButton(onClick = { scope.launch { contact = vm.contactCard() } }) { Text("Kontakt") }
                            }
                        }
                    }
                }
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AssistChip(onClick = { onAssistant(true) }, label = { Text("Zusammenfassen") }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)) })
                        AssistChip(onClick = onRebuild, label = { Text("Neu erstellen") }, leadingIcon = { Icon(Icons.Default.AutoAwesome, null, Modifier.size(18.dp)) })
                        AssistChip(onClick = { exportDialog = ExportPreset.COMPRESS }, label = { Text("Komprimieren") }, leadingIcon = { Icon(Icons.Default.Compress, null, Modifier.size(18.dp)) })
                        AssistChip(onClick = { exportDialog = ExportPreset.PROTECT }, label = { Text("Schützen") }, leadingIcon = { Icon(Icons.Default.Lock, null, Modifier.size(18.dp)) })
                    }
                }
                itemsIndexed(current.pages, key = { _, p -> p.id }) { index, page ->
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .aspectRatio(0.72f)
                                .clip(RoundedCornerShape(8.dp))
                                .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp))
                                .clickable { onOpenPage(page.id) },
                        ) {
                            PageImage(vm.store.finalFile(docId, page.id), page.version, Modifier.fillMaxSize())
                        }
                        Spacer(Modifier.height(4.dp))
                        Text("${index + 1}", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
        BusyOverlay(busy)
    }

    if (renameOpen) {
        var title by remember { mutableStateOf(current.title) }
        InputDialog(
            onDismissRequest = { renameOpen = false },
            title = { Text("Umbenennen") },
            text = { OutlinedTextField(value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth(), singleLine = true) },
            confirmButton = { TextButton(onClick = { vm.rename(title); renameOpen = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { renameOpen = false }) { Text("Abbrechen") } },
        )
    }

    if (moveOpen) {
        MoveToFolderDialog(folders, current.folder, onDismiss = { moveOpen = false }) { folder ->
            moveOpen = false
            vm.moveToFolder(folder)
        }
    }

    if (replaceOpen) {
        ReplaceTextDialog(REPLACE_AI, onDismiss = { replaceOpen = false }) { replaceOpen = false; vm.recognizeText(force = true) }
    }

    if (deleteOpen) {
        AlertDialog(
            onDismissRequest = { deleteOpen = false },
            title = { Text("Dokument löschen?") },
            text = { Text("„${current.title}“ wird mit allen Seiten endgültig gelöscht.") },
            confirmButton = { TextButton(onClick = { deleteOpen = false; vm.delete() }) { Text("Löschen") } },
            dismissButton = { TextButton(onClick = { deleteOpen = false }) { Text("Abbrechen") } },
        )
    }

    exportDialog?.let { preset ->
        PdfExportDialog(
            preset = preset,
            initial = vm.defaultPdfOptions(),
            onDismiss = { exportDialog = null },
            onExport = { options, target ->
                exportDialog = null
                vm.exportPdf(options, target)
            },
        )
    }

    contact?.let { card ->
        ContactDialog(card, onDismiss = { contact = null }) { edited ->
            contact = null
            context.startActivity(edited.toInsertIntent())
        }
    }
}

enum class ExportPreset(val title: String) {
    SHARE("PDF exportieren"),
    SAVE("PDF speichern"),
    COMPRESS("PDF komprimieren"),
    PROTECT("PDF schützen"),
}

@Composable
private fun MenuEntry(icon: ImageVector, text: String, onClick: () -> Unit) {
    DropdownMenuItem(text = { Text(text) }, leadingIcon = { Icon(icon, null) }, onClick = onClick)
}

@Composable
private fun BottomAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 10.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, null)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PdfExportDialog(
    preset: ExportPreset,
    initial: PdfOptions,
    onDismiss: () -> Unit,
    onExport: (PdfOptions, ExportTarget) -> Unit,
) {
    var compression by remember {
        mutableStateOf(if (preset == ExportPreset.COMPRESS) CompressionLevel.LOW else initial.compression)
    }
    var pageSize by remember { mutableStateOf(initial.pageSize) }
    var protect by remember { mutableStateOf(preset == ExportPreset.PROTECT) }
    var password by remember { mutableStateOf("") }
    var searchable by remember { mutableStateOf(true) }
    val passwordOk = !protect || password.length >= 4

    var showPassword by remember { mutableStateOf(false) }
    val protection = @Composable {
        Row(Modifier.fillMaxWidth().clickable { protect = !protect }, verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = protect, onCheckedChange = { protect = it })
            Text("Mit Passwort schützen (AES-256)")
        }
        if (protect) {
            OutlinedTextField(
                value = password,
                onValueChange = { password = it },
                label = { Text("Passwort (mind. 4 Zeichen)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
                visualTransformation = if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showPassword = !showPassword }) {
                        Icon(
                            if (showPassword) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                            if (showPassword) "Passwort verbergen" else "Passwort anzeigen",
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                isError = !passwordOk,
            )
        }
    }

    InputDialog(
        onDismissRequest = onDismiss,
        title = { Text(preset.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                // Beim Schützen zuerst das Passwort, sonst bleibt „Speichern“ grau und der Grund steht unter dem Rand.
                if (preset == ExportPreset.PROTECT) {
                    protection()
                    Spacer(Modifier.height(8.dp))
                }
                Text("Dateigröße", style = MaterialTheme.typography.titleSmall)
                CompressionLevel.entries.forEach { level ->
                    Row(Modifier.fillMaxWidth().clickable { compression = level }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = compression == level, onClick = { compression = level })
                        Text(level.label)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Text("Seitenformat", style = MaterialTheme.typography.titleSmall)
                PageSize.entries.forEach { size ->
                    Row(Modifier.fillMaxWidth().clickable { pageSize = size }, verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = pageSize == size, onClick = { pageSize = size })
                        Text(size.label)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth().clickable { searchable = !searchable }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = searchable, onCheckedChange = { searchable = it })
                    Text("Durchsuchbarer Text (OCR)")
                }
                if (preset != ExportPreset.PROTECT) protection()
            }
        },
        confirmButton = {
            Row {
                val options = PdfOptions(compression, pageSize, password.takeIf { protect }, searchable)
                TextButton(enabled = passwordOk, onClick = { onExport(options, ExportTarget.SAVE) }) { Text("Speichern") }
                TextButton(enabled = passwordOk, onClick = { onExport(options, ExportTarget.SHARE) }) { Text("Teilen") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

@Composable
private fun ContactDialog(card: ContactCard, onDismiss: () -> Unit, onSave: (ContactCard) -> Unit) {
    var name by remember { mutableStateOf(card.name) }
    var company by remember { mutableStateOf(card.company) }
    var title by remember { mutableStateOf(card.jobTitle) }
    var phones by remember { mutableStateOf(card.phones.joinToString("\n")) }
    var emails by remember { mutableStateOf(card.emails.joinToString("\n")) }
    var address by remember { mutableStateOf(card.address) }
    var web by remember { mutableStateOf(card.websites.joinToString("\n")) }

    InputDialog(
        onDismissRequest = onDismiss,
        title = { Text("Kontakt prüfen") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
                OutlinedTextField(company, { company = it }, Modifier.fillMaxWidth(), label = { Text("Firma") }, singleLine = true)
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Position") }, singleLine = true)
                OutlinedTextField(phones, { phones = it }, Modifier.fillMaxWidth(), label = { Text("Telefon (eine pro Zeile)") })
                OutlinedTextField(emails, { emails = it }, Modifier.fillMaxWidth(), label = { Text("E-Mail (eine pro Zeile)") })
                OutlinedTextField(address, { address = it }, Modifier.fillMaxWidth(), label = { Text("Adresse") })
                OutlinedTextField(web, { web = it }, Modifier.fillMaxWidth(), label = { Text("Website") })
            }
        },
        confirmButton = {
            TextButton(onClick = {
                fun lines(s: String) = s.lines().map { it.trim() }.filter { it.isNotEmpty() }
                onSave(ContactCard(name, company, title, lines(phones), lines(emails), lines(web), address))
            }) { Text("Zu Kontakten") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}
