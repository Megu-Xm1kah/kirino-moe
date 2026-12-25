package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexPending
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * One isolated Codex companion backend: a dedicated [CodexChatBackend], its own scope and
 * [CompanionSessionController], and the pending approval/question flows the sheet can render.
 *
 * Pending requests are filtered to this companion's exact current thread and running turn. Decisions
 * are rechecked against the exact live request at dispatch and fail closed for stale, duplicate,
 * foreign, unsupported, detached or closed requests. Only explicit one-time allow/deny is offered.
 *
 * [profileGuard] binds the session to the revision it was opened under: sends and answers check it
 * synchronously, the observer tears the backend down on any profile change, and [requiresReopen]
 * tells a future host to refresh only on explicit reopen (never automatically reconnecting or
 * sending).
 *
 * The approval/question handler readiness starts false: a caller must wire the handlers and call
 * [setApprovalHandlerAvailable] before the controller allows a send and requests can be answered.
 */
class CodexCompanionBackend internal constructor(
    override val companionId: String,
    override val binding: CompanionSessionBinding,
    val backend: CodexChatBackend,
    private val backendScope: CoroutineScope,
    override val session: CompanionSessionController,
    override val personaConfigured: StateFlow<Boolean>,
    private val approvalHandler: MutableStateFlow<Boolean>,
    private val profileGuard: CompanionProfileGuard? = null
) : CompanionBackend {
    @Volatile private var closed = false

    private val _pendingApprovals = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
    /** Approvals of the companion's own current thread and running turn. */
    override val pendingApprovals: StateFlow<List<CompanionPendingRequest>> = _pendingApprovals.asStateFlow()

    private val _pendingQuestions = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
    /** Native questions of the companion's own current thread and running turn. */
    override val pendingQuestions: StateFlow<List<CompanionPendingRequest>> = _pendingQuestions.asStateFlow()

    /**
     * True after the profile revision changed or the backend was closed. A host observes this to
     * offer an explicit reopen; nothing reconnects or sends automatically.
     */
    override val requiresReopen: StateFlow<Boolean> =
        profileGuard?.requiresReopen ?: MutableStateFlow(false).asStateFlow()

    private val pendingJob = backendScope.launch {
        combine(
            backend.pendingApprovals,
            backend.pendingQuestions,
            session.conversationId,
            backend.activeTurnId
        ) { approvals, questions, threadId, turnId ->
            ownedPendingRequests(approvals.filter { !it.isQuestion }, threadId, turnId) to
                ownedPendingRequests(questions.filter { it.isQuestion }, threadId, turnId)
        }.collect { (ownedApprovals, ownedQuestions) ->
            if (!closed) {
                _pendingApprovals.value = ownedApprovals.map(::codexPendingRequest)
                _pendingQuestions.value = ownedQuestions.map(::codexPendingRequest)
            }
        }
    }

    init {
        profileGuard?.addInvalidationListener { invalidateForProfileChange() }
    }

    /** The resolved conversation id (it normally stays [binding]'s id). */
    val conversationId: StateFlow<String> get() = session.conversationId

    /** False until the approval/question handlers are wired. */
    val approvalHandlerAvailable: StateFlow<Boolean> = approvalHandler.asStateFlow()

    /** Marks the approval/question handlers available to the controller. */
    override fun setApprovalHandlerAvailable(available: Boolean) {
        val allowed = available && !closed && (profileGuard?.isCurrent() ?: true)
        approvalHandler.value = allowed
    }

    /** Explicit one-time allow or deny for one exact pending approval of the owned thread and turn. */
    override fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean {
        if (!isAvailable() || request.harness != CODEX_COMPANION_HARNESS || request.isQuestion) return false
        val pending = request.token as? CodexPending ?: return false
        if (request != codexPendingRequest(pending)) return false
        return backend.decidePendingApproval(
            request = pending,
            allow = allow,
            ownerThreadId = session.conversationId.value,
            ownerTurnId = backend.activeTurnId.value
        )
    }

    /** Native answer, or the explicit skip when [answers] is null, for one exact pending question. */
    override fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean {
        if (!isAvailable() || request.harness != CODEX_COMPANION_HARNESS || !request.isQuestion) return false
        val pending = request.token as? CodexPending ?: return false
        if (request != codexPendingRequest(pending)) return false
        return backend.answerPendingQuestion(
            request = pending,
            answers = answers,
            ownerThreadId = session.conversationId.value,
            ownerTurnId = backend.activeTurnId.value
        )
    }

    private fun isAvailable(): Boolean {
        if (closed) return false
        if (profileGuard != null && !profileGuard.isCurrent()) return false
        return approvalHandler.value &&
            session.active.value &&
            session.conversationId.value.isNotBlank()
    }

    /** Releases the dedicated backend and its scope; safe to call more than once. */
    override fun close() {
        if (closed) return
        teardown()
    }

    private fun invalidateForProfileChange() {
        if (closed) return
        teardown()
    }

    private fun teardown() {
        closed = true
        approvalHandler.value = false
        _pendingApprovals.value = emptyList()
        _pendingQuestions.value = emptyList()
        pendingJob.cancel()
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
        } catch (_: Exception) {
            // cleanup is best effort and must not stop the remaining teardown steps
        }
    }
}
