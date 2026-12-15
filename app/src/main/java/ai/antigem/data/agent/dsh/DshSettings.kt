package ai.antigem.data.agent.dsh

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * dsh's settings as the bridge keeps them (`/api/dsh/config`): provider keys, custom providers, MCP servers, browser
 * access, idle stop, model titles. The bridge applies them when dsh starts; a change while dsh runs makes it restart
 * on its next idle use ([restartPending]). The settings pages read and change them here; the chat backend refreshes
 * its model list through [onProvidersChanged].
 */
class DshSettings(private val scope: CoroutineScope, val client: DshBridgeClient) {

    private val _config = MutableStateFlow<DshConfig?>(null)
    /** The last config read or saved (null until the first answer). */
    val config: StateFlow<DshConfig?> = _config.asStateFlow()

    private val _error = MutableStateFlow<String?>(null)
    /** Why the config could not be read (bridge offline, dsh turned off…). */
    val error: StateFlow<String?> = _error.asStateFlow()

    private val _restartPending = MutableStateFlow(false)
    /** Saved settings wait for dsh's restart (it restarts by itself once no reply runs). */
    val restartPending: StateFlow<Boolean> = _restartPending.asStateFlow()

    private val _pluginEvents = MutableSharedFlow<JsonObject>(extraBufferCapacity = 256)
    /**
     * Plugin install / update progress from the event stream: `{type:"plugin", event: install-state | install-log |
     * update-state, requestId, phase?, step?, stream?, output?}` (live only, never replayed).
     */
    val pluginEvents: SharedFlow<JsonObject> = _pluginEvents

    /** Called after keys or providers changed (the chat's model list is read again). */
    var onProvidersChanged: () -> Unit = {}

    internal fun emitPluginEvent(item: JsonObject) {
        _pluginEvents.tryEmit(item)
    }

    internal fun setRestartPending(pending: Boolean) {
        _restartPending.value = pending
    }

    /** Reads the config again. */
    fun refresh() {
        scope.launch { load() }
    }

    suspend fun load(): DshConfig? {
        return client.config()
            .onSuccess { _config.value = it; _error.value = null }
            .onFailure { _error.value = it.message }
            .getOrNull()
    }

    /** Saves [patch] (see [DshBridgeClient.saveConfig]); [onDone] (main thread) gets the error, or null when saved. */
    fun save(patch: JsonObject, onDone: (String?) -> Unit = {}) {
        scope.launch {
            val err = saveNow(patch).exceptionOrNull()?.message
            withContext(Dispatchers.Main) { onDone(err) }
        }
    }

    suspend fun saveNow(patch: JsonObject): Result<DshConfigSaved> {
        val r = client.saveConfig(patch)
        r.onSuccess { saved ->
            _config.value = saved.config
            _restartPending.value = saved.restartPending
            if (patch.containsKey("keys") || patch.containsKey("custom_providers") || patch.containsKey("provider")) onProvidersChanged()
        }
        return r
    }

    /** Sets (or with a blank [value] deletes) the key in environment variable [env]. */
    fun setKey(env: String, value: String, onDone: (String?) -> Unit = {}) =
        save(buildJsonObject { put("keys", buildJsonObject { put(env, value.trim()) }) }, onDone)

    /**
     * Saves the whole custom provider list; [keys] are the keys typed for some of them (provider id → key; blank keeps
     * the saved one). A provider removed from the list loses its key on the bridge.
     */
    fun saveCustomProviders(list: List<DshCustomProvider>, keys: Map<String, String> = emptyMap(), onDone: (String?) -> Unit = {}) {
        val envs = _config.value?.custom_key_envs.orEmpty()
        val typed = keys.filterValues { it.isNotBlank() }
        save(buildJsonObject {
            put("custom_providers", JsonArray(list.map { DshJson.encodeToJsonElement(DshCustomProvider.serializer(), it) }))
            if (typed.isNotEmpty()) put("keys", buildJsonObject {
                typed.forEach { (id, key) -> put(envs[id] ?: customKeyEnv(id), key.trim()) }
            })
        }, onDone)
    }

    /** Deletes the saved key of custom provider [id] (it then gets a placeholder: fine for local servers). */
    fun clearCustomKey(id: String, onDone: (String?) -> Unit = {}) =
        setKey(_config.value?.custom_key_envs?.get(id) ?: customKeyEnv(id), "", onDone)

    /** Saves the whole MCP server list. */
    fun saveMcp(list: List<DshMcpServer>, onDone: (String?) -> Unit = {}) =
        save(buildJsonObject { put("mcp", JsonArray(list.map { DshJson.encodeToJsonElement(DshMcpServer.serializer(), it) })) }, onDone)

    /** dsh's default route (used when it starts, and for chats started in the browser). */
    fun setDefaultModel(provider: String, model: String, effort: String?, onDone: (String?) -> Unit = {}) =
        save(buildJsonObject {
            put("provider", provider); put("model", model)
            effort?.let { put("reasoning_effort", it) }
        }, onDone)

    fun setMaxTokens(n: Int, onDone: (String?) -> Unit = {}) = save(buildJsonObject { put("max_tokens", n) }, onDone)

    fun setModelTitles(on: Boolean, onDone: (String?) -> Unit = {}) = save(buildJsonObject { put("model_titles", on) }, onDone)

    /** 0 = keep dsh running. */
    fun setIdleStopMinutes(minutes: Int, onDone: (String?) -> Unit = {}) = save(buildJsonObject { put("idle_stop_minutes", minutes) }, onDone)

    /** Browser access on / off (dsh restarts with its web UI on its next idle use). */
    fun setWeb(on: Boolean, onDone: (String?) -> Unit = {}) = save(buildJsonObject { put("web", on) }, onDone)

    companion object {
        /** The variable a custom provider's key reaches dsh through (the bridge's customKeyEnv). */
        fun customKeyEnv(id: String) = "ANTIGEM_DSH_KEY_" + id.uppercase().replace('-', '_')

        /** A free custom provider id from its name: lowercase letters, digits and - (up to 32, starting with a letter). */
        fun customIdFor(name: String, taken: Set<String>): String {
            val base = name.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')
                .let { if (it.isEmpty() || !it[0].isLetter()) "p-$it".trimEnd('-') else it }.take(28).trimEnd('-')
                .ifBlank { "custom" }
            if (base !in taken) return base
            var i = 2
            while ("$base-$i" in taken) i++
            return "$base-$i"
        }

        val THINKING_LEVELS = listOf("off", "minimal", "low", "medium", "high", "xhigh", "max")
    }
}
