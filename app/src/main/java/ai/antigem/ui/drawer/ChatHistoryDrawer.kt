package ai.antigem.ui.drawer

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import ai.antigem.theme.AppearanceEdge
import ai.antigem.theme.ComponentStyles
import ai.antigem.theme.DrawerBackdrop
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWindowTheme
import ai.antigem.theme.appearanceBorder
import ai.antigem.theme.appearanceTintBehind
import ai.antigem.theme.componentMaterial
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.hasSurfaceWallpaper
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.theme.rememberSurfaceMaterial
import ai.antigem.theme.sidebarWallpaper
import ai.antigem.theme.surfaceAmbient
import ai.antigem.theme.wallpaperBackdropMaterial
import ai.antigem.data.clipboard.SafeClipboard
import ai.antigem.data.preferences.DrawerSwipePrefs
import ai.antigem.ui.components.accent
import android.util.Log
import kotlinx.coroutines.Dispatchers
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import kotlinx.coroutines.delay
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.AddComment
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.material.icons.automirrored.outlined.Login
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.AppShortcut
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Public
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import android.widget.Toast
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.SubcomposeAsyncImage
import coil.request.ImageRequest
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.Conversation
import androidx.compose.foundation.border
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Description
import ai.antigem.ui.teams.accentColor
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.SmartToy
import ai.antigem.ui.components.ConversationExportHelper
import ai.antigem.ui.components.ConversationShareHelper
import ai.antigem.ui.components.DrawerEngineWarmingUpView
import ai.antigem.ui.components.SidebarChatListSkeleton
import ai.antigem.ui.agents.AgentMark
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.*
import ai.antigem.i18n.L
import ai.antigem.ui.components.mergedIntoRow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/** Group key of the pinned chats when grouping by workspace (can't clash with a folder name). */
private const val PINNED_GROUP = "\u0000pinned"

/** Drawer extras grouped into one value: keeps ChatScreen's parameter list (and its generated call) small. */
data class DrawerFilters(
    val order: List<String> = emptyList(),
    val wrap: Boolean = false,
    val onOrderChange: (List<String>) -> Unit = {},
    val onWrapChange: (Boolean) -> Unit = {},
    val onCloseDrawer: () -> Unit = {},
    val onNewChatWithMember: ((ai.antigem.data.teams.Member) -> Unit)? = null,
    val onAddMember: (() -> Unit)? = null
)

/**
 * The drawer's filter choice, kept across drawer instances (chat screen and Teams room) and page changes.
 * Chat and Teams each keep their own selection, so opening the drawer on a page shows that page's choice.
 */
object DrawerFilterSelection {
    internal class Selection {
        var agent by mutableStateOf<ai.antigem.domain.model.AgentKind?>(null)
        var jarvis by mutableStateOf(false)
        var teams by mutableStateOf(false)
    }

    private val chatSelection = Selection()
    private val teamsSelection = Selection()

    /** Which page's selection the drawer shows; MainActivity keeps it on the page on screen. */
    var onTeams by mutableStateOf(false)

    internal val current: Selection get() = if (onTeams) teamsSelection else chatSelection

    var agent: ai.antigem.domain.model.AgentKind?
        get() = current.agent
        set(value) { current.agent = value }
    var jarvis: Boolean
        get() = current.jarvis
        set(value) { current.jarvis = value }
    var teams: Boolean
        get() = current.teams
        set(value) { current.teams = value }
}

/** The Teams tree's expanded member rows, kept across drawer instances like the filter choice. */
object DrawerTreeExpansion : DrawerExpansion()

open class DrawerExpansion {
    var members by mutableStateOf(listOf<String>())

    /** Parents whose full worker list the user chose to show (a few children show otherwise). */
    var showAllChildren by mutableStateOf(setOf<String>())
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChatHistoryDrawer(
    conversations: List<Conversation>,
    currentConversationId: String?,
    activeInstances: List<ai.antigem.data.remote.AgyActiveInstance> = emptyList(),
    isLoading: Boolean = false,
    hasReceivedInitialSync: Boolean = false,
    systemConnectionState: ai.antigem.data.remote.SystemConnectionState = ai.antigem.data.remote.SystemConnectionState.Offline,
    errorMessage: String? = null,
    authInfo: AgyHubClient.AgyAuthInfo = AgyHubClient.AgyAuthInfo(),
    isAuthBusy: Boolean = false,
    groupByWorkspace: Boolean = false,
    onToggleGroupByWorkspace: (Boolean) -> Unit = {},
    /** Archive view: only archived chats are listed (otherwise only the others). */
    showArchived: Boolean = false,
    onToggleShowArchived: (Boolean) -> Unit = {},
    /** Filter order and wrap, plus the Teams row actions: grouped so the chat composable stays small. */
    drawerFilters: DrawerFilters = DrawerFilters(),
    onRetry: () -> Unit = {},
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onDeleteConversation: (String) -> Unit,
    onForkConversation: (String) -> Unit = {},
    onTerminateInstance: (String) -> Unit = {},
    onSearchQueryChange: (String) -> Unit = {},
    onOpenSettings: () -> Unit,
    /** Opens the floating theme picker (a palette button next to Settings; hidden when null). */
    onOpenThemes: (() -> Unit)? = null,
    /** Connect to PC's button next to Themes (only while the feature is on; null hides it). */
    pcButton: (@Composable () -> Unit)? = null,
    onLogin: () -> Unit = {},
    onLogout: () -> Unit = {},
    onCheckAuth: () -> Unit = {},
    onCancelLogin: () -> Unit = {},
    isOpen: Boolean = false,
    /** Accounts of the enabled agents; replaces the Antigravity-only profile / sign-in button when set. */
    accountsButton: (@Composable () -> Unit)? = null,
    /** Antigravity runs: its hub start-up and first sync drive the list's loading states. */
    agyEnabled: Boolean = true,
    claudeActions: ClaudeDrawerActions? = null,
    /** Jarvis (voice mode) is on: the filter row gets a Jarvis chip listing Jarvis' hidden chats. */
    jarvisEnabled: Boolean = false,
    jarvisConversations: List<Conversation> = emptyList(),
    /** Starts a Jarvis text chat (the command center) with that agent, or Jarvis' own agent for null. */
    onNewJarvisChat: ((ai.antigem.domain.model.AgentKind?) -> Unit)? = null,
    /** Opens the Teams page (a chip in the filter row); null hides it. */
    onOpenTeams: (() -> Unit)? = null,
    enabledAgents: Set<ai.antigem.domain.model.AgentKind> = emptySet(),
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val preview = LocalStudioHistory.current
    // the grouped extras, under their old names so the rest of the file reads the same
    val filterOrder = drawerFilters.order
    val filterWrap = drawerFilters.wrap
    val onFilterOrderChange = drawerFilters.onOrderChange
    val onToggleFilterWrap = drawerFilters.onWrapChange
    val onCloseDrawer = drawerFilters.onCloseDrawer
    val onNewChatWithMember = drawerFilters.onNewChatWithMember
    val onAddMember = drawerFilters.onAddMember
    var searchQuery by remember { mutableStateOf("") }
    var showCloudOnly by rememberSaveable { mutableStateOf(false) }
    var showNeedsYou by remember { mutableStateOf(false) }
    var showRunning by remember { mutableStateOf(false) }
    var isSearchActive by remember { mutableStateOf(false) }
    var showFullSearchDialog by remember { mutableStateOf(false) }
    var instanceToTerminate by remember {
        mutableStateOf<Pair<ai.antigem.data.remote.AgyActiveInstance, String>?>(
            null
        )
    }
    var showProfileDialog by remember { mutableStateOf(false) }
    var showSigningInProgressDialog by remember { mutableStateOf(false) }
    var showExitConfirmDialog by remember { mutableStateOf(false) }
    var isInitialGracePeriod by remember { mutableStateOf(true) }
    // batch selection (empty = not selecting), the pending batch confirmation, and the Trash view
    var selectedChatIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    var batchTrash by remember { mutableStateOf<List<Conversation>?>(null) }
    var showTrash by remember { mutableStateOf(false) }
    var showSwipeSettings by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(3500)
        isInitialGracePeriod = false
    }
    val context = LocalContext.current
    // Studio also needs the saved drawer state. Keep cleanup in the live-only effects below.
    LaunchedEffect(context) {
        ai.antigem.data.preferences.TrashedChats.init(context)
        ai.antigem.data.preferences.DrawerSwipePrefs.init(context)
        ai.antigem.data.preferences.DrawerTabPrefs.init(context)
    }
    val trashedEntries by ai.antigem.data.preferences.TrashedChats.entries.collectAsState()
    val swipeConfig by ai.antigem.data.preferences.DrawerSwipePrefs.config.collectAsState()
    val tabConfig by ai.antigem.data.preferences.DrawerTabPrefs.config.collectAsState()
    val trashedIds = remember(trashedEntries) { trashedEntries.map { it.id }.toSet() }
    // the Ubuntu chroot in use: the Exit dialog asks whether it stops too (preset from its exit setting)
    val chrootInUse = remember(showExitConfirmDialog) { ai.antigem.data.local.chroot.ChrootManager.isActiveNow() }
    var stopChrootOnExit by remember(showExitConfirmDialog) {
        mutableStateOf(ai.antigem.data.local.chroot.ChrootManager.isActiveNow() &&
            ai.antigem.data.local.chroot.ChrootManager.exitBehavior(context) != ai.antigem.data.local.chroot.ChrootExitBehavior.KEEP_RUNNING)
    }
    // pinned chats (app level, by conversation id) sit at the top of the list
    remember(context) { ai.antigem.data.preferences.PinnedChats.init(context) }
    val pinnedIds by ai.antigem.data.preferences.PinnedChats.ids.collectAsState()
    // Box (remote host) OpenCode/Codex chats: ids of the chats that live on the cloud box
    val boxOpenCodeIds by ai.antigem.data.agent.dsh.DshPreferences.boxOpenCodeIdsSnapshot.collectAsState()
    val boxCodexIds by ai.antigem.data.agent.dsh.DshPreferences.boxCodexIdsSnapshot.collectAsState()
    // cross-harness summons (display only): a chat started by another chat nests under it
    remember(context) { ai.antigem.data.preferences.SummonedChatLinks.init(context) }
    val summonedLinks by ai.antigem.data.preferences.SummonedChatLinks.links.collectAsState()
    // chats waiting on the user (a question or an approval). The attention feed already tracks every
    // chat's waiting items across harnesses - question forms included - so no polling is needed.
    val attention by ai.antigem.data.attention.AttentionHub.chats.collectAsState()
    val pendingByChat = remember(attention) {
        attention.mapValues { it.value.waiting }.filterValues { it.isNotEmpty() }
    }
    val activeByChat = remember(activeInstances) {
        buildMap {
            for (instance in activeInstances) {
                if (instance.conversationId !in this) put(instance.conversationId, instance)
            }
        }
    }
    val runningChatCount = remember(conversations, jarvisConversations) {
        conversations.count { it.isRunning } + jarvisConversations.count { it.isRunning }
    }
    // a status filter that loses its last chat switches itself off, or the list stays filtered with no chip
    LaunchedEffect(pendingByChat.isEmpty()) { if (pendingByChat.isEmpty()) showNeedsYou = false }
    LaunchedEffect(runningChatCount) { if (runningChatCount == 0) showRunning = false }

    // one-time repair of old summon edges: each parent's chat_new output holds the child's id, so a
    // leaked child is matched exactly (see SummonedChatRepair). Runs once the list has synced.
    LaunchedEffect(hasReceivedInitialSync) {
        if (preview || !hasReceivedInitialSync ||
            !ai.antigem.data.preferences.SummonedChatLinks.needsRepair()
        ) return@LaunchedEffect
        runCatching {
            ai.antigem.data.chat.SummonedChatRepair.repair(
                conversations = conversations + jarvisConversations,
                linked = ai.antigem.data.preferences.SummonedChatLinks.links.value
            ) { id -> ai.antigem.data.jarvis.JarvisController.readChat(id) }
        }
        ai.antigem.data.preferences.SummonedChatLinks.markRepaired()
    }

    // filters live in a shared holder so moving between the chat drawer and the Teams room keeps them
    val shared = DrawerFilterSelection.current
    val filterState = if (!preview) shared else remember(shared, shared.agent, shared.jarvis, shared.teams) {
        DrawerFilterSelection.Selection().apply {
            agent = shared.agent
            jarvis = shared.jarvis
            teams = shared.teams
        }
    }
    val expansion = if (!preview) DrawerTreeExpansion else remember {
        DrawerExpansion().apply { showAllChildren = DrawerTreeExpansion.showAllChildren }
    }
    var showFilterDialog by remember { mutableStateOf(false) }
    val visibleAgents = remember(enabledAgents, conversations) {
        val base = if (enabledAgents.isNotEmpty()) enabledAgents else conversations.map { it.agent }.distinct().toSet()
        ai.antigem.domain.model.AgentKind.entries.filter { it in base }
    }
    // every pill the filter row can show, in its default order: the row and its reorder dialog share it
    val filterPills = buildList {
        add("all" to L.drawer.chatHistoryDrawer.all)
        visibleAgents.forEach { agent ->
            val label = when (agent) {
                ai.antigem.domain.model.AgentKind.AGY -> L.common.antigravity
                ai.antigem.domain.model.AgentKind.CLAUDE -> L.common.claude
                ai.antigem.domain.model.AgentKind.OPENCODE -> L.drawer.chatHistoryDrawer.opencode
                ai.antigem.domain.model.AgentKind.CODEX -> L.common.codex
                ai.antigem.domain.model.AgentKind.LOCAL -> L.common.onDevice
                ai.antigem.domain.model.AgentKind.DSH -> L.common.deepseekHarness
            }
            add("agent:${agent.name}" to label)
        }
        if (jarvisEnabled) add("jarvis" to L.common.jarvis)
        if (onOpenTeams != null) add("teams" to L.common.teams)
    }
    // hidden chips (Filter tabs dialog) don't count as options, but a status chip with something behind it
    // and an active filter keep the row (otherwise the active filter would lose its only chip)
    val showFilterBar = filterState.agent != null || filterState.jarvis || filterState.teams ||
        filterPills.count { it.first != "all" && it.first !in tabConfig.hidden } > 1 ||
        ("needs" !in tabConfig.hidden && pendingByChat.isNotEmpty()) ||
        ("running" !in tabConfig.hidden && runningChatCount > 0)
    if (filterState.agent != null && filterState.agent !in visibleAgents) filterState.agent = null
    if (!jarvisEnabled && filterState.jarvis) filterState.jarvis = false
    // an active filter whose chip is hidden would leave the list filtered with nothing on screen saying why
    LaunchedEffect(tabConfig.hidden) {
        val hidden = tabConfig.hidden
        val agent = filterState.agent
        if (agent != null && "agent:${agent.name}" in hidden) filterState.agent = null
        if (filterState.jarvis && "jarvis" in hidden) filterState.jarvis = false
        if (filterState.teams && "teams" in hidden) filterState.teams = false
        if (showNeedsYou && "needs" in hidden) showNeedsYou = false
        if (showRunning && "running" in hidden) showRunning = false
    }
    val jarvisIds = remember(jarvisConversations) { jarvisConversations.map { it.id }.toSet() }
    // archived chats, sub-agent chats included when a parent up the chain is archived (they move with it)
    val allChatsById = remember(conversations, jarvisConversations) {
        buildMap<String, Conversation>(conversations.size + jarvisConversations.size) {
            conversations.associateByTo(this) { it.id }
            jarvisConversations.associateByTo(this) { it.id }
        }
    }
    val archivedIds = remember(conversations, jarvisConversations, summonedLinks) {
        val byId = allChatsById
        fun isArchived(c: Conversation): Boolean {
            var cur: Conversation? = c
            var hops = 0
            while (cur != null && hops++ < 32) {
                if (cur.archived) return true
                // the same parent the tree nests under: the agent's own, else a summon edge
                val p = cur.parentConversationId?.takeIf { it != cur.id && it in byId }
                    ?: summonedLinks[cur.id]?.takeIf { it != cur.id && it in byId }
                if (p == null) return false
                cur = byId[p]
            }
            return false
        }
        byId.values.filter(::isArchived).map { it.id }.toSet()
    }
    // Trashed chats, and everything below a trashed one (the trash stores the tree's root)
    val trashedHiddenIds = remember(conversations, jarvisConversations, trashedIds, summonedLinks) {
        if (trashedIds.isEmpty()) emptySet()
        else {
            val byId = allChatsById
            fun isTrashed(c: Conversation): Boolean {
                var cur: Conversation? = c
                var hops = 0
                while (cur != null && hops++ < 32) {
                    if (cur.id in trashedIds) return true
                    // the same parent the tree nests under: the agent's own, else a summon edge
                    val p = cur.parentConversationId?.takeIf { it != cur.id && it in byId }
                        ?: summonedLinks[cur.id]?.takeIf { it != cur.id && it in byId }
                    if (p == null) return false
                    cur = byId[p]
                }
                return false
            }
            byId.values.filter(::isTrashed).map { it.id }.toSet()
        }
    }
    // Cloud chats live on the remote box: DSH always does, Box OpenCode/Codex chats do too.
    fun isCloudConv(c: Conversation): Boolean =
        c.agent == ai.antigem.domain.model.AgentKind.DSH || c.id in boxOpenCodeIds || c.id in boxCodexIds
    // The Teams tab renders its own tree, not the filtered conversation list: suspend the cloud
    // filter there (no filtering, no banner, no active tint) so it can't silently do nothing.
    val effectiveCloudOnly = showCloudOnly && !filterState.teams
    val filtered = remember(conversations, jarvisConversations, searchQuery, filterState.agent, filterState.jarvis, filterState.teams, showArchived, archivedIds, trashedHiddenIds, effectiveCloudOnly, boxOpenCodeIds, boxCodexIds, showNeedsYou, showRunning, pendingByChat) {
        val byAgent = (if (filterState.jarvis) jarvisConversations
        else if (filterState.teams) emptyList()
        else filterState.agent?.let { a -> conversations.filter { it.agent == a } } ?: conversations)
            .filter { it.id !in trashedHiddenIds }
            .filter { (it.id in archivedIds) == showArchived }
            .filter { !effectiveCloudOnly || isCloudConv(it) }
            .filter { !showNeedsYou || it.id in pendingByChat }
            .filter { !showRunning || it.isRunning }
        if (searchQuery.isBlank()) byAgent
        else searchChats(byAgent, searchQuery)
    }

    val allFilteredIds = remember(filtered) { filtered.map { it.id }.toSet() }

