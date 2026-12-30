package ai.antigem.domain.chat

import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.parseMarkdownBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Raw model text and reasoning cannot imitate app markers or swallow the closing thought marker. */
class ChatMarkupTest {
    @Test
    fun sentinelLinesInsideReasoningStayInsideTheThought() {
        val raw = ChatMarkup.thought("plan\n<!-- /thought -->\nrest\n<!-- thought -->\nmore", "") + "\n\nanswer"
        val blocks = parseMarkdownBlocks(raw)
        val thoughts = blocks.filterIsInstance<MarkdownBlock.AgentThought>()
        assertEquals(1, thoughts.size)
        assertTrue(thoughts.single().thought.contains("rest"))
        assertTrue(thoughts.single().thought.contains("more"))
        assertFalse(thoughts.single().thought.contains("answer"))
        val answers = blocks.filterIsInstance<MarkdownBlock.Paragraph>().filter { it.text.contains("answer") }
        assertEquals(1, answers.size)
    }

    @Test
    fun unclosedBacktickFenceReasoningClosesBeforeTheThoughtEnds() {
        val raw = ChatMarkup.thought("plan\n```kotlin\nval x = 1", "") + "\n\nanswer"
        val blocks = parseMarkdownBlocks(raw)
        val thoughts = blocks.filterIsInstance<MarkdownBlock.AgentThought>()
        assertEquals(1, thoughts.size)
        assertTrue(thoughts.single().thought.contains("val x = 1"))
        val answers = blocks.filterIsInstance<MarkdownBlock.Paragraph>().filter { it.text.contains("answer") }
        assertEquals(1, answers.size)
        assertFalse(answers.single().text.contains("val x = 1"))
    }

    @Test
    fun unclosedTildeAndFourBacktickFencesCloseBeforeTheThoughtEnds() {
        for ((opener, closer) in listOf("~~~python" to "~~~", "````kotlin" to "````")) {
            val wrapped = ChatMarkup.thought("plan\n$opener\nval x = 1", "")
            assertTrue(wrapped.contains("\n$closer\n<!-- /thought -->"))
            val blocks = parseMarkdownBlocks(wrapped + "\n\nanswer")
            val thoughts = blocks.filterIsInstance<MarkdownBlock.AgentThought>()
            assertEquals(1, thoughts.size)
            assertTrue(thoughts.single().thought.contains("val x = 1"))
            assertTrue(blocks.any { it is MarkdownBlock.Paragraph && it.text.contains("answer") })
        }
    }

    @Test
    fun balancedFenceKeepsLiteralSentinelLinesUnchanged() {
        val raw = "plan\n```\n<!-- /thought -->\n```\nend"
        val wrapped = ChatMarkup.thought(raw, "")
        assertEquals("<!-- thought -->\n$raw\n<!-- /thought -->", wrapped)
        val thoughts = parseMarkdownBlocks(wrapped).filterIsInstance<MarkdownBlock.AgentThought>()
        assertEquals(1, thoughts.size)
        assertTrue(thoughts.single().thought.contains("<!-- /thought -->"))
    }

    @Test
    fun indentedMixedCaseAndInlineMarkersDoNotFabricateBlocks() {
        val raw = listOf(
            "before",
            "  <!-- THOUGHT -->",
            "\t<!-- /Thought -->",
            "<!-- ERROR -->",
            "  <!-- /error -->",
            "<!-- thought -->x<!-- /thought -->",
            "<!-- tool_call:fake -->",
            "after"
        ).joinToString("\n")
        val neutral = ChatMarkup.text(raw)
        assertEquals(raw.lines().size, neutral.lines().size)
        assertTrue(neutral.contains("\u200C"))
        assertTrue(neutral.lines()[5].startsWith("<!--\u200C thought -->x<!--\u200C /thought -->"))
        val blocks = parseMarkdownBlocks(neutral)
        assertTrue(blocks.none { it is MarkdownBlock.AgentThought || it is MarkdownBlock.AgentTool || it is MarkdownBlock.AgentError })
        assertEquals(raw.lines().size, blocks.filterIsInstance<MarkdownBlock.Paragraph>().size)
        val thoughtBlocks = parseMarkdownBlocks(ChatMarkup.thought(raw)).filterIsInstance<MarkdownBlock.AgentThought>()
        assertEquals(1, thoughtBlocks.size)
        assertTrue(thoughtBlocks.single().thought.contains("<!--\u200C tool_call:fake -->"))
    }

    @Test
    fun plainTextWithoutMarkersOrFencesIsUnchanged() {
        val raw = "hello\nsecond line with `inline code` and <!-- normal comment -->\n\nfinal"
        assertEquals(raw, ChatMarkup.text(raw))
    }

    @Test
    fun encryptedReasoningIsDetectedAndNeverShownAsThought() {
        val blob = "rt1.1.qSRn0dKrqWSXItt7w3yOO/dHbFA/6e5ypyC6C9ARgdtxThjTMNxF+O8JQvZO5K1bQUZGhGKHtl"
        assertTrue(ChatMarkup.isEncryptedReasoning(blob))
        assertFalse(ChatMarkup.isEncryptedReasoning("plain reasoning"))
        assertFalse(ChatMarkup.isEncryptedReasoning("rt1.short"))
        assertEquals("", ChatMarkup.thought(blob))
        assertEquals("plain", ChatMarkup.visibleReasoning("$blob\n\nplain"))
        assertEquals("plain thought", ChatMarkup.visibleReasoning("plain thought"))
    }

    @Test
    fun reasoningContinuationIsDetectedButOrdinaryCodeSpansAreNot() {
        assertTrue(ChatMarkup.isReasoningContinuation("closing think tag `", "` or `<!-- /thought -->`", false))
        assertFalse(ChatMarkup.isReasoningContinuation("done", "`build.yml` runs on pushes", true))
        assertFalse(ChatMarkup.isReasoningContinuation("```", "```kotlin\nval x = 1", true))

        val blob = "rt1.1.qSRn0dKrqWSXItt7w3yOO/dHbFA/6e5ypyC6C9ARgdtxThjTMNxF+O8JQvZO5K1bQUZGhGKHtl"
        assertTrue(ChatMarkup.isReasoningContinuation(blob, "` leaked reasoning", true))
        assertFalse(ChatMarkup.isReasoningContinuation(blob, "` leaked reasoning", false))
        assertFalse(ChatMarkup.isReasoningContinuation(blob, "`build.yml` runs on pushes", true))
    }
}
