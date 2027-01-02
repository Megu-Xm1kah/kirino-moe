package ai.antigem.ui.chat

import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.jarvis.JarvisDriver
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.chat.TrajectoryEngine
import ai.antigem.domain.model.*
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.formatDuration
import ai.antigem.ui.components.rememberReducedMotion
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.withContext

internal data class WorkerTurn(
    val id: String, val started: Long, val tools: Int, val thoughts: Int,
    val running: ToolType?, val thinking: Boolean, val recent: ToolType?, val waiting: String?,
    val durationMs: Long = 0L
)

private const val AGY_POLL_INTERVAL_MS = 2_500L

internal data class WorkerRequest(
    val id: String, val agent: AgentKind, val active: Boolean,
    val started: Long, val revision: Long, val stepCount: Int
)

/** One producer per visible turn, owned by the parent chat's composition. */
internal class WorkerSources(private val scope: CoroutineScope) {
    private class Entry(val state: StateFlow<WorkerTurn?>, val job: Job, var readers: Int = 0)
    private val entries = mutableMapOf<WorkerRequest, Entry>()
    // Only retain counters for an identifiable run. Never retain messages, jobs or backend handles.
    private val recent = object : LinkedHashMap<WorkerRequest, WorkerTurn>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<WorkerRequest, WorkerTurn>): Boolean = size > 32
    }

    fun observe(request: WorkerRequest, upstream: (StateFlow<WorkerTurn?>) -> Flow<WorkerTurn?>): Flow<WorkerTurn?> = flow {
        val entry = synchronized(entries) {
            entries.getOrPut(request) {
                val previous = if (!request.active && request.started > 0L) {
                    val live = request.copy(active = true, revision = 0L, stepCount = 0)
                    (entries[live]?.state?.value ?: recent[live])
                        ?.copy(running = null, thinking = false, waiting = null)
                } else null
                val state = MutableStateFlow(recent[request] ?: previous)
                val job = scope.launch {
                    upstream(state).retryWhen { cause, attempt ->
                        if (cause !is Exception || cause is CancellationException || (!request.active && attempt > 0)) false
                        else {
                            delay(AGY_POLL_INTERVAL_MS)
                            true
                        }
                    }.collect { state.value = it }
                }
                Entry(state, job)
            }.also { it.readers++ }
        }
        try {
            emitAll(entry.state)
        } finally {
            synchronized(entries) {
                if (--entry.readers == 0) {
                    entries.remove(request)
                    if (request.started > 0L || (!request.active && request.revision > 0L)) {
                        val last = entry.state.value
                        if (last == null) recent.remove(request) else recent[request] = last
                    }
                    entry.job.cancel()
                }
            }
        }
    }
}

internal fun shouldFetchAgySteps(rawCount: Int, lastRawCount: Int?, hasCachedTurn: Boolean): Boolean =
    rawCount > 0 && (rawCount != lastRawCount || !hasCachedTurn)

