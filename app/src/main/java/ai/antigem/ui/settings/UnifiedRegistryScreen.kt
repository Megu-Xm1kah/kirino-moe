package ai.antigem.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Refresh
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.providers.RegistryBridge
import ai.antigem.data.agent.providers.UnifiedHarness
import ai.antigem.data.agent.providers.UnifiedProvider
import ai.antigem.data.agent.providers.UnifiedProviderDraft
import ai.antigem.data.agent.providers.UnifiedRegistryClient
import ai.antigem.data.agent.providers.unifiedProviderError
import ai.antigem.data.agent.providers.unifiedSameEndpoint
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.settings.search.searchableSetting
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Settings → Providers & Harnesses: the bridge's unified provider registry (`/api/providers`, one list every
 * harness shares) and its ACP harness list (`/api/acp/harnesses`, installed or not). Keys go one way only:
 * the screen sends one and clears it, and the bridge never returns one.
 */
@Composable
fun UnifiedRegistryScreen(prefs: RegistryBridge, modifier: Modifier = Modifier) {
    val windowColors = LocalWindowColors.current
    val client = remember(prefs) { UnifiedRegistryClient(prefs) }
    val scope = rememberCoroutineScope()
    var providers by remember { mutableStateOf<List<UnifiedProvider>>(emptyList()) }
    var harnesses by remember { mutableStateOf<List<UnifiedHarness>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    // a load error and a save/delete error are separate: a refresh never erases what an action reported
    var loadError by remember { mutableStateOf<String?>(null) }
    var actionError by remember { mutableStateOf<String?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var loadJob by remember { mutableStateOf<Job?>(null) }
    var editorOpen by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<UnifiedProvider?>(null) }
    var deleting by remember { mutableStateOf<UnifiedProvider?>(null) }

    fun load() {
        // a newer load supersedes the older one: its results must never land afterwards
        loadJob?.cancel()
        loadJob = scope.launch {
            loading = true
            loadError = null
            val providersResult = client.listProviders()
            val harnessesResult = client.listHarnesses()
            if (!isActive) return@launch
            providersResult.onSuccess { providers = it }
            harnessesResult.onSuccess { harnesses = it }
            loadError = providersResult.exceptionOrNull()?.message ?: harnessesResult.exceptionOrNull()?.message
            loading = false
        }
    }

    LaunchedEffect(Unit) { load() }

    Column(
        modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(L.settings.dialog.providersHarnesses, fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            L.settings.dialog.providersHarnessesSubtitle,
            fontSize = 12.5.sp, lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text(L.settings.unifiedRegistry.readingTheBridge, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
        loadError?.let { message ->
            RegistryCard(border = MaterialTheme.colorScheme.error.copy(alpha = 0.35f)) {
                Text(message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { load() }) { Text(L.common.retry) }
            }
        }
        actionError?.let { message ->
            RegistryCard(border = MaterialTheme.colorScheme.error.copy(alpha = 0.35f)) {
                Text(message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { actionError = null }) { Text(L.common.dismiss) }
            }
        }
        notice?.let { message ->
            Text(message, fontSize = 12.sp, color = windowColors.success)
            LaunchedEffect(message) {
                kotlinx.coroutines.delay(2500)
                if (notice == message) notice = null
            }
        }

        SectionHeader(L.settings.unifiedRegistry.providers, providers.size) {
            TextButton(
                onClick = { editing = null; editorOpen = true },
                modifier = Modifier.searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.common.add)
            ) {
                Icon(Icons.Outlined.Add, null, Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text(L.common.add)
            }
        }
        if (!loading && providers.isEmpty() && loadError == null) {
            RegistryCard {
                Text(L.settings.unifiedRegistry.noProvidersYet, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    L.settings.unifiedRegistry.noProvidersHint,
                    fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
        providers.forEach { provider ->
            ProviderCard(
                provider = provider,
                onEdit = { editing = provider; editorOpen = true },
                onDelete = { deleting = provider }
            )
        }

        Spacer(Modifier.height(4.dp))
        SectionHeader(L.settings.unifiedRegistry.acpHarnesses, harnesses.size) {
            IconButton(
                onClick = { load() },
                modifier = Modifier.size(32.dp).searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.common.refresh)
            ) {
                Icon(Icons.Outlined.Refresh, L.common.refresh, Modifier.size(18.dp))
            }
        }
        if (!loading && harnesses.isEmpty() && loadError == null) {
            RegistryCard {
                Text(L.settings.unifiedRegistry.noHarnesses, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    L.settings.unifiedRegistry.harnessesHint,
                    fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
        }
        harnesses.forEach { harness ->
            RegistryCard {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(harness.name.ifBlank { harness.id }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(harness.id, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
                    }
                    RegistryBadge(
                        if (harness.installed) L.common.installed else L.common.notInstalled,
                        if (harness.installed) windowColors.success else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                    )
                }
            }
        }
    }

    if (editorOpen) {
        ProviderEditorSheet(
            provider = editing,
            client = client,
            onDismiss = { editorOpen = false },
            onSaved = {
                editorOpen = false
                notice = L.settings.unifiedRegistry.saved
                load()
            }
        )
    }

    deleting?.let { provider ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(L.settings.unifiedRegistry.deleteProvider(provider.label.ifBlank { provider.id })) },
            text = { Text(L.settings.unifiedRegistry.deleteProviderHint) },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        client.deleteProvider(provider.id)
                            .onSuccess { actionError = null; notice = L.settings.unifiedRegistry.deleted; load() }
                            .onFailure { actionError = it.message ?: L.settings.unifiedRegistry.couldNotDelete }
                    }
                }) { Text(L.common.delete) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text(L.common.cancel) } }
        )
    }
}

@Composable
private fun SectionHeader(title: String, count: Int, trailing: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            title, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface
        )
        if (count > 0) {
            Spacer(Modifier.width(6.dp))
            Text(
                count.toString(), fontSize = 11.sp, fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
            )
        }
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

@Composable
private fun RegistryCard(
    border: androidx.compose.ui.graphics.Color? = null,
    content: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(14.dp)
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .then(
                if (border != null) {
                    Modifier.border(androidx.compose.foundation.BorderStroke(1.dp, border), shape)
                } else Modifier
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        content = content
    )
}

@Composable
private fun RegistryBadge(text: String, color: androidx.compose.ui.graphics.Color) {
    Row(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(text, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = color)
    }
}

@Composable
private fun ProviderCard(provider: UnifiedProvider, onEdit: () -> Unit, onDelete: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    RegistryCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(provider.label.ifBlank { provider.id }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(provider.id, fontSize = 11.sp, color = onSurface.copy(alpha = 0.5f))
            }
            RegistryBadge(
                if (provider.hasKey) L.settings.unifiedRegistry.hasKey else L.settings.unifiedRegistry.noKey,
                if (provider.hasKey) windowColors.success else windowColors.warning
            )
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Edit, L.settings.unifiedRegistry.editProvider, Modifier.size(17.dp), tint = onSurface.copy(alpha = 0.6f))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.DeleteOutline, L.settings.unifiedRegistry.deleteProviderAction, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f))
            }
        }
        if (provider.baseUrl.isNotBlank()) {
            Text(
                provider.baseUrl, fontSize = 11.5.sp, color = onSurface.copy(alpha = 0.55f),
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (provider.models.isNotEmpty()) {
            Text(
                provider.models.joinToString(", "), fontSize = 11.sp, color = onSurface.copy(alpha = 0.45f),
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ProviderEditorSheet(
    provider: UnifiedProvider?,
    client: UnifiedRegistryClient,
    onDismiss: () -> Unit,
    onSaved: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    var id by remember(provider) { mutableStateOf(provider?.id.orEmpty()) }
    var label by remember(provider) { mutableStateOf(provider?.label.orEmpty()) }
    var baseUrl by remember(provider) { mutableStateOf(provider?.baseUrl.orEmpty()) }
    var models by remember(provider) { mutableStateOf(provider?.models?.joinToString(", ").orEmpty()) }
    // never prefilled: the bridge does not return a key, and a blank one keeps the saved key
    var apiKey by remember(provider) { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var formError by remember { mutableStateOf<String?>(null) }
    // Go's registry drops a saved key when the endpoint changes: warn before the save, not after
    val endpointChanged = provider != null && !unifiedSameEndpoint(baseUrl, provider.baseUrl)

    ModalBottomSheet(
        onDismissRequest = { if (!saving) onDismiss() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp)
                .padding(bottom = 18.dp)
                .navigationBarsPadding(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Hub, null, Modifier.size(20.dp), tint = windowColors.accentTeal)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (provider == null) L.settings.unifiedRegistry.addProvider else L.settings.unifiedRegistry.editProvider,
                    fontSize = 17.sp, fontWeight = FontWeight.Bold
                )
            }
            OutlinedTextField(
                value = id, onValueChange = { id = it; formError = null },
                label = { Text(L.settings.unifiedRegistry.providerId) }, singleLine = true,
                enabled = provider == null,
                supportingText = { Text(L.settings.unifiedRegistry.providerIdHint, fontSize = 10.5.sp) },
                modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.settings.unifiedRegistry.providerId)
            )
            OutlinedTextField(
                value = label, onValueChange = { label = it; formError = null },
                label = { Text(L.settings.unifiedRegistry.label) }, singleLine = true,
                modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.settings.unifiedRegistry.label)
            )
            OutlinedTextField(
                value = baseUrl, onValueChange = { baseUrl = it; formError = null },
                label = { Text(L.settings.unifiedRegistry.baseUrl) }, singleLine = true,
                placeholder = { Text(L.settings.unifiedRegistry.baseUrlPlaceholder) },
                modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.settings.unifiedRegistry.baseUrl)
            )
            OutlinedTextField(
                value = models, onValueChange = { models = it; formError = null },
                label = { Text(L.settings.unifiedRegistry.models) }, minLines = 2, maxLines = 4,
                modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.settings.unifiedRegistry.models)
            )
            OutlinedTextField(
                value = apiKey, onValueChange = { apiKey = it },
                label = { Text(L.common.apiKey) }, singleLine = true,
                placeholder = {
                    Text(
                        when {
                            provider == null -> L.common.optional
                            endpointChanged -> L.settings.unifiedRegistry.keyRequired
                            else -> L.settings.unifiedRegistry.keyKeep
                        }
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth().searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.common.apiKey)
            )
            if (endpointChanged) {
                Text(
                    L.settings.unifiedRegistry.keyEndpointChanged,
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                L.settings.unifiedRegistry.keySentOnce,
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
            formError?.let { message ->
                Text(message, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { if (!saving) onDismiss() }) { Text(L.common.cancel) }
                Button(
                    enabled = !saving,
                    modifier = Modifier.searchableSetting(SettingsSection.UNIFIED_REGISTRY, L.common.save),
                    onClick = {
                        val draft = UnifiedProviderDraft(
                            id = id,
                            label = label,
                            baseUrl = baseUrl,
                            models = models.split(',', '\n').map { it.trim() }.filter { it.isNotEmpty() },
                            apiKey = apiKey
                        )
                        unifiedProviderError(draft)?.let { formError = it; return@Button }
                        // sent once: cleared on every submission, so a failed save never keeps the key around
                        apiKey = ""
                        scope.launch {
                            saving = true
                            client.upsertProvider(draft)
                                .onSuccess {
                                    saving = false
                                    onSaved()
                                }
                                .onFailure {
                                    formError = it.message ?: L.settings.unifiedRegistry.couldNotSave
                                    saving = false
                                }
                        }
                    }
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text(L.common.save)
                }
            }
        }
    }
}
