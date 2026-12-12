package ai.antigem.ui.dsh

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Apps
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeveloperMode
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Pets
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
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
import ai.antigem.data.agent.dsh.DshMcpServer
import ai.antigem.data.rea.ReaManager
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.theme.AppColors
import ai.antigem.theme.ClaudeTerracotta
import ai.antigem.theme.GeminiBlue
import ai.antigem.theme.GeminiPurple
import ai.antigem.theme.QuotaGreen
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.components.AppToastHelper
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.DshAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

/** dsh's transports (the bridge's McpServer.Transport). */
private const val DSH_MCP_STDIO = "stdio"
private const val DSH_MCP_HTTP = "streamable-http"

/** The bridge's server name rule (pkg/dsh/config.go mcpNameRe). */
private val DSH_MCP_NAME = Regex("^[A-Za-z0-9_-]{1,32}$")

/** A server being added or edited: remote (URL + headers) or local (a command dsh starts on the server). */
private data class DshMcpDraft(
    val name: String = "",
    val remote: Boolean = true,
    val url: String = "",
    val headers: String = "",
    val command: String = "",
    val env: String = "",
    val cwd: String = "",
    val disabled: Boolean = false,
    val isNew: Boolean = true
)

/** A quick preset: [draft] opens the server dialog; null opens the plugin picker, or REA's own dialog when [rea]. */
private class DshMcpPreset(
    val name: String,
    val subtitle: String,
    val icon: ImageVector,
    val accent: Color,
    val draft: DshMcpDraft?,
    val rea: Boolean = false,
    /** A built-in single-server Kirino preset: folded under "Individual Kirino servers". */
    val individual: Boolean = false
)

private fun dshHeaderLines(map: Map<String, String>) = map.entries.joinToString("\n") { "${it.key}: ${it.value}" }

private fun dshEnvLines(map: Map<String, String>) = map.entries.joinToString("\n") { "${it.key}=${it.value}" }

/** "Name: value" / "NAME=value" lines → map (blank lines and lines without [sep] skipped). */
private fun parseDshPairs(text: String, sep: Char): Map<String, String> =
    text.lines().map { it.trim() }.filter { it.isNotEmpty() && it.contains(sep) }
        .associate { it.substringBefore(sep).trim() to it.substringAfter(sep).trim() }

