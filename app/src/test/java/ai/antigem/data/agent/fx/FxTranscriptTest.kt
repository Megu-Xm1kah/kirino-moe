package ai.antigem.data.agent.fx

import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.MessageRole
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FxTranscript folds ACP session updates (live and replayed history alike) into the chat's messages. */
class FxTranscriptTest {

    private fun text(type: String, text: String): JsonObject = buildJsonObject {
        put("type", type)
        put("text", text)
    }

    private fun toolCall(id: String, status: String = "pending"): JsonObject = buildJsonObject {
        put("sessionUpdate", "tool_call")
        put("toolCallId", id)
        put("name", "shell")
        put("title", "Running")
        put("kind", "execute")
        put("status", status)
        put("rawInput", buildJsonObject { put("command", "uname -a") })
        put("locations", kotlinx.serialization.json.JsonArray(listOf(buildJsonObject { put("path", "/tmp/x") })))
    }

    @Test
    fun userAndAgentChunks_becomeTheirOwnMessages() {
        val t = FxTranscript("s1")
        t.onUserChunk("u1", text("text", "hello"))
        t.onAgentChunk(text("text", "Hi! "))
        t.onAgentChunk(text("text", "What can I do?"))
        t.finishTurn()

        val messages = t.toChatMessages()
        assertEquals(2, messages.size)
        assertEquals(MessageRole.USER, messages[0].role)
        assertEquals("hello", messages[0].content)
        assertEquals(MessageRole.ASSISTANT, messages[1].role)
        assertEquals("Hi! What can I do?", messages[1].content)
        assertEquals("s1", messages[1].conversationId)
        assertTrue(!messages[1].isStreaming)
    }

    @Test
    fun thoughtChunks_stayApartFromTheAnswer() {
        val t = FxTranscript("s1")
        t.onAgentChunk(text("text", "answer"))
        t.onThoughtChunk(text("text", "thinking"))
        assertEquals("thinking", t.toChatMessages().single().thoughtText)
        assertEquals("answer", t.toChatMessages().single().content)
    }

    @Test
    fun toolCallUpdate_mergesStatusOutputAndPath() {
        val t = FxTranscript("s1")
        t.onToolCall(toolCall("call-1"))
        var call = t.toChatMessages().single().toolCalls.single()
        assertEquals("RUNNING", call.status)
        assertEquals("uname -a", call.command)
        assertEquals("/tmp/x", call.filePath)

        t.onToolCallUpdate(buildJsonObject {
            put("toolCallId", "call-1")
            put("status", "completed")
            put("content", kotlinx.serialization.json.JsonArray(listOf(buildJsonObject {
                put("type", "content")
                put("content", text("text", "Linux aarch64"))
            })))
        })
        call = t.toChatMessages().single().toolCalls.single()
        assertEquals("SUCCESS", call.status)
        assertEquals("Linux aarch64", call.output)
    }

    @Test
    fun toolKind_picksTheCardType() {
        val t = FxTranscript("s1")
        t.onToolCall(buildJsonObject {
            put("toolCallId", "read-1")
            put("name", "read_file")
            put("kind", "read")
            put("title", "Reading")
            put("status", "completed")
        })
        assertEquals(ai.antigem.domain.model.ToolType.VIEW_FILE, t.toChatMessages().single().toolCalls.single().toolType)
    }

    @Test
    fun permissionCard_carriesTheOptionsAndClosesOnAnswer() {
        val t = FxTranscript("s1")
        val cardId = t.addPermissionCard(
            requestKey = "7",
            title = "Run the command?",
            toolName = "shell",
            toolType = ai.antigem.domain.model.ToolType.BASH,
            options = listOf(
                FxTranscript.choiceOf("allow", "Allow once"),
                FxTranscript.choiceOf("deny", "Reject")
            ),
            command = "rm -rf build",
            filePath = null
        )
        var card = t.toChatMessages().single().toolCalls.single()
        assertEquals(cardId, card.id)
        assertEquals("AWAITING_CHOICE", card.status)
        assertEquals(listOf("allow", "deny"), card.questionnaire?.questions?.single()?.options?.map { it.id })
        // the chat UI draws the card where its marker is in the message text
        assertTrue(t.toChatMessages().single().content.contains("<!-- tool_call:$cardId -->"))

        t.answerPermissionCard(cardId, "Allow once", allowed = true)
        card = t.toChatMessages().single().toolCalls.single()
        assertEquals("SUCCESS", card.status)
        assertEquals("Allowed", card.permission)
        assertTrue(card.output.contains("Run the command?"))
    }

