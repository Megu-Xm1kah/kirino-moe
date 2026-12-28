package ai.antigem.ui.opencode

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.opencode.OpenCodeCustomModel
import ai.antigem.data.agent.opencode.OpenCodeCustomProvider
import ai.antigem.data.agent.opencode.OpenCodePreferences
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.agent.a
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.OpenCodeAccent
import kotlinx.coroutines.launch
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import ai.antigem.i18n.L
import ai.antigem.ui.components.mergedIntoRow
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.SettingsSectionList
import ai.antigem.ui.settings.SettingsSectionSpec
import ai.antigem.ui.settings.SettingsSubPageHero
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.foundation.selection.selectable

/** A built-inn OpenCode provider (integration) and the saved connections the user made for it. */
private data class Integration(val id: String, val name: String, val keyLogin: Boolean, val envNames: List<String>, val connections: List<Pair<String, String>>)

private fun toast(msg: String, ok: Boolean = true) =
    AppToastHelper.showToast(msg, if (ok) ChatToastType.SUCCESS else ChatToastType.ERROR)

@Composable
private fun OpenCodeUsagePanel(backend: OpenCodeChatBackend) {
    val labels = L.opencode.usage
    var days by remember { mutableStateOf(7) }
    var thisProject by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<Result<JsonObject>?>(null) }
    var retry by remember { mutableStateOf(0) }
    LaunchedEffect(days, thisProject, retry) {
        report = null
        val result = backend.sessionStats(days, thisProject)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        report = result
    }
    ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.usage.title, page = "USAGE")) {
        Text(labels.title, style = MaterialTheme.typography.titleMedium)
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            for ((period, label) in listOf(7 to labels.sevenDays, 30 to labels.thirtyDays, 0 to labels.allTime)) {
                FilterChip(selected = days == period, onClick = { days = period }, label = { Text(label) })
            }
        }
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            FilterChip(selected = !thisProject, onClick = { thisProject = false }, label = { Text(labels.allProjects) })
            FilterChip(selected = thisProject, onClick = { thisProject = true }, label = { Text(labels.thisProject) })
        }
    }
    val result = report
    when {
        result == null -> ClaudeCard {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), color = OpenCodeAccent, strokeWidth = 2.dp)
                Text(L.common.loading)
            }
        }
        result.isFailure -> ClaudeCard {
            Text(result.exceptionOrNull()?.message ?: labels.unavailable, color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { retry++ }) { Text(L.common.retry) }
        }
        else -> result.getOrNull()?.let { OpenCodeUsageReport(it) }
    }
}

@Composable
private fun OpenCodeUsageReport(stats: JsonObject) {
    val labels = L.opencode.usage
    val counts = java.text.NumberFormat.getIntegerInstance()
    fun number(data: JsonObject?, key: String) = data.str(key)?.toLongOrNull()?.let { counts.format(it) } ?: "—"
    val tokens = stats.o("tokens")
    val cost = stats.str("cost")?.toBigDecimalOrNull()?.let {
        java.text.NumberFormat.getCurrencyInstance(java.util.Locale.US).apply { maximumFractionDigits = 6 }.format(it)
    }
    if (stats.str("sessions") == null || stats.str("prompts") == null ||
        tokens.str("input") == null || tokens.str("output") == null || cost == null ||
        stats.a("models") == null || stats.o("tools").a("usage") == null
    ) {
        ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.raw, page = "USAGE", keywords = "cli stats")) {
            Text(L.opencode.extensions.raw, style = MaterialTheme.typography.titleMedium)
            androidx.compose.foundation.text.selection.SelectionContainer {
                Text(org.json.JSONObject(stats.toString()).toString(2), fontFamily = FontFamily.Monospace)
            }
        }
        if (tokens == null && stats.str("sessions") == null) return
    }
    ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.usage.overview, page = "USAGE")) {
        Text(labels.overview, style = MaterialTheme.typography.titleMedium)
        UsageValueRow(labels.chats, number(stats, "sessions"))
        UsageValueRow(labels.prompts, number(stats, "prompts"))
        HorizontalDivider(Modifier.padding(vertical = 5.dp), color = MaterialTheme.colorScheme.outlineVariant)
        UsageValueRow(labels.inputTokens, number(tokens, "input"))
        UsageValueRow(labels.outputTokens, number(tokens, "output"))
        UsageValueRow(labels.reportedCost, cost ?: "—")
    }
    ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.common.models, page = "USAGE")) {
        Text(L.common.models, style = MaterialTheme.typography.titleMedium)
        val models = stats.a("models").orEmpty().mapNotNull { it.obj() }
        if (models.isEmpty()) Text(labels.noActivity, color = MaterialTheme.colorScheme.onSurfaceVariant)
        models.forEachIndexed { index, entry ->
            val model = entry.o("model")
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            UsageValueRow(
                listOfNotNull(model.str("providerID"), model.str("id")).joinToString(" / "),
                labels.stepsCount(number(entry, "steps"))
            )
        }
    }
    ClaudeCard(Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.usage.tools, page = "USAGE")) {
        Text(labels.tools, style = MaterialTheme.typography.titleMedium)
        val tools = stats.o("tools").a("usage").orEmpty().mapNotNull { it.obj() }
        if (tools.isEmpty()) Text(labels.noActivity, color = MaterialTheme.colorScheme.onSurfaceVariant)
        tools.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            UsageValueRow(entry.str("name").orEmpty(), labels.successCount(number(entry, "succeeded"), number(entry, "calls")))
        }
    }
}

