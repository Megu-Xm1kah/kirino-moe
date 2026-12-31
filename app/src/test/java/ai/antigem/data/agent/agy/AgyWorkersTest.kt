package ai.antigem.data.agent.agy

import org.junit.Assert.*
import org.junit.Test

class AgyWorkersTest {
    private val session = AgyRemoteSessionStatus(id = "child", state = "idle")
    private val permission = AgyRemotePermission(key = "7:42", session_id = "child", options = listOf(
        AgyRemotePermissionOption("persist", "Allow", "allow_always"),
        AgyRemotePermissionOption("once", "Approve", "allow_once"),
        AgyRemotePermissionOption("deny", "Reject", "reject_once")
    ))

    @Test fun pendingWinsOverIdleSnapshot() {
        val state = workerStatus("child", session, listOf(permission))
        assertTrue(state.busy)
        assertEquals("waiting", state.state)
        assertEquals("7:42", state.pending.single().key)
        assertFalse(workerStatus("child", session, emptyList()).busy)
    }

    @Test fun mismatchedOrMissingSessionsNeverSettleAsIdle() {
        assertTrue(runCatching { workerStatus("child", null, emptyList()) }.isFailure)
        assertTrue(runCatching { workerStatus("other", session, emptyList()) }.isFailure)
        assertTrue(runCatching {
            workerStatus("child", session, listOf(permission.copy(session_id = "other")))
        }.isFailure)
    }

    @Test fun neverEscalatesOneTimeApproval() {
        assertEquals("once", permission.once(true))
        assertEquals("deny", permission.once(false))
        val persistent = permission.copy(options = permission.options.take(1))
        assertTrue(runCatching { persistent.once(true) }.isFailure)
        assertEquals("cancelled", persistent.once(false))
    }
}
