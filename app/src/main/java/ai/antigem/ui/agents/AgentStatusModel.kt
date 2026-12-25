package ai.antigem.ui.agents

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import ai.antigem.data.agent.AgentPreferences
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexState
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.fx.FxPreferences
import ai.antigem.data.agent.fx.FxState
import ai.antigem.data.agent.opencode.OpenCodeState
import ai.antigem.data.box.Box
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.data.remote.BridgeInfo
import ai.antigem.data.remote.SystemConnectionState
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.cloud.CloudDesktopPrefs
import kotlinx.coroutines.flow.StateFlow

/**
 * One harness as the shared holder sees it: its live status [entry] plus the bits the Core tiles show
 * (the selected model, how many of its chats run, and a short chip).
 */
data class AgentHarnessStatus(
    val entry: AgentStatusEntry,
    /** The harness's selected model, when its backend knows one. */
    val model: String? = null,
    /** Chats of this harness running right now on this host. */
    val runningChats: Int = 0,
    /** Short tile chip: "2 chats", Ready, Reviewing, Cloud or Set up. */
    val chip: String? = null,
    /** True for the box's copy of the harness. */
    val cloud: Boolean = false
) {
    val agent: AgentKind get() = entry.agent
    val color: Color get() = entry.color
    val state: String get() = entry.label
}

/**
 * One live read of every harness, shared by the agents menu ([AgentStatusMenu]) and the Core panel:
 * the phone's harnesses, the box's harnesses when a box is configured, and the counts both show.
 *
 * The harness lists carry the same [AgentStatusEntry] values the menu rows render, so a tile and a
 * menu row can never disagree. [activeHarnesses] is the scope the menu has open (Phone or Cloud).
 */
class AgentStatusSnapshot(
    val phoneHarnesses: List<AgentHarnessStatus>,
    val cloudHarnesses: List<AgentHarnessStatus>,
    val activeHarnesses: List<AgentHarnessStatus>,
    /** A box exists (even an unconfigured one) or a Cloud host is configured. */
    val hasCloudBox: Boolean,
    /** The Phone | Cloud switch shows (a box exists or a Cloud host is configured). */
    val showTabs: Boolean,
    /** The Cloud scope is the one on screen. */
    val onCloudTab: Boolean,
    /** Running harness copies in the active scope (the menu's badge). */
    val runningCount: Int,
    /** Harness kinds with a copy up (ready or running) on the phone or the box. */
    val liveHarnessCount: Int,
    /** "Box suspended" / "Cooling down" when the Cloud rows must say it instead of raw errors. */
    val cloudPausedDetail: String?,
    val showStopAllAction: Boolean,
    val showStartAllAction: Boolean,
    val showCloudStopAllAction: Boolean,
    val showCloudStartAllAction: Boolean,
    val boxes: List<Box>,
    /** [boxes] with the active one first, as the Cloud tab lists them. */
    val orderedBoxes: List<Box>,
    val activeBoxId: String,
    val activeBoxHostKey: String,
    val dshRemoteUrl: String,
    val enabledAgents: Set<AgentKind>,
    val boxRegistry: BoxRegistry,
    val agentPrefs: AgentPreferences,
    val dshPrefs: DshPreferences
) {
    val phoneEntries: List<AgentStatusEntry> get() = phoneHarnesses.map { it.entry }
    val cloudEntries: List<AgentStatusEntry> get() = cloudHarnesses.map { it.entry }
    val activeEntries: List<AgentStatusEntry> get() = activeHarnesses.map { it.entry }
}

