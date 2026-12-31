package ai.antigem.ui.chat

import ai.antigem.data.preferences.SummonedChatLinks
import ai.antigem.data.preferences.TrashedChats
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.HourglassEmpty
import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.chat.ChatMcp
import ai.antigem.data.chat.WorkerConfig
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
    trashed: Set<String>,
    aliases: Map<String, String> = emptyMap()
): List<Conversation> {
    if (aliases.isNotEmpty()) {
        // Prefer a confirmed row over the draft during the list handoff.
        val canonical = chats.sortedBy { it.id !in aliases }.map { chat ->
            chat.copy(id = aliases.workerId(chat.id),
                parentConversationId = chat.parentConversationId?.let(aliases::workerId))
        }
        val links = summoned.entries.sortedBy { it.key !in aliases }.associate {
            aliases.workerId(it.key) to aliases.workerId(it.value)
        }
        return sessionWorkers(aliases.workerId(parentId), canonical, links, trashed.mapTo(hashSetOf(), aliases::workerId))
    }
    val byId = chats.associateBy { it.id }
    if (parentId !in byId || parentId in trashed) return emptyList()
    return byId.values.filter { chat ->
        val native = chat.parentConversationId?.takeIf { it != chat.id && it in byId }
        chat.id.isNotBlank() && chat.id != parentId && !chat.archived && chat.id !in trashed &&
            (native ?: summoned[chat.id]) == parentId
    }
}

internal class WorkerSession(
    val parentId: String,
    val workers: List<Conversation>,
    private val online: Boolean,
    private val active: Set<String?>,
    val open: ((String, Conversation) -> Unit)?,
    waiting: Set<String> = emptySet(),
    activity: Map<String, AttentionHub.ChatState> = emptyMap(),
    val sources: WorkerSources? = null
) {
    val byId = workers.associateBy { it.id }
    val activity = activity.filter { (id, state) ->
        val worker = byId[id]
        worker != null && state.id == id && state.agent == worker.agent &&
            !(worker.isRunning && state.ended > 0L && worker.updatedAt > state.ended)
    }
    private val settled = this.activity.filterValues {
        it.state == AttentionHub.DONE || it.state == AttentionHub.STOPPED || it.state == AttentionHub.FAILED
    }.keys
    val waiting = (waiting + this.activity.filterValues { it.isWaiting }.keys).intersect(byId.keys) - settled
    val activeWorkers = byId.values.filter { it.id in this.waiting || busy(it) }

    fun busy(worker: Conversation): Boolean {
        if (worker.id in waiting || worker.id in settled || (!online && worker.agent == AgentKind.AGY)) return false
        return activity[worker.id]?.state == AttentionHub.WORKING || worker.isRunning ||
            (online && (worker.notFullyIdle || worker.hasActivity || worker.id in active))
    }

    fun waitingFor(worker: Conversation, turn: WorkerTurn?): Boolean =
        worker.id in waiting || (busy(worker) && turn?.waiting != null)

    fun totals(group: List<Conversation>, turns: Map<String, WorkerTurn?>): WorkerTotals {
        var running = 0
        var pending = 0
        var tools = 0
        var thoughts = 0
        val seen = hashSetOf<String>()
        for (item in group) {
            val worker = byId[item.id] ?: continue
            if (!seen.add(worker.id)) continue
            val turn = turns[worker.id]
            if (waitingFor(worker, turn)) pending++ else if (busy(worker)) running++
            tools += turn?.tools ?: 0
            thoughts += turn?.thoughts ?: 0
        }
        return WorkerTotals(running, pending, tools, thoughts)
    }

    fun readOnly(): WorkerSession =
        if (open == null) this else WorkerSession(parentId, workers, online, active, null, waiting, activity, sources)
}

internal data class WorkerTotals(val running: Int, val waiting: Int, val tools: Int, val thoughts: Int)

internal val LocalWorkerSession = compositionLocalOf<WorkerSession?> { null }
internal val LocalStudioWorkerSession = compositionLocalOf<WorkerSession?> { null }

