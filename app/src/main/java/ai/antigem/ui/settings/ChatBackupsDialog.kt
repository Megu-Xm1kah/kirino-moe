package ai.antigem.ui.settings

import ai.antigem.data.agent.AgentPreferences
import ai.antigem.data.local.ChatBackups
import ai.antigem.data.local.ChatBackups.Agent
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.local.StoragePaths
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.mergedIntoRow
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.SettingsBackupRestore
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Backs up the chats of the agents the user picks (script backup_chats). The enabled agents with something on the
 * phone are ticked; an agent without data can't be picked. [onStart] gets the script run.
 */
@Composable
internal fun ChatsBackupDialog(onDismiss: () -> Unit, onStart: (ScriptExecutionInfo) -> Unit) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val home = remember { LocalEnvironmentManager.getHomeDir(context) }
    val hasData = remember { Agent.entries.associateWith { ChatBackups.hasData(home, it) } }
    val selected = remember {
        val enabled = AgentPreferences.enabledSync(context)
        val withData = Agent.entries.filter { hasData[it] == true }
        mutableStateListOf<Agent>().apply { addAll(withData.filter { it.kind in enabled }.ifEmpty { withData }) }
    }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        title = { Text(L.settings.dialog.backUpChats, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    L.settings.chatBackups.pickTheAgentsToBackUp,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
                Agent.entries.forEach { agent ->
                    val available = hasData[agent] == true
                    AgentCheckRow(
                        agent = agent,
                        checked = agent in selected,
                        enabled = available,
                        subtitle = if (available) agent.paths.filter { File(home, it).exists() }.joinToString(", ") { "~/$it" }
                                   else L.settings.chatBackups.nothingOnThisPhoneYet,
                        onToggle = { if (agent in selected) selected.remove(agent) else selected.add(agent) }
                    )
                }
                PasswordField(password, { password = it }, L.settings.dialog.encryptionPasswordOptional, showPassword) { showPassword = !showPassword }
                BackupNote(L.settings.dialog.dontShareThisFileAnyoneWho)
                Text(
                    L.settings.chatBackups.savesToPath(StoragePaths.shortPath(StoragePaths.defaultBackupDir) + "/chats_backup_<time>.zip"),
                    fontSize = 11.5.sp,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val pass = password.trim()
                    onStart(
                        ScriptExecutionInfo(
                            title = L.settings.chatBackups.agentChatsBackup,
                            scriptName = "backup_chats",
                            args = listOf("--agents", ChatBackups.argument(selected)) + if (pass.isNotEmpty()) listOf("--password", pass) else emptyList()
                        )
                    )
                },
                enabled = selected.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary, contentColor = Color.White)
            ) {
                Text(L.settings.dialog.startBackup, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

/**
 * Restores agents from a chats backup (script restore_chats): the file is picked, the agents in it are listed (all
 * ticked) and the user restores the ones they keep ticked. A file on the phone's storage is read where it is; one from
 * another provider is copied to the cache first and deleted after the restore.
 */
@Composable
internal fun ChatsRestoreDialog(onDismiss: () -> Unit, onStart: (ScriptExecutionInfo) -> Unit) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var path by remember { mutableStateOf("") }
    var tempCopy by remember { mutableStateOf<File?>(null) }
    var copying by remember { mutableStateOf(false) }
    var inspecting by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var found by remember { mutableStateOf<List<Agent>>(emptyList()) }
    val selected = remember { mutableStateListOf<Agent>() }
    var password by remember { mutableStateOf("") }
    var showPassword by remember { mutableStateOf(false) }

    fun dropTempCopy() {
        tempCopy?.let { f -> scope.launch(Dispatchers.IO) { f.delete() } }
        tempCopy = null
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri == null) return@rememberLauncherForActivityResult
        dropTempCopy()
        scope.launch {
            copying = true
            val direct = StoragePaths.documentUriToPath(uri)?.takeIf { File(it).let { f -> f.isFile && f.canRead() } }
            val chosen = direct ?: withContext(Dispatchers.IO) {
                try {
                    val dest = File(context.cacheDir, "chats_restore_${System.currentTimeMillis()}.zip")
                    context.contentResolver.openInputStream(uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } }
                    dest.takeIf { it.isFile }
                } catch (e: Exception) {
                    Log.e("ChatsRestore", "Copying the picked backup failed", e)
                    null
                }
            }?.also { tempCopy = it }?.absolutePath
            copying = false
            if (chosen != null) path = chosen else problem = L.settings.chatBackups.couldNotReadThatFile
        }
    }

    // what the file holds: read again when the path changes (typed paths wait for a pause)
    LaunchedEffect(path) {
        val p = path.trim()
        found = emptyList()
        selected.clear()
        if (p.isEmpty()) { problem = null; return@LaunchedEffect }
        delay(300)
        inspecting = true
        val file = File(p)
        val agents = withContext(Dispatchers.IO) { if (file.isFile) ChatBackups.agentsIn(file) else null }
        inspecting = false
        problem = when {
            !file.isFile -> L.settings.dialog.archiveFileNotFoundAtPath(p)
            agents == null -> L.settings.chatBackups.thisFileIsNotAZip
            agents.isEmpty() -> L.settings.chatBackups.thisFileHasNoAgentChats
            else -> null
        }
        found = Agent.entries.filter { agents != null && it in agents }
        selected.addAll(found)
    }

    val close = { dropTempCopy(); onDismiss() }
    AlertDialog(
        onDismissRequest = close,
        icon = { Icon(Icons.Outlined.SettingsBackupRestore, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant) },
        title = { Text(L.settings.dialog.restoreChats, fontWeight = FontWeight.SemiBold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    L.settings.chatBackups.pickAChatsBackupZip,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { dropTempCopy(); path = it },
                    label = { Text(L.settings.dialog.backupArchivePath) },
                    placeholder = { Text("/sdcard/Download/Antigem/backups/chats_backup_….zip") },
                    singleLine = true,
                    trailingIcon = {
                        IconButton(onClick = { picker.launch("*/*") }, enabled = !copying) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = L.settings.dialog.chooseFile, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (copying || inspecting) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp, color = windowColors.primary)
                        Text(
                            if (copying) L.settings.chatBackups.copyingTheFile else L.settings.dialog.inspectingArchiveContentsManifest,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                problem?.let { Text(it, fontSize = 12.sp, color = windowColors.danger) }
                if (found.isNotEmpty()) {
                    Text(L.settings.chatBackups.inThisBackup, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                    found.forEach { agent ->
                        AgentCheckRow(
                            agent = agent,
                            checked = agent in selected,
                            enabled = true,
                            subtitle = "~/${agent.mainPath}",
                            onToggle = { if (agent in selected) selected.remove(agent) else selected.add(agent) }
                        )
                    }
                }
                PasswordField(password, { password = it }, L.settings.dialog.archivePasswordIfEncrypted, showPassword) { showPassword = !showPassword }
                BackupNote(L.settings.chatBackups.eachFolderItReplacesIsKept)
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    onStart(
                        ScriptExecutionInfo(
                            title = L.settings.chatBackups.restoreAgentChats,
                            scriptName = "restore_chats",
                            args = listOf(path.trim(), password.trim(), "--agents", ChatBackups.argument(selected)),
                            deleteAfter = listOfNotNull(tempCopy?.absolutePath)
                        )
                    )
                    tempCopy = null // the run deletes it
                },
                enabled = !copying && !inspecting && problem == null && selected.isNotEmpty(),
                shape = RoundedCornerShape(10.dp),
                colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary, contentColor = Color.White)
            ) {
                Text(L.settings.dialog.startRestore, fontWeight = FontWeight.SemiBold)
            }
        },
        dismissButton = { TextButton(onClick = close) { Text(L.common.cancel) } }
    )
}

@Composable
private fun AgentCheckRow(agent: Agent, checked: Boolean, enabled: Boolean, subtitle: String, onToggle: () -> Unit) {
    val alpha = if (enabled) 1f else 0.45f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .clickable(enabled = enabled, onClick = onToggle)
            .semantics { role = Role.Checkbox; toggleableState = ToggleableState(checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Checkbox(checked = checked, onCheckedChange = { onToggle() }, enabled = enabled, modifier = Modifier.mergedIntoRow())
        Column(Modifier.weight(1f)) {
            Text(agent.label, fontSize = 13.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface.copy(alpha = alpha))
            Text(
                subtitle,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontFamily = FontFamily.Monospace,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f * alpha)
            )
        }
    }
}

@Composable
private fun PasswordField(value: String, onChange: (String) -> Unit, label: String, visible: Boolean, onToggleVisible: () -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        visualTransformation = if (visible) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconButton(onClick = onToggleVisible) {
                Icon(
                    imageVector = if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = if (visible) L.components.a11y.hidePassword else L.components.a11y.showPassword,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        modifier = Modifier.fillMaxWidth()
    )
}