/** A command line → its words (quotes keep spaces together). */
private fun splitDshCommand(text: String): List<String> {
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

/** Words → a command line [splitDshCommand] reads back the same. */
private fun joinDshCommand(words: List<String>): String = words.filter { it.isNotEmpty() }.joinToString(" ") { w ->
    when {
        w.contains('"') -> "'$w'"
        w.contains('\'') || w.any { it.isWhitespace() } -> "\"$w\""
        else -> w
    }
}

private fun DshMcpServer.toDraft(): DshMcpDraft =
    if (transport == DSH_MCP_STDIO) DshMcpDraft(
        name = name, remote = false,
        command = joinDshCommand(listOf(command) + args),
        env = dshEnvLines(env), cwd = cwd, disabled = disabled, isNew = false
    ) else DshMcpDraft(
        name = name, url = url, headers = dshHeaderLines(headers), disabled = disabled, isNew = false
    )

private fun DshMcpDraft.toServer(): DshMcpServer {
    val n = name.trim()
    if (remote) {
        return DshMcpServer(name = n, transport = DSH_MCP_HTTP, url = url.trim(), headers = parseDshPairs(headers, ':'), disabled = disabled)
    }
    val words = splitDshCommand(command)
    return DshMcpServer(
        name = n, transport = DSH_MCP_STDIO,
        command = words.firstOrNull().orEmpty(), args = words.drop(1),
        env = parseDshPairs(env, '='), cwd = cwd.trim(), disabled = disabled
    )
}

/** The bridge's checks (pkg/dsh/config.go validateMcp): the error it would give for [list], or null. */
private fun validateDshMcp(list: List<DshMcpServer>): String? {
    val seen = HashSet<String>()
    for (s in list) {
        if (!DSH_MCP_NAME.matches(s.name)) return L.dsh.mcp.mcpServerNamesMayOnlyUse(s.name)
        if (!seen.add(s.name)) return L.dsh.mcp.twoMcpServersAreNamedName(s.name)
        when (s.transport) {
            DSH_MCP_STDIO -> if (s.command.isBlank()) return L.dsh.mcp.mcpServerNameNeedsACommand(s.name)
            DSH_MCP_HTTP -> if (!s.url.startsWith("http://") && !s.url.startsWith("https://")) return "MCP server ${s.name} needs an http(s) URL"
            else -> return L.dsh.mcp.mcpServerNameTransportMustBe(s.name)
        }
    }
    return null
}

/**
 * Settings → DeepSeek Harness → MCP servers: the app's presets (its own MCP servers: browser, terminal, Android, notes,
 * Jarvis, REA…), the servers dsh mounts into every chat (on / off, edit, remove), and adding a remote or local server.
 * The bridge keeps the list (`/api/dsh/config`, saved whole); dsh reads it when it starts, so a change applies once dsh
 * restarts (by itself, on its next idle use). There is no live per-server state to show.
 */
@Composable
fun DshMcpPage(backend: ai.antigem.data.agent.dsh.DshChatBackend, onOpenRea: () -> Unit = {}, onOpenReaGroups: () -> Unit = {}) {
    val settings = backend.settings
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val config by settings.config.collectAsState()
    val loadError by settings.error.collectAsState()
    val restartPending by settings.restartPending.collectAsState()
    val servers = config?.mcp.orEmpty()
    // never save before the list is known: a save replaces the whole list
    val loaded = config != null
    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) } // the server a save runs for
    var draft by remember { mutableStateOf<DshMcpDraft?>(null) }
    var choosePlugin by remember { mutableStateOf(false) }
    var showReaDialog by remember { mutableStateOf(false) }
    var toRemove by remember { mutableStateOf<DshMcpServer?>(null) }
    var chooseKirinoTools by remember { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        withContext(Dispatchers.IO) { settings.load() }
        loading = false
    }
    LaunchedEffect(Unit) { reload() }

    /** Saves the whole [list]; [done] (main thread) gets the error, or null when saved. */
    fun saveList(list: List<DshMcpServer>, forName: String, done: (String?) -> Unit) {
        val invalid = validateDshMcp(list)
        if (invalid != null) {
            done(invalid)
            return
        }
        busy = forName
        // saveMcp turns the list into JSON before handing it on: keep that off the main thread
        scope.launch(Dispatchers.Default) {
            settings.saveMcp(list) { err ->
                busy = null
                done(err)
            }
        }
    }

    /** Adds [server], or puts it in the place of the server named [replaces]. */
    fun putServer(server: DshMcpServer, replaces: String?, done: (String?) -> Unit) {
        val current = settings.config.value?.mcp
        if (current == null) {
            done(settings.error.value ?: L.dsh.mcp.theSettingsAreNotLoadedYet)
            return
        }
        val list = if (replaces != null && current.any { it.name == replaces }) current.map { if (it.name == replaces) server else it }
        else current + server
        saveList(list, server.name, done)
    }

    fun setEnabled(srv: DshMcpServer, on: Boolean) {
        val current = settings.config.value?.mcp ?: return
        saveList(current.map { if (it.name == srv.name) it.copy(disabled = !on) else it }, srv.name) { err ->
            if (err == null) AppToastHelper.showToast(if (on) L.dsh.mcp.nameTurnedOn(srv.name) else L.dsh.mcp.nameTurnedOff(srv.name), ChatToastType.SUCCESS)
            else AppToastHelper.showToast(L.codex.mcp.couldNotChangeNameError(srv.name, err), ChatToastType.ERROR)
        }
    }

    fun removeServer(srv: DshMcpServer) {
        val current = settings.config.value?.mcp ?: return
        saveList(current.filter { it.name != srv.name }, srv.name) { err ->
            if (err == null) AppToastHelper.showToast("${srv.name} removed", ChatToastType.SUCCESS)
            else AppToastHelper.showToast(L.codex.mcp.couldNotRemoveMessage(err), ChatToastType.ERROR)
        }
    }

    val deviceId = remember(context) { ai.antigem.data.remote.LocalServerAuth.key(context) }
    val deviceHeaders = if (deviceId.isNotBlank()) mapOf("X-Device-Id" to deviceId) else emptyMap()
    val bridge = ai.antigem.data.remote.AndroidLocalBridgeServer
    fun local(name: String, path: String) = DshMcpDraft(name = name, url = "http://127.0.0.1:${bridge.DEFAULT_PORT}$path", headers = dshHeaderLines(deviceHeaders))
    // the Network Interceptor preset only while it is on (Settings → Network Interceptor)
    val netcapOn by ai.antigem.data.netcap.NetcapFeature.active.collectAsState()
    val presets = listOfNotNull(
        DshMcpPreset(L.common.customPluginMcp, L.common.pickAnInstalledPlugin, Icons.Outlined.Extension, ClaudeTerracotta, null),
        DshMcpPreset(L.common.pluginDeveloper, L.codex.mcp.buildTestAntigemPlugins, Icons.Outlined.DeveloperMode, GeminiPurple, local(bridge.DEVELOPER_MCP_NAME, "/extension_developer"), individual = true),
        DshMcpPreset(L.common.miniAppDeveloper, L.codex.mcp.buildTestSignMiniApps, Icons.Outlined.Apps, GeminiBlue, local(bridge.MINI_APP_DEVELOPER_MCP_NAME, "/mini_app_developer"), individual = true),
        DshMcpPreset(L.common.browser, L.common.controlTheInAppBrowser, Icons.Outlined.Language, GeminiBlue, local("browser_mcp", "/browser"), individual = true),
        DshMcpPreset(L.common.terminal, L.codex.mcp.runCommandsInTheTerminal, Icons.Outlined.Terminal, QuotaGreen, local("terminal_mcp", "/terminal"), individual = true),
        DshMcpPreset(L.codex.mcp.android, L.codex.mcp.tapTypeReadThisPhone, Icons.Outlined.PhoneAndroid, AppColors.accentTeal, local(bridge.ANDROID_AUTOMATION_MCP_NAME, "/android"), individual = true),
        DshMcpPreset(L.netcap.preset.title, L.netcap.preset.subtitle, Icons.Outlined.NetworkCheck, AppColors.accentIndigo, local(bridge.NETWORK_MCP_NAME, "/network")).takeIf { netcapOn },
        DshMcpPreset(L.common.notesToDos, L.codex.mcp.readEditYourNotes, Icons.Outlined.EditNote, AppColors.warning, local(bridge.NOTES_MCP_NAME, "/notes"), individual = true),
        DshMcpPreset(L.common.jarvis, L.codex.mcp.voiceControlOfThisApp, Icons.Outlined.RecordVoiceOver, AppColors.accentTeal, local(bridge.JARVIS_MCP_NAME, "/jarvis"), individual = true),
        DshMcpPreset(L.common.theme, L.codex.mcp.createSwitchAppThemes, Icons.Outlined.Palette, AppColors.accentAlt, local(bridge.THEME_MCP_NAME, "/theme"), individual = true),
        DshMcpPreset(L.common.language, L.codex.mcp.translateTheAppAddLanguages, Icons.Outlined.Translate, AppColors.accentTeal, local(bridge.LANGUAGE_MCP_NAME, "/language"), individual = true),
        DshMcpPreset(L.pets.packs.mcpTitle, L.pets.packs.mcpSub, Icons.Outlined.Pets, AppColors.accentPink, local(bridge.PET_MCP_NAME, "/pet"), individual = true),
        DshMcpPreset(L.common.stitch, L.codex.mcp.googleStitchUiDesignApiKey, Icons.Outlined.Palette, AppColors.accentPink,
            DshMcpDraft(name = "stitch", url = "https://stitch.googleapis.com/mcp", headers = "X-Goog-Api-Key: ")),
        // REA runs in the terminal's proot-distro Ubuntu; its tile picks the tool groups
        DshMcpPreset("REA", L.codex.mcp.reverseEngineeringApkNative, Icons.Outlined.BugReport, AppColors.accentPink, null, rea = true),
        DshMcpPreset(L.codex.mcp.customServer, L.codex.mcp.anyRemoteHttpOrLocalCommand, Icons.Outlined.Add, DshAccent, DshMcpDraft())
    )
    val kirinoToolsAvailable = ai.antigem.ui.settings.canConfigureKirinoMcp()
    val sectionTitles = presets.mapNotNull { preset -> preset.draft?.let { it.name to preset.name } }.toMap() +
        ("google_flow_mcp" to "Google Flow") + ("app_mcp" to L.settings.kirinoMcp.appGroup)
    val kirinoAllowed = ai.antigem.data.remote.KirinoMcpAccess.allowed(
        context, ai.antigem.data.remote.KirinoMcpAccess.Profile.DSH
    )
    if (chooseKirinoTools && kirinoToolsAvailable) {
        ai.antigem.ui.settings.KirinoMcpPicker(
            profile = ai.antigem.data.remote.KirinoMcpAccess.Profile.DSH,
            sectionTitles = sectionTitles,
            connect = { url, key ->
                suspendCancellableCoroutine { cont ->
                    val name = ai.antigem.data.remote.KirinoMcpAccess.SERVER_NAME
                    val server = DshMcpServer(
                        name = name,
                        transport = DSH_MCP_HTTP,
                        url = url,
                        headers = mapOf(ai.antigem.data.remote.KirinoMcpAccess.TOKEN_HEADER to key),
                        // off stays off: the grants are kept for when the user turns it on
                        disabled = servers.firstOrNull { it.name == name }?.disabled ?: false
                    )
                    putServer(server, null) { err ->
                        cont.resume(if (err == null) Result.success(Unit) else Result.failure(IllegalStateException(err)))
                    }
                }
            },
            onDismiss = {
                chooseKirinoTools = false
                scope.launch { reload() }
            }
        )
    }
    // REA servers: local servers running the rea-mcp launcher (name → env)
    val reaServers = remember(servers) {
        servers.filter { it.transport == DSH_MCP_STDIO && ReaManager.isReaCommand(it.command) }.associate { it.name to it.env }
    }
    if (showReaDialog) ai.antigem.ui.settings.ReaServerDialog(
        agent = "DeepSeek Harness",
        existing = reaServers,
        takenNames = servers.map { it.name }.toSet(),
        canReplace = true,
        onDismiss = { showReaDialog = false },
        onSave = { name, env ->
            showReaDialog = false
            val old = settings.config.value?.mcp?.find { it.name == name }
            val server = (old ?: DshMcpServer(name = name)).copy(
                transport = DSH_MCP_STDIO, command = ReaManager.LAUNCHER, args = emptyList(), env = env, url = "", headers = emptyMap()
            )
            putServer(server, old?.name) { err ->
                if (err == null) AppToastHelper.showToast("$name saved", ChatToastType.SUCCESS)
                else AppToastHelper.showToast(L.codex.mcp.couldNotSaveMessage(err), ChatToastType.ERROR)
            }
        },
        onOpenRea = { showReaDialog = false; onOpenRea() },
        onOpenGroups = { showReaDialog = false; onOpenReaGroups() }
    )
    if (choosePlugin) ai.antigem.ui.settings.WebViewExtensionMcpPicker(onDismiss = { choosePlugin = false }) { extension ->
        val m = ai.antigem.ui.browser.BrowserExtensionManager.instance
        draft = DshMcpDraft(name = m.mcpServerName(extension.id), url = m.mcpUrl(extension.id), headers = dshHeaderLines(deviceHeaders))
        choosePlugin = false
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        ClaudeCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(L.dsh.mcp.toolsDeepseekHarnessCanCall, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Text(
                        L.dsh.mcp.serversAddedHereAreMountedInto,
                        fontSize = 11.5.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
                else IconButton(onClick = { scope.launch { reload() } }) { Icon(Icons.Outlined.Refresh, L.common.refresh) }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                L.common.quickPresets, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                modifier = Modifier.searchableSetting(
                    SettingsSection.DSH_PAGE, L.common.quickPresets, keywords = "add mcp server browser terminal", page = "MCP"
                )
            )
            Spacer(Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ai.antigem.ui.settings.KirinoUltraMaxHero(
                    accent = DshAccent,
                    enabled = kirinoToolsAvailable,
                    toolsOn = kirinoAllowed.size,
                    activeGroups = ai.antigem.ui.settings.activeKirinoGroups(kirinoAllowed, sectionTitles),
                    onClick = { chooseKirinoTools = true }
                )
                val grid: @Composable (List<DshMcpPreset>) -> Unit = { list ->
                    list.chunked(2).forEach { row ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            row.forEach { p ->
                                val d = p.draft
                                val name = d?.name.orEmpty()
                                val added = if (p.rea) reaServers.isNotEmpty()
                                    else name.isNotBlank() && servers.any { it.name == name || (bridge.isDeveloperMcpName(name) && bridge.isDeveloperMcpName(it.name)) }
                                ai.antigem.ui.settings.McpPresetTile(
                                    name = p.name, subtitle = p.subtitle, icon = p.icon, accent = p.accent,
                                    added = added, addedLabel = L.common.added,
                                    // REA can be added more than once (different tool groups)
                                    enabled = loaded && busy == null && (p.rea || !added),
                                    modifier = Modifier.weight(1f).fillMaxHeight()
                                ) {
                                    when {
                                        p.rea -> showReaDialog = true
                                        d == null -> choosePlugin = true
                                        else -> draft = d
                                    }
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
                        name.isNotBlank() && servers.any { it.name == name || (bridge.isDeveloperMcpName(name) && bridge.isDeveloperMcpName(it.name)) }
                    },
                    modifier = Modifier.searchableSetting(
                        SettingsSection.DSH_PAGE, L.settings.kirinoMcp.individualServers,
                        hint = L.settings.kirinoMcp.individualServersHint,
                        keywords = "individual kirino servers browser terminal android notes jarvis theme language pets mini app plugin developer",
                        page = "MCP"
                    )
                ) { grid(individual) }
                grid(presets.filterNot { it.individual })
            }
        }

        ClaudeCard {
            Text(L.codex.mcp.serversCount(servers.size), fontWeight = FontWeight.Bold, fontSize = 14.sp)
            if (restartPending) {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Info, null, tint = AppColors.warning, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        L.dsh.mcp.appliesWhenDeepseekHarnessRestartsIt,
                        fontSize = 11.5.sp, color = AppColors.warning
                    )
                }
            }
            loadError?.let { Text(it, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
            if (loaded && servers.isEmpty()) {
                Text(L.codex.mcp.noneYetAddOneFromThe, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = Modifier.padding(top = 4.dp))
            }
            servers.forEachIndexed { i, srv ->
                if (i > 0) HorizontalDivider(Modifier.padding(vertical = 6.dp), color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
                val isLocal = srv.transport == DSH_MCP_STDIO
                val where = if (isLocal) (listOf(srv.command) + srv.args).joinToString(" ") else srv.url
                val offColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                ai.antigem.ui.settings.McpServerRow(
                    name = srv.name,
                    accent = if (srv.disabled) offColor else DshAccent,
                    detail = where,
                    status = if (isLocal) L.codex.mcp.localCommand else L.codex.mcp.remoteHttp,
                    statusColor = if (srv.disabled) offColor else DshAccent,
                    badges = listOf(if (isLocal) "STDIO" else "HTTP"),
                    error = if (srv.disabled) L.dsh.mcp.offNoChatGetsItsTools else null,
                    busy = busy == srv.name,
                    checked = !srv.disabled,
                    togglesEnabled = busy == null,
                    onToggle = { on -> setEnabled(srv, on) },
                    onEdit = { draft = srv.toDraft() },
                    onRemove = { toRemove = srv }
                )
            }
        }
    }

    toRemove?.let { srv ->
        AlertDialog(
            onDismissRequest = { toRemove = null },
            title = { Text("Remove ${srv.name}?", fontWeight = FontWeight.Bold) },
            text = { Text(L.dsh.mcp.deepseekHarnessChatsWillNoLonger) },
            confirmButton = {
                TextButton(onClick = { toRemove = null; removeServer(srv) }) { Text(L.common.remove, color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { toRemove = null }) { Text(L.common.cancel) } }
        )
    }

    draft?.let { d ->
        DshMcpServerDialog(d, takenNames = servers.map { it.name }.toSet(), onDismiss = { draft = null }) { saved, done ->
            val server = saved.toServer()
            putServer(server, if (saved.isNew) null else d.name) { err ->
                if (err == null) {
                    draft = null
                    AppToastHelper.showToast("${server.name} saved", ChatToastType.SUCCESS)
                }
                done(err)
            }
        }
    }
}

@Composable
private fun DshMcpServerDialog(
    initial: DshMcpDraft,
    takenNames: Set<String>,
    onDismiss: () -> Unit,
    onSave: (DshMcpDraft, (String?) -> Unit) -> Unit
) {
    var d by remember { mutableStateOf(initial) }
    var saving by remember { mutableStateOf(false) }
    var saveError by remember { mutableStateOf<String?>(null) }
    val name = d.name.trim()
    val nameTaken = initial.isNew && name in takenNames
    val nameBad = name.isNotEmpty() && !DSH_MCP_NAME.matches(name)
    val url = d.url.trim()
    val urlOk = url.startsWith("http://") || url.startsWith("https://")
    val ok = name.isNotEmpty() && !nameTaken && !nameBad && if (d.remote) urlOk else splitDshCommand(d.command).isNotEmpty()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (initial.isNew) L.codex.mcp.addAnMcpServer else L.codex.mcp.editName(initial.name), fontWeight = FontWeight.Bold) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OutlinedTextField(
                    d.name, { d = d.copy(name = it) }, label = { Text(L.common.name) }, singleLine = true, enabled = initial.isNew,
                    isError = nameTaken || nameBad, modifier = Modifier.fillMaxWidth(),
                    supportingText = { Text(if (nameTaken) L.dsh.mcp.anotherServerHasThisName else L.dsh.mcp.lettersDigitsAndUpTo32) }
                )
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = d.remote, onClick = { d = d.copy(remote = true) }, label = { Text(L.codex.mcp.remoteHttp) })
                    FilterChip(selected = !d.remote, onClick = { d = d.copy(remote = false) }, label = { Text(L.codex.mcp.localCommand) })
                }
                Spacer(Modifier.height(4.dp))
                if (d.remote) {
                    OutlinedTextField(
                        d.url, { d = d.copy(url = it) }, label = { Text(L.common.url) }, singleLine = true,
                        isError = url.isNotEmpty() && !urlOk, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("https://example.com/mcp") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        d.headers, { d = d.copy(headers = it) }, label = { Text(L.codex.mcp.headersOnePerLineNameValue) },
                        minLines = 2, modifier = Modifier.fillMaxWidth()
                    )
                } else {
                    OutlinedTextField(
                        d.command, { d = d.copy(command = it) }, label = { Text(L.common.command) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        placeholder = { Text("npx -y @modelcontextprotocol/server-filesystem ~/projects") }
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        d.env, { d = d.copy(env = it) }, label = { Text("Environment (one per line, NAME=value)") },
                        minLines = 2, modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(
                        d.cwd, { d = d.copy(cwd = it) }, label = { Text(L.dsh.mcp.workingFolderOptional) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        L.dsh.mcp.itRunsOnTheServerWhere,
                        fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                    )
                }
                saveError?.let {
                    Text(L.codex.mcp.couldNotSaveMessage(it), fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    saving = true
                    saveError = null
                    onSave(d) { err ->
                        saving = false
                        saveError = err
                    }
                },
                enabled = ok && !saving
            ) { Text(if (saving) L.common.saving else L.common.save) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(L.common.cancel) } }
    )
}
