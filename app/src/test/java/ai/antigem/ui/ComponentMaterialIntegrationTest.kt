package ai.antigem.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Source-level regression guards for the Settings and Terminal component-material wiring. The actual material and
 * border rendering is covered by the theme's ComponentMaterialTest; these checks keep the two chrome integration
 * points (and their no-override fallbacks) from being accidentally dropped.
 */
class ComponentMaterialIntegrationTest {
    private fun sourceFile(path: String): String =
        listOf(File(path), File("..", path), File("../..", path))
            .firstOrNull { it.isFile }
            ?.readText()
            ?: error("source file $path not found from ${File(".").absolutePath}")

    @Test
    fun settingsChromeAppliesSettingsComponentOnlyAndKeepsFallback() {
        val settings = sourceFile("app/src/main/java/ai/antigem/ui/settings/SettingsDialog.kt")
        listOf(
            "val settingsOverride = settingsAppearance?.componentOverride(\"settings\")",
            "val settingsChromeFill = chatPartBackground()",
            "val settingsChromeColor = if (settingsOverride != null) Color.Transparent else settingsChromeFill",
            "key = \"settings\"",
            "fallbackFill = settingsChromeFill",
            "containerColor = settingsChromeColor",
            ".background(settingsChromeColor)"
        ).forEach { expected ->
            assertTrue("missing from SettingsDialog.kt: $expected", settings.contains(expected))
        }
        val calls = Regex("key\\s*=\\s*\"settings\"").findAll(settings).count()
        assertTrue("expected settings componentMaterial on the shell and search overlay, found $calls", calls >= 2)
        val gated = Regex("if \\(settingsOverride != null\\) Modifier\\.componentMaterial\\(").findAll(settings).count()
        assertEquals("both settings componentMaterial calls must be gated on settingsOverride != null", 2, gated)
        assertTrue(
            "settings background must stay chatPartBackground (via settingsChromeFill/settingsChromeColor)",
            settings.contains("val settingsChromeFill = chatPartBackground()") &&
                settings.contains("val settingsChromeColor = if (settingsOverride != null) Color.Transparent else settingsChromeFill")
        )
    }

    @Test
    fun terminalChromeAppliesTerminalComponentToChromeNotTerminalView() {
        val terminal = sourceFile("app/src/main/java/ai/antigem/ui/components/LocalTerminalDialog.kt")
        listOf(
            "val terminalOverride = terminalAppearance?.componentOverride(\"terminal\")",
            "val terminalCornerDp = terminalAppearance?.componentStyle(\"terminal\")?.cornerDp",
            "fallbackFill = resolvedBackgroundColor",
            "fallbackFill = windowColors.editorPanel.copy(alpha = 0.95f)",
            "fallbackFill = windowColors.editorPanel",
            "color = if (terminalOverride != null) Color.Transparent else resolvedBackgroundColor",
            "color = if (terminalOverride != null) Color.Transparent else windowColors.editorPanel.copy(alpha = 0.95f)",
            "border = if (terminalOverride != null) null else BorderStroke(1.dp, windowColors.editorText.copy(alpha = 0.22f))"
        ).forEach { expected ->
            assertTrue("missing from LocalTerminalDialog.kt: $expected", terminal.contains(expected))
        }
        val calls = Regex("key\\s*=\\s*\"terminal\"").findAll(terminal).count()
        assertTrue("expected terminal componentMaterial on chrome surfaces, found $calls", calls >= 3)
        // the native TerminalView content stays on its original layout path
        assertTrue(
            "terminal content must remain rendered by the existing TerminalView path",
            terminal.contains("AndroidView(") &&
                terminal.contains("modifier = Modifier.fillMaxSize()")
        )
    }
}
