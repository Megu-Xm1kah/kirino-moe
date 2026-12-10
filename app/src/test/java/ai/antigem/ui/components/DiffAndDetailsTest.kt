package ai.antigem.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Edit cards colour real diffs only; `<details>` blocks open, nest and end where they should. */
class DiffAndDetailsTest {

    @Test
    fun diffsAreRecognisedButPlainTextIsNot() {
        assertTrue(looksLikeUnifiedDiff("@@ -1,3 +1,3 @@\n import os\n-x = 1\n+x = 2"))
        // a new file: every line added
        assertTrue(looksLikeUnifiedDiff("+def hello():\n+    return 'hi'\n"))
        assertFalse(looksLikeUnifiedDiff("The file /tmp/a.py has been updated."))
        assertFalse(looksLikeUnifiedDiff("+one\nplain line"))
        // Antigravity: marked lines without a hunk header
        assertTrue(looksLikeUnifiedDiff(" class P {\n-    val x = 1\n+    val x = 2\n }"))
        assertFalse(looksLikeUnifiedDiff(" only\n context"))
        assertFalse(looksLikeUnifiedDiff(""))
        // OpenCode's multi-file diff: a file name line, then hunks
        assertTrue(looksLikeUnifiedDiff("▸ app.py\n@@ -1 +1 @@\n-a\n+b"))
    }

    @Test
    fun diffLinesGetTheirKind() {
        assertEquals(
            listOf(DiffLineKind.HUNK, DiffLineKind.OTHER, DiffLineKind.REMOVED, DiffLineKind.ADDED, DiffLineKind.REMOVED),
            listOf("@@ -1 +1 @@", " ctx", "-old", "+new", "--- sql comment removed").map { diffLineKind(it) }
        )
    }

    @Test
    fun diffViewNumbersLinesAndFoldsLongUnchangedStretches() {
        // a hunk header sets the numbers: old 10.., new 20..
        val v = diffView("@@ -10,3 +20,3 @@\n a\n-b\n+B\n c") { "fold $it" }
        assertEquals(listOf("10 20 │  a", "11    │ -b", "   21 │ +B", "12 22 │  c"), v.text.lines().drop(1))
        assertEquals(DiffLineKind.HUNK, v.kinds[0])
        // a whole-file diff (Antigravity): numbered from 1, unchanged lines beyond 3 of a change folded
        val file = (1..20).joinToString("\n") { if (it == 10) "-old\n+new" else " line $it" }
        val w = diffView(file) { "fold $it" }
        val rows = w.text.lines()
        assertTrue(rows.first().endsWith("fold 6"))
        assertTrue(rows.any { it.contains("10    │ -old") })
        assertTrue(rows.any { it.contains("   10 │ +new") })
        assertTrue(rows.last().endsWith("fold 7"))
        assertEquals(DiffLineKind.FOLD, w.kinds.first())
    }

    private fun details(text: String) = parseMarkdownBlocks(text).filterIsInstance<MarkdownBlock.Details>()

    @Test
    fun summaryOnTheSameLineAndOpenOnlyFromTheTag() {
        val d = details("<details><summary>Same line</summary>\n\nBody\n</details>").single()
        assertEquals("Same line", d.summary)
        assertEquals("Body", d.body)
        assertFalse(d.defaultOpen)
        // "Open" in the title does not open the block
        assertFalse(details("<details>\n<summary>Open issues</summary>\nx\n</details>").single().defaultOpen)
        assertTrue(details("<details open>\n<summary>Shown</summary>\nx\n</details>").single().defaultOpen)
        // not a <details> tag at all
        assertTrue(details("<detailsfoo>\nx\n</detailsfoo>").isEmpty())
    }

    @Test
    fun nestedBlocksStayInTheBodyAndTextAfterTheCloseIsKept() {
        val blocks = parseMarkdownBlocks(
            "<details><summary>Outer</summary>\n\n<details open><summary>Inner</summary>\ninner\n</details>\n\nafter inner\n</details> tail text\n\nnext"
        )
        val outer = blocks.filterIsInstance<MarkdownBlock.Details>().single()
        assertEquals("Outer", outer.summary)
        assertTrue(outer.body.contains("<details open><summary>Inner</summary>"))
        assertTrue(outer.body.contains("after inner"))
        val inner = details(outer.body).single()
        assertEquals("Inner", inner.summary)
        assertTrue(inner.defaultOpen)
        val text = blocks.filterIsInstance<MarkdownBlock.Paragraph>().joinToString(" ") { it.text }
        assertTrue("the text after </details> is kept: $blocks", text.contains("tail text"))
        assertTrue(text.contains("next"))
    }

    @Test
    fun textAfterTheBlockDoesNotRepeatTheReplysToolCards() {
        val tool = ai.antigem.domain.model.ToolCall(id = "t1", name = "Read", command = "a.txt", status = "SUCCESS")
        val blocks = parseMarkdownBlocks(
            "<!-- tool_call:t1 -->\n\n<details><summary>S</summary>\nbody\n</details> after\n\nend", listOf(tool)
        )
        assertEquals(1, blocks.count { it is MarkdownBlock.AgentTool })
        assertTrue(blocks.filterIsInstance<MarkdownBlock.Paragraph>().any { it.text.contains("after") })
    }

    @Test
    fun tagsInCodeDoNotEndOrNestTheBlock() {
        val d = details(
            "<details>\n<summary>Code inside</summary>\n\n```html\n</details>\n```\n\nUse `<details>` for this.\n</details>\n\nafter"
        ).single()
        assertTrue(d.body.contains("```html\n</details>\n```"))
        assertTrue(d.body.contains("Use `<details>` for this."))
    }

    @Test
    fun fencesNestByLengthAndInfoStringLinesStayContent() {
        // a ```kotlin line inside ```diff is content: only a bare fence can close
        val diff = parseMarkdownBlocks("```diff\n@@ -1 +1 @@\n+ ```kotlin\n```").filterIsInstance<MarkdownBlock.Code>().single()
        assertEquals("diff", diff.language)
        assertTrue(diff.code.contains("```kotlin"))
        // a longer opener protects shorter fences inside it
        val long = parseMarkdownBlocks("````diff\n ctx\n ```\n````").filterIsInstance<MarkdownBlock.Code>().single()
        assertEquals("diff", long.language)
        assertTrue(long.code.contains(" ```"))
        // a bare ``` still closes a ``` opener
        assertEquals(2, parseMarkdownBlocks("```\na\n```\n```\nb\n```").count { it is MarkdownBlock.Code })
    }

    @Test
    fun tagsInLongerFencesStayInside() {
        val d = details("<details>\n<summary>S</summary>\n\n````\n</details>\n```\n````\n</details>\nafter").single()
        assertTrue(d.body.contains("</details>"))
        assertTrue(d.body.contains("```"))
    }

    @Test
    fun summarySpanningLinesAndUnclosedBlock() {
        val d = details("<details>\n<summary>\n<b>Bold</b> title\n</summary>\nbody").single()
        assertEquals("Bold title", d.summary)
        assertEquals("body", d.body)
    }
}
