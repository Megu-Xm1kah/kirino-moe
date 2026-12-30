package ai.antigem.ui.chat

import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.components.rememberReducedMotion
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.chatMcpOperation
import ai.antigem.ui.components.chatMcpTargetId
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

@Composable
internal fun reduceWorkerMotion(): Boolean =
    rememberReducedMotion() || LocalWorkspacePaused.current || ai.antigem.ui.drawer.panelOptions().eco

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

@Composable
internal fun ChatMcpWorkers(key: String, session: WorkerSession, workers: List<Conversation>) {
    val open = session.open ?: return
    var expanded by remember(session.parentId, key) { mutableStateOf(false) }
    var peek by remember(session.parentId, key) { mutableStateOf<String?>(null) }
    val label = MaterialTheme.typography.labelMedium
    val running = workers.count(session::busy)
    val waiting = workers.count { it.id in session.waiting }
    Column {
        if (workers.size > 1) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            workers.take(3).forEach { WorkerMark(session, it, 14.dp) }
            Text(
                if (waiting > 0) "${L.chat.experimentalWorkers} ${workers.size} · ${L.drawer.chatHistoryDrawer.needsYou} $waiting"
                else "${L.chat.experimentalWorkers} $running/${workers.size}",
                Modifier.weight(1f), style = label,
                color = when {
                    waiting > 0 -> LocalWindowColors.current.warning
                    running > 0 -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null, modifier = Modifier.size(16.dp))
        }
        if (workers.size == 1 || expanded) workers.forEach { worker ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(role = Role.Button) { open(session.parentId, worker) }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (session.busy(worker) || worker.id in session.waiting) {
                        key(worker.id) { WorkerActivityRow(session, worker, inline = true) }
                    } else {
                        WorkerMark(session, worker, 18.dp)
                        Column {
                            Text(worker.title.ifBlank { worker.id }, style = label,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            WorkerStatus(session, worker)
                        }
                    }
                }
                TextButton(onClick = { peek = worker.id }) { Text(L.common.details, style = label) }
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
