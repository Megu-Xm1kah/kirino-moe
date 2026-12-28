package ai.antigem.ui.dsh

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.WarningAmber
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import ai.antigem.theme.LocalWindowColors
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.dsh.DshConnectionTest
import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.dsh.DshMcpRelayClient
import ai.antigem.data.agent.dsh.DshMcpRelayStatus
import ai.antigem.data.agent.dsh.DshState
import ai.antigem.data.agent.dsh.DshStatus
import ai.antigem.data.agent.dsh.RelayState
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteBaseUrl
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.box.Box
import ai.antigem.data.box.BoxRegistry
import ai.antigem.ui.claude.ClaudeCard
import ai.antigem.ui.cloud.CloudDesktopSessions
import ai.antigem.ui.components.DshAccent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import ai.antigem.i18n.L
import ai.antigem.ui.settings.SettingsSection
import ai.antigem.ui.settings.SettingsSectionList
import ai.antigem.ui.settings.SettingsSectionSpec
import ai.antigem.ui.settings.SettingsSubPageHero
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription

/** The pages of Settings → DeepSeek Harness (each opens from its row list). */
enum class DshSettingsPage(private val titleText: () -> String, private val subtitleText: () -> String) {
    SERVER({ L.dsh.settings.remoteServer }, { L.dsh.settings.remoteServerSubtitle }),
    PROVIDERS({ L.dsh.settings.providersModels }, { L.dsh.settings.apiKeysYourOwnEndpointsThe }),
    MCP({ L.dsh.settings.mcpServers }, { L.dsh.settings.toolsEveryDeepseekHarnessChatCan }),
    PLUGINS({ L.dsh.settings.plugins }, { L.dsh.settings.dshsOwnPluginsFromNpmOr }),
    SKILLS({ L.dsh.settings.skillsTitle }, { L.dsh.settings.skillsSubtitle }),
    BROWSER({ L.dsh.settings.browserAccess }, { L.dsh.settings.dshsWebPageForTheSame }),
    PERMISSIONS({ L.dsh.settings.permissions }, { L.dsh.settings.whatDshMayDoOnThis });
    val title: String get() = titleText()
    val subtitle: String get() = subtitleText()
}

/** Settings → DeepSeek Harness: one row per page, each with its current state. */
@Composable
fun DshSettingsGroup(backend: DshChatBackend, cardBg: Color, onOpen: (DshSettingsPage) -> Unit) {
    val windowColors = LocalWindowColors.current
    val state by backend.state.collectAsState()
    val status by backend.status.collectAsState()
    val config by backend.settings.config.collectAsState()
    val approvals by backend.approvals.collectAsState()
    LaunchedEffect(Unit) {
        backend.refreshStatus()
        backend.settings.load()
        backend.refreshApprovals()
    }
    fun row(page: DshSettingsPage, icon: androidx.compose.ui.graphics.vector.ImageVector, value: String? = null, valueColor: Color? = null) =
        ai.antigem.ui.settings.SettingsRowItem(icon, DshAccent, page.title, value, valueColor) { onOpen(page) }
    val c = config
    val keys = c?.let { cfg -> cfg.providers.count { cfg.hasKey(it.id) } + cfg.custom_providers.size } ?: 0
    val ready = state == DshState.READY
    val serverValue = if (ready) listOfNotNull(status?.version?.ifBlank { null }, if (status?.running == true) L.dsh.settings.stateRunning else null).joinToString(" · ").ifBlank { state.label }
        else state.label
    SettingsSectionList(
        cardBg = cardBg,
        header = {
            SettingsSubPageHero(
                icon = Icons.Outlined.Terminal, tint = DshAccent,
                title = SettingsSection.DSH.title,
                subtitle = SettingsSection.DSH.subtitle,
                badge = serverValue,
                badgeColor = if (ready) DshAccent else MaterialTheme.colorScheme.error,
                cardBg = cardBg
            )
        },
        sections = listOf(
            SettingsSectionSpec(
                title = L.settings.dialog.serverModels,
                items = listOf(
                    row(DshSettingsPage.SERVER, Icons.Outlined.Dns, serverValue,
                        if (ready) DshAccent else MaterialTheme.colorScheme.error),
                    row(DshSettingsPage.PROVIDERS, Icons.Outlined.Cloud, if (keys > 0) "$keys set up" else L.dsh.settings.noKeyYet,
                        if (keys > 0) null else windowColors.warning)
                )
            ),
            SettingsSectionSpec(
                title = L.settings.dialog.toolsAccess,
                items = listOf(
                    row(DshSettingsPage.MCP, Icons.Outlined.Hub, c?.mcp?.count { !it.disabled }?.takeIf { it > 0 }?.let { "$it on" }),
                    row(DshSettingsPage.PLUGINS, Icons.Outlined.Extension),
                    row(DshSettingsPage.SKILLS, Icons.Outlined.Psychology),
                    row(DshSettingsPage.BROWSER, Icons.Outlined.Language, if (c?.web == true) L.dsh.settings.on else L.common.off),
                    row(DshSettingsPage.PERMISSIONS, Icons.Outlined.WarningAmber, ai.antigem.ui.dsh.dshApprovalLabel(approvals.default),
                        if (approvals.default == ai.antigem.data.agent.dsh.DshApprovals.FULL) windowColors.warning else null)
                )
            )
        )
    )
}

