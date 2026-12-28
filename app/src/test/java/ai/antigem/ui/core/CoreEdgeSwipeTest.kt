package ai.antigem.ui.core

import org.junit.Assert.assertEquals
import org.junit.Test

class CoreEdgeSwipeTest {
    @Test fun zonesRespectDensityAndStartingSide() {
        val zones = ai.antigem.ui.drawer.SwipeZone.values()
        assertEquals(listOf(false, true, true, true, false), zones.map { acceptsSwipe(it, 144f, 600f, 2f) })
        assertEquals(listOf(false, false, false, true, false), zones.map { acceptsSwipe(it, 599f, 600f, 2f) })
        assertEquals(listOf(true, true, true, true, false), zones.map { acceptsSwipe(it, 48f, 600f, 2f) })
    }
    @Test fun releaseRespectsDistanceFlingAndReversal() {
        assertEquals(false, releaseCore(15f, 900f))
        assertEquals(true, releaseCore(20f, 800f))
        assertEquals(false, releaseCore(30f, 100f))
        assertEquals(true, releaseCore(40f, 0f))
        assertEquals(false, releaseCore(80f, -800f))
    }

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
