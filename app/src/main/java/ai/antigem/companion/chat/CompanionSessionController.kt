package ai.antigem.companion.chat

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatMessage
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Guards one companion session against profile revisions changing after it was opened.
 *
 * The revision value is read synchronously from [revision] on every gate check, so sends and
 * answers fail closed even before the observer coroutine runs. Once the revision differs from
 * [expectedRevision], invalidation runs exactly once: [requiresReopen] becomes true and every
 * registered listener tears its owned work down. The signal never reconnects or sends anything
 * automatically; a host must reopen explicitly.
 */
class CompanionProfileGuard(
    val expectedRevision: Long,
    val revision: StateFlow<Long>
) {
    private val _requiresReopen = MutableStateFlow(false)
    val requiresReopen: StateFlow<Boolean> = _requiresReopen.asStateFlow()

    private val lock = Any()
    private val listeners = mutableListOf<() -> Unit>()

    @Volatile private var invalidated = false

    val isInvalidated: Boolean get() = invalidated

    /** Runs [listener] on invalidation; if already stale, it runs immediately. */
    fun addInvalidationListener(listener: () -> Unit) {
        val runNow = synchronized(lock) {
            if (invalidated) {
                true
            } else {
                listeners += listener
                false
            }
        }
        if (runNow) safely(listener)
    }

    /** Synchronous gate: true only while the current revision still equals [expectedRevision]. */
    fun isCurrent(): Boolean {
        if (invalidated) return false
        val current = safelyReadRevision() ?: run {
            invalidate()
            return false
        }
        if (current == expectedRevision) return true
        invalidate()
        return false
    }

    /** Feeds an observed revision: true when it still matches, otherwise invalidates. */
    fun accept(observed: Long): Boolean {
        if (invalidated) return false
        if (observed == expectedRevision) return true
        invalidate()
        return false
    }

    /** Marks the session stale and runs every teardown listener exactly once. */
    fun invalidate() {
        val toRun = synchronized(lock) {
            if (invalidated) return
            invalidated = true
            _requiresReopen.value = true
            val copy = listeners.toList()
            listeners.clear()
            copy
        }
        for (listener in toRun) safely(listener)
    }

    private fun safelyReadRevision(): Long? = try {
        revision.value
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            // teardown is best effort; one failing listener must not stop the others
        }
    }
}

