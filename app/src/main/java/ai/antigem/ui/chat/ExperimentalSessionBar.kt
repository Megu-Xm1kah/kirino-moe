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
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlin.math.roundToInt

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
    val open: ((String, Conversation) -> Unit)?
) {
    val byId = workers.associateBy { it.id }

    fun busy(worker: Conversation) =
        (worker.isRunning && (online || worker.agent != AgentKind.AGY)) ||
            (online && (worker.notFullyIdle || worker.hasActivity || worker.id in active))
}

internal val LocalWorkerSession = compositionLocalOf<WorkerSession?> { null }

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
    val active = remember(instances) { instances.mapTo(hashSetOf()) { it.conversationId } }
    return remember(chat.id, workers, online, active, open) {
        WorkerSession(chat.id, workers, online, active, open)
    }
}

@Composable
internal fun ExperimentalSessionBar(vm: ChatViewModel) {
    if (!experimentalLayoutEnabled()) return
    val chat = vm.currentConversation.collectAsStateWithLifecycle().value ?: return
    val session = if (LocalStudioReadOnly.current) workerSession(vm, chat, null)
        else LocalWorkerSession.current ?: return
    if (session.parentId != chat.id) return
    val workers = session.workers
    val onOpenWorker = session.open
    val previewOnly = onOpenWorker == null

    val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val expandable = workers.isNotEmpty() && !keyboard
    var expanded by remember(chat.id, expandable, previewOnly) { mutableStateOf(false) }
    val remote by vm.activeRemoteTarget.collectAsStateWithLifecycle()
    val model by vm.selectedModelId.collectAsStateWithLifecycle()
    val quotas by vm.quotas.collectAsStateWithLifecycle()
    // The VM's AGY quota list belongs to the local hub only.
    val quota = if (model.isBlank() || (remote && chat.agent == AgentKind.AGY)) null
        else quotas.firstOrNull { it.modelId == model }?.pillText
    val context = sessionContextFraction(vm, chat, remote, model)
    val colors = MaterialTheme.colorScheme
    val label = MaterialTheme.typography.labelSmall
    Column(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = expandable && !previewOnly, role = Role.Button) {
                expanded = !expanded
            }.padding(horizontal = 12.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AgentMark(chat.agent, size = 16.dp)
            Text(
                L.chat.experimentalSession, Modifier.weight(1f), color = chat.agent.accent(),
                style = label, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (context != null && context.isFinite() && context >= 0) {
                Text(L.chat.agyChatControls.contextPercent((context * 100).roundToInt()), style = label)
            }
            if (quota != null) {
                Icon(Icons.Outlined.Speed, null, Modifier.size(14.dp), tint = colors.onSurfaceVariant)
                Text(quota, style = label)
            }
            if (workers.isNotEmpty()) {
                val running = workers.count(session::busy)
                val status = L.drawer.chatHistoryDrawer.running
                Text(
                    "${L.chat.experimentalWorkers} $running/${workers.size}",
                    Modifier.semantics { stateDescription = "$status $running" },
                    style = label, color = if (running > 0) colors.primary else colors.onSurfaceVariant
                )
                if (expandable) Icon(
                    if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                    null, Modifier.size(16.dp)
                )
            }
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
                        if (session.busy(worker)) Text(
                            L.drawer.chatHistoryDrawer.running, color = worker.agent.accent(), style = label
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun sessionContextFraction(
    vm: ChatViewModel, chat: Conversation, remote: Boolean, model: String
): Double? {
    return when (chat.agent) {
        AgentKind.CODEX -> {
            val backend = if (remote) vm.remoteCodexBackend else vm.codexBackend
            val readings by backend.contextReadings.collectAsStateWithLifecycle()
            readings[chat.id]?.takeIf { (it.limit ?: 0L) > 0 }?.fraction
        }
        AgentKind.OPENCODE -> {
            val backend = if (remote) vm.remoteOpenCodeBackend else vm.openCodeBackend
            val reading by backend.sessionContext.collectAsStateWithLifecycle()
            reading?.takeIf { it.first == chat.id }?.second?.takeIf { it.limit > 0 }?.fraction
        }
        AgentKind.AGY -> {
            val readings = if (remote) vm.remoteAgyBackend.contextUsage else vm.agyBackend.contextUsage
            val reading by readings.collectAsStateWithLifecycle()
            val usage = reading?.takeIf { it.conversationId == chat.id }?.usage ?: return null
            val models by vm.enabledModels.collectAsStateWithLifecycle()
            val limit = models.firstOrNull { !remote && it.id == model && it.contextLimit > 0 }
                ?.contextLimit ?: usage.max_context_tokens
            if (limit > 0 && usage.estimated_tokens_used >= 0)
                usage.estimated_tokens_used.toDouble() / limit else null
        }
        AgentKind.CLAUDE -> {
            val usage by vm.claudeBackend.contextUsage.collectAsStateWithLifecycle()
            usage?.takeIf { it.maxTokens > 0 }?.percentage?.div(100.0)
        }
        AgentKind.DSH -> {
            val info by vm.dshBackend.contextInfo.collectAsStateWithLifecycle()
            if (info.tokens > 0 && info.window > 0) info.tokens.toDouble() / info.window else null
        }
        AgentKind.LOCAL -> {
            val status by vm.localBackend.status.collectAsStateWithLifecycle()
            val used by vm.localBackend.contextUsed.collectAsStateWithLifecycle()
            val limit = status?.models?.firstOrNull { it.installed && it.id == model }?.context
            if (used > 0 && limit != null && limit > 0) used.toDouble() / limit else null
        }
    }
}
