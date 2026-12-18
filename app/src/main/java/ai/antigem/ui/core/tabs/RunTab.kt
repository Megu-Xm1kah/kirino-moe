package ai.antigem.ui.core.tabs

import android.content.Context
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
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Rule
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.core.CoreCatalog
import ai.antigem.data.core.CoreScope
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

    var confirm by remember { mutableStateOf<MaintenanceScript?>(null) }
    var outputFor by remember { mutableStateOf<MaintenanceScript?>(null) }
    val lines = remember { mutableStateListOf<String>() }
    var running by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var exitCode by remember { mutableStateOf<Int?>(null) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var job by remember { mutableStateOf<Job?>(null) }
    var process by remember { mutableStateOf<Process?>(null) }

    fun stop() {
        job?.cancel()
        process?.let { p -> runCatching { p.destroyForciblyCompat() } }
        process = null
    }

    fun start(script: MaintenanceScript) {
        val command = script.command ?: return
        if (running || phoneOnly) return
        job = coroutineScope.launch {
            running = true
            stopped = false
            exitCode = null
            durationMs = 0L
            outputFor = script
            lines.clear()
            try {
                val result = runCommandLive(
                    context = context,
                    command = command,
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
                lastRuns[script.id] = at
                prefs.edit().putLong("last:${script.id}", at).apply()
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

        outputFor?.let { script ->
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
                title = "Output · ${script.label}",
                summary = status,
                summaryColor = statusColor
            ) {
                TerminalBlock(
                    command = script.command.orEmpty(),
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
                    start(script)
                }) { Text("Run") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } }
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
