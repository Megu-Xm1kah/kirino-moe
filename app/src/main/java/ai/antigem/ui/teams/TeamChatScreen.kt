package ai.antigem.ui.teams
import ai.antigem.ui.drawer.inlineFocus

import ai.antigem.theme.LocalWindowColors
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.Canvas
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Settings
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.DrawerValue
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.teams.ChatItem
import ai.antigem.data.teams.ChatKind
import ai.antigem.data.teams.ChatLine
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.chats.ChatEngine
import ai.antigem.data.teams.feed.separateSteps
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.data.teams.safety.TeamNeeds
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ThinkingPreference
import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.components.ChatInputBar
import ai.antigem.ui.components.MessageBubble
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.backtickCodeRanges
import ai.antigem.ui.components.formatDuration
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import ai.antigem.ui.components.withMentionHighlights
import ai.antigem.ui.drawer.AppDrawerContent
import ai.antigem.ui.drawer.DrawerFilters
import kotlinx.coroutines.launch
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

/** A group, team chat or side chat on its own page (docs/teams/08-ui.md § Team chat screen). */
@Composable
fun TeamChatPage(vm: ChatViewModel, chatId: String, isVisible: Boolean, onBack: () -> Unit, onOpenChat: () -> Unit, onOpenSettings: () -> Unit) {
    val version by TeamCore.version.collectAsState()
    val chat = remember(chatId, version) { TeamCore.chat(chatId) }
    if (chat == null) {
        LaunchedEffect(Unit) { onBack() }
        return
    }
    var menu by remember { mutableStateOf(false) }
    var people by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    // on by default: the user wants to see everything unless they turn it off
    var showAll by rememberSaveable(chatId) { mutableStateOf(true) }
    // the app's sidebar, here in the room: the same content the chat screen pulls
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    // @Name in the room's text gets the member's fixed color, kept readable on the chat surface
    val chatSurface = MaterialTheme.colorScheme.surface
    val mentionColors = remember(chat, version, chatSurface) {
        chat.memberIds.mapNotNull { TeamCore.member(it) }.associate { it.name to it.accentColor().readableAccentOn(chatSurface) }
    }
    // where the room's work lands: the members' own folders (the active project or home when unset)
    val members = remember(chat, version) { chat.memberIds.mapNotNull { TeamCore.member(it) } }
    // tapping @Name opens that member's page; @all and unknown names do nothing
    val onMentionClick: (String) -> Unit = remember(members) {
        { mention ->
            val name = mention.removePrefix("@")
            if (!name.equals("all", ignoreCase = true)) {
                members.firstOrNull { it.name.equals(name, ignoreCase = true) }?.let { TeamsNav.open(it.id) }
            }
        }
    }
    val activeProject = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path
    val folders = remember(members, activeProject) { members.map { (it.folder ?: activeProject ?: "~").trimEnd('/') }.distinct() }
    val workspaceLabel = if (folders.size > 1) L.teams.teamChat.foldersCount(folders.size)
        else folders.firstOrNull()?.substringAfterLast('/')?.ifBlank { "~" } ?: "~"
    var showWorkspaces by remember { mutableStateOf(false) }
    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = androidx.compose.ui.graphics.Color.Transparent,
        drawerContent = {
            AppDrawerContent(
                vm = vm,
                isOpen = drawerState.isOpen || drawerState.targetValue == DrawerValue.Open,
                drawerFilters = DrawerFilters(
                    order = vm.drawerFilterOrder.collectAsState().value,
                    wrap = vm.drawerFilterWrap.collectAsState().value,
                    onOrderChange = { vm.setDrawerFilterOrder(it) },
                    onWrapChange = { vm.setDrawerFilterWrap(it) },
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    onNewChatWithMember = { m ->
                        scope.launch {
                            if (TeamsNav.startChatWith(vm, m)) { drawerState.close(); onOpenChat() }
                        }
                    },
                    onAddMember = {
                        TeamsNav.newMember()
                        scope.launch { drawerState.close() }
                    }
                ),
                onSelectConversation = { id ->
                    vm.selectConversation(id)
                    onOpenChat()
                    scope.launch { drawerState.close() }
                },
                onNewChat = {
                    vm.startNewChat()
                    onOpenChat()
                    scope.launch { drawerState.close() }
                },
                onDeleteConversation = { vm.deleteConversation(it) },
                onForkConversation = { id ->
                    vm.forkConversation(id)
                    onOpenChat()
                    scope.launch { drawerState.close() }
                },
                // keeps the Teams chip in the filter row; here it only filters, the page is already open
                onOpenTeams = {},
                onOpenSettings = {
                    onOpenChat()
                    vm.requestSettingsSection("MAIN")
                    scope.launch { drawerState.close() }
                },
                onOpenSettingsSection = { section ->
                    onOpenChat()
                    vm.requestSettingsSection(section)
                    scope.launch { drawerState.close() }
                }
            )
        }
    ) {
        Column(Modifier.fillMaxSize().inlineFocus(drawerState.isOpen || drawerState.targetValue == DrawerValue.Open,
            ai.antigem.ui.drawer.FocusTarget.History).statusBarsPadding().imePadding()) {
            TeamsTopBar(title = chat.title, onBack = onBack,
                faces = remember(chat, version) { chat.memberIds.mapNotNull { TeamCore.member(it) } },
                leading = {
                    IconButton(onClick = { scope.launch { drawerState.open() } }) {
                        Icon(Icons.Default.Menu, contentDescription = L.common.menu)
                    }
                }) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                    modifier = Modifier.clip(RoundedCornerShape(12.dp)).clickable { showWorkspaces = true }
                ) {
                    Text(workspaceLabel, fontSize = 10.5.sp, fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp))
                }
                Spacer(Modifier.width(2.dp))
                IconButton(onClick = onOpenSettings) {
                    Icon(Icons.Outlined.Settings, contentDescription = L.common.settings)
                }
                // one Box so the menu anchors to the 3-dot button, not to the actions row
                Box {
                    IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = L.teams.teamChat.more) }
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        DropdownMenuItem(text = { Text(L.teams.teamChat.thinkingAndTools) },
                            trailingIcon = { if (showAll) Icon(Icons.Outlined.Check, contentDescription = null) },
                            onClick = { menu = false; showAll = !showAll })
                        DropdownMenuItem(text = { Text(L.teams.teamChat.membersHere) }, onClick = { menu = false; people = true })
                        val muted = chat.mutedUntil > System.currentTimeMillis()
                        if (muted) DropdownMenuItem(text = { Text(L.teams.teamChat.unmute) }, onClick = { menu = false; TeamCore.muteChat(chatId, 0) })
                        else {
                            DropdownMenuItem(text = { Text(L.teams.teamChat.muteFor1Hour) }, onClick = { menu = false; TeamCore.muteChat(chatId, System.currentTimeMillis() + 3_600_000) })
                            DropdownMenuItem(text = { Text(L.teams.teamChat.muteFor8Hours) }, onClick = { menu = false; TeamCore.muteChat(chatId, System.currentTimeMillis() + 8 * 3_600_000) })
                            DropdownMenuItem(text = { Text(L.teams.teamChat.muteUntilIUnmute) }, onClick = { menu = false; TeamCore.muteChat(chatId, Long.MAX_VALUE) })
                        }
                        if (chat.kind != ChatKind.TEAM) DropdownMenuItem(text = { Text(L.teams.teamChat.deleteChat) }, onClick = { menu = false; confirmDelete = true })
                    }
                }
            }
            TeamsMcpBanner(chatId)
            CompositionLocalProvider(
                ai.antigem.ui.components.LocalMentionColors provides mentionColors,
                ai.antigem.ui.components.LocalOnMentionClick provides onMentionClick
            ) {
                TeamChatContent(chatId = chatId, isVisible = isVisible, showAll = showAll, modifier = Modifier.weight(1f))
            }
        }
    }
    if (people) HoldsDialog(chatId) { people = false }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(L.teams.teamChat.deleteThisChat) },
        text = { Text(L.teams.teamChat.itsLinesAreDeletedTheMembers) },
        confirmButton = { TextButton(onClick = { confirmDelete = false; TeamCore.deleteChat(chatId); onBack() }) { Text(L.teams.teamChat.delete) } },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text(L.teams.teamChat.cancel) } }
    )
    if (showWorkspaces) AlertDialog(
        onDismissRequest = { showWorkspaces = false },
        title = { Text(L.teams.teamChat.workspaces) },
        text = {
            Column {
                members.forEach { m ->
                    Row(
                        Modifier.fillMaxWidth().clickable { showWorkspaces = false; TeamsNav.editMember(m.id) }
                            .padding(vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MemberFace(m, 26.dp)
                        Spacer(Modifier.width(10.dp))
                        Column(Modifier.weight(1f)) {
                            Text(m.name, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                            Text(
                                m.folder?.trimEnd('/')?.substringAfterLast('/') ?: L.teams.teamChat.noFolderSet,
                                fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { showWorkspaces = false }) { Text(L.common.done) } }
    )
}

/** Who is in the chat; switch one off to hold them here ("pause @Raj here"). */
@Composable
private fun HoldsDialog(chatId: String, onDismiss: () -> Unit) {
    val version by TeamCore.version.collectAsState()
    val chat = remember(chatId, version) { TeamCore.chat(chatId) } ?: return
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text(L.teams.teamChat.done) } },
        title = { Text(L.teams.teamChat.membersHere) },
        text = {
            Column {
                Text(L.teams.teamChat.aMemberSwitchedOffIsOn, style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                chat.memberIds.mapNotNull { TeamCore.member(it) }.forEach { m ->
                    Row(Modifier.fillMaxWidth().toggleRowSemantics(m.id !in chat.holds, { on -> ChatEngine.hold(chatId, m.id, !on) }).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        MemberFace(m, 32.dp)
                        Spacer(Modifier.width(10.dp))
                        Text(if (m.id == chat.hostId) L.teams.teamChat.nameHost(m.name) else m.name, modifier = Modifier.weight(1f))
                        Switch(checked = m.id !in chat.holds, onCheckedChange = { on -> ChatEngine.hold(chatId, m.id, !on) }, modifier = Modifier.mergedIntoRow())
                    }
                }
            }
        }
    )
}

/** The lines, the working row, the queue strip and the composer (embedded in the team page too). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TeamChatContent(chatId: String, isVisible: Boolean, showAll: Boolean = true, modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val company by TeamCore.company.collectAsState()
    val version by TeamCore.version.collectAsState()
    val speakingMap by ChatEngine.speaking.collectAsState()
    val queuedMap by ChatEngine.queued.collectAsState()
    val chat = remember(chatId, version) { TeamCore.chat(chatId) } ?: return
    val queued = queuedMap[chatId].orEmpty()
    val liveState = TeamCore.liveItems.collectAsState()
    // derived, so a streamed delta only recomposes the row that reads it, not the whole page
    val liveAuthors by remember(chatId) { derivedStateOf { liveState.value[chatId].orEmpty().keys } }
    val lines = remember(chatId, version, liveAuthors) { TeamCore.lines(chatId) }
    val itemsByLine = remember(chatId, version, liveAuthors) { TeamCore.items(chatId, limit = 3000).groupBy { it.lineSeq } }
    val activeIds by remember(chatId, chat.memberIds) { derivedStateOf {
        chat.memberIds.filter { it in speakingMap[chatId].orEmpty() || it in liveState.value[chatId].orEmpty() }
    } }
    // mentioned after their own last line and not working: the ping waits on them
    val pingedIds = remember(lines) {
        val lastOwn = HashMap<String, Long>()
        lines.forEach { l -> if (l.speaker != "user" && l.speaker != "core") lastOwn[l.speaker] = l.seq }
        lines.flatMap { l -> l.mentions.map { id -> id to l.seq } }
            .filter { (id, seq) -> seq > (lastOwn[id] ?: 0L) }
            .map { it.first }.toSet()
    }
    val speaking = activeIds.firstOrNull()?.let { TeamCore.member(it) }
    val repeatedTimes = remember(lines) {
        lines.groupingBy { it.speaker to it.createdAt }.eachCount().filterValues { it > 1 }.keys
    }
    val starts by remember(chatId) { derivedStateOf { liveState.value[chatId].orEmpty().mapValues { it.value.firstSeen } } }
    val timeline = remember(lines, starts, chatId) {
        val stored = lines.map { it.speaker to it.createdAt }.toSet()
        val pending = starts.mapNotNull { (author, firstSeen) ->
            if ((author to firstSeen) in stored) null
            else ChatLine(chatId = chatId, speaker = author, text = "", createdAt = firstSeen)
        }
        (lines + pending).sortedWith(compareBy({ it.createdAt }, { it.speaker }, { it.seq }))
    }
    // runs of "had nothing to add" fold into one small expandable row; live rows stay on their own
    val timelineEntries = remember(timeline, itemsByLine, showAll) {
        fun silent(l: ChatLine): Boolean =
            l.seq != 0L && l.speaker != "user" && l.speaker != "core" &&
                ai.antigem.data.teams.chats.ChatRouter.isPass(l.text) &&
                itemsByLine[l.seq].orEmpty().shownMessages(showAll).isEmpty()
        buildList<TimelineEntry> {
            var i = 0
            while (i < timeline.size) {
                val line = timeline[i]
                if (silent(line)) {
                    var end = i
                    while (end < timeline.size && silent(timeline[end])) end++
                    add(TimelineEntry.Skipped(timeline.subList(i, end).toList()))
                    i = end
                } else {
                    add(TimelineEntry.Single(line))
                    i++
                }
            }
        }
    }
    val needs by TeamNeeds.items.collectAsState()
    val chatNeeds = remember(needs, chatId) { TeamNeeds.forChat(chatId) }
    val listState = rememberLazyListState()
    val inputState = remember(chatId) { TeamDrafts.state(chatId) }
    var replyTo by remember(chatId) { mutableStateOf<ChatLine?>(null) }
    val context = LocalContext.current
    // seen while on screen: no unread dot, no notification for this chat
    DisposableEffect(chatId, isVisible) {
        if (isVisible) TeamsNav.viewing(chatId)
        onDispose { TeamsNav.notViewing(chatId) }
    }
    // follow new content only while the user stays at the bottom; scrolling up pauses it, scrolling back resumes
    var followTail by remember(chatId) { mutableStateOf(true) }
    val nearBottom = with(LocalDensity.current) { 40.dp.toPx() }
    val tailHeight = with(LocalDensity.current) { 1.dp.roundToPx() }
    val drag = remember(chatId, listState, nearBottom, tailHeight) {
        object : NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.y != 0f && (source == NestedScrollSource.UserInput || !followTail)) {
                    val layout = listState.layoutInfo
                    val last = layout.visibleItemsInfo.lastOrNull() ?: return Offset.Zero
                    val remaining = when (last.index) {
                        layout.totalItemsCount - 1 -> 0
                        layout.totalItemsCount - 2 -> layout.mainAxisItemSpacing + tailHeight
                        else -> {
                            followTail = false
                            return Offset.Zero
                        }
                    }
                    followTail = last.offset + last.size + remaining + layout.afterContentPadding - layout.viewportEndOffset <= nearBottom
                }
                return Offset.Zero
            }
        }
    }
    LaunchedEffect(chatId, listState, isVisible, followTail) {
        if (!isVisible) return@LaunchedEffect
        snapshotFlow {
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()
            val gap = last?.takeIf { it.key == "tail" }?.let {
                it.offset + it.size + layout.afterContentPadding - layout.viewportEndOffset
            }
            Triple(layout.totalItemsCount, gap, listState.canScrollForward && !listState.isScrollInProgress)
        }.collect { (count, _, canMove) ->
            if (followTail && canMove && count > 0) {
                listState.requestScrollToItem(count - 1)
            }
        }
    }
    LaunchedEffect(chatId, lines.lastOrNull()?.seq, isVisible) {
        if (isVisible) {
            TeamCore.markRead(chatId)
            ai.antigem.data.teams.attention.TeamNotifier.clear(chatId)
        }
    }
    Column(modifier.fillMaxWidth()) {
        if (chat.kind == ChatKind.SIDE) {
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
                Text(L.teams.teamChat.aSideChatBetweenColleaguesYou,
                    style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
            }
        }
        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(Modifier.fillMaxSize().nestedScroll(drag), state = listState,
                contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 12.dp, bottom = if (followTail) 8.dp else 60.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (lines.isEmpty()) item {
                    Text(
                        if (chat.kind == ChatKind.TEAM) L.teams.teamChat.theTeamChatWriteToThe
                        else L.teams.teamChat.writeToStartNameAsksOne,
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(24.dp)
                    )
                }
                items(timelineEntries, key = { entry ->
                    when (entry) {
                        is TimelineEntry.Single -> entry.line.let { line ->
                            if (line.speaker == "user" || line.speaker == "core" || (line.speaker to line.createdAt) in repeatedTimes) "line-${line.seq}"
                            else "${line.speaker}:${line.createdAt}"
                        }
                        is TimelineEntry.Skipped -> "skipped-${entry.lines.first().seq}"
                    }
                }) { entry ->
                    when (entry) {
                        is TimelineEntry.Single -> {
                            val line = entry.line
                            val running = line.seq == 0L
                            val items = if (running) liveState.value[chatId]?.get(line.speaker)?.items.orEmpty() else itemsByLine[line.seq].orEmpty()
                            Box(Modifier.animateItem()) {
                                LineRow(line, lines, items, showAll, running, company.collapseSteps) { replyTo = line }
                            }
                        }
                        is TimelineEntry.Skipped -> Box(Modifier.animateItem()) { SkippedTurnsRow(entry.lines) }
                    }
                }
                if (chatNeeds.isNotEmpty()) item(key = "needs") {
                    Column(Modifier.fillMaxWidth()) {
                        for (need in chatNeeds) Surface(
                            color = MaterialTheme.colorScheme.errorContainer, shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(Modifier.padding(horizontal = 12.dp, vertical = 2.dp)) { NeedRow(need) }
                        }
                    }
                }
                item(key = "tail") { Spacer(Modifier.height(1.dp)) }
            }
            if (!followTail) Surface(
                modifier = Modifier.align(Alignment.BottomEnd).padding(end = 12.dp, bottom = 12.dp),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                tonalElevation = 3.dp,
                shadowElevation = 6.dp
            ) {
                Row(
                    Modifier.clickable { followTail = true }.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(L.chat.screen.jumpToBottom, style = MaterialTheme.typography.labelMedium)
                }
            }
        }
        // one presence row: overlapping faces (the speaker ringed green), who is answering, the harness
        val present = remember(chat.memberIds, version) { chat.memberIds.mapNotNull { TeamCore.member(it) } }
        val shownHarness = speaking ?: TeamCore.member(chat.hostId)
        Row(Modifier.fillMaxWidth().height(48.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val faces = present.take(5)
            // offsets overlap the faces inside a box only as wide as the visible stack, so none is clipped
            Box(Modifier.width((22 + 14 * (faces.size - 1).coerceAtLeast(0)).dp).height(22.dp)) {
                faces.forEachIndexed { i, m ->
                    Box(Modifier.offset(x = (14 * i).dp)) {
                        if (m.id in activeIds) MemberFace(m, 22.dp, FaceState.WORKING) else MemberFace(m, 22.dp)
                        // pinged, not working yet: a small waiting dot
                        if (m.id in pingedIds && m.id !in activeIds) Box(
                            Modifier.align(Alignment.BottomEnd).size(5.dp).clip(RoundedCornerShape(3.dp))
                                .background(windowColors.warning)
                        )
                    }
                }
            }
            Spacer(Modifier.width(6.dp))
            if (activeIds.isNotEmpty()) TypingDots()
            val busyElsewhere = speaking != null && TeamCore.stateLine(speaking.id).let { it != "in ${chat.title}" && it.startsWith("in ") }
            Text(
                when {
                    activeIds.isEmpty() -> present.joinToString(" · ") { it.name }
                    activeIds.size == 1 -> {
                        val s = speaking
                        if (s != null && busyElsewhere) L.teams.teamChat.nameWillAnswerWhenFreeState(s.name, TeamCore.stateLine(s.id))
                        else L.teams.teamChat.nameIsAnswering(s?.name.orEmpty())
                    }
                    activeIds.size == 2 -> L.teams.teamChat.namesAreAnswering(
                        activeIds.mapNotNull { TeamCore.member(it)?.name }.joinToString(" and "))
                    else -> L.teams.teamChat.namesAreAnswering(activeIds.take(2).mapNotNull { TeamCore.member(it)?.name }.joinToString(", ") + " +${activeIds.size - 2}")
                },
                style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            shownHarness?.let { h ->
                val accent = h.agentKind.accent()
                Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = 0.14f)) {
                    Text(MemberHealth.agentName(h.agentKind), fontSize = 10.sp, color = accent, maxLines = 1,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                }
            }
        }
        if (queued.isNotEmpty()) {
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(queued.size) { i ->
                    AssistChip(onClick = { ChatEngine.dropQueued(chatId, i) }, label = { Text(queued[i].take(40), maxLines = 1) },
                        trailingIcon = { Icon(Icons.Outlined.Close, contentDescription = L.teams.teamChat.removeFromTheQueue, modifier = Modifier.size(16.dp)) })
                }
            }
        }
        // @ suggestions while the last word starts with @
        val typed = inputState.text.toString()
        val word = typed.substringAfterLast(' ').substringAfterLast('\n')
        if (word.startsWith("@")) {
            val names = chat.memberIds.mapNotNull { TeamCore.member(it)?.name } + "all"
            LazyRow(Modifier.fillMaxWidth().padding(horizontal = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(names.filter { it.startsWith(word.drop(1), true) }) { n ->
                    AssistChip(onClick = { inputState.setTextAndPlaceCursorAtEnd(typed.dropLast(word.length) + "@$n ") },
                        label = { Text("@$n", color = TeamCore.member(n)?.accentColor()?.readableAccentOn(MaterialTheme.colorScheme.surface) ?: MaterialTheme.colorScheme.primary) })
                }
            }
        }
        replyTo?.let { r ->
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(L.teams.teamChat.replyingToSpeakernameValue(speakerName(r), r.text.take(50)), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f),
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { replyTo = null }) { Icon(Icons.Outlined.Close, contentDescription = L.teams.teamChat.cancelReply) }
            }
        }
        ChatInputBar(
            selectedModel = AiModel(
                id = shownHarness?.talk?.model?.ifBlank { "default" } ?: "default",
                // a group names the room (not one member's model); non-breaking spaces keep the whole
                // hint in the bar's "Reply to …" placeholder, which only keeps the first word
                displayName = if (chat.memberIds.size > 1) {
                    chat.title.replace(' ', '\u00A0') + "\u00A0·\u00A0@\u00A0to\u00A0mention"
                } else {
                    shownHarness?.talk?.model?.takeIf { it.isNotBlank() }?.substringAfterLast('/')
                        ?: shownHarness?.let { MemberHealth.agentName(it.agentKind) } ?: L.common.teams
                }
            ),
            quota = null,
            thinkingPreference = ThinkingPreference(),
            textFieldState = inputState,
            // the room's one harness pill: the speaker's model, opening its page to change it
            onOpenModelSelector = { shownHarness?.let { TeamsNav.open(it.id) } },
            showModelArrow = false,
            onOpenThinkingSelector = { shownHarness?.let { TeamsNav.open(it.id) } },
            isStreaming = speaking != null,
            onSendMessage = { sent ->
                ChatEngine.postUser(chatId, sent.trim(), replyTo?.seq)
                inputState.clearText()
                replyTo = null
            },
            onStopStreaming = { ChatEngine.stop(chatId) },
            showAttach = false,
            voiceEnabled = false,
            voiceNotesEnabled = false,
            modifier = Modifier.fillMaxWidth().navigationBarsPadding()
        )
    }
}

/** One TextFieldState per chat, kept outside composition so a draft survives page changes and the drawer. */
internal object TeamDrafts {
    private val states = mutableMapOf<String, TextFieldState>()
    fun state(chatId: String): TextFieldState = states.getOrPut(chatId) { TextFieldState() }
}

private fun speakerName(l: ChatLine) = when (l.speaker) {
    "user" -> "you"
    "core" -> "Kirino"
    else -> TeamCore.member(l.speaker)?.name ?: L.teams.teamChat.aFormerMember
}

/** One timeline row: a real line, or a run of silent turns folded together. */
private sealed interface TimelineEntry {
    data class Single(val line: ChatLine) : TimelineEntry
    data class Skipped(val lines: List<ChatLine>) : TimelineEntry
}

/** "4 skipped turns ▾": the members who had nothing to add, expandable to say who passed. */
@Composable
private fun SkippedTurnsRow(lines: List<ChatLine>) {
    if (lines.isEmpty()) return
    var open by rememberSaveable(lines.first().seq) { mutableStateOf(false) }
    val names = remember(lines) { lines.map { speakerName(it) }.distinct() }
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "skippedChevron")
    val haptic = LocalHapticFeedback.current
    Column(
        Modifier.fillMaxWidth()
            // only the user's expand/collapse: the names never stream
            .animateContentSize(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
            .padding(start = 40.dp, end = 4.dp)
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(10.dp)).clickable {
                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                open = !open
            }.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                if (lines.size == 1) "1 skipped turn" else "${lines.size} skipped turns",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.width(4.dp))
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp).rotate(rotation))
        }
        if (open) names.forEach { name ->
            Text("$name passed", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 8.dp, top = 1.dp))
        }
    }
}

