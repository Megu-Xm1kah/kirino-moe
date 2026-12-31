package ai.antigem.ui.chat

import ai.antigem.data.attention.AttentionHub
import ai.antigem.domain.model.*
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

class WorkerActivityTest {
    @Test fun twoReadersShareOneProducerAndLastReaderReleasesIt() = runBlocking {
        val sources = WorkerSources(this)
        val request = WorkerRequest("child", AgentKind.CODEX, true, 10L, 0L, 0)
        var starts = 0
        var stops = 0
        fun observe() = sources.observe(request) {
            flow {
                starts++
                try {
                    emit(workerTurn("child", listOf(prompt, reply)))
                    awaitCancellation()
                } finally {
                    stops++
                }
            }
        }
        val first = launch(start = CoroutineStart.UNDISPATCHED) { observe().collect() }
        withTimeout(2000) {
            assertEquals("turn", observe().filterNotNull().first().id)
            assertEquals(1, starts)
            assertEquals(0, stops)
            first.cancelAndJoin()
            yield()
            assertEquals(1, stops)
            assertEquals("turn", observe().first()?.id)
            assertNull(sources.observe(request.copy(started = 20L)) { emptyFlow() }.first())
            assertNull(sources.observe(request.copy(agent = AgentKind.OPENCODE)) { emptyFlow() }.first())
            assertEquals(1, starts)
        }
    }

    private val prompt = ChatMessage(id = "turn", conversationId = "child", role = MessageRole.USER,
        content = "", createdAt = 1234L)
    private val reply = ChatMessage(conversationId = "child", role = MessageRole.ASSISTANT,
        content = "<!-- thought -->private<!-- /thought -->\n<!-- thought:streaming -->private<!-- /thought -->",
        thoughtText = "private", isStreaming = true)
    private val read = ToolCall(id = "read", command = "private", toolType = ToolType.VIEW_FILE)
    private val edit = ToolCall(id = "edit", command = "private", toolType = ToolType.EDIT_FILE)

    @Test fun codexTurnDiffIsNeitherAnExecutionNorRecentActivity() {
        val aggregate = edit.copy(id = "turn_diff_1", name = "files_changed", interactionType = "codex")
        for (status in listOf("RUNNING", "SUCCESS")) {
            val message = reply.copy(toolCalls = listOf(edit.copy(status = "SUCCESS"),
                read.copy(status = "SUCCESS"), aggregate.copy(status = status)))
            val turn = requireNotNull(workerTurn("child", listOf(prompt, message)))
            assertEquals(2, turn.tools)
            assertNull(turn.running)
            assertEquals(ToolType.VIEW_FILE, turn.recent)
        }
    }

    @Test fun detachedSnapshotsRequireEvidenceForTheActivePrompt() {
        val stored = reply.copy(isStreaming = false, createdAt = 1300L,
            toolCalls = listOf(read.copy(status = "SUCCESS")))
        for (agent in listOf(AgentKind.CODEX, AgentKind.OPENCODE)) {
            val request = WorkerRequest("child", agent, true, 1234L, 0L, 0)
            val history = listOf(prompt, stored)
            val current = requireNotNull(workerTurn("child", history, activeRequest = request))
            assertEquals(1, current.tools)
            assertEquals(2, current.thoughts)
            val later = request.copy(started = 2000L)
            assertNull(workerTurn("child", history, activeRequest = later))
            assertNull(workerTurn("child", history, activeRequest = request.copy(started = 0L)))
            assertEquals(current, workerTurn("child", history, activeRequest = later, knownPrompt = prompt.id))
            assertNull(workerTurn("child", history + prompt.copy(id = "new"), activeRequest = later, knownPrompt = prompt.id))
        }
    }

