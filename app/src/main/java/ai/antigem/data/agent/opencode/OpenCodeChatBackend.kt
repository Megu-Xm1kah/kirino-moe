package ai.antigem.data.agent.opencode

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import android.app.Application
import android.util.Log
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.CloudBoxScope
import ai.antigem.data.agent.CloudBoxScopeTracker
import ai.antigem.data.agent.CloudSnapshotCache
import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.dbl
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.data.preferences.ContextFeed
import ai.antigem.data.preferences.ContextScope
import ai.antigem.data.preferences.contextRevision
import ai.antigem.data.preferences.contextTarget
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.ToolCall
import ai.antigem.data.agent.claude.isBridgeUnreachable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.security.SecureRandom
import ai.antigem.i18n.L

/** Whether OpenCode can be used, as the chat screen and the settings show it. */
enum class OpenCodeState(private val labelText: () -> String) {
    CHECKING({ L.agent.openCodeChatBackend.checking }),
    READY({ L.agent.openCodeChatBackend.ready }),
    NOT_INSTALLED({ L.agent.openCodeChatBackend.notInstalled }),
    DISABLED({ L.agent.openCodeChatBackend.turnedOffOnTheServer }),
    OUTDATED({ L.agent.openCodeChatBackend.serverUpdateNeeded }),
    OFFLINE({ L.agent.openCodeChatBackend.serverOffline }),
    ERROR({ L.agent.openCodeChatBackend.error });
    val label: String get() = labelText()

    /** Sending a message cannot work in this state. */
    val isBlocking get() = this == NOT_INSTALLED || this == DISABLED || this == OUTDATED || this == OFFLINE
}

/** One agent of OpenCode (build, plan, or the user's own). */
data class OpenCodeAgent(
    val id: String,
    val name: String,
    val description: String,
    val denyRules: List<JsonObject> = emptyList(),
)

/** A provider OpenCode knows (built-in integration or a custom one). */
data class OpenCodeProviderInfo(val id: String, val name: String)

