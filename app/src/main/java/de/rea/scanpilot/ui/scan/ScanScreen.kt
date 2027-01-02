package de.rea.scanpilot.ui.scan

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.Surface
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.Camera
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuBook
import androidx.compose.material.icons.filled.AddAPhoto
import androidx.compose.material.icons.filled.AutoFixHigh
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Crop
import androidx.compose.material.icons.filled.CropFree
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.QrCodeScanner
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size as GeoSize
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import de.rea.scanpilot.data.ScanMode
import de.rea.scanpilot.imaging.DocumentDetector
import de.rea.scanpilot.imaging.QrDecoder
import de.rea.scanpilot.imaging.Quad
import de.rea.scanpilot.imaging.Raster
import de.rea.scanpilot.ui.common.BusyOverlay
import de.rea.scanpilot.ui.common.DiscardDialog
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.common.findActivity
import de.rea.scanpilot.ui.common.isLandscape
import java.util.concurrent.Executors
import kotlin.math.min
import kotlinx.coroutines.launch

/** Modi in der Kamera; dieselbe Liste bieten die Einstellungen für den Start der App an. */
internal val cameraModes = listOf(ScanMode.AUTO, ScanMode.DOCUMENT, ScanMode.BOOK, ScanMode.WHITEBOARD, ScanMode.ID_CARD, ScanMode.BUSINESS_CARD)

/** Breite der Bedienspalten neben dem Kamerabild im Querformat. */
private val SIDE_WIDTH = 148.dp

@Composable
fun ScanScreen(
    initialMode: ScanMode,
    targetDocId: String?,
    /** Ordner für ein neues Dokument, wenn der Scan aus einem geöffneten Ordner heraus beginnt. */
    folder: String?,
    startWithGallery: Boolean,
    /** Aus einer anderen App geteilte Bilder; sie ersetzen beim Start die Auswahl aus der Galerie. */
    takeShared: () -> List<Uri>,
    onClose: () -> Unit,
    onDone: (docId: String) -> Unit,
) {
    val vm = appViewModel(key = "scan") { ScanViewModel(it, initialMode, targetDocId, folder) }
    val phase by vm.phase.collectAsState()
    val saving by vm.saving.collectAsState()
    val snackbar = remember { SnackbarHostState() }
    val context = LocalContext.current
    // Beim Umblättern und Zuschneiden berührt lange niemand den Bildschirm; er soll trotzdem nicht ausgehen.
    val screen = LocalView.current
    DisposableEffect(screen) {
        screen.keepScreenOn = true
        onDispose { screen.keepScreenOn = false }
    }
    val pickImages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
        if (uris.isNotEmpty()) vm.addGallery(uris) else if (startWithGallery && vm.shots.value.isEmpty()) onClose()
    }
    var galleryOpened by rememberSaveable { mutableStateOf(false) }
    // Beim reinen Galerie-Import startet die Kamera erst, wenn der Nutzer „Mehr“ wählt.
    var cameraEnabled by rememberSaveable { mutableStateOf(!startWithGallery) }
    LaunchedEffect(Unit) {
        if (startWithGallery && !galleryOpened) {
            galleryOpened = true
            val shared = takeShared()
            if (shared.isNotEmpty()) vm.addGallery(shared)
            else pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
    }
    LaunchedEffect(Unit) {
        vm.events.collect { e ->
            when (e) {
                is ScanEvent.Done -> onDone(e.docId)
                ScanEvent.NothingImported -> if (!cameraEnabled) {
                    Toast.makeText(context, "Bild konnte nicht gelesen werden", Toast.LENGTH_LONG).show()
                    onClose()
                }
                is ScanEvent.Message -> launch { snackbar.showSnackbar(e.text) }
            }
        }
    }
    val shots by vm.shots.collectAsState()
    var confirmClose by remember { mutableStateOf(false) }
    val requestClose = { if (shots.isEmpty()) onClose() else confirmClose = true }
    val openGallery = { pickImages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }

    Box(Modifier.fillMaxSize()) {
        when (phase) {
            ScanPhase.CAMERA -> if (cameraEnabled) {
                CameraPhase(vm, showModes = targetDocId == null, onClose = requestClose, onGallery = openGallery)
            } else {
                Box(Modifier.fillMaxSize().background(Color.Black))
            }
            ScanPhase.REVIEW -> ReviewPhase(
                vm,
                onBack = { if (cameraEnabled) vm.backToCamera() else requestClose() },
                onMore = { cameraEnabled = true; vm.backToCamera() },
                allowMore = vm.shotLimit == 0,
                onGallery = openGallery,
                // Reiner Galerie-Import: ohne Bilder gibt es hier nichts mehr zu tun, die Kamera ist nicht gestartet.
                onEmpty = { if (!cameraEnabled) onClose() },
            )
        }
        SnackbarHost(snackbar, Modifier.align(Alignment.BottomCenter).padding(bottom = if (isLandscape()) 24.dp else 140.dp))
        BusyOverlay(if (saving) "Seiten werden entzerrt und gespeichert …" else null)
    }

    if (confirmClose) {
        DiscardDialog(
            if (shots.size == 1) "Aufnahme verwerfen?" else "${shots.size} Aufnahmen verwerfen?",
            "Sie sind noch nicht gespeichert.",
            onDismiss = { confirmClose = false },
        ) { confirmClose = false; onClose() }
    }
}