/**
 * Collects every local and remote harness state once and returns the shared [AgentStatusSnapshot].
 *
 * This is the state building that used to live inside [AgentStatusMenu]: the Phone entries, the Cloud
 * entries, the bulk-action flags and the running counts. The menu passes its tab and its lifted box
 * machine state in, and owns nothing but the UI around them; the Core panel can call it with the same
 * arguments and read the same values.
 *
 * @param entries the entries the chat screen already builds (AGY, Claude, OpenCode, Codex, DSH, fx).
 * @param expanded whether the menu (or panel) is open: only then are live per-host facts read.
 * @param startRemoteBackends start the Cloud backends when the Cloud tab opens. Off by default: the
 *   Core panel only reads passive status, and only the agents menu opts in.
 * @param cloudTab the user's Phone | Cloud choice, before [AgentStatusSnapshot.showTabs] masks it.
 * @param cloudMachineState the active box's machine state, lifted from its InstaBox card ("suspended").
 * @param onDismiss closes the menu (a Codex sign-in starts from a row's action).
 * @param onCodexSignIn gets the backend whose sign-in dialog must open.
 * @param onRestartServer the menu's restart entry, when the host offers one.
 * @param viewModel the app's view model; without it only the passed entries are shown.
 */
@Composable
fun rememberAgentStatusSnapshot(
    entries: List<AgentStatusEntry>,
    expanded: Boolean,
    cloudTab: Boolean,
    startRemoteBackends: Boolean = false,
    cloudMachineState: String?,
    onDismiss: () -> Unit,
    onCodexSignIn: (CodexChatBackend) -> Unit,
    onRestartServer: (() -> Unit)? = null,
    viewModel: ChatViewModel? = null
): AgentStatusSnapshot {
    val context = LocalContext.current
    val vm = viewModel
    // Prefer the view model's own preference flows so this holder never drifts from the app's state;
    // own instances only as a fallback when there is no view model.
    val agentPrefs = remember(context) { AgentPreferences(context) }
    val dshPrefs = remember(context) { DshPreferences(context) }
    val enabledAgents by (vm?.enabledAgents ?: agentPrefs.enabled).collectAsState()
    val dshRemoteUrl by (vm?.dshPrefs?.remoteUrl ?: dshPrefs.remoteUrl).collectAsState()
    val dshRemoteToken by (vm?.dshPrefs?.remoteToken ?: dshPrefs.remoteToken).collectAsState()
    // the box list and the active box drive the Cloud cards (each box has its own machine, key and
    // cooldown identity); the legacy single-box slot is the fallback while the registry has no box
    val boxRegistry = remember(context) { BoxRegistry.of(context) }
    val boxes by boxRegistry.boxes.collectAsState()
    val activeBoxId by boxRegistry.activeId.collectAsState()
    val activeBox = boxes.firstOrNull { it.id == activeBoxId }
    // each box has its own cooldown identity (its machine plus its own dsh host); the active box's
    // drives the shared tracker scope, and the legacy slot is the fallback while no box exists
    val activeBoxHostKey = activeBox?.let { CloudCooldownTracker.boxKeyFor(it.instaboxMachine, it.dshUrl) }
        ?: CloudCooldownTracker.boxKeyFor(CloudDesktopPrefs.machine(context), dshRemoteUrl)
    // a Cloud host counts as configured only with both its URL and bridge token (like the chat screens)
    val cloudConfigured = dshRemoteUrl.isNotBlank() && dshRemoteToken.isNotBlank()
    val serverStatus by LocalServerManager.status.collectAsState()
    // Phone | Cloud tabs: shown whenever a box exists (even an unconfigured one, whose card offers
    // setup) or a Cloud host is configured; DSH enabled alone also needs the Cloud tab, since its
    // setup row lives there and never on the Phone tab. Each tab lists strictly its own harnesses.
    val showTabs = vm != null && (boxes.isNotEmpty() || cloudConfigured || AgentKind.DSH in enabledAgents)
    val onCloudTab = showTabs && cloudTab
    LaunchedEffect(expanded, onCloudTab, startRemoteBackends) {
        if (expanded && !onCloudTab) {
            LocalServerManager.refreshStatus()
            if (vm != null && AgentKind.AGY in enabledAgents) {
                vm.agyBackend.checkBridgeHealth()
            }
        }
        // live Cloud statuses need the remote backends running. Only a caller that asks for it starts
        // them (the agents menu); the Core panel reads whatever status already exists, passively.
        if (startRemoteBackends && expanded && onCloudTab && vm != null) {
            if (AgentKind.AGY in enabledAgents) {
                vm.ensureRemoteHarnessStarted(AgentKind.AGY)
                if (vm.remoteAgyBackend.state.value == ai.antigem.data.agent.agy.RemoteAgyState.CHECKING) {
                    runCatching { vm.remoteAgyBackend.refreshStatus() }
                }
            }
            if (AgentKind.OPENCODE in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.OPENCODE)
            if (AgentKind.CODEX in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.CODEX)
            if (AgentKind.DSH in enabledAgents) runCatching { vm.dshBackend.refreshStatus() }
            if (AgentKind.FX in enabledAgents) vm.ensureRemoteHarnessStarted(AgentKind.FX)
        }
    }
    // Explicitly local and remote backend flows, collected directly so each tab always reflects its own
    // host even while a chat of the other host is on screen (the passed entries follow the routed backend).
    val localOcState = vm?.let { it.openCodeBackend.state.collectAsState().value } ?: OpenCodeState.CHECKING
    val localOcStatus = vm?.let { it.openCodeBackend.status.collectAsState().value }
    val localCxState = vm?.let { it.codexBackend.chatState.collectAsState().value } ?: CodexState.CHECKING
    val localCxStatus = vm?.let { it.codexBackend.status.collectAsState().value }
    val localCxAccount = vm?.let { it.codexBackend.account.collectAsState().value }
    // AGY model catalogs: the selected model is often a raw enum (MODEL_PLACEHOLDER_M…), so the
    // display name is resolved through the same list the model picker uses.
    val localAgyModels = vm?.let { it.agyBackend.availableModels.collectAsState().value } ?: emptyList()
    val localAgyPreferredName = vm?.let { it.agyBackend.preferredModelName.collectAsState().value }.orEmpty()
    val localAgyOnline = vm?.let { it.agyBackend.isServerOnline.collectAsState().value == true } ?: false
    val localAgySystemState = vm?.let { it.agyBackend.systemConnectionState.collectAsState().value }
    val localAgyHubOnline = localAgyOnline || localAgySystemState?.isHubOnline == true
    val localAgyRunningChats = vm?.let {
        it.agyBackend.conversations.collectAsState().value.count { c -> c.isRunning }
    } ?: 0
    val remoteAgyModels = vm?.let { it.remoteAgyBackend.availableModels.collectAsState().value } ?: emptyList()
    // fx: each tab reads its own backend directly, never the chat on screen (entries follow the routed one)
    val localFxState = vm?.let { it.fxBackend.state.collectAsState().value } ?: FxState.CHECKING
    val localFxProvider = vm?.let { it.fxBackend.provider.collectAsState().value } ?: FxPreferences.PROVIDER_NANO
    val remoteFxState = vm?.let { it.remoteFxBackend.state.collectAsState().value } ?: FxState.CHECKING
    val remoteFxProvider = vm?.let { it.remoteFxBackend.provider.collectAsState().value } ?: FxPreferences.PROVIDER_NANO
    val remoteOcState = vm?.let { it.remoteOpenCodeBackend.state.collectAsState().value } ?: OpenCodeState.CHECKING
    val remoteOcStatus = vm?.let { it.remoteOpenCodeBackend.status.collectAsState().value }
    val remoteCxState = vm?.let { it.remoteCodexBackend.chatState.collectAsState().value } ?: CodexState.CHECKING
    val remoteCxStatus = vm?.let { it.remoteCodexBackend.status.collectAsState().value }
    val remoteCxAccount = vm?.let { it.remoteCodexBackend.account.collectAsState().value }
    val remoteAgyState = vm?.let { it.remoteAgyBackend.state.collectAsState().value } ?: ai.antigem.data.agent.agy.RemoteAgyState.CHECKING
    val remoteAgyStatus = vm?.let { it.remoteAgyBackend.status.collectAsState().value }
    val remoteAgyModel = vm?.let { it.remoteAgyBackend.selectedModelId.collectAsState().value }.orEmpty()
    val dshState = vm?.let { it.dshBackend.state.collectAsState().value } ?: ai.antigem.data.agent.dsh.DshState.CHECKING
    val dshStatus = vm?.let { it.dshBackend.status.collectAsState().value }
    val serverRestarting = serverStatus is LocalServerStatus.Starting
    // Phone entries: AGY/Claude from the passed entries with starts rewired through startLocalHarness,
    // OpenCode/Codex rebuilt from the explicitly local backends, fx from its local backend. DSH is a
    // Cloud harness (it runs on kirino-lab), so it is listed on the Cloud tab only, never here.
    // Start (and the offline/start pills) go through startLocalHarness; Restart keeps each harness's own
    // restart (the hub restart / Claude restart), never a plain start.
    fun rewirePhone(entry: AgentStatusEntry, onRestart: () -> Unit): AgentStatusEntry = entry.copy(
        onStart = { startLocalHarness(context, vm!!, entry.agent) },
        onRestart = onRestart,
        action = entry.action?.let { act ->
            if (act.label == L.common.start || act.label == L.common.restart) {
                AgentStatusAction(act.label) { startLocalHarness(context, vm!!, entry.agent) }
            } else act
        }
    )
    val phoneEntries: List<AgentStatusEntry> = if (vm == null) {
        // DSH is a Cloud harness: never list it on the Phone tab, even in the no-view-model preview
        entries.filter { it.agent != AgentKind.DSH }
    } else {
        val origOc = entries.find { it.agent == AgentKind.OPENCODE }
        val origCx = entries.find { it.agent == AgentKind.CODEX }
        listOfNotNull(
            entries.find { it.agent == AgentKind.AGY }?.let { raw ->
                val reconciled = reconcileLocalAgyEntry(
                    entry = raw,
                    serverStatus = serverStatus,
                    hubOnline = localAgyHubOnline,
                    runningChats = localAgyRunningChats
                )
                rewirePhone(reconciled) {
                    if (AgyBridgeService.instance.systemConnectionState.value is SystemConnectionState.Connected) {
                        BridgeInfo.controlHub("restart")
                    } else {
                        onRestartServer?.invoke() ?: LocalServerManager.restartServer(context)
                    }
                }
            },
            entries.find { it.agent == AgentKind.CLAUDE }?.let { rewirePhone(it) { vm.claudeAccount.restartServer() } },
            origOc?.let {
                openCodeStatusEntry(
                    state = localOcState, status = localOcStatus, serverRestarting = serverRestarting,
                    onSetup = { vm.openCodeBackend.startCliJob("install") },
                    onRestartServer = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onRetry = { vm.openCodeBackend.retryConnections() },
                    onStart = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onRestart = { startLocalHarness(context, vm, AgentKind.OPENCODE) },
                    onStop = { vm.openCodeBackend.stopServer() }
                )
            },
            origCx?.let {
                codexStatusEntry(
                    state = localCxState, status = localCxStatus, account = localCxAccount,
                    serverRestarting = serverRestarting,
                    onSetup = { vm.codexBackend.startCliJob("install") },
                    onSignIn = {
                        onDismiss()
                        vm.codexBackend.startLogin(deviceCode = AuthPreferences.currentRemoteMode)
                        onCodexSignIn(vm.codexBackend)
                    },
                    onRestartServer = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onRetry = { vm.codexBackend.retryConnections() },
                    onStart = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onRestart = { startLocalHarness(context, vm, AgentKind.CODEX) },
                    onStop = { vm.codexBackend.stopServer() }
                )
            },
            if (AgentKind.FX in enabledAgents) fxStatusEntry(
                state = localFxState, provider = localFxProvider,
                onStart = { startLocalHarness(context, vm, AgentKind.FX) },
                onRestart = {
                    // an outdated bridge has to be replaced, not just re-dialed; otherwise stop, then start
                    if (vm.fxBackend.state.value == FxState.OUTDATED) {
                        startLocalHarness(context, vm, AgentKind.FX)
                    } else {
                        vm.fxBackend.stop()
                        vm.fxBackend.start(explicit = true)
                    }
                },
                onStop = { vm.fxBackend.stop() }
            ) else null,
            entries.find { it.agent == AgentKind.LOCAL }
        )
    }
    // Cloud entries: built only from the remote backends (plus DSH), never touching the local server.
    val cloudEntries: List<AgentStatusEntry> = if (vm == null) {
        emptyList()
    } else {
        listOfNotNull(
            if (AgentKind.AGY in enabledAgents) remoteAgyStatusEntry(
                state = remoteAgyState, status = remoteAgyStatus, model = remoteAgyModel, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.remoteAgyBackend.restartServer() },
                onRetry = { vm.remoteAgyBackend.retryConnections() },
                onStart = { vm.remoteAgyBackend.startServer() },
                onRestart = { vm.remoteAgyBackend.restartServer() },
                onStop = { vm.remoteAgyBackend.stopServer() }
            ) else null,
            if (AgentKind.OPENCODE in enabledAgents) openCodeStatusEntry(
                state = remoteOcState, status = remoteOcStatus, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.remoteOpenCodeBackend.restartServer() },
                onRetry = { vm.remoteOpenCodeBackend.retryConnections() },
                onStart = { vm.remoteOpenCodeBackend.restartServer() },
                onRestart = { vm.remoteOpenCodeBackend.restartServer() },
                onStop = { vm.remoteOpenCodeBackend.stopServer() }
            ) else null,
            if (AgentKind.CODEX in enabledAgents) codexStatusEntry(
                state = remoteCxState, status = remoteCxStatus, account = remoteCxAccount, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onSignIn = {
                    onDismiss()
                    vm.remoteCodexBackend.startLogin(deviceCode = true)
                    onCodexSignIn(vm.remoteCodexBackend)
                },
                onRestartServer = { vm.remoteCodexBackend.restartServer() },
                onRetry = { vm.remoteCodexBackend.retryConnections() },
                onStart = { vm.remoteCodexBackend.restartServer() },
                onRestart = { vm.remoteCodexBackend.restartServer() },
                onStop = { vm.remoteCodexBackend.stopServer() }
            ) else null,
            if (AgentKind.DSH in enabledAgents) dshStatusEntry(
                state = dshState, status = dshStatus, serverRestarting = false,
                onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
                onRestartServer = { vm.dshBackend.restartServer() },
                onRetry = { vm.dshBackend.retryConnections() },
                onStart = { vm.dshBackend.restartServer() },
                onRestart = { vm.dshBackend.restartServer() },
                onStop = { vm.dshBackend.stopServer() }
            ) else null,
            if (AgentKind.FX in enabledAgents) fxStatusEntry(
                state = remoteFxState, provider = remoteFxProvider,
                onStart = { vm.remoteFxBackend.start(explicit = true) },
                onRestart = {
                    vm.remoteFxBackend.stop()
                    vm.remoteFxBackend.start(explicit = true)
                },
                onStop = { vm.remoteFxBackend.stop() }
            ) else null
        )
    }
    // When the Cloud box is suspended or cooling down, the remote backends all answer with the same
    // long raw error ("Sandbox offline: it is paused…", "machine is cooling down…"). Replace those
    // walls with one clean muted status per row and keep the Cloud rows compact.
    val cloudCooldownUntil by CloudCooldownTracker.cooldownUntilMs.collectAsState()
    val cloudCooling = cloudCooldownUntil != null && CloudCooldownTracker.remainingMs(activeBoxHostKey) > 0L
    val cloudSuspended = cloudMachineState?.lowercase() == "suspended"
    val cloudPausedDetail = when {
        cloudSuspended -> "Box suspended"
        cloudCooling -> "Cooling down"
        else -> null
    }
    // Bulk Stop all / Start all act on this phone's harnesses only: never on the routed (cloud) OpenCode/Codex
    // entries ChatScreen passes during a cloud chat (their callbacks are the remote backends'), and never in
    // SSH (remote-mode) operation, where the "server" is another machine. The explicitly local backends on
    // the view model are used instead of entry callbacks.
    val localBulkActions = !AuthPreferences.currentRemoteMode
    val serverRunning = serverStatus is LocalServerStatus.Running || serverStatus is LocalServerStatus.Starting
    // The bridge hosts AGY/OpenCode/Codex (and spawns Claude): once the local server itself is stopped or
    // offline they are not running, whatever their cached status flows still report after a Stop all.
    // The server's explicit state outranks those cached bridge-hosted statuses, or Start all stays hidden.
    val serverStoppedOrOffline = serverStatus is LocalServerStatus.Stopped ||
        serverStatus is LocalServerStatus.Idle || serverStatus is LocalServerStatus.Error
    val anyHarnessRunning = phoneEntries.any { (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.running } ||
        vm?.openCodeBackend?.status?.value?.running == true ||
        vm?.codexBackend?.status?.value?.running == true ||
        localFxState == FxState.READY
    val localHarnessRunning = (!serverStoppedOrOffline && (serverRunning || anyHarnessRunning)) ||
        localAgyHubOnline || localAgyRunningChats > 0
    // fx has no stopped-by-user latch: anything but ready or starting means Start All should offer to start it
    val fxNeedsStart = AgentKind.FX in enabledAgents &&
        localFxState != FxState.READY && localFxState != FxState.CHECKING
    val anyLatched = phoneEntries.any {
        (it.agent == AgentKind.AGY || it.agent == AgentKind.CLAUDE) && it.stoppedByUser
    } ||
        vm?.claudeAccount?.status?.value?.stopped_by_user == true ||
        vm?.openCodeBackend?.status?.value?.stopped_by_user == true ||
        vm?.codexBackend?.status?.value?.stopped_by_user == true ||
        fxNeedsStart
    val showStopAllAction = localBulkActions && localHarnessRunning
    val showStartAllAction = localBulkActions && !showStopAllAction && vm != null &&
        enabledAgents.any { it in AgentPreferences.LOCAL_LAUNCH_HARNESSES } &&
        (serverStoppedOrOffline || anyLatched || !localHarnessRunning)
    // Cloud bulk actions touch only the enabled Cloud harnesses on the remote host - and none on a
    // suspended/cooling box (Wake belongs to the machine card, like the row controls it strips).
    val showCloudStopAllAction = onCloudTab && cloudPausedDetail == null && cloudEntries.any { it.running }
    val showCloudStartAllAction = onCloudTab && cloudPausedDetail == null && !showCloudStopAllAction && vm != null &&
        cloudEntries.any { it.onStart != null || it.onRestart != null }

    // Live per-host facts of each harness, read as Compose state while the holder is open: the
    // selected model and the chats running now. Each backend owns only its own host, so a Phone
    // tile and a Cloud tile never share a count.
    val phoneChats: Map<AgentKind, List<Conversation>> = if (expanded) mapOf(
        AgentKind.AGY to chatsOf(vm?.agyBackend?.conversations),
        AgentKind.CLAUDE to chatsOf(vm?.claudeBackend?.conversations),
        AgentKind.OPENCODE to chatsOf(vm?.openCodeBackend?.conversations),
        AgentKind.CODEX to chatsOf(vm?.codexBackend?.conversations),
        AgentKind.DSH to chatsOf(vm?.dshBackend?.conversations),
        AgentKind.FX to chatsOf(vm?.fxBackend?.conversations),
        AgentKind.LOCAL to chatsOf(vm?.localBackend?.conversations)
    ) else emptyMap()
    val cloudChats: Map<AgentKind, List<Conversation>> = if (expanded) mapOf(
        AgentKind.AGY to chatsOf(vm?.remoteAgyBackend?.conversations),
        AgentKind.OPENCODE to chatsOf(vm?.remoteOpenCodeBackend?.conversations),
        AgentKind.CODEX to chatsOf(vm?.remoteCodexBackend?.conversations),
        AgentKind.DSH to chatsOf(vm?.dshBackend?.conversations),
        AgentKind.FX to chatsOf(vm?.remoteFxBackend?.conversations)
    ) else emptyMap()
    val phoneModels: Map<AgentKind, String> = if (expanded) mapOf(
        AgentKind.AGY to agyModelLabel(
            localAgyModels,
            stateOf(vm?.agyBackend?.selectedModelId, ""),
            localAgyPreferredName
        ),
        AgentKind.CLAUDE to stateOf(vm?.claudeBackend?.selectedModelId, ""),
        AgentKind.OPENCODE to stateOf(vm?.openCodeBackend?.selectedModelId, ""),
        AgentKind.CODEX to stateOf(vm?.codexBackend?.selectedModelId, ""),
        AgentKind.DSH to stateOf(vm?.dshBackend?.selectedModelId, ""),
        AgentKind.FX to stateOf(vm?.fxBackend?.selectedModelId, ""),
        AgentKind.LOCAL to stateOf(vm?.localBackend?.selectedModelId, "")
    ) else emptyMap()
    val cloudModels: Map<AgentKind, String> = if (expanded) mapOf(
        AgentKind.AGY to agyModelLabel(remoteAgyModels, stateOf(vm?.remoteAgyBackend?.selectedModelId, "")),
        AgentKind.OPENCODE to stateOf(vm?.remoteOpenCodeBackend?.selectedModelId, ""),
        AgentKind.CODEX to stateOf(vm?.remoteCodexBackend?.selectedModelId, ""),
        AgentKind.DSH to stateOf(vm?.dshBackend?.selectedModelId, ""),
        AgentKind.FX to stateOf(vm?.remoteFxBackend?.selectedModelId, "")
    ) else emptyMap()
    fun harnessOf(entry: AgentStatusEntry, cloud: Boolean): AgentHarnessStatus {
        val chats = (if (cloud) cloudChats else phoneChats)[entry.agent].orEmpty()
        val model = (if (cloud) cloudModels else phoneModels)[entry.agent].orEmpty()
        val running = chats.count { it.isRunning }
        return AgentHarnessStatus(
            entry = entry,
            model = model.takeIf { it.isNotBlank() },
            runningChats = running,
            chip = harnessChip(entry, running, cloud),
            cloud = cloud
        )
    }
    val phoneHarnesses = phoneEntries.map { harnessOf(it, cloud = false) }
    // the box rows say "Box suspended" / "Cooling down" instead of every backend's raw error wall
    val hasCloudBox = boxes.isNotEmpty() || cloudConfigured
    // without a box the other Cloud entries are never shown; DSH still is, since its setup row lives
    // on the Cloud tab whenever DSH is enabled (see showTabs)
    val cloudHarnesses = if (hasCloudBox) {
        cloudEntries.map { harnessOf(it, cloud = true) }
    } else {
        cloudEntries.filter { it.agent == AgentKind.DSH }.map { harnessOf(it, cloud = true) }
    }
    val activeCloudHarnesses = if (cloudPausedDetail != null) {
        cloudHarnesses.map { h ->
            // A suspended/cooling box answers nothing: a row stuck in a transitional state is not really
            // loading, so it says why instead of spinning (Wake is on the machine card above the rows).
            val wasPending = h.entry.pending
            val paused = h.entry.copy(
                // the reason is the label while it was spinning, the detail otherwise: never both
                label = if (wasPending) cloudPausedDetail else h.entry.label,
                detail = if (wasPending) null else cloudPausedDetail,
                color = if (wasPending) ai.antigem.data.remote.SystemStatus.OFFLINE.dotColor else h.entry.color,
                pending = false,
                action = null,
                // no lifecycle control either: Start/Restart/Stop would talk to the suspended box
                onStart = null,
                onRestart = null,
                onStop = null
            )
            h.copy(entry = paused)
        }
    } else cloudHarnesses
    val activeHarnesses = if (onCloudTab) activeCloudHarnesses else phoneHarnesses
    val runningCount = activeHarnesses.count { it.entry.running }
    val liveHarnessCount = (phoneHarnesses + cloudHarnesses)
        .filter { (it.entry.isReady || it.entry.running) && !it.entry.stoppedByUser }
        .map { it.agent }
        .distinct()
        .size
    val orderedBoxes = remember(boxes, activeBoxId) {
        boxes.sortedBy { if (it.id == activeBoxId) 0 else 1 }
    }
    return AgentStatusSnapshot(
        phoneHarnesses = phoneHarnesses,
        cloudHarnesses = cloudHarnesses,
        activeHarnesses = activeHarnesses,
        hasCloudBox = hasCloudBox,
        showTabs = showTabs,
        onCloudTab = onCloudTab,
        runningCount = runningCount,
        liveHarnessCount = liveHarnessCount,
        cloudPausedDetail = cloudPausedDetail,
        showStopAllAction = showStopAllAction,
        showStartAllAction = showStartAllAction,
        showCloudStopAllAction = showCloudStopAllAction,
        showCloudStartAllAction = showCloudStartAllAction,
        boxes = boxes,
        orderedBoxes = orderedBoxes,
        activeBoxId = activeBoxId,
        activeBoxHostKey = activeBoxHostKey,
        dshRemoteUrl = dshRemoteUrl,
        enabledAgents = enabledAgents,
        boxRegistry = boxRegistry,
        agentPrefs = agentPrefs,
        dshPrefs = dshPrefs
    )
}

