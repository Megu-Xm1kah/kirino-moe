package ai.antigem.ui.drawer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The app's sidebar content, shared by the chat screen and the Teams page: it reads the chat state
 * from [vm] and leaves the page-specific actions (navigation, overlays) to the caller.
 */
@Composable
fun AppDrawerContent(
    vm: ChatViewModel,
    isOpen: Boolean,
    drawerFilters: DrawerFilters,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onDeleteConversation: (String) -> Unit,
    onForkConversation: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onNewJarvisChat: ((AgentKind?) -> Unit)? = null,
    onOpenTeams: (() -> Unit)? = null,
    onOpenThemes: (() -> Unit)? = null,
    /** A Settings section other than [onOpenSettings]'s page (the accounts dialog's Settings buttons). */
    onOpenSettingsSection: ((String) -> Unit)? = null,
    pcButton: (@Composable () -> Unit)? = null,
    accountsButton: (@Composable () -> Unit)? = null,
    claudeActions: ClaudeDrawerActions? = null,
    modifier: Modifier = Modifier,
    visible: androidx.compose.runtime.State<Boolean>? = null
) {
    val preview = LocalStudioHistory.current
    if (!preview) PublishDrawerVisibility(visible, isOpen)
    val conversations by vm.conversations.collectAsState()
    val currentId by remember(vm) {
        vm.currentConversation.map { it?.id }.distinctUntilChanged()
    }.collectAsState(initial = null)
    // Uptime ticks are useful only while a row can be seen. Re-enter with the latest StateFlow snapshot.
    val activeInstances = if (isOpen || visible?.value == true) {
        vm.activeInstances.collectAsState().value
    } else emptyList()
    val isLoading by vm.isConversationsLoading.collectAsState()
    val hasReceivedInitialSync by vm.hasReceivedInitialSync.collectAsState()
    val systemConnectionState by vm.systemConnectionState.collectAsState()
    val errorMessage by vm.conversationError.collectAsState()
    val groupByWorkspace by vm.groupChatsByWorkspace.collectAsState()
    val showArchived by vm.showArchivedChats.collectAsState()
    val enabledAgents by vm.enabledAgents.collectAsState()
    val jarvisConversations by vm.jarvisConversations.collectAsState()
    val authInfo by vm.agyAuthInfo.collectAsState()
    val isAuthBusy by vm.isAuthBusy.collectAsState()
    val jarvisEnabled by JarvisPreferences.enabled.state.collectAsState()

    ChatHistoryDrawer(
        conversations = conversations,
        jarvisEnabled = jarvisEnabled,
        jarvisConversations = jarvisConversations,
        onNewJarvisChat = onNewJarvisChat,
        onOpenTeams = onOpenTeams,
        enabledAgents = enabledAgents,
        currentConversationId = currentId,
        activeInstances = activeInstances,
        isLoading = isLoading,
        hasReceivedInitialSync = hasReceivedInitialSync,
        systemConnectionState = systemConnectionState,
        errorMessage = errorMessage,
        groupByWorkspace = groupByWorkspace,
        showArchived = showArchived,
        onToggleShowArchived = { if (!preview) vm.setShowArchivedChats(it) },
        onToggleGroupByWorkspace = { if (!preview) vm.setGroupChatsByWorkspace(it) },
        drawerFilters = drawerFilters,
        onRetry = { if (!preview) vm.retryConnections() },
        isOpen = isOpen,
        onSelectConversation = onSelectConversation,
        onNewChat = onNewChat,
        onDeleteConversation = onDeleteConversation,
        onForkConversation = onForkConversation,
        onTerminateInstance = { if (!preview) vm.terminateInstance(it) },
        onSearchQueryChange = { if (!preview) vm.searchConversations(it) },
        authInfo = authInfo,
        isAuthBusy = isAuthBusy,
        onLogin = { if (!preview) vm.loginToAgyHub(force = true) },
        onLogout = { if (!preview) vm.logoutFromAgyHub() },
        onCheckAuth = { if (!preview) vm.checkAgyAuthStatus(userInitiated = true) },
        onCancelLogin = { if (!preview) vm.cancelAgyLogin() },
        onOpenSettings = onOpenSettings,
        onOpenThemes = onOpenThemes,
        pcButton = pcButton,
        agyEnabled = AgentKind.AGY in enabledAgents,
        accountsButton = accountsButton ?: {
            StandardAccounts(vm) { section ->
                if (!preview) onOpenSettingsSection?.invoke(section) ?: run {
                    vm.requestSettingsSection(section)
                    onOpenSettings()
                }
            }
        },
        claudeActions = claudeActions,
        modifier = modifier
    )
}

// Keep peek changes local to overlay registration, outside the history composition.
@Composable
private fun PublishDrawerVisibility(visible: androidx.compose.runtime.State<Boolean>?, isOpen: Boolean) {
    val registry = LocalDrawerVisibility.current ?: return
    val owner = remember { Any() }
    val shown = visible?.value ?: isOpen
    DisposableEffect(registry, owner, shown) {
        registry.setOpen(owner, shown)
        onDispose { registry.clear(owner) }
    }
}

