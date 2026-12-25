package ai.antigem.ui.attention

import ai.antigem.data.attention.AgentNotifier
import ai.antigem.data.attention.AttentionHub
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.NotificationsActive
import androidx.compose.material.icons.rounded.PriorityHigh
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.sign

/**
 * The in-app banner of [AgentNotifier]: another chat needs you (Approve / Deny or the question's options right here)
 * or has finished. Nothing is drawn while there is no banner. It stays until the user acts on it: swipe left, right or
 * up (or the close button) dismisses it, a tap on the card or Open opens the chat.
 */
@Composable
fun AttentionBanner() {
    val banner by AgentNotifier.banner.collectAsState()
    // the last banner stays drawn while it slides away (a plain holder: [banner] already recomposes this)
    val last = remember { arrayOfNulls<AgentNotifier.Banner>(1) }
    banner?.let { last[0] = it }
    Box(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(
            visible = banner != null,
            enter = slideInVertically(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            ) { -it } + fadeIn(tween(180)),
            exit = slideOutVertically(tween(180)) { -it } + fadeOut(tween(150))
        ) {
            // a new banner starts from rest (not where the last one was swiped to)
            last[0]?.let { b -> key(b.key) { BannerCard(b) } }
        }
    }
}

@Composable
private fun BannerCard(b: AgentNotifier.Banner) {
    val scope = rememberCoroutineScope()
    val open = {
        AgentNotifier.dismissBanner()
        // an attention_post without a chat has nothing to open
        if (b.chatId.isNotBlank()) AttentionHub.openInApp(b.chatId, b.agent)
    }
    fun act(action: String, answer: String? = null) {
        val item = b.item ?: return
        scope.launch {
            AttentionHub.answer(b.chatId, item.id, action, answer)
                .onFailure { AppToastHelper.showToast(L.attention.notifier.didNotWorkValue(it.message.orEmpty()), ChatToastType.ERROR) }
        }
    }
    val accent = when (b.kind) {
        AgentNotifier.BannerKind.NEEDS -> Color(0xFFF5A524)
        AgentNotifier.BannerKind.DONE -> Color(0xFF3CB371)
        AgentNotifier.BannerKind.FAILED -> MaterialTheme.colorScheme.error
    }
    val icon = when (b.kind) {
        AgentNotifier.BannerKind.NEEDS -> Icons.Rounded.NotificationsActive
        AgentNotifier.BannerKind.DONE -> Icons.Rounded.Check
        AgentNotifier.BannerKind.FAILED -> Icons.Rounded.PriorityHigh
    }

    // where the card was dragged to (it follows the finger and fades as it leaves)
    val windowColors = LocalWindowColors.current
    val dx = remember { Animatable(0f) }
    val dy = remember { Animatable(0f) }
    val density = LocalDensity.current
    val flingPx = with(density) { 700.dp.toPx() }
    val pullDownPx = with(density) { 14.dp.toPx() }
    val shape = RoundedCornerShape(18.dp)
    val item = b.item
    val hasInlineActions = b.canAnswer && item != null

    Surface(
        shape = shape,
        color = windowColors.surface.copy(alpha = 0.90f),
        border = BorderStroke(0.75.dp, accent.copy(alpha = 0.35f)),
        shadowElevation = 10.dp,
        modifier = Modifier
            .widthIn(max = 560.dp)
            .fillMaxWidth()
            // Swipe: left / right / up dismisses, a short one springs back. Once the finger moves past the touch slop
            // the drag takes the touch, so the card's tap and its buttons do not fire. Sits before graphicsLayer so the
            // finger is measured in unmoved coordinates.
            .pointerInput(b.key) {
                val tracker = VelocityTracker()
                var sideways = true
                fun settle(v: Velocity) {
                    val w = size.width.toFloat().coerceAtLeast(1f)
                    val h = size.height.toFloat().coerceAtLeast(1f)
                    val x = dx.value
                    val y = dy.value
                    val outX = sideways && (abs(x) > w * 0.35f || (abs(v.x) > flingPx && sign(v.x) == sign(x)))
                    val outY = !sideways && (-y > h * 0.4f || (v.y < -flingPx && y < 0f))
                    scope.launch {
                        when {
                            outX -> {
                                dx.animateTo(sign(x) * w * 1.1f, tween(170))
                                AgentNotifier.dismissBanner(b.key)
                            }
                            outY -> {
                                dy.animateTo(-h * 1.6f, tween(170))
                                AgentNotifier.dismissBanner(b.key)
                            }
                            else -> {
                                launch { dx.animateTo(0f, spring()) }
                                dy.animateTo(0f, spring())
                            }
                        }
                    }
                }
                var decided = false
                detectDragGestures(
                    onDragStart = {
                        tracker.resetTracking()
                        decided = false
                    },
                    onDrag = { change, amount ->
                        change.consume()
                        tracker.addPointerInputChange(change)
                        // the first move picks the direction; the card then only moves that way
                        if (!decided) {
                            sideways = abs(amount.x) >= abs(amount.y)
                            decided = true
                        }
                        scope.launch {
                            if (sideways) dx.snapTo(dx.value + amount.x)
                            else dy.snapTo((dy.value + amount.y).coerceAtMost(pullDownPx)) // barely moves down
                        }
                    },
                    onDragEnd = { settle(tracker.calculateVelocity()) },
                    onDragCancel = { settle(Velocity.Zero) }
                )
            }
            .graphicsLayer {
                translationX = dx.value
                translationY = dy.value
                val gone = if (size.width > 0f && size.height > 0f) {
                    maxOf(abs(dx.value) / size.width, -dy.value / size.height)
                } else 0f
                alpha = 1f - gone.coerceIn(0f, 1f)
            }
            .clip(shape)
            .clickable(onClick = open)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(28.dp)
                        .clip(CircleShape)
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(icon, contentDescription = null, tint = accent, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = b.title,
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (b.text.isNotBlank()) {
                        Text(
                            text = b.text,
                            fontSize = 11.5.sp,
                            color = windowColors.textSecondary,
                            maxLines = if (hasInlineActions) 2 else 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Surface(
                    onClick = open,
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
                ) {
                    Text(
                        text = L.attention.notifier.open,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 11.dp, vertical = 5.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = { AgentNotifier.dismissBanner() },
                    modifier = Modifier.size(28.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = L.attention.banner.dismiss,
                        tint = windowColors.textSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
            if (hasInlineActions && item != null) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val compactPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    if (AttentionHub.isYesNo(item)) {
                        TextButton(
                            onClick = { act("deny") },
                            contentPadding = compactPadding,
                            modifier = Modifier.heightIn(min = 32.dp)
                        ) {
                            Text(
                                text = if (item.kind == AttentionHub.PLAN) L.attention.agentNotifier.keepPlanning else L.attention.notifier.deny,
                                fontSize = 12.sp
                            )
                        }
                        FilledTonalButton(
                            onClick = { act("approve") },
                            contentPadding = compactPadding,
                            modifier = Modifier.heightIn(min = 32.dp)
                        ) {
                            Text(L.attention.notifier.approve, fontSize = 12.sp)
                        }
                    } else {
                        item.options.take(3).forEach { o ->
                            TextButton(
                                onClick = { act("answer", o) },
                                contentPadding = compactPadding,
                                modifier = Modifier.heightIn(min = 32.dp)
                            ) {
                                Text(o, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
            }
        }
    }
}
