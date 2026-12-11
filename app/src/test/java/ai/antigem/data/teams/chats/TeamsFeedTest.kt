package ai.antigem.data.teams.chats

import ai.antigem.data.teams.feed.chatItemsOf
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamsFeedTest {
    private fun msg(role: MessageRole, content: String = "", thought: String? = null, calls: List<ToolCall> = emptyList(),
                    model: String? = null) =
        ChatMessage(conversationId = "native-1", role = role, content = content, thoughtText = thought,
            toolCalls = calls, modelId = model)

    @Test fun keepsWhatTheMemberReturned() {
        val items = chatItemsOf("raj", "chat-1", listOf(
            msg(MessageRole.USER, "the hidden prompt"),
            msg(MessageRole.ASSISTANT, "looking", thought = "check the file", model = "opus"),
            msg(MessageRole.TOOL, "file contents"),
            msg(MessageRole.SYSTEM, "system note"),
        ))
        assertEquals(2, items.size)
        assertEquals(listOf("assistant", "tool"), items.map { it.role })
        assertEquals("raj", items.first().author)
        assertEquals("chat-1", items.first().chatId)
        assertEquals("check the file", items.first().reasoning)
        assertEquals("opus", items.first().model)
        assertEquals("file contents", items[1].text)
    }

    @Test fun toolCallsAreJsonAndUserLinesAreSkipped() {
        val call = ToolCall(name = "bash", toolType = ToolType.BASH, command = "ls", output = "a.kt")
        val item = chatItemsOf("raj", "chat-1", listOf(msg(MessageRole.ASSISTANT, calls = listOf(call)))).single()
        assertTrue(item.toolCalls!!.contains("\"command\":\"ls\""))
        assertTrue(item.toolCalls.contains("a.kt"))
        assertNull(item.media)
        assertTrue(chatItemsOf("raj", "chat-1", listOf(msg(MessageRole.USER, "x"))).isEmpty())
    }

    @Test fun closingReasoningKeepsTheAnswerAndItsIndentation() {
        for (tag in listOf("thought:streaming", "thought")) {
            val raw = "<!-- $tag -->\nchecking\n<!-- /thought -->\n\n<!-- tool_call:one -->\n\n    code"
            val item = chatItemsOf("raj", "room", listOf(msg(MessageRole.ASSISTANT, raw))).single()
            assertEquals("checking", item.reasoning)
            assertEquals("    code", item.text)
        }
    }
}
