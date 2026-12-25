package ai.antigem.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Chooses the wallpaper surface a component material key belongs to. */
internal fun resolveComponentSurface(key: String): SurfaceKind = when {
    key.startsWith("sidebar", ignoreCase = true) -> SurfaceKind.SIDEBAR
    key.startsWith("terminal", ignoreCase = true) -> SurfaceKind.TERMINAL
    else -> SurfaceKind.CHAT
}

/** Uses the component's resolved `cornerDp` when set, otherwise [fallback] (the caller's shape). */
internal fun resolveComponentShape(cornerDp: Float?, fallback: Shape): Shape {
    val corner = cornerDp
        ?.takeIf { it.isFinite() }
        ?.coerceIn(SurfaceStyle.CORNER_DP_MIN, SurfaceStyle.CORNER_DP_MAX)
        ?: return fallback
    return RoundedCornerShape(corner.dp)
}

/**
 * A component material is active when it has a raw component override or when the merged style
 * carries a valid chat/component tint, so a chat-surface tint still applies without a raw
 * component override.
 */
internal fun shouldApplyComponentMaterial(
    hasRawOverride: Boolean,
    tintColor: String?
): Boolean = hasRawOverride || parseAppearanceBorderColor(tintColor) != null

/**
 * The component fill: a valid `#RRGGBB` `tintColor` at `tintOpacity` (default 1) composited over
 * [fallbackFill], or [fallbackFill] when no valid tint is set. Keeping the fallback under the tint
 * preserves an existing bubble style while still allowing it to be tinted; with a transparent
 * fallback the resulting alpha is the tint's alpha.
 */
internal fun resolveComponentFill(
    tintColor: String?,
    tintOpacity: Float?,
    fallbackFill: Color
): Color {
    val tint = parseAppearanceBorderColor(tintColor) ?: return fallbackFill
    val opacity = tintOpacity
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
        ?: 1f
    if (opacity <= 0f) return fallbackFill
    return tint.copy(alpha = tint.alpha * opacity).compositeOver(fallbackFill)
}

/** Reads the component's tint fields directly from [style]. */
internal fun resolveComponentFill(style: SurfaceStyle, fallbackFill: Color): Color =
    resolveComponentFill(style.tintColor, style.tintOpacity, fallbackFill)

/**
 * Applies a component-scoped material for [key] (for example `"composer"` or `"bubbles"`),
 * resolved from `LocalWindowTheme.current.appearance`.
 *
 * It is a no-op when the raw `ThemeAppearance.componentOverride(key)` is null and the merged
 * `ThemeAppearance.componentStyle(key)` has no valid tint, so untouched components keep their
 * original rendering. Chat-surface tint still applies to components without a raw override. When
 * active, it uses the merged style (override merged over the chat surface):
 *
 * - [shape] is the fallback shape; the merged style's `cornerDp`, when set, replaces it. The
 *   resolved shape clips the material, the background, and the border.
 * - The material is painted by [wallpaperBackdropMaterial] on the surface selected from [key]
 *   (`sidebar*` -> [SurfaceKind.SIDEBAR], `terminal*` -> [SurfaceKind.TERMINAL], otherwise
 *   [SurfaceKind.CHAT]), using the resolved `opacity`, `blurDp`, and tint color/opacity over
 *   [fallbackFill]. The blur only affects the background wallpaper layer; foreground content
 *   stays sharp.
 * - The border is painted by [appearanceBorder] with [AppearanceEdge.COMPONENT] and the merged
 *   style's border fields. [fallbackWidth] defaults to `0.dp`, so a tint-only override does not
 *   add a border; callers pass the component's original width when a default border should stay.
 *   `borderMode = "none"` and an explicit `borderDp = 0` still disable it.
 */
@Composable
fun Modifier.componentMaterial(
    key: String,
    shape: Shape,
    fallbackFill: Color = Color.Transparent,
    fallbackWidth: Dp = 0.dp
): Modifier {
    val appearance = LocalWindowTheme.current.appearance ?: return this
    val rawOverride = appearance.componentOverride(key)
    val style = appearance.componentStyle(key)
    if (!shouldApplyComponentMaterial(rawOverride != null, style.tintColor)) return this
    val resolvedShape = resolveComponentShape(style.cornerDp, shape)
    val fill = resolveComponentFill(style, fallbackFill)
    val opacity = style.opacity
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0f, 1f)
    val blurDp = style.blurDp
        ?.takeIf { it.isFinite() }
        ?.coerceIn(0f, 32f)
        ?.dp
    val fallbackBorder = LocalWindowColors.current.border.let {
        it.copy(alpha = it.alpha * 0.7f)
    }
    return this
        .clip(resolvedShape)
        .wallpaperBackdropMaterial(
            surface = resolveComponentSurface(key),
            shape = resolvedShape,
            fill = fill,
            opacity = opacity,
            borderWidth = 0.dp,
            borderColor = Color.Transparent,
            blurDp = blurDp
        )
        .appearanceBorder(
            style = style,
            edge = AppearanceEdge.COMPONENT,
            shape = resolvedShape,
            fallbackColor = fallbackBorder,
            fallbackWidth = fallbackWidth
        )
}
