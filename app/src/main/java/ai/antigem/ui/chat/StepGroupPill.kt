package ai.antigem.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.Layout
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
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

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
    val summary = remember(group.steps) { summarize(group.steps) }
    val liveText = remember(group.steps) {
        liveStepLabel(group.steps) ?: when {
            summary.running > 0 -> "${summary.running} running"
            summary.thinking -> L.chat.stepGroupPill.thinking
            else -> null
        }
    }

    val background = MaterialTheme.colorScheme.background
    val windowColors = LocalWindowColors.current
    // every foreground is adjusted to stay readable (>= 4.5:1) on both themes
    val textColor = MaterialTheme.colorScheme.onSurface.readableAccentOn(background)
    val mutedColor = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(background)
    val errorColor = windowColors.danger.readableAccentOn(background)
    val liveColor = windowColors.primary.readableAccentOn(background)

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
        StepNode.Reasoning, StepNode.Done -> mutedColor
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
    val detail = if (group.live) "" else summary.latest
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

    Row(
        modifier = modifier
            .drawBehind {
                val x = stepRailX()
                val radius = 6.5.dp.toPx()
                val turn = if (spin) phase.floatValue else 0f
                val strength = activity?.value ?: if (group.live) 1f else 0f
                val pulse = if (spin) 1f - kotlin.math.abs(2f * turn - 1f) else 0f
                val line = rail.copy(alpha = rail.alpha + strength * (0.06f + 0.12f * pulse))
                if (group.connectedAbove) drawLine(line, Offset(x, 0f), Offset(x, center.y - radius), 1.5.dp.toPx())
                if (hasWorkers || group.expanded || group.connectedBelow) drawLine(line, Offset(x, center.y + radius), Offset(x, size.height), 1.5.dp.toPx())
                val at = Offset(x, center.y)
                if (strength > 0f) {
                    drawCircle(liveColor.copy(alpha = strength * 0.09f), radius + (2f + pulse).dp.toPx(), at)
                }
                drawStepNode(node, at, radius, accent, turn)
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
            .padding(end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Spacer(Modifier.width(24.dp))
        Spacer(Modifier.width(6.dp))
        Layout(
            modifier = Modifier.weight(1f),
            content = {
                Text(title, style = textStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (group.startedAt > 0) {
                    if (group.live) {
                        WorkingClock(group.startedAt, mutedStyle)
                    } else if (group.endedAt > group.startedAt) {
                        Text(formatDuration(group.endedAt - group.startedAt), style = mutedStyle,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (group.live) {
                    val highlight = Color(0xFF16A34A).readableAccentOn(background)
                    val enabled = spin && LocalLifecycleOwner.current.lifecycle.currentStateFlow
                        .collectAsState().value == Lifecycle.State.RESUMED
                    LiveCount(group.key, summary.tools, true, enabled, mutedStyle, highlight)
                    LiveCount(group.key, summary.thoughts, false, enabled, mutedStyle, highlight)
                }
            }
        ) { children, constraints ->
            // Reserve the chevron outside this layout. Give short clocks only their natural width.
            val width = constraints.maxWidth
            val loose = constraints.copy(minWidth = 0, minHeight = 0)
            val clockIndex = if (group.live && group.startedAt <= 0) null else 1
            val time = clockIndex?.let { children.getOrNull(it)?.measure(loose.copy(maxWidth = width / 2)) }
            val gap = if (time == null) 0 else time.width + 8.dp.roundToPx()
            val available = (width - gap).coerceAtLeast(0)
            val spacing = 6.dp.roundToPx()
            val counts = if (group.live) children.takeLast(2).map { it.measure(loose) } else emptyList()
            val pairWidth = counts.sumOf { it.width } + spacing
            val stack = pairWidth > width
            val wrap = group.live && available < pairWidth + spacing + 64.sp.roundToPx()
            val inline = if (group.live && !wrap) pairWidth + spacing else 0
            val action = children.first().measure(loose.copy(maxWidth = available - inline))
            val top = maxOf(action.height, time?.height ?: 0, constraints.minHeight,
                if (wrap) 0 else counts.maxOfOrNull { it.height } ?: 0)
            val extra = when {
                !wrap -> 0
                stack -> counts.sumOf { it.height }
                else -> counts.maxOf { it.height }
            }
            val height = top + extra
            layout(width, height) {
                action.placeRelative(0, (top - action.height) / 2)
                time?.placeRelative(width - time.width, (top - time.height) / 2)
                var x = if (wrap) 0 else available - pairWidth
                var y = if (wrap) top else 0
                for (count in counts) {
                    count.placeRelative(x, if (wrap) y else (top - count.height) / 2)
                    if (stack) y += count.height else x += count.width + spacing
                }
            }
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = mutedColor,
            modifier = Modifier.size(14.dp).graphicsLayer {
                rotationZ = rotation?.value ?: if (group.expanded) 180f else 0f
            }
        )
    }
}

@Composable
private fun LiveCount(
    groupKey: String, count: Int, tools: Boolean, enabled: Boolean, style: TextStyle, highlight: Color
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
    val label = if (tools) plural(count, L.chat.stepGroupPill.toolCall, L.chat.stepGroupPill.toolCalls)
        else "${L.chat.stepGroupPill.thinking} $count"
    Row(Modifier.clearAndSetSemantics { contentDescription = label }, verticalAlignment = Alignment.CenterVertically) {
        Icon(if (tools) Icons.Default.Build else Icons.Outlined.Psychology, null,
            modifier = Modifier.size(15.dp), tint = style.color)
        Spacer(Modifier.width(2.dp))
        Text(count.toString(), style = style, color = if (delta > 0) highlight else style.color, maxLines = 1)
        // Reserve a single-digit increment so the adjacent counter stays still.
        Text(if (delta > 0) "+$delta" else "+0", style = style, fontSize = 10.sp,
            color = if (delta > 0) highlight else Color.Transparent, maxLines = 1)
    }
}

private enum class StepNode { Active, Failed, Rejected, Reasoning, Done }

private fun DrawScope.drawStepNode(node: StepNode, at: Offset, radius: Float, accent: Color, turn: Float) {
    val ring = Stroke(width = 1.2.dp.toPx())
    drawCircle(accent.copy(alpha = if (node == StepNode.Active) 0.25f else 0.65f), radius, at, style = ring)
    val stroke = 1.6.dp.toPx()
    val d = 3.dp.toPx()
    when (node) {
        StepNode.Active -> drawArc(
            accent, -70f + 360f * turn, 215f, false, at - Offset(radius, radius), Size(radius * 2, radius * 2),
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        StepNode.Failed -> {
            drawLine(accent, at - Offset(0f, d), at, stroke, StrokeCap.Round)
            drawCircle(accent, 1.dp.toPx(), at + Offset(0f, d))
        }
        StepNode.Rejected -> drawLine(accent, at - Offset(d, 0f), at + Offset(d, 0f), stroke, StrokeCap.Round)
        StepNode.Reasoning -> {
            drawLine(accent, at - Offset(0f, d), at + Offset(0f, d), stroke, StrokeCap.Round)
            drawLine(accent, at - Offset(d, 0f), at + Offset(d, 0f), stroke, StrokeCap.Round)
            drawCircle(accent, 1.6.dp.toPx(), at)
        }
        StepNode.Done -> drawCircle(accent, 2.5.dp.toPx(), at)
    }
}

/** Running tool or streaming thought label, never the thought text. */
private fun liveStepLabel(steps: List<ChatFeedItem.AssistantBlock>): String? {
    val step = steps.lastOrNull() ?: return null
    return when (val block = step.block) {
        is MarkdownBlock.AgentTool -> if (block.toolCall.status == "RUNNING") stepLabel(step) else null
        is MarkdownBlock.AgentThought -> if (block.isStreaming) L.chat.stepGroupPill.thinking else null
        else -> null
    }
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
private fun WorkingClock(startedAt: Long, style: TextStyle) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val lifecycleOwner = LocalLifecycleOwner.current
    // the ticker pauses with the screen (a composed list keeps running after onStop otherwise)
    LaunchedEffect(startedAt, lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                now = System.currentTimeMillis()
                delay(1_000L - (now - startedAt).mod(1_000L))
            }
        }
    }
    Text(elapsed(now - startedAt), style = style, maxLines = 1, overflow = TextOverflow.Ellipsis)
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

internal fun summarize(steps: List<ChatFeedItem.AssistantBlock>): StepSummary {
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
    return StepSummary(tools, thoughts, running, thinking, failed, rejected, steps.lastOrNull { it.block is MarkdownBlock.AgentTool }
        ?.let { (it.block as MarkdownBlock.AgentTool).toolCall.name.substringAfterLast("__").replace('_', ' ') }.orEmpty())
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
