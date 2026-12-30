package ai.antigem.data.preferences

import ai.antigem.data.agent.codex.isCodexTokenUsageVerified
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class RecordedContextTest {
    private val scope = ContextScope(AgentKind.CODEX, "a", "local", "thread", "m", "1")
    private val key = requireNotNull(scope.key())
    private val row = ContextRecord(key.version, 42, 100, 1000)
    private val saved = mapOf(key.chat to row)

    @Test fun revisionTracksOnlyStableBoundariesInThisChat() {
        val user = ChatMessage(id = "u", conversationId = "thread", role = MessageRole.USER,
            content = "one", createdAt = 100)
        val answer = user.copy(id = "a", role = MessageRole.ASSISTANT)
        val revision = contextRevision("thread", listOf(user))
        assertTrue(revision.isNotBlank())
        assertEquals(revision, contextRevision("thread", listOf(user.copy(content = "edited"), answer)))
        assertNotEquals(revision, contextRevision("thread", listOf(user, answer.copy(role = MessageRole.SUMMARY))))
        assertNotEquals(revision, contextRevision("thread", listOf(user.copy(createdAt = 101))))
        assertEquals("", contextRevision("other", listOf(user)))
        assertEquals("", contextRevision("thread", listOf(user.copy(id = "local_pending"))))
        assertEquals("", contextRevision("thread", emptyList()))
    }

    @Test fun observationCannotFollowSelectionOrRenewOnReopen() {
        val source = ContextObservation(scope, 12, 1000)
        assertTrue(source.current(scope, 1001))
        assertFalse(source.current(null, 1001))
        assertFalse(source.current(scope.copy(conversation = "next"), 1001))
        assertFalse(source.current(scope.copy(account = "other"), 1001))
        assertFalse(source.current(scope.copy(target = "box"), 1001))
        assertFalse(source.current(scope.copy(model = "other"), 1001))
        assertFalse(source.current(scope.copy(revision = "2"), 1001))
        assertFalse(source.current(scope, 999))
        assertFalse(source.current(scope, 1000 + CONTEXT_TTL_MS))
        val feed = ContextFeed<Int>()
        feed.publish(scope, 12)
        feed.detach()
        assertNull(feed.observation.value)
        assertNull(feed.reset.value)
        feed.publish(scope, 0)
        assertEquals(0, feed.observation.value?.value)
        feed.invalidate(scope)
        assertNull(feed.observation.value)
        assertEquals(scope, feed.reset.value?.first)
    }

    @Test fun isolatesOwnersAndVersions() {
        assertNull(scope.copy(account = " ").key())
        assertNull(scope.copy(revision = "").key())
        for (other in listOf(scope.copy(harness = AgentKind.AGY), scope.copy(account = "b"),
            scope.copy(target = "box"), scope.copy(conversation = "other"))) {
            assertNotEquals(key.chat, other.key()?.chat)
        }
        assertFalse(row.matches(requireNotNull(scope.copy(model = "new").key()), 1000))
        assertFalse(row.matches(requireNotNull(scope.copy(revision = "2").key()), 1000))
    }

    @Test fun rejectsUnknownExpiredAndMalformed() {
        assertEquals(row, ContextRecord.decode(row.encode()))
        assertNull(ContextRecord.decode("x:bad:1:2"))
        assertFalse(row.copy(used = 0).matches(key, 1000))
        assertFalse(row.copy(limit = -1).matches(key, 1000))
        assertFalse(row.matches(key, 999))
        assertFalse(row.matches(key, 1000 + CONTEXT_TTL_MS))
        assertTrue(row.matches(key, 1001))
    }

    @Test fun replayCannotRenewOrUndoInvalidation() {
        assertSame(saved, saved.updated(key, row, 2000))
        assertSame(saved, saved.updated(key, row.copy(at = 999), 2000))
        val cleared = saved.updated(key, ContextRecord("", 0, 0, 1001), 1001)
        assertFalse(cleared.getValue(key.chat).matches(key, 1001))
        assertSame(cleared, cleared.updated(key, row.copy(at = 1001), 1002))
    }

    @Test fun keepsLatest64() {
        val rows = (1L..65L).fold(emptyMap<String, ContextRecord>()) { acc, time ->
            acc.updated(key.copy(chat = time.toString()), row.copy(at = time), 1000)
        }
        assertEquals(64, rows.size)
        assertFalse("1" in rows)
        assertTrue("65" in rows)
    }

    @Test fun codexTokenUsageRequiresPositiveScopeVerification() {
        assertFalse(isCodexTokenUsageVerified(scope, null, null))
        assertFalse(isCodexTokenUsageVerified(scope, null, ""))
        assertFalse(isCodexTokenUsageVerified(scope, null, "   "))
        assertTrue(isCodexTokenUsageVerified(scope, null, "m"))
        assertFalse(isCodexTokenUsageVerified(scope, null, "other"))

        val sameTurn = scope.copy(revision = "0")
        assertTrue(isCodexTokenUsageVerified(scope, sameTurn, null))
        assertTrue(isCodexTokenUsageVerified(scope, sameTurn, " "))
        assertTrue(isCodexTokenUsageVerified(scope, sameTurn, "m"))
        assertFalse(isCodexTokenUsageVerified(scope, sameTurn, "other"))
        assertFalse(isCodexTokenUsageVerified(scope, sameTurn.copy(account = "b"), "m"))
        assertFalse(isCodexTokenUsageVerified(scope, sameTurn.copy(target = "box"), "m"))
        assertFalse(isCodexTokenUsageVerified(scope, sameTurn.copy(model = "other"), "m"))
        assertFalse(isCodexTokenUsageVerified(scope, sameTurn.copy(conversation = "other"), "m"))
    }

    @Test fun displayCarriesOverAcrossSameSessionUserSendAndRejectsCompactionOrSwitch() {
        val prev = ContextScope(AgentKind.AGY, "user@example.com", "phone|hub", "chat-1", "m1", "USER:u1:100")
        val obs = ContextObservation(prev, 42, 1000)

        // Exact match, optimistic local_ send (blank revision), and confirmed new USER turn stay valid
        assertTrue(obs.validForDisplay(prev, 1001))
        assertTrue(obs.validForDisplay(prev.copy(revision = ""), 1001))
        assertTrue(obs.validForDisplay(prev.copy(revision = "USER:u2:200"), 1001))

        // Compaction SUMMARY checkpoint immediately invalidates carry-over
        assertFalse(obs.validForDisplay(prev.copy(revision = "SUMMARY:s1:300"), 1001))
        // Exact SUMMARY match itself is valid once published for that checkpoint
        val postCompact = prev.copy(revision = "SUMMARY:s1:300")
        assertTrue(ContextObservation(postCompact, 10, 1500).validForDisplay(postCompact, 1501))

        // Cross-chat, model, account, target, harness switches, blank identity, and TTL expiry are rejected
        assertFalse(obs.validForDisplay(null, 1001))
        assertFalse(obs.validForDisplay(prev.copy(conversation = "chat-2"), 1001))
        assertFalse(obs.validForDisplay(prev.copy(model = "m2"), 1001))
        assertFalse(obs.validForDisplay(prev.copy(account = "other@example.com"), 1001))
        assertFalse(obs.validForDisplay(prev.copy(target = "box:b1"), 1001))
        assertFalse(obs.validForDisplay(prev.copy(harness = AgentKind.CODEX), 1001))
        assertFalse(obs.validForDisplay(prev.copy(account = ""), 1001))
        assertFalse(obs.validForDisplay(prev.copy(revision = ""), 999))
        assertFalse(obs.validForDisplay(prev.copy(revision = ""), 1000 + CONTEXT_TTL_MS))
    }

    @Test fun feedDetachIncrementsGenerationAndClearsObservation() {
        val feed = ContextFeed<Int>()
        assertEquals(0L, feed.detachGen.value)
        feed.publish(scope, 42)
        assertEquals(42, feed.observation.value?.value)

        feed.detach()
        assertNull(feed.observation.value)
        assertEquals(1L, feed.detachGen.value)
        assertNull(feed.reset.value)

        feed.publish(scope, 99)
        feed.invalidate(scope)
        assertNull(feed.observation.value)
        assertEquals(2L, feed.detachGen.value)
        assertEquals(scope, feed.reset.value?.first)
    }
}