/**
 * The drawer's standard accounts bar and its dialog: one avatar per enabled harness (AGY, Claude, OpenCode,
 * Codex, DeepSeek Harness), for pages that don't wire their own [ai.antigem.ui.agents.AccountsButton]
 * (the Teams page). [onOpenSettingsSection] opens a Settings section by name.
 */
@Composable
private fun StandardAccounts(vm: ChatViewModel, onOpenSettingsSection: (String) -> Unit) {
    val context = LocalContext.current
    val systemConnectionState by vm.systemConnectionState.collectAsState()
    val hubStatus by vm.hubStatus.collectAsState()
    val hubStopped by ai.antigem.data.local.LocalServerManager.stoppedByUser.collectAsState()
    val serverStatus by ai.antigem.data.local.LocalServerManager.status.collectAsState()
    val enabledAgents by vm.enabledAgents.collectAsState()
    val agyAuthInfo by vm.agyAuthInfo.collectAsState()
    val isAuthBusy by vm.isAuthBusy.collectAsState()
    val agyCliInfo by ai.antigem.data.remote.BridgeInfo.agyCli.collectAsState()
    val claudeState by vm.claudeAccount.state.collectAsState()
    val claudeStatus by vm.claudeAccount.status.collectAsState()
    val claudeStatusError by vm.claudeAccount.statusError.collectAsState()
    val openCodeState by vm.openCodeBackend.state.collectAsState()
    val openCodeStatus by vm.openCodeBackend.status.collectAsState()
    val codexState by vm.codexBackend.chatState.collectAsState()
    val codexStatus by vm.codexBackend.status.collectAsState()
    val codexAccount by vm.codexBackend.account.collectAsState()
    val dshState by vm.dshBackend.state.collectAsState()
    val dshStatus by vm.dshBackend.status.collectAsState()
    var isInitialGracePeriod by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(3500)
        isInitialGracePeriod = false
    }
    val serverRestarting = serverStatus is ai.antigem.data.local.LocalServerStatus.Starting ||
        serverStatus is ai.antigem.data.local.LocalServerStatus.Stopping
    val restartLocalServer = {
        ai.antigem.ui.components.AppToastHelper.showToast(
            if (ai.antigem.data.preferences.AuthPreferences.currentRemoteMode) L.chat.screen.restartingTheServerOverSsh
            else L.chat.screen.restartingTheLocalServer,
            ai.antigem.ui.components.ChatToastType.INFO
        )
        ai.antigem.data.local.LocalServerManager.restartServer(context)
    }
    // Manual-start triggers: local harnesses boot the local bridge first (and clear their own stop latch);
    // over SSH the server restart stays the plain local-server restart.
    val startHarness: (AgentKind) -> Unit = { agent ->
        ai.antigem.ui.agents.startLocalHarness(context, vm, agent)
    }
    val restartHarnessServer: (AgentKind) -> Unit = { agent ->
        if (!ai.antigem.data.preferences.AuthPreferences.currentRemoteMode) {
            ai.antigem.ui.agents.startLocalHarness(context, vm, agent)
        } else restartLocalServer()
    }
    val agyNotInstalled = AgentKind.AGY in enabledAgents &&
        ai.antigem.ui.agents.agyNotInstalled(systemConnectionState, agyCliInfo)
    val agyEntry = if (AgentKind.AGY in enabledAgents) {
        ai.antigem.ui.agents.agyStatusEntry(
            state = systemConnectionState,
            authInfo = agyAuthInfo,
            isAuthBusy = isAuthBusy,
            inStartupGrace = isInitialGracePeriod,
            serverRestarting = serverRestarting,
            onSignIn = { vm.loginToAgyHub(force = true) },
            onCheckAuth = { vm.checkAgyAuthStatus(userInitiated = true) },
            onRetry = { vm.retryConnections() },
            onRestartServer = {
                if (systemConnectionState is ai.antigem.data.remote.SystemConnectionState.Connected) {
                    ai.antigem.data.remote.BridgeInfo.controlHub("restart")
                } else {
                    restartLocalServer()
                }
            },
            notInstalled = agyNotInstalled,
            onInstall = {
                ai.antigem.data.remote.BridgeInfo.installAgy()
                onOpenSettingsSection("AGY_CLI")
            },
            stoppedByUser = hubStatus.stoppedByUser ||
                (hubStopped && serverStatus !is ai.antigem.data.local.LocalServerStatus.Running),
            onStop = { ai.antigem.data.remote.BridgeInfo.controlHub("stop") }
        )
    } else null
    val claudeEntry = if (AgentKind.CLAUDE in enabledAgents) {
        ai.antigem.ui.agents.claudeStatusEntry(
            state = claudeState,
            status = claudeStatus,
            error = claudeStatusError,
            serverRestarting = serverRestarting,
            onSignIn = { onOpenSettingsSection("CLAUDE") },
            onSetup = { onOpenSettingsSection("CLAUDE") },
            onRestartServer = { restartHarnessServer(AgentKind.CLAUDE) },
            onRetry = { vm.claudeAccount.refreshStatus() },
            onStart = { startHarness(AgentKind.CLAUDE) },
            onRestart = { vm.claudeAccount.restartServer() },
            onStop = { vm.claudeAccount.stopServer() }
        )
    } else null
    val openCodeEntry = if (AgentKind.OPENCODE in enabledAgents) {
        ai.antigem.ui.agents.openCodeStatusEntry(
            state = openCodeState,
            status = openCodeStatus,
            serverRestarting = serverRestarting,
            onSetup = {
                vm.openCodeBackend.startCliJob("install")
                onOpenSettingsSection("OPENCODE")
            },
            onRestartServer = { restartHarnessServer(AgentKind.OPENCODE) },
            onRetry = { vm.openCodeBackend.retryConnections() },
            onStart = { startHarness(AgentKind.OPENCODE) },
            onRestart = { vm.openCodeBackend.restartServer() },
            onStop = { vm.openCodeBackend.stopServer() }
        )
    } else null
    val codexEntry = if (AgentKind.CODEX in enabledAgents) {
        ai.antigem.ui.agents.codexStatusEntry(
            state = codexState,
            status = codexStatus,
            account = codexAccount,
            serverRestarting = serverRestarting,
            onSetup = {
                vm.codexBackend.startCliJob("install")
                onOpenSettingsSection("CODEX")
            },
            onSignIn = {
                vm.codexBackend.startLogin(deviceCode = ai.antigem.data.preferences.AuthPreferences.currentRemoteMode)
                onOpenSettingsSection("CODEX")
            },
            onRestartServer = { restartHarnessServer(AgentKind.CODEX) },
            onRetry = { vm.codexBackend.retryConnections() },
            onStart = { startHarness(AgentKind.CODEX) },
            onRestart = { vm.codexBackend.restartServer() },
            onStop = { vm.codexBackend.stopServer() }
        )
    } else null
    val dshEntry = if (AgentKind.DSH in enabledAgents) {
        ai.antigem.ui.agents.dshStatusEntry(
            state = dshState,
            status = dshStatus,
            serverRestarting = serverRestarting,
            onSetup = { onOpenSettingsSection("DSH") },
            onRestartServer = { vm.dshBackend.restartServer() },
            onRetry = { vm.dshBackend.retryConnections() },
            onStart = { vm.dshBackend.restartServer() },
            onRestart = { vm.dshBackend.restartServer() },
            onStop = { vm.dshBackend.stopServer() }
        )
    } else null
    val preview = LocalStudioHistory.current
    var showDialog by remember { mutableStateOf(false) }
    ai.antigem.ui.agents.AccountsButton(
        agy = agyEntry,
        claude = claudeEntry,
        agyAuth = agyAuthInfo,
        claudeStatus = claudeStatus,
        onClick = { if (!preview) showDialog = true },
        openCode = openCodeEntry,
        codex = codexEntry,
        codexEmail = codexAccount?.email,
        dsh = dshEntry
    )
    if (showDialog) {
        ai.antigem.ui.agents.AccountsDialog(
            agy = agyEntry,
            claude = claudeEntry,
            agyAuth = agyAuthInfo,
            claudeStatus = claudeStatus,
            onAgySignOut = { vm.logoutFromAgyHub() },
            onAgyCancelSignIn = { vm.cancelAgyLogin() },
            onAgySettings = { onOpenSettingsSection("ANTIGRAVITY") },
            onClaudeSignOut = { vm.claudeAccount.logout() },
            onClaudeSettings = { onOpenSettingsSection("CLAUDE") },
            onDismiss = { showDialog = false },
            openCode = openCodeEntry,
            openCodeFacts = listOfNotNull(openCodeStatus?.version?.let { "CLI $it" }),
            onOpenCodeSettings = { onOpenSettingsSection("OPENCODE") },
            codex = codexEntry,
            codexEmail = codexAccount?.email,
            codexFacts = listOfNotNull(
                codexAccount?.plan?.replaceFirstChar { it.uppercase() }?.let { "$it plan" },
                codexStatus?.version?.let { "CLI $it" }
            ),
            onCodexSignOut = { vm.codexBackend.logout() },
            onCodexSettings = { onOpenSettingsSection("CODEX") },
            dsh = dshEntry,
            dshFacts = listOfNotNull(
                dshStatus?.version?.takeIf { it.isNotBlank() }?.let { "dsh $it" },
                dshStatus?.route?.takeIf { it.isNotBlank() }
            ),
            onDshSettings = { onOpenSettingsSection("DSH") }
        )
    }
}
