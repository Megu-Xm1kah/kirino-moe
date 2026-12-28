package ai.antigem.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemePerformanceTest {
    @org.junit.Test
    fun particleLayoutsShareOnlyMatchingEffectAndCount() {
        val rain = AmbientEffects.sceneFor("rain", 1f)
        org.junit.Assert.assertSame(rain, AmbientEffects.sceneFor("rain", 1.001f))
        org.junit.Assert.assertNotSame(rain, AmbientEffects.sceneFor("rain", .5f))
        org.junit.Assert.assertNotSame(rain, AmbientEffects.sceneFor("snow", 1f))
    }

    @Test
    fun preferenceKeysAndDefaultsAreStable() {
        assertEquals("theme_performance", ThemePerformance.PREFS_NAME)
        assertEquals(
            "pause_ambient_animations",
            ThemePerformance.KEY_PAUSE_AMBIENT_ANIMATIONS
        )
        assertEquals(
            "disable_material_blur",
            ThemePerformance.KEY_DISABLE_MATERIAL_BLUR
        )
        assertFalse(ThemePerformance.DEFAULT_PAUSE_AMBIENT_ANIMATIONS)
        assertFalse(ThemePerformance.DEFAULT_DISABLE_MATERIAL_BLUR)
    }

    @Test
    fun ambientAnimationRequiresEveryGuard() {
        assertTrue(
            shouldAnimateAmbient(
                inspection = false,
                platformReducedMotion = false,
                pauseAmbientAnimations = false,
                lifecycleStarted = true
            )
        )
        assertFalse(
            shouldAnimateAmbient(
                inspection = true,
                platformReducedMotion = false,
                pauseAmbientAnimations = false,
                lifecycleStarted = true
            )
        )
        assertFalse(
            shouldAnimateAmbient(
                inspection = false,
                platformReducedMotion = true,
                pauseAmbientAnimations = false,
                lifecycleStarted = true
            )
        )
        assertFalse(
            shouldAnimateAmbient(
                inspection = false,
                platformReducedMotion = false,
                pauseAmbientAnimations = true,
                lifecycleStarted = true
            )
        )
        assertFalse(
            shouldAnimateAmbient(
                inspection = false,
                platformReducedMotion = false,
                pauseAmbientAnimations = false,
                lifecycleStarted = false
            )
        )
        // Pausing motion keeps the theme's ambient effect selected (drawn statically).
        assertEquals("stars", AmbientEffects.normalize("stars"))
    }

    @Test
    fun disableMaterialBlurSkipsTheBackdropPathEntirely() {
        assertTrue(shouldUseMaterialBackdropBlur(16.dp, false, 34))
        assertFalse(shouldUseMaterialBackdropBlur(16.dp, true, 34))
        assertFalse(shouldUseMaterialBackdropBlur(16.dp, false, 30))
        assertFalse(shouldUseMaterialBackdropBlur(0.dp, false, 34))
        assertFalse(shouldUseMaterialBackdropBlur(null, false, 34))
    }

    @Test
    fun readableFallbackKeepsOpaqueBehaviorAndRaisesGlass() {
        val opaque = Color(0xFF112233)
        val opaqueFallback = materialBlurFallbackFill(opaque, opacity = null)
        assertEquals(opaque.copy(alpha = 0.88f), opaqueFallback)

        val opaqueHalf = materialBlurFallbackFill(opaque, opacity = 0.5f)
        assertEquals(opaque.copy(alpha = 0.5f), opaqueHalf)

        val glass = opaque.copy(alpha = 0.55f)
        val glassFallback = materialBlurFallbackFill(glass, opacity = null)
        assertEquals(opaque.copy(alpha = 0.88f), glassFallback)

        val glassHalf = materialBlurFallbackFill(glass, opacity = 0.5f)
        assertEquals(opaque.copy(alpha = 0.44f), glassHalf)

        assertEquals(
            opaque.copy(alpha = 0f),
            materialBlurFallbackFill(glass, opacity = 0f)
        )
        assertEquals(
            opaque.copy(alpha = 0.88f),
            materialBlurFallbackFill(glass, opacity = Float.NaN)
        )
        assertEquals(
            Color.Transparent,
            materialBlurFallbackFill(Color.Transparent, opacity = null)
        )
    }
}
