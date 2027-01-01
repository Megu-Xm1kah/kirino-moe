package ai.antigem.data.agent.codex

import android.app.Application
import android.util.Log
import ai.antigem.companion.chat.companionApprovalResult
import ai.antigem.companion.chat.companionQuestionResult
import ai.antigem.companion.chat.isExactOwnedRequest
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.CloudBoxScope
import ai.antigem.data.agent.CloudBoxScopeTracker
import ai.antigem.data.agent.CloudSnapshotCache
import ai.antigem.data.agent.claude.isBridgeUnreachable
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.dbl
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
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
import ai.antigem.domain.model.McpToolInfo
import ai.antigem.domain.model.ModelFamily
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.domain.model.ToolCall
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import java.util.UUID
import ai.antigem.i18n.L

/** Whether Codex can be used, as the chat screen and the settings show it. */
enum class CodexState(private val labelText: () -> String) {
    CHECKING({ L.agent.codexChatBackend.checking }),
    READY({ L.agent.codexChatBackend.ready }),
    SIGNED_OUT({ L.agent.codexChatBackend.notSignedIn }),
    NOT_INSTALLED({ L.agent.codexChatBackend.notInstalled }),
    DISABLED({ L.agent.codexChatBackend.turnedOffOnTheServer }),
    OUTDATED({ L.agent.codexChatBackend.serverUpdateNeeded }),
    OFFLINE({ L.agent.codexChatBackend.serverOffline }),
    ERROR({ L.agent.codexChatBackend.error });
    val label: String get() = labelText()

    /** Sending a message cannot work in this state. */
    val isBlocking get() = this == NOT_INSTALLED || this == DISABLED || this == OUTDATED || this == OFFLINE || this == SIGNED_OUT
}

/** The signed-in account (`account/read`). */
data class CodexAccount(val type: String, val email: String?, val plan: String?)

/** One usage-limit window (`account/rateLimits/read`): share used, its length and when it resets (epoch seconds). */
data class CodexLimitWindow(val usedPercent: Double, val windowMinutes: Long?, val resetsAt: Long?)

data class CodexRateLimits(val primary: CodexLimitWindow?, val secondary: CodexLimitWindow?, val plan: String?)

/** Codex's last request in the chat, rather than the cumulative token counter for the whole session. */
data class CodexContextReading(val input: Long?, val cached: Long, val output: Long?, val used: Long, val limit: Long?) {
    val fraction: Double? get() = limit?.let { (used.toDouble() / it).coerceIn(0.0, 1.0) }
}

internal fun isCodexTokenUsageVerified(
    scope: ContextScope,
    start: ContextScope?,
    sourceModel: String?,
): Boolean = if (start != null) {
    start.copy(revision = scope.revision) == scope &&
        (sourceModel.isNullOrBlank() || sourceModel == scope.model)
} else {
    !sourceModel.isNullOrBlank() && sourceModel == scope.model
}

/** A sign-in in progress: open [url] (and type [code], for a device code sign-in). */
data class CodexLogin(val loginId: String, val url: String, val code: String?)

/**
 * Isolated companion settings for a dedicated Codex backend: an exact model id and a fixed permission mode.
 * The backend keeps its own choices in memory and never writes the shared CodexPreferences or global chat stores.
 */
data class CodexIsolation(
    val modelId: String,
    val permissionMode: String
)

/** A request Codex is waiting on: an approval or a question (answered through the bridge by [key]). */
data class CodexPending(
    val key: String,
    val method: String,
    val params: JsonObject,
    val threadId: String?,
    val turnId: String?,
    val itemId: String?
) {
    val isQuestion get() = method == "item/tool/requestUserInput"
}

