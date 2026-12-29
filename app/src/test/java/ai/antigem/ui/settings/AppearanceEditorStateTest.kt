package ai.antigem.ui.settings

import ai.antigem.theme.SurfaceStyle
import ai.antigem.theme.ThemeAppearance
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for the appearance editor's pure state: draft mapping, font preservation and undo history. */
class AppearanceEditorStateTest {
    @Test fun mixedDraftHistoryRestoresBothFields() {
        val start = StudioDraftSnapshot(ThemeAppearance(), mapOf("primary" to 1L))
        val palette = start.copy(colors = mapOf("primary" to 2L))
        val styled = palette.copy(appearance = ThemeAppearance(density = "compact"))
        val history = AppearanceUndoHistory(start.appearance, initialColors = start.colors)
        assertEquals(palette, history.recordDraft(start, palette))
        history.recordDraft(palette, styled)
        assertEquals(palette, history.undoDraft())
        assertEquals(start, history.undoDraft())
        assertEquals(start.colors, history.currentColors)
        assertEquals(palette, history.redoDraft())
        assertEquals(styled, history.redoDraft())
        assertEquals(styled.appearance, history.current)
        assertEquals(styled.colors, history.currentColors)
    }

    @Test fun paletteDragIsOneUndoStep() {
        val start = StudioDraftSnapshot(ThemeAppearance())
        val first = start.copy(colors = mapOf("primary" to 1L))
        val last = start.copy(colors = mapOf("primary" to 2L))
        val history = AppearanceUndoHistory(start.appearance)
        history.recordDraft(start, first, "palette")
        history.recordDraft(first, last, "palette")
        assertEquals(1, history.undoCount)
        assertEquals(start, history.undoDraft())
        assertEquals(last, history.redoDraft())
    }

