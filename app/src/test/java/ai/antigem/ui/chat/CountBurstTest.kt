package ai.antigem.ui.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class CountBurstTest {
    @Test fun restoredAndStreamingCountsDoNotStartOrExtendFeedback() {
        val restored = CountBurst(17)
        assertEquals(0, restored.observe(17, 100).delta)
        val raised = restored.observe(18, 200)
        assertEquals(raised, raised.observe(18, 799))
        assertEquals(CountBurst(18), raised.observe(18, 800))
        assertEquals(1, raised.observe(19, 800).delta)
    }

    @Test fun incrementsAccumulateIndependentlyUntilQuiet() {
        val tools = CountBurst(4).observe(5, 0)
        val thoughts = CountBurst(1).observe(3, 50)
        assertEquals(1, tools.delta)
        val more = tools.observe(7, 500)
        assertEquals(3, more.observe(7, 1099).delta)
        assertEquals(0, more.observe(7, 1100).delta)
        assertEquals(2, thoughts.delta)
        assertEquals(0, thoughts.observe(3, 650).delta)
    }

    @Test fun decreaseClearsPendingIncrements() {
        val reset = CountBurst(8).observe(10, 10).observe(0, 20)
        assertEquals(CountBurst(0), reset)
        assertEquals(1, reset.observe(1, 30).delta)
    }
}