/**
 * Codex chat backend. The bridge runs one `codex app-server` for every Codex chat (thread); this class lists threads
 * and reads their turns through it, follows its event stream (one WebSocket for all chats, replayed after a
 * reconnect), and starts turns, stops them, and answers approvals and questions. [CodexTranscript] turns the open
 * chat into the shared chat UI's messages.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class CodexChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: CodexPreferences,
    val client: CodexBridgeClient = CodexBridgeClient(),
    /** Model and effort picked in this backend become the defaults for new chats (false for Jarvis' own chats). */
    private val rememberChoices: Boolean = true,
    /** Codex's questions are answered empty at once (a chat nobody looks at: Jarvis asks through jarvis_ask instead). */
    private val skipQuestions: Boolean = false,
    /** Big tool outputs of a loaded history come as previews, read whole when their card is opened (the chat screen's chats only). */
    private val toolPreviews: Boolean = false,
    /**
     * Remote (Box) backend only: told (new thread id, replaced id?) once a thread exists on the Box (in
     * [remap]/[rekey] and when the server lists one), so the chat stays pinned to the Box under its real id.
     */
    private val onRemoteChatCreated: ((String, String?) -> Unit)? = null,
    /** Remote (Box) backend only: told a thread id once its deletion on the Box succeeded (drops the Box pin). */
    private val onRemoteChatDeleted: ((String) -> Unit)? = null,
    /** Companion isolation: exact model and fixed permission mode, no shared CodexPreferences writes. */
    private val isolation: CodexIsolation? = null
) : AgentChatBackend {

    private val isolatedModelId: String? get() = isolation?.modelId?.trim()?.takeIf { it.isNotEmpty() }
    private val isIsolated: Boolean get() = isolation != null

    override val kind = AgentKind.CODEX

    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())
    override val conversations: StateFlow<List<Conversation>> = _conversations.asStateFlow()
    override val currentConversation: StateFlow<Conversation?> = store.currentConversation.asStateFlow()
    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()
    private val _conversationError = MutableStateFlow<String?>(null)
    override val conversationError: StateFlow<String?> = _conversationError.asStateFlow()
    private val _isStreaming = MutableStateFlow(false)
    override val isStreaming: StateFlow<Boolean> = _isStreaming.asStateFlow()
    private val _isLoadingConversation = MutableStateFlow(false)
    override val isLoadingConversation: StateFlow<Boolean> = _isLoadingConversation.asStateFlow()

    /** A turn of the chat on screen is running (also while it waits for an approval). */
    override val isCurrentChatActivelyRunning: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _state = MutableStateFlow(CodexState.CHECKING)
    val state: StateFlow<CodexState> = _state.asStateFlow()

    /**
     * A Teams member's thread setup (set before its first message): [instructions] become the thread's developer
     * instructions; [config] (its own `mcp_servers.team` with approval mode "approve") is given on thread/start and again
     * by a thread/resume before every turn, because Codex keeps config overrides only while the thread is loaded.
     */
    data class TeamThreadSetup(val instructions: String, val config: JsonObject)

    @Volatile
    var teamSetup: TeamThreadSetup? = null

    // ---- custom providers (OpenAI Responses-compatible APIs; their models are "@provider/model")
    private val _providers = MutableStateFlow<List<CodexProvider>>(emptyList())
    val providers: StateFlow<List<CodexProvider>> = _providers.asStateFlow()
    private val _pendingProviderSwitch = MutableStateFlow<CodexProviderSwitch?>(null)
    /** A model of another provider was picked in a chat that already ran: the user is asked first. */
    val pendingProviderSwitch: StateFlow<CodexProviderSwitch?> = _pendingProviderSwitch.asStateFlow()

    /**
     * [state] as a chat sees it: signed out of ChatGPT is no obstacle when custom providers have models (the chat
     * screen lets you write; a ChatGPT model then answers with Codex's own sign-in error).
     */
    val chatState: StateFlow<CodexState> = combine(_state, _providers) { st, ps ->
        if (st == CodexState.SIGNED_OUT && ps.any { it.models.isNotEmpty() }) CodexState.READY else st
    }.stateIn(backendScope, SharingStarted.Eagerly, CodexState.CHECKING)
    private val _status = MutableStateFlow<CodexStatus?>(null)
    /** The bridge's last status answer (version, binary, error). */
    val status: StateFlow<CodexStatus?> = _status.asStateFlow()
    private val _account = MutableStateFlow<CodexAccount?>(null)
    val account: StateFlow<CodexAccount?> = _account.asStateFlow()
    private val _rateLimits = MutableStateFlow<CodexRateLimits?>(null)
    val rateLimits: StateFlow<CodexRateLimits?> = _rateLimits.asStateFlow()
    private val contextByThread = MutableStateFlow<Map<String, CodexContextReading>>(emptyMap())
    internal val contextFeed = ContextFeed<CodexContextReading>()
    private val verifiedAccount = MutableStateFlow<Pair<String, CodexAccount>?>(null)
    internal val contextAccount = verifiedAccount.asStateFlow()
    private fun contextHost() = contextTarget(if (client.remote) hostKey() else null)
    @Volatile private var turnContext: ContextScope? = null
    @Volatile private var lastContextTarget: String = contextHost()

    private fun resetContextState() {
        contextFeed.detach()
        turnContext = null
    }

    private fun syncContextTarget(target: String = contextHost()): Boolean {
        if (target == lastContextTarget) return false
        lastContextTarget = target
        verifiedAccount.value = null
        resetContextState()
        return true
    }

    internal fun contextScope(
        id: String, model: String = selectedModelId.value, verified: Pair<String, CodexAccount>? = verifiedAccount.value,
        rows: List<ChatMessage> = messages.value,
    ): ContextScope {
        val target = contextHost()
        val owner = verified?.takeIf { it.first == target }?.second
        val email = owner?.email?.trim()?.lowercase().orEmpty()
        val accountId = if (email.isBlank() || codexProviderOf(model).isNotEmpty() || isIsolated) ""
            else "${owner?.type}:$email"
        return ContextScope(AgentKind.CODEX, accountId, target,
            id, model, contextRevision(id, rows))
    }
    val contextReading: StateFlow<CodexContextReading?> = combine(contextByThread, currentConversation) { readings, chat ->
        chat?.takeIf { it.agent == AgentKind.CODEX }?.let { readings[it.id] }
    }.stateIn(backendScope, SharingStarted.Eagerly, null)
    private val _login = MutableStateFlow<CodexLogin?>(null)
    /** The sign-in in progress, if any. */
    val login: StateFlow<CodexLogin?> = _login.asStateFlow()

    /** Bumped by every login start/cancel so a late startLogin response cannot resurrect a cancelled sign-in. */
    @Volatile private var loginGeneration = 0

    private val _loginError = MutableStateFlow<String?>(null)
    /** Why the current/last sign-in failed or expired; cleared when a sign-in starts or is cancelled. */
    val loginError: StateFlow<String?> = _loginError.asStateFlow()

    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    private val _modelsError = MutableStateFlow<String?>(null)
    val modelsError: StateFlow<String?> = _modelsError.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()
    private val _selectedModelId = MutableStateFlow(isolatedModelId ?: prefs.model.value)
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    /**
     * Companion isolation: true once the fixed model is selected and present in the loaded model list.
     * Ordinary chats (no isolation) are always ready.
     */
    val modelReady: StateFlow<Boolean> =
        combine(_selectedModelId, _availableModels) { selected, models ->
            val fixed = isolatedModelId
            fixed == null || (selected == fixed && models.any { it.id == fixed })
        }.stateIn(backendScope, SharingStarted.Eagerly, !isIsolated)
    init {
        if (!isIsolated) threadPrefs = prefs
    }

    private val _efforts = MutableStateFlow<List<String>>(emptyList())
    /** Reasoning efforts the selected model supports. */
    val efforts: StateFlow<List<String>> = _efforts.asStateFlow()
    private val _effort = MutableStateFlow(if (isIsolated) "" else prefs.effort.value)
    /** Reasoning effort of the chat on screen. */
    val effort: StateFlow<String> = _effort.asStateFlow()
    private val isolatedPermissionMode = isolation?.let { MutableStateFlow(it.permissionMode) }
    override val permissionMode: StateFlow<String> = isolatedPermissionMode ?: prefs.permissionMode

    private val _pendingApprovals = MutableStateFlow<List<CodexPending>>(emptyList())
    /** Approvals the chat on screen waits on (questions are shown in the chat instead). */
    val pendingApprovals: StateFlow<List<CodexPending>> = _pendingApprovals.asStateFlow()

    private val _pendingQuestions = MutableStateFlow<List<CodexPending>>(emptyList())
    /** Pending user-input requests of the chat on screen (the Codex question cards). */
    val pendingQuestions: StateFlow<List<CodexPending>> = _pendingQuestions.asStateFlow()

    private val _activeTurnId = MutableStateFlow<String?>(null)
    /** The running turn's id of the chat on screen, or null when no turn is running. */
    val activeTurnId: StateFlow<String?> = _activeTurnId.asStateFlow()

    /**
     * The chat on screen as one state: a pending request wins, then the running turn.
     */
    override val activity: StateFlow<ChatActivity> =
        combine(_isStreaming, _pendingApprovals, _pendingQuestions) { streaming, approvals, questions ->
            ChatActivity.of(streaming, approval = approvals.isNotEmpty(), question = questions.isNotEmpty())
        }.stateIn(backendScope, SharingStarted.Eagerly, ChatActivity.IDLE)

    private val _queuedMessages = MutableStateFlow<List<QueuedMessage>>(emptyList())
    /** Messages queued in Codex for the chat on screen (they run after the current turn). */
    override val queuedMessages: StateFlow<List<QueuedMessage>> = _queuedMessages.asStateFlow()

    private val _planMode = MutableStateFlow(false)
    /** Plan mode: Codex explores and proposes a plan (it may ask questions) instead of changing anything. */
    override val planMode: StateFlow<Boolean> = _planMode.asStateFlow()
    private val _lastPlan = MutableStateFlow<String?>(null)
    /** The plan of the chat's newest finished turn (plan mode), offered for implementing. */
    val lastPlan: StateFlow<String?> = _lastPlan.asStateFlow()

    private val _slashCommands = MutableStateFlow(BUILTIN_COMMANDS)
    /** Codex's commands and the skills it has, for the "/" menu of a Codex chat. */
    val slashCommands: StateFlow<List<ai.antigem.data.remote.SlashCommandItem>> = _slashCommands.asStateFlow()
    // skill name → SKILL.md path (a "/name" message is sent as that skill)
    @Volatile private var skillPaths: Map<String, String> = emptyMap()

    private val _notice = MutableStateFlow<String?>(null)
    /** Retry / reroute notice of the chat on screen. */
    val notice: StateFlow<String?> = _notice.asStateFlow()

    private val _cliJob = MutableStateFlow<CodexCliJob?>(null)
    /** The last install / update of Codex started from the app. */
    val cliJob: StateFlow<CodexCliJob?> = _cliJob.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toasts: SharedFlow<String> = _toasts
    private val _configWarnings = MutableStateFlow<List<String>>(emptyList())
    val configWarnings: StateFlow<List<String>> = _configWarnings.asStateFlow()

    /** Called after each finished turn of the chat on screen. */
    var onTurnFinished: () -> Unit = {}

    // ---- below: only touched on [worker]
    private val worker = Dispatchers.Default.limitedParallelism(1)
    private var transcript = CodexTranscript()
    /**
     * Live copies of chats that are not on screen but in the middle of a reply (left while it ran, or a reply that
     * started after leaving): Codex saves the answer only when it is finished, so coming back merges this in.
     */
    private val shadows = HashMap<String, CodexTranscript>()
    /** Async question cards dismissed per chat (and their answers): an idle chat reopened keeps them closed. */
    private val questionStates = LinkedHashMap<String, CodexTranscript.QuestionState>()
    /** Chats this backend sent a message to (their replies get a live copy when they run while not on screen). */
    private val sentTo = HashSet<String>()
    /** The chat's history is loading: nothing half loaded goes on screen meanwhile. */
    private var loadingHistory = false
    @Volatile private var attachedId: String? = null
    /** The box and attachment generation the open Box chat belongs to: a late answer from another box is dropped. */
    private val boxScope = CloudBoxScopeTracker {
        CloudCooldownTracker.canonicalKeyFor(DshPreferences.remoteSnapshot().first)
    }
    @Volatile private var attachedScope: CloudBoxScope? = null
    /** Chats whose last full load stopped at its page limit: their older turns are not in the chat (the prompt list says so). */
    private val olderNotLoaded: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    /** Whether the chat [id] has older turns than the ones loaded (read by the prompt list when it opens). */
    override fun hasOlderHistory(id: String): Boolean = id in olderNotLoaded

    /** About how many chars of a chat's newest turns are loaded (absent: [PAGE_CHARS]); [loadOlder] raises it. */
    private val charsWanted = java.util.concurrent.ConcurrentHashMap<String, Int>()
    /**
     * About how many chars the last full load of a chat brought: [loadOlder] wants more than that. A target grown by a
     * fixed step from the start never got past a newest turn bigger than it (the first request alone passed the target
     * every time, so no older page was ever asked for).
     */
    private val charsLoaded = java.util.concurrent.ConcurrentHashMap<String, Int>()
    @Volatile private var loadingOlder = false

    override fun trimToNewest() {
        val id = wantedId ?: return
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

    /** Cards whose full item is being read (each once at a time). */
    private val detailsLoading: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

    override fun requestToolDetail(toolCall: ToolCall) {
        if (!toolPreviews || !toolCall.detailPending) return
        val id = wantedId ?: return
        if (!detailsLoading.add(toolCall.id)) return
        backendScope.launch(worker) {
            try {
                if (attachedId != id) return@launch
                val (turnId, itemId) = transcript.itemOf(toolCall.id) ?: return@launch
                // the turn's items in full (Codex's own call; no preview), up to the one opened
                var cursor: String? = null
                var pages = 0
                do {
                    val page = client.rpc("thread/items/list", buildJsonObject {
                        put("threadId", id); put("turnId", turnId); put("limit", 50)
                        cursor?.let { put("cursor", it) }
                    }).getOrNull()?.obj() ?: return@launch
                    val full = page.a("data").orEmpty().mapNotNull { it.obj()?.o("item") }.firstOrNull { it.str("id") == itemId }
                    if (full != null) {
                        if (attachedId == id && transcript.applyFullItem(turnId, full)) emitNow()
                        return@launch
                    }
                    cursor = page.str("nextCursor")
                } while (cursor != null && ++pages < 20)
            } finally {
                detailsLoading.remove(toolCall.id)
            }
        }
    }

    override fun loadOlder() {
        val id = wantedId ?: return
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
    /**
     * The chat the screen asked for last, set at once on the caller's thread. The worker catches up later: a slower load
     * of a chat opened before must not show its result (or end the loading state) for the chat opened after it.
     */
    @Volatile private var wantedId: String? = null
    /** Threads that exist in Codex (a new chat exists only in the app until its first message). */
    private val created = HashSet<String>()
    private val running = HashSet<String>()
    private val localConversations = LinkedHashMap<String, Conversation>()
    private val pendingAll = LinkedHashMap<String, CodexPending>()
    /** Snapshot of [pendingAll] and the running turn, published for exact companion dispatch checks. */
    @Volatile private var pendingSnapshot: List<CodexPending> = emptyList()
    @Volatile private var activeTurnSnapshot: String? = null
    private val pendingDispatchLock = Any()
    /** Requests already accepted for dispatch but not yet removed from [pendingAll]. */
    private val claimedPending = HashMap<String, CodexPending>()
    private var lastServerList: List<Conversation> = emptyList()
    private val deleteGeneration = java.util.concurrent.atomic.AtomicLong(0)
    /** The chats each conversation spawned: thread/list returns them only when the call names their parent. */
    private val subagentChats = java.util.concurrent.ConcurrentHashMap<String, List<Conversation>>()
    /** Last bridge event sequence number seen (-1: none yet). */
    private var lastSeq = -1L
    // when each chat's turn started (System.nanoTime), by chat id: a chat opened later reads its own, not another's
    private val turnStartedAt = HashMap<String, Long>()
    private var loopJob: Job? = null
    private var eventsJob: Job? = null
    private var emitJob: Job? = null
    private var refreshJob: Job? = null
    // reasoning efforts per model id, and each model's default
    @Volatile private var modelEfforts: Map<String, List<String>> = emptyMap()
    @Volatile private var modelDefaultEffort: Map<String, String> = emptyMap()
    // Codex's own models (model/list); [publishModels] adds the custom providers' after them
    @Volatile private var officialModels: List<AiModel> = emptyList()
    @Volatile private var officialEfforts: Map<String, List<String>> = emptyMap()
    @Volatile private var officialDefaultEffort: Map<String, String> = emptyMap()
    @Volatile private var officialError: String? = null
    // model/list answered once: before that the picked model is not judged (only the providers' models are known)
    @Volatile private var officialLoaded = false

    // ------------------------------------------------------------------ lifecycle

    /** Codex is enabled: check the server, load account, models and chats, follow the event stream. */
    override fun start() {
        if (loopJob?.isActive == true) return
        loopJob = backendScope.launch {
            refreshStatus()
            refreshProviders()
            if (_state.value == CodexState.READY || _state.value == CodexState.SIGNED_OUT) refreshModels()
            if (_state.value == CodexState.READY) refreshSkills()
            while (isActive) {
                refreshThreads()
                delay(if (_state.value == CodexState.READY) 60_000 else 15_000)
                if (_state.value != CodexState.READY) refreshStatus()
            }
        }
        eventsJob = backendScope.launch(worker) {
            var backoff = 1_000L
            while (isActive) {
                var off = false
                client.events(if (lastSeq >= 0) lastSeq + 1 else -1).collect { ev ->
                    when (ev) {
                        is CodexSocketEvent.Opened -> {
                            syncContextTarget()
                            backoff = 1_000L
                        }
                        is CodexSocketEvent.Frame -> handleFrame(ev.frame)
                        is CodexSocketEvent.Closed -> {
                            resetContextState()
                            if (ev.disabled) { _state.value = CodexState.DISABLED; off = true }
                            if (ev.outdated) { _state.value = CodexState.OUTDATED; off = true }
                            if (off) verifiedAccount.value = null else syncContextTarget()
                            if (!off && _state.value == CodexState.READY) {
                                // the stream dropped (bridge stopped?): READY is never re-checked otherwise, so the dot stayed green
                                backendScope.launch(worker) { if (_state.value == CodexState.READY) refreshStatus() }
                            }
                        }
                    }
                }
                delay(if (off) 60_000 else backoff)
                backoff = (backoff * 2).coerceAtMost(15_000L)
            }
        }
    }

    /** Codex was turned off: stop everything and forget its chats. */
    override fun stop() {
        loopJob?.cancel(); loopJob = null
        eventsJob?.cancel(); eventsJob = null
        verifiedAccount.value = null
        resetContextState()
        detach()
        _conversations.value = emptyList()
        backendScope.launch(worker) { localConversations.clear() }
    }

    /** Leaves the chat on screen (another agent's chat opens). */
    override fun detach() {
        wantedId = null
        resetContextState()
        _isStreaming.value = false
        _isLoadingConversation.value = false
        _pendingApprovals.value = emptyList()
        _pendingQuestions.value = emptyList()
        _queuedMessages.value = emptyList()
        _notice.value = null
        backendScope.launch(worker) {
            switchTo(null)
            _messages.value = emptyList()
        }
    }

    /** The snapshot cache key of a Box (remote) chat; null on this phone's own chats. */
    private fun snapshotKey(boxKey: String, id: String): String? =
        if (!client.remote) null else CloudSnapshotCache.key(boxKey, "codex", id)

    /** The box this backend's remote client talks to now. */
    private fun hostKey(): String = CloudCooldownTracker.canonicalKeyFor(DshPreferences.remoteSnapshot().first)

    override fun retryConnections() {
        syncContextTarget()
        resetContextState()
        // a redial (or a box switch) opens a new generation: answers of the old requests are dropped
        backendScope.launch(worker) {
            resetContextState()
            if (client.remote) attachedId?.let { attachedScope = boxScope.attach() }
        }
        backendScope.launch {
            refreshStatus(showProgress = true)
            refreshProviders()
            refreshModels()
            refreshThreads()
        }
    }

    override fun onAppForegrounded() {
        backendScope.launch {
            if (_state.value != CodexState.READY) refreshStatus()
            refreshThreads()
            backendScope.launch(worker) { attachedId?.takeIf { it in created }?.let { reload(it, latestOnly = true) } }
        }
    }

    /**
     * Asks the bridge whether Codex is there and signed in. An unreachable bridge right after the app starts keeps
     * "Checking…" and is asked again every 2 s (the local server is still coming up).
     */
    suspend fun refreshStatus(showProgress: Boolean = false) {
        val target = contextHost()
        syncContextTarget(target)
        if (showProgress && _state.value != CodexState.READY) _state.value = CodexState.CHECKING
        var result = client.status()
        while (result.exceptionOrNull()?.isBridgeUnreachable() == true &&
            ai.antigem.data.agent.claude.BridgeStartup.isStartingUp()
        ) {
            if (_state.value != CodexState.READY) _state.value = CodexState.CHECKING
            delay(2_000)
            result = client.status()
        }
        if (target != contextHost()) {
            syncContextTarget()
            return
        }
        if (result.isSuccess) ai.antigem.data.agent.claude.BridgeStartup.markReached()
        result
            .onSuccess { st ->
                _status.value = st
                if (!st.installed) {
                    verifiedAccount.value = null
                    resetContextState()
                    _state.value = CodexState.NOT_INSTALLED
                    return
                }
                refreshAccount()
            }
            .onFailure { e ->
                verifiedAccount.value = null
                resetContextState()
                _state.value = when {
                    e is CodexUnavailableException && e.disabled -> CodexState.DISABLED
                    e is CodexUnavailableException && e.outdated -> CodexState.OUTDATED
                    e is java.io.IOException -> CodexState.OFFLINE
                    else -> CodexState.ERROR
                }
                _status.value = CodexStatus(error = e.message)
            }
    }

    /** Reads the account (starts Codex on the server if needed); READY or SIGNED_OUT. */
    suspend fun refreshAccount() {
        val target = contextHost()
        syncContextTarget(target)
        val previous = verifiedAccount.value
        client.rpc("account/read", buildJsonObject { put("refreshToken", false) })
            .onSuccess { res ->
                val currentTarget = contextHost()
                if (target != currentTarget) {
                    syncContextTarget(currentTarget)
                    return@onSuccess
                }
                val o = res.obj()
                val acc = o.o("account")
                val nextAccount = acc?.let { CodexAccount(it.str("type").orEmpty(), it.str("email"), it.str("planType")) }
                val nextVerified = nextAccount?.let { target to it }
                _account.value = nextAccount
                verifiedAccount.value = nextVerified
                if (nextVerified != previous || nextVerified == null) resetContextState()
                val needsAuth = o?.get("requiresOpenaiAuth")?.toString() == "true"
                val wasReady = _state.value == CodexState.READY
                _state.value = if (acc == null && needsAuth) CodexState.SIGNED_OUT else CodexState.READY
                // just came back: load the models (and the effort list the picker reads) as opening it would
                if (!wasReady && _state.value == CodexState.READY) refreshModels()
                if (acc != null) refreshRateLimits()
            }
            .onFailure { e ->
                val currentTarget = contextHost()
                if (target != currentTarget) {
                    syncContextTarget(currentTarget)
                    return@onFailure
                }
                verifiedAccount.value = null
                resetContextState()
                // Codex did not start (or answer): the status shows why
                _state.value = CodexState.ERROR
                _status.value = (_status.value ?: CodexStatus()).copy(error = e.message)
            }
    }

    private var limitsJob: Job? = null

    /** Reads the usage limits again shortly (a burst of finished turns asks once). */
    private fun refreshRateLimitsSoon() {
        if (limitsJob?.isActive == true) return
        limitsJob = backendScope.launch {
            delay(1_500)
            refreshRateLimits()
        }
    }

    suspend fun refreshRateLimits() {
        client.rpc("account/rateLimits/read").onSuccess { res -> _rateLimits.value = limitsOf(res.obj().o("rateLimits")) }
    }

    private fun limitsOf(o: JsonObject?): CodexRateLimits? {
        if (o == null) return null
        fun window(w: JsonObject?) = w?.let { CodexLimitWindow(it.dbl("usedPercent") ?: 0.0, it.long("windowDurationMins"), it.long("resetsAt")) }
        return CodexRateLimits(window(o.o("primary")), window(o.o("secondary")), o.str("planType"))
    }

    /** Installs ([action] "install") or updates ("update") Codex on the server and follows the job's log. */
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
                                _toasts.tryEmit(if (ok) "Codex ${if (action == "install") "installed" else "is up to date"}" else "Codex $action failed")
                                refreshStatus()
                                if (ok) {
                                    refreshModels()
                                    refreshThreads()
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

    fun restartServer(onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            resetContextState()
            val r = client.restart()
            refreshStatus()
            refreshModels()
            onDone(r.exceptionOrNull()?.message)
        }
    }

    /** Stops Codex; it stays stopped (also across restarts) until the user starts it. */
    fun stopServer(onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            resetContextState()
            val r = client.stop()
            refreshStatus()
            onDone(r.exceptionOrNull()?.message)
        }
    }

    // ------------------------------------------------------------------ account

    /**
     * Starts a ChatGPT sign-in. [deviceCode]: a code to type on any device (works with a remote server too);
     * otherwise a browser sign-in that comes back to Codex on this device (local server only).
     */
    fun startLogin(deviceCode: Boolean) {
        val generation = ++loginGeneration
        _loginError.value = null
        backendScope.launch {
            val params = buildJsonObject { put("type", if (deviceCode) "chatgptDeviceCode" else "chatgpt") }
            client.rpc("account/login/start", params)
                .onSuccess { res ->
                    val o = res.obj()
                    val id = o.str("loginId") ?: return@onSuccess
                    val url = o.str("verificationUrl") ?: o.str("authUrl") ?: return@onSuccess
                    if (generation == loginGeneration) _login.value = CodexLogin(id, url, o.str("userCode"))
                }
                .onFailure {
                    if (generation == loginGeneration) _loginError.value = it.message ?: "Sign-in failed"
                    _toasts.tryEmit("Could not start the sign-in: ${it.message}")
                }
        }
    }

    fun cancelLogin() {
        // safe unconditionally: bumping the generation also drops a startLogin response still in flight
        loginGeneration++
        _loginError.value = null
        val l = _login.value ?: return
        _login.value = null
        backendScope.launch { client.rpc("account/login/cancel", buildJsonObject { put("loginId", l.loginId) }) }
    }

    fun logout() {
        backendScope.launch {
            client.rpc("account/logout")
                .onSuccess {
                    verifiedAccount.value = null
                    resetContextState()
                    refreshAccount()
                }
                .onFailure { _toasts.tryEmit("Could not sign out: ${it.message}") }
        }
    }

    // ------------------------------------------------------------------ models, threads

    fun refreshModels() {
        _modelsError.value = null
        backendScope.launch {
            _isRefreshingModels.value = true
            try {
                client.rpc("model/list", buildJsonObject { put("limit", 100) })
                    .onSuccess { res ->
                        allModelIds = res.obj().a("data").orEmpty().mapNotNull { it.obj().str("id") }.toSet()
                        val raw = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.filter { it.str("hidden") != "true" }
                        officialEfforts = raw.associate { m ->
                            m.str("id").orEmpty() to m.a("supportedReasoningEfforts").orEmpty().mapNotNull { it.obj().str("reasoningEffort") }
                        }
                        officialDefaultEffort = raw.associate { m -> m.str("id").orEmpty() to m.str("defaultReasoningEffort").orEmpty() }
                        val list = raw.map { m ->
                            val id = m.str("id").orEmpty()
                            AiModel(
                                id = id,
                                displayName = m.str("displayName")?.ifBlank { null } ?: id,
                                family = ModelFamily.OTHER,
                                supportsThinking = true,
                                description = m.str("description").orEmpty(),
                                isDefault = m.str("isDefault") == "true",
                                key = id,
                                baseName = "OpenAI"
                            )
                        }
                        officialModels = list
                        officialError = if (list.isEmpty()) L.agent.codexChatBackend.noModelsSignInToCodex else null
                        officialLoaded = true
                        publishModels()
                    }
                    .onFailure {
                        officialError = it.message
                        officialLoaded = true
                        publishModels()
                    }
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    /** Codex's own models, then every custom provider's ("@provider/model", described by the provider's name). */
    @Synchronized
    private fun publishModels() {
        val custom = _providers.value.flatMap { p ->
            p.models.map { m ->
                val ref = "@${p.id}/${m.id}"
                AiModel(
                    id = ref,
                    displayName = m.name?.takeIf { it.isNotBlank() } ?: m.id,
                    family = ModelFamily.OTHER,
                    supportsThinking = m.efforts.isNotEmpty(),
                    description = listOfNotNull(p.name, m.sizeLabel(p)).joinToString(" · "),
                    key = ref,
                    baseName = p.name,
                    supportsImages = m.images
                )
            }
        }
        val customEfforts = _providers.value.flatMap { p -> p.models.map { "@${p.id}/${it.id}" to it.efforts } }.toMap()
        val customDefaults = _providers.value.flatMap { p -> p.models.map { "@${p.id}/${it.id}" to it.default_effort } }.toMap()
        modelEfforts = officialEfforts + customEfforts
        modelDefaultEffort = officialDefaultEffort + customDefaults
        val list = officialModels + custom
        _availableModels.value = list
        _modelsError.value = if (list.isEmpty() && officialLoaded) officialError ?: L.agent.codexChatBackend.noModelsSignInToCodex else null
        if (list.isEmpty() || !officialLoaded) {
            syncEfforts()
            return
        }
        val cur = _selectedModelId.value
        if (isolation == null && (cur.isBlank() || list.none { it.id == cur })) {
            val conv = store.currentConversation.value
            if (conv?.agent != AgentKind.CODEX || conv.id !in createdSnapshot()) {
                _selectedModelId.value = prefs.model.value.takeIf { p -> list.any { it.id == p } }
                    ?: list.firstOrNull { it.isDefault }?.id ?: list.firstOrNull()?.id.orEmpty()
            }
        }
        syncEfforts()
    }

    /** Reads the custom providers from the bridge (the model picker shows their models). */
    suspend fun refreshProviders() {
        client.providers().onSuccess { resp ->
            if (!resp.success) return@onSuccess
            _providers.value = resp.providers
            publishModels()
        }.onFailure { Log.w(TAG, "providers failed: ${it.message}") }
    }

    /** Readable name of a model id, with the provider for a custom one ("GLM 5.3 · Sail"). */
    fun modelLabel(modelId: String): String {
        val provider = codexProviderOf(modelId)
        val model = _availableModels.value.find { it.id == modelId }
        if (provider.isEmpty()) return model?.displayName ?: modelId.ifBlank { "Codex" }
        val providerName = _providers.value.find { it.id == provider }?.name ?: provider
        return (model?.displayName ?: codexRawModel(modelId)) + " · " + providerName
    }

    /** Adds or updates [provider]; [onDone] gets the error, or null when it was saved. */
    fun saveProvider(provider: CodexProvider, onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            val err = client.saveProvider(provider).fold({ if (it.success) null else it.error ?: L.codex.providers.theServerRefused }, { it.message ?: L.codex.providers.failed })
            if (err == null) refreshProviders()
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(err) }
        }
    }

    fun deleteProvider(id: String, onDone: (String?) -> Unit = {}) {
        backendScope.launch {
            val err = client.deleteProvider(id).exceptionOrNull()?.message
            refreshProviders()
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(err) }
        }
    }

    fun testProvider(provider: CodexProvider, model: String, onDone: (CodexProviderTestResult) -> Unit) {
        backendScope.launch {
            val res = client.testProvider(provider, model).getOrElse { CodexProviderTestResult(error = it.message ?: L.codex.providers.failed) }
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    fun fetchProviderModels(provider: CodexProvider, onDone: (CodexFetchModelsResponse) -> Unit) {
        backendScope.launch {
            val res = client.fetchProviderModels(provider).getOrElse { CodexFetchModelsResponse(error = it.message ?: L.codex.providers.failed) }
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    /** Copies config.toml's provider [id] in (see the bridge); [onDone] gets the answer. */
    fun importConfigProvider(id: String, chatgptDefault: Boolean, onDone: (CodexProviderResponse) -> Unit) {
        backendScope.launch {
            val res = client.importConfigProvider(id, chatgptDefault).getOrElse { CodexProviderResponse(error = it.message ?: L.codex.providers.failed) }
            refreshProviders()
            // the ChatGPT login may be Codex's default again: its models and account
            if (chatgptDefault && res.success) {
                refreshAccount()
                refreshModels()
            }
            kotlinx.coroutines.withContext(Dispatchers.Main) { onDone(res) }
        }
    }

    /** The default effort set for custom model [modelId] on its provider page; null for Codex's own models or none set. */
    private fun customDefaultEffort(modelId: String): String? =
        if (codexProviderOf(modelId).isEmpty()) null else modelDefaultEffort[modelId]?.takeIf { it.isNotBlank() }

    /** The effort list of the selected model; an effort it does not support falls back to its default. */
    private fun syncEfforts() {
        val model = _selectedModelId.value
        val supported = modelEfforts[model]
        val list = supported.orEmpty()
        _efforts.value = list
        if (supported != null && list.isEmpty()) {
            _effort.value = ""
        } else if (list.isNotEmpty() && _effort.value !in list) {
            _effort.value = if (isIsolated) {
                modelDefaultEffort[model]?.takeIf { it.isNotBlank() } ?: list.first()
            } else {
                prefs.effort.value.takeIf { it in list } ?: modelDefaultEffort[model]?.takeIf { it.isNotBlank() } ?: list.first()
            }
        }
    }

    private fun createdSnapshot(): Set<String> = synchronized(created) { created.toSet() }

    override suspend fun refreshThreads() {
        val gen = deleteGeneration.get()
        val base = listOf("cli", "vscode", "exec", "appServer")
        // subAgentThreadSpawn: agents a chat spawned, nested under it in the sidebar (review / compact threads stay out).
        // A Codex that does not know that kind yet gets the old list.
        var sources = buildJsonArray { (base + "subAgentThreadSpawn").forEach { add(JsonPrimitive(it)) } }
        fun listCall(src: kotlinx.serialization.json.JsonArray) = buildJsonObject {
            put("limit", 100); put("sortKey", "updated_at"); put("sourceKinds", src)
        }
        val res = client.rpc("thread/list", listCall(sources)).getOrNull() ?: run {
            sources = buildJsonArray { base.forEach { add(JsonPrimitive(it)) } }
            client.rpc("thread/list", listCall(sources)).getOrElse { return }
        }
        val archived = client.rpc("thread/list", buildJsonObject {
            put("limit", 50); put("sortKey", "updated_at"); put("archived", true); put("sourceKinds", sources)
        }).getOrNull()
        val list = res.obj().a("data").orEmpty().mapNotNull { conversationOf(it.obj(), false) } +
            archived.obj().a("data").orEmpty().mapNotNull { conversationOf(it.obj(), true) }
        // spawned agents are left out of thread/list unless the call names their parent: ask for the open chat's,
        // keep the ones already found for other chats, and drop the ones whose parent is gone
        val openParentId = store.currentConversation.value?.id
        val fetchedSubs = openParentId?.let { fetchSubagents(it) }
        val topIds = list.map { it.id }.toSet()
        val active = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.filter { it.o("status").str("type") == "active" }.mapNotNull { it.str("id") }
        backendScope.launch(worker) {
            if (gen != deleteGeneration.get()) return@launch
            if (openParentId != null && fetchedSubs != null) {
                synchronized(created) { fetchedSubs.forEach { created.add(it.id) } }
                subagentChats[openParentId] = fetchedSubs
            }
            subagentChats.keys.retainAll(topIds)
            synchronized(created) { list.forEach { created.add(it.id) } }
            running.removeAll { it !in active && list.any { c -> c.id == it } }
            running.addAll(active)
            localConversations.keys.removeAll(topIds)
            publishConversations(list)
        }
    }

    /** The chats [parentId] spawned, stored for [publishConversations]; thread/list only returns them by parent. */
    private suspend fun fetchSubagents(parentId: String): List<Conversation>? {
        // Codex only knows thread ids: a cross-harness parent (an OpenCode ses_ id, a temporary codex-new- chat)
        // makes thread/list reject parentThreadId with -32600, so only a real UUID is asked about.
        val threadId = if (parentId.startsWith("urn:uuid:", ignoreCase = true)) parentId.substring(9) else parentId
        if (!THREAD_ID.matches(threadId)) return null
        val data = client.rpc("thread/list", buildJsonObject {
            put("limit", 100); put("sortKey", "updated_at"); put("parentThreadId", threadId)
        }).getOrNull()?.obj()?.a("data") ?: return null
        return data.mapNotNull { conversationOf(it.obj(), false) }
    }

    private fun publishConversations(serverList: List<Conversation>? = null) {
        if (serverList != null) lastServerList = serverList
        // spawned agents are not in the server's own list: they are kept beside it and nested under their parent
        val listed = lastServerList + subagentChats.values.flatten()
        // a new chat is local until Codex lists it: it is running too while its first reply runs
        val merged = (localConversations.values.map { c -> c.copy(isRunning = c.id in running) } + listed.map { c -> c.copy(isRunning = c.id in running) })
            .distinctBy { it.id }
            .sortedByDescending { it.updatedAt }
        // a Box backend: every thread it lists (spawned subagents included) is a Box chat, pinned before
        // the list is published so opening any of them stays on this backend (temporary ids excluded: the
        // real thread id pins them in remap)
        onRemoteChatCreated?.let { register ->
            merged.forEach { if (!it.id.startsWith("codex-new-")) register(it.id, null) }
        }
        _conversations.value = merged
    }

    private fun conversationOf(t: JsonObject?, archived: Boolean): Conversation? {
        val id = t.str("id") ?: return null
        if (!isIsolated) ai.antigem.data.agent.HiddenChats.recognizeCodexThread(id, t.str("preview"))
        val cwd = t.str("cwd").orEmpty()
        // the preview is the first message as sent: its hidden blocks (even cut off) never become the title
        val title = t.str("name")?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it) }?.takeIf { it.isNotBlank() }
            ?: t.str("preview")?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it) }?.lines()?.firstOrNull { it.isNotBlank() }?.trim()?.let { if (it.length > 60) it.take(60) + "…" else it }
            ?: "New Chat"
        // a spawned sub-agent: {"source": {"subAgent": {"thread_spawn": {parent_thread_id, depth, agent_nickname, agent_role}}}}
        val spawn = t.o("source").o("subAgent").o("thread_spawn")
        val parent = (t.str("parentThreadId") ?: spawn.str("parent_thread_id"))?.takeIf { it.isNotBlank() }
        return Conversation(
            id = id,
            title = title,
            modelId = t.str("model").orEmpty(),
            sessionId = id,
            createdAt = (t.long("createdAt") ?: 0L) * 1000,
            updatedAt = (t.long("updatedAt") ?: t.long("createdAt") ?: 0L) * 1000,
            isRunning = t.o("status").str("type") == "active",
            workspaceUri = if (cwd.isBlank()) "" else "file://$cwd",
            parentConversationId = parent,
            subagentRole = if (parent == null) null else (t.str("agentNickname") ?: spawn.str("agent_nickname") ?: t.str("agentRole") ?: spawn.str("agent_role")),
            subagentTypeName = if (parent == null) null else (t.str("agentRole") ?: spawn.str("agent_role")),
            nestingDepth = (spawn.long("depth") ?: 0L).toInt(),
            agent = AgentKind.CODEX,
            archived = archived
        )
    }

    // ------------------------------------------------------------------ AgentChatBackend

    override fun startNewChat() {
        val id = "codex-new-" + UUID.randomUUID()
        _selectedModelId.value = isolatedModelId
            ?: prefs.model.value.takeIf { p -> _availableModels.value.any { it.id == p } }
                ?: _availableModels.value.firstOrNull { it.isDefault }?.id ?: _selectedModelId.value
        _effort.value = if (isIsolated) "" else customDefaultEffort(_selectedModelId.value) ?: prefs.effort.value
        syncEfforts()
        store.currentConversation.value = Conversation(
            id = id, title = "New Chat", modelId = _selectedModelId.value, sessionId = id,
            workspaceUri = defaultWorkspaceUri(), agent = AgentKind.CODEX
        )
        _planMode.value = false
        wantedId = id
        _conversationError.value = null
        _isLoadingConversation.value = false
        _isStreaming.value = false
        _pendingApprovals.value = emptyList()
        _pendingQuestions.value = emptyList()
        _queuedMessages.value = emptyList()
        _notice.value = null
        backendScope.launch(worker) {
            switchTo(id)
            emitNow()
        }
    }

    /** The folder of the fresh chat (nothing sent yet). */
    override fun setWorkspaceOfNewChat(path: String) {
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.CODEX || conv.id in createdSnapshot() || path.isBlank()) return
        store.currentConversation.value = conv.copy(workspaceUri = if (path.startsWith("file://")) path else "file://$path")
    }

    override fun selectConversation(id: String) {
        if (!isIsolated && !id.startsWith("codex-new-")) onRemoteChatCreated?.invoke(id, null)
        val conv = _conversations.value.find { it.id == id }
            ?: Conversation(id = id, title = L.agent.codexChatBackend.codexChat, sessionId = id, agent = AgentKind.CODEX)
        store.currentConversation.value = conv
        if (conv.modelId.isNotBlank()) _selectedModelId.value = conv.modelId
        // the mode saved for this thread (chat_mode off-screen, or Codex's own app): it applies to its next turn
        _planMode.value = if (isIsolated) false else prefs.planModeOf(id) ?: false
        savedEffort(id)?.let { _effort.value = it }
        syncEfforts()
        wantedId = id
        // opened again: its newest turns only, as on a first open
        charsWanted.remove(id)
        charsLoaded.remove(id)
        _conversationError.value = null
        _isLoadingConversation.value = true
        _pendingApprovals.value = emptyList()
        _pendingQuestions.value = emptyList()
        _queuedMessages.value = emptyList()
        _notice.value = null
        _messages.value = snapshotKey(hostKey(), id)?.let { CloudSnapshotCache.get(it)?.messages }.orEmpty()
        backendScope.launch(worker) {
            // another chat was opened meanwhile: this one's load is no longer wanted
            if (wantedId != id) return@launch
            // a chat left in the middle of a reply comes back with what was streamed meanwhile
            switchTo(id)
            // its spawned agents are not in the server's list: fetch them so the sidebar nests them under it
            val subGen = deleteGeneration.get()
            fetchSubagents(id)?.let { subs ->
                if (subGen == deleteGeneration.get()) {
                    synchronized(created) { subs.forEach { created.add(it.id) } }
                    subagentChats[id] = subs
                }
            }
            publishConversations()
            if (id.startsWith("codex-new-")) {
                emitNow()
            } else {
                synchronized(created) { created.add(id) }
                loadingHistory = true
                try {
                    reload(id, restoreChoices = true)
                } finally {
                    loadingHistory = false
                }
                emitNow()
            }
            if (wantedId == id) _isLoadingConversation.value = false
        }
    }

    /**
     * Loads the chat's turns (without loading the thread in Codex: reading needs no subscription). On [worker].
     *
     * [latestOnly] (a reply just ended, the app came back, the event stream reconnected): only the newest page of turns
     * is read and merged into what the chat already shows, instead of every turn again. When that page doesn't reach
     * back to a turn already shown (more changed than one page), the rest is read as in a full load.
     */
    private suspend fun reload(id: String, restoreChoices: Boolean = false, latestOnly: Boolean = false) {
        val reloadStartedAt = System.nanoTime()
        // the box and attachment this request belongs to: checked again before the transcript changes
        val scope = attachedScope
        val read = client.rpc("thread/read", buildJsonObject { put("threadId", id) }).getOrElse { e ->
            if (attachedId == id) _conversationError.value = L.agent.codexChatBackend.couldNotLoadThisChatMessage(e.message)
            return
        }.obj().o("thread")
        val turns = mutableListOf<JsonObject>()
        var cursor: String? = null
        var pages = 0
        var merge = false
        // a long chat opens on its newest whole turns, about PAGE_CHARS of them (at least one); the screen asks for older
        // ones (loadOlder) as it is scrolled up. Turns are asked a few at first, then twice as many each time.
        val wanted = charsWanted[id] ?: PAGE_CHARS
        var size = 0
        var step = FIRST_TURNS
        do {
            // (not after a reply: the card of the turn just shown stays whole)
            val (pageJson, chars) = client.rpcSized("thread/turns/list", buildJsonObject {
                put("threadId", id); put("limit", step); put("itemsView", "full"); put("sortDirection", "desc")
                cursor?.let { put("cursor", it) }
            }, preview = toolPreviews && !latestOnly).getOrElse { e ->
                if (attachedId == id) _conversationError.value = L.agent.codexChatBackend.couldNotLoadThisChatMessage(e.message)
                return
            }
            val page = pageJson.obj()
            size += chars
            step = (step * 2).coerceAtMost(TURN_PAGE)
            val pageTurns = page.a("data").orEmpty().mapNotNull { it.obj() }
            turns.addAll(pageTurns)
            cursor = page.str("nextCursor")
            // the newest page reaches back to what is shown: nothing older changed
            if (latestOnly && pages == 0 && cursor != null && attachedId == id && transcript.reachesKnown(pageTurns)) {
                merge = true
                break
            }
            pages++
        } while (cursor != null && size < wanted)
        if (attachedId != id) return
        if (!merge) charsLoaded[id] = size
        val active = read.o("status").str("type") == "active"
        // a turn started while this was loading: the snapshot is older than what is on screen, its end reloads again
        if (!active && transcript.isTurnActive && (turnStartedAt[id] ?: 0L) > reloadStartedAt) return
        // each turn's model and token use: Codex's record on disk (history has neither)
        val meta = client.turnsMeta(id).getOrNull()
        if (attachedId != id || wantedId != id || (client.remote && !boxScope.isCurrent(scope))) return
        transcript.model = read.str("model")
        if (merge) transcript.mergeHistory(turns.asReversed(), active) else {
            transcript.loadHistory(turns.asReversed(), active)
            // the loop stopped at its page limit with pages left: older turns were not read
            if (cursor != null) olderNotLoaded.add(id) else olderNotLoaded.remove(id)
        }
        ai.antigem.ui.chat.ChatPerf.mark("history applied", "turns=${turns.size} pages=$pages merge=$merge", id)
        meta?.let { transcript.applyMeta(it) }
        if (restoreChoices) {
            // A local effort selection can be newer than the last recorded turn.
            val last = turns.firstNotNullOfOrNull { t -> t.str("id")?.let { meta?.get(it) }?.takeIf { it.model != null } }
            (last?.model ?: read.str("model"))?.takeIf { it.isNotBlank() }?.let { _selectedModelId.value = it }
            (savedEffort(id) ?: last?.effort?.takeIf { it.isNotBlank() }
                ?: read.str("reasoningEffort")?.takeIf { it.isNotBlank() })?.let { _effort.value = it }
            syncEfforts()
        }
        if (active) running.add(id) else running.remove(id)
        publishConversations()
        refreshQueue(id)
        emitNow()
    }

    override fun sendMessage(content: String) {
        val atts = store.attachments.value
        if (content.isBlank() && atts.isEmpty()) return
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.CODEX) return
        if (!isolatedSendAllowed()) return
        // commands are read without the app's hidden notes (its global context goes in front of messages)
        if (atts.isEmpty() && runCommand(conv, ai.antigem.data.remote.PromptExpansion.collapse(content).trim())) return
        if (!available()) return
        store.attachments.value = emptyList()
        send(content, atts, conv)
    }

    /** Sends with exactly [attachments]: the input box's own attachments are left untouched. */
    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (content.isBlank() && attachments.isEmpty()) return false
        val conv = store.currentConversation.value ?: return false
        if (conv.agent != AgentKind.CODEX) return false
        if (!isolatedSendAllowed()) return false
        // a command was run instead of a message: that is still an accepted send
        if (attachments.isEmpty() && runCommand(conv, ai.antigem.data.remote.PromptExpansion.collapse(content).trim())) return true
        if (!available()) return false
        send(content, attachments, conv)
        return true
    }

    /** Companion isolation: never send on a substituted or unlisted model. */
    private fun isolatedSendAllowed(): Boolean {
        val fixed = isolatedModelId ?: return true
        if (_selectedModelId.value != fixed || availableModels.value.none { it.id == fixed }) {
            _conversationError.value = "The requested Codex model is unavailable."
            return false
        }
        return true
    }

    private fun available(): Boolean {
        val st = _state.value
        if (st.isBlocking && !(st == CodexState.SIGNED_OUT && codexProviderOf(_selectedModelId.value).isNotEmpty())) {
            _toasts.tryEmit("Codex is not available: ${st.label}. Check Settings → Codex.")
            return false
        }
        return true
    }

    private fun send(content: String, atts: List<ChatAttachment>, conv: Conversation) {
        val text = content.trim()
        val title = if (conv.title == "New Chat" || conv.title.isBlank()) {
            val first = ai.antigem.data.remote.PromptExpansion.collapse(text.ifBlank { L.agent.codexChatBackend.attachment }).lines().firstOrNull { it.isNotBlank() } ?: L.agent.codexChatBackend.chat
            first.take(40) + if (first.length > 40) "..." else ""
        } else conv.title
        val updated = conv.copy(title = title, updatedAt = System.currentTimeMillis(), modelId = _selectedModelId.value)
        store.currentConversation.value = updated
        _conversationError.value = null
        val clientId = "agm_" + UUID.randomUUID()
        val isolatedModel = isolatedModelId
        if (isolatedModel != null && updated.modelId != isolatedModel) {
            _conversationError.value = "The requested Codex model is unavailable."
            return
        }
        // the chat can be switched while the server answers: this turn keeps the mode, model and effort it started with
        val turnModel = _selectedModelId.value
        val turnEffort = if (modelEfforts[turnModel]?.isEmpty() == true) "" else _effort.value
        val turnPlanMode = _planMode.value
        backendScope.launch(worker) {
            if (attachedId != conv.id) switchTo(conv.id)
            // a prompt goes out: an async question still open is no longer waiting for an answer
            transcript.dismissOpenAsyncQuestions()
            val isNew = conv.id.startsWith("codex-new-")
            val busy = !isNew && transcript.isTurnActive
            val notes = mutableListOf<String>()
            val inputs = mutableListOf<JsonObject>()
            for (a in atts) attachmentInput(a, workspacePath(updated).orEmpty(), inputs, notes)
            val promptText = (listOf(text) + notes).filter { it.isNotBlank() }.joinToString("\n\n").ifBlank { "See the attached file." }
            // "/skill-name …": the skill goes along as Codex's own skill input
            val skill = Regex("^/([A-Za-z0-9_.:-]+)(\\s|$)").find(ai.antigem.data.remote.PromptExpansion.collapse(text).trim())?.groupValues?.get(1)?.let { n -> skillPaths[n]?.let { n to it } }
            val skillInput = skill?.let { (n, path) -> buildJsonObject { put("type", "skill"); put("name", n); put("path", path) } }
            val input = JsonArray(listOf(textInput(promptText)) + listOfNotNull(skillInput) + inputs)
            if (busy) {
                // Codex is working on this chat: the message waits in Codex's queue and runs after the current turn
                // (its project checkpoint, when on, is marked mid-turn and never holds the reply up)
                ai.antigem.data.checkpoint.ProjectCheckpoints.beforeTurnInBackground(AgentKind.CODEX, conv.id, updated.workspaceUri, clientId, text)
                sentTo.add(conv.id)
                client.rpc("thread/queue/add", buildJsonObject {
                    put("threadId", conv.id); put("input", input); put("clientUserMessageId", clientId)
                }).onSuccess {
                    if (!transcript.isTurnActive) client.rpc("thread/queue/start", buildJsonObject { put("threadId", conv.id) })
                    refreshQueue(conv.id)
                }.onFailure { err ->
                    // the composer already cleared the text: show the prompt locally with an error card so it is not lost
                    transcript.addLocalPrompt(clientId, text, atts.filter { !it.reference && !(it.isImage && !it.base64.isNullOrBlank()) }.map { it.name }, startsTurn = true,
                        images = atts.filter { it.isImage && !it.base64.isNullOrBlank() })
                    transcript.addError(L.agent.codexChatBackend.couldNotStartTheCodexChat, err.message.orEmpty())
                    _toasts.tryEmit("Could not queue the message: ${err.message}")
                    emitNow()
                }
                return@launch
            }
            // images show as previews, other files sent by the app by name; files by path come from the text's list
            val images = atts.filter { it.isImage && !it.base64.isNullOrBlank() }
            transcript.addLocalPrompt(
                clientId, text, atts.filter { !it.reference && it !in images }.map { it.name }, startsTurn = true, images = images
            )
            turnStartedAt[conv.id] = System.nanoTime()
            _isStreaming.value = true
            emitNow()
            var threadId = conv.id
            // a model of another provider: the chat moves there first (a Codex thread keeps its provider, so the bridge
            // continues it as a copy on the new one and archives the old)
            val sel = turnModel
            val threadModel = transcript.model.orEmpty()
            if (!isNew && (codexProviderOf(sel) != codexProviderOf(threadModel) || (threadModel.isBlank() && codexProviderOf(sel).isNotEmpty()))) {
                _notice.value = L.codex.providers.movingTheChatToValue(modelLabel(sel))
                val sw = client.switchThread(conv.id, sel)
                _notice.value = null
                val newId = sw.getOrNull()?.threadId
                if (newId == null) {
                    fail(clientId, L.codex.providers.couldNotMoveTheChatToValue(modelLabel(sel)), sw.exceptionOrNull())
                    return@launch
                }
                if (newId != conv.id) {
                    rekey(conv.id, newId, turnPlanMode)
                    threadId = newId
                    scheduleRefresh()
                }
            }
            if (isNew) {
                localConversations[conv.id] = updated
                publishConversations()
                val mode = permissionMode.value
                val r = client.rpc("thread/start", buildJsonObject {
                    workspacePath(updated)?.let { put("cwd", it) }
                    turnModel.takeIf { it.isNotBlank() }?.let { put("model", it) }
                    put("approvalPolicy", CodexPreferences.approvalPolicy(mode))
                    put("sandbox", CodexPreferences.sandboxMode(mode))
                    put("serviceName", "AntiGem")
                    teamSetup?.let { put("developerInstructions", it.instructions); put("config", it.config) }
                })
                val tid = r.getOrNull().obj().o("thread").str("id")
                if (tid == null) {
                    fail(clientId, L.agent.codexChatBackend.couldNotStartTheCodexChat, r.exceptionOrNull())
                    return@launch
                }
                threadId = tid
                remap(conv.id, tid, turnPlanMode)
            }
            if (!isIsolated && turnEffort.isNotBlank()) {
                synchronized(prefs) {
                    if (prefs.effortOf(threadId).isNullOrBlank()) prefs.setEffortOf(threadId, turnEffort)
                }
            }
            running.add(threadId)
            sentTo.add(threadId)
            publishConversations()
            // the turn runs on the model it started with (its card and the "Switched to" divider show it)
            turnModel.takeIf { it.isNotBlank() }?.let { transcript.model = it }
            // project checkpoint (when on): the files right before Codex gets the message
            val checkpoint = ai.antigem.data.checkpoint.ProjectCheckpoints.beforeTurn(AgentKind.CODEX, threadId, updated.workspaceUri, clientId, text)
            val mode = permissionMode.value
            // a Teams member's thread: its own MCP server again (lost when the app-server restarted since thread/start)
            val setup = teamSetup ?: if (isIsolated) null else ai.antigem.data.agent.AgentTeamLinks.codex?.invoke(threadId)
            if (!isNew) setup?.let { ts ->
                client.rpc("thread/resume", buildJsonObject { put("threadId", threadId); put("config", ts.config) })
                    .onFailure { Log.w(TAG, "team thread/resume: ${it.message}") }
            }
            val r = client.rpc("turn/start", buildJsonObject {
                put("threadId", threadId)
                put("input", input)
                put("clientUserMessageId", clientId)
                turnModel.takeIf { it.isNotBlank() }?.let { put("model", it) }
                turnEffort.takeIf { it.isNotBlank() }?.let { put("effort", it) }
                // the model's thinking comes as a summary only when asked for: the chat shows it as the thinking block
                put("summary", "detailed")
                put("approvalPolicy", CodexPreferences.approvalPolicy(mode))
                put("sandboxPolicy", CodexPreferences.sandboxPolicy(mode))
                collaborationMode(turnPlanMode, turnModel, turnEffort)?.let { put("collaborationMode", it) }
            })
            if (r.isFailure) fail(clientId, L.agent.codexChatBackend.codexDidNotTakeTheMessage, r.exceptionOrNull())
            // the chat knows the message by its turn id once Codex has it
            else if (checkpoint != null) r.getOrNull().obj().o("turn").str("id")?.let { turnId ->
                backendScope.launch { ai.antigem.data.checkpoint.ProjectCheckpoints.bind(updated.workspaceUri, checkpoint, turnId) }
            }
        }
    }

    /**
     * Makes [id] the chat on screen (null: none). The chat left keeps a live copy when its reply is still running; the
     * chat opened takes over its live copy, if it has one (on [worker]).
     */
    private fun switchTo(id: String?) {
        val left = attachedId
        if (left != null && left != id) {
            if (transcript.isTurnActive && !left.startsWith("codex-new-")) shadows[left] = transcript
            // the chat left may come back idle (no live copy): its dismissed question cards are kept for it
            saveQuestionState(left, transcript.questionState())
        }
        transcript = id?.let { shadows.remove(it) } ?: CodexTranscript(id.orEmpty())
        transcript.threadId = id.orEmpty()
        if (id != null) questionStates.remove(id)?.let { transcript.restoreQuestionState(it) }
        if (left != id) resetContextState()
        attachedId = id
        // the attachment's box is fixed here: a late answer carrying another scope is dropped
        attachedScope = if (id == null) {
            boxScope.detach()
            null
        } else if (client.remote) {
            boxScope.attach()
        } else null
        publishPendingState()
    }

    /** Keeps [state] for chat [threadId], bounded (the oldest chat's state goes first). */
    private fun saveQuestionState(threadId: String, state: CodexTranscript.QuestionState) {
        questionStates.remove(threadId)
        if (state.dismissed.isEmpty() && state.answers.isEmpty()) return
        questionStates[threadId] = state
        while (questionStates.size > MAX_QUESTION_STATES) questionStates.remove(questionStates.keys.first())
    }

    /** A new chat got its thread id: the app's temporary id is replaced everywhere (on [worker]). */
    private fun remap(tempId: String, threadId: String, planMode: Boolean) {
        synchronized(created) { created.add(threadId) }
        if (!isIsolated) onRemoteChatCreated?.invoke(threadId, tempId)
        val local = localConversations.remove(tempId)
        if (attachedId == tempId) {
            attachedId = threadId
            transcript.threadId = threadId
        }
        if (wantedId == tempId) wantedId = threadId
        turnStartedAt.remove(tempId)?.let { turnStartedAt[threadId] = it }
        questionStates.remove(tempId)?.let { saveQuestionState(threadId, it) }
        val cur = store.currentConversation.value
        if (cur?.id == tempId) store.currentConversation.value = cur.copy(id = threadId, sessionId = threadId)
        localConversations[threadId] = (local ?: cur ?: Conversation(id = threadId, agent = AgentKind.CODEX)).copy(id = threadId, sessionId = threadId)
        if (isIsolated) {
            publishConversations()
            return
        }
        // plan mode picked before the first message had only the temporary id: save it under the thread's
        if (planMode) prefs.setPlanModeOf(threadId, true)
        moveEffort(tempId, threadId)
        // the app's context went with the first message, which the temporary id was marked for
        val gc = ai.antigem.data.context.GlobalContext
        if (gc.firstMessageBody() != null) {
            gc.markSent(threadId, gc.fingerprint())
            gc.forget(tempId)
        }
        // files copied for the first message were kept under the temporary id
        ai.antigem.data.files.AttachedFiles.moveCopies(application, tempId, threadId)
        // a read-only mark follows the chat to its permanent id
        ai.antigem.data.chat.ChatReadOnly.init(application)
        ai.antigem.data.chat.ChatReadOnly.remap(tempId, threadId)
        // an empty chat's persisted draft follows too, so the temporary id leaves no ghost in the sidebar
        ai.antigem.data.chat.PendingChatDrafts.init(application)
        ai.antigem.data.chat.PendingChatDrafts.remap(tempId, threadId)
        // the chat's theme override follows it to the permanent thread id
        ai.antigem.theme.ThemeOverrides.remapChat(tempId, threadId)
        ai.antigem.data.chat.ChatMcp.remapId(tempId, threadId)
        publishConversations()
    }

    /** The chat on screen continues as thread [newId] (moved to another provider); its old id is replaced (on [worker]). */
    private fun rekey(oldId: String, newId: String, planMode: Boolean) {
        synchronized(created) { created.add(newId) }
        // the Box pin moves to the new thread id before any conversation state below changes
        if (!isIsolated) onRemoteChatCreated?.invoke(newId, oldId)
        if (attachedId == oldId) {
            attachedId = newId
            transcript.threadId = newId
        }
        if (wantedId == oldId) wantedId = newId
        if (!isIsolated) {
            // the saved mode moves with the thread; the old id is never used again
            moveEffort(oldId, newId)
            val savedMode = prefs.planModeOf(oldId)
            if (savedMode != null) {
                prefs.setPlanModeOf(newId, savedMode)
                prefs.clearPlanModeOf(oldId)
            } else if (planMode) {
                prefs.setPlanModeOf(newId, true)
            }
        }
        shadows.remove(oldId)?.let { shadows[newId] = it }
        if (sentTo.remove(oldId)) sentTo.add(newId)
        turnStartedAt.remove(oldId)?.let { turnStartedAt[newId] = it }
        questionStates.remove(oldId)?.let { saveQuestionState(newId, it) }
        if (running.remove(oldId)) running.add(newId)
        if (olderNotLoaded.remove(oldId)) olderNotLoaded.add(newId)
        val cur = store.currentConversation.value
        val conv = cur?.takeIf { it.id == oldId } ?: _conversations.value.find { it.id == oldId }
        if (cur?.id == oldId) store.currentConversation.value = cur.copy(id = newId, sessionId = newId)
        localConversations.remove(oldId)
        conv?.let { localConversations[newId] = it.copy(id = newId, sessionId = newId, archived = false) }
        lastServerList = lastServerList.filter { it.id != oldId }
        if (isIsolated) {
            publishConversations()
            return
        }
        // the copy has the whole history, the app's context included
        val gc = ai.antigem.data.context.GlobalContext
        gc.markSent(newId, gc.fingerprint())
        ai.antigem.data.files.AttachedFiles.moveCopies(application, oldId, newId)
        // a read-only mark follows the chat to its new id
        ai.antigem.data.chat.ChatReadOnly.init(application)
        ai.antigem.data.chat.ChatReadOnly.remap(oldId, newId)
        // an empty chat's persisted draft follows too, so the old id leaves no ghost in the sidebar
        ai.antigem.data.chat.PendingChatDrafts.init(application)
        ai.antigem.data.chat.PendingChatDrafts.remap(oldId, newId)
        // the chat's theme override follows it to the new thread id
        ai.antigem.theme.ThemeOverrides.remapChat(oldId, newId)
        ai.antigem.data.chat.ChatMcp.remapId(oldId, newId)
        publishConversations()
    }

    private suspend fun attachmentInput(a: ChatAttachment, project: String, inputs: MutableList<JsonObject>, notes: MutableList<String>) {
        // its own data, or (a picture shown from a saved file) the file's
        val b64 = ai.antigem.data.media.InlineMediaStore.base64Of(a)
        // a file by path is already listed in the message's text; only an image's shrunk copy is sent itself
        if (a.reference && b64.isNullOrBlank()) return
        if (b64.isNullOrBlank()) {
            if (a.path.startsWith("/")) {
                if (a.isImage) inputs.add(buildJsonObject { put("type", "localImage"); put("path", a.path) })
                else notes.add("Attached file: ${a.path}")
            }
            return
        }
        // the file is saved on the server, where Codex can open it
        client.upload(a.name, b64, project)
            .onSuccess { path ->
                val mime = a.mimeType.orEmpty()
                if (a.isImage || mime.startsWith("image/")) inputs.add(buildJsonObject { put("type", "localImage"); put("path", path) })
                else notes.add("Attached file `${a.name}` (saved at $path)")
            }
            .onFailure { notes.add("(The attachment ${a.name} could not be saved on the server: ${it.message})") }
    }

    private fun fail(clientId: String, title: String, e: Throwable?) {
        Log.w(TAG, "$title: ${e?.message}")
        transcript.removeLocalPrompt(clientId)
        transcript.addError(title, e?.message ?: L.agent.codexChatBackend.unknownError)
        attachedId?.let { running.remove(it) }
        publishConversations()
        emitNow()
    }

    /** Stops a chat's turn, open or not. */
    suspend fun interrupt(threadId: String): Result<Unit> {
        val turnId = (if (threadId == attachedId) transcript.activeTurnId else null)
            ?: client.rpc("thread/turns/list", buildJsonObject { put("threadId", threadId); put("limit", 1); put("sortDirection", "desc") })
                .getOrNull().obj().a("data").orEmpty().firstOrNull().obj()?.takeIf { it.str("status") == "inProgress" }?.str("id")
        if (turnId == null) return Result.success(Unit)
        return client.rpc("turn/interrupt", buildJsonObject { put("threadId", threadId); put("turnId", turnId) }).map { }
    }

    override fun stopStreaming() {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX }?.id ?: return
        backendScope.launch(worker) {
            interrupt(id).onFailure { _toasts.tryEmit("Could not stop: ${it.message}") }
        }
    }

    override fun deleteConversation(id: String) {
        backendScope.launch {
            if (id in createdSnapshot()) {
                val r = client.rpc("thread/delete", buildJsonObject { put("threadId", id) })
                if (r.isFailure) {
                    _toasts.tryEmit("Could not delete the chat: ${r.exceptionOrNull()?.message}")
                    return@launch
                }
            }
            if (!isIsolated) {
                prefs.clearPlanModeOf(id)
                prefs.clearEffortOf(id)
            }
            backendScope.launch(worker) {
                deleteGeneration.incrementAndGet()
                localConversations.remove(id)
                lastServerList = lastServerList.filter { it.id != id }
                synchronized(created) { created.remove(id) }
                snapshotKey(hostKey(), id)?.let { CloudSnapshotCache.invalidate(it) }
                for (parent in subagentChats.keys.toList()) {
                    subagentChats[parent] = subagentChats[parent].orEmpty().filter { it.id != id }
                }
                onRemoteChatDeleted?.invoke(id)
                publishConversations()
            }
            if (store.currentConversation.value?.id == id) startNewChat()
        }
    }

    override fun forkConversation(id: String) {
        backendScope.launch {
            if (id !in createdSnapshot()) return@launch
            client.rpc("thread/fork", buildJsonObject { put("threadId", id); put("excludeTurns", true) })
                .onSuccess { res ->
                    val newId = res.obj().o("thread").str("id")
                    refreshThreads()
                    if (newId != null) onRemoteChatCreated?.invoke(newId, null)
                    if (newId != null) selectConversation(newId)
                }
                .onFailure { _toasts.tryEmit("Could not copy the chat: ${it.message}") }
        }
    }

    override fun renameConversation(id: String, title: String) {
        // a name the user or a caller chose: the automatic title never replaces it
        if (title.isBlank()) customTitles.remove(id) else customTitles[id] = title.trim()
        backendScope.launch {
            if (id !in createdSnapshot()) {
                backendScope.launch(worker) {
                    localConversations[id]?.let { localConversations[id] = it.copy(title = title) }
                    publishConversations()
                }
                store.currentConversation.value?.takeIf { it.id == id }?.let { store.currentConversation.value = it.copy(title = title) }
                return@launch
            }
            client.rpc("thread/name/set", buildJsonObject { put("threadId", id); put("name", title) })
                .onSuccess { backendScope.launch(worker) { applyTitle(id, title) } }
                .onFailure { _toasts.tryEmit("Could not rename: ${it.message}") }
        }
    }

    /** Archives / unarchives a chat. */
    override fun setArchived(id: String, archived: Boolean) {
        backendScope.launch {
            if (id !in createdSnapshot()) return@launch
            client.rpc(if (archived) "thread/archive" else "thread/unarchive", buildJsonObject { put("threadId", id) })
                .onSuccess { refreshThreads() }
                .onFailure { _toasts.tryEmit("Could not ${if (archived) "archive" else "unarchive"} the chat: ${it.message}") }
        }
    }

    /** Messages of a chat that is not open (export / share from the sidebar). */
    suspend fun loadMessages(id: String): List<ChatMessage> = loadMessagesOrNull(id).orEmpty()

    internal suspend fun loadMessagesOrNull(id: String): List<ChatMessage>? {
        val res = client.rpc("thread/turns/list", buildJsonObject {
            put("threadId", id); put("limit", 100); put("itemsView", "full"); put("sortDirection", "desc")
        }).getOrNull() ?: return null
        val turns = res.obj().a("data") ?: return null
        val t = CodexTranscript(id)
        t.loadHistory(turns.map { it.obj() ?: return null }.asReversed(), active = false)
        client.turnsMeta(id).getOrNull()?.let { t.applyMeta(it) }
        return t.toChatMessages(id, emptySet(), null)
    }

    // ------------------------------------------------------------------ chat controls

    override fun selectModel(modelId: String) {
        if (isIsolated && modelId != isolatedModelId) return
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX }
        // the chat's thread runs on [from]: a model of another provider moves the chat (a copy of it) when the next
        // message is sent, which sends its whole history to the new provider. Asked first, like Claude Code's switch.
        val from = transcript.takeIf { conv != null && it.threadId == conv.id }?.model ?: _selectedModelId.value
        if (conv != null && conv.id in createdSnapshot() && !conv.id.startsWith("codex-new-") && codexProviderOf(modelId) != codexProviderOf(from)) {
            _pendingProviderSwitch.value = CodexProviderSwitch(modelId, modelLabel(from), modelLabel(modelId))
            return
        }
        applyModel(modelId)
    }

    private fun applyModel(modelId: String) {
        val previous = _selectedModelId.value
        if (previous != modelId) attachedId?.let { contextFeed.invalidate(contextScope(it)) }
        _selectedModelId.value = modelId
        if (rememberChoices && !isIsolated) prefs.setModel(modelId)
        // a custom provider's model starts on the default effort set for it on its provider page; back on Codex's own
        // models, the effort picked for those comes back
        when {
            customDefaultEffort(modelId) != null -> _effort.value = customDefaultEffort(modelId)!!
            codexProviderOf(previous).isNotEmpty() && codexProviderOf(modelId).isEmpty() ->
                _effort.value = if (isIsolated) "" else prefs.effort.value
        }
        syncEfforts()
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX } ?: return
        store.currentConversation.value = conv.copy(modelId = modelId)
    }

    /** The user agreed to move this chat to the pending model's provider (it happens with the next message). */
    fun confirmProviderSwitch() {
        val sw = _pendingProviderSwitch.value ?: return
        _pendingProviderSwitch.value = null
        applyModel(sw.modelId)
    }

    fun cancelProviderSwitch() {
        _pendingProviderSwitch.value = null
    }

    /** Opens a new chat (same folder) on the pending model instead of moving this one. */
    fun startNewChatWithPendingModel() {
        val sw = _pendingProviderSwitch.value ?: return
        _pendingProviderSwitch.value = null
        val workspace = store.currentConversation.value?.workspaceUri
        startNewChat()
        if (!workspace.isNullOrBlank()) setWorkspaceOfNewChat(workspace)
        applyModel(sw.modelId)
    }

    /** Switches the model of any chat (open or not); applies to its next message. */
    override suspend fun switchModelOf(threadId: String, modelId: String): Result<Unit> =
        switchProfileOf(threadId, modelId, null)

    suspend fun switchProfileOf(threadId: String, modelId: String, effort: String?): Result<Unit> =
        client.rpc("thread/settings/update", buildJsonObject {
            put("threadId", threadId)
            put("model", modelId)
            effort?.let { put("effort", it) }
        }).map { }

    private fun savedEffort(id: String): String? =
        if (isIsolated) null else prefs.effortOf(id)?.takeIf { it.isNotBlank() }

    private fun moveEffort(oldId: String, newId: String) {
        if (oldId == newId || isIsolated) return
        synchronized(prefs) {
            val effort = prefs.effortOf(oldId)?.takeIf { it.isNotBlank() } ?: return
            if (prefs.effortOf(newId).isNullOrBlank()) prefs.setEffortOf(newId, effort)
            prefs.clearEffortOf(oldId)
        }
    }

    override fun selectEffort(effort: String) {
        _effort.value = effort
        if (rememberChoices && !isIsolated) prefs.setEffort(effort)
        if (!isIsolated) {
            synchronized(prefs) {
                store.currentConversation.value?.id?.takeIf { it.isNotBlank() }
                    ?.let { prefs.setEffortOf(it, effort) }
            }
        }
    }

    /** Reasoning efforts [modelId] supports (empty until the models are loaded). */
    override fun effortsOf(modelId: String): List<String> = modelEfforts[modelId].orEmpty()

    /** The effort [modelId] uses by default, null when not known. */
    fun defaultEffortOf(modelId: String): String? = modelDefaultEffort[modelId]?.takeIf { it.isNotBlank() }

    /** Plan mode on / off for the chat's next messages; saved for the thread, so an idle chat keeps it too. */
    override fun setPlanMode(on: Boolean) {
        _planMode.value = on
        if (!isIsolated) {
            store.currentConversation.value?.id?.takeIf { it.isNotBlank() && !it.startsWith("codex-new-") }
                ?.let { prefs.setPlanModeOf(it, on) }
        }
    }

    /** `collaborationMode` of a turn (plan or default) with its captured settings; null when the model is blank. */
    private fun collaborationMode(planMode: Boolean, model: String, effort: String): JsonObject? {
        if (model.isBlank()) return null
        return buildJsonObject {
            put("mode", if (planMode) "plan" else "default")
            put("settings", buildJsonObject {
                put("model", model)
                effort.takeIf { it.isNotBlank() }?.let { put("reasoning_effort", it) } ?: put("reasoning_effort", JsonNull)
                put("developer_instructions", JsonNull)
            })
        }
    }

    /** Applies to the chat's next message (every turn carries the mode) and to new chats. */
    override fun setPermissionMode(mode: String) {
        if (!isIsolated) prefs.setPermissionMode(mode)
    }

    // ------------------------------------------------------------------ commands, skills

    /** What a "/" command opens in the app instead of being sent (the chat screen handles it). */
    enum class AppCommand { MODEL_PICKER, SETTINGS, MCP, NEW_CHAT }

    /** The app action of [text] ("/model", "/status"…), or null when it is not one. */
    fun appCommand(text: String): AppCommand? = when (text.trim().lowercase()) {
        "/model", "/models" -> AppCommand.MODEL_PICKER
        "/status", "/usage", "/limits", "/account", "/login", "/logout" -> AppCommand.SETTINGS
        "/mcp" -> AppCommand.MCP
        "/new", "/clear" -> AppCommand.NEW_CHAT
        else -> null
    }

    private var skillsJob: Job? = null

    /**
     * Codex's skills (`skills/list`) for the "/" menu: the user's, the plugins' and the open chat's project ones (else the
     * active project's). [force] makes Codex read the skill folders again (a skill was added, or the menu opened).
     */
    fun refreshSkills(force: Boolean = true) {
        skillsJob?.cancel()
        skillsJob = backendScope.launch {
            val cwd = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX }?.let { workspacePath(it) }
                ?: ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path?.removePrefix("file://")?.takeIf { it.startsWith("/") }
            val res = client.rpc("skills/list", buildJsonObject {
                cwd?.let { put("cwds", JsonArray(listOf(JsonPrimitive(it)))) }
                if (force) put("forceReload", true)
            }).getOrNull() ?: return@launch
            val skills = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.flatMap { e -> e.a("skills").orEmpty().mapNotNull { it.obj() } }
                .filter { it.str("enabled") != "false" }
                .distinctBy { it.str("name") }
            skillPaths = skills.mapNotNull { sk -> sk.str("name")?.let { n -> sk.str("path")?.let { n to it } } }.toMap()
            _slashCommands.value = BUILTIN_COMMANDS + skills.mapNotNull { sk ->
                val n = sk.str("name") ?: return@mapNotNull null
                ai.antigem.data.remote.SlashCommandItem(
                    name = n, command = "/$n",
                    description = sk.str("shortDescription")?.ifBlank { null } ?: sk.str("description").orEmpty(),
                    type = "skill", argumentHint = L.agent.codexChatBackend.whatToDo
                )
            }
        }
    }

    /** Runs a Codex command typed as a message ("/compact", "/review …", "/plan …", "/fork"); false when it is not one. */
    private fun runCommand(conv: Conversation, text: String): Boolean {
        if (!text.startsWith("/")) return false
        val name = text.substringBefore(' ').lowercase()
        val arg = text.substringAfter(' ', "").trim()
        when (name) {
            "/compact" -> compact()
            "/review" -> startReview(arg.ifBlank { null })
            "/plan" -> {
                setPlanMode(true)
                if (arg.isBlank()) _toasts.tryEmit("Plan mode is on: Codex plans before changing anything.")
                // the task itself goes out as a normal message, now in plan mode
                else backendScope.launch(Dispatchers.Main) { sendMessage(arg) }
            }
            "/fork" -> if (conv.id in createdSnapshot()) forkConversation(conv.id) else _toasts.tryEmit("Send a message first: there is nothing to copy yet.")
            "/stop" -> stopStreaming()
            else -> return false
        }
        return true
    }

    /** Summarizes the chat so far (Codex's /compact): frees the context window. */
    override fun compact() {
        val id = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX }?.id ?: return
        backendScope.launch(worker) {
            if (id !in createdSnapshot()) { _toasts.tryEmit("Nothing to compact yet."); return@launch }
            if (transcript.isTurnActive) { _toasts.tryEmit("Wait for the reply to finish first"); return@launch }
            _isStreaming.value = true
            client.rpc("thread/compact/start", buildJsonObject { put("threadId", id) })
                .onFailure { _isStreaming.value = false; _toasts.tryEmit("Could not compact: ${it.message}") }
        }
    }

    /**
     * Codex's code review (/review) in this chat: [instructions] what to review, or null for the uncommitted changes of
     * the project.
     */
    fun startReview(instructions: String?) = startReview(buildJsonObject {
        put("type", if (instructions == null) "uncommittedChanges" else "custom")
        instructions?.let { put("instructions", it) }
    })

    fun reviewBranch(branch: String) = startReview(buildJsonObject {
        put("type", "baseBranch")
        put("branch", branch)
    })

    fun reviewCommit(sha: String) = startReview(buildJsonObject {
        put("type", "commit")
        put("sha", sha)
    })

    fun reviewWorkspace(): String? = store.currentConversation.value?.let(::workspacePath)

    private fun startReview(target: JsonObject) {
        val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX } ?: return
        backendScope.launch(worker) {
            if (transcript.isTurnActive) { _toasts.tryEmit("Wait for the reply to finish first"); return@launch }
            val id = if (conv.id in createdSnapshot()) conv.id else createThread(conv) ?: return@launch
            _isStreaming.value = true
            client.rpc("review/start", buildJsonObject {
                put("threadId", id)
                put("target", target)
            }).onFailure { _isStreaming.value = false; _toasts.tryEmit("Could not start the review: ${it.message}") }
        }
    }

    /** Creates the thread of the fresh chat [conv] now (on [worker]); its id, or null after a toast. */
    private suspend fun createThread(conv: Conversation): String? {
        val mode = permissionMode.value
        // the chat may be switched while the server answers: keep this thread's mode, read now
        val planMode = _planMode.value
        val r = client.rpc("thread/start", buildJsonObject {
            workspacePath(conv)?.let { put("cwd", it) }
            _selectedModelId.value.takeIf { it.isNotBlank() }?.let { put("model", it) }
            put("approvalPolicy", CodexPreferences.approvalPolicy(mode))
            put("sandbox", CodexPreferences.sandboxMode(mode))
            put("serviceName", "AntiGem")
            teamSetup?.let { put("developerInstructions", it.instructions); put("config", it.config) }
        })
        val tid = r.getOrNull().obj().o("thread").str("id")
        if (tid == null) {
            _toasts.tryEmit("Could not start the Codex chat: ${r.exceptionOrNull()?.message}")
            return null
        }
        localConversations[conv.id] = conv
        remap(conv.id, tid, planMode)
        if (attachedId == tid) transcript.model = _selectedModelId.value
        return tid
    }

    /**
     * Starts a new chat and creates its thread right away (Jarvis and its tasks need the real id before the first
     * message). [projectPath] null = the active project.
     */
    override suspend fun createChatNow(projectPath: String?, modelId: String?): String {
        startNewChat()
        projectPath?.takeIf { it.isNotBlank() }?.let { setWorkspaceOfNewChat(it) }
        modelId?.takeIf { it.isNotBlank() }?.let { selectModel(it) }
        val conv = store.currentConversation.value ?: error("Could not create the chat")
        return kotlinx.coroutines.withContext(worker) { createThread(conv) } ?: error("Could not create the Codex chat")
    }

    // ------------------------------------------------------------------ retry & edit (Codex's thread/revert)

    /** Asks again: the chat goes back to right before the turn of reply [assistantMessageId] and its prompt is sent again. */
    fun regenerate(assistantMessageId: String) {
        backendScope.launch(worker) {
            val sid = attachedId ?: return@launch
            if (transcript.isTurnActive) { _toasts.tryEmit("Stop the reply first"); return@launch }
            val turn = transcript.turnOfItem(assistantMessageId)
            val prompt = turn?.let { transcript.promptOf(it) }
            if (turn == null || prompt.isNullOrBlank()) { _toasts.tryEmit("Nothing to retry here"); return@launch }
            if (!revertTo(sid, turn.id)) return@launch
            reload(sid)
            kotlinx.coroutines.withContext(Dispatchers.Main) { sendMessage(prompt) }
        }
    }

    /**
     * Edits a sent prompt: the chat goes back to right before its turn and the text returns to the input. Codex does not
     * undo file changes (only the chat history goes back).
     */
    fun editMessage(userMessageId: String, onRestored: (String) -> Unit) {
        backendScope.launch(worker) {
            val sid = attachedId ?: return@launch
            if (transcript.isTurnActive) { _toasts.tryEmit("Stop the reply first"); return@launch }
            val turn = transcript.turnOfItem(userMessageId)
            if (turn == null) { _toasts.tryEmit("This message can't be edited yet"); return@launch }
            val text = turn.items[userMessageId]?.json?.a("content").orEmpty().mapNotNull { it.obj() }
                .filter { it.str("type") == "text" }.joinToString("\n") { it.str("text").orEmpty() }
                .ifBlank { transcript.promptOf(turn).orEmpty() }
            if (!revertTo(sid, turn.id)) return@launch
            reload(sid)
            kotlinx.coroutines.withContext(Dispatchers.Main) { onRestored(text) }
        }
    }

    private suspend fun revertTo(sid: String, turnId: String): Boolean {
        val r = client.rpc("thread/revert", buildJsonObject { put("threadId", sid); put("beforeTurnId", turnId) })
        r.onFailure { _toasts.tryEmit("Could not go back in the chat: ${it.message}") }
        return r.isSuccess
    }

    // ------------------------------------------------------------------ MCP servers (Codex's config.toml)

    /** One MCP server of Codex's config, with its live state (null until a chat connected it). */
    data class McpServer(
        val name: String,
        val config: JsonObject,
        val status: String?,
        val error: String?,
        val tools: List<McpToolInfo> = emptyList()
    ) {
        val toolCount: Int get() = tools.size
    }

    private fun codexMcpTools(o: JsonObject?): List<McpToolInfo> {
        val map = o ?: return emptyList()
        return map.entries.mapNotNull { (key, value) ->
            val tool = value.obj() ?: return@mapNotNull null
            val name = tool.str("name")?.trim()?.takeIf { it.isNotEmpty() }
                ?: key.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            val schemaElement = tool["inputSchema"]
            val schema = if (schemaElement == null || schemaElement is JsonNull) "{}" else schemaElement.toString()
            McpToolInfo(name = name, description = tool.str("description").orEmpty(), inputSchema = schema)
        }.sortedBy { it.name }.distinctBy { it.name }
    }

    /** The MCP servers in Codex's config (`mcp_servers`), with their state. */
    suspend fun mcpList(): Result<List<McpServer>> = runCatching {
        val cfg = client.rpc("config/read", buildJsonObject { put("includeLayers", false) }).getOrThrow().obj().o("config").o("mcp_servers")
            ?: JsonObject(emptyMap())
        val live = client.rpc("mcpServerStatus/list", buildJsonObject { put("detail", "toolsAndAuthOnly") }, timeoutMs = 60_000).getOrNull()
            .obj().a("data").orEmpty().mapNotNull { it.obj() }.associateBy { it.str("name").orEmpty() }
        cfg.keys.sorted().map { name ->
            val st = live[name]
            val config = cfg[name].obj() ?: JsonObject(emptyMap())
            McpServer(
                name = name,
                config = config,
                // a turned-off server is still listed live, with no status and no error
                status = if (config.bool("enabled") == false) "disabled"
                    else st.str("runtimeStatus") ?: if (st != null && st.str("toolsError") == null) "connected" else if (st?.str("toolsError") != null) "failed" else null,
                error = st.str("toolsError"),
                tools = codexMcpTools(st?.o("tools"))
            )
        }
    }

    /** Names of the MCP servers in Codex's config. */
    suspend fun mcpServerNames(): Result<Set<String>> = runCatching {
        client.rpc("config/read", buildJsonObject { put("includeLayers", false) }).getOrThrow().obj().o("config").o("mcp_servers")?.keys ?: emptySet()
    }

    private suspend fun writeMcp(name: String, value: JsonElement): Result<Unit> = runCatching {
        client.rpc("config/batchWrite", buildJsonObject {
            put("edits", JsonArray(listOf(buildJsonObject { put("keyPath", "mcp_servers.$name"); put("value", value); put("mergeStrategy", "replace") })))
            put("reloadUserConfig", true)
        }).getOrThrow()
        client.rpc("config/mcpServer/reload")
    }

    /** Adds (or replaces) a local MCP server (a command Codex starts) for every Codex chat. */
    suspend fun addLocalMcp(name: String, command: List<String>, env: Map<String, String>): Result<Unit> {
        if (command.isEmpty()) return Result.failure(IllegalArgumentException("The command is empty"))
        return writeMcp(name, buildJsonObject {
            put("command", command.first())
            if (command.size > 1) put("args", JsonArray(command.drop(1).map { JsonPrimitive(it) }))
            if (env.isNotEmpty()) put("env", JsonObject(env.mapValues { JsonPrimitive(it.value) }))
        })
    }

    /** Adds (or replaces) a remote (HTTP) MCP server for every Codex chat. */
    suspend fun addRemoteMcp(name: String, url: String, headers: Map<String, String>): Result<Unit> =
        writeMcp(name, buildJsonObject {
            put("url", url)
            if (headers.isNotEmpty()) put("http_headers", JsonObject(headers.mapValues { JsonPrimitive(it.value) }))
        })

    suspend fun removeMcp(name: String): Result<Unit> = writeMcp(name, JsonNull)

    /** Turns server [name] off or on for every Codex chat (`enabled` of its entry in config.toml). */
    suspend fun setMcpEnabled(name: String, enabled: Boolean): Result<Unit> = runCatching {
        writeConfigValue("mcp_servers.$name.enabled", JsonPrimitive(enabled))
        client.rpc("config/mcpServer/reload")
    }

    /** Turns installed plugin [pluginId] (name@marketplace) off or on: `[plugins."<id>"] enabled` in config.toml. */
    suspend fun setPluginEnabled(pluginId: String, enabled: Boolean): Result<Unit> = runCatching {
        writeConfigValue("plugins.$pluginId.enabled", JsonPrimitive(enabled))
    }

    private suspend fun writeConfigValue(keyPath: String, value: JsonElement) {
        client.rpc("config/batchWrite", buildJsonObject {
            put("edits", JsonArray(listOf(buildJsonObject { put("keyPath", keyPath); put("value", value); put("mergeStrategy", "replace") })))
            put("reloadUserConfig", true)
        }).getOrThrow()
    }

    // ------------------------------------------------------------------ approvals & questions

    /** Allows a request: once, or for the rest of the session ([always]). */
    fun approve(key: String, always: Boolean = false) {
        backendScope.launch(worker) {
            val p = pendingAll[key] ?: return@launch
            val result: JsonElement = when (p.method) {
                "item/permissions/requestApproval" -> buildJsonObject {
                    put("permissions", p.params.o("permissions") ?: JsonObject(emptyMap()))
                    put("scope", if (always) "session" else "turn")
                }
                "mcpServer/elicitation/request" -> buildJsonObject { put("action", "accept"); put("content", JsonNull); put("_meta", JsonNull) }
                "applyPatchApproval", "execCommandApproval" -> buildJsonObject { put("decision", if (always) "approved_for_session" else "approved") }
                else -> buildJsonObject { put("decision", if (always) "acceptForSession" else "accept") }
            }
            answer(p, result)
        }
    }

    /** Allows a command and saves the rule Codex suggested (its command prefix), so it is never asked again. */
    fun approveRule(key: String) {
        backendScope.launch(worker) {
            val p = pendingAll[key] ?: return@launch
            val rule = p.params.a("proposedExecpolicyAmendment") ?: return@launch
            answer(p, buildJsonObject {
                put("decision", buildJsonObject { put("acceptWithExecpolicyAmendment", buildJsonObject { put("execpolicy_amendment", rule) }) })
            })
        }
    }

    /** Declines a request; [feedback] (optional) is sent to Codex right after, in the same turn. */
    fun deny(key: String, feedback: String? = null) {
        backendScope.launch(worker) {
            val p = pendingAll[key] ?: return@launch
            val result: JsonElement = when (p.method) {
                "item/permissions/requestApproval" -> buildJsonObject { put("permissions", JsonObject(emptyMap())); put("scope", "turn") }
                "mcpServer/elicitation/request" -> buildJsonObject { put("action", "decline"); put("content", JsonNull); put("_meta", JsonNull) }
                "applyPatchApproval", "execCommandApproval" -> buildJsonObject { put("decision", "denied") }
                else -> buildJsonObject { put("decision", "decline") }
            }
            if (!answer(p, result)) return@launch
            val note = feedback?.trim().orEmpty()
            val tid = p.threadId ?: return@launch
            if (note.isNotBlank() && p.turnId != null) {
                client.rpc("turn/steer", buildJsonObject {
                    put("threadId", tid); put("expectedTurnId", p.turnId); put("input", JsonArray(listOf(textInput(note))))
                }).onFailure { _toasts.tryEmit("Codex did not get your note: ${it.message}") }
            }
        }
    }

    private suspend fun answer(p: CodexPending, result: JsonElement): Boolean {
        pendingAll.remove(p.key)
        emitNow()
        val r = client.reply(p.key, result)
        r.onFailure { _toasts.tryEmit("Could not answer the request: ${it.message}") }
        return r.isSuccess
    }

    /**
     * Dispatches an explicit one-time allow or deny for an exact pending approval of [ownerThreadId]'s running turn.
     *
     * Returns true only when the request was accepted for dispatch; the request is rechecked against the live
     * pending map on the worker right before replying. Stale, duplicate, foreign, unsupported or detached requests
     * are refused. Only a one-time allow or deny is ever sent (never a session/global grant).
     */
    fun decidePendingApproval(
        request: CodexPending,
        allow: Boolean,
        ownerThreadId: String,
        ownerTurnId: String?
    ): Boolean {
        if (request.isQuestion) return false
        val result = companionApprovalResult(request, allow) ?: return false
        if (request.threadId != ownerThreadId || request.turnId != ownerTurnId) return false
        if (!claimPending(request, expectedQuestion = false, ownerThreadId, ownerTurnId)) return false
        backendScope.launch(worker) {
            try {
                if (!isLiveOwnedRequest(request, expectedQuestion = false, ownerThreadId, ownerTurnId)) return@launch
                answer(request, result)
            } finally {
                releasePendingClaim(request)
                publishPendingState()
            }
        }
        return true
    }

    /**
     * Dispatches the native answer (or the explicit skip when [answers] is null) for an exact pending question of
     * [ownerThreadId]'s running turn.
     *
     * Returns true only when the request was accepted for dispatch; the exact live request is rechecked on the
     * worker before replying. Stale, duplicate, foreign, unsupported or detached requests are refused.
     */
    fun answerPendingQuestion(
        request: CodexPending,
        answers: Map<String, List<String>>?,
        ownerThreadId: String,
        ownerTurnId: String?
    ): Boolean {
        if (!request.isQuestion) return false
        val result = companionQuestionResult(request, answers) ?: return false
        if (request.threadId != ownerThreadId || request.turnId != ownerTurnId) return false
        if (!claimPending(request, expectedQuestion = true, ownerThreadId, ownerTurnId)) return false
        backendScope.launch(worker) {
            try {
                if (!isLiveOwnedRequest(request, expectedQuestion = true, ownerThreadId, ownerTurnId)) return@launch
                answer(request, result)
            } finally {
                releasePendingClaim(request)
                publishPendingState()
            }
        }
        return true
    }

    private fun claimPending(
        request: CodexPending,
        expectedQuestion: Boolean,
        ownerThreadId: String,
        ownerTurnId: String?
    ): Boolean {
        if (request.key.isBlank()) return false
        if (request.isQuestion != expectedQuestion) return false
        if (ownerThreadId.isBlank() || ownerTurnId.isNullOrBlank()) return false
        if (!backendScope.isActive) return false
        if (attachedId != ownerThreadId) return false
        synchronized(pendingDispatchLock) {
            if (claimedPending.containsKey(request.key)) return false
            if (activeTurnSnapshot != ownerTurnId) return false
            val live = pendingSnapshot.firstOrNull { it.key == request.key }
            if (!isExactOwnedRequest(request, live, ownerThreadId, ownerTurnId)) return false
            claimedPending[request.key] = request
            return true
        }
    }

    private fun isLiveOwnedRequest(
        request: CodexPending,
        expectedQuestion: Boolean,
        ownerThreadId: String,
        ownerTurnId: String?
    ): Boolean {
        if (request.isQuestion != expectedQuestion) return false
        if (attachedId != ownerThreadId || transcript.threadId != ownerThreadId) return false
        if (ownerTurnId.isNullOrBlank() || transcript.activeTurnId != ownerTurnId) return false
        return isExactOwnedRequest(request, pendingAll[request.key], ownerThreadId, ownerTurnId)
    }

    private fun releasePendingClaim(request: CodexPending) {
        synchronized(pendingDispatchLock) {
            if (claimedPending[request.key] == request) claimedPending.remove(request.key)
        }
    }

    private fun publishPendingState() {
        pendingSnapshot = pendingAll.values.toList()
        activeTurnSnapshot = transcript.activeTurnId
        _activeTurnId.value = transcript.activeTurnId
    }

    override fun approveTool(toolCall: ToolCall) = pendingForTool(toolCall.id) { approve(it) }
    override fun rejectTool(toolCall: ToolCall, reason: String?) = pendingForTool(toolCall.id) { deny(it, reason) }

    private fun pendingForTool(toolCallId: String, action: (String) -> Unit) {
        backendScope.launch(worker) {
            pendingAll.values.firstOrNull { it.itemId != null && CodexTranscript.safeId(it.itemId) == toolCallId }?.let { action(it.key) }
        }
    }

    override fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>) {
        backendScope.launch(worker) {
            val p = pendingAll.values.firstOrNull { it.isQuestion && CodexTranscript.questionToolId(it.key) == toolCall.id }
            if (p != null) {
                val questions = p.params.a("questions").orEmpty().mapNotNull { it.obj() }
                val answers = buildJsonObject {
                    for (r in responses) {
                        if (r.skipped == true) continue
                        val q = questions.firstOrNull { (it.str("question") ?: it.str("header")) == r.question } ?: continue
                        val qid = q.str("id") ?: continue
                        val list = r.selectedOptionIds.orEmpty() + listOfNotNull(r.writeInResponse?.trim()?.takeIf { it.isNotBlank() })
                        put(qid, buildJsonObject { put("answers", JsonArray(list.map { JsonPrimitive(it) })) })
                    }
                }
                answer(p, buildJsonObject { put("answers", answers) })
                return@launch
            }
            // an async question (request_user_input_async) has no pending RPC: the answer goes back as a user message
            if (!CodexTranscript.isAsyncQuestionToolId(toolCall.id)) return@launch
            // only a card of the chat on screen, and only a real answer: a stale tap closes nothing and sends nowhere
            val threadId = attachedId ?: return@launch
            val conv = store.currentConversation.value?.takeIf { it.agent == AgentKind.CODEX && it.id == threadId } ?: return@launch
            val itemId = transcript.asyncQuestionItemId(toolCall.id) ?: return@launch
            val (reply, card) = asyncAnswerOf(toolCall, responses)
            if (reply.isBlank()) return@launch
            transcript.dismissQuestion(itemId, card)
            emitNow()
            send(reply, emptyList(), conv)
        }
    }

    fun cancelChoices(toolCall: ToolCall) {
        backendScope.launch(worker) {
            val p = pendingAll.values.firstOrNull { it.isQuestion && CodexTranscript.questionToolId(it.key) == toolCall.id }
            if (p != null) {
                answer(p, buildJsonObject { put("answers", JsonObject(emptyMap())) })
                return@launch
            }
            // an async question: nothing to reply to, the card just closes
            if (!CodexTranscript.isAsyncQuestionToolId(toolCall.id)) return@launch
            val itemId = transcript.asyncQuestionItemId(toolCall.id) ?: return@launch
            transcript.dismissQuestion(itemId, L.components.choiceQuestionnaireCard.skipped)
            emitNow()
        }
    }

    /** The user reply to send back, and the card's summary, for an async question's answers. */
    private fun asyncAnswerOf(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>): Pair<String, String> {
        val questionnaire = toolCall.questionnaire ?: return "" to ""
        val pairs = questionnaire.questions.mapIndexedNotNull { index, question ->
            val r = responses.getOrNull(index)?.takeIf { it.question == question.prompt }
                ?: responses.firstOrNull { it.question == question.prompt } ?: return@mapIndexedNotNull null
            if (r.skipped == true) return@mapIndexedNotNull null
            val answers = r.selectedOptionIds.orEmpty().map { id -> question.options.firstOrNull { it.id == id }?.label ?: id } +
                listOfNotNull(r.writeInResponse?.trim()?.takeIf { it.isNotBlank() })
            if (answers.isEmpty()) return@mapIndexedNotNull null
            question.prompt to answers
        }
        if (pairs.isEmpty()) return "" to ""
        val reply = if (pairs.size == 1) "${pairs.first().first}: ${pairs.first().second.joinToString(", ")}"
        else pairs.joinToString("\n") { (prompt, answers) -> "$prompt: ${answers.joinToString(", ")}" }
        val card = pairs.joinToString("\n") { (prompt, answers) -> "• $prompt: ${answers.joinToString(", ")}" }
        return reply to card
    }

    // ------------------------------------------------------------------ queue

    private suspend fun refreshQueue(threadId: String) {
        val res = client.rpc("thread/queue/list", buildJsonObject { put("threadId", threadId) }).getOrNull() ?: return
        if (attachedId != threadId) return
        _queuedMessages.value = res.obj().a("data").orEmpty().mapNotNull { it.obj() }.mapNotNull { q ->
            val id = q.str("id") ?: return@mapNotNull null
            val parts = q.a("input").orEmpty().mapNotNull { it.obj() }
            QueuedMessage(
                id = id,
                text = parts.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text").orEmpty() },
                attachmentCount = parts.count { it.str("type") != "text" }
            )
        }
    }

    /** "Send now": the queued message joins the running turn (Codex reads it at its next step) instead of waiting. */
    override fun sendQueuedNow(id: String) {
        backendScope.launch(worker) {
            val tid = attachedId ?: return@launch
            val turnId = transcript.activeTurnId
            if (turnId == null) {
                client.rpc("thread/queue/start", buildJsonObject { put("threadId", tid); put("queuedSubmissionId", id) })
                return@launch
            }
            val item = client.rpc("thread/queue/list", buildJsonObject { put("threadId", tid) }).getOrNull()
                .obj().a("data").orEmpty().mapNotNull { it.obj() }.firstOrNull { it.str("id") == id } ?: return@launch
            client.rpc("thread/queue/delete", buildJsonObject { put("threadId", tid); put("queuedSubmissionId", id) })
            client.rpc("turn/steer", buildJsonObject {
                put("threadId", tid); put("expectedTurnId", turnId); put("input", item.a("input") ?: JsonArray(emptyList()))
                item.str("clientUserMessageId")?.let { put("clientUserMessageId", it) }
            }).onFailure {
                // the turn ended meanwhile: queue it again so it runs next
                client.rpc("thread/queue/add", buildJsonObject {
                    put("threadId", tid); put("input", item.a("input") ?: JsonArray(emptyList()))
                    put("clientUserMessageId", item.str("clientUserMessageId") ?: ("agm_" + UUID.randomUUID()))
                })
            }
            refreshQueue(tid)
        }
    }

    override fun deleteQueued(id: String) {
        backendScope.launch(worker) {
            val tid = attachedId ?: return@launch
            client.rpc("thread/queue/delete", buildJsonObject { put("threadId", tid); put("queuedSubmissionId", id) })
                .onFailure { _toasts.tryEmit("Could not remove the message: ${it.message}") }
            refreshQueue(tid)
        }
    }

    // ------------------------------------------------------------------ events

    private suspend fun handleFrame(f: JsonObject) {
        when (f.str("type")) {
            "bridge_state" -> {
                val st = f.o("state")
                pendingAll.clear()
                st.a("pending").orEmpty().mapNotNull { it.obj() }.forEach { r ->
                    val key = r.str("key") ?: return@forEach
                    pendingAll[key] = pendingOf(key, r.str("method").orEmpty(), r.o("params") ?: JsonObject(emptyMap()))
                }
                val next = st.long("next_seq") ?: 0L
                val bufStart = st.long("buffer_start") ?: 0L
                when (f.str("event")) {
                    "attached" -> {
                        val since = lastSeq + 1
                        val missed = lastSeq >= 0 && (bufStart > since || next < since)
                        lastSeq = next - 1
                        if (syncContextTarget() || missed) resetContextState()
                        if (missed) resync()
                        if (_state.value != CodexState.READY) backendScope.launch { refreshStatus() }
                    }
                    "exited" -> {
                        resetContextState()
                        // every running turn ended with the process
                        running.clear()
                        publishConversations()
                        attachedId?.takeIf { it in created && transcript.isTurnActive }?.let { reload(it) }
                        f.str("error")?.takeIf { it.isNotBlank() }?.let { _toasts.tryEmit("Codex stopped: ${it.take(160)}") }
                    }
                }
                emitNow()
            }
            "bridge_line" -> {
                f.long("seq")?.let { if (it > lastSeq) lastSeq = it }
                val d = f.o("data") ?: return
                val method = d.str("method") ?: return
                val params = d.o("params") ?: JsonObject(emptyMap())
                val key = f.str("key")
                if (d.containsKey("id") && key != null) {
                    val p = pendingOf(key, method, params)
                    if (skipQuestions && p.isQuestion && p.threadId == attachedId) {
                        client.reply(key, buildJsonObject { put("answers", JsonObject(emptyMap())) })
                        return
                    }
                    pendingAll[key] = p
                    if (p.threadId == attachedId) emitNow() else publishPendingState()
                } else {
                    handleNotification(method, params, key)
                }
            }
        }
    }

    private fun pendingOf(key: String, method: String, params: JsonObject) = CodexPending(
        key = key, method = method, params = params,
        threadId = params.str("threadId") ?: params.str("conversationId"),
        turnId = params.str("turnId"),
        itemId = params.str("itemId") ?: params.str("callId")
    )

    private suspend fun handleNotification(method: String, p: JsonObject, key: String?) {
        val tid = p.str("threadId") ?: p.o("thread").str("id")
        // a hidden thread that only makes a title: its reply is the title, nothing of it shows anywhere
        if (tid != null && titleRuns.containsKey(tid)) {
            if (method == "item/completed" && p.o("item").str("type") == "agentMessage") p.o("item").str("text")?.let { titleAnswers[tid] = it }
            if (method == "turn/completed") titleRuns[tid]?.complete(titleAnswers.remove(tid))
            return
        }
        when (method) {
            "serverRequest/resolved" -> if (key != null && pendingAll.remove(key) != null) {
                if (tid == attachedId) emitNow() else publishPendingState()
            }
            "thread/status/changed" -> if (tid != null) {
                val active = p.o("status").str("type") == "active"
                if (if (active) running.add(tid) else running.remove(tid)) publishConversations()
                if (!active && tid == attachedId && transcript.isTurnActive && p.o("status").str("type") == "idle") {
                    transcript.settleAll()
                    emitSoon()
                }
            }
            "thread/started", "thread/archived", "thread/unarchived", "thread/deleted" -> scheduleRefresh()
            "skills/changed" -> refreshSkills(force = false)
            "thread/name/updated" -> if (tid != null) p.str("threadName")?.let { applyTitle(tid, it) }
            "account/rateLimits/updated" -> limitsOf(p.o("rateLimits"))?.let { _rateLimits.value = it }
            "account/updated" -> backendScope.launch { refreshAccount() }
            "account/login/completed" -> {
                val completedId = p.str("loginId")
                val currentLogin = _login.value?.loginId == completedId
                if (p.str("success") == "true") {
                    _toasts.tryEmit("Signed in to Codex")
                    if (currentLogin) {
                        // account first, login after: observers must never see "no login pending and
                        // no account" on the success path (the sign-in dialog flashed Failed there)
                        refreshAccount()
                        if (_login.value?.loginId == completedId) _login.value = null
                    } else {
                        backendScope.launch { refreshAccount() }
                    }
                    backendScope.launch { refreshModels(); refreshThreads() }
                } else {
                    val err = p.str("error")
                    if (currentLogin) {
                        _login.value = null
                        _loginError.value = err?.takeIf { it.isNotBlank() } ?: "Sign-in failed"
                    }
                    err?.takeIf { it != "Login was not completed" }?.let { _toasts.tryEmit("Codex sign-in failed: $it") }
                }
            }
            "thread/queue/changed" -> if (tid != null && tid == attachedId) refreshQueue(tid)
            "thread/tokenUsage/updated" -> if (tid != null) {
                val usage = p.o("tokenUsage")
                val last = usage.o("last")
                val input = last.long("inputTokens")
                val output = last.long("outputTokens")
                val used = last.long("totalTokens") ?: if (input != null && output != null) input + output else null
                if (used != null && used >= 0) {
                    val reading = CodexContextReading(input, last.long("cachedInputTokens") ?: 0L, output,
                        used, usage.long("modelContextWindow")?.takeIf { it > 0 })
                    val turn = p.str("turnId")
                    if (tid == attachedId && (!client.remote || boxScope.isCurrent(attachedScope))) {
                        syncContextTarget()
                        val latest = transcript.activeTurnId ?: transcript.turnIds().lastOrNull()
                        val sourceModel = latest?.let { transcript.turnOfItem("turn_$it")?.model }
                            ?.takeIf { it.isNotBlank() } ?: transcript.model
                        val scope = contextScope(tid)
                        if ((turn == null || turn == latest) &&
                            isCodexTokenUsageVerified(scope, turnContext, sourceModel)
                        ) contextFeed.publish(scope, reading)
                    }
                    val readings = contextByThread.value - tid + (tid to reading)
                    if (readings != contextByThread.value) {
                        contextByThread.value = if (readings.size <= 32) readings else readings - readings.keys.first()
                    }
                }
            }
            "item/completed" -> if (tid != null && p.o("item").str("type") == "contextCompaction") {
                if (tid == attachedId) contextFeed.invalidate(contextScope(tid))
                contextByThread.value = contextByThread.value - tid
            }
            "configWarning" -> {
                val fields = listOfNotNull(p.str("summary"), p.str("details"), p.str("path"))
                val warning = fields.joinToString("\n")
                if (warning.isNotBlank() && warning !in _configWarnings.value) {
                    _configWarnings.value = (_configWarnings.value + warning).takeLast(20)
                    fields.firstOrNull()?.let { _toasts.tryEmit(it) }
                }
            }
            "model/rerouted" -> if (tid == attachedId) {
                if (isIsolated) {
                    _conversationError.value = "The requested Codex model is unavailable."
                    stopStreaming()
                } else {
                    _toasts.tryEmit("Codex switched from ${p.str("fromModel")} to ${p.str("toModel")}")
                }
            }
        }
        if (tid != null && tid != attachedId) {
            // a reply running in a chat that is not on screen: keep its live copy current
            if (method == "turn/started" && tid in sentTo && shadows.size < MAX_SHADOWS) shadows.getOrPut(tid) { CodexTranscript(tid) }
            shadows[tid]?.let { sh ->
                sh.apply(method, p)
                val idle = method == "thread/status/changed" && p.o("status").str("type") != "active"
                if (method == "turn/completed" || idle) shadows.remove(tid)
            }
            return
        }
        if (tid == null) return
        when (method) {
            "turn/started" -> {
                syncContextTarget()
                turnContext = contextScope(tid)
                turnStartedAt[tid] = System.nanoTime()
                _notice.value = null
            }
            "error" -> if (p.str("willRetry") == "true") _notice.value = L.agent.codexChatBackend.reconnectingO(p.o("error").str("message").orEmpty().take(140))
        }
        val changed = transcript.apply(method, p)
        if (method == "turn/completed") {
            _notice.value = null
            emitNow()
            requestTitleOnce(tid)
            onTurnFinished()
            // the plan's usage after each reply (like Claude's and Antigravity's)
            refreshRateLimitsSoon()
            // the stored chat is the reference (final items): load it again once the turn is over
            val id = tid
            backendScope.launch(worker) {
                delay(500)
                if (attachedId == id && !transcript.isTurnActive) reload(id, latestOnly = true)
                scheduleRefresh()
            }
            return
        }
        if (changed) emitSoon()
    }

    /** Every model Codex offers, hidden ones included (the title model can be hidden). */
    @Volatile private var allModelIds: Set<String> = emptySet()
    /** Hidden title threads: their reply ends here. */
    private val titleRuns = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.CompletableDeferred<String?>>()
    private val titleAnswers = java.util.concurrent.ConcurrentHashMap<String, String>()
    /** Chats already asked for a title in this run of the app. */
    private val titleAsked = java.util.Collections.synchronizedSet(HashSet<String>())
    /** Chats renamed by the user or a caller (id → title): their title is never replaced by the automatic one. */
    private val customTitles = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Codex's app-server never names a chat: its own terminal app does, after the first message, by running one turn in
     * a hidden read-only thread (its small title model at low effort when the plan has it) and saving the answer with
     * `thread/name/set`. The same here, once, after the first reply of a new chat. The hidden thread gets no chat
     * history: only the title instructions and the first message (plus the tool text every Codex thread carries).
     */
    private fun requestTitleOnce(threadId: String) {
        if (isIsolated) return
        if (threadId !in createdSnapshot() || customTitles.containsKey(threadId)) return
        val prompts = transcript.prompts()
        if (prompts.size != 1 || !titleAsked.add(threadId)) return
        val raw = prompts.first()
        val typed = ai.antigem.data.remote.PromptExpansion.cleanTitle(raw).trim()
        val files = ai.antigem.data.files.AttachedFiles.parse(raw).map { it.path.substringAfterLast('/') }
        val subject = listOfNotNull(
            typed.takeIf { it.isNotBlank() },
            files.takeIf { it.isNotEmpty() }?.let { "Attached files: " + it.joinToString(", ") }
        ).joinToString("\n")
        if (subject.isBlank()) return
        val model = if (TITLE_MODEL in allModelIds && _account.value != null) TITLE_MODEL else _selectedModelId.value
        backendScope.launch {
            // like Codex's own app: no MCP servers for the hidden thread (nothing to start, nothing it could call)
            val mcp = mcpServerNames().getOrDefault(emptySet())
            val temp = client.rpc("thread/start", buildJsonObject {
                if (model.isNotBlank()) put("model", model)
                put("sandbox", "read-only")
                put("approvalPolicy", "never")
                put("ephemeral", true)
                // as small as app-server allows (measured ~8.3k input tokens instead of ~12k): no environments, extra
                // tools or workspace roots (like Codex's own app), and a one-line base prompt instead of the coding one
                put("environments", JsonArray(emptyList()))
                put("dynamicTools", JsonArray(emptyList()))
                put("runtimeWorkspaceRoots", JsonArray(emptyList()))
                put("selectedCapabilityRoots", JsonArray(emptyList()))
                put("baseInstructions", "You write short titles for chats. Follow the user's instructions exactly.")
                if (mcp.isNotEmpty()) put("config", buildJsonObject {
                    put("mcp_servers", buildJsonObject { mcp.forEach { name -> put(name, buildJsonObject { put("enabled", false) }) } })
                })
            }).getOrNull().obj().o("thread").str("id") ?: return@launch
            val done = kotlinx.coroutines.CompletableDeferred<String?>()
            titleRuns[temp] = done
            try {
                val prompt = titlePrompt(subject)
                val started = client.rpc("turn/start", buildJsonObject {
                    put("threadId", temp)
                    put("input", JsonArray(listOf(textInput(prompt))))
                    put("outputSchema", TITLE_SCHEMA)
                    if (model == TITLE_MODEL) put("effort", "low")
                })
                if (started.isFailure) return@launch
                val answer = kotlinx.coroutines.withTimeoutOrNull(90_000) { done.await() } ?: return@launch
                val title = runCatching { CodexJson.parseToJsonElement(answer).obj().str("title") }.getOrNull()
                    ?.let { ai.antigem.data.remote.PromptExpansion.cleanTitle(it).trim().take(60) }
                    ?.takeIf { it.isNotBlank() } ?: return@launch
                // a rename while the title was being made wins
                if (customTitles.containsKey(threadId)) return@launch
                client.rpc("thread/name/set", buildJsonObject { put("threadId", threadId); put("name", title) })
                    .onSuccess {
                        // and one that landed while this was saving is put back
                        val custom = customTitles[threadId]
                        if (custom != null) {
                            client.rpc("thread/name/set", buildJsonObject { put("threadId", threadId); put("name", custom) })
                            backendScope.launch(worker) { applyTitle(threadId, custom) }
                        } else {
                            backendScope.launch(worker) { applyTitle(threadId, title) }
                        }
                    }
            } finally {
                titleRuns.remove(temp)
                titleAnswers.remove(temp)
                client.rpc("thread/unsubscribe", buildJsonObject { put("threadId", temp) })
            }
        }
    }

    /** Codex's own title instructions (its terminal app), at most 960 bytes in all. */
    private fun titlePrompt(subject: String): String {
        val prefix = "Generate a concise, single-line task title of at most 36 characters and under five words where possible. " +
            "Start with an imperative verb. Capitalize only the first word unless the user's language, proper nouns, acronyms, " +
            "or code terms require otherwise. Preserve ticket references exactly. Write in the user's language. " +
            "Do not use quotes, markdown, or trailing punctuation. Do not answer the request.\n\nUser prompt:\n"
        val room = 960 - prefix.toByteArray().size
        val sb = StringBuilder()
        var used = 0
        for (ch in subject.trim()) {
            val n = ch.toString().toByteArray().size
            if (used + n > room) break
            sb.append(ch)
            used += n
        }
        return prefix + sb
    }

    private fun applyTitle(id: String, title: String) {
        lastServerList = lastServerList.map { if (it.id == id) it.copy(title = title) else it }
        localConversations[id]?.let { localConversations[id] = it.copy(title = title) }
        publishConversations()
        store.currentConversation.value?.takeIf { it.id == id }?.let { store.currentConversation.value = it.copy(title = title) }
    }

    /** Everything that may have been missed while the event stream was down (on [worker]). */
    private suspend fun resync() {
        scheduleRefresh()
        attachedId?.takeIf { it in createdSnapshot() }?.let { reload(it, latestOnly = true) }
    }

    private fun scheduleRefresh() {
        if (refreshJob?.isActive == true) return
        refreshJob = backendScope.launch {
            delay(700)
            refreshThreads()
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
        publishPendingState()
        val id = attachedId ?: return
        val scope = attachedScope
        // a late answer from another box (or an older attachment) never reaches the cache or the UI
        if (client.remote && (scope == null || !boxScope.isCurrent(scope))) {
            if (!transcript.isTurnActive) _isStreaming.value = false
            return
        }
        // a chat opened before the one now wanted: nothing of it goes on screen
        if (wantedId != null && wantedId != id) return
        if (loadingHistory) return
        val mine = pendingAll.values.filter { it.threadId == id }
        val awaiting = mine.filter { !it.isQuestion }.mapNotNull { it.itemId }.toSet()
        val question = mine.firstOrNull { it.isQuestion }?.let { q ->
            CodexTranscript.Question(q.key, q.turnId, q.params.a("questions").orEmpty().mapNotNull { it.obj() })
        }
        val list = ai.antigem.ui.chat.ChatPerf.emit { transcript.toChatMessages(id, awaiting, question) }
        _messages.value = list
        // stale-while-revalidate: a Box chat opened again draws this at once (an empty answer drops it)
        scope?.let { CloudSnapshotCache.putAuthoritative(CloudSnapshotCache.key(it.boxKey, "codex", id), list) }
        _pendingApprovals.value = mine.filter { !it.isQuestion }
        _pendingQuestions.value = mine.filter { it.isQuestion }
        _isStreaming.value = transcript.isTurnActive
        _lastPlan.value = if (transcript.isTurnActive) null else transcript.lastPlan
    }

    /** Leaves plan mode and asks Codex to carry out the plan it proposed. */
    fun implementPlan() {
        setPlanMode(false)
        _lastPlan.value = null
        sendMessage("Implement the plan.")
    }

    // ------------------------------------------------------------------ helpers

    private fun textInput(text: String) = buildJsonObject {
        put("type", "text"); put("text", text); put("text_elements", JsonArray(emptyList()))
    }

    private fun defaultWorkspaceUri(): String {
        val path = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path.orEmpty()
        return if (path.isBlank()) "" else if (path.startsWith("file://")) path else "file://$path"
    }

    private fun workspacePath(conv: Conversation): String? = conv.workspaceUri.removePrefix("file://").takeIf { it.startsWith("/") }

    companion object {
        @Volatile private var threadPrefs: CodexPreferences? = null

        /** About how many chars of whole turns a chat opens with, and how many more each [loadOlder] adds. */
        private const val PAGE_CHARS = 400_000
        /** Turns asked in the first `thread/turns/list` call of a load (then twice as many each call, up to [TURN_PAGE]). */
        private const val FIRST_TURNS = 3
        private const val TURN_PAGE = 30
        /** Messages of the open chat above which [trimToNewest] goes back to its newest turns. */
        private const val TRIM_MESSAGES = 80
        private const val TAG = "CodexBackend"
        /** A Codex thread id: a strict UUID (Java's UUID.fromString accepts malformed segment lengths). */
        private val THREAD_ID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        /** Live copies kept of chats replying while not on screen. */
        private const val MAX_SHADOWS = 12
        /** Chats whose dismissed question cards are kept while the app runs. */
        private const val MAX_QUESTION_STATES = 128

        /** The small model Codex's own app names chats with (when the plan offers it; else the chat's model). */
        private const val TITLE_MODEL = "gpt-5.6-luna"
        /** One title of at most 36 characters, as Codex's own app asks for it. */
        private val TITLE_SCHEMA = buildJsonObject {
            put("type", "object")
            put("properties", buildJsonObject {
                put("title", buildJsonObject { put("type", "string"); put("minLength", 1); put("maxLength", 36) })
            })
            put("required", JsonArray(listOf(kotlinx.serialization.json.JsonPrimitive("title"))))
            put("additionalProperties", false)
        }

        /**
         * Sets the reasoning effort of any Codex thread, open or not (the app-server keeps it with the thread):
         * applies to its next turn. Works without a local backend, for a chat the app does not have open.
         */
        suspend fun setEffortOfThread(threadId: String, effort: String, client: CodexBridgeClient = CodexBridgeClient()): Result<Unit> =
            client.rpc("thread/settings/update", buildJsonObject {
                put("threadId", threadId)
                put("effort", JsonPrimitive(effort))
            }).map {
                threadPrefs?.let { prefs ->
                    if (effort.isBlank()) prefs.clearEffortOf(threadId)
                    else prefs.setEffortOf(threadId, effort)
                }
                Unit
            }

        /** Codex's own commands in the "/" menu of a Codex chat. */
        val BUILTIN_COMMANDS get() = listOf(
            ai.antigem.data.remote.SlashCommandItem("compact", "/compact", L.agent.codexChatBackend.summarizeTheChatSoFarTo, "command"),
            ai.antigem.data.remote.SlashCommandItem("review", "/review", L.agent.codexChatBackend.reviewTheUncommittedChangesOrReview, "command"),
            ai.antigem.data.remote.SlashCommandItem("plan", "/plan", L.agent.codexChatBackend.planModePlanBeforeChangingAnything, "command"),
            ai.antigem.data.remote.SlashCommandItem("fork", "/fork", L.agent.codexChatBackend.copyThisChatIntoANew, "command"),
            ai.antigem.data.remote.SlashCommandItem("model", "/model", L.agent.codexChatBackend.pickTheModel, "app"),
            ai.antigem.data.remote.SlashCommandItem("status", "/status", L.agent.codexChatBackend.accountUsageLimitsAndSettings, "app"),
            ai.antigem.data.remote.SlashCommandItem("mcp", "/mcp", L.agent.codexChatBackend.mcpServersCodexCanUse, "app"),
            ai.antigem.data.remote.SlashCommandItem("new", "/new", L.agent.codexChatBackend.startANewCodexChat, "app")
        )
    }
}
