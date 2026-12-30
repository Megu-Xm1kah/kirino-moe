package ai.antigem.ui.chat

import ai.antigem.data.preferences.SummonedChatLinks
import ai.antigem.data.preferences.TrashedChats
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.accent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import ai.antigem.data.attention.AttentionHub
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun chatHeaderShortcuts(
    items: List<String>, native: Boolean, notes: Boolean = true, files: Boolean = true
) = items.filter { id ->
    when (id) {
        "newchat", "ide", "terminal", "browser", "more" -> true
        "notes" -> notes
        "files" -> files
        "run" -> native
        else -> false // Core has a separate floating-window button and native gesture.
    }
}

internal fun sessionWorkers(
    parentId: String,
    chats: List<Conversation>,
    summoned: Map<String, String>,
    trashed: Set<String>
): List<Conversation> {
    val byId = chats.associateBy { it.id }
    if (parentId !in byId || parentId in trashed) return emptyList()
    return byId.values.filter { chat ->
        val native = chat.parentConversationId?.takeIf { it != chat.id && it in byId }
        chat.id != parentId && !chat.archived && chat.id !in trashed &&
            (native ?: summoned[chat.id]) == parentId
    }
}

internal class WorkerSession(
    val parentId: String,
    val workers: List<Conversation>,
    private val online: Boolean,
    private val active: Set<String?>,
    val open: ((String, Conversation) -> Unit)?,
    val waiting: Set<String> = emptySet()
) {
    val byId = workers.associateBy { it.id }
    val activeWorkers = workers.filter { it.id in waiting || busy(it) }

    fun busy(worker: Conversation) =
        worker.id !in waiting && ((worker.isRunning && (online || worker.agent != AgentKind.AGY)) ||
            (online && (worker.notFullyIdle || worker.hasActivity || worker.id in active)))

    fun readOnly(): WorkerSession =
        if (open == null) this else WorkerSession(parentId, workers, online, active, null, waiting)
}

internal val LocalWorkerSession = compositionLocalOf<WorkerSession?> { null }
internal val LocalStudioWorkerSession = compositionLocalOf<WorkerSession?> { null }

@Composable
internal fun workerSession(vm: ChatViewModel, chat: Conversation, open: ((String, Conversation) -> Unit)?): WorkerSession {
    val chats by vm.conversations.collectAsStateWithLifecycle()
    val jarvis by vm.jarvisConversations.collectAsStateWithLifecycle()
    val links by SummonedChatLinks.links.collectAsStateWithLifecycle()
    val trash by TrashedChats.entries.collectAsStateWithLifecycle()
    val workers = remember(chat.id, chats, jarvis, links, trash) {
        sessionWorkers(chat.id, chats + jarvis, links, trash.mapTo(mutableSetOf()) { it.id })
    }
    val online = vm.systemConnectionState.collectAsStateWithLifecycle().value.isHubOnline
    val instances by vm.activeInstances.collectAsStateWithLifecycle()
    val active = remember(instances) {
        instances.filter { it.isBusy }.mapTo(hashSetOf()) { it.conversationId }
    }
    val attention by AttentionHub.chats.collectAsStateWithLifecycle()
    val waiting = remember(workers, attention) {
        workers.filter { worker ->
            attention[worker.id]?.let { it.agent == worker.agent && it.isWaiting } == true
        }.mapTo(hashSetOf()) { it.id }
    }
    return remember(chat.id, workers, online, active, open, waiting) {
        WorkerSession(chat.id, workers, online, active, open, waiting)
    }
}

@Composable
internal fun ActiveWorkerStrip(vm: ChatViewModel, previewSession: WorkerSession? = null) {
    val chat = vm.currentConversation.collectAsStateWithLifecycle().value ?: return
    val studio = LocalStudioReadOnly.current
    val session = if (studio) {
        previewSession ?: LocalStudioWorkerSession.current ?: workerSession(vm, chat, null)
    } else {
        LocalWorkerSession.current ?: return
    }
    if (session.parentId != chat.id) return
    val workers = session.activeWorkers
    if (workers.isEmpty()) return
    val onOpenWorker = if (studio) null else session.open
    val previewOnly = onOpenWorker == null
    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val expandable = !keyboard && !previewOnly
    var expanded by remember(chat.id, expandable) { mutableStateOf(false) }
    val waiting = workers.count { it.id in session.waiting }
    val running = workers.size - waiting
    val label = MaterialTheme.typography.labelSmall
    val tint = MaterialTheme.colorScheme.primary
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().then(
                if (expandable) Modifier.heightIn(min = 48.dp).clickable(role = Role.Button) {
                    expanded = !expanded
                } else Modifier
            ).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(L.chat.experimentalWorkers, style = label, modifier = Modifier.weight(1f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (running > 0) Text("${L.drawer.chatHistoryDrawer.running} $running", style = label, color = tint)
            if (waiting > 0) Text("${L.jarvis.commandCenter.waitingForYou} $waiting", style = label, color = tint)
            if (expandable) Icon(
                if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                null, Modifier.size(16.dp)
            )
        }
        if (expanded && !previewOnly) {
            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 192.dp)) {
                items(workers, key = { it.id }) { worker ->
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable {
                            if (vm.currentConversation.value?.id == chat.id) {
                                expanded = false
                                onOpenWorker?.invoke(chat.id, worker)
                            }
                        }.padding(horizontal = 14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AgentMark(worker.agent, size = 18.dp)
                        Text(
                            worker.title.ifBlank { worker.id }, Modifier.weight(1f),
                            style = MaterialTheme.typography.bodySmall, maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            if (worker.id in session.waiting) L.jarvis.commandCenter.waitingForYou
                            else L.drawer.chatHistoryDrawer.running,
                            color = worker.agent.accent(), style = label
                        )
                    }
                }
            }
        }
    }
}
