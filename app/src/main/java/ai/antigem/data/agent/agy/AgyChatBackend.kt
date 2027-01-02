package ai.antigem.data.agent.agy

import android.app.Application
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.str
import ai.antigem.data.preferences.*
import ai.antigem.data.memory.MemoryBridgeClient
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.remote.*
import ai.antigem.domain.model.*
import ai.antigem.ui.chat.PendingToolApproval
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal fun approvalHostMatches(host: String, generation: Long, currentHost: String, currentGeneration: Long) =
    host == currentHost && generation == currentGeneration

enum class AgySkipPermissionsSupport { UNKNOWN, SUPPORTED, UNSUPPORTED }

internal fun samePhoneRequest(id: String, key: String?, expected: AgyRemotePermission?, live: AgyRemotePermission?) =
    expected != null && expected.session_id == id && expected.key.isNotBlank() &&
        expected.key == key && expected == live

internal fun showTurnError(id: String, attached: String?, valid: () -> Boolean) =
    id == attached && runCatching(valid).getOrDefault(false)

internal class AgyQueue {
    enum class Phase { WAITING, HELD, RETRY, SENDING }
    enum class Decision { WAIT, HOLD, SEND }
    // Identity distinguishes attempts even when a cancelled poll finishes after a retry.
    class Item(val host: String, val chat: String, val entry: QueuedMessage, val files: List<ChatAttachment>,
               val phase: Phase = Phase.WAITING, val turn: AgyQueuedTurn? = null) {
        fun matches(url: String, id: String) = host == url && chat == id
        fun at(next: Phase) = Item(host, chat, entry, files, next,
            if (next == Phase.RETRY) turn?.retry() else turn)
        fun decide(status: WorkerStatus): Decision = when {
            phase != Phase.WAITING && phase != Phase.RETRY -> Decision.HOLD
            status.busy -> if (phase == Phase.RETRY) Decision.HOLD else Decision.WAIT
            status.state == "idle" || (phase == Phase.RETRY && status.state == "error") -> Decision.SEND
            else -> Decision.HOLD
        }
    }
    private val items = MutableStateFlow<List<Item>>(emptyList())
    val state = items.asStateFlow()
    private val stops = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, Long>()
    fun generation(host: String, chat: String) = stops[host to chat] ?: 0L

    @Synchronized fun stop(host: String, chat: String) {
        stops[host to chat] = generation(host, chat) + 1
        hold(host, chat)
    }

    @Synchronized fun admit(item: Item, generation: Long) {
        check(generation == this.generation(item.host, item.chat)) { "AGY queue stopped before admission" }
        enqueue(item)
    }

    fun enqueue(item: Item) = items.update { it + item }
    fun head(item: Item) = items.value.firstOrNull { it.matches(item.host, item.chat) } === item
    fun hold(host: String, chat: String, attempt: Item? = null) = items.update { list ->
        if (attempt != null && attempt !in list) list else list.map {
            if (it.matches(host, chat) && (it === attempt || it.phase != Phase.SENDING)) it.at(Phase.HELD) else it
        }
    }
    fun claim(item: Item, next: Phase): Item? {
        if (next == Phase.RETRY && item.phase != Phase.HELD) return null
        if (next == Phase.SENDING && item.phase !in listOf(Phase.WAITING, Phase.RETRY)) return null
        val replacement = item.at(next)
        while (true) {
            val list = items.value
            if (list.firstOrNull { it.matches(item.host, item.chat) } !== item) return null
            if (items.compareAndSet(list, list.map { if (it === item) replacement else it })) return replacement
        }
    }
    fun remove(item: Item) = items.update { it - item }
}

/** Merged registry rows deleted in the app, kept out of the list while the daemon still lists them. */
internal fun googleLoginUrl(raw: String?): String? = raw?.takeIf {
    it.startsWith("https://accounts.google.com/o/oauth2/") &&
        runCatching { java.net.URI(it).rawAuthority == "accounts.google.com" }.getOrDefault(false)
}

private const val CLOUD_ORCH_FORGOTTEN_KEY = "forgotten"

internal fun MemoryBridgeClient.HistoryChat.isSavedAgyCandidate(excluded: Set<String>) =
    agent == "agy" && chatId.isNotBlank() && chatId !in excluded

internal data class AgyRefreshTarget(val host: String, val local: Boolean) {
    fun needsReconnect(previous: AgyRefreshTarget?, online: Boolean?) =
        previous != this || online != true
}

internal data class AgyBanner(val visible: Boolean = false, val connecting: Boolean = false) {
    // Keep the outgoing content until AnimatedVisibility finishes shrinking it.
    fun finish(online: Boolean?) = if (online == false) AgyBanner(visible = true) else copy(visible = false)
}

internal data class AgyCatalogOwner(val target: AgyRefreshTarget, val email: String?) {
    fun retainCatalog(previous: AgyCatalogOwner?, empty: Boolean) = empty && this == previous
}

internal fun AgyRemoteUsage.quotaSummary(): QuotaSummaryResponse {
    fun AgyRemoteUsageWindow.window(label: String) = remainingPercent?.let {
        QuotaWindowInfo(window = label, displayName = label, remainingFraction = it.toFloat() / 100f,
            remainingPct = "$it%", usedPct = "${100 - it}%", resetTime = resetsAt)
    }
    return QuotaSummaryResponse(groups.map {
        ModelQuotaGroup(groupName = it.title, fiveHour = it.fiveHour?.window("5h"), weekly = it.weekly?.window("7d"))
    })
}

internal fun agyModelQuotas(
    models: List<AiModel>, summary: QuotaSummaryResponse, overrides: Map<String, String>, pill: QuotaPillWindow
): List<ModelQuota> {
    val groups = AgyQuotaGroups.groups(summary)
    return models.mapNotNull { model ->
        val group = AgyQuotaGroups.groupOf(model, groups, overrides) ?: return@mapNotNull null
        val weeklyEmpty = group.tightestWeekly?.let { it.remaining * 100f < 0.05f } == true
        group.toModelQuota(model.id, if (weeklyEmpty) QuotaPillWindow.WEEKLY else pill)
    }
}

class AgyChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val authPrefs: AuthPreferences,
    private val store: ChatSessionStore,
    private val isNetworkConnectedProvider: () -> Boolean,
    private val onHubOnline: () -> Unit,
    /** Long outputs of finished tool steps show as previews, read whole when their card is opened (the chat screen's chats only). */
    toolPreviews: Boolean = false,
    /** Remember model choices and update shared expansion caches (false for isolated companion chats). */
    private val rememberChoices: Boolean = true
) : AgentChatBackend {

    override val kind = AgentKind.AGY

    private val _conversations = store.conversations
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()

    private val _currentConversation = store.currentConversation
    override val currentConversation: StateFlow<Conversation?> = _currentConversation.asStateFlow()

    private val _messages = store.messages
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _conversationError = store.conversationError
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()

    val client = RemoteAgyClient()
    val processStatus = MutableStateFlow<AgyRemoteStatus?>(null)
    /** Effective auto-approve state persisted for AGY on this phone and pushed to its bridge. */
    val skipPermissions: StateFlow<Boolean> = authPrefs.agySkipPermissions
        .stateIn(backendScope, SharingStarted.Eagerly, false)
    /** Whether the connected bridge advertises the auto-approve setting. */
    val skipPermissionsSupport: StateFlow<AgySkipPermissionsSupport> = processStatus
        .map { status ->
            when {
                status == null -> AgySkipPermissionsSupport.UNKNOWN
                status.skipPermissions != null -> AgySkipPermissionsSupport.SUPPORTED
                else -> AgySkipPermissionsSupport.UNSUPPORTED
            }
        }
        .stateIn(backendScope, SharingStarted.Eagerly, AgySkipPermissionsSupport.UNKNOWN)
    private val skipReconcileLock = Any()
    private val skipPushMutex = Mutex()
    /** One-shot guard for one host/generation/value while a push is in flight. */
    private var skipPushKey: Triple<String, Long, Boolean>? = null
    private var unsupportedCloud = false
    val trajectoryEngine = ai.antigem.domain.chat.TrajectoryEngine(toolPreviews)
    private val _hasReceivedInitialSync = MutableStateFlow(false)
    val hasReceivedInitialSync: StateFlow<Boolean> = _hasReceivedInitialSync.asStateFlow()

    private val _isConversationsLoading = MutableStateFlow(true)
    val isConversationsLoading: StateFlow<Boolean> = _isConversationsLoading.asStateFlow()

    val artifacts: StateFlow<List<ai.antigem.domain.model.ArtifactSnapshot>> = trajectoryEngine.artifacts
    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    private val _enabledModelIds = MutableStateFlow<Set<String>?>(null)
    val enabledModelIds: StateFlow<Set<String>?> = _enabledModelIds.asStateFlow()

    private val _enabledModels = MutableStateFlow<List<AiModel>>(emptyList())
    val enabledModels: StateFlow<List<AiModel>> = _enabledModels.asStateFlow()

    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()

    private val _selectedModelId = MutableStateFlow("")
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()

    /** The model the user last picked (the saved default); new chats start on it. */
    @Volatile private var pickedModelId = ""

    val preferredModelName: StateFlow<String> = authPrefs.preferredModelName
        .map { it ?: "" }
        .stateIn(backendScope, SharingStarted.Eagerly, "")

    private val _quotas = MutableStateFlow<List<ModelQuota>>(emptyList())
    val quotas: StateFlow<List<ModelQuota>> = _quotas.asStateFlow()

    private val _quotaSummary = MutableStateFlow<ai.antigem.domain.model.QuotaSummaryResponse?>(null)
    val quotaSummary: StateFlow<ai.antigem.domain.model.QuotaSummaryResponse?> = _quotaSummary.asStateFlow()

    init {
        // moving a model to another quota group, or switching the pill between 5h and 7d, updates the pill right away
        ai.antigem.domain.model.ModelGroupPrefs.init(application)
        backendScope.launch {
            combine(
                ai.antigem.domain.model.ModelGroupPrefs.overrides(ai.antigem.domain.model.QuotaAgent.AGY),
                ai.antigem.domain.model.ModelGroupPrefs.pillWindow(ai.antigem.domain.model.QuotaAgent.AGY)
            ) { _, _ -> }.collect { recomputeQuotas() }
        }
    }

    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()
    fun setModelEnabled(modelId: String, isEnabled: Boolean) {
        val currentIds = _enabledModelIds.value?.toMutableSet() ?: _availableModels.value.map { it.id }.toMutableSet()
        if (isEnabled) {
            currentIds.add(modelId)
        } else {
            if (currentIds.size > 1) { // Don't allow disabling all models
                currentIds.remove(modelId)
            }
        }
        backendScope.launch {
            authPrefs.saveEnabledModelIds(currentIds)
        }
    }

    fun enableAllModels() {
        val allIds = _availableModels.value.map { it.id }.toSet()
        backendScope.launch {
            authPrefs.saveEnabledModelIds(allIds)
        }
    }

    private fun recomputeEnabledModels() {
        val all = _availableModels.value
        val enabledSet = _enabledModelIds.value
        val filtered = if (enabledSet.isNullOrEmpty()) {
            all
        } else {
            all.filter { it.id in enabledSet || it.key in enabledSet }
        }
        _enabledModels.value = if (filtered.isNotEmpty()) filtered else all
    }

    private val _bridgeStatusMessage = MutableStateFlow<String?>(null)
    val bridgeStatusMessage: StateFlow<String?> = _bridgeStatusMessage.asStateFlow()
    data class ContextUsage(val conversationId: String, val usage: exa.language_server_pb.ContextWindowUsage)
    internal val contextFeed = ContextFeed<exa.language_server_pb.ContextWindowUsage>()

    internal fun contextScope(
        id: String, model: String = selectedModelId.value, auth: AgyHubClient.AgyAuthInfo = agyAuthInfo.value,
        rows: List<ChatMessage> = messages.value,
    ): ContextScope {
        val owner = auth.email.trim().lowercase().takeIf {
            auth.status == AgyHubClient.AgyAuthStatus.AUTHENTICATED
        }.orEmpty()
        return ContextScope(AgentKind.AGY, owner, contextTarget(),
            id, model, contextRevision(id, rows))
    }
    val contextUsage = MutableStateFlow<ContextUsage?>(null)
    val isCompacting = MutableStateFlow(false)
    val isTranscribingAudio = MutableStateFlow(false)
    val activeInstances = MutableStateFlow<List<AgyActiveInstance>>(emptyList())
    val pendingApprovals = MutableStateFlow<List<PendingToolApproval>>(emptyList())
    val isCurrentChatBackgroundActive = MutableStateFlow(false)
    val isAnyGenerationOrTaskActive = combine(isStreaming, activeInstances) { busy, instances ->
        busy || instances.any { it.isBusy }
    }.stateIn(backendScope, SharingStarted.Eagerly, false)
    override val activity = combine(isStreaming, pendingApprovals) { busy, pending ->
        ChatActivity.of(busy, approval = pending.isNotEmpty(), question = false)
    }.stateIn(backendScope, SharingStarted.Eagerly, ChatActivity.IDLE)

    private val _isServerOnline = MutableStateFlow<Boolean?>(null)
    val isServerOnline: StateFlow<Boolean?> = _isServerOnline.asStateFlow()

    private val _isReconnecting = MutableStateFlow(false)
    val isReconnecting: StateFlow<Boolean> = _isReconnecting.asStateFlow()
    private val _banner = MutableStateFlow(AgyBanner())
    internal val banner = _banner.asStateFlow()
    private var onlineTarget: AgyRefreshTarget? = null
    @Volatile private var catalogOwner: AgyCatalogOwner? = null

    private val _isBridgeOnline = MutableStateFlow<Boolean?>(null)
    val isBridgeOnline: StateFlow<Boolean?> = _isBridgeOnline.asStateFlow()

    private val _agyAuthInfo = MutableStateFlow(ai.antigem.data.remote.AgyHubClient.AgyAuthInfo(status = ai.antigem.data.remote.AgyHubClient.AgyAuthStatus.CHECKING))
    val agyAuthInfo: StateFlow<ai.antigem.data.remote.AgyHubClient.AgyAuthInfo> = _agyAuthInfo.asStateFlow()

    private val _isAuthBusy = MutableStateFlow(false)
    val isAuthBusy: StateFlow<Boolean> = _isAuthBusy.asStateFlow()

    private val _authFeedbackMessage = MutableSharedFlow<String>(replay = 0, extraBufferCapacity = 1)
    val authFeedbackMessage: SharedFlow<String> = _authFeedbackMessage.asSharedFlow()

    private val _pendingLoginUrl = MutableStateFlow<String?>(null)
    val pendingLoginUrl: StateFlow<String?> = _pendingLoginUrl.asStateFlow()

    private fun clearPendingLoginUrl() {
        _pendingLoginUrl.value = null
    }

    val connectionState: StateFlow<ai.antigem.data.remote.BridgeConnectionState> = combine(_isServerOnline, isCurrentChatActivelyRunning) { online, streaming ->
        when {
            online == false -> ai.antigem.data.remote.BridgeConnectionState.OFFLINE_ERROR
            streaming -> ai.antigem.data.remote.BridgeConnectionState.STREAMING
            online == true -> ai.antigem.data.remote.BridgeConnectionState.CONNECTED_READY
            else -> ai.antigem.data.remote.BridgeConnectionState.CONNECTING
        }
    }.stateIn(backendScope, SharingStarted.Eagerly, ai.antigem.data.remote.BridgeConnectionState.CONNECTING)
    val hubStatus = MutableStateFlow(AgyHubStatus())
    // The legacy UI gates readiness on hasCsrfToken. ACP uses bridge authentication alone.
    val systemConnectionState = combine(isBridgeOnline, hubStatus, agyAuthInfo) { online, status, auth ->
        if (online != true) SystemConnectionState.Offline else SystemConnectionState.Connected(
            hubStatus = status.status, error = status.error, isAuth = auth.isLoggedIn,
            isAuthChecking = auth.status == AgyHubClient.AgyAuthStatus.CHECKING,
            hasCsrfToken = status.status == "online")
    }.stateIn(backendScope, SharingStarted.Eagerly, SystemConnectionState.Offline)

    private val registryIds = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private var otherOwners: () -> Set<String> = { emptySet() }
    private val summariesLock = Any()
    /** The daemon's cloud-orchestration registry client (started by [startCloudOrchSync]) and its pull loop. */
    private var cloudOrch: ai.antigem.data.remote.CloudOrchRegistryClient? = null
    private var cloudOrchJob: Job? = null

    /** Merged registry rows deleted in the app, shared with the client and persisted (see [startCloudOrchSync]). */
    private val cloudOrchForgotten = HashSet<String>()

    private val cloudOrchPrefs by lazy {
        application.getSharedPreferences("cloud_orch", android.content.Context.MODE_PRIVATE)
    }

    fun startCloudOrchSync(
        prefs: ai.antigem.data.agent.dsh.DshPreferences,
        otherChatIds: () -> Set<String>,
        boxIds: () -> Set<String> = { emptySet() },
        pin: (Conversation, String) -> Unit = { _, _ -> },
        unpin: (String) -> Unit = {}
    ) {
        if (cloudOrchJob?.isActive == true) return
        otherOwners = { otherChatIds() + boxIds() }
        cloudOrchForgotten.clear()
        cloudOrchForgotten += cloudOrchPrefs.getStringSet(CLOUD_ORCH_FORGOTTEN_KEY, emptySet()).orEmpty()
        val client = cloudOrch ?: ai.antigem.data.remote.CloudOrchRegistryClient(
            remote = {
                // read live: the active box (and so the bridge host) can change under the loop
                val box = ai.antigem.data.box.BoxRegistry.of(application).active.value
                ai.antigem.data.remote.RegistryTarget(
                    (box?.dshUrl ?: prefs.remoteUrl.value).trim(),
                    (box?.dshToken ?: prefs.remoteToken.value).trim(),
                    box?.instaboxMachine.orEmpty(), box?.id.orEmpty()
                )
            },
            forgotten = cloudOrchForgotten
        ).also { cloudOrch = it }
        cloudOrchJob = client.startPeriodicSync(
            backendScope,
            autoConnect = { ai.antigem.data.agent.dsh.DshPreferences.isAutoConnectCloud(application) }
        ) { registry, target ->
            // one id set per pull, not one scan per record
            val ownedElsewhere = otherChatIds()
            synchronized(summariesLock) {
                if (!client.isCurrent(target)) return@startPeriodicSync
                val merged = client.mergeConversations(
                    _conversations.value, registry, { it in ownedElsewhere }, target,
                    { row -> registryIds.add(row.id); pin(row, target.key) }, { id -> registryIds.remove(id); unpin(id) }
                )
                if (merged != _conversations.value) _conversations.value = merged
            }
            if (!client.isCurrent(target)) return@startPeriodicSync
            // a chat deleted in the app stays out across restarts
            val forgotten = cloudOrchForgotten.toSet()
            for ((parentId, childId) in ai.antigem.data.remote.CloudOrchRegistryClient.collectCloudParentLinks(
                registry = registry,
                forgotten = forgotten,
                existingLinks = ai.antigem.data.preferences.SummonedChatLinks.links.value
            )) {
                ai.antigem.data.preferences.SummonedChatLinks.link(parentId, childId)
            }
            if (forgotten != cloudOrchPrefs.getStringSet(CLOUD_ORCH_FORGOTTEN_KEY, emptySet())) {
                cloudOrchPrefs.edit().putStringSet(CLOUD_ORCH_FORGOTTEN_KEY, forgotten).apply()
            }
        }
    }
    private var monitor: Job? = null
    private var reader: Job? = null
    private var attached: String? = null
    private var attachedHost: String? = null
    private var approvalGeneration = -1L
    private val mutations = Mutex()
    private val chatModels = java.util.concurrent.ConcurrentHashMap<String, AgyRemoteModelResult>()
    @Volatile private var accountGeneration = -1L
    @Volatile private var accountEpoch = 0L
    internal fun modelOwner() = Triple(AuthPreferences.currentBridgeHttpUrl,
        AuthPreferences.bridgeHostGeneration, accountEpoch)
    private val local = application.getSharedPreferences("agy_acp", android.content.Context.MODE_PRIVATE)
    private fun key(id: String) = "${AuthPreferences.currentBridgeHttpUrl}|$id"

    private fun launchOperation(block: suspend () -> Unit): Job = backendScope.launch {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _conversationError.value = e.message ?: "AGY request failed"
        }
    }

    override fun start() {
        if (monitor?.isActive == true) return
        monitor = backendScope.launch {
            BridgeInfo.changes.onEach { refresh() }.launchIn(this)
            LocalServerManager.status.drop(1).filterIsInstance<LocalServerStatus.Running>()
                .onEach { if (!AuthPreferences.currentRemoteMode && _isBridgeOnline.value != true) refresh() }
                .launchIn(this)
            authPrefs.enabledModelIds.onEach {
                _enabledModelIds.value = it
                recomputeEnabledModels()
            }.launchIn(this)
            while (isActive) {
                refresh()
                delay(if (_isServerOnline.value == true) 60_000L else 10_000L)
            }
        }
    }

    private val refreshLock = Mutex()
    @Volatile private var refreshGeneration = 0L

    private suspend fun refresh() {
        val generation = refreshGeneration
        refreshLock.withLock {
            // Requests arriving during a refresh share one trailing pass.
            if (generation != refreshGeneration) return
            refreshGeneration++
            refreshOnce()
        }
    }

    private suspend fun refreshOnce() {
        val host = AuthPreferences.currentBridgeHttpUrl
        val local = !AuthPreferences.currentRemoteMode
        val generation = AuthPreferences.bridgeHostGeneration
        fun current() = approvalHostMatches(host, generation, AuthPreferences.currentBridgeHttpUrl,
            AuthPreferences.bridgeHostGeneration) && local == !AuthPreferences.currentRemoteMode
        if (accountGeneration != generation && _agyAuthInfo.value.isLoggedIn) clearAccount()
        val target = AgyRefreshTarget(host, local)
        if (target.needsReconnect(onlineTarget, _isServerOnline.value)) {
            _isReconnecting.value = true
            _banner.value = AgyBanner(visible = true, connecting = true)
        }
        try {
            val connection = client.pinned(host)
            var result = connection.status()
            var retries = 0
            while (local && current() && result.exceptionOrNull() is java.net.ConnectException &&
                retries < 40 && (LocalServerManager.status.value is LocalServerStatus.Starting ||
                    (retries < 3 && LocalServerManager.status.value is LocalServerStatus.Idle))) {
                delay(if (retries++ < 3) 200L else 750L)
                if (!current()) return
                result = connection.status()
            }
            currentCoroutineContext().ensureActive()
            if (!current()) return
            val status = result.onFailure {
                _isBridgeOnline.value = false
                clearAccount()
            }.getOrThrow()
            processStatus.value = status
            _isBridgeOnline.value = true
            val ready = status.verified && status.installed && !status.stopped
            _isServerOnline.value = ready && status.running
            if (_isServerOnline.value == true) onlineTarget = target
            else if (!_isReconnecting.value) _banner.value = AgyBanner(visible = true)
            hubStatus.value = AgyHubStatus(
                status = when {
                    status.stopped -> "stopped"
                    !ready -> "error"
                    !status.running -> "idle"
                    else -> "online"
                },
                error = status.error?.takeIf { it.isNotBlank() }, logs = status.logs, stoppedByUser = status.stopped)
            _bridgeStatusMessage.value = hubStatus.value.error
            if (!status.verified || !status.installed) {
                clearAccount()
                BridgeInfo.refreshAgyCli()
                return
            }
            reconcileSkipPermissions(status, connection, host, generation)
            if (_isAuthBusy.value) return
            if (!readAccount() || !ready || !current()) return
            refreshQuotas(force = false)
            if (!status.running) {
                val prefs = ai.antigem.data.agent.AgentPreferences
                if (!AuthPreferences.currentRemoteMode && (!prefs.autoStartOnLaunchSync(application) ||
                        AgentKind.AGY !in prefs.autoStartHarnessesSync(application))) {
                    _isServerOnline.value = false
                    hubStatus.value = AgyHubStatus(status = "idle")
                    return
                }
                hubStatus.value = hubStatus.value.copy(status = "starting")
                connection.start().getOrThrow()
                val started = connection.status().getOrThrow()
                if (!current()) return
                processStatus.value = started
                check(started.running && started.installed && started.verified && !started.stopped) {
                    started.error ?: "AGY stopped during startup"
                }
                _isServerOnline.value = true
                onlineTarget = target
                hubStatus.value = hubStatus.value.copy(status = "online", logs = started.logs)
            }
            syncAgyConversations()
            refreshActiveInstances()
            _isRefreshingModels.value = true
            val account = _agyAuthInfo.value
            val owner = AgyCatalogOwner(target, account.email)
            val (models, currentModel) = connection.models().getOrElse {
                if (it is CancellationException || it is java.io.IOException) throw it
                if (current()) _bridgeStatusMessage.value = it.message
                return
            }
            if (!current() || account !== _agyAuthInfo.value) return
            val catalog = models.mapNotNull {
                val id = it.modelId.trim()
                if (id.isEmpty()) return@mapNotNull null
                val effort = effortVariantOf(id)
                AiModel(
                    id = id,
                    displayName = it.name.ifBlank { id },
                    description = "AGY",
                    key = id,
                    baseName = effort?.family ?: it.name.ifBlank { id },
                    tier = effort?.label,
                    groupKey = effort?.family.orEmpty(),
                    levelKey = effort?.level.orEmpty(),
                    supportsThinking = effort != null
                )
            }.distinctBy { it.id }
            // Both effort choices and per-model quotas derive from this list.
            if (owner.retainCatalog(catalogOwner, catalog.isEmpty())) return
            val saved = authPrefs.preferredModelId.first()
            if (!current() || account !== _agyAuthInfo.value) return
            catalogOwner = owner
            _availableModels.value = catalog
            recomputeEnabledModels()
            recomputeQuotas()
            pickedModelId = enabledModels.value.firstOrNull { it.id == saved }?.id
                ?: enabledModels.value.firstOrNull { it.id == currentModel }?.id
                ?: enabledModels.value.firstOrNull()?.id.orEmpty()
            val id = attached
            if (id == null) {
                if (catalog.none { it.id == selectedModelId.value }) _selectedModelId.value = pickedModelId
            } else if (attachedHost == host && approvalGeneration == generation) {
                chatModels[key(id)]?.let {
                    if (agyModelId(it.model, it.effort, catalog) != selectedModelId.value)
                        workerModel(id, it.model, it.effort)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!current()) return
            _isServerOnline.value = false
            _bridgeStatusMessage.value = e.message
            hubStatus.value = AgyHubStatus(status = "error", error = e.message)
        } finally {
            if (current()) _banner.value = _banner.value.finish(_isServerOnline.value)
            _isReconnecting.value = false
            _isRefreshingModels.value = false
            _isConversationsLoading.value = false
        }
    }

    fun startServer() { launchOperation { client.start().getOrThrow(); refresh() } }
    fun stopServer() { launchOperation { client.stop().getOrThrow(); detach(); refresh() } }

    /** Persists AGY auto-approve and pushes it to the active phone bridge when supported. */
    fun setSkipPermissions(enabled: Boolean) {
        backendScope.launch {
            authPrefs.setAgySkipPermissions(enabled)
            if (processStatus.value?.skipPermissions != null) {
                val host = AuthPreferences.currentBridgeHttpUrl
                val generation = AuthPreferences.bridgeHostGeneration
                synchronized(skipReconcileLock) { skipPushKey = Triple(host, generation, enabled) }
                skipPushMutex.withLock {
                    if (authPrefs.agySkipPermissions.first() != enabled) return@withLock
                    pushSkipPermissions(enabled)
                }
            }
            refresh()
        }
    }

    private suspend fun pushSkipPermissions(enabled: Boolean): Result<Boolean> {
        val host = AuthPreferences.currentBridgeHttpUrl
        val generation = AuthPreferences.bridgeHostGeneration
        val key = Triple(host, generation, enabled)
        return client.pinned(host).setSkipPermissions(enabled)
            .onSuccess { saved ->
                synchronized(skipReconcileLock) { if (skipPushKey == key) skipPushKey = null }
                if (host == AuthPreferences.currentBridgeHttpUrl && generation == AuthPreferences.bridgeHostGeneration) {
                    processStatus.value = processStatus.value?.copy(skipPermissions = saved)
                }
            }
            .onFailure { e ->
                synchronized(skipReconcileLock) { if (skipPushKey == key) skipPushKey = null }
                if (host == AuthPreferences.currentBridgeHttpUrl && generation == AuthPreferences.bridgeHostGeneration) {
                    _bridgeStatusMessage.value = e.message
                }
            }
    }

    private suspend fun reconcileSkipPermissions(status: AgyRemoteStatus, connection: RemoteAgyClient, host: String, generation: Long) {
        val reported = status.skipPermissions
        if (reported == null) {
            synchronized(skipReconcileLock) { skipPushKey = null }
            return
        }
        val desired = authPrefs.agySkipPermissions.first()
        if (reported == desired) {
            synchronized(skipReconcileLock) { skipPushKey = null }
            return
        }
        val key = Triple(host, generation, desired)
        synchronized(skipReconcileLock) {
            if (skipPushKey == key) return
            skipPushKey = key
        }
        skipPushMutex.withLock {
            val current = synchronized(skipReconcileLock) { skipPushKey == key }
            if (!current || host != AuthPreferences.currentBridgeHttpUrl ||
                generation != AuthPreferences.bridgeHostGeneration || authPrefs.agySkipPermissions.first() != desired) return
            connection.setSkipPermissions(desired)
                .onSuccess { saved ->
                    synchronized(skipReconcileLock) { if (skipPushKey == key) skipPushKey = null }
                    if (host == AuthPreferences.currentBridgeHttpUrl && generation == AuthPreferences.bridgeHostGeneration) {
                        processStatus.value = processStatus.value?.copy(skipPermissions = saved)
                        backendScope.launch { refresh() }
                    }
                }
                .onFailure { e ->
                    synchronized(skipReconcileLock) { if (skipPushKey == key) skipPushKey = null }
                    if (host == AuthPreferences.currentBridgeHttpUrl && generation == AuthPreferences.bridgeHostGeneration) {
                        _bridgeStatusMessage.value = e.message
                    }
                }
        }
    }
    override fun retryConnections() { launchOperation { refresh() } }
    override fun onAppForegrounded() = retryConnections()
    fun checkBridgeHealth() = retryConnections()
    fun onDrawerOpened() = syncAgyConversations()
    fun onUserStartedTyping() { if (isServerOnline.value == false) retryConnections() }

    private val accountLock = Mutex()

    private fun clearAccount() {
        _agyAuthInfo.value = AgyHubClient.AgyAuthInfo(status = AgyHubClient.AgyAuthStatus.OFFLINE)
        if (rememberChoices) store.userEmail.value = null
        resetQuotaState()
    }

    private suspend fun readAccount(): Boolean = accountLock.withLock {
        val host = AuthPreferences.currentBridgeHttpUrl
        val generation = AuthPreferences.bridgeHostGeneration
        try {
            val reply = client.pinned(host).loginStatus()
            if (!approvalHostMatches(host, generation, AuthPreferences.currentBridgeHttpUrl,
                    AuthPreferences.bridgeHostGeneration)) return@withLock false
            val signed = reply.str("signedIn") == "true"
            val email = if (signed) reply.str("account").orEmpty() else ""
            if (!signed || (_agyAuthInfo.value.isLoggedIn &&
                    (accountGeneration != generation || email != _agyAuthInfo.value.email))) resetQuotaState()
            accountGeneration = generation
            _agyAuthInfo.value = AgyHubClient.AgyAuthInfo(
                status = if (signed) AgyHubClient.AgyAuthStatus.AUTHENTICATED else AgyHubClient.AgyAuthStatus.UNAUTHENTICATED,
                isLoggedIn = signed, email = email)
            if (rememberChoices) store.userEmail.value = email.ifBlank { null }
            signed
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (host == AuthPreferences.currentBridgeHttpUrl && generation == AuthPreferences.bridgeHostGeneration) clearAccount()
            false
        }
    }

    fun checkAgyAuthStatus(userInitiated: Boolean = false, accountChanged: Boolean = false) {
        launchOperation {
            if (readAccount()) refreshQuotas()
            else if (userInitiated && !_isAuthBusy.value) _authFeedbackMessage.tryEmit("AGY sign-in could not be confirmed.")
        }
    }

    /** A model id's thinking-level variant ("gemini-4-neon-high"): its family, level and shown label. */
    private data class EffortVariant(val family: String, val level: String, val label: String)

    private fun effortVariantOf(id: String): EffortVariant? {
        // longest / most specific first, so "xhigh" is never read as "high"
        val suffixes = listOf(
            "xhigh" to "Extra High",
            "minimal" to "Minimal",
            "medium" to "Medium",
            "high" to "High",
            "low" to "Low",
            "max" to "Max",
            "med" to "Medium"
        )
        val lower = id.lowercase()
        val hit = suffixes.firstOrNull { (suffix, _) -> lower.endsWith("-$suffix") } ?: return null
        val family = id.dropLast(hit.first.length + 1)
        if (family.isBlank()) return null
        return EffortVariant(family = family, level = hit.first, label = hit.second)
    }
    fun modelAtLevel(baseId: String, level: String): Result<String> {
        val models = _enabledModels.value
        if (models.isEmpty()) return Result.failure(IllegalArgumentException("No Antigravity models are loaded yet."))
        val wantedId = baseId.ifBlank { _selectedModelId.value }
        models.singleOrNull { it.groupKey.isNotBlank() && it.groupKey == wantedId &&
            levelKey(it.levelKey) == levelKey(level) }?.let { return Result.success(it.id) }
        val base = models.firstOrNull { it.id == wantedId || it.key == wantedId || it.displayName.equals(wantedId, true) }
            ?: if (wantedId.isBlank()) models.first()
            else return Result.failure(IllegalArgumentException("No Antigravity model matches \"$baseId\"."))
        val group = base.groupKey.takeIf { it.isNotBlank() }?.let { key -> models.filter { it.groupKey == key } }.orEmpty()
        val name = base.baseName.ifBlank { base.displayName }
        if (group.size <= 1) {
            return Result.failure(IllegalArgumentException("$name has one thinking level: pick another model with model."))
        }
        val want = levelKey(level)
        val match = group.firstOrNull { levelKey(it.levelKey) == want || levelKey(it.tier.orEmpty()) == want }
            ?: return Result.failure(IllegalArgumentException(
                "No \"$level\" level for $name. It has: ${group.joinToString { "${it.levelKey} (${it.tier ?: it.displayName})" }}."))
        return Result.success(match.id)
    }

    /** "Extra High" / "x-high" / "med" as the level ids the models use (xhigh, medium). */
    private fun levelKey(raw: String): String = when (val v = raw.lowercase().replace(Regex("[\\s_-]+"), "")) {
        "extrahigh", "veryhigh" -> "xhigh"
        "med" -> "medium"
        "thinking" -> "high"
        else -> v
    }

    fun rememberChatModel(chatId: String, modelId: String, effort: String = "") {
        chatModels[key(chatId)] = AgyRemoteModelResult(chatId, modelId, effort)
    }

    internal fun ownsLocal(id: String) = id !in registryIds && conversations.value.any { it.id == id }

    private val unlisted = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    internal fun registerWorker(session: AgyRemoteSession) {
        val row = conversationOf(session)
        unlisted.add(key(row.id))
        rememberChatModel(row.id, session.model, session.effort)
        _conversations.update { list -> listOf(row) + list.filterNot { it.id == row.id } }
    }

    internal fun workerModel(id: String, model: String, effort: String = "") {
        rememberChatModel(id, model, effort)
        val resolved = agyModelId(model, effort, availableModels.value)
        if (attached == id && attachedHost == AuthPreferences.currentBridgeHttpUrl &&
            approvalGeneration == AuthPreferences.bridgeHostGeneration) {
            if (selectedModelId.value != resolved) {
                contextUsage.value = null
                contextFeed.detach()
            }
            _selectedModelId.value = resolved
            _currentConversation.update { if (it?.id == id) it.copy(modelId = resolved) else it }
        }
        _conversations.update { rows -> rows.map { if (it.id == id) it.copy(modelId = resolved) else it } }
    }
    fun modelOfChat(chatId: String) = recordedModelOfChat(chatId).orEmpty()
    internal fun effortOfChat(chatId: String) = chatModels[key(chatId)]?.effort?.takeIf { it.isNotBlank() }
    fun recordedModelOfChat(chatId: String): String? = chatModels[key(chatId)]?.let {
        agyModelId(it.model, it.effort, availableModels.value)
    }
        ?: conversations.value.find { it.id == chatId }?.modelId?.takeIf { it.isNotBlank() }

    override suspend fun switchModelOf(id: String, modelId: String): Result<Unit> = runCatching {
        check(!isSavedHistory(id)) { "Saved AGY history is read-only" }
        val owner = modelOwner()
        val result = client.pinned(owner.first).setModel(id, modelId).getOrThrow()
        check(owner == modelOwner()) { "AGY session target changed" }
        workerModel(id, result.model, result.effort)
    }

    override fun selectModel(modelId: String) {
        val id = attached
        val owner = modelOwner()
        if (id == null) _selectedModelId.value = modelId
        launchOperation {
            mutations.withLock {
                if (owner != modelOwner() || attached != id) return@withLock
                if (id != null) {
                    if (attachedHost != owner.first || approvalGeneration != owner.second) return@withLock
                    switchModelOf(id, modelId).getOrThrow()
                }
                pickedModelId = modelId
                if (rememberChoices) authPrefs.savePreferredModel(modelId, modelId,
                    availableModels.value.find { it.id == modelId }?.displayName.orEmpty())
            }
        }
    }

    override fun effortsOf(modelId: String): List<String> {
        val family = effortVariantOf(modelId)?.family ?: return emptyList()
        return enabledModels.value.filter { it.groupKey == family }.map { it.levelKey }
    }

    override fun selectEffort(effort: String) {
        modelAtLevel(selectedModelId.value, effort).onSuccess(::selectModel).onFailure { _conversationError.value = it.message }
    }
    override fun setEffort(level: String?) { if (level != null) selectEffort(level) }

    fun applyQuotaSummary(summary: ai.antigem.domain.model.QuotaSummaryResponse) {
        _quotaSummary.value = summary
        recomputeQuotas()
    }

    /**
     * Each model's quota from its group (the user's choice in the model picker, else the automatic one). A group
     * without a 5-hour limit (Argon) has none here: the pill falls back to its weekly limit, never a made-up 5h.
     * A used-up weekly limit (shown as 0%) wins over the 5h choice: the model can't run until it resets, while the
     * 5h window may still read 100%.
     */
    private fun recomputeQuotas() {
        val summary = _quotaSummary.value ?: return
        val overrides = ai.antigem.domain.model.ModelGroupPrefs.overrides(ai.antigem.domain.model.QuotaAgent.AGY).value
        val pill = ai.antigem.domain.model.ModelGroupPrefs.pillWindow(ai.antigem.domain.model.QuotaAgent.AGY).value
        _quotas.value = agyModelQuotas(_availableModels.value, summary, overrides, pill)
    }

    fun resetQuotaState() {
        accountEpoch++
        catalogOwner = null
        _availableModels.value = emptyList()
        recomputeEnabledModels()
        pickedModelId = ""
        _selectedModelId.value = ""
        chatModels.clear()
        _conversations.update { rows -> rows.map { if (it.id in registryIds) it else it.copy(modelId = "") } }
        attached?.let { id ->
            _currentConversation.update { if (it?.id == id && it.agent == AgentKind.AGY) it.copy(modelId = "") else it }
            contextUsage.value = null
            contextFeed.detach()
        }
        _quotas.value = emptyList()
        _quotaSummary.value = null
    }
    fun refreshQuotas(force: Boolean = true, showToastFeedback: Boolean = false) {
        val account = _agyAuthInfo.value
        val owner = modelOwner()
        if (!account.isLoggedIn || accountGeneration != owner.second) return
        launchOperation {
            if (owner != modelOwner()) return@launchOperation
            val usage = client.pinned(owner.first).usage(force).getOrElse {
                if (showToastFeedback) _authFeedbackMessage.tryEmit(it.message.orEmpty())
                return@launchOperation
            }
            if (owner != modelOwner() || account !== _agyAuthInfo.value ||
                !agyUsageMatches(account.email, usage.account)) return@launchOperation
            applyQuotaSummary(usage.quotaSummary())
        }
    }

    private fun conversationOf(session: AgyRemoteSession): Conversation {
        val k = key(session.id)
        val time = session.updated_at.takeIf { it > 0 } ?: System.currentTimeMillis()
        return Conversation(id = session.id, sessionId = session.id, title = local.getString("title:$k", null)
            ?: PromptExpansion.cleanTitle(session.title).ifBlank { "New Chat" },
            modelId = agyModelId(session.model, session.effort, availableModels.value),
            parentConversationId = session.parent.takeIf { it.isNotBlank() },
            archived = local.getBoolean("archive:$k", false), createdAt = time, updatedAt = time,
            workspaceUri = HostFileUri.of(session.directory), isRunning = activeInstances.value.any { it.conversationId == session.id })
    }

    internal fun isSavedHistory(id: String): Boolean {
        fun saved(row: Conversation) = row.id == id && row.agent == AgentKind.AGY && row.readOnly
        return id !in registryIds && (currentConversation.value?.let(::saved) == true || conversations.value.any(::saved))
    }

    internal suspend fun savedHistory(id: String): List<ChatMessage> {
        val host = AuthPreferences.currentBridgeHttpUrl
        val (chat, text) = MemoryBridgeClient.historyGet(id).getOrThrow()
        check(host == AuthPreferences.currentBridgeHttpUrl && chat.chatId == id && chat.agent == "agy" &&
            id !in otherOwners() && id !in registryIds) { "Saved AGY history target changed" }
        return listOf(ChatMessage(id = "saved-$id", conversationId = id, role = MessageRole.ASSISTANT,
            content = text, createdAt = chat.updated))
    }

    override suspend fun refreshThreads() {
        val host = AuthPreferences.currentBridgeHttpUrl
        val owner = modelOwner()
        val result = client.pinned(host).sessions()
        currentCoroutineContext().ensureActive()
        val rows = result.getOrNull().orEmpty()
        val saved = if (rememberChoices && host == AuthPreferences.currentBridgeHttpUrl)
            MemoryBridgeClient.historyList().getOrNull() else null
        val excluded = (otherOwners() + registryIds + rows.map { it.id }).toMutableSet()
        if (result.isFailure) {
            if (saved == null) result.getOrThrow()
            excluded.addAll(conversations.value.filterNot { it.readOnly }.map { it.id })
        }
        if (owner != modelOwner() || host != AuthPreferences.currentBridgeHttpUrl) return
        synchronized(summariesLock) {
            val visible = rows.filterNot { local.getBoolean("hidden:${key(it.id)}", false) }.map(::conversationOf)
            val archivedRows = saved?.mapNotNull { chat ->
                val id = chat.chatId
                if (!chat.isSavedAgyCandidate(excluded) || key(id) in unlisted ||
                    local.getBoolean("hidden:${key(id)}", false)) return@mapNotNull null
                Conversation(id = id, sessionId = id, title = local.getString("title:${key(id)}", null)
                    ?: chat.title, createdAt = chat.started, updatedAt = chat.updated,
                    archived = local.getBoolean("archive:${key(id)}", false), readOnly = true,
                    workspaceUri = HostFileUri.of(chat.project))
            }.orEmpty()
            visible.forEach { unlisted.remove(key(it.id)) }
            _conversations.update { old ->
                (visible + archivedRows + old.filter { result.isFailure || (saved == null && it.readOnly) || it.id in registryIds || it.id == attached || key(it.id) in unlisted })
                    .distinctBy { it.id }.sortedByDescending { it.updatedAt }
            }
        }
        result.getOrThrow()
        _hasReceivedInitialSync.value = true
    }

    fun syncAgyConversations(force: Boolean = false) {
        launchOperation {
            _isConversationsLoading.value = true
            try { refreshThreads() } finally { _isConversationsLoading.value = false }
        }
    }

    private fun install(row: Conversation) {
        detach()
        _currentConversation.value = row
        _messages.value = emptyList()
        _conversationError.value = null
        _selectedModelId.value = row.modelId
        if (rememberChoices) {
            ai.antigem.ui.components.ToolCallExpansionCache.setChat(row.id)
            ai.antigem.ui.components.CodeBlockExpansionCache.setChat(row.id)
        }
    }

    override fun startNewChat() {
        val id = "draft-" + UUID.randomUUID()
        val path = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path.orEmpty()
        unsupportedCloud = AgyCloud.selectedProjectId.value != null && AgyCloud.enabled.value
        install(Conversation(id = id, sessionId = id, workspaceUri = HostFileUri.of(path),
            modelId = pickedModelId.ifBlank { selectedModelId.value }))
    }

    override fun setWorkspaceOfNewChat(path: String) = onProjectChanged(path)
    fun onProjectChanged(projectPath: String) {
        if (attached == null) _currentConversation.update { it?.copy(workspaceUri = HostFileUri.of(projectPath)) }
    }

    private suspend fun create(workspace: String, model: String, title: String,
                               host: String = AuthPreferences.currentBridgeHttpUrl): Conversation {
        val owner = modelOwner()
        val connection = client.pinned(host)
        val session = connection.newSession(HostFileUri.toPath(workspace), title, model).getOrThrow()
        if (host != AuthPreferences.currentBridgeHttpUrl) {
            connection.close(session.id).getOrThrow()
            error("AGY host changed")
        }
        check(owner == modelOwner()) { "AGY account or session changed" }
        val row = conversationOf(session).copy(
            workspaceUri = if (session.directory.isBlank()) HostFileUri.of(workspace) else HostFileUri.of(session.directory))
        rememberChatModel(row.id, session.model, session.effort)
        _conversations.update { listOf(row) + it.filterNot { c -> c.id == row.id } }
        return row
    }

    override suspend fun createChatNow(projectPath: String?, modelId: String?): String {
        val row = create(projectPath ?: ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path.orEmpty(),
            modelId ?: selectedModelId.value, "")
        selectConversation(row.id)
        return row.id
    }

    override fun selectConversation(id: String) {
        val row = conversations.value.find { it.id == id } ?: Conversation(id = id, sessionId = id, modelId = recordedModelOfChat(id).orEmpty())
        unsupportedCloud = false
        install(row.copy(modelId = modelOfChat(id)))
        if (!id.startsWith("draft-")) startPersistentStream(id)
    }

    internal fun recordBusy(id: String, busy: Boolean) {
        activeInstances.update { old ->
            val rest = old.filterNot { it.conversationId == id }
            if (busy) rest + AgyActiveInstance(id, modelOfChat(id), conversations.value.find { it.id == id }?.workspaceUri.orEmpty(), isBusy = true)
            else rest
        }
        _conversations.update { list -> list.map { if (it.id == id) it.copy(isRunning = busy) else it } }
        if (attached == id) {
            _isStreaming.value = busy
            _currentConversation.update { if (it?.id == id) it.copy(isRunning = busy) else it }
        }
    }

    fun refreshActiveInstances() {
        for (item in activeInstances.value) launchOperation {
            val status = client.session(item.conversationId).getOrThrow().first
            recordBusy(item.conversationId, status?.state in listOf("running", "waiting"))
        }
    }

    fun terminateInstance(conversationId: String) {
        if (isSavedHistory(conversationId)) return
        val host = AuthPreferences.currentBridgeHttpUrl
        holdQueue(conversationId, host)
        launchOperation { client.pinned(host).cancel(conversationId).getOrThrow() }
    }

    private suspend fun readStatus(id: String, connection: RemoteAgyClient) {
        val owner = modelOwner()
        val before = chatModels[key(id)]
        val status = connection.session(id).getOrThrow().first ?: return
        currentCoroutineContext().ensureActive()
        if (status.id != id || attached != id || owner != modelOwner() || attachedHost != owner.first ||
            approvalGeneration != owner.second || before !== chatModels[key(id)]) return
        workerModel(id, status.model, status.effort)
        if (status.context_limit in 1..Int.MAX_VALUE.toLong() && status.context_used in 0..Int.MAX_VALUE.toLong()) {
            val usage = exa.language_server_pb.ContextWindowUsage(estimated_tokens_used = status.context_used.toInt(),
                max_context_tokens = status.context_limit.toInt())
            contextUsage.value = ContextUsage(id, usage)
            contextFeed.publish(contextScope(id), usage, persistable = status.id == id && status.model.isNotBlank())
        }
    }

    fun startPersistentStream(conversationId: String) {
        val id = conversationId
        if (currentConversation.value?.id != id || id.startsWith("draft-")) return
        reader?.cancel()
        attached = id
        val host = AuthPreferences.currentBridgeHttpUrl
        attachedHost = host
        val generation = AuthPreferences.bridgeHostGeneration
        approvalGeneration = generation
        pendingApprovals.value = emptyList()
        fun sameHost() = host == AuthPreferences.currentBridgeHttpUrl &&
            generation == AuthPreferences.bridgeHostGeneration
        _isLoadingConversation.value = messages.value.isEmpty()
        reader = backendScope.launch {
            if (currentConversation.value?.readOnly == true) {
                try {
                    val rows = savedHistory(id)
                    ensureActive()
                    if (attached == id && host == AuthPreferences.currentBridgeHttpUrl) publishHistory(rows)
                } catch (e: Exception) {
                    ensureActive()
                    _conversationError.value = e.message
                } finally {
                    if (isActive && attached == id) _isLoadingConversation.value = false
                }
                return@launch
            }
            val transcript = AcpTranscript(id)
            var history: List<AgyRemoteMessage>? = null
            var knownUsageRows: List<ChatMessage> = if (historyRows.lastOrNull()?.conversationId == id) {
                historyRows
            } else {
                withContext(Dispatchers.IO) { ai.antigem.ui.chat.ChatTails.cachedMessages(AgentKind.AGY, id) }
            }
            var wait = 0
            var first = true
            var retriedOpen = false
            while (isActive && attached == id && sameHost()) {
                try {
                    val connection = client.pinned(host)
                    val page = connection.events(id, transcript.next, wait)
                    ensureActive()
                    if (attached != id || !sameHost()) break
                    if (page.reset) history = null
                    if (page.truncated && history == null) history = connection.messages(id).getOrNull()
                    val rows = withContext(Dispatchers.Default) {
                        transcript.applyPage(page)
                        if (page.more) emptyList() else {
                            val tail = transcript.messages(page.busy)
                            val rawRows = history?.let { restoreAcpHistory(id, it, tail, transcript.historyBefore) } ?: tail
                            preserveAcpTokenUsage(knownUsageRows, rawRows)
                        }
                    }
                    wait = if (page.more) 0 else 25
                    if (page.more) continue
                    val finished = isStreaming.value && !page.busy
                    if (attached != id || !sameHost()) break
                    if (rows.any { it.tokenUsage != null }) knownUsageRows = rows
                    publishHistory(rows)
                    if (rememberChoices) ai.antigem.data.attention.AttentionHub.onAcpPermissions(id, page.permissions)
                    pendingApprovals.value = approvalsOf(page.permissions)
                    if (page.lastError.isNotBlank()) _conversationError.value = page.lastError
                    else if (page.truncated) _conversationError.value = "AGY truncated its event history. Older tool details may be missing."
                    _isLoadingConversation.value = false
                    recordBusy(id, page.busy)
                    if (first || finished || page.reset || page.events.isEmpty() || page.events.any {
                            (it.data as? kotlinx.serialization.json.JsonObject).str("sessionUpdate") in
                                listOf("usage_update", "config_option_update")
                        }) {
                        readStatus(id, connection)
                        first = false
                    }
                    if (finished) {
                        syncAgyConversations()
                        refreshQuotas()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ensureActive()
                    if (attached != id || !sameHost()) break
                    if (first && !retriedOpen && transcript.next == 0L) {
                        retriedOpen = true
                        delay(350L)
                        continue
                    }
                    if (first && rememberChoices && messages.value.isEmpty() && sameHost()) {
                        val cached = runCatching { savedHistory(id) }.getOrNull()
                        ensureActive()
                        if (attached != id || !sameHost()) break
                        if (!cached.isNullOrEmpty()) {
                            _currentConversation.update { if (it?.id == id) it.copy(readOnly = true) else it }
                            publishHistory(cached)
                            _conversationError.value = "ACP could not open this chat. Showing saved history read-only."
                            _isLoadingConversation.value = false
                            return@launch
                        }
                    }
                    _conversationError.value = e.message
                    _isLoadingConversation.value = false
                    delay(3000)
                    wait = 0
                }
            }
            if (attached == id && approvalGeneration == generation && !sameHost()) {
                pendingApprovals.value = emptyList()
            }
        }
    }

    private var historyRows = emptyList<ChatMessage>()
    private var visibleCount = 200

    private fun publishHistory(rows: List<ChatMessage>) {
        historyRows = rows
        _messages.value = rows.takeLast(visibleCount)
    }

    override fun hasOlderHistory(id: String) = id == attached && historyRows.size > visibleCount
    override fun loadOlder() {
        visibleCount += 200
        publishHistory(historyRows)
    }
    override fun trimToNewest() {
        visibleCount = 200
        publishHistory(historyRows)
    }

    override fun sendMessage(content: String) {
        val files = store.attachments.value
        if (sendMessage(content, files)) store.attachments.compareAndSet(files, emptyList())
    }

    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (content.isBlank() && attachments.isEmpty()) return false
        if (currentConversation.value == null) startNewChat()
        val row = currentConversation.value ?: return false
        if (row.readOnly) return false
        if (row.agent != AgentKind.AGY || row.isCloud || unsupportedCloud) {
            unsupported("Google Remote Agents")
            return false
        }
        val host = AuthPreferences.currentBridgeHttpUrl
        if (attached == row.id && attachedHost != host) return false
        if (sending?.id == row.id || queue.state.value.any { it.matches(host, row.id) } ||
            !_isStreaming.compareAndSet(false, true)) {
            if (row.id.startsWith("draft-") || attached != row.id) return false
            enqueuePrompt(host, row.id, content, attachments)
            return true
        }
        val model = selectedModelId.value
        _conversationError.value = null
        reader?.cancel()
        val request = Send(row.id)
        sending = request
        launchOperation {
            try {
                mutations.withLock {
                    val connection = client.pinned(host)
                    if (request.cancelled) return@withLock
                    val ready = if (row.id.startsWith("draft-")) create(row.workspaceUri, model, PromptExpansion.cleanTitle(content).take(80), host) else row
                    request.id = ready.id
                    check(host == AuthPreferences.currentBridgeHttpUrl) { "AGY host changed" }
                    val promoted = row.id != ready.id
                    if (promoted) {
                        ai.antigem.data.context.GlobalContext.rename(row.id, ready.id)
                        ai.antigem.data.memory.AgentMemory.rename(row.id, ready.id)
                    }
                    if (currentConversation.value?.id == row.id) {
                        attached = ready.id
                        attachedHost = host
                        _selectedModelId.value = ready.modelId
                        _currentConversation.value = ready
                    }
                    if (request.cancelled) {
                        if (promoted) ai.antigem.data.context.GlobalContext.forget(ready.id)
                        return@withLock
                    }
                    val identity = PromptExpansion.chatIdentity(row.id)
                    val prompt = if (identity != null && promoted && content.endsWith(identity))
                        content.removeSuffix(identity) + PromptExpansion.chatIdentity(ready.id).orEmpty()
                    else content
                    val promptResult = connection.prompt(ready.id, prompt, attachments) { !request.cancelled }
                    if (promptResult.isFailure && promoted) {
                        ai.antigem.data.context.GlobalContext.forget(ready.id)
                    }
                    promptResult.getOrThrow()
                    if (host != AuthPreferences.currentBridgeHttpUrl) return@withLock
                    recordBusy(ready.id, true)
                    if (request.cancelled) connection.cancel(ready.id).getOrThrow()
                }
            } catch (e: Exception) {
                queue.hold(host, request.id)
                throw e
            } finally {
                if (sending === request) {
                    sending = null
                    if (host == AuthPreferences.currentBridgeHttpUrl) {
                        _isStreaming.value = activeInstances.value.any { it.conversationId == request.id }
                        if (attached == request.id) startPersistentStream(request.id)
                    }
                }
            }
        }
        return true
    }

    private class Send(@Volatile var id: String, @Volatile var cancelled: Boolean = false)
    @Volatile private var sending: Send? = null

    override fun stopStreaming() {
        attached?.let { holdQueue(it, attachedHost ?: return) }
        if (attached != null && attachedHost != AuthPreferences.currentBridgeHttpUrl) return
        val request = sending
        if (request != null) request.cancelled = true else attached?.let(::terminateInstance)
    }

    override fun detach() {
        reader?.cancel()
        reader = null
        attached = null
        historyRows = emptyList()
        visibleCount = 200
        sending = null
        pendingApprovals.value = emptyList()
        contextUsage.value = null
        contextFeed.detach()
        _isStreaming.value = false
        _isLoadingConversation.value = false
    }

    override fun stop() {
        monitor?.cancel()
        monitor = null
        detach()
    }

    fun dispose() {
        stop()
        cloudOrchJob?.cancel()
    }

    override fun deleteConversation(id: String) {
        if (isSavedHistory(id)) return
        holdQueue(id, AuthPreferences.currentBridgeHttpUrl)
        launchOperation {
            if (!id.startsWith("draft-")) client.close(id).getOrThrow()
            // ACP close releases the live session. The CLI retains its transcript on disk.
            local.edit().putBoolean("hidden:${key(id)}", true).apply()
            if (currentConversation.value?.id == id) startNewChat()
            _conversations.update { list -> list.filterNot { it.id == id } }
        }
    }

    override fun forkConversation(id: String) {
        if (isSavedHistory(id)) return
        launchOperation {
            val fork = client.forkSession(id).getOrThrow()
            refreshThreads()
            if (attached == id) selectConversation(fork)
        }
    }

    private fun updateRow(id: String, transform: (Conversation) -> Conversation) {
        _conversations.update { list -> list.map { if (it.id == id) transform(it) else it } }
        _currentConversation.update { if (it?.id == id) transform(it) else it }
    }

    override fun renameConversation(id: String, title: String) {
        local.edit().putString("title:${key(id)}", title).apply()
        updateRow(id) { it.copy(title = title) }
    }

    override fun setArchived(id: String, archived: Boolean) {
        local.edit().putBoolean("archive:${key(id)}", archived).apply()
        updateRow(id) { it.copy(archived = archived) }
    }

    private fun approvalsOf(perms: List<AgyRemotePermission>): List<PendingToolApproval> = perms.mapIndexed { index, p ->
        val label = p.title.ifBlank { p.tool.ifBlank { "Permission requested" } }
        PendingToolApproval(
            toolCall = ToolCall(
                id = p.key,
                name = p.tool.ifBlank { "permission" },
                toolType = toolTypeOf(p),
                command = label,
                status = "PENDING_APPROVAL",
                stepIndex = index,
                interactionType = "permission"
            ),
            messageId = _messages.value.lastOrNull { it.role == MessageRole.ASSISTANT }?.id.orEmpty(),
            acp = p, phoneGeneration = approvalGeneration
        )
    }

    private fun toolTypeOf(p: AgyRemotePermission): ToolType {
        val s = (p.tool + " " + p.title).lowercase()
        return when {
            s.contains("command") || s.contains("shell") || s.contains("terminal") || s.contains("bash") -> ToolType.BASH
            s.contains("edit") || s.contains("write") || s.contains("replace") -> ToolType.EDIT_FILE
            s.contains("read") || s.contains("view") || s.contains("list") || s.contains("grep") || s.contains("find") -> ToolType.VIEW_FILE
            s.contains("web") || s.contains("fetch") || s.contains("url") -> ToolType.READ_URL
            s.contains("mcp") -> ToolType.MCP
            else -> ToolType.UNKNOWN
        }
    }

    suspend fun resolvePermissionOf(
        chatId: String,
        toolCall: ai.antigem.domain.model.ToolCall,
        allow: Boolean,
        scope: String? = null,
        reason: String? = null,
        expected: AgyRemotePermission? = null,
        host: String = attachedHost ?: AuthPreferences.currentBridgeHttpUrl,
        generation: Long = approvalGeneration
    ): Result<Unit> {
        return runCatching {
            require(!allow || scope == null || scope == "PERMISSION_SCOPE_ONCE")
            fun current() = approvalHostMatches(host, generation, AuthPreferences.currentBridgeHttpUrl,
                AuthPreferences.bridgeHostGeneration) && attachedHost == host && attached == chatId &&
                approvalGeneration == generation && pendingApprovals.value.any {
                    it.phoneGeneration == generation && it.toolCall.id == toolCall.id &&
                        samePhoneRequest(chatId, toolCall.id, expected, it.acp)
                }
            check(current()) { "AGY approval expired" }
            val connection = client.pinned(host)
            val pending = connection.session(chatId).getOrThrow().second.singleOrNull {
                it.session_id == chatId && it.key.isNotBlank() && it.key == toolCall.id
            } ?: error("AGY permission is no longer pending.")
            if (expected != null) check(expected == pending && attached == chatId)
            val option = pending.once(allow)
            connection.permission(chatId, pending.key, option, ::current).getOrThrow()
        }
    }

    fun replyOnce(request: PendingToolApproval, allow: Boolean) {
        val expected = request.acp ?: return
        val host = attachedHost ?: return
        val generation = approvalGeneration
        if (request.boxScope != null || attached != expected.session_id || host != AuthPreferences.currentBridgeHttpUrl ||
            generation != AuthPreferences.bridgeHostGeneration || request.phoneGeneration != generation) return
        launchOperation {
            resolvePermissionOf(expected.session_id, request.toolCall, allow, expected = expected,
                host = host, generation = generation).getOrThrow()
        }
    }

    fun approveAndExecuteTerminalTool(
        toolCall: ai.antigem.domain.model.ToolCall,
        messageId: String,
        scope: String? = null
    ) {
        if (scope != null && scope != "PERMISSION_SCOPE_ONCE") return
        pendingApprovals.value.singleOrNull { it.toolCall === toolCall }?.let { replyOnce(it, true) }
    }

    override fun approveTool(toolCall: ToolCall) = approveAndExecuteTerminalTool(toolCall, "")
    override fun rejectTool(toolCall: ToolCall, reason: String?) = rejectTerminalTool(toolCall, "", reason)

    fun rejectTerminalTool(toolCall: ToolCall, messageId: String, reason: String? = null) {
        pendingApprovals.value.singleOrNull { it.toolCall === toolCall }?.let { replyOnce(it, false) }
    }

    fun approveAllPendingTools(list: List<PendingToolApproval>) = list.forEach { approveTool(it.toolCall) }
    fun rejectAllPendingTools(list: List<PendingToolApproval>, reason: String? = null) =
        list.forEach { rejectTool(it.toolCall, reason) }

    fun retryMessage(messageId: String) {
        val rows = messages.value
        val index = rows.indexOfFirst { it.id == messageId }
        if (index < 0) return
        rows.take(index + 1).lastOrNull { it.role == MessageRole.USER }?.let { sendMessage(it.content, it.attachments) }
    }

    private fun unsupported(feature: String) {
        _conversationError.value = "$feature is unavailable through AGY ACP."
    }

    fun prepareEditMessage(messageId: String): String? {
        unsupported("Editing sent messages")
        return null
    }

    fun revertAndEditLastUserMessage(targetMsg: ChatMessage, onRestored: (String) -> Unit) = unsupported("Rewind")
    fun terminateRunningTerminalTool(toolCall: ToolCall, messageId: String) = unsupported("Stopping individual tools")
    fun proceedAfterTermination(toolCall: ToolCall, messageId: String, userInstructions: String?) = unsupported("Tool continuation")
    override fun compact() {
        val row = currentConversation.value ?: return
        if (row.readOnly || row.id.startsWith("draft-") || _isStreaming.value) return
        sendMessage("/${ai.antigem.data.remote.SlashCommandsCache.COMPACT}", emptyList())
    }
    override fun compactNow() = compact()
    private val queue = AgyQueue()
    internal fun hasQueued(host: String, id: String) = queue.state.value.any { it.matches(host, id) }

    internal fun queueGeneration(host: String, id: String) = queue.generation(host, id)

    internal fun queueWorker(host: String, id: String, text: String, files: List<ChatAttachment>,
                             turn: AgyQueuedTurn?, generation: Long): String {
        backendScope.coroutineContext.ensureActive()
        check(host == AuthPreferences.currentBridgeHttpUrl && id.isNotBlank() &&
            !id.startsWith("draft-") && !isSavedHistory(id)) { "AGY queue requires a writable session on the same host" }
        return enqueuePrompt(host, id, text, files, turn, generation)
    }

    private fun enqueuePrompt(host: String, id: String, text: String, files: List<ChatAttachment>,
                              turn: AgyQueuedTurn? = null, generation: Long = queue.generation(host, id)): String {
        val entry = QueuedMessage(UUID.randomUUID().toString(), text, files.size, canSendNow = false)
        val item = AgyQueue.Item(host, id, entry, files.toList(), turn = turn)
        queue.admit(item, generation)
        pollQueued(item)
        return entry.id
    }

    override val queuedMessages = combine(queue.state, currentConversation) { items, chat ->
        items.filter { chat != null && it.matches(AuthPreferences.currentBridgeHttpUrl, chat.id) }.mapIndexed { index, item ->
            item.entry.copy(canSendNow = index == 0 && item.phase == AgyQueue.Phase.HELD,
                canDelete = item.phase != AgyQueue.Phase.SENDING)
        }
    }.stateIn(backendScope, SharingStarted.Eagerly, emptyList())

    internal fun observeTurn(
        connection: RemoteAgyClient, receipt: AgyTurn, turn: AgyQueuedTurn,
        delivery: AgyDelivery, valid: () -> Boolean, notifyWaiting: Boolean = true
    ) = backendScope.launch {
        fun report(message: String) {
            if (showTurnError(receipt.id, attached, valid) && attachedHost == AuthPreferences.currentBridgeHttpUrl &&
                approvalGeneration == AuthPreferences.bridgeHostGeneration) _conversationError.value = message
        }
        try {
            watchTurn(connection, receipt, turn, delivery, valid, notifyWaiting, ::report)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            report(e.message ?: "AGY callback failed")
        }
    }

    private suspend fun watchTurn(
        connection: RemoteAgyClient, receipt: AgyTurn, turn: AgyQueuedTurn,
        delivery: AgyDelivery, valid: () -> Boolean, notifyWaiting: Boolean, report: (String) -> Unit
    ) {
        val notices = ApprovalNotices()
        withTimeoutOrNull(2 * 60 * 60 * 1000L) {
            while (valid()) {
                val completed = readTurnState(valid) { connection.completion(receipt) }
                if (completed != null) {
                    if (valid() && turn.claimDelivery()) delivery.deliver(connection, completed, valid, emptyList())
                    break
                }
                if (notifyWaiting) {
                    val keys = readTurnState(valid) {
                        val (status, permissions) = connection.session(receipt.id).getOrThrow()
                        workerStatus(receipt.id, status, permissions).pending.map { it.key }
                    }
                    val fresh = notices.fresh(keys)
                    if (fresh.isNotEmpty() && valid()) {
                        // A lost acknowledgement for a notice must never consume the final result.
                        try {
                            delivery.deliver(connection, receipt, valid, fresh)
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            report("AGY approval notification failed.")
                        }
                    }
                }
                delay(1000)
            }
            true
        } ?: error("AGY callback timed out")
    }

    private fun pollQueued(item: AgyQueue.Item) = launchOperation {
        var attempt = item
        val generation = queue.generation(item.host, item.chat)
        val turn = item.turn
        fun valid() = generation == queue.generation(item.host, item.chat) &&
            item.host == AuthPreferences.currentBridgeHttpUrl && !isSavedHistory(item.chat) &&
            turn?.valid() != false
        try {
            val connection = client.pinned(item.host)
            while (item in queue.state.value) {
                if (item.phase != AgyQueue.Phase.RETRY) delay(1000)
                if (item !in queue.state.value) return@launchOperation
                check(valid())
                if (!queue.head(item) || sending?.id == item.chat) {
                    check(item.phase != AgyQueue.Phase.RETRY)
                    continue
                }
                val (status, permissions) = readTurnState(::valid) { connection.session(item.chat).getOrThrow() }
                val state = workerStatus(item.chat, status, permissions)
                when (item.decide(state)) {
                    AgyQueue.Decision.WAIT -> continue
                    AgyQueue.Decision.HOLD -> error("AGY queue paused")
                    AgyQueue.Decision.SEND -> Unit
                }
                val ticket = turn?.let {
                    readTurnState(::valid) { connection.ticket(item.chat) }
                        .also { check(it.scope == turn.scope) { "AGY account or session changed" } }
                }
                var accepted: AgyTurn? = null
                var delivery: AgyDelivery? = null
                mutations.withLock {
                    currentCoroutineContext().ensureActive()
                    check(valid())
                    if (!queue.head(item)) return@launchOperation
                    val claim = {
                        check(valid())
                        val claimed = queue.claim(item, AgyQueue.Phase.SENDING)
                        if (claimed != null) attempt = claimed
                        claimed != null
                    }
                    if (turn == null) {
                        connection.prompt(item.chat, item.entry.text, item.files, claim).getOrThrow()
                    } else {
                        delivery = turn.listener.start(item.entry.id)
                        accepted = connection.trackedPrompt(checkNotNull(ticket), item.entry.text, item.files, claim)
                    }
                    queue.remove(attempt)
                    if (item.host == AuthPreferences.currentBridgeHttpUrl) recordBusy(item.chat, true)
                }
                // Never hold mutations across observation. This coroutine belongs to just this
                // accepted attempt, even when another prompt for the same pair drains immediately.
                val receipt = accepted
                if (turn != null && receipt != null) {
                    observeTurn(connection, receipt, turn, checkNotNull(delivery), ::valid, notifyWaiting = false)
                }
                return@launchOperation
            }
        } catch (e: Exception) {
            val active = attempt in queue.state.value
            if (!active && turn != null && attempt.phase == AgyQueue.Phase.SENDING && valid() &&
                e !is CancellationException) _conversationError.value = "AGY queued callback could not be verified or delivered."
            queue.hold(item.host, item.chat, attempt)
            if (e is CancellationException) throw e
            if (active && attached == item.chat && item.host == AuthPreferences.currentBridgeHttpUrl)
                _conversationError.value = "Queue paused. Check the chat before choosing Send now to retry or Delete."
        }
    }

    internal fun holdQueue(id: String, host: String) = queue.stop(host, id)
    private fun visibleQueued(id: String): AgyQueue.Item? {
        val chat = currentConversation.value ?: return null
        return queue.state.value.find { it.entry.id == id && it.matches(AuthPreferences.currentBridgeHttpUrl, chat.id) }
    }
    override fun sendQueuedNow(id: String) {
        val item = visibleQueued(id) ?: return
        if (item.phase != AgyQueue.Phase.HELD || attached != item.chat || attachedHost != item.host ||
            currentConversation.value?.readOnly != false) return
        queue.claim(item, AgyQueue.Phase.RETRY)?.let { pollQueued(it) }
    }
    override fun deleteQueued(id: String) {
        visibleQueued(id)?.takeUnless { it.phase == AgyQueue.Phase.SENDING }?.let(queue::remove)
    }
    override fun setPlanMode(on: Boolean) = setAcpMode(if (on) "plan" else "default")
    override fun setPermissionMode(mode: String) {
        val mapped = when (mode.lowercase()) {
            "plan" -> "plan"
            "acceptedits", "accept-edits", "accept_edits" -> "acceptEdits"
            "bypasspermissions", "bypass", "auto", "allow_all" -> "auto"
            else -> "default"
        }
        setAcpMode(mapped)
    }

    private fun setAcpMode(modeId: String) {
        val row = currentConversation.value ?: return
        if (row.readOnly || row.id.startsWith("draft-") || row.isCloud || unsupportedCloud) return
        val host = AuthPreferences.currentBridgeHttpUrl
        launchOperation {
            client.pinned(host).setMode(row.id, modeId).onFailure { err ->
                _conversationError.value = err.message ?: "Failed to switch AGY mode"
            }
        }
    }
    fun setNewChatCloudProject(projectId: String?) {
        unsupportedCloud = projectId != null
        if (projectId != null) unsupported("Google Remote Agents")
    }

    fun submitUserChoices(
        toolCall: ai.antigem.domain.model.ToolCall,
        messageId: String,
        responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>,
        summaryDisplay: String
    ) {
        unsupported("Structured questions")
    }

    suspend fun answerChoicesOf(
        chatId: String,
        toolCall: ai.antigem.domain.model.ToolCall,
        messageId: String,
        responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>,
        summaryDisplay: String
    ): Result<Unit> {
        return Result.failure(UnsupportedOperationException("AGY ACP does not expose structured answers."))
    }

    fun skipUserChoices(
        toolCall: ai.antigem.domain.model.ToolCall,
        messageId: String,
        responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto> = emptyList()
    ) {
        unsupported("Structured questions")
    }

    override fun submitChoices(toolCall: ToolCall, responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>) =
        unsupported("Structured questions")

    fun cancelUserChoices(toolCall: ToolCall, messageId: String) = unsupported("Structured questions")
    fun planModelNumber(): Int = 0
    suspend fun prepareVoiceCall(): Pair<String, Int> = error("AGY ACP does not support voice calls.")
    private var authJob: Job? = null
    @Volatile private var loginTarget: Pair<String, String>? = null

    suspend fun submitLoginCode(code: String): Boolean {
        val (host, id) = loginTarget ?: return false
        if (host != AuthPreferences.currentBridgeHttpUrl || _pendingLoginUrl.value == null) return false
        return try {
            client.pinned(host).submitLoginCode(id, code.trim())
            if (loginTarget == (host to id)) clearPendingLoginUrl()
            true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
    }

    fun cancelAgyLogin() {
        clearPendingLoginUrl()
        authJob?.cancel()
    }

    fun loginToAgyHub(force: Boolean = false) = authenticate("login")
    fun logoutFromAgyHub() = authenticate("logout")

    private fun authenticate(kind: String) {
        if (!_isAuthBusy.compareAndSet(false, true)) return
        val host = AuthPreferences.currentBridgeHttpUrl
        val operation = backendScope.launch {
            var id: String? = null
            var finished = false
            try {
                val start = client.cliAction(kind)["job"] as? kotlinx.serialization.json.JsonObject
                val key = requireNotNull(start.str("id")?.takeIf { it.isNotBlank() })
                id = key
                var offered = false
                withTimeout(620_000L) {
                    while (true) {
                        delay(1000)
                        check(host == AuthPreferences.currentBridgeHttpUrl)
                        val job = client.cli(key)["job"] as? kotlinx.serialization.json.JsonObject
                        check(host == AuthPreferences.currentBridgeHttpUrl && job.str("id") == key && job.str("kind") == kind)
                        if (job.str("running") != "true") {
                            finished = true
                            check(job.str("exitCode") == "0")
                            break
                        }
                        // Only the initiating login may hand a link to the browser.
                        if (kind == "login" && !offered) {
                            googleLoginUrl(job.str("loginUrl"))?.let {
                                loginTarget = host to key
                                _pendingLoginUrl.value = it
                                offered = true
                            }
                        }
                    }
                }
                clearAccount()
                val signed = readAccount()
                check(_agyAuthInfo.value.status != AgyHubClient.AgyAuthStatus.OFFLINE && signed == (kind == "login"))
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                _authFeedbackMessage.tryEmit("AGY $kind failed. Check the CLI status and try again.")
            } finally {
                loginTarget = null
                clearPendingLoginUrl()
                if (!finished && kind == "login" && id != null && host == AuthPreferences.currentBridgeHttpUrl) {
                    withContext(NonCancellable) { runCatching { client.cliAction("login/cancel?id=$id") } }
                }
            }
        }
        if (kind == "login") authJob = operation
        operation.invokeOnCompletion {
            _isAuthBusy.value = false
            retryConnections()
        }
    }

    // DTO conversion for existing Jarvis callers only. Chat prompts use ACP blocks.
    fun mediaFor(attachments: List<ChatAttachment>): List<ai.antigem.data.remote.AgyHubClient.AgyMediaItem> =
        attachments.mapNotNull { att ->
            val mime = att.mimeType?.takeIf { it.isNotBlank() } ?: "image/jpeg"
            val b64 = att.base64?.takeIf { it.isNotBlank() }
                ?: fileBase64(att.path)
                ?: att.localUri?.takeIf { it.startsWith("file://") }?.let { fileBase64(it.removePrefix("file://")) }
            if (b64.isNullOrBlank()) null
            else ai.antigem.data.remote.AgyHubClient.AgyMediaItem(
                mimeType = mime,
                base64 = b64,
                description = att.name.ifBlank { "Image" },
                thumbnail = b64
            )
        }

    /** A local file's base64, or null when it is missing or cannot be read. */
    private fun fileBase64(path: String?): String? =
        path?.takeIf { it.isNotBlank() }
            ?.let { p -> runCatching { java.io.File(p).takeIf { it.isFile }?.readBytes() }.getOrNull() }
            ?.let { android.util.Base64.encodeToString(it, android.util.Base64.NO_WRAP) }
}