// ------------------------------------------------------------------ Kamera

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CameraPhase(vm: ScanViewModel, showModes: Boolean, onClose: () -> Unit, onGallery: () -> Unit) {
    val context = LocalContext.current
    var blocked by remember { mutableStateOf(false) }
    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val askPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        granted = ok
        // Nach mehrfachem Ablehnen fragt Android nicht mehr, dann hilft nur noch der Weg über die Systemeinstellungen.
        val activity = context.findActivity()
        blocked = !ok && activity != null && !ActivityCompat.shouldShowRequestPermissionRationale(activity, Manifest.permission.CAMERA)
    }
    LifecycleResumeEffect(Unit) {
        granted = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        onPauseOrDispose { }
    }
    // Heller Text auf schwarzem Grund: Uhr, Akku und Navigationstasten müssen hier hell sein.
    val view = LocalView.current
    DisposableEffect(Unit) {
        val bars = context.findActivity()?.window?.let { WindowCompat.getInsetsController(it, view) }
        val lightStatus = bars?.isAppearanceLightStatusBars
        val lightNavigation = bars?.isAppearanceLightNavigationBars
        bars?.isAppearanceLightStatusBars = false
        bars?.isAppearanceLightNavigationBars = false
        onDispose {
            lightStatus?.let { bars.isAppearanceLightStatusBars = it }
            lightNavigation?.let { bars.isAppearanceLightNavigationBars = it }
        }
    }
    LaunchedEffect(Unit) { if (!granted) askPermission.launch(Manifest.permission.CAMERA) }
    BackHandler(onBack = onClose)

    val mode by vm.mode.collectAsState()
    val shots by vm.shots.collectAsState()
    val liveQuad by vm.liveQuad.collectAsState()
    val auto by vm.autoCapture.collectAsState()
    val steady by vm.steadyProgress.collectAsState()
    val autoStarted by vm.autoStarted.collectAsState()
    val qrMode by vm.qrMode.collectAsState()
    val qrResult by vm.qrResult.collectAsState()
    var torch by remember { mutableStateOf(false) }
    var frameAspect by remember { mutableFloatStateOf(3f / 4f) }
    var flashAlpha by remember { mutableFloatStateOf(0f) }

    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(context).apply {
            scaleType = PreviewView.ScaleType.FIT_CENTER
            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
        }
    }
    val ratio = remember {
        ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
    }
    val imageCapture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY)
            .setResolutionSelector(ratio)
            .build()
    }
    var camera by remember { mutableStateOf<Camera?>(null) }

    if (granted) {
        DisposableEffect(lifecycleOwner) {
            val executor = Executors.newSingleThreadExecutor()
            val qr = QrDecoder()
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                val provider = providerFuture.get()
                val preview = Preview.Builder().setResolutionSelector(ratio).build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val analysis = ImageAnalysis.Builder()
                    .setResolutionSelector(
                        ResolutionSelector.Builder()
                            .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                            .setResolutionStrategy(
                                ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER),
                            )
                            .build(),
                    )
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { image ->
                    try {
                        // Beim direkten Wechsel zwischen beiden Querlagen startet Android die Ansicht nicht neu.
                        previewView.display?.rotation?.let { if (analysis.targetRotation != it) analysis.targetRotation = it }
                        val plane = image.planes[0]
                        val rotation = image.imageInfo.rotationDegrees
                        frameAspect = if (rotation % 180 == 0) image.width.toFloat() / image.height else image.height.toFloat() / image.width
                        if (vm.qrMode.value) {
                            vm.onFrame(null)
                            qr.decode(plane.buffer, plane.rowStride, image.width, image.height)?.let { vm.onQr(it) }
                        } else {
                            val (y, u, v) = image.planes.map { Raster.Plane(it.buffer, it.rowStride, it.pixelStride) }
                            vm.onFrame(DocumentDetector.detect(Raster.fromCamera(y, u, v, image.width, image.height, rotation, DocumentDetector.WORK)), rotation)
                        }
                    } catch (_: Exception) {
                        vm.onFrame(null)
                    } finally {
                        image.close()
                    }
                }
                runCatching {
                    provider.unbindAll()
                    camera = provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, imageCapture, analysis)
                }
            }, ContextCompat.getMainExecutor(context))
            onDispose {
                runCatching { providerFuture.get().unbindAll() }
                executor.shutdown()
            }
        }
    }

    fun capture() {
        if (vm.capturing) return
        if (vm.shotLimit > 0 && vm.shots.value.size >= vm.shotLimit) return vm.review()
        imageCapture.targetRotation = previewView.display?.rotation ?: Surface.ROTATION_0
        val file = vm.newCaptureFile()
        vm.onCaptureStarted()
        flashAlpha = 0.7f
        imageCapture.takePicture(
            ImageCapture.OutputFileOptions.Builder(file).build(),
            ContextCompat.getMainExecutor(context),
            object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    flashAlpha = 0f
                    vm.onCaptured(file)
                }

                override fun onError(exception: ImageCaptureException) {
                    flashAlpha = 0f
                    vm.onCaptureFailed(exception.message ?: exception.javaClass.simpleName)
                }
            },
        )
    }
    LaunchedEffect(Unit) { vm.autoTrigger.collect { capture() } }

    qrResult?.let { text -> QrResultDialog(text) { vm.qrResult.value = null } }

    val landscape = isLandscape()
    val limit = vm.shotLimit
    val hint = when {
        !granted -> null
        qrMode -> "QR-Code ins Bild halten"
        mode == ScanMode.ID_CARD -> if (shots.isEmpty()) "Vorderseite des Ausweises aufnehmen" else "Jetzt die Rückseite aufnehmen"
        mode == ScanMode.BUSINESS_CARD -> "Visitenkarte im Rahmen ausrichten"
        mode == ScanMode.BOOK -> "Aufgeschlagene Doppelseite aufnehmen"
        auto && !autoStarted -> "Tippe auf das Bild, um automatisch aufzunehmen"
        liveQuad == null -> "Dokument suchen …"
        auto && steady > 0f -> "Ruhig halten …"
        else -> "Dokument erkannt"
    }

    val closeButton = @Composable { IconButton(onClick = onClose) { Icon(Icons.Default.Close, "Schließen", tint = Color.White) } }
    val qrButton = @Composable {
        IconButton(onClick = { vm.toggleQrMode() }) {
            Icon(Icons.Default.QrCodeScanner, if (qrMode) "QR-Modus beenden" else "QR-Code lesen", tint = if (qrMode) Color(0xFFFFC83D) else Color.White)
        }
    }
    val torchButton = @Composable {
        IconButton(onClick = {
            torch = !torch
            camera?.cameraControl?.enableTorch(torch)
        }) { Icon(if (torch) Icons.Default.FlashOn else Icons.Default.FlashOff, "Licht", tint = Color.White) }
    }
    val autoChip = @Composable { modifier: Modifier ->
        FilterChip(
            selected = auto,
            onClick = { vm.autoCapture.value = !auto },
            // Neben dem Kamerabild ist im Querformat nur Platz für die kurze Beschriftung.
            label = { Text((if (landscape) "Auto " else "Auto-Aufnahme ") + if (auto) "an" else "aus", maxLines = 1) },
            colors = FilterChipDefaults.filterChipColors(
                labelColor = Color.White,
                selectedContainerColor = MaterialTheme.colorScheme.primary,
                selectedLabelColor = MaterialTheme.colorScheme.onPrimary,
            ),
            modifier = modifier,
        )
    }
    // Zwischen zwei Analysebildern gleitet der Rahmen, statt zu springen.
    val shownQuad = liveQuad ?: Quad.INSET
    val corners = shownQuad.points.map { animateOffsetAsState(Offset(it.x, it.y), tween(140, easing = LinearEasing), label = "Ecke") }
    val viewfinder = @Composable { modifier: Modifier ->
        Box(
            modifier.pointerInput(Unit) { detectTapGestures { vm.autoStarted.value = true } },
            contentAlignment = Alignment.Center,
        ) {
            if (granted) {
                AndroidView({ previewView }, Modifier.fillMaxSize())
                Canvas(Modifier.fillMaxSize()) {
                    val rect = fitRect(size.width, size.height, frameAspect)
                    if (!qrMode && liveQuad != null) {
                        val pts = corners.map { it.value }.map { Offset(rect.left + it.x * rect.width, rect.top + it.y * rect.height) }
                        val path = Path().apply {
                            moveTo(pts[0].x, pts[0].y)
                            pts.drop(1).forEach { lineTo(it.x, it.y) }
                            close()
                        }
                        val color = Color(0xFF3D7BFF)
                        drawPath(path, color.copy(alpha = 0.18f + 0.25f * steady))
                        drawPath(path, color, style = Stroke(width = 3.dp.toPx()))
                    }
                    if (flashAlpha > 0f) drawRect(Color.White.copy(alpha = flashAlpha))
                }
            } else {
                Column(Modifier.padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(
                        "Zum Scannen braucht ScanPilot die Kamera. Bilder aus der Galerie gehen auch ohne.",
                        color = Color.White,
                        textAlign = TextAlign.Center,
                    )
                    Button(onClick = {
                        if (blocked) {
                            context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
                        } else {
                            askPermission.launch(Manifest.permission.CAMERA)
                        }
                    }) { Text(if (blocked) "In den Einstellungen erlauben" else "Kamera erlauben") }
                }
            }
            if (hint != null) Text(
                hint,
                color = Color.White,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 12.dp)
                    .background(Color.Black.copy(alpha = 0.55f), RoundedCornerShape(16.dp))
                    .padding(horizontal = 14.dp, vertical = 6.dp),
            )
        }
    }
    val modeItems = @Composable {
        cameraModes.forEach { m ->
            val visible = remember { BringIntoViewRequester() }
            LaunchedEffect(m == mode, landscape) { if (m == mode) visible.bringIntoView() }
            Text(
                m.label,
                color = when {
                    m == mode -> Color(0xFFFFC83D)
                    shots.isEmpty() -> Color.White
                    else -> Color.White.copy(alpha = 0.4f) // mit Aufnahmen ist der Modus festgelegt
                },
                fontWeight = if (m == mode) FontWeight.Bold else FontWeight.Normal,
                modifier = Modifier
                    .bringIntoViewRequester(visible)
                    .clip(RoundedCornerShape(16.dp))
                    .clickable(enabled = shots.isEmpty() || m == mode) { vm.mode.value = m }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
    val galleryButton = @Composable {
        IconButton(onClick = onGallery, modifier = Modifier.size(56.dp)) {
            Icon(Icons.Default.PhotoLibrary, "Aus Galerie", tint = Color.White, modifier = Modifier.size(30.dp))
        }
    }
    val shutter = @Composable {
        Box(contentAlignment = Alignment.Center) {
            if (auto && steady > 0f) {
                CircularProgressIndicator(progress = { steady }, modifier = Modifier.size(84.dp), color = Color(0xFFFFC83D), strokeWidth = 4.dp)
            }
            Box(
                Modifier
                    .size(72.dp)
                    .border(4.dp, Color.White, CircleShape)
                    .padding(7.dp)
                    .background(if (granted) Color.White else Color.Gray, CircleShape)
                    .clickable(enabled = granted) { capture() },
            )
        }
    }
    // Feste Höhe, damit der Auslöser nicht springt, sobald die erste Aufnahme da ist.
    val nextButton = @Composable {
        Box(Modifier.height(56.dp), contentAlignment = Alignment.Center) {
            shots.lastOrNull()?.let { last ->
                BadgedBox(badge = { Badge { Text("${shots.size}${if (limit > 0) "/$limit" else ""}") } }) {
                    Button(onClick = { vm.review() }, contentPadding = PaddingValues(start = 8.dp, end = 14.dp)) {
                        Image(
                            last.preview.asImageBitmap(), null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.size(28.dp).clip(RoundedCornerShape(6.dp)),
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Weiter", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }

    if (landscape) {
        // Quer: Bild über die volle Höhe, Modi links und Bedienung rechts daneben.
        Row(
            Modifier
                .fillMaxSize()
                .background(Color.Black)
                .windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)),
        ) {
            Column(Modifier.width(SIDE_WIDTH).fillMaxHeight().padding(start = 4.dp)) {
                closeButton()
                if (showModes) {
                    Column(
                        Modifier.weight(1f).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) { modeItems() }
                }
            }
            viewfinder(Modifier.weight(1f).fillMaxHeight())
            Box(Modifier.width(SIDE_WIDTH).fillMaxHeight()) {
                Column(Modifier.align(Alignment.TopCenter), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row { qrButton(); torchButton() }
                    if (!qrMode) autoChip(Modifier)
                }
                // Feste Höhe, damit der Auslöser beim Fortschrittsring nicht springt.
                Column(
                    Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(Modifier.size(84.dp), contentAlignment = Alignment.Center) { shutter() }
                    galleryButton()
                    nextButton()
                }
            }
        }
    } else {
        Column(
            Modifier
                .fillMaxSize()
                .background(Color.Black),
        ) {
            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                closeButton()
                Spacer(Modifier.weight(1f))
                qrButton()
                torchButton()
                if (!qrMode) autoChip(Modifier.padding(end = 8.dp))
            }
            viewfinder(Modifier.weight(1f).fillMaxWidth())
            if (showModes) {
                Row(
                    Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 8.dp, horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) { modeItems() }
            }
            Row(
                Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 24.dp, vertical = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f)) { galleryButton() }
                shutter()
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) { nextButton() }
            }
        }
    }
}

@Composable
private fun QrResultDialog(text: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val uri = remember(text) { android.net.Uri.parse(text) }
    val openable = uri.scheme?.lowercase() in setOf("http", "https", "mailto", "tel", "geo", "sms")
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("QR-Code erkannt") },
        text = { SelectionContainer { Text(text) } },
        confirmButton = {
            Row {
                if (openable) {
                    TextButton(onClick = {
                        runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, uri)) }
                        onDismiss()
                    }) { Text("Öffnen") }
                }
                TextButton(onClick = {
                    val cm = context.getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                    cm.setPrimaryClip(android.content.ClipData.newPlainText("QR-Code", text))
                    onDismiss()
                }) { Text("Kopieren") }
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Schließen") } },
    )
}

