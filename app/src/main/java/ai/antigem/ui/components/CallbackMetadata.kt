package ai.antigem.ui.components

import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

internal data class CallbackModel(val model: String, val effort: String?)

private const val LEVEL = "none|minimal|low|medium|high|xhigh|max|ultra"
private val effortSuffix = Regex("(?::($LEVEL)|\\s*\\(($LEVEL)\\))$", RegexOption.IGNORE_CASE)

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

@Composable
internal fun CallbackMetadata(view: AgentPromptView, matchedModel: String?) {
    CallbackMetadata(
        harness = view.agentName,
        status = view.status,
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

/** Pass turn-specific effort separately. A worker setting is only a fallback at callback time. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CallbackMetadata(
    harness: String,
    status: String,
    modifier: Modifier = Modifier,
    model: String? = null,
    effort: String? = null,
    configuredEffort: String? = null,
    waiting: Boolean = false,
    error: Boolean = false,
    timedOut: Boolean = false
) {
    val info = formatCallbackModel(model, effort)
    val colors = MaterialTheme.colorScheme
    val accent = LocalWindowColors.current.primary
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        when (callbackOutcome(status, waiting, error, timedOut)) {
            CallbackOutcome.FINISHED -> MetadataItem(Icons.Outlined.Flag, L.jarvis.commandCenter.finished, colors.onSurface)
            CallbackOutcome.WAITING -> MetadataItem(Icons.Outlined.Schedule, L.jarvis.commandCenter.waitingForYou, accent)
            CallbackOutcome.ERROR -> MetadataItem(Icons.Outlined.ErrorOutline, L.components.markdown.error, colors.error)
            CallbackOutcome.BUSY -> MetadataItem(Icons.Outlined.Refresh, L.components.chatMcp.busy, accent)
            CallbackOutcome.UNKNOWN -> MetadataItem(Icons.Outlined.HelpOutline, L.settings.companionSheet.infoUnknown)
        }
        if (harness.isNotBlank()) MetadataItem(Icons.Outlined.SmartToy, harness, description = L.settings.companionSheet.infoHarness)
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
