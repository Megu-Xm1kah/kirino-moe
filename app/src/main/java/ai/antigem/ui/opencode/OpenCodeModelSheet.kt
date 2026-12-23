package ai.antigem.ui.opencode

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.QuotaWindowUi
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentSheetHeader
import ai.antigem.ui.components.OpenCodeAccent
import ai.antigem.ui.models.ModelPickerTab
import ai.antigem.ui.models.ModelPickerTabRow
import ai.antigem.ui.models.ModelPinButton
import ai.antigem.ui.models.ProviderAccordionHeader
import ai.antigem.ui.models.QuotaMeter
import ai.antigem.ui.models.buildGroupedModelSections

/** OpenCode's model picker: Pinned / All / Custom tabs, collapsible provider accordions, per-model pinning, and search. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OpenCodeModelSheet(backend: OpenCodeChatBackend, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val models by backend.availableModels.collectAsState()
    val selected by backend.selectedModelId.collectAsState()
    val refreshing by backend.isRefreshingModels.collectAsState()
    val error by backend.modelsError.collectAsState()
    val providerQuotas by backend.providerQuotas.collectAsState()
    var query by remember { mutableStateOf("") }
    var tab by remember { mutableStateOf(ModelPickerTab.fromKey(backend.prefs.pickerTab())) }
    var pinnedIds by remember { mutableStateOf(backend.prefs.pinnedModels()) }
    var customProviderIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val activeProviderId = selected.substringBefore('/').takeIf { selected.contains('/') }.orEmpty()
    var expandedProviders by remember { mutableStateOf(if (activeProviderId.isNotEmpty()) setOf(activeProviderId) else emptySet()) }

    val context = androidx.compose.ui.platform.LocalContext.current
    LaunchedEffect(Unit) {
        backend.refreshModels()
        val bridgeCustom = backend.client.customProviders().getOrNull()?.map { it.id }?.toSet().orEmpty()
        val configCustom = ai.antigem.data.agent.opencode.OpenCodeProviderQuota
            .readAllEndpoints(java.io.File(context.filesDir, "home"))
            .map { it.providerId }
            .toSet()
        customProviderIds = bridgeCustom + configCustom
    }

    val pinnedCount = remember(models, pinnedIds) { models.count { it.id in pinnedIds } }
    val customCount = remember(models, customProviderIds) { models.count { it.id.substringBefore('/') in customProviderIds } }
    val sections = remember(models, tab, query, pinnedIds, customProviderIds) {
        buildGroupedModelSections(
            models = models,
            providerIdOf = { it.id.substringBefore('/') },
            tab = tab,
            query = query,
            pinnedIds = pinnedIds,
            customProviderIds = customProviderIds
        )
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(bottom = 16.dp).navigationBarsPadding()) {
            AgentSheetHeader(
                AgentKind.OPENCODE,
                title = L.common.selectModel,
                detail = if (models.isNotEmpty()) "${models.size} models" else null,
                refreshing = refreshing,
                onRefresh = {
                    backend.refreshModels()
                    backend.refreshProviderQuotas(force = true)
                }
            )
            Spacer(Modifier.height(10.dp))
            if (models.size > 8) {
                OutlinedTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    leadingIcon = { Icon(Icons.Outlined.Search, null) }, placeholder = { Text(L.opencode.model.searchModelsOrProviders) },
                    shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
            }
            ModelPickerTabRow(
                selected = tab,
                pinnedCount = pinnedCount,
                allCount = models.size,
                customCount = customCount,
                accent = OpenCodeAccent,
                onSelect = {
                    tab = it
                    backend.prefs.setPickerTab(it.key)
                }
            )
            Spacer(Modifier.height(8.dp))
            error?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp)) }

            if (sections.isEmpty() && models.isNotEmpty()) {
                val emptyText = when {
                    query.isNotBlank() -> "No models match \"$query\"."
                    tab == ModelPickerTab.PINNED -> "No pinned models yet. Tap the star on any model to pin it here."
                    tab == ModelPickerTab.CUSTOM -> "No custom providers configured yet."
                    else -> ""
                }
                if (emptyText.isNotEmpty()) {
                    Text(
                        emptyText,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                        modifier = Modifier.padding(vertical = 12.dp, horizontal = 4.dp)
                    )
                }
            }

            LazyColumn(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                sections.forEach { section ->
                    val isFlatPinned = tab == ModelPickerTab.PINNED
                    val isExpanded = isFlatPinned || query.isNotBlank() || sections.size == 1 || section.providerId in expandedProviders
                    if (!isFlatPinned) {
                        val quota = providerQuotas[section.providerId]
                        val quotaWindows = quota?.windows.orEmpty()
                        item(key = "h_${section.providerId}") {
                            ProviderAccordionHeader(
                                name = section.providerName,
                                count = section.models.size,
                                pinnedCount = section.pinnedCount,
                                expanded = isExpanded,
                                hasSelected = section.models.any { it.id == selected },
                                accent = OpenCodeAccent,
                                quotaWindows = quotaWindows,
                                balanceBadge = quota?.balanceText,
                                onToggle = {
                                    expandedProviders = if (section.providerId in expandedProviders) {
                                        expandedProviders - section.providerId
                                    } else {
                                        expandedProviders + section.providerId
                                    }
                                }
                            )
                        }
                    }
                    if (isExpanded) {
                        items(section.models, key = { "${tab.key}:${it.id}" }) { m ->
                            val rowQuota = if (isFlatPinned) providerQuotas[m.id.substringBefore('/')] else null
                            val rowQuotaWindows = rowQuota?.windows.orEmpty()
                            val rowBadge = if (rowQuotaWindows.isEmpty()) rowQuota?.balanceText else null
                            OpenCodeModelRow(
                                m = m,
                                isOn = m.id == selected,
                                isPinned = m.id in pinnedIds,
                                showProviderPrefix = isFlatPinned,
                                badgeText = rowBadge,
                                quotaWindows = rowQuotaWindows,
                                onTogglePin = { pinnedIds = backend.prefs.togglePinnedModel(m.id) },
                                onPick = {
                                    backend.selectModel(m.id)
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            TextButton(onClick = { onDismiss(); onOpenSettings() }) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.opencode.model.connectProvidersOrAddAnOpenai)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenCodeModelRow(
    m: AiModel,
    isOn: Boolean,
    isPinned: Boolean,
    showProviderPrefix: Boolean,
    badgeText: String? = null,
    quotaWindows: List<QuotaWindowUi> = emptyList(),
    onTogglePin: () -> Unit,
    onPick: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = if (isOn) OpenCodeAccent.copy(alpha = 0.1f) else MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, if (isOn) OpenCodeAccent.copy(alpha = 0.6f) else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(RoundedCornerShape(14.dp))
            .selectable(selected = isOn, role = Role.RadioButton, onClick = onPick)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 14.dp, end = 8.dp, top = 9.dp, bottom = 9.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            m.displayName,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!badgeText.isNullOrBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = OpenCodeAccent.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    badgeText,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = OpenCodeAccent,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp)
                                )
                            }
                        }
                    }
                    val subtitle = buildString {
                        val alreadyPrefixed = m.baseName.isNotBlank() && m.description.startsWith(m.baseName, ignoreCase = true)
                        if (showProviderPrefix && m.baseName.isNotBlank() && !alreadyPrefixed) {
                            append(m.baseName)
                            if (m.description.isNotBlank()) append(" · ")
                        }
                        append(m.description)
                        if (m.isDefault) append(" · default")
                    }
                    if (subtitle.isNotBlank()) {
                        Text(
                            subtitle,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (m.supportsImages == true) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Image, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
                }
                if (m.supportsThinking) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Psychology, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
                }
                ModelPinButton(pinned = isPinned, accent = OpenCodeAccent, onToggle = onTogglePin)
                if (isOn) {
                    Spacer(Modifier.width(2.dp))
                    Icon(Icons.Outlined.Check, null, tint = OpenCodeAccent, modifier = Modifier.size(20.dp))
                }
            }
            if (quotaWindows.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(end = 6.dp)
                ) {
                    quotaWindows.forEach { QuotaMeter(it) }
                }
            }
        }
    }
}
