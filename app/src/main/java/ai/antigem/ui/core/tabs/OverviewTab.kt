package ai.antigem.ui.core.tabs

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Article
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.Gavel
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agents.HarnessUpdateManager
import ai.antigem.data.core.CiState
import ai.antigem.data.core.CiStatus
import ai.antigem.data.core.CiStatusSource
import ai.antigem.data.core.CoreCatalog
import ai.antigem.data.core.CoreCatalogEntry
import ai.antigem.data.core.CoreEntryKind
import ai.antigem.data.core.CoreGroup
import ai.antigem.data.core.CorePinnedStore
import ai.antigem.data.core.CoreRole
import ai.antigem.data.core.CoreScope
import ai.antigem.data.core.CoreStat
import ai.antigem.data.core.CoreStatus
import ai.antigem.data.core.DriftCheck
import ai.antigem.data.core.DriftItem
import ai.antigem.data.core.DriftReport
import ai.antigem.data.core.DriftState
import ai.antigem.data.core.UsageStore
import ai.antigem.data.files.FileKinds
import ai.antigem.data.memory.MemoryBridgeClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.agents.AgentHarnessStatus
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.agents.AgentStatusSnapshot
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.label
import ai.antigem.ui.core.ActionTile
import ai.antigem.ui.core.CoreBadge
import ai.antigem.ui.core.CoreBannerState
import ai.antigem.ui.core.CoreSectionHeader
import ai.antigem.ui.core.CoreStateBanner
import ai.antigem.ui.core.CoreTileShape
import ai.antigem.ui.core.FileTile
import ai.antigem.ui.core.HarnessTile
import ai.antigem.ui.core.HeroTile
import ai.antigem.ui.core.ListCard
import ai.antigem.ui.core.ListCardRow
import ai.antigem.ui.core.MiniBarsChart
import ai.antigem.ui.core.StatTile
import ai.antigem.i18n.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.ZoneId
import java.util.Date
import java.util.Locale

/**
 * Overview tab of the Core panel: live stats, the harness grid, pinned files, live activity, quick runs and the
 * phone vs kirino-lab drift card. Every section loads on its own, so one dead bridge or box never blanks the rest.
 *
 * Nothing here polls in the background: the tab only reads while it is composed, and every value settles in per tile.
 */

/** What a Quick run tile asks the panel host to do (jump to the Run tab, confirm a command, or open the logs). */
enum class CoreRunAction { SYNC_ALL, MODEL_SYNC, LAB_BUNDLE, LOGS }

/**
 * One running chat or subagent in the Live now card. The panel host builds these from the conversation lists it
 * already holds (see [liveChatsOf]); [startedAtMs] drives the ticking elapsed time.
 */
data class CoreLiveChat(
    val title: String,
    val agent: AgentKind,
    val startedAtMs: Long,
    val subagent: Boolean = false,
    val onClick: (() -> Unit)? = null
)

/** Running conversations as Live now rows, subagents included, most recently active first. */
fun liveChatsOf(conversations: List<Conversation>): List<CoreLiveChat> =
    conversations.asSequence()
        .filter { it.isRunning }
        .sortedByDescending { it.updatedAt }
        .map { c ->
            CoreLiveChat(
                title = c.title.ifBlank { "Untitled" },
                agent = c.agent,
                // the current run's last activity, not when the chat was first created; a zero
                // timestamp falls back to createdAt so the elapsed line never goes negative
                startedAtMs = c.updatedAt.takeIf { it > 0L } ?: c.createdAt,
                subagent = c.parentConversationId != null || c.subagentRole != null
            )
        }
        .toList()

/** The harnesses the Overview grid always shows, in this order, whether configured or not. */
private val HarnessOrder = listOf(
    AgentKind.AGY,
    AgentKind.OPENCODE,
    AgentKind.CODEX,
    AgentKind.DSH,
    AgentKind.CLAUDE,
    AgentKind.FX
)

/** Catalog entries that sit next to the user's pins even when not pinned. */
private val KeyCatalogIds = listOf("config.opencode", "config.codex", "config.dsh", "memory.index", "skills.hub")

/** Generated rule copies whose newest write time is the last sync. */
private const val GeneratedRulesPrefix = "generated.rules"

private val SuccessGreen = Color(0xFF22C55E)
private val WarningAmber = Color(0xFFF59E0B)

