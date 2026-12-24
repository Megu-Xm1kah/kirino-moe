package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexPending
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

/**
 * One isolated Codex companion backend: a dedicated [CodexChatBackend], its own scope and
 * [CompanionSessionController], and the pending approval/question flows the sheet can render.
 *
 * Pending requests are filtered to this companion's exact current thread and running turn. Decisions
 * are rechecked against the exact live request at dispatch and fail closed for stale, duplicate,
 * foreign, unsupported, detached or closed requests. Only explicit one-time allow/deny is offered.
 *
 * The approval/question handler readiness starts false: a caller must wire the handlers and call
 * [setApprovalHandlerAvailable] before the controller allows a send and requests can be answered.
 */
class CodexCompanionBackend internal constructor(
    val companionId: String,
    val binding: CompanionSessionBinding,
    val backend: CodexChatBackend,
    private val backendScope: CoroutineScope,
    val session: CompanionSessionController,
    val personaConfigured: StateFlow<Boolean>,
    private val approvalHandler: MutableStateFlow<Boolean>
) : CompanionRequests {
    /** The resolved conversation id (it normally stays [binding]'s id). */
    val conversationId: StateFlow<String> get() = session.conversationId

    /** Approvals of the companion's own current thread and running turn. */
    override val pendingApprovals: StateFlow<List<CodexPending>> = combine(
        backend.pendingApprovals,
        session.conversationId,
        backend.activeTurnId
    ) { approvals, threadId, turnId ->
        ownedPendingRequests(approvals.filter { !it.isQuestion }, threadId, turnId)
    }.stateIn(backendScope, SharingStarted.Eagerly, emptyList())

    /** Native questions of the companion's own current thread and running turn. */
    override val pendingQuestions: StateFlow<List<CodexPending>> = combine(
        backend.pendingQuestions,
        session.conversationId,
        backend.activeTurnId
    ) { questions, threadId, turnId ->
        ownedPendingRequests(questions.filter { it.isQuestion }, threadId, turnId)
    }.stateIn(backendScope, SharingStarted.Eagerly, emptyList())

    /** False until the approval/question handlers are wired. */
    val approvalHandlerAvailable: StateFlow<Boolean> = approvalHandler.asStateFlow()

    /** Marks the approval/question handlers available to the controller. */
    override fun setApprovalHandlerAvailable(available: Boolean) {
        approvalHandler.value = if (closed) false else available
    }

    /** Explicit one-time allow or deny for one exact pending approval of the owned thread and turn. */
    override fun decide(request: CodexPending, allow: Boolean): Boolean {
        if (!isAvailable() || request.isQuestion) return false
        return backend.decidePendingApproval(
            request = request,
            allow = allow,
            ownerThreadId = session.conversationId.value,
            ownerTurnId = backend.activeTurnId.value
        )
    }

    /** Native answer, or the explicit skip when [answers] is null, for one exact pending question. */
    override fun answer(request: CodexPending, answers: Map<String, List<String>>?): Boolean {
        if (!isAvailable() || !request.isQuestion) return false
        return backend.answerPendingQuestion(
            request = request,
            answers = answers,
            ownerThreadId = session.conversationId.value,
            ownerTurnId = backend.activeTurnId.value
        )
    }

    private fun isAvailable(): Boolean =
        !closed &&
            approvalHandler.value &&
            session.active.value &&
            session.conversationId.value.isNotBlank()

    @Volatile private var closed = false

    /** Releases the dedicated backend and its scope; safe to call more than once. */
    fun close() {
        if (closed) return
        closed = true
        approvalHandler.value = false
        try {
            safely { session.close() }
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
