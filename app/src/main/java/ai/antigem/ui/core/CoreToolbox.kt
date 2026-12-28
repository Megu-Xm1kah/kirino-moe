package ai.antigem.ui.core

import ai.antigem.data.core.*
import ai.antigem.i18n.L
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private enum class Tool { Files, Memory, Commands, Project }

@Composable
internal fun CoreToolbox(
    project: String?,
    agents: () -> Unit,
    logs: () -> Unit,
    open: (String, CoreScope, Boolean) -> Unit,
    commands: @Composable (String) -> Unit
) {
    val context = LocalContext.current.applicationContext
    var tab by remember { mutableStateOf(Tool.Files) }
    var commandFilter by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        for (tool in Tool.values()) {
            FilterChip(tab == tool, { commandFilter = ""; tab = tool }, { Text(when (tool) {
                Tool.Project -> L.workspacePanel.workspace
                Tool.Files -> L.workspacePanel.files
                Tool.Memory -> L.workspacePanel.memory
                Tool.Commands -> L.workspacePanel.run
            }) })
        }
    }
    if (tab == Tool.Commands) {
        commands(commandFilter)
        return
    }
    var machine by remember { mutableStateOf(CoreScope.PHONE) }
    var query by remember(tab, machine) { mutableStateOf("") }
    var directory by remember(tab, machine) { mutableStateOf<String?>(null) }
    val home = remember(context) { CoreCatalog.home(context) }
    val catalog = remember(home) { CoreCatalog.entries(home) }
    val pins by CorePinnedStore.pins.collectAsState()
    val shortcuts by CoreCommandsStore.commands.collectAsState()
    LaunchedEffect(context) { withContext(Dispatchers.IO) { CoreCommandsStore.init(context) } }
    LaunchedEffect(context) { withContext(Dispatchers.IO) { CorePinnedStore.init(context) } }
    val localProject by produceState<List<CorePin>>(emptyList(), project, home) {
        value = emptyList()
        value = withContext(Dispatchers.IO) {
            runCatching {
                val root = project?.let { File(it).canonicalFile }
                if (root == null || !root.path.startsWith(home.canonicalPath + "/") || !root.isDirectory ||
                    CoreCatalog.isNeverListed(root.path, CoreScope.PHONE)) emptyList()
                else buildList {
                    add(CorePin(root.path, root.name, CoreEntryKind.FOLDER, CoreScope.PHONE))
                    for (name in listOf("AGENTS.md", "README.md", "INDEX.md", "MEMORY.md", "PLAN.md", "STATE.md", "CLAUDE.md", "GEMINI.md")) {
                        val file = File(root, name)
                        if (file.isFile && file.canonicalFile == file) {
                            add(CorePin(file.path, name, CoreEntryKind.FILE, CoreScope.PHONE))
                        }
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
    val root = localProject.firstOrNull()?.path
    if (tab == Tool.Project) {
        key(root) { ProjectActivity(root) }
        return
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        for (target in CoreScope.values()) {
            FilterChip(machine == target, { machine = target }, {
                Text(if (target == CoreScope.PHONE) L.workspacePanel.phone else L.workspacePanel.lab)
            })
            Spacer(Modifier.width(6.dp))
        }
        TextButton(agents) { Text(L.workspacePanel.agents) }
        TextButton(logs) { Text(L.workspacePanel.logs) }
    }
    val folder = directory
    val source = machine
    val rows = remember(pins, catalog, tab, source, localProject) {
        buildList<CorePin> {
            if (tab == Tool.Files) {
                addAll(pins.filter { it.scope == source })
                if (source == CoreScope.PHONE) addAll(localProject)
            }
            for (item in catalog) {
                if (tab == Tool.Memory && item.group != CoreGroup.MEMORY) continue
                val path = item.pathFor(source) ?: continue
                add(CorePin(path, item.label, item.kind, source))
            }
        }.filterNot { CoreCatalog.isNeverListed(it.path, source) }.distinctBy { it.path }
    }
    key(folder, source, tab, root) {
        var listing by remember { mutableStateOf(if (folder == null) rows else emptyList()) }
        var loading by remember { mutableStateOf(folder != null) }
        var failed by remember { mutableStateOf(false) }
        if (folder != null) {
            androidx.activity.compose.BackHandler { directory = null }
            TextButton({ directory = null }, Modifier.fillMaxWidth()) {
                Text("‹  $folder", maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            LaunchedEffect(folder, source) {
                val result = withContext(Dispatchers.IO) {
                    CoreStatus.source(source).list(folder).map { page ->
                        page.entries.asSequence().filterNot {
                            it.symlink || CoreCatalog.isNeverListed(it.path, source)
                        }.map {
                            CorePin(it.path, it.name, if (it.isDir) CoreEntryKind.FOLDER else CoreEntryKind.FILE, source)
                        }.distinctBy { it.path }.toList()
                    }
                }
                listing = result.getOrNull().orEmpty()
                failed = result.isFailure
                loading = false
            }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            singleLine = true, placeholder = { Text(if (folder == null && source == CoreScope.PHONE)
                L.workspacePanel.filter else L.workspacePanel.search) })
        val data = if (folder == null) rows else listing
        val term = query.trim()
        var deep by remember(term) { mutableStateOf(false) }
        var result by remember(term) { mutableStateOf<ProjectMatches?>(null) }
        var scanError by remember(term) { mutableStateOf(false) }
        if (deep && root != null) LaunchedEffect(term, root) {
            try { result = searchProject(root, term) }
            catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
            catch (_: Exception) { scanError = true }
            finally { deep = false }
        }
        val matches = remember(data, term, result) {
            (data.filter { it.label.contains(term, true) || it.path.contains(term, true) } +
                result?.rows.orEmpty()).distinctBy { it.path }.sortedByDescending { it.label.equals(term, true) }
        }
        val hits = if (source == CoreScope.PHONE && folder == null && term.isNotEmpty())
            shortcuts.filter { it.scope == CommandScope.PHONE && it.label.contains(term, true) } else emptyList()
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
            if (root != null && folder == null && tab == Tool.Files && source == CoreScope.PHONE && term.length >= 2) item {
                TextButton({ scanError = false; deep = !deep }) {
                    Text(if (deep) L.workspacePanel.stop else L.workspacePanel.deep)
                }
                if (deep) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (scanError) Text(L.workspacePanel.failed)
                if (result?.truncated == true) Text(L.workspacePanel.limit)
            }
            if (hits.isNotEmpty()) item {
                Text(L.workspacePanel.matches)
                hits.take(5).forEach { hit ->
                    TextButton({ commandFilter = hit.label; tab = Tool.Commands }) { Text(hit.label) }
                }
            }
            if (loading) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (matches.isEmpty() && hits.isEmpty() && !deep) item { Text(if (failed) L.workspacePanel.failed else L.workspacePanel.empty) }
            items(matches, key = { it.path }) { row ->
                val pinned = pins.any { it.scope == source && it.path == row.path }
                val isFolder = row.kind == CoreEntryKind.FOLDER
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).clickable {
                        if (isFolder) {
                            query = ""
                            directory = row.path
                        } else open(row.path, source, false)
                    }.padding(vertical = 12.dp)) {
                        Text(row.label + if (isFolder) "  ›" else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        Text(row.path, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TextButton({
                        if (pinned) CorePinnedStore.remove(row.path, source)
                        else CorePinnedStore.add(row.path, row.label, row.kind, source)
                    }) { Text(if (pinned) L.workspacePanel.unpin else L.workspacePanel.pin) }
                }
            }
        }
    }
}
