package ai.antigem.ui.chat

import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.ui.components.MarkdownBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The streaming-parse boundaries: app blocks, multiline display math, and offset starts. */
class ChatFeedCacheStreamingTest {

    private val noTools = emptyList<ToolCall>()

    /data/user/0/kirino.moe/files/home/projects/kirino-audit-perf/app/src/test/java/ai/antigemest fun collidingTextAndMetadataChangesRefreshRows() {
        val first = ChatMessage(conversationId = "collision", role = MessageRole.ASSISTANT, content = "Aa")
        val second = first.copy(content = "BB")
        assertEquals(first.content.hashCode(), second.content.hashCode())
        val before = ChatFeedCache.getOrParse(first)
        val after = ChatFeedCache.getOrParse(second)
        assertFalse(before.first() == after.first())
        val updated = second.copy(modelId = "new-model")
        val refreshed = ChatFeedCache.getOrParse(updated)
        assertTrue(after.first() === refreshed.first())
        assertEquals(updated, (refreshed.last() as ChatFeedItem.AssistantFooter).message)
        val summary = updated.copy(role = MessageRole.SUMMARY)
        assertEquals(ChatFeedItem.Summary(summary), ChatFeedCache.getOrParse(summary).single())
    }

    /data/user/0/kirino.moe/files/home/projects/kirino-audit-perf/app/src/test/java/ai/antigemest fun streamingToolWithoutTextTracksStatus() {
        val tool = ToolCall(command = "pwd")
        val msg = ChatMessage(conversationId = "tools", role = MessageRole.ASSISTANT, content = "", isStreaming = true)
        for (call in listOf(tool, tool.copy(status = "SUCCESS"))) {
            val rows = ChatFeedCache.buildFeedItems(listOf(msg.copy(toolCalls = listOf(call))), "")
            assertEquals(MarkdownBlock.AgentTool(call), rows.filterIsInstance<ChatFeedItem.AssistantBlock>().single().block)
        }
    }

    @Test
    fun appLanguagesDisableCompletedBlockReuse() {
        val appLanguages =
            listOf("html_app", "canvas_app", "widget", "ui", "mini_app", "interactive_ui", "interactive_app")
        for (lang in appLanguages) {
            assertFalse(lang, ChatFeedCache.canReuse("```$lang\nx\n```\n", noTools))
        }
        assertTrue(ChatFeedCache.canReuse("```kotlin\nval x = 1\n```\n", noTools))
        assertFalse(ChatFeedCache.canReuse("```html_app:index.html\n<html></html>\n```\n", noTools))
    }

    @Test
    fun displayMathAcrossBlankLinesIsNotBalanced() {
        assertFalse(ChatFeedCache.segmentBalanced("$$\nx = 1\n"))
        assertTrue(ChatFeedCache.segmentBalanced("$$\nx = 1\n$$\n"))
        assertFalse(ChatFeedCache.segmentBalanced("\\[\nx = 1\n"))
        assertTrue(ChatFeedCache.segmentBalanced("\\[\nx = 1\n\\]\n"))
        // inline math on one line stays balanced
        assertTrue(ChatFeedCache.segmentBalanced("before \$\$x\$\$ after\n"))
        // delimiters inside a fenced code block do not count
        assertTrue(ChatFeedCache.segmentBalanced("```\n$$\n```\n"))
    }

    @Test
    fun boundaryScanStartsAtTheGivenOffset() {
        val text = "a\n\nb\n\nc\n"
        assertEquals(3, ChatFeedCache.nextSafeBoundary(text, 0))
        assertEquals(6, ChatFeedCache.nextSafeBoundary(text, 3))
        assertNull(ChatFeedCache.nextSafeBoundary(text, 6))
        // a blank line inside an open math block is not a safe boundary
        val math = "$$\na\n\nb\n$$\n\nnext\n"
        val boundary = ChatFeedCache.nextSafeBoundary(math, 0)!!
        assertFalse(ChatFeedCache.segmentBalanced(math.substring(0, boundary)))
    }

    @Test
    fun commentThoughtAndErrorBlocksStayBalancedAcrossBlankLines() {
        val openThought = "<!-- thought:streaming -->\nfirst paragraph\n\nsecond paragraph\n"
        val boundary = ChatFeedCache.nextSafeBoundary(openThought, 0)!!
        assertFalse(ChatFeedCache.segmentBalanced(openThought.substring(0, boundary)))
        assertFalse(ChatFeedCache.segmentBalanced(openThought))
        assertTrue(ChatFeedCache.segmentBalanced("$openThought<!-- /thought -->\n"))
        // inline mention of <!-- /thought --> inside a thought does not balance it
        val inlineClose = "<!-- thought -->\nmentioning `<!-- /thought -->` inline\n\nstill thinking\n"
        assertFalse(ChatFeedCache.segmentBalanced(inlineClose))
        // fenced <!-- /thought --> inside a thought does not balance it
        val fencedClose = "<!-- thought -->\n```html\n<!-- /thought -->\n```\n\nstill thinking\n"
        assertFalse(ChatFeedCache.segmentBalanced(fencedClose))
        // error comment blocks follow the same rule
        val openError = "<!-- error -->\n{\"title\":\"Oops\"}\n\nmore\n"
        assertFalse(ChatFeedCache.segmentBalanced(openError))
        assertTrue(ChatFeedCache.segmentBalanced("$openError<!-- /error -->\n"))
    }

    @Test
    fun embeddedThoughtDetectionIgnoresInlineMentions() {
        assertFalse(ChatFeedCache.hasEmbeddedThoughtBlock("The parser uses `<!-- thought -->` markers."))
        assertFalse(ChatFeedCache.hasEmbeddedThoughtBlock("Some models emit `<thought>` tags."))
        assertTrue(ChatFeedCache.hasEmbeddedThoughtBlock("<!-- thought -->\nplan\n<!-- /thought -->"))
        assertTrue(ChatFeedCache.hasEmbeddedThoughtBlock("<!-- thought:streaming:1200 -->\nplan"))
        assertTrue(ChatFeedCache.hasEmbeddedThoughtBlock("<thought>\nplan\n</thought>"))
    }

    @Test
    fun inlineThoughtAndToolMarkersDoNotLeakOrSplitBlocks() {
        val raw = buildString {
            appendLine("<!-- thought -->")
            appendLine("Checking `<!-- /thought -->` and `</thought>` inside thought.")
            appendLine()
            appendLine("```html")
            appendLine("<!-- /thought -->")
            appendLine("```")
            appendLine()
            appendLine("Still inside the same thought.")
            appendLine("<!-- /thought -->")
            appendLine("Normal answer mentioning `<!-- thought -->` and `<!-- tool_call:t1 -->`.")
        }
        val blocks = ai.antigem.ui.components.parseMarkdownBlocks(raw)
        assertEquals(2, blocks.size)
        val thought = blocks[0] as ai.antigem.ui.components.MarkdownBlock.AgentThought
        assertFalse(thought.isStreaming)
        assertTrue(thought.thought.contains("Still inside the same thought."))
        val para = blocks[1] as ai.antigem.ui.components.MarkdownBlock.Paragraph
        assertEquals("Normal answer mentioning `<!-- thought -->` and `<!-- tool_call:t1 -->`.", para.text)
    }
}
