package ai.antigem.ui.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreEdgeSwipeTest {
    @Test fun slightOutwardJitterDoesNotCancelAnInwardSwipe() {
        assertEquals(CoreIntent.Wait, coreIntent(-2f, 3f, 8f))
        assertEquals(CoreIntent.Pull, coreIntent(24f, -12f, 8f))
    }

    @Test fun verticalScrollAndHistoryDirectionAreLeftAlone() {
        assertEquals(CoreIntent.Yield, coreIntent(4f, 16f, 8f))
        assertEquals(CoreIntent.Yield, coreIntent(-20f, 1f, 8f))
        assertEquals(CoreIntent.Wait, coreIntent(0f, 0f, 8f))
    }
}