/** One page of Settings → DeepSeek Harness. */
@Composable
fun DshSettingsScreen(
    backend: DshChatBackend,
    page: DshSettingsPage = DshSettingsPage.SERVER
) {
    when (page) {
        DshSettingsPage.PROVIDERS -> DshProvidersPage(backend)
        DshSettingsPage.MCP -> DshMcpPage(backend)
        DshSettingsPage.PLUGINS -> DshPluginsPage(backend)
        DshSettingsPage.SKILLS -> Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // ~/.dsh/skills, which dsh watches: a skill added or turned off applies without a restart
            ai.antigem.ui.settings.AgentSkillsPanel(ai.antigem.domain.model.AgentKind.DSH, DshAccent)
        }
        DshSettingsPage.SERVER -> DshServerPage(backend)
        DshSettingsPage.BROWSER -> DshBrowserPage(backend)
        DshSettingsPage.PERMISSIONS -> DshPermissionsPage(backend)
    }
}

@Composable
private fun Muted(text: String, modifier: Modifier = Modifier) =
    Text(text, fontSize = 12.sp, lineHeight = 16.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f), modifier = modifier)

/**
 * The remote connection: where the dsh-bridge runs, its token, and whether dsh there may call this phone's
 * Kirino MCP back over the relay. Saves go through [DshPreferences] and re-sync the relay immediately.
 */
