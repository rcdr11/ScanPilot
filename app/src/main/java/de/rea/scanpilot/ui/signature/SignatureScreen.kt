package de.rea.scanpilot.ui.signature

import de.rea.scanpilot.ui.common.isLandscape
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import android.graphics.Bitmap
import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.container
import kotlin.math.max
import kotlin.math.min

private const val INK = 0xFF0D2A8A.toInt()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SignatureScreen(onBack: () -> Unit) {
    val signatures = LocalContext.current.container.signatures
    val version by signatures.version.collectAsState()
    val existing = remember(version) { signatures.load()?.asImageBitmap() }
    val strokes = remember { mutableStateListOf<List<Offset>>() }
    val current = remember { mutableStateListOf<Offset>() }
    var padSize by remember { mutableStateOf(IntSize.Zero) }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Unterschrift") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(if (existing == null) "Unterschreibe im Feld" else "Neue Unterschrift zeichnen", style = MaterialTheme.typography.titleSmall)
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .height(if (isLandscape()) 160.dp else 220.dp)
                    .background(Color.White, RoundedCornerShape(12.dp))
                    .border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(12.dp))
                    .onSizeChanged { size ->
                        // Beim Drehen verkleinern, was sonst über den Rand des Feldes hinausragt.
                        val k = if (padSize.width == 0) 1f else min(size.width.toFloat() / padSize.width, size.height.toFloat() / padSize.height)
                        if (k < 1f) strokes.indices.forEach { i -> strokes[i] = strokes[i].map { it * k } }
                        padSize = size
                    }
                    .pointerInput(Unit) {
                        detectDragGestures(
                            onDragStart = { current.clear(); current.add(it) },
                            onDrag = { change, _ -> current.add(change.position) },
                            onDragEnd = { strokes.add(current.toList()); current.clear() },
                        )
                    },
            ) {
                (strokes + listOf(current.toList())).forEach { pts ->
                    if (pts.size < 2) return@forEach
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        pts.drop(1).forEach { lineTo(it.x, it.y) }
                    }
                    drawPath(path, Color(INK), style = Stroke(width = 6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                OutlinedButton(onClick = { strokes.clear() }, enabled = strokes.isNotEmpty()) { Text("Leeren") }
                Button(
                    onClick = {
                        render(strokes, padSize)?.let { signatures.save(it) }
                        strokes.clear()
                        onBack()
                    },
                    enabled = strokes.isNotEmpty(),
                ) { Text("Speichern") }
            }
            if (existing != null) {
                Text("Gespeicherte Unterschrift", style = MaterialTheme.typography.titleSmall)
                Box(
                    Modifier.fillMaxWidth().height(100.dp).background(Color.White, RoundedCornerShape(12.dp)).padding(8.dp),
                ) { Image(existing, null, Modifier.fillMaxSize()) }
                OutlinedButton(onClick = { signatures.delete() }) { Text("Unterschrift löschen") }
            }
            Text(
                "Die Unterschrift wird nur auf diesem Gerät gespeichert und kann im Editor per Tippen auf jeder Seite platziert werden.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Zeichnet die Striche in doppelter Auflösung auf transparentem Grund und schneidet auf den Inhalt zu. */
private fun render(strokes: List<List<Offset>>, size: IntSize): Bitmap? {
    val all = strokes.flatten()
    if (all.isEmpty() || size.width == 0) return null
    val pad = 12f
    val minX = max(0f, all.minOf { it.x } - pad)
    val minY = max(0f, all.minOf { it.y } - pad)
    val maxX = min(size.width.toFloat(), all.maxOf { it.x } + pad)
    val maxY = min(size.height.toFloat(), all.maxOf { it.y } + pad)
    val scale = 2f
    val w = ((maxX - minX) * scale).toInt().coerceAtLeast(1)
    val h = ((maxY - minY) * scale).toInt().coerceAtLeast(1)
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = android.graphics.Canvas(bmp)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = INK
        style = Paint.Style.STROKE
        strokeWidth = 6f * scale
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    strokes.filter { it.size >= 2 }.forEach { pts ->
        val path = android.graphics.Path()
        pts.forEachIndexed { i, p ->
            val x = (p.x - minX) * scale
            val y = (p.y - minY) * scale
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        canvas.drawPath(path, paint)
    }
    return bmp
}
