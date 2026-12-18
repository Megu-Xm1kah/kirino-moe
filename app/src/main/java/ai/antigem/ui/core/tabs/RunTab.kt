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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Rule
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
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.ui.core.ChartCard
import ai.antigem.ui.core.CoreBadge
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.FileTile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Run tab of the Core panel (docs/right-sidebar.md, tab 5): the maintenance scripts as tiles with
 * their last run time, kept lightly in SharedPreferences.
 *
 * Nothing runs from a single tap. A tap opens a confirmation card with the exact command and the
 * generated files the script can change; only "Run" there starts it. Output streams live into a
 * terminal card through [LocalEnvironmentManager.executeCommandLive] (the app's local shell on
 * Dispatchers.IO), and the tile's last run time is recorded when the process ends. Long-pressing a
 * tile hands the script's absolute path to [onEditScript] so the host can open the editor. Logs is
 * not a script: it just calls [onOpenLogs].
 */
@Composable
fun RunTab(
    modifier: Modifier = Modifier,
    onOpenLogs: () -> Unit = {},
    onEditScript: (String) -> Unit = {}
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val home = remember(context) { CoreCatalog.home(context) }
    val prefs = remember(context) { context.getSharedPreferences(PREFS, Context.MODE_PRIVATE) }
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

    fun start(script: MaintenanceScript) {
        val command = script.command ?: return
        if (running) return
        job = scope.launch {
            running = true
            stopped = false
            exitCode = null
            durationMs = 0L
            outputFor = script
            lines.clear()
            try {
                val result = LocalEnvironmentManager.executeCommandLive(context, command) { line ->
                    lines.add(line)
                    while (lines.size > MAX_LINES) lines.removeAt(0)
                }
                exitCode = result.exitCode
                durationMs = result.durationMs
            } catch (e: CancellationException) {
                stopped = true
                throw e
            } finally {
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
                        TextButton(onClick = { job?.cancel() }) {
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
