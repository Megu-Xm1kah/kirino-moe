package ai.antigem.ui.codex

import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Refresh
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.text.KeyboardOptions
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexConfigProvider
import ai.antigem.data.agent.codex.CodexProvider
import ai.antigem.data.agent.codex.CodexProviderModel
import ai.antigem.data.agent.codex.CodexProviderTestResult
import ai.antigem.data.agent.codex.effortLabel
import ai.antigem.data.agent.codex.sizeLabel
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.CodexAccent
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import kotlinx.coroutines.launch
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/** Reasoning efforts Codex knows, least first. */
private val EFFORTS = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

/** A starting point for a popular endpoint; everything stays editable (and testable) in the editor. */
private class Preset(val label: String, val note: String, val provider: CodexProvider)

private val PRESETS get() = listOf(
    Preset("Sail", L.codex.providers.presetSail, CodexProvider(name = "Sail", base_url = "https://api.sailresearch.com/v1")),
    Preset("OpenRouter", L.codex.providers.presetOpenrouter, CodexProvider(name = "OpenRouter", base_url = "https://openrouter.ai/api/v1")),
    Preset("Ollama", L.codex.providers.presetOllama, CodexProvider(name = "Ollama", base_url = "http://127.0.0.1:11434/v1")),
    Preset("LM Studio", L.codex.providers.presetLmStudio, CodexProvider(name = "LM Studio", base_url = "http://127.0.0.1:1234/v1")),
    Preset(L.codex.providers.custom, L.codex.providers.presetCustom, CodexProvider())
)

