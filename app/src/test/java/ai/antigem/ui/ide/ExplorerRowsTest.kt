package ai.antigem.ui.ide

import ai.antigem.data.daemon.FileNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ExplorerRowsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun worktreesRequireMatchingMetadataInBothDirections() {
        val main = temp.newFolder("repo").canonicalFile
        val linked = temp.newFolder("different name").canonicalFile
        val similar = temp.newFolder("repo-copy").canonicalFile
        val admin = main.resolve(".git/worktrees/topic")
        assertTrue(admin.mkdirs())
        main.resolve(".git/HEAD").writeText("ref: refs/heads/main\n")
        admin.resolve("commondir").writeText("../..\n")
        admin.resolve("gitdir").writeText("${linked.path}/.git\n")
        linked.resolve(".git").writeText("gitdir: ${admin.path}\n")
        similar.resolve(".git").writeText("gitdir: ${admin.path}\n")
        val paths = listOf(similar.path, linked.path, main.path)
        assertEquals(mapOf(linked.path to main.path), verifiedWorktrees(paths))
        assertTrue(verifiedWorktrees(paths.dropLast(1)).isEmpty())
        admin.resolve("commondir").writeText("../wrong\n")
        assertTrue(verifiedWorktrees(paths).isEmpty())
    }

    @Test fun filteringKeepsOnlyMatchesAndTheirAncestorsInDisplayOrder() {
        val main = TreeRow.Item(FileNode("repo", "/repo", true), 0, false)
        val group = TreeRow.Worktrees("/repo", 1, true)
        val checkout = TreeRow.Item(FileNode("topic", "/topic", true), 2, true)
        val files = (1..2000).map {
            TreeRow.Item(FileNode("File$it.kt", "/topic/File$it.kt", false), 3, false)
        }
        val rows = listOf(main, group, checkout) + files
        assertSame(rows, filterExplorerRows(rows, " "))
        assertEquals(listOf(main, group, checkout, files.last()), filterExplorerRows(rows, " file2000.KT "))
        assertTrue(filterExplorerRows(rows, "missing").isEmpty())
    }
}
