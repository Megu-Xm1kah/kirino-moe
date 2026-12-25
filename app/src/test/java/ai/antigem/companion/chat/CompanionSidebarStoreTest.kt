package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionConfig
import ai.antigem.companion.profile.CompanionMemoryCategory
import ai.antigem.companion.profile.CompanionProfile
import ai.antigem.companion.profile.CompanionProfiles
import ai.antigem.companion.profile.CompanionSidebarProfile
import ai.antigem.companion.profile.CompanionStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * The sheet's live memory counts come from [CompanionSidebarStore]: one read for the initial state
 * and a fresh read per companion context revision, which is what makes memory toggles and forgets
 * show up without reopening the card.
 */
class CompanionSidebarStoreTest {
    private lateinit var home: File
    private lateinit var store: CompanionStore
    private val id = CompanionProfiles.DEFAULT_ID

    @Before fun setUp() {
        home = Files.createTempDirectory("companion-sidebar-store-test").toFile()
        store = CompanionStore(home)
    }

    @After fun tearDown() {
        home.deleteRecursively()
    }

    @Test fun startsEmptyAndRefreshReadsTheStoredProfile() = runBlocking {
        val sidebar = CompanionSidebarStore(store)
        assertEquals(CompanionSidebarProfile(), sidebar.profile.value)

        assertEquals(CompanionSidebarProfile(), sidebar.refresh())
        assertEquals(CompanionSidebarProfile(), sidebar.profile.value)

        store.createIfAbsent(CompanionProfile(id = id, persona = "You are Gemini Chan.\n"))
        store.writeConfig(id, CompanionConfig(harness = "codex", model = "gpt-5", effort = "medium"))
        store.writeMemory(id, CompanionMemoryCategory.PREFERENCES, "- Dark theme\n")

        val loaded = sidebar.refresh()
        assertEquals("codex", loaded.harness)
        assertEquals("gpt-5", loaded.model)
        assertEquals("medium", loaded.effort)
        assertEquals(1, loaded.memoryCounts.preferences)
        assertEquals(loaded, sidebar.profile.value)
    }

    @Test fun observeRefreshesCountsAfterAMemoryWrite() = runBlocking {
        store.createIfAbsent(CompanionProfile(id = id, persona = "You are Gemini Chan.\n"))
        val sidebar = CompanionSidebarStore(store)
        val job = launch { sidebar.observe() }
        try {
            withTimeout(5_000) { sidebar.profile.first { it.memoryCounts.total == 0 } }

            store.writeMemory(id, CompanionMemoryCategory.RELATIONSHIPS, "- Ada\n")

            val updated = withTimeout(5_000) {
                sidebar.profile.first { it.memoryCounts.relationships == 1 }
            }
            assertEquals(1, updated.memoryCounts.relationships)
            assertEquals(1, updated.memoryCounts.total)
        } finally {
            job.cancel()
        }
    }
}
