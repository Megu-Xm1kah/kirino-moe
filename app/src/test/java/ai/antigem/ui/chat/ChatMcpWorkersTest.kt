package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import org.junit.Assert.*
import org.junit.Test

class ChatMcpWorkersTest {
    @Test fun repeatedAndUnknownTargetsOnlyShowCurrentChildrenInCallOrder() {
        val children = listOf("a", "b").map { Conversation(id = it) }
        val session = WorkerSession("parent", children, true, emptySet(), null)
        val ids = distinctWorkerIds(sequenceOf(null, "b", "", "b", "other", "a", "b"))
        assertEquals(listOf("b", "other", "a"), ids)
        assertEquals(children.reversed(), ids.mapNotNull(session.byId::get))
    }

    @Test fun hubActivityRequiresConnectionButLocalRunsRemainVisible() {
        val child = Conversation(id = "a", agent = AgentKind.AGY)
        fun session(online: Boolean) = WorkerSession("parent", listOf(child), online, setOf("a"), null)
        assertTrue(session(true).busy(child))
        assertFalse(session(false).busy(child.copy(isRunning = true)))
        assertTrue(session(false).busy(child.copy(agent = AgentKind.LOCAL, isRunning = true)))
        assertFalse(session(true).busy(child.copy(id = "b")))
        assertTrue(session(true).busy(child.copy(id = "b", notFullyIdle = true)))
    }
}
