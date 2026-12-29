package ai.antigem.ui.chat

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DoneAll
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.semantics.Role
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
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.formatDuration
import ai.antigem.ui.teams.readableAccentOn
import kotlinx.coroutines.delay
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/**
 * A run of agent steps folded into one borderless compact row, matching the Teams step chip: while the agent works
 * it shows the live dot, the elapsed clock and what is running now; when done it shows the outcome (thoughts, tools
 * or failures) and the elapsed time. A tap opens the steps below it.
 *
 * Kept cheap: no animation while working (a still dot, not a spinner), the counts are worked out only when the steps
 * change, and the clock is its own small text, so the once-a-second tick redraws only the clock.
 */
@Composable
fun StepGroupPill(group: ChatFeedItem.StepGroup, onToggle: () -> Unit, modifier: Modifier = Modifier) {
    val rail = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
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
    val successColor = windowColors.success.readableAccentOn(background)
    val errorColor = windowColors.danger.readableAccentOn(background)
    val liveColor = windowColors.primary.readableAccentOn(background)

    // tabular digits: clocks and counts never change width as the numbers change
    val textStyle = remember(textColor) {
        TextStyle(fontSize = 12.sp, fontWeight = FontWeight.Medium, color = textColor, fontFeatureSettings = "tnum")
    }
    val liveStyle = remember(liveColor, textStyle) { textStyle.copy(color = liveColor) }
    val errorStyle = remember(errorColor, textStyle) { textStyle.copy(color = errorColor) }
    val mutedStyle = remember(mutedColor, textStyle) { textStyle.copy(color = mutedColor) }

    val rotation by animateFloatAsState(
        targetValue = if (group.expanded) 180f else 0f,
        animationSpec = tween(durationMillis = 180),
        label = "step_group_chevron"
    )
    val haptic = LocalHapticFeedback.current

    Row(
        modifier = modifier
            .drawBehind {
                val x = stepRailX()
                if (group.connectedAbove) drawLine(rail, Offset(x, 0f), Offset(x, center.y - 8.dp.toPx()), 1.5.dp.toPx())
                if (group.expanded || group.connectedBelow) drawLine(rail, Offset(x, center.y + 8.dp.toPx()), Offset(x, size.height), 1.5.dp.toPx())
                drawCircle(rail, 8.dp.toPx(), Offset(x, center.y))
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
        Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
            when {
                group.live -> Box(Modifier.size(7.dp).background(liveColor, CircleShape))
                summary.failed > 0 -> Icon(Icons.Default.Warning, contentDescription = null, tint = errorColor, modifier = Modifier.size(13.dp))
                // rejected is not success: a neutral X, never the green double check
                summary.rejected > 0 -> Icon(Icons.Default.Close, contentDescription = null, tint = mutedColor, modifier = Modifier.size(13.dp))
                else -> Icon(Icons.Default.DoneAll, contentDescription = null, tint = successColor, modifier = Modifier.size(13.dp))
            }
        }
        Spacer(Modifier.width(6.dp))
        Row(if (group.live) Modifier.weight(1f, fill = false) else Modifier, verticalAlignment = Alignment.CenterVertically) {
            if (group.live) {
                if (group.startedAt > 0) {
                    WorkingClock(group.startedAt, liveStyle)
                    if (liveText != null) {
                        Text(" · ", style = textStyle, maxLines = 1)
                        Text(liveText, style = liveStyle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                } else {
                    Text(L.chat.stepGroupPill.working, style = liveStyle, maxLines = 1)
                }
            } else {
                val duration = if (group.startedAt > 0 && group.endedAt > group.startedAt) {
                    formatDuration(group.endedAt - group.startedAt)
                } else ""
                when {
                    summary.failed > 0 -> {
                        if (duration.isNotEmpty()) {
                            Text(duration, style = textStyle, maxLines = 1)
                            Text(" · ", style = textStyle, maxLines = 1)
                        }
                        Text("${summary.failed} failed", style = errorStyle, maxLines = 1)
                    }
                    summary.rejected > 0 -> {
                        if (duration.isNotEmpty()) {
                            Text(duration, style = textStyle, maxLines = 1)
                            Text(" · ", style = textStyle, maxLines = 1)
                        }
                        Text("${summary.rejected} ${L.chat.stepGroupPill.rejected}", style = mutedStyle, maxLines = 1)
                    }
                    summary.tools > 0 -> {
                        if (duration.isNotEmpty()) {
                            Text(duration, style = textStyle, maxLines = 1)
                            Text(" · ", style = textStyle, maxLines = 1)
                        }
                        Text(plural(summary.tools, L.chat.stepGroupPill.toolCall, L.chat.stepGroupPill.toolCalls), style = textStyle, maxLines = 1)
                    }
                    else -> Text(
                        if (duration.isNotEmpty()) duration else if (summary.thoughts > 0) plural(summary.thoughts, "thought", "thoughts") else L.common.done,
                        style = textStyle,
                        maxLines = 1
                    )
                }
            }
        }
        if (!group.live && summary.tools > 0 && summary.latest.isNotBlank()) {
            Text("  ·  " + summary.latest, modifier = Modifier.weight(1f, fill = false), style = mutedStyle,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Spacer(Modifier.width(4.dp))
        Icon(
            imageVector = Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = mutedColor,
            modifier = Modifier.size(14.dp).rotate(rotation)
        )
    }
}

/** What the live row says after the clock: the running tool, or that a thought is streaming (never its text). */
private fun liveStepLabel(steps: List<ChatFeedItem.AssistantBlock>): String? {
    val step = steps.lastOrNull() ?: return null
    return when (val block = step.block) {
        is MarkdownBlock.AgentTool -> if (block.toolCall.status == "RUNNING") stepLabel(step) else null
        is MarkdownBlock.AgentThought -> if (block.isStreaming) L.chat.stepGroupPill.thinking else null
        else -> null
    }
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
    Text(L.chat.stepGroupPill.workingElapsed(elapsed(now - startedAt)), style = style, maxLines = 1)
}

/** What the pill says about its steps. */
@Immutable
private data class StepSummary(
    val tools: Int,
    val thoughts: Int,
    val running: Int,
    val thinking: Boolean,
    val failed: Int,
    val rejected: Int,
    val latest: String
)

private fun summarize(steps: List<ChatFeedItem.AssistantBlock>): StepSummary {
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
    t.status == "FAILED" || t.status == "TERMINATED" ||
        (t.exitCode != null && t.exitCode != 0 && t.status != "REJECTED" && t.status != "RUNNING")

/** One line about a step: "Running: npm test", "Read: src/App.kt", "Thinking…", "Thought: Checking the config". */
private fun stepLabel(step: ChatFeedItem.AssistantBlock): String? = when (val block = step.block) {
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
