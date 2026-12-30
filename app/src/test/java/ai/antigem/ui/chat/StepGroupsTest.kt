package ai.antigem.ui.chat

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.chat.ChatFeedItem.AssistantBlock
import ai.antigem.ui.chat.ChatFeedItem.StepGroup
import ai.antigem.ui.components.MarkdownBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepGroupsTest {
    private fun row(index: Int, block: MarkdownBlock = MarkdownBlock.AgentThought("thinking")) =
        AssistantBlock("reply", index, block, false, false)

    private val notice = MarkdownBlock.AgentTool(ToolCall(command = "", toolType = ToolType.SYSTEM_NOTIFICATION))
    private val named = MarkdownBlock.AgentTool(ToolCall(command = "", name = "system_notice"))
    private val rows = listOf(row(0), row(1, notice), row(2, named), row(3), row(4, notice))

    @Test fun connectsOnlyBoundedNoticesForEveryExpansionCombination() {
        for (first in listOf(false, true)) for (last in listOf(false, true)) {
            val open = buildSet {
                if (first) add("steps_${rows[0].key}")
                if (last) add("steps_${rows[3].key}")
            }
            val feed = StepGroups.apply(rows, true, 1, open, emptyList())
            val headers = feed.filterIsInstance<StepGroup>()
            assertEquals(2, headers.size)
            assertFalse(headers.first().connectedAbove)
            assertTrue(headers.first().connectedBelow)
            assertTrue(headers.last().connectedAbove)
            assertFalse(headers.last().connectedBelow)
            val blocks = feed.filterIsInstance<AssistantBlock>()
            assertEquals(rows.filter { it.blockIndex != 0 || first }.filter { it.blockIndex != 3 || last }.map { it.key },
                blocks.map { it.key })
            for (block in blocks) when (block.blockIndex) {
                4 -> assertNull(block.timelineEnd)
                3 -> assertEquals(true, block.timelineEnd)
                else -> assertEquals(false, block.timelineEnd)
            }
        }
    }

    @Test fun numberedPlanBridgesGroupsButFinalListStaysFullWidth() {
        val plan = listOf(
            MarkdownBlock.Paragraph("[PLAN]"), MarkdownBlock.Numbered("1", "Inspect"),
            MarkdownBlock.Bullet(1, "Check"), MarkdownBlock.Task(false, "Verify"),
            MarkdownBlock.Header(2, "Progress"), MarkdownBlock.Blockquote("Running")
        )
        val input = listOf(row(0)) + plan.mapIndexed { i, block -> row(i + 1, block) } +
            listOf(row(7), row(8, plan[1]))
        val feed = StepGroups.apply(input, true, 1, emptySet(), emptyList())
        assertEquals(List<Boolean?>(plan.size) { false } + listOf(null),
            feed.filterIsInstance<AssistantBlock>().map { it.timelineEnd })
        assertTrue(feed.filterIsInstance<StepGroup>().last().connectedAbove)
    }

    @Test fun onlyProseBetweenGroupsJoinsTheRail() {
        val prose = MarkdownBlock.Paragraph("Checking the result")
        val input = listOf(row(0, prose), row(1), row(2, prose), row(3, notice), row(4, prose), row(5), row(6, prose))
        val feed = StepGroups.apply(input, true, 1, setOf("steps_${input[1].key}"), emptyList())
        assertEquals(listOf(null, false, false, false, false, null),
            feed.filterIsInstance<AssistantBlock>().map { it.timelineEnd })
        val headers = feed.filterIsInstance<StepGroup>()
        assertTrue(headers.first().connectedBelow)
        assertTrue(headers.last().connectedAbove)
    }

    @Test fun parsedAssistantMessagesConnectThroughFootersUntilUserPrompt() {
        fun assistant(id: String, text: String) = ChatMessage(
            id = id, conversationId = "timeline", role = MessageRole.ASSISTANT, content = text, thoughtText = "checking"
        )
        val messages = listOf(
            assistant("a", "Progress"),
            assistant("b", "Final answer"),
            ChatMessage(id = "u", conversationId = "timeline", role = MessageRole.USER, content = "Next question"),
            assistant("c", "Another answer")
        )
        val input = ChatFeedCache.buildFeedItems(messages, "")
        val feed = StepGroups.apply(input, true, 1, emptySet(), messages)
        val headers = feed.filterIsInstance<StepGroup>()
        assertEquals(listOf(false, true, false), headers.map { it.connectedAbove })
        assertEquals(listOf(true, false, false), headers.map { it.connectedBelow })
        assertEquals(listOf(true, false, false), feed.filterIsInstance<ChatFeedItem.AssistantFooter>().map { it.onTimeline })
        assertEquals(listOf(false, null, null), feed.filterIsInstance<AssistantBlock>().map { it.timelineEnd })
        assertEquals(input.map { it.key }, feed.map { it.key.removePrefix("steps_") })
    }

    @Test fun onlyValidatedCallbacksBridgeProgressAndExpandedSteps() {
        val id = "abcdef12"
        val body = "[from codex chat $id] [callback] settled: Check\nchat: $id\nstatus: idle\n" +
            "Details: chat_status with id $id; continue: chat_prompt with id $id."
        for (valid in listOf(true, false)) {
            val message = ChatMessage(
                id = "callback", conversationId = "timeline", role = MessageRole.USER,
                content = if (valid) body else body.replace("chat: $id", "chat: other123")
            )
            val input = listOf(row(0), row(1, notice), ChatFeedItem.User(message), row(2, named), row(3))
            val feed = StepGroups.apply(input, true, 1, setOf("steps_${row(0).key}"), listOf(message))
            val callback = feed.filterIsInstance<ChatFeedItem.User>().single()
            assertEquals(valid, callback.connectedAbove)
            assertEquals(valid, callback.connectedBelow)
            val headers = feed.filterIsInstance<StepGroup>()
            assertEquals(valid, headers.first().connectedBelow)
            assertEquals(valid, headers.last().connectedAbove)
            val blocks = feed.filterIsInstance<AssistantBlock>()
            assertEquals(!valid, blocks.first().timelineEnd)
            assertEquals(if (valid) listOf(false, false) else listOf(null, null),
                blocks.drop(1).map { it.timelineEnd })
        }
    }

    @Test fun dividerBreaksEvenWithProgressOnBothSides() {
        val prose = MarkdownBlock.Paragraph("Progress")
        val input = listOf(row(0), row(1, prose), ChatFeedItem.Divider("gap", "Gap"), row(2, prose), row(3))
        val feed = StepGroups.apply(input, true, 1, emptySet(), emptyList())
        assertTrue(feed.filterIsInstance<StepGroup>().none { it.connectedAbove || it.connectedBelow })
        assertTrue(feed.filterIsInstance<AssistantBlock>().all { it.timelineEnd == null })
    }

    @Test fun disabledAndBelowThresholdRowsStayUntouched() {
        assertEquals(rows, StepGroups.apply(rows, false, 1, emptySet(), emptyList()))
        assertEquals(rows, StepGroups.apply(rows, true, 2, emptySet(), emptyList()))
    }
}
