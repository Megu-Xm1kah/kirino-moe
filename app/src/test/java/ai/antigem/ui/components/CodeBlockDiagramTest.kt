package ai.antigem.ui.components

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CodeBlockDiagramTest {
    @Test fun textWithKeywordsAndNumbersStaysPlain() {
        for (tag in listOf("text", "TXT", " plaintext ", "log", "output")) {
            assertTrue(isPlainBlock("this is 123 // status", tag))
            assertFalse(isGridDiagram("this is 123 // status", tag))
        }
    }

    @Test fun diagramsCanBeExplicitOrDetected() {
        assertTrue(isGridDiagram("A -> B", "diagram"))
        assertTrue(isGridDiagram("╭──╮\n│42│\n╰──╯", "text"))
        assertTrue(isGridDiagram("+---+\n| x |\n+---+", ""))
        assertTrue(isGridDiagram("root\n├── child", "txt"))
        assertFalse(isGridDiagram("a | b\n---", "text"))
    }

    @Test fun sourceAndDiffRetainHighlighting() {
        for (tag in listOf("kotlin", "diff", "patch", "bash", "json")) {
            val sample = "╭──╮\n│42│"
            assertFalse(isGridDiagram(sample, tag))
            assertFalse(isPlainBlock(sample, tag))
        }
    }
}
