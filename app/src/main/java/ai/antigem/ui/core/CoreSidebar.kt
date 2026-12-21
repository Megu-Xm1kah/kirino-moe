package ai.antigem.ui.core

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.PlayCircle
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Timeline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import ai.antigem.data.core.CoreEntryKind
import ai.antigem.data.core.CorePinnedStore
import ai.antigem.data.core.CoreScope
import ai.antigem.data.core.CoreStatus
import ai.antigem.data.daemon.GitApiClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentStatusEntry
import ai.antigem.ui.agents.SegmentedSelector
import ai.antigem.ui.agents.rememberAgentStatusSnapshot
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.accent
import ai.antigem.ui.core.tabs.ActivityTab
import ai.antigem.ui.core.tabs.ActivityToday
import ai.antigem.ui.core.tabs.CoreRunAction
import ai.antigem.ui.core.tabs.FilesTab
import ai.antigem.ui.core.tabs.MemoryTab
import ai.antigem.ui.core.tabs.OverviewTab
import ai.antigem.ui.core.tabs.RunTab
import ai.antigem.ui.core.tabs.liveChatsOf
import ai.antigem.ui.settings.SettingsSection

/** One tab of the Core panel. The bar and the content switch both read this list, so a tab is one entry. */
enum class CoreTab(val label: String, val icon: ImageVector) {
    OVERVIEW("Overview", Icons.Outlined.Dashboard),
    FILES("Files", Icons.Outlined.FolderOpen),
    MEMORY("Memory", Icons.Outlined.Psychology),
    ACTIVITY("Activity", Icons.Outlined.Timeline),
    RUN("Run", Icons.Outlined.PlayCircle)
}

/**
 * The Core panel (docs/right-sidebar.md): a right-edge overlay over the chat with the agent setup as tabs.
 *
 * It is a launcher, not a second file manager or settings app: opening a file, folder, memory or harness page
 * goes out through the callbacks to the screen that already owns that route, and the panel closes first so Back
 * returns to the chat. The active tab and scope survive a close while the chat lives; the tabs themselves
 * (search text included) leave composition, so they start clean on reopen.
 *
 * The panel's content composes only while it is open (AnimatedVisibility), so a closed panel costs nothing
 * beyond the two remembered values. [onOpenAgentsMenu] is the chat header's agents menu, not a second copy.
 */
