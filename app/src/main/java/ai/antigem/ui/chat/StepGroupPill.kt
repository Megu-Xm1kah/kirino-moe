package ai.antigem.ui.chat

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.formatDuration
import ai.antigem.ui.components.isGrepNoMatch
import ai.antigem.ui.components.rememberReducedMotion
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.teams.readableAccentOn
import kotlinx.coroutines.delay
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalChatWorkspace
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.toolCallHeadline

/**
 * The live clock ticks separately. Frame updates affect drawing only.
 */
@Composable
fun StepGroupPill(group: ChatFeedItem.StepGroup, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val session = if (!LocalStudioReadOnly.current) LocalWorkerSession.current else null
    if (session != null && session.workers.isNotEmpty()) {
        val ids = remember(group.steps) { chatMcpWorkerIds(group.steps) }
        val workers = remember(ids, session.workers) { ids.mapNotNull(session.byId::get) }
        if (workers.isNotEmpty()) {
            androidx.compose.foundation.layout.Column(modifier) {
                val continues = group.expanded || group.connectedBelow
                StepGroupRow(group, onToggle, Modifier, hasWorkers = true)
                val rail = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                androidx.compose.foundation.layout.Column(
                    Modifier.timelineBranch(rail, above = true, below = continues, outer = false)
                ) {
                    ChatMcpWorkers(group.key, session, workers)
                }
            }
            return
        }
    }
    StepGroupRow(group, onToggle, modifier)
}

