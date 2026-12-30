package ai.antigem.ui.settings

import ai.antigem.theme.PreviewScene
import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.studio.liveDrawer
import org.junit.Assert.assertEquals
import org.junit.Test

class StudioSceneRoutingTest {
    @Test fun historyAndCoreAreTheOnlyDrawerScenes() {
        for (scene in PreviewScene.entries) {
            val target = when (scene) {
                PreviewScene.CORE -> FocusTarget.Core
                PreviewScene.SIDEBAR -> FocusTarget.History
                else -> null
            }
            assertEquals(target, liveDrawer(scene))
        }
    }

    @Test fun drawersShareMaterialScopeButHaveIndependentFocus() {
        assertEquals(AppearanceSurface.SIDEBAR, PreviewScene.CORE.inspectorSurface())
        assertEquals(AppearanceSurface.SIDEBAR, PreviewScene.SIDEBAR.inspectorSurface())
        assertEquals(AppearanceSurface.CHAT, PreviewScene.CHAT.inspectorSurface())
        assertEquals(AppearanceSurface.TERMINAL, PreviewScene.TERMINAL.inspectorSurface())
    }
}
