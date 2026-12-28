package ai.antigem.ui.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe checks for the color-wheel and performance control integration wiring and strings. */
class AppearanceControlIntegrationTest {
    @Test
    fun colorWheelIsWiredIntoTheCommonBorderAndTintColorControl() {
        val editor = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceEditor.kt").readText()
        val controlStart = editor.indexOf("internal fun BorderColorControl(")
        val controlEnd = editor.indexOf("private class DisplayedWallpaper", controlStart)
        assertTrue("BorderColorControl not found", controlStart >= 0 && controlEnd > controlStart)
        val control = editor.substring(controlStart, controlEnd)
        assertTrue(control.contains("AppearanceColorWheel("))
        assertTrue(control.contains("value = value"))
        assertTrue(control.contains("label = label"))
        assertTrue(control.contains("onChange = { chosen ->"))
        assertTrue(control.contains("text = chosen"))
        assertTrue(control.contains("onChange(chosen)"))
        assertEquals(1, editor.windowed("AppearanceColorWheel(".length).count { it == "AppearanceColorWheel(" })

        // The same control is used by border, gradient end color and tint controls.
        val borderStart = editor.indexOf("internal fun AppearanceBorderControls(")
        val borderEnd = editor.indexOf("internal fun AppearanceTintControls(", borderStart)
        val border = editor.substring(borderStart, borderEnd)
        assertTrue(border.contains("BorderColorControl("))
        assertTrue(border.contains("label = L.settings.themeAppearance.borderColor"))
        assertTrue(border.contains("label = L.settings.themeAppearance.borderEndColor"))
        val tintStart = editor.indexOf("internal fun AppearanceTintControls(")
        val tintEnd = editor.indexOf("internal val AppearanceBorderPalette", tintStart)
        val tint = editor.substring(tintStart, tintEnd)
        assertTrue(tint.contains("BorderColorControl("))
        assertTrue(tint.contains("label = L.settings.themeAppearance.tintColor"))
    }

    @Test
    fun performanceSettingsAreMountedNearGlobalWallpaperInGallery() {
        val gallery = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGallery.kt").readText()
        val wallpaperIndex = gallery.indexOf("ChatWallpaperCard(cardBg)")
        val perfIndex = gallery.indexOf("ThemePerformanceSettings()")
        assertTrue(
            "ThemePerformanceSettings() should follow ChatWallpaperCard(cardBg)",
            wallpaperIndex >= 0 && perfIndex > wallpaperIndex
        )
        assertEquals(1, gallery.windowed("ThemePerformanceSettings()".length).count { it == "ThemePerformanceSettings()" })
    }

    @Test
    fun colorWheelAndPerformanceLabelsAreLocalizedExactlyOnce() {
        val raw = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.themeAppearance.colorWheelPick" to "Pick color",
            "settings.themeAppearance.colorWheelCurrent" to "Current",
            "settings.themeAppearance.colorWheelNew" to "New",
            "settings.themeAppearance.colorWheelBrightness" to "Brightness",
            "settings.themeAppearance.colorWheelBrightnessValue" to "Brightness: {value}%",
            "settings.themeAppearance.colorWheelHex" to "Hex color",
            "settings.themeAppearance.colorWheelHexInvalid" to "Enter a hex color like #RRGGBB.",
            "settings.themeAppearance.colorWheelHueSaturationWheel" to "Hue and saturation color wheel",
            "settings.themeAppearance.performanceTitle" to "Performance",
            "settings.themeAppearance.performanceHint" to "Reduce expensive visual effects on this device.",
            "settings.themeAppearance.pauseAmbientAnimations" to "Pause ambient animations",
            "settings.themeAppearance.pauseAmbientAnimationsHint" to "Stops ambient background motion. Static effects, theme colors and system reduced-motion settings stay unchanged.",
            "settings.themeAppearance.disableMaterialBlur" to "Disable material blur",
            "settings.themeAppearance.disableMaterialBlurHint" to "Turns off backdrop blur and uses a readable translucent fill. Image blur is unchanged."
        ).forEach { (key, value) ->
            assertEquals("expected exactly one key $key", 1, raw.windowed("\"$key\"".length).count { it == "\"$key\"" })
            val entry = "\"$key\": \"$value\""
            assertEquals("expected exact entry $entry", 1, raw.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
