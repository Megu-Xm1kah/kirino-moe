package ai.antigem.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for the component style model, merge rules, bounds and MCP/JSON wiring. */
class ComponentStylesTest {
    private val surfaceFields = SurfaceStyle(
        wallpaper = "art:stars",
        fade = 0.4f,
        zoom = 2f,
        offsetX = 0.25f,
        offsetY = -0.25f,
        vignette = 0.2f,
        opacity = 0.5f,
        blurDp = 10f,
        wallpaperBlurDp = 4f,
        brightness = 1.1f,
        saturation = 0.9f,
        dim = 0.15f,
        borderDp = 2f,
        cornerDp = 14f,
        borderMode = "outline",
        borderColor = "#112233",
        borderEndColor = "#445566",
        borderOpacity = 0.8f,
        tintColor = "#778899",
        tintOpacity = 0.6f,
        ambient = "stars"
    )

    @Test
    fun componentKeysMatchTheSharedAllowlist() {
        assertEquals(
            listOf(
                "topBar", "composer", "bubbles", "thinking", "tools",
                "sidebarHeader", "sidebarRow", "sidebarFooter",
                "switcher", "code", "settings", "terminal"
            ),
            ComponentStyles.KEYS
        )
        assertEquals(ComponentStyles.KEYS, COMPONENT_KEYS)
        assertEquals(ComponentStyles.KEYS, ThemeAppearance.COMPONENT_KEYS)
    }

    @Test
    fun componentKeysAreCaseInsensitiveAndUnknownKeysAreRejected() {
        assertEquals("topBar", ComponentStyles.normalizeKey(" topbar "))
        assertEquals("sidebarHeader", ComponentStyles.normalizeKey("SIDEBARHEADER"))
        assertEquals("terminal", ComponentStyles.normalizeKey("Terminal"))
        assertNull(ComponentStyles.normalizeKey("topbarExtra"))
        assertNull(ComponentStyles.normalizeKey("unknown"))
        assertNull(ComponentStyles.normalizeKey(""))
        assertFalse(ComponentStyles.isAllowed("notAComponent"))
        assertTrue(ComponentStyles.isAllowed("composer"))
    }

    @Test
    fun tintFieldsDefaultToUnsetAndValidateAtSurfaceLevel() {
        val defaults = SurfaceStyle()
        assertNull(defaults.tintColor)
        assertNull(defaults.tintOpacity)
        assertTrue(defaults.isEmpty())

        val bounded = SurfaceStyle(tintColor = "#abcdef", tintOpacity = 1.7f).bounded()
        assertEquals("#ABCDEF", bounded.tintColor)
        assertEquals(1f, bounded.tintOpacity)
        assertFalse(bounded.isEmpty())

        val invalid = SurfaceStyle(tintColor = "not-a-color", tintOpacity = Float.NaN).bounded()
        assertNull(invalid.tintColor)
        assertNull(invalid.tintOpacity)
        assertTrue(invalid.isEmpty())

        // Explicit zero stays a real value.
        val zero = SurfaceStyle(tintOpacity = 0f).bounded()
        assertEquals(0f, zero.tintOpacity)
        assertFalse(zero.isEmpty())
    }

    @Test
    fun rawComponentOverrideReturnsStoredStyleAndPreservesExplicitZeroAndNone() {
        val raw = SurfaceStyle(borderDp = 0f, borderMode = "none", opacity = 0f, tintColor = "#FF4FD8")
        val appearance = ThemeAppearance(components = mapOf(ComponentStyles.TOP_BAR to raw))
        assertEquals(raw, appearance.componentOverride("topBar"))
        assertEquals(raw, appearance.componentOverride("TOPBAR"))
        assertNull(appearance.componentOverride("composer"))
        assertNull(appearance.componentOverride("unknown"))
    }

