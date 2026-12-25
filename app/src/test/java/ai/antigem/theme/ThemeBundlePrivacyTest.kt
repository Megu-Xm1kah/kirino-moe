package ai.antigem.theme

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-safe regression tests for bundle wallpaper metadata detection and stripping. The Android decode/encode path
 * for non-normal EXIF orientation is covered by the real WallpaperDecoder and its orientation tests.
 */
class ThemeBundlePrivacyTest {
    private val soi = bytes(0xFF, 0xD8)
    private val eoi = bytes(0xFF, 0xD9)
    private val jfif = segment(0xE0, ("JFIF\u0000" + "\u0001\u0001\u0000\u0000\u0001\u0000\u0001\u0000\u0000").toByteArray(Charsets.ISO_8859_1))
    private val dqt = segment(0xDB, byteArrayOf(0))
    private val sof = segment(0xC0, byteArrayOf(8, 0, 1, 0, 1, 1, 1, 0x11, 0))
    private val sos = segment(0xDA, byteArrayOf(1, 1, 0, 0, 63, 0))
    private val entropy = bytes(0x12, 0xFF, 0x00, 0x34, 0xFF, 0xD0, 0x56)

    @Test
    fun cleanJpegIsRecognizedAndPassedThroughWithoutRecompression() {
        val clean = concat(soi, jfif, dqt, sof, sos, entropy, eoi)
        assertFalse(WallpaperDecoder.containsJpegMetadata(clean))
        assertSame(clean, WallpaperDecoder.stripJpegMetadata(clean))
        assertSame(clean, WallpaperDecoder.sanitizeForBundle(clean))
    }

    @Test
    fun metadataSegmentsAreRemovedWhilePixelScanDataIsPreserved() {
        val exif = segment(
            0xE1,
            concat(
                "Exif\u0000\u0000".toByteArray(Charsets.ISO_8859_1),
                "GPSLatitude=51.5007;GPSLongitude=-0.1246".toByteArray(Charsets.US_ASCII)
            )
        )
        val icc = segment(0xE2, "ICC_PROFILE\u0000secret-profile".toByteArray(Charsets.US_ASCII))
        val iptc = segment(0xED, "Photoshop 3.0\u0000private".toByteArray(Charsets.US_ASCII))
        val comment = segment(0xFE, "private comment".toByteArray(Charsets.US_ASCII))
        val expected = concat(soi, jfif, dqt, sof, sos, entropy, eoi)
        val dirty = concat(soi, jfif, exif, dqt, icc, sof, iptc, comment, sos, entropy, eoi)

        assertTrue(WallpaperDecoder.containsJpegMetadata(dirty))
        val cleaned = WallpaperDecoder.stripJpegMetadata(dirty)!!
        assertArrayEquals(expected, cleaned)
        assertFalse(WallpaperDecoder.containsJpegMetadata(cleaned))
        // a second pass is a no-op, never another recompression
        assertSame(cleaned, WallpaperDecoder.stripJpegMetadata(cleaned))
    }

    @Test
    fun everyPrivateMetadataMarkerKindIsDetected() {
        val markers = intArrayOf(0xE1, 0xE2, 0xE3, 0xED, 0xEE, 0xEF, 0xFE)
        for (marker in markers) {
            val dirty = concat(soi, segment(marker, "metadata".toByteArray(Charsets.US_ASCII)), eoi)
            assertTrue("marker 0x${marker.toString(16)} must be treated as metadata", WallpaperDecoder.containsJpegMetadata(dirty))
            assertArrayEquals(concat(soi, eoi), WallpaperDecoder.stripJpegMetadata(dirty)!!)
        }
        // a non-JFIF APP0 is not accepted as a clean header either
        val otherApp0 = concat(soi, segment(0xE0, "JFXX\u0000".toByteArray(Charsets.US_ASCII)), eoi)
        assertTrue(WallpaperDecoder.containsJpegMetadata(otherApp0))
        assertArrayEquals(concat(soi, eoi), WallpaperDecoder.stripJpegMetadata(otherApp0)!!)
    }

    @Test
    fun trailingBytesAfterEoiAreRemoved() {
        val clean = concat(soi, jfif, dqt, sof, sos, entropy, eoi)
        val withTrailing = concat(clean, "EXIF GPS trailing metadata".toByteArray(Charsets.US_ASCII))
        assertTrue(WallpaperDecoder.containsJpegMetadata(withTrailing))
        assertArrayEquals(clean, WallpaperDecoder.stripJpegMetadata(withTrailing)!!)
    }

    @Test
    fun progressiveEntropyAndStuffedMarkersAreNotMistakenForMetadata() {
        val secondScan = concat(
            segment(0xC4, byteArrayOf(0)),
            sos,
            bytes(0xAA, 0xFF, 0xFF, 0x00, 0xBB, 0xFF, 0xD1, 0xCC)
        )
        val progressive = concat(soi, jfif, sos, entropy, secondScan, eoi)
        assertFalse(WallpaperDecoder.containsJpegMetadata(progressive))
        assertSame(progressive, WallpaperDecoder.stripJpegMetadata(progressive))
    }

    @Test
    fun malformedJpegFailsClosed() {
        val malformed = bytes(0xFF, 0xD8, 0x01)
        assertTrue(WallpaperDecoder.containsJpegMetadata(malformed))
        assertNull(WallpaperDecoder.stripJpegMetadata(malformed))
        assertNull(WallpaperDecoder.sanitizeForBundle(malformed))
    }

    private fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    private fun segment(marker: Int, payload: ByteArray): ByteArray {
        val length = payload.size + 2
        val header = byteArrayOf(0xFF.toByte(), marker.toByte(), (length ushr 8).toByte(), length.toByte())
        return concat(header, payload)
    }

    private fun concat(vararg parts: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (part in parts) out.write(part)
        return out.toByteArray()
    }
}
