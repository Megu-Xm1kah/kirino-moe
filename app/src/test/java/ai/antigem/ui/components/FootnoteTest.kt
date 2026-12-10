package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Markdown footnotes become superscript numbers with a numbered list at the end; diff blocks are recognised. */
class FootnoteTest {

    @Test
    fun footnotesAreNumberedInOrderOfUse() {
        val out = resolveFootnotes("A[^b] and B[^a].\n\n[^a]: first def\n[^b]: second def\n    more")
        assertTrue(out.startsWith("A¹ and B²."))
        assertTrue(out.contains("1. second def more"))
        assertTrue(out.contains("2. first def"))
        assertFalse(out.contains("[^"))
    }

    @Test
    fun codeAndTextWithoutDefinitionsStayAsTheyAre() {
        val plain = "x[^1] with no definition"
        assertEquals(plain, resolveFootnotes(plain))
        val fenced = resolveFootnotes("```\n[^a] in code\n```\nT[^a]\n\n[^a]: def")
        assertTrue(fenced.contains("[^a] in code"))
        assertTrue(fenced.contains("T¹"))
    }

    @Test
    fun fencesNestedInCodeDoNotEndTheFenceEarly() {
        // ```kotlin inside ```diff is content: the [^a]: line stays code, not a definition
        val out = resolveFootnotes("```diff\n+ ```kotlin\n[^a]: not a def\n```\nT[^a]\n\n[^a]: def")
        assertTrue(out.contains("[^a]: not a def"))
        assertTrue(out.contains("T¹"))
    }

    @Test
    fun parsedFootnotesEndInANumberedList() {
        val blocks = parseMarkdownBlocks("Text[^n].\n\n[^n]: The note.")
        assertTrue(blocks.any { it is MarkdownBlock.Numbered && it.text.contains("The note.") })
        assertTrue(isDiffFileHeader("+++ b/app.py"))
        assertFalse(isDiffFileHeader("+added"))
    }
}
