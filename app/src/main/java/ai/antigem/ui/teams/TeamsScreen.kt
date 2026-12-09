package ai.antigem.ui.teams

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.antigem.data.teams.Member
import ai.antigem.data.teams.Place
import ai.antigem.data.teams.TeamCore
import ai.antigem.data.teams.TeamSession
import ai.antigem.data.teams.health.MemberHealth
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.launch
import ai.antigem.i18n.L

/** Where the Teams page is (a small stack: back goes one step). */
sealed interface TeamsRoute {
    data object Home : TeamsRoute
    data object Tasks : TeamsRoute
    data class MemberPage(val id: String) : TeamsRoute
    data class Edit(val id: String?) : TeamsRoute
    data class ChatRoute(val id: String) : TeamsRoute
    data class TaskRoute(val id: String) : TeamsRoute
}

/** The Teams page (docs/teams/08-ui.md): People and Chats; a member's page; the member editor; Settings → Teams. */
@Composable
fun TeamsScreen(vm: ChatViewModel, isVisible: Boolean, onClose: () -> Unit, onShowChat: () -> Unit) {
    val stack = remember { mutableStateListOf<TeamsRoute>(TeamsRoute.Home) }
    val route = stack.lastOrNull() ?: TeamsRoute.Home
    // a page leaves only itself, only while it is on top: a page that closes twice (Delete, then "my team is gone")
    // must not take the page below with it (found 2026-12-05: deleting a team emptied the stack and crashed)
    fun popIf(r: TeamsRoute) { if (stack.size > 1 && stack.last() == r) stack.removeAt(stack.lastIndex) }
    val wanted by TeamsNav.member.collectAsState()
    LaunchedEffect(wanted) {
        val id = wanted ?: return@LaunchedEffect
        stack.removeAll { it !is TeamsRoute.Home }
        stack.add(TeamsRoute.MemberPage(id))
        TeamsNav.memberShown()
    }
    val wantedChat by TeamsNav.chat.collectAsState()
    LaunchedEffect(wantedChat) {
        val id = wantedChat ?: return@LaunchedEffect
        stack.removeAll { it !is TeamsRoute.Home }
        stack.add(TeamsRoute.ChatRoute(id))
        TeamsNav.chatShown()
    }
    val wantedTask by TeamsNav.task.collectAsState()
    LaunchedEffect(wantedTask) {
        val id = wantedTask ?: return@LaunchedEffect
        stack.add(TeamsRoute.TaskRoute(id))
        TeamsNav.taskShown()
    }
    BackHandler(enabled = isVisible && stack.size > 1) { stack.removeAt(stack.lastIndex) }
    val scope = rememberCoroutineScope()
    val openChat: (TeamSession) -> Unit = { s ->
        vm.openChatFromOutside(s.nativeChatId, s.agent)
        onShowChat()
    }
    val newChat: (Member) -> Unit = { m ->
        scope.launch { if (TeamsNav.startChatWith(vm, m)) onShowChat() }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        AnimatedContent(
            targetState = route,
            transitionSpec = {
                val forward = stack.size > 1 && targetState == stack.last() && initialState !is TeamsRoute.Edit
                (slideInHorizontally { w -> if (forward) w else -w }) togetherWith (slideOutHorizontally { w -> if (forward) -w else w })
            },
            label = "teams"
        ) { r ->
            when (r) {
                TeamsRoute.Home -> TeamsChats(onClose = onClose, onChat = { stack.add(TeamsRoute.ChatRoute(it)) },
                    onTasks = { stack.add(TeamsRoute.Tasks) })
                TeamsRoute.Tasks -> TeamsTasks(onBack = { popIf(r) }, onTask = { stack.add(TeamsRoute.TaskRoute(it)) })
                is TeamsRoute.MemberPage -> MemberPage(
                    vm = vm, memberId = r.id, onBack = { popIf(r) },
                    onEdit = { stack.add(TeamsRoute.Edit(r.id)) }, onOpenChat = openChat, onNewChat = newChat,
                    onDeleted = { stack.removeAll { it !is TeamsRoute.Home } }
                )
                is TeamsRoute.Edit -> MemberEditor(
                    vm = vm, memberId = r.id, onDone = { created ->
                        popIf(r)
                        if (r.id == null && created != null) stack.add(TeamsRoute.MemberPage(created))
                    }
                )
                is TeamsRoute.ChatRoute -> TeamChatPage(chatId = r.id, isVisible = isVisible, onBack = { popIf(r) })
                is TeamsRoute.TaskRoute -> TaskPage(vm = vm, taskId = r.id, onBack = { popIf(r) },
                    onTask = { stack.add(TeamsRoute.TaskRoute(it)) },
                    onOpenWork = { sid ->
                        TeamCore.sessionRow(sid)?.let { s -> vm.openChatFromOutside(s.nativeChatId, s.agent); onShowChat() }
                    })
            }
        }
    }
}

