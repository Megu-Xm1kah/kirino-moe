package ai.antigem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Chat bubble fill styles from [ThemeAppearance.bubbleStyle]. */
enum class BubbleStyle { SOLID, GLASS, OUTLINED, GRADIENT }

/**
 * Chat bubble spacing from [ThemeAppearance.density]. [NORMAL] is the original spacing of every bubble.
 */
enum class ChatDensity(
    val userTop: Dp,
    val userBottom: Dp,
    val assistantTop: Dp,
    val assistantBottom: Dp,
    val contentHorizontal: Dp,
    val contentVertical: Dp
) {
    COMPACT(14.dp, 4.dp, 2.dp, 6.dp, 12.dp, 8.dp),
    NORMAL(20.dp, 6.dp, 4.dp, 10.dp, 14.dp, 10.dp),
    COZY(26.dp, 8.dp, 6.dp, 14.dp, 16.dp, 12.dp)
}

/** The resolved material and spacing for one chat bubble. Every default matches the app's original look. */
data class ChatBubbleMaterial(
    val style: BubbleStyle = BubbleStyle.SOLID,
    val opacity: Float = 1f,
    val borderDp: Dp? = null,
    val cornerDp: Dp? = null,
    val density: ChatDensity = ChatDensity.NORMAL
)

/**
 * The material part of a surface's [SurfaceStyle] (chat, sidebar or terminal): its opacity, border width and corner
 * radius. Every value is null when the theme leaves it unset, which keeps that surface's existing look.
 */
data class SurfaceMaterialSpec(
    val opacity: Float? = null,
    val blurDp: Dp? = null,
    val borderDp: Dp? = null,
    val cornerDp: Dp? = null
) {
    /** True when at least one material field is set. */
    val customized: Boolean get() = opacity != null || blurDp != null || borderDp != null || cornerDp != null
}

/**
 * Resolves and paints chat bubble backgrounds from the active theme's appearance.
 *
 * Only the background layer (fill, border, corner shape) is changed: text, selection, icons and touch targets are
 * left alone, and a null appearance keeps the original opaque `surfaceVariant` bubble and asymmetric 16/16/16/4 dp
 * corners. Glass is a translucent fill fallback for now; it never blurs the bubble's content.
 */
object SurfaceMaterial {
    const val SURFACE_SOLID = "solid"
    const val SURFACE_GLASS = "glass"
    const val SURFACE_OUTLINED = "outlined"
    const val SURFACE_GRADIENT = "gradient"

    /** Resolves [theme]'s bubble style, material values (from its chat surface) and spacing density. */
    fun chatOf(theme: AppTheme): ChatBubbleMaterial {
        val appearance = theme.appearance
        val chat = appearance?.chat
        val style = when (appearance?.bubbleStyle?.trim()?.lowercase()) {
            SURFACE_GLASS -> BubbleStyle.GLASS
            SURFACE_OUTLINED -> BubbleStyle.OUTLINED
            SURFACE_GRADIENT -> BubbleStyle.GRADIENT
            else -> BubbleStyle.SOLID
        }
        val density = when (appearance?.density?.trim()?.lowercase()) {
            "compact" -> ChatDensity.COMPACT
            "cozy" -> ChatDensity.COZY
            else -> ChatDensity.NORMAL
        }
        return ChatBubbleMaterial(
            style = style,
            opacity = (chat?.opacity ?: 1f).coerceIn(0f, 1f),
            borderDp = chat?.borderDp?.coerceIn(0f, 4f)?.let { it.dp },
            cornerDp = chat?.cornerDp?.coerceIn(0f, 48f)?.let { it.dp },
            density = density
        )
    }

