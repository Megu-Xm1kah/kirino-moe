package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.domain.model.ToolCall
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** One live, isolated companion backend regardless of which harness runs it. */
interface CompanionBackend : CompanionRequests {
    val companionId: String
    val binding: CompanionSessionBinding
    val session: CompanionSessionController
    val personaConfigured: StateFlow<Boolean>
    val requiresReopen: StateFlow<Boolean>
    fun close()
}

/**
 * Shared lifecycle, profile-guard teardown and request-flow plumbing for the OpenCode and AGY companion
 * adapters. Pending request filtering and exact dispatch stay in each adapter.
 */
abstract class CompanionBackendBase internal constructor(
    override val companionId: String,
    override val binding: CompanionSessionBinding,
    protected val backendScope: CoroutineScope,
    override val session: CompanionSessionController,
    override val personaConfigured: StateFlow<Boolean>,
    private val approvalHandler: MutableStateFlow<Boolean>,
    private val profileGuard: CompanionProfileGuard? = null
) : CompanionBackend {
    @Volatile protected var closed = false
    protected var pendingJob: Job? = null

    private val _pendingApprovals = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
    override val pendingApprovals: StateFlow<List<CompanionPendingRequest>> = _pendingApprovals.asStateFlow()

    private val _pendingQuestions = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
    override val pendingQuestions: StateFlow<List<CompanionPendingRequest>> = _pendingQuestions.asStateFlow()

    override val requiresReopen: StateFlow<Boolean> =
        profileGuard?.requiresReopen ?: MutableStateFlow(false).asStateFlow()

    protected fun setPendingRequests(
        approvals: List<CompanionPendingRequest>,
        questions: List<CompanionPendingRequest> = emptyList()
    ) {
        if (closed) return
        _pendingApprovals.value = approvals
        _pendingQuestions.value = questions
    }

    protected fun dropPendingApproval(id: String) {
        if (closed) return
        _pendingApprovals.value = _pendingApprovals.value.filterNot { it.id == id }
    }

    protected fun registerProfileInvalidation() {
        profileGuard?.addInvalidationListener { invalidateForProfileChange() }
    }

    override fun setApprovalHandlerAvailable(available: Boolean) {
        approvalHandler.value = available && !closed && (profileGuard?.isCurrent() ?: true)
    }

    protected fun isAvailable(): Boolean {
        if (closed) return false
        if (profileGuard != null && !profileGuard.isCurrent()) return false
        return approvalHandler.value &&
            session.active.value &&
            session.conversationId.value.isNotBlank()
    }

    final override fun close() {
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
        pendingJob?.cancel()
        pendingJob = null
        try {
            safely { session.close() }
            safely { stopBackend() }
        } finally {
            backendScope.cancel()
        }
    }

    /** Releases any dedicated backend work not already stopped by [CompanionSessionController.close]. */
    protected abstract fun stopBackend()

    protected inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            // cleanup is best effort and must not stop the remaining teardown steps
        }
    }
}

/**
 * Bounded companion instructions prepended to the first user turn of a fresh OpenCode or AGY companion
 * conversation. The instructions already carry the `<companion_context>` wrapper and untrusted-memory boundary.
 */
internal fun prependCompanionContext(instructions: String, userText: String): String {
    if (instructions.isBlank()) return userText
    return if (userText.isBlank()) instructions else "$instructions\n\n$userText"
}

/**
 * Delegates a dedicated [AgentChatBackend] to [CompanionSessionController] while prepending the bounded
 * companion instructions once to the first accepted user turn of a fresh conversation, and optionally
 * prepending a fresh `<runtime_state>` digest to every outgoing turn. Resumed conversations and ordinary
 * chats never see the injected companion instructions block.
 */
internal class CompanionContextBackend(
    private val delegate: AgentChatBackend,
    private val instructions: String,
    private val injectOnFirstTurn: Boolean,
    private val runtimeDigestProvider: (() -> String?)? = null
) : AgentChatBackend {
    private val lock = Any()
    private var injected = !injectOnFirstTurn

    override val kind get() = delegate.kind
    override val conversations: StateFlow<List<Conversation>> get() = delegate.conversations
    override val currentConversation: StateFlow<Conversation?> get() = delegate.currentConversation
    override val messages: StateFlow<List<ChatMessage>> get() = delegate.messages
    override val isStreaming: StateFlow<Boolean> get() = delegate.isStreaming
    override val activity: StateFlow<ChatActivity> get() = delegate.activity
    override val isLoadingConversation: StateFlow<Boolean> get() = delegate.isLoadingConversation
    override val conversationError: StateFlow<String?> get() = delegate.conversationError
    override val availableModels: StateFlow<List<AiModel>> get() = delegate.availableModels
    override val selectedModelId: StateFlow<String> get() = delegate.selectedModelId
    override val isCurrentChatActivelyRunning: StateFlow<Boolean> get() = delegate.isCurrentChatActivelyRunning
    override val permissionMode: StateFlow<String> get() = delegate.permissionMode
    override val queuedMessages: StateFlow<List<QueuedMessage>> get() = delegate.queuedMessages

    override fun startNewChat() = delegate.startNewChat()
    override fun selectConversation(id: String) = delegate.selectConversation(id)
    override fun sendMessage(content: String) {
        sendMessage(content, emptyList())
    }

    override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
        val runtimeDigest = try {
            runtimeDigestProvider?.invoke()?.trim()?.takeIf { it.isNotBlank() }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
        val needsContext = synchronized(lock) { !injected }
        val withDigest = if (runtimeDigest != null) {
            prependCompanionContext(runtimeDigest, content)
        } else {
            content
        }
        val text = if (needsContext) {
            prependCompanionContext(instructions, withDigest)
        } else {
            withDigest
        }
        val accepted = delegate.sendMessage(text, attachments)
        if (accepted && needsContext) {
            synchronized(lock) { injected = true }
        }
        return accepted
    }

    override fun stopStreaming() = delegate.stopStreaming()
    override fun deleteConversation(id: String) = delegate.deleteConversation(id)
    override fun forkConversation(id: String) = delegate.forkConversation(id)
    override fun retryConnections() = delegate.retryConnections()
    override fun onAppForegrounded() = delegate.onAppForegrounded()
    override fun start() = delegate.start()
    override fun stop() = delegate.stop()
    override fun detach() = delegate.detach()
    override fun selectModel(modelId: String) = delegate.selectModel(modelId)
    override fun approveTool(toolCall: ToolCall) = delegate.approveTool(toolCall)
    override fun rejectTool(toolCall: ToolCall, reason: String?) = delegate.rejectTool(toolCall, reason)
    override fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>) =
        delegate.submitChoices(toolCall, responses)
    override fun compact() = delegate.compact()
    override fun compactNow() = delegate.compactNow()
    override suspend fun switchModelOf(id: String, modelId: String): Result<Unit> =
        delegate.switchModelOf(id, modelId)
}