@Composable
fun OverviewTab(
    snapshot: AgentStatusSnapshot,
    modifier: Modifier = Modifier,
    scope: CoreScope = CoreScope.PHONE,
    liveChats: List<CoreLiveChat> = emptyList(),
    ciRepo: String? = null,
    ciBranch: String? = null,
    refreshKey: Int = 0,
    onOpenAgentsMenu: (AgentKind?) -> Unit = {},
    onOpenHarnessSettings: (AgentKind) -> Unit = {},
    onAddBox: () -> Unit = {},
    onOpenFile: (path: String, scope: CoreScope, isDir: Boolean) -> Unit = { _, _, _ -> },
    onQuickRun: (CoreRunAction) -> Unit = {},
    // null when the host has no ChatViewModel (then the update actions are not offered)
    onCheckUpdates: (() -> Unit)? = null,
    onUpdateAll: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val home = remember(context) { CoreCatalog.home(context) }
    val catalog = remember(home) { CoreCatalog.entries(home) }
    remember(context) {
        CorePinnedStore.init(context)
        UsageStore.init(context)
        CiStatusSource.init(context)
    }
    val pins by CorePinnedStore.pins.collectAsState()
    val scopePins = remember(pins, scope) { pins.filter { it.scope == scope } }
    // the harness updater's rows (filled by a check from here or the agents menu; kept for the process)
    val updateItems by HarnessUpdateManager.items.collectAsState()
    val updateSelected by HarnessUpdateManager.selectedHarnesses.collectAsState()

    // ---------------------------------------------------------------- harness values
    val scopeHarnesses = when {
        scope == CoreScope.LAB && snapshot.hasCloudBox -> snapshot.cloudHarnesses
        scope == CoreScope.LAB -> emptyList()
        else -> snapshot.phoneHarnesses
    }
    val runningHarnesses = scopeHarnesses.count { it.entry.running }
    val runningChats = scopeHarnesses.sumOf { it.runningChats }
    val liveHarnesses = scopeHarnesses.count { (it.entry.isReady || it.entry.running) && !it.entry.stoppedByUser }

    // ---------------------------------------------------------------- stat metadata (hero, pins, generated rules)
    val heroEntry = remember(catalog) { catalog.firstOrNull { it.id == "rules.agents" } }
    val generatedRules = remember(catalog) {
        catalog.filter { it.group == CoreGroup.GENERATED && it.id.startsWith(GeneratedRulesPrefix) }
    }
    val pinnedItems = remember(scopePins, catalog, scope, heroEntry) {
        val heroPath = heroEntry?.pathFor(scope)
        val pinnedPaths = scopePins.map { it.path }.toSet()
        val pinsAsItems = scopePins.filter { it.path != heroPath }.map { pin ->
            PinnedItem(
                path = pin.path,
                label = pin.label,
                kind = pin.kind,
                entry = catalog.firstOrNull { entry ->
                    entry.pathFor(CoreScope.PHONE) == pin.path || entry.pathFor(CoreScope.LAB) == pin.path
                }
            )
        }
        val keys = KeyCatalogIds.mapNotNull { id -> catalog.firstOrNull { it.id == id } }
            .mapNotNull { entry ->
                val path = entry.pathFor(scope) ?: return@mapNotNull null
                if (path in pinnedPaths || CoreCatalog.isNeverListed(path, scope)) null
                else PinnedItem(path, entry.label, entry.kind, entry)
            }
        pinsAsItems + keys
    }
    val trackedPaths = remember(scope, heroEntry, generatedRules, pinnedItems) {
        buildList {
            heroEntry?.pathFor(scope)?.let(::add)
            generatedRules.mapNotNullTo(this) { it.pathFor(scope) }
            pinnedItems.mapTo(this) { it.path }
        }.distinct()
    }
    var statTick by remember { mutableIntStateOf(0) }
    var stats by remember { mutableStateOf<Map<String, CoreStat>>(emptyMap()) }
    var statsLoading by remember { mutableStateOf(true) }
    LaunchedEffect(trackedPaths, scope, refreshKey, statTick) {
        statsLoading = true
        val next = LinkedHashMap<String, CoreStat>()
        trackedPaths.forEach { path ->
            next[path] = runCatching { CoreStatus.stat(path, scope, refresh = statTick > 0) }
                .getOrElse { e ->
                    if (e is CancellationException) throw e
                    CoreStat(path = path, exists = false, error = e.message)
                }
            stats = next.toMap()
        }
        statsLoading = false
    }

    // ---------------------------------------------------------------- memories
    var memories by remember { mutableStateOf<MemorySummary>(MemorySummary.Loading) }
    var memoryTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(refreshKey, memoryTick) {
        memories = MemorySummary.Loading
        memories = MemoryBridgeClient.list().fold(
            onSuccess = { (_, list) -> MemorySummary.Ready(list) },
            onFailure = { MemorySummary.Failed(it.message?.takeIf { m -> m.isNotBlank() } ?: "Bridge offline") }
        )
    }

    // ---------------------------------------------------------------- tokens
    val todayUsage = remember(refreshKey) { UsageStore.todayTotals() }
    val weekUsage = remember(refreshKey) { UsageStore.last7DaysByHarness() }
    val todayTokens = todayUsage.sumOf { it.tokens }
    val weekBars = weekUsage.map { it.total.toFloat() }

    // ---------------------------------------------------------------- CI
    var ci by remember { mutableStateOf<CiStatus?>(CiStatusSource.last()) }
    var ciLoading by remember { mutableStateOf(false) }
    var ciTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(ciRepo, ciBranch, refreshKey, ciTick) {
        val repo = ciRepo?.trim().orEmpty()
        if (repo.isBlank()) {
            ci = CiStatus.NotConfigured
            return@LaunchedEffect
        }
        ciLoading = true
        ci = runCatching { CiStatusSource.latest(repo, ciBranch) }
            .getOrElse { e ->
                if (e is CancellationException) throw e
                CiStatus.Failed(e.message?.takeIf { m -> m.isNotBlank() } ?: "CI check failed")
            }
        ciLoading = false
    }
    val ciRun = ci as? CiStatus.Run
    val ciLive = ciRun?.state == CiState.RUNNING || ciRun?.state == CiState.QUEUED

    // ---------------------------------------------------------------- drift
    var drift by remember { mutableStateOf(DriftCheck.last()) }
    var driftLoading by remember { mutableStateOf(false) }
    var driftTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(snapshot.hasCloudBox, refreshKey, driftTick) {
        if (!snapshot.hasCloudBox) return@LaunchedEffect
        driftLoading = true
        drift = runCatching { DriftCheck.check(home) }.getOrElse { e ->
            if (e is CancellationException) throw e
            DriftReport(emptyList(), labReachable = false, checkedAt = System.currentTimeMillis())
        }
        driftLoading = false
    }

    // ---------------------------------------------------------------- ticking clock (only while something runs)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val ticking = liveChats.isNotEmpty() || ciLive
    LaunchedEffect(ticking) {
        while (ticking) {
            now = System.currentTimeMillis()
            delay(1_000)
        }
    }

    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 10.dp)
            .padding(bottom = 14.dp)
    ) {
        // ------------------------------------------------------------ power
        // the scope's own rows (a paused box hides its lifecycle actions), DSH left out of the
        // Phone scope like the grid below, ordered like the grid
        PowerSection(
            harnesses = snapshot.activeHarnesses
                .filterNot { scope == CoreScope.PHONE && it.agent == AgentKind.DSH }
                .sortedBy { HarnessOrder.indexOf(it.agent).let { i -> if (i < 0) Int.MAX_VALUE else i } },
            phoneScope = scope == CoreScope.PHONE,
            updateItems = updateItems,
            updateSelected = updateSelected,
            onCheckUpdates = onCheckUpdates,
            onUpdateAll = onUpdateAll
        )

        // ------------------------------------------------------------ stats
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatTile(
                label = "Agents running",
                value = runningHarnesses.toString(),
                suffix = "/ ${HarnessOrder.size}",
                delta = if (scope == CoreScope.LAB && !snapshot.hasCloudBox) "No box configured"
                else "$runningChats chats · $liveHarnesses live",
                accent = SuccessGreen,
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            MemoryStatTile(
                summary = memories,
                scope = scope,
                onRetry = { memoryTick++ },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
        Spacer(Modifier.height(6.dp))
        Row(
            Modifier.fillMaxWidth().height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatTile(
                label = "Tokens today",
                value = compactCount(todayTokens),
                delta = if (todayUsage.isEmpty()) "No tokens recorded yet"
                else todayUsage.take(2).joinToString(" · ") { "${it.model}: ${compactCount(it.tokens)}" },
                accent = WarningAmber,
                chart = { MiniBarsChart(weekBars, WarningAmber, Modifier.fillMaxWidth().height(18.dp)) },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            CiStatTile(
                status = ci,
                loading = ciLoading,
                onRefresh = { ciTick++ },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }

        // ------------------------------------------------------------ harnesses
        CoreSectionHeader(
            title = "Harnesses",
            action = "Agents menu",
            onAction = { onOpenAgentsMenu(null) },
            compact = true
        )
        val rows = HarnessOrder.map { agent ->
            agent to scopeHarnesses.firstOrNull { it.agent == agent }
        // DSH is a Cloud harness: the Phone scope has no copy of it, so no dead "Cloud" tile there
        }.filterNot { it.first == AgentKind.DSH && scope == CoreScope.PHONE }
        val showAddBox = !snapshot.hasCloudBox || (scope == CoreScope.LAB && scopeHarnesses.isEmpty())
        val cells: List<HarnessCell?> = rows.map { (agent, harness) -> HarnessCell(agent, harness) } +
            if (showAddBox) listOf<HarnessCell?>(null) else emptyList()
        cells.chunked(3).forEach { row ->
            Row(
                Modifier.fillMaxWidth().height(IntrinsicSize.Max),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { cell ->
                    if (cell == null) {
                        AddBoxTile(
                            onClick = onAddBox,
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    } else {
                        val harness = cell.harness
                        HarnessTile(
                            agent = cell.agent,
                            name = cell.agent.label(),
                            statusColor = harness?.color ?: cell.agent.accent(),
                            model = harness?.model,
                            statusLabel = harness?.chip ?: when {
                                harness == null -> "Set up"
                                else -> null
                            },
                            dimmed = harness == null || (!harness.entry.isReady && !harness.entry.running && !harness.cloud),
                            onClick = {
                                if (needsSetup(harness)) onOpenHarnessSettings(cell.agent)
                                else onOpenAgentsMenu(cell.agent)
                            },
                            modifier = Modifier.weight(1f).fillMaxHeight()
                        )
                    }
                }
                repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
            }
            Spacer(Modifier.height(6.dp))
        }

        // ------------------------------------------------------------ pinned
        CoreSectionHeader(title = "Pinned", compact = true)
        val heroPath = heroEntry?.pathFor(scope)
        if (heroEntry != null && heroPath != null) {
            val heroStat = stats[heroPath]
            val lastSync = generatedRules
                .mapNotNull { entry -> entry.pathFor(scope)?.let { path -> stats[path] } }
                .filter { it.exists }
                .maxOfOrNull { it.modifiedMs } ?: 0L
            val needsSync = heroStat != null && heroStat.exists && lastSync > 0L &&
                heroStat.modifiedMs > lastSync + DriftCheck.MTIME_TOLERANCE_MS
            HeroTile(
                title = heroEntry.label,
                // the phone home prefix is noise in a tile: show it as ~ (the real path stays for Open)
                subtitle = if (scope == CoreScope.PHONE) heroPath.replaceFirst(home.absolutePath, "~") else heroPath,
                hint = when {
                    statsLoading && heroStat == null -> "Checking…"
                    heroStat == null -> "Not checked yet"
                    !heroStat.exists -> heroStat.error?.let { "Unavailable" } ?: "Missing"
                    needsSync -> "Changed after the last sync"
                    lastSync > 0L -> "In sync with the harness copies"
                    else -> "No generated copies found"
                },
                icon = Icons.Outlined.Gavel,
                badges = listOf(roleBadge(CoreRole.SOURCE)),
                actions = {
                    if (needsSync) {
                        TextButton(onClick = { onQuickRun(CoreRunAction.SYNC_ALL) }) {
                            Text("Run sync-all", fontSize = 11.sp)
                        }
                    }
                    TextButton(onClick = { onOpenFile(heroPath, scope, false) }) {
                        Text("Open", fontSize = 11.sp)
                    }
                }
            )
            Spacer(Modifier.height(6.dp))
        }
        pinnedItems.chunked(2).forEach { row ->
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                row.forEach { item ->
                    PinnedFileTile(
                        item = item,
                        stat = stats[item.path],
                        loading = statsLoading,
                        scope = scope,
                        onOpen = onOpenFile,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (row.size == 1) Spacer(Modifier.weight(1f))
            }
            Spacer(Modifier.height(6.dp))
        }

        // ------------------------------------------------------------ live now
        CoreSectionHeader(title = "Live now", compact = true)
        if (liveChats.isEmpty() && !ciLive) {
            CoreStateBanner(CoreBannerState.Empty, "No running chats or agents.")
        } else {
            ListCard {
                liveChats.forEachIndexed { index, chat ->
                    ListCardRow(
                        title = chat.title,
                        subtitle = chat.agent.label() + if (chat.subagent) " · subagent" else "",
                        leading = { AgentMark(chat.agent, size = 28.dp, statusColor = chat.agent.accent()) },
                        chip = elapsedText(now - chat.startedAtMs),
                        chipColor = chat.agent.accent(),
                        showDivider = index > 0,
                        onClick = chat.onClick
                    )
                }
                if (ciLive && ciRun != null) {
                    ListCardRow(
                        title = ciRun.workflow.ifBlank { "CI run" },
                        subtitle = listOfNotNull(
                            ciRun.branch.takeIf { it.isNotBlank() },
                            elapsedText(now - ciRun.createdAtMs)
                        ).joinToString(" · "),
                        leading = {
                            Icon(
                                Icons.Outlined.Sync,
                                null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(15.dp)
                            )
                        },
                        chip = if (ciRun.state == CiState.QUEUED) "Queued" else "Running",
                        chipColor = MaterialTheme.colorScheme.primary,
                        showDivider = liveChats.isNotEmpty()
                    )
                }
            }
        }

        // ------------------------------------------------------------ quick run
        CoreSectionHeader(title = "Quick run", compact = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            QuickRunTile("Sync all", Icons.Outlined.Sync, SuccessGreen, CoreRunAction.SYNC_ALL, onQuickRun, Modifier.weight(1f))
            QuickRunTile("Model sync", Icons.Outlined.Tune, MaterialTheme.colorScheme.primary, CoreRunAction.MODEL_SYNC, onQuickRun, Modifier.weight(1f))
            QuickRunTile("Lab bundle", Icons.Outlined.CloudUpload, MaterialTheme.colorScheme.tertiary, CoreRunAction.LAB_BUNDLE, onQuickRun, Modifier.weight(1f))
            QuickRunTile("Logs", Icons.Outlined.Article, WarningAmber, CoreRunAction.LOGS, onQuickRun, Modifier.weight(1f))
        }

        // ------------------------------------------------------------ drift
        if (snapshot.hasCloudBox) {
            CoreSectionHeader(title = "Phone vs kirino-lab", compact = true)
            DriftHero(
                report = drift,
                loading = driftLoading,
                onRefresh = { driftTick++ }
            )
        }
    }
}

// -------------------------------------------------------------------- power strip

/**
 * The POWER strip at the top of the Overview: one dense row per harness (status dot, name, version
 * when the updater knows one, and the same start / restart / stop the agents menu offers on its
 * entries - a stop behind the menu's confirmation), and one updates row backed by
 * [HarnessUpdateManager]. Versions and updates are the phone's harnesses, so they show in the phone
 * scope only.
 */
@Composable
private fun PowerSection(
    harnesses: List<AgentHarnessStatus>,
    phoneScope: Boolean,
    updateItems: Map<AgentKind, HarnessUpdateManager.HarnessUpdateItem>,
    updateSelected: Set<AgentKind>,
    onCheckUpdates: (() -> Unit)?,
    onUpdateAll: (() -> Unit)?
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // a stop ends the harness and its running chats (the agents menu asks first): confirm like it
    var pendingStop by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 7.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Bolt, null, tint = WarningAmber, modifier = Modifier.size(12.dp))
                Spacer(Modifier.width(4.dp))
                Text(
                    "POWER",
                    modifier = Modifier.weight(1f),
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = muted
                )
                val busy = updateItems.values.firstNotNullOfOrNull { item ->
                    when (item.status) {
                        HarnessUpdateManager.Status.CHECKING -> "Checking…"
                        HarnessUpdateManager.Status.UPDATING -> "Updating…"
                        else -> null
                    }
                }
                if (busy != null) Text(busy, fontSize = 9.sp, color = muted)
            }
            harnesses.forEach { harness ->
                PowerHarnessRow(
                    harness = harness,
                    update = updateItems[harness.agent].takeIf { phoneScope },
                    onStopRequest = { name, action -> pendingStop = name to action }
                )
            }
            if (harnesses.isEmpty()) {
                Text(
                    "No harnesses in this scope",
                    fontSize = 10.sp,
                    color = muted,
                    modifier = Modifier.padding(vertical = 3.dp)
                )
            }
            if (phoneScope) PowerUpdatesRow(updateItems, updateSelected, onCheckUpdates, onUpdateAll)
        }
    }
    pendingStop?.let { (name, action) ->
        AlertDialog(
            onDismissRequest = { pendingStop = null },
            title = { Text("Stop $name?") },
            text = { Text("The harness and its running chats are stopped.") },
            confirmButton = {
                TextButton(onClick = {
                    pendingStop = null
                    action()
                }) { Text(L.common.stop) }
            },
            dismissButton = {
                TextButton(onClick = { pendingStop = null }) { Text(L.common.cancel) }
            }
        )
    }
}

@Composable
private fun PowerHarnessRow(
    harness: AgentHarnessStatus,
    update: HarnessUpdateManager.HarnessUpdateItem?,
    onStopRequest: (String, () -> Unit) -> Unit
) {
    val entry = harness.entry
    val name = harness.agent.label()
    val version = update?.let { item ->
        val installed = item.installedVersion
        val latest = item.latestVersion
        when {
            installed != null && latest != null && installed != latest -> "$installed → $latest"
            latest != null -> latest
            else -> installed
        }
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 22.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(harness.color))
        Spacer(Modifier.width(6.dp))
        Text(
            name,
            fontSize = 10.5.sp,
            fontWeight = FontWeight.Medium,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1
        )
        Spacer(Modifier.width(6.dp))
        Text(
            version.orEmpty(),
            modifier = Modifier.weight(1f),
            fontSize = 9.sp,
            color = if (update?.status == HarnessUpdateManager.Status.UPDATE_AVAILABLE) SuccessGreen
            else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        // the agents menu's own choices: nothing while a change is in flight, its fix pill when one is
        // needed, restart and stop while it runs, start otherwise
        if (!entry.pending) {
            if (entry.running) {
                entry.onRestart?.let { PowerIcon(Icons.Outlined.RestartAlt, "Restart $name", it) }
                entry.onStop?.let { action ->
                    PowerIcon(Icons.Outlined.PowerSettingsNew, "Stop $name") { onStopRequest(name, action) }
                }
            } else {
                val fix = entry.action
                if (fix != null) {
                    PowerTextAction(fix.label, fix.onClick)
                } else {
                    (entry.onStart ?: entry.onRestart)?.let { PowerIcon(Icons.Filled.PlayArrow, "Start $name", it) }
                }
            }
        }
    }
}

/** One small icon button of a power row (its label is the click action, read once by TalkBack). */
@Composable
private fun PowerIcon(icon: ImageVector, description: String, onClick: () -> Unit) {
    Box(
        Modifier
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .size(22.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            modifier = Modifier.size(14.dp)
        )
    }
}

@Composable
private fun PowerUpdatesRow(
    updateItems: Map<AgentKind, HarnessUpdateManager.HarnessUpdateItem>,
    updateSelected: Set<AgentKind>,
    onCheckUpdates: (() -> Unit)?,
    onUpdateAll: (() -> Unit)?
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    // what "Update all" would really update: a selected harness this phone can update
    val available = updateItems.count { (kind, item) ->
        kind in updateSelected && item.canUpdate && item.status == HarnessUpdateManager.Status.UPDATE_AVAILABLE
    }
    val statuses = updateItems.values.map { it.status }
    val status = when {
        statuses.isEmpty() || statuses.all { it == HarnessUpdateManager.Status.IDLE } -> "not checked"
        HarnessUpdateManager.Status.UPDATING in statuses -> "updating…"
        HarnessUpdateManager.Status.CHECKING in statuses -> "checking…"
        available > 0 -> "$available available"
        HarnessUpdateManager.Status.ERROR in statuses -> "check failed"
        HarnessUpdateManager.Status.CHECK_ONLY in statuses -> "version unknown"
        else -> "up to date"
    }
    Row(Modifier.fillMaxWidth().padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Updates", fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = muted)
        Spacer(Modifier.width(6.dp))
        Text(
            status,
            modifier = Modifier.weight(1f),
            fontSize = 9.5.sp,
            color = if (available > 0) SuccessGreen else muted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (available > 0 && onUpdateAll != null) {
            PowerTextAction("Update all", onUpdateAll)
        } else if (onCheckUpdates != null) {
            PowerTextAction("Check", onCheckUpdates)
        }
    }
}

@Composable
private fun PowerTextAction(label: String, onClick: () -> Unit) {
    Text(
        label,
        modifier = Modifier
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .clip(RoundedCornerShape(6.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 2.dp),
        fontSize = 10.sp,
        fontWeight = FontWeight.SemiBold,
        color = MaterialTheme.colorScheme.primary
    )
}

// -------------------------------------------------------------------- stats tiles

private sealed interface MemorySummary {
    data object Loading : MemorySummary
    data class Ready(val memories: List<MemoryBridgeClient.Memory>) : MemorySummary
    data class Failed(val message: String) : MemorySummary
}

@Composable
private fun MemoryStatTile(
    summary: MemorySummary,
    scope: CoreScope,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier
) {
    // Memories come from the phone's bridge; in the Lab scope say so instead of implying box data.
    val label = if (scope == CoreScope.LAB) "Memories · Phone" else "Memories"
    val startOfDay = remember {
        LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    }
    when (summary) {
        MemorySummary.Loading -> StatTile(
            label = label, value = "…", delta = "Reading the memory bridge",
            accent = MaterialTheme.colorScheme.tertiary, modifier = modifier
        )
        is MemorySummary.Failed -> StatTile(
            label = label, value = "–", delta = "Offline · tap to retry",
            deltaColor = MaterialTheme.colorScheme.error,
            accent = MaterialTheme.colorScheme.tertiary, modifier = modifier, onClick = onRetry
        )
        is MemorySummary.Ready -> {
            val list = summary.memories
            val addedToday = list.count { it.updated >= startOfDay }
            val week = remember(list) {
                val day = 86_400_000L
                val todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
                (6 downTo 0).map { back ->
                    val from = todayStart - back * day
                    list.count { it.updated in from until from + day }.toFloat()
                }
            }
            StatTile(
                label = label,
                value = list.size.toString(),
                delta = if (addedToday > 0) "+$addedToday today" else "Nothing new today",
                deltaColor = if (addedToday > 0) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant,
                accent = MaterialTheme.colorScheme.tertiary,
                chart = {
                    MiniBarsChart(
                        week,
                        MaterialTheme.colorScheme.tertiary,
                        Modifier.fillMaxWidth().height(18.dp)
                    )
                },
                modifier = modifier
            )
        }
    }
}

@Composable
private fun CiStatTile(
    status: CiStatus?,
    loading: Boolean,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val value: String
    val delta: String
    val accent: Color
    when (status) {
        null -> {
            value = "…"
            delta = if (loading) "Checking…" else "Not checked"
            accent = MaterialTheme.colorScheme.primary
        }
        is CiStatus.Run -> {
            value = when (status.state) {
                CiState.SUCCESS -> "Passing"
                CiState.FAILURE -> "Failing"
                CiState.RUNNING -> "Running"
                CiState.QUEUED -> "Queued"
                CiState.CANCELLED -> "Cancelled"
                CiState.OTHER -> "Done"
            }
            delta = listOfNotNull(
                status.branch.takeIf { it.isNotBlank() },
                durationText(status.durationMs),
                if (status.apkReady) "APK ready" else null,
                ageText(status.ageMs())
            ).joinToString(" · ")
            accent = when (status.state) {
                CiState.SUCCESS -> SuccessGreen
                CiState.FAILURE -> MaterialTheme.colorScheme.error
                else -> MaterialTheme.colorScheme.primary
            }
        }
        CiStatus.NotConfigured -> {
            value = "–"
            delta = "CI not configured"
            accent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        CiStatus.Offline -> {
            value = "–"
            delta = "Offline · tap to retry"
            accent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        CiStatus.NoRuns -> {
            value = "–"
            delta = "No runs yet"
            accent = MaterialTheme.colorScheme.onSurfaceVariant
        }
        is CiStatus.Failed -> {
            value = "!"
            delta = status.message.take(90)
            accent = MaterialTheme.colorScheme.error
        }
    }
    StatTile(
        label = "Last CI",
        value = value,
        delta = delta,
        accent = accent,
        modifier = modifier,
        onClick = onRefresh
    )
}

// -------------------------------------------------------------------- harness tiles

private data class HarnessCell(val agent: AgentKind, val harness: AgentHarnessStatus?)

/** A harness opens its Settings page only when it still has to be installed, signed in or set up. */
private fun needsSetup(harness: AgentHarnessStatus?): Boolean {
    if (harness == null) return true
    val entry = harness.entry
    if (entry.isSignedOut) return true
    val action = entry.action?.label ?: return !entry.isReady && !entry.running && !entry.stoppedByUser
    return action == L.common.install || action == L.common.setUp || action == L.common.signIn
}

@Composable
private fun AddBoxTile(onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.semantics { contentDescription = "Add box" },
        shape = CoreTileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f))
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .fillMaxHeight()
                .heightIn(min = 100.dp)
                .clickable(onClick = onClick)
                .padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            Box(
                Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    Icons.Outlined.Add,
                    null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(19.dp)
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                "Add box",
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                "kirino-lab",
                fontSize = 9.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

// -------------------------------------------------------------------- pinned tiles

private data class PinnedItem(
    val path: String,
    val label: String,
    val kind: CoreEntryKind,
    val entry: CoreCatalogEntry?
)

@Composable
private fun PinnedFileTile(
    item: PinnedItem,
    stat: CoreStat?,
    loading: Boolean,
    scope: CoreScope,
    onOpen: (path: String, scope: CoreScope, isDir: Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val missing = stat != null && !stat.exists
    val badges = ArrayList<CoreBadge>()
    if (item.entry?.hasKeys == true || CoreCatalog.isNeverListed(item.path, scope)) badges.add(keysBadge())
    if (missing) badges.add(missingBadge())
    FileTile(
        label = item.label,
        meta = statMeta(stat, item.kind, loading),
        icon = if (item.kind == CoreEntryKind.FOLDER) Icons.Outlined.Folder else Icons.Outlined.Description,
        iconTint = if (item.entry != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary,
        role = item.entry?.let { roleBadge(it.roleFor(scope)) },
        badges = badges,
        missing = missing,
        onClick = { onOpen(item.path, scope, item.kind == CoreEntryKind.FOLDER) },
        modifier = modifier,
        dense = true
    )
}

// -------------------------------------------------------------------- live now / quick run / drift

@Composable
private fun QuickRunTile(
    label: String,
    icon: ImageVector,
    accent: Color,
    action: CoreRunAction,
    onQuickRun: (CoreRunAction) -> Unit,
    modifier: Modifier = Modifier
) {
    ActionTile(label = label, icon = icon, accent = accent, onClick = { onQuickRun(action) }, modifier = modifier)
}

@Composable
private fun DriftHero(
    report: DriftReport?,
    loading: Boolean,
    onRefresh: () -> Unit
) {
    if (report == null) {
        HeroTile(
            title = "Phone vs kirino-lab",
            subtitle = if (loading) "Checking both machines…" else "Not checked yet",
            hint = "Compares file metadata only, never contents.",
            icon = Icons.Outlined.DesktopWindows,
            actions = {
                TextButton(onClick = onRefresh) {
                    Text(if (loading) "Checking…" else "Check", fontSize = 11.sp)
                }
            }
        )
        return
    }
    if (!report.labReachable) {
        HeroTile(
            title = "kirino-lab unreachable",
            subtitle = "The drift check could not read the box",
            hint = "Last checked ${ageText(report.ageMs())}. Wake the box, then retry.",
            icon = Icons.Outlined.Cloud,
            iconTint = MaterialTheme.colorScheme.error,
            accent = MaterialTheme.colorScheme.error,
            badges = listOf(CoreBadge("Offline", MaterialTheme.colorScheme.error)),
            actions = {
                TextButton(onClick = onRefresh) { Text("Retry", fontSize = 11.sp) }
            }
        )
        return
    }
    val drifted = report.items.filter { it.state.isDrift }
    HeroTile(
        title = "Phone vs kirino-lab",
        subtitle = "${report.inSyncCount} in sync · ${report.driftedCount} drifted",
        hint = if (drifted.isEmpty()) {
            "Everything paired is in sync. Checked ${ageText(report.ageMs())}."
        } else {
            drifted.take(3).joinToString(" · ") { "${it.label}: ${driftSide(it)}" }
        },
        icon = Icons.Outlined.DesktopWindows,
        badges = if (drifted.isEmpty()) listOf(CoreBadge("In sync", SuccessGreen))
        else listOf(CoreBadge("${drifted.size} drifted", WarningAmber)),
        actions = {
            TextButton(onClick = onRefresh) {
                Text(if (loading) "Checking…" else "Refresh", fontSize = 11.sp)
            }
        }
    )
}

private fun driftSide(item: DriftItem): String = when (item.state) {
    DriftState.PHONE_NEWER -> "phone newer"
    DriftState.LAB_NEWER -> "lab newer"
    DriftState.PHONE_ONLY -> "phone only"
    DriftState.LAB_ONLY -> "lab only"
    DriftState.DIFFERS -> "differs"
    DriftState.MISSING_BOTH -> "missing on both"
    DriftState.IN_SYNC -> "in sync"
}

// -------------------------------------------------------------------- small shared pieces

@Composable
private fun roleBadge(role: CoreRole): CoreBadge = when (role) {
    CoreRole.SOURCE -> CoreBadge("Source", MaterialTheme.colorScheme.primary)
    CoreRole.GENERATED -> CoreBadge("Generated", MaterialTheme.colorScheme.tertiary)
    CoreRole.COPY -> CoreBadge("Copy", MaterialTheme.colorScheme.secondary)
    CoreRole.LIVE -> CoreBadge("Live", SuccessGreen)
}

@Composable
private fun keysBadge(): CoreBadge = CoreBadge("Keys", WarningAmber)

@Composable
private fun missingBadge(): CoreBadge =
    CoreBadge("Missing", MaterialTheme.colorScheme.error)

private fun statMeta(stat: CoreStat?, kind: CoreEntryKind, loading: Boolean): String {
    if (stat == null) return if (loading) "Checking…" else "Not checked"
    if (!stat.exists) return statProblem(stat)
    val modified = modifiedText(stat.modifiedMs)
    return if (stat.isDir || kind == CoreEntryKind.FOLDER) {
        listOfNotNull(modified, stat.itemCount?.let { "$it items" }).joinToString(" · ")
    } else {
        listOfNotNull(modified, FileKinds.formatSize(stat.sizeBytes)).joinToString(" · ")
    }
}

/** A failed stat is either a plain absence or a real read error; the source's message tells them apart. */
private fun statProblem(stat: CoreStat): String {
    val message = stat.error.orEmpty()
    return if (message.contains("does not exist", ignoreCase = true) ||
        message.contains("no such file", ignoreCase = true)
    ) "Missing" else "Could not read"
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

private fun compactCount(value: Long): String {
    if (value < 1_000) return value.toString()
    val units = listOf("k", "M", "B")
    var v = value.toDouble()
    var unit = -1
    while (v >= 999.5 && unit < units.lastIndex) {
        v /= 1_000
        unit++
    }
    val text = if (v >= 100) String.format(Locale.US, "%.0f", v) else String.format(Locale.US, "%.1f", v)
    return text.trimEnd('0').trimEnd('.') + units[unit]
}

private fun durationText(ms: Long): String {
    val total = (ms / 1_000).coerceAtLeast(0)
    val h = total / 3_600
    val m = (total % 3_600) / 60
    val s = total % 60
    return when {
        h > 0 -> "${h}h ${m}m"
        m > 0 -> "${m}m ${s}s"
        else -> "${s}s"
    }
}

private fun elapsedText(ms: Long): String {
    val total = (ms / 1_000).coerceAtLeast(0)
    val h = total / 3_600
    val m = (total % 3_600) / 60
    val s = total % 60
    return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
    else String.format(Locale.US, "%d:%02d", m, s)
}

private fun ageText(ms: Long): String = when {
    ms < 60_000 -> "just now"
    ms < 3_600_000 -> "${ms / 60_000}m ago"
    ms < 86_400_000 -> "${ms / 3_600_000}h ago"
    else -> "${ms / 86_400_000}d ago"
}