    @Test
    fun planCard_listsItsEntries() {
        val t = FxTranscript("s1")
        t.onPlan(buildJsonObject {
            put("entries", kotlinx.serialization.json.JsonArray(listOf(
                buildJsonObject { put("content", "read the code"); put("status", "completed") },
                buildJsonObject { put("content", "write the fix"); put("status", "in_progress") }
            )))
        })
        val card = t.toChatMessages().single().toolCalls.single()
        assertEquals("plan", card.name)
        assertTrue(card.output.contains("[completed] read the code"))
        assertTrue(card.output.contains("[in_progress] write the fix"))
    }

    @Test
    fun retryPromptOf_findsTheRightPrompt() {
        val t = FxTranscript("s1")
        t.onUserChunk("u1", text("text", "first"))
        t.onAgentChunk(text("text", "one"))
        t.finishTurn()
        t.onUserChunk("u2", text("text", "second"))
        t.onAgentChunk(text("text", "two"))

        // retrying the reply sends the prompt it answered
        val reply = t.toChatMessages().last()
        assertEquals("second", t.retryPromptOf(reply.id)?.content)
        // retrying the prompt itself sends that prompt, not the previous one
        assertEquals("second", t.retryPromptOf("u2")?.content)
        assertNull(t.retryPromptOf("missing"))
    }

    @Test
    fun retryAfterAFailedSetupSendsTheAttemptedPrompt() {
        val t = FxTranscript("s1")
        t.onUserChunk("u1", text("text", "first"))
        t.onAgentChunk(text("text", "old answer"))
        t.finishTurn()
        // the send failed before reaching fx: the attempt is kept and the error follows
        t.onLocalUser("attempted", emptyList())
        t.addError("fx did not answer", "bridge offline")
        val errorId = t.toChatMessages().last().id
        assertEquals("attempted", t.retryPromptOf(errorId)?.content)
    }

    @Test
    fun aLocalTailSurvivesAReplay() {
        val t = FxTranscript("s1")
        t.onUserChunk("u1", text("text", "old"))
        t.onAgentChunk(text("text", "old answer"))
        t.finishTurn()
        t.onLocalUser("unsent prompt", listOf(ChatAttachment(name = "a.txt", path = "/a.txt")))
        t.addError("fx did not answer", "offline")

        val tail = t.takeLocalTail()
        assertEquals(2, tail.size)
        // the replay rebuilds the history without them
        t.reset("s1")
        t.onUserChunk("u1", text("text", "old"))
        t.onAgentChunk(text("text", "old answer"))
        t.finishTurn()
        t.restoreLocalTail(tail)

        val messages = t.toChatMessages()
        assertEquals(4, messages.size)
        assertEquals("unsent prompt", messages[2].content)
        assertEquals("a.txt", messages[2].attachments.single().name)
        assertEquals("offline", messages[3].content.substringAfter("\n\n"))
    }

    @Test
    fun takeLocalTailStopsAtAgentContent() {
        val t = FxTranscript("s1")
        t.onLocalUser("q", emptyList())
        t.onAgentChunk(text("text", "a"))
        t.finishTurn()
        assertTrue(t.takeLocalTail().isEmpty())
    }

    @Test
    fun trimToNewest_keepsTheEnd() {
        val t = FxTranscript("s1")
        repeat(10) { i ->
            t.onUserChunk("u$i", text("text", "q$i"))
            t.onAgentChunk(text("text", "a$i"))
            t.finishTurn()
        }
        t.trimToNewest(max = 6, keep = 4)
        val messages = t.toChatMessages()
        assertEquals(4, messages.size)
        assertEquals("q9", messages[2].content)
    }

    @Test
    fun error_isItsOwnAssistantMessage() {
        val t = FxTranscript("s1")
        t.onAgentChunk(text("text", "partial"))
        t.addError("fx did not answer", "connection closed")
        val messages = t.toChatMessages()
        assertEquals(2, messages.size)
        assertEquals("fx did not answer\n\nconnection closed", messages[1].content)
        assertTrue(!messages[1].isStreaming)
    }
}
