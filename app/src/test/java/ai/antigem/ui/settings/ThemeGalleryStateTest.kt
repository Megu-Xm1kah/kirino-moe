package ai.antigem.ui.settings

import ai.antigem.theme.AppTheme
import ai.antigem.theme.FontTuning
import ai.antigem.theme.ThemeAppearance
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM-safe tests for gallery favorites, safe id allocation, rename and duplicate models. */
class ThemeGalleryStateTest {
    private fun theme(id: String, name: String, dark: Boolean = false) =
        AppTheme(id = id, name = name, dark = dark)

    @Test
    fun favoritesToggleByStableIdAndKeepIdsWhenNamesChange() {
        val a = theme("builtin_a", "Alpha")
        val b = theme("custom_b", "Beta")
        var favorites = toggleFavorite(emptySet(), a.id)
        assertEquals(setOf("builtin_a"), favorites)
        favorites = toggleFavorite(favorites, b.id)
        assertEquals(setOf("builtin_a", "custom_b"), favorites)
        favorites = toggleFavorite(favorites, a.id)
        assertEquals(setOf("custom_b"), favorites)
        assertEquals(favorites, toggleFavorite(favorites, "   "))
        // Renaming does not change a theme's favorite status.
        val renamed = renameCustomTheme(theme("custom_b", "Beta"), "Renamed")!!
        assertTrue(renamed.id in favorites)
    }

    @Test
    fun favoritesFirstPartitionsEachGridAndPreservesRelativeOrder() {
        val one = theme("one", "One")
        val two = theme("two", "Two")
        val three = theme("three", "Three")
        val four = theme("four", "Four")
        val themes = listOf(one, two, three, four)
        val ordered = favoritesFirst(themes, setOf("three", "one", "missing"))
        assertEquals(listOf("one", "three", "two", "four"), ordered.map { it.id })
        assertEquals(themes, favoritesFirst(themes, emptySet()))
        assertEquals(listOf("four", "three", "two", "one"), favoritesFirst(themes, setOf("four", "three", "two", "one")).map { it.id })
    }

    @Test
    fun uniqueIdAllocationAvoidsEveryExistingTheme() {
        assertEquals("custom_neon_night", allocateUniqueThemeId("Neon Night", emptySet()))
        assertEquals("custom_neon_night", allocateUniqueThemeId("Neon Night", setOf("other")))
        assertEquals("custom_neon_night_2", allocateUniqueThemeId("Neon Night", setOf("custom_neon_night")))
        assertEquals("custom_neon_night_4", allocateUniqueThemeId("Neon Night", setOf("custom_neon_night", "custom_neon_night_2", "custom_neon_night_3")))
        assertEquals("custom_theme", allocateUniqueThemeId("   ", emptySet()))
        assertEquals("custom_theme_2", allocateUniqueThemeId("   ", setOf("custom_theme")))
        // Allocating twice against the updated set never returns the same id.
        val existing = mutableSetOf("custom_neon_night")
        val first = allocateUniqueThemeId("Neon Night", existing)
        existing += first
        val second = allocateUniqueThemeId("Neon Night", existing)
        assertNotEquals(first, second)
    }

    @Test
    fun renameCustomThemeKeepsIdAndEveryOtherField() {
        val appearance = ThemeAppearance(uiFont = "serif", chatFont = "sans", monoFont = "monospace")
        val original = AppTheme(
            id = "custom_neon",
            name = "Neon",
            dark = true,
            about = "about",
            base = "starry_night",
            colors = mapOf("primary" to 0xFF00FFFF),
            wallpaper = AppTheme.WALLPAPER_ART + "starry_night",
            wallpaperFade = 0.4f,
            appearance = appearance
        )
        val renamed = renameCustomTheme(original, "  Neon 2  ")!!
        assertEquals("custom_neon", renamed.id)
        assertEquals("Neon 2", renamed.name)
        assertEquals(original.dark, renamed.dark)
        assertEquals(original.about, renamed.about)
        assertEquals(original.base, renamed.base)
        assertEquals(original.colors, renamed.colors)
        assertEquals(original.wallpaper, renamed.wallpaper)
        assertEquals(original.wallpaperFade, renamed.wallpaperFade)
        assertEquals(original.appearance, renamed.appearance)
        assertEquals(40, renameCustomTheme(original, "x".repeat(80))!!.name.length)

        assertNull(renameCustomTheme(original, "   "))
        assertNull(renameCustomTheme(original.copy(builtIn = true), "Neon 2"))
    }

