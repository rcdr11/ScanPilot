package de.rea.scanpilot.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.AppContainer
import de.rea.scanpilot.ai.AiMarks
import de.rea.scanpilot.container
import de.rea.scanpilot.data.AiContent
import kotlinx.coroutines.launch

/**
 * Startet KI-Funktionen erst, wenn ein Schlüssel hinterlegt ist und der Nutzer für dieses Dokument zugestimmt hat,
 * dass Text bzw. Seitenbilder das Gerät verlassen.
 */
class AiGate internal constructor(private val c: AppContainer, private val docId: String) {
    internal class Request(val content: AiContent, val action: () -> Unit)

    internal var pending by mutableStateOf<Request?>(null)
    internal var keyMissing by mutableStateOf(false)

    fun run(content: AiContent, action: () -> Unit) {
        when {
            c.settings.apiKey == null -> keyMissing = true
            c.store.get(docId)?.aiConsent?.contains(content) == true -> action()
            else -> pending = Request(content, action)
        }
    }

    internal suspend fun confirm(request: Request) {
        pending = null
        c.repository.grantAiConsent(docId, request.content)
        request.action()
    }
}

@Composable
fun rememberAiGate(docId: String, onSettings: () -> Unit): AiGate {
    val container = LocalContext.current.container
    val gate = remember(docId) { AiGate(container, docId) }
    val scope = rememberCoroutineScope()

    gate.pending?.let { request ->
        AlertDialog(
            onDismissRequest = { gate.pending = null },
            title = { Text("Dieses Dokument verlässt dein Gerät") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    when (request.content) {
                        AiContent.TEXT -> {
                            Text("Der erkannte Text aller Seiten, der Titel und deine Fragen werden über das Internet an Anthropic gesendet, den Anbieter der KI Claude.")
                            Text("Die Bilder der Seiten werden dabei nicht gesendet.")
                        }
                        AiContent.IMAGE -> {
                            Text("Die Bilder der Seiten werden über das Internet an Anthropic gesendet, den Anbieter der KI Claude.")
                            Text("Darauf ist alles zu sehen, was auf der Seite steht, auch Unterschriften, Kontonummern oder Fotos.")
                            Text("Jede Seite kostet etwas über deinen API-Schlüssel.")
                        }
                    }
                    Text(
                        "Wenn du zustimmst, fragt ScanPilot für dieses Dokument " +
                            (if (request.content == AiContent.TEXT) "beim Text" else "bei den Bildern") +
                            " nicht noch einmal, außer du fügst Seiten hinzu.",
                    )
                }
            },
            confirmButton = { TextButton(onClick = { scope.launch { gate.confirm(request) } }) { Text("Senden") } },
            dismissButton = { TextButton(onClick = { gate.pending = null }) { Text("Abbrechen") } },
        )
    }

    if (gate.keyMissing) {
        AlertDialog(
            onDismissRequest = { gate.keyMissing = false },
            title = { Text("Claude-API-Schlüssel benötigt") },
            text = { Text("Diese Funktion nutzt die KI Claude. Hinterlege dafür deinen eigenen API-Schlüssel in den Einstellungen.") },
            confirmButton = { TextButton(onClick = { gate.keyMissing = false; onSettings() }) { Text("Zu den Einstellungen") } },
            dismissButton = { TextButton(onClick = { gate.keyMissing = false }) { Text("Abbrechen") } },
        )
    }
    return gate
}

/** Rückfrage, bevor vorhandener Text überschrieben wird. */
@Composable
fun ReplaceTextDialog(message: String, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Vorhandenen Text ersetzen?") },
        text = { Text(message) },
        confirmButton = { TextButton(onClick = onConfirm) { Text("Ersetzen") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Abbrechen") } },
    )
}

/** Hinterlegt unsichere Stellen gelb. */
object MarkHighlight : VisualTransformation {
    private val style = SpanStyle(background = Color(0xFFFFE082), color = Color.Black)

    override fun filter(text: AnnotatedString) = TransformedText(
        AnnotatedString.Builder(text).apply { AiMarks.ranges(text.text).forEach { addStyle(style, it.first, it.last + 1) } }.toAnnotatedString(),
        OffsetMapping.Identity,
    )
}