@Composable
private fun TeamsChats(onClose: () -> Unit, onChat: (String) -> Unit, onTasks: () -> Unit) {
    val version by TeamCore.version.collectAsState()
    val chats = remember(version) { TeamCore.chats() }
    var menu by remember { mutableStateOf(false) }
    var newGroup by remember { mutableStateOf(false) }
    var needsOpen by remember { mutableStateOf(false) }
    val needsWanted by TeamsNav.needs.collectAsState()
    LaunchedEffect(needsWanted) { if (needsWanted) { needsOpen = true; TeamsNav.needsShown() } }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            TeamsTopBar(title = L.teams.screen.teams, onBack = onClose) {
                IconButton(onClick = { menu = true }) { Icon(Icons.Outlined.MoreVert, contentDescription = L.teams.screen.more) }
                DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    DropdownMenuItem(text = { Text(L.teams.screen.newGroupChat) }, onClick = { menu = false; newGroup = true })
                    DropdownMenuItem(text = { Text(L.teams.screen.tasks) }, onClick = { menu = false; onTasks() })
                }
            }
            HeldStrip()
            NeedsStrip { needsOpen = true }
            if (chats.isEmpty()) {
                Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                    Text(L.teams.homeLists.noChatsYetTapNewTo, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(bottom = 96.dp)) {
                items(chats, key = { it.id }) { ch -> TeamsChatRow(ch, version) { onChat(ch.id) } }
            }
        }
        ExtendedFloatingActionButton(
            onClick = { newGroup = true },
            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
            text = { Text(L.teams.screen.newGroupChat) },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
        )
    }
    if (newGroup) GroupDialog(onDismiss = { newGroup = false }, onCreated = { newGroup = false; onChat(it) })
    if (needsOpen) NeedsDialog { needsOpen = false }
}

/** One chat of the Teams list: its members' faces, title, how many, the last line and the unread count. */
@Composable
private fun TeamsChatRow(ch: ai.antigem.data.teams.TeamChat, version: Long, onClick: () -> Unit) {
    val last = remember(ch.id, version) { TeamCore.lines(ch.id, 1).lastOrNull() }
    val unread = remember(ch, version) { TeamCore.unread(ch) }
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Row { ch.memberIds.take(3).mapNotNull { TeamCore.member(it) }.forEach { MemberFace(it, 26.dp) } }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(ch.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (unread > 0) Text("$unread", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text("#${ch.memberIds.size}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            last?.let { Text(it.text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun TeamsTasks(onBack: () -> Unit, onTask: (String) -> Unit) {
    val version by TeamCore.version.collectAsState()
    var newTask by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize().statusBarsPadding()) {
        Column(Modifier.fillMaxSize()) {
            TeamsTopBar(title = L.teams.screen.tasks, onBack = onBack) {}
            Box(Modifier.weight(1f)) { TasksList(null, version, onTask) }
        }
        ExtendedFloatingActionButton(
            onClick = { newTask = true },
            icon = { Icon(Icons.Outlined.Add, contentDescription = null) },
            text = { Text(L.teams.screen.newTask) },
            modifier = Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(16.dp)
        )
    }
    if (newTask) NewTaskDialog(onDismiss = { newTask = false }, onCreated = { newTask = false; onTask(it) })
}

@Composable
fun TeamsTopBar(title: String, onBack: () -> Unit, faces: List<Member> = emptyList(), actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = L.teams.screen.back) }
        if (faces.isNotEmpty()) Row(Modifier.padding(end = 8.dp)) { faces.take(3).forEach { MemberFace(it, 26.dp) } }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}

@Composable
private fun ChatsList(members: List<Member>, version: Long, onOpenChat: (TeamSession) -> Unit) {
    val topics = remember(members, version) {
        members.flatMap { m -> TeamCore.dmTopics(m.id).map { m to it } }.sortedByDescending { maxOf(it.second.lastTurnAt, it.second.createdAt) }
    }
    if (topics.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(L.teams.screen.noChatsYetOpenAMember, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 96.dp)) {
        items(topics, key = { it.second.id }) { (m, s) -> TopicRow(m, s, showName = true) { onOpenChat(s) } }
    }
}

@Composable
fun TopicRow(m: Member, s: TeamSession, showName: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        if (showName) {
            MemberFace(m, 36.dp)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(if (showName) m.name else topicTitle(s), style = MaterialTheme.typography.titleSmall, maxLines = 1)
            Text(
                listOfNotNull(if (showName) topicTitle(s) else null, relativeTime(maxOf(s.lastTurnAt, s.createdAt)),
                    if (s.freshCount > 0) L.teams.screen.startedFreshFreshcount(s.freshCount) else null).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
    }
    HorizontalDivider(Modifier.padding(start = if (showName) 64.dp else 16.dp), color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
}

/** A DM topic's name: the chat's own title from its agent, else when it started. */
fun topicTitle(s: TeamSession): String {
    val conv = runCatching { TeamCore.vm.allConversations.value.firstOrNull { it.id == s.nativeChatId } }.getOrNull()
    return conv?.title?.takeIf { it.isNotBlank() && it != "New Chat" && !it.startsWith("◆") } ?: L.teams.screen.chatFromRelativetime(relativeTime(s.createdAt))
}

fun relativeTime(at: Long): String {
    if (at <= 0) return ""
    val d = System.currentTimeMillis() - at
    return when {
        d < 60_000 -> L.teams.screen.justNow
        d < 3_600_000 -> L.teams.screen.valueMinAgo(d / 60_000)
        d < 86_400_000 -> L.teams.screen.valueHAgo(d / 3_600_000)
        else -> L.teams.screen.valueDAgo(d / 86_400_000)
    }
}

@Composable
fun MemberPickDialog(members: List<Member>, onDismiss: () -> Unit, onPick: (Member) -> Unit) {
    androidx.compose.material3.AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.teams.screen.cancel) } },
        title = { Text(L.teams.screen.chatWith) },
        text = {
            if (members.isEmpty()) Text(L.teams.screen.createAMemberFirst)
            else LazyColumn {
                items(members, key = { it.id }) { m ->
                    Row(Modifier.fillMaxWidth().clickable { onPick(m) }.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        MemberFace(m, 36.dp)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(m.name, style = MaterialTheme.typography.titleSmall)
                            Text(listOf(m.role, MemberHealth.agentName(m.agentKind)).filter { it.isNotBlank() }.joinToString(" · "),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    )
}
