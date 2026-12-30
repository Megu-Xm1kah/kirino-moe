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
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal data class WorkerTurn(
    val id: String, val started: Long, val tools: Int, val thoughts: Int,
    val running: ToolType?, val thinking: Boolean, val recent: ToolType?, val waiting: String?,
    val durationMs: Long = 0L
)

private const val WORKER_CACHE_LIMIT = 256
private const val AGY_POLL_INTERVAL_MS = 2_500L
private const val AGY_DEDUP_WINDOW_MS = 2_000L
private val thoughtMarker = Regex("<!-- thought(:streaming)?(?::[0-9]+)? -->")
private val cacheLock = Any()
private val workerTurnCache = object : LinkedHashMap<String, WorkerTurn>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WorkerTurn>): Boolean =
        size > WORKER_CACHE_LIMIT
}
private val agyLastRawStepCount = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean =
        size > WORKER_CACHE_LIMIT
}
private val agyLastPollMs = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>): Boolean =
        size > WORKER_CACHE_LIMIT
}
private val agySettledFetched = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>): Boolean =
        size > WORKER_CACHE_LIMIT
}
private val agyWorkerMutexes = object : LinkedHashMap<String, Mutex>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Mutex>): Boolean =
        size > WORKER_CACHE_LIMIT
}
private val _workerTurnSnapshots = MutableStateFlow<Map<String, WorkerTurn>>(emptyMap())
internal val workerTurnSnapshots: StateFlow<Map<String, WorkerTurn>> = _workerTurnSnapshots.asStateFlow()

internal fun shouldFetchAgySteps(rawCount: Int, lastRawCount: Int?, hasCachedTurn: Boolean): Boolean =
    rawCount > 0 && (rawCount != lastRawCount || !hasCachedTurn)

private fun cachedWorkerTurn(workerId: String): WorkerTurn? =
    synchronized(cacheLock) { workerTurnCache[workerId] }

private fun agyMutex(workerId: String): Mutex = synchronized(cacheLock) {
    agyWorkerMutexes.getOrPut(workerId) { Mutex() }
}

private fun cacheWorkerTurn(workerId: String, turn: WorkerTurn) {
    synchronized(cacheLock) {
        val prev = workerTurnCache.put(workerId, turn)
        if (prev == turn &&
            _workerTurnSnapshots.value[workerId] == turn &&
            _workerTurnSnapshots.value.size == workerTurnCache.size
        ) return
        _workerTurnSnapshots.value = LinkedHashMap(workerTurnCache)
    }
}

