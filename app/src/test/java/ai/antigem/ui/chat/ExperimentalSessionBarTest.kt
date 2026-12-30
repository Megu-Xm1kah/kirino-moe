package ai.antigem.ui.chat

import ai.antigem.data.attention.AttentionHub
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Test

class ExperimentalSessionBarTest {
    @Test
    fun nativeCoreFollowsSwipeAvailabilityRegardlessOfSavedItems() {
        for (items in listOf(emptyList(), listOf("core"))) {
            assertEquals(false, showCoreButton(items, true, false, false))
            assertEquals(true, showCoreButton(items, true, true, false))
            assertEquals(true, showCoreButton(items, true, false, true))
            assertEquals(true, showCoreButton(items, true, true, true))
        }
    }

    @Test
    fun floatingCoreFollowsSavedItemsRegardlessOfSwipeAvailability() {
        for (disabled in listOf(false, true)) {
            for (talkBack in listOf(false, true)) {
                assertEquals(true, showCoreButton(listOf("core"), false, disabled, talkBack))
                assertEquals(false, showCoreButton(emptyList(), false, disabled, talkBack))
            }
        }
    }

    @Test
    fun nativeShortcutsLeaveSavedCorePreferenceIntact() {
        val saved = mutableListOf("newchat", "core")
        assertEquals(listOf("newchat"), chatHeaderShortcuts(saved, native = true))
        assertEquals(listOf("newchat", "core"), saved)
    }

    @Test
    fun shortcutOrderRespectsAvailableActionsAndWindowMode() {
        val saved = listOf("files", "run", "core", "terminal", "notes", "more")
        assertEquals(listOf("run", "terminal", "notes", "more"),
            chatHeaderShortcuts(saved, native = true, files = false))
        assertEquals(listOf("files", "terminal", "more"),
            chatHeaderShortcuts(saved, native = false, notes = false))
    }

    private val root = Conversation(id = "root")

    @Test fun activeTotalsFollowIndividualCompletionsAndKeepHistorySeparate() {
        fun child(id: String, agent: AgentKind) = Conversation(id = id, parentConversationId = root.id,
            agent = agent, isRunning = true, updatedAt = 100L)
        val a = child("a", AgentKind.AGY)
        val b = child("b", AgentKind.CODEX)
        val c = child("c", AgentKind.CODEX)
        val d = child("d", AgentKind.OPENCODE)
        val e = child("e", AgentKind.AGY)
        val workers = listOf(a, b, c, d, e)
        fun turn(worker: Conversation, tools: Int, thoughts: Int) =
            WorkerTurn(worker.id, 100L, tools, thoughts, null, false, null, null)
        val turns = listOf(turn(a, 37, 10), turn(b, 24, 6), turn(c, 12, 3),
            turn(d, 45, 8), turn(e, 9, 2)).associateBy { it.id }
        fun terminal(worker: Conversation, state: String) = AttentionHub.ChatState(
            worker.agent, worker.id, state, null, emptyList(), 100L, 200L, "", "", 1L)
        fun session(finished: List<Conversation>): WorkerSession {
            val states = (finished + d).associate { it.id to terminal(it, AttentionHub.DONE) } +
                (e.id to terminal(e, AttentionHub.STOPPED))
            return WorkerSession(root.id, workers + b, true, turns.keys, null,
                setOf(c.id), states)
        }
        val initial = session(emptyList())
        assertEquals(listOf(a, b, c), initial.activeWorkers)
        assertEquals(WorkerTotals(2, 1, 73, 19), initial.totals(initial.activeWorkers, turns))
        assertEquals(WorkerTotals(2, 1, 127, 29), initial.totals(initial.workers, turns))
        val remaining = session(listOf(a))
        assertEquals(listOf(b, c), remaining.activeWorkers)
        assertEquals(WorkerTotals(1, 1, 36, 9), remaining.totals(remaining.activeWorkers, turns))
        val single = session(listOf(a, b))
        assertEquals(listOf(c), single.activeWorkers)
        assertEquals(WorkerTotals(0, 1, 12, 3), single.totals(single.activeWorkers, turns))
        val completed = session(listOf(a, b, c))
        assertEquals(emptyList<Conversation>(), completed.activeWorkers)
        assertEquals(WorkerTotals(0, 0, 127, 29), completed.totals(completed.workers, turns))
        assertEquals(d, completed.byId[d.id])
        assertEquals(e, completed.byId[e.id])
    }

