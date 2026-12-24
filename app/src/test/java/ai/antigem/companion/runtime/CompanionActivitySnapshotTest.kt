package ai.antigem.companion.runtime

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionActivitySnapshotTest {
    private fun entry(
        id: String,
        activity: ChatActivity,
        agent: AgentKind = AgentKind.CLAUDE,
        parent: String? = null,
    ) = CompanionActivityEntry(
        id = id,
        activity = activity,
        agent = agent,
        parentConversationId = parent,
    )

    private fun conversation(
        id: String,
        active: Boolean = true,
        agent: AgentKind = AgentKind.CLAUDE,
        parent: String? = null,
        title: String = "Chat",
    ) = Conversation(
        id = id,
        title = title,
        isRunning = active,
        agent = agent,
        parentConversationId = parent,
    )

    @Test
    fun defaultSnapshotAndEmptyInputAreAllZero() {
        val empty = CompanionActivitySnapshot()
        assertEquals(0, empty.running)
        assertEquals(0, empty.approvals)
        assertEquals(0, empty.questions)
        assertEquals(0, empty.activeWorkers)
        assertFalse(empty.hubOnline)
        assertEquals("running=0 approvals=0 questions=0 workers=0 hub=offline", empty.summary)

        val mapped = CompanionActivityMapper.map(emptyList(), hubOnline = true)
        assertEquals(CompanionActivitySnapshot(0, 0, 0, 0, true), mapped)
        assertEquals("running=0 approvals=0 questions=0 workers=0 hub=online", mapped.summary)

        val mappedOffline = CompanionActivityMapper.fromConversations(emptyList(), hubOnline = false)
        assertEquals(CompanionActivitySnapshot(0, 0, 0, 0, false), mappedOffline)
    }

    @Test
    fun countsDistinctIdsPerActivityAndDeduplicates() {
        val entries = listOf(
            entry("a", ChatActivity.STREAMING),
            entry("a", ChatActivity.STREAMING),
            entry("b", ChatActivity.STREAMING),
            entry("c", ChatActivity.WAITING_QUESTION),
            entry("c", ChatActivity.WAITING_QUESTION),
            entry("d", ChatActivity.WAITING_APPROVAL),
            entry("e", ChatActivity.IDLE),
            entry("e", ChatActivity.IDLE),
        )
        val snapshot = CompanionActivityMapper.map(entries, hubOnline = true)
        assertEquals(2, snapshot.running)
        assertEquals(1, snapshot.approvals)
        assertEquals(1, snapshot.questions)
        assertEquals(0, snapshot.activeWorkers)
        assertTrue(snapshot.hubOnline)
    }

    @Test
    fun approvalTakesPrecedenceOverQuestionAndStreamingForSameId() {
        val streamingFirst = CompanionActivityMapper.map(
            listOf(
                entry("a", ChatActivity.STREAMING),
                entry("a", ChatActivity.WAITING_QUESTION),
                entry("a", ChatActivity.WAITING_APPROVAL),
            ),
            hubOnline = true,
        )
        assertEquals(0, streamingFirst.running)
        assertEquals(0, streamingFirst.questions)
        assertEquals(1, streamingFirst.approvals)

        // Order of duplicates must not matter.
        val approvalFirst = CompanionActivityMapper.map(
            listOf(
                entry("a", ChatActivity.WAITING_APPROVAL),
                entry("a", ChatActivity.STREAMING),
                entry("a", ChatActivity.WAITING_QUESTION),
            ),
            hubOnline = true,
        )
        assertEquals(streamingFirst, approvalFirst)

        val questionBeatsStreaming = CompanionActivityMapper.map(
            listOf(
                entry("b", ChatActivity.STREAMING),
                entry("b", ChatActivity.WAITING_QUESTION),
            ),
            hubOnline = true,
        )
        assertEquals(0, questionBeatsStreaming.running)
        assertEquals(1, questionBeatsStreaming.questions)
        assertEquals(0, questionBeatsStreaming.approvals)
    }

    @Test
    fun offlineAgyActivityIsExcludedButOtherAgentsCount() {
        val entries = listOf(
            entry("agy-running", ChatActivity.STREAMING, agent = AgentKind.AGY),
            entry("agy-approval", ChatActivity.WAITING_APPROVAL, agent = AgentKind.AGY),
            entry("agy-question", ChatActivity.WAITING_QUESTION, agent = AgentKind.AGY),
            entry("agy-worker", ChatActivity.STREAMING, agent = AgentKind.AGY, parent = "agy-parent"),
            entry("claude-running", ChatActivity.STREAMING, agent = AgentKind.CLAUDE),
            entry("claude-worker", ChatActivity.STREAMING, agent = AgentKind.CLAUDE, parent = "claude-parent"),
        )

        val offline = CompanionActivityMapper.map(entries, hubOnline = false)
        assertEquals(2, offline.running)
        assertEquals(0, offline.approvals)
        assertEquals(0, offline.questions)
        assertEquals(1, offline.activeWorkers)
        assertFalse(offline.hubOnline)

        val online = CompanionActivityMapper.map(entries, hubOnline = true)
        assertEquals(4, online.running)
        assertEquals(1, online.approvals)
        assertEquals(1, online.questions)
        assertEquals(2, online.activeWorkers)
        assertTrue(online.hubOnline)
    }

    @Test
    fun fromConversationsProjectsSummaryActivityAndExcludesOfflineAgy() {
        val conversations = listOf(
            Conversation(id = "agy-1", title = "Secret AGY title", isRunning = true, agent = AgentKind.AGY),
            Conversation(id = "agy-2", title = "Secret AGY title 2", notFullyIdle = true, agent = AgentKind.AGY),
            Conversation(id = "claude-1", title = "Secret Claude title", isRunning = true, agent = AgentKind.CLAUDE),
            Conversation(id = "codex-worker", title = "Secret worker", isRunning = false, notFullyIdle = true, agent = AgentKind.CODEX, parentConversationId = "claude-1"),
            Conversation(id = "idle", title = "Idle", isRunning = false, agent = AgentKind.CLAUDE),
            Conversation(id = "claude-1", title = "Duplicate id", isRunning = true, agent = AgentKind.CLAUDE),
        )

        val offline = CompanionActivityMapper.fromConversations(conversations, hubOnline = false)
        assertEquals(2, offline.running)
        assertEquals(0, offline.approvals)
        assertEquals(0, offline.questions)
        assertEquals(1, offline.activeWorkers)
        assertFalse(offline.hubOnline)

        val online = CompanionActivityMapper.fromConversations(conversations, hubOnline = true)
        assertEquals(4, online.running)
        assertEquals(0, online.approvals)
        assertEquals(0, online.questions)
        assertEquals(1, online.activeWorkers)
        assertTrue(online.hubOnline)
    }

    @Test
    fun activeWorkersIsSubsetByParentLinkAcrossActivityTypes() {
        val entries = listOf(
            entry("root", ChatActivity.STREAMING),
            entry("worker-streaming", ChatActivity.STREAMING, parent = "root"),
            entry("worker-question", ChatActivity.WAITING_QUESTION, parent = "root"),
            entry("worker-approval", ChatActivity.WAITING_APPROVAL, parent = "root"),
            entry("worker-idle", ChatActivity.IDLE, parent = "root"),
            entry("self-parent", ChatActivity.STREAMING, parent = "self-parent"),
            entry("blank-parent", ChatActivity.STREAMING, parent = "   "),
            entry("no-parent", ChatActivity.STREAMING, parent = null),
            // Duplicate worker id: counted once, and worker status is kept even if one copy lacks the link.
            entry("worker-streaming", ChatActivity.STREAMING, parent = null),
            entry("worker-question", ChatActivity.STREAMING, parent = "root"),
        )

        val snapshot = CompanionActivityMapper.map(entries, hubOnline = true)
        assertEquals(5, snapshot.running) // root, worker-streaming, self-parent, blank-parent, no-parent
        assertEquals(1, snapshot.approvals)
        assertEquals(1, snapshot.questions)
        assertEquals(3, snapshot.activeWorkers) // worker-streaming, worker-question, worker-approval
    }

    @Test
    fun summaryIsBoundedCountsOnlyWithNoNamesMessagesPathsOrIds() {
        val secretId = "conv-secret-id-123"
        val secretTitle = "Top secret project path /sdcard/private"
        val snapshot = CompanionActivityMapper.map(
            listOf(
                entry(secretId, ChatActivity.STREAMING, parent = "parent-secret-id"),
                entry("another-secret-id", ChatActivity.WAITING_APPROVAL),
            ),
            hubOnline = false,
        )
        val summary = snapshot.summary
        assertEquals("running=1 approvals=1 questions=0 workers=1 hub=offline", summary)
        assertFalse(summary.contains(secretId))
        assertFalse(summary.contains("parent-secret-id"))
        assertFalse(summary.contains(secretTitle))
        assertFalse(summary.contains("secret"))
        assertTrue(summary.length <= CompanionActivityMapper.MAX_SUMMARY_LENGTH)

        // Very large counts still stay within the documented bound.
        val huge = CompanionActivitySnapshot(
            running = Int.MAX_VALUE,
            approvals = Int.MAX_VALUE,
            questions = Int.MAX_VALUE,
            activeWorkers = Int.MAX_VALUE,
            hubOnline = true,
        )
        assertTrue(huge.summary.length <= CompanionActivityMapper.MAX_SUMMARY_LENGTH)

        // Negative values (only possible from a manually built snapshot) are clamped in text.
        val negative = CompanionActivitySnapshot(running = -2, approvals = -1, questions = -3, activeWorkers = -4)
        assertEquals("running=0 approvals=0 questions=0 workers=0 hub=offline", negative.summary)
    }
}