@Composable
private fun RemoteDshCard(backend: DshChatBackend) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val prefs = backend.prefs
    val registry = remember { BoxRegistry.of(context) }
    val boxes by registry.boxes.collectAsState()
    val activeId by registry.activeId.collectAsState()
    val relayEnabled by prefs.mcpRelayEnabled.collectAsState()
    val relayState by DshMcpRelayClient.state.collectAsState()
    var selectedId by remember { mutableStateOf(activeId) }
    // Follow the list: keep the selection while it exists, else the active box, else the first.
    LaunchedEffect(boxes, activeId) {
        if (boxes.none { it.id == selectedId }) {
            selectedId = boxes.firstOrNull { it.id == activeId }?.id
                ?: boxes.firstOrNull()?.id.orEmpty()
        }
    }
    val selected = boxes.firstOrNull { it.id == selectedId }
    var urlText by remember(selectedId, selected?.dshUrl) { mutableStateOf(selected?.dshUrl.orEmpty()) }
    var tokenText by remember(selectedId, selected?.dshToken) { mutableStateOf(selected?.dshToken.orEmpty()) }
    var testing by remember { mutableStateOf(false) }
    var testText by remember { mutableStateOf<String?>(null) }
    var testFailed by remember { mutableStateOf(false) }
    // Bumped for every probe and every selection change: only the newest probe may render.
    var testGeneration by remember { mutableStateOf(0) }
    var adding by remember { mutableStateOf(false) }
    var renamingId by remember { mutableStateOf<String?>(null) }
    var removingId by remember { mutableStateOf<String?>(null) }
    var draftName by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    // A probe belongs to one box: switching boxes drops its busy state and its result.
    LaunchedEffect(selectedId) {
        testGeneration++
        testing = false
        testFailed = false
        testText = null
    }

    // The bridge client reads DshPreferences' flows, so the active box is pushed there too.
    fun syncActive() {
        val box = registry.active.value ?: return
        prefs.setRemoteUrl(box.dshUrl)
        prefs.setRemoteToken(box.dshToken)
    }

    fun saveHost(url: String, token: String) {
        val box = selected ?: return
        registry.updateDshHost(box.id, url, token)
        if (box.id == activeId) syncActive()
        DshMcpRelayClient.syncConfig(context)
    }

    // The probe takes the box's URL and token directly, so testing never touches the app's
    // active box (the shared client keeps following it for chats and the relay).
    fun testSelected() {
        if (selected == null) return
        val url = urlText
        val token = tokenText
        val generation = ++testGeneration
        testing = true
        testText = null
        scope.launch {
            val r = probeDshConnection(url, token)
            // A newer probe (or a box switch) superseded this one: drop its result.
            if (testGeneration != generation) return@launch
            testing = false
            testFailed = r.isFailure
            testText = r.fold(
                onSuccess = { t ->
                    val st = t.status
                    buildString {
                        append(L.dsh.settings.connectionHealth).append(" OK")
                        append(" · dsh ").append(st.version.ifBlank { "?" })
                        if (st.running) append(" · ").append(L.dsh.settings.stateRunning)
                        append(" · Node ").append(st.node_version.ifBlank { "?" })
                        append(" · ").append(L.dsh.settings.mcpRelay).append(": ")
                            .append(if (t.relay.connected) L.dsh.settings.relayConnected else L.dsh.settings.relayDisconnected)
                        if (t.relay.port > 0) append(" (").append(t.relay.host).append(':').append(t.relay.port).append(')')
                    }
                },
                onFailure = { e -> "${L.dsh.settings.connectionFailed}: ${e.message}" }
            )
        }
    }

    fun uniqueId(name: String): String {
        val base = name.trim().lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').ifEmpty { "box" }
        var id = base
        var n = 2
        while (boxes.any { it.id == id }) {
            id = "$base-$n"
            n++
        }
        return id
    }

    ClaudeCard {
        Text(L.dsh.settings.remoteServer, fontWeight = FontWeight.Bold, fontSize = 14.sp)
        Muted(L.dsh.settings.remoteServerSubtitle)
        Spacer(Modifier.height(10.dp))
        // One chip per box, a check on the active one; picking one edits that box below.
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            boxes.forEach { box ->
                FilterChip(
                    selected = box.id == selectedId,
                    onClick = { selectedId = box.id },
                    label = { Text(box.name) },
                    leadingIcon = if (box.id == activeId) {
                        { Icon(Icons.Outlined.Check, L.common.active, Modifier.size(16.dp)) }
                    } else null
                )
            }
        }
        Spacer(Modifier.height(4.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            SearchableSetting(SettingsSection.DSH_PAGE, L.common.add, keywords = "box machine server create", page = "SERVER") {
                TextButton(onClick = { draftName = ""; adding = true }) { Text(L.common.add) }
            }
            SearchableSetting(SettingsSection.DSH_PAGE, L.common.rename, keywords = "box machine server name", page = "SERVER") {
                TextButton(
                    onClick = { selected?.let { draftName = it.name; renamingId = it.id } },
                    enabled = selected != null
                ) { Text(L.common.rename) }
            }
            SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.remove, keywords = "box machine server delete", page = "SERVER") {
                TextButton(
                    onClick = { removingId = selected?.id },
                    // Keep at least one box to configure and test.
                    enabled = selected != null && boxes.size > 1
                ) { Text(L.dsh.settings.remove) }
            }
            SearchableSetting(SettingsSection.DSH_PAGE, L.common.active, keywords = "set active box machine switch use", page = "SERVER") {
                TextButton(
                    onClick = { selected?.let { box -> registry.setActive(box.id); syncActive() } },
                    enabled = selected != null && selected.id != activeId
                ) { Text(L.common.active) }
            }
        }
        Spacer(Modifier.height(6.dp))
        SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.remoteUrl, hint = L.dsh.settings.remoteUrlHint, keywords = "remote url address instabox bridge host", page = "SERVER") {
        Column {
        Text(L.dsh.settings.remoteUrl, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = urlText,
            onValueChange = { urlText = it },
            enabled = selected != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            supportingText = { Text(L.dsh.settings.remoteUrlHint, fontSize = 11.sp) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { saveHost(urlText, selected?.dshToken.orEmpty()) },
                enabled = selected != null && urlText.trim() != selected.dshUrl,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
            ) { Text(L.common.save) }
        }
        }
        }
        Spacer(Modifier.height(6.dp))
        SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.bridgeToken, hint = L.dsh.settings.bridgeTokenHint, keywords = "token password credential dsh bridge token", page = "SERVER") {
        Column {
        Text(L.dsh.settings.bridgeToken, fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold)
        OutlinedTextField(
            value = tokenText,
            onValueChange = { tokenText = it },
            enabled = selected != null,
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            supportingText = { Text(L.dsh.settings.bridgeTokenHint, fontSize = 11.sp) },
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.End, modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { saveHost(selected?.dshUrl.orEmpty(), tokenText) },
                enabled = selected != null && tokenText.trim() != selected.dshToken,
                shape = RoundedCornerShape(12.dp),
                colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
            ) { Text(L.common.save) }
        }
        }
        }
        Spacer(Modifier.height(10.dp))
        SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.mcpRelay, hint = L.dsh.settings.mcpRelayHint, keywords = "relay mcp kirino chat phone callback reverse", page = "SERVER") {
        Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(L.dsh.settings.mcpRelay, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                Muted(L.dsh.settings.mcpRelayHint)
            }
            Spacer(Modifier.width(8.dp))
            Switch(
                checked = relayEnabled,
                onCheckedChange = { v ->
                    prefs.setMcpRelayEnabled(v)
                    DshMcpRelayClient.syncConfig(context)
                },
                colors = SwitchDefaults.colors(checkedTrackColor = DshAccent),
                modifier = Modifier.semantics { contentDescription = L.dsh.settings.mcpRelay }
            )
        }
        val relayText = when (val s = relayState) {
            RelayState.Connected -> L.dsh.settings.relayConnected
            RelayState.Connecting -> L.dsh.settings.relayConnecting
            RelayState.Disconnected -> L.dsh.settings.relayDisconnected
            RelayState.Disabled -> L.dsh.settings.relayOff
            is RelayState.Error -> "${L.dsh.settings.relayError}: ${s.message}"
        }
        Text(
            relayText,
            fontSize = 12.sp,
            color = if (relayState == RelayState.Connected) DshAccent else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            modifier = Modifier.padding(top = 6.dp)
        )
        }
        }
        Spacer(Modifier.height(10.dp))
        SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.testConnection, keywords = "test connection health check diagnose", page = "SERVER") {
        Column {
        Button(
            onClick = { testSelected() },
            enabled = !testing && selected != null,
            shape = RoundedCornerShape(12.dp),
            colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)
        ) { Text(if (testing) L.dsh.settings.testing else L.dsh.settings.testConnection) }
        testText?.let { text ->
            Text(
                text,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = if (testFailed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                modifier = Modifier.padding(top = 8.dp)
            )
        }
        }
        }
    }

    if (adding) {
        AlertDialog(
            onDismissRequest = { adding = false },
            title = { Text(L.common.add) },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    label = { Text(L.common.name) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = draftName.trim()
                        if (name.isNotEmpty()) {
                            val id = uniqueId(name)
                            registry.upsert(Box(id = id, name = name, instaboxMachine = "", dshUrl = "", dshToken = ""))
                            selectedId = id
                            adding = false
                        }
                    },
                    enabled = draftName.trim().isNotEmpty()
                ) { Text(L.common.add) }
            },
            dismissButton = {
                TextButton(onClick = { adding = false }) { Text(L.dsh.settings.cancel) }
            }
        )
    }

    val renameTarget = boxes.firstOrNull { it.id == renamingId }
    if (renamingId != null && renameTarget != null) {
        AlertDialog(
            onDismissRequest = { renamingId = null },
            title = { Text(L.common.rename) },
            text = {
                OutlinedTextField(
                    value = draftName,
                    onValueChange = { draftName = it },
                    label = { Text(L.common.name) },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val name = draftName.trim()
                        if (name.isNotEmpty()) {
                            registry.upsert(renameTarget.copy(name = name))
                            renamingId = null
                        }
                    },
                    enabled = draftName.trim().isNotEmpty()
                ) { Text(L.common.save) }
            },
            dismissButton = {
                TextButton(onClick = { renamingId = null }) { Text(L.dsh.settings.cancel) }
            }
        )
    }

    val removeTarget = boxes.firstOrNull { it.id == removingId }
    if (removingId != null && removeTarget != null) {
        AlertDialog(
            onDismissRequest = { removingId = null },
            title = { Text(L.dsh.settings.remove) },
            text = { Text("${L.dsh.settings.remove} ${removeTarget.name}?") },
            confirmButton = {
                TextButton(onClick = {
                    // A running desktop of that box is stopped and dropped with it.
                    CloudDesktopSessions.discard(removeTarget.id)
                    registry.remove(removeTarget.id)
                    registry.forgetInstaBoxKey(removeTarget.id)
                    syncActive()
                    // Show the box that is active now, with its host, right away.
                    selectedId = registry.activeId.value
                    removingId = null
                }) { Text(L.dsh.settings.remove) }
            },
            dismissButton = {
                TextButton(onClick = { removingId = null }) { Text(L.dsh.settings.cancel) }
            }
        )
    }
}

