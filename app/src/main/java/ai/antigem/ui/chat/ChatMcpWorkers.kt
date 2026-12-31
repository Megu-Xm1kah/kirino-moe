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
import ai.antigem.ui.components.workerDispatchOf
import ai.antigem.ui.components.WorkerDispatch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import ai.antigem.ui.teams.readableAccentOn

@Composable
internal fun reduceWorkerMotion(): Boolean =
    rememberReducedMotion() || LocalWorkspacePaused.current || LocalStudioReadOnly.current || ai.antigem.ui.drawer.panelOptions().eco ||
        LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value != Lifecycle.State.RESUMED

@Composable
internal fun WorkerMarks(
    session: WorkerSession, workers: List<Conversation>, turns: Map<String, WorkerTurn?>, diameter: Dp
) {
    workers.forEach { worker ->
        key(session.parentId, worker.id) {
            WorkerMark(session, worker, diameter, session.waitingFor(worker, turns[worker.id]))
        }
    }
}

@Composable
internal fun WorkerMark(session: WorkerSession, worker: Conversation, diameter: Dp, waiting: Boolean) {
    val busy = !waiting && session.busy(worker)
    val label = worker.title.ifBlank { worker.id }
    val status = when {
        waiting -> L.drawer.chatHistoryDrawer.needsYou
        busy -> L.drawer.chatHistoryDrawer.running
        else -> L.components.localServerOutput.idle
    }
    val mark = Modifier.semantics { contentDescription = "$label · $status" }
    if (!busy && !waiting) {
        AgentMark(worker.agent, size = diameter, modifier = mark)
        return
    }
    val accent = if (waiting) LocalWindowColors.current.warning.readableAccentOn(MaterialTheme.colorScheme.background)
        else worker.agent.accent()
    val angle = if (busy && !reduceWorkerMotion()) {
        val phase = remember { mutableFloatStateOf(0f) }
        // Use frame time so moving from a group to the single-worker layout preserves rotation.
        LaunchedEffect(phase) {
            while (true) withFrameNanos { now ->
                phase.floatValue = (now % 1_800_000_000L) / 5_000_000f
            }
        }
        phase
    } else null
    AgentMark(worker.agent, size = diameter, modifier = mark.drawWithContent {
        drawContent()
        val width = if (diameter <= 20.dp) 1.25.dp.toPx() else 1.75.dp.toPx()
        drawArc(
            color = accent, startAngle = (angle?.floatValue ?: 0f) - 90f, sweepAngle = if (waiting) 360f else 95f, useCenter = false,
            topLeft = Offset(width / 2, width / 2),
            size = Size(size.width - width, size.height - width),
            style = Stroke(width, cap = StrokeCap.Round)
        )
    })
}

internal val summonBlue = Color(0xFF548BC4)
private val callbackPurple = Color(0xFF9774BE)

@Composable
internal fun WorkerTimelineBadge(callback: Boolean, surface: Color) {
    val accent = if (callback) callbackPurple else summonBlue
    val fill = accent.copy(alpha = 0.16f).compositeOver(surface)
    Text(
        if (callback) L.components.messageBubble.callback else L.components.messageBubble.summon,
        Modifier.background(fill, RoundedCornerShape(5.dp)).padding(horizontal = 6.dp, vertical = 2.dp),
        style = MaterialTheme.typography.labelSmall,
        color = accent.readableAccentOn(fill)
    )
}

