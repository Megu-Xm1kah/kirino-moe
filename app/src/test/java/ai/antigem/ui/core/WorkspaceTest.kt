package ai.antigem.ui.core

import ai.antigem.ui.drawer.PanelFocus
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WorkspaceTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun focusFallbackPreservesOffAndExplicitDim() {
        val off = PanelFocus(0, 0)
        assertEquals(0f, off.opacity(false), .001f)
        val blur = off.copy(radius = 16)
        assertEquals(0f, blur.opacity(true), .001f)
        assertEquals(.35f, blur.opacity(false), .001f)
        assertEquals(.6f, blur.copy(dim = 60).opacity(false), .001f)
    }

    @Test fun explicitSearchMatchesHeadingsAndSkipsGeneratedAndHiddenFiles() = runBlocking {
        val root = temp.root.canonicalFile
        root.resolve("README.md").writeText("# Build notes")
        root.resolve("notes").writeText("")
        root.resolve(".notes").writeText("")
        root.resolve("build").mkdir()
        root.resolve("build/notes.md").writeText("# Notes")
        root.resolve("guide.md").writeText("notes in ordinary prose")
        val hits = searchProject(root.path, "notes")
        assertEquals(listOf("notes", "README.md · # Build notes"), hits.rows.map { it.label })
    }
}
