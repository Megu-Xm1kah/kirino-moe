package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.workerCallbackPreview
import org.junit.Assert.*
import org.junit.Test

class ChatMcpWorkersTest {
    @Test fun remapRekeysUnchangedStepsLinksBadgesAndConfigurationsTogether() {
        fun step(id: String, event: String, model: String): ChatFeedItem.AssistantBlock {
            val call = ToolCall(command = "", name = "mcp__kirino__chat_prompt", toolType = ToolType.MCP,
                status = "SUCCESS", output = """{"id":"$id","dispatch":{"version":1,"event":"$event","action":"chat_prompt","model":"$model"}}""")
            return ChatFeedItem.AssistantBlock("reply", 0, MarkdownBlock.AgentTool(call), true, true)
        }
        val steps = listOf(step("temporary1", "dispatch1", "first"), step("canonical1", "dispatch2", "second"))
        val aliases = mapOf("temporary1" to "canonical1", "parentTmp" to "parentId")
        assertEquals(listOf("temporary1", "canonical1"), chatMcpWorkerIds(steps))
        assertEquals(listOf("canonical1"), chatMcpWorkerIds(steps, aliases))
        assertEquals(setOf("canonical1"), dispatchTargets(steps, aliases))
        val grouped = workerDispatchGroups(steps, aliases)
        assertEquals(setOf("canonical1"), grouped.keys)
        assertEquals(listOf("first", "second"), grouped.getValue("canonical1").map { it.config.model })
        val real = Conversation(id = "canonical1", title = "Confirmed")
        val workers = sessionWorkers("parentId", listOf(Conversation(id = "parentId"), real,
            Conversation(id = "temporary1")), mapOf("temporary1" to "parentTmp"), emptySet(), aliases)
        assertEquals(listOf(real), workers)
    }

    @Test fun onlySuccessfulDispatchOperationsReceiveSplitNodes() {
        fun step(action: String, status: String = "SUCCESS"): ChatFeedItem.AssistantBlock {
            val call = ToolCall(command = "", name = "mcp__kirino__chat_$action", toolType = ToolType.MCP,
                status = status, output = """{"id":"worker123"}""")
            return ChatFeedItem.AssistantBlock("reply", 0, MarkdownBlock.AgentTool(call), true, true)
        }
        assertEquals(setOf("worker123"), dispatchTargets(listOf(step("new"), step("prompt"))))
        assertTrue(dispatchTargets(listOf(step("status"), step("prompt", "FAILED"))).isEmpty())
    }

    @Test fun nativeDispatchRequiresExplicitLinkAndRecognizedAction() {
        fun step(name: String, link: String? = "child", status: String = "SUCCESS") =
            ChatFeedItem.AssistantBlock("reply", 0, MarkdownBlock.AgentTool(
                ToolCall(command = "", name = name, toolType = ToolType.UNKNOWN,
                    linkedConversationId = link, status = status)
            ), true, true)
        val aliases = mapOf("child" to "canonical")
        val calls = listOf(step("spawnAgent", status = "RUNNING"), step("sendInput"))
        assertEquals(listOf("canonical"), chatMcpWorkerIds(calls, aliases))
        assertEquals(listOf("chat_new", "chat_prompt"), dispatchActions(calls, aliases)["canonical"])
        val native = listOf(step("subagent"))
        assertEquals(listOf("canonical"), chatMcpWorkerIds(native, aliases))
        assertEquals(listOf("chat_new"), dispatchActions(native, aliases)["canonical"])
        val ignored = listOf(step("subagent", null), step("subagent", status = "FAILED"), step("wait"), step("spawn_agent", null), step("Agent", status = "FAILED"))
        assertTrue(chatMcpWorkerIds(ignored).isEmpty())
        assertTrue(dispatchTargets(ignored).isEmpty())
    }

    @Test fun progressRequiresExpandedGroupWithEvidenceOfActivity() {
        assertFalse(showWorkerProgress(false, 1, 1, 0))
        assertFalse(showWorkerProgress(true, 0, 0, 0))
        assertTrue(showWorkerProgress(true, 1, 0, 0))
        assertTrue(showWorkerProgress(true, 0, 1, 0))
        assertTrue(showWorkerProgress(true, 0, 0, 1))
    }

    @Test fun callbackPreviewOmitsEmptyRowsAndUsesDeliveredSummary() {
        assertNull(workerCallbackPreview(""))
        assertNull(workerCallbackPreview("  \n\t"))
        assertEquals("All green", workerCallbackPreview("~~~\noutput\n~~~\nAll green"))
        assertEquals(240, workerCallbackPreview("x".repeat(300))?.length)
    }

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
