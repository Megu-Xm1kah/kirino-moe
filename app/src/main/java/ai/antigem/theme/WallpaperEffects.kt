package ai.antigem.theme

import android.os.Build
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Wallpaper-only effects resolved from a surface's [SurfaceStyle]: blur, brightness, saturation and dim.
 *
 * `wallpaperBlurDp` is deliberately nullable: null preserves the legacy `ChatWallpaper.soften` switch as a mild
 * blur, while an explicit 0 requests a sharp picture. Brightness and saturation default to 1 (unchanged) and dim to
 * 0 (no darkening). All effects apply to the wallpaper picture only, never to foreground content.
 */
data class WallpaperEffects(
    /** Requested wallpaper blur in dp, or null to follow [legacySoften]. */
    val requestedBlurDp: Float?,
    val brightness: Float,
    val saturation: Float,
    val dim: Float,
    val legacySoften: Boolean
) {
    /** Effective wallpaper-only blur in dp (0 = sharp). */
    val blurDp: Float
        get() = resolveWallpaperBlurDp(requestedBlurDp, legacySoften)

    val hasBlur: Boolean get() = blurDp > 0f

    val hasColorEffects: Boolean get() = brightness != BRIGHTNESS_DEFAULT || saturation != SATURATION_DEFAULT || dim != DIM_DEFAULT

    /** True when the style explicitly asked for any wallpaper effect (not just inherited legacy soften). */
    val customized: Boolean get() = requestedBlurDp != null ||
        brightness != BRIGHTNESS_DEFAULT || saturation != SATURATION_DEFAULT || dim != DIM_DEFAULT

    /** True when no blur or color adjustment is active. */
    val isDefault: Boolean get() = !hasBlur && !hasColorEffects

    /** Blur can use the hardware layer only on Android 12+; older versions fall back to the soft picture. */
    val usesGpuBlur: Boolean get() = hasBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

    /** Part of the shared wallpaper and live cache keys; empty for a completely unchanged picture. */
    fun keyPart(): String =
        if (isDefault) ""
        else "|wpBlur=$blurDp|bright=$brightness|sat=$saturation|dim=$dim"

    /**
     * Picture to draw: the sharp picture by default, with the soft copy only as a fallback when sharp is missing or
     * when the device cannot run the requested hardware blur.
     */
    fun imageOf(picture: WallpaperImage, supportsBlur: Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S): ImageBitmap =
        if (prefersSoftImage(picture.sharp != null, blurDp, supportsBlur)) picture.soft else (picture.sharp ?: picture.soft)

    /** Color filter for brightness/saturation/dim, or null when all three are unchanged. */
    fun colorFilter(): ColorFilter? =
        if (!hasColorEffects) null else ColorFilter.colorMatrix(ColorMatrix(wallpaperColorMatrixValues(brightness, saturation, dim)))

    companion object {
        const val WALLPAPER_BLUR_DP_MIN = 0f
        const val WALLPAPER_BLUR_DP_MAX = 32f
        const val BRIGHTNESS_MIN = 0f
        const val BRIGHTNESS_MAX = 2f
        const val BRIGHTNESS_DEFAULT = 1f
        const val SATURATION_MIN = 0f
        const val SATURATION_MAX = 2f
        const val SATURATION_DEFAULT = 1f
        const val DIM_MIN = 0f
        const val DIM_MAX = 1f
        const val DIM_DEFAULT = 0f

        /** Mild blur used when the nullable blur field is unset and the legacy soften switch is on. */
        const val LEGACY_SOFTEN_BLUR_DP = 8f

        fun resolve(
            wallpaperBlurDp: Float?,
            brightness: Float?,
            saturation: Float?,
            dim: Float?,
            legacySoften: Boolean
        ): WallpaperEffects = WallpaperEffects(
            requestedBlurDp = wallpaperBlurDp?.takeIf { it.isFinite() },
            brightness = clampOrDefault(brightness, BRIGHTNESS_DEFAULT, BRIGHTNESS_MIN, BRIGHTNESS_MAX),
            saturation = clampOrDefault(saturation, SATURATION_DEFAULT, SATURATION_MIN, SATURATION_MAX),
            dim = clampOrDefault(dim, DIM_DEFAULT, DIM_MIN, DIM_MAX),
            legacySoften = legacySoften
        )

        fun from(style: SurfaceStyle?, legacySoften: Boolean = ChatWallpaper.soften): WallpaperEffects = resolve(
            wallpaperBlurDp = style?.wallpaperBlurDp,
            brightness = style?.brightness,
            saturation = style?.saturation,
            dim = style?.dim,
            legacySoften = legacySoften
        )

        private fun clampOrDefault(value: Float?, default: Float, min: Float, max: Float): Float =
            value?.takeIf { it.isFinite() }?.coerceIn(min, max) ?: default
    }
}

