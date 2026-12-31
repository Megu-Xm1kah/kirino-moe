package ai.antigem.ui.settings

import ai.antigem.i18n.L
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppearanceTabsTest {
    @Test fun routesLocalizedTitles() {
        assertEquals(AppearanceTab.OVERLAYS, appearanceTabForSearchTitle(L.workspacePanel.coreFocus))
        assertEquals(AppearanceTab.TYPOGRAPHY, appearanceTabForSearchTitle(L.workspacePanel.dense))
        assertEquals(AppearanceTab.TYPOGRAPHY, appearanceTabForSearchTitle(L.settings.dialog.chatTextSize))
        assertEquals(AppearanceTab.BARS, appearanceTabForSearchTitle(L.settings.dialog.customizeIconsOrder))
        assertEquals(AppearanceTab.BARS, appearanceTabForSearchTitle(L.settings.switcherOverviewSettings.overviewLayout))
        assertNull(appearanceTabForSearchTitle("unknown-appearance-setting"))
        assertNull(appearanceTabForSearchTitle(null))
    }

    @Test fun preservesEntryPoints() {
        val dir = listOf(File("."), File("app")).map {
            it.resolve("src/main/java/ai/antigem/ui/settings")
        }.first { it.isDirectory }
        val signature = """
            internal fun AppearanceSubScreen(
                chatFontScale: Float,
                switcherDocked: Boolean,
                floatingSwitcherOrientation: String,
                floatingSwitcherItems: List<String>,
                floatingSwitcherAutoCollapseSec: Int,
                cardBg: Color,
                cardBorder: BorderStroke,
                onSetChatFontScale: (Float) -> Unit,
                onApplyAppFontScale: (Float) -> Unit,
                onSetSwitcherDocked: (Boolean) -> Unit,
                onSetFloatingSwitcherOrientation: (String) -> Unit,
                floatingSwitcherHandleIcon: String,
                onSetFloatingSwitcherHandleIcon: (String) -> Unit,
                onSetFloatingSwitcherItems: (List<String>) -> Unit,
                onSetFloatingSwitcherAutoCollapseSec: (Int) -> Unit,
                onResetFloatingSwitcherPosition: () -> Unit,
                chatHeaderItems: List<String>,
                onSetChatHeaderItems: (List<String>) -> Unit,
                chatHeaderHidden: Boolean,
                onSetChatHeaderHidden: (Boolean) -> Unit,
                chatHeaderLabels: Map<String, String>,
                onSetChatHeaderLabels: (Map<String, String>) -> Unit,
                groupConsecutiveTools: Boolean,
                onToggleGroupConsecutiveTools: (Boolean) -> Unit,
                groupAgentSteps: Boolean,
                onToggleGroupAgentSteps: (Boolean) -> Unit,
                groupStepsMin: Int,
                onSetGroupStepsMin: (Int) -> Unit,
                showMessageStats: Boolean,
                onToggleShowMessageStats: (Boolean) -> Unit
            ) {
        """.trimIndent()
        assertTrue(dir.resolve("AppearanceSubScreen.kt").readText().contains(signature))
        assertTrue(dir.resolve("WorkspacePanelSettings.kt").readText().contains("internal fun OverlaySettings() {"))
    }
}
