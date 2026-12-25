package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionConfig
import ai.antigem.companion.profile.CompanionProfile
import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.opencode.OpenCodeTranscript
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.chat.PendingToolApproval
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic multi-harness policy tests: no Android, no network and no live backend. */
class CompanionMultiHarnessTest {

    private class FakeSource(
        var harness: String,
        var model: String,
        var context: String? = "## Persona\nYou are Gemini Chan."
    ) : CompanionSessionSource {
        val calls = mutableListOf<String>()
        override suspend fun readRevision(id: String): Long {
            calls += "revision"
            return 1L
        }

        override suspend fun readProfile(id: String): CompanionProfile {
            calls += "profile"
            return CompanionProfile(
                id = id,
                persona = "You are Gemini Chan.",
                config = CompanionConfig(harness = harness, model = model)
            )
        }

        override suspend fun readContext(id: String, maxEpisodes: Int, maxBytes: Int): String? {
            calls += "context"
            return context
        }

        override suspend fun readSessionBinding(id: String): CompanionSessionBinding? {
            calls += "binding"
            return null
        }

        override suspend fun compareAndSetSessionBinding(
            id: String,
            expectedRevision: Long,
            expected: CompanionSessionBinding?,
            desired: CompanionSessionBinding?
        ): Boolean = false

        override suspend fun observeRevision(id: String): StateFlow<Long> = MutableStateFlow(1L)
    }

    private class FakeAgentBackend(
        private val backendKind: AgentKind = AgentKind.OPENCODE
    ) : AgentChatBackend {
        override val kind = backendKind
        override val conversations = MutableStateFlow<List<Conversation>>(emptyList())
        override val currentConversation = MutableStateFlow<Conversation?>(null)
        override val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        override val isStreaming = MutableStateFlow(false)
        override val isLoadingConversation = MutableStateFlow(false)
        override val conversationError = MutableStateFlow<String?>(null)
        val sent = mutableListOf<String>()
        val selectedEfforts = mutableListOf<String>()
        var accept = true

        override fun selectEffort(effort: String) {
            selectedEfforts += effort
        }

        override fun startNewChat() {}
        override fun selectConversation(id: String) {}
        override fun sendMessage(content: String) {
            sendMessage(content, emptyList())
        }

        override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean {
            if (!accept) return false
            sent += content
            return true
        }

        override fun stopStreaming() {}
        override fun deleteConversation(id: String) {}
        override fun forkConversation(id: String) {}
        override fun retryConnections() {}
        override fun onAppForegrounded() {}
    }

    @Test
    fun modelValidationIsExactPerHarness() {
        assertTrue(isSupportedLocalCodexModel("gpt-5.2"))
        assertFalse(isSupportedLocalCodexModel("openai/gpt-5.2"))
        assertFalse(isSupportedLocalCodexModel(" gpt-5.2"))

        assertTrue(isSupportedOpenCodeModel("openai/gpt-5.2"))
        assertTrue(isSupportedOpenCodeModel("anthropic/claude-sonnet-4"))
        assertTrue(isSupportedOpenCodeModel("openrouter/anthropic/claude-sonnet-4"))
        assertFalse(isSupportedOpenCodeModel("gpt-5.2"))
        assertFalse(isSupportedOpenCodeModel("openai/"))
        assertFalse(isSupportedOpenCodeModel("openai//gpt-5"))
        assertFalse(isSupportedOpenCodeModel("openai/gpt 5"))

        assertTrue(isSupportedAgyModel("MODEL_PLACEHOLDER_M319"))
        assertTrue(isSupportedAgyModel("gemini-3-pro-high"))
        assertFalse(isSupportedAgyModel("@gemini-3-pro"))
        assertFalse(isSupportedAgyModel("gemini 3"))
        assertFalse(isSupportedAgyModel(""))
    }

