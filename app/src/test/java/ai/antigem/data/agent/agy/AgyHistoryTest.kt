package ai.antigem.data.agent.agy

import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.memory.MemoryBridgeClient.HistoryChat
import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyHistoryTest {
    @Test fun savedHistoryCannotShadowLiveSessionsOrBoxPins() {
        val excluded = setOf("live", "box", "worker")
        val saved = HistoryChat(chatId = "old", agent = "agy")
        assertTrue(saved.isSavedAgyCandidate(excluded))
        for (id in excluded + " ") {
            assertFalse(saved.copy(chatId = id).isSavedAgyCandidate(excluded))
        }
        assertFalse(saved.copy(agent = "codex").isSavedAgyCandidate(excluded))
    }

    @Test fun acpPermissionsOpenInChatWithoutChangingOtherAgents() {
        val item = AttentionHub.Item("key", AttentionHub.APPROVAL, "tool", "", "", emptyList(), 1L)
        val chat = AttentionHub.ChatState(AgentKind.AGY, "id", AttentionHub.WORKING, null,
            listOf(item), 1L, 0L, "", "", 1L)
        assertFalse(AttentionHub.canAnswerOutside(chat, item))
        assertTrue(AttentionHub.canAnswerOutside(chat.copy(agent = AgentKind.CODEX), item))
    }
}
