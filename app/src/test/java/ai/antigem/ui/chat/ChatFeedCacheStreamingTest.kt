package ai.antigem.ui.chat

import ai.antigem.domain.model.ToolCall
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The streaming-parse boundaries: app blocks, multiline display math, and offset starts. */
class ChatFeedCacheStreamingTest {

    private val noTools = emptyList<ToolCall>()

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
}
