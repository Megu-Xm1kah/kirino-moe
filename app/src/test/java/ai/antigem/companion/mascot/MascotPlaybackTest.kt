package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotPlaybackTest {
    private fun manifest(raw: String = GEMINI_CHAN_MANIFEST): MascotManifest {
        val result = MascotManifest.parse(raw)
        assertTrue("manifest should parse: $result", result is MascotManifestResult.Valid)
        return (result as MascotManifestResult.Valid).manifest
    }

    @Test
    fun idleLoopsAtEightFps() {
        val m = manifest()
        assertEquals("idle", MascotPlayback.frameAt(m, "idle", 0L).state)
        assertEquals(0, MascotPlayback.frameAt(m, "idle", 0L).frame)
        assertEquals(0, MascotPlayback.frameAt(m, "idle", 124L).frame)
        assertEquals(1, MascotPlayback.frameAt(m, "idle", 125L).frame)
        assertEquals(2, MascotPlayback.frameAt(m, "idle", 250L).frame)
        assertEquals(3, MascotPlayback.frameAt(m, "idle", 375L).frame)
        assertEquals(3, MascotPlayback.frameAt(m, "idle", 499L).frame)
        assertEquals(0, MascotPlayback.frameAt(m, "idle", 500L).frame)
        assertEquals(1, MascotPlayback.frameAt(m, "idle", 625L).frame)
        val frame = MascotPlayback.frameAt(m, "idle", 500L)
        assertFalse(frame.finished)
        assertTrue(frame.loop)
    }

    @Test
    fun dragLoopsAtEightFps() {
        val m = manifest()
        val frame = MascotPlayback.frameAt(m, "drag", 375L)
        assertEquals("drag", frame.state)
        assertEquals(3, frame.frame)
        assertFalse(frame.finished)
        assertEquals(0, MascotPlayback.frameAt(m, "drag", 500L).frame)
    }

    @Test
    fun landingIsNonLoopingClampsAndFinishes() {
        val m = manifest()
        assertEquals(0, MascotPlayback.frameAt(m, "landing", 0L).frame)
        assertEquals(0, MascotPlayback.frameAt(m, "landing", 99L).frame)
        assertEquals(1, MascotPlayback.frameAt(m, "landing", 100L).frame)
        assertEquals(2, MascotPlayback.frameAt(m, "landing", 200L).frame)
        assertEquals(3, MascotPlayback.frameAt(m, "landing", 300L).frame)
        assertEquals(3, MascotPlayback.frameAt(m, "landing", 399L).frame)
        assertFalse(MascotPlayback.frameAt(m, "landing", 399L).finished)

        val finished = MascotPlayback.frameAt(m, "landing", 400L)
        assertEquals("landing", finished.state)
        assertEquals(3, finished.frame)
        assertTrue(finished.finished)
        assertFalse(finished.loop)

        val clamped = MascotPlayback.frameAt(m, "landing", 10_000L)
        assertEquals(3, clamped.frame)
        assertTrue(clamped.finished)
    }

    @Test
    fun landingReturnsToIdleAfterFinishing() {
        val m = manifest()
        assertEquals("idle", MascotPlayback.nextStateAfterFinish(m, "landing"))
        assertEquals("idle", MascotPlayback.nextStateAfterFinish(m, "drag"))
    }

    @Test
    fun unsupportedStateFallsBackToIdle() {
        val m = manifest()
        val frame = MascotPlayback.frameAt(m, "sleep", 125L)
        assertEquals("sleep", frame.requestedState)
        assertEquals("idle", frame.state)
        assertEquals(1, frame.frame)
        assertEquals(4, frame.frames)
        assertEquals(8, frame.fps)
        assertTrue(frame.loop)

        assertEquals("idle", MascotPlayback.effectiveStateName(m, "sleep"))
        assertEquals("idle", MascotPlayback.stateFor(m, "sleep").name)
        assertEquals("drag", MascotPlayback.effectiveStateName(m, "drag"))
        assertEquals("drag", MascotPlayback.stateFor(m, "drag").name)
    }

    @Test
    fun idleOnlyManifestFallsBackForEveryOtherState() {
        val m = manifest(
            """
            {
              "version": 1,
              "id": "gemini-chan",
              "frameWidth": 128,
              "frameHeight": 128,
              "anchorX": 64,
              "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true}
              }
            }
            """.trimIndent(),
        )
        assertEquals("idle", MascotPlayback.effectiveStateName(m, "landing"))
        val frame = MascotPlayback.frameAt(m, "landing", 250L)
        assertEquals("landing", frame.requestedState)
        assertEquals("idle", frame.state)
        assertEquals(2, frame.frame)
        assertFalse(frame.finished)
    }

    @Test
    fun durationAndFrameBoundaries() {
        assertEquals(500L, MascotPlayback.durationMillis(4, 8))
        assertEquals(400L, MascotPlayback.durationMillis(4, 10))
        assertEquals(84L, MascotPlayback.durationMillis(1, 12))

        assertEquals(84L, MascotPlayback.delayUntilNextFrameMillis(0L, 12))
        assertEquals(1L, MascotPlayback.delayUntilNextFrameMillis(83L, 12))
        assertEquals(83L, MascotPlayback.delayUntilNextFrameMillis(84L, 12))
        assertEquals(125L, MascotPlayback.delayUntilNextFrameMillis(0L, 8))
        assertEquals(1L, MascotPlayback.delayUntilNextFrameMillis(124L, 8))
        assertEquals(125L, MascotPlayback.delayUntilNextFrameMillis(125L, 8))
    }

    @Test
    fun elapsedIsClampedToZeroAndFramesStayInRange() {
        val m = manifest()
        val negative = MascotPlayback.frameAt(m, "idle", -250L)
        assertEquals(0L, negative.elapsedMillis)
        assertEquals(0, negative.frame)

        for (elapsed in 0L..2000L step 37L) {
            val frame = MascotPlayback.frameAt(m, "idle", elapsed)
            assertTrue(frame.frame in 0 until frame.frames)
            val landing = MascotPlayback.frameAt(m, "landing", elapsed)
            assertTrue(landing.frame in 0 until landing.frames)
        }
    }

    @Test
    fun degenerateValuesDoNotCrash() {
        assertEquals(0, MascotPlayback.frameIndexAt(100L, frames = 0, fps = 8, loop = true))
        assertEquals(0, MascotPlayback.frameIndexAt(100L, frames = 4, fps = 0, loop = false))
        assertEquals(900L, MascotPlayback.delayUntilNextFrameMillis(100L, fps = 0))
        assertTrue(MascotPlayback.isComplete(1000L, frames = 1, fps = 1, loop = false))
        assertFalse(MascotPlayback.isComplete(1000L, frames = 1, fps = 1, loop = true))
    }

    companion object {
        const val GEMINI_CHAN_MANIFEST = """
            {
              "version": 1,
              "id": "gemini-chan",
              "frameWidth": 128,
              "frameHeight": 128,
              "anchorX": 64,
              "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "drag": {"sheet": "drag.png", "frames": 4, "fps": 8, "loop": true},
                "landing": {"sheet": "landing.png", "frames": 4, "fps": 10, "loop": false}
              }
            }
        """.trimIndent()
    }
}
