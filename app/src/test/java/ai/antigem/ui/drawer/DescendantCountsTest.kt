package ai.antigem.ui.drawer

import ai.antigem.domain.model.Conversation
import org.junit.Assert.assertEquals
import org.junit.Test

class DescendantCountsTest {
    @Test fun excludesRootAndRepeatedWorkers() {
        val root = Conversation(id = "root", isRunning = true)
        val a = Conversation(id = "a")
        val b = Conversation(id = "b", isRunning = true)
        val tree = mapOf(root.id to listOf(a, b), a.id to listOf(b), b.id to listOf(root))
        assertEquals(2 to 1, descendantCounts(root.id, tree))
        assertEquals(0 to 0, descendantCounts("leaf", tree))
    }

    @Test fun countsDeepChainsWithoutRecursiveCalls() {
        val tree = (1..2000).associate { index ->
            (index - 1).toString() to listOf(Conversation(id = index.toString(), isRunning = index % 2 == 0))
        }
        assertEquals(2000 to 1000, descendantCounts("0", tree))
    }
}
