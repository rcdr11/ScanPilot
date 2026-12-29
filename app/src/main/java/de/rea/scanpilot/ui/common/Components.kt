package de.rea.scanpilot.ui.common

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.Configuration
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AlertDialogDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewmodel.compose.viewModel
import coil.compose.AsyncImage
import coil.request.ImageRequest
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.container
import java.io.File

/** ViewModel mit Zugriff auf den App-Container, ohne DI-Framework. */
@Composable
inline fun <reified VM : ViewModel> appViewModel(key: String? = null, crossinline create: (AppContainer) -> VM): VM {
    val container = LocalContext.current.container
    return viewModel(key = key) { create(container) }
}

fun Context.findActivity(): Activity? {
    var c: Context? = this
    while (c is ContextWrapper) {
        if (c is Activity) return c
        c = c.baseContext
    }
    return null
}

/** Seitenbild; [version] erzwingt Neuladen nach Bearbeitung. */
@Composable
fun PageImage(file: File, version: Long, modifier: Modifier = Modifier, contentScale: ContentScale = ContentScale.Fit) {
    val context = LocalContext.current
    AsyncImage(
        model = remember(file, version) {
            ImageRequest.Builder(context).data(file).memoryCacheKey("${file.path}@$version").crossfade(true).build()
        },
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier,
    )
}

@Composable
fun isLandscape() = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE

/** Hält Inhalte im Querformat von der Kameraaussparung fern; das Scaffold kennt nur die Systemleisten. */
@Composable
fun CutoutSafe(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .windowInsetsPadding(WindowInsets.displayCutout.only(WindowInsetsSides.Horizontal)),
    ) { content() }
}

/** Rückfrage, bevor nicht gespeicherte Arbeit verloren geht. */
@Composable
fun DiscardDialog(title: String, message: String, onDismiss: () -> Unit, onDiscard: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onDiscard) { Text("Verwerfen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Sperrt die Ansicht während einer Arbeit: Tippen und „Zurück“ würden sie sonst abbrechen oder stören. */
@Composable
fun BusyOverlay(message: String?) {
    if (message == null) return
    BackHandler {}
    Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope { while (true) awaitPointerEvent().changes.forEach { it.consume() } }
            }
            .background(Color.Black.copy(alpha = 0.35f)),
        contentAlignment = Alignment.Center,
    ) {
        Card {
            Column(
                Modifier.padding(horizontal = 32.dp, vertical = 24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                CircularProgressIndicator()
                Text(message, style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/**
 * Dialog mit Textfeld. Er bleibt vollständig über der Tastatur. Quer ist dort so wenig Platz, dass beim Tippen
 * der Titel entfällt und die Knöpfe neben das Feld rücken; das Feld selbst behält dabei seinen Platz und den Fokus.
 */
@Composable
fun InputDialog(
    onDismissRequest: () -> Unit,
    title: @Composable () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: @Composable () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(decorFitsSystemWindows = false),
    ) {
        // Bildschirmfüllendes Fenster, sonst kommt die Tastaturhöhe nicht richtig an. Mit freier Breite würde Compose die
        // Fenstergröße selbst festlegen, deshalb bleibt oben die Standardbreite gesetzt. Ein Tippen neben den Dialog
        // schließt ihn so nicht: Das Eingetippte wäre weg.
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT)
            window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
        }
        BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 8.dp), contentAlignment = Alignment.Center) {
            // Über der Tastatur bleiben quer nur gut 100 dp.
            val compact = maxHeight < 260.dp
            Surface(Modifier.widthIn(max = 560.dp), shape = AlertDialogDefaults.shape, color = AlertDialogDefaults.containerColor) {
                Column(Modifier.padding(if (compact) 12.dp else 24.dp)) {
                    if (!compact) {
                        ProvideTextStyle(MaterialTheme.typography.headlineSmall) { title() }
                        Spacer(Modifier.height(16.dp))
                    }
                    Row(Modifier.weight(1f, fill = false), verticalAlignment = Alignment.CenterVertically) {
                        Box(Modifier.weight(1f)) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium) { text() }
                        }
                        if (compact) {
                            Column(Modifier.padding(start = 8.dp).verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.End) {
                                confirmButton()
                                dismissButton()
                            }
                        }
                    }
                    if (!compact) {
                        Spacer(Modifier.height(16.dp))
                        Row(Modifier.align(Alignment.End)) {
                            dismissButton()
                            confirmButton()
                        }
                    }
                }
            }
        }
    }
}

/** Menü, das zwischen Status- und Navigationsleiste bleibt; sonst liegen die letzten Einträge unerreichbar darunter. */
@Composable
fun ScreenMenu(expanded: Boolean, onDismissRequest: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val bars = WindowInsets.systemBars.asPaddingValues()
    val room = LocalConfiguration.current.screenHeightDp.dp - bars.calculateTopPadding() - bars.calculateBottomPadding() - 64.dp
    DropdownMenu(expanded, onDismissRequest, Modifier.heightIn(max = room), content = content)
}