/** The tile chip, in this order: running chats, a latched stop, a transitional state, setup, Cloud, Ready. */
private fun harnessChip(entry: AgentStatusEntry, runningChats: Int, cloud: Boolean): String? = when {
    runningChats > 0 -> if (runningChats == 1) "1 chat" else "$runningChats chats"
    entry.stoppedByUser -> L.common.stopped
    entry.pending -> "Reviewing"
    needsSetup(entry) -> "Set up"
    entry.isReady && cloud -> "Cloud"
    entry.isReady -> L.common.ready
    else -> null
}

/** The harness still needs the user (installed/signed in), not just a start. */
private fun needsSetup(entry: AgentStatusEntry): Boolean {
    if (entry.isSignedOut) return true
    val action = entry.action?.label ?: return !entry.isReady && !entry.running
    return action == L.common.install || action == L.common.setUp || action == L.common.signIn
}

/**
 * The human name of an AGY model enum, resolved through the loaded model catalog and the saved
 * preferred name (the same [AiModel.findInList] the chat header uses): never the raw
 * `MODEL_PLACEHOLDER_*` id.
 */
private fun agyModelLabel(models: List<AiModel>, id: String, fallbackName: String? = null): String =
    if (id.isBlank()) "" else AiModel.findInList(models, id, fallbackName).displayName

