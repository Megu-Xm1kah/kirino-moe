package ai.antigem.ui.fx

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoMode
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Compress
import androidx.compose.material.icons.outlined.FlashOn
import androidx.compose.material.icons.outlined.Lightbulb
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.PsychologyAlt
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.theme.LocalWindowColors
import ai.antigem.data.agent.fx.FxChatBackend
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.FxProviderInfo
import ai.antigem.data.agent.fx.FxState
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentSheetHeader
import ai.antigem.ui.claude.ClaudePickerSheet
import ai.antigem.ui.claude.ControlChip
import ai.antigem.ui.claude.PickerOption
import ai.antigem.ui.components.FxAccent
import ai.antigem.ui.models.ProviderChip
import ai.antigem.ui.models.ProviderFilterRow

/**
 * fx's model picker, in the app's native model-sheet shape: a searchable list with a provider row
 * (every provider fx's config lists), active model cards and a refresh in the header. The ACP session
 * advertises one provider's models at a time, so a provider chip switches the fx process (guarded while
 * a turn runs) instead of filtering a combined list. No quota or Google sections: fx has neither.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FxModelSheet(backend: FxChatBackend, onDismiss: () -> Unit) {
    val models by backend.availableModels.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val provider by backend.provider.collectAsState()
    val providers by backend.availableProviders.collectAsState()
    val refreshing by backend.isRefreshingModels.collectAsState()
    val busy by backend.isCurrentChatActivelyRunning.collectAsState()
    val saved by backend.prefs.model.collectAsState()
    var query by remember { mutableStateOf("") }
    LaunchedEffect(Unit) { backend.refreshModels() }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding()
        ) {
            val currentProvider = fxCanonicalProvider(provider, providers)
            // a search typed for one provider must not hide another provider's models
            LaunchedEffect(currentProvider) { query = "" }
            // the list already holds every model the bridge names for the provider: its size is the
            // real count, so the badge can never disagree with what the sheet shows
            val currentCount = models.size
            AgentSheetHeader(
                AgentKind.FX,
                title = L.common.selectModel,
                detail = if (currentCount > 0) L.fx.sheet.modelsCount(currentCount) else fxProviderLabel(provider, providers),
                refreshing = refreshing,
                onRefresh = { backend.refreshModels(reload = true) }
            )
            Spacer(Modifier.height(10.dp))
            if (busy) {
                Text(
                    L.fx.sheet.busy,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                    modifier = Modifier.padding(bottom = 8.dp)
                )
            }
            if (models.size > 8) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) },
                    placeholder = { Text(L.fx.sheet.search) },
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            val chips = fxProviderChoices(providers).map { info ->
                ProviderChip(
                    key = info.id,
                    label = fxProviderLabel(info.id, providers),
                    // the open process's live list is exact; another provider shows what fx's config names
                    count = if (info.id == currentProvider) currentCount else info.models.size,
                    hasCurrent = info.id == currentProvider && models.any { it.id == selected }
                )
            }
            ProviderFilterRow(chips, currentProvider, FxAccent) { id ->
                if (!busy && id != currentProvider) {
                    backend.setProvider(id)
                    backend.refreshModels()
                }
            }
            Spacer(Modifier.height(4.dp))
            Text(
                L.fx.sheet.switchProviderNote,
                fontSize = 11.sp,
                lineHeight = 15.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp)
            )
            // filtering only applies while the search bar is shown: a hidden bar never hides models
            val shown = if (models.size > 8) fxFilterModels(models, query) else models
            if (models.isEmpty()) {
                val savedName = fxComposerModelName(models, saved)
                Surface(
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 8.dp)
                        .then(
                            if (savedName.isNotBlank() && !busy) Modifier.clickable {
                                backend.selectModel(saved)
                                onDismiss()
                            } else Modifier
                        )
                ) {
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                        Text(
                            if (savedName.isNotBlank()) L.fx.sheet.lastUsed else L.fx.sheet.noModels,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        if (savedName.isNotBlank()) {
                            Text(
                                savedName,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                            )
                        }
                    }
                }
            } else if (shown.isEmpty()) {
                Text(
                    L.opencode.settings.noModelsMatch,
                    fontSize = 12.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 10.dp)
                )
            } else {
                LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                    items(shown, key = { it.id }) { m ->
                        val isOn = m.id == selected
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = if (isOn) FxAccent.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (isOn) FxAccent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                            ),
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 3.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .selectable(selected = isOn, role = Role.RadioButton, enabled = !busy) {
                                    backend.selectModel(m.id)
                                    onDismiss()
                                }
                        ) {
                            Row(
                                Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(Modifier.weight(1f)) {
                                    Text(
                                        m.displayName,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (m.description.isNotBlank()) {
                                        Text(
                                            m.description,
                                            fontSize = 11.5.sp,
                                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                if (isOn) Icon(Icons.Outlined.Check, null, tint = FxAccent, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                }
            }
        }
    }
}

/**
 * The fx composer's pills: the permission mode, the provider, the reasoning effort and the speed, plus a
 * Compact action. They open the app's native picker sheets and are read-only while a turn runs. The row
 * scrolls sideways, so the pills never overflow on a narrow screen.
 */
