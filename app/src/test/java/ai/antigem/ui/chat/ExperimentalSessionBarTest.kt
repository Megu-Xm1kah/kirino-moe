package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Test

class ExperimentalSessionBarTest {
    private val root = Conversation(id = "root")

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
