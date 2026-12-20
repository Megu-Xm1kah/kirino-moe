package ai.antigem.ui.chat

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.antigem.data.box.Box
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.PromptExpansion
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ArtifactSnapshot
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ModelQuota
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.encodeToString
import android.util.Log
import org.json.JSONObject
import java.util.UUID
import ai.antigem.i18n.L

data class PendingToolApproval(
    val toolCall: ai.antigem.domain.model.ToolCall,
    val messageId: String
)

class ChatViewModel(application: Application) : AndroidViewModel(application) {

    val authPreferences = AuthPreferences(application)
    private val authPrefs get() = authPreferences
    private val store = ai.antigem.data.agent.ChatSessionStore()
    /**
     * The one owner of "which backend serves chat X": the 11 long-lived backends below register with it
     * (agent + machine), it indexes their chats, and its Remapped / Deleted events carry the per-store
     * cleanup that used to be a hand-written fan-out.
     */
    val chatRegistry = ai.antigem.data.agent.ChatRegistry(viewModelScope)
    val agyBackend: ai.antigem.data.agent.agy.AgyChatBackend = ai.antigem.data.agent.agy.AgyChatBackend(
        application = application,
        backendScope = viewModelScope,
        authPrefs = authPrefs,
        store = store,
        isNetworkConnectedProvider = { isNetworkConnected() },
        onHubOnline = { loadMcpServers() },
        // long tool outputs as previews (read whole when a card is opened), as for the other agents below
        toolPreviews = true
    )
    private val mcpManager = ai.antigem.data.agent.agy.AgyMcpManager(viewModelScope, agyBackend.agyHubClient)
    private val pluginsManager = ai.antigem.data.agent.agy.AgyPluginsManager(viewModelScope, agyBackend.agyHubClient, store, mcpManager)
    private val securityManager = ai.antigem.data.agent.agy.AgySecuritySettingsManager(viewModelScope, agyBackend.agyHubClient, authPrefs, store)
    private val agyHubClient get() = agyBackend.agyHubClient
    private val agyBridgeService get() = agyBackend.agyBridgeService

    // ==================== AGENT ROUTING (Antigravity / Claude Code) ====================

    val claudePrefs = ai.antigem.data.agent.claude.ClaudePreferences(application)
    private val claudeClient = ai.antigem.data.agent.claude.ClaudeBridgeClient()
    // the chat screen's Claude chats come with previews of big tool outputs (read whole when a card is opened)
    val claudeBackend = ai.antigem.data.agent.claude.ClaudeChatBackend(application, viewModelScope, store, claudePrefs, claudeClient, toolPreviews = true)
    /** Claude account: sign-in state, plan usage, login / logout. */
    val claudeAccount = ai.antigem.data.agent.claude.ClaudeAccountManager(viewModelScope, claudeClient)
    /** Claude configuration: settings.json, permission rules, MCP, plugins, memory, CLI install. */
    val claudeConfig = ai.antigem.data.agent.claude.ClaudeConfigManager(viewModelScope, claudeClient)
    /** Dictation for Claude chats (Claude's speech-to-text through the bridge). */
    val claudeVoice = ai.antigem.data.agent.claude.ClaudeVoiceTranscriber(claudeClient) { claudePrefs.voiceLanguage.value }

    /** OpenCode: one `opencode serve` on the bridge for all its chats (any provider, OpenAI-compatible ones included). */
    val openCodePrefs = ai.antigem.data.agent.opencode.OpenCodePreferences(application)
    val openCodeBackend = ai.antigem.data.agent.opencode.OpenCodeChatBackend(application, viewModelScope, store, openCodePrefs, toolPreviews = true)

    /** Codex: one `codex app-server` on the bridge for all its chats (OpenAI's Codex CLI, ChatGPT sign-in). */
    val codexPrefs = ai.antigem.data.agent.codex.CodexPreferences(application)
    val codexBackend = ai.antigem.data.agent.codex.CodexChatBackend(application, viewModelScope, store, codexPrefs, toolPreviews = true)
    /** Dictation for Codex chats: the phone's own speech recognizer, in the device's language (Codex has none of its own). */
    val codexVoice = ai.antigem.data.jarvis.AndroidSpeechTranscriber(application) { java.util.Locale.getDefault().toLanguageTag() }

    /** Local: on-device models run by the app (LiteRT-LM), plain chat without tools or app context. */
    val localBackend = ai.antigem.data.agent.local.LocalChatBackend(application, viewModelScope, store)

    /** DeepSeek Harness: one remote `dsh` on the configured dsh-bridge host for all its chats (any provider, custom ones too). */
    val dshPrefs = ai.antigem.data.agent.dsh.DshPreferences(application)
    val dshBackend = ai.antigem.data.agent.dsh.DshChatBackend(application, viewModelScope, store, dshPrefs, toolPreviews = true)

    /** fx: the ACP agent, one process per connection; the phone backend and the Box one are separate instances. */
    val fxPrefs = ai.antigem.data.agent.fx.FxPreferences(application, remote = false)
    val remoteFxPrefs = ai.antigem.data.agent.fx.FxPreferences(application, remote = true)
    val fxBackend = ai.antigem.data.agent.fx.FxChatBackend(application, viewModelScope, store, fxPrefs)
    val remoteFxBackend = ai.antigem.data.agent.fx.FxChatBackend(application, viewModelScope, store, remoteFxPrefs)

    /** Every machine the app can talk to and which one is active; the prefs above read the active box from it. */
    private val boxRegistry = BoxRegistry.of(application)

    private val _cloudWorkspaces = MutableStateFlow<List<String>>(emptyList())
    /** The remote host's workspace directories (root first), loaded on demand for the fresh-chat folder picker. */
    val cloudWorkspaces: StateFlow<List<String>> = _cloudWorkspaces.asStateFlow()
    private val _isLoadingCloudWorkspaces = MutableStateFlow(false)
    val isLoadingCloudWorkspaces: StateFlow<Boolean> = _isLoadingCloudWorkspaces.asStateFlow()
    private val _selectedCloudWorkspace = MutableStateFlow<String?>(null)
    /** The Box workspace picked for cloud chats, kept apart from the phone's active project entirely. */
    val selectedCloudWorkspace: StateFlow<String?> = _selectedCloudWorkspace.asStateFlow()
    /** Bumped whenever the cloud host changes or a refresh starts, so stale list responses never apply. */
    private val cloudWorkspacesGen = java.util.concurrent.atomic.AtomicLong(0)

    init {
        // a different remote host means a different workspace tree: drop the old host's list and pick at once
        // (StateFlow already conflates equal values and forbids distinctUntilChanged, so track the last host
        // here and skip only the initial emission)
        viewModelScope.launch {
            var lastHost: String? = null
            dshPrefs.remoteUrl.collect { host ->
                if (host == lastHost) return@collect
                val first = lastHost == null
                lastHost = host
                if (first) return@collect
                cloudHostChanged()
            }
        }
    }

    /**
     * Picks the Box (remote host) workspace for cloud chats only: never touches the phone's active project
     * or its preferences. A cloud chat on screen (or a fresh one) gets the pick as its workspaceUri.
     */
    fun selectCloudWorkspace(path: String?) {
        val v = path?.trim()?.takeIf { it.isNotBlank() }
        _selectedCloudWorkspace.value = v
        val conv = store.currentConversation.value ?: return
        if (conv.agent != AgentKind.DSH && !activeRemoteTarget.value) return
        applySelectedCloudWorkspace(
            conv.agent,
            useRemoteBackend = activeRemoteTarget.value,
            uri = v?.let { ai.antigem.data.remote.HostFileUri.of(it) }.orEmpty()
        )
        // an already-created cloud chat keeps its server-side folder (the backends only take a fresh
        // chat's), so mirror the pick onto its conversation row itself as well
        val uri = v?.let { ai.antigem.data.remote.HostFileUri.of(it) }.orEmpty()
        store.currentConversation.value?.takeIf { it.id == conv.id && it.workspaceUri != uri }
            ?.let { store.currentConversation.value = it.copy(workspaceUri = uri) }
    }

    /** Applies the picked Box workspace ([uri] given, else the current pick) to a cloud chat of [agent]. */
    private fun applySelectedCloudWorkspace(agent: AgentKind, useRemoteBackend: Boolean, uri: String? = null) {
        val target = uri ?: _selectedCloudWorkspace.value?.let { ai.antigem.data.remote.HostFileUri.of(it) } ?: return
        when (agent) {
            AgentKind.OPENCODE -> (if (useRemoteBackend) remoteOpenCodeBackend else routedOpenCodeBackend).setWorkspaceOfNewChat(target)
            AgentKind.CODEX -> (if (useRemoteBackend) remoteCodexBackend else routedCodexBackend).setWorkspaceOfNewChat(target)
            AgentKind.DSH -> dshBackend.setWorkspaceOfNewChat(target)
            AgentKind.FX -> (if (useRemoteBackend) remoteFxBackend else fxBackend).setWorkspaceOfNewChat(target)
            AgentKind.AGY -> if (useRemoteBackend) remoteAgyBackend.setWorkspaceOfNewChat(target)
            else -> Unit
        }
    }

    // ==================== REMOTE BOX (OpenCode / Codex on the dsh-bridge host) ====================

    /**
     * Box (remote host) OpenCode/Codex backends: the same backend classes on remote clients, idle until a Box
     * chat is opened or a fresh chat is toggled to Box (and never started when no remote host is configured).
     * A Box chat created on one pins its id in [dshPrefs] (see [isBoxChatId]), so it always comes back here.
     */
    val remoteOpenCodeBackend = ai.antigem.data.agent.opencode.OpenCodeChatBackend(
        application, viewModelScope, store, openCodePrefs,
        client = ai.antigem.data.agent.opencode.OpenCodeBridgeClient(remote = true, remotePrefs = dshPrefs),
        toolPreviews = true,
        onRemoteChatCreated = { id -> dshPrefs.addBoxOpenCodeId(id) },
        onRemoteChatDeleted = { id ->
            chatRegistry.forget(id)
            dshPrefs.removeBoxOpenCodeId(id)
        }
    )
    val remoteCodexBackend = ai.antigem.data.agent.codex.CodexChatBackend(
        application, viewModelScope, store, codexPrefs,
        client = ai.antigem.data.agent.codex.CodexBridgeClient(remote = true, remotePrefs = dshPrefs),
        toolPreviews = true,
        onRemoteChatCreated = { newId, oldId ->
            if (oldId != null && oldId != newId) {
                // the registry's Remapped event moves the Box pin (and anything else keyed by the chat id);
                // when the moved handle is not a Box one the event cannot do it, so the pin moves here
                val moved = chatRegistry.remap(oldId, newId, AgentKind.CODEX, ai.antigem.data.agent.ChatHost.BOX)
                if (moved == null || moved.host != ai.antigem.data.agent.ChatHost.BOX || moved.agent != AgentKind.CODEX) {
                    dshPrefs.addBoxCodexId(newId)
                    dshPrefs.removeBoxCodexId(oldId)
                }
            } else {
                dshPrefs.addBoxCodexId(newId)
            }
        },
        onRemoteChatDeleted = { id ->
            chatRegistry.forget(id)
            dshPrefs.removeBoxCodexId(id)
        }
    )

    /**
     * AGY on the Box host (the bridge's `/api/agy`): independent of [agyBackend]'s phone hub, sharing only the
     * chat-on-screen store. Its pinned chat ids live in its own prefs, so the phone hub is never disturbed.
     */
    val remoteAgyBackend = ai.antigem.data.agent.agy.RemoteAgyBackend(application, viewModelScope, store, dshPrefs)

