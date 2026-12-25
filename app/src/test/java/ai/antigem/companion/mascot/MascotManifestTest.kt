package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotManifestTest {
    @Test
    fun parsesGeminiChanManifest() {
        val result = MascotManifest.parse(MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        assertTrue(result is MascotManifestResult.Valid)
        val manifest = (result as MascotManifestResult.Valid).manifest
        assertEquals(1, manifest.version)
        assertEquals("gemini-chan", manifest.id)
        assertEquals(128, manifest.frameWidth)
        assertEquals(128, manifest.frameHeight)
        assertEquals(64, manifest.anchorX)
        assertEquals(120, manifest.anchorY)
        assertEquals(listOf("idle", "drag", "landing"), manifest.states.keys.toList())

        val idle = manifest.states.getValue("idle")
        assertEquals("idle.png", idle.sheet)
        assertEquals(4, idle.frames)
        assertEquals(8, idle.fps)
        assertTrue(idle.loop)

        val landing = manifest.states.getValue("landing")
        assertEquals("landing.png", landing.sheet)
        assertEquals(4, landing.frames)
        assertEquals(10, landing.fps)
        assertFalse(landing.loop)

        assertEquals("idle", manifest.resolve("missing").name)
        assertEquals("drag", manifest.resolve("drag").name)
        assertEquals("idle", manifest.effectiveStateName("missing"))
        assertTrue(manifest.hasState("drag"))
        assertFalse(manifest.hasState("missing"))
    }

    @Test
    fun rejectsUnsupportedVersion() {
        val result = MascotManifest.parse(manifestWith("\"version\": 1", "\"version\": 2"))
        assertInvalidWith(result, MascotManifestErrorCode.UNSUPPORTED_VERSION)
    }

    @Test
    fun rejectsMissingIdle() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 128, "frameHeight": 128,
              "anchorX": 64, "anchorY": 120,
              "states": {"drag": {"sheet": "drag.png", "frames": 4, "fps": 8, "loop": true}}
            }
            """.trimIndent(),
        )
        assertInvalidWith(result, MascotManifestErrorCode.MISSING_IDLE_STATE)
    }

    @Test
    fun rejectsUnsafeSheetNames() {
        val bad = listOf("../idle.png", "sub/idle.png", "sub\\\\idle.png", "idle.jpg", ".png", "..png", "idle..png", "")
        for (sheet in bad) {
            val json = """
                {
                  "version": 1, "id": "gemini-chan", "frameWidth": 128, "frameHeight": 128,
                  "anchorX": 64, "anchorY": 120,
                  "states": {"idle": {"sheet": "$sheet", "frames": 4, "fps": 8, "loop": true}}
                }
            """.trimIndent()
            val result = MascotManifest.parse(json)
            assertTrue("sheet \"$sheet\" should be rejected, got $result", result is MascotManifestResult.Invalid)
            val codes = (result as MascotManifestResult.Invalid).errors.map { it.code }
            assertTrue("sheet \"$sheet\" codes: $codes", MascotManifestErrorCode.UNSAFE_SHEET_NAME in codes)
        }
        assertTrue(MascotManifest.isSafeSheetName("idle.png"))
        assertTrue(MascotManifest.isSafeSheetName("Gemini-Chan_01.png"))
        assertFalse(MascotManifest.isSafeSheetName("../idle.png"))
    }

    @Test
    fun rejectsBadNumbersAndLoop() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 0, "frameHeight": 128,
              "anchorX": 64, "anchorY": 129,
              "states": {"idle": {"sheet": "idle.png", "frames": 0, "fps": 121, "loop": "yes"}}
            }
            """.trimIndent(),
        )
        assertTrue(result is MascotManifestResult.Invalid)
        val codes = (result as MascotManifestResult.Invalid).errors.map { it.code }.toSet()
        assertTrue(MascotManifestErrorCode.INVALID_FRAME_WIDTH in codes)
        assertTrue(MascotManifestErrorCode.INVALID_ANCHOR_Y in codes)
        assertTrue(MascotManifestErrorCode.INVALID_FRAMES in codes)
        assertTrue(MascotManifestErrorCode.INVALID_FPS in codes)
        assertTrue(MascotManifestErrorCode.INVALID_LOOP in codes)
    }

    @Test
    fun rejectsStripWiderThanLimit() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 4096, "frameHeight": 128,
              "anchorX": 64, "anchorY": 120,
              "states": {"idle": {"sheet": "idle.png", "frames": 16, "fps": 8, "loop": true}}
            }
            """.trimIndent(),
        )
        assertInvalidWith(result, MascotManifestErrorCode.STRIP_TOO_WIDE)
    }

    @Test
    fun rejectsMalformedJsonAndNonObjectRoot() {
        assertInvalidWith(MascotManifest.parse("{not json"), MascotManifestErrorCode.INVALID_JSON)
        assertInvalidWith(MascotManifest.parse("[]"), MascotManifestErrorCode.NOT_AN_OBJECT)
    }

    @Test
    fun rejectsStringsWhereIntegersAreRequired() {
        val result = MascotManifest.parse(manifestWith("\"fps\": 8", "\"fps\": \"8\""))
        assertInvalidWith(result, MascotManifestErrorCode.INVALID_FPS)
    }

    @Test
    fun ignoresUnknownFields() {
        val result = MascotManifest.parse(
            manifestWith("\"version\": 1", "\"version\": 1, \"future\": {\"x\": 1}"),
        )
        assertTrue(result is MascotManifestResult.Valid)
    }

    @Test
    fun parsesOptionalPeekSitPetSleepStates() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1,
              "id": "gemini-chan",
              "frameWidth": 128,
              "frameHeight": 128,
              "anchorX": 64,
              "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "peek": {"sheet": "peek.png", "frames": 4, "fps": 6, "loop": true},
                "sit": {"sheet": "sit.png", "frames": 4, "fps": 6, "loop": true},
                "pet": {"sheet": "pet.png", "frames": 4, "fps": 8, "loop": false},
                "sleep": {"sheet": "sleep.png", "frames": 4, "fps": 5, "loop": true}
              }
            }
            """.trimIndent(),
        )
        assertTrue(result is MascotManifestResult.Valid)
        val manifest = (result as MascotManifestResult.Valid).manifest

        val peek = manifest.states.getValue(MascotStates.PEEK)
        assertEquals("peek.png", peek.sheet)
        assertEquals(4, peek.frames)
        assertEquals(6, peek.fps)
        assertTrue(peek.loop)

        val sit = manifest.states.getValue(MascotStates.SIT)
        assertEquals("sit.png", sit.sheet)
        assertEquals(4, sit.frames)
        assertEquals(6, sit.fps)
        assertTrue(sit.loop)

        val pet = manifest.states.getValue(MascotStates.PET)
        assertEquals("pet.png", pet.sheet)
        assertEquals(4, pet.frames)
        assertEquals(8, pet.fps)
        assertFalse(pet.loop)

        val sleep = manifest.states.getValue(MascotStates.SLEEP)
        assertEquals("sleep.png", sleep.sheet)
        assertEquals(4, sleep.frames)
        assertEquals(5, sleep.fps)
        assertTrue(sleep.loop)
    }

    @Test
    fun parsesOptionalWaveAndSurprisedStates() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1,
              "id": "gemini-chan",
              "frameWidth": 128,
              "frameHeight": 128,
              "anchorX": 64,
              "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "wave": {"sheet": "wave.png", "frames": 4, "fps": 7, "loop": false, "holdMs": 1400},
                "surprised": {"sheet": "surprised.png", "frames": 4, "fps": 9, "loop": false, "holdMs": 900}
              }
            }
            """.trimIndent(),
        )
        assertTrue(result is MascotManifestResult.Valid)
        val manifest = (result as MascotManifestResult.Valid).manifest

        val wave = manifest.states.getValue(MascotStates.WAVE)
        assertEquals("wave.png", wave.sheet)
        assertEquals(4, wave.frames)
        assertEquals(7, wave.fps)
        assertFalse(wave.loop)
        assertEquals(1400, wave.holdMs)

        val surprised = manifest.states.getValue(MascotStates.SURPRISED)
        assertEquals("surprised.png", surprised.sheet)
        assertEquals(4, surprised.frames)
        assertEquals(9, surprised.fps)
        assertFalse(surprised.loop)
        assertEquals(900, surprised.holdMs)
    }

    @Test
    fun parsesOptionalRandomInteractions() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 128, "frameHeight": 128,
              "anchorX": 64, "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "happy_jump": {"sheet": "happy_jump.png", "frames": 8, "fps": 10, "loop": false, "holdMs": 1000},
                "twirl": {"sheet": "twirl.png", "frames": 8, "fps": 10, "loop": false, "holdMs": 1000},
                "giggle": {"sheet": "giggle.png", "frames": 8, "fps": 9, "loop": false, "holdMs": 1100}
              }
            }
            """.trimIndent(),
        )
        val manifest = (result as MascotManifestResult.Valid).manifest
        for (name in listOf(MascotStates.HAPPY_JUMP, MascotStates.TWIRL, MascotStates.GIGGLE)) {
            val state = manifest.states.getValue(name)
            assertEquals("$name.png", state.sheet)
            assertEquals(8, state.frames)
            assertEquals(if (name == MascotStates.GIGGLE) 9 else 10, state.fps)
            assertEquals(if (name == MascotStates.GIGGLE) 1100 else 1000, state.holdMs)
            assertFalse(state.loop)
            assertTrue(name in MascotStates.ONE_SHOT)
        }
        assertTrue(manifest.randomInteraction() in MascotStates.RANDOM_INTERACTIONS)
    }

    @Test
    fun parsesOptionalImpactReactions() {
        val result = MascotManifest.parse(
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 128, "frameHeight": 128,
              "anchorX": 64, "anchorY": 120,
              "states": {
                "idle": {"sheet": "idle.png", "frames": 4, "fps": 8, "loop": true},
                "dizzy": {"sheet": "dizzy.png", "frames": 8, "fps": 9, "loop": true, "holdMs": 1800},
                "angry": {"sheet": "angry.png", "frames": 8, "fps": 9, "loop": true, "holdMs": 2200}
              }
            }
            """.trimIndent(),
        )
        val manifest = (result as MascotManifestResult.Valid).manifest
        for ((name, hold) in mapOf(MascotStates.DIZZY to 1800, MascotStates.ANGRY to 2200)) {
            val state = manifest.states.getValue(name)
            assertEquals("$name.png", state.sheet)
            assertEquals(8, state.frames)
            assertEquals(9, state.fps)
            assertTrue(state.loop)
            assertEquals(hold, state.holdMs)
        }
        assertEquals(MascotStates.DIZZY, manifest.impactState(dizzy = true, angry = false))
        assertEquals(MascotStates.ANGRY, manifest.impactState(dizzy = true, angry = true))
    }

    @Test
    fun v1ManifestWithoutOptionalPostureStatesRemainsValidAndFallsBackToIdle() {
        val result = MascotManifest.parse(MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        assertTrue(result is MascotManifestResult.Valid)
        val manifest = (result as MascotManifestResult.Valid).manifest

        assertEquals(MascotStates.IDLE, manifest.randomInteraction())
        assertEquals(null, manifest.impactState(dizzy = true, angry = true))
        for (state in listOf(
            MascotStates.DIZZY,
            MascotStates.ANGRY,
            MascotStates.PEEK,
            MascotStates.SIT,
            MascotStates.PET,
            MascotStates.SLEEP,
            MascotStates.WAVE,
            MascotStates.SURPRISED,
            MascotStates.HAPPY_JUMP,
            MascotStates.TWIRL,
            MascotStates.GIGGLE,
        )) {
            assertFalse("$state should be absent in legacy v1 pack", manifest.hasState(state))
            assertEquals(MascotStates.IDLE, manifest.effectiveStateName(state))
            assertEquals(MascotStates.IDLE, manifest.resolve(state).name)
        }
    }

    private fun manifestWith(from: String, to: String): String {
        val base = MascotPlaybackTest.GEMINI_CHAN_MANIFEST
        assertTrue("base manifest must contain $from", base.contains(from))
        return base.replace(from, to)
    }

    private fun assertInvalidWith(result: MascotManifestResult, code: MascotManifestErrorCode) {
        assertTrue("expected invalid ($code), got $result", result is MascotManifestResult.Invalid)
        val codes = (result as MascotManifestResult.Invalid).errors.map { it.code }
        assertTrue("expected $code in $codes", code in codes)
    }
}
