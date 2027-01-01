package ai.antigem.ui.opencode

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Terminal
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.a
import ai.antigem.data.agent.o
import ai.antigem.data.agent.str
import ai.antigem.data.remote.McpToolRegistry.McpEndpoint
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.OpenCodeAccent
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive
import ai.antigem.i18n.L
import ai.antigem.ui.settings.McpHeaderContent
import ai.antigem.ui.settings.McpToolsAccordion
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

/** A server being added or edited: remote (URL + headers) or local (a command OpenCode starts). */
private data class McpDraft(
    val name: String = "",
    val remote: Boolean = true,
    val url: String = "",
    val headers: String = "",
    val command: String = "",
    val env: String = "",
    val isNew: Boolean = true
)

private class OpenCodeMcpPreset(
    val name: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
    val draft: McpDraft?,
    /** A built-in single-server Kirino preset: folded under "Individual Kirino servers". */
    val individual: Boolean = false
)

private fun lines(map: Map<String, String>) = map.entries.joinToString("\n") { "${it.key}: ${it.value}" }

/** "Key: value" / "KEY=value" lines → map (blank lines skipped). */
private fun parsePairs(text: String, sep: Char): Map<String, String> =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() && it.contains(sep) }
        .associate { it.substringBefore(sep).trim() to it.substringAfter(sep).trim() }

/** A command line → its words (quotes keep spaces together). */
private fun splitCommand(text: String): List<String> {
    val out = mutableListOf<String>()
    val cur = StringBuilder()
    var quote: Char? = null
    for (c in text.trim()) {
        when {
            quote != null && c == quote -> quote = null
            quote == null && (c == '"' || c == '\'') -> quote = c
            quote == null && c.isWhitespace() -> if (cur.isNotEmpty()) { out.add(cur.toString()); cur.setLength(0) }
            else -> cur.append(c)
        }
    }
    if (cur.isNotEmpty()) out.add(cur.toString())
    return out
}

/**
 * Settings → OpenCode → MCP servers: the app's presets (its own MCP servers: browser, terminal, Android, notes,
 * Jarvis…), the servers OpenCode knows with their state, and adding a remote or local server. Servers added here are
 * kept in the bridge's OpenCode config, so they survive restarts; the ones from the user's own OpenCode config are shown
 * but changed there.
 */