/** The list behind [flow], as Compose state (empty without a backend). */
@Composable
private fun chatsOf(flow: StateFlow<List<Conversation>>?): List<Conversation> =
    if (flow == null) emptyList() else flow.collectAsState().value

/** The current value of [flow], as Compose state ([initial] without a backend). */
@Composable
private fun <T> stateOf(flow: StateFlow<T>?, initial: T): T =
    if (flow == null) initial else flow.collectAsState().value

/**
 * Reconciles a local Antigravity [AgentStatusEntry] against live runtime signals so a stale
 * Offline state ("The local server is not running") never masks an active AGY hub, running
 * local server, or active AGY chats.
 */
internal fun reconcileLocalAgyEntry(
    entry: AgentStatusEntry,
    serverStatus: LocalServerStatus,
    hubOnline: Boolean,
    runningChats: Int,
    readyLabel: String = L.common.ready
): AgentStatusEntry {
    if (entry.isReady || entry.running || entry.pending || entry.stoppedByUser || entry.isSignedOut) {
        return entry
    }
    if (entry.color != ai.antigem.data.remote.SystemStatus.OFFLINE.dotColor) {
        return entry
    }
    val live = hubOnline || runningChats > 0 || serverStatus is LocalServerStatus.Running
    if (!live) return entry
    return entry.copy(
        label = readyLabel,
        color = ai.antigem.data.remote.SystemStatus.READY.dotColor,
        detail = null,
        action = null,
        pending = false,
        isReady = true,
        running = true
    )
}
