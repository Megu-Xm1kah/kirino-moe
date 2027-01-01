package ai.antigem.data.local

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class LocalBridgeReadinessTest {
    @Test fun retriesSlowListenerWithBoundedBackoff() = runBlocking {
        var attempts = 0
        val pauses = mutableListOf<Long>()
        assertTrue(awaitLocalBridge({ ++attempts == 12 }, { pauses.add(it) }))
        assertEquals(11, pauses.size)
        assertEquals(listOf(100L, 200L, 400L, 800L, 1000L), pauses.take(5))
        assertTrue(pauses.all { it <= 1000L })
    }

    @Test fun permanentRefusalStops() = runBlocking {
        var attempts = 0
        assertFalse(awaitLocalBridge({ attempts++; false }, {}))
        assertEquals(32, attempts)
    }

    @Test fun cancellationStopsPolling() = runBlocking {
        var attempts = 0
        try {
            awaitLocalBridge({ attempts++; false }, { throw CancellationException("stopped") })
            fail("poll continued")
        } catch (_: CancellationException) {
            assertEquals(1, attempts)
        }
    }
}
