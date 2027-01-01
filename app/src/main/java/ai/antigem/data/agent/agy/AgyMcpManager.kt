package ai.antigem.data.agent.agy

import android.app.Application
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ModelQuota
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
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
import ai.antigem.data.agent.ChatSessionStore
import kotlinx.coroutines.CoroutineScope
import ai.antigem.i18n.L

/** Antigravity MCP servers and the Cascade MCP plugin marketplace. Moved out of ChatViewModel unchanged. */
class AgyMcpManager(
    private val backendScope: CoroutineScope,
    private val agyHubClient: AgyHubClient
) {

    private val _mcpServers = MutableStateFlow<List<ai.antigem.domain.model.McpServerState>>(emptyList())
    val mcpServers: StateFlow<List<ai.antigem.domain.model.McpServerState>> = _mcpServers.asStateFlow()

    private val _isMcpLoading = MutableStateFlow(false)
    val isMcpLoading: StateFlow<Boolean> = _isMcpLoading.asStateFlow()

    private val _isMcpRefreshing = MutableStateFlow(false)
    val isMcpRefreshing: StateFlow<Boolean> = _isMcpRefreshing.asStateFlow()

    private val _refreshingMcpServer = MutableStateFlow<String?>(null)
    val refreshingMcpServer: StateFlow<String?> = _refreshingMcpServer.asStateFlow()

    private val _mcpErrorMessage = MutableStateFlow<String?>(null)
    val mcpErrorMessage: StateFlow<String?> = _mcpErrorMessage.asStateFlow()

    private val _mcpStatusMessage = MutableStateFlow<String?>(null)
    val mcpStatusMessage: StateFlow<String?> = _mcpStatusMessage.asStateFlow()

    fun clearMcpStatus() {
        _mcpStatusMessage.value = null
        _mcpErrorMessage.value = null
    }

    private val _availableCascadePlugins = MutableStateFlow<List<ai.antigem.data.remote.dto.AvailableCascadePluginDto>>(emptyList())
    val availableCascadePlugins: StateFlow<List<ai.antigem.data.remote.dto.AvailableCascadePluginDto>> = _availableCascadePlugins.asStateFlow()

    private val _isCascadePluginsLoading = MutableStateFlow(false)
    val isCascadePluginsLoading: StateFlow<Boolean> = _isCascadePluginsLoading.asStateFlow()

    private val _installingCascadePluginId = MutableStateFlow<String?>(null)
    val installingCascadePluginId: StateFlow<String?> = _installingCascadePluginId.asStateFlow()

    fun loadMcpServers() {
        backendScope.launch {
            _isMcpLoading.value = true
            _mcpErrorMessage.value = null
            try {
                // ACP reads the official config when it creates or resumes a session.
                val liveList = mutableListOf<ai.antigem.domain.model.McpServerState>()
                val configRaw = requireNotNull(ai.antigem.data.daemon.IdeApiClient.getMcpConfig()) {
                    "Could not read AGY MCP configuration"
                }
                val toolsByServer = ai.antigem.data.daemon.IdeApiClient.getAgyMcpTools()
                if (!configRaw.isNullOrBlank()) {
                    try {
                        val cfgJson = org.json.JSONObject(configRaw)
                        val serversObj = cfgJson.optJSONObject("mcpServers")
                        if (serversObj != null) {
                            val keys = serversObj.keys()
                            while (keys.hasNext()) {
                                val serverName = keys.next()
                                val sObj = serversObj.optJSONObject(serverName) ?: continue
                                val disabled = sObj.optBoolean("disabled", false) || !sObj.optBoolean("enabled", true)

                                val command = sObj.optString("command", "")
                                val argsList = mutableListOf<String>()
                                sObj.optJSONArray("args")?.let { arr ->
                                    for (i in 0 until arr.length()) argsList.add(arr.optString(i))
                                }
                                val envMap = mutableMapOf<String, String>()
                                sObj.optJSONObject("env")?.let { envObj ->
                                    val envKeys = envObj.keys()
                                    while (envKeys.hasNext()) {
                                        val k = envKeys.next()
                                        envMap[k] = envObj.optString(k, "")
                                    }
                                }
                                val serverUrl = sObj.optString("serverUrl", sObj.optString("url"))
                                val headersMap = mutableMapOf<String, String>()
                                sObj.optJSONObject("headers")?.let { hObj ->
                                    val hKeys = hObj.keys()
                                    while (hKeys.hasNext()) {
                                        val k = hKeys.next()
                                        headersMap[k] = hObj.optString(k, "")
                                    }
                                }
                                val cwd = sObj.optString("cwd", "")

                                val parsedSpec = ai.antigem.domain.model.McpServerSpec(
                                    serverName = serverName,
                                    command = command,
                                    args = argsList,
                                    env = envMap,
                                    serverUrl = serverUrl,
                                    headers = headersMap,
                                    disabled = disabled,
                                    cwd = cwd
                                )

                                val serverTools = toolsByServer[serverName]
                                    ?: toolsByServer.entries.firstOrNull { it.key.equals(serverName, ignoreCase = true) }?.value
                                    ?: emptyList()
                                liveList.add(
                                        ai.antigem.domain.model.McpServerState(
                                            name = serverName,
                                            spec = parsedSpec,
                                            status = if (disabled) "DISABLED" else "CONFIGURED",
                                            tools = serverTools,
                                            isEnabled = !disabled
                                        )
                                    )
                            }
                        }
                    } catch (e: Exception) {
                        error("Malformed AGY MCP configuration")
                    }
                }

                _mcpServers.value = liveList.sortedBy { it.name.lowercase() }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "loadMcpServers error: ${e.message}", e)
                _mcpErrorMessage.value = e.message
            } finally {
                _isMcpLoading.value = false
            }
        }
    }

    fun refreshMcpServers(targetServer: String? = null) {
        backendScope.launch {
            _isMcpRefreshing.value = true
            _refreshingMcpServer.value = targetServer
            _mcpErrorMessage.value = null
            _mcpStatusMessage.value = null
            try {
                loadMcpServers()
                _mcpStatusMessage.value = "AGY reads MCP configuration when starting or resuming a session."
            } catch (e: Exception) {
                _mcpErrorMessage.value = e.message
            } finally {
                _isMcpRefreshing.value = false
                _refreshingMcpServer.value = null
            }
        }
    }

    fun toggleMcpServer(serverName: String, enabled: Boolean) {
        backendScope.launch {
            try {
                val config = readConfig()
                val server = config.getJSONObject("mcpServers").getJSONObject(serverName)
                server.put("disabled", !enabled)
                if (server.has("enabled")) server.put("enabled", enabled)
                check(ai.antigem.data.daemon.IdeApiClient.saveMcpConfig(config.toString(2)))
            } catch (e: Exception) {
                _mcpErrorMessage.value = "Could not update AGY MCP configuration"
                return@launch
            }

            // 3. Update local state with stable sort
            _mcpServers.value = _mcpServers.value.map {
                if (it.name.equals(serverName, ignoreCase = true)) {
                    val updatedSpec = it.spec?.copy(disabled = !enabled)
                    it.copy(
                        spec = updatedSpec,
                        isEnabled = enabled,
                        status = if (!enabled) "DISABLED" else it.status
                    )
                } else it
            }.sortedBy { it.name.lowercase() }
            _mcpStatusMessage.value = if (enabled) "Enabled '$serverName'" else "Disabled '$serverName'"
        }
    }

    private suspend fun readConfig(): org.json.JSONObject {
        val raw = ai.antigem.data.daemon.IdeApiClient.getMcpConfig()
            ?: error("Cannot read AGY MCP configuration")
        val config = org.json.JSONObject(raw.ifBlank { "{}" })
        check(!config.has("mcpServers") || config.optJSONObject("mcpServers") != null) {
            "Malformed AGY mcpServers"
        }
        return config
    }

    fun saveMcpServer(spec: ai.antigem.domain.model.McpServerSpec, rawJsonString: String? = null) {
        backendScope.launch {
            _isMcpLoading.value = true
            _mcpErrorMessage.value = null
            _mcpStatusMessage.value = null
            try {
                val json = readConfig()
                val serversObj = json.optJSONObject("mcpServers") ?: org.json.JSONObject().also { json.put("mcpServers", it) }

                val serverObj: org.json.JSONObject = if (!rawJsonString.isNullOrBlank()) {
                    org.json.JSONObject(rawJsonString)
                } else {
                    org.json.JSONObject().apply {
                        if (spec.serverUrl.isNotBlank()) {
                            put("serverUrl", spec.serverUrl)
                            if (spec.headers.isNotEmpty()) {
                                val hObj = org.json.JSONObject()
                                spec.headers.forEach { (k, v) -> hObj.put(k, v) }
                                put("headers", hObj)
                            }
                        } else {
                            put("command", spec.command)
                            if (spec.args.isNotEmpty()) {
                                val argsArr = org.json.JSONArray()
                                spec.args.forEach { argsArr.put(it) }
                                put("args", argsArr)
                            }
                            if (spec.cwd.isNotBlank()) {
                                put("cwd", spec.cwd)
                            }
                            val envMap = spec.env.toMutableMap()
                            // Ensure Termux stdio binaries (npx, python3, etc.) have proper loader and PATH on Android.
                            // A server runs the MCP on its own Linux: those Termux paths would break it there.
                            // the Ubuntu chroot is a plain Linux too: no Termux loader or paths there
                            if (!AuthPreferences.currentRemoteMode && !ai.antigem.data.local.chroot.ChrootManager.isActiveNow()) {
                                if (!envMap.containsKey("LD_PRELOAD")) {
                                    envMap["LD_PRELOAD"] = "/data/data/${ai.antigem.BuildConfig.APPLICATION_ID}/files/usr/lib/libtermux-exec.so"
                                }
                                if (!envMap.containsKey("PATH")) {
                                    envMap["PATH"] = "/data/data/${ai.antigem.BuildConfig.APPLICATION_ID}/files/home/.local/bin:/data/data/${ai.antigem.BuildConfig.APPLICATION_ID}/files/usr/bin:/system/bin"
                                }
                            }
                            if (envMap.isNotEmpty()) {
                                val envObj = org.json.JSONObject()
                                envMap.forEach { (k, v) -> envObj.put(k, v) }
                                put("env", envObj)
                            }
                        }
                        if (spec.disabled) {
                            put("disabled", true)
                        }
                    }
                }
                serversObj.put(spec.serverName, serverObj)

                val success = ai.antigem.data.daemon.IdeApiClient.saveMcpConfig(json.toString(2))
                if (!success) {
                    _mcpErrorMessage.value = L.agent.agyMcpManager.failedToSaveConfigurationToMcp
                } else {
                    loadMcpServers()
                    _mcpStatusMessage.value = L.agent.agyMcpManager.savedServernameTapRefreshOnThe(spec.serverName)
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "saveMcpServer error: ${e.message}", e)
                _mcpErrorMessage.value = e.message
            } finally {
                _isMcpLoading.value = false
            }
        }
    }

    fun deleteMcpServer(serverName: String) {
        backendScope.launch {
            _isMcpLoading.value = true
            _mcpErrorMessage.value = null
            _mcpStatusMessage.value = null
            try {
                val json = readConfig()
                json.getJSONObject("mcpServers").remove(serverName)
                check(ai.antigem.data.daemon.IdeApiClient.saveMcpConfig(json.toString(2)))
                loadMcpServers()
                _mcpStatusMessage.value = "Removed '$serverName'."
            } catch (e: Exception) {
                Log.e("ChatViewModel", "deleteMcpServer error: ${e.message}", e)
                _mcpErrorMessage.value = e.message
            } finally {
                _isMcpLoading.value = false
            }
        }
    }

    fun loadAvailableCascadePlugins(query: String = "") {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            _mcpErrorMessage.value = ai.antigem.data.agent.agy.AgyHubFeatures.reason("Cascade marketplace")
            return
        }
        backendScope.launch {
            _isCascadePluginsLoading.value = true
            try {
                val res = agyHubClient.getAvailableCascadePlugins(os = "linux", searchQuery = query)
                if (res.isSuccess) {
                    _availableCascadePlugins.value = res.getOrDefault(emptyList())
                } else {
                    Log.w("ChatViewModel", "loadAvailableCascadePlugins error: ${res.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "loadAvailableCascadePlugins failed: ${e.message}", e)
            } finally {
                _isCascadePluginsLoading.value = false
            }
        }
    }

    fun installCascadeMcpPlugin(plugin: ai.antigem.data.remote.dto.AvailableCascadePluginDto) {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            _mcpErrorMessage.value = ai.antigem.data.agent.agy.AgyHubFeatures.reason("Cascade marketplace")
            return
        }
        backendScope.launch {
            _installingCascadePluginId.value = plugin.id
            _mcpErrorMessage.value = null
            _mcpStatusMessage.value = null
            try {
                val res = agyHubClient.installCascadePlugin(plugin)
                if (res.isSuccess) {
                    _mcpStatusMessage.value = L.agent.agyMcpManager.installedAndActivatedTitleMcpServer(plugin.title)
                    delay(500)
                    loadMcpServers()
                } else {
                    val err = res.exceptionOrNull()?.message ?: L.agent.agyMcpManager.installationFailed
                    _mcpErrorMessage.value = L.agent.agyMcpManager.failedToInstallTitleErr(plugin.title, err)
                }
            } catch (e: Exception) {
                _mcpErrorMessage.value = L.agent.agyMcpManager.errorInstallingTitleMessage(plugin.title, e.message)
            } finally {
                _installingCascadePluginId.value = null
            }
        }
    }

}
