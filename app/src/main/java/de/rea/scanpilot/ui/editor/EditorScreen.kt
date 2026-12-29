package de.rea.scanpilot.ui.editor

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.container
import de.rea.scanpilot.ui.common.DiscardDialog
import de.rea.scanpilot.ui.common.InputDialog
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.common.isLandscape
import kotlin.math.min
import kotlin.math.roundToInt

private val penColors = listOf(Color(0xFF111111), Color(0xFF1A3DD6), Color(0xFFD32F2F), Color(0xFF2E7D32))
private val markerColors = listOf(Color(0xFFFFEB3B), Color(0xFF76FF03), Color(0xFFFF4081), Color(0xFF40C4FF))

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun EditorScreen(
    docId: String,
    pageId: String,
    startWithSignature: Boolean,
    onDone: () -> Unit,
    onCreateSignature: () -> Unit,
) {
    val vm = appViewModel(key = "editor-$pageId") { EditorViewModel(it, docId, pageId) }
    val image by vm.image.collectAsState()
    val signature by vm.signature.collectAsState()
    val marks by vm.marks.collectAsState()
    val saving by vm.saving.collectAsState()
    val sigVersion by LocalContext.current.container.signatures.version.collectAsState()
    LaunchedEffect(sigVersion) { vm.reloadSignature() }

    var tool by remember { mutableStateOf(if (startWithSignature) Tool.SIGNATURE else Tool.PEN) }
    var colorIndex by remember { mutableStateOf(0) }
    var sizeFactor by remember { mutableFloatStateOf(1f) }
    var pendingText by remember { mutableStateOf<Offset?>(null) }
    var pendingLine by remember { mutableStateOf<TextLine?>(null) }
    var eraserColor by remember { mutableStateOf(Color.White) }
    val lines by vm.lines.collectAsState()
    var confirmClear by remember { mutableStateOf(false) }
    val current = remember { mutableStateListOf<Offset>() }
    var boxSize by remember { mutableStateOf(IntSize.Zero) }

    val bmp = image
    val imageRect: Rect = remember(bmp, boxSize) {
        if (bmp == null || boxSize.width == 0) Rect.Zero
        else {
            val s = min(boxSize.width.toFloat() / bmp.width, boxSize.height.toFloat() / bmp.height)
            val w = bmp.width * s
            val h = bmp.height * s
            Rect(Offset((boxSize.width - w) / 2f, (boxSize.height - h) / 2f), Size(w, h))
        }
    }
    fun norm(p: Offset) = Offset(
        ((p.x - imageRect.left) / imageRect.width).coerceIn(0f, 1f),
        ((p.y - imageRect.top) / imageRect.height).coerceIn(0f, 1f),
    )
    fun strokeColor(): Color = when (tool) {
        Tool.MARKER -> markerColors[colorIndex % markerColors.size].copy(alpha = 0.4f)
        Tool.ERASER -> eraserColor
        else -> penColors[colorIndex % penColors.size]
    }
    fun strokeWidth(): Float = sizeFactor * when (tool) {
        Tool.MARKER -> 0.025f
        Tool.ERASER -> 0.03f
        else -> 0.004f
    }

    val landscape = isLandscape()
    var confirmDiscard by remember { mutableStateOf(false) }
    val close = { if (marks.isEmpty()) onDone() else confirmDiscard = true }
    BackHandler(enabled = marks.isNotEmpty()) { if (!saving) confirmDiscard = true }
    val toolPanel = @Composable {
        val chips = @Composable {
            Tool.entries.forEach { t ->
                val visible = remember { BringIntoViewRequester() }
                LaunchedEffect(tool == t, landscape) { if (tool == t) visible.bringIntoView() }
                FilterChip(
                    selected = tool == t,
                    onClick = { tool = t; colorIndex = 0 },
                    label = { Text(t.label) },
                    modifier = Modifier.bringIntoViewRequester(visible),
                )
            }
        }
        if (landscape) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
        } else {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) { chips() }
        }
        val sizeControl: @Composable RowScope.() -> Unit = {
            if (tool == Tool.REPLACE) {
                // keine Größe nötig – der neue Text übernimmt Größe und Farbe der Zeile
            } else if (tool == Tool.SIGNATURE && signature == null) {
                Button(onClick = onCreateSignature) { Text("Unterschrift erstellen") }
            } else {
                Text("Größe", Modifier.padding(horizontal = 8.dp), style = MaterialTheme.typography.labelMedium)
                Slider(value = sizeFactor, onValueChange = { sizeFactor = it }, valueRange = 0.4f..3f, modifier = Modifier.weight(1f))
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            val palette = when (tool) {
                Tool.MARKER -> markerColors
                Tool.PEN, Tool.TEXT -> penColors
                else -> emptyList()
            }
            palette.forEachIndexed { i, c ->
                Box(
                    Modifier
                        .padding(4.dp)
                        .size(28.dp)
                        .background(c, CircleShape)
                        .border(if (i == colorIndex) 3.dp else 1.dp, MaterialTheme.colorScheme.outline, CircleShape)
                        .clickable { colorIndex = i },
                )
            }
            if (!landscape) sizeControl()
        }
        // Quer ist die Spalte schmal, dort bekommt der Regler eine eigene Zeile.
        if (landscape) Row(verticalAlignment = Alignment.CenterVertically) { sizeControl() }
        Text(
            when (tool) {
                Tool.PEN -> "Mit dem Finger zeichnen oder unterstreichen"
                Tool.MARKER -> "Textstellen farbig hervorheben"
                Tool.ERASER -> "Flecken, Notizen oder Störungen wegwischen – in der Papierfarbe der Stelle"
                Tool.REPLACE -> if (lines.isEmpty()) "Für diese Seite liegt noch kein erkannter Text vor" else "Tippe auf eine Textzeile, um sie zu ändern"
                Tool.TEXT -> "Tippe an die Stelle, an der Text eingefügt werden soll (z. B. Formular ausfüllen)"
                Tool.SIGNATURE -> if (signature == null) "Lege zuerst deine Unterschrift an" else "Tippe an die Stelle, an der unterschrieben werden soll"
            },
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp),
        )
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = { close() }, enabled = !saving) { Icon(Icons.Default.Close, "Verwerfen") } },
                title = { Text("Bearbeiten") },
                actions = {
                    IconButton(onClick = { vm.undo() }, enabled = marks.isNotEmpty()) { Icon(Icons.AutoMirrored.Filled.Undo, "Rückgängig") }
                    if (vm.hasExistingOverlay) {
                        IconButton(onClick = { confirmClear = true }) { Icon(Icons.Default.LayersClear, "Alle Anmerkungen entfernen") }
                    }
                    IconButton(onClick = { vm.save(onDone) }, enabled = !saving) { Icon(Icons.Default.Check, "Speichern") }
                },
            )
        },
        bottomBar = {
            if (!landscape) {
                Surface(tonalElevation = 3.dp) {
                    Column(Modifier.navigationBarsPadding().padding(8.dp)) { toolPanel() }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (saving) LinearProgressIndicator(Modifier.fillMaxWidth())
            Row(Modifier.fillMaxSize()) {
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .padding(12.dp)
                        .onSizeChanged { boxSize = it },
                ) {
                    if (bmp != null) {
                        val imageBitmap = remember(bmp) { bmp.asImageBitmap() }
                        val sigBitmap = remember(signature) { signature?.asImageBitmap() }
                        Image(imageBitmap, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                        Canvas(
                            Modifier
                                .fillMaxSize()
                                .pointerInput(tool, imageRect, lines) {
                                    when (tool) {
                                        Tool.PEN, Tool.MARKER, Tool.ERASER -> detectDragGestures(
                                            onDragStart = {
                                                val p = norm(it)
                                                // Magic eraser: Farbe des Papiers an der Startstelle übernehmen
                                                if (tool == Tool.ERASER) eraserColor = vm.paperColor(p.x, p.y, p.x, p.y)
                                                current.clear()
                                                current.add(p)
                                            },
                                            onDrag = { change, _ -> current.add(norm(change.position)) },
                                            onDragEnd = {
                                                vm.add(Mark.Stroke(current.toList(), strokeColor(), strokeWidth(), tool))
                                                current.clear()
                                            },
                                            onDragCancel = { current.clear() },
                                        )
                                        Tool.TEXT -> detectTapGestures { pendingText = norm(it) }
                                        Tool.REPLACE -> detectTapGestures { pos ->
                                            val p = norm(pos)
                                            pendingLine = lines.firstOrNull { it.contains(p, 0f) } ?: lines.firstOrNull { it.contains(p, 0.01f) }
                                        }
                                        Tool.SIGNATURE -> detectTapGestures {
                                            if (signature != null) vm.add(Mark.Signature(norm(it), 0.3f * sizeFactor))
                                        }
                                    }
                                },
                        ) {
                            if (tool == Tool.REPLACE) {
                                val replaced = marks.filterIsInstance<Mark.Replace>().map { it.line.index }.toSet()
                                lines.filter { it.index !in replaced }.forEach { l ->
                                    drawRect(
                                        Color(0xFF1E5EFF),
                                        topLeft = Offset(imageRect.left + l.left * imageRect.width, imageRect.top + l.top * imageRect.height),
                                        size = androidx.compose.ui.geometry.Size((l.right - l.left) * imageRect.width, (l.bottom - l.top) * imageRect.height),
                                        style = Stroke(width = 1.5.dp.toPx()),
                                    )
                                }
                            }
                            marks.forEach { drawMark(it, imageRect, sigBitmap) }
                            if (current.isNotEmpty()) drawMark(Mark.Stroke(current.toList(), strokeColor(), strokeWidth(), tool), imageRect, null)
                        }
                    }
                }
                // Quer neben der Seite, darunter bliebe zum Zeichnen kaum Platz.
                if (landscape) {
                    Surface(tonalElevation = 3.dp, modifier = Modifier.width(300.dp).fillMaxHeight()) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(8.dp)) { toolPanel() }
                    }
                }
            }
        }
    }

    pendingLine?.let { line ->
        val initial = marks.filterIsInstance<Mark.Replace>().lastOrNull { it.line.index == line.index }?.text ?: line.text
        // Alter Text ist komplett markiert: Tippen ersetzt ihn, Pfeiltasten erlauben gezielte Korrekturen.
        var field by remember(line) { mutableStateOf(TextFieldValue(initial, TextRange(0, initial.length))) }
        val focus = remember { FocusRequester() }
        LaunchedEffect(line) { focus.requestFocus() }
        val text = field.text
        InputDialog(
            onDismissRequest = { pendingLine = null },
            title = { Text("Text ändern") },
            text = {
                OutlinedTextField(
                    value = field,
                    onValueChange = { field = it },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().focusRequester(focus),
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    if (text != line.text) {
                        vm.add(Mark.Replace(line, text, vm.paperColor(line.left, line.top, line.right, line.bottom), vm.inkColor(line)))
                    }
                    pendingLine = null
                }) { Text("Übernehmen") }
            },
            dismissButton = { TextButton(onClick = { pendingLine = null }) { Text("Abbrechen") } },
        )
    }

    pendingText?.let { pos ->
        var text by remember { mutableStateOf("") }
        InputDialog(
            onDismissRequest = { pendingText = null },
            title = { Text("Text einfügen") },
            text = { OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth(), placeholder = { Text("z. B. Name, Datum, Ort") }) },
            confirmButton = {
                TextButton(onClick = {
                    if (text.isNotBlank()) vm.add(Mark.Label(pos, text, penColors[colorIndex % penColors.size], 0.03f * sizeFactor))
                    pendingText = null
                }) { Text("Einfügen") }
            },
            dismissButton = { TextButton(onClick = { pendingText = null }) { Text("Abbrechen") } },
        )
    }

    if (confirmDiscard) {
        DiscardDialog("Änderungen verwerfen?", "Was du auf dieser Seite eingefügt hast, ist noch nicht gespeichert.", onDismiss = { confirmDiscard = false }) {
            confirmDiscard = false
            onDone()
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Anmerkungen entfernen?") },
            text = { Text("Alle bisher gespeicherten Zeichnungen, Texte und Unterschriften dieser Seite werden entfernt.") },
            confirmButton = { TextButton(onClick = { confirmClear = false; vm.clearAll(onDone) }) { Text("Entfernen") } },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Abbrechen") } },
        )
    }
}

