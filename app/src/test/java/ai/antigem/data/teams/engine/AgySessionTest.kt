package ai.antigem.data.teams.engine

import ai.antigem.data.agent.agy.WorkerStatus
import org.junit.Assert.*
import org.junit.Test

class AgySessionTest {
    @Test fun waitingIsActiveAndNeedsApproval() {
        val snap = teamAgySnapshot(WorkerStatus("waiting", emptyList()), 2, 3)
        assertTrue(snap.running)
        assertTrue(snap.needsApproval)
    }

    @Test fun progressAndFailureAreVisible() {
        val running = WorkerStatus("running", emptyList())
        assertNotEquals(teamAgySnapshot(running, 1, 1).sig, teamAgySnapshot(running, 1, 2).sig)
        val failed = teamAgySnapshot(WorkerStatus("error", emptyList()), 1, 2)
        assertFalse(failed.running)
        assertNotNull(failed.error)
    }
}
