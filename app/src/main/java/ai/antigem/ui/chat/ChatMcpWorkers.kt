package ai.antigem.ui.chat

import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.components.label
import androidx.compose.material.icons.automirrored.filled.CallSplit
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberReducedMotion
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.chatMcpOperation
import ai.antigem.ui.components.chatMcpTargetId
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.antigem.ui.teams.readableAccentOn

@Composable
internal fun reduceWorkerMotion(): Boolean =
    rememberReducedMotion() || LocalWorkspacePaused.current || LocalStudioReadOnly.current || ai.antigem.ui.drawer.panelOptions().eco

@Composable
internal fun WorkerMark(session: WorkerSession, worker: Conversation, diameter: Dp) {
    if (!session.busy(worker)) {
        AgentMark(worker.agent, size = diameter)
        return
    }
    val accent = worker.agent.accent()
    val angle = if (reduceWorkerMotion()) null
    else rememberInfiniteTransition(label = "Running worker").animateFloat(
        initialValue = 0f, targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(1800, easing = LinearEasing)),
        label = "Worker arc"
    )
    AgentMark(worker.agent, size = diameter, modifier = Modifier.drawWithContent {
        drawContent()
        val width = if (diameter <= 20.dp) 1.25.dp.toPx() else 1.75.dp.toPx()
        drawArc(
            color = accent, startAngle = (angle?.value ?: 0f) - 90f, sweepAngle = 95f, useCenter = false,
            topLeft = Offset(width / 2, width / 2),
            size = Size(size.width - width, size.height - width),
            style = Stroke(width, cap = StrokeCap.Round)
        )
    })
}

private val LocalDispatchTargets = compositionLocalOf<Set<String>> { emptySet() }

internal fun dispatchTargets(steps: List<ChatFeedItem.AssistantBlock>): Set<String> =
    steps.mapNotNullTo(mutableSetOf()) { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@mapNotNullTo null
        when (chatMcpOperation(call)) {
            "chat_new", "chat_prompt" -> chatMcpTargetId(call)
            else -> null
        }
    }

@Composable
internal fun DispatchTimeline(group: ChatFeedItem.StepGroup, content: @Composable () -> Unit) {
    val targets = remember(group.steps) { dispatchTargets(group.steps) }
    CompositionLocalProvider(LocalDispatchTargets provides targets, content = content)
}

// Local CallMerge equivalent. Both lower branches point into the same upward arrow.
private val callMerge by lazy {
    ImageVector.Builder("CallMerge", 24.dp, 24.dp, 24f, 24f).apply {
        path(fill = SolidColor(Color.Black)) {
            moveTo(7f, 8f)
            lineTo(12f, 3f)
            lineTo(17f, 8f)
            lineTo(13f, 8f)
            lineTo(13f, 11.6f)
            lineTo(20.4f, 19f)
            lineTo(19f, 20.4f)
            lineTo(12f, 13.4f)
            lineTo(5f, 20.4f)
            lineTo(3.6f, 19f)
            lineTo(11f, 11.6f)
            lineTo(11f, 8f)
            close()
        }
    }.build()
}

@Composable
internal fun Modifier.workerTimelineNode(agent: AgentKind, callback: ChatFeedItem.User? = null): Modifier {
    val incoming = callback != null
    val icon = rememberVectorPainter(if (incoming) callMerge else Icons.AutoMirrored.Filled.CallSplit)
    val surface = MaterialTheme.colorScheme.background
    val tint = agent.accent().readableAccentOn(surface)
    val description = if (incoming) L.components.messageBubble.callbackAgent(agent.label())
        else "${L.components.chatMcp.chatPrompt} · ${agent.label()}"
    val node = semantics { contentDescription = description }.drawBehind {
        val direction = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 1f else -1f
        // Dispatch content is already inset by the group's 30 dp branch.
        val x = if (incoming) stepRailX(16.dp) else stepRailX() - direction * 30.dp.toPx()
        val y = minOf(center.y, (if (incoming) 32.dp else 24.dp).toPx())
        val centerPoint = Offset(x, y)
        val rail = tint.copy(alpha = 0.25f)
        val stroke = 1.5.dp.toPx()
        if (callback?.connectedAbove == true) drawLine(rail, Offset(x, 0f), centerPoint, stroke)
        if (callback?.connectedBelow == true) drawLine(rail, centerPoint, Offset(x, size.height), stroke)
        drawLine(rail, centerPoint, Offset(x + direction * 18.dp.toPx(), y), stroke)
        drawCircle(surface, 10.dp.toPx(), centerPoint)
        val side = 17.dp.toPx()
        translate(x - side / 2, y - side / 2) {
            with(icon) { draw(Size(side, side), colorFilter = ColorFilter.tint(tint)) }
        }
    }
    return if (incoming) node.padding(start = 30.dp) else node
}

