package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionMemoryCounts
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionSidebarStateTest {

    @Test
    fun emptyStateHasTheSharedContractDefaults() {
        val state = CompanionSidebarState()
        assertEquals("", state.screen)
        assertEquals("", state.project)
        assertEquals("", state.harness)
        assertEquals("", state.model)
        assertEquals("", state.effort)
        assertEquals("", state.digest)
        assertEquals(0, state.runningAgents)
        assertEquals(0, state.runningWorkers)
        assertEquals(0, state.approvals)
        assertEquals(0, state.questions)
        assertEquals(0, state.preferences)
        assertEquals(0, state.relationships)
        assertEquals(0, state.ongoing)
        assertEquals(0, state.episodes)
    }

    @Test
    fun builderMapsEveryLiveSource() {
        val state = companionSidebarState(
            screenName = "Chat",
            snapshot = CompanionActivitySnapshot(
                running = 3,
                approvals = 2,
                questions = 1,
                activeWorkers = 2,
                hubOnline = true,
            ),
            projectName = "kirino-meta-observer",
            harness = "opencode",
            model = "savant",
            effort = "high",
            activeAgentName = "OpenCode",
            activeModelName = "savant",
            memoryCounts = CompanionMemoryCounts(
                preferences = 4,
                relationships = 2,
                ongoing = 1,
                episodes = 6,
            ),
        )
        assertEquals("Chat", state.screen)
        assertEquals("kirino-meta-observer", state.project)
        assertEquals("opencode", state.harness)
        assertEquals("savant", state.model)
        assertEquals("high", state.effort)
        assertEquals(3, state.runningAgents)
        assertEquals(2, state.runningWorkers)
        assertEquals(2, state.approvals)
        assertEquals(1, state.questions)
        assertEquals(4, state.preferences)
        assertEquals(2, state.relationships)
        assertEquals(1, state.ongoing)
        assertEquals(6, state.episodes)
        assertTrue(state.digest.contains("Screen: Chat"))
        assertTrue(state.digest.contains("Agent: OpenCode (savant)"))
        assertFalse(state.digest.contains("runtime_state"))
    }

    @Test
    fun unknownSourcesBecomeEmptyAndZero() {
        val state = companionSidebarState(
            screenName = "  ",
            snapshot = null,
            projectName = null,
            harness = null,
            model = "   ",
            effort = null,
        )
        assertEquals("", state.screen)
        assertEquals("", state.project)
        assertEquals("", state.harness)
        assertEquals("", state.model)
        assertEquals("", state.effort)
        assertEquals(0, state.runningAgents)
        assertEquals(0, state.runningWorkers)
        assertEquals(0, state.approvals)
        assertEquals(0, state.questions)
        assertEquals(0, state.preferences)
        assertEquals(0, state.relationships)
        assertEquals(0, state.ongoing)
        assertEquals(0, state.episodes)
        // Nothing known means no runtime text at all: no invented status or hub line.
        assertEquals("", state.digest)
    }

    @Test
    fun negativeCountsAreClampedToZero() {
        val state = CompanionSidebarState()
            .withActivity(
                CompanionActivitySnapshot(
                    running = -1,
                    approvals = -2,
                    questions = -3,
                    activeWorkers = -4,
                )
            )
            .withMemory(CompanionMemoryCounts(-1, -2, -3, -4))
        assertEquals(0, state.runningAgents)
        assertEquals(0, state.runningWorkers)
        assertEquals(0, state.approvals)
        assertEquals(0, state.questions)
        assertEquals(0, state.preferences)
        assertEquals(0, state.relationships)
        assertEquals(0, state.ongoing)
        assertEquals(0, state.episodes)
    }

    @Test
    fun digestIsBoundedAndCanBeCleared() {
        val longProject = "project-name-".repeat(200)
        val bounded = CompanionSidebarState().withRuntimeDigest(
            screenName = "Chat",
            snapshot = CompanionActivitySnapshot(running = 1, hubOnline = true),
            projectName = longProject,
            maxChars = 60,
        )
        assertTrue(bounded.digest.length <= 60)
        assertTrue(bounded.digest.startsWith("Screen: Chat"))

        val cleared = CompanionSidebarState().withRuntimeDigest(
            screenName = "Chat",
            snapshot = null,
            maxChars = 0,
        )
        assertEquals("", cleared.digest)
    }

    @Test
    fun partialHelpersOnlyTouchTheirOwnFields() {
        val base = CompanionSidebarState(screen = "Chat", model = "savant", approvals = 1)
        val profile = base.withProfile(harness = "codex", model = null, effort = " low ")
        assertEquals("Chat", profile.screen)
        assertEquals("codex", profile.harness)
        assertEquals("", profile.model)
        assertEquals("low", profile.effort)
        assertEquals(1, profile.approvals)

        val workspace = base.withWorkspace(screenName = "Settings", projectName = "kirino")
        assertEquals("Settings", workspace.screen)
        assertEquals("kirino", workspace.project)
        assertEquals("savant", workspace.model)
    }
}
