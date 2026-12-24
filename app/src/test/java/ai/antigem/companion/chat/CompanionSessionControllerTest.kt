package ai.antigem.companion.chat

import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.MessageRole
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleObserver
import androidx.lifecycle.LifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic controller tests: a fake backend and lifecycle, no live agent or model. */
@OptIn(ExperimentalCoroutinesApi::class)
class CompanionSessionControllerTest {

    private class FakeLifecycleOwner : LifecycleOwner {
        private val observers = mutableListOf<LifecycleObserver>()
        private var lifecycleState = Lifecycle.State.INITIALIZED
        var addCalls = 0
        var removeCalls = 0
        var addFailure: Throwable? = null
        var removeFailure: Throwable? = null

        override val lifecycle: Lifecycle = object : Lifecycle() {
            override fun addObserver(observer: LifecycleObserver) {
                addCalls++
                addFailure?.let { throw it }
                observers += observer
            }

            override fun removeObserver(observer: LifecycleObserver) {
                removeCalls++
                removeFailure?.let { throw it }
                observers -= observer
            }

            override val currentState: Lifecycle.State get() = lifecycleState
        }

        private fun moveTo(next: Lifecycle.State, event: Lifecycle.Event) {
            lifecycleState = next
            observers.toList().forEach { (it as? LifecycleEventObserver)?.onStateChanged(this, event) }
        }

        fun start() = moveTo(Lifecycle.State.STARTED, Lifecycle.Event.ON_START)
        fun stop() = moveTo(Lifecycle.State.CREATED, Lifecycle.Event.ON_STOP)
        fun destroy() {
            if (lifecycleState == Lifecycle.State.DESTROYED) return
            moveTo(Lifecycle.State.DESTROYED, Lifecycle.Event.ON_DESTROY)
        }
    }

    private class FakeBackend(initialId: String) : AgentChatBackend {
        override val kind: AgentKind = AgentKind.CLAUDE
        override val conversations = MutableStateFlow(listOf(Conversation(id = initialId, title = initialId)))
        override val currentConversation = MutableStateFlow<Conversation?>(Conversation(id = initialId, title = initialId))
        override val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        override val isStreaming = MutableStateFlow(false)
        override val isLoadingConversation = MutableStateFlow(false)
        override val conversationError = MutableStateFlow<String?>(null)
        override val activity = MutableStateFlow(ChatActivity.IDLE)

        val sent = mutableListOf<String>()
        val selectCalls = mutableListOf<String>()
        var startCalls = 0
        var stopCalls = 0
        var detachCalls = 0
        var stopStreamingCalls = 0
        var acceptSend = true
        var sendFailure: Throwable? = null
        var startFailure: Throwable? = null

        override fun startNewChat() {}
        override fun selectConversation(id: String) {
            selectCalls += id
        }

        override fun sendMessage(content: String) {
            sent += content
        }

        override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
            sendFailure?.let { throw it }
            if (!acceptSend) return false
            sent += content
            return true
        }

        override fun stopStreaming() {
            stopStreamingCalls++
        }

        override fun deleteConversation(id: String) {}
        override fun forkConversation(id: String) {}
        override fun retryConnections() {}
        override fun onAppForegrounded() {}

        override fun start() {
            startCalls++
            startFailure?.let { throw it }
        }

        override fun stop() {
            stopCalls++
        }