    /**
     * The registry's backend table: every long-lived instance by agent and machine. Registration also
     * starts indexing each backend's listed chats, so a chat-id lookup never needs the per-agent `?:`
     * chains. The listener is the one place that reacts to a chat id moving or a chat going away.
     */
    init {
        chatRegistry.register(agyBackend, AgentKind.AGY, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(remoteAgyBackend, AgentKind.AGY, ai.antigem.data.agent.ChatHost.BOX)
        chatRegistry.register(claudeBackend, AgentKind.CLAUDE, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(openCodeBackend, AgentKind.OPENCODE, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(remoteOpenCodeBackend, AgentKind.OPENCODE, ai.antigem.data.agent.ChatHost.BOX)
        chatRegistry.register(codexBackend, AgentKind.CODEX, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(remoteCodexBackend, AgentKind.CODEX, ai.antigem.data.agent.ChatHost.BOX)
        chatRegistry.register(localBackend, AgentKind.LOCAL, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(dshBackend, AgentKind.DSH, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(fxBackend, AgentKind.FX, ai.antigem.data.agent.ChatHost.PHONE)
        chatRegistry.register(remoteFxBackend, AgentKind.FX, ai.antigem.data.agent.ChatHost.BOX)
        chatRegistry.addListener { event ->
            when (event) {
                is ai.antigem.data.agent.ChatRegistryEvent.Deleted -> onChatDeleted(event.id)
                is ai.antigem.data.agent.ChatRegistryEvent.Remapped -> onChatRemapped(event)
            }
        }
    }

    fun isBoxChatId(id: String, agent: AgentKind): Boolean = when (agent) {
        AgentKind.OPENCODE -> id in dshPrefs.boxOpenCodeIds.value
        AgentKind.CODEX -> id in dshPrefs.boxCodexIds.value
        AgentKind.AGY -> remoteAgyBackend.isBoxChat(id)
        AgentKind.FX -> id in dshPrefs.boxFxIds.value
        else -> false
    }

    /** True when [conv] is a Box (remote host) chat. */
    fun isBoxConversation(conv: Conversation): Boolean = isBoxChatId(conv.id, conv.agent)

    /** A just-started chat nothing was sent in yet (its id is still the fresh one). */
    private fun isFreshChat(conv: Conversation?): Boolean =
        conv != null && (conv.title == "New Chat" || conv.id.startsWith("codex-new-"))

    /**
     * Whether the active box has both a bridge URL and token. The registry is the source of truth; the prefs
     * flows are only the fallback while no box exists (the old single-box slots).
     */
    private fun remoteConfigured(box: Box?): Boolean =
        if (box != null) box.dshUrl.isNotBlank() && box.dshToken.isNotBlank()
        else dshPrefs.remoteUrl.value.isNotBlank() && dshPrefs.remoteToken.value.isNotBlank()

    private val remoteBoxConfigured: Flow<Boolean> = combine(
        boxRegistry.active, dshPrefs.remoteUrl, dshPrefs.remoteToken
    ) { box, url, token ->
        if (box != null) box.dshUrl.isNotBlank() && box.dshToken.isNotBlank()
        else url.isNotBlank() && token.isNotBlank()
    }

    /**
     * Whether the chat on screen runs on the Box: a pinned Box chat always does; a fresh OpenCode/Codex chat
     * follows the Phone/Box toggle ([setNewChatRemoteTarget]); every other chat stays on this phone.
     */
    val activeRemoteTarget: StateFlow<Boolean> = combine(
        store.currentConversation,
        combine(dshPrefs.boxOpenCodeIds, dshPrefs.boxCodexIds, remoteAgyBackend.boxChatIds, dshPrefs.boxFxIds, dshPrefs.newChatBoxTarget) { oc, cx, ag, fx, newBox ->
            RemoteChatIds(oc, cx, ag, fx, newBox)
        },
        remoteBoxConfigured
    ) { conv, boxIds, remoteConfigured ->
        val (openCodeIds, codexIds, agyIds, fxIds, newBox) = boxIds
        when (conv?.agent) {
            // a pinned Box chat stays routed to the Box even while no remote host is configured (the remote
            // backend then surfaces its configure-the-host error); a fresh chat only follows the toggle
            // while a remote host is configured, so new chats default to Phone otherwise
            AgentKind.OPENCODE -> conv != null && (conv.id in openCodeIds || (remoteConfigured && isFreshChat(conv) && newBox))
            AgentKind.CODEX -> conv != null && (conv.id in codexIds || (remoteConfigured && isFreshChat(conv) && newBox))
            AgentKind.AGY -> conv != null && conv.id in agyIds
            AgentKind.FX -> conv != null && (conv.id in fxIds || (remoteConfigured && isFreshChat(conv) && newBox))
            else -> false
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** The Phone/Box toggle on a fresh OpenCode/Codex chat ([activeRemoteTarget] follows it at once). */
    fun setNewChatRemoteTarget(box: Boolean) {
        dshPrefs.setNewChatBoxTarget(box)
        if (!box) return
        ensureRemoteBackendStarted(store.currentConversation.value?.agent ?: newChatAgent.value)
        ensureRemoteBackendStarted(newChatAgent.value)
    }

    /** True when the active box has a remote bridge URL and token (the legacy slots while no box exists). */
    fun isRemoteBoxConfigured(): Boolean = remoteConfigured(boxRegistry.active.value)

    /** Starts a Box backend on demand (no-op when no remote host is configured or its agent is turned off). */
    fun ensureRemoteHarnessStarted(agent: AgentKind) = ensureRemoteBackendStarted(agent)

    private fun ensureRemoteBackendStarted(agent: AgentKind) {
        if (!dshPrefs.isRemoteConfigured()) return
        when (agent) {
            AgentKind.OPENCODE -> if (AgentKind.OPENCODE in enabledAgents.value) remoteOpenCodeBackend.start()
            AgentKind.CODEX -> if (AgentKind.CODEX in enabledAgents.value) remoteCodexBackend.start()
            AgentKind.AGY -> if (AgentKind.AGY in enabledAgents.value) remoteAgyBackend.start()
            AgentKind.FX -> if (AgentKind.FX in enabledAgents.value) remoteFxBackend.start(explicit = true)
            else -> Unit
        }
    }

    /** The backend of the chat on screen for OpenCode actions/reads (Box for a Box OpenCode chat). */
    private val routedOpenCodeBackend: ai.antigem.data.agent.opencode.OpenCodeChatBackend
        get() = if (activeRemoteTarget.value && store.currentConversation.value?.agent == AgentKind.OPENCODE) remoteOpenCodeBackend else openCodeBackend

    /** The backend of the chat on screen for Codex actions/reads (Box for a Box Codex chat). */
    private val routedCodexBackend: ai.antigem.data.agent.codex.CodexChatBackend
        get() = if (activeRemoteTarget.value && store.currentConversation.value?.agent == AgentKind.CODEX) remoteCodexBackend else codexBackend

    private val isAgyActive get() = store.currentConversation.value?.agent == AgentKind.AGY

    /** The AGY chat on screen runs on the Box: its AGY-specific actions go to [remoteAgyBackend], not the hub. */
    private val agyRemoteOnScreen get() = activeRemoteTarget.value && isAgyActive

    /** The AGY backend of the chat on screen (Box for a Cloud AGY chat, the phone hub otherwise). */
    private val routedAgyBackend: ai.antigem.data.agent.AgentChatBackend
        get() = chatRegistry.backend(
            AgentKind.AGY,
            if (agyRemoteOnScreen) ai.antigem.data.agent.ChatHost.BOX else ai.antigem.data.agent.ChatHost.PHONE
        ) ?: agyBackend

    fun openCodeBackendFor(id: String): ai.antigem.data.agent.opencode.OpenCodeChatBackend =
        if (id in dshPrefs.boxOpenCodeIds.value) remoteOpenCodeBackend else openCodeBackend

    fun codexBackendFor(id: String): ai.antigem.data.agent.codex.CodexChatBackend =
        if (id in dshPrefs.boxCodexIds.value) remoteCodexBackend else codexBackend

    /**
     * The fx backend of chat [id]: the Box one when the chat is pinned there or the Box lists it, the phone one
     * when this phone lists it, and the current Phone/Cloud target for a chat not listed yet. Never the other machine.
     */
    fun fxBackendFor(id: String): ai.antigem.data.agent.fx.FxChatBackend = when {
        id in dshPrefs.boxFxIds.value -> remoteFxBackend
        remoteFxBackend.conversations.value.any { it.id == id } -> remoteFxBackend
        fxBackend.conversations.value.any { it.id == id } -> fxBackend
        // not listed anywhere yet (just created): the fresh-chat target decides, never the other machine
        dshPrefs.newChatBoxTarget.value && dshPrefs.isRemoteConfigured() -> remoteFxBackend
        else -> fxBackend
    }

    /** The fx backend of the chat on screen (its Box one for a Box chat). */
    val fxBackendForScreen: ai.antigem.data.agent.fx.FxChatBackend
        get() = if (activeRemoteTarget.value && store.currentConversation.value?.agent == AgentKind.FX) remoteFxBackend else fxBackend

    /** True when fx chat [id] is a Box chat (pinned or listed there), for the Phone/Cloud restart decisions. */
    fun isFxBoxChat(id: String): Boolean =
        id in dshPrefs.boxFxIds.value || remoteFxBackend.conversations.value.any { it.id == id }

    /** OpenCode chats of both hosts (the Box list is empty while its backend never started). */
    private val allOpenCodeConversations: StateFlow<List<Conversation>> = combine(
        openCodeBackend.conversations, remoteOpenCodeBackend.conversations
    ) { phone, box ->
        if (box.isEmpty()) phone else (phone + box).distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, openCodeBackend.conversations.value)

    /** Codex chats of both hosts (the Box list is empty while its backend never started). */
    private val allCodexConversations: StateFlow<List<Conversation>> = combine(
        codexBackend.conversations, remoteCodexBackend.conversations
    ) { phone, box ->
        if (box.isEmpty()) phone else (phone + box).distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, codexBackend.conversations.value)

    /** AGY chats of both hosts (the Box list is empty while its backend never started). */
    private val allAgyConversations: StateFlow<List<Conversation>> = combine(
        agyBackend.conversations, remoteAgyBackend.conversations
    ) { phone, box ->
        if (box.isEmpty()) phone else (phone + box).distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, agyBackend.conversations.value)

    /** fx chats of both hosts (each backend lists only its own machine). */
    private val allFxConversations: StateFlow<List<Conversation>> = combine(
        fxBackend.conversations, remoteFxBackend.conversations
    ) { phone, box ->
        if (box.isEmpty()) phone else (phone + box).distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, fxBackend.conversations.value)

    /** [local] on this phone, [box] on the remote host: the flow of the chat on screen's target. */
    private fun <T> routedFlow(local: StateFlow<T>, box: StateFlow<T>): StateFlow<T> =
        combine(local, box, activeRemoteTarget) { phone, remote, isBox -> if (isBox) remote else phone }
            .stateIn(viewModelScope, SharingStarted.Eagerly, local.value)

    /**
     * The same for one member of the [ai.antigem.data.agent.AgentChatBackend] contract: both sides come
     * from [chatRegistry]'s phone / Box registration of [agent], so a routed pair is never spelled as two
     * concrete backend fields.
     */
    private fun <T> routedFlow(agent: AgentKind, member: (ai.antigem.data.agent.AgentChatBackend) -> StateFlow<T>): StateFlow<T> {
        val phone = member(
            chatRegistry.backend(agent, ai.antigem.data.agent.ChatHost.PHONE)
                ?: error("No phone backend registered for $agent")
        )
        val box = chatRegistry.backend(agent, ai.antigem.data.agent.ChatHost.BOX)
        return if (box == null) routedFlow(phone, phone) else routedFlow(phone, member(box))
    }

    private val routedOpenCodeStreaming = routedFlow(AgentKind.OPENCODE) { it.isStreaming }
    private val routedCodexStreaming = routedFlow(AgentKind.CODEX) { it.isStreaming }
    private val routedOpenCodeAvailableModels = routedFlow(openCodeBackend.availableModels, remoteOpenCodeBackend.availableModels)
    private val routedCodexAvailableModels = routedFlow(codexBackend.availableModels, remoteCodexBackend.availableModels)
    private val routedOpenCodeRefreshingModels = routedFlow(openCodeBackend.isRefreshingModels, remoteOpenCodeBackend.isRefreshingModels)
    private val routedCodexRefreshingModels = routedFlow(codexBackend.isRefreshingModels, remoteCodexBackend.isRefreshingModels)
    private val routedOpenCodeSelectedModelId = routedFlow(openCodeBackend.selectedModelId, remoteOpenCodeBackend.selectedModelId)
    private val routedCodexSelectedModelId = routedFlow(codexBackend.selectedModelId, remoteCodexBackend.selectedModelId)
    private val routedOpenCodeLoading = routedFlow(AgentKind.OPENCODE) { it.isLoadingConversation }
    private val routedCodexLoading = routedFlow(AgentKind.CODEX) { it.isLoadingConversation }
    private val routedOpenCodeMessages = routedFlow(AgentKind.OPENCODE) { it.messages }
    private val routedCodexMessages = routedFlow(AgentKind.CODEX) { it.messages }
    private val routedOpenCodeError = routedFlow(AgentKind.OPENCODE) { it.conversationError }
    private val routedCodexError = routedFlow(AgentKind.CODEX) { it.conversationError }
    private val routedOpenCodeRunning = routedFlow(openCodeBackend.isCurrentChatActivelyRunning, remoteOpenCodeBackend.isCurrentChatActivelyRunning)
    private val routedCodexRunning = routedFlow(codexBackend.isCurrentChatActivelyRunning, remoteCodexBackend.isCurrentChatActivelyRunning)
    private val routedCodexQueued = routedFlow(codexBackend.queuedMessages, remoteCodexBackend.queuedMessages)

    // fx state of the chat on screen: the Box backend for a Box chat, this phone's otherwise
    private val routedFxStreaming = routedFlow(AgentKind.FX) { it.isStreaming }
    private val routedFxAvailableModels = routedFlow(fxBackend.availableModels, remoteFxBackend.availableModels)
    private val routedFxRefreshingModels = routedFlow(fxBackend.isRefreshingModels, remoteFxBackend.isRefreshingModels)
    private val routedFxSelectedModelId = routedFlow(fxBackend.selectedModelId, remoteFxBackend.selectedModelId)
    private val routedFxLoading = routedFlow(AgentKind.FX) { it.isLoadingConversation }
    private val routedFxMessages = routedFlow(AgentKind.FX) { it.messages }
    private val routedFxError = routedFlow(AgentKind.FX) { it.conversationError }
    private val routedFxRunning = routedFlow(fxBackend.isCurrentChatActivelyRunning, remoteFxBackend.isCurrentChatActivelyRunning)
    private val routedFxQueued = routedFlow(fxBackend.queuedMessages, remoteFxBackend.queuedMessages)

    // AGY's shared-interface state: the Box backend for a Cloud AGY chat, the phone hub otherwise
    private val routedAgyStreaming = routedFlow(AgentKind.AGY) { it.isStreaming }
    private val routedAgyAvailableModels = routedFlow(agyBackend.availableModels, remoteAgyBackend.availableModels)
    private val routedAgyRefreshingModels = routedFlow(agyBackend.isRefreshingModels, remoteAgyBackend.isRefreshingModels)
    private val routedAgySelectedModelId = routedFlow(agyBackend.selectedModelId, remoteAgyBackend.selectedModelId)
    private val routedAgyLoading = routedFlow(AgentKind.AGY) { it.isLoadingConversation }
    private val routedAgyMessages = routedFlow(AgentKind.AGY) { it.messages }
    private val routedAgyError = routedFlow(AgentKind.AGY) { it.conversationError }
    private val routedAgyRunning = routedFlow(agyBackend.isCurrentChatActivelyRunning, remoteAgyBackend.isStreaming)
    private val routedAgyPendingApprovals = routedFlow(agyBackend.pendingApprovals, remoteAgyBackend.pendingApprovals)

    // one activity state per backend, routed like its other state: the chat on screen's agent answers [chatActivity]
    private val routedAgyActivity = routedFlow(AgentKind.AGY) { it.activity }
    private val routedOpenCodeActivity = routedFlow(AgentKind.OPENCODE) { it.activity }
    private val routedCodexActivity = routedFlow(AgentKind.CODEX) { it.activity }
    private val routedFxActivity = routedFlow(AgentKind.FX) { it.activity }

    /** Agent of the conversation on screen; chat actions go to that agent's backend. */
    val activeAgent: StateFlow<AgentKind> = store.currentConversation
        .map { it?.agent ?: AgentKind.AGY }
        .stateIn(viewModelScope, SharingStarted.Eagerly, AgentKind.AGY)

    init {
        // the reverse MCP relay: connects whenever a remote DSH bridge is configured and enabled (no-op otherwise)
        ai.antigem.data.agent.dsh.DshMcpRelayClient.syncConfig(application)
        // chats opened before show their kept newest part at once while their agent loads them (see messages)
        ChatTails.init(application)
        // chats an orchestrator marked read-only: the viewer bar reads it, chat_mcp writes it
        ai.antigem.data.chat.ChatReadOnly.init(application)
        // empty chats chat_new started: kept in the sidebar across restarts until their session is listed
        ai.antigem.data.chat.PendingChatDrafts.init(application)
        // an opened card whose output came cut (a preview, an Antigravity step without its detail): the open chat's
        // agent reads it whole
        // the first view model keeps it: the floating window has a second one, and it must not take the main's
        if (ai.antigem.domain.model.ToolDetailRequests.handler == null) {
            ai.antigem.domain.model.ToolDetailRequests.handler = { tc -> backendOf(store.currentConversation.value?.agent).requestToolDetail(tc) }
        }
        // the open chat's agent, for the crash report (only when it changes)
        viewModelScope.launch {
            store.currentConversation.map { it?.agent?.name ?: "none" }.distinctUntilChanged()
                .collect { ai.antigem.crash.CrashBreadcrumbs.chatAgent = it }
        }
    }

    private val isClaudeActive get() = store.currentConversation.value?.agent == AgentKind.CLAUDE
    private val isOpenCodeActive get() = store.currentConversation.value?.agent == AgentKind.OPENCODE
    private val isCodexActive get() = store.currentConversation.value?.agent == AgentKind.CODEX
    private val isLocalActive get() = store.currentConversation.value?.agent == AgentKind.LOCAL
    private val isDshActive get() = store.currentConversation.value?.agent == AgentKind.DSH
    private val isFxActive get() = store.currentConversation.value?.agent == AgentKind.FX

    /** Agent used for new chats, picked on the empty chat screen (remembered). */
    val newChatAgent: StateFlow<AgentKind> = claudePrefs.newChatAgent

    private val agentPrefs = ai.antigem.data.agent.AgentPreferences(application)
    /** Agents the app runs (Antigravity only until the user chooses). */
    val enabledAgents: StateFlow<Set<AgentKind>> = agentPrefs.enabled
    /** The first-launch agent choice was made. */
    val hasChosenAgents: StateFlow<Boolean> = agentPrefs.hasChosen

    private val _isApplyingAgents = MutableStateFlow(false)
    /** The bridge is restarting for a new agent selection. */
    val isApplyingAgents: StateFlow<Boolean> = _isApplyingAgents.asStateFlow()

    private val isClaudeEnabled get() = AgentKind.CLAUDE in enabledAgents.value
    private val isOpenCodeEnabled get() = AgentKind.OPENCODE in enabledAgents.value
    private val isCodexEnabled get() = AgentKind.CODEX in enabledAgents.value
    private val isLocalEnabled get() = AgentKind.LOCAL in enabledAgents.value
    private val isDshEnabled get() = AgentKind.DSH in enabledAgents.value
    private val isFxEnabled get() = AgentKind.FX in enabledAgents.value

    /** Start on launch for fx: the global toggle and fx's own selection (the bridge has no --no-fx flag). */
    private fun fxLaunchSelected(): Boolean =
        ai.antigem.data.agent.AgentPreferences.fxAutoStartSelected(
            ai.antigem.data.agent.AgentPreferences.autoStartOnLaunchSync(getApplication()),
            ai.antigem.data.agent.AgentPreferences.autoStartHarnessesSync(getApplication())
        )

    /**
     * Whether the phone fx backend may run now: selected for launch, or already started by an explicit Start
     * or a sent message (both leave IDLE). Stop returns it to IDLE, so background retries never revive it.
     */
    private fun fxMayRun(): Boolean =
        fxLaunchSelected() || fxBackend.state.value != ai.antigem.data.agent.fx.FxState.IDLE

    /**
     * Applies an agent selection: saves it, starts / stops Claude Code in the app, leaves a chat of a disabled
     * agent, and restarts the bridge when its flags change (a disabled agent never runs there).
     */
    fun applyAgents(agents: Set<AgentKind>) {
        if (agents.isEmpty()) return
        val before = enabledAgents.value
        val firstChoice = !hasChosenAgents.value
        agentPrefs.setEnabled(agents)
        if (newChatAgent.value !in agents) claudePrefs.setNewChatAgent(if (AgentKind.AGY in agents) AgentKind.AGY else agents.first())
        if (AgentKind.CLAUDE in agents) {
            claudeBackend.start()
            claudeAccount.refreshStatus()
        } else {
            claudeBackend.stop()
        }
        if (AgentKind.OPENCODE in agents) openCodeBackend.start() else { openCodeBackend.stop(); remoteOpenCodeBackend.stop() }
        if (AgentKind.CODEX in agents) codexBackend.start() else { codexBackend.stop(); remoteCodexBackend.stop() }
        if (AgentKind.AGY !in agents) remoteAgyBackend.stop()
        if (AgentKind.LOCAL in agents) localBackend.start() else localBackend.stop()
        if (AgentKind.DSH in agents) dshBackend.start() else dshBackend.stop()
        if (AgentKind.FX in agents) {
            // implicit start: honors Start on launch; an explicit Start or a sent message is not gated
            if (fxLaunchSelected()) fxBackend.start()
            if (dshPrefs.isRemoteConfigured()) remoteFxBackend.start()
        } else {
            fxBackend.stop()
            remoteFxBackend.stop()
        }
        val cur = store.currentConversation.value
        if (cur == null || cur.agent !in agents) startNewChat()
        if (firstChoice) {
            // first launch: the server waited for this choice and now starts with it. If something started it already
            // (with the default agents, i.e. Antigravity only), restart it so the chosen agents run.
            val server = ai.antigem.data.local.LocalServerManager
            val alreadyUp = server.status.value.let {
                it is ai.antigem.data.local.LocalServerStatus.Running || it is ai.antigem.data.local.LocalServerStatus.Starting
            }
            if (alreadyUp && !ai.antigem.data.preferences.AuthPreferences.currentRemoteMode) {
                server.startServer(getApplication(), forceRestart = true)
            } else {
                server.autoStartOnAppLaunch(getApplication())
            }
        } else if (before - AgentKind.LOCAL - AgentKind.DSH - AgentKind.FX != agents - AgentKind.LOCAL - AgentKind.DSH - AgentKind.FX) {
            // (the Local agent runs in the app, not on the server, DSH runs on its remote bridge and fx over the
            // bridge's own route: turning any of them on or off needs no bridge restart)
            // stop the server completely, then restart the app: it starts the server again with the new agents
            viewModelScope.launch {
                _isApplyingAgents.value = true
                runCatching { ai.antigem.data.local.LocalServerManager.stopServerCompletely() }
                val app = getApplication<Application>()
                app.packageManager.getLaunchIntentForPackage(app.packageName)?.component?.let { component ->
                    app.startActivity(android.content.Intent.makeRestartActivityTask(component))
                }
                Runtime.getRuntime().exit(0)
            }
        }
    }

    private val noQuotas = MutableStateFlow<List<ModelQuota>>(emptyList())
    private val alwaysFalse = MutableStateFlow(false)

    private fun <T> byAgent(agy: StateFlow<T>, claude: StateFlow<T>, openCode: StateFlow<T>, codex: StateFlow<T>, local: StateFlow<T>, dsh: StateFlow<T>, fx: StateFlow<T>): StateFlow<T> =
        combine(store.currentConversation, combine(combine(agy, claude, openCode, codex, local) { a, c, o, x, l -> listOf(a, c, o, x, l) }, dsh, fx) { list, d, f -> list + d + f }) { conv, v ->
            when (conv?.agent) {
                AgentKind.CLAUDE -> v[1]
                AgentKind.OPENCODE -> v[2]
                AgentKind.CODEX -> v[3]
                AgentKind.LOCAL -> v[4]
                AgentKind.DSH -> v[5]
                AgentKind.FX -> v[6]
                else -> v[0]
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, agy.value)

    private val noQueued = MutableStateFlow<List<ai.antigem.domain.model.QueuedMessage>>(emptyList())
    /** The AGY backend's queue: the Box backend has none (a prompt while it runs is refused). */
    private val routedAgyQueued = routedFlow(agyBackend.queuedMessages, noQueued)

    /**
     * The agent of chat [conversationId]: the registry's index first (it holds the same backend lists
     * [allConversations] combines, already settled), then a chat on screen the index has not seen, then
     * AGY as before. Disabled agents are filtered exactly like the listed conversations.
     */
    private fun agentOf(conversationId: String): AgentKind =
        chatRegistry.get(conversationId)?.takeIf { it.agent in enabledAgents.value }?.agent
            ?: allConversations.value.find { it.id == conversationId }?.agent
            ?: store.currentConversation.value?.takeIf { it.id == conversationId }?.agent
            ?: AgentKind.AGY

    /**
     * Re-applies an empty chat's saved model, effort, mode and workspace when it is opened or prompted after a
     * restart. AGY keeps its model per chat in memory; the other harnesses can switch an existing session.
     */
    suspend fun restoreDraftConfig(
        id: String,
        agent: AgentKind = agentOf(id),
        claude: ai.antigem.data.agent.claude.ClaudeChatBackend? = null
    ) {
        val draft = ai.antigem.data.chat.PendingChatDrafts.configOf(id) ?: return
        val model = draft.model
        val effort = draft.effort.takeIf { it.isNotBlank() }
        val mode = draft.mode.takeIf { it.isNotBlank() }
        when (agent) {
            AgentKind.AGY -> {
                if (remoteAgyBackend.isBoxChat(id)) {
                    val base = model.ifBlank { remoteAgyBackend.selectedModelId.value }
                    val chosen = effort?.let { agyBackend.modelAtLevel(base, it).getOrNull() } ?: model
                    if (chosen.isNotBlank()) remoteAgyBackend.selectModel(chosen)
                } else {
                    val base = model.ifBlank { agyBackend.selectedModelId.value }
                    val chosen = effort?.let { agyBackend.modelAtLevel(base, it).getOrNull() } ?: model
                    if (chosen.isNotBlank()) agyBackend.rememberChatModel(id, chosen)
                }
            }
            AgentKind.CLAUDE -> {
                // Claude's setters act on one backend's chat: the on-screen one, or the background one sending
                val target = claude ?: claudeBackend
                if (claude != null || store.currentConversation.value?.id == id) {
                    if (model.isNotBlank()) target.selectModel(model)
                    effort?.let { target.setEffort(it) }
                    mode?.let { ai.antigem.data.agent.ChatModes.resolve(AgentKind.CLAUDE, it) }
                        ?.let { target.setPermissionMode(it) }
                }
            }
            AgentKind.OPENCODE -> {
                val target = openCodeBackendFor(id)
                if (model.isNotBlank()) {
                    target.switchModelOf(id, model)
                    effort?.let { target.setVariantOf(id, model, it) }
                }
                mode?.let { target.setAgentOf(id, it) }
            }
            AgentKind.CODEX -> {
                if (model.isNotBlank()) codexBackendFor(id).switchModelOf(id, model)
                effort?.let { ai.antigem.data.agent.codex.CodexChatBackend.setEffortOfThread(id, it, codexBackendFor(id).client) }
                mode?.let { ai.antigem.data.agent.ChatModes.resolve(AgentKind.CODEX, it) }
                    ?.let { codexPrefs.setPlanModeOf(id, it == "plan") }
            }
            AgentKind.DSH -> {
                if (model.isNotBlank()) dshBackend.switchModelOf(id, model, effort)
            }
            AgentKind.FX -> {
                if (model.isNotBlank()) fxBackendFor(id).switchModelOf(id, model, effort)
            }
            AgentKind.LOCAL -> Unit
        }
        // the folder is applied only while the chat is the one on screen (or on the sending background backend)
        val workspace = draft.workspace
        val current = store.currentConversation.value
        if (workspace.isNotBlank() && (current?.id == id || claude?.currentConversation?.value?.id == id)) {
            val uri = ai.antigem.data.remote.HostFileUri.of(workspace)
            when (agent) {
                AgentKind.AGY -> if (current != null && current.id == id) store.currentConversation.value = current.copy(workspaceUri = uri)
                AgentKind.CLAUDE -> (claude ?: claudeBackend).setWorkspaceOfNewChat(uri)
                AgentKind.OPENCODE -> routedOpenCodeBackend.setWorkspaceOfNewChat(uri)
                AgentKind.CODEX -> routedCodexBackend.setWorkspaceOfNewChat(uri)
                AgentKind.DSH -> dshBackend.setWorkspaceOfNewChat(uri)
                AgentKind.FX -> fxBackendFor(id).setWorkspaceOfNewChat(uri)
                AgentKind.LOCAL -> Unit
            }
        }
    }

    private fun claudeNotSupported(action: String) {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.actionIsNotAvailableInClaude(action), ai.antigem.ui.components.ChatToastType.INFO)
    }

    private fun openCodeNotSupported(action: String) {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.actionIsNotAvailableInOpencode(action), ai.antigem.ui.components.ChatToastType.INFO)
    }

    private fun dshNotSupported(action: String) {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.actionIsNotAvailableInDeepseek(action), ai.antigem.ui.components.ChatToastType.INFO)
    }

    private fun fxNotSupported(action: String) {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.actionIsNotAvailableInFx(action), ai.antigem.ui.components.ChatToastType.INFO)
    }

    private fun codexNotSupported(action: String) {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.actionIsNotAvailableInCodex(action), ai.antigem.ui.components.ChatToastType.INFO)
    }

    /** Returns true when the fresh chat on screen was started again with [agent] (a new chat id: the screen moves the typed text along). */
    fun setNewChatAgent(agent: AgentKind): Boolean {
        claudePrefs.setNewChatAgent(agent)
        val cur = store.currentConversation.value
        val isFreshChat = cur == null || (cur.title == "New Chat" && messages.value.isEmpty())
        if (isFreshChat && cur?.agent != agent) {
            startNewChat()
            return true
        }
        return false
    }

    // ==================== ANTIGRAVITY (AGY) — delegated to data/agent/agy ====================

    val systemConnectionState = agyBackend.systemConnectionState
    val hubStatus = agyBackend.hubStatus
    val trajectoryEngine = agyBackend.trajectoryEngine
    val speechManager = agyBackend.speechManager
    val hasReceivedInitialSync = agyBackend.hasReceivedInitialSync
    val isConversationsLoading = agyBackend.isConversationsLoading
    val pendingApprovals: StateFlow<List<PendingToolApproval>> =
        combine(routedAgyPendingApprovals, activeAgent) { pending, agent ->
            // only Antigravity's own pending calls belong to an Antigravity chat; the other harnesses
            // surface their permissions in their own panels (fx and DeepSeek through their messages)
            if (agent == AgentKind.AGY) pending else emptyList()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, routedAgyPendingApprovals.value)
    val isStreaming = byAgent(routedAgyStreaming, claudeBackend.isStreaming, routedOpenCodeStreaming, routedCodexStreaming, localBackend.isStreaming, dshBackend.isStreaming, routedFxStreaming)
    val availableModels = byAgent(routedAgyAvailableModels, claudeBackend.availableModels, routedOpenCodeAvailableModels, routedCodexAvailableModels, localBackend.availableModels, dshBackend.availableModels, routedFxAvailableModels)
    val enabledModelIds = agyBackend.enabledModelIds
    val enabledModels = byAgent(routedAgyAvailableModels, claudeBackend.availableModels, routedOpenCodeAvailableModels, routedCodexAvailableModels, localBackend.availableModels, dshBackend.availableModels, routedFxAvailableModels)
    val isRefreshingModels = byAgent(routedAgyRefreshingModels, claudeBackend.isRefreshingModels, routedOpenCodeRefreshingModels, routedCodexRefreshingModels, localBackend.isRefreshingModels, dshBackend.isRefreshingModels, routedFxRefreshingModels)
    private val agentModelId = byAgent(routedAgySelectedModelId, claudeBackend.selectedModelId, routedOpenCodeSelectedModelId, routedCodexSelectedModelId, localBackend.selectedModelId, dshBackend.selectedModelId, routedFxSelectedModelId)
    /** The active agent's chosen model; the open chat's own model when its backend lost the choice (after a restore). */
    val selectedModelId: StateFlow<String> = combine(agentModelId, store.currentConversation) { id, conv ->
        id.ifBlank { conv?.modelId.orEmpty() }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, agentModelId.value)
    val preferredModelName = agyBackend.preferredModelName
    /**
     * Claude's plan limits as the model pill's quota: the 5-hour limit, or the weekly one (the user's choice in the
     * model sheet). A model with its own weekly share (Fable) shows the tighter of its share and the all-models limit.
     */
    private val claudeQuotas: StateFlow<List<ModelQuota>> =
        combine(
            claudeBackend.selectedModelId,
            claudeBackend.rateLimits,
            claudeAccount.usage,
            ai.antigem.domain.model.ModelGroupPrefs.overrides(ai.antigem.domain.model.QuotaAgent.CLAUDE),
            ai.antigem.domain.model.ModelGroupPrefs.pillWindow(ai.antigem.domain.model.QuotaAgent.CLAUDE)
        ) { modelId, live, usage, overrides, pill ->
            // plan limits belong to Claude's own models; a custom provider's model has none
            if (ai.antigem.data.agent.claude.ClaudeChatBackend.providerOf(modelId).isNotEmpty()) return@combine emptyList()
            val groups = ai.antigem.data.agent.claude.ClaudeQuotaGroups.groups(usage, live)
            val group = ai.antigem.data.agent.claude.ClaudeQuotaGroups.groupOf(modelId, claudeBackend.modelLabel(modelId), groups, overrides)
            listOfNotNull(group?.toModelQuota(modelId, pill))
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Codex's plan limits as the model pill's quota (the account's limits apply to every model). */
    private fun codexQuotasOf(backend: ai.antigem.data.agent.codex.CodexChatBackend): StateFlow<List<ModelQuota>> =
        combine(backend.selectedModelId, backend.rateLimits) { modelId, limits ->
        val primary = limits?.primary ?: return@combine emptyList()
        fun countdown(resetsAt: Long?): String? = resetsAt?.let { s ->
            val left = s * 1000 - System.currentTimeMillis()
            when {
                left <= 0 -> "now"
                left >= 48 * 3_600_000L -> "${left / 86_400_000L}d"
                left >= 3_600_000L -> L.chat.viewModel.valueHValue2M(left / 3_600_000L, (left % 3_600_000L) / 60_000L)
                else -> "${left / 60_000L}m"
            }
        }
        val secondary = limits.secondary
        listOf(
            ModelQuota(
                modelId = modelId,
                remainingFraction = (1f - (primary.usedPercent / 100.0).toFloat()).coerceIn(0f, 1f),
                usedPercentage = "${primary.usedPercent.toInt()}%",
                resetCountdown = countdown(primary.resetsAt),
                weeklyRemainingFraction = secondary?.let { (1f - (it.usedPercent / 100.0).toFloat()).coerceIn(0f, 1f) },
                weeklyUsedPercentage = secondary?.let { "${it.usedPercent.toInt()}%" },
                weeklyResetCountdown = secondary?.let { countdown(it.resetsAt) }
            )
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val codexQuotas = codexQuotasOf(codexBackend)
    private val remoteCodexQuotas = codexQuotasOf(remoteCodexBackend)
    private val routedCodexQuotas = routedFlow(codexQuotas, remoteCodexQuotas)
    val quotas = byAgent(agyBackend.quotas, claudeQuotas, noQuotas, routedCodexQuotas, noQuotas, noQuotas, noQuotas)
    val quotaSummary = agyBackend.quotaSummary
    /** The open chat's agent is loading it (its own flag; the screen reads [isLoadingConversation], made with the messages). */
    private val agentLoading = byAgent(routedAgyLoading, claudeBackend.isLoadingConversation, routedOpenCodeLoading, routedCodexLoading, localBackend.isLoadingConversation, dshBackend.isLoadingConversation, routedFxLoading)
    fun setModelEnabled(modelId: String, isEnabled: Boolean) = agyBackend.setModelEnabled(modelId, isEnabled)
    fun enableAllModels() = agyBackend.enableAllModels()
    val bridgeStatusMessage = agyBackend.bridgeStatusMessage
    val isServerOnline = agyBackend.isServerOnline
    val isReconnecting = agyBackend.isReconnecting
    val isBridgeOnline = agyBackend.isBridgeOnline
    fun checkBridgeHealth() = agyBackend.checkBridgeHealth()
    val agyAuthInfo = agyBackend.agyAuthInfo
    val isAuthBusy = agyBackend.isAuthBusy
    val authFeedbackMessage = agyBackend.authFeedbackMessage
    val pendingLoginUrl = agyBackend.pendingLoginUrl
    fun clearPendingLoginUrl() = agyBackend.clearPendingLoginUrl()
    val agyLoginIssue = agyBackend.agyLoginIssue
    fun clearAgyLoginIssue() = agyBackend.clearAgyLoginIssue()
    fun onDrawerOpened() = agyBackend.onDrawerOpened()
    fun cancelAgyLogin() = agyBackend.cancelAgyLogin()
    fun checkAgyAuthStatus(userInitiated: Boolean = false) = agyBackend.checkAgyAuthStatus(userInitiated)
    fun loginToAgyHub(force: Boolean = false) = agyBackend.loginToAgyHub(force)
    fun logoutFromAgyHub() = agyBackend.logoutFromAgyHub()
    val activeInstances = agyBackend.activeInstances
    /** An Antigravity voice call is on (it keeps the screen on, minimized too). */
    private val voiceCallActive = ai.antigem.data.voice.AgyVoiceCall.state.map { it.active }.distinctUntilChanged()
    /**
     * Keeps the screen on: an Antigravity voice call is on, an Antigravity chat or task is working, a Claude Code chat is working (the one on screen, or
     * any other the session list shows as running), a Jarvis task runs, or Jarvis' keep-screen-on setting asks for it.
     */
    val isAnyGenerationOrTaskActive: StateFlow<Boolean> = combine(
        agyBackend.isAnyGenerationOrTaskActive,
        claudeBackend.isCurrentChatActivelyRunning,
        claudeBackend.conversations,
        combine(
            ai.antigem.data.jarvis.JarvisController.keepScreenAwake, routedOpenCodeRunning, allOpenCodeConversations,
            routedCodexRunning, allCodexConversations
        ) { j, ocTurn, ocChats, cxTurn, cxChats ->
            j || ocTurn || ocChats.any { it.isRunning } || cxTurn || cxChats.any { it.isRunning }
        },
        ai.antigem.data.jarvis.JarvisTasks.anyActive
    ) { agy, claudeTurn, claudeChats, jarvisOrOpenCode, tasks ->
        agy || claudeTurn || claudeChats.any { it.isRunning } || jarvisOrOpenCode || tasks
    }.combine(combine(dshBackend.isCurrentChatActivelyRunning, dshBackend.conversations) { turn, chats -> turn || chats.any { it.isRunning } }) { work, dsh -> work || dsh }
        .combine(voiceCallActive) { work, call -> work || call }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /**
     * Why the screen is kept on, one line per cause (same conditions as [isAnyGenerationOrTaskActive]); shown when
     * the screen-on icon in the chat bar is tapped.
     */
    val screenAwakeReasons: StateFlow<List<String>> = combine(
        combine(agyBackend.conversations, agyBackend.activeInstances, ::Pair),
        combine(claudeBackend.isCurrentChatActivelyRunning, claudeBackend.currentConversation, ::Pair),
        claudeBackend.conversations,
        ai.antigem.data.jarvis.JarvisController.keepScreenAwake,
        ai.antigem.data.jarvis.JarvisTasks.anyActive
    ) { (agyChats, instances), (claudeTurn, current), claudeChats, jarvis, tasks ->
        fun names(titles: List<String>): String {
            val shown = titles.map { "“${it.ifBlank { "Untitled chat" }.take(40)}”" }.take(2).joinToString(", ")
            return if (titles.size > 2) L.chat.viewModel.shownAndValueMore(shown, titles.size - 2) else shown
        }
        buildList {
            val agyWorking = agyChats.filter { it.isRunning }
            val agyBackground = agyChats.filter { !it.isRunning && (it.notFullyIdle || it.hasActivity) }
            if (agyWorking.isNotEmpty()) add(L.chat.viewModel.antigravityIsWorkingInNames(names(agyWorking.map { it.title })))
            if (agyBackground.isNotEmpty()) add(L.chat.viewModel.antigravityHasBackgroundWorkInNames(names(agyBackground.map { it.title })))
            val listed = (agyWorking + agyBackground).map { it.id }.toSet()
            val otherInstances = instances.count { it.conversationId !in listed }
            if (otherInstances > 0) add(if (otherInstances == 1) L.chat.viewModel.anAntigravityInstanceIsRunning else L.chat.viewModel.otherinstancesAntigravityInstancesAre(otherInstances))
            val claudeOpen = current?.takeIf { claudeTurn && it.agent == AgentKind.CLAUDE }
            if (claudeOpen != null) add(L.chat.viewModel.claudeIsReplyingInNames(names(listOf(claudeOpen.title))))
            val claudeOthers = claudeChats.filter { it.isRunning && it.id != claudeOpen?.id }
            if (claudeOthers.isNotEmpty()) add(L.chat.viewModel.claudeIsWorkingInNames(names(claudeOthers.map { it.title })))
            if (claudeTurn && claudeOpen == null && claudeOthers.isEmpty()) add(L.chat.viewModel.claudeIsReplying)
            val openCodeChats = allOpenCodeConversations.value.filter { it.isRunning }
            if (openCodeChats.isNotEmpty()) add(L.chat.viewModel.opencodeIsWorkingInNames(names(openCodeChats.map { it.title })))
            else if (routedOpenCodeRunning.value) add(L.chat.viewModel.opencodeIsReplying)
            val codexChats = allCodexConversations.value.filter { it.isRunning }
            if (codexChats.isNotEmpty()) add(L.chat.viewModel.codexIsWorkingInNames(names(codexChats.map { it.title })))
            else if (routedCodexRunning.value) add(L.chat.viewModel.codexIsReplying)
            val dshChats = dshBackend.conversations.value.filter { it.isRunning }
            if (dshChats.isNotEmpty()) add(L.chat.viewModel.deepseekHarnessIsWorkingInNames(names(dshChats.map { it.title })))
            else if (dshBackend.isCurrentChatActivelyRunning.value) add(L.chat.viewModel.deepseekHarnessIsReplying)
            if (tasks) add(L.chat.viewModel.aJarvisTaskIsRunning)
            if (jarvis) add(
                when (ai.antigem.data.jarvis.JarvisPreferences.keepScreenOn.value) {
                    "active" -> L.chat.viewModel.jarvisIsActiveJarvisSettingKeep
                    else -> L.chat.viewModel.jarvisIsOnJarvisSettingKeep
                }
            )
        }
    }.combine(voiceCallActive) { reasons, call -> if (call) listOf(L.chat.viewModel.aVoiceCallWithAntigravityIs) + reasons else reasons }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val isCurrentChatActivelyRunning = byAgent(routedAgyRunning, claudeBackend.isCurrentChatActivelyRunning, routedOpenCodeRunning, routedCodexRunning, localBackend.isStreaming, dshBackend.isCurrentChatActivelyRunning, routedFxRunning)
    /** The chat on screen as one state: streaming, or waiting on an approval or a question (see [ChatActivity]). */
    val chatActivity: StateFlow<ChatActivity> = byAgent(routedAgyActivity, claudeBackend.activity, routedOpenCodeActivity, routedCodexActivity, localBackend.activity, dshBackend.activity, routedFxActivity)
    val isCurrentChatBackgroundActive = byAgent(agyBackend.isCurrentChatBackgroundActive, alwaysFalse, alwaysFalse, alwaysFalse, alwaysFalse, alwaysFalse, alwaysFalse)
    val connectionState = agyBackend.connectionState
    fun refreshActiveInstances() = agyBackend.refreshActiveInstances()
    fun terminateInstance(conversationId: String) = agyBackend.terminateInstance(conversationId)
    fun syncAgyConversations(force: Boolean = false) = agyBackend.syncAgyConversations(force)
    fun retryConnections() {
        if (agyRemoteOnScreen) remoteAgyBackend.retryConnections() else agyBackend.retryConnections()
        if (isClaudeActive) claudeBackend.retryConnections()
        if (isOpenCodeEnabled) routedOpenCodeBackend.retryConnections()
        if (isCodexEnabled) routedCodexBackend.retryConnections()
        if (isLocalEnabled) localBackend.retryConnections()
        if (isDshEnabled) dshBackend.retryConnections()
        if (isFxEnabled) {
            // a retry never starts a backend the launch setting left off, or one the user stopped
            if (fxMayRun()) fxBackend.retryConnections()
            remoteFxBackend.retryConnections()
        }
    }
    fun onAppForegrounded() {
        if (agyRemoteOnScreen) remoteAgyBackend.onAppForegrounded() else agyBackend.onAppForegrounded()
        if (isClaudeEnabled) {
            claudeBackend.onAppForegrounded()
            // the CLI may have been installed or signed in from a terminal meanwhile
            if (claudeAccount.state.value != ai.antigem.data.agent.claude.ClaudeStatus.READY) claudeAccount.refreshStatus()
            // back after a while: the login may have expired meanwhile, which `auth status` alone does not notice
            else if (System.currentTimeMillis() - claudeAccount.usageUpdatedAt.value > 30 * 60_000L)
                claudeAccount.refreshUsage(force = true, recheckSignIn = true)
        }
        if (isOpenCodeEnabled) routedOpenCodeBackend.onAppForegrounded()
        if (isCodexEnabled) routedCodexBackend.onAppForegrounded()
        if (isLocalEnabled) localBackend.onAppForegrounded()
        if (isDshEnabled) dshBackend.onAppForegrounded()
        if (isFxEnabled) {
            // foregrounding is a background refresh: it must not start a gated or stopped backend
            if (fxMayRun()) fxBackend.onAppForegrounded()
            remoteFxBackend.onAppForegrounded()
        }
    }
    fun onProjectChanged(projectPath: String) = agyBackend.onProjectChanged(projectPath)
    fun onUserStartedTyping() {
        agyBackend.onUserStartedTyping()
        // a new dsh chat starts dsh only once something is typed (~300 MB while it runs)
        if (isDshActive) dshBackend.warmUp()
    }
    fun startNewChat() = startNewChat(
        newChatAgent.value.takeIf { it in enabledAgents.value }
            ?: if (AgentKind.AGY in enabledAgents.value) AgentKind.AGY else enabledAgents.value.firstOrNull() ?: AgentKind.AGY
    )

    /** New chat with [agent] (e.g. `/clear` in a Claude chat), without changing the new-chat default. */
    fun startNewChat(agent: AgentKind, cloudWorkspace: String? = null) {
        cloudWorkspace?.trim()?.takeIf { it.isNotBlank() }?.let { _selectedCloudWorkspace.value = it }
        flushMemoryWait()
        // leaving whatever fx had attached (its own branch below starts or selects again)
        fxBackend.detach()
        remoteFxBackend.detach()
        when (agent) {
            AgentKind.CLAUDE -> {
                agyBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                claudeBackend.startNewChat()
            }
            AgentKind.OPENCODE -> {
                agyBackend.detach()
                claudeBackend.detach()
                codexBackend.detach()
                remoteCodexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (dshPrefs.newChatBoxTarget.value && dshPrefs.isRemoteConfigured()) {
                    ensureRemoteBackendStarted(AgentKind.OPENCODE)
                    openCodeBackend.detach()
                    remoteOpenCodeBackend.startNewChat()
                    applySelectedCloudWorkspace(AgentKind.OPENCODE, useRemoteBackend = true)
                } else {
                    remoteOpenCodeBackend.detach()
                    openCodeBackend.startNewChat()
                }
            }
            AgentKind.CODEX -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                remoteOpenCodeBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (dshPrefs.newChatBoxTarget.value && dshPrefs.isRemoteConfigured()) {
                    ensureRemoteBackendStarted(AgentKind.CODEX)
                    codexBackend.detach()
                    remoteCodexBackend.startNewChat()
                    applySelectedCloudWorkspace(AgentKind.CODEX, useRemoteBackend = true)
                } else {
                    remoteCodexBackend.detach()
                    codexBackend.startNewChat()
                }
            }
            AgentKind.FX -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (dshPrefs.newChatBoxTarget.value && dshPrefs.isRemoteConfigured()) {
                    // Startup also creates this blank chat. Only an explicit Start, target switch or send overrides auto-connect.
                    if (AgentKind.FX in enabledAgents.value) remoteFxBackend.start()
                    fxBackend.detach()
                    remoteFxBackend.startNewChat()
                    // pinned at once (the Box backend's list pins the adopted id too)
                    dshPrefs.addBoxFxId(remoteFxBackend.currentConversation.value?.id.orEmpty())
                    applySelectedCloudWorkspace(AgentKind.FX, useRemoteBackend = true)
                } else {
                    remoteFxBackend.detach()
                    fxBackend.startNewChat()
                    applySelectedCloudWorkspace(AgentKind.FX, useRemoteBackend = false)
                }
            }
            AgentKind.LOCAL -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                dshBackend.detach()
                localBackend.startNewChat()
            }
            AgentKind.DSH -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.startNewChat()
                applySelectedCloudWorkspace(AgentKind.DSH, useRemoteBackend = false)
            }
            AgentKind.AGY -> {
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (dshPrefs.newChatBoxTarget.value && dshPrefs.isRemoteConfigured()) {
                    ensureRemoteBackendStarted(AgentKind.AGY)
                    agyBackend.detach()
                    remoteAgyBackend.startNewChat()
                    applySelectedCloudWorkspace(AgentKind.AGY, useRemoteBackend = true)
                } else {
                    remoteAgyBackend.detach()
                    agyBackend.startNewChat()
                }
            }
        }
    }
    /** [agent]: the chat's agent when the caller knows it (a home-screen link: the chat list may not be loaded yet). */
    fun selectConversation(id: String, agent: AgentKind = agentOf(id)) {
        ChatPerf.tap(id, agent.name)
        flushMemoryWait()
        // leaving whatever fx had attached (its own branch below selects again)
        fxBackend.detach()
        remoteFxBackend.detach()
        when (agent) {
            AgentKind.CLAUDE -> {
                agyBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                claudeBackend.selectConversation(id)
            }
            AgentKind.OPENCODE -> {
                agyBackend.detach()
                claudeBackend.detach()
                codexBackend.detach()
                remoteCodexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (id in dshPrefs.boxOpenCodeIds.value) {
                    ensureRemoteBackendStarted(AgentKind.OPENCODE)
                    openCodeBackend.detach()
                    remoteOpenCodeBackend.selectConversation(id)
                } else {
                    remoteOpenCodeBackend.detach()
                    openCodeBackend.selectConversation(id)
                }
            }
            AgentKind.CODEX -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                remoteOpenCodeBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (id in dshPrefs.boxCodexIds.value) {
                    ensureRemoteBackendStarted(AgentKind.CODEX)
                    codexBackend.detach()
                    remoteCodexBackend.selectConversation(id)
                } else {
                    remoteCodexBackend.detach()
                    codexBackend.selectConversation(id)
                }
            }
            AgentKind.FX -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                val b = fxBackendFor(id)
                if (b === remoteFxBackend) ensureRemoteBackendStarted(AgentKind.FX)
                b.selectConversation(id)
            }
            AgentKind.LOCAL -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                dshBackend.detach()
                localBackend.selectConversation(id)
            }
            AgentKind.DSH -> {
                agyBackend.detach()
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.selectConversation(id)
            }
            AgentKind.AGY -> {
                claudeBackend.detach()
                openCodeBackend.detach()
                codexBackend.detach()
                localBackend.detach()
                dshBackend.detach()
                if (remoteAgyBackend.isBoxChat(id)) {
                    ensureRemoteBackendStarted(AgentKind.AGY)
                    agyBackend.detach()
                    remoteAgyBackend.selectConversation(id)
                } else {
                    remoteAgyBackend.detach()
                    agyBackend.selectConversation(id)
                }
            }
        }
        // an empty chat chat_new started: its saved model/effort/mode/workspace is re-applied once it is selected
        if (ai.antigem.data.chat.PendingChatDrafts.has(id)) {
            viewModelScope.launch {
                val selected = withTimeoutOrNull(3_000) { store.currentConversation.first { it?.id == id } }
                // a delayed selection must not overwrite another chat's settings
                if (selected != null && store.currentConversation.value?.id == id) restoreDraftConfig(id, agent)
            }
        }
    }
    private var outsideOpenJob: Job? = null

    /**
     * A home-screen shortcut or widget asked for this chat. It opens once its agent's chats have loaded: right after a
     * cold start they are still on their way, and opening earlier would race Antigravity's start-up chat. The link's
     * agent is used, so a Claude chat never goes to Antigravity just because its list was not there yet.
     */
    fun openChatFromOutside(id: String, agent: AgentKind) {
        if (agent !in enabledAgents.value) {
            ai.antigem.ui.components.AppToastHelper.showToast(
                L.chat.viewModel.agentlabelIsTurnedOffTurnIt(ai.antigem.data.homescreen.HomeIcons.agentLabel(agent)),
                ai.antigem.ui.components.ChatToastType.INFO
            )
            return
        }
        outsideOpenJob?.cancel()
        outsideOpenJob = viewModelScope.launch {
            if (currentConversation.value?.id == id) return@launch
            // a pinned AGY chat on the Box: start its backend so its row (and transcript) can load
            if (agent == AgentKind.AGY && remoteAgyBackend.isBoxChat(id)) ensureRemoteBackendStarted(AgentKind.AGY)
            val list = when (agent) {
                AgentKind.AGY -> allAgyConversations
                AgentKind.CLAUDE -> claudeBackend.conversations
                AgentKind.OPENCODE -> allOpenCodeConversations
                AgentKind.CODEX -> allCodexConversations
                AgentKind.DSH -> dshBackend.conversations
                AgentKind.FX -> allFxConversations
                AgentKind.LOCAL -> localBackend.conversations
            }
            withTimeoutOrNull(if (agent == AgentKind.AGY) 20_000L else 8_000L) { list.first { it.isNotEmpty() } }
            if (currentConversation.value?.id != id) selectConversation(id, agent)
        }
    }

    /** A home-screen "New chat": with [agent] (null or turned off: the new-chat default), after the start-up chat. */
    fun startNewChatFromOutside(agent: AgentKind?) {
        outsideOpenJob?.cancel()
        outsideOpenJob = viewModelScope.launch {
            // right after a cold start Antigravity opens its start-up chat first; a new chat made before could be replaced
            withTimeoutOrNull(4_000L) { currentConversation.first { it != null } }
            val usable = agent?.takeIf { it in enabledAgents.value }
            if (agent != null && usable == null) {
                ai.antigem.ui.components.AppToastHelper.showToast(
                    L.chat.viewModel.agentlabelIsTurnedOffStartingA(ai.antigem.data.homescreen.HomeIcons.agentLabel(agent)),
                    ai.antigem.ui.components.ChatToastType.INFO
                )
            }
            if (usable == null) startNewChat() else startNewChat(usable)
        }
    }

    /**
     * Voice call tile / shortcut: opens the AGY chat that last had a voice call (a new AGY chat when none did) and waits
     * until it is the chat on screen. Returns its id (null if it did not open in time).
     */
    suspend fun openLastCallChat(): String? {
        val target = findLastCallChat()
        withContext(Dispatchers.Main) {
            when {
                target == null -> startNewChat(AgentKind.AGY)
                currentConversation.value?.id != target.id -> selectConversation(target.id)
            }
        }
        return withTimeoutOrNull(15_000) {
            agyBackend.currentConversation.first { c -> c != null && c.agent == AgentKind.AGY && (target == null || c.id == target.id) }
        }?.id
    }

    /** A call started by the Voice call tile or shortcut: [openLastCallChat], then what the call button does for the chat on screen. */
    suspend fun prepareVoiceCallInLastCallChat(): Pair<String, Int> {
        openLastCallChat()
        agyBackend.currentConversation.value?.title?.takeIf { it.isNotBlank() && it != "New Chat" }
            ?.let { ai.antigem.data.voice.AgyVoiceCall.retitle(it) }
        return agyBackend.prepareVoiceCall()
    }

    /**
     * The newest AGY chat (not a cloud chat) that had a voice call: the ones the app remembers first; calls from before
     * it remembered them are found by asking the hub about the newest chats (it keeps each chat's calls).
     */
    private suspend fun findLastCallChat(): Conversation? {
        val hub = AuthPreferences.currentHubUrl.trimEnd('/')
        // right after the app starts, the chat list may still be on its way
        val all = agyBackend.conversations.value.ifEmpty {
            withTimeoutOrNull(8_000) { agyBackend.conversations.first { it.isNotEmpty() } } ?: emptyList()
        }
        val local = all.filter { it.agent == AgentKind.AGY && !it.isCloud }
        ai.antigem.data.voice.AgyVoicePreferences.callChats(hub)
            .firstNotNullOfOrNull { id -> local.firstOrNull { it.id == id } }
            ?.let { return it }
        val recent = local.sortedByDescending { it.updatedAt }.take(20)
        val lastCallAt = coroutineScope {
            recent.map { c ->
                async { c to ai.antigem.data.voice.AgyVoiceChats.fetch(c.id)?.maxOfOrNull { it.startedAtMs ?: 0L } }
            }.awaitAll()
        }
        val found = lastCallAt.mapNotNull { (c, at) -> at?.let { c to it } }.maxByOrNull { it.second }?.first ?: return null
        ai.antigem.data.voice.AgyVoicePreferences.rememberCallChat(hub, found.id)
        return found
    }

    fun startPersistentStream(conversationId: String) {
        if (remoteAgyBackend.isBoxChat(conversationId)) remoteAgyBackend.selectConversation(conversationId)
        else agyBackend.startPersistentStream(conversationId)
    }
    fun deleteConversation(id: String) {
        when (agentOf(id)) {
            AgentKind.CLAUDE -> claudeBackend.deleteConversation(id)
            // the Box pin is dropped by the remote backend only after the remote delete succeeds
            AgentKind.OPENCODE -> openCodeBackendFor(id).deleteConversation(id)
            AgentKind.CODEX -> codexBackendFor(id).deleteConversation(id)
            AgentKind.LOCAL -> localBackend.deleteConversation(id)
            AgentKind.DSH -> dshBackend.deleteConversation(id)
            AgentKind.FX -> fxBackendFor(id).deleteConversation(id)
            AgentKind.AGY -> if (remoteAgyBackend.isBoxChat(id)) remoteAgyBackend.deleteConversation(id) else agyBackend.deleteConversation(id)
        }
        // the registry is the one place that says a chat is gone: its Deleted event runs the per-store cleanup
        chatRegistry.remove(id)
    }

    /** A chat id moved (a backend adopted its real session id): the stores keyed by id follow it. */
    private fun onChatRemapped(event: ai.antigem.data.agent.ChatRegistryEvent.Remapped) {
        val handle = event.handle ?: return
        if (handle.host != ai.antigem.data.agent.ChatHost.BOX) return
        when (handle.agent) {
            AgentKind.OPENCODE -> {
                dshPrefs.addBoxOpenCodeId(event.newId)
                dshPrefs.removeBoxOpenCodeId(event.oldId)
            }
            AgentKind.CODEX -> {
                dshPrefs.addBoxCodexId(event.newId)
                dshPrefs.removeBoxCodexId(event.oldId)
            }
            AgentKind.FX -> {
                dshPrefs.addBoxFxId(event.newId)
                dshPrefs.removeBoxFxId(event.oldId)
            }
            else -> Unit
        }
    }

    /** A chat is gone (the registry's Deleted event): every store that keeps something for it drops it. */
    private fun onChatDeleted(id: String) {
        // files the app copied for this chat go with it (never the user's own files picked in Files)
        val copies = ai.antigem.data.files.AttachedFiles.takeCopiesOf(getApplication(), id)
        if (copies.isNotEmpty()) viewModelScope.launch(Dispatchers.IO) { ai.antigem.data.files.FileExplorerApi.delete(copies) }
        // Jarvis forgets it too: a deleted Jarvis chat is replaced by a new one on the next message
        ai.antigem.data.jarvis.JarvisController.onChatDeleted(id)
        // Agent memory: its history file goes too (memories it saved stay)
        ai.antigem.data.memory.MemorySync.onChatDeleted(id)
        // its home-screen shortcut is greyed out, and it leaves the app icon's menu
        ai.antigem.data.homescreen.HomeShortcuts.onChatDeleted(getApplication(), id)
        // its kept newest part (shown while a chat opened before loads) goes too, in memory and on disk
        ChatTails.forget(id)
        // the sidebar's summon tree forgets it too (its summoned children become roots)
        ai.antigem.data.preferences.SummonedChatLinks.init(getApplication())
        ai.antigem.data.preferences.SummonedChatLinks.forget(id)
        // a read-only mark goes with the chat it was put on
        ai.antigem.data.chat.ChatReadOnly.forget(id)
        // an empty chat chat_new started goes too, so it never comes back in the sidebar
        ai.antigem.data.chat.PendingChatDrafts.remove(id)
    }
    fun forkConversation(id: String) {
        flushMemoryWait()
        if (agentOf(id) == AgentKind.DSH) {
            // (dsh can't copy a chat: the backend says so, nothing is left)
            dshBackend.forkConversation(id)
        } else if (agentOf(id) == AgentKind.FX) {
            agyBackend.detach()
            claudeBackend.detach()
            openCodeBackend.detach()
            codexBackend.detach()
            dshBackend.detach()
            fxBackendFor(id).forkConversation(id)
        } else if (agentOf(id) == AgentKind.LOCAL) {
            agyBackend.detach()
            claudeBackend.detach()
            openCodeBackend.detach()
            codexBackend.detach()
            dshBackend.detach()
            localBackend.forkConversation(id)
        } else if (agentOf(id) == AgentKind.CODEX) {
            agyBackend.detach()
            claudeBackend.detach()
            openCodeBackend.detach()
            remoteOpenCodeBackend.detach()
            dshBackend.detach()
            codexBackendFor(id).forkConversation(id)
        } else if (agentOf(id) == AgentKind.OPENCODE) {
            agyBackend.detach()
            claudeBackend.detach()
            dshBackend.detach()
            openCodeBackendFor(id).forkConversation(id)
        } else if (agentOf(id) == AgentKind.CLAUDE) {
            agyBackend.detach()
            dshBackend.detach()
            claudeBackend.forkConversation(id)
        } else if (agentOf(id) == AgentKind.AGY && remoteAgyBackend.isBoxChat(id)) {
            agyBackend.detach()
            dshBackend.detach()
            remoteAgyBackend.forkConversation(id)
        } else {
            dshBackend.detach()
            agyBackend.forkConversation(id)
        }
    }
    fun selectModel(modelId: String) = when {
        isClaudeActive -> claudeBackend.selectModel(modelId)
        isOpenCodeActive -> routedOpenCodeBackend.selectModel(modelId)
        isCodexActive -> routedCodexBackend.selectModel(modelId)
        isLocalActive -> localBackend.selectModel(modelId)
        isDshActive -> dshBackend.selectModel(modelId)
        isFxActive -> fxBackendForScreen.selectModel(modelId)
        agyRemoteOnScreen -> remoteAgyBackend.selectModel(modelId)
        else -> agyBackend.selectModel(modelId)
    }
    /**
     * `/plu:` plugin skills and custom slash commands are expanded here, for every agent. Attached files go along as a
     * hidden list of their paths at the end (the agent opens them in place). Sends once copies still running are done.
     */
    fun sendMessage(content: String) {
        val pending = uploadJobs.values.toList()
        if (pending.isEmpty() && !_isUploadingAttachment.value) {
            sendNow(content)
            return
        }
        viewModelScope.launch {
            for (job in pending) job.join()
            _isUploadingAttachment.first { !it }
            sendNow(content)
        }
    }

    private fun sendNow(content: String) {
        // Local: only what the user typed reaches the model (no app context, memory, commands or files)
        if (isLocalActive) {
            localBackend.sendMessage(content)
            return
        }
        val refs = ai.antigem.data.files.AttachedFiles.refsOf(_attachments.value)
        // an Antigravity cloud chat runs in Google's cloud, where these paths mean nothing: its files go with the
        // message itself (AgyChatBackend.sendMessage), so its text gets no file list
        val listed = if (currentConversation.value?.isCloud == true) emptyList() else refs
        val jarvis = ai.antigem.data.jarvis.JarvisController
        val chatId = currentConversation.value?.id
        // (EGM's commands tell a Jarvis chat to run the reviewers as task chats)
        val typed = PromptExpansion.expand(content, jarvis = jarvis.isAttached && jarvis.isJarvisTarget(chatId))
        val expanded = if (listed.isEmpty()) typed
            else listOf(typed, ai.antigem.data.files.AttachedFiles.block(listed)).filter { it.isNotBlank() }.joinToString("\n\n")
        // a Jarvis chat on screen: its message carries Jarvis' hidden note (or goes to the voice Jarvis chat as a typed turn)
        val jarvisIntercepted = (if (jarvis.isAttached) jarvis.interceptScreenMessage(chatId, expanded) else expanded) ?: return
        // a Teams member's chat: its turn notes go in front (no global context or Agent Memory: members have their own),
        // or the Team core sends it itself (a new DM's first message, a fresh start) and opens the chat
        val intercepted = (if (jarvisIntercepted === expanded) ai.antigem.data.teams.TeamCore.interceptScreenMessage(chatId, expanded) else jarvisIntercepted)
            ?: run { _attachments.value = emptyList(); return }
        rememberCopies(chatId, refs)
        // a normal chat (a Jarvis chat carries its own guide instead): the app's global context goes in front
        val normal = intercepted === expanded
        // ...unless the message starts with the agent's own command: then it goes after the command, or waits
        val placement = if (normal) hiddenPlacement(typed) else HiddenPlacement.FRONT
        val send: (String?) -> Unit = { memory ->
            val prompt = when {
                !normal -> intercepted
                placement == HiddenPlacement.HOLD -> expanded
                else -> withGlobalContext(chatId, expanded, after = placement == HiddenPlacement.AFTER)
            }
            val outgoing = when {
                memory == null -> prompt
                placement == HiddenPlacement.AFTER -> prompt + "\n\n" + PromptExpansion.hidden(memory)
                else -> PromptExpansion.hidden(memory) + prompt
            }
            // the chat's own id rides along, hidden: chat_new takes it as the parent of a chat it starts
            dispatch(if (normal && placement != HiddenPlacement.HOLD) {
                PromptExpansion.chatIdentity(chatId)?.let { outgoing + "\n\n" + it } ?: outgoing
            } else outgoing)
        }
        // Settings → Agents → Agent memory: a chat's first message also carries the memory text from the bridge (it
        // waits for it briefly); messages typed meanwhile go after it, in order
        memoryWait?.let { w -> w.queue += send; return }
        val conv = currentConversation.value
        val hasEarlier = messages.value.any { m -> m.role == MessageRole.USER }
        // (not an Antigravity cloud chat: it runs in Google's cloud and cannot read the memory files)
        if (!normal || conv == null || conv.cloudProjectId != null || !ai.antigem.data.memory.AgentMemory.wants(conv.agent, chatId, hasEarlier)) {
            send(null)
            return
        }
        // a command that goes alone: the memory text waits for the next message too
        if (placement == HiddenPlacement.HOLD) {
            resendMemoryLater(chatId)
            send(null)
            return
        }
        val wait = MemoryWait(chatId).also { it.queue += send }
        memoryWait = wait
        wait.job = viewModelScope.launch {
            val memory = kotlinx.coroutines.withTimeoutOrNull(ai.antigem.data.memory.AgentMemory.waitMs() + 500) {
                ai.antigem.data.memory.AgentMemory.contextFor(conv.agent, conv.workspaceUri, content)
            }
            finishMemoryWait(wait, memory)
        }
    }

    private fun dispatch(prompt: String) = when {
        isClaudeActive -> claudeBackend.sendMessage(prompt)
        isOpenCodeActive -> routedOpenCodeBackend.sendMessage(prompt)
        isCodexActive -> routedCodexBackend.sendMessage(prompt)
        isLocalActive -> localBackend.sendMessage(prompt)
        isDshActive -> dshBackend.sendMessage(prompt)
        isFxActive -> {
            // a send is explicit use: retry a stale offline state and dial the chat's own machine
            fxBackendForScreen.start(explicit = true)
            fxBackendForScreen.sendMessage(prompt)
        }
        agyRemoteOnScreen -> remoteAgyBackend.sendMessage(prompt)
        else -> agyBackend.sendMessage(prompt)
    }

    /** A chat's first message waiting (briefly) for its Agent memory text, and the messages typed meanwhile. */
    private class MemoryWait(val chatId: String?) {
        val queue = mutableListOf<(String?) -> Unit>()
        var job: kotlinx.coroutines.Job? = null
    }
    private var memoryWait: MemoryWait? = null

    /** Sends what waited: the first message with [memory] (null: without it), then the others in order. */
    private fun finishMemoryWait(wait: MemoryWait, memory: String?) {
        if (memoryWait !== wait) return
        memoryWait = null
        wait.queue.forEachIndexed { i, send -> send(if (i == 0) memory else null) }
        if (memory != null) ai.antigem.data.memory.AgentMemory.markSent(wait.chatId ?: currentConversation.value?.id)
    }

    /** Leaving the chat (another one, a new one, a fork): a message still waiting for its memory text goes now, without it. */
    private fun flushMemoryWait() {
        val wait = memoryWait ?: return
        wait.job?.cancel()
        finishMemoryWait(wait, null)
    }

    /** The copies a sent message uses are kept under its chat (a new chat once it has its id), so deleting the chat deletes them. */
    private fun rememberCopies(chatId: String?, refs: List<ai.antigem.data.files.AttachedFiles.Ref>) {
        // sent: these copies now belong to the chat, not to chips that could still be removed
        uploadFolders.keys.removeAll(_attachments.value.map { it.id }.toSet())
        if (refs.none { ai.antigem.data.files.AttachedFiles.isUploadCopy(it.path) }) return
        val app = getApplication<Application>()
        if (!chatId.isNullOrBlank()) {
            ai.antigem.data.files.AttachedFiles.rememberCopies(app, chatId, refs)
            return
        }
        viewModelScope.launch {
            withTimeoutOrNull(120_000) { currentConversation.first { !it?.id.isNullOrBlank() } }
                ?.id?.let { ai.antigem.data.files.AttachedFiles.rememberCopies(app, it, refs) }
        }
    }
    /**
     * Where the app's hidden context (Global context, Agent memory) goes on a message. A message that starts with the
     * agent's own slash command must reach it with the command first: Antigravity runs a command only from the
     * message's first item, Claude Code only from text that starts with "/" (and reads all text after it as the
     * command's argument), and Codex and OpenCode run theirs without the text. So the context goes after the command
     * (an Antigravity command with text after it, which the agent then answers) or waits for the next message ([HOLD]:
     * not marked sent, so it goes along then).
     */
    private enum class HiddenPlacement { FRONT, AFTER, HOLD }
    private val LEADING_COMMAND = Regex("^/([A-Za-z0-9][A-Za-z0-9_.:-]*)(?=\\s|$)")

    private fun hiddenPlacement(typed: String): HiddenPlacement {
        val text = typed.trimStart()
        if (!text.startsWith("/")) return HiddenPlacement.FRONT
        val name = LEADING_COMMAND.find(text)?.groupValues?.get(1) ?: return HiddenPlacement.FRONT
        fun hold(list: List<ai.antigem.data.remote.SlashCommandItem>, commandsOnly: Boolean) =
            if (list.any { it.name.equals(name, ignoreCase = true) && (!commandsOnly || it.type == "command") }) HiddenPlacement.HOLD else HiddenPlacement.FRONT
        return when {
            isClaudeActive -> hold(claudeBackend.slashCommands.value, commandsOnly = false)
            // (their skills are attached by the app and the text goes along: the context can stay in front)
            isCodexActive -> hold(routedCodexBackend.slashCommands.value, commandsOnly = true)
            isOpenCodeActive -> hold(routedOpenCodeBackend.slashCommands.value, commandsOnly = true)
            // dsh runs a command or a skill ("/name …") only as the message's whole text
            isDshActive -> hold(dshBackend.slashCommands.value, commandsOnly = false)
            // fx's ACP commands and skills read the command first too
            isFxActive -> hold(fxBackendForScreen.slashCommands.value, commandsOnly = false)
            else -> {
                val (commands, rest) = ai.antigem.data.remote.SlashCommandsCache.leadingCommands(text) ?: return HiddenPlacement.FRONT
                when {
                    // the summary replaces the history, and the context is sent again after it anyway
                    commands.any { it.name.equals(ai.antigem.data.remote.SlashCommandsCache.COMPACT, ignoreCase = true) } -> HiddenPlacement.HOLD
                    // any text after a bare command would be a message for the agent to answer
                    rest.isBlank() -> HiddenPlacement.HOLD
                    else -> HiddenPlacement.AFTER
                }
            }
        }
    }

    /** A held-back message: the Agent memory text goes with the chat's next message (a new chat once it has its id). */
    private fun resendMemoryLater(chatId: String?) {
        if (!chatId.isNullOrBlank()) {
            ai.antigem.data.memory.AgentMemory.forget(chatId)
            return
        }
        viewModelScope.launch {
            withTimeoutOrNull(120_000) { currentConversation.first { !it?.id.isNullOrBlank() } }
                ?.id?.let { ai.antigem.data.memory.AgentMemory.forget(it) }
        }
    }

    /**
     * Settings → Agents → Global context, hidden in front of the message ([after]: behind it); a new chat is
     * remembered once it has its id.
     */
    private fun withGlobalContext(chatId: String?, text: String, after: Boolean = false): String {
        val hasEarlier = messages.value.any { m -> m.role == MessageRole.USER }
        val (prompt, fingerprint) = ai.antigem.data.context.GlobalContext.wrap(chatId, hasEarlier, text, after)
        if (fingerprint != null && chatId.isNullOrBlank()) {
            viewModelScope.launch {
                kotlinx.coroutines.withTimeoutOrNull(120_000) { currentConversation.first { !it?.id.isNullOrBlank() } }
                    ?.id?.let { ai.antigem.data.context.GlobalContext.markSent(it, fingerprint) }
            }
        }
        return prompt
    }

    /**
     * Undoing a chat's first prompt makes the chat start over: its next message is a first message again, with the
     * global context and the Agent memory text. Returns what to run once the undo worked (null: not the first prompt).
     */
    private fun restartIfFirst(targetId: String): (() -> Unit)? {
        val firstUser = messages.value.firstOrNull { it.role == MessageRole.USER } ?: return null
        if (firstUser.id != targetId) return null
        val chatId = currentConversation.value?.id?.takeIf { it.isNotBlank() } ?: return null
        return {
            ai.antigem.data.context.GlobalContext.restart(chatId)
            ai.antigem.data.memory.AgentMemory.forget(chatId)
        }
    }

    val isTranscribingAudio = agyBackend.isTranscribingAudio

    /**
     * Retry of a message. A retry sends its prompt again, so the prompt's attachments must ride along instead of being
     * dropped: Antigravity's retry re-sends the prompt itself (its backend puts the attachments back on it), the other
     * harnesses go through the edit path, which rewinds the chat and restores the text and attachments first. DeepSeek
     * Harness cannot take a sent message back, so it keeps its plain regenerate.
     */
    fun retryMessage(messageId: String) {
        val all = messages.value
        val target = all.firstOrNull { it.id == messageId }
        val prompt = when {
            target == null -> null
            target.role == MessageRole.USER -> target
            else -> all.takeWhile { it.id != messageId }.lastOrNull { it.role == MessageRole.USER }
        }
        val agent = currentConversation.value?.agent
        // the prompt to send again: a user message retried itself, or the one a reply is regenerated from
        val resend = when {
            target?.role == MessageRole.USER -> target
            prompt != null && prompt.attachments.isNotEmpty() -> prompt
            else -> null
        }
        if (resend != null && agent != AgentKind.AGY && agent != AgentKind.DSH && agent != AgentKind.FX) {
            resendUserMessage(resend)
            return
        }
        when {
            isClaudeActive -> claudeBackend.regenerate(messageId)
            isOpenCodeActive -> routedOpenCodeBackend.regenerate(messageId)
            isCodexActive -> routedCodexBackend.regenerate(messageId)
            isLocalActive -> localBackend.regenerate(messageId)
            isDshActive -> dshBackend.regenerate(messageId)
            isFxActive -> fxBackendForScreen.regenerate(messageId)
            agyRemoteOnScreen -> remoteAgyBackend.retryMessage(messageId)
            else -> agyBackend.retryMessage(messageId)
        }
    }

    /** Retries a prompt by rewinding to it (its text and attachments go back into the chat box) and sending it again. */
    private fun resendUserMessage(prompt: ChatMessage) {
        revertAndEditLastUserMessage(prompt) { text -> sendMessage(text) }
    }

    fun prepareEditMessage(messageId: String): String? {
        if (isLocalActive) return null
        if (isDshActive) {
            dshNotSupported(L.chat.viewModel.editingASentMessage)
            return null
        }
        if (isFxActive) {
            fxNotSupported(L.chat.viewModel.editingASentMessage)
            return null
        }
        if (isCodexActive) {
            codexNotSupported(L.chat.viewModel.editingASentMessage)
            return null
        }
        if (isOpenCodeActive) {
            openCodeNotSupported(L.chat.viewModel.editingASentMessage)
            return null
        }
        if (isClaudeActive) {
            claudeNotSupported(L.chat.viewModel.editingASentMessage)
            return null
        }
        if (agyRemoteOnScreen) {
            remoteAgyBackend.editNotSupported()
            return null
        }
        restoreAttachmentsForEdit(messages.value.firstOrNull { it.id == messageId })
        return agyBackend.prepareEditMessage(messageId)?.let { restoreAttachedFiles(it); editableText(it) }
    }
    fun revertAndEditLastUserMessage(targetMsg: ChatMessage, onRestored: (String) -> Unit) {
        val origin = currentConversation.value?.id
        // AGY can replace the chat when the first prompt is edited: that new chat belongs to this edit too.
        var replacement: String? = null
        val restart = restartIfFirst(targetMsg.id)
        var restoredText: String? = null
        val restored: (String) -> Unit = {
            val active = currentConversation.value?.id
            // a slow edit must not land in whatever chat the user opened meanwhile
            if (origin == null || active == origin || active == replacement) {
                // only once the backend has taken the edit back: a rejected edit leaves the box as it was
                restoreAttachmentsForEdit(targetMsg)
                restart?.invoke()
                restoreAttachedFiles(it)
                val text = editableText(it)
                restoredText = text
                onRestored(text)
            }
        }
        if (isLocalActive) localBackend.editMessage(targetMsg.id, restored)
        else if (isDshActive) dshNotSupported(L.chat.viewModel.editingASentMessage)
        else if (isFxActive) fxNotSupported(L.chat.viewModel.editingASentMessage)
        else if (isCodexActive) routedCodexBackend.editMessage(targetMsg.id, restored)
        else if (isOpenCodeActive) routedOpenCodeBackend.editMessage(targetMsg.id, restoreFiles = false, restored)
        else if (isClaudeActive) claudeBackend.editMessage(targetMsg.id, restoreCode = false, restored)
        else if (agyRemoteOnScreen) remoteAgyBackend.editNotSupported()
        else {
            val before = currentConversation.value?.id
            agyBackend.revertAndEditLastUserMessage(targetMsg, restored)
            // Taking back the first prompt makes Antigravity start a new chat (the old one has nothing left). The input
            // box keeps one draft per chat and loads the new chat's (empty) one when the chat changes, so the text put
            // back above vanished: it becomes the new chat's draft, and the box shows it there.
            val after = currentConversation.value?.id
            val text = restoredText
            if (after != null && after != before) {
                replacement = after
                // the restored chips move with the text: the box loads the replacement chat's parked ones
                parkedAttachments[after] = _attachments.value
                if (!text.isNullOrEmpty()) {
                    setDraft(after, androidx.compose.ui.text.input.TextFieldValue(text, androidx.compose.ui.text.TextRange(text.length)))
                }
            }
        }
    }

    /** Claude: edit a sent prompt in a copy of the chat that ends before it; optionally restore the files changed since. */
    fun editClaudeMessage(targetMsg: ChatMessage, restoreCode: Boolean, onRestored: (String) -> Unit) {
        val origin = currentConversation.value?.id
        val restart = restartIfFirst(targetMsg.id)
        val restored: (String) -> Unit = {
            // a slow edit must not land in whatever chat the user opened meanwhile
            if (origin == null || currentConversation.value?.id == origin) {
                // only once the backend has taken the edit back: a rejected edit leaves the box as it was
                restoreAttachmentsForEdit(targetMsg)
                restart?.invoke()
                restoreAttachedFiles(it)
                onRestored(editableText(it))
            }
        }
        if (isLocalActive) localBackend.editMessage(targetMsg.id, restored)
        else if (isDshActive) dshNotSupported(L.chat.viewModel.editingASentMessage)
        else if (isFxActive) fxNotSupported(L.chat.viewModel.editingASentMessage)
        else if (isCodexActive) routedCodexBackend.editMessage(targetMsg.id, restored)
        else if (isOpenCodeActive) routedOpenCodeBackend.editMessage(targetMsg.id, restoreCode, restored)
        else claudeBackend.editMessage(targetMsg.id, restoreCode, restored)
    }

    /** Sidebar export / share of a Claude chat that is not open. */
    suspend fun loadClaudeMessages(conversationId: String): List<ChatMessage> = claudeBackend.loadMessages(conversationId)

    /** Sidebar export / share of an OpenCode chat that is not open. */
    suspend fun loadOpenCodeMessages(conversationId: String): List<ChatMessage> = openCodeBackendFor(conversationId).loadMessages(conversationId)

    /** Sidebar export / share of a Codex chat that is not open. */
    suspend fun loadCodexMessages(conversationId: String): List<ChatMessage> = codexBackendFor(conversationId).loadMessages(conversationId)

    /** Sidebar export / share of a DeepSeek Harness chat that is not open. */
    suspend fun loadDshMessages(conversationId: String): List<ChatMessage> = dshBackend.loadMessages(conversationId)

    /** Sidebar export / share of an fx chat that is not open. */
    suspend fun loadFxMessages(conversationId: String): List<ChatMessage> = fxBackendFor(conversationId).loadMessages(conversationId)

    /** Sidebar export / share of a Local chat that is not open. */
    suspend fun loadLocalMessages(conversationId: String): List<ChatMessage> = localBackend.loadMessages(conversationId)

    fun renameConversation(id: String, title: String) {
        when (agentOf(id)) {
            AgentKind.CLAUDE -> claudeBackend.renameConversation(id, title)
            AgentKind.OPENCODE -> openCodeBackendFor(id).renameConversation(id, title)
            AgentKind.CODEX -> codexBackendFor(id).renameConversation(id, title)
            AgentKind.LOCAL -> localBackend.renameConversation(id, title)
            AgentKind.DSH -> dshBackend.renameConversation(id, title)
            AgentKind.FX -> fxBackendFor(id).renameConversation(id, title)
            AgentKind.AGY -> if (remoteAgyBackend.isBoxChat(id)) remoteAgyBackend.renameConversation(id, title) else agyBackend.renameConversation(id, title)
        }
    }

    /** Archives / unarchives a chat, each agent the way it stores it (AGY annotations, OpenCode session, Claude bridge list). */
    fun setConversationArchived(id: String, archived: Boolean) {
        when (agentOf(id)) {
            AgentKind.CLAUDE -> claudeBackend.setArchived(id, archived)
            AgentKind.OPENCODE -> openCodeBackendFor(id).setArchived(id, archived)
            AgentKind.CODEX -> codexBackendFor(id).setArchived(id, archived)
            AgentKind.LOCAL -> localBackend.setArchived(id, archived)
            AgentKind.DSH -> dshBackend.setArchived(id, archived)
            AgentKind.FX -> fxBackendFor(id).setArchived(id, archived)
            AgentKind.AGY -> if (remoteAgyBackend.isBoxChat(id)) remoteAgyBackend.setArchived(id, archived) else agyBackend.setArchived(id, archived)
        }
    }

    /** Sidebar archive view (archived chats only). Kept in memory only: the app always starts on the normal list. */
    private val _showArchivedChats = MutableStateFlow(false)
    val showArchivedChats: StateFlow<Boolean> = _showArchivedChats.asStateFlow()
    fun setShowArchivedChats(on: Boolean) { _showArchivedChats.value = on }
    fun stopStreaming() = when {
        isClaudeActive -> claudeBackend.stopStreaming()
        isOpenCodeActive -> routedOpenCodeBackend.stopStreaming()
        isCodexActive -> routedCodexBackend.stopStreaming()
        isLocalActive -> localBackend.stopStreaming()
        isDshActive -> dshBackend.stopStreaming()
        isFxActive -> fxBackendForScreen.stopStreaming()
        agyRemoteOnScreen -> remoteAgyBackend.stopStreaming()
        else -> agyBackend.stopStreaming()
    }

    /** Messages sent while the agent was working, waiting to be delivered (queued-messages card). */
    val queuedMessages = byAgent(routedAgyQueued, claudeBackend.queuedMessages, noQueued, routedCodexQueued, noQueued, dshBackend.queuedMessages, routedFxQueued)
    fun sendQueuedNow(id: String) { if (isDshActive) dshBackend.sendQueuedNow(id) else if (isFxActive) fxBackendForScreen.sendQueuedNow(id) else if (isCodexActive) routedCodexBackend.sendQueuedNow(id) else if (isClaudeActive) claudeBackend.sendQueuedNow(id) else if (!isOpenCodeActive && !isLocalActive) agyBackend.sendQueuedNow(id) }
    fun deleteQueued(id: String) { if (isDshActive) dshBackend.deleteQueued(id) else if (isFxActive) fxBackendForScreen.deleteQueued(id) else if (isCodexActive) routedCodexBackend.deleteQueued(id) else if (!isClaudeActive && !isOpenCodeActive && !isLocalActive) agyBackend.deleteQueued(id) }
    fun applyQuotaSummary(summary: ai.antigem.domain.model.QuotaSummaryResponse) = agyBackend.applyQuotaSummary(summary)
    fun refreshQuotas(force: Boolean = true, showToastFeedback: Boolean = false) {
        if (isLocalActive) {
            localBackend.refreshModels()
        } else if (isDshActive) {
            dshBackend.refreshModels()
        } else if (isFxActive) {
            fxBackendForScreen.refreshModels()
        } else if (isCodexActive) {
            routedCodexBackend.refreshModels()
            viewModelScope.launch { routedCodexBackend.refreshRateLimits() }
        } else if (isOpenCodeActive) {
            routedOpenCodeBackend.refreshModels()
        } else if (isClaudeActive) {
            claudeBackend.refreshInfo(force)
            agyBackend.refreshQuotas(force, showToastFeedback = false)
        } else if (agyRemoteOnScreen) {
            // the Box AGY has its own model catalog, never the phone hub's quotas
            viewModelScope.launch { remoteAgyBackend.refreshModels() }
        } else {
            agyBackend.refreshQuotas(force, showToastFeedback)
        }
    }
    fun approveAndExecuteTerminalTool(toolCall: ai.antigem.domain.model.ToolCall, messageId: String, scope: String? = null) = if (isDshActive) dshBackend.approveTool(toolCall) else if (isFxActive) fxBackendForScreen.approveTool(toolCall, expectedSessionId = null) else if (isCodexActive) routedCodexBackend.approveTool(toolCall) else if (isOpenCodeActive) routedOpenCodeBackend.approveTool(toolCall) else if (isClaudeActive) claudeBackend.approveTool(toolCall) else if (agyRemoteOnScreen) remoteAgyBackend.approve(toolCall, scope) else agyBackend.approveAndExecuteTerminalTool(toolCall, messageId, scope)
    fun rejectTerminalTool(toolCall: ai.antigem.domain.model.ToolCall, messageId: String, reason: String? = null) = if (isDshActive) dshBackend.rejectTool(toolCall, reason) else if (isFxActive) fxBackendForScreen.rejectTool(toolCall, reason = reason, expectedSessionId = null) else if (isCodexActive) routedCodexBackend.rejectTool(toolCall, reason) else if (isOpenCodeActive) routedOpenCodeBackend.rejectTool(toolCall, reason) else if (isClaudeActive) claudeBackend.rejectTool(toolCall, reason) else if (agyRemoteOnScreen) remoteAgyBackend.reject(toolCall, reason) else agyBackend.rejectTerminalTool(toolCall, messageId, reason)
    fun approveAllPendingTools(list: List<PendingToolApproval>) = if (isDshActive) list.forEach { dshBackend.approveTool(it.toolCall) } else if (isFxActive) list.forEach { fxBackendForScreen.approveTool(it.toolCall, expectedSessionId = null) } else if (isCodexActive) list.forEach { routedCodexBackend.approveTool(it.toolCall) } else if (isOpenCodeActive) list.forEach { routedOpenCodeBackend.approveTool(it.toolCall) } else if (isClaudeActive) list.forEach { claudeBackend.approveTool(it.toolCall) } else if (agyRemoteOnScreen) list.forEach { remoteAgyBackend.approve(it.toolCall) } else agyBackend.approveAllPendingTools(list)
    fun rejectAllPendingTools(list: List<PendingToolApproval>, reason: String? = null) = if (isDshActive) list.forEach { dshBackend.rejectTool(it.toolCall, reason) } else if (isFxActive) list.forEach { fxBackendForScreen.rejectTool(it.toolCall, reason = reason, expectedSessionId = null) } else if (isCodexActive) list.forEach { routedCodexBackend.rejectTool(it.toolCall, reason) } else if (isOpenCodeActive) list.forEach { routedOpenCodeBackend.rejectTool(it.toolCall, reason) } else if (isClaudeActive) list.forEach { claudeBackend.rejectTool(it.toolCall, reason) } else if (agyRemoteOnScreen) list.forEach { remoteAgyBackend.reject(it.toolCall, reason) } else agyBackend.rejectAllPendingTools(list, reason)
    fun terminateRunningTerminalTool(toolCall: ai.antigem.domain.model.ToolCall, messageId: String) = if (isDshActive) dshBackend.stopStreaming() else if (isFxActive) fxBackendForScreen.stopStreaming() else if (isCodexActive) routedCodexBackend.stopStreaming() else if (isOpenCodeActive) routedOpenCodeBackend.stopStreaming() else if (isClaudeActive) claudeBackend.stopStreaming() else if (agyRemoteOnScreen) remoteAgyBackend.stopStreaming() else agyBackend.terminateRunningTerminalTool(toolCall, messageId)
    fun proceedAfterTermination(toolCall: ai.antigem.domain.model.ToolCall, messageId: String, userInstructions: String?) {
        if (isClaudeActive || isOpenCodeActive || isCodexActive || isLocalActive || isDshActive || isFxActive || agyRemoteOnScreen) {
            store.terminatedToolDialog.value = null
            return
        }
        agyBackend.proceedAfterTermination(toolCall, messageId, userInstructions)
    }
    fun submitUserChoices(toolCall: ai.antigem.domain.model.ToolCall, messageId: String, responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto>, summaryDisplay: String) = if (isDshActive) dshBackend.submitChoices(toolCall, responses) else if (isFxActive) fxBackendForScreen.submitChoices(toolCall, responses, expectedSessionId = null) else if (isCodexActive) routedCodexBackend.submitChoices(toolCall, responses) else if (isOpenCodeActive) routedOpenCodeBackend.submitChoices(toolCall, responses) else if (isClaudeActive) claudeBackend.submitChoices(toolCall, responses, summaryDisplay) else if (agyRemoteOnScreen) Unit else agyBackend.submitUserChoices(toolCall, messageId, responses, summaryDisplay)
    fun skipUserChoices(toolCall: ai.antigem.domain.model.ToolCall, messageId: String, responses: List<ai.antigem.data.remote.dto.AskQuestionResponseItemDto> = emptyList()) = if (isDshActive) dshBackend.cancelChoices(toolCall) else if (isFxActive) fxBackendForScreen.cancelChoices(toolCall) else if (isCodexActive) routedCodexBackend.cancelChoices(toolCall) else if (isOpenCodeActive) routedOpenCodeBackend.cancelChoices(toolCall) else if (isClaudeActive) claudeBackend.skipChoices(toolCall) else if (agyRemoteOnScreen) Unit else agyBackend.skipUserChoices(toolCall, messageId, responses)
    fun cancelUserChoices(toolCall: ai.antigem.domain.model.ToolCall, messageId: String) = if (isDshActive) dshBackend.cancelChoices(toolCall) else if (isFxActive) fxBackendForScreen.cancelChoices(toolCall) else if (isCodexActive) routedCodexBackend.cancelChoices(toolCall) else if (isOpenCodeActive) routedOpenCodeBackend.cancelChoices(toolCall) else if (isClaudeActive) claudeBackend.cancelChoices(toolCall) else if (agyRemoteOnScreen) Unit else agyBackend.cancelUserChoices(toolCall, messageId)

    val mcpServers = mcpManager.mcpServers
    val isMcpLoading = mcpManager.isMcpLoading
    val isMcpRefreshing = mcpManager.isMcpRefreshing
    val refreshingMcpServer = mcpManager.refreshingMcpServer
    val mcpErrorMessage = mcpManager.mcpErrorMessage
    val mcpStatusMessage = mcpManager.mcpStatusMessage
    fun clearMcpStatus() = mcpManager.clearMcpStatus()
    val availableCascadePlugins = mcpManager.availableCascadePlugins
    val isCascadePluginsLoading = mcpManager.isCascadePluginsLoading
    val installingCascadePluginId = mcpManager.installingCascadePluginId
    fun loadMcpServers() = mcpManager.loadMcpServers()
    fun refreshMcpServers(targetServer: String? = null) = mcpManager.refreshMcpServers(targetServer)
    fun toggleMcpServer(serverName: String, enabled: Boolean) = mcpManager.toggleMcpServer(serverName, enabled)
    fun saveMcpServer(spec: ai.antigem.domain.model.McpServerSpec, rawJsonString: String? = null) = mcpManager.saveMcpServer(spec, rawJsonString)
    fun deleteMcpServer(serverName: String) = mcpManager.deleteMcpServer(serverName)
    fun loadAvailableCascadePlugins(query: String = "") = mcpManager.loadAvailableCascadePlugins(query)
    fun installCascadeMcpPlugin(plugin: ai.antigem.data.remote.dto.AvailableCascadePluginDto) = mcpManager.installCascadeMcpPlugin(plugin)

    val allSkills = pluginsManager.allSkills
    val isSkillsLoading = pluginsManager.isSkillsLoading
    val skillsFilterScope = pluginsManager.skillsFilterScope
    val installedPlugins = pluginsManager.installedPlugins
    val isInstalledPluginsLoading = pluginsManager.isInstalledPluginsLoading
    val googlePluginsCatalog = pluginsManager.googlePluginsCatalog
    val isGooglePluginsLoading = pluginsManager.isGooglePluginsLoading
    val installingGooglePluginId = pluginsManager.installingGooglePluginId
    val deletingPluginId = pluginsManager.deletingPluginId
    val pluginActionStatusMessage = pluginsManager.pluginActionStatusMessage
    val pluginActionErrorMessage = pluginsManager.pluginActionErrorMessage
    fun clearPluginActionStatus() = pluginsManager.clearPluginActionStatus()
    fun setSkillsFilterScope(scope: String) = pluginsManager.setSkillsFilterScope(scope)
    fun loadAllSkills(scope: String = skillsFilterScope.value) = pluginsManager.loadAllSkills(scope)
    fun loadAllInstalledPlugins() = pluginsManager.loadAllInstalledPlugins()
    fun loadGooglePluginsCatalog() = pluginsManager.loadGooglePluginsCatalog()
    fun installGooglePlugin(pluginId: String, pluginName: String = pluginId) = pluginsManager.installGooglePlugin(pluginId, pluginName)
    fun deleteInstalledPlugin(pluginId: String, pluginName: String = pluginId) = pluginsManager.deleteInstalledPlugin(pluginId, pluginName)

    val globalSecuritySettings = securityManager.globalSecuritySettings
    val globalSettingsError = securityManager.globalSettingsError
    val isGlobalSettingsLoading = securityManager.isGlobalSettingsLoading
    val projectsList = securityManager.projectsList
    val isProjectsLoading = securityManager.isProjectsLoading
    fun loadSecurityAndProjectSettings() = securityManager.loadSecurityAndProjectSettings()
    fun addGlobalPermissionGrant(action: String, pattern: String, decision: String) = securityManager.addGlobalPermissionGrant(action, pattern, decision)
    fun removeGlobalPermissionGrant(rawRule: String) = securityManager.removeGlobalPermissionGrant(rawRule)
    fun changeGlobalPermissionGrantDecision(rawRule: String, newDecision: String) = securityManager.changeGlobalPermissionGrantDecision(rawRule, newDecision)
    fun updateGlobalArtifactReviewMode(mode: String) = securityManager.updateGlobalArtifactReviewMode(mode)
    fun updateGlobalSecurityPreset(autoExec: String, fileAccess: String) = securityManager.updateGlobalSecurityPreset(autoExec, fileAccess)
    fun updateGlobalCustomTerminalPolicy(policy: String) = securityManager.updateGlobalCustomTerminalPolicy(policy)
    fun updateGlobalCustomFileAccessPolicy(policy: String) = securityManager.updateGlobalCustomFileAccessPolicy(policy)
    fun updateGlobalTerminalSandbox(enabled: Boolean) = securityManager.updateGlobalTerminalSandbox(enabled)
    fun setProjectInheritGlobal(project: ai.antigem.data.remote.AgyHubClient.ProjectItem) = securityManager.setProjectInheritGlobal(project)
    fun updateProjectPreset(project: ai.antigem.data.remote.AgyHubClient.ProjectItem, autoExec: String, fileAccess: String, artifactReview: String? = null) = securityManager.updateProjectPreset(project, autoExec, fileAccess, artifactReview)
    fun setCommandAutoExecutionPolicy(policy: String) = securityManager.setCommandAutoExecutionPolicy(policy)
    fun setCommandSandboxEnabled(enabled: Boolean) = securityManager.setCommandSandboxEnabled(enabled)

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _conversations = store.conversations
    /** Every conversation the agents themselves list for the enabled agents; no unstarted drafts. */
    val listedConversations: StateFlow<List<Conversation>> = combine(allAgyConversations, claudeBackend.conversations, allOpenCodeConversations, combine(allCodexConversations, localBackend.conversations, dshBackend.conversations, allFxConversations) { x, l, d, f -> listOf(x, l, d, f) }, enabledAgents) { agy, claude, openCode, codexLocalDshFx, enabled ->
        val (codex, local, dsh, fx) = codexLocalDshFx
        // a disabled agent's chats stay on disk but are not listed
        ((if (AgentKind.AGY in enabled) agy else emptyList()) + (if (AgentKind.CLAUDE in enabled) claude else emptyList()) +
            (if (AgentKind.OPENCODE in enabled) openCode else emptyList()) + (if (AgentKind.CODEX in enabled) codex else emptyList()) +
            (if (AgentKind.LOCAL in enabled) local else emptyList()) + (if (AgentKind.DSH in enabled) dsh else emptyList()) +
            (if (AgentKind.FX in enabled) fx else emptyList()))
            .sortedByDescending { it.updatedAt }
            // one row per id: the sidebar keys its rows by id and Compose crashes on a repeated key (the newest copy stays)
            .distinctBy { it.id }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** True when a listed conversation is backed by a real session (not Claude's temporary empty local row). */
    fun isConfirmedListed(c: Conversation): Boolean =
        c.agent != AgentKind.CLAUDE || claudeBackend.isConfirmedSession(c.id)

    /**
     * An empty chat leaves the draft store the moment its real session is listed, so a chat started or deleted by
     * hand after a restart never resurfaces from a stale draft.
     */
    init {
        viewModelScope.launch {
            listedConversations.collect { listed ->
                // Claude lists a temporary local row for an empty chat: only a session on disk evicts its draft
                val confirmed = listed.filter(::isConfirmedListed)
                ai.antigem.data.chat.PendingChatDrafts.prune(confirmed.mapTo(HashSet()) { it.id })
            }
        }
    }

    /**
     * Every conversation of the enabled agents, Jarvis' own chats included, plus the empty chats chat_new started
     * that their agent does not list yet (kept in [ai.antigem.data.chat.PendingChatDrafts] across restarts). A real
     * backend row always wins over its draft, so the sidebar never shows a chat twice.
     */
    val allConversations: StateFlow<List<Conversation>> = combine(
        listedConversations, ai.antigem.data.chat.PendingChatDrafts.conversations, enabledAgents
    ) { listed, drafts, enabled ->
        val ids = listed.mapTo(HashSet()) { it.id }
        val pending = drafts.filter { it.id !in ids && it.agent in enabled }
        (listed + pending).sortedByDescending { it.updatedAt }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Sidebar list: every agent's conversations together, newest first. Jarvis' chats are listed under Jarvis; they also
     * show here when the user chose so (Settings → Jarvis: none, their own Jarvis text chats, or all Jarvis chats).
     */
    val conversations: StateFlow<List<Conversation>> = combine(
        // Teams' own chats (a member's seat in a group, side chats, tasks) are not listed; DMs the user opened are
        combine(allConversations, ai.antigem.data.agent.HiddenChats.hiddenFromList) { all, hidden ->
            if (hidden.isEmpty()) all else all.filter { it.id !in hidden }
        },
        ai.antigem.data.jarvis.JarvisPreferences.chatIds, ai.antigem.data.jarvis.JarvisPreferences.enabled.state,
        ai.antigem.data.jarvis.JarvisPreferences.jarvisInAll.state, ai.antigem.data.jarvis.JarvisManagers.managers
    ) { all, jarvisIds, jarvisOn, inAll, managers ->
        when {
            !jarvisOn || jarvisIds.isEmpty() || inAll == "all" -> all
            inAll == "text" -> all.filter { it.id !in jarvisIds || it.id in managers.keys }
            else -> all.filter { it.id !in jarvisIds }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** The Jarvis filter in the sidebar: the chats Jarvis opened. */
    val jarvisConversations: StateFlow<List<Conversation>> = combine(
        allConversations, ai.antigem.data.jarvis.JarvisPreferences.chatIds, ai.antigem.data.jarvis.JarvisPreferences.enabled.state
    ) { all, jarvisIds, jarvisOn ->
        if (!jarvisOn) emptyList() else all.filter { it.id in jarvisIds }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    private val _currentConversation = store.currentConversation
    val currentConversation: StateFlow<Conversation?> = _currentConversation.asStateFlow()

    private val _sharedConversationPreview = MutableStateFlow<ai.antigem.ui.components.SharedConversationData?>(null)
    val sharedConversationPreview: StateFlow<ai.antigem.ui.components.SharedConversationData?> = _sharedConversationPreview.asStateFlow()

    private val _isSharedConversationLoading = MutableStateFlow(false)
    val isSharedConversationLoading: StateFlow<Boolean> = _isSharedConversationLoading.asStateFlow()

    private val _incomingMarkdownPreview = MutableStateFlow<Pair<String, String>?>(null)
    val incomingMarkdownPreview: StateFlow<Pair<String, String>?> = _incomingMarkdownPreview.asStateFlow()

    /** Which window a request is for: the main activity or the floating chat. Each consumes only its own. */
    enum class Surface { MAIN, FLOATING }

    val requestedViewMode = MutableStateFlow<String?>(null)
    /** The floating window's page request; the main one keeps [requestedViewMode]. */
    val requestedViewModeFloating = MutableStateFlow<String?>(null)

    fun requestViewMode(mode: String, surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedViewModeFloating.value = mode else requestedViewMode.value = mode
    }

    fun consumeRequestedViewMode(surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedViewModeFloating.value = null else requestedViewMode.value = null
    }

    /** A settings page another screen wants shown (a SettingsSection name, e.g. the terminal drawer's gear); ChatScreen opens it. */
    val requestedSettingsSection = MutableStateFlow<String?>(null)
    val requestedSettingsSectionFloating = MutableStateFlow<String?>(null)

    fun requestSettingsSection(section: String, surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedSettingsSectionFloating.value = section else requestedSettingsSection.value = section
    }

    fun consumeRequestedSettingsSection(surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedSettingsSectionFloating.value = null else requestedSettingsSection.value = null
    }

    /** app_mcp's app_back: one level back, the same steps the Back button takes. The window does them and resets to 0. */
    val requestedBack = MutableStateFlow(0)
    val requestedBackFloating = MutableStateFlow(0)

    fun requestBack(surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedBackFloating.value += 1 else requestedBack.value += 1
    }

    fun consumeRequestedBack(surface: Surface = Surface.MAIN) {
        if (surface == Surface.FLOATING) requestedBackFloating.value = 0 else requestedBack.value = 0
    }

    /** Antigravity's chat state (shared store); Claude Code keeps its own, see [messages]. */
    private val _messages = store.messages
    private val agentMessages = byAgent(routedAgyMessages, claudeBackend.messages, routedOpenCodeMessages, routedCodexMessages, localBackend.messages, dshBackend.messages, routedFxMessages)
    /**
     * Messages of the chat on screen, from the agent that owns it; while the agent loads a chat opened before, its kept
     * newest part (see [ChatTails]).
     */
    /**
     * What the chat screen shows, made in one step: its messages and whether it is still loading. Separately, the agent's
     * "done loading" could reach the screen before its messages (two updates), and the chat flashed empty in between.
     * (A plain class: every update is a new value, never compared message by message.)
     */
    class ScreenFeed(val messages: List<ChatMessage>, val loading: Boolean)

    val screenFeed: StateFlow<ScreenFeed> =
        combine(store.currentConversation, agentMessages, agentLoading, ChatTails.version) { conv, msgs, loading, _ ->
            val out = ChatTails.pick(conv?.id, conv?.agent, msgs, loading)
            val shownLoading = loading || ChatTails.awaitingAgent(conv?.id)
            ScreenFeed(out, shownLoading)
        }.stateIn(viewModelScope, SharingStarted.Eagerly, ScreenFeed(agentMessages.value, agentLoading.value))

    /** Messages of the chat on screen (see [screenFeed]). */
    val messages: StateFlow<List<ChatMessage>> =
        screenFeed.map { it.messages }.stateIn(viewModelScope, SharingStarted.Eagerly, screenFeed.value.messages)

    /** The chat on screen is loading (see [screenFeed]). */
    val isLoadingConversation: StateFlow<Boolean> =
        screenFeed.map { it.loading }.stateIn(viewModelScope, SharingStarted.Eagerly, screenFeed.value.loading)

    /**
     * Artifacts of the chat on screen for every harness: Antigravity's own list unchanged; every other
     * agent derives its files from the messages' attachments (images, screenshots, saved files), so the
     * artifacts drawer works in cloud chats too.
     */
    val artifacts: StateFlow<List<ArtifactSnapshot>> = combine(
        agyBackend.artifacts, activeAgent, messages
    ) { agyArtifacts, agent, msgs ->
        if (agent == AgentKind.AGY) agyArtifacts else artifactsOf(msgs)
    }.flowOn(Dispatchers.IO)
        // every streamed token re-emits the messages: the drawer is the only reader, so it must not rescan
        // attachments while it is closed
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), agyBackend.artifacts.value)

    /** Last [artifactsOf] result and what it was made from (message ids + attachment list identities). */
    private var artifactsMemoKey: List<Triple<String, Int, Int>> = emptyList()
    private var artifactsMemo: List<ArtifactSnapshot> = emptyList()

    private fun artifactsOf(msgs: List<ChatMessage>): List<ArtifactSnapshot> {
        // every streamed token re-emits the list: only the changed message has a new attachment list instance,
        // so an unchanged one costs neither file IO nor base64 decoding
        val key = msgs.map { Triple(it.id, it.attachments.size, System.identityHashCode(it.attachments)) }
        if (key == artifactsMemoKey) return artifactsMemo
        val seen = HashSet<String>()
        val out = ArrayList<ArtifactSnapshot>()
        for (m in msgs) for (att in m.attachments) {
            // one corrupt attachment (bad base64, unwritable cache) never loses the rest of the list
            val uri = runCatching { artifactUriOf(att) }.getOrNull() ?: continue
            if (!seen.add(uri)) continue
            val base = uri.substringBefore('?').substringAfterLast('/')
            out.add(
                ArtifactSnapshot(
                    name = att.name.ifBlank { base },
                    absoluteUri = uri,
                    summary = att.mimeType?.takeIf { it.isNotBlank() } ?: if (att.isImage) "Image" else "File",
                    isImage = att.isImage || att.mimeType?.startsWith("image/") == true,
                    mimeType = att.mimeType
                )
            )
        }
        artifactsMemoKey = key
        artifactsMemo = out
        return out
    }

    /**
     * The URI the artifacts drawer opens and previews for [att], in resolution order: a verified existing
     * local file (plain path or file:// uri, in path or localUri), a usable http/https/content URL, then
     * inline image data (its own base64 or a data: uri) materialized to a cached file. A stale file:// or a
     * non-existent remote path never shadows a usable URL or inline image below it.
     */
    private fun artifactUriOf(att: ChatAttachment): String? {
        val path = att.path.trim()
        for (candidate in listOf(path, att.localUri?.trim().orEmpty())) {
            val localPath = when {
                candidate.startsWith("/") -> candidate
                candidate.startsWith("file://") -> candidate.removePrefix("file://")
                else -> continue
            }
            if (java.io.File(localPath).exists()) return "file://$localPath"
        }
        for (candidate in listOf(att.localUri, att.url, path)) {
            val u = candidate?.trim().orEmpty()
            if (u.startsWith("http://") || u.startsWith("https://") || u.startsWith("content://")) return u
        }
        val inline = ai.antigem.data.media.InlineMediaStore.base64Of(att)?.takeIf { it.isNotBlank() }
        if (inline != null) {
            materializedArtifactFile(inline, att)?.let { return "file://${it.absolutePath}" }
        }
        val dataUri = listOf(att.localUri, att.url, path).firstNotNullOfOrNull { dataUriParts(it) }
        if (dataUri != null) {
            materializedArtifactFile(dataUri.second, att, dataUri.first)?.let { return "file://${it.absolutePath}" }
        }
        att.localUri?.takeIf { it.isNotBlank() }?.let { return it }
        return path.takeIf { it.isNotBlank() }
    }

    /** A data:<mime>;base64,<payload> uri split into mime (nullable) and payload, or null when it is not one. */
    private fun dataUriParts(raw: String?): Pair<String?, String>? {
        val s = raw?.trim().orEmpty()
        if (!s.startsWith("data:")) return null
        val comma = s.indexOf(";base64,")
        if (comma < 0) return null
        val mime = s.substring(5, comma).substringBefore(';').trim().takeIf { it.isNotBlank() }
        val payload = s.substring(comma + 8).takeIf { it.isNotBlank() } ?: return null
        return mime to payload
    }

    /** [base64] cached once under a stable hashed name in cacheDir/artifact_media; null when it cannot decode or store. */
    private fun materializedArtifactFile(base64: String, att: ChatAttachment, mimeOverride: String? = null): java.io.File? {
        val bytes = try {
            android.util.Base64.decode(base64, android.util.Base64.DEFAULT)
        } catch (e: IllegalArgumentException) {
            return null
        }
        if (bytes.isEmpty()) return null
        val mime = (mimeOverride ?: att.mimeType)?.substringBefore(';')?.trim()?.lowercase().orEmpty()
        val ext = when (mime) {
            "image/png" -> "png"
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            "image/gif" -> "gif"
            "image/svg+xml" -> "svg"
            else -> android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime)
                ?.takeIf { it.isNotBlank() } ?: if (att.isImage) "png" else "bin"
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }.take(32)
        val dir = java.io.File(getApplication<Application>().cacheDir, "artifact_media")
        val file = java.io.File(dir, "$hash.$ext")
        return try {
            if (!file.isFile) {
                dir.mkdirs()
                file.writeBytes(bytes)
            }
            file
        } catch (e: Exception) {
            null
        }
    }

    /** The active box's bridge URL (the old single-box slot while no box exists). */
    private fun remoteHost(): String =
        boxRegistry.active.value?.dshUrl?.trim() ?: dshPrefs.remoteUrl.value.trim()

    /** Drops the cached remote workspace tree: a box or host change makes it stale. */
    private fun cloudHostChanged() {
        _cloudWorkspaces.value = emptyList()
        _selectedCloudWorkspace.value = null
        _isLoadingCloudWorkspaces.value = false
        cloudWorkspacesGen.incrementAndGet()
    }

    /** Loads the remote host's workspace directories (the fresh-chat folder picker on the Box). */
    fun refreshCloudWorkspaces() {
        val gen = cloudWorkspacesGen.incrementAndGet()
        val host = remoteHost()
        viewModelScope.launch {
            if (host.isBlank()) {
                _cloudWorkspaces.value = emptyList()
                return@launch
            }
            _isLoadingCloudWorkspaces.value = true
            try {
                val result = dshBackend.client.listWorkspaces()
                // a host change (or a newer refresh) while this was in flight makes its answer stale
                if (cloudWorkspacesGen.get() == gen && remoteHost() == host) {
                    result.onSuccess { _cloudWorkspaces.value = it }
                }
            } finally {
                if (cloudWorkspacesGen.get() == gen) _isLoadingCloudWorkspaces.value = false
            }
        }
    }

    // ==================== PROJECT CHECKPOINTS ====================

    /**
     * The open chat [id] has older messages its agent did not load (a long chat opens on its newest part), or shows
     * only its kept newest part while its agent loads it: readers of the whole chat then read it themselves.
     */
    fun hasOlderMessages(id: String): Boolean = id.isNotBlank() && (ChatTails.isShowing(id) || backendOf(openAgentOf(id)).hasOlderHistory(id))

    /**
     * The chat screen's question: the open chat's agent holds older messages it can load now (its loader row on top).
     * Not while the chat shows its kept tail: nothing can be loaded before the agent has the chat (a cut tail has the
     * loader row from its row window anyway), and a short chat must not show one for that moment.
     */
    fun hasOlderToLoad(id: String): Boolean = id.isNotBlank() && !ChatTails.isShowing(id) && backendOf(openAgentOf(id)).hasOlderHistory(id)

    /** Asks the open chat's agent for its older messages (see [hasOlderMessages]; not while it is still loading the chat). */
    fun loadOlderMessages(id: String) {
        if (id.isNotBlank() && !ChatTails.isShowing(id)) backendOf(openAgentOf(id)).loadOlder()
    }

    /** The open chat [id] goes back to its newest part when its agent holds much more (see AgentChatBackend.trimToNewest). */
    fun trimOpenChat(id: String) {
        if (id.isNotBlank() && store.currentConversation.value?.id == id) backendOf(openAgentOf(id)).trimToNewest()
    }

    /** The agent of chat [id], looked up in the open chat first (read by the chat screen on every update). */
    private fun openAgentOf(id: String): AgentKind = store.currentConversation.value?.takeIf { it.id == id }?.agent ?: agentOf(id)

    /**
     * The backend of the chat on screen for [agent], read from [chatRegistry]: the Box one exactly when the
     * screen is routed there. fx keeps the phone backend here, as before (its Box-aware accessor is
     * [fxBackendForScreen]); an agent with no Box backend falls back to its phone one.
     */
    private fun backendOf(agent: AgentKind?): ai.antigem.data.agent.AgentChatBackend {
        val kind = agent ?: AgentKind.AGY
        val preferBox = when (kind) {
            AgentKind.AGY, AgentKind.OPENCODE, AgentKind.CODEX ->
                activeRemoteTarget.value && store.currentConversation.value?.agent == kind
            else -> false
        }
        val host = if (preferBox) ai.antigem.data.agent.ChatHost.BOX else ai.antigem.data.agent.ChatHost.PHONE
        return chatRegistry.backend(kind, host) ?: chatRegistry.backend(kind) ?: agyBackend
    }

    /** Project checkpoints of the open chat's messages, by message id (empty while checkpoints are off). */
    val messageCheckpoints: StateFlow<Map<String, ai.antigem.data.checkpoint.CheckpointSummary>> =
        combine(store.currentConversation, messages, ai.antigem.data.checkpoint.ProjectCheckpoints.byKey) { conv, msgs, byKey ->
            if (conv == null || byKey.isEmpty()) emptyMap()
            else {
                val backend = backendOf(conv.agent)
                buildMap {
                    for (m in msgs) {
                        if (m.role != MessageRole.USER) continue
                        val cp = backend.checkpointKey(m)?.let { byKey[it] } ?: continue
                        put(m.id, cp)
                    }
                }
            }
        }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyMap())

    /** Other chats (any agent) still running in the project at [path]. */
    fun runningChatsInProject(path: String): Int {
        val open = store.currentConversation.value?.id
        return allConversations.value.count {
            it.id != open && it.activity.isActive && ai.antigem.data.checkpoint.ProjectCheckpoints.pathOf(it.workspaceUri) == path
        }
    }

    init {
        // the open chat's checkpoints are looked up whenever its messages (or the checkpoints) change
        viewModelScope.launch(Dispatchers.Default) {
            ai.antigem.data.checkpoint.ProjectCheckpoints.refreshSettings()
            combine(
                store.currentConversation, messages,
                ai.antigem.data.checkpoint.ProjectCheckpoints.settings,
                ai.antigem.data.checkpoint.ProjectCheckpoints.changes
            ) { conv, msgs, settings, changes ->
                if (conv == null || conv.isCloud || settings?.isOn != true) null
                else {
                    val backend = backendOf(conv.agent)
                    Triple(conv.workspaceUri, msgs.mapNotNullTo(LinkedHashSet()) { m -> m.takeIf { it.role == MessageRole.USER }?.let { backend.checkpointKey(it) } }, changes)
                }
            }.distinctUntilChanged().collectLatest { req ->
                if (req == null) return@collectLatest
                delay(300)
                ai.antigem.data.checkpoint.ProjectCheckpoints.warm(req.first)
                if (req.second.isNotEmpty()) ai.antigem.data.checkpoint.ProjectCheckpoints.lookup(req.first, req.second)
            }
        }
    }

    private val _thinkingPreference = MutableStateFlow(ai.antigem.domain.model.ThinkingPreference())
    val thinkingPreference: StateFlow<ai.antigem.domain.model.ThinkingPreference> = _thinkingPreference.asStateFlow()

    private val _userEmail = store.userEmail
    val userEmail: StateFlow<String?> = _userEmail.asStateFlow()

    private val _projectId = MutableStateFlow("rising-fact-p41fc")
    val projectId: StateFlow<String> = _projectId.asStateFlow()

    private val _tier = MutableStateFlow("pro")
    val tier: StateFlow<String> = _tier.asStateFlow()

    private val _contextWindowLimit = MutableStateFlow(10)
    val contextWindowLimit: StateFlow<Int> = _contextWindowLimit.asStateFlow()

    private val _summaryModelIdPref = MutableStateFlow("always_ask")
    val summaryModelIdPref: StateFlow<String> = _summaryModelIdPref.asStateFlow()

    private val _isSummarizing = MutableStateFlow(false)
    val isSummarizing: StateFlow<Boolean> = _isSummarizing.asStateFlow()

    private val _summarizingModelName = MutableStateFlow("")
    val summarizingModelName: StateFlow<String> = _summarizingModelName.asStateFlow()

    private val _summaryError = MutableStateFlow<String?>(null)
    val summaryError: StateFlow<String?> = _summaryError.asStateFlow()

    private val _pendingQueuedUserMessage = MutableStateFlow<String?>(null)
    val pendingQueuedUserMessage: StateFlow<String?> = _pendingQueuedUserMessage.asStateFlow()

    private val _postponedThreshold = MutableStateFlow<Int?>(null)
    val postponedThreshold: StateFlow<Int?> = _postponedThreshold.asStateFlow()

    private val _attachments = store.attachments
    val attachments: StateFlow<List<ai.antigem.domain.model.ChatAttachment>> = _attachments.asStateFlow()

    /**
     * Composer attachments kept per chat while the Lock toggle is on: switching chats parks the chips under the chat
     * they belong to and brings back that chat's own ones. With Lock off nothing is parked: the chips carry over.
     */
    private val parkedAttachments = mutableMapOf<String, List<ChatAttachment>>()

    fun parkComposerAttachments(key: String) {
        parkedAttachments[key] = _attachments.value
    }

    /** The chips carried to another chat: the left chat must not get them back from its parked copy. */
    fun dropParkedComposerAttachments(key: String) {
        parkedAttachments.remove(key)
    }

    fun restoreComposerAttachments(key: String) {
        // taken, not copied: once the chips are in the box the chat has no parked copy left to bring back later
        _attachments.value = parkedAttachments.remove(key).orEmpty()
    }

    private val _isUploadingAttachment = MutableStateFlow(false)
    /** True while picked images are being prepared (shrunk); sending waits for it. */
    val isUploadingAttachment: StateFlow<Boolean> = _isUploadingAttachment.asStateFlow()

    /** Files being copied to the bridge machine: attachment id → 0..1, shown on their chips. Sending waits for them. */
    private val _attachmentProgress = MutableStateFlow<Map<String, Float>>(emptyMap())
    val attachmentProgress: StateFlow<Map<String, Float>> = _attachmentProgress.asStateFlow()
    private val uploadJobs = java.util.concurrent.ConcurrentHashMap<String, Job>()
    /** The copy folder made for each attachment picked here (deleted if the chip is removed before sending). */
    private val uploadFolders = java.util.concurrent.ConcurrentHashMap<String, String>()

    /**
     * Android's picker. An image becomes a shrunk copy the model sees directly; any other file is streamed (never read
     * into memory) to the bridge machine and the agent gets its path there.
     */
    fun addAttachmentsFromUris(uris: List<android.net.Uri>, context: android.content.Context) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        viewModelScope.launch {
            _isUploadingAttachment.value = true
            try {
                for (uri in uris) {
                    addFromUri(uri, appContext)
                }
            } finally {
                _isUploadingAttachment.value = false
            }
        }
    }

    fun addAttachmentFromUri(uri: android.net.Uri, context: android.content.Context) {
        addAttachmentsFromUris(listOf(uri), context)
    }

    private fun newAttachmentId() = "att_${System.currentTimeMillis()}_${(0..999).random()}"

    /**
     * True (with a toast) for a file an Antigravity cloud chat can't take: the hub sends it files up to
     * [ai.antigem.data.agent.agy.AgyCloud.MAX_FILE_BYTES]. Always false in other chats, and when the size is unknown.
     */
    private fun tooLargeForCloud(fileName: String, size: Long): Boolean {
        if (size <= ai.antigem.data.agent.agy.AgyCloud.MAX_FILE_BYTES || currentConversation.value?.isCloud != true) return false
        ai.antigem.ui.components.AppToastHelper.showToast(
            L.chat.viewModel.filenameIsTooLargeCloudAgents(fileName), ai.antigem.ui.components.ChatToastType.ERROR
        )
        return true
    }

    private suspend fun addFromUri(uri: android.net.Uri, context: android.content.Context) {
        var fileName = "attachment_${System.currentTimeMillis()}"
        try {
            val contentResolver = context.contentResolver
            var fileSize = 0L
            withContext(Dispatchers.IO) {
                contentResolver.query(uri, null, null, null, null)?.use {
                    if (it.moveToFirst()) {
                        val nameIndex = it.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                        val sizeIndex = it.getColumnIndex(android.provider.OpenableColumns.SIZE)
                        if (nameIndex >= 0) fileName = it.getString(nameIndex) ?: fileName
                        if (sizeIndex >= 0 && !it.isNull(sizeIndex)) fileSize = it.getLong(sizeIndex)
                    }
                }
            }

            val ext = fileName.substringAfterLast('.', "").lowercase()
            val mimeType = contentResolver.getType(uri)
                ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
                ?: "application/octet-stream"

            if (mimeType.startsWith("image/")) {
                val shrunk = withContext(Dispatchers.IO) { ai.antigem.data.files.ImageShrinker.fromUri(context, uri, mimeType, fileSize) }
                if (shrunk != null) {
                    _attachments.value = _attachments.value + ChatAttachment(
                        id = newAttachmentId(),
                        name = ai.antigem.data.files.ImageShrinker.nameFor(fileName, shrunk),
                        path = "",
                        isImage = true,
                        localUri = uri.toString(),
                        size = shrunk.bytes.size.toLong(),
                        mimeType = shrunk.mimeType,
                        base64 = android.util.Base64.encodeToString(shrunk.bytes, android.util.Base64.NO_WRAP)
                    )
                    return
                }
                // an image Android cannot decode (e.g. TIFF) goes to the agent as a file
            }
            if (tooLargeForCloud(fileName, fileSize)) return
            startCopy(uri, context, fileName, fileSize, mimeType)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            Log.e("ChatViewModel", "Failed to add attachment from uri $uri: ${t.message}")
            ai.antigem.ui.components.AppToastHelper.showToast(
                L.chat.viewModel.couldNotAttachFilenameValue(fileName, t.message ?: t.javaClass.simpleName),
                ai.antigem.ui.components.ChatToastType.ERROR
            )
        }
    }

    /** Streams a picked file to [AttachedFiles.UPLOADS_DIR] on the bridge machine; its chip shows the progress. */
    private fun startCopy(uri: android.net.Uri, context: android.content.Context, fileName: String, fileSize: Long, mimeType: String) {
        val id = newAttachmentId()
        val folder = "${ai.antigem.data.files.AttachedFiles.UPLOADS_DIR}/${UUID.randomUUID().toString().replace("-", "").take(16)}"
        val safeName = fileName.replace('/', '_').replace('\u0000', '_').trim().ifBlank { "attachment" }.take(200)
        _attachments.value = _attachments.value + ChatAttachment(
            id = id,
            name = fileName,
            path = "",
            localUri = uri.toString(),
            size = fileSize,
            mimeType = mimeType,
            reference = true
        )
        uploadFolders[id] = folder
        _attachmentProgress.update { it + (id to 0f) }
        val job = viewModelScope.launch {
            var sentTotal = 0L
            var lastPercent = -1
            val result = ai.antigem.data.files.FileExplorerApi.upload(
                input = { context.contentResolver.openInputStream(uri) ?: throw java.io.IOException("the file cannot be read") },
                length = -1,
                targetPath = "$folder/$safeName"
            ) { sent ->
                sentTotal = sent
                if (fileSize > 0) {
                    val percent = (sent * 100 / fileSize).toInt().coerceIn(0, 100)
                    if (percent != lastPercent) {
                        lastPercent = percent
                        _attachmentProgress.update { m -> if (id in m) m + (id to percent / 100f) else m }
                    }
                }
            }
            val path = result.path
            if (result.ok && !path.isNullOrBlank()) {
                val size = if (fileSize > 0) fileSize else sentTotal
                _attachments.update { list -> list.map { if (it.id == id) it.copy(path = path, size = size) else it } }
                // a chat left while this copy ran keeps its chip in step too
                for (key in parkedAttachments.keys.toList()) {
                    parkedAttachments[key] = parkedAttachments[key].orEmpty().map { if (it.id == id) it.copy(path = path, size = size) else it }
                }
            } else if (isActive) {
                _attachments.update { list -> list.filter { it.id != id } }
                for (key in parkedAttachments.keys.toList()) {
                    parkedAttachments[key] = parkedAttachments[key].orEmpty().filter { it.id != id }
                }
                uploadFolders.remove(id)?.let { ai.antigem.data.files.FileExplorerApi.delete(listOf(it)) }
                ai.antigem.ui.components.AppToastHelper.showToast(
                    L.chat.viewModel.couldNotCopyFilenameToThe(fileName, result.error ?: L.chat.viewModel.unknownError),
                    ai.antigem.ui.components.ChatToastType.ERROR
                )
            }
        }
        uploadJobs[id] = job
        job.invokeOnCompletion {
            uploadJobs.remove(id)
            _attachmentProgress.update { it - id }
        }
    }

    /**
     * Files picked in the app's Files screen: they are already on the agent's machine, so nothing is copied and the
     * agent opens the originals. An image also goes to the model as a shrunk copy, so the model sees it right away.
     */
    fun addExplorerFiles(entries: List<ai.antigem.data.files.ExplorerEntry>) {
        val files = entries.filter { !it.isDir }
        if (files.isEmpty()) return
        viewModelScope.launch {
            _isUploadingAttachment.value = true
            try {
                for (e in files) {
                    if (_attachments.value.any { it.reference && it.path == e.path }) continue
                    val mime = ai.antigem.data.files.AttachedFiles.mimeOf(e.name)
                    var att = ChatAttachment(
                        id = newAttachmentId(),
                        name = e.name,
                        path = e.path,
                        size = e.size,
                        mimeType = mime,
                        url = ai.antigem.data.files.FileExplorerApi.rawUrl(e.path),
                        reference = true
                    )
                    if (mime.startsWith("image/")) {
                        val shrunk = try {
                            shrinkBridgeImage(e, mime)
                        } catch (t: Throwable) {
                            if (t is kotlinx.coroutines.CancellationException) throw t
                            Log.w("ChatViewModel", "Could not prepare ${e.path} as an image: ${t.message}")
                            null
                        }
                        if (shrunk != null) {
                            att = att.copy(isImage = true, mimeType = shrunk.mimeType, base64 = android.util.Base64.encodeToString(shrunk.bytes, android.util.Base64.NO_WRAP))
                        }
                    }
                    // (an image goes to a cloud chat as its shrunk copy, any size)
                    if (att.base64.isNullOrBlank() && tooLargeForCloud(e.name, e.size)) continue
                    _attachments.value = _attachments.value + att
                }
            } finally {
                _isUploadingAttachment.value = false
            }
        }
    }

    /** The shrunk copy of an image on the bridge machine: read in place when this phone can, else downloaded (streamed) first. */
    private suspend fun shrinkBridgeImage(e: ai.antigem.data.files.ExplorerEntry, mime: String): ai.antigem.data.files.ImageShrinker.Shrunk? =
        withContext(Dispatchers.IO) {
            val api = ai.antigem.data.files.FileExplorerApi
            if (api.isLocallyReadable(e.path)) return@withContext ai.antigem.data.files.ImageShrinker.fromFile(java.io.File(e.path), mime)
            if (e.size > MAX_IMAGE_DOWNLOAD_BYTES) return@withContext null
            val dir = java.io.File(getApplication<Application>().cacheDir, "attach-images").apply { mkdirs() }
            val tmp = java.io.File(dir, UUID.randomUUID().toString())
            try {
                if (!api.download(e.path, tmp).ok) null else ai.antigem.data.files.ImageShrinker.fromFile(tmp, mime)
            } finally {
                tmp.delete()
            }
        }

    /** Editing a sent message puts its files back as chips. */
    private fun restoreAttachedFiles(raw: String) {
        val refs = ai.antigem.data.files.AttachedFiles.parse(raw)
        if (refs.isEmpty()) return
        addExplorerFiles(refs.map { ai.antigem.data.files.ExplorerEntry(name = it.path.trimEnd('/').substringAfterLast('/'), path = it.path, isDir = false, size = it.size) })
    }

    /** The text of a sent message as the user typed it (no hidden instructions, no file list). */
    fun editableText(raw: String): String =
        PromptExpansion.collapse(ai.antigem.data.files.AttachedFiles.extract(raw, "edit").first)

    /**
     * An edit or retry puts the message's attachments back in the chat box, not only the files its text lists (images
     * and voice notes never appear there), so nothing is silently dropped.
     */
    fun restoreAttachmentsForEdit(target: ChatMessage?) {
        if (target == null) return
        // the message's own files replace the box's: a text-only prompt clears unrelated chips left there
        _attachments.value = target.attachments
        // files the message lists by path, as chips (added here and now: a send right after must see them)
        val refs = ai.antigem.data.files.AttachedFiles.parse(target.sentContent ?: target.content)
        if (refs.isNotEmpty()) {
            val have = _attachments.value.map { it.path }.toSet()
            _attachments.value = _attachments.value + refs.filter { it.path !in have }
                .mapIndexed { i, r -> ai.antigem.data.files.AttachedFiles.toChatAttachment(r, "edit_${target.id}_$i") }
        }
    }

    fun addProjectFileAttachment(filePath: String, fileName: String) {
        viewModelScope.launch {
            val file = java.io.File(filePath)
            val ext = fileName.substringAfterLast('.', "").lowercase()
            val mimeType = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
            val isImg = mimeType.startsWith("image/")
            val isAud = mimeType.startsWith("audio/")
            // reading and base64-encoding a big file on Main would jank or OOM the app: do it on IO, and inline
            // only a bounded file (the path still reaches the agent for the rest)
            val size = withContext(Dispatchers.IO) { file.length() }
            val b64 = withContext(Dispatchers.IO) {
                if (file.exists() && size <= MAX_INLINE_ATTACHMENT_BYTES) {
                    android.util.Base64.encodeToString(file.readBytes(), android.util.Base64.NO_WRAP)
                } else ""
            }

            val att = ai.antigem.domain.model.ChatAttachment(
                id = "att_${System.currentTimeMillis()}_${(0..999).random()}",
                name = fileName,
                path = filePath,
                isImage = isImg,
                isAudio = isAud,
                size = size,
                mimeType = mimeType,
                base64 = b64.ifBlank { null }
            )
            _attachments.value = _attachments.value + att
        }
    }

    fun removeAttachment(attachmentId: String) {
        val target = _attachments.value.find { it.id == attachmentId }
        _attachments.value = _attachments.value.filter { it.id != attachmentId }
        if (target != null) discardAttachment(target)
    }

    fun clearAttachments() {
        val atts = _attachments.value
        _attachments.value = emptyList()
        atts.forEach { discardAttachment(it) }
    }

    /**
     * An attachment removed before it was sent: its copy stops and what the app made for it is deleted. A file the user
     * picked in Files is their own and is never touched.
     */
    private fun discardAttachment(target: ChatAttachment) {
        val job = uploadJobs.remove(target.id)
        job?.cancel()
        if (target.reference) {
            val folder = uploadFolders.remove(target.id) ?: return
            val delete: () -> Unit = { viewModelScope.launch(Dispatchers.IO) { ai.antigem.data.files.FileExplorerApi.delete(listOf(folder)) } }
            // a running copy is removed once it has stopped (the bridge drops the partial file itself)
            if (job != null) job.invokeOnCompletion { delete() } else delete()
            return
        }
        if (target.path.isNotBlank() && !target.path.startsWith("content://") && !target.path.startsWith("/data/")) {
            viewModelScope.launch(Dispatchers.IO) {
                agyHubClient.deleteMediaArtifact(target.path)
            }
        }
    }

    private val _isDevModeEnabled = MutableStateFlow(false)
    val isDevModeEnabled: StateFlow<Boolean> = _isDevModeEnabled.asStateFlow()

    private val _terminatedToolDialog = store.terminatedToolDialog
    val terminatedToolDialog: StateFlow<Pair<ai.antigem.domain.model.ToolCall, String>?> = _terminatedToolDialog.asStateFlow()

    fun dismissTerminatedToolDialog() {
        _terminatedToolDialog.value = null
    }

    fun setDevModeEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.setDevModeEnabled(enabled)
        }
    }

