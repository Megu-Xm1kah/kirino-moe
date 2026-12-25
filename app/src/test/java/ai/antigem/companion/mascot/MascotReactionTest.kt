package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotReactionTest {
    private val manifest: MascotManifest = parse(APPROVED_MANIFEST)

    private val idleOnlyManifest: MascotManifest = parse(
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

    @Test
    fun approvedManifestDeclaresAllSupportedReactionStates() {
        assertEquals(
            listOf("idle", "drag", "landing", "thinking", "working", "waiting", "success", "error", "approval"),
            manifest.states.keys.toList(),
        )
        assertEquals(9, manifest.states.size)

        for (state in listOf("thinking", "working", "waiting", "approval")) {
            assertTrue("$state should be ongoing", MascotReaction.isOngoingState(state))
            assertTrue("$state should loop", manifest.states.getValue(state).loop)
            assertFalse("$state should not be one-shot", MascotReaction.isOneShotState(state))
        }
        for (state in listOf("success", "error")) {
            assertTrue("$state should be one-shot", MascotReaction.isOneShotState(state))
            assertFalse("$state should not loop", manifest.states.getValue(state).loop)
            assertFalse("$state should not be ongoing", MascotReaction.isOngoingState(state))
        }
        assertTrue(MascotReaction.isOngoingState("idle"))
        assertFalse(MascotReaction.isOngoingState("drag"))
        assertFalse(MascotReaction.isOngoingState("landing"))
        assertFalse(MascotReaction.isOneShotState("drag"))
        assertFalse(MascotReaction.isOneShotState("landing"))
    }

    @Test
    fun defaultActivityIsIdleWithNoEvent() {
        val activity = MascotActivity()
        assertEquals(MascotStates.IDLE, activity.ongoing)
        assertNull(activity.event)
        assertEquals(MascotActivity.Idle, activity)
    }

    @Test
    fun ongoingStateSupportsAllApprovedStatesAndFallsBackToIdle() {
        for (state in listOf("idle", "thinking", "working", "waiting", "approval")) {
            assertEquals(state, MascotReaction.ongoingState(state, manifest))
        }
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("success", manifest))
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("error", manifest))
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("drag", manifest))
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("landing", manifest))
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("unknown", manifest))
        assertEquals(MascotStates.IDLE, MascotReaction.ongoingState("thinking", idleOnlyManifest))
    }

    @Test
    fun pendingEventRequiresStrictlyNewerIdAndSupportedOneShot() {
        val success = MascotEvent(1L, MascotStates.SUCCESS)
        val error = MascotEvent(2L, MascotStates.ERROR)

        assertEquals(
            success,
            MascotReaction.pendingEvent(
                MascotActivity(event = success),
                MascotReaction.NO_EVENT_ID,
                manifest,
            ),
        )
        assertNull(
            MascotReaction.pendingEvent(
                MascotActivity(event = success),
                1L,
                manifest,
            ),
        )
        assertNull(
            MascotReaction.pendingEvent(
                MascotActivity(event = MascotEvent(0L, MascotStates.SUCCESS)),
                1L,
                manifest,
            ),
        )
        assertEquals(
            error,
            MascotReaction.pendingEvent(
                MascotActivity(event = error),
                1L,
                manifest,
            ),
        )
        assertNull(
            MascotReaction.pendingEvent(
                MascotActivity(event = MascotEvent(2L, MascotStates.THINKING)),
                MascotReaction.NO_EVENT_ID,
                manifest,
            ),
        )
        assertNull(
            MascotReaction.pendingEvent(
                MascotActivity(event = success),
                MascotReaction.NO_EVENT_ID,
                idleOnlyManifest,
            ),
        )
    }

    @Test
    fun reduceShowsOngoingStateByDefault() {
        for (state in listOf("idle", "thinking", "working", "waiting", "approval")) {
            val snapshot = MascotReaction.reduce(
                manifest = manifest,
                activity = MascotActivity(ongoing = state),
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
            )
            assertEquals(state, snapshot.state)
            assertNull(snapshot.playingEvent)
            assertEquals(MascotReaction.NO_EVENT_ID, snapshot.lastConsumedEventId)
        }
    }

    @Test
    fun oneShotPlaysOnceThenResumesLatestOngoingState() {
        val success = MascotEvent(1L, MascotStates.SUCCESS)
        val activity = MascotActivity(ongoing = MascotStates.WORKING, event = success)

        val start = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
        )
        assertEquals(MascotStates.SUCCESS, start.state)
        assertEquals(success, start.playingEvent)
        assertEquals(1L, start.lastConsumedEventId)

        // While playing, a recomposition with the same event keeps the one-shot state.
        val whilePlaying = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = false,
            landing = false,
            playingEvent = start.playingEvent,
            lastConsumedEventId = start.lastConsumedEventId,
            motionAllowed = true,
        )
        assertEquals(MascotStates.SUCCESS, whilePlaying.state)
        assertEquals(success, whilePlaying.playingEvent)
        assertEquals(1L, whilePlaying.lastConsumedEventId)

        // After the one-shot finishes the same event id must not replay; latest ongoing resumes.
        val afterFinish = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.THINKING, event = success),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = 1L,
            motionAllowed = true,
        )
        assertEquals(MascotStates.THINKING, afterFinish.state)
        assertNull(afterFinish.playingEvent)
        assertEquals(1L, afterFinish.lastConsumedEventId)
    }

    @Test
    fun dragAndLandingTakePrecedenceThenLatestOngoingResumes() {
        val success = MascotEvent(1L, MascotStates.SUCCESS)
        val activity = MascotActivity(ongoing = MascotStates.APPROVAL, event = success)

        val dragging = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = true,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
        )
        assertEquals(MascotStates.DRAG, dragging.state)
        assertNull(dragging.playingEvent)
        assertEquals(MascotReaction.NO_EVENT_ID, dragging.lastConsumedEventId)

        val landing = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = false,
            landing = true,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
        )
        assertEquals(MascotStates.LANDING, landing.state)
        assertNull(landing.playingEvent)
        assertEquals(MascotReaction.NO_EVENT_ID, landing.lastConsumedEventId)

        // Landing finished: the pending one-shot plays once, then the latest ongoing state resumes.
        val afterLanding = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.WAITING, event = success),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
        )
        assertEquals(MascotStates.SUCCESS, afterLanding.state)
        assertEquals(success, afterLanding.playingEvent)
        assertEquals(1L, afterLanding.lastConsumedEventId)

        val afterOneShot = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.WAITING, event = success),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = 1L,
            motionAllowed = true,
        )
        assertEquals(MascotStates.WAITING, afterOneShot.state)
        assertNull(afterOneShot.playingEvent)
        assertEquals(1L, afterOneShot.lastConsumedEventId)
    }

    @Test
    fun reducedMotionSkipsAndConsumesEventWithoutReplay() {
        val error = MascotEvent(5L, MascotStates.ERROR)
        val activity = MascotActivity(ongoing = MascotStates.WORKING, event = error)

        val skipped = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = false,
        )
        assertEquals(MascotStates.WORKING, skipped.state)
        assertNull(skipped.playingEvent)
        assertEquals(5L, skipped.lastConsumedEventId)

        // Motion comes back: the skipped event must not replay.
        val resumed = MascotReaction.reduce(
            manifest = manifest,
            activity = activity,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = skipped.lastConsumedEventId,
            motionAllowed = true,
        )
        assertEquals(MascotStates.WORKING, resumed.state)
        assertNull(resumed.playingEvent)
        assertEquals(5L, resumed.lastConsumedEventId)
    }

    @Test
    fun playingEventStopsWhenMotionIsDisabled() {
        val success = MascotEvent(3L, MascotStates.SUCCESS)
        val snapshot = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.THINKING, event = success),
            dragging = false,
            landing = false,
            playingEvent = success,
            lastConsumedEventId = 3L,
            motionAllowed = false,
        )
        assertEquals(MascotStates.THINKING, snapshot.state)
        assertNull(snapshot.playingEvent)
        assertEquals(3L, snapshot.lastConsumedEventId)
    }

    @Test
    fun eventArrivingWhileAnotherOneShotPlaysWaitsItsTurn() {
        val first = MascotEvent(1L, MascotStates.SUCCESS)
        val second = MascotEvent(2L, MascotStates.ERROR)

        val duringFirst = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.WORKING, event = second),
            dragging = false,
            landing = false,
            playingEvent = first,
            lastConsumedEventId = 1L,
            motionAllowed = true,
        )
        assertEquals(MascotStates.SUCCESS, duringFirst.state)
        assertEquals(first, duringFirst.playingEvent)
        assertEquals(1L, duringFirst.lastConsumedEventId)

        val afterFirst = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity(ongoing = MascotStates.WORKING, event = second),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = 1L,
            motionAllowed = true,
        )
        assertEquals(MascotStates.ERROR, afterFirst.state)
        assertEquals(second, afterFirst.playingEvent)
        assertEquals(2L, afterFirst.lastConsumedEventId)
    }

    @Test
    fun unsupportedManifestFallsBackToIdleWithoutStartingEvent() {
        val snapshot = MascotReaction.reduce(
            manifest = idleOnlyManifest,
            activity = MascotActivity(
                ongoing = MascotStates.THINKING,
                event = MascotEvent(1L, MascotStates.SUCCESS),
            ),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
        )
        assertEquals(MascotStates.IDLE, snapshot.state)
        assertNull(snapshot.playingEvent)
    }

    @Test
    fun restingPosturesSelectPeekSitSleepAndFallbackWhenMissing() {
        val fullManifest = parse(FULL_MANIFEST)

        assertEquals(
            MascotStates.PEEK,
            MascotReaction.reduce(
                manifest = fullManifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.PEEK_LEFT,
            ).state,
        )
        assertEquals(
            MascotStates.PEEK,
            MascotReaction.reduce(
                manifest = fullManifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.PEEK_RIGHT,
            ).state,
        )
        assertEquals(
            MascotStates.SIT,
            MascotReaction.reduce(
                manifest = fullManifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.COMPOSER_PERCH,
            ).state,
        )
        assertEquals(
            MascotStates.SLEEP,
            MascotReaction.reduce(
                manifest = fullManifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.FREE,
                sleeping = true,
            ).state,
        )

        // Older v1 manifests without peek/sit/sleep fall back cleanly to idle.
        assertEquals(
            MascotStates.IDLE,
            MascotReaction.reduce(
                manifest = manifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.PEEK_LEFT,
            ).state,
        )
        assertEquals(
            MascotStates.IDLE,
            MascotReaction.reduce(
                manifest = manifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.COMPOSER_PERCH,
            ).state,
        )
        assertEquals(
            MascotStates.IDLE,
            MascotReaction.reduce(
                manifest = manifest,
                activity = MascotActivity.Idle,
                dragging = false,
                landing = false,
                playingEvent = null,
                lastConsumedEventId = MascotReaction.NO_EVENT_ID,
                motionAllowed = true,
                dockState = MascotDockState.FREE,
                sleeping = true,
            ).state,
        )
    }

    @Test
    fun petTakesPrecedenceOverExternalActivityAndReturnsToDockedState() {
        val fullManifest = parse(FULL_MANIFEST)
        val success = MascotEvent(1L, MascotStates.SUCCESS)
        val activity = MascotActivity(ongoing = MascotStates.THINKING, event = success)

        // Pet wins over ongoing/pending external events and holds the event pending.
        val duringPet = MascotReaction.reduce(
            manifest = fullManifest,
            activity = activity,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            petting = true,
            dockState = MascotDockState.COMPOSER_PERCH,
        )
        assertEquals(MascotStates.PET, duringPet.state)
        assertNull(duringPet.playingEvent)
        assertEquals(MascotReaction.NO_EVENT_ID, duringPet.lastConsumedEventId)

        // Drag still beats pet.
        val dragBeatsPet = MascotReaction.reduce(
            manifest = fullManifest,
            activity = activity,
            dragging = true,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            petting = true,
            dockState = MascotDockState.COMPOSER_PERCH,
        )
        assertEquals(MascotStates.DRAG, dragBeatsPet.state)

        // Once pet finishes with idle activity, perched mascot returns to sit.
        val afterPet = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            petting = false,
            dockState = MascotDockState.COMPOSER_PERCH,
        )
        assertEquals(MascotStates.SIT, afterPet.state)

        // External ongoing state overrides resting posture when not petting.
        val activeOverridesRest = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity(ongoing = MascotStates.APPROVAL),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            dockState = MascotDockState.PEEK_LEFT,
            sleeping = true,
        )
        assertEquals(MascotStates.APPROVAL, activeOverridesRest.state)

        // Without pet in the manifest, petting falls back cleanly to idle/ongoing.
        val missingPet = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            petting = true,
        )
        assertEquals(MascotStates.IDLE, missingPet.state)
    }

    @Test
    fun wavePlaysOnIdleGreetingAndYieldsToActiveStatesOrReducedMotion() {
        val fullManifest = parse(FULL_MANIFEST)

        // Initial mount wave plays when idle and motion is allowed.
        val waving = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            waving = true,
        )
        assertEquals(MascotStates.WAVE, waving.state)

        // Reduced motion skips wave and falls back to resting state.
        val reducedMotionWave = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = false,
            waving = true,
        )
        assertEquals(MascotStates.IDLE, reducedMotionWave.state)

        // Ongoing external activity takes precedence over wave.
        val ongoingBeatsWave = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity(ongoing = MascotStates.THINKING),
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            waving = true,
        )
        assertEquals(MascotStates.THINKING, ongoingBeatsWave.state)

        // Pack without wave falls back cleanly to idle.
        val missingWave = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            waving = true,
        )
        assertEquals(MascotStates.IDLE, missingWave.state)
    }

    @Test
    fun surprisedBeatsLandingAndExternalEventsButYieldsToDragAndFallbacks() {
        val fullManifest = parse(FULL_MANIFEST)
        val success = MascotEvent(7L, MascotStates.SUCCESS)
        val activity = MascotActivity(ongoing = MascotStates.WORKING, event = success)

        // Surprised wins over landing, pet, external one-shots, ongoing activity, and wave.
        val duringSurprised = MascotReaction.reduce(
            manifest = fullManifest,
            activity = activity,
            dragging = false,
            landing = true,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            petting = true,
            surprised = true,
            waving = true,
        )
        assertEquals(MascotStates.SURPRISED, duringSurprised.state)
        assertNull(duringSurprised.playingEvent)
        assertEquals(MascotReaction.NO_EVENT_ID, duringSurprised.lastConsumedEventId)

        // Active drag still beats surprised.
        val dragBeatsSurprised = MascotReaction.reduce(
            manifest = fullManifest,
            activity = activity,
            dragging = true,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            surprised = true,
        )
        assertEquals(MascotStates.DRAG, dragBeatsSurprised.state)

        // Reduced motion skips surprised.
        val reducedMotionSurprised = MascotReaction.reduce(
            manifest = fullManifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = false,
            surprised = true,
        )
        assertEquals(MascotStates.IDLE, reducedMotionSurprised.state)

        // Pack without surprised falls back cleanly to idle/ongoing.
        val missingSurprised = MascotReaction.reduce(
            manifest = manifest,
            activity = MascotActivity.Idle,
            dragging = false,
            landing = false,
            playingEvent = null,
            lastConsumedEventId = MascotReaction.NO_EVENT_ID,
            motionAllowed = true,
            surprised = true,
        )
        assertEquals(MascotStates.IDLE, missingSurprised.state)
    }

    private fun parse(raw: String): MascotManifest {
        val result = MascotManifest.parse(raw)
        assertTrue("manifest should parse: $result", result is MascotManifestResult.Valid)
        return (result as MascotManifestResult.Valid).manifest
    }

    companion object {
        /** gemini/art commit 0f2ab3f2: app/src/main/assets/companions/gemini-chan/manifest.json */
        val APPROVED_MANIFEST = """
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
                "landing": {"sheet": "landing.png", "frames": 4, "fps": 10, "loop": false},
                "thinking": {"sheet": "thinking.png", "frames": 4, "fps": 8, "loop": true},
                "working": {"sheet": "working.png", "frames": 4, "fps": 8, "loop": true},
                "waiting": {"sheet": "waiting.png", "frames": 4, "fps": 8, "loop": true},
                "success": {"sheet": "success.png", "frames": 4, "fps": 8, "loop": false},
                "error": {"sheet": "error.png", "frames": 4, "fps": 8, "loop": false},
                "approval": {"sheet": "approval.png", "frames": 4, "fps": 8, "loop": true}
              }
            }
        """.trimIndent()

        /** Manifest including the optional peek, sit, pet, and sleep states. */
        val FULL_MANIFEST = """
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
                "landing": {"sheet": "landing.png", "frames": 4, "fps": 10, "loop": false},
                "thinking": {"sheet": "thinking.png", "frames": 4, "fps": 8, "loop": true},
                "working": {"sheet": "working.png", "frames": 4, "fps": 8, "loop": true},
                "waiting": {"sheet": "waiting.png", "frames": 4, "fps": 8, "loop": true},
                "success": {"sheet": "success.png", "frames": 4, "fps": 8, "loop": false},
                "error": {"sheet": "error.png", "frames": 4, "fps": 8, "loop": false},
                "approval": {"sheet": "approval.png", "frames": 4, "fps": 8, "loop": true},
                "peek": {"sheet": "peek.png", "frames": 4, "fps": 6, "loop": true},
                "sit": {"sheet": "sit.png", "frames": 4, "fps": 6, "loop": true},
                "pet": {"sheet": "pet.png", "frames": 4, "fps": 8, "loop": false},
                "sleep": {"sheet": "sleep.png", "frames": 4, "fps": 5, "loop": true},
                "wave": {"sheet": "wave.png", "frames": 4, "fps": 7, "loop": false, "holdMs": 1400},
                "surprised": {"sheet": "surprised.png", "frames": 4, "fps": 9, "loop": false, "holdMs": 900}
              }
            }
        """.trimIndent()
    }
}
