package ai.antigem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrawerBackdropTest {
    @Test fun disabledDrawerBlurPreservesWallpaperOverridesAndFloorsContentTint() {
        val glass = SurfaceMaterialSpec(blurDp = 12.dp)
        assertEquals(MATERIAL_BLUR_FALLBACK_TINT, DrawerBackdrop.sheetOpacity(true, glass, false))
        assertEquals(null, DrawerBackdrop.sheetOpacity(true, glass, true))
        assertEquals(null, DrawerBackdrop.sheetOpacity(true, SurfaceMaterialSpec(), false))
        val clear = glass.copy(opacity = 0f)
        assertEquals(0f, DrawerBackdrop.sheetOpacity(true, clear, false))
        assertEquals(DrawerBackdrop.FALLBACK_SCRIM_ALPHA, DrawerBackdrop.sheetOpacity(false, clear, false))
    }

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

    @Test
    fun headerMaterialResolvesStyleFieldsAndClampsRanges() {
        val resolved = DrawerBackdrop.materialOf(
            SurfaceStyle(opacity = 0.6f, blurDp = 40f, borderDp = 8f, cornerDp = 12f)
        )
        assertEquals(0.6f, resolved.opacity ?: -1f, 0.0001f)
        assertEquals(32f, resolved.blurDp?.value ?: -1f, 0f)
        assertEquals(4f, resolved.borderDp?.value ?: -1f, 0f)
        assertEquals(12f, resolved.cornerDp?.value ?: -1f, 0f)
        val defaults = DrawerBackdrop.materialOf(null)
        assertEquals(null, defaults.opacity)
        assertEquals(null, defaults.blurDp)
        assertEquals(null, defaults.borderDp)
        assertEquals(null, defaults.cornerDp)
    }

    @Test
    fun explicitBorderDetectionIncludesNoneAndZeroWidth() {
        assertFalse(DrawerBackdrop.hasExplicitBorder(null))
        assertFalse(DrawerBackdrop.hasExplicitBorder(SurfaceStyle(opacity = 0.5f)))
        assertTrue(DrawerBackdrop.hasExplicitBorder(SurfaceStyle(borderDp = 0f)))
        assertTrue(DrawerBackdrop.hasExplicitBorder(SurfaceStyle(borderDp = 1f)))
        assertTrue(DrawerBackdrop.hasExplicitBorder(SurfaceStyle(borderMode = SurfaceStyle.BORDER_MODE_NONE)))
        assertTrue(DrawerBackdrop.hasExplicitBorder(SurfaceStyle(borderColor = "#112233")))
    }

    @Test
    fun tintColorParsesHexAndAppliesOpacity() {
        val expected = Color(0xFFAABBCC)
        val parsed = parseTintHex("#aabbcc")
        assertEquals(expected, parsed)
        assertEquals(null, parseTintHex("AABBCC"))
        assertEquals(null, parseTintHex("#AABBC"))
        assertEquals(
            expected.copy(alpha = 1f),
            DrawerBackdrop.tintColorOf(SurfaceStyle(tintColor = "#AABBCC"))
        )
        assertEquals(
            expected.copy(alpha = 0.5f),
            DrawerBackdrop.tintColorOf(SurfaceStyle(tintColor = "#AABBCC", tintOpacity = 0.5f))
        )
        assertEquals(null, DrawerBackdrop.tintColorOf(SurfaceStyle(tintColor = "#AABBCC", tintOpacity = 0f)))
        assertEquals(null, DrawerBackdrop.tintColorOf(SurfaceStyle(tintOpacity = 0.5f)))
    }

    @Test
    fun disabledMaterialBlurBypassesContentBlurAndUsesFallbackScrim() {
        assertTrue(DrawerBackdrop.contentBlurAllowed(materialBlurDisabled = false, sdkInt = 34))
        assertFalse(DrawerBackdrop.contentBlurAllowed(materialBlurDisabled = true, sdkInt = 34))
        assertFalse(DrawerBackdrop.contentBlurAllowed(materialBlurDisabled = false, sdkInt = 30))

        val blur = SurfaceMaterialSpec(blurDp = 16.dp)
        assertEquals(
            DrawerBackdrop.FALLBACK_SCRIM_ALPHA,
            DrawerBackdrop.sheetFillAlpha(
                hasSidebarWallpaper = false,
                material = blur,
                supportsBlur = DrawerBackdrop.contentBlurAllowed(materialBlurDisabled = true, sdkInt = 34)
            ),
            0f
        )
        // Without a requested blur, explicit opacity stays untouched even when material blur is disabled.
        assertEquals(
            0.25f,
            DrawerBackdrop.sheetFillAlpha(
                hasSidebarWallpaper = false,
                material = SurfaceMaterialSpec(opacity = 0.25f),
                supportsBlur = DrawerBackdrop.contentBlurAllowed(materialBlurDisabled = true, sdkInt = 34)
            ),
            0f
        )
    }
}
