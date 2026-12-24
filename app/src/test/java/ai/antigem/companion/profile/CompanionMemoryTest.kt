package ai.antigem.companion.profile

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

class CompanionMemoryTest {
    private lateinit var home: File
    private lateinit var store: CompanionStore

    @Before fun setUp() {
        home = Files.createTempDirectory("companion-memory-test").toFile()
        store = CompanionStore(home)
    }

    @After fun tearDown() {
        home.deleteRecursively()
    }

    private suspend fun expectFailure(block: suspend () -> Unit): Throwable {
        try {
            block()
        } catch (e: Throwable) {
            return e
        }
        throw AssertionError("Expected a failure")
    }

    @Test fun writeAppendReadAndForgetMemoryCategories() = runBlocking {
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "Tea")
        store.appendMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "Stars")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS, "Works with Kirino")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.ONGOING, "Finishing rollout")

        assertEquals("Tea\nStars", store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.PREFERENCES))
        val memory = store.readMemory("gemini-chan")
        assertEquals("Tea\nStars", memory.preferences)
        assertEquals("Works with Kirino", memory.relationships)
        assertEquals("Finishing rollout", memory.ongoing)

        assertTrue(store.forgetMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS))
        assertFalse(store.forgetMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS))
        assertNull(store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS))
        assertEquals("Tea\nStars", store.readMemory("gemini-chan").preferences)
    }

    @Test fun datedEpisodesAreReadSortedAndForgottenIndividuallyOrTogether() = runBlocking {
        val early = LocalDate.of(2026, 12, 22)
        val late = LocalDate.of(2026, 12, 24)
        store.writeEpisode("gemini-chan", late, "Second recap")
        store.appendEpisode("gemini-chan", early, "First recap")
        store.appendEpisode("gemini-chan", early, "More detail")
        store.writeEpisode("gemini-chan", late, "Replaced recap")

        val episodes = store.readEpisodes("gemini-chan")
        assertEquals(listOf(early.toString(), late.toString()), episodes.map { it.date })
        assertEquals("First recap\nMore detail", episodes.first().content)
        assertEquals("Replaced recap", store.readEpisode("gemini-chan", late))

        assertTrue(store.forgetEpisode("gemini-chan", early))
        assertNull(store.readEpisode("gemini-chan", early))
        assertEquals(listOf(late.toString()), store.readEpisodes("gemini-chan").map { it.date })

        store.writeEpisode("gemini-chan", early, "Again")
        assertTrue(store.forgetMemory("gemini-chan", CompanionMemoryCategory.EPISODES))
        assertTrue(store.readEpisodes("gemini-chan").isEmpty())
        assertFalse(store.forgetMemory("gemini-chan", CompanionMemoryCategory.EPISODES))
    }

    @Test fun episodesCategoryRequiresEpisodeMethods() = runBlocking {
        val readFailure = expectFailure {
            store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.EPISODES)
        }
        assertTrue(readFailure is IllegalArgumentException)
        val writeFailure = expectFailure {
            store.appendMemory("gemini-chan", CompanionMemoryCategory.EPISODES, "nope")
        }
        assertTrue(writeFailure is IllegalArgumentException)
    }

    @Test fun disabledCategoriesAreExcludedFromContextButStayOnDisk() = runBlocking {
        store.writePersona("gemini-chan", "You are Gemini Chan.")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "PREFERENCE_TOKEN")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.RELATIONSHIPS, "RELATIONSHIP_TOKEN")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.ONGOING, "ONGOING_TOKEN")
        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "EPISODE_TOKEN")

        val config = store.setMemoryCategoryDisabled(
            "gemini-chan",
            CompanionMemoryCategory.PREFERENCES,
            true
        )
        assertTrue(CompanionMemoryCategory.PREFERENCES in config.disabledMemoryCategories)

        val context = store.readContext("gemini-chan")!!
        assertTrue(context.contains("## Persona"))
        assertTrue(context.contains("RELATIONSHIP_TOKEN"))
        assertTrue(context.contains("ONGOING_TOKEN"))
        assertTrue(context.contains("EPISODE_TOKEN"))
        assertFalse(context.contains("PREFERENCE_TOKEN"))
        assertFalse(context.contains("## Preferences"))

        // Disabled data is still available for inspection/editing.
        assertEquals("PREFERENCE_TOKEN", store.readMemory("gemini-chan").preferences)

        store.setMemoryCategoryDisabled("gemini-chan", CompanionMemoryCategory.EPISODES, true)
        val noEpisodes = store.readContext("gemini-chan")!!
        assertFalse(noEpisodes.contains("EPISODE_TOKEN"))
        assertFalse(noEpisodes.contains("## Episodes"))

        store.setMemoryCategoryDisabled("gemini-chan", CompanionMemoryCategory.PREFERENCES, false)
        assertTrue(store.readContext("gemini-chan")!!.contains("PREFERENCE_TOKEN"))
    }

    @Test fun contextIncludesOnlyNewestRequestedEpisodes() = runBlocking {
        for (day in 1..5) {
            store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, day), "episode-$day")
        }
        val context = store.readContext("gemini-chan", maxEpisodes = 2)!!
        assertFalse(context.contains("episode-1"))
        assertFalse(context.contains("episode-2"))
        assertFalse(context.contains("episode-3"))
        assertTrue(context.contains("episode-4"))
        assertTrue(context.contains("episode-5"))
    }

    @Test fun nonEpisodeFilesAreIgnoredWhenListingEpisodes() = runBlocking {
        val dir = File(home, ".antigem/companions/gemini-chan/memory/episodes").apply { mkdirs() }
        File(dir, "notes.md").writeText("not an episode")
        File(dir, "2026-13-99.md").writeText("invalid date")
        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "valid")
        assertEquals(listOf("2026-12-24"), store.readEpisodes("gemini-chan").map { it.date })
    }
}
