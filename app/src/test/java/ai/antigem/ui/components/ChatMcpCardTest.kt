package ai.antigem.ui.components

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ChatMcpCardTest {
    private val id = "ses_abcd1234"
    private val call = ToolCall(
        name = "kirino_chat_prompt", command = "kirino · chat_prompt",
        toolType = ToolType.MCP, status = "SUCCESS",
        output = """{"from":"sender123","id":"$id","reply_to":"another123"}"""
    )

    @Test fun harnessNames() {
        for (name in listOf("mcp__kirino__chat_prompt", "mcp_kirino_chat_prompt", "kirino_chat_prompt")) {
            assertEquals("chat_prompt", chatMcpOperation(call.copy(name = name)))
        }
        assertEquals("chat_new", chatMcpOperation(call.copy(name = "call_mcp_tool", command = "kirino / chat_new")))
        assertEquals("model_quota", chatMcpOperation(call.copy(name = "kirino_model_quota")))
        assertEquals(
            "chat_messages",
            chatMcpOperation(call.copy(name = "execute", command = """const r = await tools.kirino.chat_messages({ id: "abc" });"""))
        )
        for (name in listOf("chat_prompt", "mcp__other__chat_prompt", "kirino_chat_prompt_extra", "other_kirino_chat_prompt")) {
            assertNull(chatMcpOperation(call.copy(name = name)))
        }
        assertNull(chatMcpOperation(call.copy(toolType = ToolType.BASH)))
    }

    @Test fun onlyResultTarget() {
        assertEquals(id, chatMcpTargetId(call))
        assertNull(chatMcpTargetId(call.copy(output = """{"from":"$id","parent":"$id"}""")))
        assertNull(chatMcpTargetId(call.copy(name = "kirino_chat_list")))
        assertNull(chatMcpTargetId(call.copy(status = "FAILED")))
        assertNull(chatMcpTargetId(call.copy(output = """{"id":"../../unsafe"}""")))
        assertNull(chatMcpTargetId(call.copy(output = """{"id":123456789}""")))
    }

    @Test fun wrappedResults() {
        val output = """{"content":[{"type":"text","text":"{\"chat_id\":\"$id\"}"}]}"""
        assertEquals(id, chatMcpTargetId(call.copy(name = "kirino_chat_messages", output = output)))
        assertEquals(id, chatMcpTargetId(call.copy(output = """{"structuredContent":${call.output}}""")))
        assertNull(chatMcpTargetId(call.copy(output = """{"isError":true,"structuredContent":${call.output}}""")))
    }

    @Test fun malformedAndOversizedResults() {
        for (output in listOf("{", call.output + " trailing", call.output + " ".repeat(65536),
            "[".repeat(1000) + call.output + "]".repeat(1000))) {
            assertNull(chatMcpTargetId(call.copy(output = output)))
        }
    }
}
