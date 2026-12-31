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

    @Test fun symlinkBeforeParentSegmentCannotForgeARegistration() {
        val main = temp.newFolder("main").canonicalFile
        val linked = temp.newFolder("linked").canonicalFile
        val outside = temp.newFolder("outside").canonicalFile
        val nested = outside.resolve("nested")
        assertTrue(nested.mkdir())
        val admin = main.resolve(".git/worktrees/topic")
        assertTrue(admin.mkdirs())
        main.resolve(".git/HEAD").writeText("ref: refs/heads/main\n")
        val pointer = linked.resolve(".git")
        val back = admin.resolve("gitdir")
        val common = admin.resolve("commondir")
        pointer.writeText("gitdir: ${admin.path}\n")
        back.writeText("${pointer.path}\n")
        common.writeText("../..\n")
        val paths = listOf(main.path, linked.path)
        assertEquals(mapOf(linked.path to main.path), verifiedWorktrees(paths))
        java.nio.file.Files.createSymbolicLink(linked.resolve("jump").toPath(), nested.toPath())
        java.nio.file.Files.createSymbolicLink(admin.resolve("jump").toPath(), nested.toPath())
        assertTrue(outside.resolve("topic").mkdir())
        outside.resolve(".git").writeText("unrelated")
        back.writeText("${linked.path}/jump/../.git\n")
        assertTrue(verifiedWorktrees(paths).isEmpty())
        back.writeText("${pointer.path}\n")
        common.writeText("jump/../../..\n")
        assertTrue(verifiedWorktrees(paths).isEmpty())
        common.writeText("../..\n")
        pointer.writeText("gitdir: ${admin.path}/jump/../../topic\n")
        assertTrue(verifiedWorktrees(paths).isEmpty())
        pointer.writeText("gitdir: ${admin.path}\n")
        back.writeText("${linked.path}/missing/../.git\n")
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
