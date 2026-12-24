package ai.antigem.data.agent.fx

import android.app.Application
import android.util.Log
import ai.antigem.BuildConfig
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.a
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.daemon.IdeApiClient
import ai.antigem.data.remote.HostFileUri
import ai.antigem.data.remote.SlashCommandItem
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.ModelFamily
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import java.io.File
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/**
 * The ACP `systemPrompt` that carries a team member's persona into its fx session: an array of content blocks,
 * as the bridge's fx 0.0.20 takes it (a text block only, no mode wrapper).
 */
internal fun fxSystemPrompt(persona: String): JsonArray = JsonArray(listOf(buildJsonObject {
    put("type", "text")
    put("text", persona)
}))

/**
 * The params of `session/new` ([sessionId] null) or `session/load` / `session/resume`: the working folder, the
 * ACP MCP servers (HTTP objects with their headers: credentials, never logged) and the team persona when the
 * agent advertises a system prompt.
 */
internal fun fxSessionParams(
    cwd: String,
    mcpServers: JsonArray,
    persona: String?,
    supportsSystemPrompt: Boolean,
    sessionId: String? = null
): JsonObject = buildJsonObject {
    sessionId?.let { put("sessionId", it) }
    put("cwd", cwd)
    put("mcpServers", mcpServers)
    if (supportsSystemPrompt && !persona.isNullOrBlank()) put("systemPrompt", fxSystemPrompt(persona))
}