@Composable
internal fun workerSession(vm: ChatViewModel, chat: Conversation, open: ((String, Conversation) -> Unit)?): WorkerSession {
    val chats by vm.conversations.collectAsStateWithLifecycle()
    val jarvis by vm.jarvisConversations.collectAsStateWithLifecycle()
    val links by SummonedChatLinks.links.collectAsStateWithLifecycle()
    val trash by TrashedChats.entries.collectAsStateWithLifecycle()
    val aliases by ChatMcp.workerAliases.collectAsStateWithLifecycle()
    val workers = remember(chat.id, chats, jarvis, links, trash, aliases) {
        sessionWorkers(chat.id, chats + jarvis, links, trash.mapTo(mutableSetOf()) { it.id }, aliases)
    }
    val online = vm.systemConnectionState.collectAsStateWithLifecycle().value.isHubOnline
    val instances by vm.activeInstances.collectAsStateWithLifecycle()
    val active = remember(instances, aliases) {
        instances.filter { it.isBusy }.mapTo(hashSetOf()) { it.conversationId?.let(aliases::workerId) }
    }
    val attention by AttentionHub.chats.collectAsStateWithLifecycle()
    val activity = remember(workers, attention) {
        workers.mapNotNull { worker ->
            attention[worker.id]?.takeIf {
                it.agent == worker.agent
            }?.let { worker.id to it }
        }.toMap()
    }
    val scope = rememberCoroutineScope()
    val sources = remember(chat.id, scope) { WorkerSources(scope) }
    return remember(chat.id, workers, online, active, open, activity, sources) {
        WorkerSession(chat.id, workers, online, active, open, activity = activity, sources = sources)
    }
}

@Composable
private fun observedWorkerConfig(vm: ChatViewModel, worker: Conversation): WorkerConfig {
    val backend = ChatMcp.workerBackend(vm, worker)
    val config = remember(vm, worker.id, worker.agent, worker.modelId, backend) {
        ChatMcp.liveWorkerConfig(vm, worker, backend)
    }
    return key(config) {
        config.collectAsStateWithLifecycle(initialValue = WorkerConfig(model = worker.modelId)).value
    }
}

