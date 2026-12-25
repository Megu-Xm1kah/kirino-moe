package ai.antigem.theme

import ai.antigem.ui.settings.AppearanceBorderPalette
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for the adaptive border contract on SurfaceStyle, its MCP wiring and editor controls. */
class ThemeAppearanceBordersTest {
    @Test
    fun borderFieldsDefaultToUnsetAndMakeStyleNonEmpty() {
        val defaults = SurfaceStyle()
        assertNull(defaults.borderMode)
        assertNull(defaults.borderColor)
        assertNull(defaults.borderEndColor)
        assertNull(defaults.borderOpacity)
        assertTrue(defaults.isEmpty())

        assertFalse(defaults.copy(borderMode = "adaptive").isEmpty())
        assertFalse(defaults.copy(borderColor = "#FF4FD8").isEmpty())
        assertFalse(defaults.copy(borderEndColor = "#00ACC1").isEmpty())
        assertFalse(defaults.copy(borderOpacity = 0.5f).isEmpty())
        // Explicit zero is a real value, not unset.
        assertFalse(defaults.copy(borderOpacity = 0f).isEmpty())
        assertFalse(defaults.copy(borderDp = 0f).isEmpty())
    }

    @Test
    fun borderModesMatchTheSharedContractAndNormalize() {
        assertEquals(
            listOf("none", "separator", "outline", "inner_glow", "gradient", "adaptive"),
            SurfaceStyle.BORDER_MODES
        )
        assertNull(SurfaceStyle().borderMode) // null mode means adaptive
        assertEquals("adaptive", SurfaceStyle.normalizeBorderMode(null) ?: SurfaceStyle.BORDER_MODE_ADAPTIVE)
        assertEquals("adaptive", SurfaceStyle.normalizeBorderMode("adaptive"))
        assertEquals("inner_glow", SurfaceStyle.normalizeBorderMode(" Inner_Glow "))
        assertEquals("gradient", SurfaceStyle.normalizeBorderMode("GRADIENT"))
        assertNull(SurfaceStyle.normalizeBorderMode("dashed"))
        assertNull(SurfaceStyle.normalizeBorderMode(""))
    }

    @Test
    fun borderColorsRequireSixHexDigitsAndCanonicalizeToUppercase() {
        assertEquals("#FF4FD8", SurfaceStyle.normalizeBorderColor("#ff4fd8"))
        assertEquals("#00ACC1", SurfaceStyle.normalizeBorderColor("  #00acc1  "))
        assertEquals("#000000", SurfaceStyle.normalizeBorderColor("#000000"))
        assertNull(SurfaceStyle.normalizeBorderColor(null))
        assertNull(SurfaceStyle.normalizeBorderColor(""))
        assertNull(SurfaceStyle.normalizeBorderColor("FF4FD8"))
        assertNull(SurfaceStyle.normalizeBorderColor("#FFF"))
        assertNull(SurfaceStyle.normalizeBorderColor("#AABBCCDD"))
        assertNull(SurfaceStyle.normalizeBorderColor("#GGGGGG"))
    }

    @Test
    fun borderedClampsOpacityAndDropsInvalidValuesWhilePreservingBorderDp() {
        val style = SurfaceStyle(
            borderDp = 2.5f,
            borderMode = "GRADIENT",
            borderColor = "#ff00aa",
            borderEndColor = "#00ffaa",
            borderOpacity = 1.4f
        ).bounded()
        assertEquals(2.5f, style.borderDp)
        assertEquals("gradient", style.borderMode)
        assertEquals("#FF00AA", style.borderColor)
        assertEquals("#00FFAA", style.borderEndColor)
        assertEquals(1f, style.borderOpacity)

        val clippedLow = SurfaceStyle(borderOpacity = -0.4f).bounded()
        assertEquals(0f, clippedLow.borderOpacity)

        val invalid = SurfaceStyle(
            borderDp = 0f,
            borderMode = "not-a-mode",
            borderColor = "#12",
            borderEndColor = "red",
            borderOpacity = Float.NaN
        ).bounded()
        assertEquals(0f, invalid.borderDp)
        assertNull(invalid.borderMode)
        assertNull(invalid.borderColor)
        assertNull(invalid.borderEndColor)
        assertNull(invalid.borderOpacity)
        assertFalse(invalid.isEmpty()) // explicit borderDp=0 remains preserved

        val explicitZeroOpacity = SurfaceStyle(borderOpacity = 0f).bounded()
        assertEquals(0f, explicitZeroOpacity.borderOpacity)
    }