    @Test fun pendingTranscriptOverridesBusyButDoesNotReviveSettledWorker() {
        val worker = Conversation(id = "child", agent = AgentKind.OPENCODE, isRunning = true)
        val session = WorkerSession(root.id, listOf(worker), true, emptySet(), null)
        val pending = WorkerTurn("turn", 100L, 12, 3, null, false, null, AttentionHub.QUESTION)
        val turns = mapOf(worker.id to pending)
        assertEquals(WorkerTotals(0, 1, 12, 3), session.totals(session.activeWorkers, turns))
        val idle = WorkerSession(root.id, listOf(worker.copy(isRunning = false)), true, emptySet(), null)
        assertEquals(WorkerTotals(0, 0, 12, 3), idle.totals(idle.workers, turns))
        assertEquals(WorkerTotals(0, 0, 0, 0), idle.totals(idle.activeWorkers, turns))
    }

    @Test fun reassignedWorkerOnlyBelongsToItsCurrentParentAndCanStartAgain() {
        val other = Conversation(id = "other")
        val child = Conversation(id = "worker", isRunning = true, agent = AgentKind.CODEX, updatedAt = 300L)
        val chats = listOf(root, other, child)
        val links = mapOf(child.id to other.id)
        assertEquals(emptyList<Conversation>(), sessionWorkers(root.id, chats, links, emptySet()))
        val moved = sessionWorkers(other.id, chats, links, emptySet())
        val old = AttentionHub.ChatState(child.agent, child.id, AttentionHub.STOPPED, null,
            emptyList(), 100L, 200L, "", "", 1L)
        val session = WorkerSession(other.id, moved, true, emptySet(), null, activity = mapOf(child.id to old))
        assertEquals(listOf(child), session.activeWorkers)
        assertEquals(null, session.activity[child.id])
    }

    @Test
    fun waitingOverridesRunningAndIdleWorkersStayInHistoryOnly() {
        val idle = Conversation(id = "idle")
        val running = Conversation(id = "running", isRunning = true)
        val waiting = running.copy(id = "question")
        val session = WorkerSession(root.id, listOf(idle, running, waiting), true,
            emptySet(), null, setOf(waiting.id))
        assertEquals(listOf(running, waiting), session.activeWorkers)
        assertEquals(false, session.busy(waiting))
        assertEquals(idle, session.byId[idle.id])
    }

    @Test
    fun validNativeParentWinsAndOnlyDirectChildrenAppear() {
        val child = Conversation(id = "child", parentConversationId = root.id)
        val nested = Conversation(id = "nested", parentConversationId = child.id)
        val links = mapOf(child.id to nested.id, nested.id to root.id)
        assertEquals(
            listOf(child),
            sessionWorkers(root.id, listOf(root, child, nested), links, emptySet())
        )
    }

    @Test
    fun summonsRecoverMissingAndSelfParentsAcrossHarnesses() {
        val child = Conversation(id = "worker", agent = AgentKind.CODEX, parentConversationId = "gone")
        val self = Conversation(id = "self", parentConversationId = "self")
        val latest = child.copy(isRunning = true)
        val chats = listOf(root, child, self, latest)
        assertEquals(
            listOf(latest, self),
            sessionWorkers(root.id, chats, chats.associate { it.id to root.id }, emptySet())
        )
    }

    @Test
    fun excludesArchivedTrashedAndUnrelatedChats() {
        val chats = listOf(
            root,
            Conversation(id = "archive", archived = true, parentConversationId = root.id),
            Conversation(id = "trash"),
            Conversation(id = "other")
        )
        assertEquals(
            emptyList<Conversation>(),
            sessionWorkers(root.id, chats, mapOf("trash" to root.id), setOf("trash"))
        )
    }
}
