package ai.antigem.ui.opencode

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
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
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MoreVert
import ai.antigem.ui.models.NestedModelItem
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Shield
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.agent.opencode.EditableConfigIndex
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.opencode.OpenCodeConfigEditorStore
import ai.antigem.data.agent.opencode.OpenCodePrivacyStore
import ai.antigem.data.agent.opencode.PrivacyLevel
import kotlinx.coroutines.launch
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.QuotaWindowUi
import ai.antigem.i18n.L
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.models.LocalCompactModelPicker
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
fun OpenCodeModelSheet(backend: OpenCodeChatBackend, beforeNewChat: () -> Unit, onOpenSettings: () -> Unit, onDismiss: () -> Unit) {
    val agents by backend.agents.collectAsState()
    val variants by backend.modelVariants.collectAsState()
    val loadingChat by backend.isLoadingConversation.collectAsState()
    val streaming by backend.isStreaming.collectAsState()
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
    val homeDir = remember(context) { java.io.File(context.filesDir, "home") }
    val isCloud = backend.client.remote
    val scope = rememberCoroutineScope()
    var privacyAvailable by remember { mutableStateOf(false) }
    var privacyLevels by remember { mutableStateOf<Map<String, PrivacyLevel>>(emptyMap()) }
    var updatingPrivacyProvider by remember { mutableStateOf<String?>(null) }
    var privacyError by remember { mutableStateOf<String?>(null) }
    var editableIndex by remember { mutableStateOf(EditableConfigIndex()) }
    var editorTarget by remember { mutableStateOf<ConfigEditTarget?>(null) }
    var deleteTarget by remember { mutableStateOf<ConfigDeleteTarget?>(null) }
    var configBusy by remember { mutableStateOf(false) }
    val anyBusy = configBusy || updatingPrivacyProvider != null || loadingChat

    fun loadConfig(block: suspend () -> Unit) {
        if (configBusy || updatingPrivacyProvider != null) return
        configBusy = true
        privacyError = null
        scope.launch {
            try {
                block()
            } finally {
                configBusy = false
            }
        }
    }
    var lastBackupName by remember { mutableStateOf<String?>(null) }

    suspend fun refreshEnvConfigState() {
        val bridgeCustom = backend.client.customProviders().getOrNull()?.map { it.id }?.toSet().orEmpty()
        val index = backend.client.configBlocksIndex().getOrElse {
            if (!isCloud) OpenCodeConfigEditorStore.readEditableIndex(homeDir) else EditableConfigIndex()
        }
        val localEndpoints = if (!isCloud) {
            ai.antigem.data.agent.opencode.OpenCodeProviderQuota
                .readAllEndpoints(homeDir)
                .map { it.providerId }
                .toSet()
        } else {
            emptySet()
        }
        editableIndex = index
        customProviderIds = bridgeCustom + localEndpoints + index.providerIds

        val priv = backend.client.privacyStatus().getOrElse {
            if (!isCloud) {
                OpenCodePrivacyStore.isAvailable(homeDir) to OpenCodePrivacyStore.readLevels(homeDir)
            } else {
                false to emptyMap()
            }
        }
        privacyAvailable = priv.first
        privacyLevels = priv.second
    }

    LaunchedEffect(isCloud) {
        backend.refreshModels()
        refreshEnvConfigState()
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
        onDismissRequest = { if (!anyBusy) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        CompactPickerColumn {
            Row(verticalAlignment = Alignment.CenterVertically) {
                AgentMark(AgentKind.OPENCODE, size = 26.dp)
                Spacer(Modifier.width(8.dp))
                Text(
                    L.common.selectModel, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f).semantics { heading() }
                )
                IconButton(enabled = !refreshing, onClick = {
                    backend.refreshModels()
                    backend.refreshProviderQuotas(force = true)
                }) {
                    if (refreshing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = pickerEmerald)
                    else Icon(Icons.Outlined.Refresh, L.common.refresh, Modifier.size(18.dp), tint = pickerEmerald)
                }
            }
            if (models.size > 8 || query.isNotEmpty()) {
                BasicTextField(
                    value = query, onValueChange = { query = it }, singleLine = true,
                    textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 14.sp),
                    cursorBrush = SolidColor(pickerEmerald),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f), RoundedCornerShape(10.dp))
                        .heightIn(min = 40.dp).padding(horizontal = 10.dp),
                    decorationBox = { field ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Search, L.opencode.model.searchModelsOrProviders, Modifier.size(16.dp))
                            Spacer(Modifier.width(8.dp))
                            Box(Modifier.weight(1f)) {
                                if (query.isEmpty()) Text(
                                    L.opencode.model.searchModelsOrProviders, fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                field()
                            }
                        }
                    }
                )
            }
            ModelPickerTabRow(
                selected = tab,
                pinnedCount = pinnedCount,
                allCount = models.size,
                customCount = customCount,
                accent = pickerEmerald,
                onSelect = {
                    tab = it
                    backend.prefs.setPickerTab(it.key)
                }
            )
            Spacer(Modifier.height(8.dp))
            error?.let { Text(it, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 6.dp)) }
            privacyError?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(vertical = 4.dp)) }
            lastBackupName?.let { backupFile ->
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = pickerEmerald.copy(alpha = 0.12f),
                    border = BorderStroke(0.75.dp, pickerEmerald.copy(alpha = 0.35f)),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(start = 10.dp, end = 4.dp, top = 4.dp, bottom = 4.dp)
                    ) {
                        Text(
                            "opencode.jsonc updated · backup saved",
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            enabled = !anyBusy,
                            onClick = {
                                configBusy = true
                                privacyError = null
                                scope.launch {
                                    val restoreResult = backend.client.restoreConfigBackup(backupFile).let { r ->
                                        if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.restoreBackup(homeDir, backupFile) else r
                                    }
                                    restoreResult
                                        .onSuccess {
                                            lastBackupName = null
                                            refreshEnvConfigState()
                                            backend.restartServer { restartErr ->
                                                if (!restartErr.isNullOrBlank()) privacyError = restartErr
                                                configBusy = false
                                            }
                                        }
                                        .onFailure { err ->
                                            privacyError = err.message ?: "Failed to restore backup"
                                            configBusy = false
                                        }
                                }
                            }
                        ) {
                            Text("Undo", fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = pickerEmerald)
                        }
                        IconButton(onClick = { lastBackupName = null }, modifier = Modifier.size(28.dp)) {
                            Icon(Icons.Outlined.Close, contentDescription = "Dismiss", modifier = Modifier.size(15.dp))
                        }
                    }
                }
            }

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

            if (loadingChat) {
                Text(L.common.loading, style = MaterialTheme.typography.labelMedium)
                androidx.compose.material3.LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 520.dp)) {
                sections.forEach { section ->
                    val isFlatPinned = tab == ModelPickerTab.PINNED
                    val isExpanded = isFlatPinned || query.isNotBlank() || sections.size == 1 || section.providerId in expandedProviders
                    if (!isFlatPinned) {
                        val quota = providerQuotas[section.providerId]
                        val quotaWindows = quota?.windows.orEmpty()
                        val providerPrivacy = privacyLevels[section.providerId] ?: PrivacyLevel.OFF
                        val canSetPrivacy = privacyAvailable && section.providerId in customProviderIds
                        val canEditProvider = section.providerId in editableIndex.providerIds
                        item(key = "h_${section.providerId}") {
                            ProviderAccordionHeader(
                                name = section.providerName,
                                count = section.models.size,
                                pinnedCount = section.pinnedCount,
                                expanded = isExpanded,
                                hasSelected = section.models.any { it.id == selected },
                                accent = pickerEmerald,
                                quotaWindows = quotaWindows,
                                balanceBadge = quota?.balanceText,
                                subtitleBadge = if (providerPrivacy != PrivacyLevel.OFF) {
                                    { PrivacyShieldBadge(providerPrivacy) }
                                } else null,
                                headerAction = if (canSetPrivacy || canEditProvider) {
                                    {
                                        ActionMenu(section.providerName, anyBusy) { dismiss ->
                                            if (canSetPrivacy) {
                                                PrivacyShieldPicker(
                                                    level = providerPrivacy,
                                                    dismiss = dismiss,
                                                    busy = anyBusy,
                                                    onSelect = { chosen ->
                                                        if (chosen == providerPrivacy || updatingPrivacyProvider != null || configBusy) return@PrivacyShieldPicker
                                                        updatingPrivacyProvider = section.providerId
                                                        privacyError = null
                                                        scope.launch {
                                                            val setResult = backend.client.setPrivacyLevel(section.providerId, chosen).let { r ->
                                                                if (r.isFailure && !isCloud) OpenCodePrivacyStore.setLevel(homeDir, section.providerId, chosen) else r
                                                            }
                                                            setResult
                                                                .onSuccess { updated ->
                                                                    privacyLevels = updated
                                                                    refreshEnvConfigState()
                                                                    backend.restartServer { restartErr ->
                                                                        if (!restartErr.isNullOrBlank()) privacyError = restartErr
                                                                        updatingPrivacyProvider = null
                                                                    }
                                                                }
                                                                .onFailure { err ->
                                                                    privacyError = err.message ?: "Failed to update privacy level"
                                                                    updatingPrivacyProvider = null
                                                                }
                                                        }
                                                    }
                                                )
                                            }
                                            if (canEditProvider) {
                                                DropdownMenuItem(
                                                    text = { Text("Edit config") },
                                                    enabled = !anyBusy,
                                                    onClick = {
                                                        dismiss()
                                                        loadConfig {
                                                            val readResult = backend.client.readConfigBlock(section.providerId).let { r ->
                                                                if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.readProviderBlock(homeDir, section.providerId) else r
                                                            }
                                                            readResult
                                                                .onSuccess { json ->
                                                                    editorTarget = ConfigEditTarget.Provider(
                                                                        providerId = section.providerId,
                                                                        displayName = section.providerName,
                                                                        initialJson = json
                                                                    )
                                                                }
                                                                .onFailure { err ->
                                                                    privacyError = err.message ?: "Failed to load provider block"
                                                                }
                                                        }
                                                    }
                                                )
                                                DropdownMenuItem(
                                                    text = { Text("Delete provider", color = DeleteDangerColor) },
                                                    enabled = !anyBusy,
                                                    onClick = {
                                                        dismiss()
                                                        deleteTarget = ConfigDeleteTarget.Provider(
                                                            providerId = section.providerId,
                                                            displayName = section.providerName,
                                                            modelCount = section.models.size
                                                        )
                                                    }
                                                )
                                            }
                                        }
                                    }
                                } else {
                                    null
                                },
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
                            val rowProviderId = m.id.substringBefore('/')
                            val rowModelId = m.id.substringAfter('/', missingDelimiterValue = "")
                            val rowQuota = if (isFlatPinned) providerQuotas[rowProviderId] else null
                            val rowQuotaWindows = rowQuota?.windows.orEmpty()
                            val rowBadge = if (rowQuotaWindows.isEmpty()) rowQuota?.balanceText else null
                            val rowPrivacy = privacyLevels[rowProviderId] ?: PrivacyLevel.OFF
                            val canEditModel = rowModelId.isNotEmpty() && m.id in editableIndex.modelKeys
                            NestedModelItem(!isFlatPinned, m.id == selected, pickerEmerald) {
                                val modelModes = agents.map { it.id }.ifEmpty { listOf("build", "plan") }
                                val modelEfforts = variants[m.id].orEmpty()
                                val profileState = ai.antigem.ui.models.rememberModelProfile(
                                    ai.antigem.domain.model.AgentKind.OPENCODE, m.id, modelEfforts
                                )
                                OpenCodeModelRow(
                                    m = m,
                                    isOn = m.id == selected,
                                    isPinned = m.id in pinnedIds,
                                    showProviderPrefix = isFlatPinned,
                                    badgeText = rowBadge,
                                    privacyLevel = rowPrivacy,
                                    quotaWindows = rowQuotaWindows,
                                    busy = anyBusy,
                                    profileControl = if (modelModes.isNotEmpty() || modelEfforts.isNotEmpty()) {
                                        {
                                            ai.antigem.ui.models.ModelDefaultsRow(
                                                state = profileState,
                                                modes = modelModes,
                                                efforts = modelEfforts,
                                                accent = pickerEmerald,
                                                enabled = !anyBusy,
                                                newChat = if (anyBusy || streaming) null else { chosen ->
                                                    val workspace = backend.currentConversation.value?.workspaceUri
                                                    beforeNewChat()
                                                    backend.startNewChat()
                                                    workspace?.removePrefix("file://")?.takeIf { it.startsWith("/") }
                                                        ?.let { backend.setWorkspaceOfNewChat(it) }
                                                    backend.pickProfile(m.id, chosen, onDismiss)
                                                }
                                            )
                                        }
                                    } else null,
                                    onEdit = if (canEditModel) {
                                        {
                                            loadConfig {
                                                val readResult = backend.client.readConfigBlock(rowProviderId, rowModelId).let { r ->
                                                    if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.readModelBlock(homeDir, rowProviderId, rowModelId) else r
                                                }
                                                readResult
                                                    .onSuccess { json ->
                                                        editorTarget = ConfigEditTarget.Model(
                                                            providerId = rowProviderId,
                                                            modelId = rowModelId,
                                                            displayName = m.displayName,
                                                            initialJson = json
                                                        )
                                                    }
                                                    .onFailure { err ->
                                                        privacyError = err.message ?: "Failed to load model block"
                                                    }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                    onDelete = if (canEditModel) {
                                        {
                                            deleteTarget = ConfigDeleteTarget.Model(
                                                providerId = rowProviderId,
                                                modelId = rowModelId,
                                                displayName = m.displayName
                                            )
                                        }
                                    } else {
                                        null
                                    },
                                    onTogglePin = { pinnedIds = backend.prefs.togglePinnedModel(m.id) },
                                    onPick = {
                                        if (!anyBusy) {
                                            backend.pickProfile(m.id, profileState.profile, onDismiss)
                                        }
                                    }
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
            TextButton(enabled = !anyBusy, onClick = { onDismiss(); onOpenSettings() }) {
                Icon(Icons.Outlined.Settings, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(L.opencode.model.connectProvidersOrAddAnOpenai, fontSize = 12.sp, fontWeight = FontWeight.Medium)
            }
        }
    }

    editorTarget?.let { target ->
        JsonBlockEditorDialog(
            target = target,
            saving = anyBusy,
            onDismiss = { if (!anyBusy) editorTarget = null },
            onSave = { editedJson, onValidationError ->
                if (configBusy || updatingPrivacyProvider != null) return@JsonBlockEditorDialog
                configBusy = true
                privacyError = null
                scope.launch {
                    val saveResult = when (target) {
                        is ConfigEditTarget.Provider -> backend.client.saveConfigBlock(
                            target.providerId, null, editedJson
                        ).let { r ->
                            if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.saveProviderBlock(homeDir, target.providerId, editedJson) else r
                        }
                        is ConfigEditTarget.Model -> backend.client.saveConfigBlock(
                            target.providerId, target.modelId, editedJson
                        ).let { r ->
                            if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.saveModelBlock(homeDir, target.providerId, target.modelId, editedJson) else r
                        }
                    }
                    saveResult
                        .onSuccess { backup ->
                            if (backup != null) lastBackupName = backup
                            editorTarget = null
                            refreshEnvConfigState()
                            backend.restartServer { restartErr ->
                                if (!restartErr.isNullOrBlank()) privacyError = restartErr
                                configBusy = false
                            }
                        }
                        .onFailure { err ->
                            onValidationError(err.message ?: "Invalid JSON")
                            configBusy = false
                        }
                }
            }
        )
    }

    deleteTarget?.let { target ->
        DeleteBlockConfirmDialog(
            target = target,
            deleting = anyBusy,
            onDismiss = { if (!anyBusy) deleteTarget = null },
            onConfirm = {
                if (configBusy || updatingPrivacyProvider != null) return@DeleteBlockConfirmDialog
                configBusy = true
                privacyError = null
                scope.launch {
                    val deleteResult = when (target) {
                        is ConfigDeleteTarget.Provider -> backend.client.deleteConfigBlock(
                            target.providerId, null
                        ).let { r ->
                            if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.deleteProviderBlock(homeDir, target.providerId) else r
                        }
                        is ConfigDeleteTarget.Model -> backend.client.deleteConfigBlock(
                            target.providerId, target.modelId
                        ).let { r ->
                            if (r.isFailure && !isCloud) OpenCodeConfigEditorStore.deleteModelBlock(homeDir, target.providerId, target.modelId) else r
                        }
                    }
                    deleteResult
                        .onSuccess { backup ->
                            if (backup != null) lastBackupName = backup
                            deleteTarget = null
                            refreshEnvConfigState()
                            backend.restartServer { restartErr ->
                                if (!restartErr.isNullOrBlank()) privacyError = restartErr
                                configBusy = false
                            }
                        }
                        .onFailure { err ->
                            privacyError = err.message ?: "Failed to delete entry"
                            deleteTarget = null
                            configBusy = false
                        }
                }
            }
        )
    }
}

private val DeleteDangerColor = Color(0xFFF43F5E)

private sealed interface ConfigEditTarget {
    val title: String
    val subtitle: String
    val initialJson: String

    data class Provider(
        val providerId: String,
        val displayName: String,
        override val initialJson: String
    ) : ConfigEditTarget {
        override val title: String get() = "Edit provider · $displayName"
        override val subtitle: String get() = "opencode.jsonc → providers.$providerId"
    }

    data class Model(
        val providerId: String,
        val modelId: String,
        val displayName: String,
        override val initialJson: String
    ) : ConfigEditTarget {
        override val title: String get() = "Edit model · $displayName"
        override val subtitle: String get() = "opencode.jsonc → providers.$providerId.models.$modelId"
    }
}

private sealed interface ConfigDeleteTarget {
    val title: String
    val body: String

    data class Provider(
        val providerId: String,
        val displayName: String,
        val modelCount: Int
    ) : ConfigDeleteTarget {
        override val title: String get() = "Delete provider \"$displayName\"?"
        override val body: String
            get() = "Removes providers.$providerId ($modelCount model${if (modelCount == 1) "" else "s"}) from opencode.jsonc and turns off any privacy route for it. A backup is saved automatically."
    }

    data class Model(
        val providerId: String,
        val modelId: String,
        val displayName: String
    ) : ConfigDeleteTarget {
        override val title: String get() = "Delete model \"$displayName\"?"
        override val body: String
            get() = "Removes providers.$providerId.models.$modelId from opencode.jsonc. A backup is saved automatically."
    }
}

@Composable
private fun CompactPickerColumn(content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalCompactModelPicker provides true) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp).padding(bottom = 10.dp).navigationBarsPadding(),
            content = content
        )
    }
}

@Composable
private fun ActionMenu(name: String, busy: Boolean, actions: @Composable (dismiss: () -> Unit) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(enabled = !busy, onClick = { open = true }, modifier = Modifier.size(48.dp)) {
            Icon(Icons.Outlined.MoreVert, "More actions for $name", Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { if (!busy) open = false }) {
            actions { open = false }
        }
    }
}

@Composable
private fun JsonBlockEditorDialog(
    target: ConfigEditTarget,
    saving: Boolean,
    onDismiss: () -> Unit,
    onSave: (editedJson: String, onValidationError: (String) -> Unit) -> Unit
) {
    var text by remember(target) { mutableStateOf(target.initialJson) }
    var errorText by remember(target) { mutableStateOf<String?>(null) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            dismissOnBackPress = !saving,
            dismissOnClickOutside = !saving
        )
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.68f))
                .clickable(enabled = !saving, onClick = onDismiss)
                .padding(horizontal = 14.dp, vertical = 24.dp)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f)),
                tonalElevation = 6.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 320.dp, max = 620.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = {}
                    )
            ) {
                Column(Modifier.fillMaxWidth().padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                target.title,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                target.subtitle,
                                fontSize = 11.sp,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(enabled = !saving, onClick = onDismiss) {
                            Icon(Icons.Outlined.Close, contentDescription = "Back")
                        }
                    }
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            errorText = null
                        },
                        enabled = !saving,
                        textStyle = TextStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f)
                    )
                    errorText?.let { err ->
                        Spacer(Modifier.height(6.dp))
                        Text(
                            err,
                            fontSize = 11.5.sp,
                            color = MaterialTheme.colorScheme.error,
                            maxLines = 3,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        TextButton(
                            enabled = !saving,
                            onClick = {
                                OpenCodeConfigEditorStore.formatJsonObject(text)
                                    .onSuccess {
                                        text = it
                                        errorText = null
                                    }
                                    .onFailure { err ->
                                        errorText = err.message ?: "Invalid JSON"
                                    }
                            }
                        ) {
                            Text("Format", fontSize = 12.5.sp)
                        }
                        Spacer(Modifier.weight(1f))
                        TextButton(enabled = !saving, onClick = onDismiss) {
                            Text("Back", fontSize = 13.sp)
                        }
                        Spacer(Modifier.width(6.dp))
                        Button(
                            enabled = !saving && text.isNotBlank(),
                            colors = ButtonDefaults.buttonColors(containerColor = OpenCodeAccent),
                            onClick = { onSave(text) { err -> errorText = err } }
                        ) {
                            if (saving) {
                                CircularProgressIndicator(
                                    strokeWidth = 2.dp,
                                    color = Color.White,
                                    modifier = Modifier.size(14.dp)
                                )
                                Spacer(Modifier.width(6.dp))
                            }
                            Text(if (saving) "Saving…" else "Save", fontSize = 13.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DeleteBlockConfirmDialog(
    target: ConfigDeleteTarget,
    deleting: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = { if (!deleting) onDismiss() },
        icon = {
            Icon(
                Icons.Outlined.Delete,
                contentDescription = null,
                tint = DeleteDangerColor
            )
        },
        title = {
            Text(target.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        },
        text = {
            Text(
                target.body,
                fontSize = 13.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f)
            )
        },
        confirmButton = {
            Button(
                enabled = !deleting,
                colors = ButtonDefaults.buttonColors(containerColor = DeleteDangerColor),
                onClick = onConfirm
            ) {
                if (deleting) {
                    CircularProgressIndicator(
                        strokeWidth = 2.dp,
                        color = Color.White,
                        modifier = Modifier.size(14.dp)
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(if (deleting) "Deleting…" else "Delete")
            }
        },
        dismissButton = {
            TextButton(enabled = !deleting, onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenCodeModelRow(
    m: AiModel,
    isOn: Boolean,
    isPinned: Boolean,
    showProviderPrefix: Boolean,
    badgeText: String? = null,
    privacyLevel: PrivacyLevel = PrivacyLevel.OFF,
    quotaWindows: List<QuotaWindowUi> = emptyList(),
    busy: Boolean,
    profileControl: (@Composable () -> Unit)? = null,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
    onTogglePin: () -> Unit,
    onPick: () -> Unit
) {
    androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isOn) pickerEmerald.copy(alpha = 0.10f) else Color.Transparent,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
            .selectable(selected = isOn, enabled = !busy, role = Role.RadioButton, onClick = onPick)
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 8.dp, end = 4.dp)) {
            Row(Modifier.heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            m.displayName,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false)
                        )
                        if (!badgeText.isNullOrBlank()) {
                            Spacer(Modifier.width(6.dp))
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = pickerEmerald.copy(alpha = 0.16f)
                            ) {
                                Text(
                                    badgeText,
                                    fontSize = 10.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = pickerEmerald,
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
                if (showProviderPrefix && privacyLevel != PrivacyLevel.OFF) {
                    Spacer(Modifier.width(4.dp))
                    PrivacyShieldBadge(level = privacyLevel)
                }
                if (m.supportsImages == true) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Image, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
                }
                if (m.supportsThinking) {
                    Spacer(Modifier.width(4.dp))
                    Icon(Icons.Outlined.Psychology, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), modifier = Modifier.size(15.dp))
                }
                if ((!isOn && profileControl != null) || onEdit != null || onDelete != null) {
                    ActionMenu(m.displayName, busy) { dismiss ->
                        if (!isOn && profileControl != null) {
                            Box(Modifier.width(256.dp).padding(horizontal = 12.dp)) {
                                profileControl()
                            }
                        }
                        if (onEdit != null) {
                            DropdownMenuItem(
                                text = { Text("Edit config") },
                                enabled = !busy,
                                onClick = { dismiss(); onEdit() }
                            )
                        }
                        if (onDelete != null) {
                            DropdownMenuItem(
                                text = { Text("Delete model", color = DeleteDangerColor) },
                                enabled = !busy,
                                onClick = { dismiss(); onDelete() }
                            )
                        }
                    }
                }
                ModelPinButton(pinned = isPinned, accent = pickerEmerald, onToggle = onTogglePin)
                if (isOn) {
                    Spacer(Modifier.width(2.dp))
                    Icon(Icons.Outlined.Check, null, tint = pickerEmerald, modifier = Modifier.size(16.dp))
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
            if (isOn && profileControl != null) {
                Box(Modifier.padding(end = 6.dp, bottom = 4.dp)) {
                    profileControl()
                }
            }
        }
    }
}

private fun privacyIcon(level: PrivacyLevel): ImageVector = when (level) {
    PrivacyLevel.OFF -> Icons.Outlined.Shield
    PrivacyLevel.BASIC -> Icons.Outlined.Shield
    PrivacyLevel.BALANCED -> Icons.Filled.VerifiedUser
    PrivacyLevel.STRICT -> Icons.Filled.Security
}

@Composable
private fun privacyColor(level: PrivacyLevel): Color = when (level) {
    PrivacyLevel.OFF -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.42f)
    PrivacyLevel.BASIC -> Color(0xFF38BDF8)
    PrivacyLevel.BALANCED -> Color(0xFFF59E0B)
    PrivacyLevel.STRICT -> Color(0xFFF43F5E)
}

@Composable
private fun PrivacyShieldBadge(level: PrivacyLevel) {
    val tint = privacyColor(level)
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(0.75.dp, tint.copy(alpha = 0.4f))
    ) {
        Text(
            "Shield · ${level.label}",
            fontSize = 11.sp,
            color = tint,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun PrivacyShieldPicker(
    dismiss: () -> Unit,
    level: PrivacyLevel,
    busy: Boolean,
    onSelect: (PrivacyLevel) -> Unit
) {
    var expanded by remember { mutableStateOf(false) }
    DropdownMenuItem(
        text = { Text("Privacy Shield (${level.label})") },
        enabled = !busy,
        trailingIcon = {
            if (busy) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
        },
        onClick = { expanded = !expanded }
    )
    if (expanded) {
        PrivacyLevel.entries.forEach { option ->
            val optionTint = privacyColor(option)
            val selectedOption = option == level
            DropdownMenuItem(
                enabled = !busy,
                leadingIcon = {
                    Icon(
                        imageVector = privacyIcon(option),
                        contentDescription = null,
                        tint = optionTint,
                        modifier = Modifier.size(18.dp)
                    )
                },
                text = {
                    Column {
                        Text(
                            option.label,
                            fontSize = 13.sp,
                            fontWeight = if (selectedOption) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selectedOption) optionTint else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            option.description,
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.58f)
                        )
                    }
                },
                trailingIcon = if (selectedOption) {
                    {
                        Icon(
                            Icons.Outlined.Check,
                            contentDescription = null,
                            tint = optionTint,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                } else {
                    null
                },
                onClick = {
                    dismiss()
                    onSelect(option)
                }
            )
        }
    }
}