    @Test
    fun componentStyleMergesMaterialFieldsOverTheMatchingSurface() {
        val chat = surfaceFields.copy(opacity = 0.4f)
        val sidebar = surfaceFields.copy(opacity = 0.6f, borderColor = "#010203")
        val terminal = surfaceFields.copy(opacity = 0.7f, borderColor = "#040506")
        val appearance = ThemeAppearance(
            chat = chat,
            sidebar = sidebar,
            terminal = terminal,
            components = mapOf(
                ComponentStyles.TOP_BAR to SurfaceStyle(opacity = 0f, tintColor = "#AABBCC", tintOpacity = 0.25f),
                ComponentStyles.SIDEBAR_ROW to SurfaceStyle(borderMode = "none", borderDp = 0f),
                ComponentStyles.TERMINAL to SurfaceStyle(blurDp = 0f, borderColor = "#FFFFFF")
            )
        )

        val topBar = appearance.componentStyle("topBar")
        assertEquals(0f, topBar.opacity) // explicit zero wins
        assertEquals("#AABBCC", topBar.tintColor)
        assertEquals(0.25f, topBar.tintOpacity)
        assertEquals(10f, topBar.blurDp) // null in component inherits surface
        assertEquals(chat.blurDp, topBar.blurDp)
        assertEquals(chat.cornerDp, topBar.cornerDp)
        assertEquals(chat.borderColor, topBar.borderColor)
        assertEquals(chat.wallpaper, topBar.wallpaper) // non-material surface fields preserved

        val sidebarRow = appearance.componentStyle("sidebarRow")
        assertEquals("none", sidebarRow.borderMode) // explicit token wins
        assertEquals(0f, sidebarRow.borderDp)
        assertEquals(sidebar.opacity, sidebarRow.opacity)
        assertEquals(sidebar.borderColor, sidebarRow.borderColor)

        val terminalStyle = appearance.componentStyle("terminal")
        assertEquals(0f, terminalStyle.blurDp)
        assertEquals("#FFFFFF", terminalStyle.borderColor)
        assertEquals(terminal.opacity, terminalStyle.opacity)
        assertEquals(terminal.wallpaper, terminalStyle.wallpaper)
    }

