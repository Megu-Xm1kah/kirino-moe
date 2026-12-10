package ai.antigem.ui.drawer

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import ai.antigem.data.jarvis.JarvisPreferences
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.chat.ChatViewModel

/**
 * The app's sidebar content, shared by the chat screen and the Teams page: it reads the chat state
 * from [vm] and leaves the page-specific actions (navigation, overlays) to the caller.
 */
@Composable
fun AppDrawerContent(
    vm: ChatViewModel,
    isOpen: Boolean,
    drawerFilters: DrawerFilters,
    onSelectConversation: (String) -> Unit,
    onNewChat: () -> Unit,
    onDeleteConversation: (String) -> Unit,
    onForkConversation: (String) -> Unit,
    onOpenSettings: () -> Unit,
    onNewJarvisChat: ((AgentKind?) -> Unit)? = null,
    onOpenTeams: (() -> Unit)? = null,
    onOpenThemes: (() -> Unit)? = null,
    pcButton: (@Composable () -> Unit)? = null,
    accountsButton: (@Composable () -> Unit)? = null,
    claudeActions: ClaudeDrawerActions? = null,
    modifier: Modifier = Modifier
) {
    val conversations by vm.conversations.collectAsState()
    val currentConv by vm.currentConversation.collectAsState()
    val activeInstances by vm.activeInstances.collectAsState()
    val isLoading by vm.isConversationsLoading.collectAsState()
    val hasReceivedInitialSync by vm.hasReceivedInitialSync.collectAsState()
    val systemConnectionState by vm.systemConnectionState.collectAsState()
    val errorMessage by vm.conversationError.collectAsState()
    val isStreaming by vm.isCurrentChatActivelyRunning.collectAsState()
    val groupByWorkspace by vm.groupChatsByWorkspace.collectAsState()
    val showArchived by vm.showArchivedChats.collectAsState()
    val enabledAgents by vm.enabledAgents.collectAsState()
    val jarvisConversations by vm.jarvisConversations.collectAsState()
    val authInfo by vm.agyAuthInfo.collectAsState()
    val isAuthBusy by vm.isAuthBusy.collectAsState()
    val jarvisEnabled by JarvisPreferences.enabled.state.collectAsState()

    ChatHistoryDrawer(
        conversations = conversations,
        jarvisEnabled = jarvisEnabled,
        jarvisConversations = jarvisConversations,
        onNewJarvisChat = onNewJarvisChat,
        onOpenTeams = onOpenTeams,
        enabledAgents = enabledAgents,
        currentConversationId = currentConv?.id,
        activeInstances = activeInstances,
        isLoading = isLoading,
        hasReceivedInitialSync = hasReceivedInitialSync,
        systemConnectionState = systemConnectionState,
        errorMessage = errorMessage,
        isStreaming = isStreaming,
        groupByWorkspace = groupByWorkspace,
        showArchived = showArchived,
        onToggleShowArchived = { vm.setShowArchivedChats(it) },
        onToggleGroupByWorkspace = { vm.setGroupChatsByWorkspace(it) },
        drawerFilters = drawerFilters,
        onRetry = { vm.retryConnections() },
        isOpen = isOpen,
        onSelectConversation = onSelectConversation,
        onNewChat = onNewChat,
        onDeleteConversation = onDeleteConversation,
        onForkConversation = onForkConversation,
        onTerminateInstance = { vm.terminateInstance(it) },
        onSearchQueryChange = { vm.searchConversations(it) },
        authInfo = authInfo,
        isAuthBusy = isAuthBusy,
        onLogin = { vm.loginToAgyHub(force = true) },
        onLogout = { vm.logoutFromAgyHub() },
        onCheckAuth = { vm.checkAgyAuthStatus(userInitiated = true) },
        onCancelLogin = { vm.cancelAgyLogin() },
        onOpenSettings = onOpenSettings,
        onOpenThemes = onOpenThemes,
        pcButton = pcButton,
        agyEnabled = AgentKind.AGY in enabledAgents,
        accountsButton = accountsButton,
        claudeActions = claudeActions,
        modifier = modifier
    )
}