@Composable
fun CoreSidebar(
    visible: Boolean,
    /** While a swipe from the chat is in progress: 0 = closed, 1 = fully open - the panel follows it. */
    dragOpen: Float? = null,
    onClose: () -> Unit,
    entries: List<AgentStatusEntry>,
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel? = null,
    conversations: List<Conversation> = emptyList(),
    projectPath: String? = null,
    /** The project CI runs for (the active project); falls back to [projectPath]. */
    ciProjectPath: String? = null,
    onOpenAgentsMenu: (AgentKind?) -> Unit = {},
    onAddBox: () -> Unit = {},
    onOpenFile: (path: String, scope: CoreScope, isDir: Boolean) -> Unit = { _, _, _ -> },
    onOpenFolder: (path: String, scope: CoreScope) -> Unit = { _, _ -> },
    onOpenSettings: (SettingsSection) -> Unit = {},
    onOpenChat: (String) -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onEditScript: (String) -> Unit = {}
) {
    val context = LocalContext.current
    // Kept across a close (the chat keeps them), reset by a new chat screen.
    var tab by remember { mutableStateOf(CoreTab.OVERVIEW) }
    var scope by remember { mutableStateOf(CoreScope.PHONE) }
    // The machine the Add pin dialog writes to; null while it is closed.
    var pinScope by remember { mutableStateOf<CoreScope?>(null) }
    // Swipe right to close: the panel follows the finger, then closes or snaps back. 0 at rest.
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val swipeDrag = rememberDraggableState { delta ->
        swipeOffset = (swipeOffset + delta).coerceAtLeast(0f)
    }
    val swipeClosePx = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(visible) { if (visible) swipeOffset = 0f }

    // The stat cache belongs to one open (docs/right-sidebar.md, Refresh rules).
    LaunchedEffect(visible) {
        if (visible) CoreStatus.clearCache() else pinScope = null
    }

    // CI reads the active project's git repo and branch (GitApiClient goes through the bridge, which owns the
    // project folder, so a remote project is read on its own machine). Only while the panel is open.
    var ciRepo by remember(ciProjectPath, projectPath) { mutableStateOf<String?>(null) }
    var ciBranch by remember(ciProjectPath, projectPath) { mutableStateOf<String?>(null) }
    LaunchedEffect(ciProjectPath, projectPath, visible, tab) {
        if (!visible || tab != CoreTab.OVERVIEW) return@LaunchedEffect
        val path = ciProjectPath?.takeIf { it.isNotBlank() }
            ?: projectPath?.takeIf { it.isNotBlank() }
            ?: return@LaunchedEffect
        val config = runCatching { GitApiClient.getConfig(path) }.getOrNull()
        val status = runCatching { GitApiClient.getStatus(path) }.getOrNull()
        ciRepo = config?.remoteUrl?.let(::githubRepoOf)
        ciBranch = status?.branch?.takeIf { it.isNotBlank() && it != "HEAD" }
    }

    // 0 = closed, 1 = fully open. A swipe from the chat drives it while the finger is down (dragOpen);
    // a tap on the Core icon animates it. The panel follows the finger exactly like the left drawer.
    val slide = remember { Animatable(if (visible) 1f else 0f) }
    var shown by remember { mutableStateOf(visible) }
    LaunchedEffect(visible, dragOpen) {
        when {
            dragOpen != null -> { shown = true; slide.snapTo(dragOpen.coerceIn(0f, 1f)) }
            visible -> { shown = true; slide.animateTo(1f, tween(260)) }
            shown -> { slide.animateTo(0f, tween(220)); shown = false }
        }
    }
    // The panel is its own window while it is open, so an app-level floating overlay (the app switcher pill
    // on the right edge) can never draw over it. It stays up through the slide-out, then leaves composition.
    if (shown) {
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnClickOutside = false
            )
        ) {
            // the scrim below is the dim: the window itself stays clear
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                window?.setDimAmount(0f)
                onDispose { }
            }

            BoxWithConstraints(modifier.fillMaxSize()) {
                // min(400.dp, 92%) in portrait, capped at 420.dp on wide windows.
                val panelWidth = if (maxWidth >= 600.dp) 420.dp else minOf(400.dp, maxWidth * 0.92f)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // the dim follows the slide without recomposing the panel per frame
                        .graphicsLayer { alpha = slide.value * 0.5f }
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClose
                        )
                )

                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(panelWidth)
                        // the open swipe from the chat and the close swipe both drive it: the panel
                        // follows the finger, then settles open or closed
                        .graphicsLayer { translationX = (1f - slide.value) * size.width + swipeOffset }
                        .draggable(
                                state = swipeDrag,
                                orientation = Orientation.Horizontal,
                                enabled = visible,
                                onDragStopped = { velocity ->
                                    if (swipeOffset > swipeClosePx || velocity > 900f) {
                                        onClose()
                                    } else {
                                        animate(
                                            initialValue = swipeOffset,
                                            targetValue = 0f,
                                            animationSpec = tween(180)
                                        ) { value, _ -> swipeOffset = value }
                                    }
                                }
                            ),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f)),
                        shadowElevation = 16.dp
                    ) {
                        // Back inside the panel wins over the chat's own Back handlers (it composes after them).
                        BackHandler(enabled = visible, onBack = onClose)

                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .navigationBarsPadding()
                        ) {
                            val snapshot = rememberAgentStatusSnapshot(
                                entries = entries,
                                // content only composes while the panel is open (or sliding out)
                                expanded = true,
                                cloudTab = scope == CoreScope.LAB,
                                cloudMachineState = null,
                                onDismiss = {},
                                onCodexSignIn = {},
                                viewModel = viewModel
                            )
                            var refreshKey by remember { mutableIntStateOf(0) }
                            DisposableEffect(Unit) {
                                onDispose { CoreStatus.clearCache() }
                            }

                            // ------------------------------------------------------------ header
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 14.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(11.dp))
                                        .background(
                                            Brush.linearGradient(
                                                listOf(AgentKind.AGY.accent(), AgentKind.CLAUDE.accent())
                                            )
                                        ),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        Icons.Outlined.Hub,
                                        contentDescription = null,
                                        tint = Color.White,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        text = "Core",
                                        fontSize = 16.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Box(
                                            Modifier
                                                .size(6.dp)
                                                .clip(CircleShape)
                                                .background(
                                                    if (snapshot.liveHarnessCount > 0) Color(0xFF22C55E)
                                                    else MaterialTheme.colorScheme.outline
                                                )
                                        )
                                        Spacer(Modifier.width(5.dp))
                                        Text(
                                            text = if (snapshot.liveHarnessCount == 1) "1 harness live"
                                            else "${snapshot.liveHarnessCount} harnesses live",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                IconButton(onClick = { CoreStatus.clearCache(); refreshKey++ }) {
                                    Icon(Icons.Outlined.Refresh, L.common.refresh, modifier = Modifier.size(19.dp))
                                }
                                IconButton(onClick = onClose) {
                                    Icon(Icons.Outlined.Close, L.common.close, modifier = Modifier.size(19.dp))
                                }
                            }

                            // ------------------------------------------------------------ scope
                            if (snapshot.hasCloudBox) {
                                SegmentedSelector(
                                    options = listOf(CoreScope.PHONE to "Phone", CoreScope.LAB to "kirino-lab"),
                                    selected = scope,
                                    accent = MaterialTheme.colorScheme.primary,
                                    onSelect = { next ->
                                        if (next != scope) {
                                            scope = next
                                            CoreStatus.clearCache()
                                        }
                                    },
                                    modifier = Modifier.padding(horizontal = 14.dp)
                                )
                                Spacer(Modifier.height(6.dp))
                            }

                            // ------------------------------------------------------------ tab bar
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                horizontalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                CoreTab.entries.forEach { item ->
                                    val selected = item == tab
                                    val tint = if (selected) MaterialTheme.colorScheme.primary
                                    else MaterialTheme.colorScheme.onSurfaceVariant
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .a11yMinTouchTarget(LocalTalkBackOn.current)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(
                                                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.12f)
                                                else Color.Transparent
                                            )
                                            .clickable(role = Role.Tab) { tab = item }
                                            .padding(vertical = 6.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally
                                    ) {
                                        Icon(
                                            item.icon,
                                            contentDescription = item.label,
                                            tint = tint,
                                            modifier = Modifier.size(19.dp)
                                        )
                                        Spacer(Modifier.height(2.dp))
                                        Text(
                                            text = item.label,
                                            fontSize = 9.5.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                            color = tint,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }

                            HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))

                            // ------------------------------------------------------------ tab content
                            // A new scope or a refresh starts the visible tab over; a close disposes it, and with it
                            // every tab's own state (search text included).
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                val liveChats = remember(conversations) { liveChatsOf(conversations) }
                                val activityToday = remember(conversations) {
                                    val start = java.time.LocalDate.now()
                                        .atStartOfDay(java.time.ZoneId.systemDefault())
                                        .toInstant()
                                        .toEpochMilli()
                                    ActivityToday(chats = conversations.count { it.createdAt >= start })
                                }
                                key(scope, refreshKey) {
                                    when (tab) {
                                        CoreTab.OVERVIEW -> OverviewTab(
                                            snapshot = snapshot,
                                            modifier = Modifier.fillMaxSize(),
                                            scope = scope,
                                            liveChats = liveChats,
                                            ciRepo = ciRepo,
                                            ciBranch = ciBranch,
                                            refreshKey = refreshKey,
                                            onOpenAgentsMenu = { agent -> onClose(); onOpenAgentsMenu(agent) },
                                            onOpenHarnessSettings = { agent -> onClose(); onOpenSettings(settingsSectionFor(agent)) },
                                            onAddBox = { onClose(); onAddBox() },
                                            onOpenFile = { path, fileScope, isDir -> onClose(); onOpenFile(path, fileScope, isDir) },
                                            onQuickRun = { action ->
                                                // Logs opens the server log; the scripts go to their Run tab, where
                                                // the exact command is shown and confirmed before anything runs.
                                                if (action == CoreRunAction.LOGS) {
                                                    onClose()
                                                    onOpenLogs()
                                                } else {
                                                    tab = CoreTab.RUN
                                                }
                                            },
                                            // the harness updater needs the app's ChatViewModel for the installed versions
                                            onCheckUpdates = viewModel?.let { vm ->
                                                { ai.antigem.data.agents.HarnessUpdateManager.checkForUpdates(context, vm) }
                                            },
                                            onUpdateAll = viewModel?.let { vm ->
                                                { ai.antigem.data.agents.HarnessUpdateManager.updateAllAvailable(context, vm) }
                                            }
                                        )

                                        CoreTab.FILES -> FilesTab(
                                            scope = scope,
                                            modifier = Modifier.fillMaxSize(),
                                            refreshKey = refreshKey,
                                            onOpen = { path, fileScope, isDir -> onClose(); onOpenFile(path, fileScope, isDir) },
                                            onOpenFolder = { path, fileScope -> onClose(); onOpenFolder(path, fileScope) },
                                            // the pin dialog floats over the panel, so it stays open behind it
                                            onAddPin = { pinScope = scope }
                                        )

                                        CoreTab.MEMORY -> MemoryTab(
                                            onManageMemories = { onClose(); onOpenSettings(SettingsSection.AGENT_MEMORY) },
                                            onOpenFile = { path -> onClose(); onOpenFile(path, scope, false) },
                                            onOpenFolder = { path -> onClose(); onOpenFolder(path, scope) },
                                            modifier = Modifier.fillMaxSize(),
                                            scope = scope
                                        )

                                        CoreTab.ACTIVITY -> ActivityTab(
                                            modifier = Modifier.fillMaxSize(),
                                            today = activityToday,
                                            projectPath = projectPath,
                                            onOpenChat = { id -> onClose(); onOpenChat(id) }
                                        )

                                        CoreTab.RUN -> RunTab(
                                            scope = scope,
                                            modifier = Modifier.fillMaxSize(),
                                            onOpenLogs = { onClose(); onOpenLogs() },
                                            onEditScript = { path -> onClose(); onEditScript(path) }
                                        )
                                    }
                                }
                            }
                        }
                    }
            }
        }
    }

    pinScope?.let { target ->
        AddPinDialog(scope = target, onDismiss = { pinScope = null })
    }
}