/** The remote process (start/stop/restart), its log, and what the bridge host reports. */
@Composable
private fun DshServerPage(backend: DshChatBackend) {
    val windowColors = LocalWindowColors.current
    val scope = rememberCoroutineScope()
    val state by backend.state.collectAsState()
    val status by backend.status.collectAsState()
    val job by backend.cliJob.collectAsState()
    val config by backend.settings.config.collectAsState()
    val jobRunning = job?.running == true
    var loading by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var showLog by remember { mutableStateOf(false) }

    suspend fun reload() {
        loading = true
        backend.refreshStatus()
        backend.settings.load()
        loading = false
    }
    LaunchedEffect(Unit) {
        backend.refreshCliJob()
        reload()
    }
    LaunchedEffect(jobRunning) { if (!jobRunning && job != null) reload() }
    fun done(okText: String): (String?) -> Unit = { err ->
        busy = false
        ai.antigem.ui.components.AppToastHelper.showToast(err ?: okText,
            if (err == null) ai.antigem.ui.components.ChatToastType.SUCCESS else ai.antigem.ui.components.ChatToastType.ERROR)
        scope.launch { reload() }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        RemoteDshCard(backend)
        val st = status
        ClaudeCard(Modifier.searchableSetting(
            SettingsSection.DSH_PAGE, L.dsh.settings.deepseekHarness, hint = L.dsh.settings.restartingOrStoppingEndsRepliesThat,
            keywords = "install update restart stop version", page = "SERVER"
        )) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                ai.antigem.ui.agents.AgentMark(ai.antigem.domain.model.AgentKind.DSH, size = 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(L.dsh.settings.deepseekHarness, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Text(
                        when {
                            st?.installed == true -> listOfNotNull(
                                st.version.ifBlank { null }?.let { "dsh $it" },
                                when {
                                    st.starting -> L.dsh.settings.stateStarting
                                    st.running -> L.dsh.settings.stateRunning
                                    else -> L.dsh.settings.startsWhenNeeded
                                }
                            ).joinToString(" · ")
                            else -> state.label
                        },
                        fontSize = 12.sp, color = if (state == DshState.READY) DshAccent else MaterialTheme.colorScheme.error
                    )
                }
                if (loading) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                else IconButton(onClick = { scope.launch { reload() } }) { Icon(Icons.Outlined.Refresh, L.dsh.settings.refresh) }
            }
            st?.custom_bin?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(4.dp))
                Text(it, fontSize = 11.sp, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f))
                Muted(L.dsh.settings.theServerRunsThisDshDsh)
            }
            if (st != null && st.installed && st.update_available) {
                Spacer(Modifier.height(6.dp))
                Text(L.dsh.settings.theAppsTestedVersionIsPinned(st.pinned_version), fontSize = 12.5.sp, color = windowColors.warning)
            }
            if (st != null && !st.installed) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "DeepSeek Harness is not installed on the remote server. Install @deepseek-ai/dsh on that host (the dsh-bridge does the rest), then tap refresh.",
                    fontSize = 12.5.sp, lineHeight = 17.sp
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (st?.installed == true) {
                    OutlinedButton(
                        onClick = { busy = true; backend.restartServer(done(L.dsh.settings.deepseekHarnessRestarted)) },
                        enabled = !busy && !jobRunning, shape = RoundedCornerShape(12.dp)
                    ) { Text(if (st.running) L.dsh.settings.restart else L.dsh.settings.start) }
                    if (st.running) OutlinedButton(
                        onClick = { busy = true; backend.stopServer(done(L.dsh.settings.deepseekHarnessStopped)) },
                        enabled = !busy && !jobRunning, shape = RoundedCornerShape(12.dp)
                    ) { Text(L.dsh.settings.stop) }
                }
                if (jobRunning || busy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp, color = DshAccent)
            }
            if (st?.installed == true) Muted(L.dsh.settings.restartingOrStoppingEndsRepliesThat, Modifier.padding(top = 8.dp))
            st?.error?.takeIf { it.isNotBlank() }?.let {
                Spacer(Modifier.height(6.dp))
                Text(it, fontSize = 11.5.sp, color = MaterialTheme.colorScheme.error, maxLines = 6, overflow = TextOverflow.Ellipsis)
            }
            job?.let { j ->
                Spacer(Modifier.height(10.dp))
                Text(
                    "${when (j.kind) { "update" -> "Update"; "remove" -> "Remove"; else -> "Install" }}: " + when {
                        j.running -> "running…"
                        j.exit_code == 0 -> "done"
                        else -> "failed"
                    },
                    fontSize = 12.sp,
                    color = if (!j.running && j.exit_code != 0) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
                Text(
                    j.log.trim().lines().takeLast(if (showLog) 200 else 14).joinToString("\n"),
                    fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp).clip(RoundedCornerShape(8.dp))
                        .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)).padding(8.dp)
                )
                TextButton(onClick = { showLog = !showLog }) { Text(if (showLog) L.dsh.settings.showLess else L.dsh.settings.showTheWholeLog) }
            }
        }

        if (st != null && st.installed) ClaudeCard {
            Text(L.dsh.settings.thisDevice, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Spacer(Modifier.height(6.dp))
            Fact("Node.js", if (!st.node_ok) L.dsh.settings.nodeNeedsVersion(st.node_version.ifBlank { "—" }, st.min_node_version) else st.node_version, st.node_ok)
            st.ripgrep_ok?.let { Fact(L.dsh.settings.ripgrepSearchTools, if (it) L.common.ok else L.dsh.settings.missing, it) }
            st.route?.takeIf { it.isNotBlank() }?.let { Fact(L.dsh.settings.defaultRoute, it, true) }
            Fact(L.dsh.settings.platform, st.platform, true)
            if (st.running) {
                Fact(L.dsh.settings.runningJobs, st.running_jobs.toString(), true)
                st.uptime_seconds?.let { Fact(L.dsh.settings.upFor, "${it / 60} min", true) }
            }
        }

        // ---- idle stop
        val cfg = config
        if (st != null && st.installed && cfg != null) ClaudeCard(Modifier.searchableSetting(
            SettingsSection.DSH_PAGE, L.dsh.settings.stopWhenIdle, hint = L.dsh.settings.deepseekHarnessUsesAbout300Mb,
            keywords = "idle memory ram minutes", page = "SERVER"
        )) {
            Text(L.dsh.settings.stopWhenIdle, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Muted(L.dsh.settings.deepseekHarnessUsesAbout300Mb)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10, 30, 120, 0).forEach { m ->
                    FilterChip(
                        selected = cfg.idle_stop_minutes == m,
                        onClick = { backend.settings.setIdleStopMinutes(m) { err -> err?.let { e -> ai.antigem.ui.components.AppToastHelper.showToast(e, ai.antigem.ui.components.ChatToastType.ERROR) } } },
                        label = { Text(if (m == 0) L.dsh.settings.never else if (m >= 60) "${m / 60} h" else L.dsh.settings.mMin(m), fontSize = 12.sp) },
                        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = DshAccent.copy(alpha = 0.18f), selectedLabelColor = DshAccent)
                    )
                }
            }
        }

        // ---- server log
        if (st != null && st.logs.isNotEmpty()) ClaudeCard {
            Text(L.dsh.settings.recentLog, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Text(
                st.logs.takeLast(30).joinToString("\n"),
                fontSize = 10.5.sp, fontFamily = FontFamily.Monospace, lineHeight = 14.sp,
                modifier = Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)).padding(8.dp)
            )
        }

    }
}

