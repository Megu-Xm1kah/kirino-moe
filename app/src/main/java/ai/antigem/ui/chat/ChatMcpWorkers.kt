package ai.antigem.ui.chat

import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.chatMcpOperation
import ai.antigem.ui.components.chatMcpTargetId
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal fun distinctWorkerIds(targets: Sequence<String?>): List<String> =
    targets.filterNotNull().filter { it.isNotBlank() }.distinct().toList()

internal fun chatMcpWorkerIds(steps: List<ChatFeedItem.AssistantBlock>): List<String> =
    distinctWorkerIds(steps.asSequence().map { step ->
        val call = (step.block as? MarkdownBlock.AgentTool)?.toolCall ?: return@map null
        if (chatMcpOperation(call) != null) chatMcpTargetId(call) else null
    })

@Composable
internal fun ChatMcpWorkers(key: String, session: WorkerSession, workers: List<Conversation>) {
    val open = session.open ?: return
    var expanded by remember(session.parentId, key) { mutableStateOf(false) }
    var peek by remember(session.parentId, key) { mutableStateOf<String?>(null) }
    val label = MaterialTheme.typography.labelMedium
    val running = workers.count(session::busy)
    Column {
        if (workers.size > 1) Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { expanded = !expanded }
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            workers.take(3).forEach { AgentMark(it.agent, size = 14.dp) }
            Text(
                "${L.chat.experimentalWorkers} $running/${workers.size}",
                Modifier.weight(1f), style = label,
                color = if (running > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Icon(if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
                contentDescription = null, modifier = Modifier.size(16.dp))
        }
        if (workers.size == 1 || expanded) workers.forEach { worker ->
            val busy = session.busy(worker)
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).clickable(role = Role.Button) { open(session.parentId, worker) }
                        .heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AgentMark(worker.agent, size = 18.dp)
                    Column {
                        Text(worker.title.ifBlank { worker.id }, style = label,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            if (busy) L.drawer.chatHistoryDrawer.running else L.components.localServerOutput.idle,
                            style = label,
                            color = if (busy) worker.agent.accent() else MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                Text(if (session.busy(child)) L.drawer.chatHistoryDrawer.running else L.components.localServerOutput.idle)
                Text(child.id)
                if (child.modelId.isNotBlank()) Text(child.modelId)
                child.summary?.takeIf { it.isNotBlank() }?.let { Text(it) }
            }
        },
        confirmButton = { TextButton(onClick = { peek = null }) { Text(L.common.close) } }
    )
}
