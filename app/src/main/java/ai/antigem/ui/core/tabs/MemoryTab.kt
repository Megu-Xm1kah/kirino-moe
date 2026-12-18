package ai.antigem.ui.core.tabs

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import ai.antigem.data.core.CoreCatalog
import ai.antigem.data.core.CoreScope
import ai.antigem.data.memory.AgentMemory
import ai.antigem.data.memory.MemoryBridgeClient
import ai.antigem.ui.components.MarkdownContent
import ai.antigem.ui.core.ActionTile
import ai.antigem.ui.core.ActivityHeatmap
import ai.antigem.ui.core.ChartCard
import ai.antigem.ui.core.CoreBannerState
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.CoreStateBanner
import ai.antigem.ui.core.CoreTileShape
import ai.antigem.ui.core.DonutRingChart
import ai.antigem.ui.core.ListCard
import ai.antigem.ui.core.ListCardRow
import ai.antigem.ui.core.RingSegment
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * Memory tab of the Core panel (docs/right-sidebar.md, tab 3): a ring of the memory counts, a 4-week
 * heatmap of memories saved per day, search through [MemoryBridgeClient], the always-apply and recent
 * lists, and the shortcuts to the Agent memory screen, INDEX.md and the memory folder.
 *
 * Everything comes from the bridge's memory API ([MemoryBridgeClient.list] / [MemoryBridgeClient.search])
 * and reloads when [AgentMemory.changes] bumps (a chat or the settings screen saved something). A
 * failing bridge never leaves old counts on screen: it shows an offline card with Retry and only the
 * file shortcuts.
 *
 * Tapping a memory opens a read-only Markdown preview of its text; "Open file" (and the footer
 * shortcuts) go out through [onOpenFile] / [onOpenFolder] so the host keeps using the app's existing
 * file openers and their private-path protections. [scope] picks the machine for those paths only.
 */