    fun updateCustomSystemPrompt(prompt: String?) {
        val conv = _currentConversation.value ?: return
        val updated = conv.copy(customSystemPrompt = if (prompt.isNullOrBlank()) null else prompt.trim())
        _currentConversation.value = updated
        _conversations.value = _conversations.value.map { if (it.id == updated.id) updated else it }
    }

    val chatFontScale = authPrefs.chatFontScale
    val themeMode: StateFlow<String> = authPrefs.themeMode
        .stateIn(viewModelScope, SharingStarted.Eagerly, authPreferences.getThemeModeSync())
    val agyHubUrl = authPrefs.agyHubUrl
    val agyBridgeHttpUrl = authPrefs.agyBridgeHttpUrl
    val terminalFontSize = authPrefs.terminalFontSize
    val terminalCursorStyle = authPrefs.terminalCursorStyle
    val terminalBufferSize = authPrefs.terminalBufferSize
    val terminalTheme = authPrefs.terminalTheme

    val useSshTerminal = authPrefs.useSshTerminal
    val termuxSshHost = authPrefs.termuxSshHost
    val termuxSshPort = authPrefs.termuxSshPort
    val termuxSshUser = authPrefs.termuxSshUser
    val termuxSshPass = authPrefs.termuxSshPass
    val isLocalToolsEnabled = authPrefs.isLocalToolsEnabled
    val isLocalToolsInstalled = authPrefs.isLocalToolsInstalled

