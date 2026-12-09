package ai.antigem.data.teams.run

import org.junit.Assert.assertEquals
import org.junit.Test

class TurnPhaseTest {
    private val start = 1_000_000L

    private fun phase(running: Boolean = false, approval: Boolean = false, asking: Boolean = false, seen: Boolean = false,
                      idle: Long = 0, now: Long = start, progress: Long = start,
                      grace: Long = 25_000, settle: Long = 1_500, stall: Long = 0) =
        turnPhase(running, approval, asking, seen, idle, now, start, progress, grace, settle, stall)

    @Test fun startingUntilItRunsOrTheGraceEnds() {
        assertEquals(TurnPhase.STARTING, phase(now = start + 10_000))
        assertEquals(TurnPhase.DONE, phase(now = start + 30_000))
    }

    @Test fun approvalsAndQuestionsWait() {
        assertEquals(TurnPhase.NEEDS_APPROVAL, phase(approval = true, now = start + 10 * 60_000))
        assertEquals(TurnPhase.NEEDS_ANSWER, phase(asking = true, now = start + 10 * 60_000))
    }

    @Test fun runningSettlesAfterIdle() {
        assertEquals(TurnPhase.RUNNING, phase(running = true, seen = true))
        assertEquals(TurnPhase.SETTLING, phase(seen = true, now = start + 5_000))
        assertEquals(TurnPhase.DONE, phase(seen = true, idle = start + 3_000, now = start + 5_000))
        // Jarvis has no settle wait
        assertEquals(TurnPhase.DONE, phase(seen = true, settle = 0, now = start + 5_000))
    }

    @Test fun stallsOnlyWhenLimited() {
        assertEquals(TurnPhase.STALLED, phase(running = true, seen = true, now = start + 21 * 60_000, stall = 20 * 60_000))
        assertEquals(TurnPhase.RUNNING, phase(running = true, seen = true, now = start + 21 * 60_000, stall = 0))
    }
}