@Composable
private fun UsageValueRow(label: String, value: String) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun OpenCodeDiagnosticsPanel(backend: OpenCodeChatBackend) {
    var sources by remember { mutableStateOf<List<String>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var refresh by remember { mutableStateOf(0) }
    val status by backend.status.collectAsState()
    val state by backend.state.collectAsState()
    LaunchedEffect(backend, refresh) {
        sources = null
        error = null
        backend.refreshStatus()
        val result = backend.client.get("/config").mapCatching {
            (it as? JsonArray ?: kotlin.error(L.opencode.settings.configurationUnavailable))
                .mapNotNull { entry -> entry.obj().str("path") }.distinct()
        }
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        result.onSuccess { sources = it }.onFailure { error = it.message ?: L.opencode.settings.configurationUnavailable }
    }
    ClaudeCard {
        UsageValueRow(L.opencode.settings.opencodeCli, status?.version ?: state.label)
    }
    ClaudeCard(Modifier.searchableSetting(
        SettingsSection.OPENCODE_PAGE, L.opencode.settings.configurationSources, page = "DIAGNOSTICS"
    )) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(L.opencode.settings.configurationSources, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            IconButton(onClick = { refresh++ }, enabled = sources != null || error != null) {
                Icon(Icons.Outlined.Refresh, L.common.refresh)
            }
        }
        val paths = sources
        val failure = error
        when {
            failure != null -> Text(failure, color = MaterialTheme.colorScheme.error)
            paths == null -> Text(L.common.loading)
            paths.isEmpty() -> Text(L.opencode.settings.noConfigurationPaths, color = MaterialTheme.colorScheme.onSurfaceVariant)
            else -> androidx.compose.foundation.text.selection.SelectionContainer {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    paths.forEach { Text(it, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                }
            }
        }
    }
}

@Composable
private fun OpenCodeTransferPanel(backend: OpenCodeChatBackend) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val scope = rememberCoroutineScope()
    var pendingImport by remember { mutableStateOf<JsonObject?>(null) }
    var preparedExport by remember { mutableStateOf<JsonObject?>(null) }
    var busy by remember { mutableStateOf(false) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val data = preparedExport
        preparedExport = null
        if (uri == null || data == null) busy = false
        else scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openOutputStream(uri) ?: error("Could not open the destination")
                    stream.bufferedWriter(Charsets.UTF_8).use { it.write(data.toString()) }
                }
                toast("OpenCode chat exported")
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                toast(e.message ?: "Could not export the chat", false)
            } finally {
                busy = false
            }
        }
    }
    val pickImportFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            busy = true
            try {
                pendingImport = withContext(Dispatchers.IO) {
                    val stream = context.contentResolver.openInputStream(uri) ?: error("Could not open the chat file")
                    val raw = stream.bufferedReader(Charsets.UTF_8).use { reader ->
                        val content = StringBuilder()
                        val buffer = CharArray(8192)
                        while (true) {
                            val count = reader.read(buffer)
                            if (count < 0) break
                            if (content.length + count > 32 * 1024 * 1024) error("Chat file is larger than 32 MB")
                            content.append(buffer, 0, count)
                        }
                        content.toString()
                    }
                    val parsed = Json.parseToJsonElement(raw).obj() ?: error("Invalid OpenCode chat file")
                    val chat = parsed.o("data") ?: parsed
                    if (chat.o("info") == null || chat.a("messages") == null) error("This file is missing OpenCode chat data")
                    chat
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                toast(e.message ?: "Could not read the chat file", false)
            } finally {
                busy = false
            }
        }
    }
    ChatFileAction(
        L.opencode.settings.exportCurrentChat, L.opencode.settings.exportOpenCodeDescription,
        Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.settings.exportCurrentChat, page = "TRANSFER"),
        enabled = !busy, onClick = {
            busy = true
            scope.launch {
                backend.exportCurrentSession().onSuccess { data ->
                    preparedExport = data
                    save.launch("opencode-chat.json")
                }.onFailure {
                    busy = false
                    toast(it.message ?: "Could not export the chat", false)
                }
            }
        }
    )
    ChatFileAction(
        L.opencode.settings.importOpenCodeChat, L.opencode.settings.importOpenCodeDescription,
        Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.settings.importOpenCodeChat, page = "TRANSFER"),
        enabled = !busy, onClick = { pickImportFile.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
    )
    if (busy) CircularProgressIndicator(Modifier.size(18.dp), color = OpenCodeAccent, strokeWidth = 2.dp)
    pendingImport?.let { chat ->
        AlertDialog(
            onDismissRequest = { pendingImport = null },
            title = { Text("Import OpenCode chat") },
            text = { Text(chat.o("info").str("title").orEmpty().ifBlank { "Untitled chat" }) },
            confirmButton = {
                TextButton(onClick = {
                    pendingImport = null
                    scope.launch {
                        busy = true
                        try {
                            backend.importSession(chat).onSuccess { toast("OpenCode chat imported") }
                                .onFailure { toast(it.message ?: "Could not import the chat", false) }
                        } finally {
                            busy = false
                        }
                    }
                }) { Text("Import") }
            },
            dismissButton = { TextButton(onClick = { pendingImport = null }) { Text(L.common.cancel) } }
        )
    }
}

