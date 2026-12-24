package ai.antigem.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.min

/**
 * Geometry, material and blur helpers owned by the chat drawer.
 *
 * The drawer sits against the physical start edge of the screen, so only its exposed end corners are rounded and
 * only its exposed end edge gets a border. When the drawer is transparent and has no wallpaper of its own, a
 * requested sidebar blur is applied to the chat content underneath through the Android 12+ RenderEffect; older
 * versions keep a readable scrim instead.
 */
object DrawerBackdrop {
    val DEFAULT_CORNER_RADIUS: Dp = 16.dp

    /** Fill alpha over a blurred chat when the material leaves opacity unset. */
    const val CONTENT_BLUR_TINT = 0.80f
    /** Readable scrim when blur is requested but RenderEffect is unavailable. */
    const val FALLBACK_SCRIM_ALPHA = 0.88f
    const val MAX_BLUR_DP = 32f

    /** Shared alpha of active filter/selection tint surfaces. */
    const val ACTIVE_TINT_ALPHA = 0.14f
    /** Shared alpha of neutral footer icons and dividers. */
    const val FOOTER_TINT_ALPHA = 0.72f

    fun cornerRadius(material: SurfaceMaterialSpec): Dp =
        (material.cornerDp ?: DEFAULT_CORNER_RADIUS).coerceIn(0.dp, 48.dp)

    /** Only the exposed end corners are rounded; RoundedCornerShape mirrors start/end for RTL. */
    fun sheetShape(radius: Dp): RoundedCornerShape =
        RoundedCornerShape(topEnd = radius, bottomEnd = radius)

    /** Hardware RenderEffect blur is available on Android 12 (API 31) and newer. */
    fun supportsContentBlur(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.S

    /**
     * Content blur is only useful when the drawer has no wallpaper of its own to blur (never double-blur a
     * wallpaper) and its material is not fully opaque.
     */
    fun usesContentBlur(hasSidebarWallpaper: Boolean, material: SurfaceMaterialSpec): Boolean =
        !hasSidebarWallpaper &&
            (material.blurDp ?: 0.dp) > 0.dp &&
            (material.opacity == null || material.opacity < 1f)

    fun contentBlurDp(material: SurfaceMaterialSpec): Dp =
        (material.blurDp ?: 0.dp).coerceIn(0.dp, MAX_BLUR_DP.dp)

    /**
     * Opacity of the drawer's own fill over the chat. Transparent/translucent drawers without wallpaper get the
     * frosted tint when blur is available and a readable scrim when it is not.
     */
    fun sheetFillAlpha(
        hasSidebarWallpaper: Boolean,
        material: SurfaceMaterialSpec,
        supportsBlur: Boolean = supportsContentBlur()
    ): Float {
        val explicit = material.opacity?.coerceIn(0f, 1f)
        if (hasSidebarWallpaper || !usesContentBlur(hasSidebarWallpaper, material)) return explicit ?: 1f
        return if (supportsBlur) explicit ?: CONTENT_BLUR_TINT
        else maxOf(explicit ?: 0f, FALLBACK_SCRIM_ALPHA)
    }

}


/** Blurs the composable content under the open drawer, never the drawer itself. */
internal fun Modifier.drawerContentBackdrop(
    material: SurfaceMaterialSpec,
    hasSidebarWallpaper: Boolean,
    drawerVisible: Boolean,
    sdkInt: Int = Build.VERSION.SDK_INT
): Modifier {
    if (!drawerVisible || !DrawerBackdrop.usesContentBlur(hasSidebarWallpaper, material) || !DrawerBackdrop.supportsContentBlur(sdkInt)) {
        return this
    }
    val radius = DrawerBackdrop.contentBlurDp(material)
    return this.graphicsLayer {
        renderEffect = BlurEffect(radius.toPx(), radius.toPx(), TileMode.Clamp)
        clip = true
    }
}

/** Draws the material border only along the drawer's exposed end edge, avoiding physical screen corners. */
internal fun Modifier.drawerExposedBorder(
    radius: Dp,
    width: Dp,
    color: Color,
    layoutDirection: LayoutDirection
): Modifier {
    if (width <= 0.dp) return this
    return this.drawWithCache {
        val path = exposedBorderPath(size, radius.toPx(), layoutDirection)
        val stroke = width.toPx()
        onDrawWithContent {
            drawContent()
            drawPath(path, color, style = Stroke(width = stroke))
        }
    }
}

/** Path of the drawer's exposed end edge (right in LTR, left in RTL), following the end corner radii. */
internal fun exposedBorderPath(size: Size, radius: Float, layoutDirection: LayoutDirection): Path {
    val r = radius.coerceIn(0f, min(size.width, size.height) / 2f)
    return Path().apply {
        if (layoutDirection == LayoutDirection.Rtl) {
            moveTo(r, 0f)
            if (r > 0f) arcTo(Rect(0f, 0f, r * 2f, r * 2f), -90f, -90f, false)
            lineTo(0f, size.height - r)
            if (r > 0f) arcTo(Rect(0f, size.height - r * 2f, r * 2f, size.height), 180f, -90f, false)
        } else {
            moveTo(size.width - r, 0f)
            if (r > 0f) arcTo(Rect(size.width - r * 2f, 0f, size.width, r * 2f), -90f, 90f, false)
            lineTo(size.width, size.height - r)
            if (r > 0f) arcTo(Rect(size.width - r * 2f, size.height - r * 2f, size.width, size.height), 0f, 90f, false)
        }
    }
}
