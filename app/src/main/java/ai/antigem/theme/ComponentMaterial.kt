package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * The component fill: an explicit `#RRGGBB` `tintColor` scaled by `tintOpacity` (default 1), or
 * [fallbackFill] when no valid tint is set.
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
    return tint.copy(alpha = tint.alpha * opacity)
}

/** Reads the component's tint fields directly from [style]. */
internal fun resolveComponentFill(style: SurfaceStyle, fallbackFill: Color): Color =
    resolveComponentFill(style.tintColor, style.tintOpacity, fallbackFill)

/**
 * Applies a component-scoped material override for [key] (for example `"composer"` or
 * `"bubbles"`), resolved from `LocalWindowTheme.current.appearance`.
 *
 * This is a strict no-op (returns the receiver unchanged) when
 * `ThemeAppearance.componentOverride(key)` is null, so components without a raw override keep
 * their original rendering. When an override exists, it uses the merged
 * `ThemeAppearance.componentStyle(key)` style (override merged over the chat surface):
 *
 * - [shape] must be the component's resolved shape (including any `cornerDp` override); the same
 *   shape clips the material, the background, and the border.
 * - The material is painted by [wallpaperBackdropMaterial] on [SurfaceKind.CHAT], using the
 *   resolved `opacity` and `blurDp`, plus `tintColor`/`tintOpacity` (falling back to
 *   [fallbackFill]). The blur only affects the background wallpaper layer; foreground content
 *   stays sharp and untouched.
 * - The border is painted by [appearanceBorder] with [AppearanceEdge.COMPONENT] and the merged
 *   style's border fields. `borderMode = "none"` and an explicit `borderDp = 0` disable it; a
 *   missing width uses the 1 dp component fallback, and the merged style's colors/opacity apply.
 *   Legacy strokes must not be added separately.
 */
@Composable
fun Modifier.componentMaterial(
    key: String,
    shape: Shape,
    fallbackFill: Color = Color.Transparent
): Modifier {
    val appearance = LocalWindowTheme.current.appearance
    if (appearance == null || appearance.componentOverride(key) == null) return this
    val style = appearance.componentStyle(key)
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
        .clip(shape)
        .wallpaperBackdropMaterial(
            surface = SurfaceKind.CHAT,
            shape = shape,
            fill = fill,
            opacity = opacity,
            borderWidth = 0.dp,
            borderColor = Color.Transparent,
            blurDp = blurDp
        )
        .appearanceBorder(
            style = style,
            edge = AppearanceEdge.COMPONENT,
            shape = shape,
            fallbackColor = fallbackBorder,
            fallbackWidth = 1.dp
        )
}