    @Test
    fun duplicateThemeModelRetainsFontsAppearanceBuiltInArtAndPrivateImage() {
        val appearance = ThemeAppearance(
            uiFont = "font:my_ui",
            chatFont = "serif",
            monoFont = "font:my_code",
            typography = mapOf("chat" to FontTuning(weight = 700, italic = false, scale = 1.1f))
        )
        val builtIn = AppTheme(
            id = "starry_night",
            name = "Starry Night",
            dark = true,
            builtIn = true,
            colors = mapOf("background" to 0xFF000011),
            wallpaperFade = 0.35f,
            appearance = appearance
        )
        val builtInCopy = duplicateThemeModel(
            source = builtIn,
            newId = "custom_copy_1",
            newName = "Copy of Starry Night",
            resolvedColors = mapOf("background" to 0xFF000011, "primary" to 0xFFFF4FD8)
        )
        assertEquals("custom_copy_1", builtInCopy.id)
        assertEquals("Copy of Starry Night", builtInCopy.name)
        assertFalse(builtInCopy.builtIn)
        assertEquals("starry_night", builtInCopy.base)
        assertEquals(AppTheme.WALLPAPER_ART + "starry_night", builtInCopy.wallpaper)
        assertEquals(0.35f, builtInCopy.wallpaperFade)
        assertEquals(appearance, builtInCopy.appearance)
        assertEquals("font:my_ui", builtInCopy.appearance!!.uiFont)
        assertEquals("font:my_code", builtInCopy.appearance!!.monoFont)
        assertEquals("serif", builtInCopy.appearance!!.chatFont)
        assertEquals(700, builtInCopy.appearance!!.typography["chat"]!!.weight)
        assertEquals(false, builtInCopy.appearance!!.typography["chat"]!!.italic)
        assertEquals(mapOf("background" to 0xFF000011, "primary" to 0xFFFF4FD8), builtInCopy.colors)

        val privateImage = AppTheme(
            id = "custom_owned",
            name = "Owned",
            dark = false,
            colors = mapOf("background" to 0xFFFFFFFF),
            wallpaper = AppTheme.WALLPAPER_IMAGE,
            wallpaperFade = 0.6f,
            appearance = appearance
        )
        val imageCopy = duplicateThemeModel(
            source = privateImage,
            newId = "custom_owned_2",
            newName = "Copy of Owned",
            resolvedColors = mapOf("background" to 0xFFFFFFFF)
        )
        assertEquals(AppTheme.WALLPAPER_IMAGE, imageCopy.wallpaper)
        assertEquals("custom_owned", imageCopy.base)
        assertFalse(imageCopy.builtIn)
        assertEquals(appearance, imageCopy.appearance)

        val drawnOverride = privateImage.copy(wallpaper = AppTheme.WALLPAPER_ART + "nebula")
        assertEquals(
            AppTheme.WALLPAPER_ART + "nebula",
            duplicateThemeModel(drawnOverride, "custom_art", "Art", mapOf("background" to 0xFFFFFFFF)).wallpaper
        )
    }

