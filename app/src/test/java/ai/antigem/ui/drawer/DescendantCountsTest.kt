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
        assertEquals(WorkerCounts(2, 1), descendantCounts(root.id, tree))
        assertEquals(WorkerCounts(), descendantCounts("leaf", tree))
        assertEquals(WorkerCounts(2, 0, 1), descendantCounts(root.id, tree, setOf("root", "b", "filtered")))
    }

    @Test fun countsDeepChainsWithoutRecursiveCalls() {
        val tree = (1..2000).associate { index ->
            (index - 1).toString() to listOf(Conversation(id = index.toString(), isRunning = index % 2 == 0))
        }
        assertEquals(WorkerCounts(2000, 1000), descendantCounts("0", tree))
    }
}
