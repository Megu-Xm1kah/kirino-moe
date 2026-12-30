package ai.antigem.ui.settings

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.theme.pageWallpaper
import ai.antigem.theme.chatPartBackground
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import ai.antigem.ui.components.bouncyVerticalScroll
import ai.antigem.ui.components.ClaudeAccent
import ai.antigem.ui.components.mergedIntoRow
import ai.antigem.ui.components.toggleRowSemantics
import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import ai.antigem.theme.isAppInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ModelQuota
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.theme.*
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.antigem.BuildConfig
import ai.antigem.data.updater.AppUpdateManager
import ai.antigem.data.updater.AppUpdateInfo
import ai.antigem.companion.chat.LocalOpenCompanion
import ai.antigem.ui.updater.AppUpdateDialog
import ai.antigem.data.local.LocalServerManager
import ai.antigem.data.local.LocalServerStatus
import ai.antigem.data.local.StoragePaths
import ai.antigem.ui.agents.AgentMark
import android.app.DownloadManager
import android.widget.Toast
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import android.util.Log
import ai.antigem.data.admin.AntiGemDeviceAdminReceiver
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipFile
import org.json.JSONObject
import org.json.JSONArray
import ai.antigem.data.daemon.ProjectItem
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.daemon.IdeApiClient
import ai.antigem.data.remote.McpToolRegistry.McpEndpoint
import ai.antigem.i18n.L
import ai.antigem.ui.settings.search.searchTarget
import ai.antigem.ui.settings.search.SearchableSetting
import ai.antigem.ui.settings.search.searchableSetting
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.talkBackFocusMark

/**
 * The Settings pages. A new entry is found by Settings search on its own (title and subtitle). A new ROW on any page is
 * found only when tagged where it is written: `SearchableSetting(SettingsSection.X, L.a.b.title, hint = …) { Row(…) }` or
 * `Modifier.searchableSetting(…)` (see ui/settings/search/SettingsSearchApi.kt and the top of AGENTS.md).
 */
enum class SettingsSection(private val titleText: () -> String, private val subtitleText: () -> String) {
    MAIN({ L.settings.dialog.settingsPreferences }, { L.settings.dialog.configureYourAntigemExperience }),
    THEMES({ L.common.themes }, { L.settings.dialog.lightAndDarkModeAndThe }),
    LANGUAGE({ L.common.language }, { L.settings.dialog.theAppsLanguageYourOwnTranslations }),
    /** The texts of one language (which one: the dialog's languageTextsId). */
    LANGUAGE_TEXTS({ L.settings.dialog.languageTexts }, { L.settings.dialog.everyTextOfTheAppWith }),
    APPEARANCE({ L.settings.dialog.appearance }, { L.settings.dialog.appearanceSubtitle }),
    HOME_SCREEN({ L.settings.dialog.homeScreen }, { L.settings.dialog.widgetsShortcutsToChatsAndPages }),
    FILE_PICKER({ L.settings.dialog.filesInOtherApps }, { L.settings.dialog.antigemsAndUbuntusHomeFoldersIn }),
    STEM_RENDERING({ L.settings.dialog.stemDiagrams }, { L.settings.dialog.chemistryGraphsGeometrySimulations }),
    SERVERS({ L.settings.dialog.whereAgentsRun }, { L.settings.dialog.thisPhoneAntigemOrUbuntuChroot }),
    CONNECT_PC({ L.settings.dialog.connectToPc }, { L.settings.dialog.useTheAgentsOnYourPc }),
    SLASH_COMMANDS({ L.settings.dialog.slashCommands }, { L.settings.dialog.yourOwnCommandsAndWhatThey }),
    MCP({ L.settings.dialog.mcpServers }, { L.settings.dialog.modelContextProtocolToolsIntegrations }),
    SKILLS_PLUGINS({ L.settings.dialog.skillsPlugins }, { L.settings.dialog.agentCapabilitiesGooglePluginsAnd }),
    TERMINAL({ L.common.terminal }, { L.settings.dialog.fontCursorAndColorsAndSsh }),
    UBUNTU_CHROOT({ L.common.ubuntuChroot }, { L.settings.dialog.statusMountsSharedFoldersStoragePackages }),
    /** Not a page: shown in place of a Termux-only page while the Ubuntu chroot is the phone's runtime. */
    TERMUX_ONLY({ L.settings.dialog.termuxOnly }, { L.settings.dialog.worksWithTheTermuxEnvironment }),
    BACKUPS({ L.settings.dialog.backupsRestore }, { L.settings.dialog.backUpTheLinuxEnvironmentAgent }),
    DATA_PROTECTION({ L.settings.dialog.dataLossProtection }, { L.settings.dialog.uninstallShieldAppInfoClearData }),
    PROJECT_CHECKPOINTS({ L.settings.dialog.projectCheckpoints }, { L.settings.dialog.goBackToBeforeAnyChat }),
    COMMANDS({ L.settings.dialog.commandsPermissions }, { L.settings.dialog.autoRunPolicySandboxModeAnd }),
    ANTIGRAVITY({ L.common.antigravity }, { L.settings.dialog.accountCliMcpServersSkillsPlugins }),
    AGY_CLI({ L.common.accountCli }, { L.settings.dialog.googleSignInAgyVersionAnd }),
    AGY_CLOUD({ L.settings.dialog.cloudAgents }, { L.settings.dialog.antigravityChatsOnAGoogleCloud }),
    AGY_VOICE({ L.settings.dialog.voiceCalls }, { L.settings.dialog.theVoiceCallTileAndShortcut }),
    CLAUDE({ L.common.claudeCode }, { L.settings.dialog.accountModelsPermissionsMcpPluginsMemory }),
    /** One Claude Code page (which one: the dialog's claudePage); not a page of its own for Jarvis. */
    CLAUDE_PAGE({ L.common.claudeCode }, { L.settings.dialog.accountModelsPermissionsMcpPluginsMemory }),
    OPENCODE({ "OpenCode" }, { L.settings.dialog.cliProvidersCustomOpenaiCompatible }),
    /** One OpenCode page (which one: the dialog's openCodePage). */
    OPENCODE_PAGE({ "OpenCode" }, { L.settings.dialog.cliProvidersEndpointsMcpApprovals }),
    CODEX({ L.common.codex }, { L.settings.dialog.accountCliUsageLimitsPermissionsMcp }),
    /** One Codex page (which one: the dialog's codexPage). */
    CODEX_PAGE({ L.common.codex }, { L.settings.dialog.accountCliUsageLimitsPermissionsMcp }),
    LOCAL({ L.common.onDevice }, { L.settings.dialog.modelsOnThisPhonesGpuChat }),
    DSH({ L.common.deepseekHarness }, { L.settings.dialog.installProvidersAndKeysMcpServers }),
    /** One DeepSeek Harness page (which one: the dialog's dshPage). */
    DSH_PAGE({ L.common.deepseekHarness }, { L.settings.dialog.installProvidersAndKeysMcpServers }),
    /** The bridge's unified provider registry and the ACP harnesses it knows. */
    UNIFIED_REGISTRY({ L.settings.dialog.providersHarnesses }, { L.settings.dialog.providersHarnessesSubtitle }),
    AGENTS({ L.settings.dialog.agents }, { L.settings.dialog.runAntigravityClaudeCodeOpencodeCodex }),
    GLOBAL_CONTEXT({ L.settings.dialog.globalContext }, { L.settings.dialog.whatEveryChatIsToldAbout }),
    AGENT_MEMORY({ L.settings.dialog.agentMemoryHistory }, { L.settings.dialog.memoriesEveryAgentKeepsAcrossChats }),
    AGENT_HISTORY({ L.settings.dialog.savedChats }, { L.settings.dialog.theChatHistoryTheAgentsCan }),
    TEAMS({ L.common.teams }, { L.settings.dialog.aiMembersAndTeamsNotificationsQuiet }),
    MEMBERS({ L.teams.team.members }, { L.settings.dialog.membersSubtitle }),
    DIAGNOSTICS({ L.settings.dialog.diagnosticsPerformance }, { L.settings.dialog.liveNetworkConnectionsActiveStreams }),
    GITHUB({ "GitHub" }, { L.settings.dialog.signInWithTheGithubCli }),
    ADB_CONNECT({ L.settings.dialog.adbConnect }, { L.settings.dialog.shellAccessToThisPhoneThrough }),
    ANDROID_DEV({ L.settings.dialog.androidDevelopment }, { L.settings.dialog.buildKotlinComposeFlutterAndReact }),
    TERMUX_SUPPORT({ L.settings.dialog.termuxSupport }, { L.settings.dialog.termuxApiAndTheX11Desktop }),
    TERMUX_API({ "Termux:API" }, { L.settings.dialog.howTermuxApiCommandsAreHandled }),
    X11_DESKTOP({ L.settings.dialog.x11Desktop }, { L.settings.dialog.linuxDesktopAppsWithTermuxX11 }),
    /** Unlocked by tapping the version in About 7 times (ai.antigem.data.debug.DeveloperOptions). */
    DEVELOPER({ L.settings.developer.title }, { L.settings.developer.subtitle }),
    DEV_LOGS({ L.settings.developer.logsTitle }, { L.settings.developer.logsSubtitle }),
    DEV_RUNTIME({ L.settings.developer.runtimeTitle }, { L.settings.developer.runtimeSubtitle }),
    TROUBLESHOOT({ L.settings.dialog.troubleshoot }, { L.settings.dialog.troubleshootSubtitle }),
    CHANGELOG({ L.settings.dialog.whatsNew }, { L.settings.dialog.everyAntigemVersionAndWhatChanged }),
    ABOUT({ L.settings.dialog.aboutInfo }, { L.settings.dialog.appVersionPackageDetailsAndBridge });
    val title: String get() = titleText()
    val subtitle: String get() = subtitleText()

    /** Where Back goes from this section. */
    val parent: SettingsSection get() = when (this) {
        AGY_CLI, AGY_CLOUD, AGY_VOICE, MCP, SKILLS_PLUGINS, COMMANDS -> ANTIGRAVITY
        CLAUDE_PAGE -> CLAUDE
        OPENCODE_PAGE -> OPENCODE
        CODEX_PAGE -> CODEX
        DSH_PAGE -> DSH
        TERMUX_API -> TERMUX_SUPPORT
        // with the Ubuntu chroot the X11 row is on the main page (Termux Support is Termux-only there)
        X11_DESKTOP -> if (chrootRunsPhone()) MAIN else TERMUX_SUPPORT
        UBUNTU_CHROOT -> SERVERS
        GLOBAL_CONTEXT, AGENT_MEMORY -> AGENTS
        AGENT_HISTORY -> AGENT_MEMORY
        CHANGELOG -> ABOUT
        LANGUAGE_TEXTS -> LANGUAGE
        DIAGNOSTICS, DEV_LOGS, DEV_RUNTIME -> DEVELOPER
        else -> MAIN
    }
}

/**
 * Pages that run the Termux environment's own tools (Termux:API, backups, the GitHub CLI). Android development
 * and the X11 desktop work in the Ubuntu chroot too (they install into it), so they are not here.
 */
private val TERMUX_ONLY_SECTIONS = setOf(
    SettingsSection.TERMUX_SUPPORT, SettingsSection.TERMUX_API, SettingsSection.BACKUPS, SettingsSection.GITHUB
)

/** The Ubuntu chroot is this phone's runtime (not server mode): Termux-only pages show a notice instead. */
private fun chrootRunsPhone(): Boolean =
    !ai.antigem.data.preferences.AuthPreferences.currentRemoteMode && ai.antigem.data.local.chroot.ChrootManager.isActiveNow()

