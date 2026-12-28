package ai.antigem.ui.settings

import ai.antigem.theme.AppTheme
import ai.antigem.theme.ThemeTokens
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeStudioRedesignTest {
    @Test fun groupsContainUniqueKnownTokens() {
        val groups = paletteTokenGroups()
        val tokens = groups.values.flatten()
        assertEquals(5, groups.size)
        assertEquals(44, tokens.size)
        assertEquals(tokens.size, tokens.toSet().size)
        assertTrue(ThemeTokens.keys.containsAll(tokens))
    }

    @Test fun filtersPreserveOrderAndCombineWithSearch() {
        val dusk = AppTheme("dusk", "Quiet Dusk", true, builtIn = true)
        val sea = AppTheme("sea", "Quiet Sea", false, wallpaper = AppTheme.WALLPAPER_IMAGE)
        val sky = AppTheme("sky", "Sky", false, about = "Ocean blue")
        val themes = listOf(sea, dusk, sky)
        fun results(filter: ThemeFilter, query: String = "") =
            filterThemes(themes, query, filter, setOf(dusk.id, sky.id))

        assertEquals(themes, results(ThemeFilter.ALL))
        assertEquals(listOf(sea, dusk), results(ThemeFilter.ALL, " QUIET "))
        assertEquals(listOf(sky), results(ThemeFilter.ALL, "ocean"))
        assertEquals(listOf(dusk), results(ThemeFilter.FAVORITES, "quiet"))
        assertEquals(listOf(sea, sky), results(ThemeFilter.CUSTOM))
        assertEquals(listOf(dusk), results(ThemeFilter.BUILT_IN))
        assertEquals(listOf(sea), results(ThemeFilter.WALLPAPERS))
        assertTrue(results(ThemeFilter.WALLPAPERS, "sky").isEmpty())
    }

    @Test fun borderControlOwnsTheOnlyWheelInAppearanceEditor() {
        val path = "app/src/main/java/ai/antigem/ui/settings/AppearanceEditor.kt"
        val source = listOf(".", "..", "../..").map { File(it, path) }.first { it.isFile }.readText()
        val call = "AppearanceColorWheel("
        assertEquals(1, source.split(call).size - 1)
        assertTrue(source.substringAfter("internal fun BorderColorControl(")
            .substringBefore("private class DisplayedWallpaper").contains(call))
    }
}