        override fun detach() {
            detachCalls++
        }
    }

    private class Fixture(
        val backend: FakeBackend,
        val lifecycle: FakeLifecycleOwner,
        val scope: CoroutineScope,
        val persona: MutableStateFlow<Boolean>,
        val approvals: MutableStateFlow<Boolean>,
        val controller: CompanionSessionController,
        val changedIds: MutableList<Pair<String, String>>
    ) {
        fun close() {
            scope.cancel()
            lifecycle.destroy()
        }
    }

    private fun TestScope.fixture(
        id: String,
        persona: Boolean = true,
        approvals: Boolean = true,
        profileGuard: CompanionProfileGuard? = null,
        modelReady: MutableStateFlow<Boolean> = MutableStateFlow(true),
        isIdAdoption: (String, String) -> Boolean = { _, _ -> false }
    ): Fixture {
        val backend = FakeBackend(id)
        val lifecycle = FakeLifecycleOwner()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val personaFlow = MutableStateFlow(persona)
        val approvalFlow = MutableStateFlow(approvals)
        val changed = mutableListOf<Pair<String, String>>()
        val controller = CompanionSessionController(
            backend = backend,
            conversationId = id,
            lifecycleOwner = lifecycle,
            scope = scope,
            personaConfigured = personaFlow,
            approvalHandlerAvailable = approvalFlow,
            profileGuard = profileGuard,
            isIdAdoption = isIdAdoption,
            onConversationIdChanged = { oldId, newId -> changed += oldId to newId },
            modelReady = modelReady
        )
        lifecycle.start()
        advanceUntilIdle()
        return Fixture(backend, lifecycle, scope, personaFlow, approvalFlow, controller, changed)
    }

    private fun message(conversationId: String, content: String) =
        ChatMessage(conversationId = conversationId, role = MessageRole.USER, content = content)

    @Test
    fun unrelatedChatSwitchIsRejectedAndStaleMessagesNeverLeak() = runTest {
        val fx = fixture("chat-A")
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello A"))
            advanceUntilIdle()
            assertEquals(listOf("hello A"), fx.controller.messages.value.map { it.content })
            assertTrue(fx.controller.canSend.value)

            fx.backend.currentConversation.value = Conversation(id = "chat-B", title = "B")
            fx.backend.messages.value = listOf(message("chat-A", "stale A"), message("chat-B", "from B"))
            advanceUntilIdle()

            assertEquals("chat-A", fx.controller.conversationId.value)
            assertTrue(fx.controller.messages.value.isEmpty())
            assertFalse(fx.controller.canSend.value)
            assertTrue(fx.controller.problem.value != null)
            assertFalse(fx.controller.send("must not send"))
            assertTrue(fx.backend.sent.isEmpty())

            // A late stale event from the old chat still cannot leak while the backend is on chat-B.
            fx.backend.messages.value = listOf(message("chat-A", "late A"))
            advanceUntilIdle()
            assertTrue(fx.controller.messages.value.isEmpty())
        } finally {
            fx.close()
        }
    }

    @Test
    fun defaultMappingRefusesKnownTemporaryPrefixes() = runTest {
        val fx = fixture("codex-new-1")
        try {
            fx.backend.currentConversation.value = Conversation(id = "thread-1", title = "thread")
            fx.backend.messages.value = listOf(message("thread-1", "should not leak"))
            advanceUntilIdle()

            assertEquals("codex-new-1", fx.controller.conversationId.value)
            assertTrue(fx.controller.messages.value.isEmpty())
            assertFalse(fx.controller.canSend.value)
        } finally {
            fx.close()
        }
    }

    @Test
    fun explicitExactMappingAdoptsAndLoadingHidesStaleMessages() = runTest {
        val fx = fixture(
            id = "temp-A",
            isIdAdoption = { oldId, newId -> oldId == "temp-A" && newId == "persistent-A" }
        )
        try {
            fx.backend.messages.value = listOf(message("temp-A", "draft"))
            advanceUntilIdle()
            assertEquals("temp-A", fx.controller.conversationId.value)
            assertEquals(listOf("draft"), fx.controller.messages.value.map { it.content })

            fx.backend.isLoadingConversation.value = true
            fx.backend.currentConversation.value = Conversation(id = "persistent-A", title = "A")
            // Stale messages still carry the old id while the adopted chat is loading.
            fx.backend.messages.value = listOf(message("temp-A", "draft"))
            advanceUntilIdle()

            assertEquals("persistent-A", fx.controller.conversationId.value)
            assertEquals(listOf("temp-A" to "persistent-A"), fx.changedIds)
            assertTrue(fx.controller.messages.value.isEmpty())
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("blocked while loading"))
            assertTrue(fx.backend.sent.isEmpty())

            fx.backend.messages.value = listOf(message("persistent-A", "draft"), message("persistent-A", "reply"))
            fx.backend.isLoadingConversation.value = false
            advanceUntilIdle()
            assertEquals(listOf("draft", "reply"), fx.controller.messages.value.map { it.content })
            assertTrue(fx.controller.canSend.value)
            assertEquals(listOf("temp-A" to "persistent-A"), fx.changedIds)

            // Any other old/new pair is still denied.
            fx.backend.currentConversation.value = Conversation(id = "other-chat", title = "other")
            fx.backend.messages.value = listOf(message("other-chat", "must not leak"))
            advanceUntilIdle()
            assertEquals("persistent-A", fx.controller.conversationId.value)
            assertTrue(fx.controller.messages.value.isEmpty())
            assertFalse(fx.controller.canSend.value)
        } finally {
            fx.close()
        }
    }

    @Test
    fun pendingApprovalAndQuestionBlockReactiveAndDirectSend() = runTest {
        val fx = fixture("chat-A")
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)

            fx.backend.activity.value = ChatActivity.WAITING_APPROVAL
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("blocked approval"))
            assertTrue(fx.backend.sent.isEmpty())

            fx.backend.activity.value = ChatActivity.WAITING_QUESTION
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("blocked question"))
            assertTrue(fx.backend.sent.isEmpty())

            fx.backend.activity.value = ChatActivity.IDLE
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)
            assertTrue(fx.controller.send("allowed"))
            assertEquals(listOf("allowed"), fx.backend.sent)
        } finally {
            fx.close()
        }
    }

    @Test
    fun allGatesAreReactiveAndCheckedDirectly() = runTest {
        val fx = fixture("chat-A", persona = false, approvals = true)
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("no persona"))

            fx.persona.value = true
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)

            fx.approvals.value = false
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("no approval handler"))
            fx.approvals.value = true
            advanceUntilIdle()

            fx.backend.isLoadingConversation.value = true
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("loading"))
            fx.backend.isLoadingConversation.value = false
            advanceUntilIdle()

            fx.backend.isStreaming.value = true
            advanceUntilIdle()
            assertTrue(fx.controller.streaming.value)
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("streaming"))
            fx.controller.stop()
            assertEquals(1, fx.backend.stopStreamingCalls)
            fx.backend.isStreaming.value = false
            advanceUntilIdle()

            fx.lifecycle.stop()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("stopped"))
            assertEquals(1, fx.backend.detachCalls)
            assertTrue(fx.backend.sent.isEmpty())
        } finally {
            fx.close()
        }
    }

    @Test
    fun stopOnlyActsOnTheBoundConversationAndLifecycleReleasesBackend() = runTest {
        val fx = fixture("chat-A")
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            fx.controller.stop()
            assertEquals(1, fx.backend.stopStreamingCalls)

            fx.backend.currentConversation.value = Conversation(id = "chat-B", title = "B")
            advanceUntilIdle()
            fx.controller.stop()
            assertEquals(1, fx.backend.stopStreamingCalls)

            fx.backend.currentConversation.value = Conversation(id = "chat-A", title = "A")
            advanceUntilIdle()
            assertEquals(0, fx.backend.detachCalls)
            fx.lifecycle.stop()
            assertEquals(1, fx.backend.detachCalls)
            fx.lifecycle.start()
            advanceUntilIdle()
            assertEquals(listOf("chat-A"), fx.backend.selectCalls)
            fx.lifecycle.destroy()
            assertEquals(1, fx.backend.stopCalls)
            assertEquals(2, fx.backend.detachCalls)
        } finally {
            fx.close()
        }
    }

    @Test
    fun cancellationIsNotSwallowed() = runTest {
        val fx = fixture("chat-A")
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            fx.backend.sendFailure = CancellationException("cancel")
            assertThrows(CancellationException::class.java) { fx.controller.send("hello") }
        } finally {
            fx.close()
        }
    }

    @Test
    fun lifecycleStartCancellationIsNotSwallowed() = runTest {
        val backend = FakeBackend("chat-A").apply { startFailure = CancellationException("cancel") }
        val lifecycle = FakeLifecycleOwner()
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        try {
            CompanionSessionController(
                backend = backend,
                conversationId = "chat-A",
                lifecycleOwner = lifecycle,
                scope = scope,
                personaConfigured = MutableStateFlow(true),
                approvalHandlerAvailable = MutableStateFlow(true)
            )
            assertThrows(CancellationException::class.java) { lifecycle.start() }
        } finally {
            scope.cancel()
            lifecycle.destroy()
        }
    }

    @Test
    fun activeFollowsLifecycleAndCloseReleasesOnce() = runTest {
        val fx = fixture("chat-A")
        try {
            assertTrue(fx.controller.active.value)
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)

            fx.lifecycle.stop()
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.send("while stopped"))

            fx.lifecycle.start()
            advanceUntilIdle()
            assertTrue(fx.controller.active.value)
            assertTrue(fx.controller.canSend.value)

            fx.controller.close()
            fx.controller.close()
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("after close"))
            assertTrue(fx.backend.sent.isEmpty())
        } finally {
            fx.close()
        }
    }

    @Test
    fun profileRevisionChangeGatesSendSynchronouslyBeforeObserverRuns() = runTest {
        val revision = MutableStateFlow(1L)
        val guard = CompanionProfileGuard(expectedRevision = 1L, revision = revision)
        val fx = fixture("chat-A", profileGuard = guard)
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)
            assertFalse(fx.controller.requiresReopen.value)

            revision.value = 2L
            // No scheduler advance: the synchronous gate itself must fail closed and tear down.
            assertFalse(fx.controller.send("must not send"))
            assertTrue(fx.backend.sent.isEmpty())
            assertTrue(fx.controller.requiresReopen.value)
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.canSend.value)
            assertNotNull(fx.controller.problem.value)
            assertTrue(fx.backend.stopCalls >= 1)
            assertTrue(fx.backend.detachCalls >= 1)
            assertFalse(fx.controller.send("still blocked"))
        } finally {
            fx.close()
        }
    }

    @Test
    fun profileRevisionChangeTearsDownActiveSessionFromObserver() = runTest {
        val revision = MutableStateFlow(1L)
        val guard = CompanionProfileGuard(expectedRevision = 1L, revision = revision)
        val fx = fixture("chat-A", profileGuard = guard)
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)

            revision.value = 2L
            advanceUntilIdle()

            assertTrue(fx.controller.requiresReopen.value)
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.canSend.value)
            assertNotNull(fx.controller.problem.value)
            assertTrue(fx.backend.sent.isEmpty())
            assertTrue(fx.backend.stopCalls >= 1)
            assertTrue(fx.backend.detachCalls >= 1)
            assertFalse(fx.controller.send("must not send after teardown"))
        } finally {
            fx.close()
        }
    }

    @Test
    fun staleProfileGuardPreventsRestart() = runTest {
        val revision = MutableStateFlow(1L)
        val guard = CompanionProfileGuard(expectedRevision = 1L, revision = revision)
        val fx = fixture("chat-A", profileGuard = guard)
        try {
            advanceUntilIdle()
            fx.lifecycle.stop()
            revision.value = 2L
            fx.lifecycle.start()
            advanceUntilIdle()

            assertFalse(fx.controller.active.value)
            assertTrue(fx.controller.requiresReopen.value)
            assertEquals(1, fx.backend.startCalls)
            assertTrue(fx.backend.sent.isEmpty())
        } finally {
            fx.close()
        }
    }

    @Test
    fun modelReadinessGatesCanSendAndSend() = runTest {
        val modelReady = MutableStateFlow(false)
        val fx = fixture("chat-A", modelReady = modelReady)
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("too early"))
            assertTrue(fx.backend.sent.isEmpty())

            modelReady.value = true
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)
            assertTrue(fx.controller.send("ready"))
            assertEquals(listOf("ready"), fx.backend.sent)

            modelReady.value = false
            advanceUntilIdle()
            assertFalse(fx.controller.canSend.value)
            assertFalse(fx.controller.send("not ready again"))
            assertEquals(listOf("ready"), fx.backend.sent)
        } finally {
            fx.close()
        }
    }

    @Test
    fun profileTeardownCompletesWhenRemoveObserverFails() = runTest {
        val revision = MutableStateFlow(1L)
        val guard = CompanionProfileGuard(expectedRevision = 1L, revision = revision)
        val fx = fixture("chat-A", profileGuard = guard)
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            assertTrue(fx.controller.canSend.value)

            fx.lifecycle.removeFailure = IllegalStateException("off main thread")
            revision.value = 2L
            advanceUntilIdle()

            assertEquals(1, fx.lifecycle.removeCalls)
            assertTrue(guard.requiresReopen.value)
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.canSend.value)
            assertNotNull(fx.controller.problem.value)
            assertTrue(fx.backend.stopCalls >= 1)
            assertTrue(fx.backend.detachCalls >= 1)
        } finally {
            fx.close()
        }
    }

    @Test
    fun closeCompletesWhenRemoveObserverFails() = runTest {
        val fx = fixture("chat-A")
        try {
            fx.backend.messages.value = listOf(message("chat-A", "hello"))
            advanceUntilIdle()
            fx.lifecycle.removeFailure = IllegalStateException("off main thread")

            fx.controller.close()

            assertEquals(1, fx.lifecycle.removeCalls)
            assertFalse(fx.controller.active.value)
            assertFalse(fx.controller.canSend.value)
            assertTrue(fx.backend.stopCalls >= 1)
            assertTrue(fx.backend.detachCalls >= 1)
        } finally {
            fx.close()
        }
    }
}
