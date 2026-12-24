package ai.antigem.theme

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperEffectsTest {
    @Test
    fun nullBlurFollowsLegacySoftenWhileExplicitZeroStaysSharp() {
        val legacy = WallpaperEffects.resolve(null, null, null, null, legacySoften = true)
        assertEquals(WallpaperEffects.LEGACY_SOFTEN_BLUR_DP, legacy.blurDp, 0f)
        assertTrue(legacy.hasBlur)
        assertFalse(legacy.customized)

        val sharpLegacyOff = WallpaperEffects.resolve(null, null, null, null, legacySoften = false)
        assertEquals(0f, sharpLegacyOff.blurDp, 0f)
        assertTrue(sharpLegacyOff.isDefault)

        val explicitSharp = WallpaperEffects.resolve(0f, null, null, null, legacySoften = true)
        assertEquals(0f, explicitSharp.blurDp, 0f)
        assertTrue(explicitSharp.customized)
        assertTrue(explicitSharp.isDefault)
        assertNotEquals(legacy.keyPart(), explicitSharp.keyPart())
    }

    @Test
    fun effectValuesAreClampedToTheirRanges() {
        val high = WallpaperEffects.resolve(40f, 5f, -1f, 2f, legacySoften = false)
        assertEquals(32f, high.blurDp, 0f)
        assertEquals(2f, high.brightness, 0f)
        assertEquals(0f, high.saturation, 0f)
        assertEquals(1f, high.dim, 0f)

        val low = WallpaperEffects.resolve(-4f, -2f, 5f, -1f, legacySoften = false)
        assertEquals(0f, low.blurDp, 0f)
        assertEquals(0f, low.brightness, 0f)
        assertEquals(2f, low.saturation, 0f)
        assertEquals(0f, low.dim, 0f)

        val defaults = WallpaperEffects.resolve(null, Float.NaN, Float.POSITIVE_INFINITY, null, legacySoften = false)
        assertEquals(0f, defaults.blurDp, 0f)
        assertEquals(1f, defaults.brightness, 0f)
        assertEquals(1f, defaults.saturation, 0f)
        assertEquals(0f, defaults.dim, 0f)
        assertTrue(defaults.isDefault)
        assertEquals("", defaults.keyPart())
    }

    @Test
    fun keyPartChangesWithEveryEffect() {
        val base = WallpaperEffects.resolve(0f, 1f, 1f, 0f, legacySoften = false)
        val blur = WallpaperEffects.resolve(12f, 1f, 1f, 0f, legacySoften = false)
        val brightness = WallpaperEffects.resolve(0f, 1.5f, 1f, 0f, legacySoften = false)
        val saturation = WallpaperEffects.resolve(0f, 1f, 0.5f, 0f, legacySoften = false)
        val dim = WallpaperEffects.resolve(0f, 1f, 1f, 0.25f, legacySoften = false)
        val all = listOf(base, blur, brightness, saturation, dim)
        assertEquals(all.size, all.map { it.keyPart() }.toSet().size)
    }

    @Test
    fun sharpImageIsUsedUnlessMissingOrBlurIsUnsupported() {
        assertFalse(prefersSoftImage(hasSharp = true, blurDp = 8f, supportsBlur = true))
        assertTrue(prefersSoftImage(hasSharp = true, blurDp = 8f, supportsBlur = false))
        assertFalse(prefersSoftImage(hasSharp = true, blurDp = 0f, supportsBlur = false))
        assertTrue(prefersSoftImage(hasSharp = false, blurDp = 0f, supportsBlur = true))
        assertTrue(prefersSoftImage(hasSharp = false, blurDp = 8f, supportsBlur = true))
    }

    @Test
    fun colorMatrixIsIdentityAtDefaultsAndAppliesBrightnessSaturationAndDim() {
        assertArrayEquals(
            wallpaperColorMatrixValues(1f, 1f, 0f),
            floatArrayOf(
                1f, 0f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f, 0f,
                0f, 0f, 1f, 0f, 0f,
                0f, 0f, 0f, 1f, 0f
            ),
            0.0001f
        )

        val brightness = wallpaperColorMatrixValues(2f, 1f, 0f)
        assertEquals(2f, brightness[0], 0.0001f)
        assertEquals(2f, brightness[6], 0.0001f)
        assertEquals(2f, brightness[12], 0.0001f)

        val grayscale = wallpaperColorMatrixValues(1f, 0f, 0f)
        assertEquals(0.213f, grayscale[0], 0.0001f)
        assertEquals(0.715f, grayscale[1], 0.0001f)
        assertEquals(0.072f, grayscale[2], 0.0001f)
        assertEquals(0.213f, grayscale[5], 0.0001f)
        assertEquals(0.715f, grayscale[6], 0.0001f)
        assertEquals(0.072f, grayscale[7], 0.0001f)

        val dimmed = wallpaperColorMatrixValues(1f, 1f, 0.25f)
        assertEquals(0.75f, dimmed[0], 0.0001f)
        assertEquals(0.75f, dimmed[6], 0.0001f)
        assertEquals(0.75f, dimmed[12], 0.0001f)
        assertEquals(1f, dimmed[18], 0.0001f)

        val combined = wallpaperColorMatrixValues(2f, 1f, 0.25f)
        assertEquals(1.5f, combined[0], 0.0001f)
        assertEquals(1.5f, combined[6], 0.0001f)
        assertEquals(1.5f, combined[12], 0.0001f)
    }

    @Test
    fun gaussianBlurApproximationSpreadsColorAndPreservesAlpha() {
        val pixels = intArrayOf(
            0xFF000000.toInt(), 0xFF000000.toInt(), 0xFFFFFFFF.toInt(), 0xFF000000.toInt(), 0xFF000000.toInt()
        )
        val blurred = gaussianBlurArgb(pixels, width = 5, height = 1, radius = 1, passes = 1)
        val reds = blurred.map { (it shr 16) and 0xFF }
        assertEquals(listOf(0, 85, 85, 85, 0), reds)
        val alphas = blurred.map { (it ushr 24) and 0xFF }
        assertEquals(listOf(255, 255, 255, 255, 255), alphas)
    }
}
