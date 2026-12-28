package ai.antigem.ui.opencode

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient.FeatureResponse
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient.OpenCodeNamedItem
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.i18n.L
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
private fun ConfirmAction(title: String, detail: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(title) },
        text = { Text(detail) },
        dismissButton = { TextButton(onClick = dismiss) { Text(L.common.cancel) } },
        confirmButton = { Button(onClick = { dismiss(); confirm() }) { Text(title) } }
    )
}

@Composable
private fun CommandOutput(value: String) {
    SelectionContainer { Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
}

@Composable
internal fun OpenCodePairingPanel(backend: OpenCodeChatBackend) {
    val labels = L.opencode.extensions
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val handler = LocalUriHandler.current
    var confirm by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<FeatureResponse?>(null) }
    var failure by remember { mutableStateOf<String?>(null) }

    fun pair(remote: Boolean) {
        busy = true
        result = null
        failure = null
        scope.launch {
            backend.client.pair(remote = remote)
                .onSuccess { result = it }
                .onFailure { failure = it.message ?: it.toString() }
            busy = false
        }
    }

    if (confirm) ConfirmAction(labels.remote, labels.warning, { confirm = false }) { pair(true) }
    ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.pairing, page = "SERVER", keywords = "pairing")) {
        Text(labels.pairing, style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.local, page = "SERVER", keywords = "local"),
                enabled = !busy, onClick = { pair(false) }
            ) { Text(labels.local) }
            OutlinedButton(
                modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.remote, page = "SERVER", keywords = "remote"),
                enabled = !busy, onClick = { confirm = true }
            ) { Text(labels.remote) }
        }
        if (busy) LinearProgressIndicator()
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        result?.let { response ->
            if (response.links.isEmpty()) CommandOutput(response.output.ifBlank { labels.empty })
            response.links.forEach { link ->
                CommandOutput(link)
                Row {
                    TextButton(
                        modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.open, page = "SERVER", keywords = "open"),
                        enabled = link.startsWith("https://") || link.startsWith("http://"),
                        onClick = { runCatching { handler.openUri(link) }.onFailure { failure = labels.failed } }
                    ) { Text(labels.open) }
                    TextButton(
                        modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.copy, page = "SERVER", keywords = "copy"),
                        onClick = { clipboard.setText(AnnotatedString(link)) }
                    ) { Text(labels.copy) }
                }
            }
        }
    }
}

@Composable
internal fun OpenCodeManagementPanel(backend: OpenCodeChatBackend, page: OpenCodeSettingsPage) {
    val plugins = page == OpenCodeSettingsPage.PLUGINS
    val labels = L.opencode.extensions
    val client = backend.client
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    var input by remember { mutableStateOf("") }
    var entries by remember { mutableStateOf<List<OpenCodeNamedItem>?>(null) }
    var removal by remember { mutableStateOf<OpenCodeNamedItem?>(null) }
    var busy by remember { mutableStateOf(true) }
    var output by remember { mutableStateOf("") }
    var join by remember { mutableStateOf(false) }
    var failure by remember { mutableStateOf<String?>(null) }

    suspend fun refresh() {
        val result = if (plugins) client.plugins() else client.machines()
        result.onSuccess { entries = it.items }
            .onFailure { failure = it.message ?: it.toString() }
    }

    LaunchedEffect(client) {
        refresh()
        busy = false
    }

    fun runCommand(adding: Boolean = false, command: (suspend () -> Result<FeatureResponse>)? = null) {
        busy = true
        failure = null
        output = ""
        join = false
        scope.launch {
            if (command == null) refresh()
            else command().onSuccess {
                if (adding) input = ""
                join = adding && !plugins && it.output.isNotBlank()
                output = it.output.ifBlank { labels.done }
                refresh()
            }.onFailure { failure = it.message ?: it.toString() }
            busy = false
        }
    }

    removal?.let { entry ->
        ConfirmAction(labels.remove, entry.display, { removal = null }) {
            runCommand { if (plugins) client.removePlugin(entry.id) else client.removeMachine(entry.id) }
        }
    }

    ClaudeCard(
        if (plugins)
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.plugins, page = "PLUGINS", keywords = "plugin plugins")
            else
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.machines, page = "MACHINES", keywords = "machine machines")
    ) {
        Text(page.title, style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(
            value = input, onValueChange = { input = it }, singleLine = true, enabled = !busy,
            label = { Text(if (plugins) labels.pkg else labels.machine) },
            modifier = if (plugins)
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.pkg, page = "PLUGINS", keywords = "plugin pkg")
            else
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.machine, page = "MACHINES", keywords = "machine machine")
        )
        Button(
            modifier = if (plugins)
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.addPlugin, page = "PLUGINS", keywords = "plugin addPlugin")
            else
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.addMachine, page = "MACHINES", keywords = "machine addMachine"),
            enabled = !busy && input.isNotBlank(),
            onClick = {
                runCommand(adding = true) {
                    if (plugins) client.addPlugin(input.trim()) else client.addMachine(input.trim())
                }
            }
        ) { Text(if (plugins) labels.addPlugin else labels.addMachine) }
        if (plugins) OutlinedButton(
            modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.check, page = "PLUGINS", keywords = "check"),
            enabled = !busy, onClick = { runCommand { client.checkPlugins() } }
        ) { Text(labels.check) }
        OutlinedButton(
            modifier = if (plugins)
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.update, page = "PLUGINS", keywords = "plugin update")
            else
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.worker, page = "MACHINES", keywords = "machine worker"),
            enabled = !busy, onClick = {
                runCommand { if (plugins) client.updatePlugins() else client.updateMachine() }
            }
        ) { Text(if (plugins) labels.update else labels.worker) }
        TextButton(
            modifier = if (plugins)
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.refresh, page = "PLUGINS", keywords = "plugin refresh")
            else
                Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.refresh, page = "MACHINES", keywords = "machine refresh"),
            enabled = !busy, onClick = { runCommand() }
        ) { Text(labels.refresh) }
        if (busy) LinearProgressIndicator()
        failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        if (join) Text(labels.join, modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.join, page = "MACHINES", keywords = "join"))
        if (output.isNotBlank()) CommandOutput(output)
        if (join) TextButton(
            modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.copy, page = "MACHINES", keywords = "copy"),
            onClick = { clipboard.setText(AnnotatedString(output)) }
        ) { Text(labels.copy) }
        if (entries?.isEmpty() == true) Text(labels.empty)
        entries?.forEach { entry ->
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(entry.display)
            if (!plugins) TextButton(
                enabled = !busy, onClick = { runCommand { client.updateMachine(entry.id) } }
            ) { Text(labels.worker) }
            TextButton(
                modifier = if (plugins)
                    Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.remove, page = "PLUGINS", keywords = "plugin remove")
                else
                    Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.remove, page = "MACHINES", keywords = "machine remove"),
                enabled = !busy, onClick = { removal = entry }
            ) { Text(labels.remove) }
        }
    }
}
