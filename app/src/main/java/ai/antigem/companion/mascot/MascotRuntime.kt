package ai.antigem.companion.mascot

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.domain.model.ChatActivity
import ai.antigem.ui.chat.ChatViewModel

/**
 * Lifecycle-aware adapter from the active chat's public state to [MascotActivity].
 *
 * Only public [ChatViewModel] flows are observed, once each, with
 * [collectAsStateWithLifecycle] (no extra collectors, polling or transcript reads):
 *
 * - [ChatViewModel.chatActivity]: routed to the conversation on screen
 *   (`WAITING_APPROVAL` -> `approval`, `WAITING_QUESTION` -> `waiting`, `STREAMING` -> `thinking`,
 *   `IDLE` -> `idle`)
 * - [ChatViewModel.pendingApprovals]: AGY approvals of the active chat, given top priority
 * - [ChatViewModel.isCurrentChatBackgroundActive]: reliable background work for the active AGY
 *   chat (subagents / background tasks while the chat itself is not streaming) -> `working`
 *
 * No `success` or `error` one-shot event is emitted: [ChatViewModel] exposes no explicit turn
 * outcome signal (its `conversationError` is a general load/operation error text, not a turn
 * result), and idle, chat switches, cancellations or reconnects are never inferred as outcomes.
 * If an explicit outcome is added later, pass it through [MascotRuntime.map]'s `explicitOutcome`.
 */
@Composable
fun rememberMascotActivity(viewModel: ChatViewModel): MascotActivity {
    val chatActivity by viewModel.chatActivity.collectAsStateWithLifecycle()
    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()
    val backgroundActive by viewModel.isCurrentChatBackgroundActive.collectAsStateWithLifecycle()
    return MascotRuntime.map(
        chatActivity = chatActivity,
        pendingApprovals = pendingApprovals.size,
        backgroundActive = backgroundActive,
    )
}

/**
 * Pure mapping from public chat signals to [MascotActivity], kept separate from Compose so the
 * priorities are unit-testable.
 *
 * Priority:
 * 1. `approval`: `pendingApprovals > 0` or `chatActivity == WAITING_APPROVAL`
 * 2. `waiting`: `chatActivity == WAITING_QUESTION`
 * 3. `working`: `toolRunning` or `backgroundActive`
 * 4. `thinking`: `chatActivity == STREAMING`
 * 5. `idle`: everything else
 *
 * [explicitOutcome] is the only source of a one-shot `success`/`error` event; it is null for
 * every state-derived call in [rememberMascotActivity].
 */
object MascotRuntime {
    fun map(
        chatActivity: ChatActivity,
        pendingApprovals: Int = 0,
        backgroundActive: Boolean = false,
        toolRunning: Boolean = false,
        explicitOutcome: MascotEvent? = null,
    ): MascotActivity {
        val ongoing = when {
            pendingApprovals > 0 || chatActivity == ChatActivity.WAITING_APPROVAL -> MascotStates.APPROVAL
            chatActivity == ChatActivity.WAITING_QUESTION -> MascotStates.WAITING
            toolRunning || backgroundActive -> MascotStates.WORKING
            chatActivity == ChatActivity.STREAMING -> MascotStates.THINKING
            else -> MascotStates.IDLE
        }
        return MascotActivity(ongoing = ongoing, event = explicitOutcome)
    }
}
