package ai.antigem.ui.ide

import org.junit.Assert.assertEquals
import org.junit.Test

/** The unified diff parser: file headers outside a hunk, real changes inside it. */
class UnifiedDiffViewerParseTest {

    @Test
    fun headerMarkersInsideAHunkAreChanges() {
        val diff = """
            diff --git a/x b/x
            --- a/x
            +++ b/x
            @@ -1,2 +1,2 @@
            --- old comment
            +++ new comment
             context
        """.trimIndent()
        val lines = parseUnifiedDiff(diff)
        assertEquals(
            listOf(
                DiffLineType.Meta, DiffLineType.Meta, DiffLineType.Meta, DiffLineType.HunkHeader,
                DiffLineType.Deletion, DiffLineType.Addition, DiffLineType.Context
            ),
            lines.map { it.type }
        )
        // the marker is stripped once: the changed text keeps its own leading "--" / "++"
        assertEquals("-- old comment", lines[4].text)
        assertEquals("++ new comment", lines[5].text)
        assertEquals(1, lines[4].oldLineNum)
        assertEquals(1, lines[5].newLineNum)
    }

    @Test
    fun aPlainMultiFileDiffWithoutGitHeadersStartsTheNextFileCleanly() {
        val diff = """
            --- a/first
            +++ b/first
            @@ -1 +1 @@
            -old
            +new
            --- a/second
            +++ b/second
            @@ -1 +1 @@
            -left
            +right
        """.trimIndent()
        val lines = parseUnifiedDiff(diff)
        assertEquals(
            listOf(
                DiffLineType.Meta, DiffLineType.Meta, DiffLineType.HunkHeader, DiffLineType.Deletion, DiffLineType.Addition,
                DiffLineType.Meta, DiffLineType.Meta, DiffLineType.HunkHeader, DiffLineType.Deletion, DiffLineType.Addition
            ),
            lines.map { it.type }
        )
        assertEquals("--- a/second", lines[5].text)
        assertEquals("+++ b/second", lines[6].text)
    }

    @Test
    fun aSecondFilesHeadersAreStillMeta() {
        val diff = """
            diff --git a/x b/x
            --- a/x
            +++ b/x
            @@ -1 +1 @@
            -a
            +b
            diff --git a/y b/y
            --- a/y
            +++ b/y
            @@ -1 +1 @@
            -c
            +d
        """.trimIndent()
        val lines = parseUnifiedDiff(diff)
        assertEquals(
            listOf(DiffLineType.Meta, DiffLineType.Meta, DiffLineType.Meta),
            lines.slice(6..8).map { it.type }
        )
        assertEquals(2, lines.count { it.type == DiffLineType.Deletion })
        assertEquals(2, lines.count { it.type == DiffLineType.Addition })
    }
}