@Composable
fun OpenCodeMcpPage(backend: OpenCodeChatBackend) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var servers by remember { mutableStateOf<List<OpenCodeBridgeClient.McpServer>>(emptyList()) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var draft by remember { mutableStateOf<McpDraft?>(null) }
    var toggling by remember { mutableStateOf<String?>(null) } // server being turned off or on
    var chooseKirinoTools by remember { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        backend.client.mcpList().onSuccess { servers = it; error = null }.onFailure { error = it.message }
        loading = false
    }
    LaunchedEffect(Unit) { reload() }

    val deviceId = remember(context) { ai.antigem.data.remote.LocalServerAuth.key(context) }
    val deviceHeaders = if (deviceId.isNotBlank()) mapOf("X-Device-Id" to deviceId) else emptyMap()
    val bridge = ai.antigem.data.remote.AndroidLocalBridgeServer
    fun local(endpoint: McpEndpoint) = McpDraft(name = endpoint.serverName, url = endpoint.urlAt("http://127.0.0.1:${bridge.DEFAULT_PORT}"), headers = lines(deviceHeaders))
    val presets = listOfNotNull(
        OpenCodeMcpPreset(L.common.customPluginMcp, L.common.pickAnInstalledPlugin, Icons.Outlined.Extension, windowColors.primary, null),
        OpenCodeMcpPreset(L.common.miniAppDeveloper, L.opencode.mcp.buildTestSignMiniApps, Icons.Outlined.Apps, windowColors.info, local(McpEndpoint.MINI_APP_DEVELOPER), individual = true),
        OpenCodeMcpPreset(L.common.browser, L.common.controlTheInAppBrowser, Icons.Outlined.Language, windowColors.info, local(McpEndpoint.BROWSER), individual = true),
        OpenCodeMcpPreset(L.common.terminal, L.opencode.mcp.runCommandsInTheTerminal, Icons.Outlined.Terminal, windowColors.success, local(McpEndpoint.TERMINAL), individual = true),
        OpenCodeMcpPreset(L.common.notesToDos, L.opencode.mcp.readEditYourNotes, Icons.Outlined.EditNote, windowColors.warning, local(McpEndpoint.NOTES), individual = true),
        OpenCodeMcpPreset(L.common.theme, L.opencode.mcp.createSwitchAppThemes, Icons.Outlined.Palette, windowColors.accentAlt, local(McpEndpoint.THEME), individual = true),
        OpenCodeMcpPreset(L.common.language, L.opencode.mcp.translateTheAppAddLanguages, Icons.Outlined.Translate, windowColors.accentTeal, local(McpEndpoint.LANGUAGE), individual = true),
        OpenCodeMcpPreset(L.common.stitch, L.opencode.mcp.googleStitchUiDesignApiKey, Icons.Outlined.Palette, windowColors.accentPink,
            McpDraft(name = "stitch", url = "https://stitch.googleapis.com/mcp", headers = "X-Goog-Api-Key: ")),
        // REA runs in the terminal's proot-distro Ubuntu; its tile picks the tool groups
        OpenCodeMcpPreset("REA", L.opencode.mcp.reverseEngineeringApkNative, Icons.Outlined.BugReport, windowColors.accentPink, null)
    ).filterNotNull()
    val kirinoToolsAvailable = ai.antigem.ui.settings.canConfigureKirinoMcp()
    val sectionTitles = presets.mapNotNull { preset -> preset.draft?.let { it.name to preset.name } }.toMap() +
        (McpEndpoint.APP.serverName to L.settings.kirinoMcp.appGroup)
    val kirinoAllowed = ai.antigem.data.remote.KirinoMcpAccess.allowed(
        context, ai.antigem.data.remote.KirinoMcpAccess.Profile.OPENCODE
    )
    if (chooseKirinoTools && kirinoToolsAvailable) {
        ai.antigem.ui.settings.KirinoMcpPicker(
            profile = ai.antigem.data.remote.KirinoMcpAccess.Profile.OPENCODE,
            sectionTitles = sectionTitles,
            connect = { url, key ->
                backend.client.mcpList().fold(
                    onSuccess = { configured ->
                        val name = ai.antigem.data.remote.KirinoMcpAccess.SERVER_NAME
                        val existing = configured.firstOrNull { it.name == name }
                        when {
                            !ai.antigem.ui.settings.canConfigureKirinoMcp() ->
                                Result.failure(IllegalStateException(L.settings.kirinoMcp.localOnly))
                            existing != null && !ai.antigem.data.remote.KirinoMcpAccess.ownsUrl(
                                ai.antigem.data.remote.KirinoMcpAccess.Profile.OPENCODE, existing.config.str("url")
                            ) ->
                                Result.failure(IllegalStateException(L.settings.kirinoMcp.existingOtherServer))
                            existing?.config.str("url") == url &&
                                existing?.config.o("headers").str(ai.antigem.data.remote.KirinoMcpAccess.TOKEN_HEADER) == key -> when {
                                // off: the new grants stay saved and apply when it is turned on
                                existing?.status == "disabled" -> Result.success(Unit)
                                // on but working: reconnecting would pull tools from under a running turn
                                ai.antigem.data.jarvis.JarvisController.vm.isAnyGenerationOrTaskActive.value -> Result.success(Unit)
                                // on: reconnect so the running server lists the new grants
                                else -> backend.client.setMcpEnabled(name, false).fold(
                                    onSuccess = { backend.client.setMcpEnabled(name, true) },
                                    onFailure = { Result.failure(it) }
                                )
                            }
                            else -> backend.client.addRemoteMcp(name, url, mapOf(ai.antigem.data.remote.KirinoMcpAccess.TOKEN_HEADER to key))
                        }
                    },
                    onFailure = { Result.failure(it) }
                )
            },
            onDismiss = {
                chooseKirinoTools = false
                scope.launch { reload() }
            }
        )
    }

    ClaudeCard {
        McpHeaderContent(
            accent = OpenCodeAccent,
            title = L.opencode.mcp.toolsOpencodeCanCall,
            configPath = "~/.antigem_bridge/opencode/opencode.json",
            description = L.opencode.mcp.serversAddedHereWorkInEvery,
            loading = loading,
            onRefresh = { scope.launch { reload() } },
            onAdd = { draft = McpDraft() },
            refreshModifier = Modifier.searchableSetting(
                SettingsSection.OPENCODE_PAGE, L.common.refresh, keywords = "reload reconnect servers tools", page = "MCP"
            ),
            addModifier = Modifier.searchableSetting(
                SettingsSection.OPENCODE_PAGE, L.settings.dialog.addServer, keywords = "new mcp stdio remote url", page = "MCP"
            )
        )
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            L.common.quickPresets, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
            modifier = Modifier.searchableSetting(
                SettingsSection.OPENCODE_PAGE, L.common.quickPresets, keywords = "add mcp server browser terminal", page = "MCP"
            )
        )
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ai.antigem.ui.settings.KirinoUltraMaxHero(
                accent = OpenCodeAccent,
                enabled = kirinoToolsAvailable,
                toolsOn = kirinoAllowed.size,
                activeGroups = ai.antigem.ui.settings.activeKirinoGroups(kirinoAllowed, sectionTitles),
                onClick = { chooseKirinoTools = true }
            )
            val grid: @Composable (List<OpenCodeMcpPreset>) -> Unit = { list ->
                list.chunked(2).forEach { row ->
                    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEach { p ->
                            val d = p.draft
                            val name = d?.name.orEmpty()
                            val added = name.isNotBlank() && servers.any { it.name == name }
                            ai.antigem.ui.settings.McpPresetTile(
                                name = p.name, subtitle = p.subtitle, icon = p.icon, accent = p.accent,
                                added = added, addedLabel = L.common.added,
                                enabled = !added,
                                modifier = Modifier.weight(1f).fillMaxHeight()
                            ) {
                                d?.let { draft = it }
                            }
                        }
                        if (row.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            val individual = presets.filter { it.individual }
            ai.antigem.ui.settings.IndividualKirinoServersSection(
                addedCount = individual.count { p ->
                    val name = p.draft?.name.orEmpty()
                    name.isNotBlank() && servers.any { it.name == name }
                },
                modifier = Modifier.searchableSetting(
                    SettingsSection.OPENCODE_PAGE, L.settings.kirinoMcp.individualServers,
                    hint = L.settings.kirinoMcp.individualServersHint,
                    keywords = "individual kirino servers browser terminal android notes jarvis theme language pets mini app plugin developer",
                    page = "MCP"
                )
            ) { grid(individual) }
            grid(presets.filterNot { it.individual })
        }
    }

    Column {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Configured Servers (${servers.size})",
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp)
            )
            if (servers.isNotEmpty()) {
                val totalTools = servers.sumOf { it.tools.size }
                Text(
                    text = L.settings.dialog.totaltoolsToolsAvailable(totalTools),
                    fontSize = 11.5.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
        }
        error?.let { Text(it, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
        if (servers.isEmpty() && error == null) {
            Text(L.opencode.mcp.noneYetAddOneFromThe, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))
        }
        servers.forEach { srv ->
            val (label, color) = when (srv.status) {
                "connected" -> L.common.ready to windowColors.success
                "failed" -> L.common.failed to MaterialTheme.colorScheme.error
                "disabled" -> L.common.disabled to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                "needs_auth", "needs_client_registration" -> L.common.needsSignIn to windowColors.warning
                "pending" -> L.common.connecting to windowColors.warning
                null -> L.opencode.mcp.connectsWithTheNextChat to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
                else -> srv.status to MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            }
            val isRemote = srv.config?.str("url") != null || srv.config?.str("type") == "remote"
            val cmdText = if (isRemote) {
                srv.config?.str("url").orEmpty()
            } else {
                srv.config?.a("command").orEmpty().joinToString(" ") { (it as? JsonPrimitive)?.content.orEmpty() }.trim()
            }
            val headers = srv.config?.o("headers")
            val transport = when {
                srv.config?.str("type") == "local" -> "STDIO"
                srv.config?.str("url") != null -> "HTTP"
                else -> null
            }
            ai.antigem.ui.settings.McpServerRow(
                name = srv.name,
                accent = OpenCodeAccent,
                badges = listOfNotNull(
                    transport,
                    if (srv.tools.isNotEmpty()) L.settings.dialog.discoveredTools(srv.tools.size) else null
                ),
                status = label + if (!srv.saved) L.opencode.mcp.fromYourOpencodeConfig else "",
                statusColor = color,
                error = srv.error,
                busy = toggling == srv.name,
                checked = srv.status != "disabled",
                togglesEnabled = toggling == null,
                onRefresh = if (!loading) { { scope.launch { reload() } } } else null,
                onToggle = { on ->
                    toggling = srv.name
                    scope.launch {
                        backend.client.setMcpEnabled(srv.name, on)
                            .onSuccess { AppToastHelper.showToast(if (on) L.opencode.mcp.nameTurnedOnNewChatsStart(srv.name) else L.opencode.mcp.nameTurnedOffNewChatsWont(srv.name), ChatToastType.SUCCESS) }
                            .onFailure { AppToastHelper.showToast(L.opencode.mcp.couldNotChangeNameError(srv.name, it.message.orEmpty()), ChatToastType.ERROR) }
                        reload()
                        toggling = null
                    }
                },
                onEdit = if (srv.saved) {
                    {
                        val c = srv.config
                        draft = if (c?.str("type") == "local") McpDraft(
                            name = srv.name, remote = false,
                            command = c.a("command").orEmpty().joinToString(" ") { e -> (e as? JsonPrimitive)?.content.orEmpty().let { if (it.contains(' ')) "\"$it\"" else it } },
                            env = c.o("environment")?.entries?.joinToString("\n") { "${it.key}=${(it.value as? JsonPrimitive)?.content.orEmpty()}" }.orEmpty(),
                            isNew = false
                        ) else McpDraft(
                            name = srv.name, url = c.str("url").orEmpty(),
                            headers = c.o("headers")?.entries?.joinToString("\n") { "${it.key}: ${(it.value as? JsonPrimitive)?.content.orEmpty()}" }.orEmpty(),
                            isNew = false
                        )
                    }
                } else {
                    null
                },
                onRemove = if (srv.saved) {
                    {
                        scope.launch {
                            backend.client.removeMcp(srv.name)
                                .onSuccess { AppToastHelper.showToast("${srv.name} removed", ChatToastType.SUCCESS) }
                                .onFailure { AppToastHelper.showToast(L.opencode.mcp.couldNotRemoveMessage(it.message), ChatToastType.ERROR) }
                            reload()
                        }
                    }
                } else {
                    null
                },
                details = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        if (cmdText.isNotBlank()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                            ) {
                                Text(
                                    text = if (isRemote) "URL: $cmdText" else "> $cmdText",
                                    fontSize = 11.5.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                                )
                            }
                        }
                        if (isRemote && !headers.isNullOrEmpty()) {
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(6.dp),
                                color = windowColors.info.copy(alpha = 0.08f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Key,
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                        tint = windowColors.info
                                    )
                                    Text(
                                        text = L.settings.dialog.headersValue(headers?.keys?.joinToString(", ").orEmpty()),
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = windowColors.info
                                    )
                                }
                            }
                        }
                        if (srv.tools.isNotEmpty()) McpToolsAccordion(srv.tools)
                    }
                }
            )
        }
    }

    draft?.let { d ->
        McpServerDialog(d, onDismiss = { draft = null }) { saved, done ->
            scope.launch {
                val r = if (saved.remote) backend.client.addRemoteMcp(saved.name.trim(), saved.url.trim(), parsePairs(saved.headers, ':'))
                else backend.client.addLocalMcp(saved.name.trim(), splitCommand(saved.command), parsePairs(saved.env, '='))
                r.onSuccess {
                    AppToastHelper.showToast("${saved.name.trim()} saved", ChatToastType.SUCCESS)
                    draft = null
                    reload()
                }.onFailure { AppToastHelper.showToast(L.opencode.mcp.couldNotSaveMessage(it.message), ChatToastType.ERROR) }
                done()
            }
        }
    }
}

