package ai.antigem.ui.settings

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.dp
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.data.remote.KirinoMcpAccess
import ai.antigem.i18n.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The same icon for the same server everywhere in the picker (a group header). */
private fun iconFor(server: String): ImageVector = when (server) {
    "app_mcp" -> Icons.Outlined.Apps
    "chat_mcp" -> Icons.Outlined.ChatBubbleOutline
    "browser_mcp" -> Icons.Outlined.Language
    "terminal_mcp" -> Icons.Outlined.Terminal
    "android_automation_mcp" -> Icons.Outlined.PhoneAndroid
    "theme_mcp" -> Icons.Outlined.Palette
    "language_mcp" -> Icons.Outlined.Translate
    "pet_mcp" -> Icons.Outlined.Pets
    else -> Icons.Outlined.Hub
}

private val TierRead = ai.antigem.theme.AppColors.accentTeal
private val TierWrite = ai.antigem.theme.AppColors.warning

/** One idea, one colored pill: what a tool does, where, and whether it is private. */
@Composable
private fun ToolTags(tool: KirinoMcpAccess.Tool) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
        TagPill(if (tool.readOnly) "Reads" else "Writes", if (tool.readOnly) TierRead else TierWrite)
        TagPill((tool.surface ?: "app").replaceFirstChar { it.uppercase() }, surfaceColor(tool.surface ?: "app"))
        if (tool.sensitive) TagPill("Private", MaterialTheme.colorScheme.error)
    }
}

/** The color of a surface, so the same word has the same color everywhere. */
private fun surfaceColor(surface: String): Color = when (surface) {
    "chats" -> ai.antigem.theme.AppColors.accentPink
    "screen" -> ai.antigem.theme.AppColors.accentAlt
    else -> ai.antigem.theme.AppColors.accentIndigo
}

@Composable
private fun TagPill(label: String, color: Color, count: Int? = null) {
    Surface(shape = RoundedCornerShape(5.dp), color = color.copy(alpha = 0.14f)) {
        Text(
            if (count == null) label else "$label $count",
            fontSize = 9.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = color,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp)
        )
    }
}

internal fun canConfigureKirinoMcp(): Boolean = with(AuthPreferences) {
    !currentRemoteMode && isLoopbackHost(hostOf(currentBridgeHttpUrl))
}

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
    val readOnlyIds = remember(catalog) { allTools.filter { it.readOnly }.map { it.id }.toSet() }
    val appControlIds = remember(catalog) { allTools.filter { !it.sensitive }.map { it.id }.toSet() }
    fun matches(tool: KirinoMcpAccess.Tool) = query.isBlank() ||
        tool.name.contains(query, ignoreCase = true) || tool.description.contains(query, ignoreCase = true)
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text(labels.title) },
        text = {
            Column(Modifier.heightIn(max = 440.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "${(selected intersect visibleIds).size}/${visibleIds.size}",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(labels.coverageDescription, style = MaterialTheme.typography.bodySmall)
                failure?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                if ((catalog == null && failure == null) || saving) Text(L.common.loading)
                if (catalog != null) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        singleLine = true,
                        placeholder = { Text(labels.search) },
                        modifier = Modifier.fillMaxWidth()
                    )
                    // one line, so the tool list keeps the room: select all, clear, and the two presets with counts
                    Row(
                        Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val compact = Modifier.heightIn(min = 28.dp)
                        TextButton(
                            enabled = !saving, onClick = { selected = visibleIds },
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
                    groups.forEach { (server, tools) ->
                        val shown = tools.filter { matches(it) }
                        if (shown.isEmpty() && query.isNotBlank()) return@forEach
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        val ids = shown.map { it.id }.toSet()
                        val isExpanded = server in expanded || query.isNotBlank()
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                iconFor(server), null,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                modifier = Modifier.size(18.dp).padding(end = 6.dp)
                            )
                            Column(Modifier.weight(1f)) {
                                Text(sectionTitles[server] ?: server, style = MaterialTheme.typography.titleSmall)
                                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${(selected intersect ids).size}/${ids.size}", style = MaterialTheme.typography.bodySmall)
                                    val reads = shown.count { it.readOnly }
                                    if (reads > 0) TagPill("Reads", TierRead, reads)
                                    if (shown.size > reads) TagPill("Writes", TierWrite, shown.size - reads)
                                    shown.groupBy { it.surface ?: "app" }.entries.sortedBy { it.key }
                                        .forEach { (surface, list) ->
                                            TagPill(surface.replaceFirstChar { it.uppercase() }, surfaceColor(surface), list.size)
                                        }
                                    val hidden = shown.count { it.sensitive }
                                    if (hidden > 0) TagPill("Private", MaterialTheme.colorScheme.error, hidden)
                                }
                            }
                            IconButton(onClick = { expanded = if (isExpanded) expanded - server else expanded + server }) {
                                Icon(
                                    if (isExpanded) Icons.Outlined.KeyboardArrowUp else Icons.Outlined.KeyboardArrowDown,
                                    null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                )
                            }
                        }
                        if (isExpanded) {
                            shown.forEach { tool ->
                                val checked = tool.id in selected
                                Row(
                                    Modifier.fillMaxWidth().toggleable(checked, enabled = !saving, role = Role.Checkbox) { on ->
                                        selected = if (on) selected + tool.id else selected - tool.id
                                    },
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
                        }
                    }
                    if (query.isNotBlank() && groups.values.all { tools -> tools.none { matches(it) } }) {
                        Text(labels.noMatches, style = MaterialTheme.typography.bodySmall)
                    }
                    catalog?.unavailable?.forEach { group ->
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        Column(Modifier.fillMaxWidth()) {
                            Text(sectionTitles[group.server] ?: group.server, style = MaterialTheme.typography.titleSmall)
                            Text(labels.unavailable, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                            Text(group.reason, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (catalog == null && failure != null) TextButton(onClick = { retry++ }) { Text(L.common.retry) }
            else TextButton(enabled = catalog != null && !saving, onClick = {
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
            }) { Text(L.common.save) }
        },
        dismissButton = { TextButton(enabled = !saving, onClick = onDismiss) { Text(L.common.close) } }
    )
}