/**
 * Drives one companion conversation through an explicitly injected, dedicated [backend].
 *
 * It never uses the main or floating chat ViewModel, never creates or sends a chat on its own, and only mirrors
 * the backend's messages/stream while the backend's current conversation matches this session's intended id.
 * The binding follows an ID change only when the explicitly injected [isIdAdoption] confirms that exact old/new
 * pair for this dedicated backend; the default refuses every change.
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
    private val profileGuard: CompanionProfileGuard? = null,
    private val isIdAdoption: (oldId: String, newId: String) -> Boolean = { _, _ -> false },
    private val onConversationIdChanged: (oldId: String, newId: String) -> Unit = { _, _ -> },
    private val modelReady: StateFlow<Boolean> = MutableStateFlow(true)
) : CompanionSession {

    private data class BackendCore(
        val currentId: String?,
        val messages: List<ChatMessage>,
        val loading: Boolean
    )

    private data class BackendRun(
        val streaming: Boolean,
        val activity: ChatActivity,
        val errorPresent: Boolean
    )

    private data class BackendState(
        val currentId: String?,
        val messages: List<ChatMessage>,
        val loading: Boolean,
        val streaming: Boolean,
        val activity: ChatActivity,
        val errorPresent: Boolean
    )

    private data class GateState(
        val persona: Boolean,
        val approvals: Boolean,
        val modelReady: Boolean,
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
    /** True while the lifecycle owner is started and the session is observing its bound conversation. */
    val active: StateFlow<Boolean> = _active.asStateFlow()
    /** True once the profile changed after opening (or the guard was invalidated); reopen explicitly. */
    val requiresReopen: StateFlow<Boolean> =
        profileGuard?.requiresReopen ?: MutableStateFlow(false).asStateFlow()
    private val _sendProblem = MutableStateFlow<String?>(null)
    private var observeJob: Job? = null
    private var revisionJob: Job? = null
    private var needsBindOnStart = false
    @Volatile private var closed = false
    @Volatile private var profileInvalidated = false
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
        addLifecycleObserverOnMain(lifecycleObserver)
        profileGuard?.addInvalidationListener { invalidateForProfileChange() }
    }

    private fun startObserving() {
        if (closed || _active.value) return
        if (profileGuard != null && !profileGuard.isCurrent()) return
        _active.value = true
        _sendProblem.value = null
        safely { backend.start() }
        if (profileGuard != null) {
            revisionJob?.cancel()
            revisionJob = scope.launch {
                profileGuard.revision.collect { observed ->
                    profileGuard.accept(observed)
                }
            }
        }
        val target = _boundId.value
        if (target.isNotEmpty() && (needsBindOnStart || backend.currentConversation.value?.id?.trim() != target)) {
            safely { backend.selectConversation(target) }
        }
        needsBindOnStart = false
        observeJob?.cancel()
        val backendCore = combine(
            backend.currentConversation,
            backend.messages,
            backend.isLoadingConversation
        ) { current, messages, loading ->
            BackendCore(
                currentId = current?.id?.trim()?.takeIf { it.isNotEmpty() },
                messages = messages,
                loading = loading
            )
        }
        val backendRun = combine(
            backend.isStreaming,
            backend.activity,
            backend.conversationError
        ) { streaming, activity, error ->
            BackendRun(
                streaming = streaming,
                activity = activity,
                errorPresent = !error.isNullOrBlank()
            )
        }
        val backendState = combine(backendCore, backendRun) { core, run ->
            BackendState(
                currentId = core.currentId,
                messages = core.messages,
                loading = core.loading,
                streaming = run.streaming,
                activity = run.activity,
                errorPresent = run.errorPresent
            )
        }
        val gateState = combine(
            personaConfigured,
            approvalHandlerAvailable,
            modelReady,
            _sendProblem
        ) { persona, approvals, ready, sendProblem ->
            GateState(persona, approvals, ready, sendProblem)
        }
        observeJob = scope.launch {
            combine(backendState, gateState, _boundId, _active) { state, gate, bound, active ->
                val effectiveBound = adoptIfNeeded(state, bound)
                val boundNow = active && effectiveBound.isNotEmpty() && state.currentId == effectiveBound
                val readyForOutput = boundNow && !state.loading
                val canSendNow = readyForOutput && gate.persona && gate.approvals && gate.modelReady &&
                    !state.streaming && state.activity == ChatActivity.IDLE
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
                    messages = if (readyForOutput) {
                        state.messages.filter { it.conversationId == effectiveBound }
                    } else {
                        emptyList()
                    },
                    streaming = readyForOutput && state.streaming,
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
        if (bound.isEmpty() || current == null || current == bound) return bound
        val adopt = try {
            isIdAdoption(bound, current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            false
        }
        if (!adopt) return bound
        _boundId.value = current
        try {
            onConversationIdChanged(bound, current)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // the trusted mapping was applied; a persistence callback failing must not leak a raw error
        }
        return current
    }

    override fun send(text: String): Boolean {
        if (text.isBlank()) return false
        if (profileGuard != null && !profileGuard.isCurrent()) return false
        if (!_active.value || !canSend.value) return false
        val currentId = backend.currentConversation.value?.id?.trim()?.takeIf { it.isNotEmpty() }
        if (currentId == null || currentId != _boundId.value) return false
        if (!personaConfigured.value || !approvalHandlerAvailable.value || !modelReady.value) return false
        if (backend.isLoadingConversation.value || backend.isStreaming.value) return false
        if (backend.activity.value != ChatActivity.IDLE) return false
        return try {
            val accepted = backend.sendMessage(text, emptyList())
            _sendProblem.value = if (accepted) null else PROBLEM_SEND
            accepted
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            _sendProblem.value = PROBLEM_SEND
            false
        }
    }

    override fun stop() {
        if (!_active.value) return
        val currentId = backend.currentConversation.value?.id?.trim()?.takeIf { it.isNotEmpty() }
        if (currentId != _boundId.value) return
        safely { backend.stopStreaming() }
    }

    /** Releases the backend and stops observing; safe to call more than once. */
    fun close() = release()

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // backend/lifecycle failures are surfaced through backend state or the generic problem text
        }
    }

    private fun stopObserving(detachBackend: Boolean) {
        if (!_active.value && observeJob == null && revisionJob == null) return
        _active.value = false
        observeJob?.cancel()
        observeJob = null
        revisionJob?.cancel()
        revisionJob = null
        _messages.value = emptyList()
        _streaming.value = false
        _canSend.value = false
        _problem.value = null
        if (detachBackend) {
            needsBindOnStart = true
            safely { backend.detach() }
        }
    }

    private fun release() {
        if (closed) return
        closed = true
        stopObserving(detachBackend = false)
        removeLifecycleObserver()
        cleanup { backend.stop() }
        cleanup { backend.detach() }
    }

    private fun invalidateForProfileChange() {
        if (profileInvalidated || closed) return
        profileInvalidated = true
        closed = true
        stopObserving(detachBackend = false)
        removeLifecycleObserver()
        cleanup { backend.stop() }
        cleanup { backend.detach() }
        _problem.value = PROBLEM_PROFILE_CHANGED
        scope.cancel()
    }

    private fun addLifecycleObserverOnMain(lifecycleObserver: LifecycleEventObserver) {
        onMain {
            if (closed) return@onMain
            try {
                lifecycleOwner.lifecycle.addObserver(lifecycleObserver)
            } catch (_: Exception) {
                // observer registration is best effort; the session still fails closed
            }
        }
    }

    private fun removeLifecycleObserver() {
        val current = observer ?: return
        observer = null
        onMain {
            try {
                lifecycleOwner.lifecycle.removeObserver(current)
            } catch (_: Exception) {
                // the reference is already cleared; teardown must still complete
            }
        }
    }

    private fun onMain(block: () -> Unit) {
        val mainLooper = try {
            android.os.Looper.getMainLooper()
        } catch (_: Throwable) {
            null
        }
        val currentLooper = try {
            android.os.Looper.myLooper()
        } catch (_: Throwable) {
            null
        }
        val safeBlock = {
            try {
                block()
            } catch (_: Exception) {
                // lifecycle/main-thread failures must never abort teardown
            }
        }
        if (mainLooper == null || currentLooper == mainLooper) {
            safeBlock()
        } else {
            try {
                CoroutineScope(Dispatchers.Main.immediate).launch { safeBlock() }
            } catch (_: Exception) {
                // no main dispatcher: the caller already cleared its own reference
            }
        }
    }

    private inline fun cleanup(block: () -> Unit) {
        try {
            block()
        } catch (_: Exception) {
            // cleanup is best effort and must not stop the remaining teardown steps
        }
    }

    companion object {
        private const val PROBLEM_BACKEND = "The companion chat could not finish that request."
        private const val PROBLEM_NOT_READY = "The companion chat is not ready yet."
        private const val PROBLEM_PERSONA = "The companion is not configured yet."
        private const val PROBLEM_APPROVALS = "The companion cannot ask for approval right now."
        private const val PROBLEM_SEND = "The companion could not send that message."
        private const val PROBLEM_PROFILE_CHANGED = "The companion profile changed. Reopen the companion chat to continue."
    }
}
