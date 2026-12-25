package ai.antigem.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.AgentPreferences
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.components.label
import ai.antigem.ui.settings.search.SearchableSetting

/** The stable lowercase harness id stored in `CompanionConfig.harness`. */
internal fun companionHarnessId(agent: AgentKind): String = agent.name.lowercase()

/** The enabled AgentKind matching a stored harness id, if it is one of the app's known harnesses. */
internal fun companionAgentForId(id: String): AgentKind? {
    val value = id.trim()
    if (value.isEmpty()) return null
    return AgentKind.entries.firstOrNull { it.name.lowercase() == value }
}

/**
 * Harness and model preferences for Gemini Chan.
 *
 * Enabled harnesses come from [AgentPreferences.enabledSync]; model catalogs come only from the already existing
 * [ChatViewModelHolder.peek] backends' StateFlows (no ViewModel creation, backend start, polling, chat switch,
 * message send or preference write). The exact `AiModel.id` is stored, and an unavailable stored harness/model is
 * kept verbatim instead of being cleared or replaced automatically.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompanionBrainPicker(
    harness: String,
    model: String,
    onHarnessChange: (String) -> Unit,
    onModelChange: (String) -> Unit,
    effort: String = "",
    onEffortChange: ((String) -> Unit)? = null
) {
    val context = LocalContext.current
    val enabledAgents = remember(context) {
        runCatching { AgentPreferences.enabledSync(context) }.getOrDefault(emptySet<AgentKind>())
    }
    val enabledKinds = remember(enabledAgents) { AgentKind.entries.filter { it in enabledAgents } }
    val currentAgent = remember(harness) { companionAgentForId(harness) }
    val activeAgent = currentAgent?.takeIf { it in enabledAgents }
    // Peek only: never create a ViewModel or start/refresh any backend.
    val viewModel = ChatViewModelHolder.peek()
    val catalog = rememberModelCatalog(viewModel, activeAgent)
    val models = remember(catalog) { catalog.distinctBy { it.id } }
    val currentModel = remember(model, models) { models.firstOrNull { it.id == model } }
    var modelPickerOpen by remember { mutableStateOf(false) }
    val openCodeRefreshing = rememberOpenCodeRefreshing(viewModel, activeAgent)
    val openCodeVariants = rememberOpenCodeModelVariants(viewModel, activeAgent, model)

    // OpenCode's catalog is empty until refreshed; fetch it once when this harness is selected.
    LaunchedEffect(currentAgent) {
        if (activeAgent == AgentKind.OPENCODE && viewModel != null && models.isEmpty()) {
            viewModel.openCodeBackend.refreshModels()
        }
    }

    fun chooseHarness(id: String) {
        if (id == harness) return
        onHarnessChange(id)
        // Clear to the unconfigured state on a harness change; never auto-pick the first model.
        if (model.isNotBlank()) onModelChange("")
        modelPickerOpen = false
    }

    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Column {
            Text(
                L.settings.companionProfile.brainTitle,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface
            )
            Text(
                L.settings.companionProfile.brainHint,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
        }

        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.companionProfile.brainHarness,
            hint = L.settings.companionProfile.brainHarnessHint,
            keywords = "companion harness agent antigravity claude codex opencode deepseek fx local"
        ) {
            Column {
                Text(
                    L.settings.companionProfile.brainHarness,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    L.settings.companionProfile.brainHarnessHint,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                )
                Spacer(Modifier.width(4.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth().selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    BrainChoice(L.settings.companionProfile.brainUnset, harness.isBlank()) { chooseHarness("") }
                    enabledKinds.forEach { kind ->
                        val id = companionHarnessId(kind)
                        BrainChoice(kind.label(), harness == id) { chooseHarness(id) }
                    }
                    if (harness.isNotBlank() && enabledKinds.none { companionHarnessId(it) == harness }) {
                        // Keep an unavailable stored choice visible and selectable (as-is, never auto-replaced).
                        BrainChoice(L.settings.companionProfile.brainUnavailable(harness), selected = true) {}
                    }
                }
                if (enabledKinds.isEmpty()) {
                    Text(
                        L.settings.companionProfile.brainNoAgents,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }

        SearchableSetting(
            SettingsSection.THEMES,
            L.settings.companionProfile.brainModel,
            hint = L.settings.companionProfile.brainModelHint,
            keywords = "companion model catalog harness preference"
        ) {
            Column {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            L.settings.companionProfile.brainModel,
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            L.settings.companionProfile.brainModelHint,
                            fontSize = 11.sp,
                            lineHeight = 15.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                        )
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(
                        onClick = { modelPickerOpen = true },
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.widthIn(min = 96.dp, max = 170.dp)
                    ) {
                        Text(
                            when {
                                model.isBlank() -> L.settings.companionProfile.brainUnset
                                currentModel != null -> currentModel.displayName.ifBlank { model }
                                else -> L.settings.companionProfile.brainUnavailable(model)
                            },
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (model.isNotBlank()) {
                    Text(
                        model,
                        fontSize = 10.5.sp,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(top = 3.dp)
                    )
                }
                if (openCodeRefreshing) {
                    Row(
                        modifier = Modifier.padding(top = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(12.dp),
                            strokeWidth = 1.5.dp,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            L.common.loading,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                    }
                } else if (harness.isNotBlank() && models.isEmpty()) {
                    Text(
                        L.settings.companionProfile.brainNoModels,
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
        }

        if (onEffortChange != null && (activeAgent == AgentKind.OPENCODE || activeAgent == AgentKind.CODEX)) {
            val effortOptions = when (activeAgent) {
                AgentKind.OPENCODE -> openCodeVariants
                AgentKind.CODEX -> listOf("low", "medium", "high")
                else -> emptyList()
            }
            SearchableSetting(
                SettingsSection.THEMES,
                L.settings.companionProfile.brainEffort,
                hint = L.settings.companionProfile.brainEffortHint,
                keywords = "companion effort thinking reasoning level"
            ) {
                Column {
                    Text(
                        L.settings.companionProfile.brainEffort,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        L.settings.companionProfile.brainEffortHint,
                        fontSize = 11.sp,
                        lineHeight = 15.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
                    )
                    Spacer(Modifier.width(4.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().selectableGroup(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        BrainChoice(L.settings.companionProfile.brainEffortDefault, effort.isBlank()) { onEffortChange("") }
                        effortOptions.distinct().forEach { level ->
                            BrainChoice(level, effort == level) { onEffortChange(level) }
                        }
                    }
                }
            }
        }
    }

    if (modelPickerOpen) {
        AlertDialog(
            onDismissRequest = { modelPickerOpen = false },
            title = { Text(L.settings.companionProfile.brainModelPickerTitle, fontWeight = FontWeight.Bold) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    BrainPickerItem(
                        label = L.settings.companionProfile.brainUnset,
                        secondary = null,
                        selected = model.isBlank()
                    ) {
                        onModelChange("")
                        modelPickerOpen = false
                    }
                    if (model.isNotBlank() && models.none { it.id == model }) {
                        BrainPickerItem(
                            label = L.settings.companionProfile.brainUnavailable(model),
                            secondary = model,
                            selected = true
                        ) { modelPickerOpen = false }
                    }
                    if (models.isEmpty()) {
                        Text(
                            L.settings.companionProfile.brainNoModels,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            modifier = Modifier.padding(8.dp)
                        )
                    } else {
                        models.forEach { item ->
                            BrainPickerItem(
                                label = item.displayName.ifBlank { item.id },
                                secondary = item.id.takeIf { it != item.displayName && it.isNotBlank() },
                                selected = model == item.id
                            ) {
                                // exact model id, no normalization
                                onModelChange(item.id)
                                modelPickerOpen = false
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { modelPickerOpen = false }) {
                    Text(L.common.close)
                }
            }
        )
    }
}

@Composable
private fun rememberOpenCodeRefreshing(viewModel: ChatViewModel?, agent: AgentKind?): Boolean {
    if (viewModel == null || agent != AgentKind.OPENCODE) return false
    val refreshing by viewModel.openCodeBackend.isRefreshingModels.collectAsState()
    return refreshing
}

@Composable
private fun rememberOpenCodeModelVariants(
    viewModel: ChatViewModel?,
    agent: AgentKind?,
    modelId: String
): List<String> {
    if (viewModel == null || agent != AgentKind.OPENCODE || modelId.isBlank()) return emptyList()
    val variants by viewModel.openCodeBackend.modelVariants.collectAsState()
    return variants[modelId].orEmpty()
}

@Composable
private fun rememberModelCatalog(viewModel: ChatViewModel?, agent: AgentKind?): List<AiModel> {
    if (viewModel == null || agent == null) return emptyList()
    return when (agent) {
        AgentKind.AGY -> {
            val enabled by viewModel.agyBackend.enabledModels.collectAsState()
            val available by viewModel.agyBackend.availableModels.collectAsState()
            enabled.ifEmpty { available }
        }
        AgentKind.CLAUDE -> {
            val models by viewModel.claudeBackend.availableModels.collectAsState()
            models
        }
        AgentKind.OPENCODE -> {
            val models by viewModel.openCodeBackend.availableModels.collectAsState()
            models
        }
        AgentKind.CODEX -> {
            val models by viewModel.codexBackend.availableModels.collectAsState()
            models
        }
        AgentKind.DSH -> {
            val models by viewModel.dshBackend.availableModels.collectAsState()
            models
        }
        AgentKind.FX -> {
            val models by viewModel.fxBackendForScreen.availableModels.collectAsState()
            models
        }
        AgentKind.LOCAL -> {
            val models by viewModel.localBackend.availableModels.collectAsState()
            models
        }
    }
}

@Composable
private fun BrainChoice(label: String, selected: Boolean, onClick: () -> Unit) {
    Text(
        text = label,
        fontSize = 12.sp,
        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
        modifier = Modifier
            .clip(RoundedCornerShape(14.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .border(
                1.dp,
                if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)
                else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f),
                RoundedCornerShape(14.dp)
            )
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp)
    )
}

@Composable
private fun BrainPickerItem(
    label: String,
    secondary: String?,
    selected: Boolean,
    onClick: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(if (selected) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 9.dp)
    ) {
        Text(
            label,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
        )
        if (!secondary.isNullOrBlank()) {
            Text(
                secondary,
                fontSize = 10.5.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