/** This page is [page], or Back leads from it to [page] (a page opened from it, or from one of those). */
private fun SettingsSection.leadsBackTo(page: SettingsSection): Boolean {
    var s = this
    repeat(10) {
        if (s == page) return true
        if (s == SettingsSection.MAIN) return false
        s = s.parent
    }
    return false
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun SettingsDialog(
    deps: SettingsDeps,
    navigator: SettingsNavigator
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    // The page, its back stack, the agent sub-pages, search and the leave guard live in SettingsNavigator
    // (owned by the shell, saveable); this dialog only renders it.
    fun openSection(section: SettingsSection) = navigator.openSection(section)
    fun resetSection(section: SettingsSection) = navigator.resetSection(section)
    fun returnToSection(section: SettingsSection) = navigator.returnToSection(section)
    fun leave(go: () -> Unit) = navigator.leave(go)
    fun closeSearch() = navigator.closeSearch()
    val outerOpenCompanion = LocalOpenCompanion.current
    // Hoisted so the main list keeps its position while a sub-section is open
    val mainMenuScrollState = rememberScrollState()
    // the field (text and cursor) and the results' scroll: kept here, as the search screen goes away while a result is open
    val searchState = ai.antigem.ui.settings.search.rememberSettingsSearchState()
    // Developer options (read once): their pages only while they are on
    remember(context) { ai.antigem.data.debug.DeveloperOptions.init(context) }
    val developerOn = ai.antigem.data.debug.DeveloperOptions.enabled
    var quickStudioOpen by remember { mutableStateOf(false) }
    var quickStudioCopyPending by remember { mutableStateOf<Pair<ThemeAppearance, Map<String, Long>>?>(null) }
    // pages that can be opened now (an agent that is off has no pages)
    val searchAvailable: (SettingsSection) -> Boolean = { s ->
        when (s) {
            SettingsSection.CLAUDE, SettingsSection.CLAUDE_PAGE -> deps.claude != null && ai.antigem.domain.model.AgentKind.CLAUDE in deps.enabledAgents
            SettingsSection.OPENCODE, SettingsSection.OPENCODE_PAGE -> deps.openCode != null && ai.antigem.domain.model.AgentKind.OPENCODE in deps.enabledAgents
            SettingsSection.CODEX, SettingsSection.CODEX_PAGE -> deps.codex != null && ai.antigem.domain.model.AgentKind.CODEX in deps.enabledAgents
            SettingsSection.DSH, SettingsSection.DSH_PAGE -> deps.dsh != null && ai.antigem.domain.model.AgentKind.DSH in deps.enabledAgents
            SettingsSection.LOCAL -> ai.antigem.domain.model.AgentKind.LOCAL in deps.enabledAgents
            SettingsSection.ANTIGRAVITY, SettingsSection.AGY_CLI, SettingsSection.AGY_CLOUD, SettingsSection.AGY_VOICE,
            SettingsSection.MCP, SettingsSection.SKILLS_PLUGINS, SettingsSection.COMMANDS -> ai.antigem.domain.model.AgentKind.AGY in deps.enabledAgents
            // Developer options and the pages in it only while they are on
            SettingsSection.DEVELOPER, SettingsSection.DIAGNOSTICS, SettingsSection.DEV_LOGS, SettingsSection.DEV_RUNTIME -> developerOn
            else -> true
        }
    }
    LaunchedEffect(deps.initialSection, deps.initialClaudePage, deps.initialOpenCodePage, deps.initialCodexPage, deps.initialDshPage) {
        val destination = when {
            deps.initialOpenCodePage != null && deps.openCode != null -> {
                navigator.openCodePage = deps.initialOpenCodePage
                SettingsSection.OPENCODE_PAGE
            }
            deps.initialCodexPage != null && deps.codex != null -> {
                navigator.codexPage = deps.initialCodexPage
                SettingsSection.CODEX_PAGE
            }
            deps.initialDshPage != null && deps.dsh != null -> {
                navigator.dshPage = deps.initialDshPage
                SettingsSection.DSH_PAGE
            }
            deps.initialSection != null -> deps.initialSection
            deps.initialClaudePage != null && deps.claude != null -> {
                navigator.claudePage = deps.initialClaudePage
                SettingsSection.CLAUDE_PAGE
            }
            else -> return@LaunchedEffect
        }
        if (searchAvailable(destination)) {
            navigator.searchOpen = false
            navigator.searchReturn = null
            resetSection(destination)
        }
    }
    LaunchedEffect(deps.enabledAgents, developerOn, navigator.currentSection) {
        if (!searchAvailable(navigator.currentSection)) {
            navigator.searchOpen = false
            navigator.searchReturn = null
            resetSection(SettingsSection.MAIN)
        }
    }
    // built off the main thread when Settings opens (a few ms), again for another language or other agents
    var searchIndex by remember { mutableStateOf<ai.antigem.ui.settings.search.SettingsSearchIndex?>(null) }
    val mcpNames = deps.mcpServers.map { it.name }
    LaunchedEffect(ai.antigem.i18n.LanguageManager.currentId, ai.antigem.i18n.LanguageManager.version, deps.enabledAgents, mcpNames, deps.claude, deps.openCode, deps.codex, deps.dsh, developerOn) {
        searchIndex = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            runCatching {
                val search = ai.antigem.ui.settings.search.SettingsSearchData
                search.build(searchAvailable, search.dynamic(context, mcpNames))
            }.getOrNull()
        }
    }

    // Where agents run has edits not saved yet: every way out of it (Back, the back arrow, Done, Manage) asks first.
    // The guard lives in SettingsNavigator (see leave there); this is only its dialog.
    navigator.pendingLeave?.let {
        AlertDialog(
            onDismissRequest = { navigator.keepEditing() },
            icon = { Icon(Icons.Outlined.Info, null, tint = c.primary, modifier = Modifier.size(28.dp)) },
            title = { Text(L.settings.serversSettings.unsavedServerSettings, fontWeight = FontWeight.Bold, fontSize = 17.sp) },
            text = {
                Text(
                    L.settings.serversSettings.youHaveUnsavedChangesInThe,
                    fontSize = 13.5.sp, lineHeight = 19.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                )
            },
            confirmButton = {
                Button(
                    onClick = { navigator.keepEditing() },
                    colors = ButtonDefaults.buttonColors(containerColor = c.primary),
                    shape = RoundedCornerShape(8.dp)
                ) { Text(L.settings.serversSettings.keepEditing, fontWeight = FontWeight.Bold) }
            },
            dismissButton = {
                // leaving drops the page and its edits: the next visit shows the saved settings
                TextButton(onClick = { navigator.discardAndLeave() }) {
                    Text(L.settings.serversSettings.discardChanges, color = MaterialTheme.colorScheme.error)
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    /** Back: the system's, or the top bar's arrow (the steps live in SettingsNavigator). */
    fun goBack() = navigator.goBack(searchAvailable, deps.onDismiss)

    // The unsaved-edits guard lives only while Settings is open, as the remember it replaced did.
    DisposableEffect(Unit) {
        onDispose {
            navigator.serversUnsaved = false
            navigator.pendingLeave = null
        }
    }

    // Intercept system Back button
    BackHandler(enabled = true) { goBack() }

    // app_mcp's app_back takes the same step: the window lends it to whatever is in front
    SettingsBackGuard { goBack() }

    // app_mcp: which page the dialog shows, so app_screen, app_state and app_back can see it
    val appMcpSection = ai.antigem.data.app.AppUiState.settingsSection
    LaunchedEffect(navigator.currentSection) { appMcpSection.value = navigator.currentSection.name.lowercase() }
    DisposableEffect(Unit) {
        onDispose { if (appMcpSection.value == navigator.currentSection.name.lowercase()) appMcpSection.value = null }
    }

    // a result's page left for a page Back doesn't lead from to it (a link to another part of Settings): the way back to
    // the results ends there
    LaunchedEffect(navigator.currentSection) {
        val page = navigator.searchReturn?.page ?: return@LaunchedEffect
        // the real Back stack, not the static parent tree: a result can open a page whose parent is elsewhere
        if (navigator.currentSection != page && page !in navigator.sectionBack) navigator.searchReturn = null
    }
    // search opened anew on a result's page (its search button, not Back): a new search, from that page
    LaunchedEffect(navigator.searchOpen) {
        if (navigator.searchOpen && navigator.searchReturn?.page != null) navigator.searchReturn = null
    }

    val searchTalkBackOn = ai.antigem.ui.components.rememberTalkBackOn()
    val searchView = androidx.compose.ui.platform.LocalView.current

    /** Opens a search result: its page (and sub-page), then the row scrolls into view and flashes. */
    fun openSearchResult(e: ai.antigem.ui.settings.search.SettingsIndexEntry) {
        leave {
            // the page search was opened from, as it is now (the first result's; later results keep it)
            val from = navigator.searchReturn ?: SearchReturn(null, navigator.currentSection, navigator.claudePage, navigator.openCodePage, navigator.codexPage, navigator.dshPage)
            when (e.section) {
                SettingsSection.CLAUDE_PAGE -> e.page?.let { p -> ai.antigem.ui.claude.ClaudeSettingsPage.entries.firstOrNull { it.name == p }?.let { navigator.claudePage = it } }
                SettingsSection.OPENCODE_PAGE -> e.page?.let { p -> ai.antigem.ui.opencode.OpenCodeSettingsPage.entries.firstOrNull { it.name == p }?.let { navigator.openCodePage = it } }
                SettingsSection.CODEX_PAGE -> e.page?.let { p -> ai.antigem.ui.codex.CodexSettingsPage.entries.firstOrNull { it.name == p }?.let { navigator.codexPage = it } }
                SettingsSection.DSH_PAGE -> e.page?.let { p -> ai.antigem.ui.dsh.DshSettingsPage.entries.firstOrNull { it.name == p }?.let { navigator.dshPage = it } }
                else -> Unit
            }
            val nav = ai.antigem.ui.settings.search.SettingsSearchNav
            val isPage = e.kind == ai.antigem.ui.settings.search.SettingsIndexEntry.Kind.PAGE
            nav.target = if (isPage) null else ai.antigem.ui.settings.search.SearchTarget(e.section, e.title, System.nanoTime())
            // TalkBack: a page opened from search puts TalkBack on its title once it is shown (it reads it out, and the next
            // swipe goes into the page), or says its name if that can't be done; a row is focused once it is scrolled to
            if (isPage && searchTalkBackOn) {
                val pageTitle = e.title
                searchView.postDelayed({
                    val moved = ai.antigem.ui.components.moveTalkBackFocus(searchView, ai.antigem.ui.settings.search.SettingsSearchNav.PAGE_TITLE_MARK)
                    @Suppress("DEPRECATION")
                    if (!moved) searchView.announceForAccessibility(pageTitle)
                }, 400)
            }
            navigator.searchOpen = false
            navigator.currentSection = e.section
            navigator.searchReturn = from.copy(page = e.section)
        }
    }
    // a target whose row never showed (a long list that only builds what is on screen) doesn't wait for ever
    val pendingTarget = ai.antigem.ui.settings.search.SettingsSearchNav.target
    LaunchedEffect(pendingTarget?.token) {
        val t = pendingTarget ?: return@LaunchedEffect
        kotlinx.coroutines.delay(4000)
        ai.antigem.ui.settings.search.SettingsSearchNav.consume(t.token)
    }

    // the Language page's lists are read ahead (once, off the main thread), so it opens complete instead of filling in
    LaunchedEffect(Unit) { ai.antigem.i18n.LanguageRepo.prewarm() }

    val isDark = isAppInDarkTheme()
    val cardBg = c.card
    val cardBorder = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f))
    // Settings chrome material: a strict no-op unless the theme has a raw "settings" component override.
    val settingsAppearance = LocalWindowTheme.current.appearance
    val settingsOverride = settingsAppearance?.componentOverride("settings")
    val settingsChromeShape = RoundedCornerShape((settingsAppearance?.componentStyle("settings")?.cornerDp ?: 0f).dp)
    val settingsChromeFill = chatPartBackground()
    val settingsChromeColor = if (settingsOverride != null) Color.Transparent else settingsChromeFill

    // every list in settings bounces at its ends like iOS instead of Android's stretch
    ai.antigem.ui.components.ProvideBouncyOverscroll {
    // the chat's wallpaper behind Settings too (Settings → Chat wallpaper); the page and its top bar then let it show
    Surface(
        modifier = Modifier
            .fillMaxSize()
            .pageWallpaper()
            .then(
                if (settingsOverride != null) Modifier.componentMaterial(
                    key = "settings",
                    shape = settingsChromeShape,
                    fallbackFill = settingsChromeFill
                ) else Modifier
            ),
        color = settingsChromeColor
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding()
                .windowInsetsPadding(WindowInsets.imeAnimationTarget)
                // under the search screen: TalkBack can't wander into the page it covers
                .then(if (navigator.searchOpen) Modifier.clearAndSetSemantics { } else Modifier)
        ) {
            // Top App Bar
            TopAppBar(
                title = {
                    // a Claude Code page names itself here (it has no header of its own)
                    val isClaudePage = navigator.currentSection == SettingsSection.CLAUDE_PAGE && deps.claude != null
                    val isOpenCodePage = navigator.currentSection == SettingsSection.OPENCODE_PAGE && deps.openCode != null
                    val isCodexPage = navigator.currentSection == SettingsSection.CODEX_PAGE && deps.codex != null
                    val isDshPage = navigator.currentSection == SettingsSection.DSH_PAGE && deps.dsh != null
                    Column {
                        Text(
                            text = if (isClaudePage) L.settings.dialog.claudeCodeTitle(navigator.claudePage.title) else if (isOpenCodePage) "OpenCode · ${navigator.openCodePage.title}"
                                else if (isCodexPage) "Codex · ${navigator.codexPage.title}" else if (isDshPage) navigator.dshPage.title else navigator.currentSection.title,
                            fontSize = 17.sp,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // TalkBack only: a page opened from search puts TalkBack here
                            modifier = if (ai.antigem.ui.components.LocalTalkBackOn.current) {
                                Modifier.talkBackFocusMark(ai.antigem.ui.settings.search.SettingsSearchNav.PAGE_TITLE_MARK)
                            } else Modifier
                        )
                        if (navigator.currentSection != SettingsSection.MAIN) {
                            Text(
                                text = if (isClaudePage) navigator.claudePage.subtitle else if (isOpenCodePage) navigator.openCodePage.subtitle
                                    else if (isCodexPage) navigator.codexPage.subtitle else if (isDshPage) navigator.dshPage.subtitle else navigator.currentSection.subtitle,
                                fontSize = 11.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(onClick = { goBack() }) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = L.common.back,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                },
                actions = {
                    // the main page has the search field itself
                    if (navigator.currentSection != SettingsSection.MAIN) {
                        IconButton(onClick = { navigator.searchOpen = true }) {
                            Icon(Icons.Outlined.Search, L.settings.search.searchSettings, tint = MaterialTheme.colorScheme.onSurface)
                        }
                    }
                    TextButton(onClick = { leave(deps.onDismiss) }) {
                        Text(
                            text = L.common.done,
                            color = c.primary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = settingsChromeColor
                )
            )

            HorizontalDivider(
                thickness = 0.8.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
            )

            // Animated Screen Content
            AnimatedContent(
                targetState = navigator.currentSection,
                transitionSpec = {
                    // back: to the page's parent, or further up (search closing onto the page it was opened from)
                    if (!initialState.leadsBackTo(targetState)) {
                        (slideInHorizontally { width -> width } + fadeIn(animationSpec = tween(220)))
                            .togetherWith(slideOutHorizontally { width -> -width / 4 } + fadeOut(animationSpec = tween(180)))
                    } else {
                        (slideInHorizontally { width -> -width / 4 } + fadeIn(animationSpec = tween(220)))
                            .togetherWith(slideOutHorizontally { width -> width } + fadeOut(animationSpec = tween(180)))
                    }
                },
                modifier = Modifier
                    .fillMaxSize()
                    .weight(1f),
                label = "SettingsSectionTransition"
            ) { section ->
                // pages that use the Termux environment's tools: a notice while the Ubuntu chroot runs this phone
                val termuxOnly = section in TERMUX_ONLY_SECTIONS && !ai.antigem.data.preferences.AuthPreferences.currentRemoteMode &&
                    ai.antigem.data.local.chroot.ChrootManager.isActiveNow()
                when (if (termuxOnly) SettingsSection.TERMUX_ONLY else section) {
                    SettingsSection.TERMUX_ONLY -> ai.antigem.ui.settings.chroot.TermuxOnlyNotice(section.title, cardBg, cardBorder,
                        note = if (section == SettingsSection.BACKUPS) L.settings.dialog.theUbuntuChrootHasItsOwn else null) {
                        openSection(SettingsSection.SERVERS)
                    }
                    SettingsSection.UBUNTU_CHROOT -> ai.antigem.ui.settings.chroot.ChrootManageScreen(
                        path = navigator.chrootManagePath,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenTerminal = {
                            deps.onOpenLocalTerminal()
                            deps.onDismiss()
                        },
                        onDeleted = {
                            navigator.chrootManagePath = null
                            returnToSection(SettingsSection.SERVERS)
                        }
                    )
                    SettingsSection.MAIN -> MainSettingsMenu(
                        themeMode = deps.themeMode,
                        isServerOnline = deps.isServerOnline,
                        isBridgeOnline = deps.isBridgeOnline,
                        useSshTerminal = deps.useSshTerminal,
                        mcpServers = deps.mcpServers,
                        isFloatingDiagnosticsEnabled = deps.isFloatingDiagnosticsEnabled,
                        isLocalToolsInstalled = deps.isLocalToolsInstalled,
                        cardBg = cardBg,
                        scrollState = mainMenuScrollState,
                        devSectionExpanded = navigator.devSectionExpanded,
                        onToggleDevSection = { navigator.devSectionExpanded = !navigator.devSectionExpanded },
                        enabledAgents = deps.enabledAgents,
                        claude = deps.claude,
                        openCode = deps.openCode,
                        codex = deps.codex,
                        dsh = deps.dsh,
                        onSearch = { navigator.searchOpen = true },
                        onOpenStudio = { quickStudioOpen = true },
                        onSetThemeMode = deps.onSetThemeMode,
                        onNavigate = { openSection(it) }
                    )

                    SettingsSection.LANGUAGE -> LanguageScreen(onOpenTexts = { navigator.languageTextsId = it; openSection(SettingsSection.LANGUAGE_TEXTS) })
                    SettingsSection.LANGUAGE_TEXTS -> LanguageTextsScreen(navigator.languageTextsId, onOpen = { navigator.languageTextsId = it })
                    SettingsSection.THEMES -> {
                        val openCompanion: (() -> Unit)? = outerOpenCompanion?.let { open ->
                            { leave { deps.onDismiss(); open() } }
                        }
                        CompositionLocalProvider(LocalOpenCompanion provides openCompanion) {
                            ThemesSubScreen(
                                themeMode = deps.themeMode,
                                cardBg = cardBg,
                                cardBorder = cardBorder,
                                onSetThemeMode = deps.onSetThemeMode,
                                extraLayoutContent = {
                                    StudioInlineLayoutSection(deps = deps, cardBg = cardBg, cardBorder = cardBorder)
                                }
                            )
                        }
                    }

                    SettingsSection.APPEARANCE -> AppearanceSubScreen(
                        chatFontScale = deps.chatFontScale,
                        switcherDocked = deps.switcherDocked,
                        floatingSwitcherOrientation = deps.floatingSwitcherOrientation,
                        floatingSwitcherItems = deps.floatingSwitcherItems,
                        floatingSwitcherAutoCollapseSec = deps.floatingSwitcherAutoCollapseSec,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSetChatFontScale = deps.onSetChatFontScale,
                        onApplyAppFontScale = deps.onApplyAppFontScale,
                        onSetSwitcherDocked = deps.onSetSwitcherDocked,
                        onSetFloatingSwitcherOrientation = deps.onSetFloatingSwitcherOrientation,
                        floatingSwitcherHandleIcon = deps.floatingSwitcherHandleIcon,
                        onSetFloatingSwitcherHandleIcon = deps.onSetFloatingSwitcherHandleIcon,
                        onSetFloatingSwitcherItems = deps.onSetFloatingSwitcherItems,
                        onSetFloatingSwitcherAutoCollapseSec = deps.onSetFloatingSwitcherAutoCollapseSec,
                        onResetFloatingSwitcherPosition = deps.onResetFloatingSwitcherPosition,
                        chatHeaderItems = deps.chatHeaderItems,
                        onSetChatHeaderItems = deps.onSetChatHeaderItems,
                        chatHeaderHidden = deps.chatHeaderHidden,
                        onSetChatHeaderHidden = deps.onSetChatHeaderHidden,
                        chatHeaderLabels = deps.chatHeaderLabels,
                        onSetChatHeaderLabels = deps.onSetChatHeaderLabels,
                        groupAgentSteps = deps.groupAgentSteps,
                        onToggleGroupAgentSteps = deps.onToggleGroupAgentSteps,
                        groupStepsMin = deps.groupStepsMin,
                        onSetGroupStepsMin = deps.onSetGroupStepsMin,
                        showMessageStats = deps.showMessageStats,
                        onToggleShowMessageStats = deps.onToggleShowMessageStats
                    )

                    // a PC in use (Connect to PC): the form would show the PC's values, so it waits for the switch back
                    SettingsSection.SERVERS -> if (ai.antigem.data.pc.PcConnect.active() != null) {
                        ai.antigem.ui.pc.PcServersNotice(cardBg, cardBorder, onOpenConnectPc = { openSection(SettingsSection.CONNECT_PC) })
                    } else ServersSubScreen(
                        currentHubUrl = deps.agyHubUrl,
                        currentBridgeUrl = deps.agyBridgeHttpUrl,
                        isServerOnline = deps.isServerOnline,
                        isBridgeOnline = deps.isBridgeOnline,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSaveServerUrls = deps.onSaveServerUrls,
                        onInstallTermux = deps.onInstallLocalTools,
                        onManageChroot = { path ->
                            leave {
                                navigator.chrootManagePath = path
                                openSection(SettingsSection.UBUNTU_CHROOT)
                            }
                        },
                        onUnsavedChanged = { navigator.serversUnsaved = it }
                    )

                    SettingsSection.CONNECT_PC -> ai.antigem.ui.pc.ConnectPcScreen(cardBg = cardBg, cardBorder = cardBorder)


                    SettingsSection.SLASH_COMMANDS -> CustomSlashCommandsScreen()

                    SettingsSection.LOCAL -> ai.antigem.ui.local.LocalAgentSettingsScreen()

                    SettingsSection.PROJECT_CHECKPOINTS -> ai.antigem.ui.checkpoint.ProjectCheckpointsScreen()

                    SettingsSection.MCP -> McpSubScreen(
                        mcpServers = deps.mcpServers,
                        isLoading = deps.isMcpLoading,
                        isRefreshing = deps.isMcpRefreshing,
                        refreshingServerName = deps.refreshingMcpServer,
                        errorMessage = deps.mcpErrorMessage,
                        statusMessage = deps.mcpStatusMessage,
                        onClearStatus = deps.onClearMcpStatus,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onRefreshAll = deps.onRefreshMcpServers,
                        onRefreshServer = deps.onRefreshMcpServer,
                        onToggleServer = deps.onToggleMcpServer,
                        onSaveServer = deps.onSaveMcpServer,
                        onDeleteServer = deps.onDeleteMcpServer,
                        availableCascadePlugins = deps.availableCascadePlugins,
                        isCascadePluginsLoading = deps.isCascadePluginsLoading,
                        installingCascadePluginId = deps.installingCascadePluginId,
                        onSearchCascadePlugins = deps.onSearchCascadePlugins,
                        onInstallCascadePlugin = deps.onInstallCascadePlugin
                    )

                    SettingsSection.SKILLS_PLUGINS -> SkillsAndPluginsSubScreen(
                        skills = deps.allSkills,
                        isSkillsLoading = deps.isSkillsLoading,
                        skillsFilterScope = deps.skillsFilterScope,
                        onSetSkillsFilterScope = deps.onSetSkillsFilterScope,
                        onRefreshSkills = deps.onRefreshSkills,
                        installedPlugins = deps.installedPlugins,
                        isInstalledPluginsLoading = deps.isInstalledPluginsLoading,
                        onRefreshInstalledPlugins = deps.onRefreshInstalledPlugins,
                        googlePlugins = deps.googlePluginsCatalog,
                        isGooglePluginsLoading = deps.isGooglePluginsLoading,
                        installingGooglePluginId = deps.installingGooglePluginId,
                        deletingPluginId = deps.deletingPluginId,
                        onRefreshGooglePlugins = deps.onRefreshGooglePlugins,
                        onInstallGooglePlugin = deps.onInstallGooglePlugin,
                        onDeletePlugin = deps.onDeletePlugin,
                        statusMessage = deps.pluginActionStatusMessage,
                        errorMessage = deps.pluginActionErrorMessage,
                        onClearStatus = deps.onClearPluginStatus,
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )


                    SettingsSection.TERMINAL -> TerminalSubScreen(
                        useSshTerminal = deps.useSshTerminal,
                        sshHost = deps.sshHost,
                        sshPort = deps.sshPort,
                        sshUser = deps.sshUser,
                        sshPass = deps.sshPass,
                        isLocalToolsEnabled = deps.isLocalToolsEnabled,
                        isLocalToolsInstalled = deps.isLocalToolsInstalled,
                        terminalFontSize = deps.terminalFontSize,
                        terminalCursorStyle = deps.terminalCursorStyle,
                        terminalBufferSize = deps.terminalBufferSize,
                        terminalTheme = deps.terminalTheme,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onToggleUseSshTerminal = deps.onToggleUseSshTerminal,
                        onSaveSshSettings = deps.onSaveSshSettings,
                        onToggleLocalTools = deps.onToggleLocalTools,
                        onInstallLocalTools = deps.onInstallLocalTools,
                        onResetLocalTools = deps.onResetLocalTools,
                        onSaveTerminalPreferences = deps.onSaveTerminalPreferences,
                        onOpenLocalTerminal = deps.onOpenLocalTerminal,
                        onOpenRuntime = { openSection(SettingsSection.SERVERS) }
                    )

                    SettingsSection.BACKUPS -> BackupsSubScreen(
                        isServerOnline = deps.isServerOnline,
                        isBridgeOnline = deps.isBridgeOnline,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onStopServer = {
                            LocalServerManager.stopServer(context)
                        }
                    )

                    SettingsSection.DATA_PROTECTION -> DataProtectionSubScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )

                    SettingsSection.COMMANDS -> CommandsSubScreen(
                        commandAutoExecutionPolicy = deps.commandAutoExecutionPolicy,
                        commandSandboxEnabled = deps.commandSandboxEnabled,
                        requireApprovalForFileEdits = deps.requireApprovalForFileEdits,
                        defaultApprovalScope = deps.defaultApprovalScope,
                        globalSecuritySettings = deps.globalSecuritySettings,
                        globalSettingsError = deps.globalSettingsError,
                        isGlobalSettingsLoading = deps.isGlobalSettingsLoading,
                        projectsList = deps.projectsList,
                        isProjectsLoading = deps.isProjectsLoading,
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onSetGlobalArtifactReviewMode = deps.onSetGlobalArtifactReviewMode,
                        onSetGlobalSecurityPreset = deps.onSetGlobalSecurityPreset,
                        onSetGlobalCustomTerminalPolicy = deps.onSetGlobalCustomTerminalPolicy,
                        onSetGlobalCustomFileAccessPolicy = deps.onSetGlobalCustomFileAccessPolicy,
                        onSetGlobalTerminalSandbox = deps.onSetGlobalTerminalSandbox,
                        onSetProjectInheritGlobal = deps.onSetProjectInheritGlobal,
                        onSetProjectPreset = deps.onSetProjectPreset,
                        onRefreshSecurityAndProjects = deps.onRefreshSecurityAndProjects,
                        onSetCommandAutoExecutionPolicy = deps.onSetCommandAutoExecutionPolicy,
                        onSetCommandSandboxEnabled = deps.onSetCommandSandboxEnabled,
                        onSetRequireApprovalForFileEdits = deps.onSetRequireApprovalForFileEdits,
                        onSetDefaultApprovalScope = deps.onSetDefaultApprovalScope,
                        onAddPermissionRule = deps.onAddPermissionRule,
                        onRemovePermissionRule = deps.onRemovePermissionRule,
                        onChangePermissionRuleDecision = deps.onChangePermissionRuleDecision
                    )

                    SettingsSection.DIAGNOSTICS -> DiagnosticsSubScreen(
                        isFloatingDiagnosticsEnabled = deps.isFloatingDiagnosticsEnabled,
                        onToggleFloatingDiagnostics = deps.onToggleFloatingDiagnostics,
                        isNetworkInspectorEnabled = deps.isNetworkInspectorEnabled,
                        onToggleNetworkInspector = deps.onToggleNetworkInspector,
                        isFloatingNetworkInspectorEnabled = deps.isFloatingNetworkInspectorEnabled,
                        onToggleFloatingNetworkInspector = deps.onToggleFloatingNetworkInspector,
                        onOpenNetworkInspector = deps.onOpenNetworkInspector,
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )

                    SettingsSection.AGENTS -> ai.antigem.ui.agents.AgentsSettingsPage(
                        enabled = deps.enabledAgents,
                        isApplying = deps.isApplyingAgents,
                        onApply = deps.onApplyAgents,
                        onOpenGlobalContext = { openSection(SettingsSection.GLOBAL_CONTEXT) },
                        onOpenAgentMemory = { openSection(SettingsSection.AGENT_MEMORY) }
                    )
                    SettingsSection.GLOBAL_CONTEXT -> GlobalContextScreen()
                    SettingsSection.AGENT_MEMORY -> AgentMemoryScreen(onOpenHistory = { openSection(SettingsSection.AGENT_HISTORY) })
                    SettingsSection.AGENT_HISTORY -> AgentHistoryScreen()
                    SettingsSection.STEM_RENDERING -> StemRenderingScreen()
                    // the same settings as Teams ⋮ → Settings (docs/teams/08-ui.md § Settings → Teams)
                    SettingsSection.TEAMS -> ai.antigem.ui.teams.TeamsSettingsContent(
                        vm = ai.antigem.ui.chat.ChatViewModelHolder.get(androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application),
                        modifier = Modifier.fillMaxSize(),
                        // Settings closes and the Teams page (the one in the page overview) opens
                        onOpenTeams = { leave { ai.antigem.ui.teams.TeamsNav.open(); deps.onDismiss() } }
                    )
                    SettingsSection.MEMBERS -> ai.antigem.ui.teams.MembersSettingsPage(
                        vm = ai.antigem.ui.chat.ChatViewModelHolder.get(androidx.compose.ui.platform.LocalContext.current.applicationContext as android.app.Application)
                    )
                    SettingsSection.ANTIGRAVITY -> AntigravitySettingsMenu(
                        mcpServers = deps.mcpServers,
                        allSkills = deps.allSkills,
                        installedPlugins = deps.installedPlugins,
                        commandAutoExecutionPolicy = deps.commandAutoExecutionPolicy,
                        cardBg = cardBg,
                        onNavigate = { openSection(it) }
                    )
                    SettingsSection.AGY_CLI -> Column(
                        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        ai.antigem.ui.agents.AgyCliCard()
                        ai.antigem.ui.agents.AgyAccountCard(deps.agyStatus, deps.agyAuth, deps.onAgySignOut, deps.onAgyCancelSignIn)
                        ai.antigem.ui.agents.AgyAccountsCard(deps.agyStatus, deps.agyAuth)
                        ai.antigem.ui.agents.AgyHubConnectionCard()
                        ai.antigem.ui.agents.AgyBrowserAccessCard()
                        ai.antigem.ui.agents.AgyStorageCard()
                    }
                    SettingsSection.AGY_CLOUD -> Column(
                        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp)
                    ) {
                        ai.antigem.ui.cloud.AgyCloudSettingsCard()
                    }
                    SettingsSection.AGY_VOICE -> Column(
                        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp)
                    ) {
                        ai.antigem.ui.voice.AgyVoiceCallSettingsCard()
                    }
                    SettingsSection.HOME_SCREEN -> Column(
                        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp)
                    ) {
                        ai.antigem.ui.homescreen.HomeScreenSettingsCard()
                    }
                    SettingsSection.FILE_PICKER -> Column(
                        Modifier.fillMaxSize().bouncyVerticalScroll(rememberScrollState()).padding(16.dp)
                    ) {
                        ai.antigem.ui.files.FilePickerSettingsCard()
                    }
                    SettingsSection.CLAUDE -> if (deps.claude != null) {
                        ai.antigem.ui.claude.ClaudeSettingsGroup(deps.claude, cardBg) { page ->
                            navigator.claudePage = page
                            openSection(SettingsSection.CLAUDE_PAGE)
                        }
                    }
                    SettingsSection.OPENCODE -> if (deps.openCode != null) {
                        ai.antigem.ui.opencode.OpenCodeSettingsGroup(deps.openCode, cardBg) { page ->
                            navigator.openCodePage = page
                            openSection(SettingsSection.OPENCODE_PAGE)
                        }
                    }
                    SettingsSection.CODEX -> if (deps.codex != null) {
                        ai.antigem.ui.codex.CodexSettingsGroup(deps.codex, cardBg) { page ->
                            navigator.codexPage = page
                            openSection(SettingsSection.CODEX_PAGE)
                        }
                    }
                    SettingsSection.CODEX_PAGE -> if (deps.codex != null) {
                        ai.antigem.ui.codex.CodexSettingsScreen(deps.codex, navigator.codexPage)
                    }
                    SettingsSection.DSH -> if (deps.dsh != null) {
                        ai.antigem.ui.dsh.DshSettingsGroup(deps.dsh, cardBg) { page ->
                            navigator.dshPage = page
                            navigator.currentSection = SettingsSection.DSH_PAGE
                        }
                    }
                    SettingsSection.DSH_PAGE -> if (deps.dsh != null) {
                        ai.antigem.ui.dsh.DshSettingsScreen(deps.dsh, navigator.dshPage)
                    }
                    SettingsSection.UNIFIED_REGISTRY -> {
                        val appContext = LocalContext.current.applicationContext
                        val registryPrefs = remember(appContext) {
                            ai.antigem.data.agent.providers.RegistryBridge(
                                appContext,
                                remote = ai.antigem.data.preferences.AuthPreferences.currentRemoteMode
                            )
                        }
                        UnifiedRegistryScreen(registryPrefs)
                    }
                    SettingsSection.OPENCODE_PAGE -> if (deps.openCode != null) {
                        ai.antigem.ui.opencode.OpenCodeSettingsScreen(deps.openCode, navigator.openCodePage)
                    }
                    SettingsSection.CLAUDE_PAGE -> if (deps.claude != null) {
                        ai.antigem.ui.claude.ClaudeSettingsScreen(deps.claude, navigator.claudePage) { returnToSection(SettingsSection.CLAUDE) }
                    }
                    SettingsSection.GITHUB -> GitHubScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenProject = { project ->
                            deps.onOpenProject(project)
                            deps.onDismiss()
                        }
                    )
                    SettingsSection.ADB_CONNECT -> AdbConnectScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )
                    SettingsSection.TERMUX_SUPPORT -> TermuxSupportMenu(
                        cardBg = cardBg,
                        onNavigate = { openSection(it) }
                    )
                    SettingsSection.TERMUX_API -> TermuxApiSubScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )
                    SettingsSection.X11_DESKTOP -> X11DesktopScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenAdbConnect = { openSection(SettingsSection.ADB_CONNECT) }
                    )
                    SettingsSection.ANDROID_DEV -> AndroidDevScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenAdbConnect = { openSection(SettingsSection.ADB_CONNECT) }
                    )
                    SettingsSection.ABOUT -> AboutSubScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onOpenChangelog = { openSection(SettingsSection.CHANGELOG) }
                    )
                    SettingsSection.CHANGELOG -> ChangelogScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder
                    )
                    SettingsSection.DEVELOPER -> DeveloperOptionsScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        hudOn = deps.isFloatingDiagnosticsEnabled,
                        onNavigate = { openSection(it) },
                        // turned off: the page is gone, back to the main list
                        onTurnedOff = { resetSection(SettingsSection.MAIN) },
                        onCloseSettings = deps.onDismiss
                    )
                    SettingsSection.DEV_LOGS -> DeveloperLogScreen(cardBg = cardBg, cardBorder = cardBorder)
                    SettingsSection.DEV_RUNTIME -> DeveloperRuntimeScreen(cardBg = cardBg, cardBorder = cardBorder)
                    SettingsSection.TROUBLESHOOT -> TroubleshootScreen(
                        cardBg = cardBg,
                        cardBorder = cardBorder,
                        onNavigate = { openSection(it) }
                    )
                }
            }
        }
        // search over the pages (they stay as they were underneath, so Back from a result finds them unchanged)
        AnimatedVisibility(
            visible = navigator.searchOpen,
            enter = fadeIn(tween(160)) + slideInVertically(tween(200)) { it / 24 },
            exit = fadeOut(tween(140)),
        ) {
            Column(
                Modifier
                    .fillMaxSize()
                    .pageWallpaper()
                    .background(settingsChromeColor)
                    .then(
                        if (settingsOverride != null) Modifier.componentMaterial(
                            key = "settings",
                            shape = settingsChromeShape,
                            fallbackFill = settingsChromeFill
                        ) else Modifier
                    )
                    // touches stop here, not on the page underneath
                    .pointerInput(Unit) { detectTapGestures { } }
                    .statusBarsPadding()
                    .navigationBarsPadding()
                    .windowInsetsPadding(WindowInsets.imeAnimationTarget)
            ) {
                ai.antigem.ui.settings.search.SettingsSearchScreen(
                    state = searchState,
                    index = searchIndex,
                    onOpen = { openSearchResult(it) },
                    onClose = { closeSearch() }
                )
            }
        }
        if (quickStudioOpen) {
            val activeTheme = ThemeManager.current
            val pendingResume = quickStudioCopyPending
            val startAppearance = pendingResume?.first ?: (activeTheme.appearance ?: ThemeAppearance())
            val startColors = pendingResume?.second ?: activeTheme.colors
            var pendingColors by remember(activeTheme.id, startColors) { mutableStateOf(startColors) }
            AppearanceEditorDialog(
                theme = activeTheme.copy(colors = startColors),
                initialAppearance = startAppearance,
                galleryDirty = pendingResume != null,
                onDismiss = {
                    quickStudioCopyPending = null
                    quickStudioOpen = false
                },
                onSaveColors = { pendingColors = it },
                themeMode = deps.themeMode,
                onSetThemeMode = deps.onSetThemeMode,
                onPickTheme = { picked ->
                    quickStudioCopyPending = null
                    ThemeManager.select(picked, switchMode = false)
                    val wantMode = if (picked.dark) "DARK" else "LIGHT"
                    if (picked.dark != ThemeManager.isDark || (deps.themeMode != "SYSTEM" && deps.themeMode != wantMode)) {
                        deps.onSetThemeMode(wantMode)
                    }
                },
                extraLayoutContent = {
                    StudioInlineLayoutSection(deps = deps, cardBg = cardBg, cardBorder = cardBorder)
                },
                onSave = { updated ->
                    val bounded = updated.bounded()
                    if (activeTheme.builtIn) {
                        quickStudioCopyPending = bounded to pendingColors
                        quickStudioOpen = false
                    } else {
                        ThemeManager.saveCustom(
                            activeTheme.copy(
                                colors = pendingColors,
                                appearance = bounded.takeUnless { it.isEmpty() }
                            )
                        )
                        quickStudioCopyPending = null
                        Toast.makeText(context, L.settings.themeAppearance.saved, Toast.LENGTH_SHORT).show()
                        quickStudioOpen = false
                    }
                }
            )
        }
        if (!quickStudioOpen) {
            quickStudioCopyPending?.let { (draftAppearance, draftColors) ->
                val base = ThemeManager.current
                AppearanceCopyDialog(
                    theme = base,
                    onDismiss = {
                        // Reopen Studio with the user's unsaved draft preserved instead of discarding it.
                        quickStudioOpen = true
                    },
                    onCreate = { name ->
                        coroutineScope.launch {
                            duplicateThemeApp(base.copy(colors = draftColors), name, draftAppearance)
                                .onSuccess { created ->
                                    quickStudioCopyPending = null
                                    ThemeManager.select(created, switchMode = false)
                                    Toast.makeText(context, L.settings.themeFonts.copyCreated, Toast.LENGTH_SHORT).show()
                                }
                                .onFailure {
                                    quickStudioOpen = true
                                    Toast.makeText(context, L.settings.themeGallery.themeDuplicateFailed, Toast.LENGTH_LONG).show()
                                }
                        }
                    }
                )
            }
        }
    }
    } // ProvideBouncyOverscroll
}

