package ai.antigem.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
}

/** The current theme's chat bubble material and density (remembered per theme). */
@Composable
fun rememberChatBubbleMaterial(): ChatBubbleMaterial {
    val theme = ThemeManager.current
    return remember(theme) { SurfaceMaterial.chatOf(theme) }
}

/**
 * Paints a chat bubble's background only (clip, fill, optional border) using [material]. Default values produce the
 * original `clip(RoundedCornerShape(16,16,16,4))` + opaque `surfaceVariant` background with no border.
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
    return filled.border(borderWidth, borderColor, shape)
}
