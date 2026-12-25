package ai.antigem.companion.profile

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The sheet info sidebar reads one profile+memory snapshot per context revision; that read must map
 * the persisted config and memory counts without creating anything when the profile is missing.
 */
class CompanionSidebarProfileTest {
    private lateinit var home: File
    private lateinit var store: CompanionStore
    private val id = CompanionProfiles.DEFAULT_ID

    @Before fun setUp() {
        home = Files.createTempDirectory("companion-sidebar-profile-test").toFile()
        store = CompanionStore(home)
    }

    @After fun tearDown() {
        home.deleteRecursively()
    }

    @Test fun missingProfileYieldsEmptySidebarProfileWithoutCreatingStorage() = runBlocking {
        val profile = store.readSidebarProfile(id)
        assertEquals(CompanionSidebarProfile(), profile)
        assertEquals("", profile.harness)
        assertEquals("", profile.model)
        assertEquals("", profile.effort)
        assertEquals(0, profile.memoryCounts.total)
        assertFalse(File(home, COMPANION_STORAGE_DIR).exists())
    }

    @Test fun mapsStoredHarnessModelEffortAndMemoryCounts() = runBlocking {
        store.createIfAbsent(CompanionProfile(id = id, persona = "You are Gemini Chan.\n"))
        store.writeConfig(
            id,
            CompanionConfig(harness = "opencode", model = "savant", effort = "high")
        )
        store.writeMemory(id, CompanionMemoryCategory.PREFERENCES, "# Preferences\n- Dark theme\n- Vim keys\n")
        store.writeMemory(id, CompanionMemoryCategory.RELATIONSHIPS, "Ada\n")
        store.appendEpisode(id, java.time.LocalDate.parse("2026-12-24"), "- shipped the sidebar\n")

        val profile = store.readSidebarProfile(id)
        assertEquals("opencode", profile.harness)
        assertEquals("savant", profile.model)
        assertEquals("high", profile.effort)
        assertEquals(2, profile.memoryCounts.preferences)
        assertEquals(1, profile.memoryCounts.relationships)
        assertEquals(0, profile.memoryCounts.ongoing)
        assertEquals(1, profile.memoryCounts.episodes)
        assertEquals(4, profile.memoryCounts.total)
    }

    @Test fun forgettingMemoryLowersTheCountsOnTheNextRead() = runBlocking {
        store.createIfAbsent(CompanionProfile(id = id, persona = "You are Gemini Chan.\n"))
        store.writeMemory(id, CompanionMemoryCategory.ONGOING, "- moving the sidebar\n")
        assertEquals(1, store.readSidebarProfile(id).memoryCounts.ongoing)

        store.forgetMemory(id, CompanionMemoryCategory.ONGOING)
        assertEquals(0, store.readSidebarProfile(id).memoryCounts.ongoing)
    }
}