private fun fitRect(w: Float, h: Float, aspect: Float): Rect {
    val viewAspect = w / h
    return if (viewAspect > aspect) {
        val rw = h * aspect
        Rect(Offset((w - rw) / 2f, 0f), GeoSize(rw, h))
    } else {
        val rh = w / aspect
        Rect(Offset(0f, (h - rh) / 2f), GeoSize(w, rh))
    }
}

// ------------------------------------------------------------------ Prüfen & Zuschneiden

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReviewPhase(vm: ScanViewModel, onBack: () -> Unit, onMore: () -> Unit, allowMore: Boolean, onGallery: () -> Unit, onEmpty: () -> Unit) {
    val shots by vm.shots.collectAsState()
    var selected by remember { mutableStateOf(0) }
    if (shots.isEmpty()) return
    val index = selected.coerceIn(0, shots.lastIndex)
    val shot = shots[index]
    BackHandler(onBack = onBack)

    val actions = @Composable {
        IconButton(onClick = { vm.redetect(shot.id) }) { Icon(Icons.Default.AutoFixHigh, "Kanten automatisch erkennen") }
        IconButton(onClick = { vm.setQuad(shot.id, Quad.FULL) }) { Icon(Icons.Default.CropFree, "Ganzes Bild verwenden") }
        IconButton(onClick = { vm.remove(shot.id); if (vm.shots.value.isEmpty()) onEmpty() }) { Icon(Icons.Default.Delete, "Aufnahme verwerfen") }
    }
    val thumbnail = @Composable { i: Int, s: Shot ->
        Image(
            s.preview.asImageBitmap(), "Seite ${i + 1}",
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .width(48.dp)
                .aspectRatio(0.75f)
                .clip(RoundedCornerShape(4.dp))
                .border(if (i == index) 3.dp else 1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(4.dp))
                .clickable { selected = i },
        )
    }

    val splitChip = @Composable { modifier: Modifier ->
        if (vm.mode.value == ScanMode.AUTO && !shot.detecting) {
            FilterChip(
                selected = shot.spread,
                onClick = { vm.setSpread(shot.id, !shot.spread) },
                label = { Text(if (shot.spread) "Doppelseite" else "Einzelseite", maxLines = 1) },
                leadingIcon = { Icon(if (shot.spread) Icons.AutoMirrored.Filled.MenuBook else Icons.Default.Description, null, Modifier.size(18.dp)) },
                modifier = modifier,
            )
        }
    }
    val pageCount = shots.sumOf { if (it.spread) 2 else 1 }

    if (isLandscape()) {
        // Quer: Bild über die volle Höhe, Seitenleiste links und Aktionen rechts daneben.
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Row(Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout))) {
                Column(Modifier.width(SIDE_WIDTH).fillMaxHeight().padding(start = 4.dp)) {
                    IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück zur Kamera") }
                    Text(
                        "Zuschneiden ${index + 1}/${shots.size}",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                    )
                    if (shots.size > 1) {
                        LazyColumn(
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier = Modifier.weight(1f),
                        ) { itemsIndexed(shots, key = { _, s -> s.id }) { i, s -> thumbnail(i, s) } }
                    }
                }
                CropEditor(
                    bitmap = shot.preview,
                    quad = shot.quad,
                    onChange = { vm.setQuad(shot.id, it) },
                    modifier = Modifier.weight(1f).fillMaxHeight().padding(12.dp),
                )
                Column(Modifier.width(SIDE_WIDTH).fillMaxHeight().padding(bottom = 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row { actions() }
                    if (shot.detecting) LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = 8.dp))
                    Text(
                        "Ziehe die Ecken auf die Kanten des Dokuments.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                    splitChip(Modifier.padding(horizontal = 8.dp))
                    Spacer(Modifier.weight(1f))
                    if (allowMore) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(onClick = onMore, contentPadding = PaddingValues(horizontal = 12.dp)) {
                                Icon(Icons.Default.AddAPhoto, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Mehr", maxLines = 1)
                            }
                            IconButton(onClick = onGallery) { Icon(Icons.Default.PhotoLibrary, "Aus Galerie hinzufügen") }
                        }
                    }
                    Button(onClick = { vm.save() }, contentPadding = PaddingValues(horizontal = 16.dp)) {
                        Icon(Icons.Default.Crop, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("Speichern", maxLines = 1)
                    }
                }
            }
        }
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück zur Kamera") } },
                title = { Text("Zuschneiden ${index + 1}/${shots.size}") },
                actions = { actions() },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(12.dp)) {
                    if (shots.size > 1) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(bottom = 12.dp)) {
                            itemsIndexed(shots, key = { _, s -> s.id }) { i, s ->
                                thumbnail(i, s)
                            }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (allowMore) {
                            OutlinedButton(onClick = onMore) {
                                Icon(Icons.Default.AddAPhoto, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text("Mehr")
                            }
                            IconButton(onClick = onGallery) { Icon(Icons.Default.PhotoLibrary, "Aus Galerie hinzufügen") }
                        }
                        Spacer(Modifier.weight(1f))
                        Button(onClick = { vm.save() }) {
                            Icon(Icons.Default.Crop, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            // Aus Buch und Ausweis entstehen mehr oder weniger Seiten als Aufnahmen.
                            Text(if (pageCount == 1 || vm.mode.value == ScanMode.BOOK || vm.mode.value == ScanMode.ID_CARD) "Speichern" else "$pageCount Seiten speichern")
                        }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (shot.detecting) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(
                "Ziehe die Ecken auf die Kanten des Dokuments.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            splitChip(Modifier.padding(horizontal = 16.dp))
            CropEditor(
                bitmap = shot.preview,
                quad = shot.quad,
                onChange = { vm.setQuad(shot.id, it) },
                modifier = Modifier.fillMaxSize().padding(16.dp),
            )
            Spacer(Modifier.height(1.dp))
        }
    }
}
