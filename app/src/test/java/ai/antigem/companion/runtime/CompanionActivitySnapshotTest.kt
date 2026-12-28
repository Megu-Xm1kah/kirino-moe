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
        assertEquals(
            "known counts only (visibility incomplete): running=0 approvals=0 questions=0 workers=0 hub=offline",
            empty.summary,
        )

        val mapped = CompanionActivityMapper.map(emptyList(), hubOnline = true)
        assertEquals(CompanionActivitySnapshot(0, 0, 0, 0, true), mapped)
        assertEquals(
            "known counts only (visibility incomplete): running=0 approvals=0 questions=0 workers=0 hub=online",
            mapped.summary,
        )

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
        assertEquals(
            "known counts only (visibility incomplete): running=1 approvals=1 questions=0 workers=1 hub=offline",
            summary,
        )
        assertTrue(summary.contains("known"))
        assertTrue(summary.contains("incomplete"))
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
        assertEquals(
            "known counts only (visibility incomplete): running=0 approvals=0 questions=0 workers=0 hub=offline",
            negative.summary,
        )
    }

    @Test
    fun sharedBackendAttributesLiveActivityOnlyToItsCurrentConversation() {
        val backendA = Any()
        val backendB = Any()
        val backendC = Any()
        val summaries = listOf(
            // stale summary: live backend A says shared-1 is waiting for approval
            entry("shared-1", ChatActivity.STREAMING, agent = AgentKind.CLAUDE),
            // another conversation on the same backend A: must keep its own summary, not inherit A's approval
            entry("shared-2", ChatActivity.STREAMING, agent = AgentKind.CLAUDE),
            // backend B has a pending question for its current chat
            entry("other-1", ChatActivity.IDLE, agent = AgentKind.CODEX),
            // backend C reports live IDLE: must override the stale STREAMING summary
            entry("live-idle", ChatActivity.STREAMING, agent = AgentKind.OPENCODE),
        )
        val handles = mapOf(
            "shared-1" to CompanionChatHandle("shared-1", backendA, AgentKind.CLAUDE),
            "shared-2" to CompanionChatHandle("shared-2", backendA, AgentKind.CLAUDE),
            "other-1" to CompanionChatHandle("other-1", backendB, AgentKind.CODEX),
            "live-idle" to CompanionChatHandle("live-idle", backendC, AgentKind.OPENCODE),
        )
        val live = listOf(
            CompanionBackendLive(backendA, "shared-1", ChatActivity.WAITING_APPROVAL),
            CompanionBackendLive(backendB, "other-1", ChatActivity.WAITING_QUESTION),
            CompanionBackendLive(backendC, "live-idle", ChatActivity.IDLE),
        )

        val snapshot = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = handles,
            liveBackends = live,
            hubOnline = true,
        )
        assertEquals(1, snapshot.running) // shared-2 only
        assertEquals(1, snapshot.approvals) // shared-1
        assertEquals(1, snapshot.questions) // other-1
        assertEquals(0, snapshot.activeWorkers)
    }

    @Test
    fun liveActivityRequiresMatchingBackendIdentityAndCurrentId() {
        val backendA = Any()
        val backendB = Any()
        val summaries = listOf(entry("chat-1", ChatActivity.STREAMING, agent = AgentKind.CLAUDE))

        // Handle is on backend A, live status comes from a different backend B: no attribution.
        val wrongBackend = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = mapOf("chat-1" to CompanionChatHandle("chat-1", backendA, AgentKind.CLAUDE)),
            liveBackends = listOf(CompanionBackendLive(backendB, "chat-1", ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(1, wrongBackend.running)
        assertEquals(0, wrongBackend.approvals)

        // Backend identity matches but it is attached to another conversation: chat-1 keeps its summary.
        val wrongCurrent = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = mapOf("chat-1" to CompanionChatHandle("chat-1", backendA, AgentKind.CLAUDE)),
            liveBackends = listOf(CompanionBackendLive(backendA, "chat-other", ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(1, wrongCurrent.running)
        assertEquals(0, wrongCurrent.approvals)

        // No current conversation on the backend: no attribution.
        val noCurrent = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = mapOf("chat-1" to CompanionChatHandle("chat-1", backendA, AgentKind.CLAUDE)),
            liveBackends = listOf(CompanionBackendLive(backendA, null, ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(1, noCurrent.running)
        assertEquals(0, noCurrent.approvals)

        // Equal but not identical token is not the same backend (identity comparison).
        val tokenA = String(charArrayOf('t', 'o', 'k', 'e', 'n'))
        val tokenB = String(charArrayOf('t', 'o', 'k', 'e', 'n'))
        val notIdentity = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = mapOf("chat-1" to CompanionChatHandle("chat-1", tokenA, AgentKind.CLAUDE)),
            liveBackends = listOf(CompanionBackendLive(tokenB, "chat-1", ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(1, notIdentity.running)
        assertEquals(0, notIdentity.approvals)
    }

    @Test
    fun remapMovesLiveAttributionToTheNewIdOnly() {
        val backend = Any()
        val summaries = listOf(
            entry("old-id", ChatActivity.IDLE, agent = AgentKind.CLAUDE),
            entry("new-id", ChatActivity.IDLE, agent = AgentKind.CLAUDE),
        )

        // Before the registry handle is remapped, backend activity on new-id must not attach to old-id.
        val beforeRemapHandles = mapOf("old-id" to CompanionChatHandle("old-id", backend, AgentKind.CLAUDE))
        val beforeRemap = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = beforeRemapHandles,
            liveBackends = listOf(CompanionBackendLive(backend, "new-id", ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(0, beforeRemap.approvals)
        assertEquals(0, beforeRemap.running)

        // After remap both the handle and backend current id are new-id: exactly one approval.
        val afterRemapHandles = mapOf("new-id" to CompanionChatHandle("new-id", backend, AgentKind.CLAUDE))
        val afterRemap = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = afterRemapHandles,
            liveBackends = listOf(CompanionBackendLive(backend, "new-id", ChatActivity.WAITING_APPROVAL)),
            hubOnline = true,
        )
        assertEquals(1, afterRemap.approvals)
        assertEquals(0, afterRemap.running)
    }

    @Test
    fun duplicateLiveSubscriptionsAndDuplicateSummariesCountOnce() {
        val backend = Any()
        val summaries = listOf(
            entry("chat-1", ChatActivity.STREAMING, agent = AgentKind.CLAUDE),
            entry("chat-1", ChatActivity.STREAMING, agent = AgentKind.CLAUDE),
            entry("chat-2", ChatActivity.IDLE, agent = AgentKind.CLAUDE),
        )
        val handles = mapOf(
            "chat-1" to CompanionChatHandle("chat-1", backend, AgentKind.CLAUDE),
            "chat-2" to CompanionChatHandle("chat-2", backend, AgentKind.CLAUDE),
        )
        val live = listOf(
            CompanionBackendLive(backend, "chat-1", ChatActivity.WAITING_APPROVAL),
            CompanionBackendLive(backend, "chat-1", ChatActivity.WAITING_APPROVAL),
            CompanionBackendLive(backend, "chat-1", ChatActivity.WAITING_QUESTION),
        )
        val snapshot = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = handles,
            liveBackends = live,
            hubOnline = true,
        )
        assertEquals(0, snapshot.running)
        assertEquals(1, snapshot.approvals)
        assertEquals(0, snapshot.questions)
    }

    @Test
    fun unregisteredCurrentChatUsesChatActivityOnlyWhenNotInRegistry() {
        val summary = entry("current", ChatActivity.IDLE, agent = AgentKind.CLAUDE, parent = "root")
        val current = entry("current", ChatActivity.WAITING_APPROVAL, agent = AgentKind.CLAUDE, parent = "root")

        val unregistered = CompanionActivityMapper.merge(
            summaries = listOf(summary),
            handles = emptyMap(),
            liveBackends = emptyList(),
            unregisteredCurrent = current,
            hubOnline = true,
        )
        assertEquals(0, unregistered.running)
        assertEquals(1, unregistered.approvals)
        assertEquals(1, unregistered.activeWorkers)

        // Once the id is registered, the unregistered fallback is ignored; only the backend live flow counts.
        val backend = Any()
        val registered = CompanionActivityMapper.merge(
            summaries = listOf(summary),
            handles = mapOf("current" to CompanionChatHandle("current", backend, AgentKind.CLAUDE)),
            liveBackends = emptyList(),
            unregisteredCurrent = current,
            hubOnline = true,
        )
        assertEquals(0, registered.running)
        assertEquals(0, registered.approvals)
        assertEquals(0, registered.questions)
        assertEquals(0, registered.activeWorkers)
    }

    @Test
    fun liveWaitingStatusesPreserveWorkerLinksAndOfflineAgySuppression() {
        val agyBackend = Any()
        val claudeBackend = Any()
        val summaries = listOf(
            entry("agy-worker", ChatActivity.STREAMING, agent = AgentKind.AGY, parent = "agy-parent"),
            entry("claude-worker", ChatActivity.IDLE, agent = AgentKind.CLAUDE, parent = "claude-parent"),
        )
        val handles = mapOf(
            "agy-worker" to CompanionChatHandle("agy-worker", agyBackend, AgentKind.AGY, parentConversationId = "agy-parent"),
            "claude-worker" to CompanionChatHandle("claude-worker", claudeBackend, AgentKind.CLAUDE, parentConversationId = "claude-parent"),
        )
        val live = listOf(
            CompanionBackendLive(agyBackend, "agy-worker", ChatActivity.WAITING_APPROVAL),
            CompanionBackendLive(claudeBackend, "claude-worker", ChatActivity.WAITING_QUESTION),
        )

        val offline = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = handles,
            liveBackends = live,
            hubOnline = false,
        )
        assertEquals(0, offline.approvals)
        assertEquals(1, offline.questions)
        assertEquals(1, offline.activeWorkers) // only the non-AGY worker is visible offline
        assertFalse(offline.hubOnline)

        val online = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = handles,
            liveBackends = live,
            hubOnline = true,
        )
        assertEquals(1, online.approvals)
        assertEquals(1, online.questions)
        assertEquals(2, online.activeWorkers)
        assertTrue(online.hubOnline)
    }

    @Test
    fun liveWorkerLinkFromHandleIsKeptWhenSummaryLacksParent() {
        val backend = Any()
        val summaries = listOf(entry("worker", ChatActivity.IDLE, agent = AgentKind.CODEX))
        val handles = mapOf(
            "worker" to CompanionChatHandle("worker", backend, AgentKind.CODEX, parentConversationId = "parent"),
        )
        val snapshot = CompanionActivityMapper.merge(
            summaries = summaries,
            handles = handles,
            liveBackends = listOf(CompanionBackendLive(backend, "worker", ChatActivity.STREAMING)),
            hubOnline = true,
        )
        assertEquals(1, snapshot.running)
        assertEquals(1, snapshot.activeWorkers)
    }

    @Test
    fun liveOnlyConversationWithoutSummaryIsAddedFromHandle() {
        val backend = Any()
        val handles = mapOf(
            "fresh" to CompanionChatHandle("fresh", backend, AgentKind.DSH, parentConversationId = "parent"),
        )
        val snapshot = CompanionActivityMapper.merge(
            summaries = emptyList(),
            handles = handles,
            liveBackends = listOf(CompanionBackendLive(backend, "fresh", ChatActivity.WAITING_QUESTION)),
            hubOnline = true,
        )
        assertEquals(0, snapshot.running)
        assertEquals(1, snapshot.questions)
        assertEquals(1, snapshot.activeWorkers)
    }
}
