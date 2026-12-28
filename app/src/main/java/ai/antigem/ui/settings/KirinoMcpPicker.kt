package ai.antigem.ui.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SmartToy
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TriStateCheckbox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.data.remote.KirinoMcpAccess
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.ThemeColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The same icon for the same server everywhere in the picker (a group header). */
private fun iconFor(server: String): ImageVector = when (server) {
    "app_mcp" -> Icons.Outlined.Apps
    "chat_mcp" -> Icons.Outlined.ChatBubbleOutline
    "files_mcp" -> Icons.Outlined.Folder
    "browser_mcp" -> Icons.Outlined.Language
    "terminal_mcp" -> Icons.Outlined.Terminal
    "theme_mcp" -> Icons.Outlined.Palette
    "language_mcp" -> Icons.Outlined.Translate
    "team_mcp" -> Icons.Outlined.Groups
    "automation_mcp" -> Icons.Outlined.Schedule
    "agents_mcp" -> Icons.Outlined.SmartToy
    "x11_mcp" -> Icons.Outlined.DesktopWindows
    "mcp_mcp" -> Icons.Outlined.Extension
    else -> Icons.Outlined.Hub
}

/** The picker's name for a tool group, with defaults for groups that have no preset tile. */
internal fun kirinoGroupTitle(server: String, sectionTitles: Map<String, String>): String =
    sectionTitles[server] ?: when (server) {
        "chat_mcp" -> L.settings.kirinoMcp.chatGroup
        "app_mcp" -> L.settings.kirinoMcp.appGroup
        "files_mcp" -> L.common.files
        "team_mcp" -> L.common.teams
        "agents_mcp" -> L.settings.dialog.agents
        "automation_mcp" -> L.settings.kirinoMcp.automationGroup
        "x11_mcp" -> L.settings.kirinoMcp.x11Group
        "mcp_mcp" -> L.settings.kirinoMcp.mcpManagerGroup
        else -> server
    }

/** Names of the groups that have tools on, biggest group first, for the hero card's summary line. */
internal fun activeKirinoGroups(allowed: Set<String>, sectionTitles: Map<String, String>): List<String> =
    allowed.groupBy { it.substringBefore('/') }.entries
        .sortedByDescending { it.value.size }
        .map { (server, _) -> kirinoGroupTitle(server, sectionTitles) }

/** One idea, one colored pill: what a tool does, where, and whether it is private. */
@Composable
private fun ToolTags(tool: KirinoMcpAccess.Tool) {
    val windowColors = LocalWindowColors.current
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TagPill(if (tool.readOnly) "Reads" else "Writes", if (tool.readOnly) windowColors.accentTeal else windowColors.warning)
        TagPill((tool.surface ?: "app").replaceFirstChar { it.uppercase() }, surfaceColor(tool.surface ?: "app", windowColors))
        if (tool.sensitive) TagPill("Private", MaterialTheme.colorScheme.error)
    }
}

/** The color of a surface, so the same word has the same color everywhere. */
private fun surfaceColor(surface: String, colors: ThemeColors): Color = when (surface) {
    "chats" -> colors.accentPink
    "screen" -> colors.accentAlt
    else -> colors.accentIndigo
}