    @Test fun agyWorkerAndFeedAgreeOnThirtySevenToolsAndTenThoughts() {
        val tools = (1..37).map { read.copy(id = "t$it", status = "SUCCESS") }
        val content = (1..10).joinToString("\n\n") { n ->
            ai.antigem.domain.chat.ChatMarkup.thought("plan $n", if (n == 10) ":streaming:240" else ":$n")
        } + "\n\n" + tools.joinToString("\n\n") { "<!-- tool_call:${it.id} -->" }
        val message = reply.copy(content = content, toolCalls = tools,
            thoughtText = (1..10).joinToString("\n\n") { "plan $it" })
        val turn = requireNotNull(workerTurn("child", listOf(prompt, message)))
        val rows = ChatFeedCache.getOrParse(message)
        val group = StepGroups.apply(rows, true, 1, emptySet(), listOf(message))
            .filterIsInstance<ChatFeedItem.StepGroup>().single()
        val summary = summarize(group.steps)
        assertEquals(37, turn.tools)
        assertEquals(10, turn.thoughts)
        assertEquals(summary.tools, turn.tools)
        assertEquals(summary.thoughts, turn.thoughts)
        assertTrue(turn.thinking)
        for (agent in listOf(AgentKind.CODEX, AgentKind.OPENCODE)) {
            val request = WorkerRequest("child", agent, true, prompt.createdAt, 0L, 0)
            val detached = requireNotNull(workerTurn("child", listOf(prompt, message.copy(isStreaming = false)),
                activeRequest = request))
            assertEquals(37, detached.tools)
            assertEquals(10, detached.thoughts)
        }

        val view = ai.antigem.ui.components.AgentPromptView(AgentKind.AGY, "AGY", true, latestReply = "finished")
        val callback = ai.antigem.ui.components.matchCallback(view, sequenceOf(
            prompt, message.copy(isStreaming = false, content = "$content\n\nfinished"),
            prompt.copy(id = "later"), reply.copy(content = "another result")
        ))
        val matched = requireNotNull(callback?.turn)
        assertEquals(prompt.id, matched.id)
        assertEquals(37, matched.tools)
        assertEquals(10, matched.thoughts)
    }

    @Test fun countVisibleReasoningOnlyOnceAndIgnoreLiteralOrEncryptedMarkers() {
        val content = listOf(
            "```html", "<!-- thought -->literal<!-- /thought -->", "```",
            "~~~", "<thought>literal</thought>", "~~~",
            "use `<!-- thought -->`", "<!-- thought -->rt1.abcdefghijklmnop<!-- /thought -->",
            "<!-- thought duration=\"900\" -->one<!-- /thought -->",
            "<thought streaming duration='11'>two</thought>"
        ).joinToString("\n")
        val message = reply.copy(content = content, thoughtText = "one\n\ntwo")
        val turn = requireNotNull(workerTurn("child", listOf(prompt, message)))
        assertEquals(2, turn.thoughts)
        assertTrue(turn.thinking)
        val blocks = ai.antigem.ui.components.parseMarkdownBlocksKotlin(content)
            .filterIsInstance<ai.antigem.ui.components.MarkdownBlock.AgentThought>()
        assertEquals(listOf(900L, 11L), blocks.map { it.durationMs })
        assertEquals(0, requireNotNull(workerTurn("child", listOf(prompt,
            reply.copy(content = "", thoughtText = "rt1.abcdefghijklmnop")))).thoughts)
    }

    @Test fun countsOnlyCurrentTurnAndKeepsLatestRunningAction() {
        val turn = requireNotNull(workerTurn("child", listOf(
            prompt.copy(id = "old"), reply.copy(toolCalls = listOf(read.copy(id = "old"))),
            prompt, reply.copy(toolCalls = listOf(read, edit, read.copy(id = "done", status = "SUCCESS")))
        )))
        assertEquals("turn", turn.id)
        assertEquals(1234L, turn.started)
        assertEquals(3, turn.tools)
        assertEquals(2, turn.thoughts)
        assertTrue(turn.thinking)
        assertEquals(ToolType.EDIT_FILE, workerAction(turn, "search"))
        assertFalse(turn.toString().contains("private"))
    }

    @Test fun ignoresCompletedSnapshotsMissingBoundariesAndOtherWorkers() {
        assertNull(workerTurn("child", listOf(prompt, reply.copy(isStreaming = false))))
        assertNull(workerTurn("child", listOf(prompt, reply, prompt.copy(id = "next"))))
        assertNull(workerTurn("child", listOf(reply)))
        assertNull(workerTurn("child", listOf(prompt, reply.copy(conversationId = "parent"))))
        assertNull(workerTurn("other", listOf(prompt, reply)))
    }

    @Test fun completedToolReplacesRunningCopyAndFinishedThoughtIsNotLive() {
        val turn = requireNotNull(workerTurn("child", listOf(prompt,
            reply.copy(isStreaming = false, toolCalls = listOf(read)),
            reply.copy(content = "<!-- thought -->private<!-- /thought -->",
                toolCalls = listOf(read.copy(status = "SUCCESS"))))))
        assertEquals(1, turn.tools)
        assertEquals(3, turn.thoughts)
        assertFalse(turn.thinking)
        assertNull(workerAction(turn, null))
        assertEquals(ToolType.VIEW_FILE, turn.recent)
        assertEquals(ToolType.GREP_SEARCH, workerAction(turn, "search"))
    }

