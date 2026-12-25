package ai.antigem.companion.mascot

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotSpeechBubbleTest {
    private val eps = 0.001f

    @Test
    fun bubbleCentersAboveSpriteWithTailTowardSpriteCenter() {
        val placement = computeSpeechBubblePlacement(
            containerSize = IntSize(1080, 1920),
            safeInsets = MascotInsets(left = 0f, top = 80f, right = 0f, bottom = 100f),
            spriteX = 490f,
            spriteY = 900f,
            spriteWidth = 100f,
            spriteHeight = 100f,
            bubbleWidth = 220f,
            bubbleHeight = 80f,
        )

        assertTrue(placement.placedAbove)
        assertEquals(IntOffset(430, 813), placement.offset)
        assertEquals(110f, placement.tailOffsetPx, eps)
    }

    @Test
    fun bubbleFlipsBelowSpriteWhenTopSafeBoundIsTooClose() {
        val placement = computeSpeechBubblePlacement(
            containerSize = IntSize(1080, 1920),
            safeInsets = MascotInsets(left = 0f, top = 80f, right = 0f, bottom = 100f),
            spriteX = 490f,
            spriteY = 100f,
            spriteWidth = 100f,
            spriteHeight = 100f,
            bubbleWidth = 220f,
            bubbleHeight = 80f,
            gapPx = 7f,
            tailMarginPx = 16f,
        )

        assertFalse(placement.placedAbove)
        assertEquals(IntOffset(430, 207), placement.offset)
        assertEquals(110f, placement.tailOffsetPx, eps)
    }

    @Test
    fun bubbleClampsAtLeftEdgeAndKeepsTailWithinBubble() {
        val placement = computeSpeechBubblePlacement(
            containerSize = IntSize(1080, 1920),
            safeInsets = MascotInsets(left = 10f, top = 80f, right = 20f, bottom = 100f),
            spriteX = -20f,
            spriteY = 900f,
            spriteWidth = 40f,
            spriteHeight = 100f,
            bubbleWidth = 220f,
            bubbleHeight = 80f,
            gapPx = 7f,
            tailMarginPx = 16f,
        )

        assertTrue(placement.placedAbove)
        assertEquals(IntOffset(10, 813), placement.offset)
        assertEquals(16f, placement.tailOffsetPx, eps)
    }

    @Test
    fun bubbleClampsAtRightEdgeAndAdjustsTailTowardSpriteCenter() {
        val placement = computeSpeechBubblePlacement(
            containerSize = IntSize(1080, 1920),
            safeInsets = MascotInsets(left = 0f, top = 80f, right = 0f, bottom = 100f),
            spriteX = 1050f,
            spriteY = 900f,
            spriteWidth = 100f,
            spriteHeight = 100f,
            bubbleWidth = 220f,
            bubbleHeight = 80f,
            gapPx = 7f,
            tailMarginPx = 16f,
        )

        assertTrue(placement.placedAbove)
        assertEquals(IntOffset(860, 813), placement.offset)
        assertEquals(204f, placement.tailOffsetPx, eps)
    }

    @Test
    fun zeroAndTinyContainersStayAtSafeOriginWithoutCrashing() {
        val zero = computeSpeechBubblePlacement(
            containerSize = IntSize.Zero,
            safeInsets = MascotInsets(left = 20f, top = 30f, right = 40f, bottom = 50f),
            spriteX = 0f,
            spriteY = 0f,
            spriteWidth = 0f,
            spriteHeight = 0f,
            bubbleWidth = 0f,
            bubbleHeight = 0f,
            gapPx = 7f,
            tailMarginPx = 16f,
        )
        assertFalse(zero.placedAbove)
        assertEquals(IntOffset.Zero, zero.offset)
        assertEquals(0f, zero.tailOffsetPx, eps)

        val tiny = computeSpeechBubblePlacement(
            containerSize = IntSize(40, 30),
            safeInsets = MascotInsets.None,
            spriteX = 10f,
            spriteY = 10f,
            spriteWidth = 20f,
            spriteHeight = 20f,
            bubbleWidth = 220f,
            bubbleHeight = 80f,
            gapPx = 7f,
            tailMarginPx = 16f,
        )
        assertFalse(tiny.placedAbove)
        assertEquals(IntOffset(0, 0), tiny.offset)
        assertEquals(20f, tiny.tailOffsetPx, eps)
    }
}
