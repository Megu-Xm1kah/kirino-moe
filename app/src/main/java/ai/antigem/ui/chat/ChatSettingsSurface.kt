package ai.antigem.ui.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.ui.settings.SettingsDialog
import kotlinx.coroutines.launch

/**
 * The Settings surface of the chat, moved out of ChatScreen so the giant composable carries none of
 * its 145 arguments or their state. The few values ChatScreen still owns come in as parameters.
 */
@Composable
internal fun ChatSettingsSurface(
    vm: ChatViewModel,
    visible: Boolean,
    initialSection: ai.antigem.ui.settings.SettingsSection?,
    agyStatus: ai.antigem.ui.agents.AgentStatusEntry?,
    claudeSettingsDeps: ai.antigem.ui.claude.ClaudeSettingsDeps,
    settingsPages: ChatSettingsPages,
    onDismiss: () -> Unit,
    onOpenTerminal: () -> Unit,
    onInstallLocalTools: () -> Unit,
    onOpenNetworkInspector: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val agyAuthInfo by vm.agyAuthInfo.collectAsState()
    val agyUsage by vm.quotaSummary.collectAsState()
    val agyBridgeHttpUrl by vm.agyBridgeHttpUrl.collectAsState(initial = AuthPreferences.currentBridgeHttpUrl)
    val agyHubUrl by vm.agyHubUrl.collectAsState(initial = AuthPreferences.currentHubUrl)
    val allSkills by vm.allSkills.collectAsState()
    val availableCascadePlugins by vm.availableCascadePlugins.collectAsState()
    val availableModels by vm.availableModels.collectAsState()
    val chatFontScale by vm.chatFontScale.collectAsState(initial = 1.0f)
    val chatHeaderItems by vm.chatHeaderItems.collectAsState()
    val chatHeaderHidden by vm.chatHeaderHidden.collectAsState()
    val chatHeaderLabels by vm.chatHeaderLabels.collectAsState()
    val commandAutoExecutionPolicy by vm.commandAutoExecutionPolicy.collectAsState(initial = "CASCADE_COMMANDS_AUTO_EXECUTION_EAGER")
    val commandSandboxEnabled by vm.commandSandboxEnabled.collectAsState(initial = false)
    val contextWindowLimit by vm.contextWindowLimit.collectAsState()
    val defaultApprovalScope by vm.defaultApprovalScope.collectAsState(initial = "PERMISSION_SCOPE_ONCE")
    val deletingPluginId by vm.deletingPluginId.collectAsState()
    val enabledAgents by vm.enabledAgents.collectAsState()
    val enabledModelIds by vm.enabledModelIds.collectAsState()
    val isServerOnline by vm.isServerOnline.collectAsState()
    val isBridgeOnline by vm.isBridgeOnline.collectAsState()
    val floatingSwitcherAutoCollapseSec by vm.floatingSwitcherAutoCollapseSec.collectAsState()
    val floatingSwitcherHandleIcon by vm.floatingSwitcherHandleIcon.collectAsState()
    val floatingSwitcherItems by vm.floatingSwitcherItems.collectAsState()
    val switcherDocked by vm.switcherDocked.collectAsState()
    val floatingSwitcherOrientation by vm.floatingSwitcherOrientation.collectAsState()
    val globalSecuritySettings by vm.globalSecuritySettings.collectAsState()
    val globalSettingsError by vm.globalSettingsError.collectAsState()
    val googlePluginsCatalog by vm.googlePluginsCatalog.collectAsState()
    val groupConsecutiveTools by vm.groupConsecutiveTools.collectAsState()
    val groupAgentSteps by vm.groupAgentSteps.collectAsState()
    val groupStepsMin by vm.groupStepsMin.collectAsState()
    val installedPlugins by vm.installedPlugins.collectAsState()
    val installingCascadePluginId by vm.installingCascadePluginId.collectAsState()
    val installingGooglePluginId by vm.installingGooglePluginId.collectAsState()
    val isApplyingAgents by vm.isApplyingAgents.collectAsState()
    val isCascadePluginsLoading by vm.isCascadePluginsLoading.collectAsState()
    val isDevModeEnabled by vm.isDevModeEnabled.collectAsState()
    val isFloatingDiagnosticsEnabled by vm.isFloatingDiagnosticsEnabled.collectAsState()
    val isFloatingNetworkInspectorEnabled by vm.isFloatingNetworkInspectorEnabled.collectAsState()
    val isGlobalSettingsLoading by vm.isGlobalSettingsLoading.collectAsState()
    val isGooglePluginsLoading by vm.isGooglePluginsLoading.collectAsState()
    val isInstalledPluginsLoading by vm.isInstalledPluginsLoading.collectAsState()
    val isLocalToolsEnabled by vm.isLocalToolsEnabled.collectAsState(initial = false)
    val isLocalToolsInstalled by vm.isLocalToolsInstalled.collectAsState(initial = false)
    val isMcpLoading by vm.isMcpLoading.collectAsState()
    val isMcpRefreshing by vm.isMcpRefreshing.collectAsState()
    val isNetworkInspectorEnabled by vm.isNetworkInspectorEnabled.collectAsState()
    val isProjectsLoading by vm.isProjectsLoading.collectAsState()
    val isSkillsLoading by vm.isSkillsLoading.collectAsState()
    val mcpErrorMessage by vm.mcpErrorMessage.collectAsState()
    val mcpServers by vm.mcpServers.collectAsState()
    val mcpStatusMessage by vm.mcpStatusMessage.collectAsState()
    val pluginActionErrorMessage by vm.pluginActionErrorMessage.collectAsState()
    val pluginActionStatusMessage by vm.pluginActionStatusMessage.collectAsState()
    val projectId by vm.projectId.collectAsState()
    val projectsList by vm.projectsList.collectAsState()
    val quotas by vm.quotas.collectAsState()
    val refreshingMcpServer by vm.refreshingMcpServer.collectAsState()
    val requireApprovalForFileEdits by vm.requireApprovalForFileEdits.collectAsState(initial = false)
    val showMessageStats by vm.showMessageStats.collectAsState()
    val skillsFilterScope by vm.skillsFilterScope.collectAsState()
    val sshHost by vm.termuxSshHost.collectAsState(initial = "127.0.0.1")
    val sshPass by vm.termuxSshPass.collectAsState(initial = "root")
    val sshPort by vm.termuxSshPort.collectAsState(initial = 8022)
    val sshUser by vm.termuxSshUser.collectAsState(initial = "root")
    val summaryModelIdPref by vm.summaryModelIdPref.collectAsState()
    val terminalBufferSize by vm.terminalBufferSize.collectAsState(initial = 20000)
    val terminalCursorStyle by vm.terminalCursorStyle.collectAsState(initial = "BAR")
    val terminalFontSize by vm.terminalFontSize.collectAsState(initial = 14)
    val terminalTheme by vm.terminalTheme.collectAsState(initial = "DEFAULT")
    val themeMode by vm.themeMode.collectAsState(initial = vm.authPreferences.getThemeModeSync())
    val tier by vm.tier.collectAsState()
    val useSshTerminal by vm.useSshTerminal.collectAsState(initial = false)
    val userEmail by vm.userEmail.collectAsState()

    val navigator = ai.antigem.ui.settings.rememberSettingsNavigator()
    ai.antigem.ui.settings.SettingsPageHost(visible) {
            SettingsDialog(
                deps = ai.antigem.ui.settings.SettingsDeps(
                    userEmail = userEmail,
                    projectId = projectId,
                    tier = tier,
                    availableModels = availableModels,
                    enabledModelIds = enabledModelIds,
                    quotas = quotas,
                    contextWindowLimit = contextWindowLimit,
                    summaryModelId = summaryModelIdPref,
                    isDevModeEnabled = isDevModeEnabled,
                    chatFontScale = chatFontScale,
                    themeMode = themeMode,
                    agyHubUrl = agyHubUrl,
                    agyBridgeHttpUrl = agyBridgeHttpUrl,
                    isServerOnline = isServerOnline == true,
                    isBridgeOnline = isBridgeOnline == true,
                    useSshTerminal = useSshTerminal,
                    sshHost = sshHost,
                    sshPort = sshPort,
                    sshUser = sshUser,
                    sshPass = sshPass,
                    terminalFontSize = terminalFontSize,
                    terminalCursorStyle = terminalCursorStyle,
                    terminalBufferSize = terminalBufferSize,
                    terminalTheme = terminalTheme,
                    isLocalToolsEnabled = isLocalToolsEnabled,
                    isLocalToolsInstalled = isLocalToolsInstalled,
                    onLogout = {
                    vm.logout()
                    },
                    agyStatus = agyStatus,
                    agyAuth = agyAuthInfo,
                    agyUsage = agyUsage,
                    onRefreshAgyUsage = { vm.agyBackend.refreshQuotas(showToastFeedback = true) },
                    agyAuthBusy = vm.isAuthBusy.collectAsState().value,
                    onAgySignIn = { vm.loginToAgyHub() },
                    onAgySignOut = { vm.logoutFromAgyHub() },
                    onAgyCancelSignIn = { vm.cancelAgyLogin() },
                    onToggleModelEnabled = { modelId, isEnabled ->
                    vm.setModelEnabled(modelId, isEnabled)
                    },
                    onEnableAllModels = {
                    vm.enableAllModels()
                    },
                    onRefreshQuotas = {
                    vm.refreshQuotas(force = true, showToastFeedback = true)
                    },
                    onSetContextWindowLimit = { vm.setContextWindowLimit(it) },
                    onSetSummaryModelId = { vm.setSummaryModelId(it) },
                    onSetChatFontScale = { vm.setChatFontScale(it) },
                    onApplyAppFontScale = { scale ->
                    vm.setAppFontScale(scale)
                    ai.antigem.theme.AppFontScale.restart(context)
                    },
                    onSetThemeMode = { vm.setThemeMode(it) },
                    onSaveServerUrls = { hub, bridge -> vm.saveServerUrls(hub, bridge) },
                    onSaveTerminalPreferences = { size, cursor, buf, thm -> vm.saveTerminalPreferences(size, cursor, buf, thm) },
                    onToggleDevMode = { vm.setDevModeEnabled(it) },
                    onToggleUseSshTerminal = { vm.setUseSshTerminal(it) },
                    onSaveSshSettings = { h, p, u, pass -> vm.saveSshSettings(h, p, u, pass) },
                    onToggleLocalTools = { vm.setLocalToolsEnabled(it) },
                    onInstallLocalTools = onInstallLocalTools,
                    onOpenLocalTerminal = onOpenTerminal,
                    onResetLocalTools = {
                    LocalEnvironmentManager.launchReset(context) {
                        vm.setLocalToolsEnabled(false)
                        scope.launch { vm.authPreferences.setLocalToolsInstalled(false) }
                    }
                    },
                    mcpServers = mcpServers,
                    isMcpLoading = isMcpLoading,
                    isMcpRefreshing = isMcpRefreshing,
                    refreshingMcpServer = refreshingMcpServer,
                    mcpErrorMessage = mcpErrorMessage,
                    mcpStatusMessage = mcpStatusMessage,
                    onClearMcpStatus = { vm.clearMcpStatus() },
                    onRefreshMcpServers = { vm.refreshMcpServers() },
                    onRefreshMcpServer = { name -> vm.refreshMcpServers(name) },
                    onToggleMcpServer = { name, enabled -> vm.toggleMcpServer(name, enabled) },
                    onSaveMcpServer = { spec, rawJson -> vm.saveMcpServer(spec, rawJson) },
                    onDeleteMcpServer = { name -> vm.deleteMcpServer(name) },
                    availableCascadePlugins = availableCascadePlugins,
                    isCascadePluginsLoading = isCascadePluginsLoading,
                    installingCascadePluginId = installingCascadePluginId,
                    onSearchCascadePlugins = { q -> vm.loadAvailableCascadePlugins(q) },
                    onInstallCascadePlugin = { p -> vm.installCascadeMcpPlugin(p) },
                    allSkills = allSkills,
                    isSkillsLoading = isSkillsLoading,
                    skillsFilterScope = skillsFilterScope,
                    onSetSkillsFilterScope = { s -> vm.setSkillsFilterScope(s) },
                    onRefreshSkills = { vm.loadAllSkills() },
                    installedPlugins = installedPlugins,
                    isInstalledPluginsLoading = isInstalledPluginsLoading,
                    onRefreshInstalledPlugins = { vm.loadAllInstalledPlugins() },
                    googlePluginsCatalog = googlePluginsCatalog,
                    isGooglePluginsLoading = isGooglePluginsLoading,
                    installingGooglePluginId = installingGooglePluginId,
                    deletingPluginId = deletingPluginId,
                    onRefreshGooglePlugins = { vm.loadGooglePluginsCatalog() },
                    onInstallGooglePlugin = { id, name -> vm.installGooglePlugin(id, name) },
                    onDeletePlugin = { id, name -> vm.deleteInstalledPlugin(id, name) },
                    pluginActionStatusMessage = pluginActionStatusMessage,
                    pluginActionErrorMessage = pluginActionErrorMessage,
                    onClearPluginStatus = { vm.clearPluginActionStatus() },
                    switcherDocked = switcherDocked,
                    floatingSwitcherOrientation = floatingSwitcherOrientation,
                    floatingSwitcherItems = floatingSwitcherItems,
                    floatingSwitcherAutoCollapseSec = floatingSwitcherAutoCollapseSec,
                    onSetSwitcherDocked = { vm.setSwitcherDocked(it) },
                    onSetFloatingSwitcherOrientation = { vm.setFloatingSwitcherOrientation(it) },
                    floatingSwitcherHandleIcon = floatingSwitcherHandleIcon,
                    onSetFloatingSwitcherHandleIcon = { vm.setFloatingSwitcherHandleIcon(it) },
                    onSetFloatingSwitcherItems = { vm.setFloatingSwitcherItems(it) },
                    onSetFloatingSwitcherAutoCollapseSec = { vm.setFloatingSwitcherAutoCollapseSec(it) },
                    onResetFloatingSwitcherPosition = { vm.resetFloatingSwitcherPosition() },
                    chatHeaderItems = chatHeaderItems,
                    onSetChatHeaderItems = { vm.setChatHeaderItems(it) },
                    chatHeaderHidden = chatHeaderHidden,
                    onSetChatHeaderHidden = { vm.setChatHeaderHidden(it) },
                    chatHeaderLabels = chatHeaderLabels,
                    onSetChatHeaderLabels = { vm.setChatHeaderLabels(it) },
                    commandAutoExecutionPolicy = commandAutoExecutionPolicy,
                    commandSandboxEnabled = commandSandboxEnabled,
                    requireApprovalForFileEdits = requireApprovalForFileEdits,
                    defaultApprovalScope = defaultApprovalScope,
                    globalSecuritySettings = globalSecuritySettings,
                    globalSettingsError = globalSettingsError,
                    isGlobalSettingsLoading = isGlobalSettingsLoading,
                    projectsList = projectsList,
                    isProjectsLoading = isProjectsLoading,
                    onSetGlobalArtifactReviewMode = { vm.updateGlobalArtifactReviewMode(it) },
                    onSetGlobalSecurityPreset = { autoExec, fileAccess -> vm.updateGlobalSecurityPreset(autoExec, fileAccess) },
                    onSetGlobalCustomTerminalPolicy = { vm.updateGlobalCustomTerminalPolicy(it) },
                    onSetGlobalCustomFileAccessPolicy = { vm.updateGlobalCustomFileAccessPolicy(it) },
                    onSetGlobalTerminalSandbox = { vm.updateGlobalTerminalSandbox(it) },
                    onSetProjectInheritGlobal = { vm.setProjectInheritGlobal(it) },
                    onSetProjectPreset = { proj, autoExec, fileAccess -> vm.updateProjectPreset(proj, autoExec, fileAccess) },
                    onRefreshSecurityAndProjects = { vm.loadSecurityAndProjectSettings() },
                    onSetCommandAutoExecutionPolicy = { vm.setCommandAutoExecutionPolicy(it) },
                    onSetCommandSandboxEnabled = { vm.setCommandSandboxEnabled(it) },
                    onSetRequireApprovalForFileEdits = { vm.setRequireApprovalForFileEdits(it) },
                    onSetDefaultApprovalScope = { vm.setDefaultApprovalScope(it) },
                    onAddPermissionRule = { action, pattern, decision -> vm.addGlobalPermissionGrant(action, pattern, decision) },
                    onRemovePermissionRule = { rawRule -> vm.removeGlobalPermissionGrant(rawRule) },
                    onChangePermissionRuleDecision = { rawRule, newDecision -> vm.changeGlobalPermissionGrantDecision(rawRule, newDecision) },
                    groupConsecutiveTools = groupConsecutiveTools,
                    onToggleGroupConsecutiveTools = { vm.setGroupConsecutiveTools(it) },
                    groupAgentSteps = groupAgentSteps,
                    onToggleGroupAgentSteps = { vm.setGroupAgentSteps(it) },
                    groupStepsMin = groupStepsMin,
                    onSetGroupStepsMin = { vm.setGroupStepsMin(it) },
                    showMessageStats = showMessageStats,
                    onToggleShowMessageStats = { vm.setShowMessageStats(it) },
                    isFloatingDiagnosticsEnabled = isFloatingDiagnosticsEnabled,
                    onToggleFloatingDiagnostics = { vm.setFloatingDiagnosticsEnabled(it) },
                    isNetworkInspectorEnabled = isNetworkInspectorEnabled,
                    onToggleNetworkInspector = { vm.setNetworkInspectorEnabled(it) },
                    isFloatingNetworkInspectorEnabled = isFloatingNetworkInspectorEnabled,
                    onToggleFloatingNetworkInspector = { vm.setFloatingNetworkInspectorEnabled(it) },
                    onOpenNetworkInspector = onOpenNetworkInspector,
                    claude = claudeSettingsDeps,
                    initialClaudePage = settingsPages.claude,
                    openCode = vm.openCodeBackend,
                    initialOpenCodePage = settingsPages.openCode,
                    codex = vm.codexBackend,
                    initialCodexPage = settingsPages.codex,
                    dsh = vm.dshBackend,
                    initialDshPage = ai.antigem.ui.dsh.DshScreen.settingsPage,
                    initialSection = initialSection,
                    enabledAgents = enabledAgents,
                    isApplyingAgents = isApplyingAgents,
                    onApplyAgents = { vm.applyAgents(it) },
                    onOpenProject = { project ->
                        IdeDaemonManager.setActiveProject(project)
                        vm.onProjectChanged(project.path)
                    },
                    onDismiss = onDismiss
                ),
                navigator = navigator
            )
    }
}
