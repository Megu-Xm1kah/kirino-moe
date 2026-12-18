package ai.antigem.ui.core.tabs

import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.core.CoreCatalog
import ai.antigem.data.core.CoreCatalogEntry
import ai.antigem.data.core.CoreEntryKind
import ai.antigem.data.core.CoreGroup
import ai.antigem.data.core.CorePin
import ai.antigem.data.core.CorePinnedStore
import ai.antigem.data.core.CoreRole
import ai.antigem.data.core.CoreScope
import ai.antigem.data.core.CoreStat
import ai.antigem.data.core.CoreStatus
import ai.antigem.data.files.FileKinds
import ai.antigem.i18n.L
import ai.antigem.ui.core.CoreBadge
import ai.antigem.ui.core.CoreBannerState
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.CoreStateBanner
import ai.antigem.ui.core.CoreTileShape
import ai.antigem.ui.core.FileTile
import kotlinx.coroutines.CancellationException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Files tab of the Core panel: the built-in catalog and the user's pins as grouped, searchable file tiles.
 *
 * Every tile is metadata only (existence, modified time, size, folder count) through [CoreStatus]; no file content is
 * ever read here. Taps go out through [onOpen] / [onOpenFolder] so the panel host can close the panel first, and the
 * scope decides the machine (a tile that only exists on the other machine says so and opens there).
 */
