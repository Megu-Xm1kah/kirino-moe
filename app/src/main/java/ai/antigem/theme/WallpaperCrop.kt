package ai.antigem.theme

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculateCentroidSize
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Smallest remaining crop difference that counts as a pannable axis. */
internal const val WALLPAPER_CROP_EPSILON = 1e-4f

/**
 * The cover-crop geometry the wallpaper renderer uses, in image-height units (image width =
 * [imageAspect], image height = 1). Mirrors the cover calculation in `drawSurfacePicture`:
 * [cropWidth] x [cropHeight] is the visible source at zoom 1, [sourceWidth] x [sourceHeight] at
 * [zoom], and [availableX] x [availableY] is the source left over for normalized offsets.
 */
internal data class WallpaperCropGeometry(
    val imageAspect: Float,
    val viewportWidth: Float,
    val viewportHeight: Float,
    val zoom: Float,
    val coverScale: Float,
    val cropWidth: Float,
    val cropHeight: Float,
    val sourceWidth: Float,
    val sourceHeight: Float,
    val availableX: Float,
    val availableY: Float
) {
    val canPanX: Boolean get() = availableX > WALLPAPER_CROP_EPSILON
    val canPanY: Boolean get() = availableY > WALLPAPER_CROP_EPSILON
}

/**
 * Tracks motion since a gesture started until it passes the touch slop. Zoom changes are
 * multiplied together so a slow, gradual pinch still crosses the slop once its total scale change
 * is large enough; pan only counts movement on pannable crop axes so non-pannable drags remain
 * available to a surrounding scroll container.
 */
internal class WallpaperCropTouchSlop(private val touchSlop: Float) {
    private var accumulatedZoom = 1f
    private var accumulatedPan = Offset.Zero

    var pastTouchSlop: Boolean = false
        private set

    /** Adds one frame and returns whether the gesture has now passed the touch slop. */
    fun add(zoomChange: Float, pan: Offset, centroidSize: Float): Boolean {
        if (!pastTouchSlop) {
            if (zoomChange.isFinite() && zoomChange > 0f) {
                val nextZoom = accumulatedZoom * zoomChange
                if (nextZoom.isFinite() && nextZoom > 0f) accumulatedZoom = nextZoom
            }
            if (pan.x.isFinite() && pan.y.isFinite()) {
                accumulatedPan = Offset(
                    accumulatedPan.x + pan.x,
                    accumulatedPan.y + pan.y
                )
            }
            val zoomMotion = abs(1f - accumulatedZoom) * centroidSize
            if (zoomMotion > touchSlop || accumulatedPan.getDistance() > touchSlop) {
                pastTouchSlop = true
            }
        }
        return pastTouchSlop
    }
}

/**
 * Gestures for the wallpaper crop editor preview: pinch to zoom around the focal point (1..4) and
 * drag to move the normalized focus offsets within -1..1. Only the crop fields of [SurfaceStyle]
 * are changed; every other field is preserved.
 *
 * The latest [style], [imageAspect] and [onChange] are read through [rememberUpdatedState], so
 * the gesture coroutine never holds stale values. A drag that cannot move a pannable axis (for
 * example vertically while the cover crop only overflows horizontally at zoom 1) is left
 * unconsumed so a surrounding scroll container can handle it.
 */
