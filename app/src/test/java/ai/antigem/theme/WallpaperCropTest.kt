package ai.antigem.theme

import androidx.compose.ui.geometry.Offset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class WallpaperCropTest {
    private val delta = 0.0001f

    @Test
    fun coverGeometryMatchesRendererCoverCrop() {
        // Wide image in a square viewport: full height, half the width, horizontal overflow only.
        val wide = wallpaperCropGeometry(
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            zoom = 1f
        )
        assertNotNull(wide)
        wide!!
        assertEquals(100f, wide.coverScale, delta)
        assertEquals(1f, wide.cropWidth, delta)
        assertEquals(1f, wide.cropHeight, delta)
        assertEquals(1f, wide.sourceWidth, delta)
        assertEquals(1f, wide.sourceHeight, delta)
        assertEquals(1f, wide.availableX, delta)
        assertEquals(0f, wide.availableY, delta)
        assertTrue(wide.canPanX)
        assertFalse(wide.canPanY)
    }

    @Test
    fun viewportMatchingImageAspectHasNoCropAtZoomOne() {
        val wide = wallpaperCropGeometry(2f, 200f, 100f, 1f)!!
        assertEquals(2f, wide.cropWidth, delta)
        assertEquals(1f, wide.cropHeight, delta)
        assertEquals(0f, wide.availableX, delta)
        assertEquals(0f, wide.availableY, delta)
        assertFalse(wide.canPanX)
        assertFalse(wide.canPanY)

        val tall = wallpaperCropGeometry(0.5f, 100f, 200f, 1f)!!
        assertEquals(0.5f, tall.cropWidth, delta)
        assertEquals(1f, tall.cropHeight, delta)
        assertEquals(0f, tall.availableX, delta)
        assertEquals(0f, tall.availableY, delta)
        assertFalse(tall.canPanX)
        assertFalse(tall.canPanY)
    }

    @Test
    fun tallImageHasVerticalCrop() {
        val tall = wallpaperCropGeometry(0.5f, 100f, 100f, 1f)!!
        assertEquals(200f, tall.coverScale, delta)
        assertEquals(0.5f, tall.cropWidth, delta)
        assertEquals(0.5f, tall.cropHeight, delta)
        assertEquals(0f, tall.availableX, delta)
        assertEquals(0.5f, tall.availableY, delta)
        assertFalse(tall.canPanX)
        assertTrue(tall.canPanY)
    }

    @Test
    fun zoomShrinksSourceCropAndOpensBothAxes() {
        val zoomed = wallpaperCropGeometry(2f, 100f, 100f, 2f)!!
        assertEquals(0.5f, zoomed.sourceWidth, delta)
        assertEquals(0.5f, zoomed.sourceHeight, delta)
        assertEquals(1.5f, zoomed.availableX, delta)
        assertEquals(0.5f, zoomed.availableY, delta)
        assertTrue(zoomed.canPanX)
        assertTrue(zoomed.canPanY)
    }

    @Test
    fun invalidGeometryReturnsNull() {
        assertNull(wallpaperCropGeometry(0f, 100f, 100f, 1f))
        assertNull(wallpaperCropGeometry(-1f, 100f, 100f, 1f))
        assertNull(wallpaperCropGeometry(Float.NaN, 100f, 100f, 1f))
        assertNull(wallpaperCropGeometry(2f, 0f, 100f, 1f))
        assertNull(wallpaperCropGeometry(2f, 100f, -1f, 1f))
        assertNull(wallpaperCropGeometry(2f, 100f, 100f, Float.NaN))
    }

    @Test
    fun panChangesOnlyPannableAxisWithinBoundsAndPreservesUnrelatedValues() {
        val base = SurfaceStyle(
            wallpaper = "image",
            fade = 0.35f,
            zoom = 1f,
            offsetX = 0f,
            offsetY = 0.25f,
            vignette = 0.4f,
            opacity = 0.6f,
            blurDp = 12f,
            borderDp = 2f,
            cornerDp = 18f,
            ambient = "stars"
        )
        val panned = applyWallpaperCropPan(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(-10f, 40f)
        )
        assertEquals(0.2f, panned.offsetX!!, delta)
        // Vertically there is no crop at zoom 1, so the offset is preserved untouched.
        assertEquals(0.25f, panned.offsetY!!, delta)
        assertEquals(base.wallpaper, panned.wallpaper)
        assertEquals(base.fade, panned.fade)
        assertEquals(base.vignette, panned.vignette)
        assertEquals(base.opacity, panned.opacity)
        assertEquals(base.blurDp, panned.blurDp)
        assertEquals(base.borderDp, panned.borderDp)
        assertEquals(base.cornerDp, panned.cornerDp)
        assertEquals(base.ambient, panned.ambient)

        val clamped = applyWallpaperCropPan(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(-10000f, 0f)
        )
        assertEquals(1f, clamped.offsetX!!, delta)

        val otherClamped = applyWallpaperCropPan(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(10000f, 0f)
        )
        assertEquals(-1f, otherClamped.offsetX!!, delta)
    }

    @Test
    fun verticalPanIsIgnoredWhenOnlyHorizontalCropExists() {
        val base = SurfaceStyle(zoom = 1f, offsetX = 0.1f, offsetY = null)
        val result = applyWallpaperCropPan(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(0f, 50f)
        )
        assertEquals(base, result)
    }

    @Test
    fun zoomedCropPansBothAxes() {
        val base = SurfaceStyle(zoom = 2f, offsetX = 0f, offsetY = 0f)
        val result = applyWallpaperCropPan(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(10f, 10f)
        )
        // source/available: X 0.5/1.5, Y 0.5/0.5
        assertEquals(-1f / 15f, result.offsetX!!, delta)
        assertEquals(-0.2f, result.offsetY!!, delta)
    }

    @Test
    fun focalPinchZoomKeepsSourceUnderFocalPointFixed() {
        val base = SurfaceStyle(
            zoom = 1f,
            offsetX = 0f,
            offsetY = 0f,
            wallpaper = "art:starry_night",
            fade = 0.2f
        )
        val zoomed = applyWallpaperCropZoom(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            zoomChange = 2f,
            centroid = Offset(25f, 50f)
        )
        assertEquals(2f, zoomed.zoom!!, delta)
        assertEquals(-1f / 6f, zoomed.offsetX!!, delta)
        assertEquals(0f, zoomed.offsetY!!, delta)
        assertEquals(base.wallpaper, zoomed.wallpaper)
        assertEquals(base.fade, zoomed.fade)

        val oldGeometry = wallpaperCropGeometry(2f, 100f, 100f, 1f)!!
        val newGeometry = wallpaperCropGeometry(2f, 100f, 100f, 2f)!!
        val focusX = 25f / 100f
        val oldSourceX = oldGeometry.availableX * (base.offsetX!! + 1f) / 2f
        val newSourceX = newGeometry.availableX * (zoomed.offsetX!! + 1f) / 2f
        val focalBefore = oldSourceX + focusX * oldGeometry.sourceWidth
        val focalAfter = newSourceX + focusX * newGeometry.sourceWidth
        assertEquals(focalBefore, focalAfter, delta)
    }

    @Test
    fun pinchZoomClampsToRangeAndPreservesUnrelatedValues() {
        val base = SurfaceStyle(
            wallpaper = "image",
            fade = 0.5f,
            zoom = 3f,
            offsetX = 0.25f,
            offsetY = -0.25f,
            vignette = 0.7f,
            ambient = "aurora"
        )
        val zoomedIn = applyWallpaperCropZoom(
            style = base,
            imageAspect = 1f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            zoomChange = 10f,
            centroid = Offset(50f, 50f)
        )
        assertEquals(SurfaceStyle.ZOOM_MAX, zoomedIn.zoom!!, delta)
        assertEquals(base.wallpaper, zoomedIn.wallpaper)
        assertEquals(base.fade, zoomedIn.fade)
        assertEquals(base.vignette, zoomedIn.vignette)
        assertEquals(base.ambient, zoomedIn.ambient)

        val zoomedOut = applyWallpaperCropZoom(
            style = base,
            imageAspect = 1f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            zoomChange = 0.01f,
            centroid = Offset(50f, 50f)
        )
        assertEquals(SurfaceStyle.ZOOM_MIN, zoomedOut.zoom!!, delta)
        assertEquals(base.wallpaper, zoomedOut.wallpaper)
        assertEquals(base.fade, zoomedOut.fade)
        assertEquals(base.vignette, zoomedOut.vignette)
        assertEquals(base.ambient, zoomedOut.ambient)
    }

    @Test
    fun combinedGestureAppliesFocalZoomThenPan() {
        val base = SurfaceStyle(zoom = 1f, offsetX = 0f, offsetY = 0f)
        val combined = applyWallpaperCropGesture(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            centroid = Offset(50f, 50f),
            pan = Offset(-10f, 0f),
            zoomChange = 2f
        )
        val zoomedOnly = applyWallpaperCropZoom(
            style = base,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            zoomChange = 2f,
            centroid = Offset(50f, 50f)
        )
        val expected = applyWallpaperCropPan(
            style = zoomedOnly,
            imageAspect = 2f,
            viewportWidth = 100f,
            viewportHeight = 100f,
            pan = Offset(-10f, 0f)
        )
        assertEquals(expected, combined)
    }

    @Test
    fun slowMultiFramePinchCrossesTouchSlopWithoutJumping() {
        val slop = WallpaperCropTouchSlop(touchSlop = 18f)
        val frameZoom = 1.001f
        val centroidSize = 500f
        val singleFrameMotion = kotlin.math.abs(1f - frameZoom) * centroidSize
        assertTrue(singleFrameMotion < 18f)

        var style = SurfaceStyle(zoom = 1f, offsetX = 0f, offsetY = 0f)
        var crossedAtFrame = -1
        var frames = 0
        while (frames < 200 && !slop.pastTouchSlop) {
            val past = slop.add(
                zoomChange = frameZoom,
                pan = Offset.Zero,
                centroidSize = centroidSize
            )
            if (past) {
                crossedAtFrame = frames
                // Only the crossing frame's small delta is applied: no accumulated zoom jump.
                style = applyWallpaperCropZoom(
                    style = style,
                    imageAspect = 1f,
                    viewportWidth = 100f,
                    viewportHeight = 100f,
                    zoomChange = frameZoom,
                    centroid = Offset(50f, 50f)
                )
            }
            frames++
        }
        assertTrue(crossedAtFrame > 1)
        assertEquals(frameZoom, style.zoom!!, delta)
    }

    @Test
    fun touchSlopIgnoresScrollOnNonPannableAxisAndUsesCumulativePan() {
        val slop = WallpaperCropTouchSlop(touchSlop = 18f)
        repeat(100) {
            assertFalse(slop.add(zoomChange = 1f, pan = Offset.Zero, centroidSize = 500f))
        }
        val panSlop = WallpaperCropTouchSlop(touchSlop = 18f)
        repeat(9) {
            assertFalse(panSlop.add(zoomChange = 1f, pan = Offset(2f, 0f), centroidSize = 500f))
        }
        assertTrue(panSlop.add(zoomChange = 1f, pan = Offset(2f, 0f), centroidSize = 500f))
    }

    @Test
    fun invalidAndNoOpTransformsReturnTheSameStyle() {
        val base = SurfaceStyle(zoom = 2f, offsetX = 0.3f, offsetY = -0.4f)
        assertSame(
            base,
            applyWallpaperCropPan(base, 2f, 100f, 100f, Offset(Float.NaN, 0f))
        )
        assertSame(
            base,
            applyWallpaperCropPan(base, 0f, 100f, 100f, Offset(10f, 10f))
        )
        assertSame(
            base,
            applyWallpaperCropZoom(base, 2f, 100f, 100f, 1f, Offset(50f, 50f))
        )
        assertSame(
            base,
            applyWallpaperCropZoom(base, 2f, 100f, 100f, Float.NaN, Offset(50f, 50f))
        )
        assertSame(
            base,
            applyWallpaperCropZoom(base, 2f, 100f, 100f, 2f, Offset(Float.NaN, 0f))
        )
        // Already at the upper bound: zooming in further is a no-op.
        val maxZoom = base.copy(zoom = 4f)
        assertSame(
            maxZoom,
            applyWallpaperCropZoom(maxZoom, 2f, 100f, 100f, 2f, Offset(50f, 50f))
        )
    }
}