/** The user's own text, with @mentions styled by the same parser the incoming markdown uses. */
@Composable
private fun OutgoingMessageText(text: String) {
    val mentionColors = ai.antigem.ui.components.LocalMentionColors.current
    val onMentionClick = ai.antigem.ui.components.LocalOnMentionClick.current
    val base = MaterialTheme.colorScheme.onPrimaryContainer
    val bubble = MaterialTheme.colorScheme.primaryContainer
    val allColor = MaterialTheme.colorScheme.primary.readableAccentOn(bubble)
    val readableColors = remember(mentionColors, bubble) {
        mentionColors.mapValues { (_, color) -> color.readableAccentOn(bubble) }
    }
    val annotated = remember(text, readableColors, onMentionClick, allColor) {
        buildAnnotatedString { append(text) }.withMentionHighlights(
            colors = readableColors,
            allColor = allColor,
            onMentionClick = onMentionClick,
            codeRanges = backtickCodeRanges(text)
        )
    }
    Text(annotated, color = base, style = MaterialTheme.typography.bodyMedium)
}

@Composable
private fun TypingDots() {
    val phase = rememberInfiniteTransition(label = "Typing").animateFloat(
        initialValue = 0f, targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1000, easing = LinearEasing)), label = "Dots"
    )
    val color = MaterialTheme.colorScheme.primary
    Canvas(Modifier.padding(end = 6.dp).size(20.dp, 12.dp)) {
        repeat(3) { i ->
            val wave = (1f + kotlin.math.cos((phase.value * 2 * Math.PI - i * 1.2)).toFloat()) / 2
            drawCircle(color, 2.dp.toPx(), Offset((3 + i * 6).dp.toPx(), center.y - wave * 2.dp.toPx()), alpha = 0.4f + 0.6f * wave)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LineRow(l: ChatLine, all: List<ChatLine>, items: List<ChatItem>, showAll: Boolean, live: Boolean, collapseSteps: Boolean, onReply: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    var tellWrong by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val replied = l.replyTo?.let { r -> all.firstOrNull { it.seq == r } }
    when (l.speaker) {
        "core" -> if (l.taskRef != null) {
            // a task card: one line that updates in place; tap → the task
            Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().clickable { TeamsNav.openTask(l.taskRef) }) {
                Text(l.text, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(10.dp))
            }
        } else Text(l.text, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        "user" -> Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Column(
                Modifier.widthIn(max = 320.dp).background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(14.dp))
                    .combinedClickable(onClick = {}, onLongClick = { menu = true }).padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                replied?.let { Text("↪ ${speakerName(it)}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onPrimaryContainer) }
                OutgoingMessageText(l.text)
            }
            LineMenu(menu, l, onDismiss = { menu = false }, onReply = onReply, onTellWrong = {}, context = context)
        }
        else -> {
            val m = TeamCore.member(l.speaker)
            val shown = remember(items, showAll) { items.shownMessages(showAll) }
            // a pass is the member staying silent: no header, no bubble
            val silent = shown.isEmpty() && (live || ai.antigem.data.teams.chats.ChatRouter.isPass(l.text))
            var showModel by remember { mutableStateOf(false) }
            if (!silent) Row(Modifier.fillMaxWidth().combinedClickable(onClick = { showModel = !showModel }, onLongClick = { if (!live) menu = true })) {
                if (m != null) MemberFace(m, 32.dp) else Spacer(Modifier.size(32.dp))
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(m?.name ?: L.teams.teamChat.aFormerMember, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold,
                            color = m?.accentColor()?.readableAccentOn(MaterialTheme.colorScheme.surface) ?: MaterialTheme.colorScheme.primary)
                        if (showModel && m != null && m.talk.model.isNotBlank()) {
                            Spacer(Modifier.width(5.dp))
                            // the member's own model, in its harness color and the full provider/model id
                            val accent = m.agentKind.accent()
                            Surface(shape = RoundedCornerShape(8.dp), color = accent.copy(alpha = 0.14f)) {
                                Text(m.talk.model, fontSize = 10.sp, fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Medium, maxLines = 1, color = accent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp))
                            }
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(
                            java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(l.createdAt)),
                            style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    if (shown.isEmpty()) {
                        if (l.text.isNotBlank()) ai.antigem.ui.components.MarkdownContent(content = l.text)
                        l.digest?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    } else {
                        // one card for a run of thoughts, the app's normal bubble for everything else
                        MemberItems(shown, keyPrefix = "${l.speaker}:${l.createdAt}", live = live, finalText = l.text,
                            speakerName = m?.name, durationMs = l.durationMs, collapseSteps = collapseSteps)
                    }
                    // the user's reaction (quiet feedback for the member's next turn, docs/teams/05-growth.md)
                    l.reactions?.let { r -> Text(if (r == "up") L.teams.teamChat.good else L.teams.teamChat.notGood, style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                LineMenu(menu, l, onDismiss = { menu = false }, onReply = onReply, onTellWrong = { tellWrong = true }, context = context)
            }
            if (tellWrong && m != null) TellWrongDialog(m.name, onDismiss = { tellWrong = false }) { text ->
                tellWrong = false
                ai.antigem.data.teams.growth.Growth.tellWrong(l.seq, text)
                ai.antigem.ui.components.AppToastHelper.showToast(L.teams.teamChat.nameGetsThisInTheNext(m.name), ai.antigem.ui.components.ChatToastType.INFO)
            }
        }
    }
}

/** Long-press → "Tell Raj what was wrong": a short correction kept for the member's next turn (nothing runs now). */
@Composable
private fun TellWrongDialog(name: String, onDismiss: () -> Unit, onSend: (String) -> Unit) {
    var text by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.teams.teamChat.tellNameWhatWasWrong(name)) },
        text = {
            Column {
                Text(L.teams.teamChat.nameGetsThisInTheNext(name), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(value = text, onValueChange = { text = it }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), maxLines = 5,
                    placeholder = { Text(L.teams.teamChat.whatWasWrongInALine) })
            }
        },
        confirmButton = { TextButton(enabled = text.isNotBlank(), onClick = { onSend(text.trim()) }) { Text(L.teams.teamChat.send) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.teams.teamChat.cancel) } }
    )
}