@Composable
fun Modifier.wallpaperCropGestures(
    imageAspect: Float,
    style: SurfaceStyle,
    onChange: (SurfaceStyle) -> Unit
): Modifier {
    val latestAspect = rememberUpdatedState(imageAspect)
    val latestStyle = rememberUpdatedState(style)
    val latestOnChange = rememberUpdatedState(onChange)
    return this.pointerInput(Unit) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false)
            val touchSlop = WallpaperCropTouchSlop(viewConfiguration.touchSlop)
            var workingStyle: SurfaceStyle? = null
            var active = true
            while (active) {
                val event = awaitPointerEvent()
                if (event.changes.any { it.isConsumed }) break
                val viewportWidth = size.width.toFloat()
                val viewportHeight = size.height.toFloat()
                val aspect = latestAspect.value
                val current = workingStyle ?: latestStyle.value
                val zoomChange = event.calculateZoom()
                val panChange = event.calculatePan()
                val geometry = wallpaperCropGeometry(
                    imageAspect = aspect,
                    viewportWidth = viewportWidth,
                    viewportHeight = viewportHeight,
                    zoom = normalizedCropZoom(current)
                )
                val effectivePan = Offset(
                    if (geometry?.canPanX == true) panChange.x else 0f,
                    if (geometry?.canPanY == true) panChange.y else 0f
                )
                if (!touchSlop.pastTouchSlop) {
                    val centroidSize = event.calculateCentroidSize(useCurrent = false)
                    touchSlop.add(
                        zoomChange = zoomChange,
                        pan = effectivePan,
                        centroidSize = centroidSize
                    )
                }
                if (touchSlop.pastTouchSlop) {
                    val centroid = event.calculateCentroid(useCurrent = false)
                        .takeUnless { it == Offset.Unspecified }
                        ?: Offset(viewportWidth / 2f, viewportHeight / 2f)
                    val updated = applyWallpaperCropGesture(
                        style = current,
                        imageAspect = aspect,
                        viewportWidth = viewportWidth,
                        viewportHeight = viewportHeight,
                        centroid = centroid,
                        pan = panChange,
                        zoomChange = zoomChange
                    )
                    if (updated != current) {
                        workingStyle = updated
                        latestOnChange.value(updated)
                        event.changes.forEach { change ->
                            if (change.positionChanged()) change.consume()
                        }
                    }
                }
                active = event.changes.any { it.pressed }
            }
        }
    }
}

/**
 * Cover-crop geometry for an image of [imageAspect] in a viewport of [viewportWidth] x
 * [viewportHeight] at [zoom], or null when any input is non-finite or not positive.
 */
internal fun wallpaperCropGeometry(
    imageAspect: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    zoom: Float
): WallpaperCropGeometry? {
    if (!imageAspect.isFinite() || imageAspect <= 0f) return null
    if (!viewportWidth.isFinite() || viewportWidth <= 0f) return null
    if (!viewportHeight.isFinite() || viewportHeight <= 0f) return null
    if (!zoom.isFinite()) return null
    val z = zoom.coerceIn(SurfaceStyle.ZOOM_MIN, SurfaceStyle.ZOOM_MAX)
    val imageWidth = imageAspect
    val imageHeight = 1f
    val coverScale = max(viewportWidth / imageWidth, viewportHeight / imageHeight)
    val cropWidth = min(viewportWidth / coverScale, imageWidth)
    val cropHeight = min(viewportHeight / coverScale, imageHeight)
    val sourceWidth = (cropWidth / z).coerceIn(0f, imageWidth)
    val sourceHeight = (cropHeight / z).coerceIn(0f, imageHeight)
    return WallpaperCropGeometry(
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = z,
        coverScale = coverScale,
        cropWidth = cropWidth,
        cropHeight = cropHeight,
        sourceWidth = sourceWidth,
        sourceHeight = sourceHeight,
        availableX = (imageWidth - sourceWidth).coerceAtLeast(0f),
        availableY = (imageHeight - sourceHeight).coerceAtLeast(0f)
    )
}

/**
 * Applies a pan gesture in viewport pixels to the normalized offsets, bounding them to -1..1.
 * Axes with no available crop are left untouched.
 */
internal fun applyWallpaperCropPan(
    style: SurfaceStyle,
    imageAspect: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    pan: Offset
): SurfaceStyle {
    if (!pan.x.isFinite() || !pan.y.isFinite()) return style
    val geometry = wallpaperCropGeometry(
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = normalizedCropZoom(style)
    ) ?: return style
    var result = style
    if (pan.x != 0f && geometry.canPanX) {
        val old = normalizedCropOffset(style.offsetX)
        val delta = -2f * pan.x * geometry.sourceWidth /
            (viewportWidth * geometry.availableX)
        val next = (old + delta).coerceIn(SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX)
        if (next != style.offsetX) result = result.copy(offsetX = next)
    }
    if (pan.y != 0f && geometry.canPanY) {
        val old = normalizedCropOffset(style.offsetY)
        val delta = -2f * pan.y * geometry.sourceHeight /
            (viewportHeight * geometry.availableY)
        val next = (old + delta).coerceIn(SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX)
        if (next != style.offsetY) result = result.copy(offsetY = next)
    }
    return result
}