@Composable
private fun Fact(label: String, value: String, ok: Boolean) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(label, fontSize = 12.5.sp, modifier = Modifier.weight(1f))
        Text(value, fontSize = 12.5.sp, color = if (ok) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f) else MaterialTheme.colorScheme.error,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Browser access on / off, and the link. */
@Composable
private fun DshBrowserPage(backend: DshChatBackend) {
    val config by backend.settings.config.collectAsState()
    val restartPending by backend.settings.restartPending.collectAsState()
    var saving by remember { mutableStateOf(false) }
    var showLink by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { backend.settings.load() }
    val on = config?.web == true
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        ClaudeCard {
            SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.browserAccess, hint = L.dsh.settings.dshAlsoServesItsOwnWeb, keywords = "browser web access ui page", page = "BROWSER") {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(L.dsh.settings.browserAccess, fontWeight = FontWeight.Bold, fontSize = 14.sp)
                    Muted(L.dsh.settings.dshAlsoServesItsOwnWeb)
                }
                Spacer(Modifier.width(8.dp))
                Switch(
                    checked = on, enabled = config != null && !saving,
                    onCheckedChange = { v ->
                        saving = true
                        backend.settings.setWeb(v) { err ->
                            saving = false
                            err?.let { ai.antigem.ui.components.AppToastHelper.showToast(it, ai.antigem.ui.components.ChatToastType.ERROR) }
                        }
                    },
                    colors = SwitchDefaults.colors(checkedTrackColor = DshAccent),
                    // TalkBack: which one this turns on or off
                    modifier = Modifier.semantics { contentDescription = L.dsh.settings.browserAccess }
                )
            }
            }
            config?.web_port?.takeIf { on && it > 0 }?.let { Muted(L.dsh.settings.address127001Value(it), Modifier.padding(top = 6.dp)) }
            if (restartPending) Muted(L.dsh.settings.appliesWhenDeepseekHarnessRestartsIt, Modifier.padding(top = 6.dp))
            if (on) {
                Spacer(Modifier.height(10.dp))
                SearchableSetting(SettingsSection.DSH_PAGE, L.dsh.settings.openInABrowser, keywords = "open browser link login web", page = "BROWSER") {
                    Button(onClick = { showLink = true }, shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = DshAccent, contentColor = Color.White)) { Text(L.dsh.settings.openInABrowser) }
                }
            }
        }
        ClaudeCard {
            Text(L.dsh.settings.goodToKnow, fontWeight = FontWeight.Bold, fontSize = 14.sp)
            Muted(L.dsh.settings.thePageBelongsToDshIt)
            Muted(L.dsh.settings.theLoginLasts30DaysIn)
            Muted(L.dsh.settings.withTheServerOnAnotherMachine)
        }
    }
    if (showLink) DshBrowserDialog(backend, null) { showLink = false }
}

