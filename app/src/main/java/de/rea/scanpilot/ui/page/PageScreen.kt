package de.rea.scanpilot.ui.page

import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.fillMaxHeight
import de.rea.scanpilot.ui.common.isLandscape
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.material3.Slider
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.RotateLeft
import androidx.compose.material.icons.automirrored.filled.RotateRight
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material.icons.filled.FilterBAndW
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.imaging.ScanFilter
import de.rea.scanpilot.ui.common.PageImage
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.document.DocumentViewModel
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PageScreen(
    docId: String,
    startPageId: String,
    onBack: () -> Unit,
    onGone: () -> Unit,
    onEdit: (pageId: String) -> Unit,
    onText: () -> Unit,
    onCrop: (pageId: String) -> Unit,
) {
    val vm = appViewModel(key = docId) { DocumentViewModel(it, docId) }
    val pageVm = appViewModel(key = "page-$docId") { PageViewModel(it, docId) }
    val doc by vm.doc.collectAsState()
    val working by pageVm.working.collectAsState()
    val pages = doc?.pages.orEmpty()
    if (doc == null || pages.isEmpty()) {
        LaunchedEffect(Unit) { onGone() }
        return
    }
    val startIndex = remember { pages.indexOfFirst { it.id == startPageId }.coerceAtLeast(0) }
    val pager = rememberPagerState(initialPage = startIndex) { pages.size }
    val scope = rememberCoroutineScope()
    var showFilters by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val page = pages[pager.currentPage.coerceIn(0, pages.lastIndex)]

    val landscape = isLandscape()
    val filterPanel = @Composable {
        val previews by pageVm.previews.collectAsState()
        LaunchedEffect(page.id, page.version) { pageVm.loadPreviews(page.id, page.version) }
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ScanFilter.entries.forEach { f ->
                val selected = page.filter == f
                Column(
                    Modifier.clip(RoundedCornerShape(8.dp)).clickable { pageVm.setFilter(page.id, f) },
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    val thumb = previews?.second?.get(f)
                    Box(
                        Modifier
                            .size(width = 64.dp, height = 84.dp)
                            .border(
                                if (selected) 3.dp else 1.dp,
                                if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                                RoundedCornerShape(6.dp),
                            )
                            .padding(3.dp),
                    ) {
                        if (thumb != null) {
                            Image(thumb.asImageBitmap(), f.label, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                        }
                    }
                    Text(
                        f.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
        var brightness by remember(page.id, page.version) { mutableFloatStateOf(page.brightness.toFloat()) }
        var contrast by remember(page.id, page.version) { mutableFloatStateOf(page.contrast.toFloat()) }
        AdjustSlider("Helligkeit", brightness, { brightness = it }) { pageVm.setAdjustments(page.id, brightness.toInt(), contrast.toInt()) }
        AdjustSlider("Kontrast", contrast, { contrast = it }) { pageVm.setAdjustments(page.id, brightness.toInt(), contrast.toInt()) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Seite ${pager.currentPage + 1} von ${pages.size}") },
                actions = {
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Default.Delete, "Seite löschen") }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding()) {
                    if (showFilters && !landscape) filterPanel()
                    Row(
                        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 4.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Tool(Icons.Default.FilterBAndW, "Filter") { showFilters = !showFilters }
                        Tool(Icons.Default.Crop, "Zuschnitt") { onCrop(page.id) }
                        Tool(Icons.AutoMirrored.Filled.RotateLeft, "Links") { pageVm.rotate(page.id, -90) }
                        Tool(Icons.AutoMirrored.Filled.RotateRight, "Rechts") { pageVm.rotate(page.id, 90) }
                        Tool(Icons.Default.Draw, "Bearbeiten") { onEdit(page.id) }
                        Tool(Icons.Default.TextFields, "Text") { onText() }
                        Tool(Icons.Default.ChevronLeft, "Früher") {
                            val target = (pager.currentPage - 1).coerceAtLeast(0)
                            pageVm.move(page.id, -1)
                            scope.launch { pager.scrollToPage(target) }
                        }
                        Tool(Icons.Default.ChevronRight, "Später") {
                            val target = (pager.currentPage + 1).coerceAtMost(pages.lastIndex)
                            pageVm.move(page.id, 1)
                            scope.launch { pager.scrollToPage(target) }
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxSize()) {
                HorizontalPager(state = pager, modifier = Modifier.weight(1f).fillMaxHeight(), key = { pages[it].id }) { index ->
                    val p = pages[index]
                    ZoomableBox(Modifier.fillMaxSize().padding(16.dp)) {
                        PageImage(vm.store.finalFile(docId, p.id), p.version, Modifier.fillMaxSize())
                    }
                }
                // Quer neben dem Bild, darunter bliebe für die Seite kein Platz.
                if (showFilters && landscape) {
                    Surface(tonalElevation = 3.dp, modifier = Modifier.width(340.dp).fillMaxHeight()) {
                        Column(Modifier.verticalScroll(rememberScrollState())) { filterPanel() }
                    }
                }
            }
        }
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Seite löschen?") },
            text = { Text(if (pages.size == 1) "Das ist die letzte Seite – das ganze Dokument wird gelöscht." else "Diese Seite wird entfernt.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    pageVm.delete(page.id)
                }) { Text("Löschen") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Abbrechen") } },
        )
    }
}

@Composable
private fun AdjustSlider(label: String, value: Float, onChange: (Float) -> Unit, onDone: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(80.dp))
        Slider(
            value = value,
            onValueChange = onChange,
            onValueChangeFinished = onDone,
            valueRange = -100f..100f,
            modifier = Modifier.weight(1f),
        )
        Text(value.toInt().toString(), style = MaterialTheme.typography.labelMedium, modifier = Modifier.width(36.dp).padding(start = 8.dp))
    }
}

@Composable
private fun Tool(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(
        Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClick = onClick).padding(horizontal = 5.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, label)
        Text(label, style = MaterialTheme.typography.labelSmall)
    }
}

/** Pinch-Zoom; Doppeltipp setzt zurück. Bei 1× bleibt Wischen für den Seitenwechsel frei. */
@Composable
private fun ZoomableBox(modifier: Modifier, content: @Composable () -> Unit) {
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    Box(
        modifier
            .pointerInput(Unit) {
                detectTapGestures(onDoubleTap = {
                    if (scale > 1f) { scale = 1f; offset = Offset.Zero } else scale = 2.5f
                })
            }
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    do {
                        val event = awaitPointerEvent()
                        // Nur mit zwei Fingern oder im gezoomten Zustand übernehmen – sonst blättert der Pager.
                        if (event.changes.size > 1 || scale > 1f) {
                            scale = (scale * event.calculateZoom()).coerceIn(1f, 5f)
                            offset = if (scale == 1f) Offset.Zero else offset + event.calculatePan()
                            event.changes.forEach { it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            }
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                translationX = offset.x
                translationY = offset.y
            },
        contentAlignment = Alignment.Center,
    ) { content() }
}
