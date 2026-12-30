package ai.antigem.data.preferences

import ai.antigem.domain.model.AgentKind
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
}
