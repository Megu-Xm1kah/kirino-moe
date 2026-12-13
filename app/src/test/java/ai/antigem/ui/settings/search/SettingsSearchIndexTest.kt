package ai.antigem.ui.settings.search

import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.SettingsIndexEntry.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    private fun e(id: String, title: String, kind: Kind = Kind.SETTING, keywords: String = "", hint: String? = null, path: String = "Appearance") =
        SettingsIndexEntry(id, SettingsSection.APPEARANCE, null, title, hint, keywords, kind, path)

    private val index = SettingsSearchIndex(listOf(
        e("lock", "Lock the pills in place", keywords = "drag move fixed", hint = "Dragging the floating pills moves nothing."),
        e("vib", "Vibrate when a chat finishes", keywords = "buzz haptic", path = "Agents"),
        e("vibn", "Vibrate when a chat needs you", keywords = "buzz haptic question", path = "Agents"),
        e("theme", "Theme mode", keywords = "dark night light", path = "Themes"),
        e("themes", "Themes", kind = Kind.PAGE, path = ""),
        e("font", "App text size", keywords = "font zoom", path = "Appearance"),
        e("cafe", "Café wallpaper", path = "Appearance"),
        e("swipe", "Drawer swipe area", path = "Terminal › Keys"),
    ))

    private fun ids(q: String) = index.search(q).map { it.entry.id }

    @Test fun titlePrefixMatches() = assertEquals(listOf("vib", "vibn"), ids("vib").sorted())

    @Test fun everyWordMustMatch() = assertEquals(listOf("vibn"), ids("vibrate needs"))

    @Test fun keywordsFindOtherNames() {
        assertEquals(listOf("theme"), ids("dark"))
        assertEquals(listOf("font"), ids("font"))
    }

    @Test fun pathAndHintMatch() {
        assertEquals(listOf("swipe"), ids("keys"))
        assertEquals(listOf("lock"), ids("floating"))
    }

    @Test fun oneTypoStillFinds() {
        assertTrue("vibarte", "vib" in ids("vibarte"))
        assertTrue("lcok", "lock" in ids("lcok"))
    }

    @Test fun accentsAndCaseIgnored() {
        assertEquals(listOf("cafe"), ids("CAFE"))
        assertEquals(listOf("cafe"), ids("café"))
    }

    @Test fun pageBeforeItsRowsAndShorterFirst() = assertEquals("themes", ids("theme").first())

    @Test fun highlightRangesPointAtTheTitle() {
        val hit = index.search("pills").first()
        val r = hit.ranges.single()
        assertEquals("pills", hit.entry.title.substring(r.first, r.last + 1))
    }

    @Test fun emptyQueryFindsNothing() = assertEquals(emptyList<String>(), ids("   "))

    @Test fun fastEnoughForEveryKeystroke() {
        val big = SettingsSearchIndex((0 until 2000).map { e("x$it", "Setting number $it about swipe and text size", keywords = "alpha beta gamma") })
        big.search("warm up")
        val t0 = System.nanoTime()
        repeat(20) { big.search("text siz") }
        val perQueryMs = (System.nanoTime() - t0) / 20 / 1e6
        assertTrue("one search took $perQueryMs ms", perQueryMs < 20)
    }
}
