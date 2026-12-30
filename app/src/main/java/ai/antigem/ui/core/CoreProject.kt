package ai.antigem.ui.core

import ai.antigem.data.core.*
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.i18n.L
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.*

internal data class ProjectMatches(val rows: List<CorePin>, val truncated: Boolean)

internal suspend fun searchProject(path: String, query: String): ProjectMatches = withContext(Dispatchers.IO) {
    val root = File(path)
    val matches = mutableListOf<CorePin>()
    val skip = setOf("node_modules", "build", "target", "dist", "out", "vendor")
    var visited = 0
    var remaining = 2_000_000L
    var limited = false
    val files = root.walkTopDown().maxDepth(18).onEnter {
        it == root || (!it.name.startsWith(".") && it.name !in skip && it.canonicalFile == it &&
            !CoreCatalog.isNeverListed(it.path, CoreScope.PHONE))
    }
    for (file in files) {
        ensureActive()
        if (++visited > 12000 || matches.size >= 80) { limited = true; break }
        if (file == root || file.name.startsWith(".") || file.canonicalFile != file ||
            CoreCatalog.isNeverListed(file.path, CoreScope.PHONE)) continue
        val directory = file.isDirectory
        var label = file.name
        if (!label.contains(query, true)) {
            if (directory || !file.extension.equals("md", true) || !file.isFile) continue
            val bytes = file.length()
            if (bytes > minOf(remaining, 128_000L)) { limited = true; continue }
            remaining -= bytes
            val heading = runCatching {
                file.useLines { lines -> lines.firstOrNull { it.startsWith("#") && it.contains(query, true) } }
            }.getOrNull() ?: continue
            label += " · " + heading.take(90)
        }
        matches += CorePin(file.path, label, if (directory) CoreEntryKind.FOLDER else CoreEntryKind.FILE, CoreScope.PHONE)
    }
    ProjectMatches(matches.sortedByDescending { it.label.equals(query, true) }, limited)
}

@Composable
internal fun ProjectActivity(project: String?, previewOnly: Boolean = false) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var repo by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var workflow by remember { mutableStateOf("") }
    val error = L.workspacePanel.unavailable
    val empty = L.workspacePanel.noRuns
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(L.workspacePanel.workspace, style = MaterialTheme.typography.labelLarge)
        Text(project ?: L.workspacePanel.noProject, style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (project != null) {
            TextButton(onClick = {
                busy = true
                scope.launch {
                    try {
                        val result = LocalEnvironmentManager.executeCommand(
                            command = "git --no-optional-locks status --short --branch --untracked-files=normal",
                            workingDir = project, context = context, timeoutSeconds = 10L)
                        status = if (result.exitCode == 0) result.output.lineSequence().take(60).joinToString("\n") else error
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { status = error }
                    finally { busy = false }
                }
            }, enabled = !previewOnly && !busy) { Text(L.workspacePanel.changes) }
            if (status.isNotEmpty()) Text(status, style = MaterialTheme.typography.bodySmall)
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = .25f))
        OutlinedTextField(repo, { repo = it }, label = { Text(L.workspacePanel.repo) },
            modifier = Modifier.fillMaxWidth(), singleLine = true, enabled = !busy && !previewOnly)
        TextButton(onClick = {
            busy = true
            scope.launch {
                try {
                    CiStatusSource.init(context)
                    workflow = when (val run = CiStatusSource.latest(repo.trim())) {
                        is CiStatus.Run -> listOfNotNull(run.workflow, run.branch, run.conclusion ?: run.status).joinToString(" · ")
                        CiStatus.NoRuns -> empty
                        else -> error
                    }
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { workflow = error }
                finally { busy = false }
            }
        }, enabled = !previewOnly && !busy && repo.contains('/')) { Text(L.workspacePanel.ci) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (workflow.isNotEmpty()) Text(workflow)
    }
}
