package ai.antigem.theme

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Test

class WallpaperBlurTest {
    @Test
    fun sidebarBackdropUsesDrawerLocalOriginWhileAnimating() {
        assertEquals(
            Offset(16f, 16f),
            wallpaperBackdropTranslation(
                surface = SurfaceKind.SIDEBAR,
                pad = 16,
                positionInRoot = Offset(320f, 48f)
            )
        )
    }

    @Test
    fun chatBackdropKeepsSubtractingRootPosition() {
        assertEquals(
            Offset(-104f, -24f),
            wallpaperBackdropTranslation(
                surface = SurfaceKind.CHAT,
                pad = 16,
                positionInRoot = Offset(120f, 40f)
            )
        )
    }
}