    @Test
    fun componentStyleIgnoresNonMaterialComponentFields() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(opacity = 0.5f, borderColor = "#111111"),
            components = mapOf(
                ComponentStyles.COMPOSER to SurfaceStyle(
                    wallpaper = SurfaceStyle.WALLPAPER_NONE,
                    fade = 0.9f,
                    zoom = 4f,
                    ambient = "aurora",
                    opacity = 0.75f
                )
            )
        )
        val style = appearance.componentStyle("composer")
        assertEquals(0.75f, style.opacity)
        assertEquals("#111111", style.borderColor)
        assertNull(style.wallpaper)
        assertNull(style.fade)
        assertNull(style.zoom)
        assertNull(style.ambient)
    }

    @Test
    fun absentOverridesPreserveTheSurfaceAndLegacyDefaults() {
        val chat = surfaceFields
        val appearance = ThemeAppearance(chat = chat)
        assertNull(appearance.componentOverride("bubbles"))
        assertEquals(chat, appearance.componentStyle("bubbles"))
        assertEquals(SurfaceStyle(), ThemeAppearance().componentStyle("thinking"))
    }

    @Test
    fun boundedNormalizesComponentsDropsUnknownsAndRestrictsFields() {
        val appearance = ThemeAppearance(
            components = mapOf(
                "TOPBAR" to SurfaceStyle(
                    opacity = 2f,
                    blurDp = 40f,
                    cornerDp = -1f,
                    borderDp = 9f,
                    borderMode = "OUTLINE",
                    borderColor = "#aabbcc",
                    borderEndColor = "#nothex",
                    borderOpacity = 2f,
                    tintColor = "#ddeeff",
                    tintOpacity = -0.5f,
                    wallpaper = SurfaceStyle.WALLPAPER_NONE,
                    fade = 0.5f,
                    ambient = "stars"
                ),
                "unknown" to SurfaceStyle(opacity = 0.5f),
                "composer" to SurfaceStyle(wallpaper = SurfaceStyle.WALLPAPER_NONE)
            )
        ).bounded()

        assertEquals(setOf("topBar"), appearance.components.keys)
        val top = appearance.components.getValue("topBar")
        assertEquals(1f, top.opacity)
        assertEquals(32f, top.blurDp)
        assertEquals(0f, top.cornerDp)
        assertEquals(4f, top.borderDp)
        assertEquals("outline", top.borderMode)
        assertEquals("#AABBCC", top.borderColor)
        assertNull(top.borderEndColor)
        assertEquals(1f, top.borderOpacity)
        assertEquals("#DDEEFF", top.tintColor)
        assertEquals(0f, top.tintOpacity)
        assertNull(top.wallpaper)
        assertNull(top.fade)
        assertNull(top.ambient)
    }

    @Test
    fun componentsCountAsAppearanceContent() {
        val appearance = ThemeAppearance(components = mapOf("code" to SurfaceStyle(opacity = 0.5f)))
        assertFalse(appearance.isEmpty())
        // Unknown component keys are dropped when the appearance is normalized.
        assertTrue(ThemeAppearance(components = mapOf("unknown" to SurfaceStyle(opacity = 0.5f))).bounded().isEmpty())
        assertTrue(ThemeAppearance(components = emptyMap()).isEmpty())
    }

    @Test
    fun appearanceJsonAndMcpExposeComponentsWithPatchClearAndUnknownRejection() {
        val appearanceSource = sourceFile("app/src/main/java/ai/antigem/theme/ThemeAppearance.kt").readText()
        val mcp = sourceFile("app/src/main/java/ai/antigem/theme/ThemeMcp.kt").readText()
        val manager = sourceFile("app/src/main/java/ai/antigem/theme/ThemeManager.kt").readText()

        listOf(
            "val components: Map<String, SurfaceStyle> = emptyMap()",
            "const val KEY_COMPONENTS = \"components\"",
            "components = ComponentStyles.normalizeOverrides(components)",
            "parseComponents(o.optJSONObject(KEY_COMPONENTS))",
            "normalizedComponents.forEach { (key, style) -> put(key, style.toJson()) }",
            "const val KEY_TINT_COLOR = \"tintColor\"",
            "const val KEY_TINT_OPACITY = \"tintOpacity\"",
            "tintColor?.let { put(KEY_TINT_COLOR, it) }",
            "tintOpacity?.let { put(KEY_TINT_OPACITY, it.toDouble()) }"
        ).forEach { text -> assertTrue("missing from ThemeAppearance.kt: $text", appearanceSource.contains(text)) }
        assertTrue(manager.contains("put(\"appearance\", it.toJson())"))
        assertTrue(manager.contains("ThemeAppearance.fromJson(o.optJSONObject(\"appearance\"))"))

        listOf(
            "private fun componentStyleSchema(",
            "put(\"components\"",
            "COMPONENT_KEYS.forEach { key -> put(key, componentStyleSchema(key)) }",
            "put(\"tintColor\"",
            "put(\"tintOpacity\"",
            "\"components\", \"component\" -> components = componentsAfter(raw, o, components, problems)",
            "private fun componentsAfter(",
            "private fun componentAfter(",
            "unknown component \\\"\$raw\\\"",
            "unknown component field \\\"\$raw\\\"",
            "if (o.isNull(raw)) {",
            "out.remove(componentKey)",
            "components = components"
        ).forEach { text -> assertTrue("missing from ThemeMcp.kt: $text", mcp.contains(text)) }

        val instructions = ThemeMcp.INSTRUCTIONS
        listOf("appearance.components", "topBar", "sidebarHeader", "tintColor", "tintOpacity 0 to 1", "unknown component keys")
            .forEach { text -> assertTrue("missing from instructions: $text", instructions.contains(text)) }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