@Composable
private fun LineMenu(open: Boolean, l: ChatLine, onDismiss: () -> Unit, onReply: () -> Unit, onTellWrong: () -> Unit, context: android.content.Context) {
    DropdownMenu(expanded = open, onDismissRequest = onDismiss) {
        TeamCore.member(l.speaker)?.let { m ->
            val g = ai.antigem.data.teams.growth.Growth
            if (l.reactions != "up") DropdownMenuItem(text = { Text(L.teams.teamChat.good) }, onClick = { onDismiss(); g.react(l.seq, "up") })
            if (l.reactions != "down") DropdownMenuItem(text = { Text(L.teams.teamChat.notGood) }, onClick = { onDismiss(); g.react(l.seq, "down") })
            if (l.reactions != null) DropdownMenuItem(text = { Text(L.teams.teamChat.removeReaction) }, onClick = { onDismiss(); g.react(l.seq, null) })
            DropdownMenuItem(text = { Text(L.teams.teamChat.tellNameWhatWasWrong(m.name)) }, onClick = { onDismiss(); onTellWrong() })
        }
        if (l.speaker != "user") DropdownMenuItem(text = { Text(L.teams.teamChat.reply) }, onClick = { onDismiss(); onReply() })
        DropdownMenuItem(text = { Text(L.teams.teamChat.copy) }, onClick = { onDismiss(); ai.antigem.data.clipboard.SafeClipboard.copy(context, L.teams.teamChat.teamChat, l.text) })
    }
}

