package ai.antigem.ui.settings

import ai.antigem.theme.ComponentStyles
import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.ThemeAppearance
import ai.antigem.theme.componentOverride
import ai.antigem.theme.componentStyle
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for component selector mapping, override patching and editor wiring. */
class AppearanceComponentEditorTest {
    @Test
    fun componentSelectorListsComponentsForTheirSurface() {
        assertEquals(
            listOf("topBar", "composer", "bubbles", "thinking", "tools", "switcher", "code", "settings"),
            componentKeysForSurface(AppearanceSurface.CHAT)
        )
        assertEquals(
            listOf("sidebarHeader", "sidebarRow", "sidebarFooter"),
            componentKeysForSurface(AppearanceSurface.SIDEBAR)
        )
        assertEquals(listOf("terminal"), componentKeysForSurface(AppearanceSurface.TERMINAL))
        componentKeysForSurface(AppearanceSurface.CHAT).forEach { key ->
            assertEquals("chat", ComponentStyles.baseSurfaceKey(key))
        }
        componentKeysForSurface(AppearanceSurface.SIDEBAR).forEach { key ->
            assertEquals("sidebar", ComponentStyles.baseSurfaceKey(key))
        }
        assertEquals("terminal", ComponentStyles.baseSurfaceKey("TERMINAL"))
        assertEquals("sidebar", ComponentStyles.baseSurfaceKey("SidebarRow"))
    }

    @Test
    fun withComponentOverrideCreatesUpdatesAndClearsOneComponentIndependently() {
        val base = ThemeAppearance(
            chat = SurfaceStyle(opacity = 0.4f),
            components = mapOf(
                ComponentStyles.TOP_BAR to SurfaceStyle(opacity = 0.5f),
                ComponentStyles.COMPOSER to SurfaceStyle(blurDp = 8f)
            )
        )

        val withBubbles = base.withComponentOverride(" TOPBAR ", SurfaceStyle(opacity = 0f, borderMode = "none", tintColor = "#ff00aa"))
        assertEquals(0f, withBubbles.componentOverride("topBar")!!.opacity)
        assertEquals("none", withBubbles.componentOverride("topBar")!!.borderMode)
        assertEquals("#FF00AA", withBubbles.componentOverride("topBar")!!.tintColor)
        assertEquals(base.componentOverride("composer"), withBubbles.componentOverride("composer"))
        assertEquals(base.chat, withBubbles.chat)

        val onlyNonMaterial = withBubbles.withComponentOverride("composer", SurfaceStyle(wallpaper = SurfaceStyle.WALLPAPER_NONE, fade = 0.5f))
        assertNull(onlyNonMaterial.componentOverride("composer"))
        assertNotNull(onlyNonMaterial.componentOverride("topBar"))

        val cleared = onlyNonMaterial.withComponentOverride("topBar", null)
        assertNull(cleared.componentOverride("topBar"))
        assertTrue(cleared.components.isEmpty())
        assertEquals(base.chat, cleared.chat)
    }

    @Test
    fun componentStyleLookupNormalizesCaseForSidebarAndTerminalSurfaces() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(opacity = 0.2f),
            sidebar = SurfaceStyle(opacity = 0.5f),
            terminal = SurfaceStyle(opacity = 0.7f)
        )
        assertEquals(0.2f, appearance.componentStyle("TopBar").opacity!!, 0.0001f)
        assertEquals(0.5f, appearance.componentStyle("SIDEBARROW").opacity!!, 0.0001f)
        assertEquals(0.5f, appearance.componentStyle("SidebarHeader").opacity!!, 0.0001f)
        assertEquals(0.7f, appearance.componentStyle("TERMINAL").opacity!!, 0.0001f)
    }

    @Test
    fun explicitAdaptiveOverridesInheritedNoneOrGradientSeparatelyFromClear() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(borderMode = "gradient"),
            components = mapOf(
                ComponentStyles.TOP_BAR to SurfaceStyle(borderMode = "adaptive"),
                ComponentStyles.COMPOSER to SurfaceStyle(borderMode = "none"),
                ComponentStyles.BUBBLES to SurfaceStyle(borderMode = null, opacity = 0.5f)
            )
        )
        // explicit adaptive wins over the surface's gradient
        assertEquals("adaptive", appearance.componentStyle("topBar").borderMode)
        // explicit none wins over the surface's gradient
        assertEquals("none", appearance.componentStyle("composer").borderMode)
        // null inherits the surface's gradient
        assertEquals("gradient", appearance.componentStyle("bubbles").borderMode)

        val clearedAdaptive = appearance.withComponentOverride("topBar", appearance.componentOverride("topBar")!!.copy(borderMode = null))
        assertEquals("gradient", clearedAdaptive.componentStyle("topBar").borderMode)
    }

    @Test
    fun componentEditorReusesMaterialControlsAndShowsInheritedEffectiveValues() {
        val editor = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceEditor.kt").readText()
        val settings = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeAppearanceSettings.kt").readText()
        val component = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceComponentEditor.kt").readText()
        assertTrue(
            "missing from ThemeAppearanceSettings.kt: inheritedDisplay: String? = null",
            settings.contains("inheritedDisplay: String? = null")
        )
        listOf(
            "AppearanceMaterialSliders(",
            "AppearanceBorderControls(",
            "AppearanceTintControls(",
            "AppearanceComponentSection(",
            "inheritedDisplay = effectiveStyle?.let",
            "L.settings.themeAppearance.inheritedEffective(it)",
            "AppearanceChoice(L.settings.themeAppearance.inherited, style.borderMode == null)",
            "it.copy(borderMode = mode)",
            "value = style.tintColor",
            "value = style.tintOpacity",
            "SurfaceStyle.TINT_OPACITY_MIN..SurfaceStyle.TINT_OPACITY_MAX"
        ).forEach { text -> assertTrue("missing from AppearanceEditor.kt: $text", editor.contains(text)) }

        listOf(
            "componentKeysForSurface(",
            "withComponentOverride(",
            "effectiveStyle = effective",
            "appearance.componentOverride(selected)",
            "appearance.componentStyle(selected)",
            "L.settings.themeAppearance.clearComponent",
            "AppearanceMaterialSliders(",
            "AppearanceBorderControls(",
            "AppearanceTintControls("
        ).forEach { text -> assertTrue("missing from AppearanceComponentEditor.kt: $text", component.contains(text)) }
    }

    @Test
    fun componentEditorLabelsAreLocalized() {
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.themeAppearance.tintTitle" to "Tint",
            "settings.themeAppearance.tintColor" to "Tint color",
            "settings.themeAppearance.tintOpacity" to "Tint opacity",
            "settings.themeAppearance.componentTitle" to "Components",
            "settings.themeAppearance.componentTopBar" to "Top bar",
            "settings.themeAppearance.componentSidebarHeader" to "Sidebar header",
            "settings.themeAppearance.componentTerminal" to "Terminal",
            "settings.themeAppearance.componentInheritedFrom" to "Inherits from {surface}",
            "settings.themeAppearance.clearComponent" to "Clear component",
            "settings.themeAppearance.inheritedEffective" to "Inherited ({value})"
        ).forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
