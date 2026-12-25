package ai.antigem.companion.overlay

import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CompanionSystemOverlayLogicTest {

    @Test
    fun edgeSnapTargetPicksNearerEdge() {
        // Screen area [0, 1080), sprite width 200 -> right edge is 880, center is 540.
        assertEquals(0, computeEdgeSnapTarget(currentX = 100, width = 200, areaLeft = 0, areaRight = 1080))
        assertEquals(0, computeEdgeSnapTarget(currentX = 439, width = 200, areaLeft = 0, areaRight = 1080))
        assertEquals(880, computeEdgeSnapTarget(currentX = 440, width = 200, areaLeft = 0, areaRight = 1080))
        assertEquals(880, computeEdgeSnapTarget(currentX = 850, width = 200, areaLeft = 0, areaRight = 1080))

        // Inset area [40, 1040), width 200 -> left 40, right 840.
        assertEquals(40, computeEdgeSnapTarget(currentX = 200, width = 200, areaLeft = 40, areaRight = 1040))
        assertEquals(840, computeEdgeSnapTarget(currentX = 600, width = 200, areaLeft = 40, areaRight = 1040))
    }

    @Test
    fun peekMirrorFlipsOnRightHalfOnly() {
        assertFalse(shouldMirrorPeek(x = 0, width = 200, areaLeft = 0, areaRight = 1080))
        assertFalse(shouldMirrorPeek(x = 439, width = 200, areaLeft = 0, areaRight = 1080))
        assertTrue(shouldMirrorPeek(x = 440, width = 200, areaLeft = 0, areaRight = 1080))
        assertTrue(shouldMirrorPeek(x = 880, width = 200, areaLeft = 0, areaRight = 1080))
    }

    @Test
    fun spriteFrameIndexWrapsAndRespectsQuietMode() {
        assertEquals(4, spriteFrameCount(bitmapWidth = 512, bitmapHeight = 128))
        assertEquals(1, spriteFrameCount(bitmapWidth = 128, bitmapHeight = 128))
        assertEquals(1, spriteFrameCount(bitmapWidth = 0, bitmapHeight = 128))

        assertEquals(1, nextSpriteFrameIndex(currentIndex = 0, frameCount = 4, quiet = false))
        assertEquals(2, nextSpriteFrameIndex(currentIndex = 1, frameCount = 4, quiet = false))
        assertEquals(3, nextSpriteFrameIndex(currentIndex = 2, frameCount = 4, quiet = false))
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 3, frameCount = 4, quiet = false))

        // Quiet mode always holds frame 0.
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 0, frameCount = 4, quiet = true))
        assertEquals(0, nextSpriteFrameIndex(currentIndex = 2, frameCount = 4, quiet = true))
    }

    @Test
    fun mascotSettingsSystemOverlayDefaultsFalseAndSurvivesSanitize() {
        val defaults = MascotSettings()
        assertFalse(defaults.systemOverlayEnabled)

        val enabled = MascotPreferences.sanitize(MascotSettings(systemOverlayEnabled = true, sizeDp = 500))
        assertTrue(enabled.systemOverlayEnabled)
        assertEquals(MascotPreferences.MAX_SIZE_DP, enabled.sizeDp)
    }
}