@Composable
private fun ChatFileAction(title: String, description: String, modifier: Modifier, enabled: Boolean, onClick: () -> Unit) {
    ClaudeCard(modifier) {
        Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(enabled = enabled, onClick = onClick) { Text(title) }
    }
}

/** The pages of Settings → OpenCode (each opens from the OpenCode row list). */
enum class OpenCodeSettingsPage(private val titleText: () -> String, private val subtitleText: () -> String) {
    SERVER({ L.opencode.settings.opencodeCli }, { L.opencode.settings.installUpdateAndRestartOpencode }),
    DEFAULTS({ L.common.permissions }, { L.opencode.settings.whatOpencodeAsksBeforeActingAnd }),
    PROVIDERS({ L.opencode.settings.customProviders }, { L.opencode.settings.signInOrAddAnApi }),
    MCP({ L.common.mcpServers }, { L.opencode.settings.toolsOpencodeCanCallPresetsAnd }),
    PLUGINS({ L.opencode.extensions.plugins }, { L.opencode.extensions.pluginsHint }),
    MACHINES({ L.opencode.extensions.machines }, { L.opencode.extensions.machinesHint }),
    USAGE({ L.opencode.usage.title }, { L.opencode.usage.subtitle }),
    TRANSFER({ L.opencode.settings.chatFiles }, { L.opencode.settings.chatFilesSubtitle }),
    DIAGNOSTICS({ L.opencode.settings.diagnostics }, { L.opencode.settings.diagnosticsSubtitle }),
    SKILLS({ L.common.skills }, { L.opencode.settings.addSkillsFromGithubUpdateOr })
;
    val title: String get() = titleText()
    val subtitle: String get() = subtitleText()
}

/** Settings → OpenCode: one row per page, each with its current state. */
@Composable
fun OpenCodeSettingsGroup(backend: OpenCodeChatBackend, cardBg: Color, onOpen: (OpenCodeSettingsPage) -> Unit) {
    val state by backend.state.collectAsState()
    val status by backend.status.collectAsState()
    val mode by backend.prefs.permissionMode.collectAsState()
    val connected by backend.connectedProviders.collectAsState()
    val models by backend.availableModels.collectAsState()
    var endpoints by remember { mutableStateOf<Int?>(null) }
    var mcp by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) {
        backend.refreshStatus(allowStartup = false)
        if (backend.status.value?.running != true) return@LaunchedEffect
        backend.refreshModels()
        backend.client.customProviders().onSuccess { endpoints = it.size }
        backend.client.mcpList().onSuccess { mcp = it.size }
    }
    fun row(page: OpenCodeSettingsPage, icon: androidx.compose.ui.graphics.vector.ImageVector, value: String? = null, valueColor: Color? = null) =
        ai.antigem.ui.settings.SettingsRowItem(icon, OpenCodeAccent, page.title, value, valueColor) { onOpen(page) }
    val ready = state == OpenCodeState.READY
    SettingsSectionList(
        cardBg = cardBg,
        header = {
            SettingsSubPageHero(
                icon = Icons.Outlined.Code, tint = OpenCodeAccent,
                title = SettingsSection.OPENCODE.title,
                subtitle = SettingsSection.OPENCODE.subtitle,
                badge = if (ready) status?.version ?: state.label else state.label,
                badgeColor = if (ready) OpenCodeAccent else MaterialTheme.colorScheme.error,
                cardBg = cardBg
            )
        },
        sections = listOf(
            SettingsSectionSpec(
                title = L.settings.dialog.quickRuntime,
                items = listOf(
                    row(OpenCodeSettingsPage.SERVER, Icons.Outlined.Dns,
                        if (ready) status?.version ?: state.label else state.label,
                        if (ready) OpenCodeAccent else MaterialTheme.colorScheme.error),
                    row(OpenCodeSettingsPage.DEFAULTS, Icons.Outlined.Tune, openCodeModeLabel(mode))
                )
            ),
            SettingsSectionSpec(
                title = L.settings.dialog.modelsTools,
                items = listOf(
                    row(OpenCodeSettingsPage.PROVIDERS, Icons.Outlined.Cloud,
                        (connected.size + (endpoints ?: 0)).takeIf { it > 0 }?.let { "$it connected" } ?: if (models.isNotEmpty()) L.opencode.settings.freeModels else null),
                    row(OpenCodeSettingsPage.MCP, Icons.Outlined.Hub, mcp?.takeIf { it > 0 }?.let { "$it servers" }),
                    row(OpenCodeSettingsPage.PLUGINS, Icons.Outlined.Hub),
                    row(OpenCodeSettingsPage.MACHINES, Icons.Outlined.Dns),
                    row(OpenCodeSettingsPage.SKILLS, Icons.Outlined.Psychology)
                )
            ),
            SettingsSectionSpec(
                title = L.settings.dialog.usageData,
                items = listOf(
                    row(OpenCodeSettingsPage.USAGE, Icons.Outlined.Tune),
                    row(OpenCodeSettingsPage.TRANSFER, Icons.Outlined.Dns),
                    row(OpenCodeSettingsPage.DIAGNOSTICS, Icons.Outlined.Dns)
                )
            )
        )
    )
}