    @Test
    fun openReadValidatesHarnessAndPerHarnessModelBeforeContextOrBinding() = kotlinx.coroutines.test.runTest {
        val unsupported = FakeSource("unknown", "model-x")
        assertEquals(
            CompanionOpenResult.Unavailable(CompanionUnavailableReason.UNSUPPORTED_HARNESS),
            readCompanionOpen(unsupported, "gemini-chan", null, "host-1")
        )
        assertEquals(listOf("revision", "profile"), unsupported.calls)

        val badOpenCode = FakeSource(OPENCODE_COMPANION_HARNESS, "not-a-provider-model")
        assertEquals(
            CompanionOpenResult.Unavailable(CompanionUnavailableReason.UNSUPPORTED_MODEL),
            readCompanionOpen(badOpenCode, "gemini-chan", null, "host-1")
        )
        assertEquals(listOf("revision", "profile"), badOpenCode.calls)

        val goodOpenCode = FakeSource(OPENCODE_COMPANION_HARNESS, "openai/gpt-5.2")
        assertTrue(readCompanionOpen(goodOpenCode, "gemini-chan", null, "host-1") is CompanionOpenResult.Ready)
        assertEquals(listOf("revision", "profile", "context", "binding"), goodOpenCode.calls)

        val goodAgy = FakeSource(AGY_COMPANION_HARNESS, "gemini-3-pro-high")
        assertTrue(readCompanionOpen(goodAgy, "gemini-chan", "gemini-3-pro-high", "host-1") is CompanionOpenResult.Ready)
        assertEquals(
            CompanionOpenResult.Unavailable(CompanionUnavailableReason.UNSUPPORTED_MODEL),
            readCompanionOpen(goodAgy, "gemini-chan", "other-model", "host-1")
        )
    }

    @Test
    fun contextIsPrependedOnceOnFirstAcceptedFreshTurnOnly() {
        val delegate = FakeAgentBackend()
        val fresh = CompanionContextBackend(delegate, "<companion_context>\npersona\n</companion_context>", injectOnFirstTurn = true)
        delegate.accept = false
        assertFalse(fresh.sendMessage("first rejected", emptyList()))
        assertTrue(delegate.sent.isEmpty())

        delegate.accept = true
        assertTrue(fresh.sendMessage("hello", emptyList()))
        assertTrue(fresh.sendMessage("again", emptyList()))
        assertEquals(
            listOf(
                "<companion_context>\npersona\n</companion_context>\n\nhello",
                "again"
            ),
            delegate.sent
        )

        val resumedDelegate = FakeAgentBackend()
        val resumed = CompanionContextBackend(resumedDelegate, "ignored", injectOnFirstTurn = false)
        assertTrue(resumed.sendMessage("resumed", emptyList()))
        assertEquals(listOf("resumed"), resumedDelegate.sent)

        assertTrue(prependCompanionContext("", "plain") == "plain")
    }

    @Test
    fun runtimeDigestIsInjectedFreshOnEveryTurnWhileCompanionContextIsInjectedOnce() {
        val delegate = FakeAgentBackend()
        var turn = 0
        val backend = CompanionContextBackend(
            delegate = delegate,
            instructions = "<companion_context>\npersona\n</companion_context>",
            injectOnFirstTurn = true,
            runtimeDigestProvider = {
                turn++
                "<runtime_state>\nScreen: Screen$turn\n</runtime_state>"
            }
        )

        delegate.accept = false
        assertFalse(backend.sendMessage("rejected", emptyList()))
        assertTrue(delegate.sent.isEmpty())

        delegate.accept = true
        assertTrue(backend.sendMessage("first", emptyList()))
        assertTrue(backend.sendMessage("second", emptyList()))

        assertEquals(
            listOf(
                "<companion_context>\npersona\n</companion_context>\n\n<runtime_state>\nScreen: Screen2\n</runtime_state>\n\nfirst",
                "<runtime_state>\nScreen: Screen3\n</runtime_state>\n\nsecond"
            ),
            delegate.sent
        )

        val digestOnlyDelegate = FakeAgentBackend(AgentKind.CODEX)
        val digestOnly = CompanionContextBackend(
            delegate = digestOnlyDelegate,
            instructions = "",
            injectOnFirstTurn = false,
            runtimeDigestProvider = { "<runtime_state>\nScreen: Terminal\n</runtime_state>" }
        )
        assertTrue(digestOnly.sendMessage("ping", emptyList()))
        assertEquals(
            listOf("<runtime_state>\nScreen: Terminal\n</runtime_state>\n\nping"),
            digestOnlyDelegate.sent
        )
    }

