package ai.antigem.data.chat

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatMcpCallbackReliabilityTest {

    @Test
    fun bumpTargetGenerationIncrementsPerTargetIndependently() {
        val a1 = ChatMcp.bumpTargetGeneration("gen-test-a")
        val a2 = ChatMcp.bumpTargetGeneration("gen-test-a")
        val b1 = ChatMcp.bumpTargetGeneration("gen-test-b")
        assertEquals(a1 + 1L, a2)
        assertTrue(b1 >= 1L)
    }

    @Test
    fun callbackIdentityIsStableAcrossRandomDispatchEventsAndDistinguishesPhases() {
        val id1 = ChatMcp.callbackIdentity(
            phase = "settled",
            target = "chat-1",
            state = "idle",
            waitingApproval = 0,
            waitingQuestion = 0,
            waiting = "[]",
            reply = "done",
            messageCount = 2,
            lastAssistantId = "msg-2",
            promptSeq = "10",
            doneSeq = "14"
        )
        val id2 = ChatMcp.callbackIdentity(
            phase = "settled",
            target = "chat-1",
            state = "idle",
            waitingApproval = 0,
            waitingQuestion = 0,
            waiting = "[]",
            reply = "done",
            messageCount = 2,
            lastAssistantId = "msg-2",
            promptSeq = "10",
            doneSeq = "14"
        )
        val waitingId = ChatMcp.callbackIdentity(
            phase = "waiting",
            target = "chat-1",
            state = "waiting",
            waitingApproval = 1,
            waitingQuestion = 0,
            waiting = """[{"tool":"bash"}]""",
            reply = "",
            messageCount = 1,
            lastAssistantId = "msg-1"
        )
        assertEquals(id1, id2)
        assertNotEquals(id1, waitingId)
    }

    @Test
    fun clearLoopGuardForExplicitDispatchIsSafeOnBlankOrAbsentEntries() {
        ChatMcp.clearLoopGuardForExplicitDispatch("target-x", null)
        ChatMcp.clearLoopGuardForExplicitDispatch("target-x", "")
        ChatMcp.clearLoopGuardForExplicitDispatch("target-x", "sender-s")
    }
}
