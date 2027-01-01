package ai.antigem.ui.drawer

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class DescendantCountsTest {
    @Test fun offlineHubSuppressesOnlyRunningAgyWorkers() {
        val tree = mapOf(
            "root" to listOf(Conversation(id = "agy", agent = AgentKind.AGY, isRunning = true)),
            "agy" to listOf(
                Conversation(id = "codex", agent = AgentKind.CODEX, isRunning = true),
                Conversation(id = "waiting", agent = AgentKind.AGY, isRunning = true)
            )
        )
        val waiting = setOf("waiting")
        assertEquals(WorkerCounts(3, 1, 1), descendantCounts("root", tree, waiting, isHubOnline = false))
        assertEquals(WorkerCounts(3, 2, 1), descendantCounts("root", tree, waiting, isHubOnline = true))
    }

    @Test fun shallowGuidesStayUnchangedThroughTheDepthLimit() {
        val guides = listOf(false, true, false, true)
        for (depth in 0..4) {
            val shallow = guides.take(depth)
            assertEquals(shallow, visibleHistoryGuides(shallow))
        }
    }

    @Test fun deepBranchesKeepOuterRailsInTheirOriginalColumns() {
        val guides = listOf(true, false, true, false, true)
        assertEquals(listOf(true, false, true, true), visibleHistoryGuides(guides))
    }

    @Test fun lastChildKeepsSharedRailForContinuingAncestor() {
        val guides = listOf(false, false, false, true, false, false)
        assertEquals(listOf(false, false, false, true), visibleHistoryGuides(guides))
    }

    @Test fun sharedRailEndsWhenAllFoldedGuidesAreFalse() {
        val guides = listOf(false, true, true, false, false, false)
        assertEquals(listOf(false, true, true, false), visibleHistoryGuides(guides))
    }

    @Test fun deepBranchesKeepIndentWithinFourLevels() {
        assertEquals(0.dp, historyIndent(0))
        assertEquals(96.dp, historyIndent(4))
        assertEquals(historyIndent(4), historyIndent(2000))
    }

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
