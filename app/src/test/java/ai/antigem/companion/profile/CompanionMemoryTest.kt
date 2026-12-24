package ai.antigem.companion.profile

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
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

    private fun path(relative: String): File = File(home, relative)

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

    @Test fun smallContextPreservesExactRendering() = runBlocking {
        store.writePersona("gemini-chan", "You are Gemini Chan.\n")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "Likes tea")
        store.writeEpisode("gemini-chan", LocalDate.of(2026, 12, 24), "Wrapped up the rollout")
        val expected = "## Persona\nYou are Gemini Chan.\n\n" +
            "## Preferences\nLikes tea\n\n" +
            "## Episodes\n### 2026-12-24\nWrapped up the rollout"
        assertEquals(expected, store.readContext("gemini-chan"))
    }

    @Test fun rendererDoesNotSplitMultibyteCharactersOrEmitEmptyHeadings() {
        val memory = CompanionMemory()
        assertEquals("## Persona\n😀😀", renderCompanionContext("😀😀", memory, maxBytes = 19))
        assertEquals("## Persona\n😀", renderCompanionContext("😀😀", memory, maxBytes = 18))
        assertEquals("", renderCompanionContext("😀😀", memory, maxBytes = 14))
        assertEquals("", renderCompanionContext("😀😀", memory, maxBytes = 0))
    }

    @Test fun defaultContextIsBoundedTo6400Utf8Bytes() = runBlocking {
        val persona = "Persona " + "😀".repeat(2000)
        val preferences = "Prefs " + "é".repeat(5000)
        store.writePersona("gemini-chan", persona)
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, preferences)

        val context = store.readContext("gemini-chan")!!
        assertTrue(context.toByteArray(Charsets.UTF_8).size <= DEFAULT_MAX_CONTEXT_BYTES)
        assertFalse(context.contains('\uFFFD'))
        assertEquals(persona, store.readPersona("gemini-chan"))
        assertEquals(preferences, store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.PREFERENCES))
    }

    @Test fun customBudgetOmitsSectionsThatCannotFitTheirHeading() = runBlocking {
        store.writePersona("gemini-chan", "😀😀😀")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "éééé")

        val context = store.readContext("gemini-chan", maxBytes = 40)!!
        assertTrue(context.toByteArray(Charsets.UTF_8).size <= 40)
        assertFalse(context.contains('\uFFFD'))
        assertEquals("## Persona\n😀😀", context)
        assertEquals("", store.readContext("gemini-chan", maxBytes = 6))
    }

    @Test fun disabledCategoriesAreNotReadFromDisk() = runBlocking {
        store.writePersona("gemini-chan", "Persona")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.ONGOING, "ACTIVE_TOKEN")
        store.writeConfig(
            "gemini-chan",
            CompanionConfig(
                disabledMemoryCategories = setOf(
                    CompanionMemoryCategory.PREFERENCES,
                    CompanionMemoryCategory.RELATIONSHIPS,
                    CompanionMemoryCategory.EPISODES
                )
            )
        )
        val preferences = path(".antigem/companions/gemini-chan/memory/preferences.md")
        preferences.writeBytes(ByteArray(MAX_MEMORY_BYTES + 1) { 0xC3.toByte() })
        val relationships = path(".antigem/companions/gemini-chan/memory/relationships.md")
        relationships.writeBytes(byteArrayOf(0xC3.toByte(), 0x28))
        val episodes = path(".antigem/companions/gemini-chan/memory/episodes").apply { mkdirs() }
        File(episodes, "2026-12-24.md").writeBytes(ByteArray(MAX_EPISODE_BYTES + 1) { 0xC3.toByte() })

        val context = store.readContext("gemini-chan")!!
        assertTrue(context.contains("ACTIVE_TOKEN"))
        assertFalse(context.contains("## Preferences"))
        assertFalse(context.contains("## Relationships"))
        assertFalse(context.contains("## Episodes"))

        // Full management read remains separate and still encounters the corrupt disabled file.
        val failure = expectFailure { store.readMemory("gemini-chan") }
        assertTrue(failure is CompanionStorageException)
    }

    @Test fun zeroMaxEpisodesSkipsEpisodeDirectoryEntirely() = runBlocking {
        store.writePersona("gemini-chan", "Persona")
        val episodes = path(".antigem/companions/gemini-chan/memory/episodes")
        episodes.parentFile.mkdirs()
        episodes.writeText("not a directory")

        val context = store.readContext("gemini-chan", maxEpisodes = 0)!!
        assertTrue(context.contains("## Persona"))

        val failure = expectFailure { store.readContext("gemini-chan", maxEpisodes = 1) }
        assertTrue(failure is CompanionStorageException)
    }

    @Test fun readContextChoosesNewestEpisodesBeforeReadingAndClampsCount() = runBlocking {
        store.writePersona("gemini-chan", "Persona")
        val episodesDir = path(".antigem/companions/gemini-chan/memory/episodes").apply { mkdirs() }
        for (day in 1..5) {
            val date = LocalDate.of(2020, 1, day).toString()
            File(episodesDir, "$date.md").writeBytes(ByteArray(MAX_EPISODE_BYTES + 1) { 0xC3.toByte() })
        }
        for (day in 1..20) {
            val date = LocalDate.of(2026, 1, day).toString()
            File(episodesDir, "$date.md").writeText("EPISODE-$date")
        }

        val context = store.readContext(
            "gemini-chan",
            maxEpisodes = Int.MAX_VALUE,
            maxBytes = DEFAULT_MAX_CONTEXT_BYTES
        )!!
        assertTrue(context.contains("## Episodes"))
        assertTrue(context.contains("EPISODE-2026-01-20"))
        assertFalse(context.contains("2020-01"))

        val failure = expectFailure { store.readEpisodes("gemini-chan") }
        assertTrue(failure is CompanionStorageException)
    }

    @Test fun truncatedContextDoesNotAlterStoredFiles() = runBlocking {
        val persona = "Persona " + "星".repeat(5000)
        val preference = "Prefs " + "é".repeat(5000)
        store.writePersona("gemini-chan", persona)
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, preference)

        val context = store.readContext("gemini-chan", maxBytes = 500)!!
        assertTrue(context.toByteArray(Charsets.UTF_8).size <= 500)
        assertFalse(context.contains('\uFFFD'))
        assertEquals(persona, store.readPersona("gemini-chan"))
        assertEquals(
            preference,
            store.readMemoryCategory("gemini-chan", CompanionMemoryCategory.PREFERENCES)
        )
        val leftoverTemp = storeFiles().filter { it.name.endsWith(".tmp") }
        assertTrue(leftoverTemp.isEmpty())
    }

    @Test fun privacyConfigForgetAndContextAreSerialized() = runBlocking {
        store.writePersona("gemini-chan", "Persona")
        store.writeMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES, "TOKEN")
        coroutineScope {
            repeat(40) { index ->
                launch(Dispatchers.IO) {
                    when (index % 4) {
                        0 -> store.setMemoryCategoryDisabled(
                            "gemini-chan",
                            CompanionMemoryCategory.PREFERENCES,
                            index % 8 == 0
                        )
                        1 -> store.writeMemory(
                            "gemini-chan",
                            CompanionMemoryCategory.PREFERENCES,
                            "TOKEN"
                        )
                        2 -> store.forgetMemory("gemini-chan", CompanionMemoryCategory.PREFERENCES)
                        else -> {
                            val context = store.readContext("gemini-chan", maxBytes = 100)!!
                            assertTrue(context.toByteArray(Charsets.UTF_8).size <= 100)
                            if (context.contains("## Preferences")) {
                                assertTrue(context.contains("TOKEN"))
                            }
                        }
                    }
                }
            }
        }
    }

    private fun storeFiles(): List<File> =
        path(".antigem/companions/gemini-chan").walkTopDown().filter { it.isFile }.toList()
}
