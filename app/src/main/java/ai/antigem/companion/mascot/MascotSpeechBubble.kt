package ai.antigem.companion.mascot

import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.roundToInt

/** Where the speech bubble sits relative to the mascot and where its pointer touches the bubble. */
data class MascotSpeechBubblePlacement(
    val offset: IntOffset,
    val placedAbove: Boolean,
    val tailOffsetPx: Float,
)

/**
 * Pure placement math for the mascot's speech bubble.
 *
 * The bubble is centered above the sprite with [gapPx] between them and clamped horizontally to
 * the safe bounds. If it does not fit above, it flips below the sprite and is clamped vertically
 * to the safe bounds. [MascotSpeechBubblePlacement.tailOffsetPx] is the horizontal distance from
 * the bubble's left edge to the pointer, clamped to [tailMarginPx] so the pointer stays inside
 * the bubble while still aiming at the sprite's horizontal center.
 */
fun computeSpeechBubblePlacement(
    containerSize: IntSize,
    safeInsets: MascotInsets,
    spriteX: Float,
    spriteY: Float,
    spriteWidth: Float,
    spriteHeight: Float,
    bubbleWidth: Float,
    bubbleHeight: Float,
    gapPx: Float = 7f,
    tailMarginPx: Float = 16f,
): MascotSpeechBubblePlacement {
    val safe = MascotPosition.safeBounds(
        containerWidth = containerSize.width.toFloat().coerceAtLeast(0f),
        containerHeight = containerSize.height.toFloat().coerceAtLeast(0f),
        insets = safeInsets,
    )
    val width = bubbleWidth.coerceAtLeast(0f)
    val height = bubbleHeight.coerceAtLeast(0f)
    val spriteW = spriteWidth.coerceAtLeast(0f)
    val spriteH = spriteHeight.coerceAtLeast(0f)
    val gap = gapPx.coerceAtLeast(0f)

    val aboveTop = spriteY - gap - height
    val placedAbove = aboveTop >= safe.top
    val rawLeft = spriteX + spriteW / 2f - width / 2f
    val maxLeft = (safe.right - width).coerceAtLeast(safe.left)
    val left = rawLeft.coerceIn(safe.left, maxLeft)

    val rawTop = if (placedAbove) aboveTop else spriteY + spriteH + gap
    val maxTop = (safe.bottom - height).coerceAtLeast(safe.top)
    val top = rawTop.coerceIn(safe.top, maxTop)

    val margin = tailMarginPx.coerceIn(0f, width / 2f)
    val spriteCenterX = spriteX + spriteW / 2f
    val tailOffset = (spriteCenterX - left).coerceIn(margin, (width - margin).coerceAtLeast(margin))

    return MascotSpeechBubblePlacement(
        offset = IntOffset(left.roundToInt(), top.roundToInt()),
        placedAbove = placedAbove,
        tailOffsetPx = tailOffset,
    )
}

/**
 * A soft-glass speech bubble shown above (or below) Gemini Chan. Tapping opens the companion card
 * through [onTap]; [onDismiss] is exposed as an accessibility dismiss action. The entrance fades,
 * scales and slides in unless [reducedMotion] is true.
 */
@Composable
fun MascotSpeechBubble(
    text: String,
    placedAbove: Boolean,
    tailOffsetPx: Float,
    reducedMotion: Boolean,
    onTap: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    bubbleOpacity: Float = MascotPreferences.current().bubbleOpacity,
) {
    val windowColors = LocalWindowColors.current
    val bubbleColor = windowColors.card.copy(alpha = bubbleOpacity.coerceIn(0.5f, 1f))
    val borderColor = windowColors.border.copy(alpha = 0.6f)
    val textColor = MaterialTheme.colorScheme.onSurface
    val shape = RoundedCornerShape(18.dp)
    val slidePx = with(LocalDensity.current) { 4.dp.toPx() }
    val entrance = remember { Animatable(if (reducedMotion) 1f else 0f) }

    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            entrance.snapTo(1f)
        } else {
            entrance.animateTo(1f, animationSpec = tween(durationMillis = 180))
        }
    }

    Box(
        modifier = modifier
            .widthIn(max = 220.dp)
            .graphicsLayer {
                val progress = entrance.value
                alpha = progress
                val scale = 0.94f + 0.06f * progress
                scaleX = scale
                scaleY = scale
                translationY = (if (placedAbove) slidePx else -slidePx) * (1f - progress)
            },
    ) {
        Box(
            modifier = Modifier
                .shadow(elevation = 8.dp, shape = shape, clip = false)
                .clip(shape)
                .background(bubbleColor, shape)
                .border(1.dp, borderColor, shape)
                .semantics(mergeDescendants = true) {
                    contentDescription = text
                    customActions = listOf(
                        CustomAccessibilityAction(L.common.close) {
                            onDismiss()
                            true
                        },
                    )
                }
                .clickable(role = Role.Button, onClickLabel = L.common.open, onClick = onTap),
        ) {
            Text(
                text = text,
                color = textColor,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }

        Canvas(Modifier.matchParentSize()) {
            val halfTail = 7.dp.toPx()
            val tailHeight = 6.dp.toPx()
            val overlap = 0.5f
            val centerX = tailOffsetPx.coerceIn(halfTail, (size.width - halfTail).coerceAtLeast(halfTail))
            val baseY = if (placedAbove) size.height - overlap else overlap
            val tipY = if (placedAbove) size.height + tailHeight else -tailHeight
            val path = Path().apply {
                moveTo(centerX - halfTail, baseY)
                lineTo(centerX, tipY)
                lineTo(centerX + halfTail, baseY)
                close()
            }
            drawPath(path, bubbleColor)
            val stroke = 1.dp.toPx()
            drawLine(
                color = borderColor,
                start = Offset(centerX - halfTail, baseY),
                end = Offset(centerX, tipY),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
            drawLine(
                color = borderColor,
                start = Offset(centerX, tipY),
                end = Offset(centerX + halfTail, baseY),
                strokeWidth = stroke,
                cap = StrokeCap.Round,
            )
        }
    }
}