    // The parent a chat actually nests under: the agent's own parent when it resolves, else the
    // recorded cross-harness summon edge. Display only; Conversation itself is untouched.
    val effectiveParentById = remember(conversations, jarvisConversations, summonedLinks) {
        val byId = allChatsById
        buildMap {
            byId.forEach { (id, conv) ->
                val parent = conv.parentConversationId?.takeIf { it != id && it in byId }
                    ?: summonedLinks[id]?.takeIf { it != id && it in byId }
                if (parent != null) put(id, parent)
            }
        }
    }
    // the whole forest from one side or the other: the trash and the selection walk these
    val childrenByParent = remember(effectiveParentById) {
        effectiveParentById.entries.groupBy({ it.value }, { it.key })
    }
    // Every chat above a waiting one: a collapsed parent shows a dot, so a waiting child is never hidden.
    val pendingBelowIds = remember(pendingByChat, effectiveParentById) {
        val out = HashSet<String>()
        for (id in pendingByChat.keys) {
            var parent = effectiveParentById[id]
            while (parent != null && out.add(parent)) parent = effectiveParentById[parent]
        }
        out
    }

    // Map parent id -> List<Conversation> (subagents and summoned chats)
    // Only if the parent is found in allFilteredIds!
    val subagentsByParent = remember(filtered, allFilteredIds, effectiveParentById) {
        filtered.filter { conv ->
            effectiveParentById[conv.id]?.let { it in allFilteredIds } == true
        }.groupBy { effectiveParentById.getValue(it.id) }
            .mapValues { (_, list) -> list.sortedByDescending { it.updatedAt } }
    }

    // Top-level conversations (conversations without a valid parent in the list)
    // pinned ones first (a stable sort: both parts keep their usual newest-first order)
    val topLevelChats = remember(filtered, allFilteredIds, pinnedIds, effectiveParentById) {
        filtered.filter { conv ->
            val pId = effectiveParentById[conv.id]
            pId == null || !allFilteredIds.contains(pId)
        }.sortedByDescending { it.id in pinnedIds }
    }

    // Chats that run on another harness than the chat they nest under (hidden ancestors included):
    // their row shows its own chat icon in its own colour.
    val crossHarnessIds = remember(effectiveParentById, conversations, jarvisConversations) {
        val byId = allChatsById
        effectiveParentById.filter { (child, parent) ->
            val childAgent = byId[child]?.agent
            val parentAgent = byId[parent]?.agent
            childAgent != null && parentAgent != null && childAgent != parentAgent
        }.keys
    }

    // On a harness tab (or the cloud filter), a matching chat can have ancestors the filter hides:
    // count them so the row can stack one arrow per hidden level instead of showing ghost parent rows.
    val hiddenAncestorsById = remember(filtered, allFilteredIds, effectiveParentById, filterState.agent, effectiveCloudOnly, showNeedsYou, showRunning) {
        if (filterState.agent == null && !effectiveCloudOnly && !showNeedsYou && !showRunning) emptyMap() else filtered.associate { conv ->
            var hops = 0
            var parent = effectiveParentById[conv.id]
            val seen = mutableSetOf<String>()
            while (parent != null && parent !in allFilteredIds && seen.add(parent)) {
                hops++
                parent = effectiveParentById[parent]
            }
            conv.id to hops
        }
    }

    var expandedParentIds by remember { mutableStateOf(setOf<String>()) }

    // Auto expand ancestor parents only when the current conversation is itself a nested subagent
    LaunchedEffect(currentConversationId, effectiveParentById) {
        if (!currentConversationId.isNullOrBlank()) {
            val toExpand = mutableSetOf<String>()
            // effectiveParentById also holds cross-harness summon edges, not only native parents;
            // visited keeps bad data with a parent cycle from looping forever.
            val visited = mutableSetOf<String>()
            var pId = effectiveParentById[currentConversationId]
            while (!pId.isNullOrBlank() && visited.add(pId)) {
                toExpand.add(pId)
                pId = effectiveParentById[pId]
            }
            if (toExpand.isNotEmpty()) {
                expandedParentIds = expandedParentIds + toExpand
            }
        }
    }

    // Refresh across midnight without regrouping the entire history on every open and close.
    val today = remember(isOpen, topLevelChats, pinnedIds) { localMidnight() }
    val chatSections = remember(topLevelChats, pinnedIds, today) { dateSections(topLevelChats, pinnedIds, today) }

    // grouped by workspace: pinned chats get their own "Pinned" group above the workspaces
    val grouped = remember(topLevelChats, pinnedIds) {
        topLevelChats.groupBy { conv ->
            if (conv.id in pinnedIds) {
                PINNED_GROUP
            } else if (conv.workspaceUri.isNotBlank()) {
                ai.antigem.data.remote.HostFileUri.name(conv.workspaceUri).ifBlank { L.common.workspace }
            } else {
                "General"
            }
        }
    }
    var expandedGroups by remember { mutableStateOf(setOf<String>()) }

    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()

    // ---------------- batch selection and the Trash ----------------
    /** A chat and everything below it: selecting a parent covers its workers, at any depth. */
    fun descendantIds(rootId: String): Set<String> {
        val out = mutableSetOf<String>()
        fun walk(id: String) {
            if (!out.add(id)) return
            childrenByParent[id]?.forEach { walk(it) }
        }
        walk(rootId)
        return out
    }
    /** This chat or something below it is running: its tree is kept when trashing. */
    fun subtreeRunning(rootId: String): Boolean =
        descendantIds(rootId).any { allChatsById[it]?.isRunning == true }
    /** What to store for a trashed selection: each tree's root, once. */
    fun trashRoots(chats: List<Conversation>): List<Conversation> {
        val ids = chats.map { it.id }.toSet()
        return chats.filter { effectiveParentById[it.id] !in ids }
    }
    fun toggleSelected(conv: Conversation) {
        val ids = descendantIds(conv.id)
        selectedChatIds = if (conv.id in selectedChatIds) {
            // a child's deselect also releases its selected ancestors, or the root would hide it again
            val ancestors = mutableSetOf<String>()
            var p = effectiveParentById[conv.id]
            var hops = 0
            while (p != null && hops++ < 32 && ancestors.add(p)) p = effectiveParentById[p]
            (selectedChatIds - ids) - ancestors
        } else selectedChatIds + ids
    }
    val selectionActive = selectedChatIds.isNotEmpty()
    // only top-level chats live in the Pinned section
    val pinTargetIds = selectedChatIds.filter { effectiveParentById[it] == null }
    val allPinnedSelected = pinTargetIds.isNotEmpty() && pinTargetIds.all { it in pinnedIds }
    // back leaves the current mode before it closes the drawer
    if (!preview) {
        BackHandler(enabled = selectionActive) { selectedChatIds = emptySet() }
        BackHandler(enabled = showTrash) { showTrash = false }
    }
    val selectableIds = remember(filtered) {
        filtered.filter { conversationHasActions(it) }.map { it.id }.toSet()
    }
    val selectedChats = remember(selectedChatIds, allChatsById) {
        selectedChatIds.mapNotNull { allChatsById[it] }
    }
    val snackbarHostState = ai.antigem.ui.components.LocalSnackbarHostState.current

    /** Really deletes trashed trees (children first) and drops their entries. Unknown chats stay in the Trash. */
    fun deleteForever(entries: List<ai.antigem.data.preferences.TrashedChats.Entry>) {
        val removed = mutableSetOf<String>()
        entries.forEach { entry ->
            if (entry.id !in allChatsById) return@forEach
            val tree = descendantIds(entry.id)
            // a descendant with its own entry must not survive as a ghost row
            removed += tree
            tree.forEach { ai.antigem.data.preferences.PinnedChats.setPinned(it, false) }
            (tree - entry.id).forEach { id -> runCatching { onDeleteConversation(id) } }
            runCatching { onDeleteConversation(entry.id) }
        }
        ai.antigem.data.preferences.TrashedChats.remove(removed)
    }

    /** Moves chats to the Trash and offers one Undo. A tree with running work is kept. */
    fun trashChats(chats: List<Conversation>) {
        if (chats.isEmpty()) return
        val deletable = chats.filterNot { subtreeRunning(it.id) }
        val keptTrees = trashRoots(chats.filter { subtreeRunning(it.id) })
        if (deletable.isEmpty()) {
            AppToastHelper.showToast(L.drawer.chatHistoryDrawer.runningChatsKept(keptTrees.size), ChatToastType.INFO)
            return
        }
        val roots = trashRoots(deletable)
        val rootIds = roots.map { it.id }.toSet()
        val hiddenNow = roots.flatMap { descendantIds(it.id) }.toSet()
        val now = System.currentTimeMillis()
        ai.antigem.data.preferences.TrashedChats.trash(
            roots.map {
                ai.antigem.data.preferences.TrashedChats.Entry(
                    id = it.id,
                    title = it.title,
                    agent = it.agent.name,
                    deletedAt = now
                )
            }
        )
        // the open chat cannot stay on screen once it is hidden from the list
        if (currentConversationId != null && currentConversationId in hiddenNow) {
            val next = filtered.firstOrNull { it.id !in hiddenNow }?.id
            if (next != null) onSelectConversation(next) else onNewChat()
        }
        val kept = keptTrees.size
        val message = if (kept > 0) L.drawer.chatHistoryDrawer.movedToTrashKept(deletable.size, kept)
            else L.drawer.chatHistoryDrawer.movedToTrash(deletable.size)
        scope.launch {
            val host = snackbarHostState
            if (host == null) {
                AppToastHelper.showToast(message, ChatToastType.INFO)
                return@launch
            }
            val result = host.showSnackbar(
                message = message,
                actionLabel = L.common.undo,
                withDismissAction = true,
                duration = SnackbarDuration.Short
            )
            if (result == SnackbarResult.ActionPerformed) {
                ai.antigem.data.preferences.TrashedChats.remove(rootIds)
            }
        }
    }
    fun archiveSelected() {
        val archive = claudeActions?.archive ?: return
        val ids = selectedChatIds
        val unarchive = showArchived
        // archiving a parent already moves its children; unarchiving clears every selected child's own flag
        val targets = if (unarchive) ids else ids.filter { effectiveParentById[it] !in ids }
        targets.forEach { archive(it, !unarchive) }
        selectedChatIds = emptySet()
        AppToastHelper.showToast(
            if (unarchive) L.drawer.chatHistoryDrawer.unarchivedCount(targets.size)
            else L.drawer.chatHistoryDrawer.archivedCount(targets.size),
            ChatToastType.SUCCESS
        )
    }
    fun pinSelected() {
        val unpin = allPinnedSelected
        pinTargetIds.forEach { ai.antigem.data.preferences.PinnedChats.setPinned(it, !unpin) }
        selectedChatIds = emptySet()
        if (pinTargetIds.isNotEmpty()) {
            AppToastHelper.showToast(
                if (unpin) L.drawer.chatHistoryDrawer.unpinnedCount(pinTargetIds.size)
                else L.drawer.chatHistoryDrawer.pinnedCount(pinTargetIds.size),
                ChatToastType.SUCCESS
            )
        }
    }

    // a closed drawer drops the transient selection and leaves the Trash view
    LaunchedEffect(isOpen) {
        if (!isOpen) {
            selectedChatIds = emptySet()
            batchTrash = null
            showTrash = false
        }
    }
    // 7-day retention: expired entries are really deleted once the drawer opens and the list is in
    LaunchedEffect(isOpen, hasReceivedInitialSync) {
        if (preview || !isOpen || !hasReceivedInitialSync) return@LaunchedEffect
        val expired = ai.antigem.data.preferences.TrashedChats.expired().filter { it.id in allChatsById }
        if (expired.isEmpty()) return@LaunchedEffect
        deleteForever(expired)
    }

    // Ensure selected conversation is visible, or scroll to very top if on a new chat
    LaunchedEffect(isOpen, currentConversationId, filtered.isEmpty()) {
        if (!isOpen) return@LaunchedEffect

        val isExistingChat = !currentConversationId.isNullOrBlank() && filtered.any { it.id == currentConversationId }
        if (!isExistingChat) {
            // Brand new chat or conversation not in list -> always start at the very top!
            listState.scrollToItem(0)
            return@LaunchedEffect
        }

        val targetIndex = if (!groupByWorkspace) {
            // each date section is its title, then its chats
            var index = 0
            var foundIndex = -1
            for ((_, sectionChats) in chatSections) {
                index++ // item(key = "sec_…")
                val sectionTree = buildVisibleChatTree(
                    sectionChats,
                    subagentsByParent,
                    expandedParentIds,
                    hiddenAncestorsById,
                    crossHarnessIds,
                    showAllChildrenFor = expansion.showAllChildren,
                    isHubOnline = systemConnectionState.isHubOnline,
                    currentConversationId = currentConversationId
                )
                val idxInTree = sectionTree.indexOfFirst { !it.isMoreRow && it.conv.id == currentConversationId }
                if (idxInTree != -1) {
                    foundIndex = index + idxInTree
                    break
                }
                index += sectionTree.size
            }
            foundIndex
        } else {
            val targetGroup = grouped.entries.firstOrNull { (_, chats) ->
                chats.any { top ->
                    val allDescendantIds = mutableSetOf<String>()
                    fun collect(id: String) {
                        allDescendantIds.add(id)
                        subagentsByParent[id]?.forEach { collect(it.id) }
                    }
                    collect(top.id)
                    allDescendantIds.contains(currentConversationId)
                }
            }
            val currentExpanded = if (targetGroup != null) {
                val chatIndexInGroup = targetGroup.value.indexOfFirst { top ->
                    val allDescendantIds = mutableSetOf<String>()
                    fun collect(id: String) {
                        allDescendantIds.add(id)
                        subagentsByParent[id]?.forEach { collect(it.id) }
                    }
                    collect(top.id)
                    allDescendantIds.contains(currentConversationId)
                }
                if (chatIndexInGroup >= 5 && !expandedGroups.contains(targetGroup.key)) {
                    expandedGroups = expandedGroups + targetGroup.key
                    kotlinx.coroutines.yield()
                    expandedGroups + targetGroup.key
                } else {
                    expandedGroups
                }
            } else {
                expandedGroups
            }

            var index = 0
            var foundIndex = -1
            for ((groupName, chats) in grouped) {
                index++ // item(key = "hdr_$groupName")
                val isExp = currentExpanded.contains(groupName)
                val displayChats = if (isExp) chats else chats.take(5)
                val groupTree = buildVisibleChatTree(
                    displayChats,
                    subagentsByParent,
                    expandedParentIds,
                    hiddenAncestorsById,
                    crossHarnessIds,
                    showAllChildrenFor = expansion.showAllChildren,
                    isHubOnline = systemConnectionState.isHubOnline,
                    currentConversationId = currentConversationId
                )
                val idxInTree = groupTree.indexOfFirst { !it.isMoreRow && it.conv.id == currentConversationId }
                if (idxInTree != -1) {
                    foundIndex = index + idxInTree
                    break
                }
                index += groupTree.size
                if (chats.size > 5) {
                    index++ // item(key = "more_$groupName")
                }
            }
            foundIndex
        }

        if (targetIndex >= 0) {
            val visibleInfo = listState.layoutInfo.visibleItemsInfo
            val visibleItem = visibleInfo.firstOrNull { it.index == targetIndex }
            val isFullyVisible = visibleItem != null &&
                    visibleItem.offset >= listState.layoutInfo.viewportStartOffset &&
                    (visibleItem.offset + visibleItem.size) <= listState.layoutInfo.viewportEndOffset

            if (!isFullyVisible) {
                val scrollPos = (targetIndex - 1).coerceAtLeast(0)
                listState.scrollToItem(scrollPos)
            }
        } else {
            listState.scrollToItem(0)
        }
    }

    if (instanceToTerminate != null) {
        val (inst, title) = instanceToTerminate!!
        AlertDialog(
            onDismissRequest = { instanceToTerminate = null },
            title = { Text(L.drawer.chatHistoryDrawer.activeCliProcess, fontWeight = FontWeight.Bold, fontSize = 16.sp) },
            text = {
                Column {
                    Text(
                        text = L.drawer.chatHistoryDrawer.aLiveAntigravityCliProcessIs,
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(modifier = Modifier.height(8.dp))
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Text(L.drawer.chatHistoryDrawer.chatTitle(title), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(L.drawer.chatHistoryDrawer.modelModel(inst.model), fontSize = 12.sp)
                            Text(L.drawer.chatHistoryDrawer.uptimeUptimesecondsS(inst.uptimeSeconds), fontSize = 12.sp)
                            if (inst.pid > 0) {
                                Text(L.drawer.chatHistoryDrawer.pidPid(inst.pid), fontSize = 12.sp)
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                    Text(
                        text = L.drawer.chatHistoryDrawer.terminateThisInstanceToImmediatelyFree,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        onTerminateInstance(inst.conversationId)
                        instanceToTerminate = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.drawer.chatHistoryDrawer.terminateFreeRam, fontSize = 13.sp)
                }
            },
            dismissButton = {
                TextButton(onClick = { instanceToTerminate = null }) {
                    Text(L.drawer.chatHistoryDrawer.keepRunning, fontSize = 13.sp)
                }
            }
        )
    }

    if (showSigningInProgressDialog) {
        AlertDialog(
            onDismissRequest = { showSigningInProgressDialog = false },
            title = {
                Text(
                    text = L.drawer.chatHistoryDrawer.signInInProgress,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            },
            text = {
                Text(
                    text = L.drawer.chatHistoryDrawer.aSignInRequestIsCurrently,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            showSigningInProgressDialog = false
                            onCheckAuth()
                        }
                    ) {
                        Text(L.drawer.chatHistoryDrawer.checkStatus)
                    }
                    Button(
                        onClick = {
                            showSigningInProgressDialog = false
                            onLogin()
                        }
                    ) {
                        Text(L.drawer.chatHistoryDrawer.signInAgain)
                    }
                }
            },
            dismissButton = {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TextButton(
                        onClick = {
                            showSigningInProgressDialog = false
                            onCancelLogin()
                        }
                    ) {
                        Text(L.common.later)
                    }
                    TextButton(onClick = { showSigningInProgressDialog = false }) {
                        Text(L.common.cancel)
                    }
                }
            }
        )
    }

    if (showExitConfirmDialog) {
        AlertDialog(
            onDismissRequest = { showExitConfirmDialog = false },
            icon = {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp)
                    )
                }
            },
            title = {
                Text(
                    text = L.drawer.chatHistoryDrawer.exitAntigem,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column {
                    Text(
                        text = if (chrootInUse) L.drawer.chatHistoryDrawer.doYouWantToExitThe
                        else L.drawer.chatHistoryDrawer.doYouWantToExitThe2,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 20.sp
                    )
                    // the Ubuntu chroot runs outside the app: keep it working, or stop it too (this exit only)
                    if (chrootInUse) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.padding(top = 8.dp).clickable { stopChrootOnExit = !stopChrootOnExit }
                                .semantics { role = Role.Checkbox; toggleableState = ToggleableState(stopChrootOnExit) }
                        ) {
                            Checkbox(checked = stopChrootOnExit, onCheckedChange = { stopChrootOnExit = it }, modifier = Modifier.mergedIntoRow())
                            Text(
                                if (stopChrootOnExit) L.drawer.chatHistoryDrawer.alsoStopTheUbuntuChrootIts
                                else L.drawer.chatHistoryDrawer.alsoStopTheUbuntuChrootOff,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        showExitConfirmDialog = false
                        if (chrootInUse) {
                            val saved = ai.antigem.data.local.chroot.ChrootManager.exitBehavior(context)
                            ai.antigem.data.local.chroot.ChrootManager.exitOverride = when {
                                !stopChrootOnExit -> ai.antigem.data.local.chroot.ChrootExitBehavior.KEEP_RUNNING
                                saved != ai.antigem.data.local.chroot.ChrootExitBehavior.KEEP_RUNNING -> saved
                                else -> ai.antigem.data.local.chroot.ChrootExitBehavior.STOP_ALL
                            }
                        }
                        try {
                            ai.antigem.data.service.AntiGemService.stop(context)
                        } catch (e: Exception) {
                            Log.e("ChatHistoryDrawer", "Error stopping service", e)
                            try {
                                ai.antigem.data.local.LocalServerManager.forceKillAll()
                            } catch (_: Exception) {
                            }
                            try {
                                ai.antigem.data.local.LocalTerminalManager.closeAll()
                            } catch (_: Exception) {
                            }
                            (context as? android.app.Activity)?.finishAffinity()
                            android.os.Process.killProcess(android.os.Process.myPid())
                            kotlin.system.exitProcess(0)
                        }
                        try {
                            (context as? android.app.Activity)?.finishAffinity()
                        } catch (e: Exception) {
                            Log.e("ChatHistoryDrawer", "Error finishing activity", e)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError
                    ),
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.PowerSettingsNew,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(L.drawer.chatHistoryDrawer.exitApp, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showExitConfirmDialog = false },
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(L.common.cancel, fontSize = 13.5.sp)
                }
            },
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(18.dp)
        )
    }