@Composable
private fun StepGroupRow(group: ChatFeedItem.StepGroup, onToggle: () -> Unit, modifier: Modifier, hasWorkers: Boolean = false) {
    val rail = MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
    val project = LocalChatWorkspace.current
    val summary = remember(group.steps, project) { summarize(group.steps, project) }
    val liveText = remember(group.live, group.steps, project) {
        if (group.live) liveStepLabel(group.steps, project) else null
    }

    val background = MaterialTheme.colorScheme.background
    val windowColors = LocalWindowColors.current
    // every foreground is adjusted to stay readable (>= 4.5:1) on both themes
    val textColor = MaterialTheme.colorScheme.onSurface.readableAccentOn(background)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(background)
    val errorColor = windowColors.danger.readableAccentOn(background)
    val liveColor = windowColors.primary.readableAccentOn(background)
    val tealColor = windowColors.accentTeal.readableAccentOn(background)

    // tabular digits: clocks and counts never change width as the numbers change
    val textStyle = remember(textColor) {
        TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = textColor, fontFeatureSettings = "tnum")
    }
    val mutedStyle = remember(mutedColor, textStyle) { textStyle.copy(color = mutedColor) }
    val node = when {
        group.live -> StepNode.Active
        summary.failed > 0 -> StepNode.Failed
        summary.rejected > 0 -> StepNode.Rejected
        summary.tools == 0 && summary.thoughts > 0 -> StepNode.Reasoning
        else -> StepNode.Done
    }
    val accent = when (node) {
        StepNode.Active -> liveColor
        StepNode.Failed -> errorColor
        StepNode.Rejected -> mutedColor
        StepNode.Reasoning -> liveColor
        StepNode.Done -> tealColor
    }
    val label = when (node) {
        StepNode.Active -> liveText ?: L.chat.stepGroupPill.working
        StepNode.Failed -> "${summary.failed} ${L.common.failed}"
        StepNode.Rejected -> "${summary.rejected} ${L.chat.stepGroupPill.rejected}"
        StepNode.Reasoning -> plural(summary.thoughts, "thought", "thoughts")
        StepNode.Done -> if (summary.tools > 0) {
            plural(summary.tools, L.chat.stepGroupPill.toolCall, L.chat.stepGroupPill.toolCalls)
        } else L.common.details
    }
    val primary = accent
    val detail = if (group.live || group.expanded) "" else summary.latest
    val title = remember(label, detail, primary, mutedColor) {
        buildAnnotatedString {
            withStyle(SpanStyle(color = primary)) { append(label) }
            if (detail.isNotBlank()) withStyle(SpanStyle(color = mutedColor)) {
                append("  ·  ")
                append(detail)
            }
        }
    }


    // Pause live effects along with the workspace.
    val motion = !panelOptions().eco && !LocalStudioReadOnly.current
    val spin = motion && group.live && !rememberReducedMotion() && !LocalWorkspacePaused.current
    val phase = remember(group.key) { mutableFloatStateOf(0f) }
    if (spin) {
        val owner = LocalLifecycleOwner.current
        LaunchedEffect(owner, phase) {
            owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                val start = withFrameNanos { it }
                while (true) {
                    val elapsed = withFrameNanos { it } - start
                    phase.floatValue = (elapsed % 2_400_000_000L) / 2_400_000_000f
                }
            }
        }
    }
    val rotation = if (motion) animateFloatAsState(
        targetValue = if (group.expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "step_group_chevron"
    ) else null
    val activity = if (motion) animateFloatAsState(
        targetValue = if (group.live) 1f else 0f,
        animationSpec = tween(durationMillis = 220),
        label = "step_group_activity"
    ) else null
    val haptic = LocalHapticFeedback.current

    // Only drawing reads this offset. A wrapped header still anchors the node to its first line.
    val nodeY = remember { mutableFloatStateOf(0f) }
    Layout(
        modifier = modifier
            .drawBehind {
                val x = stepRailX()
                val radius = 5.75.dp.toPx()
                val turn = if (spin) phase.floatValue else 0f
                val strength = activity?.value ?: if (group.live) 1f else 0f
                val pulse = if (spin) 1f - kotlin.math.abs(2f * turn - 1f) else 0f
                val line = rail.copy(alpha = rail.alpha + strength * (0.06f + 0.12f * pulse))
                val y = if (group.live) nodeY.floatValue else center.y
                if (group.connectedAbove) drawLine(line, Offset(x, 0f), Offset(x, y - radius), 1.5.dp.toPx())
                if (hasWorkers || group.expanded || group.connectedBelow) drawLine(line, Offset(x, y + radius), Offset(x, size.height), 1.5.dp.toPx())
                val at = Offset(x, y)
                if (strength > 0f) {
                    drawCircle(liveColor.copy(alpha = strength * (0.08f + 0.08f * pulse)), radius + (1.8f + 1.4f * pulse).dp.toPx(), at)
                }
                drawStepNode(node, at, radius, accent, tealColor, turn)
            }
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .heightIn(min = 36.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                onClickLabel = if (group.expanded) L.chat.stepGroupPill.hideSteps else L.chat.stepGroupPill.showSteps,
                role = Role.Button,
                onClick = {
                    // a deliberate expand/collapse, not the streaming text around it
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onToggle()
                }
            )
            // TalkBack: "…, Collapsed, Button, double-tap to show steps" (the ticking clock is not in here on purpose)
            .semantics { stateDescription = if (group.expanded) L.components.a11y.expanded else L.components.a11y.collapsed }
            .padding(end = 6.dp),
        content = {
            if (group.live) {
                val highlight = Color(0xFF16A34A).readableAccentOn(background)
                val enabled = spin && LocalLifecycleOwner.current.lifecycle.currentStateFlow
                    .collectAsState().value == Lifecycle.State.RESUMED
                LiveCount(group.key, summary.tools, true, enabled, textStyle, highlight, background)
                LiveCount(group.key, summary.thoughts, false, enabled, textStyle, highlight, background)
            }
            if (group.startedAt > 0) {
                if (group.live) WorkingClock(group.startedAt, mutedStyle)
                else if (group.endedAt > group.startedAt) {
                    Text(formatDuration(group.endedAt - group.startedAt), Modifier.layoutId(Slot.Time),
                        style = mutedStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            Icon(Icons.Default.KeyboardArrowDown, null, tint = mutedColor,
                modifier = Modifier.layoutId(Slot.Arrow).size(14.dp).graphicsLayer {
                    rotationZ = rotation?.value ?: if (group.expanded) 180f else 0f
                })
            if (!group.live || !group.expanded) {
                Text(title, Modifier.layoutId(Slot.Title), style = textStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    ) { children, constraints ->
        val slots = children.associateBy { it.layoutId }
        val width = constraints.maxWidth
        val start = 30.dp.roundToPx()
        val body = (width - start).coerceAtLeast(0)
        val loose = constraints.copy(minWidth = 0, minHeight = 0, maxWidth = body)
        val arrow = slots.getValue(Slot.Arrow).measure(loose)
        val header = (body - arrow.width - 4.dp.roundToPx()).coerceAtLeast(0)
        val time = slots[Slot.Time]?.measure(loose.copy(maxWidth = if (group.live) header else header / 2))
        val gap = 8.dp.roundToPx()
        val padding = 4.dp.roundToPx()
        val titleSlot = slots[Slot.Title]
        if (!group.live) {
            val available = header - (time?.let { it.width + gap } ?: 0)
            val action = titleSlot?.measure(loose.copy(maxWidth = available.coerceAtLeast(0)))
            val height = maxOf(constraints.minHeight, maxOf(action?.height ?: 0, time?.height ?: 0, arrow.height) + padding * 2)
            layout(width, height) {
                action?.placeRelative(start, (height - action.height) / 2)
                time?.placeRelative(start + header - time.width, (height - time.height) / 2)
                arrow.placeRelative(width - arrow.width, (height - arrow.height) / 2)
            }
        } else {
            val tools = slots.getValue(Slot.Tools).measure(loose.copy(maxWidth = header))
            val thoughts = slots.getValue(Slot.Thoughts).measure(loose.copy(maxWidth = header))
            val action = if (group.expanded) null else titleSlot?.measure(loose)
            val actionHeight = action?.height ?: 0
            // Keep the arrow on line one. Flow whole counters and the clock only when necessary.
            val split = tools.width + gap + thoughts.width > header
            val used = if (split) thoughts.width else tools.width + gap + thoughts.width
            val wrapTime = time != null && used + gap + time.width > header
            val first = maxOf(arrow.height, tools.height, if (split) 0 else thoughts.height,
                if (split || wrapTime) 0 else time?.height ?: 0)
            val second = if (split) maxOf(thoughts.height, if (wrapTime) 0 else time?.height ?: 0) else 0
            val rows = first + second + if (wrapTime) time?.height ?: 0 else 0
            val height = maxOf(constraints.minHeight, rows + actionHeight + padding * 2)
            val top = (height - rows - actionHeight) / 2
            nodeY.floatValue = top + first / 2f
            layout(width, height) {
                tools.placeRelative(start, top + (first - tools.height) / 2)
                arrow.placeRelative(width - arrow.width, top + (first - arrow.height) / 2)
                val lineTop = if (split) top + first else top
                val lineHeight = if (split) second else first
                thoughts.placeRelative(if (split) start else start + tools.width + gap,
                    lineTop + (lineHeight - thoughts.height) / 2)
                time?.placeRelative(start + header - time.width,
                    if (wrapTime) lineTop + lineHeight else lineTop + (lineHeight - time.height) / 2)
                action?.placeRelative(start, top + rows)
            }
        }
    }
}

@Composable
internal fun LiveCount(
    groupKey: String,
    count: Int,
    tools: Boolean,
    enabled: Boolean,
    style: TextStyle,
    highlight: Color,
    surface: Color = MaterialTheme.colorScheme.background
) {
    // Leaving the live row or pausing discards the baseline and cancels the timeout.
    var burst by remember(groupKey, enabled) { mutableStateOf(CountBurst(count)) }
    if (enabled) {
        LaunchedEffect(groupKey, count) {
            burst = burst.observe(count, android.os.SystemClock.elapsedRealtime())
            if (burst.delta > 0) {
                delay(CountBurst.WINDOW_MS)
                burst = CountBurst(count)
            }
        }
    }
    val delta = if (burst.count == count) burst.delta else 0
    var lastDelta by remember(groupKey, enabled) { mutableIntStateOf(0) }
    LaunchedEffect(groupKey, count, delta) {
        if (delta > 0) lastDelta = delta
    }

    val windowColors = LocalWindowColors.current
    val badgeAccent = (if (tools) windowColors.accentTeal else windowColors.primary).readableAccentOn(surface)
    val baseFillAlpha = if (tools) 0.12f else 0.14f
    val popScale = remember(groupKey, enabled) { Animatable(1f) }
    if (enabled) {
        LaunchedEffect(groupKey, count, delta) {
            if (delta > 0) {
                popScale.snapTo(1.18f)
                popScale.animateTo(1f, spring(dampingRatio = 0.5f, stiffness = Spring.StiffnessMedium))
            }
        }
    }
    val fillAlpha = if (enabled) {
        animateFloatAsState(
            targetValue = if (delta > 0) baseFillAlpha + 0.10f else baseFillAlpha,
            animationSpec = tween(durationMillis = 180),
            label = "live_count_badge_alpha"
        ).value
    } else baseFillAlpha
    val scale = if (enabled) popScale.value else 1f

    val label = if (tools) plural(count, L.chat.stepGroupPill.toolCall, L.chat.stepGroupPill.toolCalls)
        else "${L.chat.stepGroupPill.thinking} $count"
    Row(
        Modifier
            .layoutId(if (tools) Slot.Tools else Slot.Thoughts)
            .clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .clip(RoundedCornerShape(6.dp))
                .background(badgeAccent.copy(alpha = fillAlpha)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = if (tools) Icons.Outlined.Build else Icons.Outlined.Psychology,
                contentDescription = null,
                modifier = Modifier.size(if (tools) 13.dp else 13.5.dp),
                tint = badgeAccent
            )
        }
        Spacer(Modifier.width(4.dp))
        Text(count.toString(), style = style, maxLines = 1)
        AnimatedVisibility(
            visible = delta > 0,
            enter = fadeIn(tween(140)) + expandHorizontally(tween(160)),
            exit = fadeOut(tween(180)) + shrinkHorizontally(tween(180))
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.width(3.dp))
                Text(
                    text = "+$lastDelta",
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(highlight.copy(alpha = 0.14f))
                        .padding(horizontal = 3.5.dp, vertical = 0.5.dp),
                    style = style.copy(color = highlight, fontSize = 9.5.sp, fontWeight = FontWeight.SemiBold),
                    maxLines = 1
                )
            }
        }
    }
}

private enum class Slot { Tools, Thoughts, Time, Arrow, Title }

private enum class StepNode { Active, Failed, Rejected, Reasoning, Done }

private fun DrawScope.drawStepNode(
    node: StepNode,
    at: Offset,
    radius: Float,
    accent: Color,
    secondaryAccent: Color,
    turn: Float
) {
    val fillAlpha = when (node) {
        StepNode.Failed -> 0.16f
        StepNode.Active -> 0.12f
        StepNode.Rejected -> 0.10f
        StepNode.Reasoning, StepNode.Done -> 0.14f
    }
    drawCircle(accent.copy(alpha = fillAlpha), radius, at)
    val ring = Stroke(width = 1.1.dp.toPx())
    val ringAlpha = when (node) {
        StepNode.Active -> 0.22f
        StepNode.Failed -> 0.60f
        StepNode.Rejected -> 0.45f
        StepNode.Reasoning, StepNode.Done -> 0.52f
    }
    drawCircle(accent.copy(alpha = ringAlpha), radius, at, style = ring)
    val stroke = 1.45.dp.toPx()
    when (node) {
        StepNode.Active -> {
            val topLeft = at - Offset(radius, radius)
            val arcSize = Size(radius * 2, radius * 2)
            val arcStroke = Stroke(width = 1.6.dp.toPx(), cap = StrokeCap.Round)
            drawArc(accent, -70f + 360f * turn, 165f, false, topLeft, arcSize, style = arcStroke)
            drawArc(secondaryAccent.copy(alpha = 0.85f), 115f + 360f * turn, 95f, false, topLeft, arcSize, style = arcStroke)
        }
        StepNode.Failed -> {
            val top = 2.4.dp.toPx()
            val mid = 0.4.dp.toPx()
            val dot = 2.3.dp.toPx()
            drawLine(accent, at - Offset(0f, top), at + Offset(0f, mid), stroke, StrokeCap.Round)
            drawCircle(accent, 0.9.dp.toPx(), at + Offset(0f, dot))
        }
        StepNode.Rejected -> {
            val d = 2.6.dp.toPx()
            drawLine(accent, at - Offset(d, 0f), at + Offset(d, 0f), stroke, StrokeCap.Round)
        }
        StepNode.Reasoning -> {
            val r = 3.2.dp.toPx()
            val sparkle = Path().apply {
                moveTo(at.x, at.y - r)
                quadraticTo(at.x, at.y, at.x + r, at.y)
                quadraticTo(at.x, at.y, at.x, at.y + r)
                quadraticTo(at.x, at.y, at.x - r, at.y)
                quadraticTo(at.x, at.y, at.x, at.y - r)
                close()
            }
            drawPath(sparkle, accent)
        }
        StepNode.Done -> {
            val check = Path().apply {
                moveTo(at.x - 2.3.dp.toPx(), at.y + 0.1.dp.toPx())
                lineTo(at.x - 0.6.dp.toPx(), at.y + 1.8.dp.toPx())
                lineTo(at.x + 2.4.dp.toPx(), at.y - 1.6.dp.toPx())
            }
            drawPath(check, accent, style = Stroke(width = stroke, cap = StrokeCap.Round, join = StrokeJoin.Round))
        }
    }
}

/** Running tool headline, streaming thought, or latest completed tool headline; never the thought text. */
internal fun liveStepLabel(steps: List<ChatFeedItem.AssistantBlock>, project: String? = null): String? {
    val running = steps.lastOrNull {
        (it.block as? MarkdownBlock.AgentTool)?.toolCall?.status == "RUNNING"
    }
    if (running != null) return toolCallHeadline((running.block as MarkdownBlock.AgentTool).toolCall, project)
    if (steps.any { (it.block as? MarkdownBlock.AgentThought)?.isStreaming == true }) {
        return L.chat.stepGroupPill.thinking
    }
    val latestTool = steps.lastOrNull { it.block is MarkdownBlock.AgentTool }
    if (latestTool != null) return toolCallHeadline((latestTool.block as MarkdownBlock.AgentTool).toolCall, project)
    return null
}

private fun Modifier.timelineBranch(rail: Color, above: Boolean, below: Boolean, outer: Boolean) =
    drawBehind {
        val x = stepRailX(if (outer) 16.dp else 0.dp)
        val y = minOf(center.y, (if (outer) 32.dp else 24.dp).toPx())
        val point = Offset(x, y)
        val stroke = 1.5.dp.toPx()
        if (above) drawLine(rail, Offset(x, 0f), point, stroke)
        if (below) drawLine(rail, point, Offset(x, size.height), stroke)
        val dx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -10.dp else 10.dp
        drawLine(rail, point, Offset(x + dx.toPx(), y), stroke)
        drawCircle(rail, 3.dp.toPx(), point)
    }.padding(start = 30.dp)

internal fun Modifier.stepTimeline(item: ChatFeedItem, rail: Color): Modifier {
    val lineColor = rail.copy(alpha = 0.18f)
    if (item is ChatFeedItem.User) {
        return if (item.connectedAbove || item.connectedBelow)
            timelineBranch(lineColor, item.connectedAbove, item.connectedBelow, outer = true)
        else this
    }
    val footer = item is ChatFeedItem.AssistantFooter
    val end = when (item) {
        is ChatFeedItem.AssistantBlock -> item.timelineEnd ?: return this
        is ChatFeedItem.AssistantFooter -> if (item.onTimeline) false else return this
        else -> return this
    }
    val block = (item as? ChatFeedItem.AssistantBlock)?.block
    val thought = block is MarkdownBlock.AgentThought
    val branch = thought || block is MarkdownBlock.AgentTool
    return drawBehind {
        val x = stepRailX(if (footer) 16.dp else 0.dp)
        // Row, MarkdownBlockView, accordion and header insets, then half the disclosure icon.
        val y = if (thought) minOf(center.y, (2 + 4 + 2 + 3 + 7.5f).dp.toPx()) else center.y
        val bottom = when {
            !end -> size.height
            thought -> maxOf(y, size.height - 12.dp.toPx())
            else -> y
        }
        val stroke = 1.5.dp.toPx()
        drawLine(lineColor, Offset(x, 0f), Offset(x, bottom), stroke)
        if (branch) {
            val dx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -10.dp.toPx() else 10.dp.toPx()
            drawLine(lineColor, Offset(x, y), Offset(x + dx, y), stroke)
            drawCircle(lineColor, 3.dp.toPx(), Offset(x, y))
        }
    }.padding(start = if (branch) 24.dp else 30.dp)
}

internal fun DrawScope.stepRailX(outerPadding: androidx.compose.ui.unit.Dp = 0.dp): Float {
    val inset = outerPadding.roundToPx() + 24.dp.roundToPx() / 2f
    return if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) inset else size.width - inset
}

/** "Working 12s": the only text that changes every second, so a tick redraws just this (once, right on the second). */
@Composable
internal fun WorkingClock(startedAt: Long, style: TextStyle, paused: Boolean = false) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // the ticker pauses with the screen (a composed list keeps running after onStop otherwise)
    LaunchedEffect(startedAt, lifecycleOwner, paused) {
        if (paused) return@LaunchedEffect
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1_000L - (now - startedAt).mod(1_000L))
            }
        }
    }
    Text(elapsed((now - startedAt).coerceAtLeast(0)), Modifier.layoutId(Slot.Time).clearAndSetSemantics {}, style = style, maxLines = 1)
}

