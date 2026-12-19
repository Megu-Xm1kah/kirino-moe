package ai.antigem.ui.components

import ai.antigem.data.nativecore.NativeDiff
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.buildAnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Paired diff lines feed the word diff; its ranges are bounded before they reach Compose's AnnotatedString. */
class DiffWordHighlightTest {

    private fun op(tag: Int, oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int) =
        NativeDiff.WordOp(tag, oldStart, oldEnd, newStart, newEnd)

    /** "the quick fox" -> "the slow fox": "quick" removed, "slow" inserted. */
    private fun foxOps() = listOf(
        op(NativeDiff.EQUAL, 0, 4, 0, 4),
        op(NativeDiff.DELETE, 4, 10, 4, 4),
        op(NativeDiff.INSERT, 10, 10, 4, 9),
        op(NativeDiff.EQUAL, 10, 13, 9, 13)
    )

    @Test
    fun removedAndAddedLinesPairWithinTheirRunOnly() {
        val kinds = listOf(
            DiffLineKind.HUNK,
            DiffLineKind.REMOVED, // 1
            DiffLineKind.REMOVED, // 2
            DiffLineKind.ADDED, // 3
            DiffLineKind.OTHER, // ends the run
            DiffLineKind.REMOVED, // 5
            DiffLineKind.ADDED, // 6
            DiffLineKind.ADDED, // 7: unpaired
            DiffLineKind.HUNK, // ends the run
            DiffLineKind.REMOVED, // 9
            DiffLineKind.ADDED // 10
        )
        assertEquals(
            listOf(DiffLinePair(1, 3), DiffLinePair(5, 6), DiffLinePair(9, 10)),
            pairChangedLines(kinds)
        )
        assertEquals(emptyList<DiffLinePair>(), pairChangedLines(listOf(DiffLineKind.ADDED, DiffLineKind.OTHER)))
    }

    @Test
    fun wordRangesCarryDeleteRangesToTheOldLineAndInsertRangesToTheNew() {
        val ranges = wordDiffRanges("the quick fox", "the slow fox") { _, _ -> foxOps() }
        assertEquals(WordRanges(listOf(4..9), listOf(4..8)), ranges)
    }

    @Test
    fun wordDiffFallsBackToNullWhenUnavailableEmptyOrThrowing() {
        assertNull(wordDiffRanges("a", "b") { _, _ -> null })
        assertNull(wordDiffRanges("a", "b") { _, _ -> emptyList() })
        assertNull(wordDiffRanges("a", "b") { _, _ -> throw IllegalStateException("JNI") })
        // only equal ops: nothing to emphasise
        assertNull(wordDiffRanges("same", "same") { _, _ -> listOf(op(NativeDiff.EQUAL, 0, 4, 0, 4)) })
    }

    @Test
    fun hugeLinesSkipTheWordDiff() {
        var called = false
        val long = "x".repeat(WORD_DIFF_MAX_LINE + 1)
        assertNull(
            wordDiffRanges(long, "short") { _, _ ->
                called = true
                foxOps()
            }
        )
        assertTrue("the engine must not be called for huge lines", !called)
    }

    @Test
    fun outOfBoundsRangesFromTheEngineAreDropped() {
        val ops = listOf(
            op(NativeDiff.DELETE, 4, 99, 4, 4), // old end past "abc"
            op(NativeDiff.DELETE, -1, 2, 0, 0), // negative start
            op(NativeDiff.INSERT, 0, 0, 1, 2) // valid on the new line
        )
        assertEquals(WordRanges(emptyList(), listOf(1..1)), wordDiffRanges("abc", "xy") { _, _ -> ops })
        // nothing valid left: null, so the whole-line highlight stays
        assertNull(wordDiffRanges("abc", "xy") { _, _ -> listOf(op(NativeDiff.DELETE, 9, 12, 0, 0)) })
    }

    @Test
    fun changedLinesStartingWithFileHeaderMarkersInsideAHunkAreStillPaired() {
        val lines = listOf(
            "diff --git a/x b/x",
            "--- a/x",
            "+++ b/x",
            "@@ -1,2 +1,2 @@",
            "--- old comment",
            "+++ new comment",
            " context",
            "diff --git a/y b/y",
            "--- a/y",
            "+++ b/y"
        )
        val kinds = diffLineKinds(lines)
        assertEquals(
            listOf(
                DiffLineKind.OTHER, DiffLineKind.OTHER, DiffLineKind.OTHER, DiffLineKind.HUNK,
                DiffLineKind.REMOVED, DiffLineKind.ADDED, DiffLineKind.OTHER,
                DiffLineKind.OTHER, DiffLineKind.OTHER, DiffLineKind.OTHER
            ),
            kinds
        )
        // inside the hunk the "--- " / "+++ " lines are a change, outside they are file headers
        assertEquals(listOf(DiffLinePair(4, 5)), pairChangedLines(kinds))
    }