/**
 * The main settings page: rounded groups of rows (no group titles, no descriptions), like a phone's settings app.
 * Antigravity and Claude Code are one row each that open their own page.
 */
@Composable
private fun MainSettingsMenu(
    themeMode: String,
    isServerOnline: Boolean,
    isBridgeOnline: Boolean,
    useSshTerminal: Boolean,
    mcpServers: List<ai.antigem.domain.model.McpServerState>,
    isFloatingDiagnosticsEnabled: Boolean = false,
    isLocalToolsInstalled: Boolean = false,
    cardBg: Color,
    scrollState: androidx.compose.foundation.ScrollState,
    devSectionExpanded: Boolean = false,
    onToggleDevSection: () -> Unit = {},
    claude: ai.antigem.ui.claude.ClaudeSettingsDeps? = null,
    openCode: ai.antigem.data.agent.opencode.OpenCodeChatBackend? = null,
    codex: ai.antigem.data.agent.codex.CodexChatBackend? = null,
    dsh: ai.antigem.data.agent.dsh.DshChatBackend? = null,
    enabledAgents: Set<ai.antigem.domain.model.AgentKind> = setOf(ai.antigem.domain.model.AgentKind.AGY),
    onSearch: (() -> Unit)? = null,
    onOpenStudio: (() -> Unit)? = null,
    onSetThemeMode: ((String) -> Unit)? = null,
    onNavigate: (SettingsSection) -> Unit
) {
    val agyOn = ai.antigem.domain.model.AgentKind.AGY in enabledAgents
    val claudeOn = ai.antigem.domain.model.AgentKind.CLAUDE in enabledAgents
    val openCodeOn = ai.antigem.domain.model.AgentKind.OPENCODE in enabledAgents
    val openCodeState = openCode?.state?.collectAsState()?.value
    val codexOn = ai.antigem.domain.model.AgentKind.CODEX in enabledAgents
    val localOn = ai.antigem.domain.model.AgentKind.LOCAL in enabledAgents
    val codexState = codex?.state?.collectAsState()?.value
    val dshOn = ai.antigem.domain.model.AgentKind.DSH in enabledAgents
    val dshState = dsh?.state?.collectAsState()?.value
    // Each harness's own Stop (from the agents menu): its cached state can still read Ready (OpenCode is
    // Ready whenever installed), so the pill checks this before showing that state.
    val openCodeStoppedByUser = openCode?.status?.collectAsState()?.value?.stopped_by_user == true
    val codexStoppedByUser = codex?.status?.collectAsState()?.value?.stopped_by_user == true
    val dshStoppedByUser = dsh?.status?.collectAsState()?.value?.stopped_by_user == true
    val c = ai.antigem.theme.LocalWindowColors.current
    val appContext = LocalContext.current
    // Truthful harness pills: a locally stopped server — or a harness stopped on its own — must never leave
    // a stale Ready behind (DSH runs on the remote host, so a local stop does not suppress it, its own does).
    val localServerStatus by LocalServerManager.status.collectAsState()
    val localStoppedByUser by LocalServerManager.stoppedByUser.collectAsState()
    val localServerStopped = !AuthPreferences.currentRemoteMode &&
        (localServerStatus is LocalServerStatus.Stopped || localStoppedByUser)
    val mutedStatusColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f)
    val agyConnection by ai.antigem.data.remote.AgyBridgeService.instance.systemConnectionState.collectAsState()
    val (agyValue, agyColor) = when {
        localServerStopped -> L.common.stopped to mutedStatusColor
        localServerStatus is LocalServerStatus.Starting -> L.common.starting to c.warning
        agyConnection.status == ai.antigem.data.remote.SystemStatus.READY -> L.common.ready to c.success
        agyConnection.status == ai.antigem.data.remote.SystemStatus.UNAUTHENTICATED ->
            L.common.signIn to agyConnection.status.dotColor
        agyConnection.status == ai.antigem.data.remote.SystemStatus.OFFLINE ->
            L.settings.dialog.offline to agyConnection.status.dotColor
        agyConnection.status == ai.antigem.data.remote.SystemStatus.ERROR -> L.settings.dialog.offline to c.danger
        else -> L.common.starting to agyConnection.status.dotColor
    }
    val openCodeRowValue = if (localServerStopped || openCodeStoppedByUser) L.common.stopped else openCodeState?.label
    val openCodeRowColor = if (localServerStopped || openCodeStoppedByUser) mutedStatusColor else
        if (openCodeState == ai.antigem.data.agent.opencode.OpenCodeState.READY) c.success else c.warning
    val codexRowValue = if (localServerStopped || codexStoppedByUser) L.common.stopped else codexState?.label
    val codexRowColor = if (localServerStopped || codexStoppedByUser) mutedStatusColor else
        if (codexState == ai.antigem.data.agent.codex.CodexState.READY) c.success else c.warning
    val dshRowValue = if (dshStoppedByUser) L.common.stopped else dshState?.label
    val dshRowColor = if (dshStoppedByUser) mutedStatusColor else
        if (dshState == ai.antigem.data.agent.dsh.DshState.READY) c.success else c.warning
    // read again whenever the main page comes back (it leaves the composition while a page is open)
    val filePickerOn = remember { ai.antigem.data.files.AntiGemDocumentsProvider.isEnabled(appContext) }
    fun row(section: SettingsSection, icon: ImageVector, tint: Color, value: String? = null, valueColor: Color? = null) =
        SettingsRowItem(icon, tint, section.title, value, valueColor) { onNavigate(section) }

    val (serverValue, serverColor) = when {
        isServerOnline && isBridgeOnline -> L.settings.dialog.online to c.success
        isServerOnline || isBridgeOnline -> L.settings.dialog.partial to c.warning
        else -> L.settings.dialog.offline to c.danger
    }
    // Project checkpoints: off / chosen projects / all git projects
    val checkpointSettings by ai.antigem.data.checkpoint.ProjectCheckpoints.settings.collectAsState()
    LaunchedEffect(Unit) { ai.antigem.data.checkpoint.ProjectCheckpoints.refreshSettings() }
    val checkpointsRow = row(SettingsSection.PROJECT_CHECKPOINTS, Icons.Outlined.History, c.info,
        when (checkpointSettings?.mode) {
            ai.antigem.data.checkpoint.CheckpointSettings.MODE_SELECTED -> L.settings.dialog.chosenProjects
            ai.antigem.data.checkpoint.CheckpointSettings.MODE_ALL -> L.common.allProjects
            null -> null
            else -> L.common.off
        },
        if (checkpointSettings?.isOn == true) c.success else null)
    val activeMcp = mcpServers.count { it.isEnabled }
    val deviceTools = rememberDeviceToolRows(onNavigate)
    val githubRow = rememberGitHubRow(onNavigate)
    val androidDevRow = rememberAndroidDevRow(onNavigate)
    // Connect to PC: off / on / the PC in use
    val pcContext = LocalContext.current
    LaunchedEffect(Unit) { ai.antigem.data.pc.PcConnect.init(pcContext) }
    val pcEnabled by ai.antigem.data.pc.PcConnect.enabled.collectAsState()
    val pcList by ai.antigem.data.pc.PcConnect.pcs.collectAsState()
    val pcActiveId by ai.antigem.data.pc.PcConnect.activeId.collectAsState()
    val pcInUse = pcList.firstOrNull { it.id == pcActiveId }?.takeIf { pcEnabled }
    val pcRow = row(SettingsSection.CONNECT_PC, Icons.Outlined.Computer, c.accentTeal,
        when { !pcEnabled -> L.common.off; pcInUse != null -> pcInUse.name; else -> L.common.on },
        if (pcInUse != null) c.success else null)

    // STEM & diagrams: whether the render bundle is installed
    val stemContext = LocalContext.current
    remember { ai.antigem.data.render.RenderBundle.init(stemContext) }
    val stemInstalled by ai.antigem.data.render.RenderBundle.installed.collectAsState()
    val stemRow = row(SettingsSection.STEM_RENDERING, Icons.Outlined.Science, c.accentTeal,
        if (stemInstalled) L.common.installed else null, if (stemInstalled) c.success else null)

    // Claude Code's row shows the account state (signed in / plan / signed out)
    var claudeValue: String? = null
    var claudeColor: Color? = null
    var claudeStoppedByUser = false
    if (claude != null && claudeOn) {
        val status by claude.account.status.collectAsState()
        val state by claude.account.state.collectAsState()
        claudeStoppedByUser = status?.stopped_by_user == true
        LaunchedEffect(Unit) { if (status == null) claude.account.refreshStatus() }
        claudeValue = when (state) {
            ai.antigem.data.agent.claude.ClaudeStatus.READY ->
                status?.auth?.subscriptionType?.let { ai.antigem.ui.agents.claudePlanLabel(it) } ?: L.common.signedIn
            ai.antigem.data.agent.claude.ClaudeStatus.SIGNED_OUT -> L.settings.dialog.signedOut
            else -> state.label
        }
        claudeColor = state.dotColor
    }
    if ((localServerStopped || claudeStoppedByUser) && claudeOn) {
        claudeValue = L.common.stopped
        claudeColor = mutedStatusColor
    }

    // quick-status strip, and the collapsed Developer & Device section
    val runtimeName = when {
        ai.antigem.data.preferences.AuthPreferences.currentRemoteMode -> L.common.server
        ai.antigem.data.local.chroot.ChrootManager.isActiveNow() -> L.common.ubuntuChroot
        else -> "Kirino"
    }
    // the quick tile has a third of the width: Ubuntu chroot shows as Ubuntu
    val runtimeTile = when {
        ai.antigem.data.preferences.AuthPreferences.currentRemoteMode -> L.common.server
        ai.antigem.data.local.chroot.ChrootManager.isActiveNow() -> "Ubuntu"
        else -> "Kirino"
    }
    val agentsSummary = when {
        enabledAgents.size == ai.antigem.domain.model.AgentKind.entries.size -> L.settings.dialog.allAgents
        enabledAgents.size >= 3 -> L.settings.dialog.agentsCount(enabledAgents.size)
        enabledAgents.size == 2 -> ai.antigem.domain.model.AgentKind.entries.filter { it in enabledAgents }
            .joinToString(" + ") {
                when (it) {
                    ai.antigem.domain.model.AgentKind.AGY -> "AGY"
                    ai.antigem.domain.model.AgentKind.CLAUDE -> L.common.claude
                    ai.antigem.domain.model.AgentKind.OPENCODE -> "OpenCode"
                    ai.antigem.domain.model.AgentKind.CODEX -> L.common.codex
                    ai.antigem.domain.model.AgentKind.LOCAL -> L.common.onDevice
                    ai.antigem.domain.model.AgentKind.DSH -> L.common.deepseekHarness
                }
            }
        claudeOn -> L.common.claudeCode
        openCodeOn -> "OpenCode"
        codexOn -> L.common.codex
        dshOn -> L.common.deepseekHarness
        localOn -> L.common.onDevice
        else -> L.common.antigravity
    }
    val devItems = listOfNotNull(
        deviceTools.adb,
        androidDevRow,
        // Termux:API and X11, used by the Termux packages in the terminal; with the Ubuntu chroot only X11
        // works (Termux Support is Termux-only there), so its row takes the place of the menu
        if (chrootRunsPhone()) rememberX11Row(onNavigate)
        else row(SettingsSection.TERMUX_SUPPORT, Icons.Outlined.Cable, c.accentIndigo)
    )

    // Compact 2-column harness tiles + 3-way footer (All Agents / Teams / Members) inside one sleek card.
    val harnessTiles = listOfNotNull(
        if (agyOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.AGY, tint = c.info,
            title = SettingsSection.ANTIGRAVITY.title,
            subtitle = if (activeMcp > 0) "$activeMcp MCP" else null,
            value = agyValue, valueColor = agyColor) { onNavigate(SettingsSection.ANTIGRAVITY) } else null,
        if (claude != null && claudeOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.CLAUDE, tint = ClaudeAccent,
            title = SettingsSection.CLAUDE.title, value = claudeValue, valueColor = claudeColor) { onNavigate(SettingsSection.CLAUDE) } else null,
        if (openCode != null && openCodeOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.OPENCODE, tint = ai.antigem.ui.components.OpenCodeAccent,
            title = SettingsSection.OPENCODE.title, value = openCodeRowValue, valueColor = openCodeRowColor) { onNavigate(SettingsSection.OPENCODE) } else null,
        if (codex != null && codexOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.CODEX, tint = ai.antigem.ui.components.CodexAccent,
            title = SettingsSection.CODEX.title, value = codexRowValue, valueColor = codexRowColor) { onNavigate(SettingsSection.CODEX) } else null,
        if (dsh != null && dshOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.DSH, tint = ai.antigem.ui.components.DshAccent,
            title = SettingsSection.DSH.title, value = dshRowValue,
            valueColor = dshRowColor) { onNavigate(SettingsSection.DSH) } else null,
        if (localOn) AgentsAiRowData(agent = ai.antigem.domain.model.AgentKind.LOCAL, tint = ai.antigem.ui.components.LocalAccent,
            title = SettingsSection.LOCAL.title) { onNavigate(SettingsSection.LOCAL) } else null
    )

    val sections = listOf(
        SettingsSectionSpec(
            title = L.settings.dialog.appearance,
            items = listOf(
                row(SettingsSection.HOME_SCREEN, Icons.Outlined.Widgets, c.accentTeal),
                row(SettingsSection.LANGUAGE, Icons.Outlined.Translate, c.accentTeal,
                    ai.antigem.i18n.LanguageManager.currentId.let { id -> ai.antigem.i18n.LanguageManager.languages.firstOrNull { it.id == id }?.name ?: if (id == ai.antigem.i18n.LanguageManager.ENGLISH) L.settings.dialog.english else id })
            )
        ),
        SettingsSectionSpec(
            title = L.settings.dialog.workspaceRuntime,
            items = listOfNotNull(
                // where agents run (Termux, Ubuntu chroot or a server), and whether the app reaches it
                row(SettingsSection.SERVERS, Icons.Outlined.Dns, c.info,
                    runtimeName + if (serverColor == c.success) "" else " · $serverValue", serverColor),
                pcRow,
                // Cloud Desktop: a remote desktop from a cloud machine (InstaBox); opens its own Setup window
                SettingsRowItem(Icons.Outlined.Cloud, c.accentTeal, L.settings.x11Desktop.cloudDesktop, "InstaBox") {
                    appContext.startActivity(ai.antigem.ui.cloud.CloudDesktopActivity.intent(appContext))
                },
                row(SettingsSection.TERMINAL, Icons.Outlined.Terminal, c.accentIndigo,
                    if (useSshTerminal || ai.antigem.data.preferences.AuthPreferences.currentRemoteMode) "SSH" else L.settings.dialog.local),
                githubRow,
                checkpointsRow,
                row(SettingsSection.FILE_PICKER, Icons.Outlined.FolderShared, c.warning, if (filePickerOn) L.common.on else L.common.off)
            )
        ),
        SettingsSectionSpec(
            title = L.settings.dialog.extensionsTools,
            items = listOf(
                row(SettingsSection.SLASH_COMMANDS, Icons.Outlined.Bolt, c.warning),
                row(SettingsSection.UNIFIED_REGISTRY, Icons.Outlined.Hub, c.accentTeal),
                stemRow
            )
        ),
        SettingsSectionSpec(
            title = L.settings.dialog.developerDevice,
            items = devItems,
            collapsible = true,
            initiallyExpanded = false,
            collapsedSummary = "${devItems.size}",
            expanded = devSectionExpanded,
            onToggleExpanded = onToggleDevSection
        ),
        SettingsSectionSpec(
            title = L.settings.dialog.dataAbout,
            items = listOfNotNull(
                // backups are of the phone's own Linux environment, so only with it installed and not in server mode
                if (isLocalToolsInstalled && !ai.antigem.data.preferences.AuthPreferences.currentRemoteMode)
                    row(SettingsSection.BACKUPS, Icons.Outlined.Backup, c.info) else null,
                row(SettingsSection.DATA_PROTECTION, Icons.Outlined.Security, c.success),
                row(SettingsSection.TROUBLESHOOT, Icons.Outlined.HealthAndSafety, c.warning),
                row(SettingsSection.ABOUT, Icons.Outlined.Info, c.accentAlt, "v${BuildConfig.VERSION_NAME}"),
                // unlocked in About (the version, 7 taps); Diagnostics & Performance is in it
                if (ai.antigem.data.debug.DeveloperOptions.enabled) row(SettingsSection.DEVELOPER, Icons.Outlined.DeveloperMode, c.accentIndigo,
                    if (isFloatingDiagnosticsEnabled) L.settings.dialog.hudOn else null, if (isFloatingDiagnosticsEnabled) c.success else null) else null
            )
        )
    )

    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(scrollState)
            .padding(horizontal = 14.dp, vertical = 10.dp)
    ) {
        if (onSearch != null) {
            EditorialSearchBar(onSearch = onSearch)
            Spacer(Modifier.height(8.dp))
        }
        EditorialStatusStrip(
            runtimeLabel = runtimeTile,
            runtimeStatusColor = serverColor,
            agentsLabel = agentsSummary,
            themeLabel = ai.antigem.theme.ThemeManager.current.name,
            onRuntimeClick = { onNavigate(SettingsSection.SERVERS) },
            onAgentsClick = { onNavigate(SettingsSection.AGENTS) },
            onThemeClick = { onOpenStudio?.invoke() ?: onNavigate(SettingsSection.THEMES) }
        )
        Spacer(Modifier.height(8.dp))
        UnifiedStudioHeroCard(
            themeMode = themeMode,
            onOpenStudio = { onOpenStudio?.invoke() ?: onNavigate(SettingsSection.THEMES) },
            onOpenThemes = { onNavigate(SettingsSection.THEMES) },
            onOpenLayout = { onNavigate(SettingsSection.APPEARANCE) },
            onCycleMode = {
                val next = when (themeMode.uppercase(Locale.US)) {
                    "SYSTEM" -> "DARK"
                    "DARK" -> "LIGHT"
                    else -> "SYSTEM"
                }
                onSetThemeMode?.invoke(next)
            }
        )
        AgentsAiGridCard(
            harnesses = harnessTiles,
            agentsSummary = agentsSummary,
            onOpenAgents = { onNavigate(SettingsSection.AGENTS) },
            onOpenTeams = { onNavigate(SettingsSection.TEAMS) },
            onOpenMembers = { onNavigate(SettingsSection.MEMBERS) }
        )
        sections.filter { it.items.isNotEmpty() }.forEach { section ->
            if (section.collapsible) {
                Spacer(Modifier.height(12.dp))
                EditorialCollapsibleSectionCard(section)
            } else {
                EditorialSectionCard(section)
            }
        }
        Spacer(Modifier.height(14.dp))
    }
}

