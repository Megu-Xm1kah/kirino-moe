package ai.antigem.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-safe tests for the wallpaper adjustment fields of [SurfaceStyle] and the matching MCP/i18n surface.
 * JSON serialization uses Android's org.json (stubbed on the local JVM), so JSON round-trips are left to an
 * instrumented run; bounding/clearing/defaults are pure Kotlin and covered here.
 */
class ThemeAppearanceWallpaperTest {
    private val defaults = SurfaceStyle()

    @Test
    fun wallpaperAdjustments_defaultToInheritAndKeepStyleEmpty() {
        assertNull(defaults.wallpaperBlurDp)
        assertNull(defaults.brightness)
        assertNull(defaults.saturation)
        assertNull(defaults.dim)
        assertTrue(defaults.isEmpty())
    }

    @Test
    fun eachWallpaperAdjustmentMakesStyleNonEmpty() {
        assertFalse(defaults.copy(wallpaperBlurDp = 8f).isEmpty())
        assertFalse(defaults.copy(brightness = 1.2f).isEmpty())
        assertFalse(defaults.copy(saturation = 0.5f).isEmpty())
        assertFalse(defaults.copy(dim = 0.25f).isEmpty())
    }

    @Test
    fun boundedClampsWallpaperAdjustmentsToTheirDocumentedRanges() {
        val low = SurfaceStyle(wallpaperBlurDp = -4f, brightness = -1f, saturation = -1f, dim = -1f).bounded()
        assertEquals(0f, low.wallpaperBlurDp)
        assertEquals(0f, low.brightness)
        assertEquals(0f, low.saturation)
        assertEquals(0f, low.dim)

        val high = SurfaceStyle(wallpaperBlurDp = 40f, brightness = 3f, saturation = 3f, dim = 2f).bounded()
        assertEquals(32f, high.wallpaperBlurDp)
        assertEquals(2f, high.brightness)
        assertEquals(2f, high.saturation)
        assertEquals(1f, high.dim)
    }

    @Test
    fun boundedAcceptsAllInRangeValuesAndDropsNonFiniteAdjustments() {
        val valid = SurfaceStyle(wallpaperBlurDp = 12.5f, brightness = 1.5f, saturation = 1.25f, dim = 0.75f).bounded()
        assertEquals(12.5f, valid.wallpaperBlurDp)
        assertEquals(1.5f, valid.brightness)
        assertEquals(1.25f, valid.saturation)
        assertEquals(0.75f, valid.dim)

        val invalid = SurfaceStyle(
            wallpaperBlurDp = Float.NaN,
            brightness = Float.POSITIVE_INFINITY,
            saturation = Float.NEGATIVE_INFINITY,
            dim = Float.NaN
        ).bounded()
        assertNull(invalid.wallpaperBlurDp)
        assertNull(invalid.brightness)
        assertNull(invalid.saturation)
        assertNull(invalid.dim)
        assertTrue(invalid.isEmpty())
    }

    @Test
    fun boundedKeepsExistingWallpaperFramingFieldsUntouched() {
        val style = SurfaceStyle(
            wallpaper = SurfaceStyle.WALLPAPER_NONE,
            fade = 0.3f,
            zoom = 2f,
            vignette = 0.4f,
            wallpaperBlurDp = 6f,
            brightness = 0.8f,
            saturation = 1.4f,
            dim = 0.2f
        ).bounded()
        assertEquals(SurfaceStyle.WALLPAPER_NONE, style.wallpaper)
        assertEquals(0.3f, style.fade)
        assertEquals(2f, style.zoom)
        assertEquals(0.4f, style.vignette)
        assertEquals(6f, style.wallpaperBlurDp)
        assertEquals(0.8f, style.brightness)
        assertEquals(1.4f, style.saturation)
        assertEquals(0.2f, style.dim)
    }

    @Test
    fun mcpSchemaAndInstructionsAdvertiseWallpaperAdjustments() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/ThemeMcp.kt").readText()
        val instructions = ThemeMcp.INSTRUCTIONS
        listOf(
            "wallpaperBlurDp 0 to 32",
            "brightness 0 to 2",
            "saturation 0 to 2",
            "dim 0 to 1"
        ).forEach { text -> assertTrue("missing from instructions: $text", instructions.contains(text)) }

        listOf(
            "put(\"wallpaperBlurDp\"",
            "put(\"brightness\"",
            "put(\"saturation\"",
            "put(\"dim\"",
            "\"wallpaperblurdp\", \"wallpaper_blur_dp\" ->",
            "\"brightness\" ->",
            "\"saturation\" ->",
            "\"dim\" ->"
        ).forEach { text -> assertTrue("missing from ThemeMcp.kt: $text", source.contains(text)) }
    }

    @Test
    fun appearanceAndWallpaperStringsExistWithRequestedLabels() {
        val source = sourceFile("app/src/main/assets/i18n/en.json").readText()
        val expected = mapOf(
            "settings.chatWallpaper.gallery" to "Gallery",
            "settings.chatWallpaper.files" to "Files",
            "settings.chatWallpaper.chooseSource" to "Choose a picture",
            "settings.themeAppearance.wallpaperBlur" to "Wallpaper blur",
            "settings.themeAppearance.brightness" to "Brightness",
            "settings.themeAppearance.saturation" to "Saturation",
            "settings.themeAppearance.dim" to "Dim"
        )
        expected.forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, source.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