private fun toast(context: android.content.Context, msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()

/**
 * Settings → Codex → Custom providers: OpenAI Responses-compatible APIs whose models show up in the Codex model
 * picker next to ChatGPT's. A chat on one runs with that provider's endpoint, key and model sizes (the bridge passes
 * them to Codex per chat); config.toml, the ChatGPT login and other chats are not changed.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CodexProvidersPage(backend: CodexChatBackend) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val providers by backend.providers.collectAsState()
    var configProviders by remember { mutableStateOf<List<CodexConfigProvider>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Pair<CodexProvider, String?>?>(null) }
    var toDelete by remember { mutableStateOf<CodexProvider?>(null) }
    var saved by remember { mutableStateOf<CodexProvider?>(null) }
    var restarting by remember { mutableStateOf(false) }
    var importing by remember { mutableStateOf<String?>(null) }
    val testing = remember { mutableStateMapOf<String, Boolean>() }
    val results = remember { mutableStateMapOf<String, CodexProviderTestResult>() }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)

    suspend fun reload() {
        loading = true
        backend.client.providers(detect = true).onSuccess { r ->
            if (r.success) configProviders = r.config_providers.orEmpty()
        }
        backend.refreshProviders()
        loading = false
    }
    LaunchedEffect(Unit) { reload() }
    val scope = androidx.compose.runtime.rememberCoroutineScope()

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(L.codex.providers.otherOpenaiCompatibleApis, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Text(L.codex.providers.pageSubtitle, fontSize = 11.5.sp, lineHeight = 15.sp, color = muted)
            }
            if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = CodexAccent)
            else IconButton(onClick = { scope.launch { reload() } }) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
        }

        // ---- providers set up by hand in config.toml
        configProviders.filter { !it.imported }.forEach { cp ->
            Surface(shape = RoundedCornerShape(12.dp), color = windowColors.warning.copy(alpha = 0.1f), border = BorderStroke(1.dp, windowColors.warning.copy(alpha = 0.4f))) {
                Column(Modifier.padding(12.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(L.codex.providers.configTomlHasProviderName(cp.name), fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    if (cp.base_url.isNotBlank()) Text(cp.base_url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = muted)
                    if (cp.default) Text(L.codex.providers.itIsCodexsDefault, fontSize = 11.5.sp, color = muted)
                    Text(L.codex.providers.importNote, fontSize = 11.sp, color = muted)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        val busy = importing != null
                        fun runImport(chatgpt: Boolean) {
                            importing = cp.id
                            backend.importConfigProvider(cp.id, chatgpt) { r ->
                                importing = null
                                val name = r.provider?.name ?: cp.name
                                toast(context, when {
                                    !r.success -> r.error ?: L.codex.providers.failed
                                    r.warning != null -> r.warning
                                    r.needs_key -> L.codex.providers.importedNameNeedsKey(name)
                                    else -> L.codex.providers.importedName(name)
                                })
                                scope.launch { reload() }
                                if (r.success && r.needs_key) r.provider?.let { editing = it to null }
                            }
                        }
                        TextButton(enabled = !busy, onClick = { runImport(false) }) {
                            Text(if (importing == cp.id) L.codex.providers.importing else L.codex.providers.importIt, color = CodexAccent)
                        }
                        if (cp.default) TextButton(enabled = !busy, onClick = { runImport(true) }) {
                            Text(L.codex.providers.importAndUseChatgpt, color = CodexAccent)
                        }
                    }
                }
            }
        }

        // ---- quick start
        Text(
            L.codex.providers.addAProvider, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp,
            modifier = Modifier.searchableSetting(
                SettingsSection.CODEX_PAGE, L.codex.providers.addAProvider, keywords = "openrouter deepseek ollama api endpoint", page = "PROVIDERS"
            )
        )
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            PRESETS.forEach { preset ->
                OutlinedButton(onClick = { editing = preset.provider to preset.note }) { Text("+ ${preset.label}") }
            }
        }

        if (providers.isEmpty() && !loading) {
            ClaudeCard {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(L.codex.providers.noCustomProvidersYet, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    Text(L.codex.providers.pickAPresetOrAddYourOwn, fontSize = 11.5.sp, color = muted)
                }
            }
        }

        providers.forEach { p ->
            ProviderCard(
                p = p,
                testing = testing[p.id] == true,
                result = results[p.id],
                onEdit = { editing = p to null },
                onDelete = { toDelete = p },
                onTest = {
                    testing[p.id] = true
                    results.remove(p.id)
                    backend.testProvider(p, p.models.firstOrNull()?.id.orEmpty()) { res ->
                        testing[p.id] = false
                        results[p.id] = res
                    }
                }
            )
        }
    }

    editing?.let { (p, note) ->
        ProviderEditor(p, backend, note = note, onDismiss = { editing = null }) { toSave, done ->
            backend.saveProvider(toSave) { err ->
                done(err)
                if (err == null) {
                    editing = null
                    results.remove(toSave.id)
                    // open chats keep the settings they were loaded with
                    if (toSave.id.isNotBlank()) saved = toSave
                }
            }
        }
    }

    saved?.let { p ->
        AlertDialog(
            onDismissRequest = { saved = null },
            title = { Text(L.codex.providers.savedName(p.name), fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(L.codex.providers.savedBody, fontSize = 13.5.sp)
                    Text(L.codex.providers.restartEndsReplies, fontSize = 12.sp, color = muted)
                }
            },
            confirmButton = {
                TextButton(enabled = !restarting, onClick = {
                    restarting = true
                    backend.restartServer { err ->
                        restarting = false
                        saved = null
                        toast(context, err?.let { L.codex.settings.restartFailedValue(it) } ?: L.codex.settings.codexRestarted)
                    }
                }) { Text(if (restarting) L.common.restarting else L.codex.providers.restartCodexNow, color = CodexAccent) }
            },
            dismissButton = { TextButton(onClick = { saved = null }) { Text(L.common.later) } }
        )
    }

    toDelete?.let { p ->
        AlertDialog(
            onDismissRequest = { toDelete = null },
            title = { Text(L.codex.providers.removeName(p.name), fontWeight = FontWeight.Bold) },
            text = { Text(L.codex.providers.removeBody, fontSize = 13.5.sp) },
            confirmButton = {
                TextButton(onClick = {
                    backend.deleteProvider(p.id) { err -> err?.let { toast(context, it) } }
                    toDelete = null
                }) { Text(L.common.remove, color = windowColors.danger) }
            },
            dismissButton = { TextButton(onClick = { toDelete = null }) { Text(L.common.cancel) } }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderCard(
    p: CodexProvider,
    testing: Boolean,
    result: CodexProviderTestResult?,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onTest: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    var expanded by remember(p.id) { mutableStateOf(false) }
    ClaudeCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(p.name, fontWeight = FontWeight.Bold, fontSize = 14.5.sp)
                Text(p.base_url, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, L.common.edit) }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, L.common.remove, tint = windowColors.danger.copy(alpha = 0.8f)) }
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when {
                p.api_key_hint != null -> Badge(L.codex.providers.keyValue(p.api_key_hint))
                p.env_key.isNotBlank() -> Badge(L.codex.providers.keyFromValue(p.env_key))
                else -> Badge(L.codex.providers.noKey)
            }
            if (p.headers.isNotEmpty()) Badge(L.codex.providers.countHeaders(p.headers.size))
            if (p.official_client) Badge(L.codex.providers.officialClientBadge)
            if (p.query_params.isNotEmpty()) Badge("?" + p.query_params.keys.joinToString("&"))
            if (p.max_retries < 0) Badge(L.codex.providers.noRetries) else if (p.max_retries > 0) Badge(L.codex.providers.retriesValue(p.max_retries))
            if (p.config_id.isNotBlank()) Badge(L.codex.providers.fromConfigToml)
        }
        Spacer(Modifier.size(8.dp))
        Text(L.codex.providers.modelsCount(p.models.size), fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
        if (p.models.isEmpty()) Text(L.codex.providers.noneYetOpenEditToAdd, fontSize = 11.5.sp, color = windowColors.warning)
        (if (expanded) p.models else p.models.take(5)).forEach { m ->
            Column(Modifier.padding(vertical = 3.dp)) {
                Text(m.name?.takeIf { it.isNotBlank() } ?: m.id, fontSize = 13.sp)
                Text(
                    listOfNotNull(m.id.takeIf { !m.name.isNullOrBlank() }, m.sizeLabel(p) ?: L.codex.providers.contextUnknown, m.effortLabel(), L.codex.providers.images.takeIf { m.images }).joinToString(" · "),
                    fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted
                )
            }
        }
        if (p.models.size > 5) {
            TextButton(onClick = { expanded = !expanded }) {
                Text(if (expanded) L.codex.providers.showFewer else L.codex.providers.showAllCount(p.models.size), color = CodexAccent, fontSize = 12.sp)
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(enabled = !testing && p.models.isNotEmpty(), onClick = onTest) {
                Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(16.dp), tint = CodexAccent)
                Spacer(Modifier.width(6.dp))
                Text(L.codex.providers.testConnection, color = CodexAccent)
            }
            if (testing) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = CodexAccent)
        }
        result?.let { TestResultView(it) }
    }
}

@Composable
private fun Badge(text: String) {
    Text(
        text, fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
        modifier = Modifier.clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)).padding(horizontal = 7.dp, vertical = 3.dp)
    )
}

@Composable
private fun TestResultView(r: CodexProviderTestResult) {
    val windowColors = LocalWindowColors.current
    val color = if (r.ok) windowColors.success else windowColors.danger
    Surface(shape = RoundedCornerShape(10.dp), color = color.copy(alpha = 0.1f), border = BorderStroke(1.dp, color.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(10.dp), verticalAlignment = Alignment.Top) {
            Icon(if (r.ok) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline, null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                if (r.ok) {
                    Text(L.codex.providers.connectedLatency(r.latency_ms), fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                    Text(L.codex.providers.modelAnswered(r.model, r.reply.take(60).ifBlank { "…" }), fontSize = 11.5.sp)
                } else {
                    Text(L.codex.providers.connectionFailed, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                    Text(r.error, fontSize = 11.5.sp)
                    if (r.hint.isNotBlank()) Text(r.hint, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f))
                }
                if (r.url.isNotBlank()) Text(r.url, fontSize = 10.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f))
            }
        }
    }
}

// ---------------------------------------------------------------- editor

/** "128k" / "1.5m" / "200000" → tokens; blank → 0; null when it is not a number. */
private fun parseTokens(text: String): Long? {
    val t = text.trim().lowercase().replace(",", "").replace("_", "")
    if (t.isEmpty()) return 0
    val mult = when {
        t.endsWith("m") -> 1_000_000.0
        t.endsWith("k") -> 1000.0
        else -> 1.0
    }
    val n = t.trimEnd('k', 'm').toDoubleOrNull() ?: return null
    return (n * mult).toLong().takeIf { it >= 0 }
}

private fun pairsText(m: Map<String, String>, sep: String) = m.entries.joinToString("\n") { "${it.key}$sep${it.value}" }

/** "name<separator>value" lines → a map, or the first line that is not like that. */
private fun parsePairs(text: String, separator: Char): Pair<Map<String, String>, String?> {
    val out = linkedMapOf<String, String>()
    text.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { line ->
        val i = line.indexOf(separator)
        if (i <= 0) return emptyMap<String, String>() to L.codex.providers.lineIsNotValid(line)
        out[line.substring(0, i).trim()] = line.substring(i + 1).trim()
    }
    return out to null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderEditor(
    initial: CodexProvider,
    backend: CodexChatBackend,
    note: String?,
    onDismiss: () -> Unit,
    onSave: (CodexProvider, (String?) -> Unit) -> Unit
) {
    val windowColors = LocalWindowColors.current
    val isNew = initial.id.isBlank()
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    var name by remember { mutableStateOf(initial.name) }
    var baseUrl by remember { mutableStateOf(initial.base_url) }
    var key by remember { mutableStateOf("") }
    var envKey by remember { mutableStateOf(initial.env_key) }
    var models by remember { mutableStateOf(initial.models) }
    var headers by remember { mutableStateOf(pairsText(initial.headers, ": ")) }
    var query by remember { mutableStateOf(pairsText(initial.query_params, "=")) }
    var officialClient by remember { mutableStateOf(initial.official_client) }
    // blank = Codex's default, 0 = never retry, 1..10
    var retriesText by remember { mutableStateOf(if (initial.max_retries > 0) initial.max_retries.toString() else if (initial.max_retries < 0) "0" else "") }
    var idleText by remember { mutableStateOf(if (initial.idle_timeout_sec > 0) initial.idle_timeout_sec.toString() else "") }
    var defaultCtxText by remember { mutableStateOf(if (initial.default_context > 0) initial.default_context.toString() else "") }
    var newModel by remember { mutableStateOf("") }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<CodexProviderTestResult?>(null) }
    var fetching by remember { mutableStateOf(false) }
    var fetched by remember { mutableStateOf<List<CodexProviderModel>?>(null) }
    var fetchError by remember { mutableStateOf<String?>(null) }
    var editingModel by remember { mutableStateOf<CodexProviderModel?>(null) }
    val draft = initial.copy(default_context = parseTokens(defaultCtxText) ?: 0)

    /** The provider as the form shows it, or the first problem with it. */
    fun build(): Pair<CodexProvider?, String?> {
        val (h, hErr) = parsePairs(headers, ':')
        if (hErr != null) return null to hErr
        val (q, qErr) = parsePairs(query, '=')
        if (qErr != null) return null to qErr
        val retriesRaw = retriesText.trim().toIntOrNull()
        if (retriesText.isNotBlank() && (retriesRaw == null || retriesRaw !in 0..10)) return null to L.codex.providers.retriesMustBe0To10
        val retries = when {
            retriesText.isBlank() -> 0
            retriesRaw == 0 -> -1
            else -> retriesRaw ?: 0
        }
        val idle = if (idleText.isBlank()) 0 else idleText.trim().toIntOrNull() ?: return null to L.codex.providers.theTimeoutMustBeANumber
        val defCtx = parseTokens(defaultCtxText) ?: return null to L.codex.providers.theContextWindowMustBeANumber
        return initial.copy(
            name = name.trim(), base_url = baseUrl.trim(), api_key = key.trim().ifBlank { null }, env_key = envKey.trim(),
            headers = h, query_params = q, official_client = officialClient, max_retries = retries, idle_timeout_sec = idle, default_context = defCtx, models = models
        ) to null
    }

    fun runTest(model: String) {
        val (p, err) = build()
        if (p == null) {
            testResult = CodexProviderTestResult(error = err.orEmpty())
            return
        }
        testing = true
        testResult = null
        backend.testProvider(p, model) { res ->
            testing = false
            testResult = res
        }
    }

    fun runFetch() {
        val (p, err) = build()
        if (p == null) {
            error = err
            return
        }
        error = null
        fetchError = null
        fetching = true
        backend.fetchProviderModels(p) { out ->
            fetching = false
            if (out.success && out.models.isNotEmpty()) fetched = out.models else fetchError = out.error ?: L.codex.providers.theEndpointListedNoModels
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, L.common.close) }
                    Text(if (isNew) L.codex.providers.addProvider else L.codex.providers.editName(initial.name), fontWeight = FontWeight.Bold, fontSize = 17.sp, modifier = Modifier.weight(1f))
                    TextButton(
                        enabled = !saving && name.isNotBlank() && baseUrl.isNotBlank(),
                        onClick = {
                            val (p, err) = build()
                            if (p == null) {
                                error = err
                                return@TextButton
                            }
                            saving = true
                            error = null
                            onSave(p) { e ->
                                saving = false
                                error = e
                            }
                        }
                    ) { Text(if (saving) L.common.saving else L.common.save, color = CodexAccent, fontWeight = FontWeight.Bold) }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    note?.let { Text(it, fontSize = 12.sp, color = muted) }
                    error?.let { Text(it, fontSize = 12.5.sp, color = windowColors.danger, fontWeight = FontWeight.SemiBold) }

                    // ---- connection
                    EditorSection(L.codex.providers.connection, L.codex.providers.whereCodexSendsRequests) {
                        OutlinedTextField(name, { name = it }, label = { Text(L.common.name) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                        OutlinedTextField(
                            baseUrl, { baseUrl = it }, label = { Text(L.codex.providers.baseUrl) }, singleLine = true,
                            placeholder = { Text("https://api.example.com/v1") }, modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                            supportingText = { Text(L.codex.providers.codexCallsBaseUrlResponses) }
                        )
                        OutlinedTextField(
                            key, { key = it }, label = { Text(L.common.apiKey) }, singleLine = true,
                            placeholder = { Text(if (initial.api_key_hint != null) L.codex.providers.keyUnchanged(initial.api_key_hint) else "sk-…") },
                            visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text(L.codex.providers.leaveTheKeyEmptyForALocalServer) }
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(enabled = !testing && baseUrl.isNotBlank(), onClick = { runTest(models.firstOrNull()?.id ?: newModel.trim()) }) {
                                Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(L.codex.providers.testConnection)
                            }
                            Spacer(Modifier.width(10.dp))
                            if (testing) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = CodexAccent)
                        }
                        Text(L.codex.providers.sendsOneShortMessageTo(models.firstOrNull()?.id ?: newModel.trim().ifBlank { L.codex.providers.theFirstModel }), fontSize = 11.sp, color = muted)
                        testResult?.let { TestResultView(it) }
                    }

                    // ---- models
                    EditorSection(L.codex.providers.modelsCount(models.size), L.codex.providers.modelsSectionSubtitle) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedButton(enabled = !fetching && baseUrl.isNotBlank(), onClick = { runFetch() }) {
                                Icon(Icons.Outlined.CloudDownload, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(L.codex.providers.fetchFromTheEndpoint)
                            }
                            Spacer(Modifier.width(10.dp))
                            if (fetching) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = CodexAccent)
                        }
                        Text(L.codex.providers.fetchNote, fontSize = 11.sp, color = muted)
                        fetchError?.let { msg ->
                            Surface(shape = RoundedCornerShape(10.dp), color = windowColors.danger.copy(alpha = 0.1f), border = BorderStroke(1.dp, windowColors.danger.copy(alpha = 0.35f)), modifier = Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(L.codex.providers.couldNotFetchTheModels, fontWeight = FontWeight.SemiBold, fontSize = 12.5.sp)
                                    Text(msg, fontSize = 11.5.sp)
                                }
                            }
                        }
                        models.forEach { m ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).clickable { editingModel = m }.padding(vertical = 4.dp)) {
                                    Text(m.name?.takeIf { it.isNotBlank() } ?: m.id, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    val size = m.sizeLabel(draft)
                                    Text(
                                        listOfNotNull(m.id.takeIf { !m.name.isNullOrBlank() }, size ?: L.codex.providers.contextUnknownTapToSet, m.effortLabel(), L.codex.providers.images.takeIf { m.images }).joinToString(" · "),
                                        fontSize = 10.5.sp, fontFamily = FontFamily.Monospace,
                                        color = if (size != null) muted else windowColors.warning, maxLines = 2, overflow = TextOverflow.Ellipsis
                                    )
                                }
                                TextButton(enabled = !testing, onClick = { runTest(m.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                                    Text(L.codex.providers.test, color = CodexAccent, fontSize = 12.sp)
                                }
                                IconButton(onClick = { editingModel = m }, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)) { Icon(Icons.Outlined.Edit, L.codex.providers.editModel, Modifier.size(16.dp)) }
                                IconButton(onClick = { models = models - m }, modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(32.dp)) { Icon(Icons.Outlined.Close, L.codex.providers.removeModel, Modifier.size(16.dp)) }
                            }
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            OutlinedTextField(
                                value = newModel, onValueChange = { newModel = it }, singleLine = true, modifier = Modifier.weight(1f),
                                placeholder = { Text(L.codex.providers.modelIdPlaceholder, fontSize = 12.sp) },
                                textStyle = MaterialTheme.typography.bodySmall
                            )
                            IconButton(
                                enabled = newModel.isNotBlank() && newModel.none { it.isWhitespace() } && models.none { it.id == newModel.trim() },
                                onClick = {
                                    models = models + CodexProviderModel(newModel.trim())
                                    newModel = ""
                                }
                            ) { Icon(Icons.Outlined.Add, L.codex.providers.addModel, tint = CodexAccent) }
                        }
                    }

                    // ---- advanced
                    EditorSection(L.codex.providers.advanced, L.codex.providers.advancedSubtitle) {
                        OutlinedTextField(
                            defaultCtxText, { defaultCtxText = it }, label = { Text(L.codex.providers.contextWindowOfModelsWithoutOne) }, singleLine = true,
                            isError = parseTokens(defaultCtxText) == null, placeholder = { Text(L.codex.providers.defaultContextPlaceholder) }, modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            headers, { headers = it }, label = { Text(L.codex.providers.headersOnePerLine) }, minLines = 2, maxLines = 6,
                            placeholder = { Text("HTTP-Referer: https://example.com\nX-Title: Kirino") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth()
                        )
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.toggleRowSemantics(officialClient, { officialClient = it })) {
                            Column(Modifier.weight(1f)) {
                                Text(L.codex.providers.officialClient, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                                Text(L.codex.providers.officialClientNote, fontSize = 11.sp, color = muted)
                            }
                            Switch(checked = officialClient, onCheckedChange = { officialClient = it }, colors = SwitchDefaults.colors(checkedTrackColor = CodexAccent), modifier = Modifier.mergedIntoRow())
                        }
                        OutlinedTextField(
                            query, { query = it }, label = { Text(L.codex.providers.queryParametersOnePerLine) }, minLines = 1, maxLines = 4,
                            placeholder = { Text("api-version=2025-04-01-preview") },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace), modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            envKey, { envKey = it.filter { c -> c.isLetterOrDigit() || c == '_' } }, label = { Text(L.codex.providers.keyFromAnEnvironmentVariable) }, singleLine = true,
                            placeholder = { Text("SAIL_API_KEY") }, modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text(L.codex.providers.envKeyNote) }
                        )
                        OutlinedTextField(
                            retriesText, { retriesText = it.filter(Char::isDigit) }, label = { Text(L.codex.providers.retriesWhenARequestFails) }, singleLine = true,
                            placeholder = { Text(L.codex.providers.codexsDefault) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            idleText, { idleText = it.filter(Char::isDigit) }, label = { Text(L.codex.providers.streamIdleTimeoutSeconds) }, singleLine = true,
                            placeholder = { Text(L.codex.providers.codexsDefault) }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    Text(L.codex.providers.changesApplyNote, fontSize = 11.sp, color = muted)
                }
            }
        }
    }

    editingModel?.let { m ->
        ModelEditDialog(m, draft, onDismiss = { editingModel = null }) { updated ->
            models = models.map { if (it.id == m.id) updated else it }
            editingModel = null
        }
    }

    fetched?.let { list ->
        FetchedModelsDialog(name.ifBlank { initial.name }, list, models, onDismiss = { fetched = null }) { picked ->
            // fill in what the saved models lack, then add the new ones
            val byId = list.associateBy { it.id }
            models = models.map { m ->
                val f = byId[m.id] ?: return@map m
                m.copy(
                    context_length = m.context_length.takeIf { it > 0 } ?: f.context_length,
                    max_output_tokens = m.max_output_tokens.takeIf { it > 0 } ?: f.max_output_tokens,
                    efforts = m.efforts.ifEmpty { f.efforts },
                    default_effort = m.default_effort.ifBlank { f.default_effort },
                    images = m.images || f.images
                )
            } + picked.filter { p -> models.none { it.id == p.id } }
            fetched = null
        }
    }
}

