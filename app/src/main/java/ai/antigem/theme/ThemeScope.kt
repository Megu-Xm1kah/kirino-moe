package ai.antigem.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.data.remote.HostFileUri
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModel

/** What a window's theme can be overridden by: the chat on screen and its project. */
data class ThemeScope(
    val chatId: String? = null,
    val projectKey: String? = null
)

private const val LOCAL_PROJECT_PREFIX = "local:"
private const val BOX_PROJECT_PREFIX = "box:"
private const val CLOUD_PROJECT_PREFIX = "cloud:"

/**
 * The scope of this window, from its own [ChatViewModel] only (never a process-wide active view model). The main
 * window and the floating window each have their own view model, so their scopes cannot leak into each other.
 */
@Composable
fun rememberWindowThemeScope(viewModel: ChatViewModel): ThemeScope {
    val context = LocalContext.current
    remember(context) { ThemeOverrides.init(context) }

    val conversation by viewModel.currentConversation.collectAsStateWithLifecycle()
    val selectedCloudWorkspace by viewModel.selectedCloudWorkspace.collectAsStateWithLifecycle()
    val activeRemoteTarget by viewModel.activeRemoteTarget.collectAsStateWithLifecycle()
    val activeProject by IdeDaemonManager.activeProject.collectAsStateWithLifecycle()
    val boxRegistry = remember(context) { BoxRegistry.of(context) }
    val activeBoxId by boxRegistry.activeId.collectAsStateWithLifecycle()
    val remoteUrl by viewModel.dshPrefs.remoteUrl.collectAsStateWithLifecycle()
    val remoteToken by viewModel.dshPrefs.remoteToken.collectAsStateWithLifecycle()

    val chatId = conversation?.id?.trim()?.takeIf { it.isNotEmpty() }
    val remote = activeRemoteTarget ||
        (conversation?.agent == AgentKind.DSH && remoteUrl.isNotBlank() && remoteToken.isNotBlank())
    val projectKey = projectKeyOf(
        conversation = conversation,
        selectedCloudWorkspace = selectedCloudWorkspace,
        isRemote = remote,
        hostId = activeBoxId,
        activeProjectPath = activeProject?.path
    )
    return ThemeScope(chatId = chatId, projectKey = projectKey)
}

/**
 * The normalized project key of a conversation:
 * - a cloud project by its own id (`cloud:<cloudProjectId>`), never mixed with a folder;
 * - a folder on a remote Box by its host namespace (`box:<host id>:<HostFileUri.folderKey>`);
 * - a folder on this phone (`local:<HostFileUri.folderKey>`).
 *
 * The conversation's own `workspaceUri` is authoritative for existing chats. A fresh chat with no workspace yet may
 * use the picked remote workspace or the active project path; the global active project is never used for an
 * established chat, because main and floating windows share it.
 */
fun projectKeyOf(
    conversation: Conversation?,
    selectedCloudWorkspace: String? = null,
    isRemote: Boolean = false,
    hostId: String? = null,
    activeProjectPath: String? = null
): String? {
    val conv = conversation ?: return null
    val cloudId = conv.cloudProjectId?.trim().orEmpty()
    if (cloudId.isNotEmpty()) return CLOUD_PROJECT_PREFIX + cloudId

    val own = conv.workspaceUri.trim().takeIf { it.isNotEmpty() }
    val fresh = isFreshConversation(conv)
    val picked = selectedCloudWorkspace?.trim()?.takeIf { it.isNotEmpty() && isRemote }
    val active = activeProjectPath?.trim()?.takeIf { it.isNotEmpty() && fresh && conv.agent != AgentKind.LOCAL }
    val raw = own ?: picked ?: active ?: return null
    val folder = HostFileUri.folderKey(raw).trim()
    if (folder.isEmpty()) return null
    if (!isRemote) return LOCAL_PROJECT_PREFIX + folder
    val host = hostId?.trim().takeIf { !it.isNullOrEmpty() } ?: "default"
    return "$BOX_PROJECT_PREFIX$host:$folder"
}

private fun isFreshConversation(conv: Conversation): Boolean =
    conv.title == "New Chat" ||
        conv.id.startsWith("codex-new-") ||
        conv.id.startsWith("local-new-") ||
        conv.id.startsWith("fxl_")
