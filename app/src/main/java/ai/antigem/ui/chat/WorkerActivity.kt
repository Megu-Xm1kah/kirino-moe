package ai.antigem.ui.chat

import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.jarvis.JarvisDriver
import ai.antigem.domain.model.*
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWorkspacePaused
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*

internal data class WorkerTurn(
    val id: String, val started: Long, val tools: Int, val thoughts: Int,
    val running: ToolType?, val thinking: Boolean, val recent: ToolType?, val waiting: String?
)

private val thoughtMarker = Regex("<!-- thought(:streaming)? -->")

// Codex and OpenCode can pack many thought blocks into one assistant message.
// Keep only categories and counts. Never pass message text or arguments to the row.
internal fun workerTurn(id: String, messages: List<ChatMessage>): WorkerTurn? {
    val start = messages.indexOfLast { it.role == MessageRole.USER }
    if (start < 0 || messages[start].conversationId != id) return null
    val user = messages[start]
    var thoughts = 0
    var thinking = false
    var streaming = false
    val calls = linkedMapOf<String, ToolCall>()
    for (i in start + 1 until messages.size) {
        val message = messages[i]
        if (message.conversationId != id) return null
        if (message.role != MessageRole.ASSISTANT && message.role != MessageRole.TOOL) continue
        for (call in message.toolCalls) calls[call.id] = call
        if (message.role != MessageRole.ASSISTANT) continue
        streaming = message.isStreaming
        thinking = false
        if (!message.thoughtText.isNullOrBlank()) {
            var blocks = 0
            for (marker in thoughtMarker.findAll(message.content)) {
                blocks++
                thinking = streaming && marker.groups[1] != null
            }
            thoughts += blocks.coerceAtLeast(1)
        }
    }
    val waiting = when (calls.values.lastOrNull {
        it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE"
    }?.status) {
        "PENDING_APPROVAL" -> AttentionHub.APPROVAL
        "AWAITING_CHOICE" -> AttentionHub.QUESTION
        else -> null
    }
    // A pending request can pause streaming. Otherwise reject the previous completed reply.
    if (!streaming && waiting == null) return null
    return WorkerTurn(user.id, user.createdAt, calls.size, thoughts,
        calls.values.lastOrNull { it.status == "RUNNING" }?.toolType, thinking,
        calls.values.lastOrNull()?.takeIf { it.status == "SUCCESS" }?.toolType, waiting)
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

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, ExperimentalLayoutApi::class)
@Composable
internal fun WorkerActivityRow(session: WorkerSession, worker: Conversation, inline: Boolean) {
    val state = session.activity[worker.id]
    val paused = LocalWorkspacePaused.current || LocalStudioReadOnly.current
    val source = remember(worker.id, worker.agent, paused) {
        if (paused) flowOf<WorkerTurn?>(null)
        else JarvisDriver.workerMessages(worker.id, worker.agent).flatMapLatest { messages ->
            messages?.map { workerTurn(worker.id, it) } ?: flowOf(null)
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
    }
    val turn = key(source) { source.collectAsStateWithLifecycle(initialValue = null).value }
    val reason = state?.waiting?.firstOrNull()?.kind ?: turn?.waiting
    val waiting = worker.id in session.waiting || reason != null
    val running = workerAction(turn, state?.step?.kind)
    val label = when {
        waiting -> when (reason) {
            AttentionHub.APPROVAL -> L.attention.notifier.wantsYourApproval
            AttentionHub.QUESTION -> L.attention.notifier.asksAQuestion
            AttentionHub.PLAN -> L.attention.notifier.planReady
            else -> L.drawer.chatHistoryDrawer.needsYou
        }
        running != null -> actionLabel(running, true)
        turn?.thinking == true -> L.chat.stepGroupPill.thinking
        turn?.recent != null -> actionLabel(turn.recent, false)
        state?.step?.kind == "plan" -> L.agent.claudeChatBackend.plan
        else -> L.common.working
    }
    val started = turn?.started?.takeIf { it > 0 } ?: state?.started ?: 0L
    val colors = MaterialTheme.colorScheme
    val surface = if (inline) colors.background else colors.surfaceContainerHigh
    val style = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant.readableAccentOn(surface))
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            WorkerMark(session, worker, if (inline) 16.dp else 20.dp)
            Text(worker.title.ifBlank { worker.id }, Modifier.weight(1f), maxLines = 1,
                overflow = TextOverflow.Ellipsis, style = if (inline) MaterialTheme.typography.labelMedium
                else MaterialTheme.typography.bodyMedium)
            if (started > 0 && started <= System.currentTimeMillis()) WorkingClock(started, style, paused)
        }
        // Measure the label at its natural width so it can move below both counters.
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)) {
            if (turn != null) {
                val motion = !paused && !panelOptions().eco && !rememberReducedMotion() &&
                    LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value == Lifecycle.State.RESUMED
                val green = Color(0xFF16A34A).readableAccentOn(surface)
                val run = "${worker.id}:${turn.id}"
                LiveCount(run, turn.tools, true, motion, style, green)
                LiveCount(run, turn.thoughts, false, motion, style, green)
            }
            Text(label, Modifier.align(Alignment.CenterVertically), style = style, maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = if (waiting) LocalWindowColors.current.warning.readableAccentOn(surface) else style.color)
        }
    }
}