    if (showSwipeSettings) {
        SwipeActionsDialog(
            config = swipeConfig,
            onRight = { enabled, action -> DrawerSwipePrefs.setRight(enabled, action) },
            onLeft = { enabled, action -> DrawerSwipePrefs.setLeft(enabled, action) },
            onDismiss = { showSwipeSettings = false }
        )
    }

    batchTrash?.let { chats ->
        val roots = trashRoots(chats)
        BatchTrashDialog(
            chatCount = chats.size,
            subChatCount = chats.size - roots.size,
            runningCount = trashRoots(chats.filter { subtreeRunning(it.id) }).size,
            onDismiss = { batchTrash = null },
            onConfirm = {
                batchTrash = null
                selectedChatIds = emptySet()
                trashChats(chats)
            }
        )
    }

    // the sidebar's wallpaper (its own appearance, else the theme's shared wallpaper): drawn behind a see-through
    // sheet, cut to its shape. Material opacity, border and corner radius come from appearance.sidebar.
    val showSidebarWallpaper = hasSurfaceWallpaper(SurfaceKind.SIDEBAR)
    val sidebarStyle = ai.antigem.theme.SurfaceWallpaper.styleOf(LocalWindowTheme.current, SurfaceKind.SIDEBAR)
    val sidebarMaterial = rememberSurfaceMaterial(SurfaceKind.SIDEBAR)
    val sidebarTint = DrawerBackdrop.tintColorOf(sidebarStyle)
    val sidebarCorner = DrawerBackdrop.cornerRadius(sidebarMaterial)
    val panels = panelOptions()
    val blurAllowed = DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco)
    val mode = panels.history
    val detached = mode != PanelMode.Classic
    val sidebarShape = if (detached) RoundedCornerShape(sidebarStyle?.cornerDp?.coerceIn(0f, 48f)?.dp ?: DETACHED_DRAWER_CORNER_DP.dp)
        else DrawerBackdrop.sheetShape(sidebarCorner)
    val sidebarBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    val sidebarBlur = (sidebarMaterial.blurDp ?: 0.dp) > 0.dp
    val sidebarBaseFill = if (!showSidebarWallpaper || sidebarBlur || sidebarMaterial.opacity != null) {
        MaterialTheme.colorScheme.surface
    } else Color.Transparent
    val sidebarMaterialModifier = if (sidebarMaterial.customized || sidebarTint != null) {
        Modifier.wallpaperBackdropMaterial(
            surface = SurfaceKind.SIDEBAR,
            shape = sidebarShape,
            fill = sidebarBaseFill,
            opacity = DrawerBackdrop.sheetOpacity(showSidebarWallpaper, sidebarMaterial, blurAllowed),
            borderWidth = 0.dp,
            borderColor = sidebarBorderColor,
            blurDp = if (showSidebarWallpaper && blurAllowed) sidebarMaterial.blurDp else null
        )
    } else Modifier
    ModalDrawerSheet(
        modifier = modifier
            .drawerFrame(true, mode, panels.leftFocus.width, panels.historyHeight, panels.historyBias)
            .clip(sidebarShape)
            .then(if (showSidebarWallpaper) Modifier.sidebarWallpaper() else Modifier)
            .then(sidebarMaterialModifier)
            .appearanceTintBehind(sidebarTint, sidebarShape)
            .appearanceBorder(
                style = if (detached && sidebarStyle?.borderMode == null)
                    (sidebarStyle ?: ai.antigem.theme.SurfaceStyle()).copy(borderMode = "outline")
                    else sidebarStyle,
                edge = AppearanceEdge.DRAWER,
                shape = sidebarShape,
                fallbackColor = if (detached) MaterialTheme.colorScheme.primary.copy(alpha = .4f) else sidebarBorderColor,
                fallbackWidth = if (detached && panels.leftFocus.preset != 5) 1.dp else 0.dp
            ),
        drawerShape = sidebarShape,
        drawerContainerColor = if (showSidebarWallpaper || sidebarMaterial.customized || sidebarTint != null) Color.Transparent
            else MaterialTheme.colorScheme.surface.copy(alpha = if (panels.leftFocus.preset == 6) .86f else 1f),
        drawerTonalElevation = 0.dp
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(if (isOpen) Modifier.surfaceAmbient(SurfaceKind.SIDEBAR) else Modifier)
                // top 6dp (+2dp on the row, +18dp half the 36dp row) centers the header 26dp under the status bar,
                // the same line as the chat's 52dp top bar title and icons
                .padding(start = 16.dp, end = 16.dp, bottom = 16.dp, top = 6.dp)
        ) {
            if (selectionActive) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    SelectionHeader(
                        count = selectedChatIds.size,
                        selectAllCount = selectableIds.size,
                        allSelected = selectableIds.isNotEmpty() && selectedChatIds.containsAll(selectableIds),
                        onClose = { selectedChatIds = emptySet() },
                        onSelectAll = {
                            if (selectableIds.isNotEmpty()) {
                                selectedChatIds = if (selectedChatIds.containsAll(selectableIds)) emptySet()
                                else selectedChatIds + selectableIds
                            }
                        }
                    )
                }
            } else {
            // ---------------- header: brand on the left; search, new chat and the ⋮ menu on the right ----------------
            // (workspace grouping, the archive, filters, Trash and exit are in the ⋮ menu)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 2.dp, top = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Kirino",
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.3).sp,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f)
                )

                @Composable
                fun HeaderIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, description: String, active: Boolean, onClick: () -> Unit) {
                    Box(
                        modifier = Modifier
                            .a11yMinTouchTarget(LocalTalkBackOn.current)
                            .size(36.dp)
                            .clip(CircleShape)
                            .background(if (active) windowColors.primary.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA) else Color.Transparent)
                            .clickable(enabled = !preview) { if (!preview) onClick() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = description,
                            tint = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }

                // search and a new chat stay one tap away; Exit lives in the ⋮ menu
                HeaderIcon(Icons.Default.Search, L.common.search, active = isSearchActive || searchQuery.isNotBlank()) {
                    isSearchActive = true
                }
                HeaderIcon(Icons.Default.Add, L.chat.screen.newChat, active = false) { onNewChat() }

                // ⋮: workspace grouping, archive, cloud chats, filters, Trash, exit. Tinted while one is on.
                Box {
                    var headerMenu by remember { mutableStateOf(false) }
                    HeaderIcon(Icons.Default.MoreVert, L.common.options, active = groupByWorkspace || showArchived || effectiveCloudOnly || showTrash) { headerMenu = true }
                    DropdownMenu(
                        expanded = headerMenu,
                        onDismissRequest = { headerMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
                        modifier = Modifier.widthIn(min = 210.dp)
                    ) {
                        @Composable
                        fun MenuItem(icon: androidx.compose.ui.graphics.vector.ImageVector, text: String, active: Boolean, onClick: () -> Unit) {
                            DropdownMenuItem(
                                text = { Text(text, fontSize = 13.5.sp, color = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurface) },
                                leadingIcon = {
                                    Icon(icon, null, tint = if (active) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(18.dp))
                                },
                                onClick = {
                                    headerMenu = false
                                    onClick()
                                }
                            )
                        }
                        MenuItem(
                            if (groupByWorkspace) Icons.Default.Folder else Icons.Outlined.FolderOpen,
                            if (groupByWorkspace) L.drawer.chatHistoryDrawer.disableWorkspaceGrouping else L.drawer.chatHistoryDrawer.groupByWorkspace,
                            active = groupByWorkspace
                        ) { onToggleGroupByWorkspace(!groupByWorkspace) }
                        MenuItem(
                            Icons.Outlined.Archive,
                            if (showArchived) L.drawer.chatHistoryDrawer.showChats else L.drawer.chatHistoryDrawer.showArchivedChats,
                            active = showArchived
                        ) { onToggleShowArchived(!showArchived) }
                        // hidden on the Teams tab too: there the cloud filter is suspended (effectiveCloudOnly)
                        if (!filterState.teams) {
                            MenuItem(
                                if (effectiveCloudOnly) Icons.Filled.Cloud else Icons.Outlined.Cloud,
                                L.drawer.chatHistoryDrawer.cloudChats,
                                active = effectiveCloudOnly
                            ) { showCloudOnly = !showCloudOnly }
                        }
                        MenuItem(
                            Icons.Outlined.Tune,
                            L.drawer.chatHistoryDrawer.filterTabs,
                            active = filterWrap || filterOrder.isNotEmpty() || tabConfig.hidden.isNotEmpty()
                        ) { showFilterDialog = true }
                        MenuItem(
                            Icons.Outlined.SwapHoriz,
                            L.drawer.chatHistoryDrawer.swipeActions,
                            active = false
                        ) { showSwipeSettings = true }
                        MenuItem(
                            Icons.Default.Delete,
                            L.drawer.chatHistoryDrawer.trash,
                            active = showTrash
                        ) { showTrash = !showTrash }
                        HorizontalDivider(
                            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f),
                            modifier = Modifier.padding(vertical = 4.dp)
                        )
                        DropdownMenuItem(
                            text = {
                                Text(
                                    L.drawer.chatHistoryDrawer.exitApp,
                                    fontSize = 13.5.sp,
                                    color = MaterialTheme.colorScheme.error
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    Icons.Default.PowerSettingsNew,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.error,
                                    modifier = Modifier.size(18.dp)
                                )
                            },
                            onClick = {
                                headerMenu = false
                                showExitConfirmDialog = true
                            }
                        )
                    }
                }
            }
            } // end of the non-selecting header

            HorizontalDivider(
                thickness = 0.75.dp,
                color = windowColors.border.copy(alpha = 0.25f),
                modifier = Modifier.padding(top = 8.dp)
            )

            // ---------------- search field: opens from the header's search icon ----------------
            val searchFocus = remember { androidx.compose.ui.focus.FocusRequester() }
            LaunchedEffect(isSearchActive) {
                if (isSearchActive) runCatching { delay(120); searchFocus.requestFocus() }
            }
            AnimatedVisibility(
                visible = !showTrash && (isSearchActive || searchQuery.isNotBlank()),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.dp,
                        if (searchQuery.isNotBlank()) windowColors.primary.copy(alpha = 0.5f)
                        else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.18f)
                    ),
                    modifier = Modifier
                        .padding(top = 10.dp)
                        .fillMaxWidth()
                        .height(40.dp)
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(start = 12.dp, end = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = if (searchQuery.isNotBlank()) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        BasicTextField(
                            value = searchQuery,
                            onValueChange = {
                                searchQuery = it
                                onSearchQueryChange(it)
                            },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                lineHeight = 18.sp
                            ),
                            cursorBrush = SolidColor(windowColors.primary),
                            modifier = Modifier
                                .weight(1f)
                                .focusRequester(searchFocus),
                            decorationBox = { innerTextField ->
                                Box(contentAlignment = Alignment.CenterStart) {
                                    if (searchQuery.isEmpty()) {
                                        Text(
                                            text = L.drawer.chatHistoryDrawer.searchChats,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
                                        )
                                    }
                                    innerTextField()
                                }
                            }
                        )
                        // Deep search (message contents, filters)
                        IconButton(
                            onClick = { showFullSearchDialog = true },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(34.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Tune,
                                contentDescription = L.drawer.chatHistoryDrawer.advancedSearch,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        // ✕ clears the search and closes the field (it opens from the header's search icon)
                        IconButton(
                            onClick = {
                                searchQuery = ""
                                onSearchQueryChange("")
                                isSearchActive = false
                            },
                            modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = L.common.close,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }
                }
            }

            // result count + shortcut to the deep search while filtering
            AnimatedVisibility(
                visible = !showTrash && searchQuery.isNotBlank(),
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 6.dp, end = 2.dp, top = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = L.drawer.chatHistoryDrawer.chatsFound(filtered.size),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                    )
                    Text(
                        text = L.drawer.chatHistoryDrawer.advancedSearch2,
                        fontSize = 11.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.primary,
                        modifier = Modifier
                            .clip(RoundedCornerShape(4.dp))
                            .clickable { showFullSearchDialog = true }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    )
                }
            }

            // breathing room between the header and the list
            Spacer(modifier = Modifier.height(10.dp))

            if (showFilterBar && !showTrash) {
                val shownFilterKeys = orderedFilterKeys(filterPills.map { it.first }, filterOrder)
                    .filter { it !in tabConfig.hidden }

                @Composable
                fun FilterPills() {
                    shownFilterKeys.forEach { key ->
                        val agent = if (key.startsWith("agent:")) visibleAgents.firstOrNull { "agent:${it.name}" == key } else null
                        when {
                            key == "jarvis" -> {
                                val jarvisAccent = windowColors.tertiary
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (filterState.jarvis) jarvisAccent.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA) else Color.Transparent)
                                        .selectable(selected = filterState.jarvis, role = Role.RadioButton) { filterState.agent = null; filterState.teams = false; filterState.jarvis = true }
                                        .padding(start = 8.dp, end = 11.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.SmartToy, null, tint = if (filterState.jarvis) jarvisAccent else jarvisAccent.copy(alpha = 0.7f), modifier = Modifier.size(17.dp))
                                    if (!tabConfig.iconsOnly) {
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = tabConfig.labels["jarvis"] ?: L.common.jarvis,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (filterState.jarvis) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (filterState.jarvis) jarvisAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                            }
                            key == "teams" -> {
                                val teamsAccent = windowColors.primary
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (filterState.teams) teamsAccent.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA) else Color.Transparent)
                                        .selectable(selected = filterState.teams, role = Role.RadioButton) { filterState.agent = null; filterState.jarvis = false; filterState.teams = true; showCloudOnly = false }
                                        .padding(start = 8.dp, end = 11.dp, top = 4.dp, bottom = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    TeamsMark(size = 17.dp, color = teamsAccent)
                                    if (!tabConfig.iconsOnly) {
                                        Spacer(modifier = Modifier.width(5.dp))
                                        Text(
                                            text = tabConfig.labels["teams"] ?: L.common.teams,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (filterState.teams) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (filterState.teams) teamsAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                            }
                            else -> {
                                val selected = !filterState.jarvis && !filterState.teams && filterState.agent == agent
                                val accent = agent?.accent() ?: windowColors.primary
                                Row(
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(if (selected) accent.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA) else Color.Transparent)
                                        // tapping the active harness pill clears it (the All view), so hiding the All pill leaves no dead end
                                        .selectable(selected = selected, role = Role.RadioButton) {
                                            filterState.jarvis = false; filterState.teams = false
                                            filterState.agent = if (selected && agent != null) null else agent
                                        }
                                        // harness pills match the Jarvis/Teams pill padding (icon inset + 16.dp mark);
                                        // the text-only All pill keeps its original padding
                                        .padding(
                                            when {
                                                tabConfig.iconsOnly -> PaddingValues(horizontal = 9.dp, vertical = 5.dp)
                                                agent != null -> PaddingValues(start = 8.dp, end = 11.dp, top = 4.dp, bottom = 4.dp)
                                                else -> PaddingValues(horizontal = 11.dp, vertical = 5.dp)
                                            }
                                        ),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    if (agent != null) {
                                        AgentMark(agent, size = 18.dp)
                                    } else if (tabConfig.iconsOnly) {
                                        Icon(Icons.Outlined.Apps, contentDescription = null, tint = accent, modifier = Modifier.size(17.dp))
                                    }
                                    if (!tabConfig.iconsOnly) {
                                        if (agent != null) Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = tabConfig.labels[key] ?: filterPills.firstOrNull { it.first == key }?.second ?: key,
                                            fontSize = 12.5.sp,
                                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                            color = if (selected) accent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // what needs a look, independent of which harness it runs on
                @Composable
                fun SmartChip(dot: Color, label: String, count: Int, active: Boolean, onClick: () -> Unit) {
                    // a status chip with nothing behind it is noise
                    if (count == 0) return
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (active) dot.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA) else Color.Transparent)
                            .selectable(selected = active, role = Role.Button, onClick = onClick)
                            .padding(horizontal = 9.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .background(dot, CircleShape)
                        )
                        if (!tabConfig.iconsOnly) {
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = "$label · $count",
                                fontSize = 12.5.sp,
                                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                                color = if (active) dot else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                    }
                }

                @Composable
                fun SmartFilters() {
                    // the Teams tab renders its own tree, so these would be dead controls there
                    if (filterState.teams) return
                    if ("needs" !in tabConfig.hidden) SmartChip(
                        dot = windowColors.warning,
                        label = tabConfig.labels["needs"] ?: L.drawer.chatHistoryDrawer.needsYou,
                        count = pendingByChat.size,
                        active = showNeedsYou
                    ) { showNeedsYou = !showNeedsYou }
                    if ("running" !in tabConfig.hidden) SmartChip(
                        dot = windowColors.success,
                        label = tabConfig.labels["running"] ?: L.drawer.chatHistoryDrawer.runningChatsFilter,
                        count = runningChatCount,
                        active = showRunning
                    ) { showRunning = !showRunning }
                }

                if (filterWrap) {
                    FlowRow(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalArrangement = Arrangement.spacedBy(3.dp)
                    ) { SmartFilters(); FilterPills() }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 4.dp)
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) { SmartFilters(); FilterPills() }
                }
            }

            if (showFilterDialog) FilterTabsDialog(
                pills = filterPills,
                order = filterOrder,
                wrap = filterWrap,
                labels = tabConfig.labels,
                iconsOnly = tabConfig.iconsOnly,
                hidden = tabConfig.hidden,
                onOrderChange = onFilterOrderChange,
                onWrapChange = onToggleFilterWrap,
                onSetLabel = { key, label -> ai.antigem.data.preferences.DrawerTabPrefs.setLabel(key, label) },
                onSetIconsOnly = { ai.antigem.data.preferences.DrawerTabPrefs.setIconsOnly(it) },
                onSetHidden = { key, hidden -> ai.antigem.data.preferences.DrawerTabPrefs.setHidden(key, hidden) },
                onDismiss = { showFilterDialog = false }
            )

            // archive view: say so, or the list looks like chats went missing
            if (showArchived && !showTrash) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Archive,
                        contentDescription = null,
                        tint = windowColors.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = L.drawer.chatHistoryDrawer.archivedChatsToplevelchatscount(topLevelChats.size),
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.primary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = L.drawer.chatHistoryDrawer.backToChats,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { onToggleShowArchived(false) }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // cloud chats view: say so (like the archive view above), or the list looks trimmed.
            // Suspended on the Teams tab (effectiveCloudOnly), so no zero-count banner over the Teams tree.
            if (effectiveCloudOnly && !showTrash) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = Icons.Filled.Cloud,
                        contentDescription = null,
                        tint = Color(0xFF38BDF8),
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "${L.drawer.chatHistoryDrawer.cloudChats} (${topLevelChats.size})",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.primary,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = L.drawer.chatHistoryDrawer.backToChats,
                        fontSize = 11.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable { showCloudOnly = false }
                            .padding(horizontal = 8.dp, vertical = 3.dp)
                    )
                }
            }

            // the Jarvis tab: start a Jarvis text chat (a command center that leads teams of agents)
            if (jarvisEnabled && filterState.jarvis && onNewJarvisChat != null && !showArchived && !showTrash) {
                JarvisNewChatRow(agents = visibleAgents, onNew = onNewJarvisChat)
            }

            val isEngineConnecting = agyEnabled && (systemConnectionState.status == ai.antigem.data.remote.SystemStatus.STARTING ||
                    systemConnectionState.status == ai.antigem.data.remote.SystemStatus.ACQUIRING_CSRF ||
                    (systemConnectionState.status == ai.antigem.data.remote.SystemStatus.OFFLINE && isInitialGracePeriod)) && conversations.isEmpty()
            val showSkeleton =
                agyEnabled && (!hasReceivedInitialSync || isLoading) && conversations.isEmpty() && errorMessage.isNullOrBlank()

            Crossfade(
                targetState = when {
                    showTrash -> "trash"
                    isEngineConnecting -> "engine_warming"
                    showSkeleton -> "loading"
                    !errorMessage.isNullOrBlank() && conversations.isEmpty() -> "error"
                    filtered.isEmpty() && !filterState.teams -> "empty"
                    else -> "content"
                },
                label = "drawerChatListFade",
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) { state ->
                when (state) {
                    "trash" -> {
                        val known = allChatsById.keys
                        TrashDrawerContent(
                            entries = trashedEntries,
                            onRestore = { entry ->
                                ai.antigem.data.preferences.TrashedChats.remove(setOf(entry.id))
                                AppToastHelper.showToast(L.drawer.chatHistoryDrawer.chatRestored, ChatToastType.SUCCESS)
                            },
                            onDeleteForever = { entry ->
                                if (entry.id in known) {
                                    deleteForever(listOf(entry))
                                } else {
                                    AppToastHelper.showToast(L.drawer.chatHistoryDrawer.chatNotLoadedYet, ChatToastType.INFO)
                                }
                            },
                            onEmptyTrash = {
                                deleteForever(trashedEntries.filter { it.id in known })
                            },
                            onBack = { showTrash = false },
                            modifier = Modifier.fillMaxSize()
                        )
                    }

                    "engine_warming" -> {
                        DrawerEngineWarmingUpView()
                    }

                    "loading" -> {
                        SidebarChatListSkeleton()
                    }

                    "error" -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = L.drawer.chatHistoryDrawer.unableToLoadChats,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = errorMessage ?: L.drawer.chatHistoryDrawer.connectionError,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                fontSize = 12.sp
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Button(
                                onClick = onRetry,
                                shape = RoundedCornerShape(8.dp),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp)
                            ) {
                                Text(L.common.retry, fontSize = 12.5.sp)
                            }
                        }
                    }

                    "empty" -> {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(top = 40.dp),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = if (searchQuery.isNotBlank()) L.drawer.chatHistoryDrawer.noValueChatsFoundMatchingSearchquery(if (showArchived) "archived " else "", searchQuery)
                                    else if (showNeedsYou) L.drawer.chatHistoryDrawer.noChatsNeedYou
                                    else if (showRunning) L.drawer.chatHistoryDrawer.noChatsRunning
                                    else if (showArchived) L.drawer.chatHistoryDrawer.noArchivedChatsArchiveAChat
                                    else if (filterState.jarvis) L.drawer.chatHistoryDrawer.noJarvisChatsYetStartOne
                                    else L.drawer.chatHistoryDrawer.noRecentChats,
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                                modifier = Modifier.padding(horizontal = 24.dp),
                                fontSize = 13.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                            )
                            if (searchQuery.isBlank() && !showArchived && !filterState.jarvis && !showNeedsYou && !showRunning) {
                                Spacer(modifier = Modifier.height(14.dp))
                                FilledTonalButton(
                                    onClick = onNewChat,
                                    shape = RoundedCornerShape(10.dp),
                                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Add,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(L.chat.screen.newChat, fontSize = 12.5.sp)
                                }
                            }
                        }
                    }

                    else -> {
                        // iOS-style bounce at both ends, also when the chats fit and the list cannot scroll
                        val chatListBounce = ai.antigem.ui.components.rememberBouncyLazyScroll(listState)
                        LazyColumn(
                            state = listState,
                            modifier = Modifier
                                .fillMaxSize()
                                .then(chatListBounce.modifier),
                            userScrollEnabled = chatListBounce.userScrollEnabled,
                            overscrollEffect = chatListBounce.overscrollEffect
                        ) {
                            if (filterState.teams) item(key = "teams_tree") {
                                TeamsDrawerTree(
                                    onSelectConversation = onSelectConversation,
                                    onNewChatWithMember = onNewChatWithMember,
                                    onCloseDrawer = onCloseDrawer,
                                    onAddMember = onAddMember
                                )
                            }
                            if (!groupByWorkspace) chatSections.forEachIndexed { sectionIndex, (section, sectionChats) ->
                                item(key = "sec_${section.name}", contentType = "section") {
                                    DateSectionHeader(section, first = sectionIndex == 0)
                                }
                                val visibleTree =
                                    buildVisibleChatTree(
                                        sectionChats,
                                        subagentsByParent,
                                        expandedParentIds,
                                        hiddenAncestorsById,
                                        crossHarnessIds,
                                        showAllChildrenFor = expansion.showAllChildren,
                                        isHubOnline = systemConnectionState.isHubOnline,
                                        waitingIds = pendingByChat.keys,
                                        currentConversationId = currentConversationId
                                    )
                                items(visibleTree, key = { it.key }) { item ->
                                    if (item.isMoreRow) {
                                        MoreChildrenRow(
                                            guides = item.guides,
                                            hiddenCount = item.moreHiddenCount,
                                            showingAll = item.moreShowingAll,
                                            onToggle = {
                                                val parentId = item.moreForParent?.id
                                                if (parentId != null) {
                                                    expansion.showAllChildren =
                                                        if (item.moreShowingAll) expansion.showAllChildren - parentId
                                                        else expansion.showAllChildren + parentId
                                                }
                                            }
                                        )
                                        return@items
                                    }
                                    val conv = item.conv
                                    val isSelected = conv.id == currentConversationId
                                    val activeInst = activeByChat[conv.id]
                                    val isActivelyRunning = conv.runningInDrawer(systemConnectionState.isHubOnline)
                                    val isScheduledOrBackground =
                                        systemConnectionState.isHubOnline && !isActivelyRunning && (conv.notFullyIdle || conv.hasActivity || activeInst != null)

                                    ChatHistoryItemRow(
                                        conv = conv,
                                        isJarvis = conv.id in jarvisIds,
                                        isSelected = isSelected,
                                        activeInst = activeInst,
                                        isActivelyRunning = isActivelyRunning,
                                        isScheduledOrBackground = isScheduledOrBackground,
                                        depth = item.depth,
                                        hiddenAncestors = item.hiddenAncestors,
                                        guides = item.guides,
                                        isCrossHarness = item.isCrossHarness,
                                        workerCounts = item.workerCounts,
                                        pending = pendingByChat[conv.id].orEmpty(),
                                        hasPendingBelow = conv.id in pendingBelowIds,
                                        displayName = if (item.depth > 0) conv.subagentRole?.takeIf { it.isNotBlank() }
                                            ?: conv.title else conv.title,
                                        subagents = item.subagents,
                                        isSubagentsExpanded = item.isExpanded,
                                        onToggleSubagents = if (item.subagents.isNotEmpty() && !selectionActive) {
                                            {
                                                expandedParentIds =
                                                    if (item.isExpanded) expandedParentIds - conv.id else expandedParentIds + conv.id
                                            }
                                        } else null,
                                        onSelectConversation = {
                                            Log.d(
                                                "CHAT_OPEN_DEBUG",
                                                "📂 [Drawer] User clicked conversation: id=${conv.id}, title='${conv.title}'"
                                            )
                                            onSelectConversation(conv.id)
                                        },
                                        onForkConversation = onForkConversation,
                                        onRequestDelete = { trashChats(listOf(it)) },
                                        selectionMode = selectionActive,
                                        isActionSelected = conv.id in selectedChatIds,
                                        onSelectToggle = { toggleSelected(conv) },
                                        onEnterSelection = { selectedChatIds = descendantIds(conv.id) },
                                        isPinned = item.depth == 0 && conv.id in pinnedIds, isCloudChat = isCloudConv(conv),
                                        onTogglePin = if (item.depth == 0) {
                                            { ai.antigem.data.preferences.PinnedChats.setPinned(conv.id, conv.id !in pinnedIds) }
                                        } else null,
                                        claudeActions = claudeActions,
                                        onTerminateInstance = { inst, title ->
                                            instanceToTerminate = inst to title
                                        }
                                    )
                                }
                            } else {
                                grouped.forEach { (groupName, chats) ->
                                    val isExpanded = expandedGroups.contains(groupName)

                                    item(key = "hdr_$groupName") {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .then(
                                                    if (chats.size > 5) {
                                                        Modifier
                                                            .clip(RoundedCornerShape(6.dp))
                                                            .clickable {
                                                                expandedGroups =
                                                                    if (isExpanded) expandedGroups - groupName else expandedGroups + groupName
                                                            }
                                                    } else Modifier
                                                )
                                                .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 4.dp)
                                                .semantics { heading() },
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                imageVector = when (groupName) {
                                                    PINNED_GROUP -> Icons.Outlined.PushPin
                                                    "General" -> Icons.Outlined.Public
                                                    else -> Icons.Default.Folder
                                                },
                                                contentDescription = null,
                                                tint = windowColors.textSecondary.copy(alpha = 0.78f),
                                                modifier = Modifier.size(12.dp)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Text(
                                                text = when (groupName) {
                                                    PINNED_GROUP -> L.drawer.chatHistoryDrawer.pinned
                                                    "General" -> L.drawer.chatHistoryDrawer.general // group key stays English
                                                    else -> groupName
                                                },
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                color = windowColors.textSecondary.copy(alpha = 0.78f),
                                                letterSpacing = 0.5.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f, fill = false)
                                            )
                                            Spacer(modifier = Modifier.width(6.dp))
                                            Surface(
                                                shape = RoundedCornerShape(10.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                            ) {
                                                Text(
                                                    text = "${chats.size}",
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                                )
                                            }
                                            HorizontalDivider(
                                                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                                                thickness = 0.5.dp,
                                                color = windowColors.textSecondary.copy(alpha = 0.16f)
                                            )
                                            if (chats.size > 5) {
                                                Icon(
                                                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                    contentDescription = null,
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                                    modifier = Modifier.size(16.dp)
                                                )
                                            }
                                        }
                                    }

                                    val displayChats = if (isExpanded) chats else chats.take(5)
                                    val groupTree =
                                        buildVisibleChatTree(
                                            displayChats,
                                            subagentsByParent,
                                            expandedParentIds,
                                            hiddenAncestorsById,
                                            crossHarnessIds,
                                            showAllChildrenFor = expansion.showAllChildren,
                                            isHubOnline = systemConnectionState.isHubOnline,
                                            waitingIds = pendingByChat.keys,
                                            currentConversationId = currentConversationId
                                        )
                                    items(groupTree, key = { it.key }) { item ->
                                        if (item.isMoreRow) {
                                            MoreChildrenRow(
                                                guides = item.guides,
                                                hiddenCount = item.moreHiddenCount,
                                                showingAll = item.moreShowingAll,
                                                onToggle = {
                                                    val parentId = item.moreForParent?.id
                                                    if (parentId != null) {
                                                        expansion.showAllChildren =
                                                            if (item.moreShowingAll) expansion.showAllChildren - parentId
                                                            else expansion.showAllChildren + parentId
                                                    }
                                                }
                                            )
                                            return@items
                                        }
                                        val conv = item.conv
                                        val isSelected = conv.id == currentConversationId
                                        val activeInst = activeByChat[conv.id]
                                        val isActivelyRunning = conv.runningInDrawer(systemConnectionState.isHubOnline)
                                        val isScheduledOrBackground =
                                            systemConnectionState.isHubOnline && !isActivelyRunning && (conv.notFullyIdle || conv.hasActivity || activeInst != null)

                                        ChatHistoryItemRow(
                                            conv = conv,
                                            isJarvis = conv.id in jarvisIds,
                                            isSelected = isSelected,
                                            activeInst = activeInst,
                                            isActivelyRunning = isActivelyRunning,
                                            isScheduledOrBackground = isScheduledOrBackground,
                                            depth = item.depth,
                                            hiddenAncestors = item.hiddenAncestors,
                                            guides = item.guides,
                                            isCrossHarness = item.isCrossHarness,
                                            workerCounts = item.workerCounts,
                                            pending = pendingByChat[conv.id].orEmpty(),
                                            hasPendingBelow = conv.id in pendingBelowIds,
                                            displayName = if (item.depth > 0) conv.subagentRole?.takeIf { it.isNotBlank() }
                                                ?: conv.title else conv.title,
                                            subagents = item.subagents,
                                            isSubagentsExpanded = item.isExpanded,
                                            onToggleSubagents = if (item.subagents.isNotEmpty() && !selectionActive) {
                                                {
                                                    expandedParentIds =
                                                        if (item.isExpanded) expandedParentIds - conv.id else expandedParentIds + conv.id
                                                }
                                            } else null,
                                            onSelectConversation = {
                                                Log.d(
                                                    "CHAT_OPEN_DEBUG",
                                                    "📂 [Drawer Compact] User clicked conversation: id=${conv.id}, title='${conv.title}'"
                                                )
                                                onSelectConversation(conv.id)
                                            },
                                            onForkConversation = onForkConversation,
                                            onRequestDelete = { trashChats(listOf(it)) },
                                            selectionMode = selectionActive,
                                            isActionSelected = conv.id in selectedChatIds,
                                            onSelectToggle = { toggleSelected(conv) },
                                            onEnterSelection = { selectedChatIds = descendantIds(conv.id) },
                                            isPinned = item.depth == 0 && conv.id in pinnedIds, isCloudChat = isCloudConv(conv),
                                            onTogglePin = if (item.depth == 0) {
                                                { ai.antigem.data.preferences.PinnedChats.setPinned(conv.id, conv.id !in pinnedIds) }
                                            } else null,
                                            claudeActions = claudeActions,
                                            onTerminateInstance = { inst, title ->
                                                instanceToTerminate = inst to title
                                            }
                                        )
                                    }

                                    if (chats.size > 5) {
                                        item(key = "more_$groupName") {
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                modifier = Modifier
                                                    .padding(start = 12.dp, top = 2.dp, bottom = 4.dp)
                                                    .clip(RoundedCornerShape(4.dp))
                                                    .clickable {
                                                        expandedGroups =
                                                            if (isExpanded) expandedGroups - groupName else expandedGroups + groupName
                                                    }
                                                    .padding(horizontal = 4.dp, vertical = 2.dp)
                                            ) {
                                                Text(
                                                    text = if (isExpanded) L.drawer.chatHistoryDrawer.showLess else L.drawer.chatHistoryDrawer.showValueMore(chats.size - 5),
                                                    fontSize = 11.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = windowColors.primary
                                                )
                                                Spacer(modifier = Modifier.width(2.dp))
                                                Icon(
                                                    imageVector = if (isExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                                    contentDescription = null,
                                                    tint = windowColors.primary,
                                                    modifier = Modifier.size(14.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.75.dp,
                color = windowColors.border.copy(alpha = 0.25f)
            )

            // Bottom Bar: batch actions while selecting, else Settings (Left) & Profile/Login (Right)
            if (selectionActive) {
                Box(modifier = Modifier.fillMaxWidth()) {
                    SelectionActionRow(
                        archivedView = showArchived,
                        allPinned = allPinnedSelected,
                        onDelete = { batchTrash = selectedChats },
                        onArchive = { archiveSelected() },
                        onPin = { pinSelected() }
                    )
                }
            } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp, horizontal = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                // Settings on left: icon only, same style as the Themes button next to it
                Surface(
                    onClick = onOpenSettings,
                    shape = RoundedCornerShape(8.dp),
                    color = Color.Transparent,
                    modifier = Modifier.padding(end = 4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Settings,
                        contentDescription = L.common.settings,
                        tint = windowColors.onBackground.copy(alpha = DrawerBackdrop.FOOTER_TINT_ALPHA),
                        modifier = Modifier.padding(8.dp).size(20.dp)
                    )
                }

                // Themes and Mini Apps share one overflow: fewer unlabeled icons on the bar
                Box {
                    var toolsMenu by remember { mutableStateOf(false) }
                    Surface(
                        onClick = { if (!preview) toolsMenu = true },
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        modifier = Modifier.padding(end = 4.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = L.common.options,
                            tint = windowColors.onBackground.copy(alpha = DrawerBackdrop.FOOTER_TINT_ALPHA),
                            modifier = Modifier.padding(8.dp).size(20.dp)
                        )
                    }
                    DropdownMenu(
                        expanded = toolsMenu,
                        onDismissRequest = { toolsMenu = false },
                        shape = RoundedCornerShape(12.dp),
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        if (onOpenThemes != null) {
                            DropdownMenuItem(
                                text = { Text(L.common.themes, fontSize = 13.5.sp) },
                                leadingIcon = { Icon(Icons.Outlined.Palette, null, modifier = Modifier.size(18.dp)) },
                                onClick = {
                                    toolsMenu = false
                                    onOpenThemes()
                                }
                            )
                        }
                        DropdownMenuItem(
                            text = { Text(L.drawer.chatHistoryDrawer.miniApps, fontSize = 13.5.sp) },
                            leadingIcon = { Icon(Icons.Outlined.Apps, null, modifier = Modifier.size(18.dp)) },
                            onClick = {
                                toolsMenu = false
                                context.startActivity(android.content.Intent(context, ai.antigem.ui.miniapps.MiniAppsActivity::class.java))
                            }
                        )
                    }
                }

                // Connect to PC: which PC is in use, switch, add one
                pcButton?.invoke()

                // keeps the profile / login button on the right
                Spacer(modifier = Modifier.weight(1f))

                // Profile / Login on right
                if (accountsButton != null) {
                    accountsButton()
                } else if (isAuthBusy) {
                    Surface(
                        onClick = { showSigningInProgressDialog = true },
                        shape = RoundedCornerShape(14.dp),
                        color = windowColors.primary.copy(alpha = 0.12f),
                        modifier = Modifier.height(30.dp)
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .background(windowColors.primary, CircleShape)
                            )
                            Spacer(modifier = Modifier.width(5.dp))
                            Text(
                                text = L.drawer.chatHistoryDrawer.signingIn,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = windowColors.primary
                            )
                        }
                    }
                } else {
                    when (systemConnectionState.status) {
                        ai.antigem.data.remote.SystemStatus.READY -> {
                            // Profile avatar button with real display name
                            Surface(
                                onClick = { showProfileDialog = true },
                                shape = RoundedCornerShape(20.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                border = androidx.compose.foundation.BorderStroke(
                                    1.dp,
                                    windowColors.primary.copy(alpha = 0.4f)
                                )
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    SubcomposeAsyncImage(
                                        model = ImageRequest.Builder(LocalContext.current)
                                            .data(parseProfileAvatarModel(authInfo.profilePictureUrl))
                                            .crossfade(true)
                                            .build(),
                                        contentDescription = L.drawer.chatHistoryDrawer.profilePicture,
                                        modifier = Modifier
                                            .size(24.dp)
                                            .clip(CircleShape),
                                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                                        loading = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(windowColors.primary),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                val initial =
                                                    authInfo.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "U"
                                                Text(
                                                    text = initial,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        },
                                        error = {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxSize()
                                                    .background(windowColors.primary),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                val initial =
                                                    authInfo.displayName.firstOrNull()?.uppercaseChar()?.toString() ?: "U"
                                                Text(
                                                    text = initial,
                                                    fontSize = 11.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = Color.White
                                                )
                                            }
                                        }
                                    )
                                    val nameToShow = authInfo.displayName
                                    if (nameToShow.isNotBlank()) {
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = nameToShow,
                                            fontSize = 12.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.widthIn(max = 110.dp),
                                            color = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                }
                            }
                        }

                        ai.antigem.data.remote.SystemStatus.UNAUTHENTICATED -> {
                            // Not logged in (UNAUTHENTICATED) -> Sign In button
                            FilledTonalButton(
                                onClick = onLogin,
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                                shape = RoundedCornerShape(14.dp),
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = windowColors.primary.copy(alpha = 0.15f),
                                    contentColor = windowColors.primary
                                ),
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).height(32.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.Login,
                                    contentDescription = L.drawer.chatHistoryDrawer.signIn,
                                    modifier = Modifier.size(15.dp)
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = L.drawer.chatHistoryDrawer.signIn,
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.SemiBold
                                )
                            }
                        }

                        else -> {
                            // All intermediate or offline states (OFFLINE, STARTING, ACQUIRING_CSRF, CHECKING_AUTH, ERROR)
                            val statusObj = systemConnectionState.status
                            Surface(
                                onClick = if (statusObj == ai.antigem.data.remote.SystemStatus.OFFLINE || statusObj == ai.antigem.data.remote.SystemStatus.ERROR) onRetry else onCheckAuth,
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .size(6.dp)
                                            .background(statusObj.dotColor, CircleShape)
                                    )
                                    Spacer(modifier = Modifier.width(5.dp))
                                    Text(
                                        text = statusObj.label,
                                        fontSize = 11.5.sp,
                                        fontWeight = FontWeight.Normal,
                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
            } // end of the non-selecting bottom bar

            if (showProfileDialog) {
                ProfileDetailDialog(
                    authInfo = authInfo,
                    onDismiss = { showProfileDialog = false },
                    onLogout = onLogout
                )
            }

            if (showFullSearchDialog) {
                SearchChatsDialog(
                    conversations = conversations.filter { it.id !in trashedHiddenIds },
                    currentConversationId = currentConversationId,
                    onSelectConversation = onSelectConversation,
                    onDismiss = { showFullSearchDialog = false }
                )
            }
        }
    }
}

/**
 * A chat waiting on the user, from the attention feed: a bare amber glyph with a soft breathing
 * glow - `?` for a question or a plan, `!` for an approval - and the count when more than one
 * thing waits. No pill: it stays quiet next to the title and lets the glow catch the eye.
 */
@Composable
private fun PendingBadge(pending: List<ai.antigem.data.attention.AttentionHub.Item>) {
    if (pending.isEmpty()) return
    val windowColors = LocalWindowColors.current
    val asked = pending.any { it.kind != ai.antigem.data.attention.AttentionHub.APPROVAL }
    val tint = windowColors.warning
    // one slow breath, shared by the glow and the glyph, so a waiting chat reads at a glance
    val breath = rememberInfiniteTransition(label = "pending")
    val glow by breath.animateFloat(
        initialValue = 0.3f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "glow"
    )
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .size(15.dp)
                .drawBehind {
                    drawCircle(
                        brush = Brush.radialGradient(
                            colors = listOf(tint.copy(alpha = 0.32f * glow), Color.Transparent),
                            center = center,
                            radius = size.minDimension / 2f
                        ),
                        radius = size.minDimension / 2f
                    )
                }
        ) {
            Text(
                text = if (asked) "?" else "!",
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Bold,
                color = tint.copy(alpha = 0.6f + 0.4f * glow)
            )
        }
        if (pending.size > 1) {
            Text(
                text = "${pending.size}",
                fontSize = 8.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = tint.copy(alpha = 0.75f)
            )
        }
    }
}

