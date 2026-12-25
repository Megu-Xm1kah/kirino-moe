package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.CacheDrawScope
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.max

/** Default material tint over a blurred wallpaper, when [SurfaceStyle.opacity] is unset. */
private const val DEFAULT_BLUR_TINT = 0.80f
/** Translucent fallback when blur was asked for but the picture or Android 12+ RenderEffect is missing. */
private const val FALLBACK_BLUR_TINT = 0.88f
/** Most padding put around a material layer so the blur can sample the wallpaper past its edges. */
private val MAX_BLUR_PAD = 64.dp

/**
 * A material background layer for [surface] with real wallpaper backdrop blur when [blurDp] is positive and the
 * device supports Android 12+ [BlurEffect].
 *
 * The only thing put in the blurred layer is the already-rendered static wallpaper [ImageBitmap], aligned with the
 * wallpaper under this element and clipped to [shape]. No foreground content is captured, no pixels are read and no
 * composition is drawn back into itself. A null/zero [blurDp] keeps the old plain fill and border with no layer or
 * transformation. When the user-local "Disable material blur" switch is on (or the device does not support Android 12+
 * [BlurEffect]), the expensive backdrop/layer path is skipped entirely and a readable translucent fill is used,
 * including for glass materials. Image blur elsewhere is not affected.
 */
@Composable
fun Modifier.wallpaperBackdropMaterial(
    surface: SurfaceKind,
    shape: Shape,
    fill: Color,
    opacity: Float?,
    borderWidth: Dp,
    borderColor: Color,
    blurDp: Dp?
): Modifier {
    val materialBlurDisabled = rememberMaterialBlurDisabled()
    val blur = blurDp?.coerceIn(0.dp, 32.dp)
    if (blur == null || blur <= 0.dp) {
        return this.paintMaterialFill(shape, SurfaceMaterial.withOpacity(fill, opacity), borderWidth, borderColor)
    }
    if (!shouldUseMaterialBackdropBlur(blurDp, materialBlurDisabled, android.os.Build.VERSION.SDK_INT)) {
        return this.paintMaterialFill(
            shape,
            materialBlurFallbackFill(fill, opacity),
            borderWidth,
            borderColor
        )
    }
    return this.blurredWallpaperMaterial(surface, shape, fill, opacity, borderWidth, borderColor, blur)
}

/** Paints the plain material fill and border (no blur, no layer). */
private fun Modifier.paintMaterialFill(shape: Shape, fill: Color, borderWidth: Dp, borderColor: Color): Modifier =
    drawWithCache {
        val path = shapePath(shape)
        onDrawBehind {
            if (fill.alpha > 0f) drawPath(path, fill)
            if (borderWidth > 0.dp) drawPath(path, borderColor, style = Stroke(width = borderWidth.toPx()))
        }
    }

/** Paints the blurred wallpaper slice, then the material fill and border, all clipped to [shape]. */
@Composable
private fun Modifier.blurredWallpaperMaterial(
    surface: SurfaceKind,
    shape: Shape,
    fill: Color,
    opacity: Float?,
    borderWidth: Dp,
    borderColor: Color,
    blurDp: Dp
): Modifier {
    val key = sharedWallpaperKey(surface)
    val layer = rememberGraphicsLayer()
    val position = remember { mutableStateOf(Offset.Zero) }
    val window = LocalWindowInfo.current.containerSize
    val rootArea = if (surface == SurfaceKind.CHAT) window else IntSize.Zero
    return this
        .onGloballyPositioned { coords -> position.value = coords.positionInRoot() }
        .drawWithCache {
            val path = shapePath(shape)
            val blurRadius = blurDp.toPx()
            val maxPad = MAX_BLUR_PAD.toPx()
            val pad = ceil(blurRadius * 2f).toInt().coerceIn(0, maxPad.toInt())
            onDrawBehind {
                // subscribe this draw to pictures becoming ready and to cache trims
                sharedWallpaperVersion()
                val image = key?.let { sharedWallpaperImage(it) }
                val area = if (surface == SurfaceKind.SIDEBAR) {
                    IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1))
                } else rootArea
                var blurred = false
                if (image != null && area.width > 0 && area.height > 0) {
                    try {
                        val scale = max(1f, max(area.width / image.width.toFloat(), area.height / image.height.toFloat()))
                        val dstW = (image.width * scale).toInt().coerceAtLeast(1)
                        val dstH = (image.height * scale).toInt().coerceAtLeast(1)
                        val layerW = size.width.toInt().coerceAtLeast(1) + pad * 2
                        val layerH = size.height.toInt().coerceAtLeast(1) + pad * 2
                        layer.compositingStrategy = CompositingStrategy.Offscreen
                        layer.renderEffect = BlurEffect(blurRadius, blurRadius, TileMode.Clamp)
                        val translation = wallpaperBackdropTranslation(surface, pad, position.value)
                        layer.record(size = IntSize(layerW, layerH)) {
                            translate(left = translation.x, top = translation.y) {
                                drawImage(
                                    image = image,
                                    dstSize = IntSize(dstW, dstH),
                                    filterQuality = FilterQuality.High
                                )
                            }
                        }
                        clipPath(path) {
                            translate(left = -pad.toFloat(), top = -pad.toFloat()) {
                                drawLayer(layer)
                            }
                        }
                        blurred = true
                    } catch (_: Throwable) {
                        // any drawing failure keeps the translucent fallback below
                    }
                }
                val fillAlpha = opacity?.coerceIn(0f, 1f) ?: if (blurred) DEFAULT_BLUR_TINT else FALLBACK_BLUR_TINT
                val materialFill = fill.copy(alpha = fill.alpha * fillAlpha)
                if (materialFill.alpha > 0f) drawPath(path, materialFill)
                if (borderWidth > 0.dp) drawPath(path, borderColor, style = Stroke(width = borderWidth.toPx()))
            }
        }
}

/**
 * Offset that maps the cached wallpaper into the offscreen blur layer. Chat materials are placed inside the window,
 * so their root position is subtracted; the sidebar draws against its own drawer-local origin (the drawer moves as it
 * opens, so following its root position would slide the wallpaper slice out of alignment).
 */
internal fun wallpaperBackdropTranslation(surface: SurfaceKind, pad: Int, positionInRoot: Offset): Offset {
    val origin = if (surface == SurfaceKind.SIDEBAR) Offset.Zero else positionInRoot
    return Offset(pad - origin.x, pad - origin.y)
}

private fun CacheDrawScope.shapePath(shape: Shape): Path =
    Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@shapePath)) }