@Composable
private fun TagPill(label: String, color: Color, count: Int? = null) {
    Surface(shape = RoundedCornerShape(5.dp), color = color.copy(alpha = 0.14f)) {
        Text(
            if (count == null) label else "$label $count",
            fontSize = 9.sp, fontWeight = FontWeight.SemiBold, color = color,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

internal fun canConfigureKirinoMcp(): Boolean = with(AuthPreferences) {
    !currentRemoteMode && isLoopbackHost(hostOf(currentBridgeHttpUrl))
}

/** One group row: its tools filtered by the search, and how many of them are on. */
private data class KirinoGroup(val server: String, val tools: List<KirinoMcpAccess.Tool>, val enabled: Int)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun KirinoMcpPicker(
    profile: KirinoMcpAccess.Profile,
    sectionTitles: Map<String, String>,
    connect: suspend (url: String, key: String) -> Result<Unit>,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val labels = L.settings.kirinoMcp
    var catalog by remember(profile) { mutableStateOf<KirinoMcpAccess.Catalog?>(null) }
    var selected by remember(profile) { mutableStateOf(KirinoMcpAccess.allowed(context, profile)) }
    var expanded by remember(profile) { mutableStateOf<Set<String>>(emptySet()) }
    var query by remember(profile) { mutableStateOf("") }
    var failure by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    var retry by remember { mutableStateOf(0) }
    var compactMode by remember(profile) { mutableStateOf(KirinoMcpAccess.isCompactMode(context, profile)) }

    LaunchedEffect(profile, retry) {
        failure = null
        try {
            catalog = withContext(Dispatchers.IO) { AndroidLocalBridgeServer.instance.kirinoMcpCatalog() }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            failure = e.message ?: labels.loading
        }
    }
    val allTools = catalog?.tools.orEmpty()
    val groups = remember(catalog) { allTools.groupBy { it.server } }
    val visibleIds = remember(catalog) { allTools.map { it.id }.toSet() }
    // strictly opt-in groups (mcp_mcp) are never turned on by a bulk grant: pick the group or a tool explicitly
    val bulkIds = remember(catalog) { allTools.filter { it.server !in KirinoMcpAccess.OPT_IN_SERVERS }.map { it.id }.toSet() }
    val readOnlyIds = remember(catalog) { allTools.filter { it.readOnly && it.server !in KirinoMcpAccess.OPT_IN_SERVERS }.map { it.id }.toSet() }
    val appControlIds = remember(catalog) { allTools.filter { !it.sensitive }.map { it.id }.toSet() }
    val orchestratorIds = remember(catalog) {
        allTools.filter { it.server in KirinoMcpAccess.ORCHESTRATOR_SERVERS }.map { it.id }.toSet()
    }
    fun matches(tool: KirinoMcpAccess.Tool) = query.isBlank() ||
        tool.name.contains(query, ignoreCase = true) || tool.description.contains(query, ignoreCase = true)
    // Groups with tools on come first, the fullest first, so the useful ones are not buried under empty ones.
    // Sorted once per catalog: re-sorting on every tap would yank a group away while the user picks its tools.
    val groupOrder = remember(catalog) {
        groups.entries.sortedWith(
            compareByDescending<Map.Entry<String, List<KirinoMcpAccess.Tool>>> { entry ->
                entry.value.count { it.id in selected } > 0
            }
                .thenByDescending { entry -> entry.value.count { it.id in selected } }
                .thenBy { it.key }
        ).map { it.key }
    }
    val groupRows = groupOrder.mapNotNull { server ->
        val tools = groups[server].orEmpty()
        val shown = tools.filter { matches(it) }
        if (shown.isEmpty() && query.isNotBlank()) null
        else KirinoGroup(server, shown, shown.count { it.id in selected })
    }
    Dialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier.fillMaxSize().imePadding(),
            color = MaterialTheme.colorScheme.background
        ) {
            Column(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        Icons.Outlined.Apps, null, tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(labels.title, fontWeight = FontWeight.Bold, fontSize = 18.sp)
                        Text(
                            labels.coverage((selected intersect visibleIds).size, visibleIds.size),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    IconButton(enabled = !saving, onClick = onDismiss) {
                        Icon(Icons.Filled.Close, L.common.close)
                    }
                }
                Text(
                    labels.coverageDescription,
                    fontSize = 11.5.sp, lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(top = 2.dp)
                )
                // Compact MCP mode: expose 3 meta-tools (search / call / batch) instead of every full schema.
                Row(
                    Modifier.fillMaxWidth().padding(top = 6.dp)
                        .toggleable(compactMode, enabled = !saving, role = Role.Switch) { on ->
                            compactMode = on
                            KirinoMcpAccess.setCompactMode(context, profile, on)
                        }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Compact mode (search + batch)",
                            fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            "Expose 3 meta-tools instead of all schemas (best for OpenCode & Cloud DSH)",
                            fontSize = 11.sp, lineHeight = 14.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    Switch(checked = compactMode, onCheckedChange = null, enabled = !saving)
                }
                failure?.let {
                    Text(
                        it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp,
                        modifier = Modifier.padding(top = 6.dp)
                    )
                }
                if ((catalog == null && failure == null) || saving) {
                    Text(L.common.loading, modifier = Modifier.padding(top = 8.dp))
                }
                if (catalog != null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(labels.search) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                    // one line, so the tool list keeps the room: select all, clear, and the two presets with counts
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val compact = Modifier.heightIn(min = 28.dp)
                        TextButton(
                            enabled = !saving, onClick = { selected = bulkIds },
                            contentPadding = PaddingValues(horizontal = 6.dp), modifier = compact
                        ) { Text(labels.selectAll, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
                        TextButton(
                            enabled = !saving, onClick = { selected = emptySet() },
                            contentPadding = PaddingValues(horizontal = 6.dp), modifier = compact
                        ) { Text(labels.clearAll, style = MaterialTheme.typography.labelLarge, maxLines = 1) }
                        TextButton(
                            enabled = !saving, onClick = { selected = readOnlyIds },
                            contentPadding = PaddingValues(horizontal = 6.dp), modifier = compact
                        ) { Text("${labels.readOnly} ${readOnlyIds.size}", style = MaterialTheme.typography.labelLarge, maxLines = 1) }
                        TextButton(
                            enabled = !saving, onClick = { selected = appControlIds },
                            contentPadding = PaddingValues(horizontal = 6.dp), modifier = compact
                        ) { Text("${labels.appControl} ${appControlIds.size}", style = MaterialTheme.typography.labelLarge, maxLines = 1) }
                    }
                    LazyColumn(
                        modifier = Modifier.weight(1f).fillMaxWidth().padding(top = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        // The featured one-tap bundle, first and scrolling with the groups, hidden while searching.
                        if (query.isBlank() && orchestratorIds.isNotEmpty()) {
                            item(key = "orchestrator_preset") {
                                OrchestratorTemplateCard(
                                    toolCount = orchestratorIds.size,
                                    active = selected == orchestratorIds,
                                    enabled = !saving,
                                    onClick = { selected = orchestratorIds }
                                )
                            }
                        }
                        items(groupRows, key = { it.server }) { group ->
                            KirinoGroupCard(
                                group = group,
                                title = kirinoGroupTitle(group.server, sectionTitles),
                                selected = selected,
                                expanded = group.server in expanded || query.isNotBlank(),
                                saving = saving,
                                onExpand = {
                                    expanded = if (group.server in expanded) expanded - group.server else expanded + group.server
                                },
                                onGroupToggle = { on ->
                                    val ids = group.tools.map { it.id }.toSet()
                                    if (on && group.server in KirinoMcpAccess.OPT_IN_SERVERS) {
                                        // strictly opt-in: the group switch opens the group, it never grants all its tools
                                        expanded = expanded + group.server
                                    } else {
                                        selected = if (on) selected + ids else selected - ids
                                    }
                                },
                                onToolToggle = { id, on ->
                                    selected = if (on) selected + id else selected - id
                                }
                            )
                        }
                        if (query.isNotBlank() && groupRows.isEmpty()) {
                            item { Text(labels.noMatches, style = MaterialTheme.typography.bodySmall) }
                        }
                        catalog?.unavailable?.forEach { group ->
                            item(key = "unavailable-${group.server}") {
                                Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                                    Text(
                                        kirinoGroupTitle(group.server, sectionTitles),
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    Text(labels.unavailable, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    Text(group.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                } else {
                    Spacer(Modifier.weight(1f))
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 8.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(enabled = !saving, onClick = onDismiss) { Text(L.common.close) }
                    Spacer(Modifier.width(8.dp))
                    if (catalog == null && failure != null) {
                        TextButton(onClick = { retry++ }) { Text(L.common.retry) }
                    } else {
                        Button(enabled = catalog != null && !saving, onClick = {
                            saving = true
                            scope.launch {
                                val previous = KirinoMcpAccess.allowed(context, profile)
                                val grants = selected intersect visibleIds
                                var connected = false
                                var applied = false
                                try {
                                    if (!canConfigureKirinoMcp()) {
                                        failure = labels.localOnly
                                        return@launch
                                    }
                                    KirinoMcpAccess.save(context, profile, grants)
                                    applied = true
                                    connect(KirinoMcpAccess.url(profile), KirinoMcpAccess.credential(context, profile))
                                        .onSuccess { connected = true; onDismiss() }
                                        .onFailure {
                                            failure = it.message ?: labels.loading
                                        }
                                } finally {
                                    if (applied && !connected) KirinoMcpAccess.save(context, profile, previous intersect grants)
                                    saving = false
                                }
                            }
                        }) { Text(if (saving) L.common.saving else L.common.save) }
                    }
                }
            }
        }
    }
}

/** A group header (icon, name, on/total, group toggle, chevron) and, when open, its tier summary and tools. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun KirinoGroupCard(
    group: KirinoGroup,
    title: String,
    selected: Set<String>,
    expanded: Boolean,
    saving: Boolean,
    onExpand: () -> Unit,
    onGroupToggle: (Boolean) -> Unit,
    onToolToggle: (String, Boolean) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val tools = group.tools
    val state = when {
        group.enabled == 0 -> ToggleableState.Off
        group.enabled == tools.size -> ToggleableState.On
        else -> ToggleableState.Indeterminate
    }
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().padding(start = 10.dp, end = 2.dp, top = 2.dp, bottom = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    iconFor(group.server), null,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    modifier = Modifier.size(18.dp)
                )
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        "${group.enabled}/${tools.size}",
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                TriStateCheckbox(
                    state = state,
                    onClick = { onGroupToggle(state != ToggleableState.On) },
                    enabled = !saving,
                    // TalkBack: which group this turns on or off
                    modifier = Modifier.semantics { contentDescription = title }
                )
                IconButton(onClick = onExpand) {
                    Icon(
                        if (expanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                        if (expanded) L.settings.kirinoMcp.hideTools else L.settings.kirinoMcp.showTools,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
            if (expanded) {
                FlowRow(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    val reads = tools.count { it.readOnly }
                    if (reads > 0) TagPill("Reads", windowColors.accentTeal, reads)
                    if (tools.size > reads) TagPill("Writes", windowColors.warning, tools.size - reads)
                    tools.groupBy { it.surface ?: "app" }.entries.sortedBy { it.key }
                        .forEach { (surface, list) ->
                            TagPill(surface.replaceFirstChar { it.uppercase() }, surfaceColor(surface, windowColors), list.size)
                        }
                    val hidden = tools.count { it.sensitive }
                    if (hidden > 0) TagPill("Private", MaterialTheme.colorScheme.error, hidden)
                }
                HorizontalDivider(
                    modifier = Modifier.padding(top = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant
                )
                tools.forEach { tool ->
                    val checked = tool.id in selected
                    Row(
                        Modifier.fillMaxWidth()
                            .toggleable(checked, enabled = !saving, role = Role.Checkbox) { on -> onToolToggle(tool.id, on) }
                            .padding(horizontal = 10.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Checkbox(checked, onCheckedChange = null, enabled = !saving)
                        Column(Modifier.weight(1f)) {
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Text(tool.name, style = MaterialTheme.typography.bodyMedium)
                                ToolTags(tool)
                            }
                            if (tool.description.isNotBlank()) Text(
                                tool.description, style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 3, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Spacer(Modifier.height(6.dp))
            }
        }
    }
}

/**
 * The featured Orchestrator template: one tap turns on the cross-harness bundle (chats, agents,
 * automation and files), so the user does not have to hunt through groups for them.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OrchestratorTemplateCard(
    toolCount: Int,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val labels = L.settings.kirinoMcp
    val windowColors = LocalWindowColors.current
    val accent = windowColors.accentIndigo
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, accent.copy(alpha = if (active) 0.55f else 0.22f)),
        modifier = modifier.fillMaxWidth()
    ) {
        Box(
            Modifier.background(
                Brush.linearGradient(listOf(accent.copy(alpha = if (active) 0.20f else 0.07f), Color.Transparent))
            )
        ) {
            Row(
                Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    Modifier.size(34.dp)
                        .background(accent.copy(alpha = if (active) 0.24f else 0.12f), RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        Icons.Outlined.Hub, null,
                        tint = if (active) accent else accent.copy(alpha = 0.55f),
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    FlowRow(
                        itemVerticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        Text(
                            labels.orchestratorBundle,
                            fontWeight = FontWeight.Bold, fontSize = 14.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TagPill(labels.orchestrator, accent)
                        TagPill(labels.recommended, windowColors.accentTeal)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        listOf(labels.chatGroup, L.settings.dialog.agents, labels.automationGroup, L.common.files)
                            .joinToString(", ") + " · " + labels.orchestratorTools(toolCount),
                        fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                Spacer(Modifier.width(6.dp))
                Icon(
                    if (active) Icons.Filled.CheckCircle else Icons.Outlined.CheckCircle, null,
                    tint = if (active) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}