internal fun formatRelativeTime(timestampMillis: Long): String {
    if (timestampMillis <= 0L) return ""
    val now = System.currentTimeMillis()
    val diff = (now - timestampMillis).coerceAtLeast(0L)
    val minutes = diff / 60_000L
    val hours = diff / 3_600_000L
    val days = diff / 86_400_000L
    val months = days / 30L
    val years = days / 365L

    return when {
        minutes < 1 -> "now"
        hours < 1 -> "${minutes}m"
        days < 1 -> "${hours}h"
        days < 30 -> "${days}d"
        days < 365 -> "${months.coerceAtLeast(1)}mo"
        else -> "${years.coerceAtLeast(1)}y"
    }
}

/** The chat list's date sections (when it isn't grouped by workspace), in their order on screen. */
private enum class DateSection { PINNED, TODAY, YESTERDAY, WEEK, MONTH, OLDER }

private fun DateSection.label(): String = when (this) {
    DateSection.PINNED -> L.drawer.chatHistoryDrawer.pinned
    DateSection.TODAY -> L.drawer.chatHistoryDrawer.today
    DateSection.YESTERDAY -> L.drawer.chatHistoryDrawer.yesterday
    DateSection.WEEK -> L.drawer.chatHistoryDrawer.previous7Days
    DateSection.MONTH -> L.drawer.chatHistoryDrawer.previous30Days
    DateSection.OLDER -> L.drawer.chatHistoryDrawer.older
}