/** What dsh chats may do before they ask: the mode new chats start with (each chat changes its own from its chip). */
@Composable
private fun DshPermissionsPage(backend: DshChatBackend) {
    val approvals by backend.approvals.collectAsState()
    LaunchedEffect(Unit) { backend.refreshApprovals() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            L.dsh.settings.newChatsStartWith, fontWeight = FontWeight.Bold, fontSize = 14.sp,
            modifier = Modifier.searchableSetting(
                SettingsSection.DSH_PAGE, L.dsh.settings.newChatsStartWith, keywords = "approval mode ask auto permission", page = "PERMISSIONS"
            )
        )
        ai.antigem.data.agent.dsh.DshApprovals.MODES.forEach { m ->
            ai.antigem.ui.claude.PickerOption(
                title = ai.antigem.ui.dsh.dshApprovalLabel(m),
                description = ai.antigem.ui.dsh.dshApprovalDescription(m),
                color = ai.antigem.ui.dsh.dshApprovalColor(m),
                selected = m == approvals.default,
                icon = ai.antigem.ui.dsh.dshApprovalIcon(m),
                onClick = { backend.setDefaultApprovalMode(m) }
            )
        }
        Spacer(Modifier.height(4.dp))
        Muted(L.dsh.settings.permissionsExplain)
        Muted(L.dsh.settings.permissionsAlways)
    }
}

