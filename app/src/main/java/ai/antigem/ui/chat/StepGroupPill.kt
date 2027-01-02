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
import androidx.compose.foundation.border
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

internal val LocalFlatToolRow = androidx.compose.runtime.compositionLocalOf { false }

@Composable
internal fun Modifier.activitySurface(tint: Color = MaterialTheme.colorScheme.onSurface): Modifier {
    val shape = RoundedCornerShape(12.dp)
    return clip(shape).background(tint.copy(alpha = 0.045f))
        .border(1.dp, tint.copy(alpha = 0.12f), shape)
}

@Composable
internal fun diffCounts(totals: ToolDiffTotals): androidx.compose.ui.text.AnnotatedString {
    val surface = MaterialTheme.colorScheme.surface
    val green = Color(0xFF168044).readableAccentOn(surface)
    val red = Color(0xFFCC3434).readableAccentOn(surface)
    return buildAnnotatedString {
        withStyle(SpanStyle(color = green)) { append("+${totals.additions}") }
        withStyle(SpanStyle(color = red)) { append(" −${totals.deletions}") }
    }
}


internal fun ChatFeedItem.isActivityDetail(): Boolean {
    if (this !is ChatFeedItem.AssistantBlock || timelineEnd == null || !StepGroups.isStep(this)) return false
    val call = (block as? MarkdownBlock.AgentTool)?.toolCall ?: return true
    return call.linkedConversationId == null && outcomeOf(call) != ToolRowOutcome.WAITING
}

// Extend the outline past shared edges so lazy rows form one card without double borders.
@Composable
internal fun Modifier.activitySegment(first: Boolean, last: Boolean, header: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.onSurface): Modifier {
    val top = if (first) 12.dp else 0.dp
    val bottom = if (last) 12.dp else 0.dp
    return clip(RoundedCornerShape(top, top, bottom, bottom))
        .background(tint.copy(alpha = if (header) 0.055f else 0.028f))
        .drawBehind {
            val r = 12.dp.toPx()
            val y = if (first) 0f else -r
            val extra = if (last) 0f else r
            drawRoundRect(tint.copy(alpha = 0.12f), Offset(0f, y),
                androidx.compose.ui.geometry.Size(size.width, size.height - y + extra),
                androidx.compose.ui.geometry.CornerRadius(r), style = Stroke(2.dp.toPx()))
            val divider = 0.5.dp.toPx()
            if (!first) drawLine(tint.copy(alpha = 0.13f), Offset(r, divider), Offset(size.width - r, divider), 1.dp.toPx())
        }
}

@Composable
internal fun ChatFeedItem.StepGroup.hasInlineWorkers(): Boolean {
    val session = LocalWorkerSession.current ?: return false
    if (LocalStudioReadOnly.current || session.workers.isEmpty()) return false
    val aliases = LocalWorkerAliases.current
    return remember(steps, aliases, session.workers) { chatMcpWorkerIds(steps, aliases).any { it in session.byId } }
}

@Composable
fun StepGroupPill(group: ChatFeedItem.StepGroup, onToggle: () -> Unit, modifier: Modifier = Modifier, joinBelow: Boolean = false) {
    if (!group.expanded && group.hasInlineWorkers()) {
        androidx.compose.foundation.layout.Column(modifier) {
            StepGroupRow(group, onToggle, Modifier, hasWorkers = true)
            StepWorkers(group)
        }
    } else StepGroupRow(group, onToggle, modifier, joinBelow = joinBelow)
}

