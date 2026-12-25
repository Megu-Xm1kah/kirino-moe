package ai.antigem.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM-safe tests for the pure sizing and EXIF orientation helpers used by the wallpaper decoder. Bitmap decoding and
 * private file storage need an Android runtime and are covered by instrumentation.
 */
class WallpaperDecoderTest {
    @Test
    fun sourceLimitIsHighQualityAndStillBounded() {
        assertTrue("the legacy 1280 px cap must be gone", WallpaperDecoder.MAX_SOURCE_SIDE > 1280)
        assertTrue(WallpaperDecoder.MAX_SOURCE_SIDE <= ThemeBundleAssets.MAX_WALLPAPER_SIDE)
        assertTrue(
            WallpaperDecoder.MAX_SOURCE_SIDE.toLong() * WallpaperDecoder.MAX_SOURCE_SIDE.toLong() <=
                ThemeBundleAssets.MAX_WALLPAPER_PIXELS
        )
        assertTrue(WallpaperDecoder.MAX_SOURCE_BYTES <= ThemeBundleAssets.MAX_WALLPAPER_BYTES)
    }

    @Test
    fun fitWithinKeepsHighQualitySourceThatFitsAndCapsOversizedSources() {
        assertEquals(
            WallpaperDecoder.PixelSize(3000, 4000),
            WallpaperDecoder.fitWithin(3000, 4000, WallpaperDecoder.MAX_SOURCE_SIDE)
        )
        val capped = WallpaperDecoder.fitWithin(8192, 4096, WallpaperDecoder.MAX_SOURCE_SIDE)
        assertEquals(4096, capped.width)
        assertEquals(2048, capped.height)
        val portrait = WallpaperDecoder.fitWithin(4000, 6000, WallpaperDecoder.MAX_SOURCE_SIDE)
        assertEquals(2731, portrait.width)
        assertEquals(4096, portrait.height)
    }

    @Test
    fun fitWithinRejectsInvalidDimensions() {
        assertEquals(WallpaperDecoder.PixelSize(0, 0), WallpaperDecoder.fitWithin(0, 100, 4096))
        assertEquals(WallpaperDecoder.PixelSize(0, 0), WallpaperDecoder.fitWithin(100, 100, 0))
        val tiny = WallpaperDecoder.fitWithin(10000, 1, 4096)
        assertEquals(WallpaperDecoder.PixelSize(4096, 1), tiny)
    }

    @Test
    fun sampleSizeKeepsDecodedLongestSideBoundedBelowTwiceTarget() {
        val cases = listOf(
            Triple(4000, 3000, 1080),
            Triple(4000, 3000, 2400),
            Triple(8192, 4096, 3200),
            Triple(10000, 5000, 4096),
            Triple(320, 240, 320),
            Triple(100, 50, 320)
        )
        for ((width, height, target) in cases) {
            val sample = WallpaperDecoder.sampleSizeFor(width, height, target)
            assertTrue(sample > 0)
            val decodedLongest = maxOf(width, height) / sample
            if (maxOf(width, height) >= target) {
                assertTrue("decoded $decodedLongest should be at least $target", decodedLongest >= target)
                assertTrue("decoded $decodedLongest should be below ${target * 2}", decodedLongest < target * 2)
            } else {
                assertEquals(1, sample)
            }
        }
    }

    @Test
    fun sampleSizeIsGuardedAgainstInvalidDimensions() {
        assertEquals(1, WallpaperDecoder.sampleSizeFor(0, 100, 320))
        assertEquals(1, WallpaperDecoder.sampleSizeFor(100, 100, 0))
    }

    @Test
    fun softSizeIsSmallAndAtLeastTheMinimum() {
        assertEquals(WallpaperDecoder.PixelSize(160, 100), WallpaperDecoder.softSize(1920, 1200))
        assertEquals(WallpaperDecoder.PixelSize(8, 8), WallpaperDecoder.softSize(12, 12))
        assertEquals(WallpaperDecoder.PixelSize(0, 0), WallpaperDecoder.softSize(0, 10))
    }

