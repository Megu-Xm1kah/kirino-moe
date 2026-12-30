package ai.antigem.ui.core

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.data.core.*
import ai.antigem.i18n.L
import ai.antigem.ui.ide.IdeExecutionRequest
import ai.antigem.ui.ide.IdeExecutionRunnerSheet
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// Process-local approvals never travel with exported definitions. Equality includes the complete script.
private val reviewed = mutableStateMapOf<String, SavedCommand>()

@Composable
internal fun CoreCommands(initialFilter: String, previewOnly: Boolean = false) {
    var filter by remember(initialFilter) { mutableStateOf(initialFilter) }
    val context = LocalContext.current.applicationContext
    val home = remember(context) { CoreCatalog.home(context).absolutePath }
    val commands by CoreCommandsStore.commands.collectAsState()
    var editing by remember { mutableStateOf<SavedCommand?>(null) }
    var pending by remember { mutableStateOf<SavedCommand?>(null) }
    var running by remember { mutableStateOf<IdeExecutionRequest?>(null) }
    LaunchedEffect(context) { withContext(Dispatchers.IO) { CoreCommandsStore.init(context) } }

    fun launch(command: SavedCommand) {
        if (previewOnly || running != null || command.scope != CommandScope.PHONE ||
            CoreCommandsStore.find(command.id) != command) return
        running = IdeExecutionRequest(profileName = command.label, command = command.command,
            workingDir = home, phoneOnly = true)
    }

    LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            Text(L.workspacePanel.local, style = MaterialTheme.typography.labelLarge)
            Text(home, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton({ editing = SavedCommand("", "", "") }, enabled = !previewOnly) { Text(L.workspacePanel.newCommand) }
        }
        item {
            CoreSearch(filter, L.workspacePanel.run) { filter = it }
        }
        items(commands.filter { it.scope == CommandScope.PHONE && it.label.contains(filter.trim(), true) },
            key = { it.id }) { command ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Terminal, null, Modifier.padding(end = 10.dp).size(19.dp),
                    tint = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f).clickable(enabled = !previewOnly) { editing = command }.padding(vertical = 8.dp)) {
                    Text(command.label, style = MaterialTheme.typography.titleSmall)
                    Text(if (reviewed[command.id] == command) L.workspacePanel.play else L.workspacePanel.review,
                        color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelMedium)
                }
                IconButton({
                    if (reviewed[command.id] == command) launch(command) else pending = command
                }, enabled = !previewOnly && running == null) {
                    Icon(Icons.Filled.PlayArrow, L.workspacePanel.play)
                }
            }
        }
    }
    if (previewOnly) return
    editing?.let { original ->
        var name by remember { mutableStateOf(original.label) }
        var script by remember { mutableStateOf(original.command) }
        var error by remember { mutableStateOf(false) }
        var deleting by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (original.id.isEmpty()) L.workspacePanel.newCommand else L.workspacePanel.edit) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    OutlinedTextField(name, { name = it }, label = { Text(L.workspacePanel.label) }, singleLine = true)
                    OutlinedTextField(script, { script = it }, label = { Text(L.workspacePanel.command) },
                        minLines = 3, maxLines = 10)
                    if (error) Text(L.workspacePanel.invalid, color = MaterialTheme.colorScheme.error)
                    if (original.id.isNotEmpty()) TextButton({ deleting = true }) {
                        Text(L.workspacePanel.remove, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton({
                    val saved = CoreCommandsStore.save(context, original.copy(label = name, command = script))
                    if (saved == null) error = true else {
                        reviewed.remove(saved.id)
                        editing = null
                    }
                }) { Text(L.common.save) }
            },
            dismissButton = { TextButton({ editing = null }) { Text(L.workspacePanel.cancel) } }
        )
        if (deleting) AlertDialog(
            onDismissRequest = { deleting = false },
            title = { Text(L.workspacePanel.remove) }, text = { Text(original.label) },
            confirmButton = { TextButton({
                CoreCommandsStore.delete(context, original.id)
                reviewed.remove(original.id)
                editing = null
            }) { Text(L.workspacePanel.remove) } },
            dismissButton = { TextButton({ deleting = false }) { Text(L.workspacePanel.cancel) } }
        )
    }
    pending?.let { command ->
        var trust by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { pending = null },
            title = { Text(command.label) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    Text(L.workspacePanel.local)
                    Text(home, style = MaterialTheme.typography.bodySmall)
                    Text(command.command, Modifier.padding(vertical = 16.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(trust, { trust = it })
                        Text(L.workspacePanel.trust)
                    }
                }
            },
            confirmButton = { TextButton({
                if (trust) reviewed[command.id] = command
                pending = null
                launch(command)
            }) { Text(L.workspacePanel.play) } },
            dismissButton = { TextButton({ pending = null }) { Text(L.workspacePanel.cancel) } }
        )
    }
    running?.let { request ->
        Dialog(onDismissRequest = { running = null },
            properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
            Surface(Modifier.fillMaxWidth(.97f).fillMaxHeight(.92f).imePadding(), shape = MaterialTheme.shapes.large) {
                IdeExecutionRunnerSheet(request, onClose = { running = null })
            }
        }
    }
}
