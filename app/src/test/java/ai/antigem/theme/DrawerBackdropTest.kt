package ai.antigem.theme

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerBackdropTest {
    @Test
    fun hardwareBlurIsLimitedToAndroid12AndNewer() {
        assertFalse(DrawerBackdrop.supportsContentBlur(sdkInt = 30))
        assertTrue(DrawerBackdrop.supportsContentBlur(sdkInt = 31))
        assertTrue(DrawerBackdrop.supportsContentBlur(sdkInt = 36))
    }

    @Test
    fun contentBlurAppliesOnlyToTransparentWallpaperlessDrawers() {
        val blur = SurfaceMaterialSpec(blurDp = 16.dp)
        assertTrue(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = false, material = blur))
        assertFalse(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = true, material = blur))
        assertFalse(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = false, material = SurfaceMaterialSpec()))
        assertFalse(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = false, material = SurfaceMaterialSpec(blurDp = 0.dp)))
        assertTrue(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = false, material = blur.copy(opacity = 0.5f)))
        assertFalse(DrawerBackdrop.usesContentBlur(hasSidebarWallpaper = false, material = blur.copy(opacity = 1f)))
    }

    @Test
    fun readableScrimFallbackReplacesUnsupportedContentBlur() {
        val blur = SurfaceMaterialSpec(blurDp = 16.dp)
        assertEquals(
            DrawerBackdrop.CONTENT_BLUR_TINT,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = false, material = blur, supportsBlur = true),
            0f
        )
        assertEquals(
            DrawerBackdrop.FALLBACK_SCRIM_ALPHA,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = false, material = blur, supportsBlur = false),
            0f
        )
        assertEquals(
            DrawerBackdrop.FALLBACK_SCRIM_ALPHA,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = false, material = blur.copy(opacity = 0f), supportsBlur = false),
            0f
        )
        assertEquals(
            0.9f,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = false, material = blur.copy(opacity = 0.9f), supportsBlur = false),
            0f
        )
        assertEquals(
            0.25f,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = false, material = blur.copy(opacity = 0.25f), supportsBlur = true),
            0f
        )
        assertEquals(
            1f,
            DrawerBackdrop.sheetFillAlpha(hasSidebarWallpaper = true, material = blur, supportsBlur = true),
            0f
        )
    }

    @Test
    fun blurRadiusAndCornerRadiusAreClamped() {
        assertEquals(0f, DrawerBackdrop.contentBlurDp(SurfaceMaterialSpec(blurDp = -4.dp)).value, 0f)
        assertEquals(32f, DrawerBackdrop.contentBlurDp(SurfaceMaterialSpec(blurDp = 64.dp)).value, 0f)
        assertEquals(16f, DrawerBackdrop.contentBlurDp(SurfaceMaterialSpec(blurDp = 16.dp)).value, 0f)
        assertEquals(DrawerBackdrop.DEFAULT_CORNER_RADIUS, DrawerBackdrop.cornerRadius(SurfaceMaterialSpec()))
        assertEquals(0.dp, DrawerBackdrop.cornerRadius(SurfaceMaterialSpec(cornerDp = -1.dp)))
        assertEquals(48.dp, DrawerBackdrop.cornerRadius(SurfaceMaterialSpec(cornerDp = 80.dp)))
    }
}