@Composable
fun MemoryTab(
    onManageMemories: () -> Unit,
    onOpenFile: (String) -> Unit,
    onOpenFolder: (String) -> Unit,
    modifier: Modifier = Modifier,
    scope: CoreScope = CoreScope.PHONE
) {
    val context = LocalContext.current
    val home = remember(context) { CoreCatalog.home(context) }
    val phoneHome = home.absolutePath
    // The memory bridge is the phone's, so its file paths are phone paths: resolve them to the
    // selected machine before handing them to the host's openers (the same synced tree on the box).
    fun openFile(path: String) = onOpenFile(scopedMemoryPath(path, scope, phoneHome))
    fun openFolder(path: String) = onOpenFolder(scopedMemoryPath(path, scope, phoneHome))
    val indexPath = remember(home, scope) {
        CoreCatalog.entry("memory.index", home)?.pathFor(scope)
    }
    val memoryFolder = remember(indexPath) {
        indexPath?.substringBeforeLast('/')?.takeIf { it.isNotBlank() && it != indexPath }
    }

    val changes by AgentMemory.changes.collectAsState()
    var reload by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var memories by remember { mutableStateOf<List<MemoryBridgeClient.Memory>>(emptyList()) }

    LaunchedEffect(reload, changes) {
        loading = true
        val result = MemoryBridgeClient.list()
        ensureActive()
        result.onSuccess { (_, list) ->
            memories = list
            error = null
        }.onFailure {
            // no stale counts: a failed load drops what was shown before
            memories = emptyList()
            error = it.message ?: DEFAULT_OFFLINE
        }
        loading = false
    }

    var query by remember { mutableStateOf("") }
    var searchNonce by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(false) }
    var searchError by remember { mutableStateOf<String?>(null) }
    var searchResults by remember { mutableStateOf<List<MemoryBridgeClient.Memory>?>(null) }

    LaunchedEffect(query, changes, searchNonce) {
        val q = query.trim()
        if (q.isEmpty()) {
            searchResults = null
            searchError = null
            searching = false
            return@LaunchedEffect
        }
        searching = true
        delay(SEARCH_DEBOUNCE_MS)
        val result = MemoryBridgeClient.search(q)
        ensureActive()
        result.onSuccess {
            // memories only: chat history search stays in Settings → Agents → Agent memory
            searchResults = it.memories
            searchError = null
        }.onFailure {
            searchResults = null
            searchError = it.message ?: DEFAULT_SEARCH_ERROR
        }
        searching = false
    }

    var preview by remember { mutableStateOf<MemoryBridgeClient.Memory?>(null) }

    val alwaysColor = MaterialTheme.colorScheme.primary
    val passiveColor = MaterialTheme.colorScheme.tertiary
    val projectColor = MaterialTheme.colorScheme.secondary
    val always = remember(memories) { memories.filter { it.isAlways }.sortedByDescending { it.updated } }
    val passive = remember(memories) { memories.filter { !it.isAlways && !it.isProject }.sortedByDescending { it.updated } }
    val project = remember(memories) { memories.filter { !it.isAlways && it.isProject }.sortedByDescending { it.updated } }
    val recent = remember(memories) {
        memories.filterNot { it.isAlways }.sortedByDescending { it.updated }.take(RECENT_LIMIT)
    }
    val heatmap = remember(memories) { memoryHeatmap(memories) }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .padding(bottom = 24.dp)
    ) {
        if (scope == CoreScope.LAB) {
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
                        Icons.Outlined.DesktopWindows,
                        null,
                        tint = MaterialTheme.colorScheme.onTertiaryContainer,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "kirino-lab scope · file shortcuts open on the box; memories are read from the phone bridge.",
                        fontSize = 10.5.sp,
                        color = MaterialTheme.colorScheme.onTertiaryContainer
                    )
                }
            }
        }
        when {
            error != null -> CoreStateBanner(
                state = CoreBannerState.Offline,
                message = error ?: DEFAULT_OFFLINE,
                onRetry = { reload++ }
            )

            loading && memories.isEmpty() -> CoreStateBanner(
                state = CoreBannerState.Loading,
                message = "Reading memories…"
            )

            else -> {
                ChartCard(title = "Memories", summary = memories.size.toString()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        DonutRingChart(
                            segments = listOf(
                                RingSegment(always.size.toFloat(), alwaysColor, "Always apply"),
                                RingSegment(passive.size.toFloat(), passiveColor, "Global passive"),
                                RingSegment(project.size.toFloat(), projectColor, "Project")
                            ),
                            centerLabel = memories.size.toString(),
                            centerSubLabel = if (memories.size == 1) "memory" else "memories",
                            ringSize = 104.dp,
                            ringWidth = 10.dp
                        )
                        Spacer(Modifier.width(14.dp))
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            MemoryLegend("Always apply", always.size, alwaysColor)
                            MemoryLegend("Global passive", passive.size, passiveColor)
                            MemoryLegend("Project", project.size, projectColor)
                        }
                    }
                }

                Spacer(Modifier.height(8.dp))

                ChartCard(
                    title = "Saved per day, last 4 weeks",
                    summary = "+${heatmap.takeLast(7).sum()}"
                ) {
                    ActivityHeatmap(days = heatmap, accent = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Each square is a day; brighter means more memories saved.",
                        fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }

                Spacer(Modifier.height(10.dp))

                OutlinedTextField(
                    value = query,
                    onValueChange = { query = it },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text("Search memories", fontSize = 13.sp) },
                    leadingIcon = {
                        Icon(Icons.Outlined.Search, null, modifier = Modifier.size(18.dp))
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) {
                            IconButton(onClick = { query = "" }) {
                                Icon(Icons.Outlined.Close, "Clear search", modifier = Modifier.size(17.dp))
                            }
                        }
                    },
                    singleLine = true,
                    shape = CoreTileShape,
                    textStyle = MaterialTheme.typography.bodyMedium
                )

                Spacer(Modifier.height(4.dp))

                val results = searchResults
                when {
                    searching -> Row(
                        Modifier.padding(horizontal = 4.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                        Spacer(Modifier.width(8.dp))
                        Text("Searching…", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }

                    searchError != null -> CoreStateBanner(
                        state = CoreBannerState.Error,
                        message = searchError.orEmpty(),
                        onRetry = { searchNonce++ }
                    )

                    results != null -> {
                        CoreSectionHeader("Results", action = results.size.toString())
                        MemoryListCard(
                            memories = results,
                            emptyText = "No memories match \"${query.trim()}\".",
                            onOpen = { preview = it }
                        )
                    }

                    else -> {
                        CoreSectionHeader("Always apply", action = always.size.toString())
                        MemoryListCard(
                            memories = always,
                            emptyText = "No always-apply memories.",
                            onOpen = { preview = it }
                        )

                        CoreSectionHeader("Recent", action = recent.size.toString())
                        MemoryListCard(
                            memories = recent,
                            emptyText = "No memories yet.",
                            onOpen = { preview = it }
                        )
                    }
                }
            }
        }

        CoreSectionHeader("Actions")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ActionTile(
                label = "Manage memories",
                icon = Icons.Outlined.Memory,
                accent = MaterialTheme.colorScheme.primary,
                onClick = onManageMemories,
                modifier = Modifier.weight(1f)
            )
            ActionTile(
                label = "INDEX.md",
                icon = Icons.Outlined.Description,
                accent = MaterialTheme.colorScheme.tertiary,
                onClick = { indexPath?.let { openFile(it) } },
                modifier = Modifier.weight(1f)
            )
            ActionTile(
                label = "Memory folder",
                icon = Icons.Outlined.FolderOpen,
                accent = MaterialTheme.colorScheme.secondary,
                onClick = { memoryFolder?.let { openFolder(it) } },
                modifier = Modifier.weight(1f)
            )
        }
    }

    preview?.let { memory ->
        MemoryPreviewDialog(
            memory = memory,
            onDismiss = { preview = null },
            onOpenFile = { path -> openFile(path) }
        )
    }
}

@Composable
private fun MemoryLegend(label: String, count: Int, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(7.dp))
        Text(
            label,
            modifier = Modifier.weight(1f),
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(count.toString(), fontSize = 12.sp, fontWeight = FontWeight.Bold)
    }
}

