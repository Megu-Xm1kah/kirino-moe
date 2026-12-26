package ai.antigem.companion.mascot

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Instrumentation coverage for the bundled Gemini Chan pack.
 *
 * Loads the real `gemini/art` pack (`assets/companions/gemini-chan/`, manifest `0f2ab3f2`)
 * through [BundledMascot] and verifies the manifest, the required pilot and activity/reaction
 * states, their dimensions and that every sheet decodes into the sprite set.
 */
@RunWith(AndroidJUnit4::class)
class BundledMascotTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private val expectedStates: Map<String, Triple<Int, Int, Boolean>> = linkedMapOf(
        // state to (frames, fps, loop)
        "idle" to Triple(24, 12, true),
        "idle_fidget" to Triple(24, 12, false),
        "fly" to Triple(16, 12, true),
        "drag" to Triple(8, 10, true),
        "landing" to Triple(8, 12, false),
        "dizzy" to Triple(8, 9, true),
        "angry" to Triple(8, 9, true),
        "peek" to Triple(8, 7, true),
        "sit" to Triple(24, 12, true),
        "thinking" to Triple(8, 8, true),
        "working" to Triple(8, 8, true),
        "waiting" to Triple(4, 8, true),
        "approval" to Triple(4, 8, true),
        "success" to Triple(8, 8, false),
        "pet" to Triple(8, 8, false),
        "wave" to Triple(8, 7, false),
        "surprised" to Triple(8, 9, false),
        "sleep" to Triple(8, 5, true),
        "happy_jump" to Triple(8, 10, false),
        "twirl" to Triple(8, 10, false),
        "giggle" to Triple(8, 9, false),
        "error" to Triple(4, 8, false),
    )

    private fun loadPack(): MascotSpriteSet {
        val result = runBlocking { BundledMascot.load(context, BundledMascot.DEFAULT_PACK_ID) }
        assertTrue("Expected the bundled gemini-chan pack to load, got: $result", result is BundledMascotResult.Ready)
        return (result as BundledMascotResult.Ready).mascot
    }

    @Test
    fun bundledGeminiChanPackValidatesAndDecodesAllStates() {
        val mascot = loadPack()
        val manifest = mascot.manifest

        assertEquals(1, manifest.version)
        assertEquals("gemini-chan", manifest.id)
        assertEquals(128, manifest.frameWidth)
        assertEquals(128, manifest.frameHeight)
        assertEquals(64, manifest.anchorX)
        assertEquals(120, manifest.anchorY)

        for ((stateName, spec) in expectedStates) {
            val state = manifest.states[stateName]
            assertNotNull("Manifest must declare state '$stateName'", state)
            state!!
            assertEquals("frames of $stateName", spec.first, state.frames)
            assertEquals("fps of $stateName", spec.second, state.fps)
            assertEquals("loop of $stateName", spec.third, state.loop)
            assertEquals("sheet of $stateName", "$stateName.png", state.sheet)

            assertTrue(
                "Decoded sprite set must contain state '$stateName'",
                stateName in mascot.availableStates,
            )
            val sheet = mascot.sheetFor(stateName)
            assertNotNull("Sheet for '$stateName' must be decoded", sheet)
            sheet!!
            assertEquals("decoded strip width of $stateName", manifest.frameWidth * state.frames, sheet.width)
            assertEquals("decoded strip height of $stateName", manifest.frameHeight, sheet.height)

            // Playing each state must resolve to itself and never fall back.
            assertEquals(stateName, mascot.stateFor(stateName).name)
            val frame = mascot.frameAt(stateName, 0L)
            assertEquals(stateName, frame.state)
            assertEquals(0, frame.frame)
            assertEquals(state.frames, frame.frames)
        }

        // The manifest has exactly the pilot + activity/reaction states.
        assertEquals(expectedStates.keys, manifest.states.keys)

        // Every decoded sheet is within the decoded-memory budget.
        assertTrue(
            "Decoded memory ${mascot.memoryBytes} exceeds ${BundledMascot.MAX_DECODED_BYTES}",
            mascot.memoryBytes <= BundledMascot.MAX_DECODED_BYTES,
        )
    }

    @Test
    fun bundledPackIsCachedPrivatelyWithAllReferencedFiles() {
        val mascot = loadPack()
        val cacheDir = BundledMascot.cacheDirectory(context, BundledMascot.DEFAULT_PACK_ID)
        assertTrue("Cache directory must exist: ${cacheDir.path}", cacheDir.isDirectory)
        assertTrue(
            "Cache directory must be inside the app cache dir",
            cacheDir.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator),
        )

        val manifestFile = File(cacheDir, MascotManifest.MANIFEST_FILE)
        assertTrue("Cached manifest must exist", manifestFile.isFile)
        assertTrue("Cached manifest must not be empty", manifestFile.length() > 0L)

        for (state in mascot.manifest.states.values) {
            val sheetFile = File(cacheDir, state.sheet)
            assertTrue("Cached sheet must exist: ${sheetFile.path}", sheetFile.isFile)
            assertTrue("Cached sheet must not be empty: ${sheetFile.path}", sheetFile.length() > 0L)
        }

        // Loading the same pack ID again must refresh from assets and stay valid.
        val second = loadPack()
        assertEquals(mascot.manifest, second.manifest)
        assertEquals(mascot.availableStates, second.availableStates)
    }
}