@Composable
fun FxControlsStrip(fx: FxChatBackend, modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val permissionPref by fx.prefs.permissionMode.collectAsState()
    val acpMode by fx.modeId.collectAsState()
    // what the next send will really use: the saved preference, never the restored session's live mode
    val permission = fxNextPermission(permissionPref, acpMode)
    val efforts by fx.efforts.collectAsState()
    val effort by fx.effort.collectAsState()
    val provider by fx.provider.collectAsState()
    val providers by fx.availableProviders.collectAsState()
    val selectedModel by fx.selectedModelId.collectAsState()
    // levels for this exact model: the ACP session's advertised option when fx sends one, else the
    // bridge's configured levels for the model (empty = only Auto), else the generic ladder while the
    // bridge has not answered
    val effortChoices = fxEffortChoices(efforts, fx.effortsFor(provider, selectedModel))
    // a remembered effort the current model does not offer is not shown as if it applied
    val shownEffort = fxComposerEffort(effortChoices, effort)
    val currentProvider = fxCanonicalProvider(provider, providers)
    val speed by fx.prefs.speed.collectAsState()
    val busy by fx.isCurrentChatActivelyRunning.collectAsState()
    var permissionSheet by remember { mutableStateOf(false) }
    var providerSheet by remember { mutableStateOf(false) }
    var effortSheet by remember { mutableStateOf(false) }
    var speedSheet by remember { mutableStateOf(false) }
    Row(
        modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        ControlChip(
            text = permissionName(permission),
            icon = Icons.Outlined.Shield,
            color = if (permission == FxPreferences.MODE_ASK) FxAccent else windowColors.warning,
            highlighted = permission != FxPreferences.MODE_ASK,
            onClick = if (busy) null else ({ permissionSheet = true })
        )
        ControlChip(
            text = fxProviderLabel(provider, providers),
            icon = providerIcon(provider),
            color = FxAccent,
            onClick = if (busy) null else ({ providerSheet = true })
        )
        ControlChip(
            text = L.fx.composer.effortValue(shownEffort.ifBlank { L.common.auto }),
            icon = Icons.Outlined.Speed,
            color = FxAccent,
            onClick = if (busy) null else ({ effortSheet = true })
        )
        ControlChip(
            text = L.common.speed + " · " + speedName(speed),
            icon = Icons.Outlined.Bolt,
            color = FxAccent,
            onClick = if (busy) null else ({ speedSheet = true })
        )
        ControlChip(
            text = L.local.chatUi.compact,
            icon = Icons.Outlined.Compress,
            color = FxAccent,
            onClick = if (busy) null else ({ fx.sendCompact() })
        )
    }
    if (permissionSheet) {
        ClaudePickerSheet(
            L.fx.settings.permissionMode, L.fx.settings.permissionModeHint,
            { permissionSheet = false }, agent = AgentKind.FX
        ) {
            FxPreferences.MODES.forEach { id ->
                PickerOption(
                    title = permissionName(id),
                    description = permissionDetail(id),
                    color = FxAccent,
                    selected = permission == id,
                    onClick = {
                        if (!busy) {
                            fx.selectMode(id)
                            permissionSheet = false
                        }
                    }
                )
            }
        }
    }
    if (providerSheet) {
        ClaudePickerSheet(
            L.fx.settings.provider, L.fx.settings.providerHint,
            { providerSheet = false }, agent = AgentKind.FX
        ) {
            fxProviderChoices(providers).forEach { info ->
                PickerOption(
                    title = fxProviderLabel(info.id, providers),
                    description = fxProviderDetail(info),
                    color = FxAccent,
                    selected = currentProvider == info.id,
                    icon = providerIcon(info.id),
                    onClick = {
                        if (!busy) {
                            fx.setProvider(info.id)
                            providerSheet = false
                        }
                    }
                )
            }
        }
    }
    if (effortSheet) {
        ClaudePickerSheet(
            L.fx.sheet.effortTitle, L.fx.sheet.effortHint,
            { effortSheet = false }, agent = AgentKind.FX
        ) {
            PickerOption(
                title = L.common.auto,
                description = L.fx.sheet.effortDefault,
                color = FxAccent,
                selected = shownEffort.isBlank(),
                icon = Icons.Outlined.AutoMode,
                onClick = {
                    if (!busy) {
                        fx.selectEffort("")
                        effortSheet = false
                    }
                }
            )
            effortChoices.filter { it != "auto" }.forEach { id ->
                PickerOption(
                    title = effortLabel(id),
                    description = effortDetail(id),
                    color = FxAccent,
                    selected = shownEffort == id,
                    icon = effortIcon(id),
                    onClick = {
                        if (!busy) {
                            fx.selectEffort(id)
                            effortSheet = false
                        }
                    }
                )
            }
        }
    }
    if (speedSheet) {
        ClaudePickerSheet(
            L.common.speed, "Applies when the model supports it (launch flag)",
            { speedSheet = false }, agent = AgentKind.FX
        ) {
            FxPreferences.SPEEDS.forEach { id ->
                PickerOption(
                    title = speedName(id),
                    description = speedDetail(id),
                    color = FxAccent,
                    selected = speed == id,
                    icon = speedIcon(id),
                    onClick = {
                        if (!busy) {
                            fx.setSpeed(id)
                            speedSheet = false
                        }
                    }
                )
            }
        }
    }
}

