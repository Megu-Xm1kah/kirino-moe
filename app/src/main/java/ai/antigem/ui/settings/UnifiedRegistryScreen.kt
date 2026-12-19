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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.providers.UnifiedHarness
import ai.antigem.data.agent.providers.UnifiedProvider
import ai.antigem.data.agent.providers.UnifiedProviderDraft
import ai.antigem.data.agent.providers.UnifiedRegistryClient
import ai.antigem.data.agent.providers.unifiedProviderError
import ai.antigem.data.agent.providers.unifiedSameEndpoint
import ai.antigem.theme.AppColors
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Settings → Providers & Harnesses: the bridge's unified provider registry (`/api/providers`, one list every
 * harness shares) and its ACP harness list (`/api/acp/harnesses`, installed or not). Keys go one way only:
 * the screen sends one and clears it, and the bridge never returns one.
 */
@Composable
fun UnifiedRegistryScreen(prefs: FxPreferences, modifier: Modifier = Modifier) {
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
        Text("Providers & Harnesses", fontSize = 20.sp, fontWeight = FontWeight.Bold)
        Text(
            "One provider registry every harness shares, and the ACP CLIs this bridge knows.",
            fontSize = 12.5.sp, lineHeight = 17.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )

        if (loading) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                Text("Reading the bridge…", fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
        loadError?.let { message ->
            RegistryCard(border = MaterialTheme.colorScheme.error.copy(alpha = 0.35f)) {
                Text(message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { load() }) { Text("Retry") }
            }
        }
        actionError?.let { message ->
            RegistryCard(border = MaterialTheme.colorScheme.error.copy(alpha = 0.35f)) {
                Text(message, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.error)
                TextButton(onClick = { actionError = null }) { Text("Dismiss") }
            }
        }
        notice?.let { message ->
            Text(message, fontSize = 12.sp, color = AppColors.success)
            LaunchedEffect(message) {
                kotlinx.coroutines.delay(2500)
                if (notice == message) notice = null
            }
        }

        SectionHeader("Providers", providers.size) {
            TextButton(onClick = { editing = null; editorOpen = true }) {
                Icon(Icons.Outlined.Add, null, Modifier.size(17.dp))
                Spacer(Modifier.width(4.dp))
                Text("Add")
            }
        }
        if (!loading && providers.isEmpty() && loadError == null) {
            RegistryCard {
                Text("No providers yet.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Add one to let every harness use the same models and keys.",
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
        SectionHeader("ACP harnesses", harnesses.size) {
            IconButton(onClick = { load() }, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Refresh, "Refresh", Modifier.size(18.dp))
            }
        }
        if (!loading && harnesses.isEmpty() && loadError == null) {
            RegistryCard {
                Text("No ACP harnesses configured.", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    "Harnesses come from the bridge's harnesses.json.",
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
                        if (harness.installed) "Installed" else "Not installed",
                        if (harness.installed) AppColors.success else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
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
                notice = "Saved."
                load()
            }
        )
    }

    deleting?.let { provider ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${provider.label.ifBlank { provider.id }}?") },
            text = { Text("Every harness using this provider stops seeing it.") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        client.deleteProvider(provider.id)
                            .onSuccess { actionError = null; notice = "Deleted."; load() }
                            .onFailure { actionError = it.message ?: "Could not delete the provider." }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } }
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
    val onSurface = MaterialTheme.colorScheme.onSurface
    RegistryCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(provider.label.ifBlank { provider.id }, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                Text(provider.id, fontSize = 11.sp, color = onSurface.copy(alpha = 0.5f))
            }
            RegistryBadge(
                if (provider.hasKey) "Key" else "No key",
                if (provider.hasKey) AppColors.success else AppColors.warning
            )
            IconButton(onClick = onEdit, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.Edit, "Edit provider", Modifier.size(17.dp), tint = onSurface.copy(alpha = 0.6f))
            }
            IconButton(onClick = onDelete, modifier = Modifier.size(32.dp)) {
                Icon(Icons.Outlined.DeleteOutline, "Delete provider", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error.copy(alpha = 0.8f))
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
                Icon(Icons.Outlined.Hub, null, Modifier.size(20.dp), tint = AppColors.accentTeal)
                Spacer(Modifier.width(8.dp))
                Text(
                    if (provider == null) "Add provider" else "Edit provider",
                    fontSize = 17.sp, fontWeight = FontWeight.Bold
                )
            }
            OutlinedTextField(
                value = id, onValueChange = { id = it; formError = null },
                label = { Text("ID") }, singleLine = true,
                enabled = provider == null,
                supportingText = { Text("Letters, digits, '.', '_' or '-' (it is the config key).", fontSize = 10.5.sp) },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = label, onValueChange = { label = it; formError = null },
                label = { Text("Label") }, singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = baseUrl, onValueChange = { baseUrl = it; formError = null },
                label = { Text("Base URL") }, singleLine = true,
                placeholder = { Text("https://api.example.com/v1") },
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = models, onValueChange = { models = it; formError = null },
                label = { Text("Models (comma-separated)") }, minLines = 2, maxLines = 4,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = apiKey, onValueChange = { apiKey = it },
                label = { Text("API key") }, singleLine = true,
                placeholder = {
                    Text(
                        when {
                            provider == null -> "Optional"
                            endpointChanged -> "Required: the base URL changed"
                            else -> "Leave blank to keep the saved key"
                        }
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                modifier = Modifier.fillMaxWidth()
            )
            if (endpointChanged) {
                Text(
                    "Changing the base URL clears the saved API key unless you enter a replacement here.",
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.error
                )
            }
            Text(
                "Sent once to the bridge; it is never shown again.",
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
            formError?.let { message ->
                Text(message, fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { if (!saving) onDismiss() }) { Text("Cancel") }
                Button(
                    enabled = !saving,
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
                                    formError = it.message ?: "Could not save the provider."
                                    saving = false
                                }
                        }
                    }
                ) {
                    if (saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp) else Text("Save")
                }
            }
        }
    }
}
