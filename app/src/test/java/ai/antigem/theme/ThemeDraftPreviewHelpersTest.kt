package ai.antigem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeDraftPreviewHelpersTest {
    @Test
    fun topBarMergesComponentOverrideOverChatSurface() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(opacity = 0.4f, tintColor = "#112233", tintOpacity = 0.5f),
            components = mapOf(
                ComponentStyles.TOP_BAR to SurfaceStyle(borderDp = 2f, tintColor = "#AABBCC")
            )
        )
        val topBar = resolvePreviewComponent(appearance, ComponentStyles.TOP_BAR)
        assertNotNull(topBar.style)
        assertEquals(0.4f, topBar.material.opacity ?: -1f, 0.0001f)
        assertEquals(2f, topBar.material.borderDp?.value ?: -1f, 0f)
        assertEquals(Color(0xFFAABBCC).copy(alpha = 0.5f), topBar.tint)
    }

    @Test
    fun sidebarChildComponentsStayTransparentWithoutRawOverride() {
        val appearance = ThemeAppearance(chat = SurfaceStyle(opacity = 0.5f))
        val header = resolvePreviewComponent(appearance, ComponentStyles.SIDEBAR_HEADER, rawOnly = true)
        assertNull(header.style)
        assertNull(header.material.opacity)
        assertNull(header.tint)

        val withRow = ThemeAppearance(
            components = mapOf(
                ComponentStyles.SIDEBAR_ROW to SurfaceStyle(tintColor = "#FF0000", tintOpacity = 0.25f)
            )
        )
        val row = resolvePreviewComponent(withRow, ComponentStyles.SIDEBAR_ROW, rawOnly = true)
        assertNotNull(row.style)
        assertEquals(Color(0xFFFF0000).copy(alpha = 0.25f), row.tint)
    }

    @Test
    fun nullAppearanceResolvesToNoComponentStyle() {
        val component = resolvePreviewComponent(null, ComponentStyles.COMPOSER)
        assertNull(component.style)
        assertNull(component.tint)
        assertNull(component.material.opacity)
        assertNull(component.material.blurDp)
    }

    @Test
    fun bubbleMaterialTakesComponentOpacityAndCornerWhileBorderIsDelegated() {
        val theme = AppTheme(id = "preview-test", name = "Preview Test", dark = false)
        val bubbles = previewBubbleMaterial(
            theme,
            SurfaceStyle(opacity = 0.35f, cornerDp = 10f, borderDp = 3f)
        )
        assertEquals(0.35f, bubbles.opacity, 0.0001f)
        assertEquals(10.dp, bubbles.cornerDp)
        assertEquals(0.dp, bubbles.borderDp)
    }

    @Test
    fun footerAndHeaderUseRawOverrideMaterial() {
        val appearance = ThemeAppearance(
            sidebar = SurfaceStyle(opacity = 0.5f),
            components = mapOf(
                ComponentStyles.SIDEBAR_FOOTER to SurfaceStyle(opacity = 0.2f, borderDp = 1f)
            )
        )
        val footer = resolvePreviewComponent(appearance, ComponentStyles.SIDEBAR_FOOTER, rawOnly = true)
        assertEquals(0.2f, footer.material.opacity ?: -1f, 0.0001f)
        assertEquals(1f, footer.material.borderDp?.value ?: -1f, 0f)
    }

    @Test
    fun previewComponentFillUsesOpacityBlurAndStaysTransparentByDefault() {
        val fallback = Color(0xFF336699)
        assertNull(previewComponentFill(SurfaceMaterialSpec(), fallback))
        assertEquals(
            fallback.copy(alpha = fallback.alpha * 0.5f),
            previewComponentFill(SurfaceMaterialSpec(opacity = 0.5f), fallback)
        )
        assertEquals(
            fallback.copy(alpha = fallback.alpha * 0.80f),
            previewComponentFill(SurfaceMaterialSpec(blurDp = 8.dp), fallback)
        )
    }

    @Test
    fun previewFontsApplyTuningAndFamilyToUiAndChatText() {
        val fonts = PreviewFonts(
            uiFamily = FontFamily.Serif,
            chatFamily = FontFamily.Monospace,
            codeFamily = FontFamily.Monospace,
            uiTuning = FontTuning(weight = 600, italic = true),
            chatTuning = FontTuning(weight = 400, italic = false),
            codeTuning = null
        )
        val ui = fonts.ui(TextStyle())
        assertEquals(FontWeight.W600, ui.fontWeight)
        assertEquals(FontStyle.Italic, ui.fontStyle)
        assertEquals(FontFamily.Serif, ui.fontFamily)

        val chat = fonts.chat(TextStyle())
        assertEquals(FontWeight.W400, chat.fontWeight)
        assertEquals(FontStyle.Normal, chat.fontStyle)
        assertEquals(FontFamily.Monospace, chat.fontFamily)
        assertTrue(fonts.code(TextStyle()).fontFamily == FontFamily.Monospace)
    }
}