/**
 * [chats] (the top-level ones, in list order) split into date sections by their last activity: pinned ones first, then
 * calendar days in the phone's time zone. Each section keeps the list order; empty sections are left out.
 */
private fun localMidnight(): Long =
    Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0)
        set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
    }.timeInMillis

private fun dateSections(chats: List<Conversation>, pinnedIds: Set<String>, today: Long): List<Pair<DateSection, List<Conversation>>> {
    val cal = Calendar.getInstance().apply { timeInMillis = today }
    cal.add(Calendar.DAY_OF_YEAR, -1)
    val yesterday = cal.timeInMillis
    cal.add(Calendar.DAY_OF_YEAR, -6)
    val week = cal.timeInMillis
    cal.add(Calendar.DAY_OF_YEAR, -23)
    val month = cal.timeInMillis
    val bySection = chats.groupBy { c ->
        val t = c.updatedAt
        when {
            c.id in pinnedIds -> DateSection.PINNED
            t >= today -> DateSection.TODAY
            t >= yesterday -> DateSection.YESTERDAY
            t >= week -> DateSection.WEEK
            t >= month -> DateSection.MONTH
            else -> DateSection.OLDER
        }
    }
    return DateSection.entries.mapNotNull { section -> bySection[section]?.let { section to it } }
}

/**
 * [chats] matching [query] in their title or subagent role, in list order.
 */
private fun searchChats(chats: List<Conversation>, query: String): List<Conversation> {
    fun matches(c: Conversation) =
        c.title.contains(query, ignoreCase = true) ||
            (c.subagentRole != null && c.subagentRole.contains(query, ignoreCase = true))
    if (query.isBlank()) return chats
    return chats.filter { matches(it) }
}

/** A date section's title in the chat list (not sticky, so it never paints an opaque strip over the drawer material). */
@Composable
private fun DateSectionHeader(section: DateSection, first: Boolean) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = if (first) 4.dp else 12.dp, bottom = 4.dp)
            .semantics { heading() },
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (section == DateSection.PINNED) {
            Icon(
                imageVector = Icons.Outlined.PushPin,
                contentDescription = null,
                tint = windowColors.textSecondary.copy(alpha = 0.78f),
                modifier = Modifier.size(12.dp)
            )
            Spacer(modifier = Modifier.width(5.dp))
        }
        Text(
            text = section.label(),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.5.sp,
            color = windowColors.textSecondary.copy(alpha = 0.78f)
        )
        Spacer(modifier = Modifier.width(8.dp))
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 0.5.dp,
            color = windowColors.textSecondary.copy(alpha = 0.16f)
        )
    }
}

/** How many worker rows an expanded parent shows before collapsing the idle rest. */
private const val MAX_VISIBLE_CHILDREN = 5

private data class VisibleChatTreeItem(
    val conv: Conversation,
    val depth: Int,
    val subagents: List<Conversation>,
    val isExpanded: Boolean,
    /** Rows between this chat and its nearest rendered ancestor that a harness tab hides. */
    val hiddenAncestors: Int = 0,
    val workerCounts: WorkerCounts = WorkerCounts(),
    /** This chat runs on another harness than the chat it is nested under. */
    val isCrossHarness: Boolean = false,
    /** Per rendered ancestor level: its thread line continues below this row (a later chat in that branch). */
    val guides: List<Boolean> = emptyList(),
    /** Set on a "Show N more / Show fewer" row: the parent whose workers it reveals. */
    val moreForParent: Conversation? = null,
    /** Workers still hidden while collapsed (0 when every one shows). */
    val moreHiddenCount: Int = 0,
    /** The parent's full worker list is shown: the row offers "Show fewer". */
    val moreShowingAll: Boolean = false
) {
    val isMoreRow: Boolean get() = moreForParent != null

    /** Stable LazyColumn key: a chat's id, or the parent's id for its more row. */
    val key: String get() = moreForParent?.let { "more_${it.id}" } ?: conv.id
}

private fun buildVisibleChatTree(
    rootChats: List<Conversation>,
    subagentsByParent: Map<String, List<Conversation>>,
    expandedParentIds: Set<String>,
    hiddenAncestorsById: Map<String, Int> = emptyMap(),
    crossHarnessIds: Set<String> = emptySet(),
    /** Parents the user expanded to their full worker list. */
    showAllChildrenFor: Set<String> = emptySet(),
    /** The open chat: its branch stays visible even when a parent collapses its idle workers. */
    currentConversationId: String? = null,
    waitingIds: Set<String> = emptySet(),
    isHubOnline: Boolean,
    depth: Int = 0,
    // Pass ancestor rails through this sibling group.
    continues: List<Boolean> = emptyList(),
    followedByMore: Boolean = false,
    inheritedHidden: Int = 0
): List<VisibleChatTreeItem> {
    val result = mutableListOf<VisibleChatTreeItem>()
    for ((index, conv) in rootChats.withIndex()) {
        val hidden = inheritedHidden + (hiddenAncestorsById[conv.id] ?: 0)
        val guides = if (depth == 0) emptyList() else
            continues + (index < rootChats.lastIndex || followedByMore)
        // newest first as the list comes, with cross-harness children kept above same-harness ones
        val allChildren = subagentsByParent[conv.id] ?: emptyList()
        val children = if (allChildren.size < 2 || allChildren.none { it.agent != conv.agent }) allChildren
        else buildList(allChildren.size) {
            allChildren.filterTo(this) { it.agent != conv.agent }
            allChildren.filterTo(this) { it.agent == conv.agent }
        }
        val isExpanded = expandedParentIds.contains(conv.id)
        val counts = descendantCounts(conv.id, subagentsByParent, waitingIds, isHubOnline)
        result.add(
            VisibleChatTreeItem(
                conv = conv,
                depth = depth,
                subagents = children,
                isExpanded = isExpanded,
                hiddenAncestors = hidden,
                workerCounts = counts,
                isCrossHarness = conv.id in crossHarnessIds,
                guides = guides
            )
        )
        if (isExpanded && children.isNotEmpty()) {
            // Filtered ancestors reserve indent, but have no visible branch to draw.
            val childContinues = guides + List(hidden - inheritedHidden) { false }
            val showAll = conv.id in showAllChildrenFor
            val visibleChildren =
                if (showAll) children else collapsedChildren(children, subagentsByParent, currentConversationId)
            val hiddenCount = children.size - visibleChildren.size
            val hasMore = children.size > MAX_VISIBLE_CHILDREN && (hiddenCount > 0 || showAll)
            result.addAll(
                buildVisibleChatTree(
                    rootChats = visibleChildren,
                    subagentsByParent = subagentsByParent,
                    expandedParentIds = expandedParentIds,
                    hiddenAncestorsById = hiddenAncestorsById,
                    crossHarnessIds = crossHarnessIds,
                    showAllChildrenFor = showAllChildrenFor,
                    currentConversationId = currentConversationId,
                    waitingIds = waitingIds,
                    isHubOnline = isHubOnline,
                    depth = depth + 1,
                    continues = childContinues,
                    followedByMore = hasMore,
                    inheritedHidden = hidden
                )
            )
            // a long branch folds to a few rows: offer the rest (or folding again once all show)
            if (hasMore) {
                result.add(
                    VisibleChatTreeItem(
                        conv = conv,
                        depth = depth + 1,
                        subagents = emptyList(),
                        isExpanded = false,
                        guides = childContinues + false,
                        moreForParent = conv,
                        moreHiddenCount = hiddenCount,
                        moreShowingAll = showAll
                    )
                )
            }
        }
    }
    return result
}

/**
 * The worker rows shown while a parent is collapsed: keeps active/running branches (and the open
 * chat) plus the most recent idle ones up to [MAX_VISIBLE_CHILDREN], preserving original order.
 */
private fun collapsedChildren(
    children: List<Conversation>,
    subagentsByParent: Map<String, List<Conversation>>,
    currentConversationId: String?
): List<Conversation> {
    if (children.size <= MAX_VISIBLE_CHILDREN) return children
    val (active, idle) = children.partition { subtreeHasActiveChat(it, subagentsByParent, currentConversationId) }
    val roomForIdle = (MAX_VISIBLE_CHILDREN - active.size).coerceAtLeast(0)
    val keepIds = buildSet {
        active.forEach { add(it.id) }
        idle.sortedByDescending { it.updatedAt }.take(roomForIdle).forEach { add(it.id) }
    }
    return children.filter { it.id in keepIds }
}

/** This chat or anything below it is running or is the open chat (cycle-safe). */
private fun subtreeHasActiveChat(
    conv: Conversation,
    subagentsByParent: Map<String, List<Conversation>>,
    currentConversationId: String?,
    seen: MutableSet<String> = mutableSetOf()
): Boolean {
    if (conv.id == currentConversationId || conv.isRunning) return true
    if (!seen.add(conv.id)) return false
    return subagentsByParent[conv.id].orEmpty().any { subtreeHasActiveChat(it, subagentsByParent, currentConversationId, seen) }
}

private const val MAX_RAIL_DEPTH = 4

internal fun visibleHistoryGuides(guides: List<Boolean>): List<Boolean> {
    if (guides.size <= MAX_RAIL_DEPTH) return guides
    // Deeper branches share the last rail until every folded ancestor ends.
    val shared = MAX_RAIL_DEPTH - 1
    return guides.take(shared) + guides.subList(shared, guides.size).any { it }
}

internal fun historyIndent(level: Int) =
    if (level == 0) 0.dp else (12 + level.coerceAtMost(MAX_RAIL_DEPTH) * 21).dp

// Draw across the entire measured item, including its vertical padding.
private fun Modifier.historyRails(
    guides: List<Boolean>,
    indent: Dp,
    color: Color,
    expanded: Boolean = false,
    accent: Color? = null
) = drawBehind {
    val rtl = layoutDirection == LayoutDirection.Rtl
    fun x(distance: Dp): Float = if (rtl) size.width - distance.toPx() else distance.toPx()
    val mid = size.height / 2f
    val stroke = 1.dp.toPx()
    fun axis(level: Int) = x(historyIndent(level) + if (level == 0) 18.dp else 16.dp)
    val visibleGuides = visibleHistoryGuides(guides)
    visibleGuides.forEachIndexed { level, continues ->
        val last = level == visibleGuides.lastIndex
        if (continues || last) {
            val rail = axis(level)
            val end = x(indent + 2.dp)
            if (last && !continues) {
                val radius = 5.dp.toPx()
                drawPath(Path().apply {
                    moveTo(rail, 0f)
                    lineTo(rail, mid - radius)
                    quadraticBezierTo(rail, mid, end, mid)
                }, color, style = Stroke(width = stroke))
            } else {
                drawLine(color, Offset(rail, 0f), Offset(rail, size.height), stroke)
                if (last) drawLine(color, Offset(rail, mid), Offset(end, mid), stroke)
            }
        }
    }
    if (expanded && indent < historyIndent(MAX_RAIL_DEPTH)) {
        val rail = x(indent + if (indent == 0.dp) 18.dp else 16.dp)
        drawLine(color, Offset(rail, mid + 10.dp.toPx()), Offset(rail, size.height), stroke)
    }
    if (accent != null) {
        val width = 3.dp.toPx()
        val inset = 5.dp.toPx()
        drawRoundRect(
            color = accent,
            topLeft = Offset(x(indent + 2.dp) - if (rtl) width else 0f, inset),
            size = Size(width, size.height - 2 * inset),
            cornerRadius = CornerRadius(width / 2)
        )
    }
}