// Callback cards already expose Details on the whole row.
@Composable
internal fun WorkerDetailsPill(surface: Color, onClick: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val fill = colors.onSurface.copy(alpha = 0.06f).compositeOver(surface)
    Box(
        Modifier.a11yMinTouchTarget(onClick != null && LocalTalkBackOn.current)
            .heightIn(min = 24.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(fill)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier)
            .padding(horizontal = 7.dp, vertical = 3.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(L.common.details, style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant.readableAccentOn(fill))
    }
}

internal val LocalDispatchTargets = compositionLocalOf<Set<String>> { emptySet() }
internal val LocalWorkerAliases = compositionLocalOf<Map<String, String>> { emptyMap() }
// ChatMcp compresses every alias chain before publishing this snapshot.
internal fun Map<String, String>.workerId(id: String): String = this[id] ?: id
private val LocalWorkerDispatches = compositionLocalOf<Map<String, List<WorkerDispatch>>> { emptyMap() }

internal fun dispatchTargets(steps: List<ChatFeedItem.AssistantBlock>, aliases: Map<String, String> = emptyMap()): Set<String> =
    steps.mapNotNullTo(mutableSetOf()) { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@mapNotNullTo null
        when (chatMcpOperation(call)) {
            "chat_new", "chat_prompt" -> chatMcpTargetId(call)?.let(aliases::workerId)
            else -> null
        }
    }

internal fun workerDispatchGroups(steps: List<ChatFeedItem.AssistantBlock>, aliases: Map<String, String>) =
    steps.mapNotNull { step ->
        (step.block as? MarkdownBlock.AgentTool)?.toolCall?.let(::workerDispatchOf)
    }.distinctBy { it.second.event }.groupBy({ aliases.workerId(it.first) }, { it.second })

@Composable
internal fun DispatchTimeline(group: ChatFeedItem.StepGroup, content: @Composable () -> Unit) {
    val aliases = LocalWorkerAliases.current
    val targets = remember(group.steps, aliases) { dispatchTargets(group.steps, aliases) }
    val events = remember(group.steps, aliases) { workerDispatchGroups(group.steps, aliases) }
    CompositionLocalProvider(LocalDispatchTargets provides targets, LocalWorkerDispatches provides events, content = content)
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
    val tint = (if (incoming) callbackPurple else summonBlue).readableAccentOn(surface)
    val description = if (incoming) L.components.messageBubble.callbackAgent(agent.label())
        else "${L.components.chatMcp.chatPrompt} · ${agent.label()}"
    val node = semantics { contentDescription = description }.drawBehind {
        val direction = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr) 1f else -1f
        // Dispatch content is already inset by the group's 30 dp branch.
        val x = if (incoming) stepRailX(16.dp) else stepRailX() - direction * 30.dp.toPx()
        val y = minOf(center.y, (if (incoming) 32.dp else 24.dp).toPx())
        val centerPoint = Offset(x, y)
        val rail = tint.copy(alpha = 0.50f)
        val stroke = 1.5.dp.toPx()
        if (callback?.connectedAbove == true) drawLine(rail, Offset(x, 0f), centerPoint, stroke)
        if (callback?.connectedBelow == true) drawLine(rail, centerPoint, Offset(x, size.height), stroke)
        if (incoming) drawLine(rail, centerPoint, Offset(x + direction * 18.dp.toPx(), y), stroke)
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

internal fun chatMcpWorkerIds(steps: List<ChatFeedItem.AssistantBlock>, aliases: Map<String, String> = emptyMap()): List<String> =
    distinctWorkerIds(steps.asSequence().map { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@map null
        if (chatMcpOperation(call) != null) chatMcpTargetId(call)?.let(aliases::workerId) else null
    })

@Composable
private fun WorkerStatus(session: WorkerSession, worker: Conversation, turn: WorkerTurn?) {
    val (label, waiting) = workerStatusLabel(session, worker, turn)
    val color = when {
        waiting -> LocalWindowColors.current.warning
        session.busy(worker) -> worker.agent.accent()
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Text(label, style = MaterialTheme.typography.labelMedium,
        color = color.readableAccentOn(MaterialTheme.colorScheme.surface))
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
    val paused = LocalWorkspacePaused.current || LocalStudioReadOnly.current
    val snapshots = workerSnapshots(session, workers, paused)
    val (running, waiting, totalTools, totalThoughts) = session.totals(workers, snapshots)
    val talkBack = LocalTalkBackOn.current
    val background = MaterialTheme.colorScheme.background
    val guideRail = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)
    val targets = LocalDispatchTargets.current
    val events = LocalWorkerDispatches.current
    val dispatch = workers.firstOrNull { it.id in targets }
    Column(if (dispatch != null) Modifier.workerTimelineNode(dispatch.agent) else Modifier) {
        if (workers.size > 1) {
            val countStyle = MaterialTheme.typography.labelSmall.copy(
                color = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(background)
            )
            val countGreen = Color(0xFF16A34A).readableAccentOn(background)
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
                    Text(
                        "${workers.size} ${L.chat.experimentalWorkers.lowercase()}",
                        Modifier.weight(1f),
                        style = label,
                        color = if (waiting == 0 && running == 0) countStyle.color
                        else MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                        contentDescription = null,
                        tint = countStyle.color,
                        modifier = Modifier.size(16.dp)
                    )
                }
                if (!expanded) {
                    FlowRow(
                        Modifier.fillMaxWidth().padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        if (workers.all { it.id in targets }) WorkerTimelineBadge(false, background)
                        Row(
                            Modifier.widthIn(max = 148.dp).horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) { WorkerMarks(session, workers, snapshots, 14.dp) }
                        if (running > 0) WorkerCountBadge(false, running, background)
                        if (waiting > 0) WorkerCountBadge(true, waiting, background)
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
                    key(session.parentId, worker.id) {
                        val isWaiting = session.waitingFor(worker, snapshots[worker.id])
                        val isRunning = !isWaiting && session.busy(worker)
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
                            WorkerActivityRow(
                                session = session,
                                worker = worker,
                                inline = true,
                                turn = snapshots[worker.id],
                                summoned = worker.id in targets,
                                configurations = events[worker.id].orEmpty().map { it.config },
                                trailing = {
                                    WorkerDetailsPill(background) { peek = worker.id }
                                }
                            )
                        }
                    }
                }
            }
        }
    }
    val aliases = LocalWorkerAliases.current
    val selected = peek?.let(aliases::workerId) ?: return
    val child = workers.firstOrNull { it.id == selected } ?: return
    AlertDialog(
        onDismissRequest = { peek = null },
        title = { Text(child.title.ifBlank { child.id }, maxLines = 2, overflow = TextOverflow.Ellipsis) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                WorkerStatus(session, child, snapshots[child.id])
                Text(child.id)
                events[child.id].orEmpty().forEach { WorkerConfiguration(it.config) }
                WorkerExecutionHistory(child.id)
                child.summary?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = { peek = null }) { Text(L.common.close) } }
    )
}
