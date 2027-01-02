package ai.antigem.data.agent.agy

import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolType
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class AcpTranscriptTest {
    @Test fun usageSnapshotsFollowOnlyTheLastReplyOfTheirTurn() {
        val transcript = AcpTranscript("s")
        val usage = """{"sessionUpdate":"usage_update","used":15796,"size":1048576,
            "_meta":{"antigravity":{"turnUsage":{"inputTokens":15749,"outputTokens":47,
            "cachedReadTokens":0,"cachedWriteTokens":0,"thoughtTokens":40,"totalTokens":15796}}}}"""
        val first = decodeAcpPage("""{"success":true,"next":4,"events":[
            {"seq":1,"kind":"prompt","data":[]},
            {"seq":2,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"working"}}},
            {"seq":3,"kind":"update","data":$usage},
            {"seq":4,"kind":"update","data":$usage}
        ]}""")
        transcript.applyPage(first)
        transcript.applyPage(first)
        val actual = transcript.messages(true).mapNotNull { it.tokenUsage }.single()
        assertEquals(15749, actual.promptTokens)
        assertEquals(47, actual.outputTokens)
        assertEquals(40, actual.reasoningTokens)
        assertEquals(15796, actual.totalTokens)
        assertNull(actual.model)
        assertEquals(0L, actual.durationMs)
        val changed = usage.replace("Tokens\":0", "Tokens\":12")
        transcript.applyPage(decodeAcpPage("""{"success":true,"next":10,"events":[
            {"seq":5,"kind":"update","data":{"sessionUpdate":"agent_thought_chunk","content":{"text":"thinking"}}},
            {"seq":6,"kind":"update","data":$changed},
            {"seq":7,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"final"}}},
            {"seq":8,"kind":"update","data":{"sessionUpdate":"user_message_chunk","content":{"text":"again"}}},
            {"seq":9,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"next"}}},
            {"seq":10,"kind":"update","data":{"sessionUpdate":"usage_update","used":321,"size":1048576}}
        ]}"""))
        val reply = transcript.messages(false).single { it.tokenUsage != null }
        assertEquals("final", reply.content)
        assertEquals(actual.copy(cachedTokens = 12, cacheCreationTokens = 12), reply.tokenUsage)
        transcript.applyPage(first.copy(reset = true))
        assertEquals(actual, transcript.messages(false).mapNotNull { it.tokenUsage }.single())
    }

    @Test fun pendingUsageCannotCrossDoneOrPrompt() {
        val transcript = AcpTranscript("s")
        val usage = """{"sessionUpdate":"usage_update","_meta":{"antigravity":{"turnUsage":{"inputTokens":8,"outputTokens":2}}}}"""
        transcript.applyPage(decodeAcpPage("""{"success":true,"next":8,"events":[
            {"seq":1,"kind":"prompt","data":[]},
            {"seq":2,"kind":"update","data":$usage},
            {"seq":3,"kind":"prompt","data":[]},
            {"seq":4,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"second"}}},
            {"seq":5,"kind":"done","data":{}},
            {"seq":6,"kind":"update","data":$usage},
            {"seq":7,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"third"}}},
            {"seq":8,"kind":"update","data":{"sessionUpdate":"usage_update","_meta":{"antigravity":{"turnUsage":{"inputTokens":1}}}}}
        ]}"""))
        assertTrue(transcript.messages(false).all { it.tokenUsage == null })
    }

    @Test fun preserveAcpTokenUsageRestoresSavedTelemetryAcrossReplay() {
        val u1 = ai.antigem.domain.model.TokenUsage(promptTokens = 1000, outputTokens = 50, isAcpTurn = true)
        val u2 = ai.antigem.domain.model.TokenUsage(promptTokens = 2000, outputTokens = 80, cachedTokens = 900, isAcpTurn = true)
        val live = ai.antigem.domain.model.TokenUsage(promptTokens = 500, outputTokens = 20, isAcpTurn = true)
        val saved = listOf(
            ai.antigem.domain.model.ChatMessage(conversationId = "s", role = MessageRole.ASSISTANT, content = "ok", tokenUsage = u1),
            ai.antigem.domain.model.ChatMessage(conversationId = "s", role = MessageRole.ASSISTANT, content = "ok", tokenUsage = u2)
        )
        val replayed = listOf(
            ai.antigem.domain.model.ChatMessage(conversationId = "s", role = MessageRole.ASSISTANT, content = "ok", tokenUsage = null),
            ai.antigem.domain.model.ChatMessage(conversationId = "s", role = MessageRole.ASSISTANT, content = "ok", tokenUsage = null),
            ai.antigem.domain.model.ChatMessage(conversationId = "s", role = MessageRole.ASSISTANT, content = "fresh", tokenUsage = live)
        )
        val merged = preserveAcpTokenUsage(saved, replayed)
        assertEquals(listOf(u1, u2, live), merged.map { it.tokenUsage })
    }

    @Test fun fileEditsSurviveLaterOutput() {
        val transcript = AcpTranscript("s")
        transcript.applyPage(decodeAcpPage("""{"success":true,"events":[
            {"seq":1,"kind":"update","data":{"sessionUpdate":"tool_call","toolCallId":"t","content":[
                {"type":"diff","path":"x","oldText":"old","newText":"new"},
                {"type":"diff","path":"y","newText":"added"}]}},
            {"seq":2,"kind":"update","data":{"sessionUpdate":"tool_call_update","toolCallId":"t",
                "status":"completed","content":[{"type":"content","content":{"text":"ok"}}]}}
        ],"next":2}"""))
        val cards = transcript.messages(false).single().toolCalls
        assertEquals(listOf("x", "y", null), cards.map { it.filePath })
        assertEquals(listOf(false, true, false), cards.map { it.createdFile })
        assertEquals(listOf("-old\n+new", "+added", "ok"), cards.map { it.output })
        assertTrue(cards.all { it.status == "SUCCESS" })
    }

    @Test fun replayAndIncrementalToolUpdates() {
        val transcript = AcpTranscript("session")
        val first = decodeAcpPage("""{"success":true,"events":[
            {"seq":10,"kind":"prompt","data":[{"type":"text","text":"Fix"}]},
            {"seq":11,"kind":"update","data":{"sessionUpdate":"agent_thought_chunk","content":{"text":"Inspect"}}},
            {"seq":12,"kind":"update","data":{"sessionUpdate":"tool_call","toolCallId":"a","title":"Edit","kind":"edit"}}
        ],"next":12,"more":true,"busy":true}""")
        transcript.applyPage(first)
        transcript.applyPage(first)
        assertEquals(12L, transcript.next)
        val second = decodeAcpPage("""{"success":true,"events":[
            {"seq":13,"kind":"update","data":{"sessionUpdate":"tool_call_update","toolCallId":"a","status":"completed",
             "content":[{"type":"diff","path":"x","oldText":"old","newText":"new"}],"extension":42}},
            {"seq":14,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"Done"}}}
        ],"next":14,"permissions":[{"key":"k","options":[{"optionId":"once","kind":"allow_once"}]}]}""")
        transcript.applyPage(second)
        val rows = transcript.messages(false)
        assertEquals(4, rows.size)
        assertEquals(MessageRole.USER, rows.first().role)
        assertEquals("Inspect", rows[1].thoughtText)
        val tool = rows[2].toolCalls.single()
        assertEquals(ToolType.EDIT_FILE, tool.toolType)
        assertEquals("SUCCESS", tool.status)
        assertEquals("-old\n+new", tool.output)
        assertTrue(rows[2].rawPayload!!.contains("extension"))
        assertEquals("Done", rows.last().content)
        assertEquals("once", second.permissions.single().allowOption()?.optionId)
        transcript.applyPage(first.copy(reset = true))
        assertEquals(3, transcript.messages(true).size)
        assertEquals(12L, transcript.next)
    }

    @Test fun truncatedHistoryUsesOnlyUniqueBoundary() {
        val history = listOf(AgyRemoteMessage("user", "older"), AgyRemoteMessage("user", "newer"))
        val row = ai.antigem.domain.model.ChatMessage(conversationId = "id", role = MessageRole.USER, content = "newer")
        val tail = listOf(row)
        assertEquals(listOf("older", "newer"), restoreAcpHistory("id", history, tail).map { it.content })
        assertEquals(tail, restoreAcpHistory("id", history + history.last(), tail))
    }

    @Test fun repeatedPromptAfterRejectionKeepsPriorAnswer() {
        val transcript = AcpTranscript("id")
        val page = decodeAcpPage("""{"success":true,"truncated":true,"events":[
            {"seq":20,"kind":"prompt","historyBefore":2,"data":[{"type":"text","text":"again"}]},
            {"seq":21,"kind":"update","data":{"sessionUpdate":"agent_message_chunk","content":{"text":"checking"}}},
            {"seq":22,"kind":"update","data":{"sessionUpdate":"tool_call","toolCallId":"t","title":"command"}},
            {"seq":23,"kind":"permission_resolved","data":{"optionId":"reject_once"}},
            {"seq":24,"kind":"done","data":{"stopReason":"cancelled"}}
        ],"next":24}""")
        val history = listOf(AgyRemoteMessage("user", "again"), AgyRemoteMessage("assistant", "first answer"),
            AgyRemoteMessage("user", "again"), AgyRemoteMessage("assistant", "checking"))
        for (reset in listOf(false, true)) {
            transcript.applyPage(page.copy(reset = reset))
            val rows = transcript.workerHistory("id", history, transcript.messages(false))
            assertEquals(listOf("again", "first answer", "again", "checking"),
                rows.map { it.content }.filter { it.isNotBlank() })
            assertEquals(1, rows.flatMap { it.toolCalls }.size)
        }
    }

    @Test fun promptBlocks() {
        val image = ChatAttachment(name = "a", path = "/a", base64 = "YQ==", isImage = true)
        val blocks = acpAttachments(listOf(image, image.copy(isImage = false, isAudio = true),
            image.copy(isImage = false), image.copy(base64 = null, reference = true)))
        assertEquals(listOf("image", "audio", "resource", "resource_link"),
            blocks.map { it.jsonObject.getValue("type").jsonPrimitive.content })
    }

    @Test(expected = IllegalStateException::class)
    fun rejectsApplicationError() {
        decodeAcpPage("""{"success":false,"error":"offline"}""")
    }

    @Test fun mcpToolResourceLinkDoesNotLeakIntoImages() {
        val transcript = AcpTranscript("chat-mcp")
        val page = decodeAcpPage(
            """{"success":true,"next":1,"reset":true,"events":[
                {"seq":1,"kind":"update","data":{"sessionUpdate":"tool_call_update","toolCallId":"t1","kind":"execute",
                 "title":"MCP Tool fetch_content","status":"completed",
                 "rawInput":{"url":"https://antigravity.google/terms"},
                 "rawOutput":"\"file:///tmp/mcp_tool_output.txt\"",
                 "content":[{"type":"content","content":{"type":"resource_link","name":"mcp_tool_output","uri":"file:///tmp/mcp_tool_output.txt"}}]}}
            ]}"""
        )
        transcript.applyPage(page)
        val tool = transcript.messages(false).flatMap { it.toolCalls }.single()
        assertEquals(ai.antigem.domain.model.ToolType.MCP, tool.toolType)
        assertEquals("fetch_content", tool.name)
        assertEquals(emptyList<ChatAttachment>(), tool.images)
        assertEquals("file:///tmp/mcp_tool_output.txt", tool.output.removeSurrounding("\""))
    }

    @Test fun liveCompactPromptBecomesSummaryPill() {
        val transcript = AcpTranscript("chat-compact")
        transcript.applyPage(decodeAcpPage("""{"success":true,"next":1,"events":[
            {"seq":1,"kind":"prompt","data":[{"type":"text","text":"/compact"}]}
        ]}"""))
        val row = transcript.messages(false).single()
        assertEquals(MessageRole.SUMMARY, row.role)
        assertEquals(ai.antigem.i18n.L.agent.codexTranscript.theConversationWasCompacted, row.content)
        assertEquals(ai.antigem.i18n.L.agent.codexTranscript.theConversationWasCompacted, row.contextSummary)
    }

    @Test fun replayedChunkedCompactCommandBecomesSummaryPill() {
        val transcript = AcpTranscript("chat-compact-replay")
        transcript.applyPage(decodeAcpPage("""{"success":true,"next":2,"events":[
            {"seq":1,"kind":"update","data":{"sessionUpdate":"user_message_chunk","content":{"text":"/com"}}},
            {"seq":2,"kind":"update","data":{"sessionUpdate":"user_message_chunk","content":{"text":"pact"}}}
        ]}"""))
        val row = transcript.messages(false).single()
        assertEquals(MessageRole.SUMMARY, row.role)
        assertEquals(ai.antigem.i18n.L.agent.codexTranscript.theConversationWasCompacted, row.content)
        assertEquals(ai.antigem.i18n.L.agent.codexTranscript.theConversationWasCompacted, row.contextSummary)
    }

    @Test fun regularPromptsRemainUserMessages() {
        val transcript = AcpTranscript("chat-regular")
        transcript.applyPage(decodeAcpPage("""{"success":true,"next":2,"events":[
            {"seq":1,"kind":"prompt","data":[{"type":"text","text":"/compact the readme"}]},
            {"seq":2,"kind":"prompt","data":[{"type":"text","text":"hello"}]}
        ]}"""))
        val rows = transcript.messages(false)
        assertEquals(listOf(MessageRole.USER, MessageRole.USER), rows.map { it.role })
        assertEquals(listOf("/compact the readme", "hello"), rows.map { it.content })
    }
}