private suspend fun pollActiveAgyWorker(workerId: String) {
    val mutex = agyMutex(workerId)
    if (!mutex.tryLock()) return
    try {
        val prevRawCount: Int?
        val hasCachedTurn: Boolean
        synchronized(cacheLock) {
            agySettledFetched.remove(workerId)
            val now = android.os.SystemClock.elapsedRealtime()
            val lastPoll = agyLastPollMs[workerId] ?: 0L
            if ((now - lastPoll) < AGY_DEDUP_WINDOW_MS) return
            agyLastPollMs[workerId] = now
            prevRawCount = agyLastRawStepCount[workerId]
            hasCachedTurn = workerTurnCache[workerId] != null
        }
        val computed = withContext(Dispatchers.IO) {
            val hub = AgyHubClient()
            val rawCount = try {
                hub.getRawStepCount(workerId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                0
            }
            if (!shouldFetchAgySteps(rawCount, prevRawCount, hasCachedTurn)) return@withContext null
            val steps = try {
                hub.getCascadeTrajectorySteps(workerId).getOrThrow()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                return@withContext null
            }
            if (steps.isEmpty()) return@withContext null
            val loaded = TrajectoryEngine().ingestStepsDirect(steps, workerId, cascadeRunning = true)
            val turn = workerTurn(workerId, loaded, includeCompleted = true)
            rawCount to turn
        }
        if (computed != null) {
            val (rawCount, turn) = computed
            synchronized(cacheLock) {
                agyLastRawStepCount[workerId] = rawCount
            }
            if (turn != null) {
                cacheWorkerTurn(workerId, turn)
            }
        }
    } finally {
        mutex.unlock()
    }
}

private suspend fun fetchSettledAgyWorker(workerId: String, stepCount: Int) {
    val mutex = agyMutex(workerId)
    mutex.withLock {
        val alreadyFetched = synchronized(cacheLock) {
            agySettledFetched[workerId] == stepCount
        }
        if (alreadyFetched) return
        val steps = withContext(Dispatchers.IO) {
            try {
                AgyHubClient().getCascadeTrajectorySteps(workerId).getOrThrow()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                null
            }
        } ?: return
        val turn = if (steps.isNotEmpty()) {
            withContext(Dispatchers.Default) {
                val loaded = TrajectoryEngine().ingestStepsDirect(steps, workerId, cascadeRunning = false)
                workerTurn(workerId, loaded, includeCompleted = true)
            }
        } else null
        synchronized(cacheLock) {
            agySettledFetched[workerId] = stepCount
            if (steps.isNotEmpty()) {
                agyLastRawStepCount[workerId] = steps.size
            }
        }
        if (turn != null) {
            cacheWorkerTurn(workerId, turn)
        }
    }
}

// Codex and OpenCode can pack many thought blocks into one assistant message.
// Keep only categories and counts. Never pass message text or arguments to the row.
internal fun workerTurn(
    id: String,
    messages: List<ChatMessage>,
    includeCompleted: Boolean = false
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
    var lastTimestamp = user.createdAt
    val calls = linkedMapOf<String, ToolCall>()
    for (i in start + 1 until messages.size) {
        val message = messages[i]
        if (message.conversationId != id) return null
        if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.TOOL) continue
        if (message.createdAt > lastTimestamp) lastTimestamp = message.createdAt
        for (call in message.toolCalls) {
            if (call.toolType != ToolType.SYSTEM_NOTIFICATION && call.name != "system_notice") calls[call.id] = call
        }
        if (message.role != MessageRole.ASSISTANT) continue
        streaming = message.isStreaming
        thinking = false
        message.tokenUsage?.durationMs?.takeIf { it > 0L }?.let { usageDurationMs += it }
        var blocks = 0
        for (marker in thoughtMarker.findAll(message.content)) {
            blocks++
            thinking = streaming && marker.groups[1] != null
        }
        thoughts += if (blocks == 0 && !message.thoughtText.isNullOrBlank()) 1 else blocks
    }
    val waiting = when (calls.values.lastOrNull {
        it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE"
    }?.status) {
        "PENDING_APPROVAL" -> AttentionHub.APPROVAL
        "AWAITING_CHOICE" -> AttentionHub.QUESTION
        else -> null
    }
    // A pending request can pause streaming. Otherwise reject the previous completed reply unless requested.
    if (!streaming && waiting == null && !includeCompleted) return null
    val settled = !streaming && waiting == null
    val durationMs = when {
        usageDurationMs > 0L -> usageDurationMs
        user.createdAt > 0 && lastTimestamp > user.createdAt -> lastTimestamp - user.createdAt
        else -> 0L
    }
    return WorkerTurn(
        id = user.id,
        started = user.createdAt,
        tools = calls.size,
        thoughts = thoughts,
        running = if (settled) null else calls.values.lastOrNull { it.status == "RUNNING" }?.toolType,
        thinking = if (settled) false else thinking,
        recent = calls.values.lastOrNull()?.takeIf { it.status == "SUCCESS" }?.toolType,
        waiting = waiting,
        durationMs = durationMs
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
@Composable
internal fun observeWorkerTurn(
    session: WorkerSession,
    worker: Conversation,
    paused: Boolean
): WorkerTurn? {
    val state = session.activity[worker.id]
    val busy = session.busy(worker)
    val inWaiting = worker.id in session.waiting || state?.isWaiting == true
    val includeCompleted = !busy && !inWaiting

    val historyAgent = worker.agent == AgentKind.CODEX || worker.agent == AgentKind.OPENCODE
    val revision = if (includeCompleted && historyAgent) worker.updatedAt else 0L
    val source = remember(worker.id, worker.agent, paused, includeCompleted, revision) {
        if (paused || worker.agent == AgentKind.AGY) flowOf<WorkerTurn?>(null)
        else JarvisDriver.workerMessages(worker.id, worker.agent).flatMapLatest { messages ->
            (messages ?: flowOf(emptyList<ChatMessage>())).flatMapLatest { snapshot ->
                if (snapshot.isNotEmpty() || !historyAgent) {
                    flowOf(workerTurn(worker.id, snapshot, includeCompleted))
                } else flow {
                    // Detached chats have no backend flow after a restart.
                    do {
                        val history = withContext(Dispatchers.IO) {
                            try {
                                ai.antigem.data.jarvis.JarvisController.readChat(worker.id)
                            } catch (cancelled: CancellationException) {
                                throw cancelled
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }
                        emit(workerTurn(worker.id, history, includeCompleted))
                        if (!includeCompleted) delay(AGY_POLL_INTERVAL_MS)
                    } while (!includeCompleted)
                }
            }
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }
    val liveTurn = key(source) { source.collectAsStateWithLifecycle(initialValue = null).value }

    val cachedTurn by remember(worker.id) {
        workerTurnSnapshots.map { it[worker.id] }.distinctUntilChanged()
    }.collectAsStateWithLifecycle(initialValue = cachedWorkerTurn(worker.id))

    if (!paused && worker.agent == AgentKind.AGY) {
        val lifecycleOwner = LocalLifecycleOwner.current
        val activeNow = busy || inWaiting
        val settledStepKey = if (activeNow) 0 else worker.stepCount
        LaunchedEffect(worker.id, activeNow, settledStepKey, lifecycleOwner) {
            val isBoxChat = ChatViewModelHolder.peek()?.remoteAgyBackend?.isBoxChat(worker.id) == true ||
                ChatViewModelHolder.peekFloating()?.remoteAgyBackend?.isBoxChat(worker.id) == true
            if (isBoxChat) return@LaunchedEffect
            if (activeNow) {
                lifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                    while (true) {
                        pollActiveAgyWorker(worker.id)
                        delay(AGY_POLL_INTERVAL_MS)
                    }
                }
            } else {
                fetchSettledAgyWorker(worker.id, worker.stepCount)
            }
        }
    }

    LaunchedEffect(worker.id, liveTurn) {
        if (liveTurn != null) {
            cacheWorkerTurn(worker.id, liveTurn)
        }
    }
    return when {
        worker.agent == AgentKind.AGY -> cachedTurn
        liveTurn != null -> liveTurn
        includeCompleted && !historyAgent -> cachedTurn
        else -> null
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
    val inWaiting = worker.id in session.waiting || state?.isWaiting == true
    val reason = state?.waiting?.firstOrNull()?.kind ?: turn?.waiting
    val waiting = inWaiting || reason != null
    val active = busy || waiting
    val running = if (active) workerAction(turn, state?.step?.kind) else null
    val label = when {
        waiting -> when (reason) {
            AttentionHub.APPROVAL -> L.attention.notifier.wantsYourApproval
            AttentionHub.QUESTION -> L.attention.notifier.asksAQuestion
            AttentionHub.PLAN -> L.attention.notifier.planReady
            else -> L.drawer.chatHistoryDrawer.needsYou
        }
        !active -> L.components.localServerOutput.idle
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
    trailing: (@Composable () -> Unit)? = null
) {
    val state = session.activity[worker.id]
    val paused = LocalWorkspacePaused.current || LocalStudioReadOnly.current
    val turn = observeWorkerTurn(session, worker, paused)
    val (label, waiting) = workerStatusLabel(session, worker, turn)
    val active = session.busy(worker) || waiting
    val started = turn?.started?.takeIf { it > 0 } ?: state?.started ?: 0L
    val finalDurationMs = (turn?.durationMs?.takeIf { it > 0L })
        ?: state?.let { if (it.ended > it.started && it.started > 0L) it.ended - it.started else 0L }
        ?: 0L
    val colors = MaterialTheme.colorScheme
    val surface = if (inline) colors.background else colors.onSurface.copy(alpha = 0.04f).compositeOver(colors.background)
    val style = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant.readableAccentOn(surface))
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        WorkerMark(session, worker, if (inline) 16.dp else 18.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    worker.title.ifBlank { worker.id },
                    Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = if (inline) MaterialTheme.typography.labelMedium
                    else MaterialTheme.typography.bodyMedium
                )
                if (active) {
                    if (started > 0 && started <= System.currentTimeMillis()) WorkingClock(started, style, paused)
                } else if (finalDurationMs > 0L) {
                    Text(formatDuration(finalDurationMs), style = style, maxLines = 1)
                }
                trailing?.invoke()
            }
            // Measure the label at its natural width so it can move below both counters.
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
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
        }
    }
}