@Composable
fun FilesTab(
    scope: CoreScope,
    modifier: Modifier = Modifier,
    refreshKey: Int = 0,
    onOpen: (path: String, scope: CoreScope, isDir: Boolean) -> Unit = { _, _, _ -> },
    onOpenFolder: (path: String, scope: CoreScope) -> Unit = { _, _ -> },
    onAddPin: () -> Unit = {}
) {
    val context = LocalContext.current
    val home = remember(context) { CoreCatalog.home(context) }
    val catalog = remember(home) { CoreCatalog.entries(home) }
    remember(context) { CorePinnedStore.init(context) }
    val pins by CorePinnedStore.pins.collectAsState()
    val scopePins = remember(pins, scope) { pins.filter { it.scope == scope } }

    // Search lives in the composition only: closing the panel drops it.
    var query by remember { mutableStateOf("") }
    var generatedOpen by remember { mutableStateOf(false) }

    // ---------------------------------------------------------------- stats, one target per path and machine
    val targets = remember(catalog, scopePins, scope) {
        buildList {
            catalog.forEach { entry ->
                val own = entry.pathFor(scope)
                if (own != null) {
                    add(StatTarget(own, scope))
                } else {
                    val other = otherScope(scope)
                    entry.pathFor(other)?.let { add(StatTarget(it, other)) }
                }
            }
            scopePins.forEach { add(StatTarget(it.path, it.scope)) }
        }.distinct()
    }
    var statTick by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<Map<String, CoreStat>>(emptyMap()) }
    var loading by remember { mutableStateOf(true) }
    LaunchedEffect(targets, refreshKey, statTick) {
        loading = true
        val next = LinkedHashMap<String, CoreStat>()
        targets.forEach { target ->
            val key = statKey(target.scope, target.path)
            next[key] = runCatching { CoreStatus.stat(target.path, target.scope, refresh = statTick > 0) }
                .getOrElse { e ->
                    if (e is CancellationException) throw e
                    CoreStat(path = target.path, exists = false, error = e.message)
                }
            stats = next.toMap()
        }
        loading = false
    }
    fun statOf(path: String, on: CoreScope): CoreStat? = stats[statKey(on, path)]

    var menu by remember { mutableStateOf<FileMenuTarget?>(null) }
    var renameTarget by remember { mutableStateOf<CorePin?>(null) }

    val q = query.trim()
    fun matches(label: String, vararg paths: String?): Boolean =
        q.isBlank() || label.contains(q, ignoreCase = true) ||
            paths.filterNotNull().any { it.contains(q, ignoreCase = true) }

    fun catalogTile(entry: CoreCatalogEntry): CatalogTile? {
        val own = entry.pathFor(scope)
        val machine = if (own != null) scope else otherScope(scope)
        val path = entry.pathFor(machine) ?: return null
        return CatalogTile(entry, path, machine, statOf(path, machine))
    }

    val currentStats = remember(targets, stats) {
        targets.mapNotNull { stats[statKey(it.scope, it.path)] }
    }
    val allUnreadable = currentStats.isNotEmpty() && currentStats.all { !it.exists && it.error != null }

    val clearSearch: (@Composable () -> Unit)? = if (query.isNotEmpty()) {
        {
            IconButton(onClick = { query = "" }) {
                Icon(Icons.Outlined.Close, "Clear search", modifier = Modifier.size(17.dp))
            }
        }
    } else null

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp)
            .padding(bottom = 20.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            placeholder = { Text("Search files and paths", fontSize = 13.sp) },
            leadingIcon = { Icon(Icons.Outlined.Search, null, modifier = Modifier.size(18.dp)) },
            trailingIcon = clearSearch,
            singleLine = true,
            shape = CoreTileShape,
            textStyle = MaterialTheme.typography.bodySmall
        )
        if (loading && stats.isEmpty()) {
            LinearProgressIndicator(
                Modifier.fillMaxWidth().padding(top = 8.dp),
                color = MaterialTheme.colorScheme.primary
            )
        }
        if (allUnreadable) {
            val offline = scope == CoreScope.LAB
            CoreStateBanner(
                state = if (offline) CoreBannerState.Offline else CoreBannerState.Error,
                message = if (offline) "kirino-lab is unreachable. Check the box, then retry."
                else "These files could not be read.",
                onRetry = { statTick++ },
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        // ------------------------------------------------------------ built-in groups
        val plainGroups = listOf(
            CoreGroup.RULES,
            CoreGroup.HARNESS_CONFIGS,
            CoreGroup.SKILLS_COMMANDS,
            CoreGroup.MEMORY,
            CoreGroup.SYNC_TOOLING
        )
        plainGroups.forEach { group ->
            val tiles = catalog.filter { it.group == group }
                .mapNotNull { catalogTile(it) }
                .filter { tile ->
                    val stat = tile.stat
                    !tile.entry.optional || stat == null || stat.exists
                }
                .filter { matches(it.entry.label, it.entry.phonePath, it.entry.labPath) }
            if (tiles.isEmpty()) return@forEach
            CoreSectionHeader(title = groupTitle(group))
            TileGrid(tiles) { tile, tileModifier ->
                EntryTile(
                    tile = tile,
                    loading = loading,
                    currentScope = scope,
                    onOpen = onOpen,
                    onOpenFolder = onOpenFolder,
                    onLongPress = {
                        menu = FileMenuTarget(
                            label = tile.entry.label,
                            path = tile.path,
                            scope = tile.scope,
                            kind = tile.entry.kind,
                            pin = CorePinnedStore.find(tile.path, tile.scope)
                        )
                    },
                    modifier = tileModifier
                )
            }
        }

        // ------------------------------------------------------------ added by you
        CoreSectionHeader(
            title = "Added by you",
            action = "Add",
            actionIcon = Icons.Outlined.Add,
            onAction = onAddPin
        )
        val pinTiles = scopePins
            // Never listed paths stay out of search results; a pin the user added by hand still shows below.
            .filterNot { q.isNotBlank() && CoreCatalog.isNeverListed(it.path, it.scope) }
            .filter { matches(it.label, it.path) }
            .map { pin ->
                PinTile(
                    pin = pin,
                    stat = statOf(pin.path, pin.scope),
                    entry = catalog.firstOrNull { it.pathFor(CoreScope.PHONE) == pin.path || it.pathFor(CoreScope.LAB) == pin.path }
                )
            }
        if (pinTiles.isEmpty()) {
            if (q.isBlank()) CoreStateBanner(CoreBannerState.Empty, "No pins yet. Add a file or folder with +.")
        } else {
            TileGrid(pinTiles) { tile, tileModifier ->
                val pinStat = tile.stat
                val missing = pinStat != null && !pinStat.exists
                val pinEntry = tile.entry
                val pinRole = if (pinEntry != null) roleBadge(pinEntry.roleFor(tile.pin.scope)) else null
                val pinBadges = ArrayList<CoreBadge>()
                if (pinEntry?.hasKeys == true || CoreCatalog.isNeverListed(tile.pin.path, tile.pin.scope)) {
                    pinBadges.add(keysBadge())
                }
                if (missing) pinBadges.add(missingBadge())
                FileTile(
                    label = tile.pin.label,
                    meta = fileMeta(pinStat, tile.pin.kind, loading),
                    icon = if (tile.pin.kind == CoreEntryKind.FOLDER) Icons.Outlined.Folder else Icons.Outlined.Description,
                    iconTint = MaterialTheme.colorScheme.secondary,
                    role = pinRole,
                    badges = pinBadges,
                    missing = missing,
                    onClick = {
                        if (tile.pin.kind == CoreEntryKind.FOLDER) onOpenFolder(tile.pin.path, tile.pin.scope)
                        else onOpen(tile.pin.path, tile.pin.scope, false)
                    },
                    onLongClick = {
                        menu = FileMenuTarget(
                            label = tile.pin.label,
                            path = tile.pin.path,
                            scope = tile.pin.scope,
                            kind = tile.pin.kind,
                            pin = tile.pin
                        )
                    },
                    modifier = tileModifier
                )
            }
        }

        // ------------------------------------------------------------ generated copies, folded
        val showGenerated = generatedOpen || q.isNotBlank()
        CoreSectionHeader(
            title = "Generated copies",
            action = if (showGenerated) "Hide" else "Show",
            actionIcon = if (showGenerated) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
            onAction = { generatedOpen = !generatedOpen }
        )
        if (showGenerated) {
            Text(
                "Edit the source and run Sync all; direct edits are overwritten.",
                fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            val generated = catalog.filter { it.group == CoreGroup.GENERATED }
                .mapNotNull { catalogTile(it) }
                .filter { tile ->
                    val stat = tile.stat
                    !tile.entry.optional || stat == null || stat.exists
                }
                .filter { matches(it.entry.label, it.entry.phonePath, it.entry.labPath) }
            if (generated.isEmpty()) {
                CoreStateBanner(CoreBannerState.Empty, "No generated copies match.")
            } else {
                TileGrid(generated) { tile, tileModifier ->
                    EntryTile(
                        tile = tile,
                        loading = loading,
                        currentScope = scope,
                        onOpen = onOpen,
                        onOpenFolder = onOpenFolder,
                        onLongPress = {
                            menu = FileMenuTarget(
                                label = tile.entry.label,
                                path = tile.path,
                                scope = tile.scope,
                                kind = tile.entry.kind,
                                pin = CorePinnedStore.find(tile.path, tile.scope)
                            )
                        },
                        modifier = tileModifier
                    )
                }
            }
        }
    }

    // ---------------------------------------------------------------- long-press menu
    menu?.let { target ->
        AlertDialog(
            onDismissRequest = { menu = null },
            title = {
                Text(
                    target.label,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            text = {
                Column(Modifier.fillMaxWidth()) {
                    MenuRow(Icons.Outlined.ContentCopy, "Copy path") {
                        if (SafeClipboard.copy(context, "Core path", target.path)) {
                            Toast.makeText(context, L.common.copied, Toast.LENGTH_SHORT).show()
                        }
                        menu = null
                    }
                    MenuRow(Icons.Outlined.FolderOpen, "Open containing folder") {
                        val folder = if (target.kind == CoreEntryKind.FOLDER) target.path
                        else target.path.trimEnd('/').substringBeforeLast('/')
                        if (folder.isNotBlank()) onOpenFolder(folder, target.scope)
                        menu = null
                    }
                    if (target.pin != null) {
                        MenuRow(Icons.Outlined.PushPin, "Unpin") {
                            CorePinnedStore.remove(target.path, target.scope)
                            menu = null
                        }
                        MenuRow(Icons.Outlined.Edit, "Rename") {
                            renameTarget = target.pin
                            menu = null
                        }
                        MenuRow(Icons.Outlined.Delete, "Remove") {
                            CorePinnedStore.remove(target.path, target.scope)
                            menu = null
                        }
                    } else {
                        MenuRow(Icons.Outlined.PushPin, "Pin") {
                            CorePinnedStore.add(target.path, target.label, target.kind, target.scope)
                            menu = null
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { menu = null }) { Text(L.common.close) }
            }
        )
    }

    renameTarget?.let { pin ->
        var text by remember(pin) { mutableStateOf(pin.label) }
        AlertDialog(
            onDismissRequest = { renameTarget = null },
            title = { Text("Rename pin", fontSize = 16.sp) },
            text = {
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    label = { Text("Label") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        CorePinnedStore.rename(pin.path, text, pin.scope)
                        renameTarget = null
                    }
                ) { Text(L.common.rename) }
            },
            dismissButton = {
                TextButton(onClick = { renameTarget = null }) { Text(L.common.cancel) }
            }
        )
    }
}

// -------------------------------------------------------------------- pieces

private data class StatTarget(val path: String, val scope: CoreScope)

private data class CatalogTile(
    val entry: CoreCatalogEntry,
    val path: String,
    val scope: CoreScope,
    val stat: CoreStat?
)

private data class PinTile(
    val pin: CorePin,
    val stat: CoreStat?,
    val entry: CoreCatalogEntry?
)

private data class FileMenuTarget(
    val label: String,
    val path: String,
    val scope: CoreScope,
    val kind: CoreEntryKind,
    val pin: CorePin?
)

@Composable
private fun EntryTile(
    tile: CatalogTile,
    loading: Boolean,
    currentScope: CoreScope,
    onOpen: (path: String, scope: CoreScope, isDir: Boolean) -> Unit,
    onOpenFolder: (path: String, scope: CoreScope) -> Unit,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val stat = tile.stat
    val missing = stat != null && !stat.exists
    val otherMachine = tile.entry.pathFor(currentScope) == null
    val badges = ArrayList<CoreBadge>()
    if (tile.entry.hasKeys) badges.add(keysBadge())
    if (otherMachine) badges.add(machineBadge(tile.scope))
    if (missing) badges.add(missingBadge())
    FileTile(
        label = tile.entry.label,
        meta = fileMeta(stat, tile.entry.kind, loading),
        icon = if (tile.entry.kind == CoreEntryKind.FOLDER) Icons.Outlined.Folder else Icons.Outlined.Description,
        iconTint = groupColor(tile.entry.group),
        role = roleBadge(tile.entry.roleFor(tile.scope)),
        badges = badges,
        missing = missing,
        onClick = {
            if (tile.entry.kind == CoreEntryKind.FOLDER) onOpenFolder(tile.path, tile.scope)
            else onOpen(tile.path, tile.scope, false)
        },
        onLongClick = onLongPress,
        modifier = modifier
    )
}

/** A row grid of tiles: two weighted columns, equal height per row, a spacer for an odd last tile. */
@Composable
private fun <T> TileGrid(items: List<T>, content: @Composable (T, Modifier) -> Unit) {
    items.chunked(2).forEach { row ->
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            row.forEach { item ->
                content(item, Modifier.weight(1f))
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun MenuRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, fontSize = 14.sp)
    }
}

// -------------------------------------------------------------------- labels, badges, metadata

private fun otherScope(scope: CoreScope): CoreScope =
    if (scope == CoreScope.PHONE) CoreScope.LAB else CoreScope.PHONE

private fun statKey(scope: CoreScope, path: String) = "${scope.name}:$path"

private fun groupTitle(group: CoreGroup): String = when (group) {
    CoreGroup.RULES -> "Rules"
    CoreGroup.HARNESS_CONFIGS -> "Harness configs"
    CoreGroup.SKILLS_COMMANDS -> "Skills and commands"
    CoreGroup.MEMORY -> "Memory"
    CoreGroup.SYNC_TOOLING -> "Sync and tooling"
    CoreGroup.GENERATED -> "Generated copies"
}

@Composable
private fun groupColor(group: CoreGroup): Color = when (group) {
    CoreGroup.RULES -> MaterialTheme.colorScheme.primary
    CoreGroup.HARNESS_CONFIGS -> MaterialTheme.colorScheme.tertiary
    CoreGroup.SKILLS_COMMANDS -> MaterialTheme.colorScheme.secondary
    CoreGroup.MEMORY -> MaterialTheme.colorScheme.primary
    CoreGroup.SYNC_TOOLING -> MaterialTheme.colorScheme.secondary
    CoreGroup.GENERATED -> MaterialTheme.colorScheme.onSurfaceVariant
}

@Composable
private fun roleBadge(role: CoreRole): CoreBadge = when (role) {
    CoreRole.SOURCE -> CoreBadge("Source", MaterialTheme.colorScheme.primary)
    CoreRole.GENERATED -> CoreBadge("Generated", MaterialTheme.colorScheme.tertiary)
    CoreRole.COPY -> CoreBadge("Copy", MaterialTheme.colorScheme.secondary)
    CoreRole.LIVE -> CoreBadge("Live", Color(0xFF22C55E))
}

@Composable
private fun keysBadge(): CoreBadge = CoreBadge("Keys", Color(0xFFF59E0B), Icons.Outlined.Key)

@Composable
private fun missingBadge(): CoreBadge =
    CoreBadge("Missing", MaterialTheme.colorScheme.error)

@Composable
private fun machineBadge(scope: CoreScope): CoreBadge = when (scope) {
    CoreScope.PHONE -> CoreBadge("Phone", MaterialTheme.colorScheme.onSurfaceVariant, Icons.Outlined.Smartphone)
    CoreScope.LAB -> CoreBadge("Lab", MaterialTheme.colorScheme.onSurfaceVariant, Icons.Outlined.DesktopWindows)
}

private fun fileMeta(stat: CoreStat?, kind: CoreEntryKind, loading: Boolean): String {
    if (stat == null) return if (loading) "Checking…" else "Not checked"
    if (!stat.exists) {
        val message = stat.error.orEmpty()
        return if (message.contains("does not exist", ignoreCase = true) ||
            message.contains("no such file", ignoreCase = true)
        ) "Missing" else "Could not read"
    }
    val modified = modifiedText(stat.modifiedMs)
    return if (stat.isDir || kind == CoreEntryKind.FOLDER) {
        listOfNotNull(modified, stat.itemCount?.let { "$it items" }).joinToString(" · ")
    } else {
        listOfNotNull(modified, FileKinds.formatSize(stat.sizeBytes)).joinToString(" · ")
    }
}

private fun modifiedText(ms: Long): String {
    if (ms <= 0L) return ""
    val now = System.currentTimeMillis()
    return if (now - ms < 7L * 86_400_000L) {
        android.text.format.DateUtils.getRelativeTimeSpanString(
            ms, now, android.text.format.DateUtils.MINUTE_IN_MILLIS
        ).toString()
    } else {
        SimpleDateFormat("MMM d", Locale.getDefault()).format(Date(ms))
    }
}