/** A stored feed item as the app's shared message type, so the normal bubble can draw it. [showAll] off folds reasoning and tool rows. */
private fun ChatItem.toChatMessage(showAll: Boolean = true): ChatMessage {
    return ChatMessage(
        id = "team-$id",
        conversationId = chatId,
        role = runCatching { MessageRole.valueOf(role.uppercase()) }.getOrDefault(MessageRole.ASSISTANT),
        content = text,
        thoughtText = reasoning.takeIf { showAll },
        toolCalls = if (!showAll) emptyList()
        else toolCalls?.let { runCatching { Json.decodeFromString<List<ToolCall>>(it) }.getOrDefault(emptyList()) }.orEmpty(),
        attachments = media?.let { runCatching { Json.decodeFromString<List<ChatAttachment>>(it) }.getOrDefault(emptyList()) }.orEmpty(),
        modelId = model,
        createdAt = at
    )
}

/** Nothing to draw (a folded thought or tool row): no empty bubble. */
private fun ChatMessage.hasSomethingToShow() =
    content.isNotBlank() || toolCalls.isNotEmpty() || attachments.isNotEmpty() || thoughtText != null

/** A step bubble: reasoning or tool calls with no words or media of its own. */
private fun ChatMessage.isStepOnly() =
    role == MessageRole.TOOL || (content.isBlank() && attachments.isEmpty() && (thoughtText != null || toolCalls.isNotEmpty()))