/** What the pill says about its steps. */
@Immutable
internal data class StepSummary(
    val tools: Int,
    val thoughts: Int,
    val running: Int,
    val thinking: Boolean,
    val failed: Int,
    val rejected: Int,
    val latest: String
)

internal fun summarize(steps: List<ChatFeedItem.AssistantBlock>, project: String? = null): StepSummary {
    var tools = 0
    var thoughts = 0
    var running = 0
    var thinking = false
    var failed = 0
    var rejected = 0
    for (step in steps) {
        when (val block = step.block) {
            is MarkdownBlock.AgentTool -> {
                tools++
                if (block.toolCall.status == "RUNNING") running++
                if (block.toolCall.status == "REJECTED") rejected++
                if (failed(block.toolCall)) failed++
            }
            is MarkdownBlock.AgentThought -> {
                thoughts++
                if (block.isStreaming) thinking = true
            }
            else -> {}
        }
    }
    val latest = steps.lastOrNull { it.block is MarkdownBlock.AgentTool }
        ?.let { toolCallHeadline((it.block as MarkdownBlock.AgentTool).toolCall, project) }
        .orEmpty()
    return StepSummary(tools, thoughts, running, thinking, failed, rejected, latest)
}

private fun plural(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

/** "8s", "1m 05s", "1h 02m". */
private fun elapsed(ms: Long): String {
    val s = (ms.coerceAtLeast(0) / 1000)
    return when {
        s < 60 -> "${s}s"
        s < 3600 -> String.format(java.util.Locale.US, "%dm %02ds", s / 60, s % 60)
        else -> String.format(java.util.Locale.US, "%dh %02dm", s / 3600, (s % 3600) / 60)
    }
}

/** Same rule as the tool tile's red state. */
private fun failed(t: ToolCall): Boolean =
    !isGrepNoMatch(t) && (
        t.status == "FAILED" || t.status == "TERMINATED" ||
            (t.exitCode != null && t.exitCode != 0 && t.status != "REJECTED" && t.status != "RUNNING")
        )

/** One line about a step: "Running: npm test", "Read: src/App.kt", "Thinking…", "Thought: Checking the config". */
internal fun stepLabel(step: ChatFeedItem.AssistantBlock): String? = when (val block = step.block) {
    is MarkdownBlock.AgentThought -> if (block.isStreaming) L.chat.stepGroupPill.thinking else firstLine(block.thought)?.let { L.chat.stepGroupPill.thoughtValue(it) }
    is MarkdownBlock.AgentTool -> {
        val t = block.toolCall
        val runningNow = t.status == "RUNNING"
        val verb = when {
            failed(t) -> L.common.failed
            t.status == "REJECTED" -> L.chat.stepGroupPill.rejected
            else -> when (t.toolType) {
                ToolType.VIEW_FILE -> if (runningNow) L.chat.stepGroupPill.reading else L.chat.stepGroupPill.read
                ToolType.EDIT_FILE -> if (runningNow) L.chat.stepGroupPill.editing else L.chat.stepGroupPill.edited
                ToolType.LIST_DIR -> if (runningNow) L.chat.stepGroupPill.listing else L.chat.stepGroupPill.listed
                ToolType.GREP_SEARCH, ToolType.FIND -> if (runningNow) L.chat.stepGroupPill.searching else L.chat.stepGroupPill.searched
                ToolType.SEARCH_WEB -> if (runningNow) L.chat.stepGroupPill.searchingWeb else L.chat.stepGroupPill.searchedWeb
                ToolType.READ_URL -> if (runningNow) L.chat.stepGroupPill.fetching else L.chat.stepGroupPill.fetched
                ToolType.MATH -> if (runningNow) L.chat.stepGroupPill.evaluating else L.chat.stepGroupPill.evaluated
                ToolType.MCP -> if (runningNow) L.chat.stepGroupPill.runningMcp else "MCP"
                else -> if (runningNow) L.common.running else L.chat.stepGroupPill.ran
            }
        }
        val target = firstLine(t.command)
        if (target != null) "$verb: $target" else verb
    }
    else -> null
}

private fun firstLine(text: String): String? =
    text.lineSequence()
        .map { it.trim().trimStart('#', '*', '-', '>', ' ').trimEnd('*', ' ') }
        .firstOrNull { it.isNotBlank() }
        ?.take(200)