@Composable
private fun McpServerDialog(initial: McpDraft, onDismiss: () -> Unit, onSave: (McpDraft, () -> Unit) -> Unit) {
    var d by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    val nameOk = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{0,63}$").matches(d.name.trim())
    val ok = nameOk && if (d.remote) d.url.trim().let { it.startsWith("http://") || it.startsWith("https://") } else splitCommand(d.command).isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.isNew) L.opencode.mcp.addAnMcpServer else L.opencode.mcp.editName(initial.name), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    d.name, { d = d.copy(name = it) }, label = { Text(L.common.name) }, singleLine = true, enabled = initial.isNew,
                    isError = d.name.isNotBlank() && !nameOk, modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.remote, onClick = { d = d.copy(remote = true) }, label = { Text(L.opencode.mcp.remoteHttp) })
                    FilterChip(selected = !d.remote, onClick = { d = d.copy(remote = false) }, label = { Text(L.opencode.mcp.localCommand) })
                }
                Spacer(Modifier.height(4.dp))
                if (d.remote) {
                    OutlinedTextField(d.url, { d = d.copy(url = it) }, label = { Text(L.common.url) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("https://example.com/mcp") })
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(d.headers, { d = d.copy(headers = it) }, label = { Text(L.opencode.mcp.headersOnePerLineNameValue) },
                        minLines = 2, modifier = Modifier.fillMaxWidth())
                } else {
                    OutlinedTextField(d.command, { d = d.copy(command = it) }, label = { Text(L.common.command) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("npx -y @modelcontextprotocol/server-filesystem ~/projects") })
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(d.env, { d = d.copy(env = it) }, label = { Text("Environment (one per line, KEY=value)") },
                        minLines = 2, modifier = Modifier.fillMaxWidth())
                    Text(L.opencode.mcp.itRunsOnTheServerIn, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                }
            }
        },
        confirmButton = {
            Button(onClick = { saving = true; onSave(d) { saving = false } }, enabled = ok && !saving) { Text(if (saving) L.common.saving else L.common.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
