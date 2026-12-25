package ai.antigem.companion.chat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.AppViewMode
import ai.antigem.companion.profile.CompanionProfiles
import ai.antigem.companion.profile.CompanionSidebarProfile
import ai.antigem.companion.profile.CompanionStore
import ai.antigem.companion.profile.readSidebarProfile
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Live profile and memory counts for the companion sheet info sidebar, read from the shared
 * companion store and refreshed on every companion context revision (a persona, memory, privacy or
 * forget edit). Holds no text of its own beyond harness/model/effort and per-category counts.
 *
 * A missing profile reads as an empty [CompanionSidebarProfile], and an unreadable one keeps the
 * last known value instead of failing the sheet.
 */
internal class CompanionSidebarStore(
    private val store: CompanionStore,
    private val companionId: String = CompanionProfiles.DEFAULT_ID
) {
    private val _profile = MutableStateFlow(CompanionSidebarProfile())

    /** The latest sidebar profile and memory counts; [CompanionSidebarProfile] when nothing was read yet. */
    val profile: StateFlow<CompanionSidebarProfile> = _profile.asStateFlow()

    /** Re-reads the profile and memory counts; returns (and publishes) the value it read. */
    suspend fun refresh(): CompanionSidebarProfile {
        val loaded = try {
            store.readSidebarProfile(companionId)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Unreadable profile or memory: keep the last known counts.
            _profile.value
        }
        _profile.value = loaded
        return loaded
    }

    /**
     * Refreshes now and again on every companion context revision. Broken revision metadata still
     * refreshes once so the sidebar shows what is readable.
     */
    suspend fun observe() {
        try {
            store.observeCompanionRevision(companionId).collect { refresh() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            refresh()
        }
    }
}

/**
 * Live [CompanionSidebarState] for the production companion sheet: the current screen and
 * workspace, the companion profile's harness/model/effort and memory counts, and the live chat
 * counts and runtime text from [snapshot].
 *
 * The profile is re-read once per companion context revision while the sheet is open, so the
 * sidebar follows memory toggles and forgets without leaving the card.
 */
@Composable
internal fun rememberCompanionSidebarState(
    viewModel: ChatViewModel,
    snapshot: CompanionActivitySnapshot?,
    viewMode: AppViewMode
): CompanionSidebarState {
    val context = LocalContext.current
    val sidebarStore = remember(context) { CompanionSidebarStore(CompanionProfiles.store(context)) }
    val profile by sidebarStore.profile.collectAsStateWithLifecycle()
    val currentConversation by viewModel.currentConversation.collectAsStateWithLifecycle()
    val activeAgent by viewModel.activeAgent.collectAsStateWithLifecycle()
    val selectedModelId by viewModel.selectedModelId.collectAsStateWithLifecycle()

    LaunchedEffect(sidebarStore) { sidebarStore.observe() }

    val conversation = currentConversation
    val workspaceUri = conversation?.workspaceUri
    val agent = conversation?.agent ?: activeAgent
    val model = selectedModelId.ifBlank { conversation?.modelId.orEmpty() }
        .ifBlank { profile.model }

    return remember(viewMode, snapshot, profile, workspaceUri, agent, model) {
        companionSidebarState(
            screenName = companionScreenName(viewMode),
            snapshot = snapshot,
            projectName = companionProjectName(workspaceUri),
            harness = profile.harness,
            model = profile.model,
            effort = profile.effort,
            activeAgentName = companionAgentName(agent),
            activeModelName = model.takeIf { it.isNotBlank() },
            memoryCounts = profile.memoryCounts
        )
    }
}