/** One page of Settings → OpenCode. */
@Composable
fun OpenCodeSettingsScreen(
    backend: OpenCodeChatBackend,
    page: OpenCodeSettingsPage = OpenCodeSettingsPage.SERVER
) {
    if (page in setOf(OpenCodeSettingsPage.USAGE, OpenCodeSettingsPage.TRANSFER,
            OpenCodeSettingsPage.DIAGNOSTICS, OpenCodeSettingsPage.PLUGINS, OpenCodeSettingsPage.MACHINES)
    ) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            when (page) {
                OpenCodeSettingsPage.PLUGINS, OpenCodeSettingsPage.MACHINES ->
                    androidx.compose.runtime.key(page) { OpenCodeManagementPanel(backend, page) }
                OpenCodeSettingsPage.USAGE -> OpenCodeUsagePanel(backend)
                OpenCodeSettingsPage.TRANSFER -> OpenCodeTransferPanel(backend)
                else -> OpenCodeDiagnosticsPanel(backend)
            }
        }
        return
    }
    if (page == OpenCodeSettingsPage.SKILLS) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            ai.antigem.ui.settings.AgentSkillsPanel(ai.antigem.domain.model.AgentKind.OPENCODE, OpenCodeAccent)
        }
        return
    }
    val scope = rememberCoroutineScope()
    val state by backend.state.collectAsState()
    val status by backend.status.collectAsState()
    val mode by backend.prefs.permissionMode.collectAsState()
    val defaultAgent by backend.prefs.agent.collectAsState()
    val agents by backend.agents.collectAsState()
    val models by backend.availableModels.collectAsState()
    var integrations by remember { mutableStateOf<List<Integration>>(emptyList()) }
    var integrationsError by remember { mutableStateOf<String?>(null) }
    var customs by remember { mutableStateOf<List<OpenCodeCustomProvider>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var restarting by remember { mutableStateOf(false) }
    var showConnect by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<OpenCodeCustomProvider?>(null) }

    suspend fun reload() {
        loading = true
        backend.refreshStatus()
        if (page == OpenCodeSettingsPage.SERVER && backend.status.value?.running != true) {
            loading = false
            return
        }
        backend.client.get("/integration")
            .onSuccess { res ->
                integrationsError = null
                integrations = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.map { o ->
                    val methods = o.a("methods").orEmpty().mapNotNull { it.obj() }
                    Integration(
                        id = o.str("id").orEmpty(),
                        name = o.str("name") ?: o.str("id").orEmpty(),
                        keyLogin = methods.any { it.str("type") == "key" },
                        envNames = methods.filter { it.str("type") == "env" }.flatMap { m -> m.a("names").orEmpty().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } },
                        connections = o.a("connections").orEmpty().mapNotNull { it.obj() }.map { c ->
                            (c.str("id") ?: "") to (c.str("label") ?: c.str("method") ?: c.str("type") ?: "connected")
                        }
                    )
                }.sortedBy { it.name.lowercase() }
            }
            .onFailure { integrationsError = it.message }
        backend.client.customProviders().onSuccess { customs = it }
        loading = false
    }

    LaunchedEffect(Unit) {
        backend.refreshCliJob()
        reload()
    }
    val job by backend.cliJob.collectAsState()
    val jobRunning = job?.running == true
    // a finished install changes everything on this page
    LaunchedEffect(jobRunning) { if (!jobRunning && job != null) reload() }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // ---- server
        if (page == OpenCodeSettingsPage.SERVER) ClaudeCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ai.antigem.ui.agents.AgentMark(ai.antigem.domain.model.AgentKind.OPENCODE, size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("OpenCode", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        listOfNotNull(state.label, status?.version, if (status?.running == true) L.opencode.settings.serverRunning else null).joinToString(" · "),
                        fontSize = 12.sp,
                        color = if (state == OpenCodeState.READY) OpenCodeAccent else MaterialTheme.colorScheme.error
                    )
                }
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { scope.launch { reload() } }) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
            status?.binary?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
            }
            if (state == OpenCodeState.NOT_INSTALLED) {
                Spacer(Modifier.height(8.dp))
                Text(
                    L.opencode.settings.opencodeIsNotInstalledOnThe,
                    fontSize = 12.5.sp, lineHeight = 17.sp
                )
            }
            if (state == OpenCodeState.NOT_INSTALLED || state == OpenCodeState.READY) {
                Spacer(Modifier.height(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (state == OpenCodeState.NOT_INSTALLED) {
                        Button(
                            onClick = { backend.startCliJob("install") },
                            enabled = !jobRunning,
                            shape = RoundedCornerShape(12.dp),
                            colors = ButtonDefaults.buttonColors(containerColor = OpenCodeAccent, contentColor = Color.White)
                        ) { Text(if (jobRunning) L.common.installing else L.opencode.settings.installOpencode) }
                    } else {
                        OutlinedButton(
                            onClick = { backend.startCliJob("update") }, enabled = !jobRunning, shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.searchableSetting(
                                SettingsSection.OPENCODE_PAGE, L.common.checkForUpdates, keywords = "upgrade version cli", page = "SERVER"
                            )
                        ) {
                            Text(if (jobRunning) L.common.checking else L.common.checkForUpdates)
                        }
                    }
                    if (jobRunning) {
                        Spacer(Modifier.width(10.dp))
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = OpenCodeAccent)
                    }
                }
                job?.let { j ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        (if (j.kind == "update") L.common.update else L.common.install) + ": " + when {
                            j.running -> "running…"
                            j.exit_code == 0 -> "done"
                            else -> "failed"
                        },
                        fontSize = 12.sp,
                        color = if (!j.running && j.exit_code != 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                    Text(
                        j.log.trim().lines().takeLast(14).joinToString("\n"),
                        fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(8.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)).padding(8.dp)
                    )
                }
                if (state == OpenCodeState.NOT_INSTALLED) {
                    Text(
                        "Or in a terminal on the server: curl -fsSL https://opencode.ai/v2/install | bash",
                        fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.padding(top = 6.dp)
                    )
                }
            }
            status?.error?.takeIf { state != OpenCodeState.READY || status?.running == false }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, maxLines = 4, overflow = TextOverflow.Ellipsis)
            }
            if (state == OpenCodeState.READY) {
                Spacer(Modifier.height(10.dp))
                var reloading by remember { mutableStateOf(false) }
                if (status?.running == true) {
                    OutlinedButton(
                        modifier = Modifier.searchableSetting(SettingsSection.OPENCODE_PAGE, L.opencode.extensions.reload, page = "SERVER", keywords = "hot reload plugins"),
                        enabled = !restarting && !reloading,
                        onClick = {
                            reloading = true
                            backend.reloadServer { loaded, message, error ->
                                reloading = false
                                toast(error ?: message ?: if (loaded) L.opencode.extensions.loaded else L.opencode.extensions.skipped,
                                    ok = loaded && error == null)
                            }
                        }
                    ) { Text(L.opencode.extensions.reload) }
                }
                OutlinedButton(
                    onClick = {
                        restarting = true
                        backend.restartServer { err ->
                            restarting = false
                            if (err == null) toast(L.opencode.settings.opencodeRestarted) else toast(L.opencode.settings.restartFailedErr(err), ok = false)
                            scope.launch { reload() }
                        }
                    },
                    enabled = !restarting && !reloading,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.searchableSetting(
                        SettingsSection.OPENCODE_PAGE, L.opencode.settings.restartOpencode, hint = L.opencode.settings.runningRepliesStopWhenOpencodeRestarts,
                        keywords = "server start reload", page = "SERVER"
                    )
                ) {
                    if (restarting) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp) else Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(if (status?.running == true) L.opencode.settings.restartOpencode else L.opencode.settings.startOpencode)
                }
                Text(
                    L.opencode.settings.runningRepliesStopWhenOpencodeRestarts,
                    fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        // ---- defaults
        if (page == OpenCodeSettingsPage.SERVER) OpenCodePairingPanel(backend)

        if (page == OpenCodeSettingsPage.DEFAULTS) {
        SectionTitle(L.common.approvals)
        ClaudeCard(Modifier.searchableSetting(
            SettingsSection.OPENCODE_PAGE, L.common.approvals, hint = L.opencode.settings.appliesToNewChatsAndTo,
            keywords = "permission mode ask auto", page = "DEFAULTS"
        )) {
            listOf(OpenCodePreferences.MODE_ASK, OpenCodePreferences.MODE_AUTO, OpenCodePreferences.MODE_DEFAULT).forEach { m ->
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).selectable(selected = mode == m, role = Role.RadioButton) { backend.setPermissionMode(m) }.padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    RadioButton(selected = mode == m, onClick = { backend.setPermissionMode(m) }, modifier = Modifier.mergedIntoRow())
                    Column {
                        Text(openCodeModeLabel(m), fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                        Text(openCodeModeDescription(m), fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                    }
                }
            }
            Text(
                L.opencode.settings.appliesToNewChatsAndTo,
                fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.padding(top = 4.dp)
            )
        }
        SectionTitle(L.opencode.settings.agentForNewChats)
        ClaudeCard(Modifier.searchableSetting(
            SettingsSection.OPENCODE_PAGE, L.opencode.settings.agentForNewChats, hint = L.opencode.settings.buildMakesChangesPlanOnlyReads,
            keywords = "build plan default mode", page = "DEFAULTS"
        )) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                agents.ifEmpty {
                    listOf(ai.antigem.data.agent.opencode.OpenCodeAgent("build", "build", ""), ai.antigem.data.agent.opencode.OpenCodeAgent("plan", "plan", ""))
                }.forEach { a ->
                    FilterChip(selected = defaultAgent == a.id, onClick = { backend.prefs.setAgent(a.id) }, label = { Text(a.name.replaceFirstChar { it.uppercase() }) })
                }
            }
            Text(
                L.opencode.settings.buildMakesChangesPlanOnlyReads,
                fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 6.dp)
            )
        }
        SectionTitle(L.opencode.settings.modelTimeout)
        ClaudeCard(Modifier.searchableSetting(
            SettingsSection.OPENCODE_PAGE, L.opencode.settings.modelTimeout, hint = L.opencode.settings.modelTimeoutDescription,
            keywords = "stall timeout stuck no answer seconds minutes", page = "DEFAULTS"
        )) {
            val stall by backend.prefs.stallTimeoutMs.collectAsState()
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OpenCodePreferences.STALL_TIMEOUT_CHOICES.forEach { ms ->
                    FilterChip(
                        selected = stall == ms,
                        onClick = { backend.prefs.setStallTimeout(ms) },
                        label = { Text(if (ms < 60_000) "${ms / 1000} s" else "${ms / 60_000} min") }
                    )
                }
            }
            Text(
                L.opencode.settings.modelTimeoutDescription,
                fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 6.dp)
            )
        }

        }

        // ---- built-in providers: accounts and signing in
        if (page == OpenCodeSettingsPage.PROVIDERS) OpenCodeProvidersPage(backend)

        // ---- custom endpoints
        // ---- manual: any OpenAI- / Anthropic-compatible API by its address (on the same page as the providers)
        if (page == OpenCodeSettingsPage.PROVIDERS) ClaudeCard(Modifier.searchableSetting(
            SettingsSection.OPENCODE_PAGE, L.common.manual, hint = L.opencode.settings.anyOpenaiCompatibleApiOllamaLm,
            keywords = "custom endpoint base url ollama", page = "PROVIDERS"
        )) {
            Text(L.common.manual, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                L.opencode.settings.anyOpenaiCompatibleApiOllamaLm,
                fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            customs.forEach { p ->
                HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Cloud, null, tint = OpenCodeAccent, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text(p.name, fontWeight = FontWeight.SemiBold, fontSize = 13.5.sp)
                        Text(
                            L.opencode.settings.kindCompatibleCountModels(p.models.size, when (p.kind) { "anthropic" -> "Anthropic"; "openai-responses" -> "OpenAI Responses"; else -> "OpenAI" }) +  // i18n: keep (brand)
                                p.models.count { it.images }.let { if (it > 0) L.opencode.settings.valueWithImages(it) else "" } +
                                (p.api_key_hint?.let { L.opencode.settings.keyHint(it) } ?: if (p.has_api_key) L.opencode.settings.keySet else ""),
                            fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                        )
                        Text(p.base_url, fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    IconButton(onClick = { editing = p }) { Icon(Icons.Outlined.Edit, L.common.edit) }
                    IconButton(onClick = {
                        scope.launch {
                            backend.client.deleteCustomProvider(p.id)
                                .onSuccess { toast(L.opencode.settings.nameRemoved(p.name)); backend.refreshModels() }
                                .onFailure { toast(L.opencode.settings.couldNotRemoveMessage(it.message), ok = false) }
                            reload()
                        }
                    }) { Icon(Icons.Outlined.Delete, L.common.remove, tint = MaterialTheme.colorScheme.error) }
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { editing = OpenCodeCustomProvider() }, shape = RoundedCornerShape(12.dp)) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp)); Spacer(Modifier.width(6.dp)); Text(L.opencode.settings.addManually)
            }
        }
        if (page == OpenCodeSettingsPage.MCP) OpenCodeMcpPage(backend)
        Spacer(Modifier.height(24.dp))
    }

    editing?.let { p ->
        CustomProviderDialog(
            backend = backend,
            initial = p,
            onDismiss = { editing = null },
            onSaved = {
                editing = null
                backend.refreshModels()
                scope.launch { reload() }
            }
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text.uppercase(), fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 0.8.sp,
        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), modifier = Modifier.padding(start = 4.dp, top = 4.dp)
    )
}

