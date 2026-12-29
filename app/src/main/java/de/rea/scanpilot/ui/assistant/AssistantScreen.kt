package de.rea.scanpilot.ui.assistant

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.RestartAlt
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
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
import androidx.compose.ui.unit.dp
import de.rea.scanpilot.ai.ChatTurn
import de.rea.scanpilot.data.AiContent
import de.rea.scanpilot.ui.common.appViewModel
import de.rea.scanpilot.ui.common.rememberAiGate

private val quickPrompts = listOf(
    "Fasse das Dokument kurz zusammen.",
    "Was sind die wichtigsten Punkte?",
    "Welche Fristen, Termine und Beträge kommen vor?",
    "Was muss ich als Nächstes tun?",
    "Übersetze den Inhalt ins Englische.",
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(docId: String, summarize: Boolean, onBack: () -> Unit, onSettings: () -> Unit) {
    val vm = appViewModel(key = "ai-$docId") { AssistantViewModel(it, docId) }
    val turns by vm.turns.collectAsState()
    val streaming by vm.streaming.collectAsState()
    val error by vm.error.collectAsState()
    val preparing by vm.preparing.collectAsState()
    val settings by vm.settings.collectAsState()
    val input by vm.input.collectAsState()
    val gate = rememberAiGate(docId, onSettings)
    val listState = rememberLazyListState()
    val busy = streaming != null || preparing

    // „Zusammenfassen“ legt sofort los; die Nachfrage vor dem Senden kommt trotzdem zuerst.
    var started by rememberSaveable { mutableStateOf(!summarize) }
    LaunchedEffect(settings.hasApiKey) {
        if (!started && settings.hasApiKey) {
            started = true
            gate.run(AiContent.TEXT) { vm.send(quickPrompts.first()) }
        }
    }

    LaunchedEffect(turns.size, streaming?.length) {
        val count = turns.size + (if (streaming != null) 1 else 0)
        if (count > 0) listState.animateScrollToItem(count - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Zurück") } },
                title = { Text("KI-Assistent") },
                actions = {
                    IconButton(onClick = { vm.reset() }, enabled = turns.isNotEmpty() && !busy) {
                        Icon(Icons.Default.RestartAlt, "Neue Unterhaltung")
                    }
                },
            )
        },
        bottomBar = {
            Surface(tonalElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().imePadding().padding(8.dp)) {
                    if (turns.isEmpty() && settings.hasApiKey) {
                        Row(
                            Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            quickPrompts.forEach { p ->
                                SuggestionChip(onClick = { gate.run(AiContent.TEXT) { vm.send(p) } }, enabled = !busy, label = { Text(p) })
                            }
                        }
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = input,
                            onValueChange = { vm.input.value = it },
                            placeholder = { Text("Frage zum Dokument stellen …") },
                            modifier = Modifier.weight(1f),
                            maxLines = 4,
                            enabled = settings.hasApiKey,
                        )
                        IconButton(
                            onClick = { gate.run(AiContent.TEXT) { val question = input; vm.input.value = ""; vm.send(question) } },
                            enabled = input.isNotBlank() && !busy && settings.hasApiKey,
                        ) { Icon(Icons.AutoMirrored.Filled.Send, "Senden") }
                    }
                }
            }
        },
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize()) {
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (!settings.hasApiKey) {
                Card(Modifier.padding(16.dp)) {
                    Column(Modifier.padding(16.dp)) {
                        Text("Claude-API-Schlüssel benötigt", style = MaterialTheme.typography.titleMedium)
                        Text(
                            "Der KI-Assistent fasst Dokumente zusammen und beantwortet Fragen dazu. " +
                                "Dafür wird der erkannte Text an die Claude API von Anthropic gesendet. " +
                                "Hinterlege deinen eigenen API-Schlüssel in den Einstellungen.",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(vertical = 8.dp),
                        )
                        Button(onClick = onSettings) { Text("Zu den Einstellungen") }
                    }
                }
            }
            LazyColumn(
                state = listState,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.weight(1f),
            ) {
                if (turns.isEmpty() && streaming == null && settings.hasApiKey) {
                    item {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.AutoAwesome, null, tint = MaterialTheme.colorScheme.primary)
                            Text(
                                "  Frag mich alles zu diesem Dokument – z. B. Zusammenfassung, Fristen oder Beträge.",
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
                items(turns) { Bubble(it) }
                streaming?.let { partial ->
                    item { Bubble(ChatTurn(false, partial.ifEmpty { "…" })) }
                }
                if (preparing) item { Text("Text wird erkannt …", style = MaterialTheme.typography.bodySmall) }
                error?.let { item { Text(it, color = MaterialTheme.colorScheme.error) } }
            }
        }
    }
}

@Composable
private fun Bubble(turn: ChatTurn) {
    Box(Modifier.fillMaxWidth(), contentAlignment = if (turn.fromUser) Alignment.CenterEnd else Alignment.CenterStart) {
        SelectionContainer {
            Text(
                turn.text,
                modifier = Modifier
                    .widthIn(max = 320.dp)
                    .background(
                        if (turn.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                        RoundedCornerShape(16.dp),
                    )
                    .padding(12.dp),
                style = MaterialTheme.typography.bodyMedium,
                color = if (turn.fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
