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

/** Antigravity skills, installed plugins and the Google plugins catalog. Moved out of ChatViewModel unchanged. */
class AgyPluginsManager(
    private val backendScope: CoroutineScope,
    private val agyHubClient: AgyHubClient,
    private val store: ChatSessionStore,
    private val mcpManager: AgyMcpManager
) {

    private val _currentConversation = store.currentConversation

    private fun loadMcpServers() = mcpManager.loadMcpServers()

    private val _allSkills = MutableStateFlow<List<ai.antigem.data.remote.dto.SkillDefinitionDto>>(emptyList())
    val allSkills: StateFlow<List<ai.antigem.data.remote.dto.SkillDefinitionDto>> = _allSkills.asStateFlow()

    private val _isSkillsLoading = MutableStateFlow(false)
    val isSkillsLoading: StateFlow<Boolean> = _isSkillsLoading.asStateFlow()

    private var skillsLoadJob: Job? = null

    private val _skillsFilterScope = MutableStateFlow("GLOBAL") // "GLOBAL", "WORKSPACE", "ALL"
    val skillsFilterScope: StateFlow<String> = _skillsFilterScope.asStateFlow()

    private val _installedPlugins = MutableStateFlow<List<ai.antigem.data.remote.dto.InstalledPluginDto>>(emptyList())
    val installedPlugins: StateFlow<List<ai.antigem.data.remote.dto.InstalledPluginDto>> = _installedPlugins.asStateFlow()

    private val _isInstalledPluginsLoading = MutableStateFlow(false)
    val isInstalledPluginsLoading: StateFlow<Boolean> = _isInstalledPluginsLoading.asStateFlow()

    private val _googlePluginsCatalog = MutableStateFlow<List<ai.antigem.data.remote.dto.BuildWithGooglePluginItemDto>>(emptyList())
    val googlePluginsCatalog: StateFlow<List<ai.antigem.data.remote.dto.BuildWithGooglePluginItemDto>> = _googlePluginsCatalog.asStateFlow()

    private val _isGooglePluginsLoading = MutableStateFlow(false)
    val isGooglePluginsLoading: StateFlow<Boolean> = _isGooglePluginsLoading.asStateFlow()

    private val _installingGooglePluginId = MutableStateFlow<String?>(null)
    val installingGooglePluginId: StateFlow<String?> = _installingGooglePluginId.asStateFlow()

    private val _deletingPluginId = MutableStateFlow<String?>(null)
    val deletingPluginId: StateFlow<String?> = _deletingPluginId.asStateFlow()

    private val _pluginActionStatusMessage = MutableStateFlow<String?>(null)
    val pluginActionStatusMessage: StateFlow<String?> = _pluginActionStatusMessage.asStateFlow()

    private val _pluginActionErrorMessage = MutableStateFlow<String?>(null)
    val pluginActionErrorMessage: StateFlow<String?> = _pluginActionErrorMessage.asStateFlow()

    fun clearPluginActionStatus() {
        _pluginActionStatusMessage.value = null
        _pluginActionErrorMessage.value = null
    }

    fun setSkillsFilterScope(scope: String) {
        _skillsFilterScope.value = scope
        loadAllSkills(scope)
    }

    fun loadAllSkills(scope: String = _skillsFilterScope.value) {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            skillsLoadJob?.cancel()
            _pluginActionErrorMessage.value = null
            if (!AgyLocalSkillsStore.isLocalHostAvailable()) {
                skillsLoadJob = null
                _allSkills.value = emptyList()
                _isSkillsLoading.value = false
                return
            }
            val job = backendScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                _isSkillsLoading.value = true
                try {
                    val currentWs = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path
                        ?: _currentConversation.value?.workspaceUri
                    val discovered = withContext(Dispatchers.IO) {
                        AgyLocalSkillsStore.discoverSkills(scope = scope, workspacePath = currentWs)
                    }
                    if (isActive && scope == _skillsFilterScope.value) {
                        _allSkills.value = discovered
                    }
                } catch (e: Exception) {
                    if (isActive) _pluginActionErrorMessage.value = e.message
                } finally {
                    if (skillsLoadJob === currentCoroutineContext()[Job]) {
                        _isSkillsLoading.value = false
                    }
                }
            }
            skillsLoadJob = job
            job.start()
            return
        }
        backendScope.launch {
            _isSkillsLoading.value = true
            try {
                val workspaceUris: List<String> = when (scope) {
                    "WORKSPACE", "ALL" -> {
                        val currentWs = ai.antigem.data.daemon.IdeDaemonManager.activeProject.value?.path
                            ?: _currentConversation.value?.workspaceUri
                            ?: ""
                        if (currentWs.isNotBlank()) {
                            listOf(ai.antigem.data.remote.HostFileUri.of(currentWs))
                        } else emptyList()
                    }
                    else -> emptyList() // "GLOBAL" default
                }
                val res = agyHubClient.getAllSkills(workspaceUris)
                if (res.isSuccess) {
                    var skills = res.getOrDefault(emptyList())
                    if (scope == "GLOBAL") {
                        skills = skills.filter { it.isBuiltin || it.discoveryCategory == "DISCOVERY_CATEGORY_BUILTIN" || it.discoveryCategory == "DISCOVERY_CATEGORY_GLOBAL" || it.discoveryCategory == "DISCOVERY_CATEGORY_INSTALLED" }
                    } else if (scope == "WORKSPACE") {
                        skills = skills.filter { it.discoveryCategory == "DISCOVERY_CATEGORY_WORKSPACE" || it.scope?.workspaceScope != null }
                    }
                    _allSkills.value = skills
                } else {
                    _pluginActionErrorMessage.value = L.agent.agyPluginsManager.failedToLoadSkillsValue(res.exceptionOrNull()?.message)
                }
            } catch (e: Exception) {
                _pluginActionErrorMessage.value = e.message
            } finally {
                _isSkillsLoading.value = false
            }
        }
    }

    fun loadAllInstalledPlugins() {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            backendScope.launch {
                _isInstalledPluginsLoading.value = true
                try {
                    _installedPlugins.value = if (AgyLocalSkillsStore.isLocalHostAvailable()) {
                        withContext(Dispatchers.IO) {
                            AgyLocalSkillsStore.discoverInstalledPlugins()
                        }
                    } else emptyList()
                } catch (e: Exception) {
                    Log.e("ChatViewModel", "loadAllInstalledPlugins local error: ${e.message}", e)
                } finally {
                    _isInstalledPluginsLoading.value = false
                }
            }
            return
        }
        backendScope.launch {
            _isInstalledPluginsLoading.value = true
            try {
                val res = agyHubClient.getAllPlugins()
                if (res.isSuccess) {
                    _installedPlugins.value = res.getOrDefault(emptyList())
                } else {
                    Log.w("ChatViewModel", "loadAllInstalledPlugins failed: ${res.exceptionOrNull()?.message}")
                }
            } catch (e: Exception) {
                Log.e("ChatViewModel", "loadAllInstalledPlugins error: ${e.message}", e)
            } finally {
                _isInstalledPluginsLoading.value = false
            }
        }
    }

    fun loadGooglePluginsCatalog() {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            // Do not set an error banner here: Skills & Installed Plugins load locally under ACP.
            _googlePluginsCatalog.value = emptyList()
            _isGooglePluginsLoading.value = false
            return
        }
        backendScope.launch {
            _isGooglePluginsLoading.value = true
            try {
                val res = agyHubClient.getBuildWithGooglePlugins()
                if (res.isSuccess) {
                    _googlePluginsCatalog.value = res.getOrDefault(emptyList())
                } else {
                    _pluginActionErrorMessage.value = L.agent.agyPluginsManager.failedToLoadGooglePluginsValue(res.exceptionOrNull()?.message)
                }
            } catch (e: Exception) {
                _pluginActionErrorMessage.value = e.message
            } finally {
                _isGooglePluginsLoading.value = false
            }
        }
    }

    fun installGooglePlugin(pluginId: String, pluginName: String = pluginId) {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            _pluginActionErrorMessage.value = ai.antigem.data.agent.agy.AgyHubFeatures.reason("Plugin and skill management")
            return
        }
        backendScope.launch {
            _installingGooglePluginId.value = pluginId
            _pluginActionErrorMessage.value = null
            _pluginActionStatusMessage.value = null
            try {
                val res = agyHubClient.downloadBuildWithGooglePlugin(pluginId)
                if (res.isSuccess) {
                    _pluginActionStatusMessage.value = L.agent.agyPluginsManager.successfullyInstalledPluginname(pluginName)
                    delay(400)
                    loadAllInstalledPlugins()
                    loadAllSkills()
                    loadMcpServers()
                    // the plugin's skills join (or leave) the "/" menu
                    ai.antigem.data.remote.SlashCommandsCache.refresh()
                } else {
                    _pluginActionErrorMessage.value = res.exceptionOrNull()?.message ?: L.agent.agyPluginsManager.failedToInstallPluginname(pluginName)
                }
            } catch (e: Exception) {
                _pluginActionErrorMessage.value = e.message
            } finally {
                _installingGooglePluginId.value = null
            }
        }
    }

    fun deleteInstalledPlugin(pluginId: String, pluginName: String = pluginId) {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            if (!AgyLocalSkillsStore.isLocalHostAvailable()) {
                _pluginActionErrorMessage.value = "Local plugin removal is only available on the phone host."
                return
            }
            backendScope.launch {
                _deletingPluginId.value = pluginId
                _pluginActionErrorMessage.value = null
                _pluginActionStatusMessage.value = null
                try {
                    val res = withContext(Dispatchers.IO) {
                        AgyLocalSkillsStore.deleteInstalledPlugin(pluginId)
                    }
                    if (res.isSuccess) {
                        _pluginActionStatusMessage.value = L.agent.agyPluginsManager.uninstalledPluginnameSuccessfully(pluginName)
                        loadAllInstalledPlugins()
                        loadAllSkills()
                        loadMcpServers()
                        ai.antigem.data.remote.SlashCommandsCache.refresh()
                    } else {
                        _pluginActionErrorMessage.value = res.exceptionOrNull()?.message ?: L.agent.agyPluginsManager.failedToDeletePluginname(pluginName)
                    }
                } catch (e: Exception) {
                    _pluginActionErrorMessage.value = e.message
                } finally {
                    _deletingPluginId.value = null
                }
            }
            return
        }
        backendScope.launch {
            _deletingPluginId.value = pluginId
            _pluginActionErrorMessage.value = null
            _pluginActionStatusMessage.value = null
            try {
                val res = agyHubClient.deletePlugin(pluginId)
                if (res.isSuccess) {
                    _pluginActionStatusMessage.value = L.agent.agyPluginsManager.uninstalledPluginnameSuccessfully(pluginName)
                    delay(400)
                    loadAllInstalledPlugins()
                    loadAllSkills()
                    loadMcpServers()
                    // the plugin's skills join (or leave) the "/" menu
                    ai.antigem.data.remote.SlashCommandsCache.refresh()
                } else {
                    _pluginActionErrorMessage.value = res.exceptionOrNull()?.message ?: L.agent.agyPluginsManager.failedToDeletePluginname(pluginName)
                }
            } catch (e: Exception) {
                _pluginActionErrorMessage.value = e.message
            } finally {
                _deletingPluginId.value = null
            }
        }
    }

}