@Composable
internal fun StepWorkers(group: ChatFeedItem.StepGroup, modifier: Modifier = Modifier) {
    val session = if (!LocalStudioReadOnly.current) LocalWorkerSession.current else null
    if (session != null && session.workers.isNotEmpty()) {
        val aliases = LocalWorkerAliases.current
        val ids = remember(group.steps, aliases) { chatMcpWorkerIds(group.steps, aliases) }
        val workers = remember(ids, session.workers) { ids.mapNotNull(session.byId::get) }
        if (workers.isNotEmpty()) {
            androidx.compose.foundation.layout.Column(modifier) {
                val targets = LocalDispatchTargets.current
                val dispatch = workers.any { it.id in targets }
                val rail = if (dispatch) summonViolet.readableAccentOn(MaterialTheme.colorScheme.background)
                    else timelineAccent(stepState(group.steps.last().block))
                androidx.compose.foundation.layout.Column(
                    Modifier.timelineBranch(rail.copy(alpha = 0.5f), above = true, below = group.connectedBelow,
                        dispatch = dispatch, expanded = group.expanded)
                ) {
                    ChatMcpWorkers(group.key, session, workers)
                }
            }
        }
    }
}

@Composable
private fun StepGroupRow(group: ChatFeedItem.StepGroup, onToggle: () -> Unit, modifier: Modifier, hasWorkers: Boolean = false, joinBelow: Boolean = false) {
    val project = LocalChatWorkspace.current
    val summary = remember(group.steps, project) { summarize(group.steps, project) }
    // A streaming tail changes the group without changing earlier (possibly large) patches.
    val rows = group.steps.mapNotNull { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@mapNotNull null
        rememberToolRow(call, project)
    }
    val metrics = remember(rows, summary.thoughts) { summarizeToolRows(rows, summary.thoughts) }
    val liveText = remember(group.live, group.steps, project) {
        if (group.live) liveStepLabel(group.steps, project) else null
    }

    val background = MaterialTheme.colorScheme.background
    val windowColors = LocalWindowColors.current
    // every foreground is adjusted to stay readable (>= 4.5:1) on both themes
    val textColor = MaterialTheme.colorScheme.onSurface.readableAccentOn(background)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(background)
    val errorColor = windowColors.danger.readableAccentOn(background)
    val liveColor = runningLavender.readableAccentOn(background)
    val tealColor = windowColors.accentTeal.readableAccentOn(background)

    // tabular digits: clocks and counts never change width as the numbers change
    val textStyle = remember(textColor) {
        TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = textColor, fontFeatureSettings = "tnum")
    }
    val mutedStyle = remember(mutedColor, textStyle) { textStyle.copy(color = mutedColor) }
    val node = when {
        group.waiting -> StepNode.Waiting
        group.live -> StepNode.Active
        endedInterrupted(group.steps) -> StepNode.Rejected
        summary.failed > 0 -> StepNode.Failed
        else -> StepNode.Done
    }
    val accent = when (node) {
        StepNode.Active -> liveColor
        StepNode.Waiting -> windowColors.warning.readableAccentOn(background)
        StepNode.Rejected, StepNode.Failed -> errorColor
        StepNode.Done -> tealColor
    }
    val status = when (node) {
        StepNode.Active -> L.common.working
        StepNode.Waiting -> L.drawer.chatHistoryDrawer.needsYou
        StepNode.Rejected -> L.common.stopped
        StepNode.Failed -> L.common.failed
        StepNode.Done -> L.common.done
    }
    val calls = rows.filterNot { it.isTurnDiff }
    val successes = calls.filter { it.outcome == ToolRowOutcome.SUCCESS }
    val files = rows.filter { !it.isTurnDiff || rows.size == 1 }.flatMap { it.files }.mapNotNull { it.path }.distinct()
    val labels = L.chat.stepGroupPill
    val categories = buildList {
        if (metrics.totals != null && files.isNotEmpty()) add(plural(files.size, labels.fileChanged, labels.filesChanged))
        val reads = successes.count { it.type == ToolType.VIEW_FILE || it.type == ToolType.READ_URL }
        val searches = successes.count { it.type in setOf(ToolType.GREP_SEARCH, ToolType.FIND, ToolType.SEARCH_WEB) }
        val commands = successes.count { it.type == ToolType.BASH }
        val mcps = successes.count { it.type == ToolType.MCP }
        if (reads > 0) add(plural(reads, labels.readCount, labels.reads))
        if (searches > 0) add(plural(searches, labels.searchCount, labels.searches))
        if (commands > 0) add(plural(commands, labels.command, labels.commands))
        if (mcps > 0) add("$mcps MCP")
    }
    val detail = when {
        group.live -> liveText.orEmpty()
        summary.failed > 0 -> calls.lastOrNull { it.outcome == ToolRowOutcome.FAILED }?.summary.orEmpty()
        group.id.startsWith("tools_") -> rows.lastOrNull()?.summary.orEmpty()
        categories.isNotEmpty() -> categories.joinToString("  ·  ")
        rows.isEmpty() || metrics.toolCount == 0 -> ""
        successes.isNotEmpty() -> successes.last().summary
        metrics.outcomes.keys.all { it == ToolRowOutcome.UNKNOWN } -> summary.latest
        else -> ""
    }
    val totals = metrics.totals?.let { diffCounts(it) }
    val title = buildAnnotatedString {
        for ((outcome, count) in metrics.outcomes.entries.sortedBy { if (it.key == ToolRowOutcome.FAILED) 0 else 1 }) {
            if (outcome == ToolRowOutcome.SUCCESS || outcome == ToolRowOutcome.RUNNING && liveText != null) continue
            val label = when (outcome) {
                ToolRowOutcome.SUCCESS -> L.common.done
                ToolRowOutcome.FAILED -> L.common.failed
                ToolRowOutcome.NO_MATCHES -> L.files.fileExplorer.noMatches
                ToolRowOutcome.STOPPED -> L.common.stopped
                ToolRowOutcome.WAITING -> L.drawer.chatHistoryDrawer.needsYou
                ToolRowOutcome.RUNNING -> L.common.running
                ToolRowOutcome.UNKNOWN -> continue
            }
            if (length > 0) append("  ·  ")
            withStyle(SpanStyle(color = if (outcome == ToolRowOutcome.FAILED) errorColor else mutedColor)) {
                append("$count $label")
            }
        }
        if (detail.isNotBlank()) withStyle(SpanStyle(color = androidx.compose.ui.graphics.lerp(mutedColor, textColor, 0.22f))) {
            if (length > 0) append("  ·  ")
            append(detail)
        }
    }

    val motion = node == StepNode.Active && timelineMotionAllowed()
    val spin = motion
    val phase = if (spin) timelinePhase() else null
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
                val radius = 7.5.dp.toPx()
                val turn = phase?.floatValue ?: 0f
                val strength = activity?.value ?: if (group.live) 1f else 0f
                val pulse = if (spin) 1f - kotlin.math.abs(2f * turn - 1f) else 0f
                val y = nodeY.floatValue
                if (group.connectedAbove) timelineLine(accent, x, 0f, y - radius, phase?.floatValue)
                if (hasWorkers || group.expanded || group.connectedBelow) timelineLine(accent, x, y + radius, size.height, phase?.floatValue)
                val dx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 1f else -1f
                drawLine(accent.copy(alpha = 0.5f), Offset(x + dx * radius, y),
                    Offset(x + dx * 18.dp.toPx(), y), 1.5.dp.toPx())
                val at = Offset(x, y)
                if (strength > 0f) {
                    drawCircle(liveColor.copy(alpha = strength * (0.08f + 0.08f * pulse)), radius + (1.8f + 1.4f * pulse).dp.toPx(), at)
                }
                drawStepNode(node, at, radius, accent, tealColor, turn)
            }
            .padding(start = 30.dp, top = 6.dp, bottom = if (joinBelow) 0.dp else 6.dp)
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .heightIn(min = 56.dp)
            .then(if (joinBelow) Modifier.activitySegment(true, false, header = true,
                tint = if (node == StepNode.Done) textColor else accent)
                else Modifier.activitySurface(if (node == StepNode.Done) textColor else accent))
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
            .semantics { stateDescription = status + ", " + if (group.expanded) L.components.a11y.expanded else L.components.a11y.collapsed }
            .padding(end = 10.dp),
        content = {
            val highlight = Color(0xFF16A34A).readableAccentOn(background)
            val enabled = spin && LocalLifecycleOwner.current.lifecycle.currentStateFlow
                .collectAsState().value == Lifecycle.State.RESUMED
            if (metrics.toolCount == 0 && summary.tools > 0) {
                Text(L.components.agentToolCallCard.filesChanged, Modifier.layoutId(Slot.Tools),
                    style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            } else if (metrics.toolCount > 0) LiveCount(group.key, metrics.toolCount, true, enabled, textStyle, highlight, background, labeled = true)
            else Spacer(Modifier.layoutId(Slot.Tools).size(0.dp))
            if (summary.thoughts > 0) LiveCount(group.key, summary.thoughts, false, enabled, textStyle, highlight, background, labeled = true)
            else Spacer(Modifier.layoutId(Slot.Thoughts).size(0.dp))
            if (group.startedAt > 0) {
                if (group.live) WorkingClock(group.startedAt, mutedStyle)
                else if (group.endedAt > group.startedAt) {
                    Text(formatDuration(group.endedAt - group.startedAt), Modifier.layoutId(Slot.Time),
                        style = mutedStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            } else metrics.summedDurationMs?.takeIf { it > 0 }?.let {
                Text("Σ " + formatDuration(it), Modifier.layoutId(Slot.Time),
                    style = mutedStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Icon(Icons.Default.KeyboardArrowDown, null, tint = mutedColor,
                modifier = Modifier.layoutId(Slot.Arrow).size(14.dp).graphicsLayer {
                    rotationZ = rotation?.value ?: if (group.expanded) 180f else 0f
                })
            if (totals != null) Text(totals, Modifier.layoutId(Slot.Totals), style = textStyle, maxLines = 1)
            if (title.isNotEmpty()) {
                Text(title, Modifier.layoutId(Slot.Title), style = textStyle,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    ) { children, constraints ->
        val slots = children.associateBy { it.layoutId }
        val width = constraints.maxWidth
        val start = 11.dp.roundToPx()
        val body = (width - start).coerceAtLeast(0)
        val loose = constraints.copy(minWidth = 0, minHeight = 0, maxWidth = body)
        val arrow = slots.getValue(Slot.Arrow).measure(loose)
        val header = (body - arrow.width - 4.dp.roundToPx()).coerceAtLeast(0)
        val time = slots[Slot.Time]?.measure(loose.copy(maxWidth = if (group.live) header else header / 2))
        val gap = 10.dp.roundToPx()
        val padding = 9.dp.roundToPx()
        val titleSlot = slots[Slot.Title]
        val tools = slots.getValue(Slot.Tools).measure(loose.copy(maxWidth = header))
        val thoughts = slots.getValue(Slot.Thoughts).measure(loose.copy(maxWidth = header))
        val diff = slots[Slot.Totals]?.measure(loose)
        val action = titleSlot?.measure(loose.copy(maxWidth = (body - (diff?.width ?: 0) - 4.dp.roundToPx()).coerceAtLeast(0)))
        val actionHeight = maxOf(action?.height ?: 0, diff?.height ?: 0)
        val spacing = if (actionHeight > 0) 5.dp.roundToPx() else 0
        // Keep the arrow on line one. Flow whole counters and the clock only when necessary.
        val counterGap = if (tools.width > 0 && thoughts.width > 0) gap else 0
        val split = thoughts.width > 0 && tools.width + counterGap + thoughts.width > header
        val used = if (split) thoughts.width else tools.width + counterGap + thoughts.width
        val wrapTime = time != null && used + gap + time.width > header
        val first = maxOf(arrow.height, tools.height, if (split) 0 else thoughts.height,
            if (split || wrapTime) 0 else time?.height ?: 0)
        val second = if (split) maxOf(thoughts.height, if (wrapTime) 0 else time?.height ?: 0) else 0
        val rows = first + second + if (wrapTime) time?.height ?: 0 else 0
        val height = maxOf(constraints.minHeight, rows + spacing + actionHeight + padding * 2)
        val top = (height - rows - spacing - actionHeight) / 2
        nodeY.floatValue = 6.dp.toPx() + top + first / 2f
        layout(width, height) {
            tools.placeRelative(start, top + (first - tools.height) / 2)
            arrow.placeRelative(width - arrow.width, top + (first - arrow.height) / 2)
            val lineTop = if (split) top + first else top
            val lineHeight = if (split) second else first
            thoughts.placeRelative(if (split) start else start + tools.width + counterGap,
                lineTop + (lineHeight - thoughts.height) / 2)
            time?.placeRelative(start + header - time.width,
                if (wrapTime) lineTop + lineHeight else lineTop + (lineHeight - time.height) / 2)
            action?.placeRelative(start, top + rows + spacing)
            diff?.placeRelative(width - diff.width, top + rows + spacing)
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
    surface: Color = MaterialTheme.colorScheme.background,
    labeled: Boolean = false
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

    val label = if (tools) plural(count, L.chat.stepGroupPill.tool, L.chat.stepGroupPill.tools)
        else plural(count, L.chat.stepGroupPill.thought, L.chat.stepGroupPill.thoughts)
    Row(
        Modifier
            .layoutId(if (tools) Slot.Tools else Slot.Thoughts)
            .clearAndSetSemantics { contentDescription = label },
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(if (labeled) 23.dp else 18.dp)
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
        Text(if (labeled) label else count.toString(), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

private enum class Slot { Tools, Thoughts, Time, Arrow, Title, Totals }

internal fun endedInterrupted(steps: List<ChatFeedItem.AssistantBlock>): Boolean {
    val tool = steps.lastOrNull { it.block is MarkdownBlock.AgentTool }?.block as? MarkdownBlock.AgentTool
    return when (tool?.toolCall?.status) {
        "STOPPED", "TERMINATED", "REJECTED", "CANCELED", "CANCELLED", "INTERRUPTED", "ABORTED" -> true
        else -> false
    }
}

private enum class StepNode { Active, Waiting, Rejected, Failed, Done }

private val runningLavender = Color(0xFFAC98EF)

private fun stepState(block: MarkdownBlock?): StepNode = when (block) {
    is MarkdownBlock.AgentTool -> when (block.toolCall.status) {
        "PENDING_APPROVAL", "AWAITING_CHOICE" -> StepNode.Waiting
        "RUNNING" -> StepNode.Active
        "STOPPED", "REJECTED", "CANCELED", "CANCELLED", "INTERRUPTED", "ABORTED" -> StepNode.Rejected
        else -> if (failed(block.toolCall)) StepNode.Failed else StepNode.Done
    }
    is MarkdownBlock.AgentThought -> if (block.isStreaming) StepNode.Active else StepNode.Done
    is MarkdownBlock.AgentError -> StepNode.Failed
    else -> StepNode.Done
}

@Composable
private fun timelineAccent(state: StepNode): Color {
    val colors = LocalWindowColors.current
    return when (state) {
        StepNode.Active -> runningLavender
        StepNode.Waiting -> colors.warning
        StepNode.Failed, StepNode.Rejected -> colors.danger
        StepNode.Done -> colors.accentTeal
    }.readableAccentOn(MaterialTheme.colorScheme.background)
}

@Composable
private fun timelineMotionAllowed() = !panelOptions().eco && !LocalStudioReadOnly.current &&
    !rememberReducedMotion() && !LocalWorkspacePaused.current

@Composable
private fun timelinePhase(): androidx.compose.runtime.FloatState {
    val phase = remember { mutableFloatStateOf(0f) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(owner) {
        owner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                phase.floatValue = (withFrameNanos { it } % 2_400_000_000L) / 2_400_000_000f
            }
        }
    }
    return phase
}

private fun DrawScope.timelineLine(color: Color, x: Float, top: Float, bottom: Float, phase: Float?) {
    if (bottom <= top) return
    val stroke = 1.5.dp.toPx()
    drawLine(color.copy(alpha = 0.5f), Offset(x, top), Offset(x, bottom), stroke)
    if (phase == null) return
    val length = minOf(18.dp.toPx(), size.height * 0.35f)
    val head = (size.height + length) * phase
    val start = maxOf(top, head - length)
    val end = minOf(bottom, head)
    if (end > start) drawLine(color.copy(alpha = 0.48f), Offset(x, start), Offset(x, end), stroke)
}

private fun DrawScope.drawStepNode(
    node: StepNode,
    at: Offset,
    radius: Float,
    accent: Color,
    secondaryAccent: Color,
    turn: Float
) {
    val fillAlpha = when (node) {
        StepNode.Waiting -> 0.16f
        StepNode.Active -> 0.12f
        StepNode.Rejected, StepNode.Failed -> 0.20f
        StepNode.Done -> 0.14f
    }
    drawCircle(accent.copy(alpha = fillAlpha + 0.06f), radius, at)
    val ring = Stroke(width = 1.1.dp.toPx())
    val ringAlpha = when (node) {
        StepNode.Active -> 0.48f
        else -> 0.82f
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
        StepNode.Waiting, StepNode.Failed -> {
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

private fun Modifier.timelineBranch(rail: Color, above: Boolean, below: Boolean, dispatch: Boolean, expanded: Boolean): Modifier {
    val top = if (expanded) 8.dp else 2.dp
    val bottom = 6.dp
    return drawBehind {
        val x = stepRailX()
        // Match workerTimelineNode's anchor in the padded child's coordinates.
        val childHeight = (size.height - top.roundToPx() - bottom.roundToPx()).coerceAtLeast(0f)
        val y = top.roundToPx() + minOf(childHeight / 2f, 24.dp.toPx())
        val point = Offset(x, y)
        val stroke = 1.5.dp.toPx()
        if (above) drawLine(rail, Offset(x, 0f), point, stroke)
        if (below) drawLine(rail, point, Offset(x, size.height), stroke)
        val length = if (dispatch) 18.dp else 10.dp
        val dx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -length else length
        drawLine(rail, point, Offset(x + dx.toPx(), y), stroke)
        if (!dispatch) drawCircle(rail.copy(alpha = 0.95f), 3.dp.toPx(), point)
    }.padding(start = 30.dp, top = top, bottom = bottom)
}

@Composable
internal fun Modifier.stepTimeline(item: ChatFeedItem, joined: Boolean = false, hasWorkers: Boolean = false): Modifier {
    val footer = item is ChatFeedItem.AssistantFooter
    val end = when (item) {
        is ChatFeedItem.AssistantBlock -> item.timelineEnd ?: return this
        is ChatFeedItem.AssistantFooter -> if (item.onTimeline) false else return this
        else -> return this
    }
    val block = (item as? ChatFeedItem.AssistantBlock)?.block
    val state = if (item is ChatFeedItem.AssistantFooter && item.message.isStreaming) StepNode.Active
        else stepState(block)
    val accent = timelineAccent(state)
    val phase = if (state == StepNode.Active && timelineMotionAllowed()) timelinePhase() else null
    val lineColor = accent.copy(alpha = 0.5f)
    val thought = block is MarkdownBlock.AgentThought
    val branch = thought || block is MarkdownBlock.AgentTool
    return drawBehind {
        val x = stepRailX(if (footer) 16.dp else 0.dp)
        // Row, MarkdownBlockView, accordion and header insets, then half the disclosure icon.
        val y = when {
            thought -> minOf(center.y, (2 + 4 + 2 + 3 + 7.5f).dp.toPx())
            branch -> minOf(center.y, 22.dp.toPx())
            else -> center.y
        }
        val bottom = when {
            !end || hasWorkers -> size.height
            joined -> (size.height - 6.dp.toPx()).coerceAtLeast(0f)
            thought -> maxOf(y, size.height - 12.dp.toPx())
            else -> y
        }
        val stroke = 1.5.dp.toPx()
        timelineLine(accent, x, 0f, bottom, phase?.floatValue)
        if (joined && end && !hasWorkers) drawCircle(accent, 2.dp.toPx(), Offset(x, bottom))
        if (branch && !joined) {
            val dx = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) -10.dp.toPx() else 10.dp.toPx()
            drawLine(lineColor, Offset(x, y), Offset(x + dx, y), stroke)
            drawCircle(accent, 3.dp.toPx(), Offset(x, y))
        }
    }.padding(start = if (branch && !joined) 24.dp else 30.dp)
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