internal fun distinctWorkerIds(targets: Sequence<String?>): List<String> =
    targets.filterNotNull().filter { it.isNotBlank() }.distinct().toList()

internal fun chatMcpWorkerIds(steps: List<ChatFeedItem.AssistantBlock>): List<String> =
    distinctWorkerIds(steps.asSequence().map { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@map null
        if (chatMcpOperation(call) != null) chatMcpTargetId(call) else null
    })

@Composable
private fun WorkerStatus(session: WorkerSession, worker: Conversation) {
    val style = MaterialTheme.typography.labelMedium
    when {
        worker.id in session.waiting -> Text(L.drawer.chatHistoryDrawer.needsYou,
            style = style, color = LocalWindowColors.current.warning)
        session.busy(worker) -> Text(L.drawer.chatHistoryDrawer.running,
            style = style, color = worker.agent.accent())
        else -> Text(L.components.localServerOutput.idle,
            style = style, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

private const val MAX_EXPANDED_WORKER_GROUPS = 256
private val expandedWorkerGroupsLock = Any()
private val expandedWorkerGroups = object : LinkedHashMap<String, Boolean>(32, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?): Boolean =
        size > MAX_EXPANDED_WORKER_GROUPS
}


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ChatMcpWorkers(key: String, session: WorkerSession, workers: List<Conversation>) {
    val open = session.open ?: return
    val expandKey = "${session.parentId}:$key"
    var expanded by remember(expandKey) {
        mutableStateOf(synchronized(expandedWorkerGroupsLock) { expandedWorkerGroups[expandKey] == true })
    }
    var peek by remember(session.parentId, key) { mutableStateOf<String?>(null) }
    val label = MaterialTheme.typography.labelMedium
    val running = workers.count(session::busy)
    val waiting = workers.count { it.id in session.waiting }
    val talkBack = LocalTalkBackOn.current
    val background = MaterialTheme.colorScheme.background
    val guideRail = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val pillSurface = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val pillText = MaterialTheme.colorScheme.onSurfaceVariant
    val targets = LocalDispatchTargets.current
    val dispatch = workers.firstOrNull { it.id in targets }
    Column(if (dispatch != null) Modifier.workerTimelineNode(dispatch.agent) else Modifier) {
        if (workers.size > 1) {
            val paused = LocalWorkspacePaused.current || LocalStudioReadOnly.current
            var totalTools = 0
            var totalThoughts = 0
            if (!expanded) {
                workers.forEach { worker ->
                    val turn = key(worker.id) { observeWorkerTurn(session, worker, paused) }
                    totalTools += turn?.tools ?: 0
                    totalThoughts += turn?.thoughts ?: 0
                }
            }
            val countStyle = MaterialTheme.typography.labelSmall.copy(
                color = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(background)
            )
            val countGreen = Color(0xFF16A34A).readableAccentOn(background)
            val statusTint = when {
                waiting > 0 -> LocalWindowColors.current.warning.readableAccentOn(background)
                running > 0 -> MaterialTheme.colorScheme.primary.readableAccentOn(background)
                else -> countStyle.color
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .a11yMinTouchTarget(talkBack)
                    .heightIn(min = 40.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button) {
                        val next = !expanded
                        expanded = next
                        synchronized(expandedWorkerGroupsLock) {
                            if (next) expandedWorkerGroups[expandKey] = true else expandedWorkerGroups.remove(expandKey)
                        }
                    }
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (!expanded) {
                        Row(
                            Modifier
                                .widthIn(max = 148.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            workers.forEach { WorkerMark(session, it, 14.dp) }
                        }
                    }
                    Text(
                        if (waiting == 0 && running == 0) "${workers.size} ${L.chat.experimentalWorkers.lowercase()}"
                        else L.chat.experimentalWorkers,
                        Modifier.weight(1f),
                        style = label,
                        color = if (waiting == 0 && running == 0) countStyle.color
                        else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (!expanded && (waiting > 0 || running > 0)) {
                        Text(
                            text = if (waiting > 0) "$waiting ${L.drawer.chatHistoryDrawer.needsYou.lowercase()}"
                            else "$running/${workers.size} ${L.drawer.chatHistoryDrawer.running.lowercase()}",
                            modifier = Modifier
                                .clip(RoundedCornerShape(999.dp))
                                .background(statusTint.copy(alpha = 0.12f))
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusTint,
                            maxLines = 1
                        )
                    }
                    Icon(
                        if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = countStyle.color,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!expanded && (totalTools > 0 || totalThoughts > 0)) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (totalTools > 0) {
                            LiveCount("${expandKey}:tools", totalTools, true, false, countStyle, countGreen, background)
                        }
                        if (totalThoughts > 0) {
                            LiveCount("${expandKey}:thoughts", totalThoughts, false, false, countStyle, countGreen, background)
                        }
                    }
                }
            }
        }
        if (workers.size == 1 || expanded) {
            val nested = workers.size > 1
            Column(
                modifier = if (nested) {
                    Modifier
                        .fillMaxWidth()
                        .drawBehind {
                            val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) {
                                6.dp.toPx()
                            } else {
                                size.width - 6.dp.toPx()
                            }
                            drawLine(
                                color = guideRail,
                                start = Offset(x, 2.dp.toPx()),
                                end = Offset(x, (size.height - 6.dp.toPx()).coerceAtLeast(2.dp.toPx())),
                                strokeWidth = 1.5.dp.toPx(),
                                cap = StrokeCap.Round
                            )
                        }
                        .padding(start = 14.dp)
                } else Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                val windowColors = LocalWindowColors.current
                workers.forEach { worker ->
                    val isWaiting = worker.id in session.waiting
                    val isRunning = session.busy(worker)
                    val agentAccent = worker.agent.accent()
                    val gradientColors = when {
                        isWaiting -> listOf(
                            windowColors.warning.copy(alpha = 0.14f),
                            windowColors.warning.copy(alpha = 0.03f),
                            Color.Transparent
                        )
                        isRunning -> listOf(
                            agentAccent.copy(alpha = 0.13f),
                            agentAccent.copy(alpha = 0.03f),
                            Color.Transparent
                        )
                        else -> listOf(
                            agentAccent.copy(alpha = 0.055f),
                            agentAccent.copy(alpha = 0.01f),
                            Color.Transparent
                        )
                    }
                    val barColor = when {
                        isWaiting -> windowColors.warning.copy(alpha = 0.85f)
                        isRunning -> agentAccent.copy(alpha = 0.85f)
                        else -> agentAccent.copy(alpha = 0.40f)
                    }
                    val barWidthDp = if (isWaiting || isRunning) 2.5.dp else 1.5.dp
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .a11yMinTouchTarget(talkBack)
                            .clip(RoundedCornerShape(10.dp))
                            .drawBehind {
                                val isRtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                                val gradient = Brush.horizontalGradient(
                                    colors = gradientColors,
                                    startX = if (isRtl) size.width else 0f,
                                    endX = if (isRtl) 0f else size.width
                                )
                                drawRect(brush = gradient)
                                val barW = barWidthDp.toPx()
                                val barX = if (isRtl) size.width - barW else 0f
                                drawRect(
                                    color = barColor,
                                    topLeft = Offset(barX, 0f),
                                    size = Size(barW, size.height)
                                )
                            }
                            .clickable(role = Role.Button) { open(session.parentId, worker) }
                            .padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        key(worker.id) {
                            WorkerActivityRow(
                                session = session,
                                worker = worker,
                                inline = true,
                                trailing = {
                                    Box(
                                        modifier = Modifier
                                            .a11yMinTouchTarget(talkBack)
                                            .heightIn(min = 24.dp)
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(pillSurface)
                                            .clickable(role = Role.Button) { peek = worker.id }
                                            .padding(horizontal = 7.dp, vertical = 3.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Text(
                                            L.common.details,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = pillText,
                                            maxLines = 1
                                        )
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    val child = workers.firstOrNull { it.id == peek } ?: return
    AlertDialog(
        onDismissRequest = { peek = null },
        title = { Text(child.title.ifBlank { child.id }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WorkerStatus(session, child)
                Text(child.id)
                if (child.modelId.isNotBlank()) Text(child.modelId)
                child.summary?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = { peek = null }) { Text(L.common.close) } }
    )
}