@Composable
private fun EditorSection(title: String, subtitle: String, content: @Composable () -> Unit) {
    ClaudeCard {
        Text(title, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Text(subtitle, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
        Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { content() }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelEditDialog(model: CodexProviderModel, provider: CodexProvider, onDismiss: () -> Unit, onSave: (CodexProviderModel) -> Unit) {
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    var name by remember { mutableStateOf(model.name.orEmpty()) }
    var ctx by remember { mutableStateOf(if (model.context_length > 0) model.context_length.toString() else "") }
    var out by remember { mutableStateOf(if (model.max_output_tokens > 0) model.max_output_tokens.toString() else "") }
    var images by remember { mutableStateOf(model.images) }
    var efforts by remember { mutableStateOf(model.efforts.toSet()) }
    var defaultEffort by remember { mutableStateOf(model.default_effort) }
    val ctxValue = parseTokens(ctx)
    val outValue = parseTokens(out)
    val ordered = EFFORTS.filter { it in efforts } + efforts.filter { it !in EFFORTS }
    val chipColors = FilterChipDefaults.filterChipColors(selectedContainerColor = CodexAccent.copy(alpha = 0.2f))
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model.id, fontWeight = FontWeight.Bold, fontSize = 15.sp, fontFamily = FontFamily.Monospace) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(name, { name = it }, label = { Text(L.codex.providers.displayNameOptional) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    ctx, { ctx = it }, label = { Text(L.codex.providers.contextWindowTokens) }, singleLine = true, isError = ctxValue == null,
                    placeholder = { Text(if (provider.default_context > 0) "default: ${ai.antigem.data.agent.codex.codexTokenLabel(provider.default_context)}" else L.codex.providers.contextPlaceholder) },
                    modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(L.codex.providers.contextWindowNote) }
                )
                OutlinedTextField(
                    out, { out = it }, label = { Text(L.codex.providers.maxOutputTokensOptional) }, singleLine = true, isError = outValue == null,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.toggleRowSemantics(images, { images = it })) {
                    Text(L.codex.providers.readsImages, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Switch(checked = images, onCheckedChange = { images = it }, colors = SwitchDefaults.colors(checkedTrackColor = CodexAccent), modifier = Modifier.mergedIntoRow())
                }
                Text(L.codex.providers.reasoningEfforts, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                Text(L.codex.providers.reasoningEffortsNote, fontSize = 11.sp, color = muted)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    EFFORTS.forEach { e ->
                        FilterChip(
                            selected = e in efforts, colors = chipColors, label = { Text(codexEffortLabel(e)) },
                            onClick = {
                                efforts = if (e in efforts) efforts - e else efforts + e
                                if (defaultEffort !in efforts) defaultEffort = ""
                            }
                        )
                    }
                }
                if (ordered.isNotEmpty()) {
                    Text(L.codex.providers.defaultEffort, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        (listOf("") + ordered).forEach { e ->
                            FilterChip(selected = defaultEffort == e, colors = chipColors, onClick = { defaultEffort = e }, label = { Text(codexEffortLabel(e)) })
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = ctxValue != null && outValue != null, onClick = {
                onSave(
                    model.copy(
                        name = name.trim().ifBlank { null }, context_length = ctxValue ?: 0, max_output_tokens = outValue ?: 0,
                        images = images, efforts = ordered, default_effort = defaultEffort.takeIf { it in ordered }.orEmpty()
                    )
                )
            }) { Text(L.common.ok, color = CodexAccent) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}

@Composable
private fun FetchedModelsDialog(
    providerName: String,
    models: List<CodexProviderModel>,
    current: List<CodexProviderModel>,
    onDismiss: () -> Unit,
    onAdd: (List<CodexProviderModel>) -> Unit
) {
    val existing = remember(current) { current.map { it.id }.toSet() }
    var picked by remember { mutableStateOf(emptySet<String>()) }
    var query by remember { mutableStateOf("") }
    val muted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    val shown = models.filter { query.isBlank() || it.id.contains(query, true) || it.name.orEmpty().contains(query, true) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(L.codex.providers.nameCountModels(providerName, models.size), fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (models.size > 8) {
                    OutlinedTextField(query, { query = it }, placeholder = { Text(L.common.search) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                }
                Row {
                    TextButton(onClick = { picked = picked + shown.map { it.id }.filter { it !in existing } }) { Text(L.common.selectAll) }
                    TextButton(onClick = { picked = picked - shown.map { it.id }.toSet() }) { Text(L.codex.providers.none) }
                }
                LazyColumn(Modifier.heightIn(max = 380.dp)) {
                    items(shown, key = { it.id }) { m ->
                        val added = m.id in existing
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                                .clickable(enabled = !added) { picked = if (m.id in picked) picked - m.id else picked + m.id }
                                .semantics { role = Role.Checkbox; toggleableState = ToggleableState(added || m.id in picked) },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = added || m.id in picked, onCheckedChange = null, enabled = !added,
                                colors = CheckboxDefaults.colors(checkedColor = CodexAccent),
                                modifier = Modifier.mergedIntoRow()
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(Modifier.weight(1f).padding(vertical = 4.dp)) {
                                Text(m.name?.takeIf { it.isNotBlank() } ?: m.id, fontSize = 13.sp)
                                Text(
                                    listOfNotNull(
                                        m.id.takeIf { !m.name.isNullOrBlank() }, m.sizeLabel(), m.effortLabel(),
                                        L.codex.providers.images.takeIf { m.images }, L.codex.providers.added.takeIf { added }
                                    ).joinToString(" · "),
                                    fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = muted
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onAdd(models.filter { it.id in picked }) }) {
                Text(if (picked.isEmpty()) L.codex.providers.updateDetails else L.codex.providers.addPickedCount(picked.size), color = CodexAccent)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