/** The probe's HTTP client; the shared bridge client keeps following the active box. */
private val probeHttp = OkHttpClient.Builder()
    .connectTimeout(15, TimeUnit.SECONDS)
    .readTimeout(60, TimeUnit.SECONDS)
    .build()

/**
 * Test Connection for one box: the same checks as [DshBridgeClient.testConnection] (health, dsh status,
 * relay state), but against the given URL and token, so a probe never points the app's active box at
 * another box.
 */
private suspend fun probeDshConnection(remoteUrl: String, remoteToken: String): Result<DshConnectionTest> =
    withContext(Dispatchers.IO) {
        runCatching {
            val base = dshRemoteBaseUrl(remoteUrl)
                ?: error("Remote DeepSeek Harness is not configured: set its URL in Settings → DeepSeek Harness.")
            val token = remoteToken.trim()
            if (token.isBlank()) {
                error("Remote DeepSeek Harness token is not set: set it in Settings → DeepSeek Harness.")
            }
            fun fetch(path: String): String {
                val request = dshApplyAuth(Request.Builder().url(dshRemoteUrl(base, path)), base, token).get().build()
                return probeHttp.newCall(request).execute().use { resp ->
                    val text = resp.body?.string().orEmpty()
                    if (resp.code == 401) {
                        error("Remote DeepSeek Harness rejected the token (401). Check it in Settings → DeepSeek Harness.")
                    }
                    if (!resp.isSuccessful) error("HTTP ${resp.code}: ${text.trim().take(200)}")
                    text
                }
            }
            val health = DshJson.parseToJsonElement(fetch("/health")) as? JsonObject
            val healthOk = (health?.get("ok") as? JsonPrimitive)?.content?.toBooleanStrictOrNull() == true
            if (!healthOk) error("Bridge health check did not answer ok")
            val harnesses = (health?.get("harnesses") as? JsonArray)
                ?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty()
            val status = DshJson.decodeFromString<DshStatus>(fetch("/api/dsh/status"))
            val relay = DshJson.decodeFromString<DshMcpRelayStatus>(fetch("/api/dsh/mcp-relay/status"))
            DshConnectionTest(healthOk = true, status = status, relay = relay, harnesses = harnesses)
        }
    }