/** Which of a provider's models the list shows. */
private enum class ModelFilter(private val labelText: () -> String) { ALL({ L.opencode.settings.all }), ADDED({ L.common.added }), IMAGES({ L.opencode.settings.images }), REASONING({ L.common.reasoning }) ;
    val label: String get() = labelText()
}

/**
 * Adding or editing a custom provider. Nearly full screen: an endpoint can list hundreds of models (OpenRouter has over
 * 400), so they sit in a lazy list with search, filters and select all / none, and each added model has its chips.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomProviderDialog(backend: OpenCodeChatBackend, initial: OpenCodeCustomProvider, onDismiss: () -> Unit, onSaved: () -> Unit) {
    val scope = rememberCoroutineScope()
    val isNew = initial.id.isBlank()
    var name by remember { mutableStateOf(initial.name) }
    var kind by remember { mutableStateOf(initial.kind.ifBlank { "openai" }) }
    var baseUrl by remember { mutableStateOf(initial.base_url) }
    var apiKey by remember { mutableStateOf("") }
    // the models that will be saved, by id
    val models = remember { mutableStateMapOf<String, OpenCodeCustomModel>().apply { initial.models.forEach { put(it.id, it) } } }
    var fetched by remember { mutableStateOf<List<OpenCodeCustomModel>>(emptyList()) }
    var newModel by remember { mutableStateOf("") }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ModelFilter.ALL) }
    var fetching by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    // every model the list can show: the endpoint's, then the saved or hand-added ones it does not list
    val rows by remember {
        derivedStateOf {
            val fetchedIds = fetched.mapTo(HashSet()) { it.id }
            fetched + models.values.filter { it.id !in fetchedIds }.sortedBy { it.id.lowercase() }
        }
    }
    val shown by remember {
        derivedStateOf {
            val q = query.trim()
            rows.filter { m ->
                val cur = models[m.id] ?: m
                (q.isEmpty() || m.id.contains(q, true) || m.name?.contains(q, true) == true) && when (filter) {
                    ModelFilter.ALL -> true
                    ModelFilter.ADDED -> models.containsKey(m.id)
                    ModelFilter.IMAGES -> cur.images
                    ModelFilter.REASONING -> cur.reasoning
                }
            }
        }
    }

    fun fetch() {
        fetching = true
        error = null
        scope.launch {
            backend.client.fetchModels(kind, baseUrl.trim(), apiKey.trim(), initial.id)
                .onSuccess { list ->
                    fetched = list.distinctBy { it.id }
                    when {
                        list.isEmpty() -> error = L.opencode.settings.theEndpointListedNoModels
                        // nothing chosen yet (a new provider): every model the endpoint lists is on; untick the unwanted ones
                        models.isEmpty() -> fetched.forEach { models[it.id] = it }
                        // models already added keep the user's choices: what was found only turns things on and fills in limits
                        else -> fetched.forEach { f ->
                            models[f.id]?.let { o ->
                                models[f.id] = o.copy(
                                    images = o.images || f.images,
                                    reasoning = o.reasoning || f.reasoning,
                                    context_length = o.context_length?.takeIf { it > 0 } ?: f.context_length,
                                    max_output_tokens = o.max_output_tokens?.takeIf { it > 0 } ?: f.max_output_tokens,
                                    detected = f.detected ?: o.detected
                                )
                            }
                        }
                    }
                }
                .onFailure { error = it.message }
            fetching = false
        }
    }

    fun save() {
        saving = true
        error = null
        scope.launch {
            backend.client.saveCustomProvider(
                initial.copy(
                    name = name.trim(), kind = kind, base_url = baseUrl.trim(), api_key = apiKey.trim().ifBlank { null },
                    models = models.values.sortedBy { it.id.lowercase() }
                )
            ).onSuccess { toast("${it.name} saved"); onSaved() }
                .onFailure { error = it.message }
            saving = false
        }
    }

    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface,
            modifier = Modifier.fillMaxWidth(0.96f).fillMaxHeight(0.94f)
        ) {
            Column(Modifier.fillMaxSize()) {
                // title and Save stay put while the list scrolls
                Row(Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onDismiss) { Icon(Icons.Outlined.Close, L.common.close) }
                    Text(
                        if (isNew) L.opencode.settings.addACustomProvider else L.opencode.settings.editName(initial.name),
                        fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f)
                    )
                    Button(
                        onClick = { save() },
                        enabled = !saving && name.isNotBlank() && baseUrl.isNotBlank() && models.isNotEmpty(),
                        colors = ButtonDefaults.buttonColors(containerColor = OpenCodeAccent)
                    ) { Text(if (saving) L.common.saving else L.common.save) }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp, modifier = Modifier.padding(horizontal = 18.dp, vertical = 2.dp)) }

                LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 24.dp)) {
                    item(key = "fields") {
                        Column {
                            OutlinedTextField(name, { name = it }, label = { Text(L.common.name) }, singleLine = true, modifier = Modifier.fillMaxWidth())
                            Spacer(Modifier.height(8.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(selected = kind == "openai", onClick = { kind = "openai" }, label = { Text("OpenAI-compatible") })
                                FilterChip(selected = kind == "openai-responses", onClick = { kind = "openai-responses" }, label = { Text("OpenAI Responses") })  // i18n: keep (brand)
                                FilterChip(selected = kind == "anthropic", onClick = { kind = "anthropic" }, label = { Text(L.opencode.settings.anthropic) })
                            }
                            Spacer(Modifier.height(4.dp))
                            OutlinedTextField(
                                baseUrl, { baseUrl = it }, label = { Text(L.opencode.settings.baseUrl) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                placeholder = { Text(if (kind == "anthropic") "https://api.example.com/v1" else "http://localhost:11434/v1") },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri)
                            )
                            Spacer(Modifier.height(8.dp))
                            OutlinedTextField(
                                apiKey, { apiKey = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                                label = { Text(if (!isNew && initial.has_api_key) L.opencode.settings.apiKeyBlankKeepsValue(initial.api_key_hint ?: L.opencode.settings.theSavedOne) else L.opencode.settings.apiKeyOptionalForLocalServers) },
                                visualTransformation = PasswordVisualTransformation(),
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password)
                            )
                        }
                    }
                    item(key = "models-header") {
                        Column(Modifier.padding(top = 14.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(L.common.models, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.weight(1f))
                                if (fetching) CircularProgressIndicator(Modifier.size(16.dp).padding(end = 2.dp), strokeWidth = 2.dp, color = OpenCodeAccent)
                                TextButton(onClick = { fetch() }, enabled = baseUrl.isNotBlank() && !fetching) {
                                    Icon(Icons.Outlined.Refresh, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(if (fetching) L.opencode.settings.fetching else L.opencode.settings.fetchFromEndpoint)
                                }
                            }
                            Text(
                                L.opencode.settings.tickTheModelsToAddFor,
                                fontSize = 11.sp, lineHeight = 14.sp, color = dim
                            )
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 6.dp)) {
                                OutlinedTextField(
                                    newModel, { newModel = it }, singleLine = true, modifier = Modifier.weight(1f),
                                    placeholder = { Text(L.opencode.settings.addAModelIdByHand, fontSize = 13.sp) }
                                )
                                IconButton(onClick = {
                                    val id = newModel.trim()
                                    if (id.isNotBlank() && !models.containsKey(id)) models[id] = OpenCodeCustomModel(id)
                                    newModel = ""
                                }) { Icon(Icons.Outlined.Add, L.opencode.settings.addModel) }
                            }
                        }
                    }
                    if (rows.isNotEmpty()) item(key = "model-tools") {
                        Column(Modifier.padding(top = 8.dp)) {
                            if (rows.size > 8) {
                                OutlinedTextField(
                                    value = query, onValueChange = { query = it }, singleLine = true, shape = RoundedCornerShape(12.dp),
                                    leadingIcon = { Icon(Icons.Outlined.Search, null, Modifier.size(18.dp)) },
                                    placeholder = { Text(L.opencode.settings.searchRowscountModels(rows.size), fontSize = 13.sp) },
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                ModelFilter.entries.forEach { f ->
                                    val n = when (f) {
                                        ModelFilter.ALL -> rows.size
                                        ModelFilter.ADDED -> models.size
                                        ModelFilter.IMAGES -> rows.count { (models[it.id] ?: it).images }
                                        ModelFilter.REASONING -> rows.count { (models[it.id] ?: it).reasoning }
                                    }
                                    FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text("${f.label} · $n", fontSize = 12.sp) })
                                }
                            }
                            val allShownAdded = shown.isNotEmpty() && shown.all { models.containsKey(it.id) }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(
                                    L.opencode.settings.countAdded(models.size) + if (shown.size != rows.size) L.opencode.settings.countShown(shown.size) else "",
                                    fontSize = 11.5.sp, color = dim, modifier = Modifier.weight(1f)
                                )
                                TextButton(onClick = {
                                    if (allShownAdded) shown.forEach { models.remove(it.id) }
                                    else shown.forEach { if (!models.containsKey(it.id)) models[it.id] = it }
                                }, enabled = shown.isNotEmpty()) {
                                    Text(if (allShownAdded) L.opencode.settings.selectNone else L.common.selectAll, fontSize = 12.sp)
                                }
                            }
                        }
                    }
                    items(shown, key = { it.id }) { m ->
                        ProviderModelRow(
                            model = m,
                            added = models[m.id],
                            onToggle = { if (models.containsKey(m.id)) models.remove(m.id) else models[m.id] = m },
                            onChange = { models[it.id] = it }
                        )
                    }
                    if (rows.isNotEmpty() && shown.isEmpty()) item(key = "none") {
                        Text(L.opencode.settings.noModelsMatch, fontSize = 12.5.sp, color = dim, modifier = Modifier.padding(vertical = 12.dp))
                    }
                }
            }
        }
    }
}

/** One model of a custom provider: ticked = added; an added one shows its capability chips. */
@Composable
private fun ProviderModelRow(model: OpenCodeCustomModel, added: OpenCodeCustomModel?, onToggle: () -> Unit, onChange: (OpenCodeCustomModel) -> Unit) {
    val dim = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    val cur = added ?: model
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onToggle).semantics { role = Role.Checkbox; toggleableState = ToggleableState(added != null) }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = added != null, onCheckedChange = { onToggle() }, modifier = Modifier.mergedIntoRow())
            Column(Modifier.weight(1f)) {
                val title = model.name?.takeIf { it.isNotBlank() && it != model.id }
                Text(title ?: model.id, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                // not added yet: what it can do, so the list can be read before ticking
                val facts = listOfNotNull(
                    model.id.takeIf { title != null },
                    cur.context_length?.takeIf { it > 0 }?.let { "${it / 1000}K" },
                    if (added == null) "images".takeIf { cur.images } else null,
                    if (added == null) "reasoning".takeIf { cur.reasoning } else null,
                    if (added == null) L.opencode.settings.noTools.takeIf { cur.no_tools } else null
                )
                if (facts.isNotEmpty()) Text(facts.joinToString(" · "), fontSize = 10.5.sp, color = dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (added != null) ModelCapabilityChips(added, onChange, Modifier.padding(start = 48.dp, bottom = 6.dp))
    }
}

/** What a custom model can do, as chips the user turns on and off; [onChange] gets the changed model. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelCapabilityChips(model: OpenCodeCustomModel, onChange: (OpenCodeCustomModel) -> Unit, modifier: Modifier = Modifier) {
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        CapabilityChip(L.opencode.settings.images, Icons.Outlined.Image, model.images) { onChange(model.copy(images = it)) }
        CapabilityChip(L.common.reasoning, Icons.Outlined.Psychology, model.reasoning) { onChange(model.copy(reasoning = it)) }
        CapabilityChip(L.opencode.settings.tools, Icons.Outlined.Build, !model.no_tools) { onChange(model.copy(no_tools = !it)) }
        model.detected?.takeIf { it.isNotBlank() }?.let {
            Text(
                L.opencode.settings.autoValue(it), fontSize = 10.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f),
                modifier = Modifier.align(Alignment.CenterVertically)
            )
        }
    }
}

@Composable
private fun CapabilityChip(label: String, icon: ImageVector, on: Boolean, onToggle: (Boolean) -> Unit) {
    FilterChip(
        selected = on,
        onClick = { onToggle(!on) },
        label = { Text(label, fontSize = 11.5.sp) },
        leadingIcon = { Icon(icon, null, Modifier.size(14.dp)) },
        colors = FilterChipDefaults.filterChipColors(
            selectedContainerColor = OpenCodeAccent.copy(alpha = 0.16f),
            selectedLeadingIconColor = OpenCodeAccent
        )
    )
}
