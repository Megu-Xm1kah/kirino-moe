package ai.antigem.companion.profile

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionMemoryCountsTest {

    @Test
    fun emptySnapshotCountsNothing() {
        val counts = CompanionMemoryCounts.from(CompanionMemory())
        assertEquals(CompanionMemoryCounts(), counts)
        assertEquals(0, counts.total)
        assertFalse(counts.hasAny)
        assertEquals(CompanionMemoryCounts(), CompanionMemoryCounts.from(null))
    }

    @Test
    fun countsEntriesNotCharactersOrHeadings() {
        val counts = CompanionMemoryCounts.from(
            CompanionMemory(
                preferences = "# Preferences\n\n- Dark theme\n-  Vim keys  \n\n",
                relationships = "## People\nAda\n",
                ongoing = "   ",
                episodes = listOf(
                    CompanionEpisode("2026-12-24", "- shipped the sidebar"),
                    CompanionEpisode("2026-12-25", "   \n"),
                ),
            )
        )
        assertEquals(2, counts.preferences)
        assertEquals(1, counts.relationships)
        assertEquals(0, counts.ongoing)
        assertEquals(1, counts.episodes)
        assertEquals(4, counts.total)
        assertTrue(counts.hasAny)
    }

    @Test
    fun blankAndNullTextsCountZero() {
        assertEquals(0, CompanionMemoryCounts.countEntries(null))
        assertEquals(0, CompanionMemoryCounts.countEntries(""))
        assertEquals(0, CompanionMemoryCounts.countEntries("\n\n  \n"))
        assertEquals(0, CompanionMemoryCounts.countEntries("### Ongoing"))
        assertEquals(1, CompanionMemoryCounts.countEntries("note\n### Ongoing"))
    }

    @Test
    fun emptyObjectIsZeroAndTotalAddsEveryCategory() {
        assertEquals(CompanionMemoryCounts(), CompanionMemoryCounts.EMPTY)
        val counts = CompanionMemoryCounts(preferences = 1, relationships = 2, ongoing = 3, episodes = 4)
        assertEquals(10, counts.total)
        assertTrue(counts.hasAny)
    }
}
