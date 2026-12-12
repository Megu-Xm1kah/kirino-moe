package ai.antigem.data.teams

import ai.antigem.data.teams.chats.ChatEngine
import ai.antigem.data.teams.chats.ChatRouter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TeamsPhase2Test {
    private fun m(name: String) = Member(id = "m_$name", name = name, agent = "CLAUDE")
    private val maya = m("Maya")
    private val raj = m("Raj")
    private val rio = m("Rio")
    private val tess = m("Tess")
    private val roster = listOf(maya, raj, rio, tess)
    private val backend = Team(id = "t_b", name = "Backend", lead = maya.id, members = listOf(maya.id, raj.id))
    private val chat = TeamChat(id = "c1", kind = ChatKind.TEAM, title = "Backend", memberIds = listOf(maya.id, raj.id, tess.id), hostId = maya.id, teamId = "t_b")

    @Test fun noMentionGoesToTheHost() {
        val p = ChatRouter.pick(chat, "we need password reset", null, roster, listOf(backend))
        assertEquals(listOf(maya.id), p.responders)
        assertFalse(p.everyone)
    }

    @Test fun mentionsNamesPrefixesAndAmbiguity() {
        assertEquals(listOf(tess.id, raj.id), ChatRouter.pick(chat, "@Tess and @raj please", null, roster, listOf(backend)).responders)
        assertEquals(listOf(tess.id), ChatRouter.pick(chat, "@te check this", null, roster, listOf(backend)).responders)
        val amb = ChatRouter.pick(chat, "@R what do you think", null, roster, listOf(backend))
        assertTrue("a one-letter start is no name", amb.responders == listOf(maya.id) || amb.notes.isNotEmpty())
        assertEquals(listOf(rio.id), ChatRouter.mentions("@Ri hi", roster, emptyList()).members)
        val two = ChatRouter.mentions("@Ri hi", roster + m("Rina"), emptyList())
        assertEquals(listOf("Ri"), two.ambiguous)
        assertFalse("an email is no mention", ChatRouter.mentions("mail me at a@raj.com", roster, emptyList()).members.contains(raj.id))
    }

    @Test fun replyAllTeamAndNotInChat() {
        assertEquals(listOf(tess.id), ChatRouter.pick(chat, "why?", tess.id, roster, listOf(backend)).responders)
        val all = ChatRouter.pick(chat, "@all status?", null, roster, listOf(backend))
        assertTrue(all.everyone)
        assertEquals(listOf(maya.id, raj.id, tess.id), all.responders)
        assertEquals(listOf(maya.id), ChatRouter.pick(chat, "@Backend add rate limiting", null, roster, listOf(backend)).responders)
        val rioPick = ChatRouter.pick(chat, "@Rio hello", null, roster, listOf(backend))
        assertTrue(rioPick.responders.isEmpty())
        assertTrue(rioPick.notes.any { it.contains("Rio") })
    }

    @Test fun holdsAndUnavailableAreSkippedWithANote() {
        val held = ChatRouter.pick(chat.copy(holds = setOf(maya.id)), "hi", null, roster, listOf(backend))
        assertTrue(held.responders.isEmpty())
        assertTrue(held.notes.single().contains("Maya"))
        val down = ChatRouter.pick(chat, "@all go", null, roster, listOf(backend)) { if (it == raj.id) "signed out" else null }
        assertEquals(listOf(maya.id, tess.id), down.responders)
        assertTrue(down.notes.single().contains("signed out"))
    }

    @Test fun chainsAndPass() {
        assertEquals(listOf(tess.id), ChatRouter.chained(chat, maya.id, "@Tess can you check edge cases? and @Maya too", roster, listOf(backend)))
        assertTrue(ChatRouter.chained(chat, maya.id, "@Rio is not here", roster, listOf(backend)).isEmpty())
        assertTrue(ChatRouter.isPass("PASS"))
        assertTrue(ChatRouter.isPass("pass."))
        assertFalse(ChatRouter.isPass("Passwords must be hashed"))
        assertEquals(listOf("h", "a", "b"), ChatRouter.ordered(listOf("a", "h", "b"), "h"))
    }

    @Test fun explicitMentionsAreStrictAndInMentionOrder() {
        val p = ChatRouter.pick(chat, "@Tess then @Raj please", null, roster, listOf(backend))
        assertEquals(listOf(tess.id, raj.id), p.responders)
        assertTrue("explicit mentions run one at a time, in order", p.strict)
        assertFalse(p.everyone)
        assertTrue("only the named members are queued", p.responders.none { it == maya.id })
    }

    @Test fun onlyExplicitMentionsAreStrict() {
        assertFalse(ChatRouter.pick(chat, "@all status?", null, roster, listOf(backend)).strict)
        assertFalse(ChatRouter.pick(chat, "hello team", null, roster, listOf(backend)).strict)
        assertFalse(ChatRouter.pick(chat, "why?", tess.id, roster, listOf(backend)).strict)
    }

    @Test fun strictRoundsRunOneAtATimeAndAllFillsSeats() {
        assertTrue(ChatEngine.canStart(serial = true, speaking = 0))
        assertFalse("a handoff waits for the line it answers", ChatEngine.canStart(serial = true, speaking = 1))
        assertTrue(ChatEngine.canStart(serial = false, speaking = ChatEngine.MAX_PARALLEL - 1))
        assertFalse(ChatEngine.canStart(serial = false, speaking = ChatEngine.MAX_PARALLEL))
    }

    @Test fun presenceIsOneShortLine() {
        assertEquals("Active right now: nobody else.", ChatEngine.presenceLine(emptyList()))
        assertEquals("Active right now: @Agy (working), @DS (working).", ChatEngine.presenceLine(listOf("Agy", "DS")))
    }

    @Test fun mixedMentionsKeepWrittenOrder() {
        assertEquals(listOf(maya.id, tess.id), ChatRouter.pick(chat, "@Backend then @Tess", null, roster, listOf(backend)).responders)
        assertEquals(listOf(tess.id, maya.id), ChatRouter.pick(chat, "@Tess then @Backend", null, roster, listOf(backend)).responders)
    }

    @Test fun aTeamMentionInAReplyIsNotIgnored() {
        val p = ChatRouter.pick(chat, "@Backend please", raj.id, roster, listOf(backend))
        assertEquals(listOf(maya.id), p.responders)
        assertTrue(p.strict)
    }

    @Test fun aWaitingUserMessageDoesNotSkipTheMentionQueue() {
        assertFalse(ChatEngine.canStartNextRound(speaking = 0, queued = 1, waiting = 1))
        assertFalse(ChatEngine.canStartNextRound(speaking = 1, queued = 0, waiting = 1))
        assertTrue(ChatEngine.canStartNextRound(speaking = 0, queued = 0, waiting = 1))
        assertFalse(ChatEngine.canStartNextRound(speaking = 0, queued = 0, waiting = 0))
    }
}
