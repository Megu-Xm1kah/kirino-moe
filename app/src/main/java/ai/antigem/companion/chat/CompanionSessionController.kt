package ai.antigem.companion.chat

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.domain.model.ChatMessage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Drives one companion conversation through an explicitly injected, dedicated [backend].
 *
 * It never uses the main or floating chat ViewModel, never creates or sends a chat on its own, and only mirrors
 * the backend's messages/stream while the backend's current conversation matches this session's intended id.
 * When an agent adopts a temporary id for the same conversation (Codex, fx, Local, or an explicit callback),
 * the binding follows it; an unrelated conversation is never adopted and sends stay gated.
 *
 * [conversationId] must be the companion's own conversation, already created by the backend factory. The backend
 * must be a dedicated instance (never a main/floating ChatViewModel backend), must be safe to call
 * [AgentChatBackend.selectConversation] on, and the factory must supply [personaConfigured] and
 * [approvalHandlerAvailable] truthfully before sends are allowed.
 */
class CompanionSessionController(
    private val backend: AgentChatBackend,
    conversationId: String,
    private val lifecycleOwner: LifecycleOwner,
    private val scope: CoroutineScope,
    private val personaConfigured: StateFlow<Boolean>,
    private val approvalHandlerAvailable: StateFlow<Boolean>,
    private val isIdAdoption: (oldId: String, newId: String) -> Boolean = ::defaultCompanionIdAdoption,
    private val onConversationIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> }
) : CompanionSession {

    private data class BackendState(
        val currentId: String?,
        val listedIds: Set<String>,
        val messages: List<ChatMessage>,
        val streaming: Boolean,
        val errorPresent: Boolean
    )

    private data class GateState(
        val persona: Boolean,
        val approvals: Boolean,
        val sendProblem: String?
    )

    private data class ExposedState(
        val messages: List<ChatMessage>,
        val streaming: Boolean,
        val canSend: Boolean,
        val problem: String?
    )

    private val _boundId = MutableStateFlow(conversationId.trim())
    /** The intended conversation id, including a confirmed temporary-to-persistent adoption. */
    val conversationId: StateFlow<String> = _boundId.asStateFlow()

    private val _messages = MutableStateFlow<List<ChatMessage>>(emptyList())
    override val messages: StateFlow<List<ChatMessage>> = _messages.asStateFlow()

    private val _streaming = MutableStateFlow(false)
    override val streaming: StateFlow<Boolean> = _streaming.asStateFlow()

    private val _canSend = MutableStateFlow(false)
    override val canSend: StateFlow<Boolean> = _canSend.asStateFlow()

    private val _problem = MutableStateFlow<String?>(null)
    override val problem: StateFlow<String?> = _problem.asStateFlow()

    private val _active = MutableStateFlow(false)
    private val _sendProblem = MutableStateFlow<String?>(null)
    private var observeJob: Job? = null
    private var boundWasListed = false
    private var needsBindOnStart = false
    private var closed = false
    private var observer: LifecycleEventObserver? = null

    init {
        val lifecycleObserver = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> startObserving()
                Lifecycle.Event.ON_STOP -> stopObserving(detachBackend = true)
                Lifecycle.Event.ON_DESTROY -> release()
                else -> Unit
            }
        }
        observer = lifecycleObserver
        lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
    }

    private fun startObserving() {
        if (closed || _active.value) return
        _active.value = true
        _sendProblem.value = null
        runCatching { backend.start() }
        val target = _boundId.value
        if (target.isNotEmpty() && (needsBindOnStart || backend.currentConversation.value?.id?.trim() != target)) {
            runCatching { backend.selectConversation(target) }
        }
        needsBindOnStart = false
        observeJob?.cancel()
        val backendState = combine(
            backend.currentConversation,
            backend.conversations,
            backend.messages,
            backend.isStreaming,
            backend.conversationError
        ) { current, conversations, messages, streaming, error ->
            BackendState(
                currentId = current?.id?.trim()?.takeIf { it.isNotEmpty() },
                listedIds = conversations.mapTo(HashSet()) { it.id.trim() },
                messages = messages,
                streaming = streaming,
                errorPresent = !error.isNullOrBlank()
            )
        }
        val gateState = combine(
            personaConfigured,
            approvalHandlerAvailable,
            _sendProblem
        ) { persona, approvals, sendProblem ->
            GateState(persona, approvals, sendProblem)
        }
        observeJob = scope.launch {
            combine(backendState, gateState, _boundId, _active) { state, gate, bound, active ->
                val effectiveBound = adoptIfNeeded(state, bound)
                val boundNow = active && effectiveBound.isNotEmpty() && state.currentId == effectiveBound
                val canSendNow = boundNow && gate.persona && gate.approvals && !state.streaming
                val problem = when {
                    !active -> null
                    gate.sendProblem != null -> gate.sendProblem
                    state.errorPresent -> PROBLEM_BACKEND
                    !boundNow -> PROBLEM_NOT_READY
                    !gate.persona -> PROBLEM_PERSONA
                    !gate.approvals -> PROBLEM_APPROVALS
                    else -> null
                }
                ExposedState(
                    messages = if (boundNow) state.messages else emptyList(),
                    streaming = if (boundNow) state.streaming else false,
                    canSend = canSendNow,
                    problem = problem
                )
            }.collect { exposed ->
                _messages.value = exposed.messages
                _streaming.value = exposed.streaming
                _canSend.value = exposed.canSend
                _problem.value = exposed.problem
            }
        }
    }

    private fun adoptIfNeeded(state: BackendState, bound: String): String {
        val current = state.currentId
        if (bound.isEmpty() || current == null || current == bound) {
            boundWasListed = bound.isNotEmpty() && bound in state.listedIds
            return bound
        }
        val oldListed = bound in state.listedIds
        val newListed = current in state.listedIds
        val confirmedByList = boundWasListed && !oldListed && newListed
        val adopt = isIdAdoption(bound, current) || confirmedByList
        return if (adopt) {
            boundWasListed = newListed
            _boundId.value = current
            runCatching { onConversationIdChanged(bound, current) }
            current
        } else {
            boundWasListed = oldListed
            bound
        }
    }

    override fun send(text: String): Boolean {
        if (text.isBlank() || !_active.value || !canSend.value) return false
        val currentId = backend.currentConversation.value?.id?.trim()?.takeIf { it.isNotEmpty() }
        if (currentId == null || currentId != _boundId.value) return false
        if (!personaConfigured.value || !approvalHandlerAvailable.value || backend.isStreaming.value) return false
        return try {
            val accepted = backend.sendMessage(text, emptyList())
            _sendProblem.value = if (accepted) null else PROBLEM_SEND
            accepted
        } catch (_: Exception) {
            _sendProblem.value = PROBLEM_SEND
            false
        }
    }

    override fun stop() {
        if (!_active.value) return
        val currentId = backend.currentConversation.value?.id?.trim()?.takeIf { it.isNotEmpty() }
        if (currentId != _boundId.value) return
        runCatching { backend.stopStreaming() }
    }

    private fun stopObserving(detachBackend: Boolean) {
        if (!_active.value && observeJob == null) return
        _active.value = false
        observeJob?.cancel()
        observeJob = null
        _messages.value = emptyList()
        _streaming.value = false
        _canSend.value = false
        _problem.value = null
        if (detachBackend) {
            needsBindOnStart = true
            runCatching { backend.detach() }
        }
    }

    private fun release() {
        if (closed) return
        closed = true
        stopObserving(detachBackend = false)
        observer?.let { lifecycleOwner.lifecycle.removeObserver(it) }
        observer = null
        runCatching { backend.stop() }
        runCatching { backend.detach() }
    }

    companion object {
        private const val PROBLEM_BACKEND = "The companion chat could not finish that request."
        private const val PROBLEM_NOT_READY = "The companion chat is not ready yet."
        private const val PROBLEM_PERSONA = "The companion is not configured yet."
        private const val PROBLEM_APPROVALS = "The companion cannot ask for approval right now."
        private const val PROBLEM_SEND = "The companion could not send that message."
    }
}

private val COMPANION_TEMPORARY_ID_PREFIXES = listOf("codex-new-", "fxl_", "local-new-")

private fun defaultCompanionIdAdoption(oldId: String, newId: String): Boolean =
    oldId.isNotBlank() && newId.isNotBlank() && COMPANION_TEMPORARY_ID_PREFIXES.any { oldId.startsWith(it) }
