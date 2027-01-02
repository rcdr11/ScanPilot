package de.rea.scanpilot.ui.home

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.automirrored.filled.MergeType
import androidx.compose.material.icons.automirrored.filled.TextSnippet
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContactPage
import androidx.compose.material.icons.filled.CreateNewFolder
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.DocumentScanner
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PictureAsPdf
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.StarBorder
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.IncomingShare
import de.rea.scanpilot.container
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.ui.common.BusyOverlay
import de.rea.scanpilot.ui.common.FolderNameDialog
import de.rea.scanpilot.ui.common.InputDialog
import de.rea.scanpilot.ui.common.MoveToFolderDialog
import de.rea.scanpilot.ui.common.PageImage
import de.rea.scanpilot.ui.common.ScreenMenu
import de.rea.scanpilot.ui.common.appViewModel
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.flow.MutableStateFlow

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    incomingShare: MutableStateFlow<IncomingShare?>,
    onSharedImages: (List<Uri>) -> Unit,
    onOpen: (String) -> Unit,
    onSettings: () -> Unit,
    /** true, solange hier etwas läuft oder ausgewählt ist, das beim Wechsel in die Kamera verloren ginge. */
    onOccupied: (Boolean) -> Unit,
    onScan: (mode: ScanMode, gallery: Boolean, folder: String?) -> Unit,
) {
    val vm = appViewModel { HomeViewModel(it) }
    val items by vm.items.collectAsState()
    val query by vm.query.collectAsState()
    val filter by vm.filter.collectAsState()
    val folders by vm.folders.collectAsState()
    var moveOpen by remember { mutableStateOf(false) }
    var newFolderOpen by remember { mutableStateOf(false) }
    var renameFolderOpen by remember { mutableStateOf(false) }
    var folderMenu by remember { mutableStateOf(false) }
    val busy by vm.busy.collectAsState()
    val ocrRunning by vm.ocrRunning.collectAsState()
    val incoming by incomingShare.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val store = LocalContext.current.container.store

    var selection by remember { mutableStateOf(setOf<String>()) }
    var showSheet by remember { mutableStateOf(false) }
    var showMerge by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val pickPdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.importPdf(it) }
    }

    LaunchedEffect(busy, selection) { onOccupied(busy != null || selection.isNotEmpty()) }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is HomeEvent.Open -> onOpen(e.docId)
                is HomeEvent.Message -> snackbar.showSnackbar(e.text)
            }
        }
    }
    LaunchedEffect(incoming) {
        incoming?.let {
            incomingShare.value = null
            // Bilder gehen wie beim Galerie-Import zuerst durch das Zuschneiden, sonst bleibt der Tisch im Dokument.
            if (it.isPdf) vm.importSharedPdf(it) else onSharedImages(it.uris)
        }
    }
    // Die Liste hält sonst ihre alte Stelle, und ein gerade gescanntes Dokument läge unsichtbar darüber.
    val listState = rememberLazyListState()
    val newest = items.firstOrNull()?.doc?.id
    var shownNewest by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(newest) {
        if (newest == null) return@LaunchedEffect
        if (shownNewest != null && shownNewest != newest) listState.scrollToItem(0)
        shownNewest = newest
    }
    BackHandler(enabled = selection.isNotEmpty()) { selection = emptySet() }

    Scaffold(
        topBar = {
            if (selection.isEmpty()) {
                TopAppBar(
                    title = { Text("ScanPilot") },
                    actions = {
                        IconButton(onClick = onSettings) { Icon(Icons.Default.Settings, "Einstellungen") }
                    },
                )
            } else {
                TopAppBar(
                    navigationIcon = {
                        IconButton(onClick = { selection = emptySet() }) { Icon(Icons.Default.Close, "Auswahl aufheben") }
                    },
                    title = { Text("${selection.size} ausgewählt") },
                    actions = {
                        IconButton(onClick = { moveOpen = true }) {
                            Icon(Icons.AutoMirrored.Filled.DriveFileMove, "In Ordner verschieben")
                        }
                        IconButton(onClick = { showMerge = true }, enabled = selection.size >= 2) {
                            Icon(Icons.AutoMirrored.Filled.MergeType, "Kombinieren")
                        }
                        IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Löschen") }
                    },
                )
            }
        },
        floatingActionButton = {
            if (selection.isEmpty()) {
                ExtendedFloatingActionButton(
                    onClick = { showSheet = true },
                    // Im Querformat liegt die Navigationsleiste seitlich, das Scaffold rückt den Knopf dort nicht ein.
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Horizontal))
                        .semantics { contentDescription = "Scannen" },
                    icon = { Icon(Icons.Default.DocumentScanner, null) },
                    text = { Text("Scannen") },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            OutlinedTextField(
                value = query,
                onValueChange = { vm.query.value = it },
                leadingIcon = { Icon(Icons.Default.Search, null) },
                trailingIcon = {
                    if (query.isNotEmpty()) IconButton(onClick = { vm.query.value = "" }) { Icon(Icons.Default.Close, "Leeren") }
                },
                placeholder = { Text("Scans und Text durchsuchen", maxLines = 1) },
                singleLine = true,
                shape = RoundedCornerShape(28.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            )
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                FilterChip(selected = filter == HomeFilter.All, onClick = { vm.filter.value = HomeFilter.All }, label = { Text("Alle") })
                FilterChip(
                    selected = filter == HomeFilter.Starred,
                    onClick = { vm.filter.value = HomeFilter.Starred },
                    label = { Text("Markiert") },
                    leadingIcon = { Icon(Icons.Default.Star, null, Modifier.size(18.dp)) },
                )
                folders.forEach { f ->
                    val selected = filter == HomeFilter.Folder(f)
                    FilterChip(
                        selected = selected,
                        onClick = { if (selected) folderMenu = true else vm.filter.value = HomeFilter.Folder(f) },
                        label = { Text(f) },
                        leadingIcon = { Icon(Icons.Default.Folder, null, Modifier.size(18.dp)) },
                        trailingIcon = if (selected) {
                            {
                                Box {
                                    Icon(Icons.Default.ArrowDropDown, "Ordner bearbeiten", Modifier.size(18.dp))
                                    ScreenMenu(expanded = folderMenu, onDismissRequest = { folderMenu = false }) {
                                        DropdownMenuItem(text = { Text("Umbenennen") }, onClick = { folderMenu = false; renameFolderOpen = true })
                                        DropdownMenuItem(
                                            text = { Text("Ordner auflösen") },
                                            onClick = { folderMenu = false; vm.renameFolder(f, null) },
                                        )
                                    }
                                }
                            }
                        } else {
                            null
                        },
                    )
                }
                AssistChip(
                    onClick = { newFolderOpen = true },
                    label = { Text("Ordner") },
                    leadingIcon = { Icon(Icons.Default.CreateNewFolder, null, Modifier.size(18.dp)) },
                )
            }
            if (items.isEmpty()) {
                EmptyState(searching = query.isNotBlank(), filter = filter)
            } else {
                LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 96.dp, top = 8.dp)) {
                    items(items, key = { it.doc.id }) { item ->
                        val doc = item.doc
                        val selected = doc.id in selection
                        ListItem(
                            modifier = Modifier
                                .combinedClickable(
                                    onClick = {
                                        if (selection.isEmpty()) onOpen(doc.id)
                                        else selection = if (selected) selection - doc.id else selection + doc.id
                                    },
                                    onLongClick = { selection = selection + doc.id },
                                )
                                .then(if (selected) Modifier.background(MaterialTheme.colorScheme.secondaryContainer) else Modifier),
                            leadingContent = {
                                Box(
                                    Modifier
                                        .size(width = 52.dp, height = 68.dp)
                                        .clip(RoundedCornerShape(6.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(6.dp)),
                                ) {
                                    doc.pages.firstOrNull()?.let { p ->
                                        PageImage(store.finalFile(doc.id, p.id), p.version, Modifier.fillMaxSize(), ContentScale.Crop)
                                    }
                                    if (selected) {
                                        Icon(
                                            Icons.Default.CheckCircle, null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.align(Alignment.Center).size(28.dp),
                                        )
                                    }
                                }
                            },
                            headlineContent = { Text(doc.title, maxLines = 2, overflow = TextOverflow.Ellipsis) },
                            supportingContent = {
                                Column {
                                    val date = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(doc.updatedAt))
                                    val status = when {
                                        doc.id in ocrRunning -> " · Text wird erkannt …"
                                        !doc.ocrPending -> " · durchsuchbar"
                                        else -> ""
                                    }
                                    Text("$date · ${doc.pages.size} ${if (doc.pages.size == 1) "Seite" else "Seiten"}$status")
                                    item.snippet?.let {
                                        Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                                    }
                                }
                            },
                            trailingContent = {
                                IconButton(onClick = { vm.toggleStar(doc.id) }) {
                                    Icon(
                                        if (doc.starred) Icons.Default.Star else Icons.Default.StarBorder,
                                        if (doc.starred) "Markierung entfernen" else "Markieren",
                                        tint = if (doc.starred) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            },
                        )
                    }
                }
            }
        }
        BusyOverlay(busy)
    }

    if (showSheet) {
        ModalBottomSheet(
            onDismissRequest = { showSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        ) {
            Column(Modifier.verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 16.dp)) {
                Text(
                    "Was möchtest du scannen?",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp),
                )
                fun scan(mode: ScanMode) {
                    showSheet = false
                    onScan(mode, false, vm.openFolder)
                }
                SheetItem(Icons.Default.AutoAwesome, "Automatik", "Erkennt selbst, ob Blatt oder Buch, und teilt Doppelseiten") { scan(ScanMode.AUTO) }
                SheetItem(Icons.Default.Description, "Dokument", "Jede Aufnahme bleibt eine Seite") { scan(ScanMode.DOCUMENT) }
                SheetItem(Icons.Default.Dashboard, "Whiteboard", "Spiegelungen und Schatten entfernen, Farben verstärken") { scan(ScanMode.WHITEBOARD) }
                SheetItem(Icons.AutoMirrored.Filled.MenuBook, "Buch", "Jede Doppelseite in zwei Seiten teilen") { scan(ScanMode.BOOK) }
                SheetItem(Icons.Default.Badge, "Ausweis", "Vorder- und Rückseite auf einer A4-Seite") { scan(ScanMode.ID_CARD) }
                SheetItem(Icons.Default.ContactPage, "Visitenkarte", "Kontaktdaten erkennen und speichern") { scan(ScanMode.BUSINESS_CARD) }
                SheetItem(Icons.Default.Image, "Fotos importieren", "Bilder aus der Galerie zuschneiden und als Dokument speichern") {
                    showSheet = false
                    onScan(ScanMode.AUTO, true, vm.openFolder)
                }
                SheetItem(Icons.Default.PictureAsPdf, "PDF importieren", "Vorhandenes PDF bearbeiten, durchsuchbar machen, unterschreiben") {
                    showSheet = false
                    pickPdf.launch(arrayOf("application/pdf"))
                }
            }
        }
    }

    if (moveOpen) {
        MoveToFolderDialog(folders, current = null, onDismiss = { moveOpen = false }) { folder ->
            vm.moveToFolder(selection, folder)
            selection = emptySet()
            moveOpen = false
        }
    }
    if (newFolderOpen) {
        FolderNameDialog("Neuer Ordner", "", onDismiss = { newFolderOpen = false }) { vm.addFolder(it); newFolderOpen = false }
    }
    val currentFolder = (filter as? HomeFilter.Folder)?.name
    if (renameFolderOpen && currentFolder != null) {
        FolderNameDialog("Ordner umbenennen", currentFolder, onDismiss = { renameFolderOpen = false }) {
            vm.renameFolder(currentFolder, it)
            renameFolderOpen = false
        }
    }

    if (showMerge) {
        var title by remember { mutableStateOf("Kombiniertes Dokument") }
        InputDialog(
            onDismissRequest = { showMerge = false },
            title = { Text("Dateien kombinieren") },
            text = {
                Column {
                    Text("Die ${selection.size} ausgewählten Dokumente werden in der Reihenfolge der Liste zu einem neuen Dokument zusammengeführt. Die Originale bleiben erhalten.")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(value = title, onValueChange = { title = it }, modifier = Modifier.fillMaxWidth(), label = { Text("Titel") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val ordered = items.map { it.doc.id }.filter { it in selection }
                    vm.merge(ordered, title.ifBlank { "Kombiniertes Dokument" })
                    selection = emptySet()
                    showMerge = false
                }) { Text("Kombinieren") }
            },
            dismissButton = { TextButton(onClick = { showMerge = false }) { Text("Abbrechen") } },
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Löschen?") },
            text = { Text(if (selection.size == 1) "Das ausgewählte Dokument wird endgültig gelöscht." else "${selection.size} Dokumente werden endgültig gelöscht.") },
            confirmButton = {
                TextButton(onClick = {
                    vm.delete(selection)
                    selection = emptySet()
                    confirmDelete = false
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun SheetItem(icon: ImageVector, title: String, subtitle: String, onClick: () -> Unit) {
    ListItem(
        modifier = Modifier.clickable(onClick = onClick),
        colors = ListItemDefaults.colors(containerColor = Color.Transparent),
        leadingContent = { Icon(icon, null, tint = MaterialTheme.colorScheme.primary) },
        headlineContent = { Text(title) },
        supportingContent = { Text(subtitle) },
    )
}

@Composable
private fun EmptyState(searching: Boolean, filter: HomeFilter) {
    val (title, text) = when {
        searching -> "Keine Treffer" to "Die Suche umfasst Titel und erkannten Text" + if (filter == HomeFilter.All) " aller Dokumente." else " der Dokumente in dieser Auswahl."
        filter == HomeFilter.Starred -> "Nichts markiert" to "Tippe bei einem Dokument auf den Stern, um es hier wiederzufinden."
        filter is HomeFilter.Folder -> "Dieser Ordner ist leer" to "Neue Scans landen jetzt hier. Vorhandene Dokumente hältst du unter „Alle“ gedrückt und verschiebst sie über das Ordner-Symbol."
        else -> "Noch keine Scans" to "Tippe auf „Scannen“, um ein Dokument, Whiteboard, Buch, einen Ausweis oder eine Visitenkarte zu erfassen."
    }
    Column(
        // Unten Platz für den Knopf „Scannen“, im Querformat scrollbar.
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(start = 32.dp, end = 32.dp, top = 16.dp, bottom = 96.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            if (searching || filter != HomeFilter.All) Icons.AutoMirrored.Filled.TextSnippet else Icons.Default.DocumentScanner, null,
            Modifier.size(72.dp), tint = MaterialTheme.colorScheme.primary,
        )
        Spacer(Modifier.height(16.dp))
        Text(title, style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(
            text,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
