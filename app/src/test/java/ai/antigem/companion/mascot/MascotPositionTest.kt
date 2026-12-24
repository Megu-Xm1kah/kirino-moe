package ai.antigem.companion.mascot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MascotPositionTest {
    private val eps = 0.001f

    @Test
    fun safeBoundsSubtractsInsets() {
        val bounds = MascotPosition.safeBounds(
            containerWidth = 1000f,
            containerHeight = 2000f,
            insets = MascotInsets(left = 10f, top = 50f, right = 20f, bottom = 100f),
        )
        assertEquals(MascotBounds(10f, 50f, 980f, 1900f), bounds)
    }

    @Test
    fun safeBoundsCollapsesWhenInsetsExceedContainer() {
        val bounds = MascotPosition.safeBounds(
            containerWidth = 100f,
            containerHeight = 100f,
            insets = MascotInsets(left = 200f, top = 200f, right = 300f, bottom = 300f),
        )
        assertEquals(100f, bounds.left, eps)
        assertEquals(100f, bounds.top, eps)
        assertEquals(100f, bounds.right, eps)
        assertEquals(100f, bounds.bottom, eps)
        assertEquals(0f, bounds.width, eps)
        assertEquals(0f, bounds.height, eps)
    }

    @Test
    fun bottomInsetTakesMaxOfBarsAndImeThenAddsComposer() {
        assertEquals(0f, MascotPosition.bottomInset(0f, 0f, 0f), eps)
        assertEquals(120f, MascotPosition.bottomInset(48f, 120f, 0f), eps)
        assertEquals(120f, MascotPosition.bottomInset(120f, 48f, 0f), eps)
        assertEquals(180f, MascotPosition.bottomInset(48f, 120f, 60f), eps)
        assertEquals(60f, MascotPosition.bottomInset(-10f, -20f, 60f), eps)
        assertEquals(0f, MascotPosition.bottomInset(0f, 0f, -60f), eps)
    }

    @Test
    fun clampKeepsWholeItemInsideBounds() {
        val bounds = MascotBounds(10f, 20f, 310f, 420f)
        val itemW = 100f
        val itemH = 100f
        assertEquals(MascotPoint(10f, 20f), bounds.clamp(MascotPoint(-500f, -500f), itemW, itemH))
        assertEquals(MascotPoint(210f, 320f), bounds.clamp(MascotPoint(999f, 999f), itemW, itemH))
        assertEquals(MascotPoint(110f, 170f), bounds.clamp(MascotPoint(110f, 170f), itemW, itemH))
    }

    @Test
    fun oversizedItemIsPinnedToTopLeft() {
        val bounds = MascotBounds(10f, 20f, 110f, 120f)
        val clamped = bounds.clamp(MascotPoint(999f, 999f), itemWidth = 500f, itemHeight = 500f)
        assertEquals(MascotPoint(10f, 20f), clamped)
    }

    @Test
    fun normalizedRoundTrip() {
        val bounds = MascotBounds(0f, 0f, 1000f, 2000f)
        val point = MascotPoint(225f, 950f) // item 100x100 -> travel 900 x 1900
        val normalized = MascotPosition.toNormalized(point, bounds, 100f, 100f)
        assertEquals(0.25f, normalized.x, eps)
        assertEquals(0.5f, normalized.y, eps)
        val back = MascotPosition.fromNormalized(normalized, bounds, 100f, 100f)
        assertEquals(point.x, back.x, eps)
        assertEquals(point.y, back.y, eps)
    }

    @Test
    fun resizeKeepsRelativeNormalizedPosition() {
        val normalized = MascotPoint(0.25f, 0.5f)
        val portrait = MascotPosition.fromNormalized(normalized, MascotBounds(0f, 0f, 1000f, 2000f), 100f, 100f)
        assertEquals(225f, portrait.x, eps)
        assertEquals(950f, portrait.y, eps)

        val landscape = MascotPosition.fromNormalized(normalized, MascotBounds(0f, 0f, 2000f, 1000f), 100f, 100f)
        assertEquals(475f, landscape.x, eps)
        assertEquals(450f, landscape.y, eps)

        val backToNormalized = MascotPosition.toNormalized(landscape, MascotBounds(0f, 0f, 2000f, 1000f), 100f, 100f)
        assertEquals(normalized.x, backToNormalized.x, eps)
        assertEquals(normalized.y, backToNormalized.y, eps)
    }

    @Test
    fun toNormalizedClampsPositionBeforeNormalizing() {
        val bounds = MascotBounds(0f, 0f, 500f, 500f)
        assertEquals(MascotPoint(0f, 0f), MascotPosition.toNormalized(MascotPoint(-100f, -100f), bounds, 100f, 100f))
        assertEquals(MascotPoint(1f, 1f), MascotPosition.toNormalized(MascotPoint(9999f, 9999f), bounds, 100f, 100f))
    }

    @Test
    fun normalizedIsZeroWhenSpriteFillsBounds() {
        val bounds = MascotBounds(0f, 0f, 100f, 100f)
        assertEquals(
            MascotPoint(0f, 0f),
            MascotPosition.toNormalized(MascotPoint(50f, 50f), bounds, itemWidth = 100f, itemHeight = 100f),
        )
        assertEquals(
            MascotPoint(0f, 0f),
            MascotPosition.fromNormalized(MascotPoint(0.5f, 0.5f), bounds, itemWidth = 100f, itemHeight = 100f),
        )
    }

    @Test
    fun imeClampIsDisplayOnlyAndDoesNotMutateStoredNormalized() {
        val layoutBounds = MascotBounds(0f, 0f, 1000f, 2000f)
        val itemW = 100f
        val itemH = 100f
        val stored = MascotPoint(0.5f, 1.0f)

        val restingPx = MascotPosition.fromNormalized(stored, layoutBounds, itemW, itemH)
        assertEquals(450f, restingPx.x, eps)
        assertEquals(1900f, restingPx.y, eps)

        // IME (600px) and composer (0px) shrink the safe bottom from 2000 to 1400.
        val imeBottom = MascotPosition.bottomInset(systemBarsBottom = 0f, imeBottom = 600f, composerInset = 0f)
        val imeSafeBounds = MascotPosition.safeBounds(1000f, 2000f, MascotInsets(bottom = imeBottom))
        val displayWhileIme = imeSafeBounds.clamp(restingPx, itemW, itemH)
        assertEquals(450f, displayWhileIme.x, eps)
        assertEquals(1300f, displayWhileIme.y, eps)

        // The stored normalized value is unchanged, so closing the IME restores the original spot.
        assertEquals(stored, MascotPoint(0.5f, 1.0f))
        val afterIme = MascotPosition.fromNormalized(stored, layoutBounds, itemW, itemH)
        assertEquals(restingPx, afterIme)
    }

    @Test
    fun composerInsetClampsButDoesNotDriftStoredPosition() {
        val layoutBounds = MascotBounds(0f, 0f, 1000f, 2000f)
        val composerPx = 120f
        val bottom = MascotPosition.bottomInset(systemBarsBottom = 0f, imeBottom = 0f, composerInset = composerPx)
        val safeBounds = MascotPosition.safeBounds(1000f, 2000f, MascotInsets(bottom = bottom))
        val stored = MascotPoint(0f, 1f)

        val rest = MascotPosition.fromNormalized(stored, layoutBounds, 100f, 100f)
        val shown = safeBounds.clamp(rest, 100f, 100f)
        assertEquals(0f, shown.x, eps)
        assertEquals(1780f, shown.y, eps)

        // Composer disappears: same stored normalized position maps back to the bottom.
        val restored = MascotPosition.fromNormalized(stored, layoutBounds, 100f, 100f)
        assertEquals(1900f, restored.y, eps)
    }

    @Test
    fun dragWhileImeOpenNormalizesAgainstLayoutBoundsSoNoDriftAfterClose() {
        val layoutBounds = MascotBounds(0f, 0f, 1000f, 2000f)
        val imeBottom = MascotPosition.bottomInset(0f, 600f, 0f)
        val safeBounds = MascotPosition.safeBounds(1000f, 2000f, MascotInsets(bottom = imeBottom))
        val itemW = 100f
        val itemH = 100f

        // User drops the sprite at the bottom of the area above the keyboard.
        val dropped = safeBounds.clamp(MascotPoint(450f, 9999f), itemW, itemH)
        assertEquals(1300f, dropped.y, eps)

        // Normalizing against stable layout bounds keeps the absolute spot when the IME closes.
        val normalized = MascotPosition.toNormalized(dropped, layoutBounds, itemW, itemH)
        val afterImeClose = MascotPosition.fromNormalized(normalized, layoutBounds, itemW, itemH)
        assertEquals(450f, afterImeClose.x, eps)
        assertEquals(1300f, afterImeClose.y, eps)
    }

    @Test
    fun flingTargetProjectsVelocityAndStaysBounded() {
        val bounds = MascotBounds(0f, 0f, 1000f, 2000f)
        val start = MascotPoint(500f, 500f)

        val projected = MascotPosition.flingTarget(
            start = start,
            velocityX = 1000f,
            velocityY = -500f,
            bounds = bounds,
            itemWidth = 100f,
            itemHeight = 100f,
            timeConstantSeconds = 0.2f,
        )
        assertEquals(700f, projected.x, eps)
        assertEquals(400f, projected.y, eps)

        val clampedRightBottom = MascotPosition.flingTarget(
            start = start,
            velocityX = 1_000_000f,
            velocityY = 1_000_000f,
            bounds = bounds,
            itemWidth = 100f,
            itemHeight = 100f,
        )
        assertEquals(900f, clampedRightBottom.x, eps)
        assertEquals(1900f, clampedRightBottom.y, eps)

        val clampedLeftTop = MascotPosition.flingTarget(
            start = start,
            velocityX = -1_000_000f,
            velocityY = -1_000_000f,
            bounds = bounds,
            itemWidth = 100f,
            itemHeight = 100f,
        )
        assertEquals(0f, clampedLeftTop.x, eps)
        assertEquals(0f, clampedLeftTop.y, eps)

        val noProjection = MascotPosition.flingTarget(
            start = start,
            velocityX = 5000f,
            velocityY = 5000f,
            bounds = bounds,
            itemWidth = 100f,
            itemHeight = 100f,
            timeConstantSeconds = 0f,
        )
        assertEquals(start, noProjection)
    }

    @Test
    fun flingTargetRespectsImeAndComposerSafeBounds() {
        val safeBounds = MascotBounds(0f, 0f, 1000f, 1200f)
        val target = MascotPosition.flingTarget(
            start = MascotPoint(100f, 1000f),
            velocityX = 0f,
            velocityY = 200_000f,
            bounds = safeBounds,
            itemWidth = 100f,
            itemHeight = 100f,
        )
        assertEquals(1100f, target.y, eps)
        assertTrue(target.y + 100f <= safeBounds.bottom + eps)
    }

    @Test
    fun clampNormalizedBoundsBothAxes() {
        assertEquals(MascotPoint(0f, 0f), MascotPosition.clampNormalized(MascotPoint(-2f, -0.1f)))
        assertEquals(MascotPoint(1f, 1f), MascotPosition.clampNormalized(MascotPoint(2f, 10f)))
        assertEquals(MascotPoint(0.25f, 0.75f), MascotPosition.clampNormalized(MascotPoint(0.25f, 0.75f)))
    }
}