    @Test
    fun mcpSchemaAndPatchSupportBorderModeColorsOpacityAndClearSemantics() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/ThemeMcp.kt").readText()
        val instructions = ThemeMcp.INSTRUCTIONS
        listOf("borderMode", "inner_glow", "borderColor", "borderEndColor", "borderOpacity 0 to 1")
            .forEach { text -> assertTrue("missing from instructions: $text", instructions.contains(text)) }

        listOf(
            "put(\"borderMode\"",
            "put(\"borderColor\"",
            "put(\"borderEndColor\"",
            "put(\"borderOpacity\"",
            "SurfaceStyle.BORDER_MODES",
            "\"bordermode\", \"border_mode\" ->",
            "\"bordercolor\", \"border_color\" ->",
            "\"borderendcolor\", \"border_end_color\" ->",
            "\"borderopacity\", \"border_opacity\" ->",
            "style = style.copy(borderMode = null)",
            "style = style.copy(borderColor = null)",
            "style = style.copy(borderEndColor = null)",
            "SurfaceStyle.BORDER_OPACITY_MIN, SurfaceStyle.BORDER_OPACITY_MAX"
        ).forEach { text -> assertTrue("missing from ThemeMcp.kt: $text", source.contains(text)) }
    }

    @Test
    fun appearanceModelPersistsAllBorderFields() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/ThemeAppearance.kt").readText()
        listOf(
            "const val KEY_BORDER_MODE = \"borderMode\"",
            "const val KEY_BORDER_COLOR = \"borderColor\"",
            "const val KEY_BORDER_END_COLOR = \"borderEndColor\"",
            "const val KEY_BORDER_OPACITY = \"borderOpacity\"",
            "normalizeBorderMode(",
            "normalizeBorderColor(",
            "borderOpacity?.takeIf { it.isFinite() }?.coerceIn(BORDER_OPACITY_MIN, BORDER_OPACITY_MAX)"
        ).forEach { text -> assertTrue("missing from ThemeAppearance.kt: $text", source.contains(text)) }
    }

    @Test
    fun editorShowsCompactBorderControlsForChatAndSidebarWithPaletteHexAndOpacity() {
        val editor = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceEditor.kt").readText()
        listOf(
            "settings.themeAppearance.borderStyleTitle",
            "settings.themeAppearance.borderMode",
            "SurfaceStyle.BORDER_MODES.forEach",
            "AppearanceChoice(L.settings.themeAppearance.inherited, style.borderMode == null)",
            "it.copy(borderMode = mode)",
            "BorderColorControl(",
            "AppearanceBorderPalette",
            "OutlinedTextField(",
            "borderSwatchColor(hex)",
            "style.borderEndColor",
            "value = style.borderOpacity",
            "AppearanceNumericSpec(AppearanceNumericUnit.PERCENT)",
            "if (surface != AppearanceSurface.TERMINAL)"
        ).forEach { text -> assertTrue("missing from AppearanceEditor.kt: $text", editor.contains(text)) }
        assertEquals(8, AppearanceBorderPalette.size)
        assertTrue(AppearanceBorderPalette.all { it.matches(Regex("^#[0-9A-F]{6}$")) })
    }

    @Test
    fun borderLabelsAreLocalized() {
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.themeAppearance.borderStyleTitle" to "Border style",
            "settings.themeAppearance.borderMode" to "Border mode",
            "settings.themeAppearance.borderModeInnerGlow" to "Inner glow",
            "settings.themeAppearance.borderModeAdaptive" to "Adaptive",
            "settings.themeAppearance.borderColor" to "Border color",
            "settings.themeAppearance.borderEndColor" to "Gradient end color",
            "settings.themeAppearance.borderColorInvalid" to "Enter a hex color like #RRGGBB.",
            "settings.themeAppearance.borderPalette" to "Palette",
            "settings.themeAppearance.borderOpacity" to "Border opacity"
        ).forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
