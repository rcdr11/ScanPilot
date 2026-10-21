package de.rea.scanpilot.ui.scan

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.imaging.Pt
import de.rea.scanpilot.imaging.Quad
import kotlin.math.min

/**
 * Bild mit vier verschiebbaren Ecken und vier Kantengriffen (verschieben eine ganze Seite);
 * außerhalb des Vierecks wird abgedunkelt.
 */
@Composable
fun CropEditor(bitmap: Bitmap, quad: Quad, onChange: (Quad) -> Unit, modifier: Modifier = Modifier) {
    val image: ImageBitmap = remember(bitmap) { bitmap.asImageBitmap() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    val current by rememberUpdatedState(quad)
    val change by rememberUpdatedState(onChange)
    var active by remember { mutableIntStateOf(-1) }
    var last by remember { mutableStateOf(Offset.Zero) }
    val touchRadius = with(LocalDensity.current) { 40.dp.toPx() }
    val handleRadius = with(LocalDensity.current) { 11.dp.toPx() }
    val primary = MaterialTheme.colorScheme.primary

    val rect = remember(bitmap, size) {
        if (size.width == 0) Rect.Zero else {
            val s = min(size.width.toFloat() / bitmap.width, size.height.toFloat() / bitmap.height)
            val w = bitmap.width * s
            val h = bitmap.height * s
            Rect(Offset((size.width - w) / 2f, (size.height - h) / 2f), Size(w, h))
        }
    }

    Box(modifier.onSizeChanged { size = it }) {
        Image(image, contentDescription = null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize())
        Canvas(
            Modifier
                .fillMaxSize()
                .pointerInput(rect) {
                    detectDragGestures(
                        onDragStart = { pos ->
                            // 0..3 = Ecken, 4..7 = Kantenmitten (oben, rechts, unten, links)
                            val handles = handlePoints(current).map { toScreen(it, rect) }
                            active = handles.indices.minByOrNull { (handles[it] - pos).getDistance() }
                                ?.takeIf { (handles[it] - pos).getDistance() < touchRadius } ?: -1
                            last = pos
                        },
                        onDrag = { event, _ ->
                            if (active >= 0) {
                                event.consume()
                                val p = event.position
                                if (active < 4) {
                                    val n = Pt(
                                        ((p.x - rect.left) / rect.width).coerceIn(0f, 1f),
                                        ((p.y - rect.top) / rect.height).coerceIn(0f, 1f),
                                    )
                                    change(current.with(active, n))
                                } else {
                                    val dx = (p.x - last.x) / rect.width
                                    val dy = (p.y - last.y) / rect.height
                                    val a = active - 4
                                    val b = (a + 1) % 4
                                    fun moved(q: Pt) = Pt((q.x + dx).coerceIn(0f, 1f), (q.y + dy).coerceIn(0f, 1f))
                                    change(current.with(a, moved(current.points[a])).with(b, moved(current.points[b])))
                                }
                                last = p
                            }
                        },
                        onDragEnd = { active = -1 },
                        onDragCancel = { active = -1 },
                    )
                },
        ) {
            if (rect.width <= 0f) return@Canvas
            val pts = quad.points.map { toScreen(it, rect) }
            drawShade(rect, pts)
            val outline = Path().apply {
                moveTo(pts[0].x, pts[0].y)
                pts.drop(1).forEach { lineTo(it.x, it.y) }
                close()
            }
            drawPath(outline, primary, style = Stroke(width = 2.dp.toPx()))
            pts.forEachIndexed { i, p ->
                drawCircle(Color.White, handleRadius * if (i == active) 1.4f else 1f, p)
                drawCircle(primary, handleRadius * if (i == active) 1.4f else 1f, p, style = Stroke(width = 3.dp.toPx()))
            }
            // Kantengriffe als kleine Balken
            handlePoints(quad).drop(4).forEachIndexed { k, m ->
                val c = toScreen(m, rect)
                val a = pts[k]
                val b = pts[(k + 1) % 4]
                val horizontal = kotlin.math.abs(b.x - a.x) > kotlin.math.abs(b.y - a.y)
                val size = if (horizontal) Size(handleRadius * 2.6f, handleRadius * 1.1f) else Size(handleRadius * 1.1f, handleRadius * 2.6f)
                val scale = if (k + 4 == active) 1.3f else 1f
                val s = Size(size.width * scale, size.height * scale)
                val tl = Offset(c.x - s.width / 2, c.y - s.height / 2)
                drawRoundRect(Color.White, tl, s, androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()))
                drawRoundRect(primary, tl, s, androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()), style = Stroke(width = 2.5.dp.toPx()))
            }
        }
    }
}

private fun handlePoints(q: Quad): List<Pt> {
    val c = q.points
    return c + (0..3).map { i -> Pt((c[i].x + c[(i + 1) % 4].x) / 2f, (c[i].y + c[(i + 1) % 4].y) / 2f) }
}

private fun toScreen(p: Pt, rect: Rect) = Offset(rect.left + p.x * rect.width, rect.top + p.y * rect.height)

private fun DrawScope.drawShade(rect: Rect, pts: List<Offset>) {
    val shade = Path().apply {
        fillType = PathFillType.EvenOdd
        addRect(rect)
        moveTo(pts[0].x, pts[0].y)
        pts.drop(1).forEach { lineTo(it.x, it.y) }
        close()
    }
    drawPath(shade, Color.Black.copy(alpha = 0.45f))
}
