package ai.antigem.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.*
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import ai.antigem.domain.chat.ChatMarkup
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWindowTheme
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.theme.componentMaterial
import ai.antigem.theme.componentOverride
import ai.antigem.ui.chat.LocalStudioReadOnly
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.i18n.L

@Composable
fun ThinkingAccordion(
    thoughtText: String,
    durationMs: Long?,
    isStreaming: Boolean,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val hasComponentStyle = LocalWindowTheme.current.appearance?.componentOverride("thinking") != null
    var isExpanded by remember { mutableStateOf(isStreaming) }
    var hasUserManuallyToggled by remember { mutableStateOf(false) }

    // Auto-expand while actively streaming thoughts if user hasn't manually toggled
    LaunchedEffect(isStreaming) {
        if (isStreaming && !hasUserManuallyToggled) {
            isExpanded = true
        }
    }

    val visibleThought = remember(thoughtText) { ChatMarkup.visibleReasoning(thoughtText) }
    val motionAllowed = !panelOptions().eco && !rememberReducedMotion() && !LocalWorkspacePaused.current && !LocalStudioReadOnly.current
    val rotation by animateFloatAsState(
        targetValue = if (isExpanded) 90f else 0f,
        animationSpec = tween(durationMillis = if (motionAllowed) 180 else 0),
        label = "thought_chevron_rotation"
    )
    val pulseTransition = if (isStreaming && motionAllowed) {
        rememberInfiniteTransition(label = "thinking_badge_pulse")
    } else null
    val badgeScale = pulseTransition?.animateFloat(
        initialValue = 0.94f,
        targetValue = 1.07f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "thinking_badge_scale"
    )?.value ?: 1f
    val badgeBgAlpha = pulseTransition?.animateFloat(
        initialValue = 0.11f,
        targetValue = 0.24f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "thinking_badge_bg_alpha"
    )?.value ?: if (isStreaming) 0.18f else 0.13f
    val badgeIconAlpha = pulseTransition?.animateFloat(
        initialValue = 0.78f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "thinking_badge_icon_alpha"
    )?.value ?: if (isStreaming) 0.95f else 0.85f

    val previewText = if (isExpanded || isStreaming) "" else remember(visibleThought) {
        val first = visibleThought.lineSequence().firstOrNull { it.isNotBlank() }.orEmpty()
        ThoughtFormatter().format(first).text.trim().removePrefix("* ").removePrefix("- ")
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp)
            .then(
                if (hasComponentStyle) Modifier.componentMaterial("thinking", RoundedCornerShape(6.dp))
                else Modifier
            )
    ) {
        // Clean borderless inline header row
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                // TalkBack: "Expanded" / "Collapsed", and "double-tap to expand / collapse"
                .semantics { stateDescription = if (isExpanded) L.components.a11y.expanded else L.components.a11y.collapsed }
                .clickable(onClickLabel = if (isExpanded) L.common.collapse else L.common.expand) {
                    hasUserManuallyToggled = true
                    isExpanded = !isExpanded
                }
                .padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(20.dp)
                    .graphicsLayer {
                        scaleX = badgeScale
                        scaleY = badgeScale
                    }
                    .clip(RoundedCornerShape(6.dp))
                    .background(windowColors.primary.copy(alpha = badgeBgAlpha)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    // the title next to it says it
                    contentDescription = null,
                    tint = windowColors.primary.copy(alpha = badgeIconAlpha),
                    modifier = Modifier.size(13.5.dp)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            if (isStreaming) {
                Text(
                    text = L.components.thinkingAccordion.thinking,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = windowColors.primary,
                    modifier = Modifier.weight(1f)
                )
            } else if (!isExpanded && previewText.isNotBlank()) {
                Text(
                    text = previewText,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.62f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (durationMs != null && durationMs > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = formatDuration(durationMs),
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                    )
                }
            } else {
                val title = if (durationMs != null && durationMs > 0) L.components.thinkingAccordion.thoughtForFormatduration(formatDuration(durationMs)) else L.components.thinkingAccordion.thinkingProcess
                Text(
                    text = title,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(modifier = Modifier.width(6.dp))

            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                // the row says Expanded / Collapsed
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .size(16.dp)
                    .rotate(rotation)
            )
        }

        // Clean borderless expandable content with subtle left accent line
        AnimatedVisibility(
            visible = isExpanded,
            enter = expandVertically(),
            exit = shrinkVertically()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, top = 4.dp, bottom = 4.dp)
            ) {
                // Subtle vertical left bar
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .fillMaxHeight()
                        .clip(RoundedCornerShape(1.dp))
                        .background(windowColors.primary.copy(alpha = 0.35f))
                )

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.fillMaxWidth()) {
                    val formatter = remember { ThoughtFormatter() }
                    val formatted = remember(visibleThought) { formatter.format(visibleThought) }
                    val visible = rememberStreamingThought(formatted.text, isStreaming && isExpanded)
                    Text(
                        text = remember(formatted, visible.length) {
                            formatted.subSequence(0, visible.length)
                        },
                        fontFamily = FontFamily.SansSerif,
                        fontSize = 12.sp,
                        lineHeight = 17.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.72f),
                        modifier = Modifier.fillMaxWidth()
                    )

                    // the time is in the header already ("Thought for 3.8s"): not repeated under the thought
                }
            }
        }
    }
}