/** "owner/name" from a GitHub remote (https, ssh or git://), or null when it is not a GitHub URL. */
private fun githubRepoOf(remoteUrl: String): String? {
    val url = remoteUrl.trim().trimEnd('/').removeSuffix(".git")
    if (url.isBlank()) return null
    val tail = when {
        "github.com/" in url -> url.substringAfter("github.com/")
        "github.com:" in url -> url.substringAfter("github.com:")
        else -> return null
    }
    val parts = tail.trim('/').split('/')
    if (parts.size != 2 || parts.any { it.isBlank() }) return null
    return "${parts[0]}/${parts[1]}"
}

/**
 * The Add pin dialog: a path (and optional label) on [scope], with duplicate detection. A path already pinned on
 * that machine is an error instead of a second pin ([CorePinnedStore.add] would return null anyway).
 */
@Composable
private fun AddPinDialog(scope: CoreScope, onDismiss: () -> Unit) {
    val context = LocalContext.current
    remember(context) { CorePinnedStore.init(context) }
    var path by remember(scope) { mutableStateOf("") }
    var label by remember(scope) { mutableStateOf("") }
    var kind by remember(scope) { mutableStateOf(CoreEntryKind.FILE) }
    val clean = path.trim()
    val duplicate = clean.isNotBlank() && CorePinnedStore.find(clean, scope) != null
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = "Add pin",
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "Pin a file or folder on ${if (scope == CoreScope.PHONE) "this phone" else "kirino-lab"}.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = path,
                    onValueChange = { path = it },
                    label = { Text("Path") },
                    singleLine = true,
                    isError = duplicate,
                    modifier = Modifier.fillMaxWidth()
                )
                if (duplicate) {
                    Text(
                        text = "Already pinned on this machine.",
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error
                    )
                }
                OutlinedTextField(
                    value = label,
                    onValueChange = { label = it },
                    label = { Text("Label (optional)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                SegmentedSelector(
                    options = listOf(CoreEntryKind.FILE to "File", CoreEntryKind.FOLDER to "Folder"),
                    selected = kind,
                    accent = MaterialTheme.colorScheme.primary,
                    onSelect = { kind = it }
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = clean.isNotBlank() && !duplicate,
                onClick = {
                    if (CorePinnedStore.add(clean, label, kind, scope) != null) onDismiss()
                }
            ) { Text("Pin") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

/** The Settings page that sets up one harness, opened from the panel's harness tiles. */
private fun settingsSectionFor(agent: AgentKind): SettingsSection = when (agent) {
    AgentKind.AGY -> SettingsSection.AGY_CLI
    AgentKind.CLAUDE -> SettingsSection.CLAUDE
    AgentKind.OPENCODE -> SettingsSection.OPENCODE
    AgentKind.CODEX -> SettingsSection.CODEX
    AgentKind.DSH -> SettingsSection.DSH
    AgentKind.FX -> SettingsSection.FX
    AgentKind.LOCAL -> SettingsSection.LOCAL
}
