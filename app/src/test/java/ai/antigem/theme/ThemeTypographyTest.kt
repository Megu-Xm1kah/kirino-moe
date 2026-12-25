package ai.antigem.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for FontTuning, role mapping, typography draft helpers and MCP/JSON wiring. */
class ThemeTypographyTest {
    @Test
    fun fontTuningDefaultsAreNullAndAnyExplicitValueCounts() {
        val empty = FontTuning()
        assertNull(empty.weight)
        assertNull(empty.italic)
        assertNull(empty.scale)
        assertNull(empty.letterSpacingSp)
        assertNull(empty.lineHeightScale)
        assertTrue(empty.isEmpty())

        assertFalse(FontTuning(weight = 700).isEmpty())
        assertFalse(FontTuning(italic = false).isEmpty())
        assertFalse(FontTuning(scale = 1f).isEmpty())
        assertFalse(FontTuning(letterSpacingSp = 0f).isEmpty())
        assertFalse(FontTuning(lineHeightScale = 1f).isEmpty())
    }

    @Test
    fun boundedClampsTuningRangesAndKeepsExplicitFalseAndZero() {
        val low = FontTuning(
            weight = 10,
            italic = false,
            scale = 0.1f,
            letterSpacingSp = -5f,
            lineHeightScale = 0.1f
        ).bounded()
        assertEquals(100, low.weight)
        assertEquals(false, low.italic)
        assertEquals(0.8f, low.scale!!, 0.0001f)
        assertEquals(-1f, low.letterSpacingSp!!, 0.0001f)
        assertEquals(0.9f, low.lineHeightScale!!, 0.0001f)

        val high = FontTuning(
            weight = 1200,
            italic = true,
            scale = 3f,
            letterSpacingSp = 9f,
            lineHeightScale = 5f
        ).bounded()
        assertEquals(900, high.weight)
        assertEquals(true, high.italic)
        assertEquals(1.5f, high.scale!!, 0.0001f)
        assertEquals(3f, high.letterSpacingSp!!, 0.0001f)
        assertEquals(2f, high.lineHeightScale!!, 0.0001f)

        val zeroSpacing = FontTuning(letterSpacingSp = 0f).bounded()
        assertEquals(0f, zeroSpacing.letterSpacingSp!!, 0.0001f)
        assertFalse(zeroSpacing.isEmpty())

        val nonFinite = FontTuning(
            weight = null,
            scale = Float.NaN,
            letterSpacingSp = Float.POSITIVE_INFINITY,
            lineHeightScale = Float.NaN
        ).bounded()
        assertNull(nonFinite.scale)
        assertNull(nonFinite.letterSpacingSp)
        assertNull(nonFinite.lineHeightScale)
        assertTrue(nonFinite.isEmpty())
    }

    @Test
    fun roleKeysAreAllowlistedAndCaseInsensitive() {
        assertEquals(listOf("ui", "chat", "code"), ThemeTypography.ROLES)
        assertEquals("ui", ThemeTypography.normalizeRoleKey(" UI "))
        assertEquals("chat", ThemeTypography.normalizeRoleKey("Chat"))
        assertEquals("code", ThemeTypography.normalizeRoleKey("CODE"))
        assertNull(ThemeTypography.normalizeRoleKey("terminal"))
        assertNull(ThemeTypography.normalizeRoleKey(""))
        assertNull(ThemeTypography.normalizeRoleKey(null))
    }

    @Test
    fun normalizeDropsUnknownAndEmptyEntriesButKeepsFalseAndZero() {
        val normalized = ThemeTypography.normalize(
            mapOf(
                "UI" to FontTuning(weight = 700, italic = false, letterSpacingSp = 0f),
                "chat" to FontTuning(scale = 2f),
                "code" to FontTuning(),
                "unknown" to FontTuning(weight = 500)
            )
        )
        assertEquals(setOf("ui", "chat"), normalized.keys)
        assertEquals(700, normalized.getValue("ui").weight)
        assertEquals(false, normalized.getValue("ui").italic)
        assertEquals(0f, normalized.getValue("ui").letterSpacingSp!!, 0.0001f)
        assertEquals(1.5f, normalized.getValue("chat").scale!!, 0.0001f)
    }

