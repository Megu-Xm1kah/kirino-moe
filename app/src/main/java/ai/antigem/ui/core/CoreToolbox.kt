package ai.antigem.ui.core

import ai.antigem.data.core.*
import ai.antigem.i18n.L
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.agents.AgentMark
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.collapse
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
    previewOnly: Boolean = false,
    commands: @Composable (String) -> Unit
) {
    val context = LocalContext.current.applicationContext
    var tab by remember { mutableStateOf(Tool.Files) }
    var commandFilter by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup()
        .padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        for (tool in Tool.values()) {
            CoreChoice(tab == tool, when (tool) {
                Tool.Files -> L.workspacePanel.files
                Tool.Memory -> L.workspacePanel.memory
                Tool.Commands -> L.workspacePanel.run
                Tool.Project -> L.workspacePanel.workspace
            }, when (tool) {
                Tool.Files -> Icons.Outlined.Folder
                Tool.Memory -> Icons.Outlined.Bookmarks
                Tool.Commands -> Icons.Outlined.Terminal
                Tool.Project -> Icons.Outlined.Dashboard
            }) { commandFilter = ""; tab = tool }
        }
    }
    if (tab == Tool.Commands) {
        if (previewOnly) CoreCommands(commandFilter, previewOnly = true)
        else commands(commandFilter)
        return
    }
    var machine by remember { mutableStateOf(CoreScope.PHONE) }
    var query by remember(tab, machine) { mutableStateOf("") }
    var directory by remember(tab, machine) { mutableStateOf<String?>(null) }
    val trail = remember(tab, machine) { mutableStateListOf<String>() }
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
                    for (name in listOf("AGENTS.md", "README.md", "INDEX.md", "MEMORY.md", "PLAN.md", "STATE.md", "CLAUDE.md", "GEMINI.md",
                        "docs/INDEX.md", "docs/SPEC.md", "docs/MAP.md", "docs/STATE.md", "docs/GOTCHAS.md",
                        "docs/PLAN-WORKSPACE-2026-12-28.md", "docs/CORE-TOOLBOX.md", "docs/DRAWER-FOCUS.md", "docs/COMPANION-AND-CHAT.md")) {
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
        key(root, previewOnly) { ProjectActivity(root, previewOnly) }
        return
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()).selectableGroup()) {
            for (target in CoreScope.values()) {
                CoreChoice(machine == target,
                    if (target == CoreScope.PHONE) L.workspacePanel.phone else L.workspacePanel.lab
                ) { machine = target }
            }
        }
        IconButton(agents, enabled = !previewOnly) { Icon(Icons.Outlined.Groups, L.workspacePanel.agents, Modifier.size(20.dp)) }
        IconButton(logs, enabled = !previewOnly) { Icon(Icons.Outlined.ReceiptLong, L.workspacePanel.logs, Modifier.size(20.dp)) }
    }
    val folder = directory.takeUnless { previewOnly }
    val source = machine
    val metadata = remember(catalog, source) {
        catalog.mapNotNull { item -> item.pathFor(source)?.let { it to item } }.toMap()
    }
    val pinnedPaths = remember(pins, source) { pins.filter { it.scope == source }.map { it.path }.toSet() }
    val folded = remember(source, tab) { mutableStateMapOf<String, Boolean>() }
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
    key(folder, source, tab, root, previewOnly) {
        var listing by remember { mutableStateOf(if (folder == null) rows else emptyList()) }
        var loading by remember { mutableStateOf(folder != null) }
        var failed by remember { mutableStateOf(false) }
        if (folder != null) {
            fun backTo(index: Int) {
                while (trail.size > index + 1) trail.removeAt(trail.lastIndex)
                directory = trail.lastOrNull()
                query = ""
            }
            androidx.activity.compose.BackHandler { backTo(trail.lastIndex - 1) }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
                TextButton({ backTo(-1) }) { Text(L.workspacePanel.core) }
                trail.forEachIndexed { index, path ->
                    TextButton({ backTo(index) }) { Text("› " + path.trimEnd('/').substringAfterLast('/')) }
                }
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
        CoreSearch(query, if (folder == null && source == CoreScope.PHONE)
            L.workspacePanel.filter else L.workspacePanel.search, Modifier.padding(horizontal = 12.dp)) { query = it }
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
        val sections = remember(matches, metadata, pinnedPaths, folder, tab, term) {
            matches.groupBy { row ->
                val entry = metadata[row.path]
                when {
                    folder != null || term.isNotEmpty() -> ""
                    row.path in pinnedPaths -> "pinned"
                    entry == null -> "workspace"
                    else -> listOf("agy", "opencode", "codex", "dsh", "claude")
                        .firstOrNull { entry.id.substringAfter('.').contains(it, true) } ?: entry.group.name
                }
            }
        }
        LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(12.dp)) {
            if (!previewOnly && root != null && folder == null && tab == Tool.Files && source == CoreScope.PHONE && term.length >= 2) item {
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
            for ((section, entries) in sections) {
            val closed = folded[section] ?: (section == "GENERATED" || section == "SYNC_TOOLING")
            if (section.isNotEmpty()) item(key = "section:$section") {
                CoreSection(section, entries.size, closed) { folded[section] = !closed }
            }
            if (closed) continue
            items(entries, key = { it.path }) { row ->
                val pinned = row.path in pinnedPaths
                val entry = metadata[row.path]
                val isFolder = row.kind == CoreEntryKind.FOLDER
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Icon(when {
                        entry?.hasKeys == true -> Icons.Outlined.Lock
                        isFolder -> Icons.Outlined.Folder
                        else -> Icons.Outlined.Description
                    }, null, Modifier.padding(end = 10.dp).size(19.dp), tint = MaterialTheme.colorScheme.primary)
                    Column(Modifier.weight(1f).clickable(enabled = !previewOnly) {
                        if (isFolder) {
                            query = ""
                            trail.add(row.path)
                            directory = row.path
                        } else open(row.path, source, false)
                    }.padding(vertical = 8.dp)) {
                        Text(row.label + if (isFolder) "  ›" else "", maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall)
                        val role = when (entry?.roleFor(source)) {
                            CoreRole.SOURCE -> L.workspacePanel.sourceRole
                            CoreRole.GENERATED -> L.workspacePanel.generatedRole
                            CoreRole.LIVE -> L.workspacePanel.liveRole
                            CoreRole.COPY -> L.workspacePanel.copyRole
                            null -> ""
                        }
                        if (entry != null) Text(if (entry.hasKeys) "$role · ${L.workspacePanel.sensitive}" else role,
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        Text(if (source == CoreScope.PHONE) row.path.replaceFirst(home.absolutePath, "~") else row.path,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    IconButton({
                        if (pinned) CorePinnedStore.remove(row.path, source)
                        else CorePinnedStore.add(row.path, row.label, row.kind, source)
                    }, enabled = !previewOnly) { Icon(if (pinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        if (pinned) L.workspacePanel.unpin else L.workspacePanel.pin,
                        Modifier.size(18.dp), tint = if (pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline) }
                }
                }
            }
        }
    }
}

@Composable
private fun CoreSection(id: String, count: Int, closed: Boolean, toggle: () -> Unit) {
    val agent = when (id) {
        "agy" -> AgentKind.AGY
        "opencode" -> AgentKind.OPENCODE
        "codex" -> AgentKind.CODEX
        "dsh" -> AgentKind.DSH
        "claude" -> AgentKind.CLAUDE
        else -> null
    }
    val title = when (id) {
        "agy" -> "Antigravity"
        "opencode" -> "OpenCode"
        "codex" -> "Codex"
        "dsh" -> "DeepSeek Harness"
        "claude" -> "Claude Code"
        "pinned" -> L.workspacePanel.pinnedGroup
        "workspace" -> L.workspacePanel.workspace
        "RULES" -> L.workspacePanel.rulesGroup
        "MEMORY" -> L.workspacePanel.memory
        "SYNC_TOOLING" -> L.workspacePanel.syncGroup
        "SKILLS_COMMANDS" -> L.workspacePanel.toolsGroup
        "GENERATED" -> L.workspacePanel.copiesGroup
        else -> L.workspacePanel.configGroup
    }
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().semantics {
        if (closed) expand { toggle(); true } else collapse { toggle(); true }
    }.clickable(onClick = toggle)
        .heightIn(min = 48.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (agent != null) AgentMark(agent, size = 20.dp)
        Text(title, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge,
            color = colors.onSurfaceVariant)
        Text(count.toString(), style = MaterialTheme.typography.labelSmall, color = colors.primary)
        HorizontalDivider(Modifier.weight(1f), thickness = 0.dp, color = colors.outline.copy(alpha = .32f))
        Icon(if (closed) Icons.Outlined.ExpandMore else Icons.Outlined.ExpandLess, null,
            Modifier.size(18.dp), tint = colors.onSurfaceVariant)
    }
}

@Composable
private fun CoreChoice(selected: Boolean, label: String, icon: ImageVector? = null, click: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tint = if (selected) colors.primary else colors.onSurfaceVariant
    Row(Modifier.heightIn(min = 48.dp).clip(RoundedCornerShape(14.dp))
        .background(if (selected) colors.primary.copy(alpha = .13f) else Color.Transparent)
        .selectable(selected, role = Role.Tab, onClick = click).padding(horizontal = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(5.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) Icon(icon, null, Modifier.size(17.dp), tint = tint)
        Text(label, style = MaterialTheme.typography.labelMedium, color = tint, maxLines = 1)
    }
}

@Composable
internal fun CoreSearch(value: String, hint: String, modifier: Modifier = Modifier, change: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val fill = colors.onSurface.copy(alpha = .055f)
    TextField(value, change, modifier.fillMaxWidth(), singleLine = true,
        shape = RoundedCornerShape(16.dp), textStyle = MaterialTheme.typography.bodyMedium,
        colors = TextFieldDefaults.colors(focusedContainerColor = fill, unfocusedContainerColor = fill,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
        placeholder = { Text(hint, style = MaterialTheme.typography.bodyMedium) },
        leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(19.dp)) },
        trailingIcon = if (value.isEmpty()) null else ({
            IconButton({ change("") }) { Icon(Icons.Outlined.Close, L.common.close, Modifier.size(18.dp)) }
        }))
}
