package ai.antigem.ui.chat

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatFeedItem.AssistantBlock
import ai.antigem.ui.chat.ChatFeedItem.StepGroup
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.toolCallHeadline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StepGroupsTest {
    private fun row(index: Int, block: MarkdownBlock = MarkdownBlock.AgentThought("thinking")) =
        AssistantBlock("reply", index, block, false, false)

    @Test fun latestRunningToolWinsOverLaterCompletionAndStreamingThought() {
        val older = row(0, MarkdownBlock.AgentTool(ToolCall(command = "first", status = "RUNNING")))
        val currentTool = ToolCall(command = "second\nprivate", status = "RUNNING")
        val current = row(1, MarkdownBlock.AgentTool(currentTool))
        val doneTool = ToolCall(command = "finished", status = "SUCCESS")
        val done = row(2, MarkdownBlock.AgentTool(doneTool))
        val thought = row(3, MarkdownBlock.AgentThought("private", isStreaming = true))
        val steps = listOf(older, current, done, thought)
        assertEquals(toolCallHeadline(currentTool), liveStepLabel(steps))
        assertFalse(liveStepLabel(steps).orEmpty().contains("private"))
        assertEquals(L.chat.stepGroupPill.thinking, liveStepLabel(listOf(thought, done)))
        assertEquals(toolCallHeadline(doneTool), liveStepLabel(listOf(row(0), done)))
        assertNull(liveStepLabel(emptyList()))
        assertNull(liveStepLabel(listOf(row(0))))
    }

    @Test fun aggregateEditHasOneLabelAndKeepsRealPaths() {
        val edit = ToolCall(name = "files_changed", command = "Files changed",
            toolType = ToolType.EDIT_FILE, status = "SUCCESS")
        assertEquals(L.components.agentToolCallCard.filesChanged, toolCallHeadline(edit))
        val running = edit.copy(status = "RUNNING")
        assertEquals(L.components.agentToolCallCard.editingFiles, toolCallHeadline(running))
        assertEquals("${L.components.agentToolCallCard.editingFile} Main.kt",
            toolCallHeadline(running.copy(filePath = "/repo/Main.kt"), "/repo"))
        assertEquals("${L.components.agentToolCallCard.editedFile} Main.kt",
            toolCallHeadline(edit.copy(filePath = "/repo/Main.kt"), "/repo"))
        assertEquals("${L.components.agentToolCallCard.editedFile} Files changed",
            toolCallHeadline(edit.copy(name = "edit_file", filePath = "/repo/Files changed"), "/repo"))
    }

    @Test fun toolCallHeadlineAndSummarizeFormatCleanToolActs() {
        val readFile = ToolCall(
            name = "read_file",
            toolType = ToolType.VIEW_FILE,
            command = "/repo/app/src/ChatScreen.kt (lines 6074-6164)",
            filePath = "/repo/app/src/ChatScreen.kt",
            status = "SUCCESS"
        )
        assertEquals(
            "${L.components.agentToolCallCard.readFile} ChatScreen.kt (lines 6074-6164)",
            toolCallHeadline(readFile, project = "/repo")
        )

        val bash = ToolCall(
            name = "run_command",
            toolType = ToolType.BASH,
            command = "cd /repo && git status",
            status = "SUCCESS"
        )
        assertEquals("${L.chat.stepGroupPill.ran} git status", toolCallHeadline(bash))

        val mcp = ToolCall(
            name = "mcp__kirino__chat_status",
            toolType = ToolType.MCP,
            command = "kirino / chat_status",
            status = "SUCCESS"
        )
        assertEquals("${L.components.chatMcp.chatStatus} Kirino", toolCallHeadline(mcp))

        val steps = listOf(
            row(0, MarkdownBlock.AgentTool(readFile)),
            row(1, MarkdownBlock.AgentTool(bash)),
            row(2, MarkdownBlock.AgentTool(mcp))
        )
        assertEquals("${L.components.chatMcp.chatStatus} Kirino", liveStepLabel(steps, project = "/repo"))
        assertEquals("${L.components.chatMcp.chatStatus} Kirino", summarize(steps, project = "/repo").latest)
    }

    @Test fun latestGroupKeepsKeyWhenStepsArriveAndExpansionChanges() {
        val running = row(3, MarkdownBlock.AgentTool(ToolCall(command = "first", status = "RUNNING")))
        val initial = listOf(row(0), row(1, MarkdownBlock.Paragraph("progress")), running)
        val key = StepGroups.apply(initial, true, 1, emptySet(), emptyList())
            .filterIsInstance<StepGroup>().last().key
        val latest = StepGroups.apply(initial + row(4), true, 1, setOf(key), emptyList())
            .filterIsInstance<StepGroup>().last()
        assertEquals(key, latest.key)
        assertTrue(latest.expanded)
        assertTrue(latest.live)
        assertEquals(2, latest.steps.size)
    }

    private val notice = MarkdownBlock.AgentTool(ToolCall(command = "", toolType = ToolType.SYSTEM_NOTIFICATION))
    private val named = MarkdownBlock.AgentTool(ToolCall(command = "", name = "system_notice"))
    private val rows = listOf(row(0), row(1, notice), row(2, named), row(3), row(4, notice))

    @Test fun imagesSplitRunsAndPendingPromptsDoNotCrossBoundaries() {
        val pending = row(3, MarkdownBlock.AgentTool(ToolCall(command = "?", status = "PENDING_APPROVAL")))
        for (call in listOf(
            ToolCall(command = "", toolType = ToolType.GENERATE_IMAGE),
            ToolCall(command = "", output = "data:image/png;base64,AAAA"),
            ToolCall(command = "", output = "file:///preview.webp?size=2"),
            ToolCall(command = "", images = listOf(ai.antigem.domain.model.ChatAttachment("id", "img", "path", true)))
        )) {
            val image = row(1, MarkdownBlock.AgentTool(call))
            val feed = StepGroups.apply(listOf(row(0), image, row(2), pending), true, 1, emptySet(), emptyList())
            assertEquals(listOf(false, true), feed.filterIsInstance<StepGroup>().map { it.waiting })
            assertEquals(listOf(image, pending), feed.filterIsInstance<AssistantBlock>())
        }
        val unrelated = StepGroups.apply(listOf(row(0), pending.copy(messageId = "other")), true, 1, emptySet(), emptyList())
        assertFalse(unrelated.filterIsInstance<StepGroup>().single().waiting)
    }

    @Test fun submittedChoiceDoesNotSplitOrPauseActivity() {
        val submitted = row(1, MarkdownBlock.AgentTool(ToolCall(command = "", status = "SUCCESS", toolType = ToolType.ASK_CHOICE)))
        val feed = StepGroups.apply(listOf(row(0), submitted, row(2)), true, 2, emptySet(), emptyList())
        val group = feed.filterIsInstance<StepGroup>().single()
        assertFalse(group.waiting)
        assertEquals(2, group.steps.size)
        assertEquals(submitted, feed.last())
    }

    @Test fun terminalToolStillDeterminesInterruptionAfterFinalThought() {
        for (status in listOf("STOPPED", "REJECTED", "TERMINATED", "CANCELLED")) {
            val tool = row(0, MarkdownBlock.AgentTool(ToolCall(command = "", status = status)))
            assertTrue(endedInterrupted(listOf(tool, row(1))))
            assertFalse(endedInterrupted(listOf(tool, row(1), row(2, MarkdownBlock.AgentTool(
                ToolCall(command = "", status = "SUCCESS"))))))
        }
    }

    @Test fun promptsAndErrorsRemainAccessibleAcrossAssistantFooters() {
        val message = ChatMessage(id = "reply", conversationId = "timeline",
            role = MessageRole.ASSISTANT, content = "", isStreaming = true)
        val pending = row(1, MarkdownBlock.AgentTool(ToolCall(command = "approve", status = "PENDING_APPROVAL")))
        val error = row(2, MarkdownBlock.AgentError(title = "Error"))
        val footer = ChatFeedItem.AssistantFooter(message)
        val input = listOf(row(0), pending, error, footer, row(3).copy(messageId = "next"))
        val closed = StepGroups.apply(input, true, 2, emptySet(), listOf(message))
        val group = closed.filterIsInstance<StepGroup>().single()
        assertTrue(group.waiting)
        assertFalse(group.live)
        assertEquals(listOf(pending, error, footer), closed.drop(1))
        val open = StepGroups.apply(input, true, 2, setOf(group.key), listOf(message))
        assertEquals(input.map { it.key }, open.drop(1).map { it.key })
    }

    @Test fun noticesFoldIntoOneRunAndPreserveExpandedOrder() {
        val first = (0..32).map { row(it, MarkdownBlock.AgentTool(ToolCall(command = "a"))) }
        val last = (35..100).map { row(it, MarkdownBlock.AgentTool(ToolCall(command = "b"))).copy(messageId = "b") }
        val input = first + row(33, notice) + row(34, named) + last
        val closed = StepGroups.apply(input, true, 99, emptySet(), emptyList())
        val group = closed.filterIsInstance<StepGroup>().single()
        assertEquals(101, summarize(group.steps).tools)
        assertEquals(emptyList<ChatFeedItem>(), closed.drop(1))
        val open = StepGroups.apply(input, true, 99, setOf(group.key), emptyList())
        assertEquals(input.map { it.key }, open.drop(1).map { it.key })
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
        val divider = MarkdownBlock.AgentError(title = "Note")
        val input = listOf(row(0, prose), row(1), row(2, prose), row(3, divider), row(4, prose), row(5), row(6, prose))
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
            val note = MarkdownBlock.Paragraph("Note")
            val input = listOf(row(0), row(1, note), ChatFeedItem.User(message), row(2, note), row(3))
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
        assertEquals(rows, StepGroups.apply(rows, true, 6, emptySet(), emptyList()))
    }

    @Test fun standaloneGrepNoMatchDoesNotCountAsFailedInSummaryOrLabel() {
        val noMatch = row(0, MarkdownBlock.AgentTool(
            ToolCall(command = "grep -n 'needle' src/App.kt", status = "FAILED", exitCode = 1)
        ))
        val exitTwo = row(1, MarkdownBlock.AgentTool(
            ToolCall(command = "grep -n 'needle' src/App.kt", status = "FAILED", exitCode = 2)
        ))
        val withOutput = row(2, MarkdownBlock.AgentTool(
            ToolCall(command = "grep -n 'needle' src/App.kt", status = "FAILED", exitCode = 1, output = "grep: src/App.kt: Permission denied")
        ))

        assertEquals(0, summarize(listOf(noMatch)).failed)
        assertEquals("${L.chat.stepGroupPill.ran}: grep -n 'needle' src/App.kt", stepLabel(noMatch))

        assertEquals(1, summarize(listOf(exitTwo)).failed)
        assertEquals("${L.common.failed}: grep -n 'needle' src/App.kt", stepLabel(exitTwo))

        assertEquals(1, summarize(listOf(withOutput)).failed)
        assertEquals("${L.common.failed}: grep -n 'needle' src/App.kt", stepLabel(withOutput))

        val combined = summarize(listOf(noMatch, exitTwo, withOutput))
        assertEquals(3, combined.tools)
        assertEquals(2, combined.failed)
    }

    @Test fun disabledGroupingPreservesCallbackAndTimelineMetadata() {
        fun callbackMessage(msgId: String, chatId: String) = ChatMessage(
            id = msgId,
            conversationId = "timeline",
            role = MessageRole.USER,
            content = "[from codex chat $chatId] [callback] settled: Check\nchat: $chatId\nstatus: idle\n" +
                "Details: chat_status with id $chatId; continue: chat_prompt with id $chatId."
        )
        val firstCallback = callbackMessage("cb1", "abcdef12")
        val secondCallback = callbackMessage("cb2", "fedcba98")
        val assistant = ChatMessage(
            id = "a1",
            conversationId = "timeline",
            role = MessageRole.ASSISTANT,
            content = "Checking worker output",
            thoughtText = "inspecting"
        )
        val trailing = ChatMessage(
            id = "a2",
            conversationId = "timeline",
            role = MessageRole.ASSISTANT,
            content = "Done"
        )
        val input = listOf(
            ChatFeedItem.User(firstCallback),
            row(0),
            row(1),
            row(2, MarkdownBlock.Paragraph("Checking worker output")),
            ChatFeedItem.AssistantFooter(assistant),
            ChatFeedItem.User(secondCallback),
            row(3, MarkdownBlock.Paragraph("Done")),
            ChatFeedItem.AssistantFooter(trailing)
        )

        val feed = StepGroups.apply(input, false, 1, emptySet(), listOf(firstCallback, assistant, secondCallback, trailing))
        assertTrue(feed.filterIsInstance<StepGroup>().isEmpty())
        val callbacks = feed.filterIsInstance<ChatFeedItem.User>()
        assertEquals(listOf(false, true), callbacks.map { it.connectedAbove })
        assertEquals(listOf(true, false), callbacks.map { it.connectedBelow })
        assertEquals(listOf(false, false, false, null), feed.filterIsInstance<AssistantBlock>().map { it.timelineEnd })
        assertEquals(listOf(true, false), feed.filterIsInstance<ChatFeedItem.AssistantFooter>().map { it.onTimeline })
    }
}