private fun DrawScope.drawMark(mark: Mark, rect: Rect, signature: ImageBitmap?) {
    if (rect.width <= 0f) return
    fun map(p: Offset) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)
    when (mark) {
        is Mark.Stroke -> {
            val path = Path()
            mark.points.forEachIndexed { i, p ->
                val m = map(p)
                if (i == 0) path.moveTo(m.x, m.y) else path.lineTo(m.x, m.y)
            }
            if (mark.points.size == 1) map(mark.points[0]).let { path.lineTo(it.x + 0.1f, it.y) }
            drawPath(
                path, mark.color,
                style = Stroke(
                    width = mark.width * rect.width,
                    cap = if (mark.tool == Tool.MARKER) StrokeCap.Square else StrokeCap.Round,
                    join = StrokeJoin.Round,
                ),
            )
        }
        is Mark.Label -> {
            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                color = mark.color.toArgb()
                textSize = mark.size * rect.width
            }
            val origin = map(mark.position)
            mark.text.lines().forEachIndexed { i, line ->
                drawContext.canvas.nativeCanvas.drawText(line, origin.x, origin.y + i * paint.textSize * 1.2f, paint)
            }
        }
        is Mark.Replace -> {
            val canvas = drawContext.canvas.nativeCanvas
            canvas.save()
            canvas.translate(rect.left, rect.top)
            EditorViewModel.drawReplacement(canvas, mark, rect.width, rect.height)
            canvas.restore()
        }
        is Mark.Signature -> if (signature != null) {
            val w = mark.width * rect.width
            val h = w * signature.height / signature.width
            val c = map(mark.center)
            drawImage(
                signature,
                dstOffset = IntOffset((c.x - w / 2).roundToInt(), (c.y - h / 2).roundToInt()),
                dstSize = IntSize(w.roundToInt(), h.roundToInt()),
            )
        }
    }
}
