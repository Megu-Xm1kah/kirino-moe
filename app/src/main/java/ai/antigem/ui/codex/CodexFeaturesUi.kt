package ai.antigem.ui.codex

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexFeatureFlag
import ai.antigem.i18n.L
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

@Composable
internal fun CodexFeaturesPanel(backend: CodexChatBackend) {
    val scope = rememberCoroutineScope()
    var flags by remember { mutableStateOf(emptyList<CodexFeatureFlag>()) }
    var query by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var failure by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        failure = null
        backend.client.features()
            .onSuccess { flags = it.filterNot { flag -> flag.stage.equals("removed", true) } }
            .onFailure { failure = it.message ?: it.toString() }
        busy = false
    }
    LaunchedEffect(backend) { refresh() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        RemoteControlCard(backend)
        ClaudeCard(Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.flagsTitle, page = "FEATURES", keywords = "experimental toggles")) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(L.codex.settings.flagsTitle, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                TextButton(
                    modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.refreshFlags, page = "FEATURES", keywords = "reload features"),
                    enabled = !busy,
                    onClick = {
                        busy = true
                        scope.launch { refresh() }
                    }
                ) { Text(L.codex.settings.refreshFlags) }
            }
            OutlinedTextField(
                value = query, onValueChange = { query = it }, singleLine = true,
                label = { Text(L.codex.settings.filterFlags) },
                modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.filterFlags, page = "FEATURES", keywords = "search features").fillMaxWidth()
            )
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val visible = flags.filter { it.name.contains(query, true) || it.stage.contains(query, true) }
            if (!busy && failure == null && visible.isEmpty()) Text(L.codex.settings.emptyFlags)
            visible.forEach { flag ->
                key(flag.name) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
                            Text(flag.name)
                            Surface(shape = MaterialTheme.shapes.small, color = MaterialTheme.colorScheme.secondaryContainer) {
                                Text(flag.stage, Modifier.padding(horizontal = 6.dp), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                        Switch(checked = flag.enabled, enabled = !busy, onCheckedChange = { enabled ->
                            busy = true
                            failure = null
                            scope.launch {
                                backend.client.setFeature(flag.name, enabled)
                                    .onSuccess {
                                        flags = flags.map { if (it.name == flag.name) it.copy(enabled = enabled) else it }
                                    }
                                    .onFailure { failure = it.message ?: it.toString() }
                                busy = false
                            }
                        })
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteControlCard(backend: CodexChatBackend) {
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var output by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }
    var completed by remember { mutableStateOf(false) }

    fun runAction(action: String) {
        busy = true
        completed = false
        output = null
        failure = null
        scope.launch {
            backend.client.remoteControl(action).onSuccess { response ->
                val result = when (val value = response.result) {
                    null -> null
                    is JsonPrimitive -> value.content
                    else -> Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), value)
                }
                output = listOfNotNull(result, response.output.trim()).filter { it.isNotBlank() }
                    .distinct().joinToString("\n").ifBlank { null }
                completed = true
            }.onFailure { failure = it.message ?: it.toString() }
            busy = false
        }
    }

    ClaudeCard(Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.remoteTitle, page = "FEATURES", keywords = "app server daemon")) {
        Text(L.codex.settings.remoteTitle, style = MaterialTheme.typography.titleMedium)
        Row {
            TextButton(
                modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.remoteStart, page = "FEATURES", keywords = "remote control start"),
                enabled = !busy, onClick = { confirm = true }
            ) { Text(L.codex.settings.remoteStart) }
            TextButton(
                modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.remotePair, page = "FEATURES", keywords = "remote control pair"),
                enabled = !busy, onClick = { runAction("pair") }
            ) { Text(L.codex.settings.remotePair) }
            TextButton(
                modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.remoteStop, page = "FEATURES", keywords = "remote control stop"),
                enabled = !busy, onClick = { runAction("stop") }
            ) { Text(L.codex.settings.remoteStop) }
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (completed && output == null) Text(L.codex.settings.remoteDone)
        output?.let { text ->
            SelectionContainer { Text(text) }
            TextButton(
                modifier = Modifier.searchableSetting(SettingsSection.CODEX_PAGE, L.codex.settings.remoteCopy, page = "FEATURES", keywords = "remote pairing code URL"),
                onClick = { clipboard.setText(AnnotatedString(text)) }
            ) { Text(L.codex.settings.remoteCopy) }
        }
    }
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text(L.codex.settings.remoteTitle) },
        text = { Text(L.codex.settings.remoteWarning) },
        confirmButton = {
            TextButton(onClick = {
                confirm = false
                runAction("start")
            }) { Text(L.codex.settings.remoteStart) }
        },
        dismissButton = {
            TextButton(onClick = { confirm = false }) { Text(L.codex.settings.remoteCancel) }
        }
    )
}