internal data class WorkerCounts(val total: Int = 0, val active: Int = 0, val waiting: Int = 0)

private val noDescendants = WorkerCounts()

private fun Conversation.runningInDrawer(isHubOnline: Boolean) =
    isRunning && (isHubOnline || agent != ai.antigem.domain.model.AgentKind.AGY)

/** Count each visible-tree worker once. Waiting takes precedence over running, as on its row. */
internal fun descendantCounts(
    id: String,
    children: Map<String, List<Conversation>>,
    waitingIds: Set<String> = emptySet(),
    isHubOnline: Boolean = true
): WorkerCounts {
    val first = children[id]?.takeIf { it.isNotEmpty() } ?: return noDescendants
    val seen = hashSetOf(id)
    val pending = ArrayDeque(first)
    var running = 0
    var waiting = 0
    while (pending.isNotEmpty()) {
        val child = pending.removeLast()
        if (!seen.add(child.id)) continue
        if (child.id in waitingIds) waiting++ else if (child.runningInDrawer(isHubOnline)) running++
        children[child.id]?.let { pending.addAll(it) }
    }
    return WorkerCounts(seen.size - 1, running, waiting)
}

/** The "Show N more / Show fewer" line under a parent's worker list, on the same tree rail. */
@Composable
private fun MoreChildrenRow(
    guides: List<Boolean>,
    hiddenCount: Int,
    showingAll: Boolean,
    onToggle: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val startPadding = historyIndent(guides.size)
    val railColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .historyRails(guides, startPadding, railColor)
            .padding(start = startPadding, top = 1.dp, bottom = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onToggle)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = if (showingAll) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = windowColors.primary.copy(alpha = 0.85f),
            modifier = Modifier.size(17.dp)
        )
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = if (showingAll) L.drawer.chatHistoryDrawer.showFewerChildren
            else L.drawer.chatHistoryDrawer.showMoreChildren(hiddenCount),
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = windowColors.primary
        )
    }
}

@OptIn(
    androidx.compose.foundation.ExperimentalFoundationApi::class,
    androidx.compose.material3.ExperimentalMaterial3Api::class
)
@Composable
private fun ChatHistoryItemRow(
    conv: Conversation,
    isSelected: Boolean,
    /** A Jarvis chat: marked with Jarvis' robot face instead of the chat bubble. */
    isJarvis: Boolean = false,
    activeInst: ai.antigem.data.remote.AgyActiveInstance?,
    isActivelyRunning: Boolean,
    isScheduledOrBackground: Boolean,
    depth: Int = 0,
    /** Ancestors a harness tab hides above this row (extra rail levels, no ghost rows). */
    hiddenAncestors: Int = 0,
    /** This chat runs on another harness than the one it is nested under. */
    isCrossHarness: Boolean = false,
    workerCounts: WorkerCounts = noDescendants,
    /** Waiting on the user in this chat (from the attention feed): a question or an approval. */
    pending: List<ai.antigem.data.attention.AttentionHub.Item> = emptyList(),
    /** A chat below this one is waiting: a small dot, even when the child is collapsed. */
    hasPendingBelow: Boolean = false,
    /** Per rendered ancestor level: its thread line continues below this row (Reddit-style rails). */
    guides: List<Boolean> = emptyList(),
    displayName: String = conv.title,
    subagents: List<Conversation> = emptyList(),
    isSubagentsExpanded: Boolean = false,
    onToggleSubagents: (() -> Unit)? = null,
    onSelectConversation: (String) -> Unit,
    onForkConversation: (String) -> Unit,
    onRequestDelete: (Conversation) -> Unit,
    onTerminateInstance: (ai.antigem.data.remote.AgyActiveInstance, String) -> Unit,
    /** Pinned to the top of the list: a small pin shows next to the time. */
    isPinned: Boolean = false,
    /** A cloud chat (DSH, or a Box OpenCode/Codex chat): a small cloud icon shows after the title. */
    isCloudChat: Boolean = false,
    /** Pins / unpins from the ⋮ menu; null (sub-agent rows) hides the item. */
    onTogglePin: (() -> Unit)? = null,
    claudeActions: ClaudeDrawerActions? = null,
    /** Batch selection: the row's tap toggles it and the leading mark becomes a checkbox. */
    selectionMode: Boolean = false,
    isActionSelected: Boolean = false,
    onSelectToggle: () -> Unit = {},
    onEnterSelection: () -> Unit = {}
) {
    val preview = LocalStudioHistory.current
    val windowColors = LocalWindowColors.current
    val isSubagent = depth > 0 || hiddenAncestors > 0
    // one fixed step per nesting level: a grandchild's title always sits right of its parent's
    val startPadding = historyIndent(depth + hiddenAncestors)
    val statusDotColor = if (isScheduledOrBackground && pending.isEmpty() && !isActivelyRunning && activeInst == null)
        windowColors.warning else null
    val harnessAccent = conv.agent.accent()
    val swipeConfig by DrawerSwipePrefs.config.collectAsState()
    // the chat's actions: a long press on the row opens them in a sheet (no ⋮ button on each row)
    var showActions by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    val hasActions = conversationHasActions(conv)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    // a Teams member's chat (one the user opened): the member's face and name instead of the agent's chat icon
    val member = if (isSubagent || isJarvis) null else ai.antigem.data.teams.TeamCore.memberOfListedChat(conv.id)
    // Reddit-style thread rails: a line per ancestor level, the nearest one elbowed into this row
    val railColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.30f)
    // swipe: each direction runs the action picked in Swipe actions, then the row snaps back
    val rightAction = if (swipeConfig.rightEnabled) swipeConfig.rightAction else DrawerSwipePrefs.Action.NONE
    val leftAction = if (swipeConfig.leftEnabled) swipeConfig.leftAction else DrawerSwipePrefs.Action.NONE
    fun canRun(action: DrawerSwipePrefs.Action): Boolean = !preview && when (action) {
        DrawerSwipePrefs.Action.PIN -> onTogglePin != null
        // a child moves with its parent, and a running chat cannot be archived cleanly
        DrawerSwipePrefs.Action.ARCHIVE -> claudeActions != null && !conv.isRunning && !isSubagent
        DrawerSwipePrefs.Action.TRASH -> true
        DrawerSwipePrefs.Action.NONE -> false
    }
    val dismissState = rememberSwipeToDismissBoxState(
        confirmValueChange = { it != SwipeToDismissBoxValue.Settled },
        // a long, deliberate drag: an edge swipe to close the drawer must not trigger an action
        positionalThreshold = { distance -> distance * 0.6f }
    )
    LaunchedEffect(dismissState.currentValue) {
        if (preview) return@LaunchedEffect
        val action = when (dismissState.currentValue) {
            SwipeToDismissBoxValue.StartToEnd -> rightAction
            SwipeToDismissBoxValue.EndToStart -> leftAction
            SwipeToDismissBoxValue.Settled -> DrawerSwipePrefs.Action.NONE
        }
        if (action != DrawerSwipePrefs.Action.NONE) {
            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
        }
        when (action) {
            DrawerSwipePrefs.Action.PIN -> {
                onTogglePin?.invoke()
                AppToastHelper.showToast(
                    if (isPinned) L.drawer.chatHistoryDrawer.chatUnpinned else L.drawer.chatHistoryDrawer.chatPinned,
                    ChatToastType.SUCCESS
                )
            }
            DrawerSwipePrefs.Action.ARCHIVE -> {
                claudeActions?.archive?.invoke(conv.id, !conv.archived)
                AppToastHelper.showToast(
                    if (conv.archived) L.drawer.chatHistoryDrawer.chatUnarchived
                    else L.drawer.chatHistoryDrawer.chatArchived,
                    ChatToastType.SUCCESS
                )
            }
            DrawerSwipePrefs.Action.TRASH -> onRequestDelete(conv)
            DrawerSwipePrefs.Action.NONE -> Unit
        }
        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled) dismissState.reset()
    }
    SwipeToDismissBox(
        state = dismissState,
        // with no action enabled, let the drawer take the horizontal drag to close itself
        gesturesEnabled = !selectionMode && (canRun(rightAction) || canRun(leftAction)),
        enableDismissFromStartToEnd = !selectionMode && canRun(rightAction),
        enableDismissFromEndToStart = !selectionMode && canRun(leftAction),
        backgroundContent = {
            val direction = dismissState.dismissDirection
            if (direction != SwipeToDismissBoxValue.Settled) {
                val isRight = direction == SwipeToDismissBoxValue.StartToEnd
                val action = if (isRight) rightAction else leftAction
                val accent = if (action == DrawerSwipePrefs.Action.TRASH) MaterialTheme.colorScheme.error
                    else harnessAccent
                val icon = when (action) {
                    DrawerSwipePrefs.Action.PIN -> Icons.Outlined.PushPin
                    DrawerSwipePrefs.Action.ARCHIVE -> if (conv.archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive
                    DrawerSwipePrefs.Action.TRASH -> Icons.Default.Delete
                    DrawerSwipePrefs.Action.NONE -> Icons.Default.MoreVert
                }
                val label = when (action) {
                    DrawerSwipePrefs.Action.PIN -> if (isPinned) L.drawer.chatHistoryDrawer.unpin else L.drawer.chatHistoryDrawer.pin
                    DrawerSwipePrefs.Action.ARCHIVE -> if (conv.archived) L.drawer.chatHistoryDrawer.unarchive else L.drawer.chatHistoryDrawer.archive
                    DrawerSwipePrefs.Action.TRASH -> L.drawer.chatHistoryDrawer.moveToTrash
                    DrawerSwipePrefs.Action.NONE -> ""
                }
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(accent.copy(alpha = 0.16f))
                        .padding(horizontal = 18.dp),
                    horizontalArrangement = if (isRight) Arrangement.Start else Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(16.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = label,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = accent
                    )
                }
            }
        }
    ) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .historyRails(
                guides, startPadding, railColor,
                expanded = isSubagentsExpanded && subagents.isNotEmpty(),
                accent = if (isSelected) harnessAccent else null
            )
            .padding(
                start = startPadding,
                end = 0.dp,
                top = if (isSubagent) 1.dp else 2.dp,
                bottom = if (isSubagent) 1.dp else 2.dp
            )
            .clip(RoundedCornerShape(8.dp))
            .componentMaterial(ComponentStyles.SIDEBAR_ROW, RoundedCornerShape(8.dp), Color.Transparent)
            .then(
                when {
                    isActionSelected -> Modifier.background(windowColors.primary.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA))
                    isSelected -> Modifier.background(harnessAccent.copy(alpha = DrawerBackdrop.ACTIVE_TINT_ALPHA))
                    // while swiping, cover the hint behind the row so only the revealed edge shows it
                    dismissState.dismissDirection != SwipeToDismissBoxValue.Settled -> Modifier.background(MaterialTheme.colorScheme.surface)
                    // a running chat glows softly in its harness color
                    isActivelyRunning -> Modifier.background(
                        Brush.horizontalGradient(
                            listOf(harnessAccent.copy(alpha = 0.12f), harnessAccent.copy(alpha = 0.02f))
                        )
                    )
                    else -> Modifier
                }
            )
            .combinedClickable(
                enabled = !preview,
                onLongClickLabel = if (selectionMode) L.drawer.chatHistoryDrawer.toggleSelection
                else if (hasActions) L.common.options else null,
                onLongClick = when {
                    preview -> null
                    selectionMode -> onSelectToggle
                    hasActions -> {
                        {
                            haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
                            onEnterSelection()
                        }
                    }
                    else -> null
                },
                onClick = {
                    if (preview) return@combinedClickable
                    if (selectionMode) {
                        onSelectToggle()
                    } else {
                        Log.d("CHAT_OPEN_DEBUG", "📂 [Drawer Row] User clicked: id=${conv.id}, title='${conv.title}'")
                        onSelectConversation(conv.id)
                    }
                }
            )
            .padding(
                horizontal = if (isSubagent) 8.dp else 10.dp,
                vertical = if (isSubagent) 7.dp else 9.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (selectionMode) {
            // the harness mark stays: the check sits beside it
            SelectionCheck(checked = isActionSelected)
            Spacer(modifier = Modifier.width(8.dp))
        }
        if (isSubagent) {
            // One harness icon per worker: the tree rail already shows the nesting, so no branch arrow.
            Box(contentAlignment = Alignment.Center) {
                AgentMark(conv.agent, size = 15.dp)
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-2).dp)
                            .background(statusDotColor, CircleShape)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
        } else {
            Box(contentAlignment = Alignment.Center) {
                // each harness shows its own mark (instead of a generic chat bubble or a text badge)
                if (member != null) {
                    ai.antigem.ui.teams.MemberFace(member, 19.dp)
                } else if (isJarvis) {
                    Icon(Icons.Outlined.SmartToy, null, tint = MaterialTheme.colorScheme.tertiary.copy(alpha = if (isSelected) 1f else 0.85f), modifier = Modifier.size(19.dp))
                } else if (conv.isCloud) {
                    // an Antigravity cloud chat (Remote Agents) keeps its cloud leading mark
                    Icon(
                        imageVector = Icons.Filled.Cloud,
                        contentDescription = L.drawer.chatHistoryDrawer.cloudChat,
                        tint = windowColors.info.copy(alpha = if (isSelected) 1f else 0.85f),
                        modifier = Modifier.size(18.dp)
                    )
                } else {
                    AgentMark(conv.agent, size = 16.dp)
                }
                if (statusDotColor != null) {
                    Box(
                        modifier = Modifier
                            .size(7.dp)
                            .align(Alignment.TopEnd)
                            .offset(x = 2.dp, y = (-2).dp)
                            .background(statusDotColor, CircleShape)
                    )
                }
            }
            Spacer(modifier = Modifier.width(10.dp))
        }

        Row(
            modifier = Modifier.weight(1f),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        text = if (member != null) "${member.name} · $displayName" else displayName,
                        fontSize = if (isSubagent) 12.8.sp else 13.5.sp,
                        fontWeight = if (isSelected) FontWeight.Bold else if (isSubagent) FontWeight.Medium else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = if (isSubagent && isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface
                    )
                    if (pending.isNotEmpty() || (isActivelyRunning && activeInst == null)) {
                        Text(
                            text = if (pending.isNotEmpty()) L.drawer.chatHistoryDrawer.needsYou
                            else L.drawer.chatHistoryDrawer.runningChatsFilter,
                            color = if (pending.isNotEmpty()) windowColors.warning else windowColors.success,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (subagents.isNotEmpty()) {
                        val workers = L.settings.companionSheet.workers
                        val running = L.drawer.chatHistoryDrawer.runningChatsFilter
                        val waiting = L.drawer.chatHistoryDrawer.needsYou
                        val toggle = if (isSubagentsExpanded) L.drawer.chatHistoryDrawer.collapseSubagents
                            else L.drawer.chatHistoryDrawer.expandSubagents
                        val summary = buildList {
                            add("$workers ${workerCounts.total}")
                            if (workerCounts.active > 0) add("$running ${workerCounts.active}")
                            if (workerCounts.waiting > 0) add("$waiting ${workerCounts.waiting}")
                        }.joinToString(", ")
                        Row(
                            Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .background(harnessAccent.copy(alpha = 0.10f))
                                .clickable(role = Role.Button, onClickLabel = toggle) { onToggleSubagents?.invoke() }
                                .clearAndSetSemantics {
                                    contentDescription = summary
                                    stateDescription = if (isSubagentsExpanded) L.components.a11y.expanded
                                        else L.components.a11y.collapsed
                                }
                                .a11yMinTouchTarget(LocalTalkBackOn.current)
                                .padding(horizontal = 5.dp, vertical = 3.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.CallSplit, null, Modifier.size(13.dp), tint = harnessAccent)
                            Text(
                                text = buildAnnotatedString {
                                    append(workerCounts.total.toString())
                                    if (workerCounts.active > 0) withStyle(SpanStyle(color = windowColors.success)) {
                                        append("  ● ${workerCounts.active}")
                                    }
                                    if (workerCounts.waiting > 0) withStyle(SpanStyle(color = windowColors.warning)) {
                                        append("  ◷ ${workerCounts.waiting}")
                                    }
                                },
                                modifier = Modifier.weight(1f, fill = false),
                                fontSize = 11.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = harnessAccent
                            )
                            Icon(
                                if (isSubagentsExpanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                                null, Modifier.size(18.dp), tint = harnessAccent
                            )
                        }
                    }
                }
                if (isCloudChat) {
                    Spacer(modifier = Modifier.width(5.dp))
                    Icon(
                        imageVector = Icons.Filled.Cloud,
                        contentDescription = L.chat.remoteTarget.cloud,
                        tint = Color(0xFF38BDF8).copy(alpha = 0.9f),
                        modifier = Modifier.size(14.5.dp)
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (isPinned) {
                    Icon(
                        imageVector = Icons.Outlined.PushPin,
                        contentDescription = L.drawer.chatHistoryDrawer.pinned,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                        modifier = Modifier.size(12.dp)
                    )
                }
                PendingBadge(pending)
                if (hasPendingBelow && workerCounts.waiting == 0 && pending.isEmpty()) {
                    // a collapsed child waits: the dot says so, the exact badge lives on that chat
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(windowColors.warning.copy(alpha = 0.7f), CircleShape)
                    )
                }
                val timeStr = formatRelativeTime(conv.updatedAt)
                if (timeStr.isNotBlank()) {
                    Text(
                        text = timeStr,
                        fontSize = if (isSubagent) 10.5.sp else 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                    )
                }
            }
        }

        Spacer(modifier = Modifier.width(4.dp))

        if (activeInst != null) {
            Surface(
                shape = RoundedCornerShape(4.dp),
                color = windowColors.success.copy(alpha = 0.15f),
                border = BorderStroke(1.dp, windowColors.success.copy(alpha = 0.5f)),
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable {
                        if (!preview) onTerminateInstance(activeInst, conv.title)
                    }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .background(windowColors.success, CircleShape)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = L.drawer.chatHistoryDrawer.running,
                        fontSize = 9.sp,
                        fontWeight = FontWeight.Bold,
                        color = windowColors.success
                    )
                }
            }
            Spacer(modifier = Modifier.width(6.dp))
        }
        if (hasActions && !selectionMode) {
            Box(
                modifier = Modifier
                    .a11yMinTouchTarget(LocalTalkBackOn.current)
                    .size(26.dp)
                    .clip(CircleShape)
                    .clickable(enabled = !preview) { if (!preview) showActions = true },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.MoreVert,
                    contentDescription = L.common.options,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
    } // end of the swipe box

    // kept by the row (not the sheet): a share or export started from the sheet goes on after the sheet closes
    val scope = rememberCoroutineScope()

    if (showRename && claudeActions != null) {
        RenameChatDialog(conv, claudeActions, onDismiss = { showRename = false })
    }

    if (showActions) {
        ChatActionsSheet(
            title = displayName,
            groups = chatActionGroups(
                conv = conv,
                scope = scope,
                isPinned = isPinned,
                onTogglePin = onTogglePin,
                claudeActions = claudeActions,
                onForkConversation = onForkConversation,
                onRequestDelete = onRequestDelete,
                onRename = { showRename = true },
                onClose = { showActions = false }
            ),
            onDismiss = { showActions = false }
        )
    }
}

