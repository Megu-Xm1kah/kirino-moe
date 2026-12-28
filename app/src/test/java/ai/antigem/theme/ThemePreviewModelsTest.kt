package ai.antigem.theme

import ai.antigem.ui.drawer.PanelFocus
import org.junit.Assert.*
import org.junit.Test

class ThemePreviewModelsTest {
    @Test fun pendingAppScaleChangesChromeButKeepsChatScaleStable() {
        val applied = ChatPreviewDisplay(fontScale = 1.4f, appFontScale = 1.2f)
        assertEquals(1f, previewUiFontMultiplier(applied), 0.0001f)
        for (pending in listOf(0.8f, 1.2f, 1.6f)) {
            val display = applied.copy(appFontScale = pending)
            val ui = previewUiFontMultiplier(display)
            val chat = previewChatFontMultiplier(display)
            assertEquals(pending / 1.2f, ui, 0.0001f)
            assertEquals(1.4f / pending, chat, 0.0001f)
            assertEquals(1.4f / 1.2f, ui * chat, 0.0001f)
        }
    }

    @Test fun scenes() {
        for (scene in PreviewScene.values()) {
            assertEquals(scene, PreviewScene.parse(scene.name.lowercase()))
            assertEquals(when (scene) {
                PreviewScene.SIDEBAR -> SurfaceKind.SIDEBAR
                PreviewScene.TERMINAL -> SurfaceKind.TERMINAL
                else -> SurfaceKind.CHAT
            }, scene.toSurfaceKind())
        }
        assertEquals(PreviewScene.SIDEBAR, PreviewScene.parse("History"))
        assertEquals(PreviewScene.CHAT, PreviewScene.parse("global"))
        assertNull(PreviewScene.parse(null))
        assertNull(PreviewScene.parse("invalid"))
    }

    @Test fun scenarios() {
        for (scenario in ChatPreviewScenario.values()) {
            assertEquals(scenario, ChatPreviewScenario.parse(scenario.name.lowercase()))
        }
        assertEquals(ChatPreviewScenario.RICH, ChatPreviewScenario.parse("Default"))
        assertEquals(ChatPreviewScenario.CONVERSATION, ChatPreviewScenario.parse("CHAT"))
        assertNull(ChatPreviewScenario.parse("invalid"))
        assertNull(ChatPreviewScenario.parse(null))
    }

    @Test fun focus() {
        val base = PanelFocus(12, 30, 1, 6, 90)
        assertSame(base, resolvePreviewFocus(base, null))
        assertEquals(base, PreviewFocusOverride().applyTo(base))
        assertEquals(base.copy(dim = 0), PreviewFocusOverride(dim = -1).applyTo(base))
        assertEquals(PanelFocus(32, 80, 0, 6, 90), PreviewFocusOverride(40, 95, -1).applyTo(base))
        assertEquals(PanelFocus(0, 0, 2, 6, 90), PreviewFocusOverride(-1, -1, 5).applyTo(base))
    }
}