/** The model matching helpers and the send gate shared with the chat screen. */

/**
 * The permission mode the next send applies: the saved preference, because applyChatConfig reads it.
 * [liveAcpMode] (the mode a restored session reports) is deliberately ignored: showing it made the pill
 * say Full access while the next prompt still ran Ask, or the reverse.
 */
@Suppress("UNUSED_PARAMETER")
internal fun fxNextPermission(saved: String, liveAcpMode: String?): String =
    FxPreferences.normalizeMode(saved)

/** Whether an fx send is allowed: only a bridge that says fx is disabled or outdated blocks it. An
 *  offline/error state still lets the user send, which retries the connection and reports the real error. */
internal fun fxCanSend(state: FxState): Boolean = state != FxState.DISABLED && state != FxState.OUTDATED

/** The one-line reason the composer shows when [fxCanSend] is false. */
internal fun fxStateMessage(state: FxState): String = when (state) {
    FxState.DISABLED -> L.fx.state.disabled
    FxState.OUTDATED -> L.fx.state.outdated
    FxState.OFFLINE -> L.fx.state.offline
    FxState.ERROR -> L.fx.state.error
    FxState.CHECKING -> L.fx.state.checking
    FxState.READY -> L.fx.state.ready
    FxState.IDLE -> L.fx.state.idle
}

/** The models matching [query] by name, id or description (query blank: all). */
internal fun fxFilterModels(models: List<AiModel>, query: String): List<AiModel> {
    val q = query.trim()
    if (q.isEmpty()) return models
    return models.filter {
        it.displayName.contains(q, ignoreCase = true) || it.id.contains(q, ignoreCase = true) ||
            it.description.contains(q, ignoreCase = true)
    }
}

/**
 * The model name the composer shows: the listed model's own name, else the id's last segment, else blank
 * (the caller then shows the provider default).
 */
internal fun fxComposerModelName(models: List<AiModel>, selectedId: String): String {
    val id = selectedId.trim()
    // no catalog yet: the last used model is the useful default
    if (models.isEmpty()) return id.substringAfterLast('/').takeIf { it.isNotBlank() }.orEmpty()
    // a catalog that does not offer it (another provider's model) is never shown as this chat's model
    return models.firstOrNull { it.id == id }?.displayName.orEmpty()
}

/** The effort to show: the remembered one only while the current model still offers it. */
internal fun fxComposerEffort(efforts: List<String>, effort: String): String =
    effort.trim().takeIf { it.isNotEmpty() && it in efforts }.orEmpty()

/**
 * The effort choices for one model, most specific first: what the live ACP session advertises, then the
 * bridge's configured levels for the model (null = not answered yet, an empty list = the model offers
 * none, so only Auto remains), then the generic ladder. No static list ever outranks a configured one.
 */
internal fun fxEffortChoices(acpEfforts: List<String>, configured: List<String>?): List<String> = when {
    acpEfforts.isNotEmpty() -> acpEfforts
    configured != null -> configured
    else -> FxPreferences.EFFORT_FALLBACK
}

/**
 * The providers the pickers show: one entry per provider. The legacy `nano` alias is folded into
 * `nanogpt-custom` when fx's config has it, so the same provider never gets two chips.
 */
internal fun fxProviderChoices(providers: List<FxProviderInfo>): List<FxProviderInfo> =
    if (providers.none { it.id == FxPreferences.PROVIDER_NANO_TARGET }) providers
    else providers.filterNot { it.id == FxPreferences.PROVIDER_NANO }

