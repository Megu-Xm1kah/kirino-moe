package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexPending
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * One isolated Codex companion backend: a dedicated [CodexChatBackend], its own scope and
 * [CompanionSessionController], and the pending approval/question flows the sheet can render.
 *
 * The approval/question handler readiness starts false: a caller must wire the handlers and call
 * [setApprovalHandlerAvailable] before the controller allows a send.
 */
class CodexCompanionBackend internal constructor(
    val companionId: String,
    val binding: CompanionSessionBinding,
    val backend: CodexChatBackend,
    private val backendScope: CoroutineScope,
    val session: CompanionSessionController,
    val personaConfigured: StateFlow<Boolean>,
    private val approvalHandler: MutableStateFlow<Boolean>
) {
    /** The resolved conversation id (it normally stays [binding]'s id). */
    val conversationId: StateFlow<String> get() = session.conversationId

    /** Pending Codex approvals that need the user's decision. */
    val pendingApprovals: StateFlow<List<CodexPending>> get() = backend.pendingApprovals

    /** Pending Codex user-input requests (questions). */
    val pendingQuestions: StateFlow<List<CodexPending>> get() = backend.pendingQuestions

    /** False until the approval/question handlers are wired. */
    val approvalHandlerAvailable: StateFlow<Boolean> = approvalHandler.asStateFlow()

    /** Marks the approval/question handlers available to the controller. */
    fun setApprovalHandlerAvailable(available: Boolean) {
        approvalHandler.value = available
    }

    private var closed = false

    /** Releases the dedicated backend and its scope; safe to call more than once. */
    fun close() {
        if (closed) return
        closed = true
        try {
            safely { backend.stop() }
            safely { backend.detach() }
        } finally {
            backendScope.cancel()
        }
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // cleanup is best effort; no raw backend error is exposed
        }
    }
}