/**
 * OpenCode chat backend. The bridge runs one `opencode serve` for every OpenCode chat; this class reads sessions and
 * their messages from its API, follows its live event stream (one connection for all chats), and sends prompts,
 * stops, approvals and answers. [OpenCodeTranscript] turns the open chat into the shared chat UI's messages.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OpenCodeChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: OpenCodePreferences,
    val client: OpenCodeBridgeClient = OpenCodeBridgeClient(),
    /** Model and agent picked in this backend become the defaults for new chats (false for Jarvis' own chat). */
    private val rememberChoices: Boolean = true,
    /** Extra permission rules for every chat of this backend (Jarvis' chat: no question forms nobody sees). */
    private val extraRules: List<JsonObject> = emptyList(),
    /** Big tool outputs of a loaded history come as previews, read whole when their card is opened (the chat screen's chats only). */
    private val toolPreviews: Boolean = false,
    /** Remote (Box) backend only: told a session id once its session exists on the Box, so the chat stays pinned to the Box. */
    private val onRemoteChatCreated: ((String) -> Unit)? = null,
    /** Remote (Box) backend only: told a session id once its deletion on the Box succeeded (drops the Box pin). */
    private val onRemoteChatDeleted: ((String) -> Unit)? = null
) : AgentChatBackend {

    override val kind = AgentKind.OPENCODE

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()
    // OpenCode keeps its own message state like Claude: the other agents never touch it
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _conversationError = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()
    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()
    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()

    private val _contextUsage = MutableStateFlow<Pair<String, OpenCodeContextUsage>?>(null)
    /** How full the open chat's context window is and what fills it (null until OpenCode answers). */
    internal val contextFeed = ContextFeed<OpenCodeContextUsage>()
    private val contextOwners = MutableStateFlow<Pair<String, Map<String, String>>?>(null)
    internal val contextAccounts = contextOwners.asStateFlow()

    internal fun contextScope(
        id: String, model: String = selectedModelId.value, owners: Pair<String, Map<String, String>>? = contextOwners.value,
        rows: List<ChatMessage> = messages.value,
    ): ContextScope {
        val target = contextTarget(if (client.remote) hostKey() else null)
        val owner = owners?.takeIf { it.first == target }?.second?.get(providerOf(model)).orEmpty()
        return ContextScope(AgentKind.OPENCODE, owner, target, id, model, contextRevision(id, rows))
    }

    private fun resetContext(id: String) {
        contextJob?.cancel()
        _contextUsage.value = null
        contextFeed.invalidate(contextScope(id))
    }
    val contextUsage: StateFlow<OpenCodeContextUsage?> = combine(_contextUsage, currentConversation) { reading, chat ->
        reading?.takeIf { it.first == chat?.id }?.second
    }.stateIn(backendScope, SharingStarted.Eagerly, null)
    private var contextJob: Job? = null
    private val _isCompacting = MutableStateFlow(false)
    /** The chat on screen is compacting (OpenCode is summarizing its history). */
    val isCompacting: StateFlow<Boolean> = _isCompacting.asStateFlow()

    /** A turn of the chat on screen is running (also while it waits for an approval). */
    override val isCurrentChatActivelyRunning: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _state = MutableStateFlow(OpenCodeState.CHECKING)
    val state: StateFlow<OpenCodeState> = _state.asStateFlow()

    /** Set by Teams for a member's chat: the bridge's hidden `crew-…` agent the session is created with. */
    @Volatile
    var teamAgent: String? = null
    private val _status = MutableStateFlow<OpenCodeStatus?>(null)
    /** The bridge's last status answer (version, binary, error). */
    val status: StateFlow<OpenCodeStatus?> = _status.asStateFlow()

    private val _allModels = MutableStateFlow<List<AiModel>>(emptyList())
    /** Every model OpenCode offers, including the ones turned off in Settings → OpenCode → Providers. */
    val allModels: StateFlow<List<AiModel>> = _allModels.asStateFlow()
    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    /** The models in the picker: [allModels] minus the turned-off models and providers. */
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    /** OpenCode's default model ("provider/model"), from the last model refresh. */
    private var defaultModelId: String? = null
    val hiddenModels: StateFlow<Set<String>> = prefs.hiddenModels
    val hiddenProviders: StateFlow<Set<String>> = prefs.hiddenProviders
    private val _modelsError = MutableStateFlow<String?>(null)
    val modelsError: StateFlow<String?> = _modelsError.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()
    private val _selectedModelId = MutableStateFlow(prefs.model.value)
    /** "provider/model" of the chat on screen (blank until OpenCode's default is known). */
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    private val _providers = MutableStateFlow<List<OpenCodeProviderInfo>>(emptyList())
    val providers: StateFlow<List<OpenCodeProviderInfo>> = _providers.asStateFlow()

    private val _providerQuotas = MutableStateFlow<Map<String, OpenCodeProviderQuotaSnapshot>>(emptyMap())
    val providerQuotas: StateFlow<Map<String, OpenCodeProviderQuotaSnapshot>> = _providerQuotas.asStateFlow()

    private val _modelVariants = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    /** Each model's thinking levels ("provider/model" → OpenCode's variant ids: "low", "high", "none"…), from the model list. */
    val modelVariants: StateFlow<Map<String, List<String>>> = _modelVariants.asStateFlow()
    private val _variant = MutableStateFlow<String?>(null)
    /** Thinking level of the chat on screen (a variant of its model); null = the model's default. */
    val variant: StateFlow<String?> = _variant.asStateFlow()

    private val _agents = MutableStateFlow<List<OpenCodeAgent>>(emptyList())
    val agents: StateFlow<List<OpenCodeAgent>> = _agents.asStateFlow()
    private val _agent = MutableStateFlow(prefs.agent.value)
    /** Agent of the chat on screen (build / plan / …). */
    val agent: StateFlow<String> = _agent.asStateFlow()
    override val permissionMode: StateFlow<String> = prefs.permissionMode

    private val _pendingPermissions = MutableStateFlow<List<OpenCodeTranscript.Permission>>(emptyList())
    val pendingPermissions: StateFlow<List<OpenCodeTranscript.Permission>> = _pendingPermissions.asStateFlow()

    /**
     * The chat on screen as one state: a pending permission wins, then the running turn
     * ([isCurrentChatActivelyRunning]). Question forms are shown in the chat and not in [pendingPermissions], so a
     * question reads as STREAMING while the turn runs.
     */
    override val activity: StateFlow<ChatActivity> =
        combine(_isStreaming, _pendingPermissions) { streaming, pending ->
            ChatActivity.of(streaming, approval = pending.isNotEmpty())
        }.stateIn(backendScope, SharingStarted.Eagerly, ChatActivity.IDLE)

    private val _notice = MutableStateFlow<String?>(null)
    /** Retry / compaction notice of the chat on screen. */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _cliJob = MutableStateFlow<OpenCodeCliJob?>(null)
    /** The last install / update of OpenCode started from the app. */
    val cliJob: StateFlow<OpenCodeCliJob?> = _cliJob.asStateFlow()

    private val _connectedProviders = MutableStateFlow<List<String>>(emptyList())
    /** Names of the built-in providers that have a saved key (OpenCode's own free models need none). */
    val connectedProviders: StateFlow<List<String>> = _connectedProviders.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toasts: SharedFlow<String> = _toasts

    /** Called after each finished turn. */
    var onTurnFinished: () -> Unit = {}

    // ---- below: only touched on [worker]
    private val worker = Dispatchers.Default.limitedParallelism(1)
    /**
     * One transcript per chat, so a chat keeps streaming while the user reads another: the event stream is one
     * connection for every session, and each session's events go to its own transcript. The screen flows are the
     * attached chat's only. Touched on [worker].
     */
    private val transcripts = java.util.concurrent.ConcurrentHashMap<String, OpenCodeTranscript>()
    private val transcript get() = transcriptOf(attachedId ?: "")
    private fun transcriptOf(id: String) = transcripts.computeIfAbsent(id) { OpenCodeTranscript(it) }
    /** How many chats keep their live transcript after they are left (the least recent ones go first). */
    private val maxTranscripts = 8
    private var attachedId: String? = null
    /** The box and attachment generation the open Box chat belongs to: a late answer from another box is dropped. */
    private val boxScope = CloudBoxScopeTracker {
        CloudCooldownTracker.canonicalKeyFor(DshPreferences.remoteSnapshot().first)
    }
    @Volatile private var attachedScope: CloudBoxScope? = null
    /** Chats whose last full load stopped at its page limit: their older messages are not in the chat (the prompt list says so). */
    private val olderNotLoaded: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether the chat [id] has older messages than the ones loaded (read by the prompt list when it opens). */
    override fun hasOlderHistory(id: String): Boolean = id in olderNotLoaded

    /** About how many chars of a chat's newest messages are loaded (absent: [PAGE_CHARS]); [loadOlder] raises it. */
    private val charsWanted = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /** About how many chars the last full load of a chat brought: [loadOlder] wants more than that (as Codex). */
    private val charsLoaded = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var loadingOlder = false

    override fun trimToNewest() {
        val id = store.currentConversation.value?.id ?: return
        if (loadingOlder || transcript.isTurnActive || _messages.value.size <= TRIM_MESSAGES) return
        loadingOlder = true
        backendScope.launch(worker) {
            try {
                if (attachedId != id || transcript.isTurnActive) return@launch
                charsWanted.remove(id)
                charsLoaded.remove(id)
                reload(id)
            } finally {
                loadingOlder = false
            }
        }
    }

    /** Cards whose full message is being read (each once at a time). */
    private val detailsLoading: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun requestToolDetail(toolCall: ToolCall) {
        if (!toolPreviews || !toolCall.detailPending) return
        val id = store.currentConversation.value?.id ?: return
        if (!detailsLoading.add(toolCall.id)) return
        backendScope.launch(worker) {
            try {
                if (attachedId != id) return@launch
                val msgId = transcript.messageOfTool(toolCall.id) ?: return@launch
                // OpenCode's own read of one message: whole (no preview)
                val full = client.get("/session/$id/message/$msgId").getOrNull().obj().o("data") ?: return@launch
                if (attachedId == id && transcript.applyFullMessage(full)) emitNow()
            } finally {
                detailsLoading.remove(toolCall.id)
            }
        }
    }

    override fun loadOlder() {
        val id = store.currentConversation.value?.id ?: return
        if (id !in olderNotLoaded || loadingOlder) return
        loadingOlder = true
        backendScope.launch(worker) {
            try {
                if (attachedId != id) return@launch
                charsWanted[id] = maxOf((charsWanted[id] ?: PAGE_CHARS) + PAGE_CHARS, (charsLoaded[id] ?: 0) + PAGE_CHARS)
                reload(id)
            } finally {
                loadingOlder = false
            }
        }
    }
    /** Sessions that exist on the server (a new chat exists only in the app until its first message). */
    private val created = HashSet<String>()
    private val running = HashSet<String>()
    private val localConversations = LinkedHashMap<String, Conversation>()
    private var loopJob: Job? = null
    private var eventsJob: Job? = null
    private var emitJob: Job? = null
    private var refreshJob: Job? = null
    private var connected = false
    // when the open chat's turn last started (System.nanoTime), and when its last event came (System.currentTimeMillis)
    // per chat id: the turn's clock and its watchdog, so a background chat is retried too
    private val turnStartedAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val lastActivityAt = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val watchdogJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    // retries counted for chats that are not open (the open one counts in its transcript)
    private val retriesBySession = HashMap<String, Int>()

    // ------------------------------------------------------------------ context window

    /**
     * Reads how full the open chat's context window is, with OpenCode's own bucket breakdown, for the model the chat
     * runs on now (a model switch changes the window). An OpenCode without the route, or a chat it has not stored yet,
     * leaves it unknown and the chip stays hidden.
     */
    fun refreshContextUsage() {
        val id = attachedId ?: return
        if (id !in createdSnapshot()) return
        contextJob?.cancel()
        val requested = contextScope(id)
        val attachment = attachedScope
        contextJob = backendScope.launch(worker) {
            val data = client.get("/experimental/session/$id/context/usage?topItems=1")
                .getOrNull()?.obj()?.o("data") ?: return@launch
            if (attachedId != id || requested != contextScope(id) ||
                (client.remote && !boxScope.isCurrent(attachment)) ||
                !isActive
            ) return@launch
            val window = data.o("window")
            val limit = window.long("limit") ?: 0L
            val used = data.long("estimatedTotal")
            if (limit <= 0 || used == null || used < 0) {
                _contextUsage.value = null
                contextFeed.detach()
                return@launch
            }
            val reading = OpenCodeContextUsage(
                used = used,
                limit = limit,
                compactionTrigger = window.long("compactionTrigger") ?: 0L,
                buckets = data.a("buckets").orEmpty()
                    .mapNotNull { it.obj() }
                    .map { b ->
                        OpenCodeContextUsage.Bucket(
                            id = b.str("id").orEmpty(),
                            tokens = b.long("tokens") ?: 0L,
                            count = (b.long("count") ?: 0L).toInt()
                        )
                    }
                    .filter { it.tokens > 0 && it.id.isNotBlank() }
                    .sortedByDescending { it.tokens }
            )
            _contextUsage.value = id to reading
            contextFeed.publish(requested, reading)
        }
    }

    internal fun canCompactNow(id: String): Boolean {
        val chat = currentConversation.value
        val reading = _contextUsage.value ?: return false
        return id.isNotBlank() && chat?.id == id && chat.agent == AgentKind.OPENCODE &&
            attachedId == id && reading.first == id && reading.second.limit > 0 &&
            reading.second.used >= 0 && !_isCompacting.value && id in createdSnapshot()
    }

    /**
     * Compacts the chat on screen now (the context dialog's Compact Now): OpenCode summarizes the history and the
     * window frees up. It does not stop a running reply, so it is refused while a turn is active.
     */
    override fun compactNow() {
        val conv = currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE } ?: return
        if (!canCompactNow(conv.id)) return
        backendScope.launch(worker) {
            if (!canCompactNow(conv.id)) return@launch
            if (transcripts[conv.id]?.isTurnActive == true) {
                _toasts.tryEmit(L.agent.openCodeChatBackend.waitForTheReplyToFinish)
                return@launch
            }
            client.post("/session/${conv.id}/compact")
                .onFailure { _toasts.tryEmit(L.agent.openCodeChatBackend.couldNotCompactTheChat) }
        }
    }

    // ------------------------------------------------------------------ "/" menu: OpenCode's commands and skills

    private val _slashCommands = MutableStateFlow<List<ai.antigem.data.remote.SlashCommandItem>>(emptyList())
    /** OpenCode's commands (/init, /review…) and skills for the "/" menu, of the open chat's folder. */
    val slashCommands: StateFlow<List<ai.antigem.data.remote.SlashCommandItem>> = _slashCommands.asStateFlow()
    @Volatile private var commandNames: Set<String> = emptySet()
    @Volatile private var skillIds: Set<String> = emptySet()
    private var slashJob: Job? = null

    /**
     * Reads OpenCode's commands and skills for the open chat's folder (else the active project). OpenCode builds its skill
     * list a few seconds after it starts, so an empty answer is asked again.
     */
    fun refreshSlashCommands() {
        slashJob?.cancel()
        slashJob = backendScope.launch {
            delay(300) // a burst of skill.updated / command.updated events makes one read
            val dir = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.let { workspacePath(it) }
                ?: defaultWorkspaceUri().removePrefix("file://").takeIf { it.startsWith("/") }
            val q = dir?.let { "?directory=" + java.net.URLEncoder.encode(it, "UTF-8") }.orEmpty()
            for (attempt in 0 until 4) {
                val commands = client.get("/command$q").getOrNull()?.obj()?.a("data").orEmpty().mapNotNull { it.obj() }
                val skills = client.get("/skill$q").getOrNull()?.obj()?.a("data").orEmpty().mapNotNull { it.obj() }
                if (skills.isEmpty() && attempt < 3) {
                    delay(3_000)
                    continue
                }
                val cmdItems = commands.mapNotNull { c ->
                    val n = c.str("name") ?: return@mapNotNull null
                    ai.antigem.data.remote.SlashCommandItem(n, "/$n", c.str("description").orEmpty(), type = "command")
                }
                val skillItems = skills.mapNotNull { sk ->
                    val id = sk.str("id") ?: return@mapNotNull null
                    if (cmdItems.any { it.name == id }) return@mapNotNull null
                    ai.antigem.data.remote.SlashCommandItem(
                        id, "/$id",
                        (sk.str("description").orEmpty()).lines().firstOrNull { it.isNotBlank() }.orEmpty(),
                        type = "skill", argumentHint = L.agent.openCodeChatBackend.whatToDo
                    )
                }
                commandNames = cmdItems.map { it.name }.toSet()
                skillIds = skillItems.map { it.name }.toSet()
                // the app's own /context: the context-window dialog (OpenCode has no command for it)
                val appItems = buildList {
                    if (cmdItems.none { it.name.equals("context", ignoreCase = true) }) add(
                        ai.antigem.data.remote.SlashCommandItem(
                            "context", "/context",
                            L.remote.slashCommandsCache.contextWindowUsageWhatFills,
                            type = "app"
                        )
                    )
                    // /compact is one of OpenCode's TUI commands, not a session command: the app runs it itself
                    if (cmdItems.none { it.name.equals("compact", ignoreCase = true) }) add(
                        ai.antigem.data.remote.SlashCommandItem(
                            "compact", "/compact",
                            L.agent.openCodeChatBackend.compactTheChatToFreeContextSpace,
                            type = "command"
                        )
                    )
                }
                val sideQuestion = ai.antigem.data.remote.SlashCommandItem(
                    "btw", "/btw", "Ask a question without adding it to the chat", type = "app"
                )
                _slashCommands.value = cmdItems.filterNot { it.name == "btw" } +
                    skillItems.filterNot { it.name == "btw" }.sortedBy { it.name.lowercase() } + appItems + sideQuestion
                break
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    @Volatile private var lastAutoModelRefreshAt = 0L

    /**
     * Right after start the bridge answers /status before OpenCode has its model list ready; load
     * models/agents/commands once it is READY and the model list is still empty. A successful
     * refresh records the time so the status loop and SSE reconnect do not fire the same reads
     * repeatedly while OpenCode is still starting.
     */
    private fun refreshModelsIfMissing() {
        if (_state.value != OpenCodeState.READY) return
        val missingModels = _allModels.value.isEmpty() && !_isRefreshingModels.value
        val missingAgents = _agents.value.isEmpty()
        if (!missingModels && !missingAgents) return
        val now = System.currentTimeMillis()
        if (lastAutoModelRefreshAt != 0L && now - lastAutoModelRefreshAt < AUTO_MODEL_REFRESH_COOLDOWN_MS) return
        synchronized(this) {
            if (_state.value != OpenCodeState.READY) return
            val againModels = _allModels.value.isEmpty() && !_isRefreshingModels.value
            val againAgents = _agents.value.isEmpty()
            if (!againModels && !againAgents) return
            val again = System.currentTimeMillis()
            if (lastAutoModelRefreshAt != 0L && again - lastAutoModelRefreshAt < AUTO_MODEL_REFRESH_COOLDOWN_MS) return
            lastAutoModelRefreshAt = again
        }
        if (missingModels) {
            refreshModels()
            refreshSlashCommands()
        }
        if (missingModels || missingAgents) refreshAgents()
    }

    /** OpenCode is enabled: check the server, load models and chats, follow the event stream. */
    override fun start() {
        if (loopJob?.isActive == true) return
        loopJob = backendScope.launch {
            refreshStatus()
            while (isActive) {
                refreshSessions()
                refreshModelsIfMissing()
                val ready = _state.value == OpenCodeState.READY
                delay(
                    when {
                        ready && _allModels.value.isEmpty() -> AUTO_MODEL_REFRESH_COOLDOWN_MS
                        ready -> 60_000L
                        else -> 15_000L
                    }
                )
                if (_state.value != OpenCodeState.READY) refreshStatus()
            }
        }
        eventsJob = backendScope.launch(worker) {
            client.events(
                onConnected = {
                    backendScope.launch(worker) {
                        connected = true
                        if (_state.value != OpenCodeState.READY) refreshStatus()
                        refreshModelsIfMissing()
                        resync()
                    }
                },
                onDisconnected = { e ->
                    connected = false
                    if (e is OpenCodeUnavailableException) {
                        _state.value = if (e.disabled) OpenCodeState.DISABLED else OpenCodeState.OUTDATED
                    } else if (_state.value == OpenCodeState.READY) {
                        // the stream dropped (bridge stopped?): READY is never re-checked otherwise, so the dot stayed green
                        backendScope.launch(worker) { if (_state.value == OpenCodeState.READY) refreshStatus() }
                    }
                }
            ).collect { handleEvent(it) }
        }
    }

    /** OpenCode was turned off: stop everything and forget its chats. */
    override fun stop() {
        loopJob?.cancel(); loopJob = null
        eventsJob?.cancel(); eventsJob = null
        detach()
        _conversations.value = emptyList()
        backendScope.launch(worker) { localConversations.clear() }
    }

    /** Leaves the chat on screen (another agent's chat opens). */
    override fun detach() {
        contextJob?.cancel()
        contextFeed.detach()
        _isStreaming.value = false
        _isLoadingConversation.value = false
        _pendingPermissions.value = emptyList()
        _notice.value = null
        backendScope.launch(worker) {
            // the transcript is kept: the chat goes on streaming (and its live view is there when it is opened again)
            attachedId = null
            attachedScope = null
            boxScope.detach()
            _messages.value = emptyList()
        }
    }

    /** The snapshot cache key of a Box (remote) chat; null on this phone's own chats. */
    private fun snapshotKey(boxKey: String, id: String): String? =
        if (!client.remote) null else CloudSnapshotCache.key(boxKey, "opencode", id)

    /** The box this backend's remote client talks to now. */
    private fun hostKey(): String = CloudCooldownTracker.canonicalKeyFor(DshPreferences.remoteSnapshot().first)

    override fun retryConnections() {
        // a redial (or a box switch) opens a new generation: answers of the old requests are dropped
        backendScope.launch(worker) { if (client.remote) attachedId?.let { attachedScope = boxScope.attach() } }
        backendScope.launch {
            refreshStatus(showProgress = true)
            refreshModels()
            refreshSessions()
        }
    }

    override fun checkpointKey(message: ChatMessage): String? =
        message.id.takeIf { message.role == ai.antigem.domain.model.MessageRole.USER && it.isNotBlank() }

    override fun onAppForegrounded() {
        backendScope.launch {
            if (_state.value != OpenCodeState.READY) refreshStatus()
            refreshSessions()
            backendScope.launch(worker) { attachedId?.takeIf { it in created }?.let { reload(it, latestOnly = true) } }
        }
    }

    /**
     * Asks the bridge whether OpenCode is there. Right after the app starts the local server is still coming up: an
     * unreachable bridge then keeps "Checking…" and is asked again every 2 s (like Claude Code and Antigravity's
     * start-up grace) instead of showing OpenCode as unavailable. [showProgress]: a re-check the user asked for shows
     * "Checking…" meanwhile (the periodic one does not, so the state does not flicker).
     */
    suspend fun refreshStatus(showProgress: Boolean = false, allowStartup: Boolean = true) {
        if (showProgress && _state.value != OpenCodeState.READY) _state.value = OpenCodeState.CHECKING
        var result = client.status()
        while (result.exceptionOrNull()?.isBridgeUnreachable() == true &&
            ai.antigem.data.agent.claude.BridgeStartup.isStartingUp()
        ) {
            if (_state.value != OpenCodeState.READY) _state.value = OpenCodeState.CHECKING
            delay(2_000)
            result = client.status()
        }
        if (result.isSuccess) ai.antigem.data.agent.claude.BridgeStartup.markReached()
        result
            .onSuccess { st ->
                val wasReady = _state.value == OpenCodeState.READY
                _status.value = st
                _state.value = if (st.installed) OpenCodeState.READY else OpenCodeState.NOT_INSTALLED
                // it just came back: load what the picker, the "/" menu and the effort/context chips read, as opening
                // the model picker would (nothing does it on a plain offline -> ready transition otherwise)
                if (!wasReady && _state.value == OpenCodeState.READY && !st.stopped_by_user && (allowStartup || st.running)) {
                    refreshModels()
                    refreshAgents()
                    refreshSlashCommands()
                }
            }
            .onFailure { e ->
                _state.value = when {
                    e is OpenCodeUnavailableException && e.disabled -> OpenCodeState.DISABLED
                    e is OpenCodeUnavailableException && e.outdated -> OpenCodeState.OUTDATED
                    e is java.io.IOException -> OpenCodeState.OFFLINE
                    else -> OpenCodeState.ERROR
                }
                _status.value = OpenCodeStatus(error = e.message)
            }
    }

    /** Installs ([action] "install") or updates ("update") OpenCode on the server and follows the job's log. */
    fun startCliJob(action: String, onFinished: ((Boolean) -> Unit)? = null): Job {
        val reported = java.util.concurrent.atomic.AtomicBoolean(false)
        fun finish(ok: Boolean) {
            if (reported.compareAndSet(false, true)) onFinished?.invoke(ok)
        }
        val job = backendScope.launch {
            var completed = false
            var ok = false
            try {
                client.startCliJob(action)
                    .onSuccess { job ->
                        _cliJob.value = job
                        while (isActive) {
                            delay(1_500)
                            val j = client.cliJob().getOrNull() ?: continue
                            _cliJob.value = j
                            if (!j.running) {
                                ok = j.exit_code == 0
                                _toasts.tryEmit(if (ok) "OpenCode ${if (action == "install") "installed" else "is up to date"}" else "OpenCode $action failed")
                                refreshStatus()
                                if (ok) {
                                    // `opencode` works in an open terminal right away, not only after the next restart
                                    ai.antigem.data.local.LocalEnvironmentManager.ensureOpenCodeWrapper(application)
                                    refreshModels()
                                    refreshAgents()
                                    refreshSessions()
                                }
                                completed = true
                                break
                            }
                        }
                    }
                    .onFailure { _toasts.tryEmit("Could not start the $action: ${it.message}") }
            } finally {
                if (completed) {
                    finish(ok)
                } else {
                    // cancelled or the bridge went away: report it, and keep only a genuinely running job
                    finish(false)
                    withContext(NonCancellable) { _cliJob.value = client.cliJob().getOrNull()?.takeIf { it.running } }
                }
            }
        }
        // a job cancelled before its body starts never reaches the finally
        job.invokeOnCompletion { finish(false) }
        return job
    }

    /** Picks up a job that is still running (the settings page was reopened). */
    fun refreshCliJob() {
        // a successful answer without a job clears the cached one; a failed request leaves it
        backendScope.launch { client.cliJob().onSuccess { _cliJob.value = it } }
    }

    fun reloadServer(onResult: (reloaded: Boolean, message: String?, error: String?) -> Unit) {
        backendScope.launch {
            client.reload().fold(
                {
                    if (it.reloaded) {
                        refreshModels()
                        refreshAgents()
                        refreshSlashCommands()
                    }
                    onResult(it.reloaded, it.message, null)
                },
                { onResult(false, null, it.message ?: it.toString()) }
            )
        }
    }

    fun restartServer(onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            val r = client.restart()
            refreshStatus()
            refreshModels()
            refreshAgents()
            refreshSlashCommands()
            onDone(r.exceptionOrNull()?.message)
        }
    }

    /** Stops OpenCode; it stays stopped (also across restarts) until the user starts it. */
    fun stopServer(onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            val r = client.stop()
            refreshStatus()
            onDone(r.exceptionOrNull()?.message)
        }
    }

    // ------------------------------------------------------------------ models, agents, sessions

    fun refreshProviderQuotas(force: Boolean = false) {
        backendScope.launch {
            val snaps = OpenCodeProviderQuota.fetchAllProviderQuotas(java.io.File(application.filesDir, "home"), refresh = force)
            _providerQuotas.value = snaps
        }
    }

    fun refreshModels() {
        _modelsError.value = null
        lastAutoModelRefreshAt = System.currentTimeMillis()
        refreshProviderQuotas(force = false)
        backendScope.launch {
            _isRefreshingModels.value = true
            try {
                val ownerTarget = contextTarget(if (client.remote) hostKey() else null)
                val integrations = client.get("/integration").getOrNull().obj().a("data")
                // The integration list cannot disambiguate multiple active credentials.
                contextOwners.value = if (ownerTarget != contextTarget(if (client.remote) hostKey() else null))
                    null else ownerTarget to integrations.orEmpty().mapNotNull { element ->
                        val integration = element.obj() ?: return@mapNotNull null
                        val provider = integration.str("id") ?: return@mapNotNull null
                        val connection = integration.a("connections")?.singleOrNull()?.obj()?.str("id")
                            ?: return@mapNotNull null
                        provider to connection
                    }.toMap()
                integrations?.let { list ->
                    _connectedProviders.value = list.mapNotNull { it.obj() }
                        .filter { it.a("connections").orEmpty().isNotEmpty() }
                        .map { it.str("name") ?: it.str("id").orEmpty() }
                }
                val providerNames = client.get("/provider").getOrNull().obj().a("data").orEmpty()
                    .mapNotNull { p -> p.obj()?.let { OpenCodeProviderInfo(it.str("id") ?: return@mapNotNull null, it.str("name") ?: it.str("id")!!) } }
                _providers.value = providerNames
                val names = providerNames.associate { it.id to it.name }
                val default = client.get("/model/default").getOrNull().obj().o("data")
                val defaultId = default?.let { "${it.str("providerID")}/${it.str("id")}" }
                client.get("/model")
                    .onSuccess { res ->
                        val list = res.obj().a("data").orEmpty().mapNotNull { it.obj() }
                            .filter { (it.str("type") ?: "chat") == "chat" && it.bool("enabled") != false && it.str("status") != "deprecated" }
                            .map { m ->
                                val provider = m.str("providerID").orEmpty()
                                val id = "$provider/${m.str("id")}"
                                val free = m.a("cost").orEmpty().firstOrNull().obj()?.let { c -> (c.dbl("input") ?: 1.0) == 0.0 && (c.dbl("output") ?: 1.0) == 0.0 } == true
                                AiModel(
                                    id = id,
                                    displayName = m.str("name") ?: m.str("id").orEmpty(),
                                    description = buildString {
                                        append(names[provider] ?: provider)
                                        m.o("limit").long("context")?.takeIf { it > 0 }?.let { append(L.agent.openCodeChatBackend.valueKContext(it / 1000)) }
                                        if (free) append(L.agent.openCodeChatBackend.free)
                                    },
                                    isDefault = id == defaultId,
                                    key = id,
                                    baseName = names[provider] ?: provider,
                                    supportsThinking = m.o("capabilities").bool("reasoning") == true || m.o("compatibility").str("reasoningField") != null,
                                    // OpenCode does not pass images to a model whose input lacks "image" (it tells the model it cannot read them)
                                    supportsImages = m.o("capabilities").a("input")?.let { input ->
                                        input.any { (it as? JsonPrimitive)?.content?.startsWith("image") == true }
                                    }
                                )
                            }
                            .sortedWith(compareBy({ !it.isDefault }, { it.baseName.lowercase() }, { it.displayName.lowercase() }))
                        _modelVariants.value = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.associate { m ->
                            "${m.str("providerID").orEmpty()}/${m.str("id")}" to m.a("variants").orEmpty().mapNotNull { v -> v.obj().str("id") }
                        }.filterValues { it.isNotEmpty() }
                        _allModels.value = list
                        defaultModelId = defaultId
                        publishModels()
                    }
                    .onFailure { _modelsError.value = it.message }
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    /** The provider id of a "provider/model" id. */
    fun providerOf(modelId: String): String = modelId.substringBefore('/')

    fun isModelVisible(modelId: String): Boolean =
        providerOf(modelId) !in prefs.hiddenProviders.value && modelId !in prefs.hiddenModels.value

    /** Turns one model on or off in the picker. */
    fun setModelEnabled(modelId: String, enabled: Boolean) {
        prefs.setHiddenModels(if (enabled) prefs.hiddenModels.value - modelId else prefs.hiddenModels.value + modelId)
        publishModels()
    }

    /** Turns a whole provider on or off in the picker; its models keep their own on/off for when it is back on. */
    fun setProviderEnabled(providerId: String, enabled: Boolean) {
        prefs.setHiddenProviders(if (enabled) prefs.hiddenProviders.value - providerId else prefs.hiddenProviders.value + providerId)
        publishModels()
    }

    /** Turns every model of a provider on or off at once. */
    fun setProviderModelsEnabled(providerId: String, enabled: Boolean) {
        val ids = _allModels.value.map { it.id }.filter { providerOf(it) == providerId }.toSet()
        prefs.setHiddenModels(if (enabled) prefs.hiddenModels.value - ids else prefs.hiddenModels.value + ids)
        publishModels()
    }

    /**
     * Puts the turned-on models of [allModels] in the picker, and picks the chat's model again when it is gone:
     * what was picked before (if still there), else OpenCode's default, else the first one.
     */
    private fun publishModels() {
        val all = _allModels.value
        val list = all.filter { isModelVisible(it.id) }
        _availableModels.value = list
        _modelsError.value = when {
            all.isEmpty() -> L.agent.openCodeChatBackend.noModelsConnectAProviderIn
            list.isEmpty() -> L.agent.openCodeChatBackend.allModelsAreTurnedOffTurn
            else -> null
        }
        val cur = _selectedModelId.value
        if (cur.isBlank() || list.none { it.id == cur }) {
            val pick = prefs.model.value.takeIf { p -> list.any { it.id == p } }
                ?: defaultModelId?.takeIf { d -> list.any { it.id == d } }
                ?: list.firstOrNull()?.id.orEmpty()
            if (store.currentConversation.value?.agent != AgentKind.OPENCODE || store.currentConversation.value?.id !in createdSnapshot()) {
                _selectedModelId.value = pick
                _variant.value = rememberedVariant(pick)
            }
        }
    }

    private fun createdSnapshot(): Set<String> = synchronized(created) { created.toSet() }

    private var refreshAgentsJob: Job? = null

    private fun parseAgents(res: JsonElement): List<OpenCodeAgent> =
        res.obj().a("data").orEmpty().mapNotNull { it.obj() }
            .filter { it.bool("hidden") != true && it.str("mode") != "subagent" }
            .map { agentObj ->
                val deniedActions = mutableSetOf<String>()
                val denyRules = agentObj.a("permissions").orEmpty().mapNotNull { rule ->
                    val obj = rule.obj() ?: return@mapNotNull null
                    val effect = obj.str("effect") ?: return@mapNotNull null
                    val action = obj.str("action")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val resource = obj.str("resource")?.takeIf { it.isNotBlank() } ?: "*"
                    when (effect) {
                        "deny" -> deniedActions.add(action)
                        "allow" -> if (resource == "*" || (action !in deniedActions && "*" !in deniedActions)) {
                            return@mapNotNull null
                        }
                        else -> return@mapNotNull null
                    }
                    buildJsonObject { put("action", action); put("resource", resource); put("effect", effect) }
                }
                OpenCodeAgent(
                    id = agentObj.str("id").orEmpty(),
                    name = agentObj.str("name") ?: agentObj.str("id").orEmpty(),
                    description = agentObj.str("description").orEmpty(),
                    denyRules = denyRules,
                )
            }

    @Synchronized
    fun refreshAgents() {
        refreshAgentsJob?.cancel()
        refreshAgentsJob = backendScope.launch(start = CoroutineStart.LAZY) {
            repeat(2) { attempt ->
                if (!isActive) return@launch
                val res = client.get("/agent").getOrElse { return@launch }
                val list = parseAgents(res)
                if (list.isNotEmpty()) {
                    synchronized(this@OpenCodeChatBackend) {
                        if (!isActive) return@launch
                        _agents.value = list
                    }
                    // A session created before /agent loaded may be missing its agent's restrictions.
                    val sid = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.id
                    val mode = prefs.permissionMode.value
                    val activeAgent = _agent.value
                    if (sid != null && sid in createdSnapshot() && teamAgent == null &&
                        mode != OpenCodePreferences.MODE_DEFAULT &&
                        list.any { it.id == activeAgent && it.denyRules.isNotEmpty() }
                    ) {
                        client.api("PATCH", "/session/$sid", buildJsonObject {
                            put("permissions", sessionRules(mode, activeAgent) ?: JsonArray(emptyList()))
                        })
                    }
                    return@launch
                }
                // OpenCode can return an empty list while loading config at startup.
                if (attempt > 0 || _agents.value.isNotEmpty()) return@launch
                delay(1_500L)
            }
        }
        refreshAgentsJob?.start()
    }

    suspend fun refreshSessions() {
        val res = client.get("/session?limit=200&parentID=null").getOrElse { return }
        // sub-agent sessions (made by the task tool) have a parentID: the sidebar nests them under their chat
        val all = client.get("/session?limit=300").getOrNull()
        val active = client.get("/session/active").getOrNull().obj().o("data")
        val roots = res.obj().a("data").orEmpty().mapNotNull { it.obj() }
        val children = all.obj().a("data").orEmpty().mapNotNull { it.obj() }.filter { !it.str("parentID").isNullOrBlank() }
        val list = (roots + children).mapNotNull { s -> conversationOf(s, active) }.distinctBy { it.id }
        backendScope.launch(worker) {
            synchronized(created) { list.forEach { created.add(it.id) } }
            running.clear()
            active?.keys?.let { running.addAll(it) }
            val serverIds = list.map { it.id }.toSet()
            localConversations.keys.removeAll(serverIds)
            publishConversations(list)
        }
    }

    private var lastServerList: List<Conversation> = emptyList()

    private fun publishConversations(serverList: List<Conversation>? = null) {
        if (serverList != null) lastServerList = serverList
        val merged = (localConversations.values + lastServerList.map { c -> c.copy(isRunning = c.id in running) })
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAt }
        // a Box backend: every chat it lists (server sessions, subagents included) is a Box chat, pinned
        // before the list is published so opening any of them stays on this backend
        onRemoteChatCreated?.let { register -> merged.forEach { register(it.id) } }
        _conversations.value = merged
        // a transcript is kept for chats that are still listed (the attached one always), newest ones over the cap
        val listed = merged.mapTo(HashSet()) { it.id }
        fun drop(id: String) {
            transcripts.remove(id)
            watchdogJobs.remove(id)?.cancel()
            turnStartedAt.remove(id)
            lastActivityAt.remove(id)
        }
        for (id in transcripts.keys.toList()) if (id != attachedId && id !in listed) drop(id)
        while (transcripts.size > maxTranscripts) {
            transcripts.keys.firstOrNull { it != attachedId }?.let { drop(it) } ?: break
        }
    }

    private fun conversationOf(s: JsonObject, active: JsonObject?): Conversation? {
        val id = s.str("id") ?: return null
        val dir = s.o("location").str("directory").orEmpty()
        return Conversation(
            id = id,
            title = s.str("title")?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it) }?.takeIf { it.isNotBlank() } ?: "New Chat",
            modelId = OpenCodeTranscript.modelRef(s.o("model")).orEmpty(),
            sessionId = id,
            createdAt = s.o("time").long("created") ?: 0L,
            updatedAt = s.o("time").long("updated") ?: 0L,
            isRunning = active?.containsKey(id) == true,
            workspaceUri = if (dir.isBlank()) "" else "file://$dir",
            parentConversationId = s.str("parentID")?.takeIf { it.isNotBlank() },
            // a sub-agent session is named after its task; the agent that ran it (e.g. "explore") labels it
            subagentRole = s.str("parentID")?.takeIf { it.isNotBlank() }?.let { s.str("title")?.takeIf { t -> t.isNotBlank() } ?: s.str("agent") },
            subagentTypeName = s.str("parentID")?.takeIf { it.isNotBlank() }?.let { s.str("agent") },
            agent = AgentKind.OPENCODE,
            archived = s.o("time").long("archived") != null
        )
    }

    // ------------------------------------------------------------------ AgentChatBackend

    override fun startNewChat() {
        val id = newId("ses", descending = true)
        val conv = Conversation(
            id = id,
            title = "New Chat",
            modelId = _selectedModelId.value,
            sessionId = id,
            workspaceUri = defaultWorkspaceUri(),
            agent = AgentKind.OPENCODE
        )
        _selectedModelId.value = prefs.model.value.takeIf { p -> _availableModels.value.any { it.id == p } } ?: _selectedModelId.value
        _variant.value = rememberedVariant(_selectedModelId.value)
        val defaults = if (rememberChoices) ai.antigem.data.agent.ModelProfile.read(application, AgentKind.OPENCODE, _selectedModelId.value)
            else ai.antigem.data.agent.ModelProfile(null, null)
        _agent.value = defaults.mode ?: prefs.agent.value
        defaults.effort?.takeIf { variantsOf(_selectedModelId.value).isEmpty() || it in variantsOf(_selectedModelId.value) }
            ?.let { _variant.value = it }
        store.currentConversation.value = conv.copy(modelId = _selectedModelId.value)
        _conversationError.value = null
        _isLoadingConversation.value = false
        _isStreaming.value = false
        _pendingPermissions.value = emptyList()
        _notice.value = null
        _contextUsage.value = null
        backendScope.launch(worker) {
            attachedId = id
            transcript.reset(id)
            emitNow()
        }
    }

    /** The folder of the fresh chat (nothing sent yet). */
    override fun setWorkspaceOfNewChat(path: String) {
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.OPENCODE || conv.id in createdSnapshot() || path.isBlank()) return
        store.currentConversation.value = conv.copy(workspaceUri = if (path.startsWith("file://")) path else "file://$path")
    }

    /**
     * Creates a fresh OpenCode chat and its server session now, returning its id (Jarvis tasks, Teams
     * members and isolated companion sessions need the real session id before the first turn).
     * [projectPath] null = the active project; [modelId] null = the currently selected model.
     */
    override suspend fun createChatNow(projectPath: String?, modelId: String?): String {
        startNewChat()
        projectPath?.takeIf { it.isNotBlank() }?.let { setWorkspaceOfNewChat(it) }
        modelId?.takeIf { it.isNotBlank() }?.let { selectModel(it) }
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }
            ?: error("Could not create the OpenCode chat")
        val team = teamAgent
        val sentRules = if (team == null) sessionRules(prefs.permissionMode.value, _agent.value) else null
        val body = buildJsonObject {
            put("id", conv.id)
            workspacePath(conv)?.let { dir -> put("location", buildJsonObject { put("directory", dir) }) }
            modelRefJson(_selectedModelId.value, _variant.value)?.let { put("model", it) }
            if (team != null) {
                put("agent", team)
            } else {
                if (_agent.value.isNotBlank() && _agent.value != "build") put("agent", _agent.value)
                sentRules?.let { put("permissions", it) }
            }
        }
        val r = client.post("/session", body)
        if (r.isFailure) {
            error("Could not create the OpenCode chat: ${r.exceptionOrNull()?.message ?: "unknown error"}")
        }
        synchronized(created) { created.add(conv.id) }
        if (team == null) {
            val currentRules = sessionRules(prefs.permissionMode.value, _agent.value)
            if (currentRules != sentRules) {
                client.api("PATCH", "/session/${conv.id}", buildJsonObject {
                    put("permissions", currentRules ?: JsonArray(emptyList()))
                })
            }
        }
        onRemoteChatCreated?.invoke(conv.id)
        backendScope.launch(worker) {
            localConversations[conv.id] = conv.copy(modelId = _selectedModelId.value)
            publishConversations()
        }
        pendingTitles.remove(conv.id)?.let { saved ->
            backendScope.launch(worker) {
                client.api("PATCH", "/session/${conv.id}", buildJsonObject { put("title", saved) })
                    .onSuccess { applyTitle(conv.id, saved) }
                    .onFailure { Log.w(TAG, "could not save the pending title of ${conv.id}: ${it.message}") }
            }
        }
        return conv.id
    }

    override fun selectConversation(id: String) {
        contextJob?.cancel()
        contextFeed.detach()
        onRemoteChatCreated?.invoke(id)
        val conv = _conversations.value.find { it.id == id }
            ?: Conversation(id = id, title = L.agent.openCodeChatBackend.opencodeChat, sessionId = id, agent = AgentKind.OPENCODE)
        val draft = ai.antigem.data.chat.ChatMcp.isUnstartedDraft(id) && id !in createdSnapshot()
        if (!draft) synchronized(created) { created.add(id) }
        _agent.value = "build"
        store.currentConversation.value = conv
        if (conv.modelId.isNotBlank()) _selectedModelId.value = conv.modelId
        _variant.value = null
        _conversationError.value = null
        _isLoadingConversation.value = true
        _pendingPermissions.value = emptyList()
        _notice.value = null
        _messages.value = snapshotKey(hostKey(), id)?.let { CloudSnapshotCache.get(it)?.messages }.orEmpty()
        _contextUsage.value = null
        // opened again: its newest messages only, as on a first open
        charsWanted.remove(id)
        charsLoaded.remove(id)
        backendScope.launch(worker) {
            attachedId = id
            attachedScope = if (client.remote) boxScope.attach() else null
            if (transcriptOf(id).isTurnActive) emitNow() else transcriptOf(id).reset(id)
            if (!draft) reload(id) else emitNow()
            if (store.currentConversation.value?.id == id) _isLoadingConversation.value = false
        }
    }

    /**
     * Loads the chat's messages, pending approvals and questions from OpenCode (on [worker]).
     *
     * [latestOnly] (a reply just ended, the app came back, the event stream reconnected): only what may have changed is
     * read, the newest page of messages, and merged into what the chat already shows, instead of every message of the
     * chat again. When that page doesn't reach back to a message already shown (more changed than one page), the rest
     * is read as in a full load.
     */
    private suspend fun reload(id: String, latestOnly: Boolean = false) {
        val reloadStartedAt = System.nanoTime()
        // the box and attachment this request belongs to: checked again before the transcript changes
        val scope = attachedScope
        // what the messages don't depend on is asked at the same time as them, not one call after another (a chat that
        // is left meanwhile just drops the answers)
        val profile = profileState(id)
        val profileVersion = profile.version.get()
        val sessionInfoQ = backendScope.async(worker) { client.get("/session/$id").getOrNull().obj().o("data") }
        val permsQ = backendScope.async(worker) { client.get("/session/$id/permission").getOrNull().obj().a("data").orEmpty().mapNotNull { it.obj() } }
        val formsQ = backendScope.async(worker) { client.get("/session/$id/form").getOrNull().obj().a("data").orEmpty().mapNotNull { it.obj() } }
        val items = mutableListOf<JsonObject>()
        // a long chat opens on its newest messages, about PAGE_CHARS of them (cut back to a prompt below); the screen
        // asks for older ones (loadOlder) as it is scrolled up. Messages are asked a few at first, then twice as many.
        val wanted = charsWanted[id] ?: PAGE_CHARS
        var size = 0
        var step = FIRST_MESSAGES
        // previews of big tool outputs (not after a reply: the card of the turn just shown stays whole)
        val previewParam = if (toolPreviews && !latestOnly) "&antigem_preview=1" else ""
        var res = client.getSized("/session/$id/message?limit=$step&order=desc$previewParam")
        var pages = 0
        var merge = false
        // stopped at the page limit with pages left: older messages were not read
        var olderLeft = false
        while (true) {
            val (bodyJson, chars) = res.getOrElse { e ->
                if (attachedId == id) _conversationError.value = L.agent.openCodeChatBackend.couldNotLoadThisChatMessage(e.message)
                return
            }
            val body = bodyJson.obj()
            size += chars
            val page = body.a("data").orEmpty().mapNotNull { it.obj() }
            items.addAll(page)
            val next = body.o("cursor").str("next")
            if (page.isEmpty() || next.isNullOrBlank()) break
            ++pages
            // the newest page reaches back to what is shown: nothing older changed
            if (latestOnly && pages == 1 && attachedId == id && transcript.reachesKnown(page)) {
                merge = true
                break
            }
            if (size >= wanted) {
                olderLeft = true
                break
            }
            step = (step * 2).coerceAtMost(MESSAGE_PAGE)
            res = client.getSized("/session/$id/message?limit=$step&cursor=${java.net.URLEncoder.encode(next, "UTF-8")}$previewParam")
        }
        // older messages are left: the loaded part starts at a prompt (a reply is never shown half loaded; newest first)
        if (!merge) charsLoaded[id] = size
        if (olderLeft && !merge) {
            val oldestPrompt = items.indexOfLast { it.str("type") == "user" }
            if (oldestPrompt > 0) while (items.size > oldestPrompt + 1) items.removeAt(items.lastIndex)
        }
        // (read after the messages, as the check below expects)
        val activeSnapshot = client.get("/session/active").getOrNull().obj().o("data")
        val sessionInfo = sessionInfoQ.await()
        val perms = permsQ.await()
        val forms = formsQ.await()
        if (attachedId != id || (client.remote && !boxScope.isCurrent(scope))) return
        // a turn started while this was loading (a message sent right after the last reply): the snapshot is older than
        // what is on screen, and the turn's end loads it again
        val wasActive = transcript.isTurnActive
        val active = activeSnapshot?.containsKey(id) ?: wasActive
        if (!active && wasActive && (turnStartedAt[id] ?: 0L) > reloadStartedAt) return
        if (sessionInfo != null) {
            val boundary = sessionInfo.o("revert").str("messageID")
            _stagedUndo.value = if (boundary == null) _stagedUndo.value - id else _stagedUndo.value + (id to boundary)
        }
        _stagedUndo.value[id]?.let { boundary ->
            val index = items.indexOfFirst { it.str("id") == boundary }
            if (index >= 0) items.subList(0, index + 1).clear()
        }
        val preserveMissing = latestOnly && _stagedUndo.value[id] == null
        if (merge) transcript.mergeHistory(items, active, preserveMissing) else {
            transcript.loadHistory(items, active, preserveMissing)
            if (olderLeft) olderNotLoaded.add(id) else olderNotLoaded.remove(id)
        }
        ai.antigem.ui.chat.ChatPerf.mark("history applied", "items=${items.size} pages=$pages merge=$merge", id)
        transcript.pendingPermissions.clear()
        transcript.pendingForms.clear()
        for (p in perms) permissionOf(p)?.let { transcript.addPermission(it) }
        for (f in forms) {
            if (f.o("state").str("status")?.let { it != "pending" } == true) continue
            val fid = f.str("id") ?: continue
            transcript.addForm(OpenCodeTranscript.Form(fid, id, f.str("title").orEmpty(), f.a("fields").orEmpty().mapNotNull { it.obj() },
                f.o("metadata") ?: JsonObject(emptyMap())))
        }
        sessionInfo?.takeIf { store.currentConversation.value?.id == id && profileVersion == profile.version.get() && !profile.busy.get() }?.let { s ->
            OpenCodeTranscript.modelRef(s.o("model"))?.let {
                _selectedModelId.value = it
                _variant.value = s.o("model").str("variant")
            }
            // a Teams member's hidden crew agent is internal: never what the visible agent chip shows
            val reported = s.str("agent")?.takeIf { it.isNotBlank() } ?: "build"
            if (!reported.startsWith("crew-") && !profile.busy.get()) _agent.value = reported
        }
        if (active) {
            running.add(id)
            if (!wasActive) lastActivityAt[id] = System.currentTimeMillis()
            startWatchdog(id)
        } else running.remove(id)
        emitNow()
        refreshContextUsage()
    }

    private fun permissionOf(p: JsonObject): OpenCodeTranscript.Permission? {
        val id = p.str("id") ?: return null
        return OpenCodeTranscript.Permission(
            id = id,
            sessionId = p.str("sessionID").orEmpty(),
            action = p.str("action").orEmpty(),
            resources = p.a("resources").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
            save = p.a("save").orEmpty().mapNotNull { (it as? JsonPrimitive)?.content },
            toolCallId = p.o("source").str("id"),
            messageId = p.o("source").str("messageID"),
            metadata = p.o("metadata") ?: JsonObject(emptyMap())
        )
    }

    /** Everything that may have been missed while the event stream was down. */
    private suspend fun resync() {
        refreshSessions()
        attachedId?.takeIf { it in createdSnapshot() }?.let { reload(it, latestOnly = true) }
    }

    suspend fun askSideQuestion(question: String): Result<String> {
        val id = store.currentConversation.value?.id ?: return Result.failure(IllegalStateException("Open a chat first"))
        if (id !in createdSnapshot()) return Result.failure(IllegalStateException("Send a message in this chat first"))
        return client.post("/session/$id/generate", buildJsonObject {
            put("prompt", question.trim())
        }).mapCatching { response ->
            val data = response.obj().o("data")
            data.str("text")?.takeIf { it.isNotBlank() }
                ?: error("OpenCode returned no answer")
        }
    }

    private var lastStatsProject: Pair<String, String>? = null

    suspend fun usageStats(days: Int?, project: String?) = client.stats(days, project).mapCatching {
        val data = it.data.obj() ?: error("OpenCode returned no statistics")
        data.o("data") ?: data.o("stats") ?: data
    }

    suspend fun sessionStats(days: Int, thisProject: Boolean): Result<JsonObject> {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.id
        val project = if (thisProject) {
            lastStatsProject?.takeIf { it.first == id }?.second ?: id?.let { session ->
                if (client.status().getOrNull()?.running != true) return@let null
                client.get("/session/$session").getOrNull().obj().o("data").str("projectID")
                    ?.also { lastStatsProject = session to it }
            }
                ?: return Result.failure(IllegalStateException("Open a saved OpenCode chat to filter by project"))
        } else null
        return usageStats(days, project)
    }

    suspend fun exportCurrentSession(): Result<JsonObject> {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.id
            ?: return Result.failure(IllegalStateException("Open an OpenCode chat to export it"))
        return client.get("/experimental/session/$id/export").mapCatching {
            it.obj().o("data") ?: error("OpenCode returned no chat data")
        }
    }

    suspend fun importSession(data: JsonObject): Result<Unit> {
        val info = data.o("info") ?: return Result.failure(IllegalArgumentException("Missing OpenCode chat information"))
        val messages = data.a("messages") ?: return Result.failure(IllegalArgumentException("Missing OpenCode messages"))
        val conv = store.currentConversation.value
        val directory = conv?.let(::workspacePath) ?: defaultWorkspaceUri().removePrefix("file://").takeIf { it.startsWith("/") }
        return client.post("/experimental/session/import", buildJsonObject {
            put("info", JsonObject(info - setOf("permissions", "revert")))
            put("messages", JsonArray(messages))
            directory?.let { put("location", buildJsonObject { put("directory", it) }) }
        }).map {
            scheduleRefresh()
        }
    }

    override fun sendMessage(content: String) {
        val atts = store.attachments.value
        if (content.isBlank() && atts.isEmpty()) return
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.OPENCODE) return
        if (!available()) return
        store.attachments.value = emptyList()
        send(content, atts, conv)
    }

    /** Sends with exactly [attachments]: the input box's own attachments are left untouched. */
    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (content.isBlank() && attachments.isEmpty()) return false
        val conv = store.currentConversation.value ?: return false
        if (conv.agent != AgentKind.OPENCODE) return false
        if (!available()) return false
        send(content, attachments, conv)
        return true
    }

    private fun available(): Boolean {
        if (store.currentConversation.value?.id?.let { profileStates[it]?.busy?.get() } == true) {
            _toasts.tryEmit(L.chat.profile.busy)
            return false
        }
        if (!_state.value.isBlocking) return true
        _toasts.tryEmit("OpenCode is not available: ${_state.value.label}. Check Settings → OpenCode.")
        return false
    }

    private fun send(content: String, atts: List<ChatAttachment>, conv: Conversation) {
        val text = content.trim()
        val title = if (conv.title == "New Chat" || conv.title.isBlank()) {
            val first = ai.antigem.data.remote.PromptExpansion.collapse(text.ifBlank { L.agent.openCodeChatBackend.attachment }).lines().firstOrNull { it.isNotBlank() } ?: L.agent.openCodeChatBackend.chat
            first.take(40) + if (first.length > 40) "..." else ""
        } else conv.title
        // a Box (remote) chat pins its id BEFORE the title changes below, so the first message can never
        // flip it back to Phone mid-send; the pin is kept even if creating the session then fails
        if (conv.id !in createdSnapshot()) onRemoteChatCreated?.invoke(conv.id)
        val sendModel = _selectedModelId.value
        val sendVariant = _variant.value
        val sendAgent = _agent.value
        val updated = conv.copy(title = title, updatedAt = System.currentTimeMillis(), modelId = sendModel)
        store.currentConversation.value = updated
        _isStreaming.value = true
        _conversationError.value = null
        val msgId = newId("msg", descending = false)
        backendScope.launch(worker) {
            if (attachedId != conv.id) {
                attachedId = conv.id
                if (!transcript.isTurnActive) transcript.reset(conv.id)
            }
            // OpenCode was still replying in this chat: the message waits in its queue (its checkpoint is mid-turn)
            val busy = transcript.isTurnActive
            // images show as previews, other files sent by the app by name; files by path come from the text's list
            val images = atts.filter { it.isImage && !it.base64.isNullOrBlank() }
            transcript.addLocalPrompt(msgId, text, atts.filter { !it.reference && it !in images }.map { it.name }, images)
            turnStartedAt[conv.id] = System.nanoTime()
            lastActivityAt[conv.id] = System.currentTimeMillis()
            startWatchdog(conv.id)
            emitNow()
            val committedUndo = undoLock.withLock {
                if (conv.id !in _stagedUndo.value) Result.success(Unit)
                else client.post("/session/${conv.id}/revert/commit").map {
                    _stagedUndo.value = _stagedUndo.value - conv.id
                }
            }
            if (committedUndo.isFailure) {
                fail(conv.id, msgId, busy, "Could not continue from the undo point", committedUndo.exceptionOrNull())
                return@launch
            }
            if (conv.id !in createdSnapshot()) {
                localConversations[conv.id] = updated
                running.add(conv.id)
                publishConversations()
                val team = teamAgent
                var effectiveAgent = sendAgent
                if (team == null && effectiveAgent.isNotBlank() && effectiveAgent != "build" && effectiveAgent != "plan") {
                    val agentCheck = checkPrimaryAgent(effectiveAgent)
                    if (agentCheck.isFailure) {
                        fail(conv.id, msgId, busy, L.agent.openCodeChatBackend.couldNotStartTheOpencodeChat, agentCheck.exceptionOrNull())
                        return@launch
                    }
                    if (agentCheck.getOrDefault(false).not()) {
                        if (effectiveAgent == "notools" && !ai.antigem.data.agent.ModelProfile.hasSavedMode(application, AgentKind.OPENCODE, sendModel)) {
                            effectiveAgent = "build"
                            if (store.currentConversation.value?.id == conv.id) _agent.value = effectiveAgent
                        } else {
                            fail(
                                conv.id, msgId, busy,
                                "Unavailable OpenCode agent: $effectiveAgent",
                                IllegalStateException("Agent \"$effectiveAgent\" is not configured on this OpenCode server.")
                            )
                            return@launch
                        }
                    }
                }
                val sentRules = if (team == null) sessionRules(prefs.permissionMode.value, effectiveAgent) else null
                val body = buildJsonObject {
                    put("id", conv.id)
                    workspacePath(conv)?.let { dir -> put("location", buildJsonObject { put("directory", dir) }) }
                    modelRefJson(sendModel, sendVariant)?.let { put("model", it) }
                    if (team != null) {
                        // a Teams member: its hidden agent holds the persona and the tool rules; session rules would
                        // override the agent's, so none are given
                        put("agent", team)
                    } else {
                        if (effectiveAgent.isNotBlank()) put("agent", effectiveAgent)
                        sentRules?.let { put("permissions", it) }
                    }
                }
                val r = client.post("/session", body)
                if (r.isFailure) {
                    fail(conv.id, msgId, busy, L.agent.openCodeChatBackend.couldNotStartTheOpencodeChat, r.exceptionOrNull())
                    return@launch
                }
                synchronized(created) { created.add(conv.id) }
                if (team == null) {
                    val currentRules = sessionRules(prefs.permissionMode.value, effectiveAgent)
                    if (currentRules != sentRules) {
                        client.api("PATCH", "/session/${conv.id}", buildJsonObject {
                            put("permissions", currentRules ?: JsonArray(emptyList()))
                        })
                    }
                }
                onRemoteChatCreated?.invoke(conv.id)
                // a title asked for before the session existed now has somewhere to go
                pendingTitles.remove(conv.id)?.let { saved ->
                    client.api("PATCH", "/session/${conv.id}", buildJsonObject { put("title", saved) })
                        .onSuccess { backendScope.launch(worker) { applyTitle(conv.id, saved) } }
                        .onFailure { Log.w(TAG, "could not save the pending title of ${conv.id}: ${it.message}") }
                }
            } else {
                running.add(conv.id)
                publishConversations()
            }
            // project checkpoint (when on): the files right before OpenCode gets the message
            if (busy) ai.antigem.data.checkpoint.ProjectCheckpoints.beforeTurnInBackground(AgentKind.OPENCODE, conv.id, updated.workspaceUri, msgId, text)
            else ai.antigem.data.checkpoint.ProjectCheckpoints.beforeTurn(AgentKind.OPENCODE, conv.id, updated.workspaceUri, msgId, text)
            val files = mutableListOf<JsonObject>()
            val notes = mutableListOf<String>()
            for (a in atts) attachmentPart(a, files, notes)
            val promptText = (listOf(text) + notes).filter { it.isNotBlank() }.joinToString("\n\n")
            // "/name …" picked from the "/" menu: one of OpenCode's commands runs through its command call (OpenCode
            // stores the command's own prompt as the message, so the typed one is dropped); a skill is attached
            val typed = ai.antigem.data.remote.PromptExpansion.collapse(text).trim()
            val slashName = Regex("^/([A-Za-z0-9_.:-]+)(\\s|$)").find(typed)?.groupValues?.get(1)
            // /compact is one of OpenCode's TUI commands: the session API has it as an endpoint, not a command
            if (typed.equals("/compact", ignoreCase = true) && commandNames.none { it.equals("compact", ignoreCase = true) }) {
                val r = client.post("/session/${conv.id}/compact")
                if (r.isFailure) fail(conv.id, msgId, busy, L.agent.openCodeChatBackend.couldNotCompactTheChat, r.exceptionOrNull())
                else {
                    transcript.dropLocal(msgId)
                    emitNow()
                }
                return@launch
            }
            val nativeImage = slashName.equals("imagegen", ignoreCase = true) && sendModel.startsWith("gemini-web/")
            if (!nativeImage && slashName != null && slashName in commandNames) {
                val args = typed.removePrefix("/$slashName").trim()
                val r = client.post("/session/${conv.id}/command", buildJsonObject {
                    put("name", slashName)
                    put("text", (listOf(args) + notes).filter { it.isNotBlank() }.joinToString("\n\n"))
                    if (files.isNotEmpty()) put("files", JsonArray(files))
                })
                if (r.isFailure) fail(conv.id, msgId, busy, L.agent.openCodeChatBackend.opencodeDidNotRunSlashname(slashName), r.exceptionOrNull())
                else {
                    transcript.dropLocal(msgId)
                    emitNow()
                }
                return@launch
            }
            val r = client.post("/session/${conv.id}/prompt", buildJsonObject {
                put("id", msgId)
                put("text", promptText.ifBlank { "See the attached file." })
                if (files.isNotEmpty()) put("files", JsonArray(files))
                if (!nativeImage && slashName != null && slashName in skillIds) put("skills", buildJsonArray { add(buildJsonObject { put("id", slashName) }) })
            })
            if (r.isFailure) fail(conv.id, msgId, busy, L.agent.openCodeChatBackend.opencodeDidNotTakeTheMessage, r.exceptionOrNull())
        }
    }

    private fun attachmentPart(a: ChatAttachment, files: MutableList<JsonObject>, notes: MutableList<String>) {
        // its own data, or (a picture shown from a saved file) the file's
        val b64 = ai.antigem.data.media.InlineMediaStore.base64Of(a)
        // a file by path is already listed in the message's text; only an image's shrunk copy is sent itself
        if (a.reference && b64.isNullOrBlank()) return
        val mime = a.mimeType ?: if (a.isImage) "image/png" else "application/octet-stream"
        if (b64.isNullOrBlank()) {
            if (a.path.startsWith("/")) notes.add("Attached file: ${a.path}")
            return
        }
        if (a.isImage || mime.startsWith("image/")) {
            files.add(buildJsonObject {
                put("uri", "data:$mime;base64,$b64")
                put("name", a.name)
                put("source", buildJsonObject { put("type", "inline") })
            })
            return
        }
        // other files never come inline any more: they go by path (see AttachedFiles)
        notes.add("(The attachment ${a.name} could not be sent)")
    }

    private fun fail(convId: String, msgId: String, wasBusy: Boolean, title: String, e: Throwable?) {
        Log.w(TAG, "$title: ${e?.message}")
        transcriptOf(convId).failLocalTurn(
            promptId = msgId,
            title = title,
            message = e?.message?.takeIf { it.isNotBlank() } ?: L.agent.openCodeChatBackend.unknownError,
            keepTurnActive = wasBusy
        )
        if (!wasBusy) {
            watchdogJobs.remove(convId)?.cancel()
            running.remove(convId)
            if (convId !in createdSnapshot()) localConversations.remove(convId)
        }
        publishConversations()
        if (convId == attachedId) emitNow()
        if (!wasBusy && store.currentConversation.value?.id == convId) _isStreaming.value = false
    }

    /** Stops a chat's turn, open or not. */
    suspend fun interrupt(id: String): Result<Unit> = client.post("/session/$id/interrupt").map { }

    override fun stopStreaming() {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.id ?: return
        backendScope.launch {
            client.post("/session/$id/interrupt").onFailure { _toasts.tryEmit("Could not stop: ${it.message}") }
        }
    }

    override fun deleteConversation(id: String) {
        backendScope.launch {
            val existed = id in createdSnapshot()
            val r = if (existed) client.api("DELETE", "/session/$id") else Result.success(JsonNull)
            if (r.isFailure) {
                _toasts.tryEmit("Could not delete the chat: ${r.exceptionOrNull()?.message}")
                return@launch
            }
            onRemoteChatDeleted?.invoke(id)
            backendScope.launch(worker) {
                localConversations.remove(id)
                lastServerList = lastServerList.filter { it.id != id }
                synchronized(created) { created.remove(id) }
                snapshotKey(hostKey(), id)?.let { CloudSnapshotCache.invalidate(it) }
                publishConversations()
            }
            if (store.currentConversation.value?.id == id) startNewChat()
        }
    }

    override fun forkConversation(id: String) {
        backendScope.launch {
            client.post("/session/$id/fork", buildJsonObject { })
                .onSuccess { res ->
                    val newId = res.obj().o("data").str("id") ?: res.obj().str("id")
                    refreshSessions()
                    if (newId != null) onRemoteChatCreated?.invoke(newId)
                    if (newId != null) selectConversation(newId)
                }
                .onFailure { _toasts.tryEmit("Could not copy the chat: ${it.message}") }
        }
    }

    /** Chats already checked for a title in this run of the app. */
    private val titleChecked = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Chats renamed by the user or a caller: their title is never replaced by the automatic one. */
    private val customTitles = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Titles asked for before the server session existed: applied right after it is created. */
    private val pendingTitles = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * OpenCode names a new chat itself right after the first message, but only when its title call works: when it fails
     * (no small model, quota, …) the chat keeps no title and the app's first-message title stays. After the first reply,
     * once: if OpenCode set no title by then, one is made with the chat's own model in a single stateless call (only the
     * first message, no chat context) and saved as the chat's title.
     */
    private fun titleIfMissing(sessionId: String) {
        if (sessionId in customTitles) return
        val prompts = transcript.userPrompts()
        if (prompts.size != 1 || !titleChecked.add(sessionId)) return
        val raw = prompts.first()
        val typed = ai.antigem.data.remote.PromptExpansion.cleanTitle(raw).trim()
        val files = ai.antigem.data.files.AttachedFiles.parse(raw).map { it.path.substringAfterLast('/') }
        val subject = listOfNotNull(
            typed.takeIf { it.isNotBlank() },
            files.takeIf { it.isNotEmpty() }?.let { "Attached files: " + it.joinToString(", ") }
        ).joinToString("\n").take(900)
        if (subject.isBlank()) return
        val model = modelRefJson(_selectedModelId.value)
        backendScope.launch {
            delay(6_000)
            val current = client.get("/session/$sessionId").getOrNull().obj().o("data").str("title")
            if (!current.isNullOrBlank()) return@launch
            // one stateless call with just this prompt (the chat's own context would be its whole system prompt, tools
            // and history); an OpenCode without it gets no title rather than that heavy call
            val text = client.post("/experimental/generate/text", buildJsonObject {
                put("prompt", "Name this conversation for a list of past chats: reply with a title of three to five words and " +
                    "nothing else (one line, no quotes, no trailing period). Name the subject; do not answer the request.\n\n" +
                    "First message:\n$subject")
                model?.let { put("model", it) }
            }).getOrNull().obj().o("data").str("text") ?: return@launch
            val title = ai.antigem.data.remote.PromptExpansion.cleanTitle(text).lines().firstOrNull { it.isNotBlank() }
                ?.trim()?.trim('"', '\'', '`')?.removeSuffix(".")?.take(60)?.takeIf { it.isNotBlank() } ?: return@launch
            client.api("PATCH", "/session/$sessionId", buildJsonObject { put("title", title) })
                .onSuccess { backendScope.launch(worker) { applyTitle(sessionId, title) } }
                .onFailure { Log.w(TAG, "could not save the title of $sessionId: ${it.message}") }
        }
    }

    /** A chat's new title, in the list and on the open chat. */
    private fun applyTitle(sessionId: String, title: String) {
        lastServerList = lastServerList.map { if (it.id == sessionId) it.copy(title = title) else it }
        localConversations[sessionId]?.let { localConversations[sessionId] = it.copy(title = title) }
        publishConversations()
        store.currentConversation.value?.takeIf { it.id == sessionId }?.let { store.currentConversation.value = it.copy(title = title) }
    }

    override fun renameConversation(id: String, title: String) {
        // a name the user or a caller chose: the automatic title never replaces it
        if (title.isBlank()) {
            customTitles.remove(id)
            pendingTitles.remove(id)
        } else {
            customTitles.add(id)
        }
        backendScope.launch {
            // no server session yet (a chat just started): keep the title for the moment it is created
            if (id !in createdSnapshot() && lastServerList.none { it.id == id }) {
                if (title.isNotBlank()) {
                    pendingTitles[id] = title
                    applyTitle(id, title)
                }
                return@launch
            }
            pendingTitles.remove(id)
            client.api("PATCH", "/session/$id", buildJsonObject { put("title", title) })
                .onSuccess { refreshSessions() }
                .onFailure { _toasts.tryEmit("Could not rename: ${it.message}") }
        }
    }

    /** Archives / unarchives a chat (`PATCH /session/{id}` with `archived`); the session.(un)archived event refreshes the list. */
    override fun setArchived(id: String, archived: Boolean) {
        backendScope.launch {
            if (id !in createdSnapshot()) return@launch
            client.api("PATCH", "/session/$id", buildJsonObject { put("archived", archived) })
                .onSuccess { refreshSessions() }
                .onFailure { _toasts.tryEmit("Could not ${if (archived) "archive" else "unarchive"} the chat: ${it.message}") }
        }
    }

    /**
     * Messages of a chat that is not open (export / share from the sidebar). Paged like [reload]: OpenCode rejects a
     * `limit` above 200. Throws when OpenCode can not be reached or refuses, so callers show the real error.
     */
    suspend fun loadMessages(id: String): List<ChatMessage> = loadMessagesOrNull(id).orEmpty()

    internal suspend fun loadMessagesOrNull(id: String): List<ChatMessage>? {
        val items = mutableListOf<JsonObject>()
        var body = client.get("/session/$id/message?limit=200&order=desc").getOrThrow().obj()
        var pages = 0
        while (true) {
            val data = body.a("data") ?: return null
            val page = data.map { it.obj() ?: return null }
            items.addAll(page)
            val next = body.o("cursor").str("next")
            if (page.isEmpty() || next.isNullOrBlank() || ++pages >= 10) break
            body = client.get("/session/$id/message?limit=200&cursor=${java.net.URLEncoder.encode(next, "UTF-8")}").getOrThrow().obj()
        }
        val t = OpenCodeTranscript(id)
        t.loadHistory(items, active = false)
        return t.toChatMessages(id)
    }

    // ------------------------------------------------------------------ chat controls

    private suspend fun checkPrimaryAgent(mode: String): Result<Boolean> {
        if (_agents.value.any { it.id == mode }) return Result.success(true)
        return client.get("/agent").map { res ->
            val list = parseAgents(res)
            if (list.isNotEmpty()) {
                synchronized(this@OpenCodeChatBackend) { _agents.value = list }
            }
            list.any { it.id == mode }
        }
    }

    private class ProfileState {
        val busy = java.util.concurrent.atomic.AtomicBoolean()
        val version = java.util.concurrent.atomic.AtomicLong()
    }
    private val profileStates = java.util.concurrent.ConcurrentHashMap<String, ProfileState>()
    private fun profileState(id: String) = profileStates.getOrPut(id) { ProfileState() }

    fun pickProfile(modelId: String, profile: ai.antigem.data.agent.ModelProfile, dismiss: () -> Unit) {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }?.id ?: return
        backendScope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) {
            applyProfile(id, modelId, profile, remember = true)
                .onSuccess { if (store.currentConversation.value?.id == id) dismiss() }
                .onFailure { _toasts.tryEmit(it.message ?: L.common.failed) }
        }
    }

    suspend fun applyProfile(id: String, modelId: String, profile: ai.antigem.data.agent.ModelProfile,
                             remember: Boolean = false): Result<Unit> {
        val state = profileState(id)
        if (!state.busy.compareAndSet(false, true)) return Result.failure(IllegalStateException(L.chat.profile.busy))
        try {
            val draft = store.currentConversation.value?.id == id && id !in createdSnapshot()
            var mode = profile.mode
            if (profile.effort != null && variantsOf(modelId).isNotEmpty() && profile.effort !in variantsOf(modelId))
                return Result.failure(IllegalArgumentException("Unavailable effort: ${profile.effort}"))
            val variant = profile.effort ?: rememberedVariant(modelId)
            if (mode != null) {
                val hasAgent = checkPrimaryAgent(mode).getOrElse { return Result.failure(it) }
                if (!hasAgent) {
                    if (mode == "notools" && !ai.antigem.data.agent.ModelProfile.hasSavedMode(application, AgentKind.OPENCODE, modelId)) {
                        mode = "build"
                    } else {
                        return Result.failure(IllegalArgumentException("Unavailable OpenCode agent: $mode"))
                    }
                }
            }
            if (modelRefJson(modelId, variant) == null)
                return Result.failure(IllegalArgumentException("Invalid OpenCode model: $modelId"))
            if (!draft) {
                val before = if (mode != null) sessionAgent(id).getOrElse { return Result.failure(it) } else null
                if (mode != null && mode != before) setAgentOf(id, mode).getOrElse { return Result.failure(it) }
                setVariantOf(id, modelId, variant).getOrElse { failure ->
                    if (before != null && before != mode) {
                        setAgentOf(id, before).exceptionOrNull()?.let {
                            return Result.failure(IllegalStateException("Model switch and mode rollback failed: ${it.message}", failure))
                        }
                    }
                    return Result.failure(failure)
                }
            }
            store.currentConversation.value?.takeIf { it.id == id }?.let { conv ->
                if (_selectedModelId.value != modelId) resetContext(id)
                _selectedModelId.value = modelId
                _variant.value = variant
                mode?.let { _agent.value = it }
                store.currentConversation.value = conv.copy(modelId = modelId)
                if (remember && rememberChoices) {
                    prefs.setModel(modelId)
                    prefs.setVariant(modelId, variant)
                }
                if (!draft) refreshContextUsage()
                val provider = providerOf(modelId)
                if (provider in OpenCodeProviderQuota.WEB_QUOTA_PROVIDER_IDS && _providerQuotas.value[provider] == null)
                    refreshProviderQuotas(force = false)
            }
            return Result.success(Unit)
        } finally {
            state.version.incrementAndGet()
            state.busy.set(false)
        }
    }

    suspend fun sessionAgent(id: String): Result<String> {
        if (store.currentConversation.value?.id == id && id !in createdSnapshot()) return Result.success(_agent.value)
        return client.get("/session/$id").mapCatching {
            val data = it.obj()?.o("data") ?: error("Missing OpenCode session")
            data.str("agent")?.takeIf { name -> name.isNotBlank() } ?: "build"
        }
    }

    override fun selectModel(modelId: String) {
        if (_selectedModelId.value != modelId) attachedId?.let(::resetContext)
        _selectedModelId.value = modelId
        _variant.value = rememberedVariant(modelId)
        if (rememberChoices) prefs.setModel(modelId)
        val pid = providerOf(modelId)
        if (pid in OpenCodeProviderQuota.WEB_QUOTA_PROVIDER_IDS &&
            _providerQuotas.value[pid] == null
        ) {
            refreshProviderQuotas(force = false)
        }
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE } ?: return
        store.currentConversation.value = conv.copy(modelId = modelId)
        if (conv.id !in createdSnapshot()) return
        val ref = modelRefJson(modelId, _variant.value) ?: return
        backendScope.launch {
            client.post("/session/${conv.id}/model", buildJsonObject { put("model", ref) })
                .onSuccess { refreshContextUsage() }
                .onFailure { _toasts.tryEmit("Could not switch the model: ${it.message}") }
        }
    }

    /**
     * Sets how much the chat's model thinks: one of its variants ([modelVariants]), "none" for no thinking where the model
     * has it, null for its default. Remembered per model for new chats; applies to the next message of this chat.
     */
    fun setVariant(variant: String?) {
        val modelId = _selectedModelId.value
        _variant.value = variant
        if (rememberChoices) prefs.setVariant(modelId, variant)
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE } ?: return
        if (conv.id !in createdSnapshot()) return
        val ref = modelRefJson(modelId, variant) ?: return
        backendScope.launch {
            client.post("/session/${conv.id}/model", buildJsonObject { put("model", ref) })
                .onFailure { _toasts.tryEmit("Could not change thinking: ${it.message}") }
        }
    }

    /** Picks the reasoning effort/variant of the selected model; blank selects the model default. */
    override fun selectEffort(effort: String) {
        setVariant(effort.trim().takeIf { it.isNotBlank() })
    }

    /** Picks the thinking level ([level] null: the model's default). */
    override fun setEffort(level: String?) {
        setVariant(level?.trim()?.takeIf { it.isNotBlank() })
    }

    /** OpenCode calls its reasoning efforts "variants" (empty until the models are loaded). */
    override fun effortsOf(modelId: String): List<String> = variantsOf(modelId)

    /** The level last picked for [modelId], while the model still has it. */
    private fun rememberedVariant(modelId: String): String? =
        prefs.variantFor(modelId)?.takeIf { v -> _modelVariants.value[modelId]?.contains(v) != false }

    /** Cancels a provider sign-in that was left open (the settings sheet closed). */
    fun cancelSignIn(integrationId: String, attemptId: String) {
        backendScope.launch { client.cancelOAuth(integrationId, attemptId) }
    }

    /** Switches the model of any chat (open or not); applies to its next message. */
    override suspend fun switchModelOf(sessionId: String, modelId: String): Result<Unit> {
        val ref = modelRefJson(modelId, rememberedVariant(modelId)) ?: return Result.failure(IllegalArgumentException("Not an OpenCode model id: $modelId"))
        return client.post("/session/$sessionId/model", buildJsonObject { put("model", ref) }).map { }
    }

    /**
     * Sets the thinking variant of any chat (open or not): one of the model's variants, "none" for no thinking,
     * null for its default. Applies to its next message.
     */
    suspend fun setVariantOf(sessionId: String, modelId: String, variant: String?): Result<Unit> {
        val ref = modelRefJson(modelId, variant) ?: return Result.failure(IllegalArgumentException("Not an OpenCode model id: $modelId"))
        return client.post("/session/$sessionId/model", buildJsonObject { put("model", ref) }).map { }
    }

    /** The thinking variants [modelId] offers ("none", "low", "high"…), empty until the models are loaded. */
    fun variantsOf(modelId: String): List<String> = _modelVariants.value[modelId].orEmpty()

    /**
     * Switches the agent (Build, Plan, or one of the user's) of any chat, open or not; applies to its next message.
     * Its session rules follow the new agent, from the user's approval setting (which is never changed here), and a
     * failed switch puts the displayed agent back.
     */
    suspend fun setAgentOf(sessionId: String, agentId: String): Result<Unit> {
        val shown = store.currentConversation.value?.takeIf { it.id == sessionId }
        // the session's own agent before the switch: the shown one, or what the server has for a background chat
        if (shown != null && sessionId !in createdSnapshot()) {
            _agent.value = agentId
            return Result.success(Unit)
        }
        val previous = sessionAgent(sessionId).getOrElse { return Result.failure(it) }
        profileState(sessionId).version.incrementAndGet()
        if (store.currentConversation.value?.id == sessionId) _agent.value = agentId
        val switched = client.post("/session/$sessionId/agent", buildJsonObject { put("agent", agentId) })
        if (switched.isFailure) {
            if (store.currentConversation.value?.id == sessionId) _agent.value = previous
            return switched.map { }
        }
        // the same rules selectAgent writes: the agent's own, under the approval mode the user already chose
        val rules = client.api("PATCH", "/session/$sessionId", buildJsonObject {
            put("permissions", sessionRules(prefs.permissionMode.value, agentId) ?: JsonArray(emptyList()))
        })
        if (rules.isFailure) {
            // half a switch is worse than none: put the agent back, on the screen and on the session
            if (store.currentConversation.value?.id == sessionId) _agent.value = previous
            val back = client.post("/session/$sessionId/agent", buildJsonObject { put("agent", previous) })
            val reason = rules.exceptionOrNull()?.message ?: "the permission update failed"
            return Result.failure(IllegalStateException(
                if (back.isFailure) "$reason; putting the agent back also failed: ${back.exceptionOrNull()?.message ?: back.exceptionOrNull()?.javaClass?.simpleName}"
                else reason
            ))
        }
        return switched.map { }
    }

    fun selectAgent(agentId: String) {
        val previous = _agent.value
        if (agentId == previous) return
        _agent.value = agentId
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE }
        if (conv == null || conv.id !in createdSnapshot()) {
            // nothing live to switch: the choice is the default for the next chat
            if (rememberChoices) prefs.setAgent(agentId)
            return
        }
        backendScope.launch {
            val switched = client.post("/session/${conv.id}/agent", buildJsonObject { put("agent", agentId) })
            if (switched.isFailure) {
                _toasts.tryEmit("Could not switch to $agentId: ${switched.exceptionOrNull()?.message}")
                // the switch never took: keep the shown agent and its permission rules as they were
                _agent.value = previous
                return@launch
            }
            val rules = client.api("PATCH", "/session/${conv.id}", buildJsonObject {
                put("permissions", sessionRules(prefs.permissionMode.value, agentId) ?: JsonArray(emptyList()))
            })
            if (rules.isFailure) {
                // half a switch is worse than none: put the agent back, on the screen and on the session
                _agent.value = previous
                val back = client.post("/session/${conv.id}/agent", buildJsonObject { put("agent", previous) })
                val reason = rules.exceptionOrNull()?.message ?: "the permission update failed"
                _toasts.tryEmit(
                    "Could not switch to $agentId: " + if (back.isFailure) "$reason; putting the agent back also failed" else reason
                )
                return@launch
            }
            // saved only now: a failed switch must not become the default for the next chat
            if (rememberChoices) prefs.setAgent(agentId)
        }
    }

    override fun setPermissionMode(mode: String) {
        prefs.setPermissionMode(mode)
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.OPENCODE } ?: return
        if (conv.id !in createdSnapshot()) return
        backendScope.launch {
            client.api("PATCH", "/session/${conv.id}", buildJsonObject { put("permissions", sessionRules(mode, _agent.value) ?: JsonArray(emptyList())) })
                .onFailure { _toasts.tryEmit("Could not change approvals: ${it.message}") }
        }
    }

    // ------------------------------------------------------------------ approvals & questions

    /** The chat holding a waiting permission, by request id (a chat that is not attached keeps its own). */
    private fun transcriptWithPermission(requestId: String): Pair<String, OpenCodeTranscript>? =
        transcripts.entries.firstNotNullOfOrNull { (id, t) ->
            if (t.pendingPermissions.containsKey(requestId)) id to t else null
        }

    /** The chat holding a waiting form, by the tool call it belongs to. */
    private fun transcriptWithForm(toolCallId: String): Pair<String, OpenCodeTranscript>? =
        transcripts.entries.firstNotNullOfOrNull { (id, t) ->
            if (t.pendingForms.values.any { OpenCodeTranscript.formToolId(it.id) == toolCallId }) id to t else null
        }

    /** [decision]: "once", "always" or "reject". */
    fun replyPermission(requestId: String, decision: String, message: String? = null) {
        backendScope.launch(worker) {
            val found = transcriptWithPermission(requestId)
            val perm = found?.second?.pendingPermissions?.get(requestId)
            val sid = perm?.sessionId?.ifBlank { null } ?: found?.first ?: attachedId ?: return@launch
            found?.second?.removePermission(requestId, rejected = decision == "reject")
            if (found == null || sid == attachedId) emitNow()
            client.post("/session/$sid/permission/$requestId/reply", buildJsonObject {
                put("decision", decision)
                if (!message.isNullOrBlank()) put("message", message)
            }).onFailure { e ->
                _toasts.tryEmit("Could not answer the request: ${e.message}")
                reload(sid)
            }
        }
    }

    override fun approveTool(toolCall: ToolCall) = permissionForTool(toolCall.id) { replyPermission(it, "once") }
    override fun rejectTool(toolCall: ToolCall, reason: String?) = permissionForTool(toolCall.id) { replyPermission(it, "reject", reason) }

    private fun permissionForTool(toolCallId: String, action: (String) -> Unit) {
        backendScope.launch(worker) {
            transcripts.values.asSequence()
                .flatMap { it.pendingPermissions.values.asSequence() }
                .firstOrNull { it.toolCallId != null && OpenCodeTranscript.safeId(it.toolCallId) == toolCallId }
                ?.let { action(it.id) }
        }
    }

    override fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>) {
        backendScope.launch(worker) {
            val found = transcriptWithForm(toolCall.id) ?: return@launch
            val chatId = found.first
            val form = found.second.pendingForms.values.firstOrNull { OpenCodeTranscript.formToolId(it.id) == toolCall.id } ?: return@launch
            val answer = buildJsonObject {
                // the answers come in the order of the questions (two questions may have the same text)
                val byPosition = responses.size == form.questionKeys.size
                for ((i, r) in responses.withIndex()) {
                    if (r.skipped == true) continue
                    val key = (if (byPosition) form.questionKeys[i] else null) ?: form.keyByPrompt[r.question] ?: continue
                    val field = form.fields.firstOrNull { it.str("key") == key } ?: continue
                    val picked = r.selectedOptionIds.orEmpty()
                    val write = r.writeInResponse?.trim().orEmpty()
                    when (field.str("type")) {
                        "multiselect" -> put(key, buildJsonArray {
                            picked.forEach { add(JsonPrimitive(it)) }
                            if (write.isNotBlank()) add(JsonPrimitive(write))
                        })
                        "boolean" -> picked.firstOrNull()?.let { put(key, it == "true") }
                        "number", "integer" -> write.toDoubleOrNull()?.let { n ->
                            if (field.str("type") == "integer") put(key, n.toLong()) else put(key, n)
                        }
                        else -> {
                            val v = write.ifBlank { picked.joinToString(", ") }
                            if (v.isNotBlank()) put(key, v)
                        }
                    }
                }
            }
            found.second.removeForm(form.id)
            if (chatId == attachedId) emitNow()
            client.post("/session/${form.sessionId}/form/${form.id}/reply", buildJsonObject { put("answer", answer) })
                .onFailure { e ->
                    _toasts.tryEmit("Could not send the answer: ${e.message}")
                    reload(form.sessionId)
                }
        }
    }

    fun cancelChoices(toolCall: ToolCall) {
        backendScope.launch(worker) {
            val found = transcriptWithForm(toolCall.id) ?: return@launch
            val form = found.second.pendingForms.values.firstOrNull { OpenCodeTranscript.formToolId(it.id) == toolCall.id } ?: return@launch
            found.second.removeForm(form.id)
            if (found.first == attachedId) emitNow()
            client.api("DELETE", "/session/${form.sessionId}/form/${form.id}")
        }
    }

    // ------------------------------------------------------------------ stuck turns

    /**
     * Watches the open chat's turn while it waits for the model: some providers (e.g. a busy NVIDIA NIM model) never
     * answer and OpenCode waits forever. After [STALL_NOTICE_MS] of silence the notice says so; after the saved
     * `stallTimeoutMs` (90 s by default) the turn is stopped with an error card. Running commands and requests waiting
     * for the user do not count.
     */
    private fun startWatchdog(id: String) {
        if (watchdogJobs[id]?.isActive == true) return
        watchdogJobs[id] = backendScope.launch(worker) {
            while (isActive && transcriptOf(id).isTurnActive) {
                delay(5_000)
                val chat = transcriptOf(id)
                if (!chat.isTurnActive) break
                val quiet = System.currentTimeMillis() - (lastActivityAt[id] ?: 0L)
                if (!chat.isWaitingOnModel) {
                    lastActivityAt[id] = System.currentTimeMillis()
                    if (chat.waitingNotice != null) {
                        chat.waitingNotice = null
                        if (id == attachedId) emitNow()
                    }
                    continue
                }
                // read every pass: a change in Settings applies to the running turn too
                val stallMs = prefs.stallTimeoutMs.value
                when {
                    quiet >= stallMs -> {
                        val model = _conversations.value.firstOrNull { it.id == id }?.modelId
                            ?.substringAfter('/')?.ifBlank { null } ?: L.agent.openCodeChatBackend.theModel
                        chat.addError(
                            L.agent.openCodeChatBackend.noAnswerFromTheModel,
                            L.agent.openCodeChatBackend.modelDidNotAnswerForSeconds(model, stallMs / 1000)
                        )
                        chat.waitingNotice = null
                        chat.setNotice(null)
                        if (id == attachedId) emitNow()
                        interrupt(id)
                        break
                    }
                    quiet >= STALL_NOTICE_MS -> {
                        chat.waitingNotice = L.agent.openCodeChatBackend.waitingForTheModelToAnswer(quiet / 1000)
                        if (id == attachedId) emitNow()
                    }
                }
            }
            watchdogJobs.remove(id)
        }
    }

    // ------------------------------------------------------------------ retry & edit (OpenCode's revert)

    private val _stagedUndo = MutableStateFlow<Map<String, String>>(emptyMap())
    val stagedUndo: StateFlow<Map<String, String>> = _stagedUndo.asStateFlow()
    private val undoLock = Mutex()

    suspend fun undoFiles(userMessageId: String, latestUserMessageId: String?): Result<List<String>> {
        val id = store.currentConversation.value?.id ?: return Result.failure(IllegalStateException("Open a chat first"))
        val from = java.net.URLEncoder.encode(userMessageId, "UTF-8")
        val to = latestUserMessageId?.takeIf { it != userMessageId }?.let {
            "&to=${java.net.URLEncoder.encode(it, "UTF-8")}"
        }.orEmpty()
        return client.get("/session/$id/diff?from=$from${to}&context=0").mapCatching {
            val data = it.obj().a("data") ?: error("OpenCode did not return the changed files")
            data.mapNotNull { entry -> entry.obj().str("file") }.distinct()
        }
    }

    fun stageUndo(userMessageId: String, restoreFiles: Boolean, onRestored: (String) -> Unit) {
        backendScope.launch(worker) {
            val id = attachedId ?: return@launch
            val prompt = transcript.userMessage(userMessageId)?.takeUnless { it.local } ?: return@launch
            undoLock.withLock {
                if (attachedId != id || transcript.isTurnActive) return@withLock
                client.post("/session/$id/revert/stage", buildJsonObject {
                    put("messageID", prompt.id)
                    put("files", restoreFiles)
                }).onSuccess {
                    _stagedUndo.value = _stagedUndo.value + (id to prompt.id)
                    if (attachedId == id) {
                        reload(id)
                        withContextMain { if (attachedId == id && !transcript.isTurnActive) onRestored(prompt.text) }
                    }
                }.onFailure { _toasts.tryEmit("Could not undo: ${it.message}") }
            }
        }
    }

    fun redoUndo() {
        backendScope.launch(worker) {
            val id = attachedId ?: return@launch
            undoLock.withLock {
                if (attachedId != id || transcript.isTurnActive || id !in _stagedUndo.value) return@withLock
                client.api("DELETE", "/session/$id/revert").onSuccess {
                    _stagedUndo.value = _stagedUndo.value - id
                    if (attachedId == id) reload(id)
                }.onFailure { _toasts.tryEmit("Could not redo: ${it.message}") }
            }
        }
    }

    /** Asks again: the chat goes back to right before the prompt of reply [assistantMessageId] and sends it again. */
    fun regenerate(assistantMessageId: String) {
        backendScope.launch(worker) {
            val sid = attachedId ?: return@launch
            if (transcript.isTurnActive) { _toasts.tryEmit("Stop the reply first"); return@launch }
            val prompt = transcript.promptBefore(assistantMessageId)
            if (prompt == null || prompt.local) { _toasts.tryEmit("Nothing to retry here"); return@launch }
            if (!revertTo(sid, prompt.id, restoreFiles = false)) return@launch
            reload(sid)
            withContextMain { sendMessage(prompt.text) }
        }
    }

    /** Edits a sent prompt: the chat goes back to right before it (optionally restoring the files changed since) and its text returns to the input. */
    fun editMessage(userMessageId: String, restoreFiles: Boolean, onRestored: (String) -> Unit) {
        backendScope.launch(worker) {
            val sid = attachedId ?: return@launch
            if (transcript.isTurnActive) { _toasts.tryEmit("Stop the reply first"); return@launch }
            val prompt = transcript.userMessage(userMessageId)
            if (prompt == null || prompt.local) { _toasts.tryEmit("This message can't be edited yet"); return@launch }
            if (!revertTo(sid, prompt.id, restoreFiles)) return@launch
            reload(sid)
            withContextMain { onRestored(prompt.text) }
        }
    }

    private suspend fun revertTo(sid: String, messageId: String, restoreFiles: Boolean): Boolean = undoLock.withLock {
        if (attachedId != sid || transcript.isTurnActive) return@withLock false
        val staged = client.post("/session/$sid/revert/stage", buildJsonObject {
            put("messageID", messageId)
            put("files", restoreFiles)
        })
        val committed = if (staged.isSuccess) client.post("/session/$sid/revert/commit") else staged
        committed.onFailure {
            if (staged.isSuccess) client.api("DELETE", "/session/$sid/revert")
            _toasts.tryEmit("Could not go back in the chat: ${it.message}")
        }
        if (committed.isSuccess) _stagedUndo.value = _stagedUndo.value - sid
        committed.isSuccess
    }

    private suspend fun withContextMain(block: () -> Unit) = kotlinx.coroutines.withContext(Dispatchers.Main) { block() }

    // ------------------------------------------------------------------ events

    private fun handleEvent(e: JsonObject) {
        val type = e.str("type") ?: return
        val d = e.o("data") ?: JsonObject(emptyMap())
        val sid = d.str("sessionID") ?: d.o("form").str("sessionID")
        when (type) {
            "server.connected" -> return
            "skill.updated", "command.updated" -> refreshSlashCommands()
            "session.created", "session.deleted", "session.forked", "session.archived", "session.unarchived", "session.moved" -> scheduleRefresh()
            "session.execution.started" -> sid?.let {
                retriesBySession.remove(it)
                if (running.add(it)) publishConversations()
            }
            "session.retry.scheduled" -> if (sid != null && sid != attachedId) {
                val n = d.long("attempt")?.let { (it - 1).toInt() } ?: ((retriesBySession[sid] ?: 0) + 1)
                retriesBySession[sid] = n
                if (n > OpenCodeTranscript.MAX_RETRIES) backendScope.launch { interrupt(sid) }
            }
            "session.execution.succeeded", "session.execution.failed", "session.execution.interrupted", "session.idle" ->
                sid?.let { if (running.remove(it)) publishConversations() }
            "session.renamed" -> {
                val title = d.str("title")?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it) }?.takeIf { it.isNotBlank() }
                if (sid != null && title != null) applyTitle(sid, title)
            }
        }
        if (sid == null) return
        // every session's events join their own transcript; only the attached chat's reach the screen
        val attached = sid == attachedId
        val transcript = transcriptOf(sid)
        val changed = transcript.apply(type, d)
        if (changed && type != "session.renamed") {
            lastActivityAt[sid] = System.currentTimeMillis()
            transcript.waitingNotice = null
        }
        if (transcript.isTurnActive && (type == "session.execution.started" || watchdogJobs[sid]?.isActive != true)) {
            turnStartedAt[sid] = System.nanoTime()
            startWatchdog(sid)
        }
        if (type == "session.execution.succeeded" || type == "session.execution.failed" || type == "session.execution.interrupted" || type == "session.idle") {
            watchdogJobs.remove(sid)?.cancel()
        }
        if (!attached) return
        if (type == "session.retry.scheduled" && transcript.retries > OpenCodeTranscript.MAX_RETRIES) {
            // OpenCode would keep retrying a provider that keeps failing: stop after a few tries and say why
            val why = transcript.lastRetryError
            transcript.addError(
                "Gave up after ${OpenCodeTranscript.MAX_RETRIES} retries",
                "The provider kept failing" + (if (why.isNotBlank()) ": $why" else ".") + " Try again later or pick another model."
            )
            transcript.setNotice(null)
            emitNow()
            backendScope.launch { interrupt(sid) }
            return
        }
        when (type) {
            "session.execution.succeeded", "session.execution.failed", "session.execution.interrupted", "session.idle" -> {
                emitNow()
                if (type == "session.execution.succeeded") titleIfMissing(sid)
                onTurnFinished()
                if (providerOf(_selectedModelId.value) in OpenCodeProviderQuota.WEB_QUOTA_PROVIDER_IDS) {
                    refreshProviderQuotas(force = false)
                }
                // the stored chat is the reference (ids, final texts, usage): reload it once the turn is over
                val id = sid
                backendScope.launch(worker) {
                    delay(400)
                    if (attachedId == id && !transcript.isTurnActive) reload(id, latestOnly = true)
                    scheduleRefresh()
                }
                return
            }
            // the window freed up: the chip and the dialog read the new size
            "session.compaction.ended", "session.compaction.failed" -> {
                if (type == "session.compaction.ended") attachedId?.let(::resetContext)
                refreshContextUsage()
            }
            "session.model.selected" -> OpenCodeTranscript.modelRef(d.o("model"))?.let {
                if (_selectedModelId.value != it) attachedId?.let(::resetContext)
                _selectedModelId.value = it
                _variant.value = d.o("model").str("variant")
                // another model, another window: the chip reads its own limit again
                refreshContextUsage()
                val pid = providerOf(it)
                if (pid in OpenCodeProviderQuota.WEB_QUOTA_PROVIDER_IDS &&
                    _providerQuotas.value[pid] == null
                ) {
                    refreshProviderQuotas(force = false)
                }
            }
            "session.agent.selected" -> d.str("agent")?.takeIf { !it.startsWith("crew-") }?.let { _agent.value = it }
        }
        if (changed) emitSoon()
    }

    private fun scheduleRefresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = backendScope.launch {
            delay(700)
            refreshSessions()
        }
    }

    // streaming deltas arrive many times a second: the UI is updated at most every 80 ms
    private fun emitSoon() {
        if (emitJob?.isActive == true) return
        emitJob = backendScope.launch(worker) {
            delay(80)
            emitNow()
        }
    }

    private fun emitNow() {
        val id = attachedId ?: return
        val scope = attachedScope
        // a late answer from another box (or an older attachment) never reaches the cache or the UI
        if (client.remote && (scope == null || !boxScope.isCurrent(scope))) {
            if (!transcript.isTurnActive) _isStreaming.value = false
            return
        }
        val list = ai.antigem.ui.chat.ChatPerf.emit { transcript.toChatMessages(id) }
        _messages.value = list
        // stale-while-revalidate: a Box chat opened again draws this at once (an empty answer drops it)
        scope?.let { CloudSnapshotCache.putAuthoritative(CloudSnapshotCache.key(it.boxKey, "opencode", id), list) }
        _pendingPermissions.value = transcript.pendingPermissions.values.toList()
        _isStreaming.value = transcript.isTurnActive
        _isCompacting.value = transcript.compacting
        _notice.value = when {
            transcript.compacting -> L.agent.openCodeChatBackend.compactingTheConversation
            else -> transcript.waitingNotice ?: transcript.retryNotice
        }
    }

    // ------------------------------------------------------------------ helpers

    private fun sessionRules(mode: String, agent: String): JsonArray? {
        val agentDeny = _agents.value.firstOrNull { it.id == agent }?.denyRules.orEmpty()
        val base = rules(mode, agent, agentDeny)
        if (extraRules.isEmpty()) return base
        return JsonArray(base.orEmpty() + extraRules)
    }

    private fun defaultWorkspaceUri(): String {
        val path = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path.orEmpty()
        return if (path.isBlank()) "" else if (path.startsWith("file://")) path else "file://$path"
    }

    private fun workspacePath(conv: Conversation): String? = conv.workspaceUri.removePrefix("file://").takeIf { it.startsWith("/") }

    /** OpenCode's model reference: {id, providerID, variant}; no variant = the model's default thinking. */
    private fun modelRefJson(modelId: String, variant: String? = null): JsonObject? {
        val provider = modelId.substringBefore('/', "")
        val model = modelId.substringAfter('/', "")
        if (provider.isBlank() || model.isBlank()) return null
        return buildJsonObject {
            put("id", model)
            put("providerID", provider)
            if (!variant.isNullOrBlank()) put("variant", variant)
        }
    }

    companion object {
        /** About how many chars of messages a chat opens with, and how many more each [loadOlder] adds. */
        private const val PAGE_CHARS = 400_000
        /** Messages asked in the first call of a load (OpenCode stores one per model step); then twice as many each call. */
        private const val FIRST_MESSAGES = 20
        /** Most messages asked in one call. */
        private const val MESSAGE_PAGE = 200
        /** Messages of the open chat (as shown) above which [trimToNewest] goes back to its newest ones. */
        private const val TRIM_MESSAGES = 80
        private const val TAG = "OpenCodeBackend"
        /** Cooldown before another empty-model auto refresh while OpenCode is still starting. */
        private const val AUTO_MODEL_REFRESH_COOLDOWN_MS = 10_000L
        /** Silence while waiting for the model before the notice shows (the stop limit is a setting). */
        private const val STALL_NOTICE_MS = 20_000L
        private val random = SecureRandom()
        private const val BASE62 = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz"
        private var lastMs = 0L
        private var counter = 0L

        /**
         * An id in OpenCode's own format ("ses_" / "msg_" + 12 hex digits of time + 14 random characters), so ids made
         * by the app sort like OpenCode's: sessions newest first (descending), messages oldest first.
         */
        @Synchronized
        fun newId(prefix: String, descending: Boolean): String {
            val now = System.currentTimeMillis()
            if (now != lastMs) { lastMs = now; counter = 0 }
            counter++
            var value = now * 0x1000 + counter
            if (descending) value = value.inv()
            val hex = StringBuilder()
            for (i in 5 downTo 0) hex.append(String.format("%02x", (value shr (i * 8)) and 0xff))
            val rnd = StringBuilder()
            repeat(14) { rnd.append(BASE62[random.nextInt(BASE62.length)]) }
            return "${prefix}_$hex$rnd"
        }

        /**
         * Session permission rules for an approval mode. Session rules are checked after the agent's, so they win;
         * preserve the agent's own deny rules (such as `notools`'s `deny *`, `plan`'s `edit: deny`, or `build`'s
         * `websearch: deny`) so Allow all / Ask first never re-enable tools the agent explicitly disabled.
         */
        fun rules(mode: String, agent: String, agentDenyRules: List<JsonObject> = emptyList()): JsonArray? {
            fun rule(action: String, effect: String, resource: String = "*") = buildJsonObject {
                put("action", action); put("resource", resource); put("effect", effect)
            }
            val preservedDenies = when {
                agentDenyRules.isNotEmpty() -> agentDenyRules
                agent == "notools" -> listOf(rule("*", "deny"))
                agent == "plan" -> listOf(rule("edit", "deny"))
                else -> emptyList()
            }
            val plan = agent == "plan"
            return when (mode) {
                OpenCodePreferences.MODE_AUTO -> JsonArray(listOf(rule("*", "allow")) + preservedDenies)
                OpenCodePreferences.MODE_ASK -> JsonArray(listOfNotNull(
                    rule("shell", "ask"),
                    if (plan) null else rule("edit", "ask"),
                    rule("webfetch", "ask"),
                    rule("websearch", "ask"),
                    rule("external_directory", "ask"),
                    // files the app copied for the chat (OpenCode's `*` also matches across folders; last match wins)
                    rule("external_directory", "allow", "*/.antigem/uploads/*"),
                    // Agent memory: memory files and past chats it reads when the app tells it about them
                    rule("external_directory", "allow", "*/.antigem/memory/*")
                ) + preservedDenies)
                else -> null
            }
        }
    }
}
