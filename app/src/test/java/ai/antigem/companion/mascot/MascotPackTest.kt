package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MascotPackTest {
    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun loadsValidThreeStatePackAndResolvesFallback() {
        val dir = tmp.newFolder("gemini-chan")
        writeManifest(dir, MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        writePng(dir, "idle.png", 512, 128)
        writePng(dir, "drag.png", 512, 128)
        writePng(dir, "landing.png", 512, 128)

        val result = MascotPack.load(dir)
        assertTrue("expected Loaded, got $result", result is MascotPackLoadResult.Loaded)
        val pack = (result as MascotPackLoadResult.Loaded).pack
        assertEquals("gemini-chan", pack.manifest.id)

        val idle = pack.resolve("idle")
        assertEquals("idle", idle.requested)
        assertEquals("idle", idle.effectiveName)
        assertEquals(4, idle.state.frames)
        assertEquals(512, idle.sheet.width)
        assertEquals(128, idle.sheet.height)

        val drag = pack.resolve("drag")
        assertEquals("drag", drag.effectiveName)
        assertEquals(512, drag.sheet.width)

        val fallback = pack.resolve("sleep")
        assertEquals("sleep", fallback.requested)
        assertEquals("idle", fallback.effectiveName)
        assertEquals("idle", fallback.state.name)
        assertEquals("idle.png", fallback.sheet.file.name)
    }

    @Test
    fun loadsIdleOnlyPackAndFallsBackToIdle() {
        val dir = tmp.newFolder("idle-only")
        writeManifest(
            dir,
            """
            {
              "version": 1, "id": "gemini-chan", "frameWidth": 128, "frameHeight": 128,
              "anchorX": 64, "anchorY": 120,
              "states": {"idle": {"sheet": "idle.png", "frames": 2, "fps": 8, "loop": true}}
            }
            """.trimIndent(),
        )
        writePng(dir, "idle.png", 256, 128)

        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Loaded)
        val pack = (result as MascotPackLoadResult.Loaded).pack
        assertEquals(setOf("idle"), pack.sheets.keys)
        assertEquals("idle", pack.resolve("landing").effectiveName)
        assertEquals("idle", pack.resolve("drag").effectiveName)
    }

    @Test
    fun rejectsMissingManifest() {
        val dir = tmp.newFolder("empty")
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        assertPackError(result as MascotPackLoadResult.Invalid, MascotPackErrorCode.MANIFEST_MISSING)
    }

    @Test
    fun rejectsMissingPackDirectory() {
        val dir = File(tmp.root, "does-not-exist")
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        assertPackError(result as MascotPackLoadResult.Invalid, MascotPackErrorCode.PACK_DIRECTORY_MISSING)
    }

    @Test
    fun rejectsInvalidManifestAndCarriesManifestCode() {
        val dir = tmp.newFolder("bad-manifest")
        writeManifest(dir, "{not json")
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        val errors = (result as MascotPackLoadResult.Invalid).errors
        assertEquals(1, errors.size)
        assertEquals(MascotPackErrorCode.INVALID_MANIFEST, errors[0].code)
        assertEquals(MascotManifestErrorCode.INVALID_JSON, errors[0].manifestCode)
    }

    @Test
    fun rejectsMissingSheet() {
        val dir = tmp.newFolder("missing-sheet")
        writeManifest(dir, MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        writePng(dir, "idle.png", 512, 128)
        writePng(dir, "drag.png", 512, 128)
        // landing.png is intentionally missing
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        val errors = (result as MascotPackLoadResult.Invalid).errors
        assertEquals(1, errors.size)
        assertEquals(MascotPackErrorCode.SHEET_MISSING, errors[0].code)
        assertEquals("$.states.landing.sheet", errors[0].path)
    }

    @Test
    fun rejectsWrongSheetDimensions() {
        val dir = tmp.newFolder("bad-dims")
        writeManifest(dir, MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        writePng(dir, "idle.png", 384, 128) // 3 frames wide instead of 4
        writePng(dir, "drag.png", 512, 128)
        writePng(dir, "landing.png", 512, 96) // wrong height
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        val errors = (result as MascotPackLoadResult.Invalid).errors
        assertEquals(2, errors.size)
        assertTrue(errors.all { it.code == MascotPackErrorCode.SHEET_DIMENSIONS_MISMATCH })
        assertEquals(setOf("$.states.idle.sheet", "$.states.landing.sheet"), errors.map { it.path }.toSet())
    }

    @Test
    fun rejectsNonPngSheet() {
        val dir = tmp.newFolder("not-png")
        writeManifest(dir, MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        writePng(dir, "idle.png", 512, 128)
        writePng(dir, "drag.png", 512, 128)
        File(dir, "landing.png").writeText("not a png at all, definitely longer than 24 bytes")
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        val errors = (result as MascotPackLoadResult.Invalid).errors
        assertEquals(1, errors.size)
        assertEquals(MascotPackErrorCode.SHEET_NOT_PNG, errors[0].code)
    }

    @Test
    fun rejectsOversizedManifest() {
        val dir = tmp.newFolder("big-manifest")
        File(dir, MascotManifest.MANIFEST_FILE).writeText(" ".repeat(MascotManifest.MAX_MANIFEST_BYTES + 1))
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        assertPackError(result as MascotPackLoadResult.Invalid, MascotPackErrorCode.MANIFEST_TOO_LARGE)
    }

    @Test
    fun validateRejectsUnsafePathEvenWhenManifestWasBuiltProgrammatically() {
        val dir = tmp.newFolder("unsafe-path")
        val manifest = MascotManifest(
            version = 1,
            id = "gemini-chan",
            frameWidth = 128,
            frameHeight = 128,
            anchorX = 64,
            anchorY = 120,
            states = mapOf(
                "idle" to MascotState("idle", "../idle.png", 4, 8, true),
            ),
        )
        val result = MascotPack.validate(dir, manifest)
        assertTrue(result is MascotPackLoadResult.Invalid)
        assertPackError(result as MascotPackLoadResult.Invalid, MascotPackErrorCode.UNSAFE_SHEET_PATH)
    }

    @Test
    fun rejectsNonFileSheet() {
        val dir = tmp.newFolder("dir-sheet")
        writeManifest(dir, MascotPlaybackTest.GEMINI_CHAN_MANIFEST)
        writePng(dir, "idle.png", 512, 128)
        writePng(dir, "drag.png", 512, 128)
        assertTrue(File(dir, "landing.png").mkdirs())
        val result = MascotPack.load(dir)
        assertTrue(result is MascotPackLoadResult.Invalid)
        assertPackError(result as MascotPackLoadResult.Invalid, MascotPackErrorCode.SHEET_NOT_A_FILE)
    }

    private fun assertPackError(result: MascotPackLoadResult.Invalid, code: MascotPackErrorCode) {
        assertTrue("expected $code in ${result.errors}", result.errors.any { it.code == code })
    }

    private fun writeManifest(dir: File, text: String) {
        File(dir, MascotManifest.MANIFEST_FILE).writeText(text)
    }

    /** Writes a minimal PNG header (signature + IHDR with dimensions); enough for pack validation. */
    private fun writePng(dir: File, name: String, width: Int, height: Int) {
        val header = ByteArray(24)
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A).copyInto(header, 0)
        header[11] = 13
        "IHDR".toByteArray(Charsets.US_ASCII).copyInto(header, 12)
        writeBigEndianInt(header, 16, width)
        writeBigEndianInt(header, 20, height)
        File(dir, name).writeBytes(header)
    }

    private fun writeBigEndianInt(target: ByteArray, offset: Int, value: Int) {
        target[offset] = (value ushr 24).toByte()
        target[offset + 1] = (value ushr 16).toByte()
        target[offset + 2] = (value ushr 8).toByte()
        target[offset + 3] = value.toByte()
    }
}
