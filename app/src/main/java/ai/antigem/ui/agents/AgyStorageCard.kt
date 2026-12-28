package ai.antigem.ui.agents

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import android.text.format.Formatter
import ai.antigem.data.remote.AgyConversations
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

private enum class StorageAction { COMPACT, UNDO, BACKUPS, CLEAN }

@Composable
fun AgyStorageCard() {
    val scope = rememberCoroutineScope()
    val strings = L.agents.agyStorageCard
    var summary by remember { mutableStateOf<AgyConversations.Summary?>(null) }
    var busy by remember { mutableStateOf(true) }
    var output by remember { mutableStateOf("") }
    var pending by remember { mutableStateOf<StorageAction?>(null) }

    suspend fun refresh() {
        AgyConversations.summary()
            .onSuccess { summary = it }
            .onFailure {
                summary = null
                output = (output + "\n" + (it.message ?: strings.failure)).trim()
            }
        busy = false
    }
    LaunchedEffect(Unit) { refresh() }

    fun run(action: StorageAction, preview: Boolean = false, selectedIds: List<String> = emptyList()) {
        if (busy) return
        busy = true
        output = ""
        pending = null
        scope.launch {
            val result = when (action) {
                StorageAction.CLEAN -> AgyConversations.clean(preview)
                StorageAction.COMPACT -> AgyConversations.compact(preview)
                StorageAction.UNDO -> AgyConversations.compact(false, undo = true, ids = selectedIds)
                StorageAction.BACKUPS -> AgyConversations.compact(false, deleteBackups = true)
            }
            result.onSuccess {
                output = it.ifBlank { L.common.done }
                if (preview) pending = action else refresh()
            }.onFailure { output = it.message ?: strings.failure }
            busy = false
        }
    }

    Surface(shape = RoundedCornerShape(14.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f),
        modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.title, keywords = "disk space history")) {
        Column(Modifier.padding(14.dp)) {
            Text(strings.title, fontWeight = FontWeight.Bold)
            summary?.let { Text(strings.summary(it.count, Formatter.formatShortFileSize(LocalContext.current, it.totalBytes))) }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { busy = true; output = ""; scope.launch { refresh() } },
                enabled = !busy, modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.refresh, keywords = "conversation storage")) {
                Text(strings.refresh)
            }
            TextButton(onClick = { run(StorageAction.COMPACT, preview = true) },
                enabled = !busy, modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.compact, keywords = "conversation storage")) {
                Text(strings.compact)
            }
            TextButton(onClick = { pending = StorageAction.UNDO },
                enabled = !busy && !summary?.conversations.isNullOrEmpty(),
                modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.undo, keywords = "conversation storage")) {
                Text(strings.undo)
            }
            TextButton(onClick = { output = strings.backupWarning; pending = StorageAction.BACKUPS },
                enabled = !busy, modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.backups, keywords = "conversation storage")) {
                Text(strings.backups)
            }
            TextButton(onClick = { run(StorageAction.CLEAN, preview = true) },
                enabled = !busy, modifier = Modifier.searchableSetting(SettingsSection.AGY_CLI, L.agents.agyStorageCard.clean, keywords = "conversation storage")) {
                Text(strings.clean)
            }
            if (output.isNotBlank() && pending == null) Text(output, style = MaterialTheme.typography.bodySmall)
        }
    }
    pending?.let { action ->
        var selectedIds by remember(action) { mutableStateOf(emptySet<String>()) }
        val label = when (action) {
            StorageAction.CLEAN -> strings.clean
            StorageAction.BACKUPS -> strings.backups
            StorageAction.COMPACT -> strings.compact
            StorageAction.UNDO -> strings.undo
        }
        fun dismiss() {
            pending = null
            output = ""
        }
        AlertDialog(
            onDismissRequest = { dismiss() },
            title = { Text(label) },
            text = {
                if (action == StorageAction.UNDO) {
                    LazyColumn(Modifier.fillMaxWidth().heightIn(max = 320.dp)) {
                        items(summary?.conversations.orEmpty()) { chat ->
                            val checked = chat.id in selectedIds
                            Row(
                                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                    .toggleable(checked, role = Role.Checkbox) { enabled ->
                                        selectedIds = if (enabled) selectedIds + chat.id else selectedIds - chat.id
                                    },
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Checkbox(checked = checked, onCheckedChange = null)
                                Text(chat.title.ifBlank { chat.id }, Modifier.weight(1f).padding(horizontal = 8.dp))
                                Text(Formatter.formatShortFileSize(LocalContext.current, chat.sizeBytes))
                            }
                        }
                    }
                } else Column(Modifier.verticalScroll(rememberScrollState())) {
                    if (action == StorageAction.CLEAN) Text(strings.warning, color = MaterialTheme.colorScheme.error)
                    Text(output)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = { run(action, selectedIds = selectedIds.toList()) },
                    enabled = action != StorageAction.UNDO || selectedIds.isNotEmpty()
                ) { Text(if (action == StorageAction.CLEAN) L.common.delete else label) }
            },
            dismissButton = { TextButton({ dismiss() }) { Text(L.common.cancel) } }
        )
    }
}