    @Test
    fun aPlainMultiFileDiffWithoutGitHeadersResetsAtTheHunkCounts() {
        val lines = listOf(
            "--- a/first", "+++ b/first", "@@ -1 +1 @@", "-old", "+new",
            "--- a/second", "+++ b/second", "@@ -1 +1 @@", "-left", "+right"
        )
        val kinds = diffLineKinds(lines)
        assertEquals(
            listOf(
                DiffLineKind.OTHER, DiffLineKind.OTHER, DiffLineKind.HUNK, DiffLineKind.REMOVED, DiffLineKind.ADDED,
                DiffLineKind.OTHER, DiffLineKind.OTHER, DiffLineKind.HUNK, DiffLineKind.REMOVED, DiffLineKind.ADDED
            ),
            kinds
        )
        // without the hunk counts, the second file's "---" / "+++" would pair with the first file's changes
        assertEquals(listOf(DiffLinePair(3, 4), DiffLinePair(8, 9)), pairChangedLines(kinds))
    }

    @Test
    fun wordDiffStopsAtThePairBudget() {
        var calls = 0
        val lines = (1..MAX_WORD_DIFF_PAIRS + 20).flatMap { listOf("-a$it", "+b$it") }
        val kinds = lines.map { diffLineKind(it) }
        wordHighlights(lines, kinds, diffWords = { _, _ ->
            calls++
            emptyList()
        })
        assertEquals(MAX_WORD_DIFF_PAIRS, calls)
    }

    @Test
    fun wordDiffStopsAtTheCharacterBudget() {
        var calls = 0
        val chunk = "x".repeat(1000)
        val lines = (1..100).flatMap { listOf("-$chunk", "+$chunk") }
        val kinds = lines.map { diffLineKind(it) }
        wordHighlights(lines, kinds, diffWords = { _, _ ->
            calls++
            emptyList()
        })
        // 2000 units per pair: the pair that would cross MAX_WORD_DIFF_CHARS is not diffed
        assertEquals(MAX_WORD_DIFF_CHARS / (chunk.length * 2), calls)
    }

    @Test
    fun wordHighlightsFollowThePairs() {
        val lines = listOf("@@ -1 +1 @@", "-the quick fox", "+the slow fox", " context", "-only removed")
        val kinds = lines.map { diffLineKind(it) }
        assertEquals(
            mapOf(1 to listOf(4..9), 2 to listOf(4..8)),
            wordHighlights(lines, kinds, diffWords = { _, _ -> foxOps() })
        )
    }

    @Test
    fun wordBackgroundStaysInsideTheLine() {
        val annotated = buildAnnotatedString {
            append("gutter")
            append("+abc def")
            addWordBackground(
                lineStart = 6,
                lineLength = 8,
                contentStart = 1,
                ranges = listOf(0..2, 4..99, -1..1, 3..2),
                background = Color.Red
            )
        }
        assertEquals("gutter+abc def", annotated.text)
        assertEquals(listOf(7 to 10), annotated.spanStyles.map { it.start to it.end })
    }

    @Test
    fun wordHighlightedTextDropsBadRanges() {
        val annotated = wordHighlightedText("abc", listOf(0..1, 2..9), Color.Red)
        assertEquals("abc", annotated.text)
        assertEquals(listOf(0 to 2), annotated.spanStyles.map { it.start to it.end })
    }

    @Test
    fun diffViewStillRendersWhenTheNativeWordDiffIsUnavailable() {
        // host JVM: libkirino_core cannot load, so every pair falls back to the whole-line highlight
        val view = diffView("@@ -1 +1 @@\n-a b c\n+a b d") { "fold $it" }
        val colors = DiffColors(Color.Green, Color.DarkGray, Color.Red, Color.DarkGray, Color.Yellow)
        val annotated = highlightDiffView(view.text, view, colors)
        assertEquals(view.text, annotated.text)
        assertTrue(annotated.spanStyles.isNotEmpty())
        assertTrue(highlightDiff(view.text, colors).text == view.text)
    }
}
