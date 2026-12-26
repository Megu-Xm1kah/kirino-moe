package ai.antigem.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.max
import kotlin.math.min

/** The surfaces that can carry their own appearance. */
enum class SurfaceKind { CHAT, SIDEBAR, TERMINAL }

/**
 * One surface's appearance with every missing value filled in by the old renderer's default:
 * no wallpaper override, the existing fade, zoom 1 (plain cover crop), centered offsets and no vignette.
 */
data class SurfaceFraming(
    val wallpaper: String? = null,
    val fade: Float? = null,
    val zoom: Float = 1f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val vignette: Float = 0f,
    /** True when at least one field was set; lets callers keep the old cache key and path byte for byte. */
    val customized: Boolean = false
) {
    /** Part of the shared wallpaper cache key; empty for the default framing so old keys do not change. */
    fun keyPart(): String =
        if (!customized) ""
        else "|wp=$wallpaper|fade=$fade|zoom=$zoom|ox=$offsetX|oy=$offsetY|vig=$vignette"
}

/**
 * Resolves per-surface appearance for the chat, sidebar and terminal.
 *
 * A [SurfaceStyle] becomes a [SurfaceFraming]. A null value always inherits the current behavior.
 */
object SurfaceWallpaper {
    /**
     * The appearance style of [surface] on [theme], or null when the theme leaves it alone. The theme's global
     * appearance layer is merged underneath the surface's own style, so global choices cascade to every surface
     * unless the surface overrides them.
     */
    fun styleOf(theme: AppTheme, surface: SurfaceKind): SurfaceStyle? {
        val appearance = theme.appearance ?: return null
        val specific = when (surface) {
            SurfaceKind.CHAT -> appearance.chat
            SurfaceKind.SIDEBAR -> appearance.sidebar
            SurfaceKind.TERMINAL -> appearance.terminal
        }
        val global = appearance.global
        if (global == null) return specific
        if (specific == null) return global
        return global.mergeWith(specific)
    }

    /** [style] as a [SurfaceFraming], clamping every value to its contract range and filling defaults. */
    fun framingOf(style: SurfaceStyle?): SurfaceFraming {
        if (style == null) return SurfaceFraming()
        return SurfaceFraming(
            wallpaper = style.wallpaper,
            fade = style.fade?.coerceIn(0f, 1f),
            zoom = (style.zoom ?: 1f).coerceIn(1f, 4f),
            offsetX = (style.offsetX ?: 0f).coerceIn(-1f, 1f),
            offsetY = (style.offsetY ?: 0f).coerceIn(-1f, 1f),
            vignette = (style.vignette ?: 0f).coerceIn(0f, 1f),
            customized = style.wallpaper != null || style.fade != null || style.zoom != null ||
                style.offsetX != null || style.offsetY != null || style.vignette != null
        )
    }

    /**
     * The fade to draw: the surface's own fade when set, else [wanted] (the theme's chosen fade, capped at
     * 0.95 as before), raised to [floor] (the readability contrast floor) and never above 1.
     */
    fun effectiveFade(styleFade: Float?, wanted: Float, floor: Float): Float {
        val chosen = styleFade?.coerceIn(0f, 1f) ?: wanted.coerceAtMost(0.95f)
        return min(1f, max(chosen, floor)).coerceIn(0f, 1f)
    }
}

/**
 * Draws [image] filling this scope with crop, zoom and offsets, then the fade and vignette.
 *
 * The picture covers the area (cropped to it); [SurfaceFraming.zoom] crops further in, [SurfaceFraming.offsetX] and
 * [SurfaceFraming.offsetY] move across all the available source (0 is centered, ±1 the edges),
 * [SurfaceFraming.fade] lays the theme background over it and [SurfaceFraming.vignette] darkens the edges.
 */
fun DrawScope.drawSurfacePicture(image: ImageBitmap, base: Color, fade: Float, framing: SurfaceFraming) {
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
        image,
        srcOffset = IntOffset(srcX.toInt(), srcY.toInt()),
        srcSize = IntSize(srcW.toInt().coerceAtLeast(1), srcH.toInt().coerceAtLeast(1)),
        dstSize = IntSize(size.width.toInt().coerceAtLeast(1), size.height.toInt().coerceAtLeast(1)),
        filterQuality = FilterQuality.High
    )
    if (fade > 0f) drawRect(base.copy(alpha = fade.coerceIn(0f, 1f)))
    drawSurfaceVignette(base, framing.vignette)
}

/**
 * Draws the drawn [art] zoomed and panned around the center, then the fade and vignette. Zoom 1 and offset 0
 * leave the art exactly where it was.
 */
fun DrawScope.drawSurfaceArt(art: DrawScope.() -> Unit, base: Color, fade: Float, framing: SurfaceFraming) {
    val zoom = framing.zoom.coerceIn(1f, 4f)
    val panX = size.width * (zoom - 1f) / 2f
    val panY = size.height * (zoom - 1f) / 2f
    val dx = -framing.offsetX.coerceIn(-1f, 1f) * panX
    val dy = -framing.offsetY.coerceIn(-1f, 1f) * panY
    if (zoom == 1f && dx == 0f && dy == 0f) {
        art()
    } else {
        clipRect(0f, 0f, size.width, size.height) {
            translate(left = dx, top = dy) {
                scale(zoom, zoom, pivot = Offset(size.width / 2f, size.height / 2f)) {
                    art()
                }
            }
        }
    }
    if (fade > 0f) drawRect(base.copy(alpha = fade.coerceIn(0f, 1f)))
    drawSurfaceVignette(base, framing.vignette)
}

/** Draws the picture when there is one, else the drawn art, then the framing's fade and vignette. */
fun DrawScope.drawSurface(
    image: ImageBitmap?,
    art: (DrawScope.() -> Unit)?,
    base: Color,
    fade: Float,
    framing: SurfaceFraming
) {
    when {
        image != null -> drawSurfacePicture(image, base, fade, framing)
        art != null -> drawSurfaceArt(art, base, fade, framing)
    }
}

/** A soft edge vignette in the theme's [base] color at [strength] (0 draws nothing). */
fun DrawScope.drawSurfaceVignette(base: Color, strength: Float) {
    val s = strength.coerceIn(0f, 1f)
    if (s <= 0f || size.width <= 0f || size.height <= 0f) return
    val center = Offset(size.width / 2f, size.height / 2f)
    val radius = max(size.width, size.height) * 0.75f
    drawRect(
        Brush.radialGradient(
            colors = listOf(Color.Transparent, base.copy(alpha = s)),
            center = center,
            radius = radius
        )
    )
}

/**
 * Draws one finished wallpaper picture of [size] on the calling (background) thread: [base], then the picture
 * or art with [fade] and [framing]. Reused by the shared chat/sidebar/terminal renderer.
 */
fun renderSurfaceWallpaper(
    size: IntSize,
    density: Density,
    base: Color,
    image: ImageBitmap?,
    art: (DrawScope.() -> Unit)?,
    fade: Float,
    framing: SurfaceFraming
): ImageBitmap {
    val out = ImageBitmap(size.width, size.height)
    CanvasDrawScope().draw(
        density,
        LayoutDirection.Ltr,
        Canvas(out),
        Size(size.width.toFloat(), size.height.toFloat())
    ) {
        drawRect(base)
        drawSurface(image, art, base, fade, framing)
    }
    return out
}
