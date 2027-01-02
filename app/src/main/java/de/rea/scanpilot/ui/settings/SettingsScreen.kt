package de.rea.scanpilot.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Draw
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ListItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.ai.ClaudeClient
import de.rea.scanpilot.container
import de.rea.scanpilot.imaging.ScanFilter
import de.rea.scanpilot.pdf.CompressionLevel
import de.rea.scanpilot.pdf.PageSize
import de.rea.scanpilot.ui.scan.cameraModes
import kotlin.math.roundToInt

/** [showAi]: gleich beim API-Schlüssel beginnen, wenn eine KI-Funktion hierher geschickt hat. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(showAi: Boolean, onBack: () -> Unit, onSignature: () -> Unit) {
    val settings = LocalContext.current.container.settings
    val state by settings.state.collectAsState()
    var keyInput by remember { mutableStateOf("") }
    val scroll = rememberScrollState()
    var aiTop by remember { mutableStateOf<Int?>(null) }
    var jumped by rememberSaveable { mutableStateOf(!showAi) }
    LaunchedEffect(aiTop) {
        val top = aiTop
        if (!jumped && top != null) {
            jumped = true
            scroll.scrollTo(top)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("Einstellungen") },
            )
        },
    ) { padding ->
        Column(Modifier.padding(padding).consumeWindowInsets(padding).imePadding().fillMaxSize().verticalScroll(scroll).padding(bottom = 32.dp)) {
            Section("Beim Öffnen der App")
            ListItem(
                headlineContent = { Text("Direkt scannen") },
                supportingContent = { Text("Öffnet sofort die Kamera, sobald du einmal gescannt und die Kamera erlaubt hast") },
                trailingContent = { Switch(checked = state.startWithScan, onCheckedChange = { v -> settings.update { it.copy(startWithScan = v) } }) },
            )
            if (state.startWithScan) {
                Text("Scan-Modus beim Öffnen", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
                cameraModes.forEach { m ->
                    Choice(m.label, state.startMode == m) { settings.update { it.copy(startMode = m) } }
                }
            }
            HorizontalDivider()

            Section("Scannen")
            Text("Standardfilter für neue Dokumente", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
            ScanFilter.entries.forEach { f ->
                Choice(f.label, state.defaultFilter == f) { settings.update { it.copy(defaultFilter = f) } }
            }
            ListItem(
                headlineContent = { Text("Wölbungen glätten") },
                supportingContent = { Text("Rechnet geknickte Blätter und Buchseiten beim Speichern gerade") },
                trailingContent = { Switch(checked = state.unbend, onCheckedChange = { v -> settings.update { it.copy(unbend = v) } }) },
            )
            ListItem(
                headlineContent = { Text("Finger entfernen") },
                supportingContent = { Text("Übermalt Finger am Blattrand mit der Papierfarbe. Verdeckter Text bleibt verloren.") },
                trailingContent = { Switch(checked = state.removeFingers, onCheckedChange = { v -> settings.update { it.copy(removeFingers = v) } }) },
            )
            ListItem(
                headlineContent = { Text("Text automatisch erkennen") },
                supportingContent = { Text("Macht jeden Scan sofort durchsuchbar (läuft auf dem Gerät)") },
                trailingContent = { Switch(checked = state.autoOcr, onCheckedChange = { v -> settings.update { it.copy(autoOcr = v) } }) },
            )
            HorizontalDivider()

            Section("PDF")
            Text("Seitenformat", Modifier.padding(horizontal = 16.dp), style = MaterialTheme.typography.bodyMedium)
            PageSize.entries.forEach { s -> Choice(s.label, state.pageSize == s) { settings.update { it.copy(pageSize = s) } } }
            Text("Standard-Dateigröße", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), style = MaterialTheme.typography.bodyMedium)
            CompressionLevel.entries.forEach { l -> Choice(l.label, state.compression == l) { settings.update { it.copy(compression = l) } } }
            HorizontalDivider()

            Section("Ausfüllen & Unterschreiben")
            ListItem(
                modifier = Modifier.clickable(onClick = onSignature),
                leadingContent = { Icon(Icons.Default.Draw, null) },
                headlineContent = { Text("Unterschrift verwalten") },
                supportingContent = { Text("Unterschrift zeichnen, ersetzen oder löschen") },
            )
            HorizontalDivider()

            Box(Modifier.onPlaced { aiTop = it.positionInParent().y.roundToInt() }) { Section("KI-Funktionen") }
            Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "Diese Funktionen laufen über die Claude API von Anthropic (Modell ${ClaudeClient.MODEL}) und nur, wenn du sie startest. " +
                        "Zusammenfassungen und Fragen übertragen den erkannten Text und den Titel des Dokuments. " +
                        "„Mit KI lesen“ und „Neues Dokument“ übertragen die Bilder der Seiten. " +
                        "Vor dem ersten Senden fragt ScanPilot bei jedem Dokument nach. " +
                        "Den API-Schlüssel erhältst du in der Claude Console; er wird verschlüsselt auf dem Gerät gespeichert.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (state.hasApiKey) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("API-Schlüssel hinterlegt ✓", Modifier.weight(1f))
                        OutlinedButton(onClick = { settings.setApiKey(null) }) { Text("Entfernen") }
                    }
                } else {
                    OutlinedTextField(
                        value = keyInput,
                        onValueChange = { keyInput = it },
                        label = { Text("Claude-API-Schlüssel") },
                        placeholder = { Text("sk-ant-…") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Button(onClick = { settings.setApiKey(keyInput); keyInput = "" }, enabled = keyInput.isNotBlank()) {
                        Text("Speichern")
                    }
                }
            }
            HorizontalDivider(Modifier.padding(top = 16.dp))

            Section("Über")
            Text(
                "ScanPilot 1.0 – alle Funktionen inklusive: Scannen mit Kantenerkennung, Texterkennung, durchsuchbare PDFs, " +
                    "Kombinieren, Komprimieren, Passwortschutz, Word-Export, Ausfüllen & Unterschreiben, Visitenkarten und KI-Funktionen. " +
                    "Scans bleiben auf dem Gerät, solange du keine KI-Funktion nutzt.",
                Modifier.padding(horizontal = 16.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                "© 2026 rcdr11 und Mitwirkende. Freie Software unter der GNU General Public License, Version 3 oder neuer, " +
                    "ohne jede Gewährleistung. Du darfst die App unter den Bedingungen dieser Lizenz weitergeben und verändern.",
                Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                style = MaterialTheme.typography.bodySmall,
            )
            val uriHandler = LocalUriHandler.current
            ListItem(
                modifier = Modifier.clickable { runCatching { uriHandler.openUri(PROJECT_URL) } },
                headlineContent = { Text("Quellcode und Lizenz") },
                supportingContent = { Text(PROJECT_URL) },
            )
        }
    }
}

private const val PROJECT_URL = "https://github.com/rcdr11/ScanPilot"

@Composable
private fun Section(title: String) {
    Text(
        title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 20.dp, bottom = 8.dp),
    )
}

@Composable
private fun Choice(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Text(label)
    }
}
