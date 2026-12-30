package ai.antigem.ui.components

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.chat.ChatViewModelHolder
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal data class CallbackModel(val model: String, val effort: String?)

private const val LEVEL = "none|minimal|low|medium|high|xhigh|max|ultra"
private val effortSuffix = Regex("(?::($LEVEL)|\\s*\\(($LEVEL)\\))$", RegexOption.IGNORE_CASE)

internal fun resolveCallbackModelName(raw: String?, models: List<AiModel>): String? {
    val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return raw
    if (!trimmed.startsWith("MODEL_", ignoreCase = true)) return trimmed
    val match = models.firstOrNull {
        it.id.equals(trimmed, ignoreCase = true) ||
            (it.key.isNotBlank() && it.key.equals(trimmed, ignoreCase = true))
    }
    return match?.displayName?.takeIf { it.isNotBlank() } ?: trimmed
}

@Composable
private fun rememberResolvedCallbackModel(raw: String?): String? {
    val trimmed = raw?.trim()
    if (trimmed.isNullOrEmpty() || !trimmed.startsWith("MODEL_", ignoreCase = true)) return raw
    val vm = ChatViewModelHolder.peek() ?: ChatViewModelHolder.peekFloating() ?: return raw
    val local by vm.agyBackend.availableModels.collectAsState()
    val enabled by vm.agyBackend.enabledModels.collectAsState()
    val remote by vm.remoteAgyBackend.availableModels.collectAsState()
    return resolveCallbackModelName(trimmed, local + enabled + remote)
}

internal fun formatCallbackModel(model: String?, effort: String? = null): CallbackModel {
    val raw = model.orEmpty().trim()
    val match = effortSuffix.find(raw)?.takeIf { it.range.first > 0 }
    val embedded = match?.let { it.groupValues[1].ifEmpty { it.groupValues[2] }.lowercase() }
    return CallbackModel(
        match?.let { raw.take(it.range.first).trimEnd() } ?: raw,
        effort?.trim()?.takeIf { it.isNotEmpty() } ?: embedded
    )
}

internal enum class CallbackOutcome { FINISHED, WAITING, ERROR, BUSY, UNKNOWN }

internal fun resolveCallbackAgent(agent: AgentKind?, harness: String): AgentKind? {
    if (agent != null) return agent
    return when (harness.trim().lowercase()) {
        "antigravity", "agy" -> AgentKind.AGY
        "opencode" -> AgentKind.OPENCODE
        "codex" -> AgentKind.CODEX
        "claude", "claude code" -> AgentKind.CLAUDE
        "deepseek harness", "deepseek", "dsh" -> AgentKind.DSH
        "local", "local model" -> AgentKind.LOCAL
        else -> null
    }
}

@Composable
internal fun CallbackMetadata(view: AgentPromptView, matchedModel: String?) {
    CallbackMetadata(
        harness = view.agentName,
        status = view.status,
        agent = view.agent,
        model = matchedModel ?: view.workerModel,
        configuredEffort = view.configuredEffort,
        waiting = view.waiting.isNotBlank(),
        error = view.errorKind != null,
        timedOut = view.timedOut
    )
}

internal fun callbackOutcome(status: String, waiting: Boolean, error: Boolean, timedOut: Boolean): CallbackOutcome {
    val state = status.trim().lowercase().removeSuffix(" (busy)")
    return when {
        error || state == "error" || state == "failed" -> CallbackOutcome.ERROR
        waiting || state == "waiting" -> CallbackOutcome.WAITING
        timedOut || state == "running" || state == "busy" || status.endsWith(" (busy)") -> CallbackOutcome.BUSY
        state == "idle" -> CallbackOutcome.FINISHED
        else -> CallbackOutcome.UNKNOWN
    }
}

private data class OutcomeLabel(val icon: ImageVector, val text: String, val color: Color)

