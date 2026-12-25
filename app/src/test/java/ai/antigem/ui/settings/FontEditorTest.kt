package ai.antigem.ui.settings

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe source/contract checks for the typography editor and its launcher. */
class FontEditorTest {
    @Test
    fun fontEditorUsesLocalDraftExplicitSaveRolesSampleAndW3FontApis() {
        val editor = sourceFile("app/src/main/java/ai/antigem/ui/settings/FontEditor.kt").readText()
        listOf(
            "internal fun FontEditorDialog(",
            "var draft by remember(initial) { mutableStateOf(initial) }",
            "val localDirty = draft != initial",
            "val canSave = localDirty || galleryDirty",
            "onSave(draft.bounded())",
            "usePlatformDefaultWidth = false",
            "decorFitsSystemWindows = false",
            "statusBarsPadding()",
            "navigationBarsPadding()",
            "imePadding()",
            "ThemeTypography.ROLE_UI",
            "ThemeTypography.ROLE_CHAT",
            "ThemeTypography.ROLE_CODE",
            "ThemeFonts.rememberThemeFont(",
            "value = selectedFont",
            "weight = tuning.weight",
            "italic = tuning.italic",
            "L.settings.themeFonts.sampleText",
            "L.settings.themeFonts.weight",
            "L.settings.themeFonts.weightBold",
            "L.settings.themeFonts.italicOff",
            "L.settings.themeFonts.italicOn",
            "L.settings.themeFonts.scale",
            "L.settings.themeFonts.letterSpacing",
            "L.settings.themeFonts.lineHeight",
            "fontPicker.launch(arrayOf(\"*/*\"))",
            "ThemeFonts.deleteUnused(context, id, protectedValues)",
            "val protectedValues = draft.draftFontValues()",
            "localFontsVersion++",
            "if (id in usedLocalFontIds)",
            "TextButton(onClick = { deleteCandidate = id })",
            "L.settings.themeFonts.deleteFontTitle",
            "draft.withFontForRole(role, null).withFontTuning(role, null)",
            "draft.copy(uiFont = null, chatFont = null, monoFont = null, typography = emptyMap()).bounded()"
        ).forEach { text -> assertTrue("missing from FontEditor.kt: $text", editor.contains(text)) }
    }

    @Test
    fun fontLauncherIsCompactAndGalleryTracksAllFontDraftFields() {
        val settings = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeFontSettings.kt").readText()
        val gallery = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGallery.kt").readText()
        assertTrue(settings.contains("fun ThemeFontSettings("))
        assertTrue(settings.contains("FontEditorDialog("))
        assertTrue(settings.contains("galleryDirty = dirty"))
        assertTrue(settings.contains("open = true"))
        assertFalse(settings.contains("rememberLauncherForActivityResult"))
        assertTrue(gallery.contains("appearanceDraft.chatFont != savedAppearance.chatFont"))
        assertTrue(gallery.contains("appearanceDraft.typography != savedAppearance.typography"))
        assertTrue(gallery.contains("saveDraft(bounded)"))
    }

    @Test
    fun fontEditorAndTtcStringsAreLocalized() {
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.themeFonts.chatFont" to "Chat font",
            "settings.themeFonts.openEditor" to "Customize fonts",
            "settings.themeFonts.editorTitle" to "Font editor",
            "settings.themeFonts.roleUi" to "UI",
            "settings.themeFonts.roleChat" to "Chat",
            "settings.themeFonts.roleCode" to "Code",
            "settings.themeFonts.typefaceTitle" to "Typeface",
            "settings.themeFonts.tuningTitle" to "Tuning",
            "settings.themeFonts.weight" to "Weight",
            "settings.themeFonts.weightBold" to "Bold",
            "settings.themeFonts.italic" to "Italic",
            "settings.themeFonts.italicOff" to "Off",
            "settings.themeFonts.scale" to "Scale",
            "settings.themeFonts.letterSpacing" to "Letter spacing",
            "settings.themeFonts.lineHeight" to "Line height",
            "settings.themeFonts.sampleTitle" to "Sample",
            "settings.themeFonts.importFont" to "Import font (.ttf / .otf / .ttc)",
            "settings.themeFonts.importedFontsTitle" to "Imported fonts",
            "settings.themeFonts.deleteUnusedFont" to "Delete unused font",
            "settings.themeFonts.deleteFontTitle" to "Delete imported font?",
            "settings.themeFonts.clearRole" to "Clear this role",
            "settings.themeFonts.clearAll" to "Clear font overrides"
        ).forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
