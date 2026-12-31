package ai.antigem.ui.chat

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import org.junit.Assert.*
import org.junit.Test

class ToolRowMetadataTest {
    private fun edit(output: String, harness: String = "codex") = ToolCall(
        id = "edit1", name = "apply_patch", command = "a.kt", toolType = ToolType.EDIT_FILE,
        status = "SUCCESS", output = output, filePath = "/repo/a.kt", interactionType = harness
    )

    @Test fun patchMetricsStartEmptyAndLateResultsStayWithTheirOwnRevision() = kotlinx.coroutines.runBlocking {
        val large = edit("@@ -0,0 +1,50000 @@\n" + "+a line of source text\n".repeat(50000))
        val old = ToolRowSnapshot(large, null)
        val replacement = ToolRowSnapshot(large.copy(output = "+new"), null)
        val deferred = ToolRowSnapshot(large.copy(detailPending = true), null)
        assertTrue(old.needsPatch)
        assertNull(old.row.totals)
        assertFalse(deferred.needsPatch)
        deferred.resolve()
        assertNull(deferred.row.totals)
        replacement.resolve()
        old.resolve()
        assertEquals(ToolDiffTotals(50000, 0), old.row.totals)
        assertEquals(ToolDiffTotals(1, 0), replacement.row.totals)
        assertNull(summarizeToolRows(listOf(deferred.row)).totals)
    }

    @Test fun renderedAggregateHeaderShowsTheActionOnceAndPreservesStats() {
        val stats = androidx.compose.ui.text.AnnotatedString("+2 −1")
        fun header(target: String) = ai.antigem.ui.components.toolHeaderLines(
            target, "Files changed", androidx.compose.ui.graphics.Color.Black, true, stats, null)
        for (target in listOf("", "Files changed")) {
            val (primary, secondary) = header(target)
            assertEquals("Files changed", primary.text)
            assertEquals(stats, secondary)
        }
        assertEquals("+2 −1  Files changed", header("a.kt").second?.text)
    }

    @Test fun codexReadAndCompoundShellKeepRealMetricsAndIds() {
        val read = ToolCall(id = "read1", name = "shell", toolType = ToolType.VIEW_FILE,
            command = "sed -n '12,16p' '/repo/my file.kt'", status = "SUCCESS",
            interactionType = "codex", exitCode = 0, durationMs = 0L)
        val row = toolRowMetadata(read, "/repo")
        assertEquals("/repo/my file.kt", row.target)
        assertEquals(12..16, row.lineRange)
        assertTrue(row.summary.contains("my file.kt"))
        assertEquals(0, row.exitCode)
        assertEquals(0L, row.durationMs)
        assertSame(read, row.call)
        val compound = toolRowMetadata(read.copy(command = "git status && git diff | head",
            toolType = ToolType.BASH, exitCode = null, durationMs = null))
        assertTrue(compound.isCompoundCommand)
        assertEquals("read1", compound.id)
        assertNull(compound.exitCode)
        assertNull(compound.durationMs)
        assertFalse(toolRowMetadata(read.copy(command = "cat 'a && b'")).isCompoundCommand)
    }

    @Test fun numberedReadsRespectExplicitRangesAndDoNotMeasureDeferredPreviews() {
        val read = ToolCall(name = "read", command = "a.kt", filePath = "/repo/a.kt", firstLine = 9,
            output = "one\ntwo\n", toolType = ToolType.VIEW_FILE, status = "SUCCESS")
        assertEquals(9..10, toolRowMetadata(read).lineRange)
        assertNull(toolRowMetadata(read.copy(detailPending = true)).lineRange)
        assertEquals(9..17, toolRowMetadata(read.copy(command = "a.kt (lines 9-17)", detailPending = true)).lineRange)
    }

    @Test fun openCodeSectionsValidateEveryHunkIncludingHeaderLikeSourceLines() {
        val patch = "▸ src/a.kt\n@@ -4,2 +4,3 @@ fun f\n context\n--- literal\n+++ literal\n+more\n" +
            "▸ dir/b.kt\n@@ -1 +0,0 @@\n-old\n@@ -5,0 +5 @@\n+new"
        val call = edit(patch, "opencode").copy(filePath = null)
        val row = toolRowMetadata(call)
        assertEquals(listOf("src/a.kt", "dir/b.kt"), row.files.map { it.path })
        assertEquals(patch.substringBefore("\n▸ dir"), row.files.first().patch(patch))
        assertEquals("▸ dir" + patch.substringAfter("\n▸ dir"), row.files.last().patch(patch))
        assertEquals(ToolDiffTotals(2, 1), row.files.first().totals)
        assertEquals(ToolDiffTotals(3, 2), row.totals)
        for (partial in listOf(patch.substringBeforeLast("\n"), patch + "\n▸ empty", patch + "\n+extra",
            "Output truncated\n\n" + patch, "@@ -4,9 +4,9 @@\n-old\n+new", "plain output")) {
            assertNull(toolRowMetadata(call.copy(output = partial)).totals)
        }
    }

    @Test fun hubSignedEditsAreLazyAndRawReplacementTextIsNotAPatch() {
        val call = edit(" same\n-old\n+new\n+another", "permission").copy(name = "replace_file_content")
        assertEquals(ToolDiffTotals(2, 1), toolRowMetadata(call).totals)
        assertNull(toolRowMetadata(call.copy(detailPending = true)).totals)
        assertNull(toolRowMetadata(call.copy(output = "--- Target (1-2):\na\n\n+++ Replacement:\nb")).totals)
        assertNull(toolRowMetadata(call.copy(status = "RUNNING")).totals)
        assertNull(toolRowMetadata(call.copy(status = "FAILED")).totals)
    }

    @Test fun codexAggregateRemainsSeparateEvenBesideUnrelatedEdits() {
        val git = "diff --git a/a.kt b/a.kt\nindex 111..222 100644\n--- a/a.kt\n+++ b/a.kt\n" +
            "@@ -1 +1 @@\n-a\n+b\n\\ No newline at end of file\n" +
            "diff --git a/b.kt b/b.kt\nnew file mode 100644\n--- /dev/null\n+++ b/b.kt\n@@ -0,0 +1 @@\n+c\n"
        val aggregate = toolRowMetadata(edit(git).copy(id = "turn_diff_turn1", name = "files_changed",
            command = "Files changed", filePath = null))
        assertTrue(aggregate.isTurnDiff)
        assertFalse(aggregate.canGroup)
        assertEquals(listOf("a.kt", "b.kt"), aggregate.files.map { it.path })
        assertEquals(git.substringBefore("\ndiff --git"), aggregate.files.first().patch(git))
        assertEquals("diff --git" + git.substringAfter("\ndiff --git").trimEnd(), aggregate.files.last().patch(git))
        assertEquals(ToolDiffTotals(2, 1), aggregate.totals)
        val individual = toolRowMetadata(edit("▸ a.kt\n@@ -1 +1 @@\n-a\n+b\n▸ b.kt\n+c").copy(filePath = null))
        assertEquals(aggregate.totals, individual.totals)
        val other = toolRowMetadata(edit("+one\n+two").copy(id = "edit2", filePath = "/repo/other.kt"))
        val sum = summarizeToolRows(listOf(individual, aggregate, other))
        assertEquals(2, sum.toolCount)
        assertEquals(ToolDiffTotals(4, 1), sum.totals)
        assertNull(summarizeToolRows(listOf(individual, aggregate, toolRowMetadata(edit("unknown").copy(id = "edit3")))).totals)
    }
}