private fun agyTurns(request: WorkerRequest): Flow<WorkerTurn?> = flow {
    val id = request.id
    val remote = listOfNotNull(ChatViewModelHolder.peek(), ChatViewModelHolder.peekFloating())
        .map { it.remoteAgyBackend }.firstOrNull { it.isBoxChat(id) }
    if (remote != null) {
        // A Box conversation must never be queried on the local hub.
        emitAll(remote.messages.map { messages ->
            if (messages.isEmpty() || messages.any { it.conversationId != id }) null
            else workerTurn(id, messages, includeCompleted = !request.active)
        }.flowOn(Dispatchers.Default))
        return@flow
    }
    val hub = AgyHubClient()
    var lastCount: Int? = null
    var current: WorkerTurn? = null
    do {
        val count = if (request.active) withContext(Dispatchers.IO) {
            try {
                hub.getRawStepCount(id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                0
            }
        } else request.stepCount
        if (!request.active || shouldFetchAgySteps(count, lastCount, current != null)) {
            val steps = withContext(Dispatchers.IO) {
                try {
                    hub.getCascadeTrajectorySteps(id).getOrThrow()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
            if (!steps.isNullOrEmpty()) {
                current = withContext(Dispatchers.Default) {
                    val loaded = TrajectoryEngine().ingestStepsDirect(steps, id, cascadeRunning = request.active)
                    workerTurn(id, loaded, includeCompleted = true)
                }
                lastCount = count
                emit(current)
            }
        }
        if (request.active) delay(AGY_POLL_INTERVAL_MS)
    } while (request.active)
}

// Codex and OpenCode can pack many thought blocks into one assistant message.
// Keep only categories and counts. Never pass message text or arguments to the row.
internal fun workerTurn(
    id: String,
    messages: List<ChatMessage>,
    includeCompleted: Boolean = false,
    activeRequest: WorkerRequest? = null,
    knownPrompt: String? = null
): WorkerTurn? {
    val start = messages.indexOfLast {
        it.role == MessageRole.USER && !ai.antigem.data.jarvis.JarvisEvents.isEventMessage(it.content)
    }
    if (start < 0 || messages[start].conversationId != id) return null
    val user = messages[start]
    var thoughts = 0
    var thinking = false
    var streaming = false
    var usageDurationMs = 0L
    val calls = linkedMapOf<String, ToolCall>()
    for (i in start + 1 until messages.size) {
        val message = messages[i]
        if (message.conversationId != id) return null
        if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.TOOL) continue
        for (call in message.toolCalls) {
            if (call.toolType != ToolType.SYSTEM_NOTIFICATION && call.name != "system_notice" &&
                !call.isTurnDiffSummary()) calls[call.id] = call
        }
        if (message.role != MessageRole.ASSISTANT) continue
        streaming = message.isStreaming
        thinking = false
        message.tokenUsage?.durationMs?.takeIf { it > 0L }?.let { usageDurationMs += it }
        val activity = ai.antigem.domain.chat.ChatMarkup.thoughtActivity(message.content, message.thoughtText, streaming || activeRequest?.active == true)
        thoughts += activity.count
        thinking = activity.streaming
    }
    val waiting = when (calls.values.lastOrNull {
        it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE"
    }?.status) {
        "PENDING_APPROVAL" -> AttentionHub.APPROVAL
        "AWAITING_CHOICE" -> AttentionHub.QUESTION
        else -> null
    }
    // History loaders explicitly clear streaming. Busy alone cannot identify the last stored reply.
    val detached = activeRequest != null && activeRequest.active && activeRequest.id == id &&
        (activeRequest.agent == AgentKind.CODEX || activeRequest.agent == AgentKind.OPENCODE) &&
        start < messages.lastIndex && (
            user.id == knownPrompt ||
                (activeRequest.started > 0L && user.createdAt >= activeRequest.started) ||
                (activeRequest.started == 0L && usageDurationMs == 0L && calls.values.lastOrNull()?.status == "RUNNING")
        )
    if (!streaming && waiting == null && !includeCompleted && !detached) return null
    val settled = !streaming && waiting == null && !detached
    // Assistant timestamps can be start times. Only recorded usage gives a transcript duration.
    return WorkerTurn(
        id = user.id,
        started = user.createdAt,
        tools = calls.size,
        thoughts = thoughts,
        running = if (settled) null else calls.values.lastOrNull { it.status == "RUNNING" }?.toolType,
        thinking = if (settled) false else thinking,
        recent = calls.values.lastOrNull()?.takeIf { it.status == "SUCCESS" }?.toolType,
        waiting = waiting,
        durationMs = usageDurationMs
    )
}

internal fun workerAction(turn: WorkerTurn?, step: String?): ToolType? =
    turn?.running ?: when (step) {
        "read" -> ToolType.VIEW_FILE
        "edit" -> ToolType.EDIT_FILE
        "search" -> ToolType.GREP_SEARCH
        "web" -> ToolType.SEARCH_WEB
        "run" -> ToolType.BASH
        "tool", "agent" -> ToolType.UNKNOWN
        else -> null
    }

@Composable
private fun actionLabel(type: ToolType, live: Boolean): String {
    val card = L.components.agentToolCallCard
    val pill = L.chat.stepGroupPill
    return when (type) {
        ToolType.VIEW_FILE -> if (live) pill.reading else card.readFile
        ToolType.EDIT_FILE -> if (live) pill.editing else card.editedFile
        ToolType.LIST_DIR -> if (live) pill.listing else card.listedDirectory
        ToolType.GREP_SEARCH, ToolType.FIND -> if (live) pill.searching else card.searchedCode
        ToolType.SEARCH_WEB -> if (live) pill.searchingWeb else pill.searchedWeb
        ToolType.READ_URL -> if (live) pill.fetching else pill.fetched
        ToolType.MATH -> if (live) pill.evaluating else pill.evaluated
        ToolType.GENERATE_IMAGE -> if (live) card.generatingImage else card.generatedImage
        ToolType.MCP -> if (live) pill.runningMcp else card.ranTool(card.mcpTool)
        ToolType.BASH -> if (live) card.runningTool("bash") else card.ranBash
        else -> if (live) card.runningTool(card.unnamedTool) else card.ranTool(card.unnamedTool)
    }
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun workerTurns(request: WorkerRequest, current: StateFlow<WorkerTurn?>): Flow<WorkerTurn?> {
    if (request.agent == AgentKind.AGY) return agyTurns(request)
    val historyAgent = request.agent == AgentKind.CODEX || request.agent == AgentKind.OPENCODE
    val includeCompleted = !request.active
    fun snapshotTurn(snapshot: List<ChatMessage>): WorkerTurn? =
        workerTurn(request.id, snapshot, includeCompleted, request, current.value?.id)
    return JarvisDriver.workerMessages(request.id, request.agent).flatMapLatest { messages ->
        (messages ?: flowOf(emptyList<ChatMessage>())).flatMapLatest { snapshot ->
            if (snapshot.isNotEmpty() || !historyAgent) {
                flowOf(snapshotTurn(snapshot))
            } else flow {
                // Detached chats have no backend flow after a restart.
                var retryEmpty = true
                do {
                    val history = withContext(Dispatchers.IO) {
                        try {
                            ai.antigem.data.jarvis.JarvisController.readChat(request.id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            emptyList()
                        }
                    }
                    // Empty histories also represent transient RPC failures.
                    if (history.isNotEmpty()) emit(snapshotTurn(history))
                    if (includeCompleted && (history.isNotEmpty() || !retryEmpty)) break
                    retryEmpty = false
                    delay(AGY_POLL_INTERVAL_MS)
                } while (true)
            }
        }
    }.distinctUntilChanged().flowOn(Dispatchers.Default)
}

@Composable
internal fun workerSnapshots(
    session: WorkerSession, workers: List<Conversation>, paused: Boolean
): Map<String, WorkerTurn?> {
    val snapshots = mutableMapOf<String, WorkerTurn?>()
    for (worker in workers) {
        snapshots[worker.id] = key(session.parentId, worker.id, worker.agent) {
            observeWorkerTurn(session, worker, paused)
        }
    }
    return snapshots
}

@Composable
private fun observeWorkerTurn(
    session: WorkerSession,
    worker: Conversation,
    paused: Boolean
): WorkerTurn? {
    val sources = session.sources ?: return null
    if (paused) return null
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if (lifecycle.currentStateFlow.collectAsState().value != Lifecycle.State.RESUMED) return null
    val state = session.activity[worker.id]
    val active = session.busy(worker) || worker.id in session.waiting
    val started = state?.takeIf { !active || it.state == AttentionHub.WORKING || it.isWaiting }?.started ?: 0L
    val request = WorkerRequest(worker.id, worker.agent, active, started,
        if (active) 0L else worker.updatedAt, if (active) 0 else worker.stepCount)
    val source = remember(sources, request) { sources.observe(request) { workerTurns(request, it) } }
    return key(source) {
        source.collectAsStateWithLifecycle(initialValue = null, minActiveState = Lifecycle.State.RESUMED).value
    }
}

@Composable
internal fun workerStatusLabel(
    session: WorkerSession,
    worker: Conversation,
    turn: WorkerTurn?
): Pair<String, Boolean> {
    val state = session.activity[worker.id]
    val busy = session.busy(worker)
    val reason = state?.waiting?.firstOrNull()?.kind ?: turn?.waiting
    val waiting = session.waitingFor(worker, turn)
    val active = busy || waiting
    val running = if (active) workerAction(turn, state?.step?.kind) else null
    val label = when {
        waiting -> when (reason) {
            AttentionHub.APPROVAL -> L.attention.notifier.wantsYourApproval
            AttentionHub.QUESTION -> L.attention.notifier.asksAQuestion
            AttentionHub.PLAN -> L.attention.notifier.planReady
            else -> L.drawer.chatHistoryDrawer.needsYou
        }
        !active -> when (state?.state) {
            AttentionHub.STOPPED -> L.common.stopped
            AttentionHub.FAILED -> L.common.failed
            else -> L.components.localServerOutput.idle
        }
        running != null -> actionLabel(running, true)
        turn?.thinking == true -> L.chat.stepGroupPill.thinking
        turn?.recent != null -> actionLabel(turn.recent, false)
        state?.step?.kind == "plan" -> L.agent.claudeChatBackend.plan
        else -> L.common.working
    }
    return label to waiting
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WorkerActivityRow(
    session: WorkerSession,
    worker: Conversation,
    inline: Boolean,
    turn: WorkerTurn?,
    summoned: Boolean = false,
    configurations: List<ai.antigem.data.chat.WorkerConfig> = emptyList(),
    cardSurface: Color? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val state = session.activity[worker.id]
    val paused = LocalWorkspacePaused.current || LocalStudioReadOnly.current
    val (label, waiting) = workerStatusLabel(session, worker, turn)
    val active = session.busy(worker) || waiting
    val started = turn?.started?.takeIf { it > 0 } ?: state?.started ?: 0L
    val finalDurationMs = (turn?.durationMs?.takeIf { it > 0L })
        ?: state?.let { if (it.ended > it.started && it.started > 0L) it.ended - it.started else 0L }
        ?: 0L
    val colors = MaterialTheme.colorScheme
    val surface = cardSurface ?: if (inline) colors.background else colors.onSurface.copy(alpha = 0.04f).compositeOver(colors.background)
    val style = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant.readableAccentOn(surface))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!inline) WorkerMark(session, worker, 18.dp, waiting)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(if (inline) 7.dp else 4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (inline) WorkerMark(session, worker, 12.dp, waiting)
                Text(
                    worker.title.ifBlank { worker.id },
                    Modifier.weight(1f),
                    maxLines = if (inline) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    style = if (inline) MaterialTheme.typography.labelMedium
                    else MaterialTheme.typography.bodyMedium
                )
                if (active) {
                    if (started > 0 && started <= System.currentTimeMillis()) WorkingClock(started, style, paused)
                } else if (finalDurationMs > 0L) {
                    Text(formatDuration(finalDurationMs), style = style, maxLines = 1)
                }
            }
            val identities = configurations.filter { !inline || it.hasCompactIdentity(worker.title) }.ifEmpty {
                if (inline && worker.modelId.isNotBlank()) listOf(ai.antigem.data.chat.WorkerConfig(model = worker.modelId))
                else emptyList()
            }.filter { !inline || it.hasCompactIdentity(worker.title) }
            if (identities.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                identities.forEach { config ->
                    WorkerIdentity(config, worker.title, surface, compact = inline)
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
              FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
              ) {
                if (summoned) WorkerTimelineBadge(false, surface)
                if (turn != null && (turn.tools > 0 || turn.thoughts > 0)) {
                    val motion = active && !waiting && !paused && !panelOptions().eco && !rememberReducedMotion() &&
                        LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value == Lifecycle.State.RESUMED
                    val green = Color(0xFF16A34A).readableAccentOn(surface)
                    val run = "${worker.id}:${turn.id}"
                    if (turn.tools > 0) LiveCount(run, turn.tools, true, motion, style, green, surface)
                    if (turn.thoughts > 0) LiveCount(run, turn.thoughts, false, motion, style, green, surface)
                }
                Text(
                    label,
                    Modifier.align(Alignment.CenterVertically),
                    style = style,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    color = if (waiting) LocalWindowColors.current.warning.readableAccentOn(surface) else style.color
                )
              }
              trailing?.invoke()
            }
        }
    }
}