/** A run of a member's steps (thoughts and tool calls) folded into one card, like the normal chat's step pill. */
@Composable
private fun StepGroupCard(messages: List<ChatMessage>, open: Boolean, onToggle: () -> Unit, live: Boolean = false, durationMs: Long? = null) {
    val windowColors = LocalWindowColors.current
    if (messages.isEmpty()) return
    val thoughts = messages.count { it.thoughtText != null }
    val toolCalls = messages.sumOf { it.toolCalls.size }
    // a finished turn that only thought (no tools): one quiet chip instead of a full-width card
    if (!live && toolCalls == 0 && thoughts > 0) {
        CompactStepChip(messages, open, onToggle, thoughts, durationMs)
        return
    }
    val title = buildList {
        if (durationMs != null && durationMs > 0) add("Worked ${formatDuration(durationMs)}")
        if (toolCalls > 0) add(if (toolCalls == 1) "1 tool call" else "$toolCalls tool calls")
        if (thoughts > 0) add(if (thoughts == 1) "1 thought" else "$thoughts thoughts")
        if (thoughts == 0 && toolCalls == 0) add("Tool output")
        if (live) add("thinking")
    }.joinToString(" · ")
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "stepsChevron")
    Surface(
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.04f),
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp).clickable(onClick = onToggle)
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (live) {
                    // the working dot, like the chat's live step pill
                    Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(windowColors.primary))
                } else {
                    Icon(Icons.Default.DoneAll, contentDescription = null, tint = windowColors.success, modifier = Modifier.size(14.dp))
                }
                Spacer(Modifier.width(6.dp))
                Text(title, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.weight(1f))
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(14.dp).rotate(rotation))
            }
            if (open) {
                // the normal rows inside one card: the thinking row with its icon, then the tool cards
                messages.forEach { message ->
                    MessageBubble(message = message, showStats = false, showActions = false)
                }
            }
        }
    }
}