    @Test
    fun appearanceDefaultsAndRoleAccessorsMapUiChatCode() {
        val defaults = ThemeAppearance()
        assertNull(defaults.chatFont)
        assertTrue(defaults.typography.isEmpty())
        assertTrue(defaults.isEmpty())

        val appearance = ThemeAppearance(
            uiFont = "serif",
            chatFont = "sans",
            monoFont = "monospace",
            typography = mapOf("chat" to FontTuning(weight = 700, italic = false, scale = 1.2f))
        )
        assertEquals("serif", appearance.fontForRole("ui"))
        assertEquals("sans", appearance.fontForRole("CHAT"))
        assertEquals("monospace", appearance.fontForRole("code"))
        assertNull(appearance.fontForRole("unknown"))
        assertEquals(700, appearance.tuningForRole("chat").weight)
        assertEquals(false, appearance.tuningForRole("chat").italic)
        assertEquals(FontTuning(), appearance.tuningForRole("ui"))

        val updatedFont = appearance.withFontForRole("ui", "font:my_font")
        assertEquals("font:my_font", updatedFont.uiFont)
        assertEquals("sans", updatedFont.chatFont)
        assertEquals("monospace", updatedFont.monoFont)
        assertEquals(appearance.typography, updatedFont.typography)

        val updatedTuning = appearance.withFontTuning("code", FontTuning(letterSpacingSp = 0f))
        assertEquals(0f, updatedTuning.tuningForRole("code").letterSpacingSp!!, 0.0001f)
        assertEquals(appearance.typography["chat"], updatedTuning.typography["chat"])
        val clearedTuning = updatedTuning.withFontTuning("chat", null)
        assertFalse(clearedTuning.typography.containsKey("chat"))
        assertEquals(updatedTuning.tuningForRole("code"), clearedTuning.tuningForRole("code"))

        assertEquals(setOf("serif", "sans", "monospace"), appearance.draftFontValues())
    }

    @Test
    fun boundedNormalizesChatFontAndTypographyWithoutDroppingExplicitValues() {
        val appearance = ThemeAppearance(
            chatFont = "FONT:My_Chat",
            typography = mapOf(
                "UI" to FontTuning(weight = 50, italic = false, scale = 3f, letterSpacingSp = -3f, lineHeightScale = 5f),
                "code" to FontTuning(letterSpacingSp = 0f),
                "bogus" to FontTuning(weight = 700)
            )
        ).bounded()
        assertEquals("font:My_Chat", appearance.chatFont)
        assertEquals(setOf("ui", "code"), appearance.typography.keys)
        val ui = appearance.typography.getValue("ui")
        assertEquals(100, ui.weight)
        assertEquals(false, ui.italic)
        assertEquals(1.5f, ui.scale!!, 0.0001f)
        assertEquals(-1f, ui.letterSpacingSp!!, 0.0001f)
        assertEquals(2f, ui.lineHeightScale!!, 0.0001f)
        assertEquals(0f, appearance.typography.getValue("code").letterSpacingSp!!, 0.0001f)
    }

    @Test
    fun appearanceJsonAndMcpDeclareChatFontAndTypographyWithPatchClearAndRejectUnknown() {
        val appearanceSource = sourceFile("app/src/main/java/ai/antigem/theme/ThemeAppearance.kt").readText()
        val mcp = sourceFile("app/src/main/java/ai/antigem/theme/ThemeMcp.kt").readText()

        listOf(
            "val chatFont: String? = null",
            "val typography: Map<String, FontTuning> = emptyMap()",
            "const val KEY_CHAT_FONT = \"chatFont\"",
            "const val KEY_TYPOGRAPHY = \"typography\"",
            "chatFont?.let { put(KEY_CHAT_FONT, it) }",
            "typography = ThemeTypography.normalize(typography)",
            "typography = ThemeTypography.fromJson(o.optJSONObject(KEY_TYPOGRAPHY))"
        ).forEach { text -> assertTrue("missing from ThemeAppearance.kt: $text", appearanceSource.contains(text)) }

        listOf(
            "put(\"chatFont\"",
            "put(\"typography\"",
            "ThemeTypography.ROLES.forEach { role ->",
            "put(\"weight\", prop(\"integer\"",
            "put(\"italic\", prop(\"boolean\"",
            "put(\"scale\", prop(\"number\"",
            "put(\"letterSpacingSp\", prop(\"number\"",
            "put(\"lineHeightScale\", prop(\"number\"",
            "\"chatfont\", \"chat_font\" ->",
            "\"typography\" -> typography = typographyAfter(raw, o, typography, problems)",
            "private fun typographyAfter(",
            "private fun tuningAfter(",
            "unknown typography role \\\"\$raw\\\"",
            "unknown typography field \\\"\$raw\\\"",
            "tuning = tuning.copy(italic = value)",
            "tuning = tuning.copy(italic = null)"
        ).forEach { text -> assertTrue("missing from ThemeMcp.kt: $text", mcp.contains(text)) }

        listOf(
            "appearance.typography",
            "weight (100 to 900)",
            "scale (0.8 to 1.5)",
            "letterSpacingSp (-1 to 3)",
            "lineHeightScale (0.9 to 2)",
            "Explicit false, 0 and other set values are kept",
            "unknown roles or fields are rejected"
        ).forEach { text -> assertTrue("missing from instructions: $text", ThemeMcp.INSTRUCTIONS.contains(text)) }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
