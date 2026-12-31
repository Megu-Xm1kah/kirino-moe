package ai.antigem.ui.chat

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.MarkdownBlock
import org.junit.Assert.*
import org.junit.Test

class ToolRowGroupingTest {
    private fun call(index: Int) = ToolCall(id = "tool" + index, command = "echo ok", name = "shell",
        toolType = ToolType.BASH, status = "SUCCESS", durationMs = 5L)

    private fun item(index: Int, tool: ToolCall = call(index)) =
        ChatFeedItem.AssistantBlock("reply", index, MarkdownBlock.AgentTool(tool), index == 0, false)

    @Test fun onlyConsecutiveRunsOfThreeOrMoreCollapseWithoutReordering() {
        val feed = (0..2).map { item(it) } + item(3).copy(block = MarkdownBlock.Paragraph("commentary")) +
            (4..5).map { item(it) } + (6..9).map { item(it, call(it).copy(toolType = ToolType.LIST_DIR)) }
        val rows = groupToolRows(feed)
        assertEquals(listOf(3, 1, 1, 1, 4), rows.map { it.items.size })
        assertEquals(feed, rows.flatMap { it.items })
        assertEquals(listOf("tool0", "tool1", "tool2"), rows.first().tools.map { it.id })
        assertEquals(15L, rows.first().summary.summedDurationMs)
        assertEquals(3, rows.first().summary.outcomes[ToolRowOutcome.SUCCESS])
        assertNull(rows.first().summary.thoughtCount)
        assertFalse(groupToolRows(listOf(item(1), item(2), item(4))).any { it.grouped })
    }

    @Test fun feedTogglePreservesOriginalKeysAndRailOnExpansion() {
        val feed = (0..2).map { item(it).copy(timelineEnd = it == 2) }
        assertSame(feed, feed.foldToolRuns(false, emptySet()))
        val header = feed.foldToolRuns(true, emptySet()).single() as ChatFeedItem.StepGroup
        assertTrue(header.connectedAbove)
        assertFalse(header.connectedBelow)
        assertFalse(header.expanded)
        val opened = feed.foldToolRuns(true, setOf(header.key))
        assertEquals(header.copy(expanded = true), opened.first())
        assertEquals(feed, opened.drop(1))
        val standalone = (0..2).map { item(it) }.foldToolRuns(true, emptySet())
        assertFalse((standalone.single() as ChatFeedItem.StepGroup).connectedAbove)
    }

    @Test fun expandedActivityKeepsItsRowsVisibleAlongsideStandaloneRuns() {
        val steps = (0..4).map { item(it) }
        val header = ChatFeedItem.StepGroup("activity", steps, true, false, 0L, 0L)
        val activity = listOf(header) + steps.map { it.copy(timelineEnd = it == steps.last()) }
        val standalone = (8..10).map { item(it) }
        val result = (activity + standalone).foldToolRuns(true, emptySet())
        assertEquals(activity, result.dropLast(1))
        assertEquals(standalone, (result.last() as ChatFeedItem.StepGroup).steps)
    }

    @Test fun failuresApprovalsAndInteractiveCardsBreakRuns() {
        val middle = call(2)
        val boundaries = listOf("RUNNING", "PENDING_APPROVAL", "AWAITING_CHOICE", "FAILED", "REJECTED",
            "TERMINATED", "PENDING").map { middle.copy(status = it) } +
            listOf(ToolType.MCP, ToolType.ASK_CHOICE, ToolType.GENERATE_IMAGE, ToolType.SYSTEM_NOTIFICATION,
                ToolType.UNKNOWN).map { middle.copy(toolType = it) } +
            listOf(middle.copy(exitCode = 2), middle.copy(linkedConversationId = "child"),
                middle.copy(toolType = ToolType.VIEW_FILE, detailPending = true, filePath = "/repo/photo.PNG"),
                middle.copy(output = "file:///preview.png"))
        for (barrier in boundaries) {
            val feed = listOf(item(0), item(1), item(2, barrier), item(3), item(4))
            assertEquals(5, groupToolRows(feed).size)
        }
    }

    @Test fun compoundInvocationIsOneCallAndThoughtsAreSeparate() {
        val shell = item(0, call(0).copy(command = "git status && git diff && git log"))
        val thought = item(1).copy(block = MarkdownBlock.AgentThought("checking"))
        val rows = groupToolRows(listOf(shell, thought, item(2), item(3)))
        assertEquals(4, rows.size)
        assertTrue(rows.first().tools.single().isCompoundCommand)
        assertEquals(1, rows.first().summary.toolCount)
        assertEquals(1, rows[1].summary.thoughtCount)
        val failed = toolRowMetadata(call(4).copy(exitCode = 17, durationMs = null))
        val summary = summarizeToolRows(rows.first().tools + failed)
        assertEquals(1, summary.outcomes[ToolRowOutcome.FAILED])
        assertNull(summary.summedDurationMs)
    }
}
