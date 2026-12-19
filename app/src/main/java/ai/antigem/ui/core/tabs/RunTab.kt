package ai.antigem.ui.core.tabs

import android.content.Context
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.core.CommandScope
import ai.antigem.data.core.CoreCatalog
import ai.antigem.data.core.CoreCommandsStore
import ai.antigem.data.core.CoreScope
import ai.antigem.data.core.MAX_SAVED_COMMANDS
import ai.antigem.data.core.SavedCommand
import ai.antigem.data.core.validateCommand
import ai.antigem.data.homescreen.HomeScripts
import ai.antigem.data.local.LocalCommandResult
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.local.destroyForciblyCompat
import ai.antigem.data.local.isAliveCompat
import ai.antigem.ui.core.ChartCard
import ai.antigem.ui.core.CoreBadge
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.CoreTileShape
import ai.antigem.ui.core.FileTile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Run tab of the Core panel (docs/right-sidebar.md, tab 5): the maintenance scripts as tiles with
 * their last run time, kept lightly in SharedPreferences.
 *
 * Nothing runs from a single tap. A tap opens a confirmation card with the exact command and the
 * generated files the script can change; only "Run" there starts it. Output streams live into a
 * terminal card through [runCommandLive] (the app's local shell on Dispatchers.IO), and the tile's
 * last run time is recorded when the process ends. [scope] is the machine the panel shows: scripts
 * only run on the phone, so the Lab scope disables execution with a "Phone only" notice. Stop
 * cancels the coroutine and destroys the process, so a script never keeps running unseen.
 * Long-pressing a tile hands the script's absolute path to [onEditScript] so the host can open the
 * editor. Logs is not a script: it just calls [onOpenLogs].
 */
@Composable
fun RunTab(
    modifier: Modifier = Modifier,
    scope: CoreScope = CoreScope.PHONE,
    onOpenLogs: () -> Unit = {},
    onEditScript: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val home = remember(context) { CoreCatalog.home(context) }
    val prefs = remember(context) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
    val phoneOnly = scope == CoreScope.LAB
    val lastRuns = remember(prefs) {
        mutableStateMapOf<String, Long>().apply {
            SCRIPTS.forEach { put(it.id, prefs.getLong("last:${it.id}", 0L)) }
        }
    }
    fun lastRun(id: String): Long = lastRuns[id] ?: prefs.getLong("last:$id", 0L)

    // the user's saved commands and the phone's ~/.shortcuts scripts, shown under the maintenance grid
    val savedCommands by CoreCommandsStore.commands.collectAsState()
    LaunchedEffect(context) { CoreCommandsStore.init(context) }
    val shortcuts = remember(context, scope) {
        if (scope == CoreScope.PHONE) HomeScripts.list(context).filterNot { it.chroot } else emptyList()
    }
    val clipboard = LocalClipboardManager.current

    var confirm by remember { mutableStateOf<MaintenanceScript?>(null) }
    var savedConfirm by remember { mutableStateOf<SavedCommand?>(null) }
    var savedCopy by remember { mutableStateOf<SavedCommand?>(null) }
    var editTarget by remember { mutableStateOf<SavedCommand?>(null) }
    var draft by remember { mutableStateOf<CommandDraft?>(null) }
    var formError by remember { mutableStateOf<String?>(null) }
    var tagFilter by remember { mutableStateOf<String?>(null) }
    var confirmShortcut by remember { mutableStateOf<HomeScripts.Script?>(null) }
    var outputFor by remember { mutableStateOf<RunTarget?>(null) }
    val lines = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var exitCode by remember { mutableStateOf<Int?>(null) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var job by remember { mutableStateOf<Job?>(null) }
    var process by remember { mutableStateOf<Process?>(null) }

    // the entry whose run is streaming now: its edit / delete actions stay locked until it ends
    val runningId = if (running) outputFor?.id else null

    // a filter tag that was deleted (or edited away) falls back to All
    LaunchedEffect(savedCommands) {
        if (tagFilter != null && savedCommands.none { it.tag == tagFilter }) tagFilter = null
    }

    fun stop() {
        job?.cancel()
        process?.let { p -> runCatching { p.destroyForciblyCompat() } }
        process = null
    }

    fun start(target: RunTarget) {
        if (running || phoneOnly) return
        job = coroutineScope.launch {
            running = true
            stopped = false
            exitCode = null
            durationMs = 0L
            outputFor = target
            lines.clear()
            try {
                val result = runCommandLive(
                    context = context,
                    command = target.command,
                    onProcess = { process = it },
                    onLine = { line ->
                        lines.add(line)
                        while (lines.size > MAX_LINES) lines.removeAt(0)
                    }
                )
                exitCode = result.exitCode
                durationMs = result.durationMs
            } catch (e: CancellationException) {
                stopped = true
                throw e
            } finally {
                process = null
                running = false
                val at = System.currentTimeMillis()
                lastRuns[target.id] = at
                prefs.edit().putLong("last:${target.id}", at).apply()
            }
        }
    }

    val accents = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.secondary
    )

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .padding(bottom = 24.dp)
    ) {
        CoreSectionHeader("Maintenance")

        if (phoneOnly) {
            Surface(
                shape = CoreTileShape,
                color = MaterialTheme.colorScheme.tertiaryContainer,
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
            ) {
                Row(
                    Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Outlined.Smartphone,
                        null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(
                            "Phone only",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                        Text(
                            "Maintenance scripts run in the phone's local environment. Switch the scope to Phone to run one.",
                            fontSize = 10.5.sp,
                            color = MaterialTheme.colorScheme.onTertiaryContainer
                        )
                    }
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SCRIPTS.chunked(2).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    row.forEachIndexed { columnIndex, script ->
                        val accent = accents[(rowIndex * 2 + columnIndex) % accents.size]
                        val edit: (() -> Unit)? = script.path?.let { rel ->
                            { onEditScript(File(home, rel).absolutePath) }
                        }
                        FileTile(
                            label = script.label,
                            meta = script.command ?: "Server logs",
                            icon = script.icon,
                            iconTint = accent,
                            onClick = {
                                when {
                                    script.command == null -> onOpenLogs()
                                    phoneOnly -> Unit
                                    running -> Unit
                                    else -> confirm = script
                                }
                            },
                            modifier = Modifier.weight(1f),
                            role = CoreBadge(
                                text = if (script.command == null) "Open"
                                else lastRunLabel(lastRuns[script.id] ?: 0L),
                                color = accent
                            ),
                            onLongClick = edit,
                            onClickLabel = if (script.command == null) "Open logs" else "Show command",
                            onLongClickLabel = if (edit != null) "Edit script" else null
                        )
                    }
                    if (row.size == 1) Spacer(Modifier.weight(1f))
                }
            }
        }

        Spacer(Modifier.height(10.dp))
        Text(
            "Every run shows the exact command and asks to confirm first.",
            fontSize = 10.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        // ---------------------------------------------------------------- the user's saved commands

        CoreSectionHeader(
            "Your commands",
            action = "Add",
            actionIcon = Icons.Outlined.Add,
            onAction = {
                formError = null
                draft = CommandDraft(
                    SavedCommand(
                        id = "",
                        label = "",
                        command = "",
                        scope = if (scope == CoreScope.LAB) CommandScope.LAB else CommandScope.PHONE
                    ),
                    isNew = true
                )
            }
        )

        if (savedCommands.isEmpty()) {
            Text(
                "Nothing saved yet. Add a command or script to run it here, with a confirmation first.",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            val tags = savedCommands.mapNotNull { it.tag }.distinct().sorted()
            if (tags.isNotEmpty()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(bottom = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    FilterChip(
                        selected = tagFilter == null,
                        onClick = { tagFilter = null },
                        label = { Text("All", fontSize = 11.sp) }
                    )
                    tags.forEach { tag ->
                        FilterChip(
                            selected = tagFilter == tag,
                            onClick = { tagFilter = if (tagFilter == tag) null else tag },
                            label = { Text("#$tag", fontSize = 11.sp) }
                        )
                    }
                }
            }
            val shown = savedCommands.filter { tagFilter == null || it.tag == tagFilter }
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shown.chunked(2).forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { columnIndex, saved ->
                            val accent = accents[(rowIndex * 2 + columnIndex) % accents.size]
                            val runsHere = saved.scope == CommandScope.BOTH ||
                                (scope == CoreScope.PHONE && saved.scope == CommandScope.PHONE) ||
                                (scope == CoreScope.LAB && saved.scope == CommandScope.LAB)
                            val labOnlyHere = scope == CoreScope.PHONE && saved.scope == CommandScope.LAB
                            val phoneOnlyHere = scope == CoreScope.LAB && saved.scope == CommandScope.PHONE
                            val scopeText = commandScopeLabel(saved.scope)
                            val role = when {
                                phoneOnlyHere -> CoreBadge("Phone only", MaterialTheme.colorScheme.tertiary)
                                saved.tag != null -> CoreBadge("#${saved.tag}", accent)
                                else -> CoreBadge(scopeText, accent)
                            }
                            val last = lastRun(saved.id)
                            val isRunning = runningId == saved.id
                            val badges = buildList {
                                if (saved.tag != null && !phoneOnlyHere) add(CoreBadge(scopeText, accent))
                                if (last > 0) add(CoreBadge(lastRunLabel(last), MaterialTheme.colorScheme.onSurfaceVariant))
                            }
                            FileTile(
                                label = saved.label,
                                meta = saved.command,
                                icon = Icons.Outlined.Terminal,
                                iconTint = accent,
                                onClick = {
                                    when {
                                        running -> Unit
                                        runsHere && scope == CoreScope.PHONE -> savedConfirm = saved
                                        runsHere || labOnlyHere -> savedCopy = saved
                                        // phone-only while viewing the Lab: the badge says why it can't run
                                        else -> Unit
                                    }
                                },
                                modifier = Modifier.weight(1f),
                                role = role,
                                badges = badges,
                                missing = phoneOnlyHere,
                                onLongClick = if (isRunning) null else ({ editTarget = saved }),
                                onClickLabel = when {
                                    runsHere && scope == CoreScope.PHONE -> "Show command"
                                    runsHere || labOnlyHere -> "Show command to copy"
                                    else -> "Phone only"
                                },
                                onLongClickLabel = if (isRunning) null else "Edit or delete command"
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        // ---------------------------------------------------------------- ~/.shortcuts

        if (scope == CoreScope.PHONE && shortcuts.isNotEmpty()) {
            CoreSectionHeader("Shortcuts (~/.shortcuts)")
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                shortcuts.chunked(2).forEachIndexed { rowIndex, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { columnIndex, script ->
                            val accent = accents[(rowIndex * 2 + columnIndex) % accents.size]
                            val last = lastRun("shortcut:${script.path}")
                            FileTile(
                                label = script.label,
                                meta = "~/.shortcuts/" + script.path.substringAfter("/.shortcuts/", script.name),
                                icon = Icons.Outlined.Terminal,
                                iconTint = accent,
                                onClick = { if (!running) confirmShortcut = script },
                                modifier = Modifier.weight(1f),
                                role = CoreBadge(if (last > 0) lastRunLabel(last) else "Shortcut", accent),
                                onClickLabel = "Show command"
                            )
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
        }

        outputFor?.let { target ->
            val status = when {
                running -> "running…"
                stopped -> "stopped"
                exitCode == 0 -> "done"
                exitCode != null -> "exit $exitCode"
                else -> ""
            }
            val statusColor = when {
                running -> MaterialTheme.colorScheme.primary
                stopped -> MaterialTheme.colorScheme.tertiary
                exitCode == 0 -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.error
            }
            Spacer(Modifier.height(10.dp))
            ChartCard(
                title = "Output · ${target.label}",
                summary = status,
                summaryColor = statusColor
            ) {
                TerminalBlock(
                    command = target.command,
                    lines = lines,
                    running = running,
                    stopped = stopped,
                    exitCode = exitCode,
                    durationMs = durationMs
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (running) {
                        TextButton(onClick = { stop() }) {
                            Text("Stop", color = MaterialTheme.colorScheme.error)
                        }
                    } else {
                        TextButton(onClick = { outputFor = null }) { Text("Close") }
                    }
                }
            }
        }
    }

    confirm?.let { script ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            icon = { Icon(script.icon, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(script.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Runs exactly this command:", fontSize = 12.sp)
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant
                    ) {
                        Text(
                            script.command.orEmpty(),
                            modifier = Modifier.fillMaxWidth().padding(10.dp),
                            fontFamily = FontFamily.Monospace,
                            fontSize = 11.sp
                        )
                    }
                    Text(
                        "Generated files it can change:",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        script.changes,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    script.command?.let { start(RunTarget(script.id, script.label, it)) }
                }) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
        )
    }

    // a saved command that runs here: the exact command, then the live terminal card
    savedConfirm?.let { saved ->
        AlertDialog(
            onDismissRequest = { savedConfirm = null },
            icon = { Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(saved.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Runs exactly this command:", fontSize = 12.sp)
                    CommandBlock(saved.command)
                    if (!saved.path.isNullOrBlank()) {
                        Text(
                            // a Lab path is not on this phone: never resolve it against the phone's home
                            if (saved.scope == CommandScope.LAB) "Script: ${saved.path} (on the Lab)"
                            else "Script: ${resolveScriptPath(home, saved.path)}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    savedConfirm = null
                    start(RunTarget(saved.id, saved.label, saved.command))
                }) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { savedConfirm = null }) { Text("Cancel") } }
        )
    }

    // a Lab command, or a Lab-only one seen from the phone: no remote execution, copy it instead
    savedCopy?.let { saved ->
        AlertDialog(
            onDismissRequest = { savedCopy = null },
            icon = { Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.tertiary) },
            title = { Text(saved.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "This command runs on the Lab. Running it from here isn't wired yet; copy it to the Lab terminal.",
                        fontSize = 12.sp
                    )
                    CommandBlock(saved.command)
                    Text(
                        "${commandScopeLabel(saved.scope)} command" + (saved.tag?.let { " · #$it" } ?: ""),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    clipboard.setText(AnnotatedString(saved.command))
                    savedCopy = null
                }) { Text("Copy command") }
            },
            dismissButton = { TextButton(onClick = { savedCopy = null }) { Text("Close") } }
        )
    }

    // long-press: edit, delete, or open the script file (locked while this entry runs; a Lab path is not on this phone)
    editTarget?.let { saved ->
        val locked = runningId == saved.id
        val canOpenScript =
            !saved.path.isNullOrBlank() && saved.scope != CommandScope.LAB && scope != CoreScope.LAB
        AlertDialog(
            onDismissRequest = { editTarget = null },
            title = { Text(saved.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(saved.command, fontFamily = FontFamily.Monospace, fontSize = 11.sp)
                    Text(
                        commandScopeLabel(saved.scope) + (saved.tag?.let { " · #$it" } ?: ""),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (locked) {
                        Text(
                            "Running now: edit or delete it when the run ends.",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                    if (!saved.path.isNullOrBlank()) {
                        if (canOpenScript) {
                            TextButton(onClick = {
                                onEditScript(resolveScriptPath(home, saved.path))
                                editTarget = null
                            }) { Text("Open script file") }
                        } else {
                            Text(
                                "Script: ${saved.path} (on the Lab; open it there)",
                                fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = !locked,
                    onClick = {
                        if (!locked) {
                            formError = null
                            draft = CommandDraft(saved, isNew = false)
                            editTarget = null
                        }
                    }
                ) { Text("Edit") }
            },
            dismissButton = {
                Row {
                    TextButton(
                        enabled = !locked,
                        onClick = {
                            if (!locked) {
                                CoreCommandsStore.delete(context, saved.id)
                                editTarget = null
                            }
                        }
                    ) { Text("Delete", color = MaterialTheme.colorScheme.error) }
                    TextButton(onClick = { editTarget = null }) { Text("Cancel") }
                }
            }
        )
    }

    // add / edit form
    draft?.let { d ->
        val command = d.command
        // reads the latest draft, so fast typing (IME composing) never loses a change
        fun edit(transform: (SavedCommand) -> SavedCommand) {
            draft = draft?.let { it.copy(command = transform(it.command)) }
            formError = null
        }
        AlertDialog(
            onDismissRequest = { draft = null; formError = null },
            title = { Text(if (d.isNew) "Add command" else "Edit command") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = command.label,
                        onValueChange = { text -> edit { it.copy(label = text) } },
                        label = { Text("Label") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = command.command,
                        onValueChange = { text -> edit { it.copy(command = text) } },
                        label = { Text("Command") },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                        minLines = 2,
                        maxLines = 5,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text("Runs on", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        CommandScope.entries.forEach { choice ->
                            FilterChip(
                                selected = command.scope == choice,
                                onClick = { edit { it.copy(scope = choice) } },
                                label = { Text(commandScopeLabel(choice), fontSize = 11.sp) }
                            )
                        }
                    }
                    OutlinedTextField(
                        value = command.tag.orEmpty(),
                        onValueChange = { text -> edit { it.copy(tag = text.ifBlank { null }) } },
                        label = { Text("Tag (optional)") },
                        placeholder = { Text("sail, dev, sync…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = command.path.orEmpty(),
                        onValueChange = { text -> edit { it.copy(path = text.ifBlank { null }) } },
                        label = { Text("Script path (optional)") },
                        placeholder = { Text("~/scripts/deploy.sh") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    formError?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                TextButton(
                    enabled = command.label.isNotBlank() && command.command.isNotBlank(),
                    onClick = {
                        val problem = validateCommand(command)
                        if (problem != null) {
                            formError = problem
                        } else {
                            val previous = CoreCommandsStore.find(command.id)
                            val saved = CoreCommandsStore.save(context, command)
                            if (saved == null) {
                                formError = "Could not save: the list is full (at most $MAX_SAVED_COMMANDS)."
                            } else {
                                // an edited command is not the old run any more, so its time would be misleading
                                if (previous != null && (previous.command != saved.command || previous.scope != saved.scope)) {
                                    lastRuns.remove(saved.id)
                                    prefs.edit().remove("last:${saved.id}").apply()
                                }
                                draft = null
                                formError = null
                            }
                        }
                    }
                ) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { draft = null; formError = null }) { Text("Cancel") } }
        )
    }

    // a ~/.shortcuts script: the exact command, then the live terminal card
    confirmShortcut?.let { script ->
        var shortcutError by remember(script.path) { mutableStateOf<String?>(null) }
        // bumped when the file changed under the dialog: re-read it and show the new command before any run
        var shortcutCheck by remember(script.path) { mutableStateOf(0) }
        // the file is checked again here (and once more on Run): the list may be older than the link
        val real = remember(script.path, shortcutCheck) { HomeScripts.trustedScript(context, script.path) }
        val command = real?.let { HomeScripts.command(it) }
        AlertDialog(
            onDismissRequest = { confirmShortcut = null },
            icon = { Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(script.label) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (command == null) {
                        Text(
                            "This script is gone, or no longer a trusted file in ~/.shortcuts, so it can't run.",
                            fontSize = 12.sp
                        )
                    } else {
                        Text("Runs exactly this command:", fontSize = 12.sp)
                        CommandBlock(command)
                        Text(
                            "Script: ${real.canonicalPath}",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    shortcutError?.let {
                        Text(it, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                    }
                }
            },
            confirmButton = {
                if (command != null) {
                    TextButton(onClick = {
                        val checked = HomeScripts.trustedScript(context, script.path)
                        val checkedCommand = checked?.let { HomeScripts.command(it) }
                        // same file and same command as shown, or nothing runs: a swapped link needs a fresh confirm
                        if (checked == null || checkedCommand == null || checkedCommand != command || checked.canonicalPath != real.canonicalPath) {
                            shortcutError = "The script changed since this was shown. Check the new command and confirm again."
                            shortcutCheck++
                        } else {
                            confirmShortcut = null
                            start(RunTarget("shortcut:${script.path}", script.label, checkedCommand))
                        }
                    }) { Text("Run") }
                } else {
                    TextButton(onClick = { confirmShortcut = null }) { Text("Close") }
                }
            },
            dismissButton = if (command != null) {
                { TextButton(onClick = { confirmShortcut = null }) { Text("Cancel") } }
            } else null
        )
    }
}

/**
 * Runs one maintenance command in the phone's local environment and returns its result.
 *
 * Unlike `LocalEnvironmentManager.executeCommandLive`, it hands the live [Process] to [onProcess],
 * so the Stop button can destroy it instead of leaving the script running behind a cancelled UI
 * job. Cancellation is rethrown (never shown as an execution error), and the process is destroyed
 * in `finally` on every path.
 */
private suspend fun runCommandLive(
    context: Context,
    command: String,
    onProcess: (Process?) -> Unit,
    onLine: (String) -> Unit
): LocalCommandResult = withContext(Dispatchers.IO) {
    val startTime = System.currentTimeMillis()
    val binDir = LocalEnvironmentManager.getBinDir(context)
    val prefixDir = LocalEnvironmentManager.getPrefixDir(context)
    val homeDir = LocalEnvironmentManager.getHomeDir(context)
    val tmpDir = LocalEnvironmentManager.getTmpDir(context)

    // without the environment there is no home folder to run in (starting the process would throw)
    if (!LocalEnvironmentManager.isTermuxInstalled(context)) {
        val msg = "❌ Error: the local environment isn't installed. Install it first, then try again."
        withContext(Dispatchers.Main) { onLine(msg) }
        return@withContext LocalCommandResult(1, msg, System.currentTimeMillis() - startTime)
    }

    val bashPath = when {
        File(binDir, "bash").exists() -> File(binDir, "bash").absolutePath
        File(prefixDir, "bin/bash").exists() -> File(prefixDir, "bin/bash").absolutePath
        File(binDir, "sh").exists() -> File(binDir, "sh").absolutePath
        else -> "sh"
    }

    val pb = ProcessBuilder(listOf(bashPath, "-c", command))
    pb.directory(homeDir)
    val env = pb.environment()
    env["PREFIX"] = prefixDir.absolutePath
    env["HOME"] = homeDir.absolutePath
    env["TMPDIR"] = tmpDir.absolutePath
    env["PATH"] = "${homeDir.absolutePath}/.local/bin:${binDir.absolutePath}:${prefixDir.absolutePath}/bin:/system/bin:/system/xbin"
    env["DEBIAN_FRONTEND"] = "noninteractive"
    env["TERM"] = "xterm-256color"
    env["COLORTERM"] = "truecolor"
    env["LANG"] = "en_US.UTF-8"

    pb.redirectErrorStream(true)
    // a failed start (e.g. the home folder deleted meanwhile) is shown in the log, not thrown at the caller
    val process = try {
        pb.start()
    } catch (e: IOException) {
        val msg = "❌ Error: could not start the command: ${e.message}"
        withContext(Dispatchers.Main) { onLine(msg) }
        return@withContext LocalCommandResult(1, msg, System.currentTimeMillis() - startTime)
    }
    try {
        withContext(Dispatchers.Main) { onProcess(process) }
        val outputBuilder = StringBuilder()
        val reader = BufferedReader(InputStreamReader(process.inputStream))
        var line: String?
        while (reader.readLine().also { line = it } != null) {
            val currentLine = line ?: continue
            outputBuilder.appendLine(currentLine)
            withContext(Dispatchers.Main) { onLine(currentLine) }
        }

        val exitCode = process.waitFor()
        // the stream can end because Stop destroyed the process: never report that as a normal run
        currentCoroutineContext().ensureActive()
        LocalCommandResult(
            exitCode = exitCode,
            output = outputBuilder.toString(),
            durationMs = System.currentTimeMillis() - startTime
        )
    } catch (e: Exception) {
        // Stop destroys the process, which can surface as an IO error: a cancelled run is not a failure
        currentCoroutineContext().ensureActive()
        val msg = "❌ Error executing command: ${e.message}"
        withContext(NonCancellable + Dispatchers.Main) { onLine(msg) }
        LocalCommandResult(1, msg, System.currentTimeMillis() - startTime)
    } finally {
        if (process.isAliveCompat) {
            runCatching { process.destroyForciblyCompat() }
        }
        withContext(NonCancellable + Dispatchers.Main) { onProcess(null) }
    }
}

/** The exact command in a monospace box, as the confirmation dialogs show it. */
@Composable
private fun CommandBlock(command: String) {
    Surface(shape = RoundedCornerShape(8.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Text(
            command,
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            fontFamily = FontFamily.Monospace,
            fontSize = 11.sp
        )
    }
}

/** The live terminal card: the command, the streamed lines and how the run ended. */
@Composable
private fun TerminalBlock(
    command: String,
    lines: List<String>,
    running: Boolean,
    stopped: Boolean,
    exitCode: Int?,
    durationMs: Long
) {
    val scroll = rememberScrollState()
    LaunchedEffect(lines.size, running) {
        withFrameNanos { }
        scroll.scrollTo(Int.MAX_VALUE)
    }
    Surface(shape = RoundedCornerShape(10.dp), color = TerminalBg) {
        Column(
            Modifier
                .fillMaxWidth()
                .heightIn(max = 240.dp)
                .verticalScroll(scroll)
                .padding(10.dp)
        ) {
            Text(
                "$ $command",
                color = TerminalCommand,
                fontFamily = FontFamily.Monospace,
                fontSize = 10.5.sp
            )
            lines.forEach { line ->
                Text(
                    line,
                    color = TerminalText,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp,
                    lineHeight = 15.sp
                )
            }
            when {
                running -> Text(
                    "…",
                    color = TerminalMuted,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp
                )

                stopped -> Text(
                    "· stopped by you",
                    color = TerminalWarn,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp
                )

                exitCode != null -> Text(
                    if (exitCode == 0) "✓ done in ${durationText(durationMs)}"
                    else "✗ exit $exitCode after ${durationText(durationMs)}",
                    color = if (exitCode == 0) TerminalOk else TerminalError,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 10.5.sp
                )
            }
        }
    }
}

private data class MaintenanceScript(
    val id: String,
    val label: String,
    /** The exact command, shown before running; null for Logs, which only opens a screen. */
    val command: String?,
    /** The generated files or copies this script can rewrite. */
    val changes: String,
    val icon: ImageVector,
    /** ~-relative path the editor opens on long-press; null for Logs. */
    val path: String?
)

/** One run in the terminal card: the id its tile records, the label and the exact command. */
private data class RunTarget(val id: String, val label: String, val command: String)

/** The add / edit form's draft; [isNew] only changes its title. */
private data class CommandDraft(val command: SavedCommand, val isNew: Boolean)

private val SCRIPTS = listOf(
    MaintenanceScript(
        id = "sync-all",
        label = "Sync all",
        command = "~/.local/bin/sync-all",
        changes = "Harness AGENTS.md copies and skill copies in ~/.config/opencode, ~/.codex, ~/.dsh and ~/.gemini, regenerated from ~/.agents.",
        icon = Icons.Outlined.Sync,
        path = ".local/bin/sync-all"
    ),
    MaintenanceScript(
        id = "sync-skills",
        label = "Sync skills",
        command = "~/.local/bin/sync-skills",
        changes = "Skill copies only: hub skills into each harness's skills folder. Harness-only skills in those folders are kept.",
        icon = Icons.Outlined.Extension,
        path = ".local/bin/sync-skills"
    ),
    MaintenanceScript(
        id = "sync-models",
        label = "Model sync",
        command = "python3 ~/helpers/sync-models.py",
        changes = "Adds OpenCode models to phone DSH, then cloud OpenCode, then cloud DSH. Add-only.",
        icon = Icons.Outlined.SmartToy,
        path = "helpers/sync-models.py"
    ),
    MaintenanceScript(
        id = "lab-bundle",
        label = "Lab bundle",
        command = "~/helpers/sync-kirino-lab-bundle.sh",
        changes = "Bundles the phone config, pushes it to kirino-lab, extracts it there, then deletes both bundle copies.",
        icon = Icons.Outlined.Archive,
        path = "helpers/sync-kirino-lab-bundle.sh"
    ),
    MaintenanceScript(
        id = "sync-agents",
        label = "Sync agent rules",
        command = "~/.agents/sync-agents",
        changes = "Agent rule copies only, from ~/.agents.",
        icon = Icons.Outlined.Rule,
        path = ".agents/sync-agents"
    ),
    MaintenanceScript(
        id = "logs",
        label = "Logs",
        command = null,
        changes = "Nothing: it only opens the server logs.",
        icon = Icons.Outlined.Terminal,
        path = null
    )
)

private fun commandScopeLabel(scope: CommandScope): String = when (scope) {
    CommandScope.PHONE -> "Phone"
    CommandScope.LAB -> "Lab"
    CommandScope.BOTH -> "Both"
}

/** An absolute or ~-relative script path as the editor opens it. */
private fun resolveScriptPath(home: File, path: String): String = when {
    path.startsWith("~/") -> File(home, path.removePrefix("~/")).absolutePath
    path.startsWith("/") -> path
    else -> File(home, path).absolutePath
}

private fun lastRunLabel(at: Long): String = if (at <= 0) "Never run" else relativeTime(at)

private fun relativeTime(at: Long): String {
    val diff = (System.currentTimeMillis() - at).coerceAtLeast(0)
    return when {
        diff < 60_000 -> "just now"
        diff < 3_600_000 -> "${diff / 60_000}m ago"
        diff < 86_400_000 -> "${diff / 3_600_000}h ago"
        diff < 7 * 86_400_000 -> "${diff / 86_400_000}d ago"
        else -> SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(at))
    }
}

private fun durationText(ms: Long): String =
    if (ms < 1000) "${ms.coerceAtLeast(0)}ms"
    else String.format(Locale.US, "%.1fs", ms / 1000.0)

private const val PREFS = "core_runs"
private const val MAX_LINES = 600

private val TerminalBg = Color(0xFF0B0D10)
private val TerminalText = Color(0xFFD6D8DE)
private val TerminalMuted = Color(0xFF8A8F98)
private val TerminalCommand = Color(0xFFA3E4B7)
private val TerminalOk = Color(0xFF34D399)
private val TerminalWarn = Color(0xFFFBBF24)
private val TerminalError = Color(0xFFF87171)