/** The compact card of memory rows; one muted row when [memories] is empty. */
@Composable
private fun MemoryListCard(
    memories: List<MemoryBridgeClient.Memory>,
    emptyText: String,
    onOpen: (MemoryBridgeClient.Memory) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    ListCard {
        if (memories.isEmpty()) {
            ListCardRow(title = emptyText)
        } else {
            memories.forEachIndexed { index, memory ->
                val color = when {
                    memory.isAlways -> colors.primary
                    memory.isProject -> colors.secondary
                    else -> colors.tertiary
                }
                ListCardRow(
                    title = memoryTitle(memory),
                    subtitle = "${memoryScope(memory)} · ${memoryDate(memory.updated)}",
                    leading = { Box(Modifier.size(8.dp).clip(CircleShape).background(color)) },
                    trailing = {
                        Icon(
                            Icons.Outlined.ChevronRight,
                            null,
                            tint = colors.onSurfaceVariant,
                            modifier = Modifier.size(16.dp)
                        )
                    },
                    showDivider = index > 0,
                    onClick = { onOpen(memory) }
                )
            }
        }
    }
}

/** Read-only Markdown preview of one memory; editing stays in the Agent memory screen. */
@Composable
private fun MemoryPreviewDialog(
    memory: MemoryBridgeClient.Memory,
    onDismiss: () -> Unit,
    onOpenFile: (String) -> Unit
) {
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
            shape = CoreTileShape,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(Modifier.fillMaxWidth()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            memoryTitle(memory),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Bold,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            listOf(memoryScope(memory), memoryDate(memory.updated), memory.path)
                                .filter { it.isNotBlank() }
                                .joinToString(" · "),
                            fontSize = 10.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Outlined.Close, "Close", modifier = Modifier.size(18.dp))
                    }
                }
                HorizontalDivider()
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(16.dp)
                ) {
                    if (memory.text.isBlank()) {
                        Text(
                            "This memory has no text.",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        MarkdownContent(memory.text)
                    }
                }
                HorizontalDivider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(
                        onClick = {
                            onOpenFile(memory.path)
                            onDismiss()
                        },
                        enabled = memory.path.isNotBlank()
                    ) { Text("Open file") }
                    TextButton(onClick = onDismiss) { Text("Close") }
                }
            }
        }
    }
}

/**
 * The same path on the selected machine: the memory bridge reports phone paths, so in the Lab
 * scope they are rebased from the phone home (or `~`) onto [CoreCatalog.LAB_HOME]. Anything else
 * is left untouched.
 */
private fun scopedMemoryPath(path: String, scope: CoreScope, phoneHome: String): String {
    if (scope != CoreScope.LAB || path.isBlank()) return path
    val trimmedHome = phoneHome.trimEnd('/')
    return when {
        path == "~" -> CoreCatalog.LAB_HOME
        path.startsWith("~/") -> CoreCatalog.LAB_HOME + path.removePrefix("~")
        path == trimmedHome -> CoreCatalog.LAB_HOME
        path.startsWith("$trimmedHome/") -> CoreCatalog.LAB_HOME + path.removePrefix(trimmedHome)
        else -> path
    }
}

private fun memoryTitle(memory: MemoryBridgeClient.Memory): String =
    memory.description.ifBlank { memory.name }.ifBlank { "Untitled memory" }

private fun memoryScope(memory: MemoryBridgeClient.Memory): String = when {
    memory.isAlways -> "all projects"
    memory.isProject -> memory.projectName.ifBlank { "project" }
    else -> "global"
}

private fun memoryDate(updated: Long): String {
    if (updated <= 0) return ""
    val zone = ZoneId.systemDefault()
    val date = Instant.ofEpochMilli(updated).atZone(zone).toLocalDate()
    val today = LocalDate.now(zone)
    return when (date) {
        today -> "today"
        today.minusDays(1) -> "yesterday"
        else -> date.format(DateTimeFormatter.ofPattern("MMM d", Locale.getDefault()))
    }
}

/**
 * Memories saved per day for the last 28 days, oldest first, as [ActivityHeatmap] expects
 * (`week * 7 + weekday`): each memory counts on the day of its `updated` timestamp.
 */
private fun memoryHeatmap(memories: List<MemoryBridgeClient.Memory>): List<Int> {
    val zone = ZoneId.systemDefault()
    val start = LocalDate.now(zone).minusDays(HEATMAP_DAYS - 1L)
    val counts = IntArray(HEATMAP_DAYS)
    memories.forEach { memory ->
        if (memory.updated <= 0) return@forEach
        val day = Instant.ofEpochMilli(memory.updated).atZone(zone).toLocalDate()
        val index = ChronoUnit.DAYS.between(start, day).toInt()
        if (index in counts.indices) counts[index]++
    }
    return counts.toList()
}

private const val RECENT_LIMIT = 8
private const val HEATMAP_DAYS = 28
private const val SEARCH_DEBOUNCE_MS = 300L
private const val DEFAULT_OFFLINE = "The memory bridge is offline."
private const val DEFAULT_SEARCH_ERROR = "Search failed."