    @Test
    fun screenSizedDecodeIsCapped() {
        assertEquals(2400, WallpaperDecoder.displayMaxSide(1080, 2400))
        assertEquals(WallpaperDecoder.MAX_DISPLAY_SIDE, WallpaperDecoder.displayMaxSide(10000, 500))
        assertEquals(WallpaperDecoder.MAX_DISPLAY_SIDE, WallpaperDecoder.displayMaxSide(0, 0))
    }

    @Test
    fun exifOrientationsMapToRotationMirrorAndDimensions() {
        // 1 normal
        assertEquals(0, WallpaperDecoder.rotationForOrientation(1))
        assertFalse(WallpaperDecoder.flipHorizontalForOrientation(1))
        assertFalse(WallpaperDecoder.flipVerticalForOrientation(1))
        assertFalse(WallpaperDecoder.swapsDimensionsForOrientation(1))

        // 2 flip horizontal
        assertEquals(0, WallpaperDecoder.rotationForOrientation(2))
        assertTrue(WallpaperDecoder.flipHorizontalForOrientation(2))
        assertFalse(WallpaperDecoder.swapsDimensionsForOrientation(2))

        // 3 rotate 180
        assertEquals(180, WallpaperDecoder.rotationForOrientation(3))
        assertFalse(WallpaperDecoder.swapsDimensionsForOrientation(3))

        // 4 flip vertical
        assertTrue(WallpaperDecoder.flipVerticalForOrientation(4))
        assertFalse(WallpaperDecoder.swapsDimensionsForOrientation(4))

        // 5 transpose, 6 rotate 90, 7 transverse, 8 rotate 270: all swap width/height
        assertTrue(WallpaperDecoder.flipHorizontalForOrientation(5))
        assertEquals(90, WallpaperDecoder.rotationForOrientation(5))
        assertTrue(WallpaperDecoder.swapsDimensionsForOrientation(5))

        assertEquals(90, WallpaperDecoder.rotationForOrientation(6))
        assertTrue(WallpaperDecoder.swapsDimensionsForOrientation(6))

        assertTrue(WallpaperDecoder.flipHorizontalForOrientation(7))
        assertEquals(270, WallpaperDecoder.rotationForOrientation(7))
        assertTrue(WallpaperDecoder.swapsDimensionsForOrientation(7))

        assertEquals(270, WallpaperDecoder.rotationForOrientation(8))
        assertTrue(WallpaperDecoder.swapsDimensionsForOrientation(8))

        for (orientation in 1..8) assertTrue(WallpaperDecoder.isKnownOrientation(orientation))
        assertFalse(WallpaperDecoder.isKnownOrientation(0))
        assertFalse(WallpaperDecoder.isKnownOrientation(9))
    }

    @Test
    fun cacheKeyUsesValueEqualityAcrossAllIdentityFields() {
        val source = sourceFile("app/src/main/java/ai/antigem/theme/WallpaperDecoder.kt")
        assertTrue("CacheKey must be a private data class", source.contains("private data class CacheKey("))

        val type = Class.forName("ai.antigem.theme.WallpaperDecoder\$CacheKey")
        val ctor = type.getDeclaredConstructor(
            String::class.java,
            Long::class.javaPrimitiveType!!,
            Long::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!,
            Int::class.javaPrimitiveType!!
        )
        ctor.isAccessible = true
        fun key(
            path: String = "/wallpaper.jpg",
            lastModified: Long = 1L,
            length: Long = 2L,
            mode: Int = 0,
            size: Int = 100
        ) = ctor.newInstance(path, lastModified, length, mode, size)

        val first = key()
        val same = key()
        assertEquals(first, same)
        assertEquals(first.hashCode(), same.hashCode())

        assertNotEquals(first, key(path = "/other.jpg"))
        assertNotEquals(first, key(lastModified = 9L))
        assertNotEquals(first, key(length = 9L))
        assertNotEquals(first, key(mode = 1))
        assertNotEquals(first, key(size = 101))
    }

    private fun sourceFile(path: String): String =
        listOf(File(path), File("..", path), File("../..", path))
            .firstOrNull { it.isFile }
            ?.readText()
            ?: error("source file $path not found from ${File(".").absolutePath}")
}