    @Test
    fun reservedIdsAreUniqueAcrossConcurrentSameNameOperationsAndReleased() {
        val existing = setOf("builtin_a", "custom_other")
        val first = reserveUniqueThemeId("Neon Night", existing)
        val second = reserveUniqueThemeId("Neon Night", existing)
        assertNotEquals(first, second)
        assertTrue(first.startsWith("custom_neon_night_"))
        assertTrue(second.startsWith("custom_neon_night_"))
        assertFalse(first in existing)
        assertFalse(second in existing)
        assertTrue(isThemeIdReserved(first))
        assertTrue(isThemeIdReserved(second))
        releaseReservedThemeId(first)
        assertFalse(isThemeIdReserved(first))
        assertTrue(isThemeIdReserved(second))
        releaseReservedThemeId(second)
        assertFalse(isThemeIdReserved(second))
        // Allocation remains collision-resistant after earlier operations release their reservations.
        val third = reserveUniqueThemeId("Neon Night", existing)
        assertTrue(third != first && third != second)
        assertTrue(third.startsWith("custom_neon_night_"))
        assertFalse(third in existing)
        releaseReservedThemeId(third)
    }

    @Test
    fun companionSettingsEntryReplacesMascotAndProfileCardsWithLocalizedKeys() {
        val gallery = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGallery.kt").readText()
        assertTrue(gallery.contains("CompanionSettingsEntry(cardBg = cardBg)"))
        assertFalse(gallery.contains("MascotSettingsCard("))
        assertFalse(gallery.contains("CompanionProfileSettingsCard("))
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.companionSettings.hint" to "Mascot, profile and memory",
            "settings.companionSettings.open" to "Open Gemini Chan settings",
            "settings.chatWallpaper.appliesImmediately" to "Changes here apply immediately. Per-surface wallpaper, fade and materials are in Appearance.",
            "settings.chatWallpaper.noneSuppressesThemePictures" to "None hides theme pictures and any per-surface wallpaper override.",
            "settings.chatWallpaper.chatOverrideSupersedesDefaults" to "A Chat wallpaper override in Appearance supersedes these global defaults.",
            "settings.chatWallpaper.globalPictureDefaults" to "Global picture defaults",
            "settings.chatWallpaper.globalPictureDefaultsHint" to "Fade and soften for My picture",
            "settings.chatWallpaper.fade" to "Picture fade",
            "settings.chatWallpaper.fadeHint" to "How much the theme covers your picture. The readability floor still applies."
        ).forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }
    }

    @Test
    fun gallerySourcesWireFavoritesRenameDuplicateThumbnailsAndWarnings() {
        val gallery = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGallery.kt").readText()
        val state = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGalleryState.kt").readText()
        val thumbnail = sourceFile("app/src/main/java/ai/antigem/ui/settings/ThemeGalleryThumbnail.kt").readText()

        listOf(
            "ThemeGalleryFavorites.load(context)",
            "ThemeGalleryFavorites.save(context, next)",
            "favoritesFirst(all.filter { !it.dark }, favorites)",
            "favoritesFirst(all.filter { it.dark }, favorites)",
            "remember(activeTheme.id) { mutableStateOf(savedAppearance) }",
            "ThemeRenameDialog(",
            "renameCustomTheme(t, newName)",
            "ThemeManager.saveCustom(updated)",
            "duplicateThemeApp(t, L.settings.themeFonts.copyDefaultName(t.name))",
            "ThemeCardThumbnail(",
            "themeContrastWarnings(t)",
            "L.settings.themeGallery.deleteThemeTitle(t.name)",
            "ThemeManager.deleteCustom(t.id)",
            "onFavorite = ::toggleThemeFavorite",
            "onRename = { renameTarget = it }",
            "onDuplicate = ::duplicateTheme",
            "onDelete = { toDelete = it }"
        ).forEach { text -> assertTrue("missing from ThemeGallery.kt: $text", gallery.contains(text)) }
        assertFalse(gallery.contains("ThemeManager.select(copy"))
        assertFalse(gallery.contains("appearanceDraft by remember(activeTheme)"))

        listOf(
            "object ThemeGalleryFavorites",
            "const val PREFS_NAME = \"theme_gallery_favorites\"",
            "fun toggleFavorite(ids: Set<String>, id: String): Set<String>",
            "fun favoritesFirst(themes: List<AppTheme>, favoriteIds: Set<String>): List<AppTheme>",
            "fun allocateUniqueThemeId(name: String, existingIds: Set<String>): String",
            "fun renameCustomTheme(theme: AppTheme, rawName: String): AppTheme?",
            "fun duplicateThemeModel(",
            "ChatWallpaper.copyThemeImage(source.id, newId)",
            "ChatWallpaper.deleteThemeImage(newId)",
            "ThemeTokens.check(ThemeManager.resolvedColors(theme))",
            "fun reserveUniqueThemeId(name: String, existingIds: Set<String>): String",
            "fun releaseReservedThemeId(id: String)",
            "fun isThemeIdReserved(id: String): Boolean",
            "private val reservedDuplicateThemeIds = mutableSetOf<String>()",
            "synchronized(reservedDuplicateThemeIds)",
            "val newId = reserveUniqueThemeId(newName.ifBlank { source.name }, ThemeManager.all().map { it.id }.toSet())",
            "if (ThemeManager.all().any { it.id == newId }) {",
            "if (imageCopied && ThemeManager.all().none { it.id == newId }) {",
            "releaseReservedThemeId(newId)",
            "suspend fun duplicateThemeApp("
        ).forEach { text -> assertTrue("missing from ThemeGalleryState.kt: $text", state.contains(text)) }
        assertTrue(gallery.contains("CompanionSettingsEntry(cardBg = cardBg)"))
        assertFalse(gallery.contains("MascotSettingsCard("))
        assertFalse(gallery.contains("CompanionProfileSettingsCard("))

        listOf(
            "ChatWallpaper.themeThumbnail(theme, minSide = THEME_GALLERY_THUMBNAIL_MIN_SIDE)",
            "THEME_GALLERY_THUMBNAIL_MIN_SIDE = 160",
            "const val THEME_GALLERY_THUMBNAIL_MIN_SIDE"
        ).forEach { text -> assertTrue("missing from ThemeGalleryThumbnail.kt: $text", thumbnail.contains(text)) }
        assertFalse(thumbnail.contains("themeImageOf("))
    }

    @Test
    fun galleryStringsAreLocalized() {
        val strings = sourceFile("app/src/main/assets/i18n/en.json").readText()
        mapOf(
            "settings.themeGallery.addFavorite" to "Add to favorites",
            "settings.themeGallery.removeFavorite" to "Remove from favorites",
            "settings.themeGallery.duplicateTheme" to "Duplicate",
            "settings.themeGallery.renameTitle" to "Rename theme",
            "settings.themeGallery.renameLabel" to "Theme name",
            "settings.themeGallery.themeNameRequired" to "Enter a name for the theme",
            "settings.themeGallery.themeRenamed" to "Theme renamed",
            "settings.themeGallery.themeRenameFailed" to "Couldn't rename the theme",
            "settings.themeGallery.themeDuplicated" to "Theme duplicated",
            "settings.themeGallery.themeDuplicateFailed" to "Couldn't duplicate the theme",
            "settings.themeGallery.deleteThemeTitle" to "Delete “{name}”?",
            "settings.themeGallery.contrastWarningCount" to "Contrast warnings: {count}",
            "settings.themeGallery.contrastWarningsTitle" to "Contrast warnings",
            "settings.themeGallery.contrastWarningsHint" to "These text and background pairs may be hard to read:"
        ).forEach { (key, value) ->
            val entry = "\"$key\": \"$value\""
            assertEquals("expected one en.json entry $entry", 1, strings.windowed(entry.length).count { it == entry })
        }
    }

    private fun sourceFile(path: String): File =
        listOf(File(path), File("..", path), File("../..", path)).firstOrNull { it.isFile }
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