    val commandAutoExecutionPolicy = authPrefs.commandAutoExecutionPolicy
    val commandSandboxEnabled = authPrefs.commandSandboxEnabled
    val requireApprovalForFileEdits = authPrefs.requireApprovalForFileEdits
    val defaultApprovalScope = authPrefs.defaultApprovalScope
    val groupChatsByWorkspace: StateFlow<Boolean> = authPrefs.groupChatsByWorkspace
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    /** Drawer filter pills order and wrapping, shared by every drawer open. */
    val drawerFilterOrder: StateFlow<List<String>> = authPrefs.drawerFilterOrder
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val drawerFilterWrap: StateFlow<Boolean> = authPrefs.drawerFilterWrap
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), false)

    val isFloatingBubbleEnabled: StateFlow<Boolean> = authPrefs.isFloatingBubbleEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingBubbleEnabledSync())

    val autoShowFloatingBubbleOnMinimize: StateFlow<Boolean> = authPrefs.autoShowFloatingBubbleOnMinimize
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getAutoShowFloatingBubbleOnMinimizeSync())

    val isFloatingSwitcherEnabled: StateFlow<Boolean> = authPrefs.isFloatingSwitcherEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherEnabledSync())

    val floatingSwitcherOrientation: StateFlow<String> = authPrefs.floatingSwitcherOrientation
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherOrientationSync())

    val floatingSwitcherHandleIcon: StateFlow<String> = authPrefs.floatingSwitcherHandleIcon
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherHandleIconSync())

    val floatingSwitcherItems: StateFlow<List<String>> = authPrefs.floatingSwitcherItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherItemsSync())

    val chatHeaderItems: StateFlow<List<String>> = authPrefs.chatHeaderItems
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getChatHeaderItemsSync())

    val chatHeaderHidden: StateFlow<Boolean> = authPrefs.chatHeaderHidden
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getChatHeaderHiddenSync())

    val chatHeaderLabels: StateFlow<Map<String, String>> = authPrefs.chatHeaderLabels
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getChatHeaderLabelsSync())

    val floatingSwitcherAutoCollapseSec: StateFlow<Int> = authPrefs.floatingSwitcherAutoCollapseSec
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherAutoCollapseSecSync())

    val floatingSwitcherPosX: StateFlow<Float> = authPrefs.floatingSwitcherPosX
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherPositionSync().first)

    val floatingSwitcherPosY: StateFlow<Float> = authPrefs.floatingSwitcherPosY
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingSwitcherPositionSync().second)

    fun setFloatingSwitcherEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherEnabled(enabled)
        }
    }

    fun setFloatingSwitcherOrientation(orientation: String) {
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherOrientation(orientation)
        }
    }

    fun setFloatingSwitcherHandleIcon(icon: String) {
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherHandleIcon(icon)
        }
    }

    fun setFloatingSwitcherItems(items: List<String>) {
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherItems(items)
        }
    }

    fun setChatHeaderItems(items: List<String>) {
        viewModelScope.launch {
            authPrefs.saveChatHeaderItems(items)
        }
    }

    fun setChatHeaderHidden(hidden: Boolean) {
        viewModelScope.launch {
            authPrefs.saveChatHeaderHidden(hidden)
        }
    }

    fun setChatHeaderLabels(labels: Map<String, String>) {
        viewModelScope.launch {
            authPrefs.saveChatHeaderLabels(labels)
        }
    }

    fun setFloatingSwitcherAutoCollapseSec(sec: Int) {
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherAutoCollapseSec(sec)
        }
    }

    private var saveFloatingSwitcherJob: kotlinx.coroutines.Job? = null

    fun saveFloatingSwitcherPosition(x: Float, y: Float) {
        saveFloatingSwitcherJob?.cancel()
        saveFloatingSwitcherJob = viewModelScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.delay(250)
            authPrefs.saveFloatingSwitcherPosition(x, y)
        }
    }

    fun resetFloatingSwitcherPosition() {
        saveFloatingSwitcherJob?.cancel()
        viewModelScope.launch {
            authPrefs.saveFloatingSwitcherPosition(0.95f, 0.50f)
        }
    }

    fun setGroupChatsByWorkspace(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveGroupChatsByWorkspace(enabled)
        }
    }

    fun setDrawerFilterOrder(keys: List<String>) {
        viewModelScope.launch { authPrefs.saveDrawerFilterOrder(keys) }
    }

    fun setDrawerFilterWrap(enabled: Boolean) {
        viewModelScope.launch { authPrefs.saveDrawerFilterWrap(enabled) }
    }

    /** Fold runs of agent steps into pills: see [ai.antigem.ui.chat.StepGroups]. */
    val groupAgentSteps: StateFlow<Boolean> = authPrefs.groupAgentSteps
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getGroupAgentStepsSync())

    fun setGroupAgentSteps(enabled: Boolean) {
        viewModelScope.launch { authPrefs.saveGroupAgentSteps(enabled) }
    }

    /** How many steps in a row fold into a pill (Group Agent Steps → Fold after). */
    val groupStepsMin: StateFlow<Int> = authPrefs.groupStepsMin
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getGroupStepsMinSync())

    fun setGroupStepsMin(steps: Int) {
        viewModelScope.launch { authPrefs.saveGroupStepsMin(steps) }
    }

    val showMessageStats: StateFlow<Boolean> = authPrefs.showMessageStats
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getShowMessageStatsSync())

    fun setShowMessageStats(show: Boolean) {
        viewModelScope.launch { authPrefs.saveShowMessageStats(show) }
    }

    fun setFloatingBubbleEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveFloatingBubbleEnabled(enabled)
        }
    }

    fun setAutoShowFloatingBubbleOnMinimize(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveAutoShowFloatingBubbleOnMinimize(enabled)
        }
    }

    val isFloatingDiagnosticsEnabled: StateFlow<Boolean> = authPrefs.isFloatingDiagnosticsEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingDiagnosticsEnabledSync())

    fun setFloatingDiagnosticsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveFloatingDiagnosticsEnabled(enabled)
        }
    }

    val isNetworkInspectorEnabled: StateFlow<Boolean> = authPrefs.isNetworkInspectorEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getNetworkInspectorEnabledSync())

    fun setNetworkInspectorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveNetworkInspectorEnabled(enabled)
        }
    }

    val isFloatingNetworkInspectorEnabled: StateFlow<Boolean> = authPrefs.isFloatingNetworkInspectorEnabled
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), authPrefs.getFloatingNetworkInspectorEnabledSync())

    fun setFloatingNetworkInspectorEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.saveFloatingNetworkInspectorEnabled(enabled)
        }
    }


    fun setRequireApprovalForFileEdits(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.setRequireApprovalForFileEdits(enabled)
        }
    }

    fun setDefaultApprovalScope(scope: String) {
        viewModelScope.launch {
            authPrefs.setDefaultApprovalScope(scope)
        }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch {
            authPrefs.saveThemeMode(mode)
        }
    }

    /** Remote hub sign-in: hands the pasted localhost redirect address to the server (see AgyBridgeService.forwardLoginCallback). */
    fun forwardLoginCallback(url: String, onResult: (Result<String>) -> Unit) {
        viewModelScope.launch {
            val result = ai.antigem.data.remote.AgyBridgeService.instance.forwardLoginCallback(url)
            if (result.isSuccess) agyBackend.onLoginCallbackForwarded()
            onResult(result)
        }
    }

    fun saveServerUrls(hubUrl: String, bridgeUrl: String) {
        viewModelScope.launch {
            if (hubUrl.isNotBlank()) {
                authPrefs.saveAgyHubUrl(hubUrl.trim())
                agyHubClient.clearCsrfToken()
            }
            if (bridgeUrl.isNotBlank()) {
                authPrefs.saveAgyBridgeHttpUrl(bridgeUrl.trim())
            }
        }
    }

    fun saveTerminalPreferences(fontSize: Int, cursorStyle: String, bufferSize: Int, theme: String) {
        viewModelScope.launch {
            authPrefs.saveTerminalPreferences(fontSize, cursorStyle, bufferSize, theme)
        }
    }

    fun setUseSshTerminal(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.setUseSshTerminal(enabled)
            if (enabled) {
                authPrefs.setTerminalToolEnabled(true)
            }
        }
    }

    fun saveSshSettings(host: String, port: Int, user: String, pass: String) {
        viewModelScope.launch {
            authPrefs.saveSshSettings(host, port, user, pass)
        }
    }

    fun setLocalToolsEnabled(enabled: Boolean) {
        viewModelScope.launch {
            authPrefs.setLocalToolsEnabled(enabled)
            if (enabled) {
                authPrefs.setTerminalToolEnabled(true)
            }
        }
    }

    fun setChatFontScale(scale: Float) {
        viewModelScope.launch {
            authPrefs.saveChatFontScale(scale)
        }
    }

    /** Settings → Appearance → App text size; the caller restarts the activity right after (AppFontScale.restart). */
    fun setAppFontScale(scale: Float) {
        val v = scale.coerceIn(ai.antigem.theme.AppFontScale.MIN, ai.antigem.theme.AppFontScale.MAX)
        authPrefs.saveAppFontScaleSync(v)
        viewModelScope.launch {
            authPrefs.saveAppFontScale(v)
        }
    }

    fun setContextWindowLimit(limit: Int) {
        viewModelScope.launch {
            authPrefs.setContextWindowLimit(limit)
        }
    }

    fun setSummaryModelId(modelId: String) {
        viewModelScope.launch {
            authPrefs.setSummaryModelId(modelId)
        }
    }

    fun postponeSummarization(extraCount: Int) {
        val currentCount = _messages.value.size
        _postponedThreshold.value = currentCount + extraCount
    }

    fun updateSummaryMessage(messageId: String, newSummary: String) {
        val conv = _currentConversation.value ?: return
        val updated = _messages.value.map {
            if (it.id == messageId) it.copy(content = newSummary) else it
        }
        _messages.value = updated
        val lastSummary = updated.filter { it.role == MessageRole.SUMMARY }.lastOrNull()?.content
        val updatedConv = conv.copy(summary = lastSummary)
        _currentConversation.value = updatedConv
        _conversations.value = _conversations.value.map { if (it.id == updatedConv.id) updatedConv else it }
    }

    fun deleteSummaryMessage(messageId: String) {
        val conv = _currentConversation.value ?: return
        val updated = _messages.value.filterNot { it.id == messageId }
        _messages.value = updated
        val lastSummary = updated.filter { it.role == MessageRole.SUMMARY }.lastOrNull()?.content
        val updatedConv = conv.copy(summary = lastSummary)
        _currentConversation.value = updatedConv
        _postponedThreshold.value = null
        _conversations.value = _conversations.value.map { if (it.id == updatedConv.id) updatedConv else it }
    }

    fun updateSummary(newSummary: String) {
        val latestSummaryMsg = _messages.value.filter { it.role == MessageRole.SUMMARY }.lastOrNull()
        if (latestSummaryMsg != null) {
            updateSummaryMessage(latestSummaryMsg.id, newSummary)
        } else {
            val conv = _currentConversation.value ?: return
            val updated = conv.copy(summary = if (newSummary.isBlank()) null else newSummary)
            _currentConversation.value = updated
            _conversations.value = _conversations.value.map { if (it.id == updated.id) updated else it }
        }
    }

    fun deleteSummary() {
        val latestSummaryMsg = _messages.value.filter { it.role == MessageRole.SUMMARY }.lastOrNull()
        if (latestSummaryMsg != null) {
            deleteSummaryMessage(latestSummaryMsg.id)
        } else {
            val conv = _currentConversation.value ?: return
            val updated = conv.copy(summary = null)
            _currentConversation.value = updated
            _postponedThreshold.value = null
            _conversations.value = _conversations.value.map { if (it.id == updated.id) updated else it }
        }
    }

    fun setThinkingPreference(pref: ai.antigem.domain.model.ThinkingPreference) {
        _thinkingPreference.value = pref
    }


    private val _isNetworkConnectedState = MutableStateFlow(isNetworkConnected())
    val isNetworkConnectedState: StateFlow<Boolean> = _isNetworkConnectedState.asStateFlow()

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            _isNetworkConnectedState.value = true
        }
        override fun onLost(network: Network) {
            _isNetworkConnectedState.value = isNetworkConnected()
        }
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            _isNetworkConnectedState.value = hasInternet
        }
    }

    fun isNetworkConnected(): Boolean {
        return try {
            val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            val net = cm?.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(net) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } catch (e: Exception) {
            android.util.Log.e("ChatViewModel", "Error checking network connectivity: ${e.message}", e)
            false
        }
    }

    private val _conversationError = store.conversationError
    val conversationError: StateFlow<String?> = byAgent(routedAgyError, claudeBackend.conversationError, routedOpenCodeError, routedCodexError, localBackend.conversationError, dshBackend.conversationError, routedFxError)


    private val _conversationDrafts = mutableMapOf<String, androidx.compose.ui.text.input.TextFieldValue>()

    /**
     * The chat box's Lock toggle, saved in Settings. Locked (the default): the draft text and attachments stay with
     * their chat. Unlocked: both carry over to the chat or harness opened next.
     */
    private val _composerLocked = MutableStateFlow(authPrefs.getComposerLockedSync())
    val composerLocked: StateFlow<Boolean> = _composerLocked.asStateFlow()

    fun setComposerLocked(locked: Boolean) {
        _composerLocked.value = locked
        viewModelScope.launch { authPrefs.saveComposerLocked(locked) }
    }

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _isSearchingConversations = MutableStateFlow(false)
    val isSearchingConversations: StateFlow<Boolean> = _isSearchingConversations.asStateFlow()

    init {
        try {
            val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.registerDefaultNetworkCallback(networkCallback)
        } catch (e: Exception) {
            android.util.Log.w("ChatViewModel", "Could not register network callback: ${e.message}")
        }

        // another box became active: the prefs flows snapshot the box they were built on, so point them at
        // the new one, drop the old host's workspace list and let the Box backends dial it again
        viewModelScope.launch {
            var lastId: String? = null
            combine(boxRegistry.activeId, boxRegistry.active) { id, active -> id to active }.collect { (id, active) ->
                if (id == lastId) return@collect
                // the registry publishes the id just before the box: wait until the pair agrees
                if (active?.id != id && boxRegistry.boxes.value.any { it.id == id }) return@collect
                val first = lastId == null
                lastId = id
                if (first) return@collect
                if (active != null) {
                    dshPrefs.setRemoteUrl(active.dshUrl)
                    dshPrefs.setRemoteToken(active.dshToken)
                }
                cloudHostChanged()
                dshBackend.retryConnections()
                if (fxMayRun()) fxBackend.retryConnections()
                // the Box changed: drop the connection to the old machine and dial the new one, never reuse it
                remoteFxBackend.stop()
                // a background machine change follows Auto-connect Cloud; explicit use starts it again
                if (isFxEnabled && dshPrefs.autoConnectCloud.value) {
                    remoteFxBackend.start()
                    // reload this machine's history (start() only auto-connects when that setting is on)
                    remoteFxBackend.refreshSessions()
                }
                remoteOpenCodeBackend.retryConnections()
                remoteCodexBackend.retryConnections()
                remoteAgyBackend.retryConnections()
            }
        }

        // fx: a chat the Box backend lists is pinned to the Box, so routing and history never fall back to this phone
        viewModelScope.launch {
            remoteFxBackend.conversations.collect { list ->
                list.forEach { c -> if (c.id.isNotBlank()) dshPrefs.addBoxFxId(c.id) }
            }
        }

        // the provider is one fx setting shared by both machines: a change on either instance reaches the other
        // (the guard keeps the two collectors from echoing each other back and forth)
        var syncingFxProvider = false
        viewModelScope.launch {
            fxBackend.provider.collect { p ->
                if (syncingFxProvider || remoteFxBackend.provider.value == p) return@collect
                syncingFxProvider = true
                try { remoteFxBackend.setProvider(p) } finally { syncingFxProvider = false }
            }
        }
        viewModelScope.launch {
            remoteFxBackend.provider.collect { p ->
                if (syncingFxProvider || fxBackend.provider.value == p) return@collect
                syncingFxProvider = true
                try { fxBackend.setProvider(p) } finally { syncingFxProvider = false }
            }
        }

        agyBackend.start()
        if (isClaudeEnabled) claudeBackend.start()
        if (isOpenCodeEnabled) openCodeBackend.start()
        if (isCodexEnabled) codexBackend.start()
        if (isLocalEnabled) localBackend.start()
        if (isDshEnabled) dshBackend.start()
        if (isFxEnabled) {
            // implicit launch start: honors Start on launch; an explicit Start or a sent message is not gated
            if (fxLaunchSelected()) fxBackend.start()
            if (dshPrefs.isRemoteConfigured()) remoteFxBackend.start()
        }
        // Cloud auto-detect on launch: shortly after the app opens, start the Box backends in the background
        // exactly as Agents → Cloud does, so a running box's chats fill the sidebar without opening that tab.
        // Never loud: an offline or suspended box only shows in each backend's own status, and with
        // Auto-connect Cloud off (or a known cooldown) nothing is dialed at all. Each backend's start() is
        // idempotent, so opening Agents → Cloud later shares this same status instead of probing again.
        viewModelScope.launch {
            delay(2_000)
            if (!cloudAutoDetectStarted.compareAndSet(false, true)) return@launch
            if (!dshPrefs.isRemoteConfigured() || !dshPrefs.autoConnectCloud.value) return@launch
            val hostKey = ai.antigem.data.agent.dsh.CloudCooldownTracker.canonicalKeyFor(dshPrefs.remoteUrl.value)
            if (ai.antigem.data.agent.dsh.CloudCooldownTracker.remainingMs(hostKey) > 0L) return@launch
            for (agent in listOf(AgentKind.AGY, AgentKind.OPENCODE, AgentKind.CODEX, AgentKind.FX)) {
                ensureRemoteBackendStarted(agent)
            }
        }
        // the first chat follows the new-chat agent (Antigravity's own start-up chat only fills in when it is AGY)
        if ((isClaudeEnabled || isOpenCodeEnabled || isCodexEnabled || isLocalEnabled || isDshEnabled || isFxEnabled) && (newChatAgent.value != AgentKind.AGY || AgentKind.AGY !in enabledAgents.value)) startNewChat()
        claudeAccount.onAccountChanged = {
            claudeBackend.refreshInfo(force = true)
            viewModelScope.launch { claudeBackend.refreshSessions() }
        }
        claudeBackend.onTurnFinished = { claudeAccount.refreshUsage(force = false) }
        claudeAccount.onFreshUsage = { claudeBackend.dropLiveRateLimits() }
        claudeConfig.onSettingsChanged = {
            claudeBackend.refreshInfo(force = true)
            claudeBackend.loadChatDefaults()
        }
        // the "/" menus follow skill and plugin changes (Settings → each agent's Skills and Plugins pages)
        claudeConfig.onPluginsChanged = { claudeBackend.refreshInfo(force = true) }
        viewModelScope.launch {
            ai.antigem.data.skills.AgentSkillsClient.changes.collect { agent ->
                when (agent) {
                    AgentKind.CLAUDE -> {
                        claudeBackend.refreshInfo(force = true)
                        // turning a skill off or on writes Claude's settings.json: settings saved from the old copy would undo it
                        claudeConfig.loadSettings()
                    }
                    AgentKind.CODEX -> if (isCodexActive && activeRemoteTarget.value) remoteCodexBackend.refreshSkills() else codexBackend.refreshSkills()
                    AgentKind.AGY -> ai.antigem.data.remote.SlashCommandsCache.refresh()
                    AgentKind.OPENCODE -> if (isOpenCodeActive && activeRemoteTarget.value) remoteOpenCodeBackend.refreshSlashCommands() else openCodeBackend.refreshSlashCommands()
                    AgentKind.DSH -> dshBackend.refreshSkills()
                    AgentKind.FX -> fxBackendForScreen.refreshSkills()
                    AgentKind.LOCAL -> {}
                }
            }
        }
        claudeConfig.onCliChanged = {
            claudeAccount.refreshStatus()
            claudeBackend.refreshInfo(force = true)
        }
        if (isClaudeEnabled) claudeAccount.refreshStatus()
        // Claude goes through the same bridge as AGY: follow the bridge coming and going
        viewModelScope.launch {
            var wasOnline: Boolean? = null
            systemConnectionState.map { it.isBridgeOnline }.distinctUntilChanged().collect { online ->
                if (isOpenCodeEnabled && online && wasOnline == false) openCodeBackend.retryConnections()
                if (isCodexEnabled && online && wasOnline == false) codexBackend.retryConnections()
                if (isOpenCodeActive && activeRemoteTarget.value && online && wasOnline == false) remoteOpenCodeBackend.retryConnections()
                if (isCodexActive && activeRemoteTarget.value && online && wasOnline == false) remoteCodexBackend.retryConnections()
                if (isAgyActive && activeRemoteTarget.value && online && wasOnline == false) remoteAgyBackend.retryConnections()
                if (isLocalEnabled && online && wasOnline == false) localBackend.retryConnections()
                // DSH lives on the remote Cloud host: a network blip must not auto-ping it while
                // Auto-connect Cloud is off (an explicit user Retry/Refresh stays ungated)
                if (isDshEnabled && online && wasOnline == false && dshPrefs.autoConnectCloud.value) dshBackend.retryConnections()
                if (isFxEnabled && online && wasOnline != true) {
                    // the first online reading also retries: fx may have dialed while the bridge was still starting
                    // (only for a backend that may run: never a gated or stopped one)
                    if (fxMayRun()) fxBackend.retryConnections()
                    // the Box is reached in the background only with Auto-connect Cloud on
                    if (dshPrefs.autoConnectCloud.value) remoteFxBackend.retryConnections()
                }
                if (isClaudeEnabled) {
                    if (online && wasOnline == false) {
                        claudeAccount.refreshStatus()
                        claudeBackend.retryConnections()
                    }
                    if (!online && wasOnline == true) claudeAccount.onBridgeOffline()
                }
                wasOnline = online
            }
        }
        // a chat hit "not logged in": the cached status is stale
        viewModelScope.launch {
            claudeBackend.needsLogin.filter { it }.collect { claudeAccount.refreshStatus() }
        }
        // models and slash commands could not load before Claude was reachable and signed in
        viewModelScope.launch {
            claudeAccount.state.map { it == ai.antigem.data.agent.claude.ClaudeStatus.READY }.distinctUntilChanged().filter { it }
                .collect { claudeBackend.refreshInfo(force = false) }
        }

        viewModelScope.launch {
            authPrefs.userEmail.collect { _userEmail.value = it }
        }

        viewModelScope.launch {
            authPrefs.projectId.collect { it?.let { p -> _projectId.value = p } }
        }

        viewModelScope.launch {
            authPrefs.subscriptionTier.collect { it?.let { t -> _tier.value = t } }
        }

        viewModelScope.launch {
            authPrefs.contextWindowLimit.collect { _contextWindowLimit.value = it }
        }

        viewModelScope.launch {
            authPrefs.summaryModelId.collect { _summaryModelIdPref.value = it }
        }

        viewModelScope.launch {
            authPrefs.isDevModeEnabled.collect { _isDevModeEnabled.value = it }
        }

        viewModelScope.launch {
            authPrefs.composerLocked.collect { _composerLocked.value = it }
        }

    }

    fun getDraft(conversationId: String): androidx.compose.ui.text.input.TextFieldValue {
        return _conversationDrafts[conversationId] ?: androidx.compose.ui.text.input.TextFieldValue("")
    }

    fun setDraft(conversationId: String, value: androidx.compose.ui.text.input.TextFieldValue) {
        if (value.text.isEmpty()) {
            _conversationDrafts.remove(conversationId)
        } else {
            _conversationDrafts[conversationId] = value
        }
    }

    fun clearDraft(conversationId: String) {
        _conversationDrafts.remove(conversationId)
    }

    /**
     * A chat got its real id (or started again with another agent): its saved draft and parked chips follow it and
     * the old key is dropped. Anything already saved under the new key wins.
     */
    fun moveComposerState(from: String, to: String) {
        if (from == to) return
        _conversationDrafts.remove(from)?.let { draft ->
            val existing = _conversationDrafts[to]
            if (existing == null || existing.text.isEmpty()) _conversationDrafts[to] = draft
        }
        parkedAttachments.remove(from)?.let { parked ->
            if (parkedAttachments[to].isNullOrEmpty()) parkedAttachments[to] = parked
        }
    }

    fun searchConversations(query: String) {
        _searchQuery.value = query
    }

    fun addAttachment(attachment: ChatAttachment) {
        _attachments.value = _attachments.value + attachment
    }


    fun login() {
        loginToAgyHub()
    }

    fun logout() {
        logoutFromAgyHub()
        viewModelScope.launch {
            authPrefs.clearAuth()
        }
        _userEmail.value = null
        _projectId.value = "rising-fact-p41fc"
        _tier.value = "pro"
        agyBackend.resetQuotaState()
    }


    private var sharedConversationLoadJob: Job? = null

    /**
     * A chat file another app opened or shared with AntiGem. It is imported only after the user agrees (a planted chat
     * is a prompt injection waiting for "continue"), and replaces a chat with the same id only after a second yes.
     */
    fun loadSharedConversationFromUri(context: Context, uri: Uri, name: String? = null) {
        sharedConversationLoadJob?.cancel()
        _isSharedConversationLoading.value = true
        sharedConversationLoadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                if (bytes != null && bytes.isNotEmpty()) {
                    val shownTitle = sharedArchiveTitle(bytes) ?: name ?: "chat"
                    val notImported = suspend {
                        withContext(Dispatchers.Main) {
                            ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.theChatWasNotImported, ai.antigem.ui.components.ChatToastType.INFO)
                        }
                    }
                    if (!ai.antigem.data.security.UserConfirm.ask(context, L.chat.viewModel.importThisChat,
                            L.chat.viewModel.titleWasOpenedInAntigemFrom(shownTitle), L.chat.viewModel.importChat)
                    ) {
                        notImported()
                        return@launch
                    }
                    // The restore is done by the local server (bridge) alone, but at app launch it may not be up yet:
                    // retry while it is unreachable. An HTTP answer (e.g. not an archive) is final.
                    var restoreRes = agyBridgeService.restoreConversationArchive(bytes)
                    val giveUpAt = System.currentTimeMillis() + 60_000
                    var told = false
                    while (restoreRes.isFailure && restoreRes.exceptionOrNull()?.message?.startsWith("HTTP ") != true &&
                        System.currentTimeMillis() < giveUpAt && isActive
                    ) {
                        if (!told) {
                            told = true
                            withContext(Dispatchers.Main) {
                                ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.waitingForTheLocalServerTo, ai.antigem.ui.components.ChatToastType.INFO)
                            }
                        }
                        delay(1_500)
                        restoreRes = agyBridgeService.restoreConversationArchive(bytes)
                    }
                    // the chat is here already: replace it only when the user says so
                    if (restoreRes.exceptionOrNull()?.message?.startsWith("HTTP 409") == true) {
                        if (!ai.antigem.data.security.UserConfirm.ask(context, L.chat.viewModel.replaceTheExistingChat,
                                L.chat.viewModel.thisChatTitleIsAlreadyIn(shownTitle), L.common.replace)
                        ) {
                            notImported()
                            return@launch
                        }
                        restoreRes = agyBridgeService.restoreConversationArchive(bytes, replace = true)
                    }
                    if (restoreRes.isSuccess) {
                        val restored = restoreRes.getOrThrow()
                        if (!isActive) return@launch
                        val newConv = ai.antigem.domain.model.Conversation(
                            id = restored.id,
                            title = restored.title,
                            updatedAt = System.currentTimeMillis(),
                            createdAt = System.currentTimeMillis(),
                            stepCount = restored.stepsCount
                        )
                        _conversations.value = listOf(newConv) + _conversations.value.filter { it.id != restored.id }
                        val hubReady = systemConnectionState.value.isReady
                        withContext(Dispatchers.Main) {
                            ai.antigem.ui.components.AppToastHelper.showToast(
                                if (hubReady) L.chat.viewModel.chatRestoredTitle(restored.title)
                                else L.chat.viewModel.chatRestoredTitleItOpensOnce(restored.title),
                                ai.antigem.ui.components.ChatToastType.SUCCESS
                            )
                        }
                        _isSharedConversationLoading.value = false
                        openRestoredWhenAgyReady(restored.id)
                        return@launch
                    }

                    val parsed = ai.antigem.ui.components.ConversationShareHelper.parseSharedConversation(bytes.inputStream())
                    if (!isActive) return@launch
                    _sharedConversationPreview.value = parsed
                    withContext(Dispatchers.Main) {
                        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.loadedSharedChatTitle(parsed.title), ai.antigem.ui.components.ChatToastType.SUCCESS)
                    }
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) return@launch
                Log.e("ChatViewModel", "Failed to load shared conversation from uri $uri: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.failedToLoadSharedChatFile, ai.antigem.ui.components.ChatToastType.ERROR)
                }
            } finally {
                _isSharedConversationLoading.value = false
            }
        }
    }

    /** The title in a `.antigem` archive's manifest.json, for the import question (null: none). */
    private fun sharedArchiveTitle(bytes: ByteArray): String? = runCatching {
        java.util.zip.ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                if (entry.name == "manifest.json") {
                    return@runCatching org.json.JSONObject(zip.readBytes().toString(Charsets.UTF_8)).optString("title").trim().take(80).ifBlank { null }
                }
            }
            null
        }
    }.getOrNull()

    /**
     * A restored Antigravity chat can only be shown once the hub is up (its steps come from the hub): open it then.
     * Not if the user opened another existing chat meanwhile (it stays in the list).
     */
    private suspend fun openRestoredWhenAgyReady(id: String) {
        val before = store.currentConversation.value?.id
        val ready = withTimeoutOrNull(180_000) { systemConnectionState.first { it.isReady } } != null
        if (!ready) {
            withContext(Dispatchers.Main) {
                ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.antigravityHasNotStartedYetThe, ai.antigem.ui.components.ChatToastType.INFO)
            }
            return
        }
        val now = store.currentConversation.value
        val userMovedOn = now != null && now.id != before && now.title != "New Chat"
        if (userMovedOn) return
        withContext(Dispatchers.Main) { selectConversation(id) }
    }

    fun cancelSharedConversationLoading() {
        sharedConversationLoadJob?.cancel()
        sharedConversationLoadJob = null
        _isSharedConversationLoading.value = false
        _sharedConversationPreview.value = null
    }

    fun dismissSharedConversation() {
        _sharedConversationPreview.value = null
    }

    fun dismissIncomingMarkdownPreview() {
        _incomingMarkdownPreview.value = null
    }

    fun loadMarkdownFromUri(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var fileName: String? = null
                if (uri.scheme == "content") {
                    try {
                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (nameIdx != -1) {
                                    fileName = cursor.getString(nameIdx)
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
                val resolvedName = fileName ?: uri.lastPathSegment?.substringAfterLast('/') ?: "document.md"
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
                _incomingMarkdownPreview.value = resolvedName to content
                withContext(Dispatchers.Main) {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.openedResolvedname(resolvedName), ai.antigem.ui.components.ChatToastType.SUCCESS)
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "Failed to load markdown from URI $uri: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.failedToLoadMarkdownFile, ai.antigem.ui.components.ChatToastType.ERROR)
                }
            }
        }
    }

    fun openFileInIdeDirectly(context: Context, uri: Uri) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var fileName: String? = null
                if (uri.scheme == "content") {
                    try {
                        context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                            if (cursor.moveToFirst()) {
                                val nameIdx = cursor.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME)
                                if (nameIdx != -1) {
                                    fileName = cursor.getString(nameIdx)
                                }
                            }
                        }
                    } catch (_: Exception) {}
                }
                val resolvedName = fileName ?: uri.lastPathSegment?.substringAfterLast('/') ?: "file.txt"
                val resolvedPath = if (uri.scheme == "file") uri.path ?: resolvedName else uri.toString()
                val content = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""

                ai.antigem.data.daemon.IdeDaemonManager.openOrSelectTab(
                    path = resolvedPath,
                    name = resolvedName,
                    content = content,
                    isExternal = true
                )
                requestViewMode("IDE")
                withContext(Dispatchers.Main) {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.openedResolvednameInIde(resolvedName), ai.antigem.ui.components.ChatToastType.SUCCESS)
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "Failed to open file in IDE from URI $uri: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.viewModel.failedToOpenFileInIde, ai.antigem.ui.components.ChatToastType.ERROR)
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        try {
            val cm = getApplication<Application>().getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            cm?.unregisterNetworkCallback(networkCallback)
        } catch (_: Exception) {}
        agyBackend.dispose()
        remoteAgyBackend.dispose()
        fxBackend.stop()
        remoteFxBackend.stop()
    }

    private companion object {
        /** An image picked in Files on a remote bridge is downloaded to be shrunk only up to this size (else: path only). */
        const val MAX_IMAGE_DOWNLOAD_BYTES = 50L * 1024 * 1024

        /** A project file is base64-inlined into the attachment only up to this size (its path always goes). */
        const val MAX_INLINE_ATTACHMENT_BYTES = 20L * 1024 * 1024

        /** The launch Cloud auto-detect runs at most once per process (the floating window has its own view model). */
        val cloudAutoDetectStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    }
}

private data class ExecutedToolResult(
    val output: String,
    val exitCode: Int,
    val durationMs: Long,
    val status: String
)

/** The pinned chat ids of each harness on the Box host, plus the fresh-chat Phone/Cloud toggle. */
private data class RemoteChatIds(
    val openCode: Set<String>,
    val codex: Set<String>,
    val agy: Set<String>,
    val fx: Set<String>,
    val newChatBox: Boolean
)