@Composable
private fun outcomeLabel(outcome: CallbackOutcome): OutcomeLabel {
    val colors = MaterialTheme.colorScheme
    val accent = LocalWindowColors.current.primary
    return when (outcome) {
        CallbackOutcome.FINISHED -> OutcomeLabel(Icons.Outlined.Flag, L.jarvis.commandCenter.finished, colors.onSurface)
        CallbackOutcome.WAITING -> OutcomeLabel(Icons.Outlined.Schedule, L.jarvis.commandCenter.waitingForYou, accent)
        CallbackOutcome.ERROR -> OutcomeLabel(Icons.Outlined.ErrorOutline, L.components.markdown.error, colors.error)
        CallbackOutcome.BUSY -> OutcomeLabel(Icons.Outlined.Refresh, L.components.chatMcp.busy, accent)
        CallbackOutcome.UNKNOWN -> OutcomeLabel(Icons.Outlined.HelpOutline, L.settings.companionSheet.infoUnknown, colors.onSurfaceVariant)
    }
}

@Composable
internal fun CompactCallbackMetadata(view: AgentPromptView, matchedModel: String?, modifier: Modifier) {
    val outcomeKind = callbackOutcome(view.status, view.waiting.isNotBlank(), view.errorKind != null, view.timedOut)
    val outcome = outcomeLabel(outcomeKind)
    val resolvedModel = rememberResolvedCallbackModel(matchedModel ?: view.workerModel)
    val info = formatCallbackModel(resolvedModel)
    val level = info.effort ?: view.configuredEffort
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = modifier
            .callbackRowSurface(resolveCallbackAgent(view.agent, view.agentName), outcomeKind)
            .padding(start = 8.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(outcome.icon, if (view.title.isBlank()) null else outcome.text, Modifier.size(14.dp), tint = outcome.color)
        Text(
            view.title.ifBlank { outcome.text }, modifier = Modifier.weight(1.3f),
            fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        if (info.model.isNotBlank()) {
            Text(info.model, modifier = Modifier.weight(1f), color = muted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (!level.isNullOrBlank()) {
            if (info.effort == null) {
                Icon(Icons.Outlined.Tune, L.components.chatTelemetry.configured, Modifier.size(12.dp), tint = muted)
            }
            Text(level, modifier = Modifier.widthIn(max = 50.dp), color = muted, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Pass turn-specific effort separately. A worker setting is only a fallback at callback time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallbackMetadata(
    harness: String,
    status: String,
    modifier: Modifier = Modifier,
    agent: AgentKind? = null,
    model: String? = null,
    effort: String? = null,
    configuredEffort: String? = null,
    waiting: Boolean = false,
    error: Boolean = false,
    timedOut: Boolean = false
) {
    val resolvedModel = rememberResolvedCallbackModel(model)
    val info = formatCallbackModel(resolvedModel, effort)
    val outcome = outcomeLabel(callbackOutcome(status, waiting, error, timedOut))
    val agentKind = resolveCallbackAgent(agent, harness)
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        MetadataItem(outcome.icon, outcome.text, outcome.color)
        if (harness.isNotBlank()) {
            if (agentKind != null) {
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    AgentMark(agentKind, size = 15.dp)
                    Text(
                        harness,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            } else {
                MetadataItem(Icons.Outlined.SmartToy, harness, description = L.settings.companionSheet.infoHarness)
            }
        }
        if (info.model.isNotEmpty()) MetadataItem(Icons.Outlined.Memory, info.model, description = L.components.tokenUsageDetails.model)
        if (info.effort != null) {
            MetadataItem(Icons.Outlined.Psychology, info.effort, description = L.common.reasoning)
        }
        if (!configuredEffort.isNullOrBlank() && !configuredEffort.equals(info.effort, ignoreCase = true)) {
            MetadataItem(Icons.Outlined.Tune, "${L.components.chatTelemetry.configured} · $configuredEffort",
                description = L.common.reasoning)
        }
        if (timedOut) MetadataItem(Icons.Outlined.Timer, L.components.messageBubble.agentTimedOut)
    }
}

@Composable
private fun MetadataItem(
    icon: ImageVector,
    label: String,
    color: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    description: String? = null
) {
    Row(
        modifier = Modifier.semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Icon(icon, description, Modifier.size(14.dp), tint = color)
        Text(label, color = color, style = MaterialTheme.typography.labelMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}
