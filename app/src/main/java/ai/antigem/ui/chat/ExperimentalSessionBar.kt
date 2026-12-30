package ai.antigem.ui.chat

import ai.antigem.data.preferences.SummonedChatLinks
import ai.antigem.data.preferences.TrashedChats
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.rememberReducedMotion
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassEmpty
import ai.antigem.data.attention.AttentionHub
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

internal fun showCoreButton(items: List<String>, native: Boolean, gestureDisabled: Boolean, talkBack: Boolean) =
    if (native) gestureDisabled || talkBack else "core" in items

internal fun chatHeaderShortcuts(
    items: List<String>, native: Boolean, notes: Boolean = true, files: Boolean = true
) = items.filter { id ->
    when (id) {
        "newchat", "ide", "terminal", "browser", "more" -> true
        "notes" -> notes
        "files" -> files
        "run" -> native
        else -> false // Core has a separate button when needed.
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
    val colors = MaterialTheme.colorScheme
    val reduced = rememberReducedMotion() || LocalWorkspacePaused.current
    val target = if (expanded) 180f else 0f
    val angle = if (reduced) target else animateFloatAsState(target, label = "Workers").value
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 4.dp),
        shape = RoundedCornerShape(20.dp),
        color = colors.surfaceContainerHigh,
        shadowElevation = 4.dp,
        border = BorderStroke(1.dp, colors.outlineVariant)
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().then(
                    if (expandable) Modifier.heightIn(min = 52.dp).clickable(
                        role = Role.Button,
                        onClickLabel = if (expanded) L.common.collapse else L.common.expand
                    ) { expanded = !expanded } else Modifier
                ).padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(Icons.Default.Groups, null, Modifier.size(22.dp), tint = colors.primary)
                Text(
                    L.chat.experimentalWorkers, Modifier.weight(1f),
                    style = if (keyboard) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis
                )
                if (running > 0) WorkerStatus(false, running)
                if (waiting > 0) WorkerStatus(true, waiting)
                if (expandable) Icon(
                    Icons.Default.KeyboardArrowDown, null, Modifier.size(24.dp).rotate(angle)
                )
            }
            if (expandable) {
                AnimatedVisibility(
                    visible = expanded,
                    enter = if (reduced) EnterTransition.None else fadeIn() + expandVertically(),
                    exit = if (reduced) ExitTransition.None else fadeOut() + shrinkVertically()
                ) {
                    Column {
                        HorizontalDivider(color = colors.outlineVariant)
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 192.dp)) {
                            items(workers, key = { it.id }) { worker ->
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 56.dp)
                                        .clickable(enabled = expanded, role = Role.Button) {
                                            if (vm.currentConversation.value?.id == chat.id) {
                                                expanded = false
                                                onOpenWorker?.invoke(chat.id, worker)
                                            }
                                        }.padding(horizontal = 14.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                                ) {
                                    WorkerMark(session, worker, 32.dp)
                                    Text(
                                        worker.title.ifBlank { worker.id }, Modifier.weight(1f),
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium, maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    WorkerStatus(worker.id in session.waiting)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun WorkerStatus(waiting: Boolean, count: Int? = null) {
    val label = if (waiting) L.jarvis.commandCenter.waitingForYou else L.drawer.chatHistoryDrawer.running
    val colors = MaterialTheme.colorScheme
    val tint = (if (waiting) Color(0xFFFFC857) else colors.primary)
        .readableAccentOn(colors.surfaceContainerHigh)
    Row(
        Modifier.clearAndSetSemantics {
            contentDescription = if (count == null) label else "$label $count"
        },
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (waiting) {
            Icon(Icons.Default.HourglassEmpty, null, Modifier.size(18.dp), tint = tint)
        } else if (count != null) {
            if (rememberReducedMotion() || LocalWorkspacePaused.current) {
                CircularProgressIndicator(progress = { 0.75f }, modifier = Modifier.size(16.dp),
                    color = tint, strokeWidth = 2.dp, trackColor = Color.Transparent)
            } else {
                CircularProgressIndicator(Modifier.size(16.dp), color = tint, strokeWidth = 2.dp)
            }
        }
        Text(
            count?.toString() ?: label, Modifier.widthIn(max = 100.dp),
            style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold,
            color = tint, maxLines = 2, overflow = TextOverflow.Ellipsis
        )
    }
}