    @Test fun nonStreamingTurnRetainsPendingCountersUntilResolved() {
        for ((status, kind) in listOf("PENDING_APPROVAL" to AttentionHub.APPROVAL,
            "AWAITING_CHOICE" to AttentionHub.QUESTION)) {
            fun snapshot(result: String) = workerTurn("child", listOf(prompt,
                reply.copy(isStreaming = false, toolCalls = listOf(
                    read.copy(status = "SUCCESS"), edit.copy(status = result)))))
            val paused = requireNotNull(snapshot(status))
            assertEquals(kind, paused.waiting)
            assertEquals(2, paused.tools)
            assertEquals(2, paused.thoughts)
            assertFalse(paused.thinking)
            assertNull(snapshot("SUCCESS"))
            assertNull(snapshot("REJECTED"))
        }
    }

    @Test fun pendingRequestsHaveSpecificReasonsAndDoNotCountAsRunning() {
        for ((status, kind) in listOf("PENDING_APPROVAL" to AttentionHub.APPROVAL,
            "AWAITING_CHOICE" to AttentionHub.QUESTION)) {
            val turn = requireNotNull(workerTurn("child", listOf(prompt,
                reply.copy(toolCalls = listOf(edit.copy(status = status))))))
            assertEquals(kind, turn.waiting)
            assertNull(turn.running)
            assertNull(turn.recent)
        }
    }

    @Test fun includeCompletedPreservesFinalCountsAndDurationAfterStreamingFinishes() {
        val settled = reply.copy(
            isStreaming = false,
            createdAt = 6_234L,
            content = "<!-- thought -->private<!-- /thought -->\n<!-- thought -->done<!-- /thought -->",
            toolCalls = listOf(read.copy(status = "SUCCESS"), edit.copy(status = "SUCCESS")),
            tokenUsage = TokenUsage(durationMs = 4_500L)
        )
        assertNull(workerTurn("child", listOf(prompt, settled)))
        val completed = requireNotNull(workerTurn("child", listOf(prompt, settled), includeCompleted = true))
        assertEquals(2, completed.tools)
        assertEquals(2, completed.thoughts)
        assertFalse(completed.thinking)
        assertNull(completed.running)
        assertEquals(ToolType.EDIT_FILE, completed.recent)
        assertEquals(4_500L, completed.durationMs)
    }

    @Test fun assistantStartDoesNotImplyACompletionDuration() {
        val message = reply.copy(createdAt = 6234L, isStreaming = false)
        val turn = requireNotNull(workerTurn("child", listOf(prompt, message), includeCompleted = true))
        assertEquals(0L, turn.durationMs)
    }

    @Test fun timedMarkersWithoutThoughtTextAndSystemNotices() {
        val message = reply.copy(
            content = "<!-- thought:42 -->one<!-- /thought --><!-- thought:streaming:78 -->two<!-- /thought -->",
            thoughtText = null,
            toolCalls = listOf(read, edit.copy(name = "system_notice"))
        )
        val turn = requireNotNull(workerTurn("child", listOf(prompt, message)))
        assertEquals(1, turn.tools)
        assertEquals(2, turn.thoughts)
        assertTrue(turn.thinking)
    }

    @Test fun zeroCountActiveTurnAndAgyStepPollingGate() {
        val emptyStreaming = ChatMessage(
            conversationId = "child",
            role = MessageRole.ASSISTANT,
            content = "",
            isStreaming = true
        )
        val zeroTurn = requireNotNull(workerTurn("child", listOf(prompt, emptyStreaming)))
        assertEquals(0, zeroTurn.tools)
        assertEquals(0, zeroTurn.thoughts)
        assertNull(zeroTurn.running)
        assertFalse(zeroTurn.thinking)

        val toolsOnly = requireNotNull(workerTurn("child", listOf(
            prompt,
            emptyStreaming.copy(toolCalls = listOf(read))
        )))
        assertEquals(1, toolsOnly.tools)
        assertEquals(0, toolsOnly.thoughts)

        val thoughtsOnly = requireNotNull(workerTurn("child", listOf(prompt, reply)))
        assertEquals(0, thoughtsOnly.tools)
        assertEquals(2, thoughtsOnly.thoughts)

        assertFalse(shouldFetchAgySteps(rawCount = 0, lastRawCount = null, hasCachedTurn = false))
        assertTrue(shouldFetchAgySteps(rawCount = 1, lastRawCount = null, hasCachedTurn = false))
        assertFalse(shouldFetchAgySteps(rawCount = 1, lastRawCount = 1, hasCachedTurn = true))
        assertTrue(shouldFetchAgySteps(rawCount = 1, lastRawCount = 1, hasCachedTurn = false))
        assertTrue(shouldFetchAgySteps(rawCount = 6, lastRawCount = 1, hasCachedTurn = true))
    }
}
