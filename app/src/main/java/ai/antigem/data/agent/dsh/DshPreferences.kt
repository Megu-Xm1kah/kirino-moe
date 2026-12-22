package ai.antigem.data.agent.dsh

import android.content.Context
import ai.antigem.data.box.BoxRegistry
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * dsh choices the app remembers: the model and reasoning effort for new chats. A model is "provider/model" (provider
 * ids never hold a "/", model ids may: "openrouter/deepseek/deepseek-v4-flash"). Blank = dsh's default route
 * (Settings → DeepSeek Harness → Providers).
 */
class DshPreferences(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("dsh_prefs", Context.MODE_PRIVATE)
    private val registry: BoxRegistry get() = BoxRegistry.of(appContext)

    private val _model = MutableStateFlow(prefs.getString(KEY_MODEL, "").orEmpty())
    val model: StateFlow<String> = _model.asStateFlow()

    private val _effort = MutableStateFlow(prefs.getString(KEY_EFFORT, "").orEmpty())
    /** Reasoning effort ("low", "high", "max"…); blank = the model's default. */
    val effort: StateFlow<String> = _effort.asStateFlow()

    fun setModel(id: String) {
        prefs.edit().putString(KEY_MODEL, id).apply()
        _model.value = id
    }

    fun setEffort(effort: String) {
        prefs.edit().putString(KEY_EFFORT, effort).apply()
        _effort.value = effort
    }

    // ---- remote dsh-bridge (Phase 2A: dsh runs on a Linux host, not in Termux) ----

    private val _remoteUrl = MutableStateFlow(
        registry.active.value?.dshUrl ?: prefs.getString(KEY_REMOTE_URL, "").orEmpty()
    )
    /**
     * Base URL of the active box's remote dsh-bridge, e.g. `https://xxx.instabox…/?_token=abc` (instabox-port
     * embeds its access token as a query parameter; it is sent as `Authorization: Bearer`, never in the request
     * URL — see `dshApplyAuth`) or `http://127.0.0.1:4196`. Blank = not set up.
     */
    val remoteUrl: StateFlow<String> = _remoteUrl.asStateFlow()

    private val _remoteToken = MutableStateFlow(
        registry.active.value?.dshToken ?: prefs.getString(KEY_REMOTE_TOKEN, "").orEmpty()
    )
    /** The `DSH_BRIDGE_TOKEN` the active box's remote dsh-bridge requires (sent as `Authorization: Bearer …`). */
    val remoteToken: StateFlow<String> = _remoteToken.asStateFlow()

    private val _mcpRelayEnabled = MutableStateFlow(prefs.getBoolean(KEY_MCP_RELAY, true))
    /** Whether dsh on the remote host may call this phone's MCP endpoints back over the relay WebSocket. */
    val mcpRelayEnabled: StateFlow<Boolean> = _mcpRelayEnabled.asStateFlow()

    private val _autoConnectCloud = MutableStateFlow(prefs.getBoolean(KEY_AUTO_CONNECT_CLOUD, true))
    /**
     * Whether the app may connect to the Cloud host in the background on its own (the relay WebSocket
     * and Cloud status pings). Off = stay idle until the user turns this back on.
     */
    val autoConnectCloud: StateFlow<Boolean> = _autoConnectCloud.asStateFlow()

    fun setAutoConnectCloud(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CONNECT_CLOUD, enabled).apply()
        _autoConnectCloud.value = enabled
        noteAutoConnectCloud(enabled)
    }

    // ---- remote Box (OpenCode / Codex on the same dsh-bridge host) ----

    private val _boxOpenCodeIds = MutableStateFlow(loadIdSet(KEY_BOX_OPENCODE_IDS))
    /** OpenCode chat ids pinned to the remote host (Box); every other OpenCode chat stays on this phone. */
    val boxOpenCodeIds: StateFlow<Set<String>> = _boxOpenCodeIds.asStateFlow()

    private val _boxCodexIds = MutableStateFlow(loadIdSet(KEY_BOX_CODEX_IDS))
    /** Codex chat ids pinned to the remote host (Box); every other Codex chat stays on this phone. */
    val boxCodexIds: StateFlow<Set<String>> = _boxCodexIds.asStateFlow()

    private val _boxFxIds = MutableStateFlow(loadIdSet(KEY_BOX_FX_IDS))
    /** fx chat ids pinned to the remote host (Box); every other fx chat stays on this phone. */
    val boxFxIds: StateFlow<Set<String>> = _boxFxIds.asStateFlow()

    private val _newChatBoxTarget = MutableStateFlow(prefs.getBoolean(KEY_NEW_CHAT_BOX_TARGET, false))
    /** Where a new OpenCode/Codex chat runs (the Phone/Box toggle on a fresh chat); false = this phone. */
    val newChatBoxTarget: StateFlow<Boolean> = _newChatBoxTarget.asStateFlow()

    init {
        noteRemoteConfig(_remoteUrl.value, _remoteToken.value)
        noteBoxConfig(_boxOpenCodeIds.value, _boxCodexIds.value, _boxFxIds.value)
        noteAutoConnectCloud(_autoConnectCloud.value)
    }

    // Every add/remove below re-reads the persisted sets inside boxIdsLock, so a background discovery on
    // one instance can never clobber a foreground deletion (or vice versa) made through another instance
    // whose in-memory flow is stale; flows, snapshot and persistence all move together under the lock.
    fun addBoxOpenCodeId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val codexIds = loadIdSet(KEY_BOX_CODEX_IDS)
            _boxCodexIds.value = codexIds
            val current = loadIdSet(KEY_BOX_OPENCODE_IDS)
            if (v in current) {
                _boxOpenCodeIds.value = current
                noteBoxConfig(current, codexIds)
                return
            }
            val next = current + v
            saveIdSet(KEY_BOX_OPENCODE_IDS, next)
            _boxOpenCodeIds.value = next
            noteBoxConfig(next, codexIds)
        }
    }

    fun removeBoxOpenCodeId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val codexIds = loadIdSet(KEY_BOX_CODEX_IDS)
            _boxCodexIds.value = codexIds
            val current = loadIdSet(KEY_BOX_OPENCODE_IDS)
            if (v !in current) {
                _boxOpenCodeIds.value = current
                noteBoxConfig(current, codexIds)
                return
            }
            val next = current - v
            saveIdSet(KEY_BOX_OPENCODE_IDS, next)
            _boxOpenCodeIds.value = next
            noteBoxConfig(next, codexIds)
        }
    }

    fun addBoxCodexId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val openCodeIds = loadIdSet(KEY_BOX_OPENCODE_IDS)
            _boxOpenCodeIds.value = openCodeIds
            val current = loadIdSet(KEY_BOX_CODEX_IDS)
            if (v in current) {
                _boxCodexIds.value = current
                noteBoxConfig(openCodeIds, current)
                return
            }
            val next = current + v
            saveIdSet(KEY_BOX_CODEX_IDS, next)
            _boxCodexIds.value = next
            noteBoxConfig(openCodeIds, next)
        }
    }

    fun removeBoxCodexId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val openCodeIds = loadIdSet(KEY_BOX_OPENCODE_IDS)
            _boxOpenCodeIds.value = openCodeIds
            val current = loadIdSet(KEY_BOX_CODEX_IDS)
            if (v !in current) {
                _boxCodexIds.value = current
                noteBoxConfig(openCodeIds, current)
                return
            }
            val next = current - v
            saveIdSet(KEY_BOX_CODEX_IDS, next)
            _boxCodexIds.value = next
            noteBoxConfig(openCodeIds, next)
        }
    }

    fun addBoxFxId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val openCodeIds = loadIdSet(KEY_BOX_OPENCODE_IDS)
            _boxOpenCodeIds.value = openCodeIds
            val codexIds = loadIdSet(KEY_BOX_CODEX_IDS)
            _boxCodexIds.value = codexIds
            val current = loadIdSet(KEY_BOX_FX_IDS)
            if (v in current) {
                _boxFxIds.value = current
                noteBoxConfig(openCodeIds, codexIds, current)
                return
            }
            val next = current + v
            saveIdSet(KEY_BOX_FX_IDS, next)
            _boxFxIds.value = next
            noteBoxConfig(openCodeIds, codexIds, next)
        }
    }

    fun removeBoxFxId(id: String) {
        synchronized(boxIdsLock) {
            val v = id.trim()
            if (v.isEmpty()) return
            val openCodeIds = loadIdSet(KEY_BOX_OPENCODE_IDS)
            _boxOpenCodeIds.value = openCodeIds
            val codexIds = loadIdSet(KEY_BOX_CODEX_IDS)
            _boxCodexIds.value = codexIds
            val current = loadIdSet(KEY_BOX_FX_IDS)
            if (v !in current) {
                _boxFxIds.value = current
                noteBoxConfig(openCodeIds, codexIds, current)
                return
            }
            val next = current - v
            saveIdSet(KEY_BOX_FX_IDS, next)
            _boxFxIds.value = next
            noteBoxConfig(openCodeIds, codexIds, next)
        }
    }

    fun setNewChatBoxTarget(box: Boolean) {
        prefs.edit().putBoolean(KEY_NEW_CHAT_BOX_TARGET, box).apply()
        _newChatBoxTarget.value = box
    }

    private fun loadIdSet(key: String): Set<String> =
        prefs.getString(key, "").orEmpty().split("\n").map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    private fun saveIdSet(key: String, ids: Set<String>) {
        prefs.edit().putString(key, ids.joinToString("\n")).apply()
    }

    fun setRemoteUrl(url: String) {
        val v = url.trim()
        val box = registry.active.value
        if (box != null) {
            registry.updateDshHost(box.id, v, box.dshToken)
        } else {
            prefs.edit().putString(KEY_REMOTE_URL, v).apply()
        }
        _remoteUrl.value = v
        noteRemoteConfig(v, _remoteToken.value)
    }

    fun setRemoteToken(token: String) {
        val v = token.trim()
        val box = registry.active.value
        if (box != null) {
            registry.updateDshHost(box.id, box.dshUrl, v)
        } else {
            prefs.edit().putString(KEY_REMOTE_TOKEN, v).apply()
        }
        _remoteToken.value = v
        noteRemoteConfig(_remoteUrl.value, v)
    }

    fun setMcpRelayEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_MCP_RELAY, enabled).apply()
        _mcpRelayEnabled.value = enabled
    }

    /** A remote bridge is usable only with both its URL and its token (see [DshBridgeClient]). */
    fun isRemoteConfigured(): Boolean = _remoteUrl.value.isNotBlank() && _remoteToken.value.isNotBlank()

    /** The model picker's provider chip last picked ("" = All). */
    fun pickerProvider(): String = prefs.getString(KEY_PICKER_PROVIDER, "").orEmpty()

    fun setPickerProvider(id: String) {
        prefs.edit().putString(KEY_PICKER_PROVIDER, id).apply()
    }

    /** The top tab last picked in the model picker ("all", "pinned", "custom"). */
    fun pickerTab(): String = prefs.getString(KEY_PICKER_TAB, "all").orEmpty().ifBlank { "all" }

    fun setPickerTab(tab: String) {
        prefs.edit().putString(KEY_PICKER_TAB, tab).apply()
    }

    /** Pinned model ids (`provider/model`) shown in the Pinned tab and floated to the top of their provider. */
    fun pinnedModels(): Set<String> = prefs.getStringSet(KEY_PINNED_MODELS, emptySet())?.toSet().orEmpty()

    fun togglePinnedModel(id: String): Set<String> {
        val next = pinnedModels().toMutableSet()
        if (!next.add(id)) next.remove(id)
        prefs.edit().putStringSet(KEY_PINNED_MODELS, next).apply()
        return next
    }

    companion object {
        private const val KEY_MODEL = "model"
        private const val KEY_EFFORT = "effort"
        private const val KEY_PICKER_PROVIDER = "picker_provider"
        private const val KEY_PICKER_TAB = "picker_tab"
        private const val KEY_PINNED_MODELS = "pinned_models"
        internal const val KEY_REMOTE_URL = "remote_url"
        internal const val KEY_REMOTE_TOKEN = "remote_token"
        internal const val KEY_MCP_RELAY = "mcp_relay_enabled"
        internal const val KEY_AUTO_CONNECT_CLOUD = "auto_connect_cloud"
        private const val KEY_BOX_OPENCODE_IDS = "box_opencode_ids"
        private const val KEY_BOX_CODEX_IDS = "box_codex_ids"
        private const val KEY_BOX_FX_IDS = "box_fx_ids"
        private const val KEY_NEW_CHAT_BOX_TARGET = "new_chat_box_target"

        /** Serializes every Box-id read-modify-write (all instances, flows, snapshot and persistence). */
        private val boxIdsLock = Any()

        /**
         * Process-wide snapshot of the remote URL/token, kept fresh by every instance (they all read the same
         * prefs file). [DshTranscript] builds picture URLs from it: its companion holds no prefs instance, and
         * picture loading sends no `Authorization` header, so the URL carries the token as a query parameter.
         */
        @Volatile
        private var remoteSnapshot: Pair<String, String> = "" to ""

        internal fun noteRemoteConfig(url: String, token: String) {
            remoteSnapshot = url.trim() to token.trim()
        }

        /** The last remote URL/token any [DshPreferences] instance was given ("" to "" until one is created). */
        fun remoteSnapshot(): Pair<String, String> = remoteSnapshot

        @Volatile
        private var autoConnectCloudSnapshot: Boolean? = null

        private fun noteAutoConnectCloud(enabled: Boolean) {
            autoConnectCloudSnapshot = enabled
        }

        /**
         * Auto-connect Cloud, read synchronously by background callers (the relay watcher has no prefs
         * instance): the snapshot kept fresh by every instance/setter, or the saved value when none was
         * created yet.
         */
        fun isAutoConnectCloud(context: Context): Boolean =
            autoConnectCloudSnapshot ?: context.applicationContext
                .getSharedPreferences("dsh_prefs", Context.MODE_PRIVATE)
                .getBoolean(KEY_AUTO_CONNECT_CLOUD, true)

        /** The old single-box remote slots; only migration and the empty-registry fallback read them. */
        internal fun legacyRemoteUrl(context: Context): String =
            context.applicationContext
                .getSharedPreferences("dsh_prefs", Context.MODE_PRIVATE)
                .getString(KEY_REMOTE_URL, "").orEmpty()

        internal fun legacyRemoteToken(context: Context): String =
            context.applicationContext
                .getSharedPreferences("dsh_prefs", Context.MODE_PRIVATE)
                .getString(KEY_REMOTE_TOKEN, "").orEmpty()

        private val _boxOpenCodeIdsSnapshot = MutableStateFlow<Set<String>>(emptySet())
        private val _boxCodexIdsSnapshot = MutableStateFlow<Set<String>>(emptySet())
        private val _boxFxIdsSnapshot = MutableStateFlow<Set<String>>(emptySet())

        /**
         * Process-wide Box chat ids, kept fresh by every instance (like [remoteSnapshot]): the history drawer
         * tags Box chats from these without holding a prefs instance of its own.
         */
        val boxOpenCodeIdsSnapshot: StateFlow<Set<String>> = _boxOpenCodeIdsSnapshot.asStateFlow()
        val boxCodexIdsSnapshot: StateFlow<Set<String>> = _boxCodexIdsSnapshot.asStateFlow()
        val boxFxIdsSnapshot: StateFlow<Set<String>> = _boxFxIdsSnapshot.asStateFlow()

        internal fun noteBoxConfig(openCodeIds: Set<String>, codexIds: Set<String>, fxIds: Set<String> = _boxFxIdsSnapshot.value) {
            synchronized(boxIdsLock) {
                _boxOpenCodeIdsSnapshot.value = openCodeIds
                _boxCodexIdsSnapshot.value = codexIds
                _boxFxIdsSnapshot.value = fxIds
            }
        }

        /** "provider" + "model" → "provider/model" ("" when either is missing). */
        fun join(provider: String?, model: String?): String =
            if (provider.isNullOrBlank() || model.isNullOrBlank()) "" else "$provider/$model"

        /** "provider/model" → provider. */
        fun providerOf(id: String): String = id.substringBefore('/', "")

        /** "provider/model" → model. */
        fun modelOf(id: String): String = id.substringAfter('/', id)
    }
}
