package ai.antigem.ui.components

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalKeyboardBehaviorTest {
    private val source = sequenceOf("src", "app/src")
        .map { File(it, "main/java/ai/antigem/ui/components/LocalTerminalDialog.kt") }
        .first { it.isFile }
        .readText()

    private fun block(marker: String): String {
        val start = source.indexOf(marker)
        require(start >= 0) { "Missing $marker" }
        val opening = source.indexOf('{', start)
        require(opening >= 0)
        var depth = 0
        for (i in opening until source.length) {
            when (source[i]) {
                '{' -> depth++
                '}' -> if (--depth == 0) return source.substring(opening, i + 1)
            }
        }
        error("Unclosed block for $marker")
    }

    @Test
    fun keyboardStartsHiddenWithResize() {
        assertTrue(source.contains("showKeyboardOnOpen: Boolean = false"))
        val mode = Regex("""SOFT_INPUT_STATE_HIDDEN\s+or\s+[\w.]*SOFT_INPUT_ADJUST_RESIZE""")
        assertTrue(mode.containsMatchIn(block("DisposableEffect(terminalIsLight)")))
    }

    private fun callBlock(marker: String): String {
        val start = source.indexOf(marker)
        require(start >= 0) { "Missing $marker" }
        val opening = source.indexOf('(', start)
        require(opening >= 0)
        var depth = 0
        for (i in opening until source.length) {
            when (source[i]) {
                '(' -> depth++
                ')' -> if (--depth == 0) return source.substring(opening, i + 1)
            }
        }
        error("Unclosed call for $marker")
    }

    @Test
    fun screenFocusDoesNotOpenKeyboard() {
        val focus = callBlock("focusCoordinator.registerScreen(")
        assertTrue(focus.contains("onRequestFocus ="))
        assertTrue(focus.contains("requestFocus()"))
        assertFalse(focus.contains("showSoftInput"))
        assertFalse(focus.contains("showTerminalKeyboard"))
    }

    @Test
    fun manualActionsStillOpenKeyboard() {
        assertTrue(block("override fun onSingleTapUp(").contains("showTerminalKeyboard("))
        assertTrue(block("val toggleKeyboard:").contains("showTerminalKeyboard("))
    }
}
