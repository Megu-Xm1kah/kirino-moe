package ai.antigem.ui.ide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class EditorPolishTest {
    @Test fun foldersUseProjectPathsAndRespectDirectoryBoundaries() {
        assertEquals(listOf("/repo", "/repo/src", "/repo/src/main"),
            projectFolders("/repo", "/repo/src/main"))
        assertEquals(listOf("/", "/src"), projectFolders("/", "/src"))
        assertEquals(listOf("/data/data/app", "/data/data/app/src"),
            projectFolders("/data/data/app", "/data/user/0/app/src"))
        for (path in listOf("/repo2", "/repo/../secret", "/repo/./src", "content://file", "/repo/a//b")) {
            assertTrue(path, projectFolders("/repo", path).isEmpty())
        }
    }

    @Test fun guidesEndAtLastIndentedLineAndSkipBlankLines() {
        val lines = listOf("root", "  child", "", "    deep", "  sibling", "next", "\tlast")
        val blocks = indentationBlocks(lines.size, lines::get) { false }
        assertEquals(listOf(1, 0, 5), blocks.map { it.startLine })
        assertEquals(listOf(3, 4, 6), blocks.map { it.endLine })
        assertEquals(listOf(2, 0, 0), blocks.map { it.startColumn })
        assertTrue(blocks.all { it.startColumn == it.endColumn && it.toBottomOfEndLine })
    }

    @Test fun cancelledAnalysisStopsBeforeReadingMoreLines() {
        assertTrue(indentationBlocks(10, { error("cancelled") }) { true }.isEmpty())
    }
}