@OptIn(ExperimentalLayoutApi::class)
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
    val singleDirectOpen = workers.size == 1 && !keyboard && onOpenWorker != null
    val expandable = workers.size > 1 && !keyboard && !previewOnly
    var expanded by remember(chat.id, expandable) { mutableStateOf(false) }
    val colors = MaterialTheme.colorScheme
    val stripSurface = colors.onSurface.copy(alpha = 0.04f).compositeOver(colors.background)
    val mutedStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant.readableAccentOn(stripSurface))
    val warningTint = LocalWindowColors.current.warning.readableAccentOn(stripSurface)
    val greenTint = Color(0xFF16A34A).readableAccentOn(stripSurface)
    val paused = LocalWorkspacePaused.current || studio
    val reduced = reduceWorkerMotion()
    val talkBack = LocalTalkBackOn.current
    val target = if (expanded) 180f else 0f
    val angle = if (reduced) target else animateFloatAsState(target, label = "Workers").value

    val snapshots = workerSnapshots(session, workers, paused)
    val (running, waiting, totalTools, totalThoughts) = session.totals(workers, snapshots)

    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 3.dp),
        shape = RoundedCornerShape(12.dp),
        color = stripSurface,
        shadowElevation = 0.dp,
        border = BorderStroke(0.75.dp, colors.outlineVariant.copy(alpha = 0.55f))
    ) {
        Column {
            val headerModifier = Modifier
                .fillMaxWidth()
                .then(
                    when {
                        singleDirectOpen -> Modifier
                            .a11yMinTouchTarget(talkBack)
                            .heightIn(min = 38.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = workers.first().title.ifBlank { workers.first().id }
                            ) {
                                if (vm.currentConversation.value?.id == chat.id) {
                                    onOpenWorker?.invoke(chat.id, workers.first())
                                }
                            }
                        expandable -> Modifier
                            .a11yMinTouchTarget(talkBack)
                            .heightIn(min = 38.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (expanded) L.common.collapse else L.common.expand
                            ) { expanded = !expanded }
                        else -> Modifier.heightIn(min = 36.dp)
                    }
                )
                .padding(horizontal = 12.dp, vertical = 6.dp)

            if (expanded) {
                // Zero-redundancy expanded header: full worker details are directly below.
                Row(
                    headerModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        Icons.Default.Groups,
                        null,
                        Modifier.size(16.dp),
                        tint = colors.primary.readableAccentOn(stripSurface)
                    )
                    Text(
                        L.chat.experimentalWorkers,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        workers.size.toString(),
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(colors.onSurface.copy(alpha = 0.08f))
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = mutedStyle.color,
                        maxLines = 1
                    )
                    if (expandable) {
                        Icon(
                            Icons.Default.KeyboardArrowDown,
                            null,
                            Modifier.size(18.dp).rotate(angle),
                            tint = mutedStyle.color
                        )
                    }
                }
            } else {
                if (workers.size == 1) {
                val single = workers.first()
                val singleTurn = snapshots[single.id]
                val (actionText, isWaiting) = workerStatusLabel(session, single, singleTurn)
                val singleStarted = singleTurn?.started?.takeIf { it > 0L }
                    ?: session.activity[single.id]?.started ?: 0L
                val liveMotion = !isWaiting && !paused && !reduced &&
                    LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value == Lifecycle.State.RESUMED
                Row(
                    headerModifier,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = if (keyboard) Alignment.CenterVertically else Alignment.Top
                ) {
                    key(chat.id, single.id) { WorkerMark(session, single, 18.dp, isWaiting) }
                    if (keyboard) {
                        Text(
                            single.title.ifBlank { single.id },
                            Modifier.weight(1f),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            actionText,
                            Modifier.widthIn(max = 110.dp),
                            style = mutedStyle,
                            color = if (isWaiting) warningTint else mutedStyle.color,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (singleStarted > 0L && singleStarted <= System.currentTimeMillis()) {
                            WorkingClock(singleStarted, mutedStyle, paused)
                        }
                    } else {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    single.title.ifBlank { single.id },
                                    Modifier.weight(1f),
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (singleStarted > 0L && singleStarted <= System.currentTimeMillis()) {
                                    WorkingClock(singleStarted, mutedStyle, paused)
                                }
                                if (singleDirectOpen) {
                                    Icon(
                                        Icons.AutoMirrored.Filled.KeyboardArrowRight,
                                        null,
                                        Modifier.size(18.dp),
                                        tint = mutedStyle.color
                                    )
                                }
                            }
                            FlowRow(
                                Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(3.dp)
                            ) {
                                WorkerIdentity(observedWorkerConfig(vm, single),
                                    single.title, stripSurface, compact = false)
                                if (singleTurn != null && (singleTurn.tools > 0 || singleTurn.thoughts > 0)) {
                                    val run = "${single.id}:${singleTurn.id}"
                                    if (singleTurn.tools > 0) {
                                        LiveCount(run, singleTurn.tools, true, liveMotion, mutedStyle, greenTint, stripSurface)
                                    }
                                    if (singleTurn.thoughts > 0) {
                                        LiveCount(run, singleTurn.thoughts, false, liveMotion, mutedStyle, greenTint, stripSurface)
                                    }
                                }
                                Text(
                                    actionText,
                                    Modifier.align(Alignment.CenterVertically),
                                    style = mutedStyle,
                                    color = if (isWaiting) warningTint else mutedStyle.color,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            } else {
                // Multi-worker collapsed dock: faithful spinning marks + aggregate counts + lead action + clock.
                val longestStarted = workers.mapNotNull { w ->
                    snapshots[w.id]?.started?.takeIf { it > 0L }
                        ?: session.activity[w.id]?.started?.takeIf { it > 0L }
                }.minOrNull() ?: 0L
                val lead = workers.firstOrNull { session.waitingFor(it, snapshots[it.id]) }
                    ?: workers.firstOrNull { snapshots[it.id]?.running != null || snapshots[it.id]?.thinking == true }
                    ?: workers.first()
                val leadTurn = snapshots[lead.id]
                val (leadAction, leadWaiting) = workerStatusLabel(session, lead, leadTurn)

                if (keyboard) {
                    FlowRow(
                        headerModifier,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            Modifier
                                .widthIn(max = 136.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            WorkerMarks(session, workers, snapshots, 15.dp)
                        }
                        if (running > 0) WorkerCountBadge(false, running, stripSurface)
                        if (waiting > 0) WorkerCountBadge(true, waiting, stripSurface)
                        if (totalTools > 0) {
                            LiveCount("dock_tools_${chat.id}", totalTools, true, false, mutedStyle, greenTint, stripSurface)
                        }
                        if (totalThoughts > 0) {
                            LiveCount("dock_thoughts_${chat.id}", totalThoughts, false, false, mutedStyle, greenTint, stripSurface)
                        }
                        if (longestStarted > 0L && longestStarted <= System.currentTimeMillis()) {
                            WorkingClock(longestStarted, mutedStyle, paused)
                        }
                    }
                } else {
                    Column(headerModifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Row(
                                Modifier
                                    .widthIn(max = 152.dp)
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(3.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                WorkerMarks(session, workers, snapshots, 16.dp)
                            }
                            if (running > 0) WorkerCountBadge(false, running, stripSurface)
                            if (waiting > 0) WorkerCountBadge(true, waiting, stripSurface)
                            if (longestStarted > 0L && longestStarted <= System.currentTimeMillis()) {
                                WorkingClock(longestStarted, mutedStyle, paused)
                            }
                            if (expandable) {
                                Icon(
                                    Icons.Default.KeyboardArrowDown,
                                    null,
                                    Modifier.size(18.dp).rotate(angle),
                                    tint = mutedStyle.color
                                )
                            }
                        }
                        FlowRow(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(3.dp)
                        ) {
                            if (totalTools > 0) {
                                LiveCount("dock_tools_${chat.id}", totalTools, true, false, mutedStyle, greenTint, stripSurface)
                            }
                            if (totalThoughts > 0) {
                                LiveCount("dock_thoughts_${chat.id}", totalThoughts, false, false, mutedStyle, greenTint, stripSurface)
                            }
                            val leadTitle = lead.title.takeIf { it.isNotBlank() }
                            val snippet = if (leadTitle != null) "$leadTitle · $leadAction" else leadAction
                            Text(
                                snippet,
                                Modifier.align(Alignment.CenterVertically),
                                style = mutedStyle,
                                color = if (leadWaiting) warningTint else mutedStyle.color,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                }
            }
            if (expandable) {
                AnimatedVisibility(
                    visible = expanded,
                    enter = if (reduced) EnterTransition.None else fadeIn() + expandVertically(),
                    exit = if (reduced) ExitTransition.None else fadeOut() + shrinkVertically()
                ) {
                    Column {
                        HorizontalDivider(thickness = 0.5.dp, color = colors.outlineVariant.copy(alpha = 0.45f))
                        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 192.dp)) {
                            itemsIndexed(workers, key = { _, worker -> "${chat.id}:${worker.id}" }) { index, worker ->
                                if (index > 0) {
                                    HorizontalDivider(
                                        thickness = 0.5.dp,
                                        color = colors.outlineVariant.copy(alpha = 0.28f),
                                        modifier = Modifier.padding(horizontal = 12.dp)
                                    )
                                }
                                Row(
                                    Modifier.fillMaxWidth().heightIn(min = 44.dp)
                                        .clickable(enabled = expanded, role = Role.Button) {
                                            if (vm.currentConversation.value?.id == chat.id) {
                                                expanded = false
                                                onOpenWorker?.invoke(chat.id, worker)
                                            }
                                        }.padding(horizontal = 12.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    WorkerActivityRow(session, worker, inline = false, turn = snapshots[worker.id],
                                        configurations = listOf(observedWorkerConfig(vm, worker)))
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
internal fun WorkerCountBadge(waiting: Boolean, count: Int, surface: Color) {
    val label = if (waiting) L.jarvis.commandCenter.waitingForYou else L.drawer.chatHistoryDrawer.running
    val colors = MaterialTheme.colorScheme
    val tint = (if (waiting) Color(0xFFFFC857) else colors.primary).readableAccentOn(surface)
    val animateDot = !waiting && !reduceWorkerMotion()
    val pulse = if (animateDot) {
        rememberInfiniteTransition(label = "worker_status_dot").animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1000, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "worker_status_pulse"
        ).value
    } else 1f
    val badgeText = when {
        waiting -> "$count ${L.drawer.chatHistoryDrawer.needsYou.lowercase()}"
        else -> "$count ${L.drawer.chatHistoryDrawer.running.lowercase()}"
    }
    Row(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(tint.copy(alpha = 0.12f))
            .padding(horizontal = 7.dp, vertical = 2.dp)
            .clearAndSetSemantics {
                contentDescription = "$label $count"
            },
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (waiting) {
            Icon(Icons.Default.HourglassEmpty, null, Modifier.size(12.dp), tint = tint)
        } else {
            Box(Modifier.size(10.dp), contentAlignment = Alignment.Center) {
                Box(
                    Modifier
                        .size(10.dp)
                        .graphicsLayer {
                            val s = if (animateDot) 0.75f + 0.35f * pulse else 1f
                            scaleX = s
                            scaleY = s
                        }
                        .clip(CircleShape)
                        .background(tint.copy(alpha = if (animateDot) 0.28f * pulse else 0.22f))
                )
                Box(
                    Modifier
                        .size(5.5.dp)
                        .clip(CircleShape)
                        .background(tint)
                )
            }
        }
        Text(
            badgeText,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            color = tint,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}
