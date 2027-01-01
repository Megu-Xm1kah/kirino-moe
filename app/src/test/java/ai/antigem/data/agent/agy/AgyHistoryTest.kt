package ai.antigem.data.agent.agy

import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.memory.MemoryBridgeClient.HistoryChat
import ai.antigem.domain.model.AgentKind
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AgyHistoryTest {
    @Test fun onlyLiveMatchingBoxHistoryReopensTheChat() {
        val cached = ai.antigem.domain.model.Conversation(id = "chat", readOnly = true)
        assertTrue(cached.afterBoxSnapshot("chat", false, true).readOnly)
        assertTrue(cached.afterBoxSnapshot("chat", true, false).readOnly)
        assertTrue(cached.afterBoxSnapshot("other", true, true).readOnly)
        assertTrue(cached.copy(agent = AgentKind.CODEX).afterBoxSnapshot("chat", true, true).readOnly)
        assertFalse(cached.afterBoxSnapshot("chat", true, true).readOnly)
    }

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