/** ACP takes headers/env as a list of {name,value}, never a JSON map. Values are credentials: never logged. */
private fun fxNameValueList(values: JsonObject): JsonArray = JsonArray(
    values.entries.mapNotNull { (name, value) ->
        val text = (value as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
        buildJsonObject {
            put("name", name)
            put("value", text)
        }
    }
)

/** A remote MCP URL ACP can dial: an absolute http(s) URL with a host. Null for anything else. */
private fun fxRemoteMcpUrl(raw: String): String? {
    val url = raw.trim()
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase()
    if (scheme != "http" && scheme != "https") return null
    if (uri.host.isNullOrBlank()) return null
    return url
}

/** A stdio entry's args: every one a string. Null when the list is malformed, so the whole entry is dropped. */
private fun fxStringArgs(element: JsonElement?): List<String>? {
    if (element == null || element is JsonNull) return emptyList()
    val array = element as? JsonArray ?: return null
    return array.map { (it as? JsonPrimitive)?.takeIf { arg -> arg.isString }?.content ?: return null }
}

/**
 * The ACP MCP servers of the app's own MCP config (`mcpServers` in mcp_config.json, the list Settings → MCP
 * shows): a stdio entry keeps its command, args and env; a remote one its URL and headers (http, or sse when
 * the config says so). A disabled or malformed entry is skipped, never turned into a broken command: a URL
 * must be http(s) with a host, and a stdio entry with a mixed-type args list is dropped as a whole. The
 * entries carry credentials, so nothing here is ever logged.
 */
internal fun fxMcpServersFromConfig(raw: String?): JsonArray {
    if (raw.isNullOrBlank()) return JsonArray(emptyList())
    val servers = runCatching { FxJson.parseToJsonElement(raw).obj()?.o("mcpServers") }.getOrNull()
        ?: return JsonArray(emptyList())
    return buildJsonArray {
        for ((rawName, element) in servers) {
            val name = rawName.trim()
            val entry = element.obj() ?: continue
            if (name.isEmpty()) continue
            if ((entry["disabled"] as? JsonPrimitive)?.booleanOrNull == true) continue
            val url = entry.str("serverUrl")?.trim().orEmpty().ifBlank { entry.str("url")?.trim().orEmpty() }
            if (url.isNotBlank()) {
                // fx ACP rejects http/sse transports with "Unsupported MCP server transport"; keep stdio entries only
                continue
            }
            val command = entry.str("command")?.trim().orEmpty()
            // fx ACP requires an absolute executable path, no "type" field, and explicit args/env arrays
            if (!command.startsWith("/")) continue
            // a malformed args list rejects the entry: never keep the command with only the args that parsed
            val args = fxStringArgs(entry["args"]) ?: continue
            add(buildJsonObject {
                put("name", name)
                put("command", command)
                put("args", JsonArray(args.map { JsonPrimitive(it) }))
                put("env", entry.o("env")?.let(::fxNameValueList) ?: JsonArray(emptyList()))
            })
        }
    }
}

/**
 * The normal-chat servers and a team member's in one ACP list: one entry per server name, the team's entry
 * winning a clash (it is the session's own scoped server). Unnamed entries are all kept.
 */
internal fun fxMergeMcpServers(normal: JsonArray, team: JsonArray): JsonArray {
    if (normal.isEmpty() && team.isEmpty()) return normal
    val named = LinkedHashMap<String, JsonObject>()
    val unnamed = ArrayList<JsonObject>()
    for (element in normal + team) {
        val entry = element.obj() ?: continue
        val type = entry.str("type")?.trim()?.lowercase().orEmpty()
        val hasUrl = !entry.str("url").isNullOrBlank() || !entry.str("serverUrl").isNullOrBlank()
        val command = entry.str("command")?.trim().orEmpty()
        // fx ACP rejects http/sse transports and even "type":"stdio", requires absolute command, and requires env/args arrays
        if (hasUrl || (type.isNotEmpty() && type != "stdio") || !command.startsWith("/")) continue
        val rawArgs = entry["args"]
        val argsEl = when (rawArgs) {
            null -> JsonArray(emptyList())
            is JsonArray -> rawArgs
            else -> continue
        }
        val rawEnv = entry["env"]
        val envEl = when (rawEnv) {
            null -> JsonArray(emptyList())
            is JsonArray -> rawEnv
            else -> continue
        }
        val normalized = buildJsonObject {
            entry.forEach { (k, v) ->
                if (k != "type" && k != "command" && k != "args" && k != "env") put(k, v)
            }
            put("command", command)
            put("args", argsEl)
            put("env", envEl)
        }
        val name = entry.str("name")?.trim().orEmpty()
        if (name.isEmpty()) unnamed.add(normalized) else named[name] = normalized
    }
    return JsonArray(named.values.toList() + unnamed)
}

/** What to do about the permission mode picked in the app before a prompt. */
internal enum class FxModeAction { NONE, SET, ASSUME_ASK, REFUSE }

/**
 * Decides the mode switch: it is already there (NONE), it can be set (SET), ask is assumed because the process
 * was launched with `--ask` and the session's mode is not known yet (ASSUME_ASK), or it cannot be verified or
 * applied: refuse and abort the prompt rather than run with a wider mode than the user picked (fail closed).
 */
internal fun fxModeAction(requested: String, current: String, available: List<String>): FxModeAction = when {
    requested == current -> FxModeAction.NONE
    available.isEmpty() -> if (current.isBlank() && requested == FxPreferences.MODE_ASK) FxModeAction.ASSUME_ASK else FxModeAction.REFUSE
    requested !in available -> FxModeAction.REFUSE
    else -> FxModeAction.SET
}

/**
 * The ACP mode an option list reports (the "mode" select), or null when it has none. Used for live option
 * updates and for session loading alike, so a restored full-access session is never read as Ask.
 */
internal fun fxModeOf(options: List<FxConfigOption>): String? =
    options.firstOrNull { it.id == "mode" || it.category == "mode" }?.currentValue?.takeIf { it.isNotBlank() }

private val FX_EFFORT_IDS = setOf("effort", "reasoning_effort", "reasoning", "thinking", "thought_level")
private val FX_SPEED_IDS = setOf("fast", "speed", "fast_mode", "ultrafast")

/** The reasoning effort option, when this fx advertises one (0.0.20 does not: effort is a launch flag there). */
internal fun fxEffortOption(options: List<FxConfigOption>): FxConfigOption? =
    options.firstOrNull { it.category == "thought_level" || it.id in FX_EFFORT_IDS }

/** The speed option, when this fx advertises one (0.0.20 does not: speed is a launch flag there). */
internal fun fxSpeedOption(options: List<FxConfigOption>): FxConfigOption? =
    options.firstOrNull { it.category == "speed" || it.id in FX_SPEED_IDS }

/**
 * The model fx-ds runs when nothing was picked yet: the verified default of the pinned launcher config
 * (`~/.fx/settings.json` models). Only fills the picker before the first session - it is never sent as a
 * session choice unless the user keeps it. A custom provider uses the first model the bridge lists for it,
 * else its own id (never another provider's model).
 */
internal fun fxPinnedDefaultModel(provider: String, providers: List<FxProviderInfo> = emptyList()): String {
    val id = FxPreferences.normalizeProvider(provider)
    return when (id) {
        FxPreferences.PROVIDER_SAIL -> "deepseek-ai/DeepSeek-V4.1-Flash-1214"
        FxPreferences.PROVIDER_NANO -> "deepseek/deepseek-v4.1-flash-1214:thinking"
        else -> providers.firstOrNull { it.id == id }?.models?.firstOrNull()?.takeIf { it.isNotBlank() } ?: id
    }
}

/**
 * The model list a picker shows: every model the provider's bridge entry names, in its order, then every
 * ACP entry the bridge does not name. Where the ids overlap the richer ACP entry (name, description…) is
 * kept. The bridge and ACP lists are always merged, whatever their lengths, so a bridge-only model is
 * never discarded just because ACP advertised more entries. The saved and the active model stay listed
 * independently when neither list names them, and no id repeats.
 */
internal fun fxMergedModels(
    acpModels: List<AiModel>,
    providerModels: List<String>,
    saved: String = "",
    active: String = ""
): List<AiModel> {
    val bridge = providerModels.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    val acp = acpModels.filter { it.id.isNotBlank() }.distinctBy { it.id }
    val byId = acp.associateBy { it.id }
    val merged = LinkedHashMap<String, AiModel>()
    bridge.forEach { id ->
        merged[id] = byId[id] ?: AiModel(id = id, displayName = id, family = ModelFamily.OTHER, key = id)
    }
    // a genuine ACP entry the bridge no longer names is never dropped from the picker
    acp.forEach { merged.putIfAbsent(it.id, it) }
    // saved and active are separate on purpose: the active model must not hide the saved preference
    listOf(saved, active).map { it.trim() }.filter { it.isNotEmpty() }.forEach { id ->
        merged.putIfAbsent(
            id,
            byId[id] ?: AiModel(id = id, displayName = id, family = ModelFamily.OTHER, key = id)
        )
    }
    return merged.values.toList()
}

/**
 * The cached options as the picker shows them before a session: the app's saved model (only when this
 * provider lists it), effort and permission mode become their option values; everything else is kept.
 */
internal fun fxOptionsForPicker(
    cached: List<FxConfigOption>,
    model: String,
    effort: String,
    mode: String
): List<FxConfigOption> = cached.map { option ->
    when {
        option.id == "model" || option.category == "model" ->
            if (model.isNotBlank() && option.options.any { it.value == model }) option.copy(currentValue = model) else option
        option.id == "mode" || option.category == "mode" -> option.copy(currentValue = mode)
        option.category == "thought_level" || option.id in FX_EFFORT_IDS ->
            if (effort.isNotBlank() && option.options.any { it.value == effort }) option.copy(currentValue = effort) else option
        else -> option
    }
}

/** The mode list a config option carries (used when a session sends no separate modes object). */
internal fun modesFromOptions(options: List<FxConfigOption>): List<FxMode> =
    options.firstOrNull { it.id == "mode" || it.category == "mode" }?.options.orEmpty()
        .map { FxMode(it.value, it.name, it.description) }

/** Whether a turn of [sessionId] (made from [previousId]) belongs to the chat on screen: never another chat's. */
internal fun fxIsVisibleSession(visibleId: String?, sessionId: String, previousId: String): Boolean =
    visibleId != null && (visibleId == sessionId || visibleId == previousId)

/** How usable the fx bridge is, as the chat and settings show it. */
enum class FxState { IDLE, CHECKING, READY, OFFLINE, DISABLED, OUTDATED, ERROR }

/** One choice of an ACP config option (provider, model, mode…). */
@Serializable
data class FxConfigChoice(val value: String, val name: String, val description: String = "")

/** One ACP config option a session advertises (`configOptions` of session/new and session/load). */
@Serializable
data class FxConfigOption(
    val id: String,
    val name: String,
    val description: String = "",
    val category: String = "",
    val type: String = "",
    val currentValue: String = "",
    val options: List<FxConfigChoice> = emptyList()
)

/** One ACP session mode (`modes.availableModes`). */
data class FxMode(val id: String, val name: String, val description: String = "")

/** One option of an ACP permission request. kind: allow_once, allow_always, reject_once, reject_always. */
data class FxPermissionOption(val optionId: String, val name: String, val kind: String = "")

/** A permission fx waits on, shown as a card in the chat and answered by its tool card id. */
data class FxPendingPermission(
    val cardId: String,
    val requestId: JsonElement,
    val sessionId: String,
    val title: String,
    val toolName: String,
    val options: List<FxPermissionOption>
)

/**
 * fx chat backend: the ACP agent (`fx-ds <provider> acp --ask`, any provider the bridge lists) that the selected
 * machine's bridge runs, one process per WebSocket connection to `/api/fx/acp`.
 *
 * It lists saved sessions (`session/list`), opens one by replaying its history (`session/load`, or `session/resume`
 * when the agent cannot load), makes a fresh one (`session/new`), sends prompts and streams their updates
 * (messages, thoughts, tool calls, plans), answers permission requests (fail closed: anything not answered is
 * cancelled), and switches the ACP model / effort / mode options the session advertises.
 */
class FxChatBackend(
    private val application: Application,
    private val backendScope: CoroutineScope,
    private val store: ChatSessionStore,
    val prefs: FxPreferences,
    private val client: FxAcpClient = FxAcpClient(prefs)
) : AgentChatBackend {

    override val kind = AgentKind.FX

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

    /** The chat on screen is replying (the same flag as [isStreaming]). */
    override val isCurrentChatActivelyRunning: StateFlow<Boolean> = _isStreaming.asStateFlow()

    private val _state = MutableStateFlow(FxState.IDLE)
    val state: StateFlow<FxState> = _state.asStateFlow()

    /** The provider new processes run with (any provider the bridge lists). */
    val provider: StateFlow<String> = prefs.provider

    private val _availableProviders = MutableStateFlow(FxPreferences.PROVIDERS.map { FxProviderInfo(it, it) })
    /** The providers fx's config lists, for the pickers; the legacy pair until the bridge answers. */
    val availableProviders: StateFlow<List<FxProviderInfo>> = _availableProviders.asStateFlow()
    @Volatile private var providersReadAt = 0L

    /**
     * Re-reads the provider list from the bridge. It never wakes a suspended Box on its own ([force] is a
     * user-opened sheet or settings page), and a failed read keeps the last known list.
     */
    fun refreshProviders(force: Boolean = false) {
        if (!shouldReadProviders(force)) return
        backendScope.launch { readProviders() }
    }

    private fun shouldReadProviders(force: Boolean): Boolean {
        if (!prefs.isBridgeConfigured()) return false
        if (!force && prefs.remote && !DshPreferences.isAutoConnectCloud(application)) return false
        if (!force && now() - providersReadAt < PROVIDERS_TTL_MS) return false
        providersReadAt = now()
        return true
    }

    /** The model sheet's refresh waits for this read, so it never republishes one synthetic model first. */
    private suspend fun refreshProvidersNow() {
        if (shouldReadProviders(true)) readProviders()
    }

    private suspend fun readProviders() {
        client.providers().onSuccess { list ->
            if (list.isNotEmpty()) {
                _availableProviders.value = list
                sanitizeEffortForCurrentModel()
                // a provider list that arrived late fills the picker in at once (no one-model flash)
                syncModelsFromProviders()
            }
        }
    }

    /** The provider's bridge entry, matched by canonical id (`nano` and `nanogpt-custom` are one). */
    private fun providerInfoOf(provider: String): FxProviderInfo? {
        val canonical = FxPreferences.canonicalProvider(provider)
        return _availableProviders.value.firstOrNull { FxPreferences.canonicalProvider(it.id) == canonical }
    }

    /**
     * The reasoning levels the bridge declares for one provider's model, or null while the bridge has not
     * answered for that model (an old bridge, or a model it does not name). An empty list is a real
     * answer: the model offers no levels, only the default. Mirrors the DSH/Codex `effortsOf` pattern.
     */
    fun effortsFor(provider: String, model: String): List<String>? =
        providerInfoOf(provider)?.modelEfforts?.get(model.trim())

    /**
     * Drops the saved effort when the current provider's current model does not offer it (the bridge
     * would 400 the launch, and the pill must never show a level that will not run). Unknown levels
     * (no bridge answer yet) are left alone.
     */
    private fun sanitizeEffortForCurrentModel() {
        val levels = effortsFor(prefs.currentProvider(), prefs.currentModel()) ?: return
        val current = prefs.currentEffort()
        if (current.isNotBlank() && !current.equals("auto", ignoreCase = true) &&
            levels.none { it.equals(current, ignoreCase = true) }
        ) {
            prefs.setEffort("")
            _effort.value = ""
        }
    }

    /** The picker's list for the current provider: ACP's options merged with the bridge's models. */
    private fun mergedModelsFor(acpModels: List<AiModel>, saved: String = "", active: String = ""): List<AiModel> =
        fxMergedModels(acpModels, providerInfoOf(prefs.currentProvider())?.models.orEmpty(), saved, active)

    /**
     * Rebuilds [availableModels] from the raw ACP list and the current provider list. The two inputs are
     * kept apart on purpose: a later provider answer still reaches the picker when the merged list already
     * holds several models.
     */
    private fun syncModelsFromProviders() {
        val saved = prefs.currentModel()
        val bridgeModels = providerInfoOf(prefs.currentProvider())?.models.orEmpty()
        val fallbackDefault = if (rawAcpModels.isEmpty() && bridgeModels.isEmpty() && saved.isBlank()) {
            fxPinnedDefaultModel(prefs.currentProvider(), _availableProviders.value)
        } else {
            ""
        }
        val active = if (_isShowingDefaultModel.value) fallbackDefault else _selectedModelId.value
        val merged = fxMergedModels(rawAcpModels, bridgeModels, saved, active)
        _availableModels.value = merged
        if (_isShowingDefaultModel.value && saved.isBlank() && merged.isNotEmpty() &&
            merged.none { it.id == _selectedModelId.value }
        ) {
            _selectedModelId.value = merged.first().id
        }
        _isShowingDefaultModel.value = _isShowingDefaultModel.value && merged.size <= 1
    }

    /**
     * Switches the provider. The next connection runs the other fx process, but a turn that is running is
     * never cancelled for it: the connection is replaced when the last turn ends. The picker shows the new
     * provider's cached options at once (no connection is opened here).
     */
    fun setProvider(value: String) {
        val next = FxPreferences.normalizeProvider(value)
        // nano and nanogpt-custom are one provider: no reconnect for a different name of it
        val changed = FxPreferences.canonicalProvider(prefs.currentProvider()) != FxPreferences.canonicalProvider(next)
        prefs.setProvider(next)
        sanitizeEffortForCurrentModel()
        // the picker follows at once (each provider has its own model and effort), even when another
        // instance already saved the switch
        publishCachedOptions()
        if (!changed) return
        backendScope.launch { requestReconnect() }
    }

    /**
     * Drops the old process and state for a launch flag (provider, effort or speed) it cannot change live.
     * While a turn runs the reconnect waits for its end: the turn is never cancelled.
     */
    private fun requestReconnect() {
        // one block: a turn starting between the check and the flag would leave the reconnect lost
        val busy = synchronized(lock) {
            if (running.isNotEmpty()) {
                reconnectPending = true
                true
            } else false
        }
        if (busy) return
        cancelPermissions(null)
        disconnect()
        _state.value = FxState.IDLE
    }

    private val _configOptions = MutableStateFlow<List<FxConfigOption>>(emptyList())
    /** The ACP options of the chat on screen (provider, model, mode…). */
    val configOptions: StateFlow<List<FxConfigOption>> = _configOptions.asStateFlow()
    private val _modes = MutableStateFlow<List<FxMode>>(emptyList())
    val modes: StateFlow<List<FxMode>> = _modes.asStateFlow()
    private val _modeId = MutableStateFlow("")
    /** The chat's current ACP mode id (ask, auto, full-access…). */
    val modeId: StateFlow<String> = _modeId.asStateFlow()

    private val _availableModels = MutableStateFlow<List<AiModel>>(emptyList())
    override val availableModels: StateFlow<List<AiModel>> = _availableModels.asStateFlow()
    /** The ACP model list as last advertised, before the provider's bridge models are merged in. */
    @Volatile private var rawAcpModels: List<AiModel> = emptyList()
    private val _isShowingDefaultModel = MutableStateFlow(false)
    /**
     * Whether [availableModels] is only the pinned default model, before a session advertised its own
     * options: the pickers then show the provider's real count from the bridge, not this one entry.
     */
    val isShowingDefaultModel: StateFlow<Boolean> = _isShowingDefaultModel.asStateFlow()
    private val _isRefreshingModels = MutableStateFlow(false)
    val isRefreshingModels: StateFlow<Boolean> = _isRefreshingModels.asStateFlow()
    private val _selectedModelId = MutableStateFlow(prefs.model.value)
    override val selectedModelId: StateFlow<String> = _selectedModelId.asStateFlow()
    private val _efforts = MutableStateFlow<List<String>>(emptyList())
    val efforts: StateFlow<List<String>> = _efforts.asStateFlow()
    private val _effort = MutableStateFlow(prefs.effort.value)
    val effort: StateFlow<String> = _effort.asStateFlow()

    private val _agentCommands = MutableStateFlow<List<SlashCommandItem>>(emptyList())
    private val _appSkills = MutableStateFlow<List<SlashCommandItem>>(emptyList())
    /** The agent's own commands (ACP available_commands_update) and the app's fx skills. */
    val slashCommands: StateFlow<List<SlashCommandItem>> =
        combine(_agentCommands, _appSkills) { agent, skills -> agent + skills }
            .stateIn(backendScope, SharingStarted.Eagerly, emptyList())

    private val _pendingPermissions = MutableStateFlow<List<FxPendingPermission>>(emptyList())
    /** Permissions waiting for the user, across chats (each is also a card in its chat). */
    val pendingPermissions: StateFlow<List<FxPendingPermission>> = _pendingPermissions.asStateFlow()

    /**
     * The chat on screen as one state: a pending permission of that chat wins (the list holds every chat's), then the
     * running turn ([isCurrentChatActivelyRunning], the same flag as [isStreaming]). fx's ACP permissions carry no
     * question kind, so a question reads as WAITING_APPROVAL while one is pending.
     */
    override val activity: StateFlow<ChatActivity> =
        combine(_isStreaming, _pendingPermissions, currentConversation) { streaming, pending, chat ->
            ChatActivity.of(streaming, approval = pending.any { it.sessionId == chat?.id })
        }.stateIn(backendScope, SharingStarted.Eagerly, ChatActivity.IDLE)

    private val _queuedMessages = MutableStateFlow<List<QueuedMessage>>(emptyList())
    override val queuedMessages: StateFlow<List<QueuedMessage>> = _queuedMessages.asStateFlow()

    private val _toasts = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toasts: SharedFlow<String> = _toasts

    /** Called after each finished turn. */
    var onTurnFinished: () -> Unit = {}

    // ---- connection and session state

    private val lock = Any()
    private val sessionLock = Mutex()

    @Volatile private var started = false
    @Volatile private var initialized = false
    @Volatile private var attachedId: String? = null
    /** The provider the open connection was made with (a switch may already be saved for the next one). */
    @Volatile private var connectedProvider: String = ""
    private var eventJob: Job? = null
    private var listJob: Job? = null
    private var skillsJob: Job? = null

    private val transcripts = HashMap<String, FxTranscript>()
    private val loadedSessions = HashSet<String>()
    private val running = HashSet<String>()
    /** A launch flag changed while a turn ran: reconnect when it ends (never cancel it). */
    private var reconnectPending = false
    /** Chats with a send already being prepared (the ACP session is being made): a second message queues. */
    private val sending = HashSet<String>()
    private val drainAfterStop = HashSet<String>()
    private val localConversations = LinkedHashMap<String, Conversation>()
    private var lastServerList: List<Conversation> = emptyList()
    private val customTitles = HashMap<String, String>()
    private val archivedIds = HashSet<String>()
    /** Chats deleted in the app: ACP has no delete, so their sessions stay on the agent's disk and are hidden here. */
    private val deletedIds = HashSet<String>()
    private val queues = HashMap<String, MutableList<FxQueued>>()
    private val permissions = LinkedHashMap<String, FxPendingPermission>()
    private val sessionConfigs = HashMap<String, List<FxConfigOption>>()
    private val sessionModes = HashMap<String, List<FxMode>>()
    private val sessionModeIds = HashMap<String, String>()
    private val chosenModel = HashMap<String, Pair<String, String?>>()
    /**
     * Team context per session: the member's persona and the ACP MCP servers (HTTP objects with headers) its
     * fx process connects to. In memory only, per backend instance: they carry credentials and belong to one
     * machine's connection.
     */
    private class FxTeamContext(val persona: String, val servers: JsonArray)
    private val teamContexts = HashMap<String, FxTeamContext>()
    /** Sessions whose persona already went in a prompt (only when fx has no systemPrompt support). */
    private val personaSent = HashSet<String>()
    private var agentCapabilities: JsonObject? = null
    private var sessionCapabilities: JsonObject? = null

    private class FxQueued(val id: String, val text: String, val attachments: List<ChatAttachment>)

    private fun now() = System.currentTimeMillis()

    // ------------------------------------------------------------------ lifecycle

    /** [AgentChatBackend.start]: a background start, not the user's explicit one. */
    override fun start() = start(explicit = false)

    /**
     * fx is enabled. [explicit] is a user's Start: it may dial the Box even with auto-connect off.
     * Every background start (the default) respects auto-connect for a remote instance.
     */
    fun start(explicit: Boolean = false) {
        val retry = _state.value != FxState.READY && _state.value != FxState.CHECKING
        if (started && !retry) return
        started = true
        refreshSkills()
        if (!prefs.isBridgeConfigured()) {
            _state.value = FxState.IDLE
            return
        }
        if (!explicit && prefs.remote && !DshPreferences.isAutoConnectCloud(application)) {
            _state.value = FxState.IDLE
            return
        }
        // the pickers follow fx's own config, not a hardcoded pair
        refreshProviders()
        // the state is driven by the connection attempt itself (CHECKING then READY/OFFLINE)
        refreshSessions()
    }

    /** fx was turned off: close the process and forget its chats. */
    override fun stop() {
        started = false
        attachedId = null
        listJob?.cancel(); listJob = null
        skillsJob?.cancel(); skillsJob = null
        cancelPermissions(null)
        disconnect()
        synchronized(lock) {
            running.clear()
            drainAfterStop.clear()
            reconnectPending = false
            transcripts.clear()
            loadedSessions.clear()
            queues.clear()
            localConversations.clear()
            lastServerList = emptyList()
            teamContexts.clear()
            personaSent.clear()
        }
        _conversations.value = emptyList()
        _messages.value = emptyList()
        _isStreaming.value = false
        _isLoadingConversation.value = false
        _pendingPermissions.value = emptyList()
        _queuedMessages.value = emptyList()
        _state.value = FxState.IDLE
    }

    /** Leaves the chat on screen (another agent's chat opens); background turns keep their state. */
    override fun detach() {
        attachedId = null
        _isLoadingConversation.value = false
        _isStreaming.value = false
        _messages.value = emptyList()
        _queuedMessages.value = emptyList()
    }

    override fun retryConnections() {
        if (!started) return
        val previous = client.connectionId
        backendScope.launch {
            try {
                ensureConnected()
                refreshSessions()
                // a machine or provider switch starts over: the open chat belonged to the old process
                val switched = previous != 0L && previous != client.connectionId
                val id = attachedId
                if (!switched && id != null && !isLocalId(id) && synchronized(lock) { id !in running }) openSession(conversationOf(id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _conversationError.value = e.message
            }
        }
    }

    override fun onAppForegrounded() {
        if (!started || !prefs.isBridgeConfigured()) return
        // a remote instance must not wake a suspended Box behind the user's back
        if (prefs.remote && !DshPreferences.isAutoConnectCloud(application)) return
        refreshSessions()
    }

    private fun disconnect() {
        client.close()
        // The socket may already be gone while its last response still waits for this collector.
        client.failUnsettled("The fx connection was closed")
        eventJob?.cancel(); eventJob = null
        initialized = false
        connectedProvider = ""
        agentCapabilities = null
        sessionCapabilities = null
        synchronized(lock) { loadedSessions.clear() }
    }

    // ------------------------------------------------------------------ the bridge connection

    private suspend fun ensureConnected() {
        sessionLock.withLock {
            // A running turn keeps its process: never replace the connection under it (a provider or
            // machine switch waits until it ends, so no reply is cancelled by accident).
            if (client.isOpen && synchronized(lock) { running.isNotEmpty() }) return
            val before = client.connectionId
            _state.value = FxState.CHECKING
            // a stale saved effort must never reach the bridge with the saved model (it would 400)
            sanitizeEffortForCurrentModel()
            client.connect(prefs.currentProvider()).onFailure { e ->
                _state.value = when {
                    e is FxUnavailableException && e.disabled -> FxState.DISABLED
                    e is FxUnavailableException && e.outdated -> FxState.OUTDATED
                    else -> FxState.OFFLINE
                }
                _conversationError.value = e.message ?: "Could not reach the fx bridge"
                throw e
            }
            val changed = client.connectionId != before
            if (changed) {
                connectedProvider = prefs.currentProvider()
                // a new process (machine, provider or auth changed) holds no sessions and no options:
                // nothing from the old one may answer for it
                synchronized(lock) {
                    loadedSessions.clear()
                    sessionModes.clear()
                    sessionModeIds.clear()
                }
                _configOptions.value = emptyList()
                _modes.value = emptyList()
                _modeId.value = ""
                _availableModels.value = emptyList()
                rawAcpModels = emptyList()
                _isShowingDefaultModel.value = false
                _efforts.value = emptyList()
                // a reply already queued but not settled must not wait forever once its collector is replaced
                client.failUnsettled("The fx connection was replaced")
                eventJob?.cancel()
                eventJob = backendScope.launch { client.events().collect { handleIncoming(it) } }
            }
            if (initialized && !changed) {
                // the healthy connection was reused: CHECKING was only for a dial, restore the real state
                _state.value = FxState.READY
                return
            }
            initialized = false
            try {
                val init = client.request("initialize", initializeParams(), 30_000).obj()
                agentCapabilities = init.o("agentCapabilities")
                sessionCapabilities = agentCapabilities.o("sessionCapabilities")
                initialized = true
                _state.value = FxState.READY
                // a live bridge can have a newer provider list than the last read
                refreshProviders()
            } catch (e: Exception) {
                // a half-open connection is not reused: the next try starts a clean one
                disconnect()
                _state.value = FxState.ERROR
                throw e
            }
        }
    }

    private fun initializeParams(): JsonObject = buildJsonObject {
        put("protocolVersion", 1)
        putJsonObject("clientCapabilities") {
            putJsonObject("fs") {
                put("readTextFile", false)
                put("writeTextFile", false)
            }
            put("terminal", false)
        }
        putJsonObject("clientInfo") {
            put("name", "Kirino")
            put("version", BuildConfig.VERSION_NAME)
        }
    }

    private fun handleIncoming(event: FxIncoming) {
        when (event) {
            is FxIncoming.Opened -> Unit
            is FxIncoming.Closed -> onConnectionClosed(event)
            // settled here, in stream order, so a reply ends only after its last update
            is FxIncoming.Response -> client.settle(event)
            is FxIncoming.Notification -> if (event.method == "session/update") handleSessionUpdate(event.params)
            is FxIncoming.Request -> handleAgentRequest(event)
        }
    }

    private fun onConnectionClosed(closed: FxIncoming.Closed) {
        initialized = false
        connectedProvider = ""
        synchronized(lock) {
            loadedSessions.clear()
            sessionModes.clear()
            sessionModeIds.clear()
        }
        _modes.value = emptyList()
        _modeId.value = ""
        if (started) {
            _state.value = when {
                closed.disabled -> FxState.DISABLED
                closed.outdated -> FxState.OUTDATED
                else -> FxState.OFFLINE
            }
            _conversationError.value = closed.error?.takeIf { it.isNotBlank() } ?: when {
                closed.disabled -> "fx is turned off on this bridge."
                closed.outdated -> "The bridge needs an update for fx."
                else -> "fx closed the connection. Tap Start to reconnect."
            }
        }
        val wasRunning = synchronized(lock) { running.toList() }
        wasRunning.forEach { transcriptOf(it).finishTurn() }
        synchronized(lock) { running.clear() }
        publishRunning()
        wasRunning.forEach { publishMessages(it) }
        cancelPermissions(null)
    }

    private fun handleSessionUpdate(params: JsonObject) {
        val sessionId = params.str("sessionId") ?: return
        val update = params.o("update") ?: return
        when (update.str("sessionUpdate")) {
            "user_message_chunk" -> transcriptOf(sessionId).onUserChunk(update.str("messageId"), update.o("content"))
            "agent_message_chunk" -> transcriptOf(sessionId).onAgentChunk(update.o("content"))
            "agent_thought_chunk" -> transcriptOf(sessionId).onThoughtChunk(update.o("content"))
            "tool_call" -> transcriptOf(sessionId).onToolCall(update)
            "tool_call_update" -> transcriptOf(sessionId).onToolCallUpdate(update)
            "plan" -> transcriptOf(sessionId).onPlan(update)
            "available_commands_update" -> setAgentCommands(update.a("availableCommands"))
            "current_mode_update" -> update.str("currentModeId")?.takeIf { it.isNotBlank() }?.let { mode ->
                // the shown mode and the one applyChatConfig checks must never disagree
                _modeId.value = mode
                synchronized(lock) { sessionModeIds[sessionId] = mode }
            }
            "config_option_update" -> parseConfigOptions(update)?.let { options -> applyConfigOptions(sessionId, options) }
            "session_info_update" -> updateSessionInfo(sessionId, update)
            else -> Unit
        }
        publishMessages(sessionId)
    }

    private fun updateSessionInfo(sessionId: String, update: JsonObject) {
        val title = synchronized(lock) { customTitles[sessionId] } ?: update.str("title")
        val at = parseTime(update.str("updatedAt")) ?: now()
        synchronized(lock) {
            lastServerList = lastServerList.map { if (it.id == sessionId) it.copy(title = title ?: it.title, updatedAt = at) else it }
        }
        title?.let { value ->
            store.currentConversation.value?.takeIf { it.id == sessionId }?.let {
                store.currentConversation.value = it.copy(title = value, updatedAt = at)
            }
        }
        publishConversations()
    }

    // ------------------------------------------------------------------ agent requests

    private fun handleAgentRequest(request: FxIncoming.Request) {
        when (request.method) {
            "session/request_permission" -> onPermissionRequest(request.id, request.params)
            "fs/read_text_file", "fs/write_text_file",
            "terminal/create", "terminal/output", "terminal/wait_for_exit", "terminal/kill", "terminal/release" ->
                client.respondError(request.id, -32601, "Not supported by the Kirino fx client")
            else -> client.respondError(request.id, -32601, "Unsupported method: ${request.method}")
        }
    }

    private fun onPermissionRequest(requestId: JsonElement, params: JsonObject) {
        val sessionId = params.str("sessionId").orEmpty()
        val toolCall = params.o("toolCall")
        val options = params.a("options").orEmpty().mapNotNull { it.obj() }.mapNotNull { option ->
            val id = option.str("optionId") ?: return@mapNotNull null
            FxPermissionOption(id, option.str("name") ?: id, option.str("kind").orEmpty())
        }
        val attached = sessionId.isNotBlank() && started &&
            (sessionId == attachedId || synchronized(lock) { sessionId in running })
        if (!attached || options.isEmpty()) {
            respondCancelled(requestId)
            return
        }
        val title = toolCall.str("title") ?: toolCall.str("name") ?: "Permission needed"
        val toolName = toolCall.str("name") ?: toolCall.str("kind") ?: "tool"
        val rawInput = toolCall.o("rawInput")
        val command = rawInput.str("command") ?: rawInput.str("cmd") ?: title
        val filePath = toolCall.a("locations").orEmpty().mapNotNull { it.obj() }.firstOrNull().str("path")
            ?: rawInput.str("path")
        val cardId = FxTranscript.permissionCardId(requestId.toString())
        val pending = FxPendingPermission(cardId, requestId, sessionId, title, toolName, options)
        synchronized(lock) { permissions[cardId] = pending }
        _pendingPermissions.value = synchronized(lock) { permissions.values.toList() }
        transcriptOf(sessionId).addPermissionCard(
            requestKey = requestId.toString(),
            title = title,
            toolName = toolName,
            toolType = ToolType.UNKNOWN,
            options = options.map { FxTranscript.choiceOf(it.optionId, it.name) },
            command = command,
            filePath = filePath
        )
        publishMessages(sessionId)
        // A request nobody answers is denied: the turn is not left waiting forever.
        backendScope.launch {
            delay(PERMISSION_TIMEOUT_MS)
            val pending = synchronized(lock) { permissions.remove(cardId) } ?: return@launch
            respondPermission(pending) { null }
        }
    }

    private fun respondCancelled(requestId: JsonElement) {
        client.respond(requestId, buildJsonObject {
            putJsonObject("outcome") { put("outcome", "cancelled") }
        })
    }

    /**
     * Answers a waiting permission after an atomic match and removal. [expectedSessionId] null means the
     * chat on screen; an explicit id must match the pending session even when it is not attached.
     */
    private fun answerPermission(cardId: String, expectedSessionId: String?, pick: (FxPendingPermission) -> String?) {
        var mismatch = false
        val pending = synchronized(lock) {
            val current = permissions[cardId] ?: return
            if (!permissionMatches(current.sessionId, expectedSessionId, attachedId)) {
                mismatch = true
                null
            } else {
                permissions.remove(cardId)
            }
        }
        if (mismatch) {
            _toasts.tryEmit("That permission belongs to another chat: open it to answer.")
            return
        }
        if (pending == null) return
        respondPermission(pending, pick)
    }

    private fun respondPermission(pending: FxPendingPermission, pick: (FxPendingPermission) -> String?) {
        val optionId = runCatching { pick(pending) }.getOrNull()
            ?.takeIf { id -> pending.options.any { it.optionId == id } }
        val result = if (optionId != null) buildJsonObject {
            putJsonObject("outcome") {
                put("outcome", "selected")
                put("optionId", optionId)
            }
        } else buildJsonObject {
            putJsonObject("outcome") { put("outcome", "cancelled") }
        }
        client.respond(pending.requestId, result)
        _pendingPermissions.value = synchronized(lock) { permissions.values.toList() }
        val label = optionId?.let { id -> pending.options.firstOrNull { it.optionId == id }?.name ?: id } ?: "Cancelled"
        transcriptOf(pending.sessionId).answerPermissionCard(pending.cardId, label, optionId != null)
        publishMessages(pending.sessionId)
    }

    /** Fails closed: every pending permission of [sessionId] (all when null) is answered cancelled, unguarded. */
    private fun cancelPermissions(sessionId: String?) {
        val cards = synchronized(lock) {
            permissions.values.filter { sessionId == null || it.sessionId == sessionId }.map { it.cardId }
        }
        cards.forEach { cardId ->
            val pending = synchronized(lock) {
                val current = permissions[cardId] ?: return@synchronized null
                if (sessionId != null && current.sessionId != sessionId) null else permissions.remove(cardId)
            } ?: return@forEach
            respondPermission(pending) { null }
        }
    }

    // ------------------------------------------------------------------ chats

    private fun isLocalId(id: String): Boolean = id.startsWith(LOCAL_PREFIX)

    private fun transcriptOf(id: String): FxTranscript = synchronized(lock) {
        transcripts.getOrPut(id) { FxTranscript(id) }
    }

    private fun publishMessages(sessionId: String?) {
        if (sessionId == null || sessionId != attachedId) return
        _messages.value = synchronized(lock) { transcripts[sessionId]?.toChatMessages().orEmpty() }
    }

    private fun publishRunning() {
        val id = attachedId
        _isStreaming.value = id != null && synchronized(lock) { id in running }
        publishConversations()
    }

    private fun publishConversations() {
        val local = synchronized(lock) { localConversations.values.toList() }
        val server = synchronized(lock) { lastServerList }
        val runningIds = synchronized(lock) { running.toSet() }
        val archived = synchronized(lock) { archivedIds.toSet() }
        _conversations.value = (local + server)
            .distinctBy { it.id }
            .map { it.copy(isRunning = it.id in runningIds, archived = it.id in archived) }
            .sortedByDescending { it.updatedAt }
    }

    private fun publishQueue() {
        val id = attachedId
        _queuedMessages.value = if (id == null) emptyList() else synchronized(lock) {
            queues[id].orEmpty().map { QueuedMessage(id = it.id, text = it.text, attachmentCount = it.attachments.size) }
        }
    }

    private fun conversationOf(session: JsonObject): Conversation? {
        val id = session.str("sessionId") ?: return null
        val cwd = session.str("cwd").orEmpty()
        val at = parseTime(session.str("updatedAt")) ?: now()
        val title = synchronized(lock) { customTitles[id] }
            ?: session.str("title")?.takeIf { it.isNotBlank() }
            ?: "fx chat"
        return Conversation(
            id = id,
            title = title.take(80),
            sessionId = id,
            createdAt = at,
            updatedAt = at,
            workspaceUri = if (cwd.isNotBlank()) HostFileUri.of(cwd) else "",
            agent = AgentKind.FX,
            archived = synchronized(lock) { id in archivedIds }
        )
    }

    private fun conversationOf(id: String): Conversation =
        _conversations.value.find { it.id == id }
            ?: store.currentConversation.value?.takeIf { it.id == id }
            ?: Conversation(id = id, title = "fx chat", sessionId = id, agent = AgentKind.FX)

    /** Reads every saved fx session of the machine. */
    fun refreshSessions() {
        if (!prefs.isBridgeConfigured()) return
        if (listJob?.isActive == true) return
        listJob = backendScope.launch {
            try {
                ensureConnected()
                val result = client.request("session/list", JsonObject(emptyMap()), 30_000).obj()
                val deleted = synchronized(lock) { deletedIds.toSet() }
                val list = result.a("sessions").orEmpty().mapNotNull { it.obj() }
                    .filter { session -> (session.str("sessionId") ?: "") !in deleted }
                    .mapNotNull { conversationOf(it) }
                synchronized(lock) {
                    localConversations.keys.removeAll(list.map { it.id }.toSet())
                    lastServerList = list
                }
                publishConversations()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // a list that failed on a live connection is not "offline": say what failed
                if (client.isOpen) _conversationError.value = e.message ?: "fx could not list its chats"
                else _state.value = FxState.OFFLINE
            }
        }
    }

    override fun startNewChat() {
        val id = LOCAL_PREFIX + UUID.randomUUID()
        val conv = Conversation(
            id = id,
            title = "New Chat",
            modelId = _selectedModelId.value,
            sessionId = id,
            workspaceUri = defaultWorkspaceUri(),
            agent = AgentKind.FX
        )
        store.currentConversation.value = conv
        attachedId = id
        synchronized(lock) { transcripts[id] = FxTranscript(id) }
        _messages.value = emptyList()
        _isStreaming.value = false
        _isLoadingConversation.value = false
        _conversationError.value = null
        _queuedMessages.value = emptyList()
        // the picker of the fresh chat: this provider's last known options (no connection is made)
        publishCachedOptions()
    }

    /** The folder of the fresh chat (nothing sent yet); a chat that exists keeps its own. */
    override fun setWorkspaceOfNewChat(path: String) {
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.FX || path.isBlank() || !isLocalId(conv.id)) return
        // a remote fx runs on the Box: a phone path (or /) is never its workspace
        if (prefs.remote && isPhoneOnlyPath(HostFileUri.toPath(path))) return
        store.currentConversation.value = conv.copy(workspaceUri = HostFileUri.of(path))
    }

    override suspend fun createChatNow(projectPath: String?, modelId: String?): String =
        createChatNow(folder = projectPath, model = modelId, persona = "", servers = JsonArray(emptyList()))

    /**
     * Makes this backend's next chat in [folder] with [model], team [persona] and ACP MCP [servers], and returns
     * its permanent fx session id (the ACP id from session/new). Teams and Jarvis register the chat with that id,
     * so a later turn or Stop always finds it; nothing is delayed or polled.
     */
    suspend fun createChatNow(
        folder: String? = null,
        model: String? = null,
        persona: String = "",
        servers: JsonArray = JsonArray(emptyList())
    ): String {
        started = true
        val current = store.currentConversation.value
        if (current?.agent != AgentKind.FX || !isLocalId(current.id)) startNewChat()
        folder?.takeIf { it.isNotBlank() }?.let { setWorkspaceOfNewChat(it) }
        model?.takeIf { it.isNotBlank() }?.let { selectModel(it) }
        val conv = store.currentConversation.value ?: throw FxRpcException("Could not create the fx chat")
        if (persona.isNotBlank() || servers.isNotEmpty()) setTeamContext(conv.id, persona, servers)
        ensureConnected()
        val sessionId = ensureSession(conv)
        applyChatConfig(sessionId)
        return sessionId
    }

    override fun selectConversation(id: String) {
        // opening a chat is explicit use: it works after a Stop too (the status panel then shows it running)
        started = true
        val conv = conversationOf(id)
        store.currentConversation.value = conv
        attachedId = id
        if (conv.modelId.isNotBlank()) {
            _selectedModelId.value = conv.modelId
            syncEfforts()
        }
        _conversationError.value = null
        _isLoadingConversation.value = !isLocalId(id)
        publishMessages(id)
        publishRunning()
        publishQueue()
        if (isLocalId(id)) {
            _isLoadingConversation.value = false
            publishCachedOptions()
            return
        }
        backendScope.launch {
            try {
                ensureConnected()
                openSession(conv)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attachedId == id) _conversationError.value = e.message
            } finally {
                if (attachedId == id) _isLoadingConversation.value = false
            }
        }
    }

    /**
     * Loads [conv]'s ACP session into the running process: its history is replayed as normal updates, then
     * its config options are read. Returns the ACP session id (a fresh chat keeps its local id until it sends).
     */
    private suspend fun openSession(conv: Conversation): String = sessionLock.withLock {
        val id = conv.id
        if (isLocalId(id)) return@withLock id
        if (synchronized(lock) { id in loadedSessions }) {
            publishConfig(id)
            return@withLock id
        }
        val transcript = transcriptOf(id)
        // an attempted prompt that never reached fx survives the replay below
        val localTail = transcript.takeLocalTail()
        transcript.reset(id)
        val params = sessionParams(id, cwdOf(conv), withSessionId = true)
        val canLoad = (agentCapabilities?.get("loadSession") as? JsonPrimitive)?.booleanOrNull == true
        val canResume = sessionCapabilities?.containsKey("resume") == true
        try {
            val result = when {
                canLoad -> client.request("session/load", params, 120_000)
                canResume -> client.request("session/resume", params, 60_000)
                else -> throw FxRpcException("This fx version cannot reopen chats")
            }
            // the replay is complete: its last reply is not still streaming
            transcript.finishTurn()
            applySessionConfig(id, result)
            synchronized(lock) { loadedSessions.add(id) }
            applyRememberedChoice(id)
            return@withLock id
        } finally {
            transcript.restoreLocalTail(localTail)
            publishMessages(id)
        }
    }

    /** A prompt's session: the open one loaded in this connection, a fresh one created (and adopted) first. */
    private suspend fun ensureSession(conv: Conversation): String {
        if (!isLocalId(conv.id)) return openSession(conv)
        return sessionLock.withLock {
            val localId = conv.id
            val result = client.request("session/new", sessionParams(localId, cwdOf(conv), withSessionId = false), 60_000)
            val sessionId = result.obj().str("sessionId") ?: throw FxRpcException("fx did not name the new session")
            adoptSession(localId, sessionId)
            applySessionConfig(sessionId, result)
            // a fresh session starts on the process default: the pick made in the chat still wins
            prefs.currentModel().takeIf { it.isNotBlank() }?.let { _selectedModelId.value = it }
            prefs.currentEffort().takeIf { it.isNotBlank() }?.let { _effort.value = it }
            synchronized(lock) { loadedSessions.add(sessionId) }
            sessionId
        }
    }

    /** A fresh chat got its ACP id: the conversation, its transcript and its queue move to it. */
    private fun adoptSession(localId: String, sessionId: String) {
        if (localId == sessionId) return
        val conv = conversationOf(localId)
        synchronized(lock) {
            transcripts[sessionId] = (transcripts.remove(localId) ?: FxTranscript(localId)).also { it.retag(sessionId) }
            queues[sessionId] = queues.remove(localId).orEmpty().toMutableList()
            chosenModel.remove(localId)?.let { chosenModel[sessionId] = it }
            teamContexts.remove(localId)?.let { teamContexts[sessionId] = it }
            if (personaSent.remove(localId)) personaSent.add(sessionId)
            // the send claim follows the chat to its ACP id: a second send in the rename window must queue
            if (sending.remove(localId)) sending.add(sessionId)
            if (attachedId == localId) attachedId = sessionId
            localConversations[sessionId] = conv.copy(id = sessionId, sessionId = sessionId)
            localConversations.remove(localId)
            lastServerList = lastServerList.filterNot { it.id == localId }
        }
        // the fresh chat's theme override follows it to its ACP session id
        ai.antigem.theme.ThemeOverrides.remapChat(localId, sessionId)
        val current = store.currentConversation.value
        if (current?.id == localId) store.currentConversation.value = current.copy(id = sessionId, sessionId = sessionId)
        publishConversations()
        publishMessages(sessionId)
        publishQueue()
    }

    // ------------------------------------------------------------------ team context

    private fun teamContextOf(id: String): FxTeamContext? = synchronized(lock) { teamContexts[id] }

    /** Whether this fx advertises a system prompt (its persona can ride in session/new instead of the first prompt). */
    private fun supportsSystemPrompt(): Boolean = sessionCapabilities?.containsKey("systemPrompt") == true

    /**
     * The team member's persona and MCP servers for chat [id], set before its first send (the persona goes to fx
     * as a system prompt, the servers as ACP HTTP MCP servers on session/new and every load).
     *
     * A session that is already loaded is loaded again with them (its history replays, so nothing is lost); a
     * running one gets them on its next load. They are kept per session and follow it when a fresh chat gets its
     * ACP id; they are dropped with the chat and never persisted or logged (the servers carry credentials).
     */
    fun setTeamContext(id: String, persona: String, servers: JsonArray) {
        val key = id.trim()
        if (key.isEmpty()) return
        synchronized(lock) { teamContexts[key] = FxTeamContext(persona.trim(), servers) }
        backendScope.launch {
            val reload = sessionLock.withLock {
                val loaded = synchronized(lock) { key in loadedSessions && key !in running }
                if (loaded) {
                    runCatching { client.request("session/close", buildJsonObject { put("sessionId", key) }, 15_000) }
                    synchronized(lock) {
                        loadedSessions.remove(key)
                        personaSent.remove(key)
                    }
                    // openSession below replays the history and keeps any local-only tail itself
                }
                loaded
            }
            if (reload) {
                runCatching { openSession(conversationOf(key)) }
                    .onFailure { _conversationError.value = it.message }
            }
        }
    }

    /** Drops a chat's team context (its persona and servers) when the chat goes. */
    fun clearTeamContext(id: String) {
        synchronized(lock) {
            teamContexts.remove(id)
            personaSent.remove(id)
        }
    }

    /**
     * This app's MCP config from one already-validated phone bridge address. The caller pins the address,
     * so a machine switch mid-read can never hand a phone session another machine's commands, and
     * redirects are not followed for the same reason. A failed read is null (no servers).
     */
    private suspend fun phoneMcpConfig(baseUrl: String): String? = withContext(Dispatchers.IO) {
        val http = IdeApiClient.okHttpClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        fun get(url: String): String? = runCatching {
            http.newCall(okhttp3.Request.Builder().url(url).get().build()).execute().use { response ->
                if (response.isSuccessful) response.body?.string() else null
            }
        }.getOrNull()

        val body = get("$baseUrl/api/mcp/config")
        if (body != null) {
            if (body.trim().startsWith("{")) {
                val content = runCatching { FxJson.parseToJsonElement(body).obj()?.str("content") }.getOrNull()
                if (content != null) return@withContext content
            }
            return@withContext body
        }
        // an older bridge has no /api/mcp/config: read the file fallback from the same pinned address
        for (path in listOf("~/.gemini/config/mcp_config.json", "~/.gemini/antigravity/mcp_config.json")) {
            val url = "$baseUrl/api/file/read?path=${java.net.URLEncoder.encode(path, "UTF-8")}" +
                "&max=${IdeApiClient.READ_SAFETY_CAP_BYTES}"
            val content = get(url)
            if (!content.isNullOrBlank()) return@withContext content
        }
        null
    }

    /**
     * The app's normal-chat MCP servers, read from this phone bridge's own MCP config (the list Settings → MCP
     * shows). A Box fx gets none: those commands, paths and device headers belong to this phone. A failed read
     * is no servers (the chat still opens), never an error that blocks the session.
     */
    private suspend fun normalChatMcpServers(): JsonArray {
        if (prefs.remote) return JsonArray(emptyList())
        // one snapshot: the address that is validated is the one read, never a re-read that may be another machine
        val baseUrl = IdeApiClient.baseUrl
        val host = runCatching { java.net.URI(baseUrl).host }.getOrNull().orEmpty()
        if (!fxIsPhoneHost(host)) return JsonArray(emptyList())
        return fxMcpServersFromConfig(phoneMcpConfig(baseUrl))
    }

    /** session/new or session/load params for [id]: its MCP servers and persona, plus the bridge's capabilities. */
    private suspend fun sessionParams(id: String, cwd: String, withSessionId: Boolean): JsonObject {
        val context = teamContextOf(id)
        return fxSessionParams(
            cwd = cwd,
            mcpServers = fxMergeMcpServers(normalChatMcpServers(), context?.servers ?: JsonArray(emptyList())),
            persona = context?.persona,
            supportsSystemPrompt = supportsSystemPrompt(),
            sessionId = id.takeIf { withSessionId }
        )
    }

    /**
     * A persona for the next prompt, only when fx takes no system prompt: sent once per session as its own
     * text block. Null when fx already got it at session creation (or there is no team context).
     */
    private fun takePersonaForPrompt(sessionId: String): String? {
        if (supportsSystemPrompt()) return null
        val persona = teamContextOf(sessionId)?.persona?.takeIf { it.isNotBlank() } ?: return null
        synchronized(lock) { return if (personaSent.add(sessionId)) persona else null }
    }

    // ------------------------------------------------------------------ config options

    private fun parseConfigOptions(container: JsonElement?): List<FxConfigOption>? {
        val array = container.obj()?.a("configOptions") ?: return null
        return array.mapNotNull { it.obj() }.map { option ->
            FxConfigOption(
                id = option.str("id").orEmpty(),
                name = option.str("name").orEmpty(),
                description = option.str("description").orEmpty(),
                category = option.str("category").orEmpty(),
                type = option.str("type").orEmpty(),
                currentValue = option.str("currentValue").orEmpty(),
                options = option.a("options").orEmpty().mapNotNull { it.obj() }.map { choice ->
                    FxConfigChoice(
                        value = choice.str("value").orEmpty(),
                        name = choice.str("name") ?: choice.str("value").orEmpty(),
                        description = choice.str("description").orEmpty()
                    )
                }
            )
        }.filter { it.id.isNotBlank() }
    }

    private fun applySessionConfig(sessionId: String, result: JsonElement) {
        val answer = result.obj() ?: JsonObject(emptyMap())
        val options = parseConfigOptions(answer)
        val modesObject = answer.o("modes")
        val modes = modesObject.a("availableModes").orEmpty().mapNotNull { it.obj() }.map {
            FxMode(it.str("id").orEmpty(), it.str("name").orEmpty(), it.str("description").orEmpty())
        }.filter { it.id.isNotBlank() }
        // the modes list is not always sent: the mode option carries the same value (a restored
        // full-access session must never be read as Ask)
        val modeId = modesObject.str("currentModeId").orEmpty().ifBlank { options?.let { fxModeOf(it) }.orEmpty() }
        synchronized(lock) {
            options?.let { sessionConfigs[sessionId] = it }
            if (modes.isNotEmpty()) sessionModes[sessionId] = modes
            if (modeId.isNotBlank()) sessionModeIds[sessionId] = modeId
        }
        if (sessionId == attachedId) publishConfig(sessionId)
    }

    private fun applyConfigOptions(sessionId: String, options: List<FxConfigOption>) {
        // a mode option is the agent's own report: keep the checked mode in step with it
        val mode = fxModeOf(options)
        synchronized(lock) {
            sessionConfigs[sessionId] = options
            if (!mode.isNullOrBlank()) sessionModeIds[sessionId] = mode
        }
        if (sessionId == attachedId) publishConfig(sessionId)
    }

    private fun configOf(sessionId: String): List<FxConfigOption> =
        synchronized(lock) { sessionConfigs[sessionId] }.orEmpty()

    private fun publishConfig(sessionId: String) {
        val options = configOf(sessionId)
        val modes = synchronized(lock) { sessionModes[sessionId] }.orEmpty()
        val modeId = synchronized(lock) { sessionModeIds[sessionId] }.orEmpty()
        _configOptions.value = options
        _modes.value = modes
        if (modeId.isNotBlank()) _modeId.value = modeId
        val model = options.firstOrNull { it.id == "model" || it.category == "model" }
        // ACP may advertise only one model of a provider the bridge lists many for: merge instead
        val acpModels = model?.options.orEmpty().map {
            AiModel(id = it.value, displayName = it.name.ifBlank { it.value }, family = ModelFamily.OTHER, key = it.value)
        }
        rawAcpModels = acpModels
        // the saved preference and the session's model are passed separately: neither may hide the other
        _availableModels.value = mergedModelsFor(acpModels, prefs.currentModel(), model?.currentValue.orEmpty())
        _isShowingDefaultModel.value = false
        if (model != null && model.currentValue.isNotBlank()) _selectedModelId.value = model.currentValue
        val effort = effortOption(options)
        _efforts.value = effort?.options.orEmpty().map { it.value }
        if (effort != null && effort.currentValue.isNotBlank()) _effort.value = effort.currentValue
        syncEfforts()
        // the picker of the next chat on this provider starts from this list
        if (options.isNotEmpty()) prefs.saveConfig(connectedProvider.ifBlank { prefs.currentProvider() }, options)
    }

    /**
     * The picker before a session exists: the last options this provider advertised, with the app's saved
     * model / effort / permission mode as their values. It opens no connection (a fresh chat never wakes
     * a sleeping Box by itself).
     */
    private fun publishCachedOptions() {
        val cached = prefs.cachedConfig()
        if (cached.isEmpty()) {
            _configOptions.value = emptyList()
            // fx always offers these three modes (verified live on 0.0.20), so the mode pill works at once
            _modes.value = FxPreferences.MODES.map { FxMode(it, it) }
            _modeId.value = prefs.permissionMode.value
            val savedModel = prefs.currentModel()
            // a real model, never a placeholder: the pinned launcher default when nothing was picked
            val model = savedModel.ifBlank { fxPinnedDefaultModel(prefs.currentProvider(), _availableProviders.value) }
            // Keep rawAcpModels empty so late provider updates replace the synthetic default cleanly
            rawAcpModels = emptyList()
            val bridgeModels = providerInfoOf(prefs.currentProvider())?.models.orEmpty()
            val activeDefault = if (bridgeModels.isEmpty()) model else ""
            _availableModels.value = fxMergedModels(emptyList(), bridgeModels, savedModel, activeDefault)
            _isShowingDefaultModel.value = _availableModels.value.size <= 1
            _selectedModelId.value = model
            _efforts.value = emptyList()
            // each provider keeps its own effort: the pill must follow the provider that was just picked
            _effort.value = prefs.currentEffort()
            return
        }
        val options = fxOptionsForPicker(cached, prefs.currentModel(), prefs.currentEffort(), prefs.permissionMode.value)
        _configOptions.value = options
        _modes.value = modesFromOptions(options)
        _modeId.value = options.firstOrNull { it.id == "mode" }?.currentValue.orEmpty()
        val model = options.firstOrNull { it.id == "model" || it.category == "model" }
        // the cached ACP list may be one model while the bridge knows the provider's whole list
        val acpModels = model?.options.orEmpty().map {
            AiModel(id = it.value, displayName = it.name.ifBlank { it.value }, family = ModelFamily.OTHER, key = it.value)
        }
        rawAcpModels = acpModels
        // saved and active are independent: a saved model the cached list dropped must stay listed
        _availableModels.value = mergedModelsFor(acpModels, prefs.currentModel(), model?.currentValue.orEmpty())
        _isShowingDefaultModel.value = false
        model?.currentValue?.takeIf { it.isNotBlank() }?.let { _selectedModelId.value = it }
        val effort = effortOption(options)
        _efforts.value = effort?.options.orEmpty().map { it.value }
        if (effort != null) {
            effort.currentValue.takeIf { it.isNotBlank() }?.let { _effort.value = it }
        } else {
            _effort.value = prefs.currentEffort()
        }
        syncEfforts()
    }

    private fun effortOption(options: List<FxConfigOption> = _configOptions.value): FxConfigOption? =
        fxEffortOption(options)

    private fun speedOption(options: List<FxConfigOption> = _configOptions.value): FxConfigOption? =
        fxSpeedOption(options)

    private fun syncEfforts() {
        val list = _efforts.value
        if (list.isNotEmpty() && _effort.value.isNotBlank() && _effort.value !in list) {
            _effort.value = list.first()
        }
    }

    private suspend fun applyConfigOption(sessionId: String, configId: String, value: String) {
        if (value.isBlank()) return
        val result = client.request("session/set_config_option", buildJsonObject {
            put("sessionId", sessionId)
            put("configId", configId)
            put("value", value)
        }, 30_000)
        parseConfigOptions(result)?.let { applyConfigOptions(sessionId, it) }
    }

    /** Puts the chat on the model / effort / mode picked in the app, before its prompt goes. */
    private suspend fun applyChatConfig(sessionId: String) {
        // provider first: the model list and the process's key belong to it. A chat saved on the other
        // provider is switched, and a provider this fx does not offer aborts the prompt.
        val providerOption = configOf(sessionId).firstOrNull { it.id == "provider" }
        // nano and sail stay the legacy names of fx-ds; every other provider is asked for by its own id
        val wantedProvider = when (val saved = prefs.currentProvider()) {
            FxPreferences.PROVIDER_SAIL -> "sail"
            FxPreferences.PROVIDER_NANO -> FxPreferences.PROVIDER_NANO_TARGET
            else -> saved
        }
        if (providerOption != null && providerOption.currentValue != wantedProvider) {
            if (providerOption.options.none { it.value == wantedProvider }) {
                throw FxRpcException(
                    "This chat runs on ${providerOption.currentValue.ifBlank { "another provider" }}, not on $wantedProvider. " +
                        "Switch the fx provider in Settings."
                )
            }
            applyConfigOption(sessionId, "provider", wantedProvider)
        }
        val choice = synchronized(lock) { chosenModel.remove(sessionId) }
        val model = choice?.first ?: _selectedModelId.value
        val modelOption = configOf(sessionId).firstOrNull { it.id == "model" || it.category == "model" }
        val explicitBridgeSelection = choice != null || prefs.currentModel().isNotBlank()
        val shouldDispatchModel = model.isNotBlank() &&
            ((modelOption != null && model != modelOption.currentValue) || (modelOption == null && explicitBridgeSelection))
        if (shouldDispatchModel) {
            // the bridge may name a model ACP has not advertised yet: the choice is passed through
            // as-is and ACP decides. A rejection is reported, never swapped for another model.
            try {
                applyConfigOption(sessionId, "model", model)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw FxRpcException("Could not switch to model $model: ${e.message ?: "fx rejected it"}")
            }
        }
        val effort = choice?.second ?: _effort.value
        val effortId = effortOption(configOf(sessionId))?.id.orEmpty()
        effort?.takeIf { it.isNotBlank() }?.let { value ->
            if (effortId.isNotBlank() && value != currentConfigValue(sessionId, effortId)) {
                runCatching { applyConfigOption(sessionId, effortId, value) }
            }
        }
        // mode last, and fail closed: a switch that did not happen aborts the prompt instead of running wider
        val mode = prefs.permissionMode.value
        val currentMode = synchronized(lock) { sessionModeIds[sessionId] }.orEmpty()
        val available = synchronized(lock) { sessionModes[sessionId] }.orEmpty().map { it.id }
        when (fxModeAction(mode, currentMode, available)) {
            FxModeAction.NONE, FxModeAction.ASSUME_ASK -> Unit
            FxModeAction.REFUSE -> throw FxRpcException("fx cannot switch this chat to the $mode permission mode")
            FxModeAction.SET -> {
                client.request("session/set_mode", buildJsonObject {
                    put("sessionId", sessionId)
                    put("modeId", mode)
                }, 30_000)
                synchronized(lock) { sessionModeIds[sessionId] = mode }
            }
        }
    }

    private fun applyRememberedChoice(sessionId: String) {
        val choice = synchronized(lock) { chosenModel.remove(sessionId) } ?: return
        backendScope.launch {
            if (choice.first.isNotBlank()) runCatching { applyConfigOption(sessionId, "model", choice.first) }
            choice.second?.takeIf { it.isNotBlank() }?.let { effort ->
                effortOption(configOf(sessionId))?.id?.takeIf { it.isNotBlank() }?.let { runCatching { applyConfigOption(sessionId, it, effort) } }
            }
        }
    }

    private fun currentConfigValue(sessionId: String, configId: String): String? =
        configOf(sessionId).firstOrNull { it.id == configId }?.currentValue

    // ------------------------------------------------------------------ models & skills

    /** The picker's options from the open session, or the cached ones (never opens a connection). */
    private fun republishOptions() {
        val id = attachedId
        if (id != null && !isLocalId(id) && client.isOpen) publishConfig(id) else publishCachedOptions()
    }

    /**
     * Re-reads the picker: the open session's options, or the cached ones. With [reload] (the sheet's
     * refresh button) an idle fx process is restarted so it re-reads its settings for fresh models; a
     * running turn is never cancelled for it, it only republishes what it already advertises.
     */
    fun refreshModels(reload: Boolean = false) {
        backendScope.launch {
            _isRefreshingModels.value = true
            try {
                // the sheet shows fx's real provider list, not the legacy pair, and waits for it:
                // republishing first would show one synthetic model and then replace it
                refreshProvidersNow()
                if (reload) reloadModelsProcess() else republishOptions()
            } finally {
                _isRefreshingModels.value = false
            }
        }
    }

    /**
     * Restarts fx for an explicit model refresh, then loads the chat on screen into the new process so
     * its options are read again. Without an ACP session there is nothing to read options from, so the
     * picker keeps the cached ones.
     */
    private suspend fun reloadModelsProcess() {
        if (!prefs.isBridgeConfigured()) {
            publishCachedOptions()
            return
        }
        // one block: a turn starting between the check and the disconnect would lose its process
        if (synchronized(lock) { running.isNotEmpty() }) {
            republishOptions()
            return
        }
        requestReconnect()
        // a turn that started meanwhile: requestReconnect only armed the reconnect for its end
        if (synchronized(lock) { running.isNotEmpty() }) {
            republishOptions()
            return
        }
        val id = attachedId
        try {
            ensureConnected()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // ensureConnected already set the state and the error text
            publishCachedOptions()
            return
        }
        if (id == null || isLocalId(id) || synchronized(lock) { id in running || id in sending }) {
            publishCachedOptions()
            return
        }
        try {
            openSession(conversationOf(id))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (attachedId == id) _conversationError.value = e.message
            publishCachedOptions()
        }
    }

    fun refreshSkills() {
        skillsJob?.cancel()
        skillsJob = backendScope.launch {
            val list = ai.antigem.data.skills.AgentSkillsClient.list(AgentKind.FX).getOrNull() ?: return@launch
            _appSkills.value = list.skills.filter { it.enabled && it.kind == "skill" }.map { skill ->
                val name = skill.name.ifBlank { skill.id }
                SlashCommandItem(
                    name = name,
                    command = "/$name",
                    description = skill.description,
                    type = "skill",
                    argumentHint = "What to do"
                )
            }
        }
    }

    private fun setAgentCommands(array: JsonArray?) {
        _agentCommands.value = array.orEmpty().mapNotNull { it.obj() }.mapNotNull { command ->
            val name = command.str("name") ?: return@mapNotNull null
            SlashCommandItem(
                name = name,
                command = "/$name",
                description = command.str("description").orEmpty(),
                type = "command",
                argumentHint = command.o("input").str("hint").orEmpty()
            )
        }
    }

    override fun selectModel(modelId: String) {
        val id = modelId.trim()
        if (id.isEmpty()) return
        _selectedModelId.value = id
        prefs.setModel(id)
        sanitizeEffortForCurrentModel()
        syncEfforts()
        store.currentConversation.value?.takeIf { it.agent == AgentKind.FX }?.let {
            store.currentConversation.value = it.copy(modelId = id)
        }
        backendScope.launch {
            val sid = attachedId ?: return@launch
            if (isLocalId(sid) || !client.isOpen) return@launch
            runCatching { applyConfigOption(sid, "model", id) }
                .onFailure { _toasts.tryEmit("Could not switch the model: ${it.message}") }
        }
    }

    override fun selectEffort(effort: String) {
        val value = FxPreferences.normalizeEffort(effort)
        val changed = _effort.value != value
        _effort.value = value
        prefs.setEffort(value)
        if (!changed) return
        backendScope.launch {
            val option = effortOption()
            if (option != null) {
                // this fx takes the effort live
                val sid = attachedId ?: return@launch
                if (isLocalId(sid) || !client.isOpen) return@launch
                runCatching { applyConfigOption(sid, option.id, value) }
                return@launch
            }
            // fx takes the effort at launch: a new process is needed, but never under a running turn
            requestReconnect()
        }
    }

    /**
     * Picks the speed (standard, fast, ultrafast): a launch flag, applied live only when the session
     * advertises it, else by reconnecting when idle (a running turn is never cancelled).
     */
    fun setSpeed(value: String) {
        val next = FxPreferences.normalizeSpeed(value)
        val changed = prefs.currentSpeed() != next
        prefs.setSpeed(next)
        if (!changed) return
        backendScope.launch {
            val option = speedOption()
            if (option != null) {
                val sid = attachedId
                if (sid == null || isLocalId(sid) || !client.isOpen) return@launch
                if (option.options.any { it.value == next } &&
                    runCatching { applyConfigOption(sid, option.id, next) }.isSuccess
                ) return@launch
            }
            requestReconnect()
        }
    }

    /**
     * Picks the ACP permission mode (ask, auto, full-access). It applies now when a session is open, and to
     * the next session otherwise; it never opens a connection.
     */
    fun selectMode(modeId: String) {
        val id = modeId.trim()
        if (id.isEmpty()) return
        if (id in FxPreferences.MODES) prefs.setPermissionMode(id)
        _modeId.value = id
        backendScope.launch {
            val sid = attachedId ?: return@launch
            if (isLocalId(sid) || !client.isOpen) return@launch
            runCatching {
                client.request("session/set_mode", buildJsonObject {
                    put("sessionId", sid)
                    put("modeId", id)
                }, 30_000)
            }.onSuccess {
                synchronized(lock) { sessionModeIds[sid] = id }
            }.onFailure {
                _toasts.tryEmit("Could not switch the permission mode: ${it.message}")
            }
        }
    }

    override suspend fun switchModelOf(id: String, modelId: String): Result<Unit> =
        switchModelOf(id, modelId, effort = null)

    /** Picks the model (and effort) of any chat; applies to its next message (or now, when it is open). */
    suspend fun switchModelOf(id: String, modelId: String, effort: String? = null): Result<Unit> = runCatching {
        val model = modelId.trim()
        if (model.isNotEmpty()) {
            prefs.setModel(model)
            _selectedModelId.value = model
            store.currentConversation.value?.takeIf { it.id == id }?.let { store.currentConversation.value = it.copy(modelId = model) }
        }
        effort?.takeIf { it.isNotBlank() }?.let { value ->
            val normalized = FxPreferences.normalizeEffort(value)
            prefs.setEffort(normalized)
            _effort.value = normalized
        }
        sanitizeEffortForCurrentModel()
        syncEfforts()
        if (attachedId == id && client.isOpen && !isLocalId(id)) {
            if (model.isNotEmpty()) applyConfigOption(id, "model", model)
            val effortId = effortOption(configOf(id))?.id.orEmpty()
            effort?.takeIf { it.isNotBlank() }?.let { value ->
                if (effortId.isNotBlank()) applyConfigOption(id, effortId, value)
            }
        } else {
            synchronized(lock) { chosenModel[id] = model to effort }
        }
    }

    // ------------------------------------------------------------------ sending

    override fun sendMessage(content: String) {
        val attachments = store.attachments.value
        if (content.isBlank() && attachments.isEmpty()) return
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.FX) return
        store.attachments.value = emptyList()
        sendNow(conv, content, attachments)
    }

    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        if (content.isBlank() && attachments.isEmpty()) return false
        val conv = store.currentConversation.value ?: return false
        if (conv.agent != AgentKind.FX) return false
        sendNow(conv, content, attachments)
        return true
    }

    /** Sends fx's `/compact`: the agent summarizes the chat so far to free context space. */
    fun sendCompact() {
        if (_isStreaming.value) {
            _toasts.tryEmit("Stop the reply first")
            return
        }
        sendMessage("/compact")
    }

    private fun sendNow(conv: Conversation, content: String, attachments: List<ChatAttachment>) {
        val text = content.trim()
        if (text.isBlank() && attachments.isEmpty()) return
        // sending is explicit use: it works after a Stop too
        started = true
        val title = if (conv.title == "New Chat" || conv.title.isBlank()) {
            val first = ai.antigem.data.remote.PromptExpansion.collapse(text.ifBlank { "Attachment" })
                .lines().firstOrNull { it.isNotBlank() }.orEmpty()
            (first.take(40) + if (first.length > 40) "..." else "").ifBlank { "New Chat" }
        } else conv.title
        val updated = conv.copy(title = title, updatedAt = now(), modelId = _selectedModelId.value)
        store.currentConversation.value = updated
        _conversationError.value = null
        // check, claim and (when busy) queue in one atomic step: attachedId may be renamed by adoptSession
        // between reading it and claiming, which would let a second sender start send() on the same session
        val claimed = synchronized(lock) {
            val target = attachedId ?: updated.id
            if (target in running || target in sending) {
                queues.getOrPut(target) { mutableListOf() }.add(FxQueued("fxq_" + UUID.randomUUID().toString(), text, attachments))
                false
            } else {
                sending.add(target)
                true
            }
        }
        if (!claimed) {
            publishQueue()
            return
        }
        // the claim is released by send() itself (it knows the session's final id), so no wrapper may remove it
        backendScope.launch { send(updated, text, attachments) }
    }

    /** Sends one prompt and folds its streamed updates in (on [backendScope]). */
    private suspend fun send(conv: Conversation, text: String, attachments: List<ChatAttachment>, echoPrompt: Boolean = true) {
        var sessionId = conv.id
        var drain = false
        // a retry's prompt is already in the chat: it is not added twice
        var promptShown = !echoPrompt
        try {
            ensureConnected()
            // the session is made or its history replayed first, so the prompt below is never wiped by it
            sessionId = ensureSession(conv)
            // the chat on screen keeps showing this turn after a stop, a restart or a detach
            val visible = store.currentConversation.value?.id
            if (fxIsVisibleSession(visible, sessionId, conv.id)) attachedId = sessionId
            // claimed at once: a message sent in the same breath queues instead of making a second session
            synchronized(lock) { running.add(sessionId) }
            applyChatConfig(sessionId)
            val transcript = transcriptOf(sessionId)
            if (echoPrompt) {
                transcript.onLocalUser(text, attachments)
                promptShown = true
            }
            publishRunning()
            publishMessages(sessionId)
            val blocks = promptBlocks(text, attachments, takePersonaForPrompt(sessionId))
            val result = client.request("session/prompt", buildJsonObject {
                put("sessionId", sessionId)
                put("prompt", JsonArray(blocks))
            }, timeoutMs = null)
            transcript.finishTurn()
            val stopReason = result.obj().str("stopReason")
            if (stopReason == "refusal") transcript.addError("fx refused the request", "The model declined this prompt.")
            drain = stopReason != "cancelled"
        } catch (e: CancellationException) {
            transcriptOf(sessionId).finishTurn()
            throw e
        } catch (e: Exception) {
            val transcript = transcriptOf(sessionId)
            // the attempt is never lost: its prompt and attachments stay visible and retryable
            if (!promptShown) transcript.onLocalUser(text, attachments)
            transcript.addError("fx did not answer", e.message ?: "Unknown error")
        } finally {
            synchronized(lock) {
                running.remove(sessionId)
                // the claim may have moved to this id when a fresh chat was adopted
                sending.remove(sessionId)
            }
            cancelPermissions(sessionId)
            val forceDrain = synchronized(lock) { drainAfterStop.remove(sessionId) }
            publishRunning()
            publishMessages(sessionId)
            onTurnFinished()
            // a launch flag switch waited for this turn: replace the connection now, without cancelling anything
            val reconnect = synchronized(lock) {
                if (running.isEmpty() && reconnectPending) {
                    reconnectPending = false
                    true
                } else false
            }
            if (reconnect) requestReconnect()
            if (drain || forceDrain) drainQueue(sessionId)
        }
    }

    private fun drainQueue(sessionId: String) {
        // Claim the session before launching, like sendNow does: in that window a user send would otherwise
        // start a second concurrent session/prompt on the same ACP session.
        val next = synchronized(lock) {
            if (sessionId in running || sessionId in sending) return
            queues[sessionId]?.removeFirstOrNull()?.also { sending.add(sessionId) }
        }
        publishQueue()
        if (next == null) return
        val conv = conversationOf(sessionId)
        // the claim is released by send() itself (it knows the session's final id), so no wrapper may remove it
        backendScope.launch { send(conv, next.text, next.attachments) }
    }

    private suspend fun promptBlocks(text: String, attachments: List<ChatAttachment>, persona: String? = null): List<JsonObject> {
        val blocks = ArrayList<JsonObject>()
        // the app's hidden context (global context, memory) goes in front of what was typed; fx names the chat
        // after its first lines, so the typed text goes first and the context after it as its own block
        val lead = LEADING_HIDDEN.find(text)?.value
        val typed = lead?.let { text.substring(it.length) }
        if (lead != null && !typed.isNullOrBlank()) {
            blocks.add(textBlock(typed))
            blocks.add(textBlock(lead.trim()))
        } else if (text.isNotBlank()) {
            blocks.add(textBlock(text))
        }
        // a team persona fx has no system prompt for goes with the first prompt
        if (!persona.isNullOrBlank()) blocks.add(textBlock(persona))
        for (attachment in attachments) attachmentBlocks(attachment, blocks)
        if (blocks.isEmpty()) blocks.add(textBlock("See the attached file."))
        return blocks
    }

    private fun textBlock(text: String): JsonObject = buildJsonObject {
        put("type", "text")
        put("text", text)
    }

    private suspend fun attachmentBlocks(attachment: ChatAttachment, blocks: MutableList<JsonObject>) {
        val mime = (attachment.mimeType ?: ai.antigem.data.files.AttachedFiles.mimeOf(attachment.name)).orEmpty().lowercase()
        val base64 = ai.antigem.data.media.InlineMediaStore.base64Of(attachment)
        val uri = attachment.url?.takeIf { it.startsWith("file:") }
            ?: attachment.path.takeIf { it.startsWith("/") }?.let { HostFileUri.of(it) }
            ?: ""
        if (attachment.reference) {
            when {
                uri.isNotBlank() -> blocks.add(resourceLink(uri, attachment.name, mime))
                !base64.isNullOrBlank() && attachment.isImage -> blocks.add(imageBlock(base64, mime))
            }
            return
        }
        if (!base64.isNullOrBlank() && (attachment.isImage || mime.startsWith("image/")) && mime in IMAGE_TYPES) {
            blocks.add(imageBlock(base64, mime))
            return
        }
        if (!base64.isNullOrBlank() && attachment.isAudio && mime.startsWith("audio/")) {
            blocks.add(buildJsonObject {
                put("type", "audio")
                put("data", base64)
                put("mimeType", mime)
            })
            return
        }
        val inlineText = if (mime.startsWith("text/") || mime in TEXT_TYPES) withContext(Dispatchers.IO) {
            runCatching {
                val file = File(attachment.path)
                if (file.isFile && file.length() <= MAX_INLINE_BYTES) file.readText() else null
            }.getOrNull()
        } else null
        when {
            inlineText != null && uri.isNotBlank() -> blocks.add(buildJsonObject {
                put("type", "resource")
                putJsonObject("resource") {
                    put("uri", uri)
                    put("mimeType", mime.ifBlank { "text/plain" })
                    put("text", inlineText)
                }
            })
            uri.isNotBlank() -> blocks.add(resourceLink(uri, attachment.name, mime))
            !base64.isNullOrBlank() -> blocks.add(buildJsonObject {
                put("type", "resource")
                putJsonObject("resource") {
                    put("uri", HostFileUri.of(attachment.name))
                    put("mimeType", mime.ifBlank { "application/octet-stream" })
                    put("blob", base64)
                }
            })
        }
    }

    private fun imageBlock(base64: String, mime: String): JsonObject = buildJsonObject {
        put("type", "image")
        put("data", base64)
        put("mimeType", mime.ifBlank { "image/png" })
    }

    private fun resourceLink(uri: String, name: String, mime: String): JsonObject = buildJsonObject {
        put("type", "resource_link")
        put("uri", uri)
        put("name", name)
        if (mime.isNotBlank()) put("mimeType", mime)
    }

    /**
     * Cancels [id]'s running turn and denies its waiting permissions, only when this backend runs that session:
     * another chat's (or another machine's) session is never touched. A fresh chat with no ACP session yet does
     * nothing.
     */
    fun interrupt(id: String) {
        val target = id.trim()
        if (target.isBlank() || isLocalId(target)) return
        if (!synchronized(lock) { target in running || target in loadedSessions }) return
        backendScope.launch {
            cancelPermissions(target)
            if (client.isOpen) client.notify("session/cancel", buildJsonObject { put("sessionId", target) })
        }
    }

    override fun stopStreaming() {
        val sessionId = attachedId ?: return
        if (isLocalId(sessionId)) {
            cancelPermissions(sessionId)
            return
        }
        interrupt(sessionId)
    }

    // ------------------------------------------------------------------ queue

    override fun sendQueuedNow(id: String) {
        val sessionId = attachedId ?: return
        synchronized(lock) {
            val list = queues[sessionId] ?: return
            val found = list.firstOrNull { it.id == id } ?: return
            list.remove(found)
            list.add(0, found)
        }
        publishQueue()
        if (synchronized(lock) { sessionId in running }) {
            synchronized(lock) { drainAfterStop.add(sessionId) }
            stopStreaming()
        } else {
            backendScope.launch { drainQueue(sessionId) }
        }
    }

    override fun deleteQueued(id: String) {
        val sessionId = attachedId ?: return
        synchronized(lock) { queues[sessionId]?.removeAll { it.id == id } }
        publishQueue()
    }

    // ------------------------------------------------------------------ messages & actions

    /** Re-sends the prompt the reply [assistantMessageId] answered. */
    fun regenerate(assistantMessageId: String) {
        backendScope.launch {
            if (_isStreaming.value) {
                _toasts.tryEmit("Stop the reply first")
                return@launch
            }
            val sessionId = attachedId ?: return@launch
            val user = synchronized(lock) { transcripts[sessionId]?.retryPromptOf(assistantMessageId) } ?: return@launch
            val conv = store.currentConversation.value?.takeIf { it.id == sessionId } ?: return@launch
            // the prompt is already in the chat: retry exactly it, never a second copy
            send(conv, user.content, user.attachments, echoPrompt = false)
        }
    }

    override fun approveTool(toolCall: ToolCall) = approveTool(toolCall, expectedSessionId = null)

    /**
     * Allows the action once. [expectedSessionId] null answers the chat on screen; an id answers that exact
     * pending session even in the background. A request that only offers a permanent allow is left waiting
     * (the chat card lists its options): a generic Allow never grants more than this one action.
     */
    fun approveTool(toolCall: ToolCall, expectedSessionId: String? = null) {
        val pending = synchronized(lock) { permissions[toolCall.id] } ?: return
        if (approveOptionOf(pending.options) == null) {
            _toasts.tryEmit("fx offers only a permanent permission here: pick it in the chat card")
            return
        }
        answerPermission(toolCall.id, expectedSessionId) { p -> approveOptionOf(p.options) }
    }

    override fun rejectTool(toolCall: ToolCall, reason: String?) =
        rejectTool(toolCall, reason, expectedSessionId = null)

    fun rejectTool(toolCall: ToolCall, reason: String? = null, expectedSessionId: String? = null) {
        answerPermission(toolCall.id, expectedSessionId) { pending ->
            pending.options.firstOrNull { it.kind == "reject_once" }?.optionId
                ?: pending.options.firstOrNull { it.kind.startsWith("reject") }?.optionId
        }
        Log.d(TAG, "rejected ${toolCall.id}: ${reason.orEmpty()}")
    }

    override fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>) =
        submitChoices(toolCall, responses, expectedSessionId = null)

    fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>, expectedSessionId: String? = null) {
        answerPermission(toolCall.id, expectedSessionId) { pending ->
            responses.firstOrNull()?.selectedOptionIds?.firstOrNull()
                ?.takeIf { id -> pending.options.any { it.optionId == id } }
        }
    }

    fun cancelChoices(toolCall: ToolCall) = answerPermission(toolCall.id, expectedSessionId = null) { null }

    /** Messages of a chat that is not open (export, share, memory). */
    suspend fun loadMessages(id: String): List<ChatMessage> {
        if (id == attachedId) return _messages.value
        if (synchronized(lock) { id in running }) return emptyList()
        // already loaded in this process: its transcript is here (a second process would be refused as busy)
        val loaded = synchronized(lock) { transcripts[id] }
        if (loaded != null && synchronized(lock) { id in loadedSessions }) {
            val messages = loaded.toChatMessages()
            if (messages.isNotEmpty()) return messages
        }
        val temp = FxAcpClient(prefs)
        return try {
            temp.connect(prefs.currentProvider()).getOrThrow()
            val transcript = FxTranscript(id)
            coroutineScope {
                val collector = launch {
                    temp.events().collect { event ->
                        when (event) {
                            is FxIncoming.Notification -> if (event.method == "session/update" && event.params.str("sessionId") == id) {
                                val update = event.params.o("update") ?: return@collect
                                when (update.str("sessionUpdate")) {
                                    "user_message_chunk" -> transcript.onUserChunk(update.str("messageId"), update.o("content"))
                                    "agent_message_chunk" -> transcript.onAgentChunk(update.o("content"))
                                    "agent_thought_chunk" -> transcript.onThoughtChunk(update.o("content"))
                                    "tool_call" -> transcript.onToolCall(update)
                                    "tool_call_update" -> transcript.onToolCallUpdate(update)
                                    "plan" -> transcript.onPlan(update)
                                }
                            }
                            is FxIncoming.Request -> temp.respondError(event.id, -32601, "Not supported")
                            is FxIncoming.Response -> temp.settle(event)
                            else -> Unit
                        }
                    }
                }
                try {
                    temp.request("initialize", initializeParams(), 30_000)
                    val conv = conversationOf(id)
                    // a read-only load: no team MCP servers are started for an export
                    temp.request("session/load", fxSessionParams(
                        cwd = cwdOf(conv),
                        mcpServers = JsonArray(emptyList()),
                        persona = null,
                        supportsSystemPrompt = false,
                        sessionId = id
                    ), 120_000)
                } finally {
                    // closing the socket ends the channel; the collector still reads every replayed update
                    temp.close()
                }
                collector.join()
            }
            transcript.finishTurn()
            transcript.toChatMessages()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emptyList()
        } finally {
            temp.close()
        }
    }

    override fun renameConversation(id: String, title: String) {
        val value = title.trim()
        synchronized(lock) {
            if (value.isBlank()) customTitles.remove(id) else customTitles[id] = value
            lastServerList = lastServerList.map { if (it.id == id && value.isNotBlank()) it.copy(title = value) else it }
        }
        store.currentConversation.value?.takeIf { it.id == id }?.let {
            store.currentConversation.value = it.copy(title = value.ifBlank { it.title })
        }
        publishConversations()
    }

    override fun setArchived(id: String, archived: Boolean) {
        synchronized(lock) { if (archived) archivedIds.add(id) else archivedIds.remove(id) }
        publishConversations()
    }

    override fun deleteConversation(id: String) {
        if (store.currentConversation.value?.id == id) startNewChat()
        backendScope.launch {
            if (client.isOpen && !isLocalId(id)) {
                runCatching { client.request("session/close", buildJsonObject { put("sessionId", id) }, 15_000) }
            }
            // a permission left waiting for a deleted chat is denied, never left open
            cancelPermissions(id)
            synchronized(lock) {
                deletedIds.add(id)
                localConversations.remove(id)
                lastServerList = lastServerList.filterNot { it.id == id }
                transcripts.remove(id)
                queues.remove(id)
                running.remove(id)
                loadedSessions.remove(id)
                teamContexts.remove(id)
                personaSent.remove(id)
                permissions.entries.removeAll { it.value.sessionId == id }
            }
            _pendingPermissions.value = synchronized(lock) { permissions.values.toList() }
            publishConversations()
            publishRunning()
        }
    }

    override fun forkConversation(id: String) {
        _toasts.tryEmit("fx chats can't be copied yet")
    }

    override fun trimToNewest() {
        val id = attachedId ?: return
        synchronized(lock) { transcripts[id]?.trimToNewest(TRIM_MESSAGES, TRIM_KEEP) }
        publishMessages(id)
    }

    private fun defaultWorkspaceUri(): String {
        // a remote chat gets a Box workspace from the picker; the phone's project path means nothing there
        if (prefs.remote) return ""
        val path = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path.orEmpty()
        return if (path.isBlank()) "" else HostFileUri.of(path)
    }

    private fun workspacePath(conv: Conversation): String? =
        conv.workspaceUri.takeIf { it.isNotBlank() }?.let { HostFileUri.toPath(it) }?.takeIf { it.isNotBlank() }

    /** The session's working folder: the chat's workspace, else the active project (phone), else the bridge's root. */
    private fun cwdOf(conv: Conversation): String {
        workspacePath(conv)?.takeIf { !prefs.remote || !isPhoneOnlyPath(it) }?.let { return it }
        // the Box bridge works from /data/workspace (or its home): never a phone path, never /
        if (prefs.remote) return CLOUD_WORKSPACE
        ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path?.takeIf { it.isNotBlank() }?.let { return it }
        return "/"
    }

    private fun parseTime(value: String?): Long? =
        value?.takeIf { it.isNotBlank() }?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    companion object {
        private const val TAG = "FxBackend"
        /** A chat the app made but fx has not named yet (its first message creates the ACP session). */
        internal const val LOCAL_PREFIX = "fxl_"
        private const val PERMISSION_TIMEOUT_MS = 10 * 60_000L
        /** How long a provider list read is reused before the next connection reads it again. */
        private const val PROVIDERS_TTL_MS = 60_000L
        /** The Box bridge's workspace when the chat names none (its own default). */
        private const val CLOUD_WORKSPACE = "/data/workspace"
        private const val TRIM_MESSAGES = 80
        private const val TRIM_KEEP = 40
        private const val MAX_INLINE_BYTES = 256 * 1024L
        private val IMAGE_TYPES = setOf("image/png", "image/jpeg", "image/webp", "image/gif")
        private val TEXT_TYPES = setOf("application/json", "application/xml", "application/javascript", "application/typescript")
        /** The app's hidden blocks (no visible label) at the start of a prompt. */
        private val LEADING_HIDDEN = Regex("^(\\s*<antigem-expansion command=\"\">[\\s\\S]*?</antigem-expansion>)+\\s*")

        /** The option a plain Allow may pick: only allow_once (a permanent grant needs the card's explicit choice). */
        internal fun approveOptionOf(options: List<FxPermissionOption>): String? =
            options.firstOrNull { it.kind == "allow_once" }?.optionId

        /** A path that only exists on this phone (its app data, shared storage, or the local shell's root). */
        internal fun isPhoneOnlyPath(path: String): Boolean =
            path == "/" || path.startsWith("/data/user/") || path.startsWith("/data/data/") ||
                path.startsWith("/storage/emulated/")

        /**
         * Whether an answer may act on a pending permission: [expectedSessionId] null is the chat on screen
         * ([attachedSessionId]); an explicit id is that exact session even when it is not attached, and a blank
         * id never matches.
         */
        internal fun permissionMatches(pendingSessionId: String, expectedSessionId: String?, attachedSessionId: String?): Boolean =
            if (expectedSessionId == null) pendingSessionId == attachedSessionId
            else expectedSessionId.isNotBlank() && pendingSessionId == expectedSessionId
    }
}
