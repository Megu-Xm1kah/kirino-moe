package ai.antigem.theme

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeFontHelpersTest {
    @Test
    fun extensionForTagRecognizesCollectionsOpenTypeAndTrueType() {
        assertEquals("ttc", ThemeFontFiles.extensionForTag(ThemeFontFiles.TAG_TTC))
        assertEquals("otf", ThemeFontFiles.extensionForTag(ThemeFontFiles.TAG_OTTO))
        assertEquals("ttf", ThemeFontFiles.extensionForTag(ThemeFontFiles.TAG_TRUETYPE))
        assertEquals("ttf", ThemeFontFiles.extensionForTag(ThemeFontFiles.TAG_TRUE))
        assertEquals("ttf", ThemeFontFiles.extensionForTag(null))
    }

    @Test
    fun legacyTtfWithTtcHeaderIsStillAValidFontFile() {
        val dir = Files.createTempDirectory("theme-font-legacy-ttc").toFile()
        try {
            val legacy = File(dir, "family.ttf")
            legacy.writeBytes(byteArrayOf(0x74, 0x74, 0x63, 0x66, 0, 0, 0, 0))
            assertTrue(ThemeFonts.isValidFontFile(legacy))
            assertEquals("family", ThemeFontFiles.idFromFileName(legacy.name))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun idIsTakenAcrossAllSupportedExtensions() {
        val dir = Files.createTempDirectory("theme-font-extensions").toFile()
        try {
            ThemeFontFiles.EXTENSIONS.forEach { extension ->
                val id = "font_$extension"
                assertFalse(id, ThemeFontFiles.isIdTaken(dir, id))
                File(dir, "$id.$extension").writeBytes(byteArrayOf(1))
                assertTrue(id, ThemeFontFiles.isIdTaken(dir, id))
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun idFromFileNameRecognizesTtcAndRejectsUnsafeNames() {
        assertEquals("my_font", ThemeFontFiles.idFromFileName("my_font.ttc"))
        assertEquals("My-Font_2", ThemeFontFiles.idFromFileName("My-Font_2.otf"))
        assertNull(ThemeFontFiles.idFromFileName("../secret.ttc"))
        assertNull(ThemeFontFiles.idFromFileName("font.txt"))
    }

    @Test
    fun requestedWeightIsClampedToTheVariableAxisRange() {
        assertEquals(100, normalizeFontWeight(1))
        assertEquals(100, normalizeFontWeight(100))
        assertEquals(650, normalizeFontWeight(650))
        assertEquals(900, normalizeFontWeight(900))
        assertEquals(900, normalizeFontWeight(1000))
        assertNull(normalizeFontWeight(null))
    }

    @Test
    fun variationsAreGuardedToApi26AndUp() {
        assertFalse(supportsFontVariations(25))
        assertTrue(supportsFontVariations(26))
        assertTrue(supportsFontVariations(37))
    }

    @Test
    fun savedThemesAndDraftValuesProtectReferencedFonts() {
        val themed = AppTheme(
            id = "custom_fonts",
            name = "Fonts",
            dark = false,
            appearance = ThemeAppearance(uiFont = "font:ui_font", monoFont = "font:code_font")
        )
        val themes = listOf(themed)

        assertTrue(isLocalFontProtected("ui_font", themes, emptySet()))
        assertTrue(isLocalFontProtected("code_font", themes, emptySet()))
        assertTrue(isLocalFontProtected("draft_font", themes, setOf("font:draft_font")))
        assertTrue(isLocalFontProtected("draft_font", themes, setOf("draft_font")))
        assertFalse(isLocalFontProtected("unused_font", themes, setOf("font:other_font")))
    }

    @Test
    fun chatFontOnlySavedThemeBlocksDeletion() {
        val chatOnly = AppTheme(
            id = "custom_chat_font",
            name = "Chat font",
            dark = false,
            appearance = ThemeAppearance(chatFont = "font:chat_font")
        )

        assertTrue(isLocalFontProtected("chat_font", listOf(chatOnly), emptySet()))
        assertFalse(isLocalFontProtected("other_font", listOf(chatOnly), emptySet()))
    }
}