internal fun resolveWallpaperBlurDp(requestedBlurDp: Float?, legacySoften: Boolean): Float {
    val raw = requestedBlurDp?.takeIf { it.isFinite() }
        ?: return if (legacySoften) WallpaperEffects.LEGACY_SOFTEN_BLUR_DP else 0f
    return raw.coerceIn(WallpaperEffects.WALLPAPER_BLUR_DP_MIN, WallpaperEffects.WALLPAPER_BLUR_DP_MAX)
}

internal fun prefersSoftImage(hasSharp: Boolean, blurDp: Float, supportsBlur: Boolean): Boolean =
    !hasSharp || (blurDp > 0f && !supportsBlur)

/**
 * Row-major 4x5 color matrix applying saturation, brightness and dim to RGB while preserving alpha.
 */
internal fun wallpaperColorMatrixValues(brightness: Float, saturation: Float, dim: Float): FloatArray {
    val b = brightness.coerceIn(WallpaperEffects.BRIGHTNESS_MIN, WallpaperEffects.BRIGHTNESS_MAX)
    val s = saturation.coerceIn(WallpaperEffects.SATURATION_MIN, WallpaperEffects.SATURATION_MAX)
    val d = dim.coerceIn(WallpaperEffects.DIM_MIN, WallpaperEffects.DIM_MAX)
    val gain = b * (1f - d)
    val invSat = 1f - s
    val r = 0.213f * invSat
    val g = 0.715f * invSat
    val bl = 0.072f * invSat
    return floatArrayOf(
        (r + s) * gain, g * gain, bl * gain, 0f, 0f,
        r * gain, (g + s) * gain, bl * gain, 0f, 0f,
        r * gain, g * gain, (bl + s) * gain, 0f, 0f,
        0f, 0f, 0f, 1f, 0f
    )
}

/**
 * Draws a picture-based surface wallpaper with its effects, then the theme fade and vignette.
 *
 * When [blurLayer] is supplied on Android 12+, the blur is a real Gaussian [BlurEffect] on an offscreen layer that
 * contains only the wallpaper picture. Foreground content is never part of that layer. On older Android versions or
 * without a layer, the soft fallback picture is used instead and drawn unchanged.
 */
internal fun DrawScope.drawWallpaperPicture(
    image: ImageBitmap,
    base: Color,
    fade: Float,
    framing: SurfaceFraming,
    effects: WallpaperEffects,
    blurLayer: GraphicsLayer? = null
) {
    val filter = effects.colorFilter()
    if (effects.usesGpuBlur && blurLayer != null) {
        val radius = effects.blurDp.dp.toPx()
        blurLayer.compositingStrategy = CompositingStrategy.Offscreen
        blurLayer.renderEffect = BlurEffect(radius, radius, TileMode.Clamp)
        blurLayer.record(
            size = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
        ) {
            drawWallpaperFramedPicture(image, framing, filter)
        }
        drawLayer(blurLayer)
    } else {
        drawWallpaperFramedPicture(image, framing, filter)
    }
    if (fade > 0f) drawRect(base.copy(alpha = fade.coerceIn(0f, 1f)))
    drawSurfaceVignette(base, framing.vignette)
}

/** Draws [image] with the framing's crop, zoom and offsets, filtered, and an optional color filter. */
internal fun DrawScope.drawWallpaperFramedPicture(
    image: ImageBitmap,
    framing: SurfaceFraming,
    colorFilter: ColorFilter?
) {
    val iw = image.width.toFloat()
    val ih = image.height.toFloat()
    if (iw <= 0f || ih <= 0f || size.width <= 0f || size.height <= 0f) return
    val cover = max(size.width / iw, size.height / ih)
    val cropW = (size.width / cover).coerceAtMost(iw)
    val cropH = (size.height / cover).coerceAtMost(ih)
    val zoom = framing.zoom.coerceIn(1f, 4f)
    val srcW = (cropW / zoom).coerceAtLeast(1f).coerceAtMost(iw)
    val srcH = (cropH / zoom).coerceAtLeast(1f).coerceAtMost(ih)
    val availX = (iw - srcW).coerceAtLeast(0f)
    val availY = (ih - srcH).coerceAtLeast(0f)
    val tx = (framing.offsetX.coerceIn(-1f, 1f) + 1f) / 2f
    val ty = (framing.offsetY.coerceIn(-1f, 1f) + 1f) / 2f
    val srcX = (availX * tx).coerceIn(0f, availX)
    val srcY = (availY * ty).coerceIn(0f, availY)
    drawImage(
        image = image,
        srcOffset = IntOffset(srcX.toInt(), srcY.toInt()),
        srcSize = IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)),
        dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
        colorFilter = colorFilter,
        filterQuality = FilterQuality.High
    )
}

/**
 * Renders one finished picture wallpaper offscreen for the shared page cache, including color effects and blur.
 * On Android 12+ the picture is rendered sharp and then blurred in software so the cached bitmap itself carries
 * the effect; older versions fall back to the soft picture resolved by [WallpaperEffects.imageOf].
 */