/** Sleek translucent search bar for the main Settings screen. */
@Composable
private fun EditorialSearchBar(onSearch: () -> Unit) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val shape = RoundedCornerShape(13.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface.copy(alpha = 0.72f))
            .border(BorderStroke(0.75.dp, c.border.copy(alpha = 0.25f)), shape)
            .clickable(onClick = onSearch)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = c.textSecondary.copy(alpha = 0.72f),
            modifier = Modifier.size(17.dp)
        )
        Spacer(Modifier.width(9.dp))
        Text(
            text = L.settings.search.searchSettings,
            fontSize = 13.5.sp,
            color = c.textSecondary.copy(alpha = 0.72f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** Compact single-row glass status strip replacing the 3 tall summary tiles. */
@Composable
private fun EditorialStatusStrip(
    runtimeLabel: String,
    runtimeStatusColor: Color,
    agentsLabel: String,
    themeLabel: String,
    onRuntimeClick: () -> Unit,
    onAgentsClick: () -> Unit,
    onThemeClick: () -> Unit
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val stripShape = RoundedCornerShape(16.dp)
    val chipShape = RoundedCornerShape(11.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(stripShape)
            .background(c.surface.copy(alpha = 0.72f))
            .border(BorderStroke(0.75.dp, c.border.copy(alpha = 0.25f)), stripShape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        // Runtime chip
        Row(
            modifier = Modifier
                .clip(chipShape)
                .clickable(onClick = onRuntimeClick)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(7.dp).clip(CircleShape).background(runtimeStatusColor))
            Spacer(Modifier.width(6.dp))
            Text(
                text = runtimeLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(Modifier.width(0.5.dp).height(16.dp).background(c.border.copy(alpha = 0.24f)))
        // Agents chip
        Row(
            modifier = Modifier
                .clip(chipShape)
                .clickable(onClick = onAgentsClick)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.SmartToy,
                contentDescription = null,
                tint = c.primary,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = agentsLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = onSurface.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(Modifier.width(0.5.dp).height(16.dp).background(c.border.copy(alpha = 0.24f)))
        // Theme chip (takes remaining width so long theme names breathe cleanly)
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(chipShape)
                .clickable(onClick = onThemeClick)
                .padding(horizontal = 9.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Palette,
                contentDescription = null,
                tint = c.accentPink,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = themeLabel,
                fontSize = 12.sp,
                fontWeight = FontWeight.Medium,
                color = onSurface.copy(alpha = 0.88f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun EditorialSectionEyebrow(title: String) {
    val c = ai.antigem.theme.LocalWindowColors.current
    Text(
        text = title.uppercase(Locale.getDefault()),
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.7.sp,
        color = c.textSecondary.copy(alpha = 0.72f),
        modifier = Modifier.padding(start = 6.dp, top = 12.dp, bottom = 5.dp)
    )
}

@Composable
private fun EditorialGroupCard(content: @Composable ColumnScope.() -> Unit) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val shape = RoundedCornerShape(15.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(c.surface.copy(alpha = 0.78f))
            .border(BorderStroke(0.75.dp, c.border.copy(alpha = 0.22f)), shape),
        content = content
    )
}

@Composable
private fun EditorialRowDivider() {
    val c = ai.antigem.theme.LocalWindowColors.current
    HorizontalDivider(
        modifier = Modifier.padding(start = 48.dp, end = 12.dp),
        thickness = 0.5.dp,
        color = c.border.copy(alpha = 0.14f)
    )
}

@Composable
private fun EditorialStatusPill(text: String, color: Color) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 8.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(5.5.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(5.dp))
        Text(
            text = text,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 130.dp)
        )
    }
}

@Composable
private fun EditorialSectionCard(section: SettingsSectionSpec) {
    Column(Modifier.fillMaxWidth()) {
        section.title?.let { EditorialSectionEyebrow(it) }
        EditorialGroupCard {
            section.items.forEachIndexed { index, item ->
                EditorialSettingsRow(item)
                if (index < section.items.lastIndex) EditorialRowDivider()
            }
        }
    }
}

@Composable
private fun EditorialCollapsibleSectionCard(section: SettingsSectionSpec) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    var localExpanded by remember { mutableStateOf(section.initiallyExpanded) }
    val expanded = section.expanded ?: localExpanded
    val toggleExpanded: () -> Unit = {
        val onToggle = section.onToggleExpanded
        if (onToggle != null) onToggle() else localExpanded = !localExpanded
    }
    val chevron by animateFloatAsState(if (expanded) 180f else 0f, label = "editorialSectionChevron")
    EditorialGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = toggleExpanded)
                .padding(start = 14.dp, end = 12.dp, top = 13.dp, bottom = 13.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = section.title.orEmpty(),
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            if (!expanded && !section.collapsedSummary.isNullOrBlank()) {
                Text(
                    text = section.collapsedSummary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = c.textSecondary.copy(alpha = 0.78f),
                    maxLines = 1,
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(c.border.copy(alpha = 0.16f))
                        .padding(horizontal = 8.dp, vertical = 2.dp)
                )
                Spacer(Modifier.width(6.dp))
            }
            Icon(
                imageVector = Icons.Filled.ExpandMore,
                contentDescription = null,
                tint = onSurface.copy(alpha = 0.42f),
                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevron }
            )
        }
        AnimatedVisibility(visible = expanded) {
            Column {
                HorizontalDivider(thickness = 0.5.dp, color = c.border.copy(alpha = 0.14f))
                section.items.forEachIndexed { index, item ->
                    EditorialSettingsRow(item)
                    if (index < section.items.lastIndex) EditorialRowDivider()
                }
            }
        }
    }
}

@Composable
private fun EditorialSettingsRow(item: SettingsRowItem) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = item.onClick)
            .heightIn(min = 42.dp)
            .padding(start = 12.dp, end = 10.dp, top = 7.dp, bottom = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(item.tint.copy(alpha = 0.13f)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = item.icon,
                contentDescription = null,
                tint = item.tint,
                modifier = Modifier.size(16.dp)
            )
        }
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                color = onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!item.subtitle.isNullOrBlank()) {
                Text(
                    text = item.subtitle,
                    fontSize = 11.sp,
                    color = c.textSecondary.copy(alpha = 0.72f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        val value = item.value
        if (!value.isNullOrBlank()) {
            Spacer(Modifier.width(8.dp))
            val valueColor = item.valueColor
            if (valueColor != null) {
                EditorialStatusPill(value, valueColor)
            } else {
                Text(
                    text = value,
                    fontSize = 11.5.sp,
                    color = c.textSecondary.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.widthIn(max = 140.dp)
                )
            }
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = onSurface.copy(alpha = 0.30f),
            modifier = Modifier.padding(start = 3.dp).size(16.dp)
        )
    }
}

/** Unified Theme & Appearance Studio hero card merging Themes + Appearance into one compact launcher. */
@Composable
private fun UnifiedStudioHeroCard(
    themeMode: String,
    onOpenStudio: () -> Unit,
    onOpenThemes: () -> Unit,
    onOpenLayout: () -> Unit,
    onCycleMode: () -> Unit
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    val active = ThemeManager.current
    val modeLabel = when (themeMode.uppercase(Locale.US)) {
        "LIGHT" -> L.settings.dialog.light
        "DARK" -> L.settings.dialog.dark
        else -> L.settings.dialog.autoSystem
    }
    EditorialGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenStudio)
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(c.primary.copy(alpha = 0.15f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(Icons.Outlined.Palette, null, tint = c.primary, modifier = Modifier.size(19.dp))
            }
            Column(Modifier.weight(1f)) {
                Text(
                    L.settings.dialog.appearance,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.primary))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.accentAlt))
                    Box(Modifier.size(8.dp).clip(CircleShape).background(c.accentPink))
                    Text(
                        "${active.name} · $modeLabel",
                        fontSize = 11.5.sp,
                        color = c.textSecondary.copy(alpha = 0.8f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Surface(
                onClick = onOpenStudio,
                shape = RoundedCornerShape(10.dp),
                color = c.primary.copy(alpha = 0.16f),
                border = BorderStroke(1.dp, c.primary.copy(alpha = 0.36f))
            ) {
                Row(
                    Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Outlined.Tune, null, tint = c.primary, modifier = Modifier.size(14.dp))
                    Text(L.settings.themeAppearance.title, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold, color = c.primary)
                }
            }
        }
        HorizontalDivider(thickness = 0.5.dp, color = c.border.copy(alpha = 0.14f))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 6.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            StudioQuickAction(
                icon = Icons.Outlined.AutoAwesome,
                label = L.common.themes,
                onClick = onOpenThemes,
                modifier = Modifier.weight(1f)
            )
            StudioQuickAction(
                icon = Icons.Outlined.DashboardCustomize,
                label = L.settings.dialog.appearance,
                onClick = onOpenLayout,
                modifier = Modifier.weight(1f)
            )
            StudioQuickAction(
                icon = Icons.Outlined.DarkMode,
                label = modeLabel,
                onClick = onCycleMode,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun StudioQuickAction(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val onSurface = MaterialTheme.colorScheme.onSurface
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(icon, null, tint = onSurface.copy(alpha = 0.68f), modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            label,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            color = onSurface.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** One row/tile of the main page's Agents & AI card. */
private class AgentsAiRowData(
    val agent: ai.antigem.domain.model.AgentKind? = null,
    val icon: ImageVector? = null,
    val tint: Color,
    val title: String,
    val subtitle: String? = null,
    val value: String? = null,
    val valueColor: Color? = null,
    val onNavigate: () -> Unit
)

/** Compact 2-column harness grid + 3-way footer (All Agents / Teams / Members). */
@Composable
private fun AgentsAiGridCard(
    harnesses: List<AgentsAiRowData>,
    agentsSummary: String,
    onOpenAgents: () -> Unit,
    onOpenTeams: () -> Unit,
    onOpenMembers: () -> Unit
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val onSurface = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth()) {
        EditorialSectionEyebrow(L.settings.dialog.agentsAi)
        EditorialGroupCard {
            Column(
                modifier = Modifier.fillMaxWidth().padding(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                harnesses.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        pair.forEach { h ->
                            Surface(
                                onClick = h.onNavigate,
                                shape = RoundedCornerShape(11.dp),
                                color = onSurface.copy(alpha = 0.045f),
                                border = BorderStroke(0.75.dp, c.border.copy(alpha = 0.16f)),
                                modifier = Modifier.weight(1f)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 9.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    if (h.agent != null) {
                                        AgentMark(h.agent, size = 20.dp)
                                    } else {
                                        Icon(h.icon ?: Icons.Outlined.SmartToy, null, tint = h.tint, modifier = Modifier.size(18.dp))
                                    }
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            h.title,
                                            fontSize = 12.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = onSurface,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val statusText = h.value ?: h.subtitle
                                        if (!statusText.isNullOrBlank()) {
                                            val dotColor = h.valueColor
                                            Row(
                                                verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                if (dotColor != null) {
                                                    Box(Modifier.size(5.5.dp).clip(CircleShape).background(dotColor))
                                                }
                                                Text(
                                                    statusText,
                                                    fontSize = 10.5.sp,
                                                    fontWeight = FontWeight.Medium,
                                                    color = dotColor ?: c.textSecondary.copy(alpha = 0.72f),
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(Modifier.weight(1f))
                    }
                }
            }
            HorizontalDivider(thickness = 0.5.dp, color = c.border.copy(alpha = 0.14f))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                StudioQuickAction(
                    icon = Icons.Outlined.SmartToy,
                    label = agentsSummary,
                    onClick = onOpenAgents,
                    modifier = Modifier.weight(1f)
                )
                StudioQuickAction(
                    icon = Icons.Outlined.Groups,
                    label = SettingsSection.TEAMS.title,
                    onClick = onOpenTeams,
                    modifier = Modifier.weight(1f)
                )
                StudioQuickAction(
                    icon = Icons.Outlined.People,
                    label = SettingsSection.MEMBERS.title,
                    onClick = onOpenMembers,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

/** Renders the Appearance layout & bars settings cleanly inside Studio's Right Sidebar Layout tab. */
@Composable
private fun StudioInlineLayoutSection(
    deps: SettingsDeps,
    cardBg: Color,
    cardBorder: BorderStroke
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TypographySettings(
            chatFontScale = deps.chatFontScale,
            onSetChatFontScale = deps.onSetChatFontScale,
            onApplyAppFontScale = deps.onApplyAppFontScale,
            groupAgentSteps = deps.groupAgentSteps,
            onToggleGroupAgentSteps = deps.onToggleGroupAgentSteps,
            groupStepsMin = deps.groupStepsMin,
            onSetGroupStepsMin = deps.onSetGroupStepsMin,
            showMessageStats = deps.showMessageStats,
            onToggleShowMessageStats = deps.onToggleShowMessageStats,
            cardBg = cardBg,
            cardBorder = cardBorder
        )
        FloatingNavigationRows()
    }
}

/** Antigravity's own page: its MCP servers, skills & plugins, and commands & permissions. */
@Composable
private fun AntigravitySettingsMenu(
    mcpServers: List<ai.antigem.domain.model.McpServerState>,
    allSkills: List<ai.antigem.data.remote.dto.SkillDefinitionDto>,
    installedPlugins: List<ai.antigem.data.remote.dto.InstalledPluginDto>,
    commandAutoExecutionPolicy: String,
    cardBg: Color,
    onNavigate: (SettingsSection) -> Unit
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val activeMcp = mcpServers.count { it.isEnabled }
    val (mcpValue, mcpColor) = when {
        mcpServers.isEmpty() -> L.settings.dialog.none to null
        activeMcp > 0 -> L.settings.dialog.countActive(activeMcp) to c.success
        else -> L.settings.dialog.allOff to c.warning
    }
    val (policyValue, policyColor) = when {
        commandAutoExecutionPolicy.contains("EAGER", ignoreCase = true) -> L.settings.dialog.autoRun to c.success
        commandAutoExecutionPolicy.contains("AUTO", ignoreCase = true) -> L.settings.dialog.smartSafety to c.accentTeal
        else -> L.common.askFirst to c.warning
    }
    // the CLI row shows the installed version (like Claude Code's Account & CLI row)
    val cli by ai.antigem.data.remote.BridgeInfo.agyCli.collectAsState()
    LaunchedEffect(Unit) { if (cli == null) ai.antigem.data.remote.BridgeInfo.refreshAgyCli() }
    val (cliValue, cliColor) = when {
        cli == null -> null to null
        cli!!.installed -> cli!!.version.ifBlank { L.common.installed } to c.success
        else -> L.common.notInstalled to c.warning
    }
    val cloudOn by ai.antigem.data.agent.agy.AgyCloud.enabled.collectAsState()
    val voiceBubbleOn by ai.antigem.data.voice.AgyVoicePreferences.bubble.collectAsState()
    SettingsSectionList(
        cardBg = cardBg,
        header = {
            SettingsSubPageHero(
                icon = Icons.Outlined.RocketLaunch, tint = c.info,
                title = SettingsSection.ANTIGRAVITY.title,
                subtitle = L.settings.dialog.accountCliMcpServersSkillsPlugins,
                badge = if (activeMcp > 0) "$activeMcp MCP" else null,
                badgeColor = if (activeMcp > 0) c.success else null,
                cardBg = cardBg
            )
        },
        sections = listOf(
            SettingsSectionSpec(
                title = L.settings.dialog.agyCliCloudVoice,
                items = listOf(
                    SettingsRowItem(Icons.Outlined.Terminal, c.info, SettingsSection.AGY_CLI.title, cliValue, cliColor) { onNavigate(SettingsSection.AGY_CLI) },
                    SettingsRowItem(Icons.Outlined.Cloud, c.info, SettingsSection.AGY_CLOUD.title,
                        if (cloudOn) L.common.on else L.common.off, if (cloudOn) c.success else null) { onNavigate(SettingsSection.AGY_CLOUD) },
                    SettingsRowItem(Icons.Outlined.HeadsetMic, c.info, SettingsSection.AGY_VOICE.title,
                        if (voiceBubbleOn) L.settings.dialog.floatingOn else null, if (voiceBubbleOn) c.success else null) { onNavigate(SettingsSection.AGY_VOICE) }
                )
            ),
            SettingsSectionSpec(
                title = L.settings.dialog.agyCapabilitiesPermissions,
                items = listOf(
                    SettingsRowItem(Icons.Outlined.Hub, c.info, SettingsSection.MCP.title, mcpValue, mcpColor) { onNavigate(SettingsSection.MCP) },
                    SettingsRowItem(Icons.Outlined.AutoAwesome, c.accentAlt, SettingsSection.SKILLS_PLUGINS.title,
                        L.settings.dialog.allskillscountSkills(allSkills.size, installedPlugins.size)) { onNavigate(SettingsSection.SKILLS_PLUGINS) },
                    SettingsRowItem(Icons.Outlined.Security, c.warning, SettingsSection.COMMANDS.title, policyValue, policyColor) { onNavigate(SettingsSection.COMMANDS) }
                )
            )
        )
    )
}

/** Settings → Termux Support: the features that work with Termux companion apps (they share AntiGem's UID). */
@Composable
private fun TermuxSupportMenu(
    cardBg: Color,
    onNavigate: (SettingsSection) -> Unit
) {
    val context = LocalContext.current
    val c = ai.antigem.theme.LocalWindowColors.current
    LaunchedEffect(Unit) {
        ai.antigem.data.x11.X11DesktopManager.init(context)
        ai.antigem.data.x11.X11DesktopManager.refresh()
    }
    val x11 by ai.antigem.data.x11.X11DesktopManager.state.collectAsState()
    val apiMode = if (ai.antigem.data.local.LocalEnvironmentManager.getTermuxApiProvider(context) ==
        ai.antigem.data.local.LocalEnvironmentManager.TERMUX_API_PROVIDER_EXTERNAL) L.settings.dialog.termuxApiApp else L.common.builtIn
    val (x11Value, x11Color) = when {
        x11.running -> L.common.running to c.success
        else -> null to null
    }
    SettingsSectionList(
        cardBg = cardBg,
        header = {
            SettingsSubPageHero(
                icon = Icons.Outlined.Cable, tint = c.accentIndigo,
                title = SettingsSection.TERMUX_SUPPORT.title,
                subtitle = L.settings.dialog.termuxApiAndTheX11Desktop,
                badge = if (x11.running) L.common.running else null,
                badgeColor = if (x11.running) c.success else null,
                cardBg = cardBg
            )
        },
        sections = listOf(
            SettingsSectionSpec(
                title = L.settings.dialog.companionApps,
                items = listOf(
                    SettingsRowItem(Icons.Outlined.Api, c.accentTeal, SettingsSection.TERMUX_API.title,
                        apiMode) { onNavigate(SettingsSection.TERMUX_API) },
                    SettingsRowItem(Icons.Outlined.DesktopWindows, c.accentIndigo, SettingsSection.X11_DESKTOP.title,
                        x11Value, x11Color) { onNavigate(SettingsSection.X11_DESKTOP) }
                )
            )
        )
    )
}

/** The X11 Desktop row of the main settings page (Ubuntu chroot mode), with whether the X server runs. */
@Composable
private fun rememberX11Row(onNavigate: (SettingsSection) -> Unit): SettingsRowItem {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ai.antigem.data.x11.X11DesktopManager.init(context)
        ai.antigem.data.x11.X11DesktopManager.refresh()
    }
    val x11 by ai.antigem.data.x11.X11DesktopManager.state.collectAsState()
    val c = ai.antigem.theme.LocalWindowColors.current
    return SettingsRowItem(Icons.Outlined.DesktopWindows, c.accentIndigo, SettingsSection.X11_DESKTOP.title,
        if (x11.running) L.common.running else null, if (x11.running) c.success else null) {
        onNavigate(SettingsSection.X11_DESKTOP)
    }
}

/** The GitHub row of the main settings page, with the sign-in state. */
@Composable
private fun rememberGitHubRow(onNavigate: (SettingsSection) -> Unit): SettingsRowItem? {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ai.antigem.data.github.GitHubManager.init(context)
        ai.antigem.data.github.GitHubManager.refreshIfStale()
    }
    val gh by ai.antigem.data.github.GitHubManager.state.collectAsState()
    val c = ai.antigem.theme.LocalWindowColors.current
    val (value, color) = when {
        gh.signedIn -> (gh.account?.login ?: L.common.signedIn) to c.success
        gh.ghInstalled == false -> L.common.notInstalled to c.warning
        gh.ghInstalled == true -> L.settings.dialog.signedOut to null
        else -> null to null
    }
    return SettingsRowItem(Icons.Outlined.AccountTree, c.accentAlt, SettingsSection.GITHUB.title, value, color) {
        onNavigate(SettingsSection.GITHUB)
    }
}

/** The Android Development row of the main settings page, with the setup state. */
@Composable
private fun rememberAndroidDevRow(onNavigate: (SettingsSection) -> Unit): SettingsRowItem? {
    // its setup (arm64 aapt2, rebuilt NDK, qemu for x86-only tools) is for arm64 phones only: hidden in the x86_64 build
    if (ai.antigem.BuildConfig.TARGET_ABI == "x86_64") return null
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ai.antigem.data.androiddev.AndroidDevManager.init(context)
        ai.antigem.data.androiddev.AndroidDevManager.refresh()
    }
    val dev by ai.antigem.data.androiddev.AndroidDevManager.state.collectAsState()
    val c = ai.antigem.theme.LocalWindowColors.current
    val (value, color) = when {
        dev.busy -> L.common.working to c.info
        dev.anyReady -> ai.antigem.data.androiddev.AndroidDevManager.Framework.entries.filter { dev.ready(it) }
            .joinToString(" · ") { when (it) {
                ai.antigem.data.androiddev.AndroidDevManager.Framework.KOTLIN -> L.settings.dialog.kotlin
                ai.antigem.data.androiddev.AndroidDevManager.Framework.FLUTTER -> L.settings.dialog.flutter
                ai.antigem.data.androiddev.AndroidDevManager.Framework.REACT_NATIVE -> "RN"
            } } to c.success
        dev.installed.any { it == ai.antigem.data.androiddev.AndroidDevManager.Component.SDK || it == ai.antigem.data.androiddev.AndroidDevManager.Component.LAUNCHER } -> L.common.partlySetUp to c.warning
        else -> null to null
    }
    return SettingsRowItem(Icons.Outlined.Android, c.success, SettingsSection.ANDROID_DEV.title, value, color) {
        onNavigate(SettingsSection.ANDROID_DEV)
    }
}

/** The ADB Connect and Android Automation rows of the main settings page, with their live state. */
private class DeviceToolRows(val adb: SettingsRowItem)

@Composable
private fun rememberDeviceToolRows(onNavigate: (SettingsSection) -> Unit): DeviceToolRows {
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        ai.antigem.data.adb.AdbConnectManager.init(context)
        ai.antigem.data.adb.DeviceAccess.init(context)
        ai.antigem.data.adb.AdbConnectManager.refresh()
        ai.antigem.data.adb.ShizukuShell.refresh()
    }
    val adb by ai.antigem.data.adb.AdbConnectManager.state.collectAsState()
    val connected = adb.connectedDevice
    val accessMode by ai.antigem.data.adb.DeviceAccess.mode.collectAsState()
    val shizuku by ai.antigem.data.adb.ShizukuShell.status.collectAsState()
    val root by ai.antigem.data.adb.RootShell.state.collectAsState()
    val c = ai.antigem.theme.LocalWindowColors.current
    return DeviceToolRows(
        adb = SettingsRowItem(
            Icons.Outlined.PhonelinkSetup, c.accentTeal, SettingsSection.ADB_CONNECT.title,
            when (accessMode) {
                ai.antigem.data.adb.DeviceAccess.Mode.ADB -> when {
                    connected != null -> L.settings.dialog.connected
                    adb.adbInstalled == false -> L.common.notInstalled
                    else -> null
                }
                ai.antigem.data.adb.DeviceAccess.Mode.SHIZUKU -> if (shizuku.ready) L.settings.dialog.shizuku else L.settings.dialog.shizukuNotReady
                ai.antigem.data.adb.DeviceAccess.Mode.ROOT ->
                    if (root.check == ai.antigem.data.adb.RootShell.Check.GRANTED) L.common.root else L.settings.dialog.rootNotGranted
            },
            when (accessMode) {
                ai.antigem.data.adb.DeviceAccess.Mode.ADB ->
                    if (connected != null) c.success else if (adb.adbInstalled == false) c.warning else null
                ai.antigem.data.adb.DeviceAccess.Mode.SHIZUKU -> if (shizuku.ready) c.success else c.warning
                ai.antigem.data.adb.DeviceAccess.Mode.ROOT ->
                    if (root.check == ai.antigem.data.adb.RootShell.Check.GRANTED) c.success else c.warning
            }
        ) { onNavigate(SettingsSection.ADB_CONNECT) }
    )
}

// ==========================================
// SUB-SCREEN: THEMES (light / dark mode, theme gallery)
// ==========================================
@Composable
private fun ThemesSubScreen(
    themeMode: String,
    cardBg: Color,
    cardBorder: BorderStroke,
    onSetThemeMode: (String) -> Unit,
    extraLayoutContent: (@Composable () -> Unit)? = null
) {
    val c = ai.antigem.theme.LocalWindowColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .bouncyVerticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Row(
            Modifier.searchableSetting(
                SettingsSection.THEMES, L.settings.dialog.colorTheme, keywords = "dark light night mode system"
            ).fillMaxWidth().clip(RoundedCornerShape(50)).background(cardBg).padding(4.dp)
        ) {
            listOf(
                "SYSTEM" to L.settings.dialog.autoSystem,
                "LIGHT" to L.settings.dialog.light,
                "DARK" to L.settings.dialog.dark
            ).forEach { (mode, label) ->
                val selected = themeMode.equals(mode, ignoreCase = true)
                Box(
                    Modifier.weight(1f).clip(RoundedCornerShape(50))
                        .background(if (selected) c.primary.copy(alpha = 0.16f) else Color.Transparent)
                        .clickable { onSetThemeMode(mode) }.padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                        color = if (selected) c.primary else MaterialTheme.colorScheme.onSurface)
                }
            }
        }

        // Which light theme and which dark theme (built-in and custom ones)
        ThemeGallery(
            cardBg = cardBg,
            themeMode = themeMode,
            onSetThemeMode = onSetThemeMode,
            extraLayoutContent = extraLayoutContent
        )
    }
}

/**
 * "Delete all app data": a warning, the typed confirmation, a countdown, then Android wipes AntiGem's data (the app
 * closes). [show] opens it; [onShown] resets the caller's flag.
 */
@Composable
internal fun FactoryResetDialogs(show: Boolean, onShown: () -> Unit) {
    val c = ai.antigem.theme.LocalWindowColors.current
    val context = LocalContext.current
    var showResetWarningDialog by remember { mutableStateOf(false) }
    var showResetPasswordDialog by remember { mutableStateOf(false) }
    var resetPasswordInput by remember { mutableStateOf("") }
    var showShutdownCountdownDialog by remember { mutableStateOf(false) }
    var countdownSeconds by remember { mutableIntStateOf(5) }
    LaunchedEffect(show) {
        if (show) {
            showResetWarningDialog = true
            onShown()
        }
    }

    if (showResetWarningDialog) {
        AlertDialog(
            onDismissRequest = { showResetWarningDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = Color.Red,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = {
                Text(
                    text = L.settings.dialog.deleteAllFactoryReset,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Text(
                    text = L.settings.dialog.warningThisWillPerformAnAndroid,
                    fontSize = 13.5.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetWarningDialog = false
                        resetPasswordInput = ""
                        showResetPasswordDialog = true
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = Color.Red),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.settings.dialog.yesContinue, fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showResetWarningDialog = false },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.common.cancel)
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (showResetPasswordDialog) {
        val isMatch = resetPasswordInput.trim() == "iknowwhatiamdoing"  // i18n: keep (compared with what the user types)
        AlertDialog(
            onDismissRequest = { showResetPasswordDialog = false },
            icon = {
                Icon(
                    imageVector = Icons.Default.Lock,
                    contentDescription = null,
                    tint = Color.Red,
                    modifier = Modifier.size(28.dp)
                )
            },
            title = {
                Text(
                    text = L.settings.dialog.confirmFullAppWipe,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = L.settings.dialog.toConfirmAndPermanentlyWipeAll,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "iknowwhatiamdoing", // typed back and compared: never translated  // i18n: keep (compared with what the user types)
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                            color = c.primary,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    OutlinedTextField(
                        value = resetPasswordInput,
                        onValueChange = { resetPasswordInput = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        isError = resetPasswordInput.isNotEmpty() && !isMatch
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (isMatch) {
                            showResetPasswordDialog = false
                            countdownSeconds = 5
                            showShutdownCountdownDialog = true
                        }
                    },
                    enabled = isMatch,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.Red,
                        disabledContainerColor = Color.Red.copy(alpha = 0.3f)
                    ),
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.settings.dialog.deleteAllData, fontWeight = FontWeight.Bold, color = Color.White)
                }
            },
            dismissButton = {
                OutlinedButton(
                    onClick = { showResetPasswordDialog = false },
                    shape = RoundedCornerShape(8.dp)
                ) {
                    Text(L.common.cancel)
                }
            },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface
        )
    }

    if (showShutdownCountdownDialog) {
        LaunchedEffect(Unit) {
            for (i in 5 downTo 1) {
                countdownSeconds = i
                delay(1000)
            }
            countdownSeconds = 0
            delay(300)
            LocalEnvironmentManager.clearAppDataAndReset(context)
        }

        Dialog(
            onDismissRequest = {},
            properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false)
        ) {
            Surface(
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 10.dp,
                border = BorderStroke(1.dp, Color.Red.copy(alpha = 0.35f)),
                modifier = Modifier.fillMaxWidth(0.92f)
            ) {
                Column(
                    modifier = Modifier.padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(64.dp)
                            .clip(CircleShape)
                            .background(Color.Red.copy(alpha = 0.12f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${countdownSeconds}s",
                            fontSize = 24.sp,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.Red,
                            fontFamily = FontFamily.Monospace
                        )
                    }

                    Text(
                        text = L.settings.dialog.factoryResetInProgress,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )

                    Text(
                        text = L.settings.dialog.antigemIsWipingAllLocalApp(countdownSeconds),
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        lineHeight = 19.sp
                    )

                    CircularProgressIndicator(
                        modifier = Modifier.size(32.dp),
                        strokeWidth = 3.dp,
                        color = Color.Red
                    )
                }
            }
        }
    }
}