/** A completed thought-only step group: a small "✓ 6.7s" line, expanding to the thought when tapped. */
@Composable
private fun CompactStepChip(messages: List<ChatMessage>, open: Boolean, onToggle: () -> Unit, thoughts: Int, durationMs: Long?) {
    val windowColors = LocalWindowColors.current
    val hasThought = messages.any { it.thoughtText != null }
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "compactStepsChevron")
    val haptic = LocalHapticFeedback.current
    Column(
        Modifier
            // only the user's expand/collapse: a finished thought chip never streams
            .animateContentSize(spring(dampingRatio = 0.85f, stiffness = Spring.StiffnessMediumLow))
            .padding(vertical = 2.dp)
    ) {
        Row(
            Modifier.clip(RoundedCornerShape(8.dp))
                .then(if (hasThought) Modifier.clickable {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                } else Modifier)
                .padding(horizontal = 6.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(Icons.Default.DoneAll, contentDescription = null, tint = windowColors.success, modifier = Modifier.size(12.dp))
            Spacer(Modifier.width(4.dp))
            Text(
                durationMs?.takeIf { it > 0 }?.let { formatDuration(it) }
                    ?: if (thoughts == 1) "1 thought" else "$thoughts thoughts",
                // tabular digits: the duration does not jitter as it changes
                style = androidx.compose.material3.LocalTextStyle.current.copy(fontFeatureSettings = "tnum"),
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (hasThought) {
                Spacer(Modifier.width(2.dp))
                Icon(Icons.Default.KeyboardArrowDown, contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(12.dp).rotate(rotation))
            }
        }
        if (open) messages.forEach { message ->
            MessageBubble(message = message, showStats = false, showActions = false)
        }
    }
}

/** The items worth drawing: PASS lines dropped, folded thoughts and tools kept. */
private fun List<ChatItem>.shownMessages(showAll: Boolean): List<ChatMessage> = buildList {
    for (item in this@shownMessages) {
        val message = item.separateSteps().toChatMessage(showAll)
        if (message.thoughtText != null || message.toolCalls.isNotEmpty()) {
            add(message.copy(content = "", attachments = emptyList()))
        }
        val body = message.copy(thoughtText = null, toolCalls = emptyList())
        if (body.hasSomethingToShow() && (showAll || body.role != MessageRole.TOOL) &&
            !ai.antigem.data.teams.chats.ChatRouter.isPass(body.content)) add(body)
    }
}

/** A member's items: runs of thoughts fold into one card, everything else is the normal bubble. */
@Composable
private fun MemberItems(shown: List<ChatMessage>, keyPrefix: String, finalText: String?, live: Boolean, speakerName: String?, durationMs: Long?, collapseSteps: Boolean) {
    var overrides by remember(collapseSteps) { mutableStateOf(mapOf<String, Boolean>()) }
    // the turn's time belongs to one card, the last step group, not to every group of the turn
    val lastStepIndex = shown.indexOfLast { it.isStepOnly() }
    var index = 0
    while (index < shown.size) {
        val message = shown[index]
        if (message.isStepOnly()) {
            var end = index
            while (end < shown.size && shown[end].isStepOnly()) end++
            val groupKey = "$keyPrefix-steps-$index"
            key(groupKey) {
                val open = overrides[groupKey] ?: (!collapseSteps && end == shown.size)
                StepGroupCard(
                    messages = shown.subList(index, end),
                    open = open,
                    onToggle = { overrides = overrides + (groupKey to !open) },
                    live = live && end == shown.size,
                    durationMs = durationMs.takeIf { end > lastStepIndex }
                )
            }
            index = end
        } else {
            key("$keyPrefix-$index") { MessageBubble(message = message, showStats = false, showActions = false, insetContent = false) }
            index++
        }
    }
    // the line's final words when the items stop at thinking or tools: they are stored on the line, not as an item
    val needsFinalText = remember(shown, finalText, speakerName) {
        !finalText.isNullOrBlank() && !ai.antigem.data.teams.chats.ChatRouter.isPass(finalText) &&
            shown.none { message ->
                message.role == MessageRole.ASSISTANT && (message.content.trim() == finalText.trim() ||
                    message.content.trimEnd().endsWith("\n" + finalText.trim()) ||
                    ai.antigem.data.teams.run.FinalText.ofRaw(message.content).text.removePrefix("[${speakerName}]").trim() == finalText.trim())
            }
    }
    if (needsFinalText && finalText != null) {
        ai.antigem.ui.components.MarkdownContent(content = finalText)
    }
}
