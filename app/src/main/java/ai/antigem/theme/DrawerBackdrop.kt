package ai.antigem.theme

import android.os.Build
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * Geometry, material and blur helpers owned by the chat drawer.
 *
 * The drawer sits against the physical start edge of the screen, so only its exposed end corners are rounded and
 * its appearance border is delegated to [appearanceBorder] with [AppearanceEdge.DRAWER]. When the drawer is
 * transparent and has no wallpaper of its own, a requested sidebar blur is applied to the chat content underneath
 * through the Android 12+ RenderEffect; older versions keep a readable scrim instead.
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

    /** The chat header rounds only its bottom corners; its top edge stays at the status bar. */
    fun headerShape(radius: Dp): RoundedCornerShape =
        RoundedCornerShape(bottomStart = radius, bottomEnd = radius)

    /** Resolves a [SurfaceStyle] into the material fields used by [wallpaperBackdropMaterial]. */
    fun materialOf(style: SurfaceStyle?): SurfaceMaterialSpec = SurfaceMaterialSpec(
        opacity = style?.opacity?.coerceIn(0f, 1f),
        blurDp = SurfaceMaterial.resolveBlurDp(style?.blurDp, style?.blurEnabled),
        borderDp = style?.borderDp?.coerceIn(0f, 4f)?.let { it.dp },
        cornerDp = style?.cornerDp?.coerceIn(0f, 48f)?.let { it.dp }
    )

    /**
     * True when the style explicitly configures a border (including explicit none or width 0), so the chat
     * header's scrolled-under divider must not double it.
     */
    fun hasExplicitBorder(style: SurfaceStyle?): Boolean =
        style != null && (
            style.borderMode != null ||
                style.borderDp != null ||
                style.borderColor != null ||
                style.borderEndColor != null ||
                style.borderOpacity != null
            )

    /**
     * The tint fill requested by [SurfaceStyle.tintColor] (#RRGGBB) and [SurfaceStyle.tintOpacity], or null when
     * there is no valid visible tint. Null opacity defaults to fully opaque; explicit 0 hides the tint.
     */
    fun tintColorOf(style: SurfaceStyle?): Color? {
        val raw = style?.tintColor ?: return null
        val color = parseTintHex(raw) ?: return null
        val opacity = (style.tintOpacity ?: 1f).coerceIn(0f, 1f)
        if (opacity <= 0f) return null
        return color.copy(alpha = opacity)
    }

    /** Hardware RenderEffect blur is available on Android 12 (API 31) and newer. */
    fun supportsContentBlur(sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        sdkInt >= Build.VERSION_CODES.S

    /** Whether the material content blur may run: enabled by the user and supported by this Android version. */
    fun contentBlurAllowed(materialBlurDisabled: Boolean, sdkInt: Int = Build.VERSION.SDK_INT): Boolean =
        !materialBlurDisabled && supportsContentBlur(sdkInt)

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

    internal fun sheetOpacity(wallpaper: Boolean, material: SurfaceMaterialSpec, blurAllowed: Boolean): Float? =
        when {
            usesContentBlur(wallpaper, material) -> sheetFillAlpha(wallpaper, material, blurAllowed)
            // With wallpaper blur bypassed, match the opaque surface fallback and honor explicit opacity.
            wallpaper && !blurAllowed && (material.blurDp ?: 0.dp) > 0.dp ->
                material.opacity ?: MATERIAL_BLUR_FALLBACK_TINT
            else -> material.opacity
        }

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

/** Parses a #RRGGBB tint color, or returns null for anything else. */
internal fun parseTintHex(value: String?): Color? {
    val text = value?.trim().orEmpty()
    if (!Regex("^#[0-9A-Fa-f]{6}$").matches(text)) return null
    val rgb = text.substring(1).toLong(16)
    return Color((0xFF000000L or rgb).toInt())
}

/** Paints a translucent tint behind a composable's content, clipped to [shape]. */
internal fun Modifier.appearanceTintBehind(color: Color?, shape: Shape): Modifier {
    if (color == null) return this
    return this.drawWithCache {
        val path = Path().apply { addOutline(shape.createOutline(size, layoutDirection, this@drawWithCache)) }
        onDrawBehind { drawPath(path, color) }
    }
}

/** A supplied focus radius (including zero) takes precedence over the legacy glass fallback. */
@androidx.compose.runtime.Composable
internal fun Modifier.drawerContentBackdrop(
    material: SurfaceMaterialSpec,
    hasSidebarWallpaper: Boolean,
    drawerVisible: androidx.compose.runtime.State<Boolean>,
    materialBlurDisabled: Boolean = false,
    sdkInt: Int = Build.VERSION.SDK_INT,
    focusDp: Int? = null,
    coreOpen: Boolean = false,
    instant: Boolean = false,
    exitMs: Int = ai.antigem.ui.drawer.DEFAULT_FOCUS_EXIT_MS
): Modifier {
    if (focusDp != null) {
        if (focusDp <= 0 || !DrawerBackdrop.contentBlurAllowed(materialBlurDisabled, sdkInt)) return this
        val radius = with(androidx.compose.ui.platform.LocalDensity.current) { focusDp.dp.toPx() }
        val active = coreOpen || drawerVisible.value
        if (instant) return graphicsLayer {
            renderEffect = if (active) BlurEffect(radius, radius, TileMode.Clamp) else null
            clip = active
        }
        val amount = androidx.compose.animation.core.animateFloatAsState(
            if (active) radius else 0f,
            animationSpec = if (active) androidx.compose.animation.core.tween(220)
                else if (exitMs <= 0) androidx.compose.animation.core.snap()
                else androidx.compose.animation.core.tween(exitMs),
            label = "Drawer focus"
        )
        return graphicsLayer {
            val px = if (!active && exitMs <= 0) 0f else amount.value
            val blurred = px >= .5f
            renderEffect = if (blurred) BlurEffect(px, px, TileMode.Clamp) else null
            clip = blurred
        }
    }
    if (!DrawerBackdrop.usesContentBlur(hasSidebarWallpaper, material) ||
        !DrawerBackdrop.contentBlurAllowed(materialBlurDisabled, sdkInt)) {
        return this
    }
    val radius = with(androidx.compose.ui.platform.LocalDensity.current) { DrawerBackdrop.contentBlurDp(material).toPx() }
    val effect = androidx.compose.runtime.remember(radius) { BlurEffect(radius, radius, TileMode.Clamp) }
    return this.graphicsLayer {
        val visible = drawerVisible.value
        renderEffect = if (visible) effect else null
        clip = visible
    }
}