/** The provider a saved choice really is: `nano` is the legacy alias of `nanogpt-custom` when it exists. */
internal fun fxCanonicalProvider(provider: String, providers: List<FxProviderInfo>): String {
    val id = FxPreferences.normalizeProvider(provider)
    return if (id == FxPreferences.PROVIDER_NANO && providers.any { it.id == FxPreferences.PROVIDER_NANO_TARGET }) {
        FxPreferences.canonicalProvider(id)
    } else {
        id
    }
}

/** A provider's display name: the app's own for the legacy pair, the bridge's label for the rest. */
internal fun fxProviderLabel(provider: String, providers: List<FxProviderInfo> = emptyList()): String {
    val id = FxPreferences.normalizeProvider(provider)
    return when (id) {
        FxPreferences.PROVIDER_SAIL -> L.fx.provider.sail
        FxPreferences.PROVIDER_NANO, FxPreferences.PROVIDER_NANO_TARGET -> L.fx.provider.nano
        else -> providers.firstOrNull { it.id == id }?.label?.trim()?.ifBlank { id } ?: id
    }
}

/** A provider's one-line description: the legacy pair's own, a real model count for the rest. */
internal fun fxProviderDetail(info: FxProviderInfo): String = when (info.id) {
    FxPreferences.PROVIDER_SAIL -> L.fx.settings.sailDetail
    FxPreferences.PROVIDER_NANO, FxPreferences.PROVIDER_NANO_TARGET -> L.fx.settings.nanoDetail
    else -> if (info.models.isNotEmpty()) L.fx.sheet.modelsCount(info.models.size) else info.label.ifBlank { info.id }
}

/** The speed's short name (no fx i18n entry yet: the values are fx's own flag names). */
private fun speedName(speed: String): String = when (speed) {
    FxPreferences.SPEED_FAST -> "Fast"
    FxPreferences.SPEED_ULTRAFAST -> "Ultrafast"
    else -> "Standard"
}

/** The speed's one-line meaning (no fx i18n entry yet). */
private fun speedDetail(speed: String): String = when (speed) {
    FxPreferences.SPEED_FAST -> "Quicker replies, lighter work per step"
    FxPreferences.SPEED_ULTRAFAST -> "Fastest replies, lowest latency"
    else -> "Default speed and full quality"
}

private fun speedIcon(speed: String): ImageVector = when (speed) {
    FxPreferences.SPEED_FAST -> Icons.Outlined.Bolt
    FxPreferences.SPEED_ULTRAFAST -> Icons.Outlined.FlashOn
    else -> Icons.Outlined.Speed
}

/** The legacy providers keep their own mark; a custom provider gets the generic cloud. */
private fun providerIcon(provider: String): ImageVector = when (FxPreferences.normalizeProvider(provider)) {
    FxPreferences.PROVIDER_SAIL -> Icons.Outlined.Public
    else -> Icons.Outlined.Cloud
}

/** The effort's display label: the id stays lowercase for fx, the sheet shows it capitalized. */
private fun effortLabel(id: String): String = when (id) {
    "none" -> "None"
    "minimal" -> "Minimal"
    "low" -> "Low"
    "medium" -> "Medium"
    "high" -> "High"
    "xhigh" -> "Xhigh"
    "max" -> "Max"
    else -> id.replaceFirstChar { it.uppercase() }
}

/** The effort's one-line meaning. */
private fun effortDetail(id: String): String = when (id) {
    "none" -> "No thinking"
    "minimal" -> "Barely thinking"
    "low" -> "Faster, lighter thinking"
    "medium" -> "Balanced thinking"
    "high" -> "Deeper thinking"
    "xhigh" -> "Extended thinking"
    "max" -> "Maximum thinking"
    else -> ""
}

private fun effortIcon(id: String): ImageVector = when (id) {
    "none" -> Icons.Outlined.Bolt
    "minimal" -> Icons.Outlined.Lightbulb
    "low" -> Icons.Outlined.Lightbulb
    "medium" -> Icons.Outlined.Tune
    "high" -> Icons.Outlined.Psychology
    "xhigh" -> Icons.Outlined.PsychologyAlt
    "max" -> Icons.Outlined.RocketLaunch
    else -> Icons.Outlined.Psychology
}

@Composable
private fun permissionName(mode: String): String = when (mode) {
    FxPreferences.MODE_AUTO -> L.fx.settings.modeAuto
    FxPreferences.MODE_FULL_ACCESS -> L.fx.settings.modeFullAccess
    else -> L.fx.settings.modeAsk
}

@Composable
private fun permissionDetail(mode: String): String = when (mode) {
    FxPreferences.MODE_AUTO -> L.fx.settings.modeAutoDetail
    FxPreferences.MODE_FULL_ACCESS -> L.fx.settings.modeFullAccessDetail
    else -> L.fx.settings.modeAskDetail
}