/**
 * Applies a pinch zoom around [centroid] (in viewport pixels), keeping the source point under the
 * focal point fixed, clamping zoom to [SurfaceStyle.ZOOM_MIN]..[SurfaceStyle.ZOOM_MAX] and
 * offsets to [SurfaceStyle.OFFSET_MIN]..[SurfaceStyle.OFFSET_MAX]. Axes that are not pannable at
 * the new zoom keep their existing offset value.
 */
internal fun applyWallpaperCropZoom(
    style: SurfaceStyle,
    imageAspect: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    zoomChange: Float,
    centroid: Offset
): SurfaceStyle {
    if (!zoomChange.isFinite() || zoomChange <= 0f || zoomChange == 1f) return style
    if (!centroid.x.isFinite() || !centroid.y.isFinite()) return style
    val oldZoom = normalizedCropZoom(style)
    val newZoom = (oldZoom * zoomChange)
        .coerceIn(SurfaceStyle.ZOOM_MIN, SurfaceStyle.ZOOM_MAX)
    if (newZoom == oldZoom) return style
    val oldGeometry = wallpaperCropGeometry(
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = oldZoom
    ) ?: return style
    val newGeometry = wallpaperCropGeometry(
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoom = newZoom
    ) ?: return style
    val focusX = (centroid.x / viewportWidth).coerceIn(0f, 1f)
    val focusY = (centroid.y / viewportHeight).coerceIn(0f, 1f)

    val oldOffsetX = normalizedCropOffset(style.offsetX)
    val oldOffsetY = normalizedCropOffset(style.offsetY)
    val oldSourceX = oldGeometry.availableX * (oldOffsetX + 1f) / 2f
    val oldSourceY = oldGeometry.availableY * (oldOffsetY + 1f) / 2f
    val focalSourceX = oldSourceX + focusX * oldGeometry.sourceWidth
    val focalSourceY = oldSourceY + focusY * oldGeometry.sourceHeight

    val nextOffsetX = if (newGeometry.canPanX) {
        val sourceX = (focalSourceX - focusX * newGeometry.sourceWidth)
            .coerceIn(0f, newGeometry.availableX)
        ((2f * sourceX / newGeometry.availableX) - 1f)
            .coerceIn(SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX)
    } else {
        style.offsetX
    }
    val nextOffsetY = if (newGeometry.canPanY) {
        val sourceY = (focalSourceY - focusY * newGeometry.sourceHeight)
            .coerceIn(0f, newGeometry.availableY)
        ((2f * sourceY / newGeometry.availableY) - 1f)
            .coerceIn(SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX)
    } else {
        style.offsetY
    }
    return style.copy(zoom = newZoom, offsetX = nextOffsetX, offsetY = nextOffsetY)
}

/**
 * Applies one combined transform gesture: focal zoom first, then pan with the resulting crop.
 */
internal fun applyWallpaperCropGesture(
    style: SurfaceStyle,
    imageAspect: Float,
    viewportWidth: Float,
    viewportHeight: Float,
    centroid: Offset,
    pan: Offset,
    zoomChange: Float
): SurfaceStyle {
    val zoomed = applyWallpaperCropZoom(
        style = style,
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        zoomChange = zoomChange,
        centroid = centroid
    )
    return applyWallpaperCropPan(
        style = zoomed,
        imageAspect = imageAspect,
        viewportWidth = viewportWidth,
        viewportHeight = viewportHeight,
        pan = pan
    )
}

private fun normalizedCropZoom(style: SurfaceStyle): Float =
    style.zoom
        ?.takeIf { it.isFinite() }
        ?.coerceIn(SurfaceStyle.ZOOM_MIN, SurfaceStyle.ZOOM_MAX)
        ?: SurfaceStyle.ZOOM_MIN

private fun normalizedCropOffset(value: Float?): Float =
    value
        ?.takeIf { it.isFinite() }
        ?.coerceIn(SurfaceStyle.OFFSET_MIN, SurfaceStyle.OFFSET_MAX)
        ?: 0f
