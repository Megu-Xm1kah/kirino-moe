package ai.antigem.data.agent

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class HiddenChatsTest {

    @Before
    @After
    fun resetState() {
        HiddenChats.set(emptySet(), emptySet(), showAllInList = false)
        HiddenChats.setCompanionIds(emptySet())
    }

    @Test
    fun setAndAddCompanionIdsTrackHiddenAndQuietIgnoringBlanks() {
        HiddenChats.setCompanionIds(setOf("comp-agy", "", "   "))
        HiddenChats.addCompanionId("comp-codex")
        HiddenChats.addCompanionId("  ")

        assertTrue(HiddenChats.isCompanion("comp-agy"))
        assertTrue(HiddenChats.isCompanion("comp-codex"))
        assertFalse(HiddenChats.isCompanion(""))
        assertFalse(HiddenChats.isCompanion(null))
        assertFalse(HiddenChats.isCompanion("normal-chat"))

        assertTrue(HiddenChats.isQuiet("comp-agy"))
        assertTrue(HiddenChats.isQuiet("comp-codex"))
        assertEquals(setOf("comp-agy", "comp-codex"), HiddenChats.hiddenFromList.value)

        // Companion chats are never classified as Teams chats.
        assertFalse(HiddenChats.isTeam("comp-agy"))
        assertFalse(HiddenChats.isTeam("comp-codex"))
    }

    @Test
    fun companionIdsStayHiddenAndQuietWhenTeamsShowsAllInList() {
        HiddenChats.setCompanionIds(setOf("comp-opencode"))
        HiddenChats.set(
            team = setOf("team-1", "team-dm"),
            userDms = setOf("team-dm", "comp-opencode"),
            showAllInList = true
        )

        assertTrue(HiddenChats.isTeam("team-1"))
        assertFalse(HiddenChats.isTeam("comp-opencode"))

        // Team chats are shown in the list when showAllInList = true, but companion chats stay hidden.
        assertEquals(setOf("comp-opencode"), HiddenChats.hiddenFromList.value)
        assertTrue(HiddenChats.isQuiet("comp-opencode"))
        assertTrue(HiddenChats.isQuiet("team-1"))
        assertFalse(HiddenChats.isQuiet("team-dm"))

        // Adding another companion ID after Teams' set() keeps it hidden and quiet too.
        HiddenChats.addCompanionId("comp-agy")
        assertEquals(setOf("comp-opencode", "comp-agy"), HiddenChats.hiddenFromList.value)
        assertTrue(HiddenChats.isQuiet("comp-agy"))
    }

    @Test
    fun teamsHideAndCompanionHideCombineCleanly() {
        HiddenChats.setCompanionIds(setOf("comp-1"))
        HiddenChats.set(
            team = setOf("team-1"),
            userDms = emptySet(),
            showAllInList = false
        )

        assertEquals(setOf("team-1", "comp-1"), HiddenChats.hiddenFromList.value)
        assertTrue(HiddenChats.isQuiet("team-1"))
        assertTrue(HiddenChats.isQuiet("comp-1"))
        assertTrue(HiddenChats.isTeam("team-1"))
        assertFalse(HiddenChats.isTeam("comp-1"))
        assertTrue(HiddenChats.isCompanion("comp-1"))
        assertFalse(HiddenChats.isCompanion("team-1"))
    }
}