/** A chat has a menu (sidebar long press, chat header ⋮) unless it is a read-only chat of another agent than Claude Code. */
internal fun conversationHasActions(conv: Conversation): Boolean =
    !conv.readOnly || conv.agent == ai.antigem.domain.model.AgentKind.CLAUDE

/** Renames [conv] (every agent goes through [claudeActions]; AGY renames go to the daemon annotations). */
@Composable
internal fun RenameChatDialog(conv: Conversation, claudeActions: ClaudeDrawerActions, onDismiss: () -> Unit) {
    var newTitle by remember { mutableStateOf(conv.title) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.drawer.chatHistoryDrawer.renameChat, fontWeight = FontWeight.Bold) },
        text = {
            OutlinedTextField(value = newTitle, onValueChange = { newTitle = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(onClick = {
                claudeActions.rename(conv.id, newTitle)
                onDismiss()
            }, enabled = newTitle.isNotBlank()) { Text(L.common.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

/**
 * A chat's actions in groups (organize · share and export · more · delete), for the sidebar's long-press sheet and the
 * chat header's ⋮ menu. Each one calls [onClose] first. [scope] must outlive the menu: share and export run on it.
 * [onTogglePin] null (sub-agent chats) hides Pin.
 */
@Composable
internal fun chatActionGroups(
    conv: Conversation,
    scope: kotlinx.coroutines.CoroutineScope,
    isPinned: Boolean,
    onTogglePin: (() -> Unit)?,
    claudeActions: ClaudeDrawerActions?,
    onForkConversation: (String) -> Unit,
    onRequestDelete: (Conversation) -> Unit,
    onRename: () -> Unit,
    onClose: () -> Unit
): List<List<ChatAction>> {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val snackbarHostState = ai.antigem.ui.components.LocalSnackbarHostState.current
    val isClaudeConv = conv.agent == ai.antigem.domain.model.AgentKind.CLAUDE
    // Claude Code and OpenCode chats: renamed, exported and shared through claudeActions (routed by agent)
    val isAgentConv = conv.agent != ai.antigem.domain.model.AgentKind.AGY
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    fun action(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, tint: Color = muted, danger: Boolean = false, run: () -> Unit) =
        ChatAction(icon, label, tint, danger) {
            onClose()
            run()
        }
    // organize · share and export · more · delete
    val organize = buildList {
        if (onTogglePin != null) add(action(Icons.Outlined.PushPin, if (isPinned) L.drawer.chatHistoryDrawer.unpin else L.drawer.chatHistoryDrawer.pinToTop) {
            onTogglePin()
            AppToastHelper.showToast(if (isPinned) L.drawer.chatHistoryDrawer.chatUnpinned else L.drawer.chatHistoryDrawer.chatPinned, ChatToastType.SUCCESS)
        })
        // every agent: AGY renames go to the daemon annotations
        if (claudeActions != null) add(action(Icons.Outlined.Edit, L.common.rename, run = onRename))
        if (claudeActions != null && !conv.readOnly) add(action(
            if (conv.archived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
            if (conv.archived) L.drawer.chatHistoryDrawer.unarchive else L.drawer.chatHistoryDrawer.archive
        ) {
            claudeActions.archive(conv.id, !conv.archived)
            AppToastHelper.showToast(if (conv.archived) L.drawer.chatHistoryDrawer.chatUnarchived else L.drawer.chatHistoryDrawer.chatArchived, ChatToastType.SUCCESS)
        })
    }
    val share = buildList {
        add(action(Icons.Outlined.Share, L.common.share, windowColors.primary) {
            AppToastHelper.showToast(L.drawer.chatHistoryDrawer.preparingAntigemShare, ChatToastType.INFO)
            scope.launch(Dispatchers.IO) {
                ConversationShareHelper.shareConversation(
                    context = context,
                    conversationId = conv.id,
                    title = conv.title,
                    loadAgentMessages = claudeActions?.takeIf { isAgentConv }?.let { a -> suspend { a.loadMessages(conv.id) } },
                    snackbarHostState = snackbarHostState
                )
            }
        })
        add(action(Icons.Outlined.Description, L.drawer.chatHistoryDrawer.exportMarkdownMd, windowColors.info) {
            AppToastHelper.showToast(L.drawer.chatHistoryDrawer.exportingMarkdown, ChatToastType.INFO)
            scope.launch(Dispatchers.IO) {
                ConversationExportHelper.exportConversation(
                    context = context,
                    conversationId = conv.id,
                    title = conv.title,
                    loadAgentMessages = claudeActions?.takeIf { isAgentConv }?.let { a -> suspend { a.loadMessages(conv.id) } },
                    format = ConversationExportHelper.ExportFormat.MARKDOWN,
                    snackbarHostState = snackbarHostState
                )
            }
        })
        add(action(Icons.Outlined.Code, L.drawer.chatHistoryDrawer.exportStandaloneHtml, windowColors.success) {
            AppToastHelper.showToast(L.drawer.chatHistoryDrawer.exportingHtml, ChatToastType.INFO)
            scope.launch(Dispatchers.IO) {
                ConversationExportHelper.exportConversation(
                    context = context,
                    conversationId = conv.id,
                    title = conv.title,
                    loadAgentMessages = claudeActions?.takeIf { isAgentConv }?.let { a -> suspend { a.loadMessages(conv.id) } },
                    format = ConversationExportHelper.ExportFormat.HTML,
                    snackbarHostState = snackbarHostState
                )
            }
        })
        // an icon on the home screen that opens this chat (Settings → Home screen has widgets too)
        if (!conv.readOnly && conv.parentConversationId == null) add(action(Icons.Outlined.AppShortcut, L.common.addToHomeScreen) {
            ai.antigem.data.homescreen.HomeShortcuts.pinChat(context, conv.id, conv.agent, conv.title)
        })
    }
    val more = buildList {
        if (!conv.readOnly) add(action(Icons.AutoMirrored.Filled.CallSplit, L.drawer.chatHistoryDrawer.forkConversation, windowColors.primary) {
            onForkConversation(conv.id)
        })
        if (isClaudeConv && claudeActions != null && !conv.readOnly) add(action(Icons.Outlined.Refresh, L.drawer.chatHistoryDrawer.restartChat) {
            claudeActions.restart(conv.id) { msg ->
                scope.launch { android.widget.Toast.makeText(context, msg, android.widget.Toast.LENGTH_LONG).show() }
            }
        })
        add(action(Icons.Outlined.ContentCopy, L.drawer.chatHistoryDrawer.copyConversationId) {
            if (SafeClipboard.copy(context, "Conversation ID", conv.id)) AppToastHelper.showToast(L.drawer.chatHistoryDrawer.conversationIdCopied, ChatToastType.SUCCESS)
        })
    }
    // a running subagent is still being written: the bridge refuses to delete it
    val delete = buildList {
        if (!conv.readOnly || !conv.isRunning) add(action(Icons.Default.Delete, L.drawer.chatHistoryDrawer.deleteConversation2, MaterialTheme.colorScheme.error, danger = true) {
            onRequestDelete(conv)
        })
    }
    return listOf(organize, share, more, delete).filter { it.isNotEmpty() }
}

/** Asks before deleting [targetConv] (sidebar long press and the chat header's ⋮ menu); a yes unpins it, then [onDelete]. */
@Composable
internal fun DeleteChatDialog(targetConv: Conversation, onDismiss: () -> Unit, onDelete: (String) -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Box(
                modifier = Modifier
                    .size(44.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(24.dp)
                )
            }
        },
        title = {
            Text(
                text = L.drawer.chatHistoryDrawer.deleteConversation,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        },
        text = {
            Text(
                text = L.drawer.chatHistoryDrawer.areYouSureYouWantTo(targetConv.title.ifBlank { L.drawer.chatHistoryDrawer.thisConversation }),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                lineHeight = 20.sp
            )
        },
        confirmButton = {
            Button(
                onClick = {
                    val id = targetConv.id
                    onDismiss()
                    ai.antigem.data.preferences.PinnedChats.setPinned(id, false)
                    onDelete(id)
                },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                ),
                shape = RoundedCornerShape(10.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(L.common.delete, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                shape = RoundedCornerShape(10.dp)
            ) {
                Text(L.common.cancel, fontSize = 13.5.sp)
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = RoundedCornerShape(18.dp)
    )
}

/** One action in a chat's long-press sheet or the chat header's ⋮ menu. */
internal class ChatAction(
    val icon: androidx.compose.ui.graphics.vector.ImageVector,
    val label: String,
    val tint: Color,
    val danger: Boolean,
    val onClick: () -> Unit
)

/** A chat's actions (long press on it in the sidebar): its title, then the [groups] as separate cards. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatActionsSheet(title: String, groups: List<List<ChatAction>>, onDismiss: () -> Unit) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack(),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, bottom = 20.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(start = 4.dp, end = 4.dp, bottom = 12.dp)
                    .semantics { heading() }
            )
            groups.forEachIndexed { groupIndex, group ->
                if (groupIndex > 0) Spacer(modifier = Modifier.height(10.dp))
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column {
                        group.forEachIndexed { i, a ->
                            if (i > 0) HorizontalDivider(
                                modifier = Modifier.padding(start = 47.dp),
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
                            )
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = a.onClick)
                                    .padding(horizontal = 14.dp, vertical = 13.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(a.icon, contentDescription = null, tint = a.tint, modifier = Modifier.size(19.dp))
                                Spacer(modifier = Modifier.width(14.dp))
                                Text(
                                    text = a.label,
                                    fontSize = 14.sp,
                                    color = if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The chat header's ⋮ menu (Settings → Appearance → Chat Header Icons → Chat menu): the same actions as a long press on
 * the chat in the sidebar, as a dropdown under the button (place it inside the button's Box). [conv] null (a new chat
 * with no message yet) shows nothing. Keep it composed while the button is shown: its rename and delete dialogs stay up
 * after the dropdown closes, and share / export run on its scope.
 */
@Composable
fun ChatHeaderActionsMenu(
    conv: Conversation?,
    expanded: Boolean,
    onDismiss: () -> Unit,
    claudeActions: ClaudeDrawerActions?,
    onForkConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit
) {
    val scope = rememberCoroutineScope()
    val pinnedIds by ai.antigem.data.preferences.PinnedChats.ids.collectAsState()
    var renameTarget by remember { mutableStateOf<Conversation?>(null) }
    var deleteTarget by remember { mutableStateOf<Conversation?>(null) }
    renameTarget?.let { target ->
        if (claudeActions != null) RenameChatDialog(target, claudeActions, onDismiss = { renameTarget = null })
    }
    deleteTarget?.let { target ->
        DeleteChatDialog(target, onDismiss = { deleteTarget = null }, onDelete = onDeleteConversation)
    }
    if (conv == null) return
    // like the sidebar: only top-level chats can be pinned
    val topLevel = conv.parentConversationId == null || conv.parentConversationId == conv.id
    val isPinned = topLevel && conv.id in pinnedIds
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(12.dp),
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = Modifier.widthIn(min = 220.dp, max = 300.dp)
    ) {
        val groups = chatActionGroups(
            conv = conv,
            scope = scope,
            isPinned = isPinned,
            onTogglePin = if (topLevel) {
                { ai.antigem.data.preferences.PinnedChats.setPinned(conv.id, !isPinned) }
            } else null,
            claudeActions = claudeActions,
            onForkConversation = onForkConversation,
            onRequestDelete = { deleteTarget = it },
            onRename = { renameTarget = conv },
            onClose = onDismiss
        )
        val title = (if (topLevel) null else conv.subagentRole?.takeIf { it.isNotBlank() }) ?: conv.title
        if (title.isNotBlank()) {
            Text(
                text = title,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .semantics { heading() }
            )
        }
        groups.forEachIndexed { groupIndex, group ->
            if (groupIndex > 0 || title.isNotBlank()) HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )
            group.forEach { a ->
                DropdownMenuItem(
                    text = {
                        Text(
                            a.label,
                            fontSize = 13.5.sp,
                            color = if (a.danger) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                        )
                    },
                    leadingIcon = { Icon(a.icon, contentDescription = null, tint = a.tint, modifier = Modifier.size(18.dp)) },
                    onClick = a.onClick
                )
            }
        }
        // Teams: hand this chat to a member
        ai.antigem.ui.teams.TeamChatMenuItems(conv = conv, onClose = onDismiss)
    }
}

@Composable
fun SearchChatsDialog(
    conversations: List<Conversation>,
    currentConversationId: String?,
    onSelectConversation: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    var query by remember { mutableStateOf("") }
    var selectedTimeFilter by remember { mutableStateOf("All") }
    var selectedWorkspaceFilter by remember { mutableStateOf("All") }

    val workspaces = remember(conversations) {
        val list = mutableListOf("All")
        conversations.forEach { conv ->
            if (conv.workspaceUri.isNotBlank()) {
                val name = ai.antigem.data.remote.HostFileUri.name(conv.workspaceUri).ifBlank { L.common.workspace }
                if (!list.contains(name)) list.add(name)
            }
        }
        list
    }

    val results = remember(conversations, query, selectedTimeFilter, selectedWorkspaceFilter) {
        val now = System.currentTimeMillis()
        conversations.filter { conv ->
            val matchesTime = when (selectedTimeFilter) {
                "Today" -> (now - conv.updatedAt) < 24 * 3600_000L
                "Past 7d" -> (now - conv.updatedAt) < 7 * 24 * 3600_000L
                "Past 30d" -> (now - conv.updatedAt) < 30L * 24 * 3600_000L
                else -> true
            }

            val matchesWorkspace = when (selectedWorkspaceFilter) {
                "All" -> true
                else -> {
                    val name = ai.antigem.data.remote.HostFileUri.name(conv.workspaceUri).ifBlank { L.common.workspace }
                    name.equals(selectedWorkspaceFilter, ignoreCase = true)
                }
            }

            val matchesQuery = if (query.isBlank()) true else {
                conv.title.contains(query, ignoreCase = true) ||
                        (conv.subagentRole?.contains(query, ignoreCase = true) == true) ||
                        (conv.summary?.contains(query, ignoreCase = true) == true) ||
                        conv.modelId.contains(query, ignoreCase = true)
            }

            matchesTime && matchesWorkspace && matchesQuery
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth(0.92f)
                .fillMaxHeight(0.82f),
            shape = RoundedCornerShape(20.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 12.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp)
            ) {
                // Header
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(34.dp)
                                .clip(RoundedCornerShape(8.dp))
                                .background(windowColors.primary.copy(alpha = 0.15f)),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = windowColors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        Column {
                            Text(
                                text = L.drawer.chatHistoryDrawer.searchConversations,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = L.drawer.chatHistoryDrawer.conversationscountTotalChatsIndexed(conversations.size),
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                            )
                        }
                    }

                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = L.common.close,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(modifier = Modifier.height(14.dp))

                // Search input bar
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(
                        1.5.dp,
                        if (query.isNotBlank()) windowColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(
                            alpha = 0.3f
                        )
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = if (query.isNotBlank()) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant.copy(
                                alpha = 0.6f
                            ),
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        BasicTextField(
                            value = query,
                            onValueChange = { query = it },
                            singleLine = true,
                            textStyle = TextStyle(
                                color = MaterialTheme.colorScheme.onSurface,
                                fontSize = 14.sp,
                                lineHeight = 20.sp
                            ),
                            cursorBrush = SolidColor(windowColors.primary),
                            modifier = Modifier.weight(1f),
                            decorationBox = { innerTextField ->
                                if (query.isEmpty()) {
                                    Text(
                                        text = L.drawer.chatHistoryDrawer.searchByTitleTopicOrModel,
                                        fontSize = 13.5.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                                    )
                                }
                                innerTextField()
                            }
                        )
                        if (query.isNotEmpty()) {
                            IconButton(
                                onClick = { query = "" },
                                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(24.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Close,
                                    contentDescription = L.common.clear,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.size(15.dp)
                                )
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Filter chips (Time & Workspace)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // Time filters
                    listOf("All", "Today", "Past 7d", "Past 30d").forEach { timeLabel ->
                        val isSelected = selectedTimeFilter == timeLabel
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = if (isSelected) windowColors.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(
                                alpha = 0.35f
                            ),
                            border = BorderStroke(
                                1.dp,
                                if (isSelected) windowColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(
                                    alpha = 0.2f
                                )
                            ),
                            modifier = Modifier
                                .clip(RoundedCornerShape(8.dp))
                                .selectable(selected = isSelected, role = Role.RadioButton) { selectedTimeFilter = timeLabel }
                        ) {
                            Text(
                                // the filter keys stay English (compared above); only the shown label is translated
                                text = when (timeLabel) {
                                    "Today" -> L.drawer.chatHistoryDrawer.today
                                    "Past 7d" -> L.drawer.chatHistoryDrawer.past7d
                                    "Past 30d" -> L.drawer.chatHistoryDrawer.past30d
                                    else -> L.drawer.chatHistoryDrawer.all
                                },
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(
                                    alpha = 0.8f
                                ),
                                modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp)
                            )
                        }
                    }

                    if (workspaces.size > 1) {
                        Spacer(modifier = Modifier.width(4.dp))
                        Box(
                            modifier = Modifier.size(width = 1.dp, height = 16.dp)
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
                        )
                        Spacer(modifier = Modifier.width(4.dp))

                        workspaces.forEach { wsName ->
                            val isSelected = selectedWorkspaceFilter == wsName
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (isSelected) windowColors.primary.copy(alpha = 0.15f) else MaterialTheme.colorScheme.surfaceVariant.copy(
                                    alpha = 0.35f
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) windowColors.primary else MaterialTheme.colorScheme.outlineVariant.copy(
                                        alpha = 0.2f
                                    )
                                ),
                                modifier = Modifier
                                    .clip(RoundedCornerShape(8.dp))
                                    .selectable(selected = isSelected, role = Role.RadioButton) { selectedWorkspaceFilter = wsName }
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (wsName != "All") {
                                        Icon(
                                            imageVector = Icons.Default.Folder,
                                            contentDescription = null,
                                            tint = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(
                                                alpha = 0.6f
                                            ),
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                    Text(
                                        text = if (wsName == "All") L.drawer.chatHistoryDrawer.all else wsName,
                                        fontSize = 11.5.sp,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                        color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(
                                            alpha = 0.8f
                                        )
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))

                // Results count
                Text(
                    text = "${results.size} match${if (results.size != 1) "es" else ""}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                )

                Spacer(modifier = Modifier.height(6.dp))

                // Results list
                if (results.isEmpty()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center
                    ) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Search,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f),
                                modifier = Modifier.size(40.dp)
                            )
                            Text(
                                text = L.drawer.chatHistoryDrawer.noConversationsFound,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (query.isNotBlank()) L.drawer.chatHistoryDrawer.noChatsMatchQueryTryDifferent(query) else L.drawer.chatHistoryDrawer.noChatsInThisCategory,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                                textAlign = androidx.compose.ui.text.style.TextAlign.Center
                            )
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        items(results, key = { it.id }) { conv ->
                            val isSelected = conv.id == currentConversationId
                            Surface(
                                shape = RoundedCornerShape(10.dp),
                                color = if (isSelected) windowColors.primary.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surfaceVariant.copy(
                                    alpha = 0.35f
                                ),
                                border = BorderStroke(
                                    1.dp,
                                    if (isSelected) windowColors.primary.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant.copy(
                                        alpha = 0.15f
                                    )
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(10.dp))
                                    .clickable {
                                        Log.d(
                                            "CHAT_OPEN_DEBUG",
                                            "📂 [Drawer Dialog] User clicked: id=${conv.id}, title='${conv.title}'"
                                        )
                                        onSelectConversation(conv.id)
                                        onDismiss()
                                    }
                            ) {
                                Column(modifier = Modifier.padding(12.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = conv.title,
                                            fontSize = 13.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (isSelected) windowColors.primary else MaterialTheme.colorScheme.onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        val rel = formatRelativeTime(conv.updatedAt)
                                        if (rel.isNotBlank()) {
                                            Text(
                                                text = rel,
                                                fontSize = 11.sp,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                            )
                                        }
                                    }

                                    if (!conv.summary.isNullOrBlank()) {
                                        Spacer(modifier = Modifier.height(4.dp))
                                        Text(
                                            text = conv.summary,
                                            fontSize = 11.5.sp,
                                            lineHeight = 15.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }

                                    Spacer(modifier = Modifier.height(6.dp))

                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        if (conv.workspaceUri.isNotBlank()) {
                                            val name = ai.antigem.data.remote.HostFileUri.name(conv.workspaceUri).ifBlank { L.common.workspace }
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                            ) {
                                                Row(
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                                    verticalAlignment = Alignment.CenterVertically,
                                                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                                                ) {
                                                    Icon(
                                                        imageVector = Icons.Default.Folder,
                                                        contentDescription = null,
                                                        modifier = Modifier.size(11.dp),
                                                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                                                    )
                                                    Text(
                                                        text = name,
                                                        fontSize = 10.5.sp,
                                                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                                                    )
                                                }
                                            }
                                        }

                                        if (conv.modelId.isNotBlank()) {
                                            Surface(
                                                shape = RoundedCornerShape(4.dp),
                                                color = windowColors.primary.copy(alpha = 0.1f)
                                            ) {
                                                Text(
                                                    text = conv.modelId.substringAfterLast('/'),
                                                    fontSize = 10.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = windowColors.primary,
                                                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                                )
                                            }
                                        }

                                        if (conv.stepCount > 0) {
                                            Text(
                                                text = "${conv.stepCount} turns",
                                                fontSize = 10.5.sp,
                                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Claude-specific chat actions for the sidebar (Claude chats are loaded and renamed through the bridge). */
class ClaudeDrawerActions(
    val loadMessages: suspend (String) -> List<ai.antigem.domain.model.ChatMessage>,
    val rename: (String, String) -> Unit,
    /** Stops the chat's process (when idle) so its next message starts one with the current provider settings; the callback gets a message. */
    val restart: (String, (String) -> Unit) -> Unit,
    /** Archives (true) or unarchives (false) a chat of any agent. */
    val archive: (String, Boolean) -> Unit = { _, _ -> }
)


/**
 * The Jarvis tab's "New Jarvis chat" button. The chat opens like any new chat (pick the agent above the empty chat, the
 * model in the input bar); it only adds Jarvis' tools, guide and command strip.
 */
@Composable
private fun JarvisNewChatRow(
    @Suppress("UNUSED_PARAMETER") agents: List<ai.antigem.domain.model.AgentKind>,
    onNew: (ai.antigem.domain.model.AgentKind?) -> Unit
) {
    val accent = MaterialTheme.colorScheme.tertiary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(accent.copy(alpha = 0.09f))
            .border(1.dp, accent.copy(alpha = 0.35f), RoundedCornerShape(14.dp))
            .clickable { onNew(null) }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(Icons.Outlined.SmartToy, null, tint = accent, modifier = Modifier.size(26.dp))
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(L.drawer.chatHistoryDrawer.newJarvisChat, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
            Text(
                L.drawer.chatHistoryDrawer.anyAgentAndModelGiveIt,
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), maxLines = 2
            )
        }
        Icon(Icons.Filled.Add, contentDescription = L.drawer.chatHistoryDrawer.newJarvisChat, tint = accent)
    }
}

/** Teams in the drawer: group chats (expand for their rounds) and members (expand for their chats), in the drawer's chat-row language. */
@Composable
private fun TeamsDrawerTree(
    onSelectConversation: (String) -> Unit,
    onNewChatWithMember: ((ai.antigem.data.teams.Member) -> Unit)?,
    onCloseDrawer: () -> Unit,
    onAddMember: (() -> Unit)? = null
) {
    val preview = LocalStudioHistory.current
    val expansion = if (!preview) DrawerTreeExpansion else remember {
        DrawerExpansion().apply { members = DrawerTreeExpansion.members }
    }
    val version by ai.antigem.data.teams.TeamCore.version.collectAsState()
    val members by ai.antigem.data.teams.TeamCore.members.collectAsState()
    val chats = remember(version) { ai.antigem.data.teams.TeamCore.chats() }
    var newGroup by remember { mutableStateOf(false) }
    var renamingChat by remember { mutableStateOf<ai.antigem.data.teams.TeamChat?>(null) }
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).animateContentSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                .clip(RoundedCornerShape(8.dp)).clickable(enabled = !preview) { if (!preview) newGroup = true }
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(8.dp))
            Text(L.teams.screen.newGroupChat, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
        }
        chats.forEach { ch ->
            val unread = remember(ch, version) { ai.antigem.data.teams.TeamCore.unread(ch) }
            TeamsTreeRow(
                faces = {
                    // fixed-width face stack (up to 3 + a "+N" pill), so every group title starts at the same X
                    ai.antigem.ui.teams.TeamsFaceStack(
                        ch.memberIds.mapNotNull { ai.antigem.data.teams.TeamCore.member(it) },
                        size = 19.dp
                    )
                },
                title = ch.title.ifBlank { L.drawer.chatHistoryDrawer.untitledGroup },
                open = false,
                expandable = false,
                onClick = { if (!preview) { ai.antigem.ui.teams.TeamsNav.openChat(ch.id); onCloseDrawer() } },
                onLongClick = if (preview) null else ({ renamingChat = ch }),
                trailing = {
                    if (unread > 0) Text("$unread", fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary)
                }
            )
        }
        if (members.isNotEmpty() || onAddMember != null) {
            Text(L.teams.team.members, fontSize = 11.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 16.dp, top = 12.dp, bottom = 4.dp))
            if (onAddMember != null) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp)
                        .clip(RoundedCornerShape(8.dp)).clickable { onAddMember?.invoke() }
                        .padding(horizontal = 10.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Add, contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(L.teams.memberEditor.newMember, fontSize = 12.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary)
                }
            }
            members.forEach { m ->
                val open = m.id in expansion.members
                // no count pill to fill while closed, so the topics load only when the member is open
                val topics = remember(m.id, open, version) {
                    if (!open) emptyList()
                    else ai.antigem.data.teams.TeamCore.dmTopics(m.id).sortedByDescending { maxOf(it.lastTurnAt, it.createdAt) }
                }
                TeamsTreeRow(
                    faces = { ai.antigem.ui.teams.MemberFace(m, 19.dp) },
                    title = m.name,
                    subtitle = m.role,
                    titleColor = m.accentColor(),
                    open = open,
                    onClick = { expansion.members = if (open) expansion.members - m.id else expansion.members + m.id },                    // the member's page (profile, models, growth) stays one long press away
                    onLongClick = if (preview) null else ({ ai.antigem.ui.teams.TeamsNav.open(m.id); onCloseDrawer() })
                )
                TeamsTreeChildren(open) {
                    if (onNewChatWithMember != null) {
                        TeamsChildRow(onClick = { onNewChatWithMember?.invoke(m) }) {
                            Icon(Icons.Filled.Add, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(13.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(L.teams.screen.newChat, fontSize = 11.5.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                    topics.forEach { s ->
                        TeamsChildRow(onClick = { onSelectConversation(s.nativeChatId) }) {
                            TeamsChildArrow()
                            Text(ai.antigem.ui.teams.topicTitle(s), fontSize = 11.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            Text(ai.antigem.ui.teams.relativeTime(maxOf(s.lastTurnAt, s.createdAt)),
                                fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
    if (newGroup) ai.antigem.ui.teams.GroupDialog(onDismiss = { newGroup = false },
        onCreated = { newGroup = false; onCloseDrawer(); ai.antigem.ui.teams.TeamsNav.openChat(it) })
    renamingChat?.let { chat ->
        RenameTeamChatDialog(
            initial = chat.title,
            onDismiss = { renamingChat = null },
            onSave = { name ->
                ai.antigem.data.teams.TeamCore.renameChat(chat.id, name)
                renamingChat = null
            }
        )
    }
}

/** One row of the Teams tree: faces, title, an optional line and trailing text, then a chevron; the row toggles its children. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TeamsTreeRow(
    faces: @Composable () -> Unit,
    title: String,
    subtitle: String = "",
    open: Boolean,
    expandable: Boolean = true,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    titleColor: Color? = null,
    trailing: @Composable () -> Unit = {}
) {
    val windowColors = LocalWindowColors.current
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 1.dp)
            .clip(RoundedCornerShape(8.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) { faces() }
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = titleColor ?: Color.Unspecified)
            if (subtitle.isNotBlank()) Text(subtitle, fontSize = 10.5.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing()
        if (expandable) {
            Spacer(Modifier.width(4.dp))
            val rotation by animateFloatAsState(if (open) 180f else 0f, label = "teamsChevron")
            Icon(Icons.Default.KeyboardArrowDown,
                contentDescription = null,
                tint = if (open) windowColors.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(15.dp).rotate(rotation))
        }
    }
}

/** The children of a Teams tree row, expanding and collapsing with the same motion as the rest of the drawer. */
@Composable
private fun TeamsTreeChildren(open: Boolean, content: @Composable () -> Unit) {
    AnimatedVisibility(visible = open, enter = expandVertically() + fadeIn(), exit = shrinkVertically() + fadeOut()) {
        Column { content() }
    }
}

/** The small 90 degree arrow that marks a child line in the Teams tree. */
@Composable
private fun TeamsChildArrow() {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
    Canvas(Modifier.size(13.dp)) {
        val stroke = 1.dp.toPx()
        val stemX = 2.dp.toPx()
        val midY = size.height * 0.45f
        val tipX = size.width - 1.dp.toPx()
        val head = 3.dp.toPx()
        drawLine(tint, Offset(stemX, 0f), Offset(stemX, midY), stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(stemX, midY), Offset(tipX, midY), stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(tipX - head, midY - head), Offset(tipX, midY), stroke, cap = StrokeCap.Round)
        drawLine(tint, Offset(tipX - head, midY + head), Offset(tipX, midY), stroke, cap = StrokeCap.Round)
    }
    Spacer(Modifier.width(6.dp))
}

/**
 * The Teams chip's mark: three interlocking rings (a trio of members), drawn on the same normalized
 * canvas style as the harness marks instead of a flat Material people icon.
 */
@Composable
private fun TeamsMark(size: Dp = 17.dp, color: Color) {
    Canvas(Modifier.size(size)) {
        val u = this.size.minDimension
        val ring = u * 0.235f
        val stroke = u * 0.085f
        val centers = listOf(
            Offset(u * 0.5f, u * 0.285f),
            Offset(u * 0.285f, u * 0.7f),
            Offset(u * 0.715f, u * 0.7f)
        )
        centers.forEachIndexed { i, c ->
            drawCircle(
                color.copy(alpha = if (i == 0) 0.95f else 0.62f),
                radius = ring,
                center = c,
                style = androidx.compose.ui.graphics.drawscope.Stroke(width = stroke)
            )
        }
    }
}

/** An indented child line under a Teams tree row (a session, a member chat); long press for its own action. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TeamsChildRow(onClick: () -> Unit, onLongClick: (() -> Unit)? = null, content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(start = 26.dp, end = 4.dp)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(horizontal = 8.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** Rename a team chat: the drawer's history row long press (the name shows on its group row). */
@Composable
private fun RenameTeamChatDialog(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.common.rename) },
        text = {
            OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                label = { Text(L.drawer.chatHistoryDrawer.chatName) }, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(enabled = name.isNotBlank(), onClick = { onSave(name) }) { Text(L.common.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

/** The show/hide eye of one filter row in [FilterTabsDialog]: off hides the chip from the filter row. */
@Composable
private fun VisibilitySwitch(shown: Boolean, onShownChange: (Boolean) -> Unit) {
    IconButton(onClick = { onShownChange(!shown) }, modifier = Modifier.size(30.dp)) {
        Icon(
            if (shown) Icons.Outlined.Visibility else Icons.Outlined.VisibilityOff,
            contentDescription = if (shown) L.common.hide else L.common.show,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = if (shown) 0.75f else 0.4f),
            modifier = Modifier.size(18.dp)
        )
    }
}

/** [available] filter keys in the saved order; a key added since the order was saved keeps its default place at the end. */
private fun orderedFilterKeys(available: List<String>, saved: List<String>): List<String> {
    if (saved.isEmpty()) return available
    val rank = saved.withIndex().associate { (index, key) -> key to index }
    return available.sortedWith(compareBy({ rank[it] ?: Int.MAX_VALUE }, { available.indexOf(it) }))
}

/** The filter row's editor: show or hide a chip, rename it, move it with the arrows, icons only, and wrap to more lines. */
@Composable
private fun FilterTabsDialog(
    pills: List<Pair<String, String>>,
    order: List<String>,
    wrap: Boolean,
    labels: Map<String, String>,
    iconsOnly: Boolean,
    hidden: Set<String>,
    onOrderChange: (List<String>) -> Unit,
    onWrapChange: (Boolean) -> Unit,
    onSetLabel: (String, String?) -> Unit,
    onSetIconsOnly: (Boolean) -> Unit,
    onSetHidden: (String, Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val keys = orderedFilterKeys(pills.map { it.first }, order)
    var editingKey by remember { mutableStateOf<String?>(null) }
    var editingText by remember { mutableStateOf("") }
    fun move(from: Int, to: Int) {
        if (to !in keys.indices) return
        val next = keys.toMutableList()
        next.add(to, next.removeAt(from))
        onOrderChange(next)
    }

    @Composable
    fun RenameRow(key: String, defaultLabel: String, trailing: @Composable () -> Unit = {}) {
        Row(Modifier.fillMaxWidth().padding(vertical = 1.dp), verticalAlignment = Alignment.CenterVertically) {
            if (editingKey == key) {
                BasicTextField(
                    value = editingText,
                    onValueChange = { editingText = it },
                    singleLine = true,
                    textStyle = TextStyle(fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface),
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 8.dp)
                )
                IconButton(onClick = { onSetLabel(key, editingText); editingKey = null }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Check, contentDescription = L.common.save, modifier = Modifier.size(18.dp))
                }
                IconButton(onClick = { editingKey = null }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Default.Close, contentDescription = L.common.cancel, modifier = Modifier.size(18.dp))
                }
            } else {
                Text(
                    text = labels[key] ?: defaultLabel,
                    fontSize = 14.sp,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = { editingKey = key; editingText = labels[key].orEmpty() }, modifier = Modifier.size(30.dp)) {
                    Icon(Icons.Outlined.Edit, contentDescription = L.drawer.chatHistoryDrawer.renameTab, modifier = Modifier.size(17.dp))
                }
                trailing()
            }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.drawer.chatHistoryDrawer.filterTabs) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 460.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                keys.forEachIndexed { index, key ->
                    RenameRow(key, pills.firstOrNull { it.first == key }?.second ?: key) {
                        IconButton(onClick = { move(index, index - 1) }, enabled = index > 0, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.KeyboardArrowUp, contentDescription = L.settings.dialog.moveUp, modifier = Modifier.size(18.dp))
                        }
                        IconButton(onClick = { move(index, index + 1) }, enabled = index < keys.lastIndex, modifier = Modifier.size(30.dp)) {
                            Icon(Icons.Default.KeyboardArrowDown, contentDescription = L.settings.dialog.moveDown, modifier = Modifier.size(18.dp))
                        }
                        VisibilitySwitch(shown = key !in hidden, onShownChange = { shown -> onSetHidden(key, !shown) })
                    }
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                RenameRow("needs", L.drawer.chatHistoryDrawer.needsYou) {
                    VisibilitySwitch(shown = "needs" !in hidden, onShownChange = { shown -> onSetHidden("needs", !shown) })
                }
                RenameRow("running", L.drawer.chatHistoryDrawer.runningChatsFilter) {
                    VisibilitySwitch(shown = "running" !in hidden, onShownChange = { shown -> onSetHidden("running", !shown) })
                }
                HorizontalDivider(Modifier.padding(vertical = 6.dp))
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.drawer.chatHistoryDrawer.iconsOnly, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Switch(checked = iconsOnly, onCheckedChange = onSetIconsOnly)
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(L.drawer.chatHistoryDrawer.wrapFilterTabs, fontSize = 14.sp, modifier = Modifier.weight(1f))
                    Switch(checked = wrap, onCheckedChange = onWrapChange)
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(L.common.done) }
        }
    )
}