    @Test
    fun openCodePermissionMapsToNormalizedApprovalWithExactToken() {
        val permission = OpenCodeTranscript.Permission(
            id = "perm-1",
            sessionId = "conv-open",
            action = "bash",
            resources = listOf("/tmp/project", ""),
            save = listOf("session"),
            toolCallId = "tool-1",
            messageId = "msg-1",
            metadata = JsonObject(emptyMap())
        )
        val mapped = openCodePendingRequest(permission)
        assertEquals("perm-1", mapped.id)
        assertEquals(OPENCODE_COMPANION_HARNESS, mapped.harness)
        assertFalse(mapped.isQuestion)
        assertEquals(permission, mapped.token)
        assertTrue(mapped.approvalSpec!!.allowAllowed)
        assertEquals("bash", mapped.approvalSpec!!.target)
        assertEquals(listOf("/tmp/project"), mapped.approvalSpec!!.fields.map { it.value })
        assertEquals(mapped, openCodePendingRequest(permission))
        assertNotEquals(permission, OpenCodeTranscript.Permission(
            "perm-1", "conv-open", "bash", listOf("/tmp/project"), listOf("session"),
            "tool-1", "msg-1", JsonObject(emptyMap())
        ))
    }

    @Test
    fun agyApprovalMapsCommandAndQuestionFailsClosed() {
        val tool = ToolCall(
            id = "tool-9",
            name = "run_command",
            toolType = ToolType.BASH,
            command = "ls -la",
            status = "PENDING_APPROVAL",
            stepIndex = 3
        )
        val approval = PendingToolApproval(tool, "msg-9")
        val mapped = agyPendingRequest(approval)
        assertEquals("msg-9:tool-9", mapped.id)
        assertEquals(AGY_COMPANION_HARNESS, mapped.harness)
        assertFalse(mapped.isQuestion)
        assertEquals(approval, mapped.token)
        assertEquals("$ ls -la", mapped.approvalSpec!!.preview)
        assertTrue(mapped.approvalSpec!!.allowAllowed)

        val question = PendingToolApproval(
            ToolCall(
                id = "tool-q",
                name = "ask_question",
                toolType = ToolType.ASK_CHOICE,
                command = "",
                status = "PENDING_APPROVAL",
                stepIndex = 4
            ),
            "msg-q"
        )
        assertFalse(agyPendingRequest(question).approvalSpec!!.allowAllowed)
    }
    @Test
    fun effortAppliesBestEffortToOpenCodeAndCodexAndNeverFails() {
        val openCode = FakeAgentBackend(AgentKind.OPENCODE)
        applyCompanionEffort(openCode, "openai/gpt-5.2", "high")
        assertEquals(listOf("high"), openCode.selectedEfforts)
        applyCompanionEffort(openCode, "openai/gpt-5.2", "   ")
        assertEquals(listOf("high"), openCode.selectedEfforts)

        val codex = FakeAgentBackend(AgentKind.CODEX)
        applyCompanionEffort(codex, "gpt-5.2", "medium")
        assertEquals(listOf("medium"), codex.selectedEfforts)

        val agy = FakeAgentBackend(AgentKind.AGY)
        applyCompanionEffort(agy, "gemini-3-pro-high", "high")
        assertTrue(agy.selectedEfforts.isEmpty())

        val throwing = object : AgentChatBackend {
            override val kind = AgentKind.CODEX
            override val conversations = MutableStateFlow<List<Conversation>>(emptyList())
            override val currentConversation = MutableStateFlow<Conversation?>(null)
            override val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
            override val isStreaming = MutableStateFlow(false)
            override val isLoadingConversation = MutableStateFlow(false)
            override val conversationError = MutableStateFlow<String?>(null)
            override fun startNewChat() {}
            override fun selectConversation(id: String) {}
            override fun sendMessage(content: String) {}
            override fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean = false
            override fun stopStreaming() {}
            override fun deleteConversation(id: String) {}
            override fun forkConversation(id: String) {}
            override fun retryConnections() {}
            override fun onAppForegrounded() {}
            override fun selectEffort(effort: String) {
                throw IllegalStateException("unsupported")
            }
        }
        applyCompanionEffort(throwing, "gpt-5.2", "high")
    }

}
