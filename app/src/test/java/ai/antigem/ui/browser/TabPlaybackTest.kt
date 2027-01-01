package ai.antigem.ui.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabPlaybackTest {
    @Test fun captureRestoresEitherPriorState() {
        for (prior in listOf(true, false)) {
            val state = TabPlayback()
            state.paused = prior
            state.capturing = true
            assertFalse(state.shouldPause)
            state.capturing = false
            assertEquals(prior, state.shouldPause)
        }
    }

    @Test fun stopDuringCaptureIsAppliedOnRelease() {
        val state = TabPlayback()
        state.capturing = true
        state.stopped = true
        state.paused = false
        assertFalse(state.shouldPause)
        state.capturing = false
        assertTrue(state.shouldPause)
    }

    @Test fun activationDuringCaptureSupersedesOldPause() {
        val state = TabPlayback()
        state.paused = true
        state.capturing = true
        state.paused = false
        state.capturing = false
        assertFalse(state.shouldPause)
    }
}