    /** The bubble shape: the original asymmetric shape when [ChatBubbleMaterial.cornerDp] is null, else that radius. */
    fun bubbleShape(material: ChatBubbleMaterial): RoundedCornerShape {
        val corner = material.cornerDp
            ?: return RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp, bottomStart = 16.dp, bottomEnd = 4.dp)
        return RoundedCornerShape(corner)
    }

    /** Border width: the explicit [ChatBubbleMaterial.borderDp], else 1 dp for outlined and 0 dp otherwise. */
    fun borderWidth(material: ChatBubbleMaterial): Dp =
        material.borderDp ?: if (material.style == BubbleStyle.OUTLINED) 1.dp else 0.dp

    /** Default backdrop blur used when [SurfaceStyle.blurEnabled] is explicitly true and [SurfaceStyle.blurDp] is unset. */
    const val DEFAULT_BLUR_DP = 12f

    /**
     * Resolves a style's effective backdrop blur: an explicit [blurEnabled] false disables it (0 dp), true without a
     * [blurDp] uses [DEFAULT_BLUR_DP], and null keeps the old unset/theme-default behavior.
     */
    internal fun resolveBlurDp(blurDp: Float?, blurEnabled: Boolean?): Dp? = when {
        blurEnabled == false -> 0.dp
        blurDp != null && blurDp.isFinite() -> blurDp.coerceIn(SurfaceStyle.BLUR_DP_MIN, SurfaceStyle.BLUR_DP_MAX).dp
        blurEnabled == true -> DEFAULT_BLUR_DP.dp
        else -> null
    }

    /** The material of [surface] on [theme], or an all-null spec when it is unset. */
    fun materialOf(theme: AppTheme, surface: SurfaceKind): SurfaceMaterialSpec {
        val style = SurfaceWallpaper.styleOf(theme, surface) ?: return SurfaceMaterialSpec()
        return SurfaceMaterialSpec(
            opacity = style.opacity?.coerceIn(0f, 1f),
            blurDp = resolveBlurDp(style.blurDp, style.blurEnabled),
            borderDp = style.borderDp?.coerceIn(0f, 4f)?.let { it.dp },
            cornerDp = style.cornerDp?.coerceIn(0f, 48f)?.let { it.dp }
        )
    }

    /** [color] with the material's [opacity] applied to its alpha (null keeps [color] unchanged). */
    fun withOpacity(color: Color, opacity: Float?): Color =
        if (opacity == null) color else color.copy(alpha = color.alpha * opacity.coerceIn(0f, 1f))
}

/** The current window theme's chat bubble material and density (remembered per theme). */
@Composable
fun rememberChatBubbleMaterial(): ChatBubbleMaterial {
    val theme = LocalWindowTheme.current
    return remember(theme) { SurfaceMaterial.chatOf(theme) }
}

/** The current window theme's material for [surface] (remembered per theme and surface). */
@Composable
fun rememberSurfaceMaterial(surface: SurfaceKind): SurfaceMaterialSpec {
    val theme = LocalWindowTheme.current
    return remember(theme, surface) { SurfaceMaterial.materialOf(theme, surface) }
}

/**
 * Draws a material background and optional border for [shape]. Used by surfaces (chat top bar, etc.) that paint
 * their own material layer so foreground content stays fully opaque and untouched.
 */
fun DrawScope.drawSurfaceMaterial(
    shape: Shape,
    fill: Color,
    borderWidth: Dp,
    borderColor: Color
) {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    if (fill.alpha > 0f) drawPath(path, fill)
    if (borderWidth > 0.dp) drawPath(path, borderColor, style = Stroke(width = borderWidth.toPx()))
}

/**
 * A bubble's fill before material opacity, used as the fallback fill of the component material path.
 * It mirrors the solid/glass/outlined/gradient family without depending on a particular bubble style.
 */
internal fun chatBubbleFallbackFill(
    material: ChatBubbleMaterial,
    base: Color,
    primaryContainer: Color
): Color = when (material.style) {
    BubbleStyle.SOLID -> base
    BubbleStyle.GLASS -> base.copy(alpha = base.alpha * 0.55f)
    BubbleStyle.OUTLINED -> base.copy(alpha = base.alpha * 0.25f)
    BubbleStyle.GRADIENT -> primaryContainer
}

/**
 * Paints a chat bubble's background only (clip, fill, optional border) using [material]. Default values produce the
 * original `clip(RoundedCornerShape(16,16,16,4))` + opaque `surfaceVariant` background with no border.
 *
 * Kept as the preview/fallback API. Its border uses the shared inset [appearanceBorder]
 * instead of a legacy stroke, including the 1 dp fallback for [BubbleStyle.OUTLINED].
 */
@Composable
fun Modifier.chatBubbleBackground(material: ChatBubbleMaterial): Modifier {
    val shape = SurfaceMaterial.bubbleShape(material)
    val base = MaterialTheme.colorScheme.surfaceVariant
    val opacity = material.opacity.coerceIn(0f, 1f)
    val filled = when (material.style) {
        BubbleStyle.SOLID -> clip(shape).background(base.copy(alpha = base.alpha * opacity), shape)
        // translucent fallback only: content is never blurred
        BubbleStyle.GLASS -> clip(shape).background(base.copy(alpha = 0.55f * opacity), shape)
        BubbleStyle.OUTLINED -> clip(shape).background(base.copy(alpha = 0.25f * opacity), shape)
        BubbleStyle.GRADIENT -> clip(shape).background(
            Brush.linearGradient(
                listOf(
                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = opacity),
                    base.copy(alpha = opacity)
                )
            ),
            shape
        )
    }
    val borderWidth = SurfaceMaterial.borderWidth(material)
    if (borderWidth <= 0.dp) return filled
    val borderColor = when (material.style) {
        BubbleStyle.OUTLINED -> MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
        BubbleStyle.GLASS -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.22f)
    }
    return filled.appearanceBorder(
        style = SurfaceStyle(
            borderDp = borderWidth.value,
            borderMode = "outline"
        ),
        edge = AppearanceEdge.COMPONENT,
        shape = shape,
        fallbackColor = borderColor
    )
}