internal fun renderWallpaperPicture(
    size: IntSize,
    density: Density,
    base: Color,
    image: ImageBitmap,
    fade: Float,
    framing: SurfaceFraming,
    effects: WallpaperEffects
): ImageBitmap {
    val width = size.width.coerceAtLeast(1)
    val height = size.height.coerceAtLeast(1)
    val out = ImageBitmap(width, height)
    CanvasDrawScope().draw(
        density = density,
        layoutDirection = LayoutDirection.Ltr,
        canvas = Canvas(out),
        size = Size(width.toFloat(), height.toFloat())
    ) {
        drawRect(base)
        drawWallpaperFramedPicture(image, framing, effects.colorFilter())
        if (fade > 0f) drawRect(base.copy(alpha = fade.coerceIn(0f, 1f)))
        drawSurfaceVignette(base, framing.vignette)
    }
    if (effects.hasBlur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        val radius = with(density) { effects.blurDp.dp.toPx() }.roundToInt()
        if (radius > 0) applySoftwareGaussianBlur(out, radius)
    }
    return out
}

private fun applySoftwareGaussianBlur(image: ImageBitmap, radius: Int) {
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0 || radius <= 0) return
    // This pixel buffer is owned by the caller: blur it in place with a single scratch buffer instead of
    // allocating a second full-screen copy through gaussianBlurArgb.
    val pixels = IntArray(w * h)
    image.readPixels(pixels)
    val scratch = IntArray(pixels.size)
    gaussianBlurArgbInPlace(pixels, scratch, w, h, radius)
    image.asAndroidBitmap().setPixels(pixels, 0, w, 0, 0, w, h)
}

/**
 * Three box-blur passes (a close Gaussian approximation) over ARGB pixels, with clamped edges.
 * Non-mutating contract: [pixels] is left untouched and the blurred result is a new array.
 */
internal fun gaussianBlurArgb(pixels: IntArray, width: Int, height: Int, radius: Int, passes: Int = 3): IntArray {
    if (width <= 0 || height <= 0 || radius <= 0 || pixels.isEmpty()) return pixels.copyOf()
    val result = pixels.copyOf()
    val scratch = IntArray(result.size)
    gaussianBlurArgbInPlace(result, scratch, width, height, radius, passes)
    return result
}

/**
 * Blurs [pixels] in place using the caller-owned [scratch] buffer. Used by the offscreen cached-wallpaper path
 * where [pixels] is already an owned copy; [gaussianBlurArgb] keeps its non-mutating contract for other callers.
 */
internal fun gaussianBlurArgbInPlace(
    pixels: IntArray,
    scratch: IntArray,
    width: Int,
    height: Int,
    radius: Int,
    passes: Int = 3
) {
    if (width <= 0 || height <= 0 || radius <= 0 || pixels.isEmpty()) return
    require(scratch.size >= width * height) { "scratch buffer must hold width * height pixels" }
    repeat(passes.coerceAtLeast(1)) {
        boxBlurHorizontal(pixels, scratch, width, height, radius)
        boxBlurVertical(scratch, pixels, width, height, radius)
    }
}

private fun boxBlurHorizontal(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
    val window = radius * 2 + 1
    for (y in 0 until height) {
        val row = y * width
        var sa = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (k in -radius..radius) {
            val p = src[row + k.coerceIn(0, width - 1)]
            sa += (p ushr 24) and 0xFF
            sr += (p shr 16) and 0xFF
            sg += (p shr 8) and 0xFF
            sb += p and 0xFF
        }
        for (x in 0 until width) {
            dst[row + x] = ((sa / window) shl 24) or
                ((sr / window) shl 16) or
                ((sg / window) shl 8) or
                (sb / window)
            val out = src[row + (x - radius).coerceIn(0, width - 1)]
            val inn = src[row + (x + radius + 1).coerceIn(0, width - 1)]
            sa += ((inn ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
            sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            sb += (inn and 0xFF) - (out and 0xFF)
        }
    }
}

private fun boxBlurVertical(src: IntArray, dst: IntArray, width: Int, height: Int, radius: Int) {
    val window = radius * 2 + 1
    for (x in 0 until width) {
        var sa = 0
        var sr = 0
        var sg = 0
        var sb = 0
        for (k in -radius..radius) {
            val p = src[k.coerceIn(0, height - 1) * width + x]
            sa += (p ushr 24) and 0xFF
            sr += (p shr 16) and 0xFF
            sg += (p shr 8) and 0xFF
            sb += p and 0xFF
        }
        for (y in 0 until height) {
            dst[y * width + x] = ((sa / window) shl 24) or
                ((sr / window) shl 16) or
                ((sg / window) shl 8) or
                (sb / window)
            val out = src[(y - radius).coerceIn(0, height - 1) * width + x]
            val inn = src[(y + radius + 1).coerceIn(0, height - 1) * width + x]
            sa += ((inn ushr 24) and 0xFF) - ((out ushr 24) and 0xFF)
            sr += ((inn shr 16) and 0xFF) - ((out shr 16) and 0xFF)
            sg += ((inn shr 8) and 0xFF) - ((out shr 8) and 0xFF)
            sb += (inn and 0xFF) - (out and 0xFF)
        }
    }
}