    @Test
    fun surfaceStyleAndWithSurfaceStyle_roundTripAndKeepOtherFields() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(fade = 0.4f),
            sidebar = SurfaceStyle(zoom = 2f),
            uiFont = "serif",
            monoFont = "monospace",
            density = "cozy",
            bubbleStyle = "glass"
        )
        assertEquals(0.4f, appearance.surfaceStyle(AppearanceSurface.CHAT).fade!!, 0.0001f)
        assertEquals(2f, appearance.surfaceStyle(AppearanceSurface.SIDEBAR).zoom!!, 0.0001f)
        assertTrue(appearance.surfaceStyle(AppearanceSurface.TERMINAL).isEmpty())

        val changed = appearance.withSurfaceStyle(
            AppearanceSurface.CHAT,
            SurfaceStyle(fade = 0.7f, brightness = 1.2f)
        )
        assertEquals(0.4f, appearance.chat!!.fade!!, 0.0001f)
        assertEquals(0.7f, changed.chat!!.fade!!, 0.0001f)
        assertEquals(1.2f, changed.chat!!.brightness!!, 0.0001f)
        assertEquals(appearance.sidebar, changed.sidebar)
        assertEquals(appearance.uiFont, changed.uiFont)
        assertEquals(appearance.monoFont, changed.monoFont)
        assertEquals(appearance.density, changed.density)
        assertEquals(appearance.bubbleStyle, changed.bubbleStyle)

        val cleared = changed.withSurfaceStyle(AppearanceSurface.CHAT, SurfaceStyle())
        assertNull(cleared.chat)
        assertEquals(changed.sidebar, cleared.sidebar)
    }

    @Test
    fun withoutAppearanceOverrides_preservesSharedFontDraft() {
        val appearance = ThemeAppearance(
            chat = SurfaceStyle(fade = 0.5f),
            sidebar = SurfaceStyle(ambient = "stars"),
            terminal = SurfaceStyle(dim = 0.2f),
            uiFont = "font:my_ui",
            monoFont = "font:my_code",
            density = "compact",
            bubbleStyle = "outlined"
        )
        val reset = appearance.withoutAppearanceOverrides()
        assertNull(reset.chat)
        assertNull(reset.sidebar)
        assertNull(reset.terminal)
        assertNull(reset.density)
        assertNull(reset.bubbleStyle)
        assertEquals("font:my_ui", reset.uiFont)
        assertEquals("font:my_code", reset.monoFont)
    }

    @Test
    fun history_undoRedoAndNewEditClearsRedo() {
        val a = ThemeAppearance()
        val b = a.copy(density = "compact")
        val c = b.copy(bubbleStyle = "glass")
        val history = AppearanceUndoHistory(a)

        assertFalse(history.canUndo)
        assertFalse(history.canRedo)
        assertEquals(b, history.record(a, b))
        assertEquals(c, history.record(b, c))
        assertEquals(c, history.current)
        assertTrue(history.canUndo)
        assertFalse(history.canRedo)

        assertEquals(b, history.undo())
        assertEquals(b, history.current)
        assertTrue(history.canRedo)

        val d = b.copy(chat = SurfaceStyle(fade = 0.3f))
        assertEquals(d, history.record(b, d))
        assertFalse(history.canRedo)
        assertEquals(a, history.undo()?.let { history.undo() })
    }

    @Test
    fun history_coalescesSliderFramesUntilCoalescingEnds() {
        val a = ThemeAppearance()
        val b = a.copy(chat = SurfaceStyle(fade = 0.2f))
        val c = a.copy(chat = SurfaceStyle(fade = 0.4f))
        val d = a.copy(chat = SurfaceStyle(fade = 0.6f))
        val history = AppearanceUndoHistory(a)
        val key = "slider:CHAT:fade"
        assertEquals(b, history.record(a, b, key))
        assertEquals(c, history.record(b, c, key))
        assertEquals(d, history.record(c, d, key))
        assertEquals(1, history.undoCount)

        assertEquals(a, history.undo())
        assertEquals(d, history.redo())

        history.endCoalescing()
        val e = a.copy(chat = SurfaceStyle(fade = 0.8f))
        assertEquals(e, history.record(d, e, key))
        assertEquals(2, history.undoCount)
    }

    @Test
    fun history_isBoundedToMaxUndoSteps() {
        val history = AppearanceUndoHistory(ThemeAppearance(), maxUndoSteps = 3)
        var current = ThemeAppearance()
        repeat(6) { i ->
            val next = current.copy(density = listOf("compact", "normal", "cozy")[i % 3] + i)
            history.record(current, next)
            current = next
        }
        assertEquals(3, history.undoCount)
        assertEquals(0, history.redoCount)
        repeat(3) { assertTrue(history.undo() != null) }
        assertFalse(history.canUndo)
    }

    @Test
    fun history_noOpEditDoesNotCreateAnUndoStep() {
        val a = ThemeAppearance(density = "compact")
        val history = AppearanceUndoHistory(a)
        assertEquals(a, history.record(a, a))
        assertEquals(0, history.undoCount)
        assertFalse(history.canUndo)
    }

    @Test
    fun history_distinctConfirmedPaletteEditsUndoSeparately() {
        val base = StudioDraftSnapshot(ThemeAppearance(), mapOf("primary" to 0xFF112233L))
        val firstEdit = base.copy(colors = base.colors + ("primary" to 0xFF445566L))
        val secondEdit = firstEdit.copy(colors = firstEdit.colors + ("secondary" to 0xFF778899L))
        val history = AppearanceUndoHistory(base.appearance, initialColors = base.colors)
        history.recordDraft(base, firstEdit, null)
        history.recordDraft(firstEdit, secondEdit, null)
        assertEquals(2, history.undoCount)
        assertEquals(firstEdit, history.undoDraft())
        assertEquals(base, history.undoDraft())
        assertFalse(history.canUndo)
    }

    @Test
    fun editorSourcesKeepFullScreenDialogSearchTagsCropGesturesAndLocalizedKeys() {
        val editor = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceEditor.kt").readText()
        val studioPreview = sourceFile("app/src/main/java/ai/antigem/ui/studio/StudioLivePreview.kt").readText()
        val settings = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeAppearanceSettings.kt").readText()
        val numeric = sourceFile("app/src/main/java/ai/antigem/ui/settings/AppearanceNumeric.kt").readText()
        val gallery = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGallery.kt").readText()
        assertTrue(editor.contains("usePlatformDefaultWidth = false"))
        assertTrue(editor.contains("decorFitsSystemWindows = false"))
        assertTrue(editor.contains("StudioLivePreview("))
        assertTrue(studioPreview.contains("ThemeDraftPreview("))
        assertTrue(editor.contains("wallpaperCropGestures("))
        assertTrue(editor.contains("SettingsSection.THEMES"))
        assertTrue(editor.contains("AppearanceUndoHistory("))
        assertTrue(editor.contains("canSave = localDirty || galleryDirty"))
        assertTrue(editor.contains("if (canSave) confirmDiscard = true else onDismiss()"))
        assertTrue(editor.contains("WallpaperEffects.from(style, ChatWallpaper.soften)"))
        assertTrue(editor.contains("!framing.customized && !effects.customized"))
        assertTrue(editor.contains(".imageOf(picture)"))
        assertTrue(settings.contains("fun AppearanceSlider("))
        assertTrue(settings.contains("AppearanceEditorDialog("))
        assertTrue(settings.contains("galleryDirty = dirty"))
        assertTrue(settings.contains("CircleShape"))
        assertTrue(settings.contains("SliderDefaults.Track("))
        assertTrue(settings.contains("height(48.dp)"))
        assertTrue(settings.contains("AppearanceNumericEntryDialog("))
        assertTrue(numeric.contains("AppearanceNumericEntryDialog("))
        assertTrue(gallery.contains("saveDraft(bounded)"))

        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        val expected = mapOf(
            "settings.chatWallpaper.gallery" to "Gallery",
            "settings.chatWallpaper.files" to "Files",
            "settings.chatWallpaper.chooseSource" to "Choose a picture",
            "settings.themeAppearance.wallpaperBlur" to "Wallpaper blur",
            "settings.themeAppearance.brightness" to "Brightness",
            "settings.themeAppearance.saturation" to "Saturation",
            "settings.themeAppearance.dim" to "Dim",
            "settings.themeAppearance.openEditor" to "Customize",
            "settings.themeAppearance.compareOriginal" to "Compare original",
            "settings.themeAppearance.numericRange" to "Range: {min} to {max}",
            "settings.themeAppearance.numericInvalid" to "Enter a number.",
            "settings.themeAppearance.numericOutOfRange" to "Enter a value from {min} to {max}."
        )
        expected.forEach { (key, value) ->
            assertTrue("missing localization $key=$value", strings.contains("\"$key\": \"$value\""))
        }
        val referenced = Regex("""L\.settings\.themeAppearance\.([A-Za-z0-9_]+)""")
            .findAll(editor + settings + numeric)
            .map { it.groupValues[1] }
            .toSet()
        referenced.forEach { name ->
            assertTrue(
                "missing en.json entry for settings.themeAppearance.$name",
                strings.contains("\"settings.themeAppearance.$name\"")
            )
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
