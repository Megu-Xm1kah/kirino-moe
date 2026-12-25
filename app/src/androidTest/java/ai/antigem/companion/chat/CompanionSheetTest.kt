package ai.antigem.companion.chat

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertExists
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertDoesNotExist
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.data.agent.codex.CodexPending
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.theme.GeminiTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompanionSheetTest {
    @get:Rule
    val compose = createComposeRule()

    private class FakeCompanionSession(
        initialMessages: List<ChatMessage> = emptyList(),
        initialStreaming: Boolean = false,
        initialCanSend: Boolean = true,
        initialProblem: String? = null,
        private val acceptSend: (String) -> Boolean = { true }
    ) : CompanionSession {
        private val _messages = MutableStateFlow(initialMessages)
        override val messages: StateFlow<List<ChatMessage>> = _messages

        private val _streaming = MutableStateFlow(initialStreaming)
        override val streaming: StateFlow<Boolean> = _streaming

        private val _canSend = MutableStateFlow(initialCanSend)
        override val canSend: StateFlow<Boolean> = _canSend

        private val _problem = MutableStateFlow(initialProblem)
        override val problem: StateFlow<String?> = _problem

        val sent = mutableListOf<String>()
        var stopCount = 0
            private set

        override fun send(text: String): Boolean {
            sent += text
            return acceptSend(text)
        }

        override fun stop() {
            stopCount++
        }

        fun setMessages(value: List<ChatMessage>) {
            _messages.value = value
        }

        fun setStreaming(value: Boolean) {
            _streaming.value = value
        }

        fun setCanSend(value: Boolean) {
            _canSend.value = value
        }
    }

    private class FakeCompanionRequests(
        initialApprovals: List<CompanionPendingRequest> = emptyList(),
        initialQuestions: List<CompanionPendingRequest> = emptyList(),
        private val decideResult: (CompanionPendingRequest, Boolean) -> Boolean = { _, _ -> true },
        private val answerResult: (CompanionPendingRequest, Map<String, List<String>>?) -> Boolean = { _, _ -> true }
    ) : CompanionRequests {
        private val _pendingApprovals = MutableStateFlow(initialApprovals)
        override val pendingApprovals: StateFlow<List<CompanionPendingRequest>> = _pendingApprovals

        private val _pendingQuestions = MutableStateFlow(initialQuestions)
        override val pendingQuestions: StateFlow<List<CompanionPendingRequest>> = _pendingQuestions

        val decisionCalls = mutableListOf<Pair<String, Boolean>>()
        val decisionRequests = mutableListOf<CompanionPendingRequest>()
        val answerCalls = mutableListOf<Pair<String, Map<String, List<String>>?>>()
        val answerRequests = mutableListOf<CompanionPendingRequest>()
        val handlerReadiness = mutableListOf<Boolean>()

        override fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean {
            decisionCalls += request.id to allow
            decisionRequests += request
            return decideResult(request, allow)
        }

        override fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean {
            answerCalls += request.id to answers
            answerRequests += request
            return answerResult(request, answers)
        }

        override fun setApprovalHandlerAvailable(available: Boolean) {
            handlerReadiness += available
        }

        fun setApprovals(value: List<CompanionPendingRequest>) {
            _pendingApprovals.value = value
        }

        fun setQuestions(value: List<CompanionPendingRequest>) {
            _pendingQuestions.value = value
        }
    }

    private fun message(id: String, role: MessageRole, content: String): ChatMessage =
        ChatMessage(id = id, conversationId = "companion-test", role = role, content = content)

    private fun pending(
        key: String,
        method: String,
        params: kotlinx.serialization.json.JsonObject,
        threadId: String = "companion-thread",
        turnId: String = "turn-1",
        itemId: String = "item-1"
    ): CompanionPendingRequest = codexPendingRequest(
        CodexPending(
            key = key,
            method = method,
            params = params,
            threadId = threadId,
            turnId = turnId,
            itemId = itemId
        )
    )

    private fun commandApproval(
        key: String = "approval-1",
        command: String = "rm -rf build",
        cwd: String = "/tmp/project",
        reason: String = "clean build output",
        threadId: String = "companion-thread",
        turnId: String = "turn-1"
    ): CompanionPendingRequest = pending(
        key,
        "item/commandExecution/requestApproval",
        buildJsonObject {
            put("command", command)
            put("cwd", cwd)
            put("reason", reason)
        },
        threadId = threadId,
        turnId = turnId
    )

    private fun questionRequest(
        key: String = "question-1",
        prompt: String = "Pick database",
        options: List<String> = listOf("SQLite", "Postgres"),
        isSecret: Boolean = false,
        threadId: String = "companion-thread",
        turnId: String = "turn-1"
    ): CompanionPendingRequest = pending(
        key,
        "item/tool/requestUserInput",
        buildJsonObject {
            put(
                "questions",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "db")
                            put("header", "Database")
                            put("question", prompt)
                            put("isOther", true)
                            put("isSecret", isSecret)
                            put("options", JsonArray(options.map { buildJsonObject { put("label", it) } }))
                        }
                    )
                )
            )
        },
        threadId = threadId,
        turnId = turnId
    )

    private fun twoQuestionRequest(key: String = "question-multi"): CompanionPendingRequest = pending(
        key,
        "item/tool/requestUserInput",
        buildJsonObject {
            put(
                "questions",
                JsonArray(
                    listOf(
                        buildJsonObject {
                            put("id", "db")
                            put("question", "Pick database")
                            put("options", JsonArray(listOf("SQLite", "Postgres").map {
                                buildJsonObject { put("label", it) }
                            }))
                        },
                        buildJsonObject {
                            put("id", "region")
                            put("question", "Pick region")
                            put("options", JsonArray(listOf("EU", "US").map {
                                buildJsonObject { put("label", it) }
                            }))
                        }
                    )
                )
            )
        }
    )

    private fun ComposeContentTestRule.setCompanion(
        session: CompanionSession,
        requests: CompanionRequests? = null,
        snapshot: CompanionActivitySnapshot? = null,
        draftHolder: CompanionDraftHolder? = null,
        onDismiss: () -> Unit = {}
    ) {
        setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = session,
                    draftHolder = draftHolder,
                    snapshot = snapshot,
                    requests = requests,
                    onDismiss = onDismiss
                )
            }
        }
    }

    private fun ComposeContentTestRule.awaitText(text: String) {
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun ComposeContentTestRule.draftText(): String =
        onNode(hasSetTextAction()).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text

    private fun ComposeContentTestRule.editableText(description: String): String =
        onNodeWithContentDescription(description).fetchSemanticsNode()
            .config[SemanticsProperties.EditableText].text

    private fun ComposeContentTestRule.awaitEditableText(description: String, expected: String) {
        waitUntil(timeoutMillis = 5_000) {
            runCatching { editableText(description) == expected }.getOrDefault(false)
        }
    }

    @Test
    fun toolSystemSummaryMessagesAreNeverRendered() {
        val session = FakeCompanionSession(
            initialMessages = listOf(
                message("1", MessageRole.USER, "User visible message"),
                message("2", MessageRole.ASSISTANT, "Assistant visible message"),
                message("3", MessageRole.TOOL, "SECRET_TOOL_OUTPUT"),
                message("4", MessageRole.SYSTEM, "SECRET_SYSTEM_PROMPT"),
                message("5", MessageRole.SUMMARY, "SECRET_SUMMARY_TEXT")
            )
        )
        compose.setCompanion(session)

        compose.awaitText("User visible message")
        compose.awaitText("Assistant visible message")
        compose.onNodeWithText("SECRET_TOOL_OUTPUT", substring = true).assertDoesNotExist()
        compose.onNodeWithText("SECRET_SYSTEM_PROMPT", substring = true).assertDoesNotExist()
        compose.onNodeWithText("SECRET_SUMMARY_TEXT", substring = true).assertDoesNotExist()
    }

    @Test
    fun swappingSessionDropsPreviousMessagesAndLocalDraft() {
        val sessionA = FakeCompanionSession(
            initialMessages = listOf(
                message("a1", MessageRole.USER, "Session A message"),
                message("a2", MessageRole.ASSISTANT, "Session A reply")
            )
        )
        val sessionB = FakeCompanionSession(
            initialMessages = listOf(
                message("b1", MessageRole.USER, "Session B message"),
                message("b2", MessageRole.ASSISTANT, "Session B reply")
            )
        )
        val current = mutableStateOf<CompanionSession>(sessionA)
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(session = current.value, onDismiss = {})
            }
        }

        compose.awaitText("Session A message")
        compose.onNode(hasSetTextAction()).performTextInput("draft from A")
        assertEquals("draft from A", compose.draftText())

        compose.runOnIdle { current.value = sessionB }

        compose.awaitText("Session B message")
        compose.onNodeWithText("Session A message", substring = true).assertDoesNotExist()
        compose.onNodeWithText("Session A reply", substring = true).assertDoesNotExist()
        assertEquals("", compose.draftText())
    }

    @Test
    fun explicitDraftHolderSurvivesDismissAndReopenForSameSession() {
        val session = FakeCompanionSession()
        val holder = CompanionDraftHolder()
        val visible = mutableStateOf(true)
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                if (visible.value) {
                    CompanionSheet(
                        session = session,
                        draftHolder = holder,
                        onDismiss = { visible.value = false }
                    )
                }
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("keep this draft")
        assertEquals("keep this draft", compose.draftText())

        compose.onNodeWithContentDescription(L.settings.companionSheet.close).performClick()
        compose.waitUntil(timeoutMillis = 5_000) { !visible.value }

        compose.runOnIdle { visible.value = true }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("keep this draft", compose.draftText())
    }

    @Test
    fun rejectedSendRetainsDraft() {
        val session = FakeCompanionSession(initialCanSend = true, acceptSend = { false })
        compose.setCompanion(session)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("do not lose me")
        compose.onNodeWithContentDescription(L.settings.companionSheet.send).performClick()
        compose.waitForIdle()

        assertEquals(listOf("do not lose me"), session.sent)
        assertEquals("do not lose me", compose.draftText())
    }

    @Test
    fun acceptedSendClearsDraft() {
        val session = FakeCompanionSession(initialCanSend = true, acceptSend = { true })
        compose.setCompanion(session)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("send me")
        compose.onNodeWithContentDescription(L.settings.companionSheet.send).performClick()
        compose.waitForIdle()

        assertEquals(listOf("send me"), session.sent)
        assertEquals("", compose.draftText())
    }

    @Test
    fun sendButtonIsDisabledWhenUnavailable() {
        val session = FakeCompanionSession(initialCanSend = false)
        compose.setCompanion(session)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("waiting")
        compose.onNodeWithContentDescription(L.settings.companionSheet.send).assertIsNotEnabled()

        compose.runOnIdle { session.setCanSend(true) }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(L.settings.companionSheet.send).assertIsEnabled()
    }

    @Test
    fun activityCountsChangeWithoutResettingDraftAndWorkersStaySeparate() {
        val session = FakeCompanionSession()
        val holder = CompanionDraftHolder()
        val snapshot = mutableStateOf(
            CompanionActivitySnapshot(
                running = 3,
                approvals = 2,
                questions = 1,
                activeWorkers = 2,
                hubOnline = true
            )
        )
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = session,
                    draftHolder = holder,
                    snapshot = snapshot.value,
                    onDismiss = {}
                )
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("${L.settings.companionSheet.approvals} 2").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(hasSetTextAction()).performTextInput("draft stays")
        assertEquals("draft stays", compose.draftText())
        compose.onNodeWithText("${L.settings.companionSheet.questions} 1").assertExists()
        compose.onNodeWithText("${L.settings.companionSheet.running} 3").assertExists()
        compose.onNodeWithText("${L.settings.companionSheet.workers} 2").assertExists()
        compose.onNodeWithText("${L.settings.companionSheet.running} 5").assertDoesNotExist()
        compose.onNodeWithText(L.settings.companionSheet.partialVisibility).assertExists()

        compose.runOnIdle {
            snapshot.value = CompanionActivitySnapshot(
                running = 1,
                approvals = 0,
                questions = 0,
                activeWorkers = 1,
                hubOnline = false
            )
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.hubOffline).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("${L.settings.companionSheet.approvals} 2").assertDoesNotExist()
        compose.onNodeWithText("${L.settings.companionSheet.questions} 1").assertDoesNotExist()
        compose.onNodeWithText("${L.settings.companionSheet.running} 1").assertExists()
        compose.onNodeWithText("${L.settings.companionSheet.workers} 1").assertExists()
        compose.onNodeWithText(L.settings.companionSheet.partialVisibility).assertExists()
        assertEquals("draft stays", compose.draftText())
    }

    @Test
    fun partialVisibilityNoteAppearsEvenWhenKnownPendingCountsAreZero() {
        val session = FakeCompanionSession()
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = session,
                    draftHolder = null,
                    snapshot = CompanionActivitySnapshot(
                        running = 1,
                        approvals = 0,
                        questions = 0,
                        activeWorkers = 0,
                        hubOnline = true
                    ),
                    onDismiss = {}
                )
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("${L.settings.companionSheet.running} 1").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.partialVisibility).assertExists()
    }

    @Test
    fun dismissDoesNotStopStreaming() {
        val session = FakeCompanionSession(initialStreaming = true)
        var dismissed = false
        compose.setCompanion(session) { dismissed = true }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.streaming).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(L.settings.companionSheet.stop).assertIsEnabled()
        compose.onNodeWithContentDescription(L.settings.companionSheet.close).performClick()
        compose.waitForIdle()

        assertTrue(dismissed)
        assertEquals(0, session.stopCount)
        assertTrue(session.streaming.value)
    }

    @Test
    fun approvalShowsActionableDetailsAndRequiresExplicitOnceOrDeny() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(commandApproval()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.title).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approvalNeeded).assertExists()
        compose.onNodeWithText("$ rm -rf build").assertExists()
        compose.onNodeWithText("/tmp/project").assertExists()
        compose.onNodeWithText("clean build output").assertExists()
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.approveTurn).assertDoesNotExist()
        compose.onNodeWithText(L.settings.companionSheet.deny).assertExists()

        compose.onNode(hasSetTextAction()).performTextInput("waiting message")
        compose.onNodeWithContentDescription(L.settings.companionSheet.send).assertIsNotEnabled()

        compose.onNodeWithText(L.settings.companionSheet.approveOnce).performClick()
        compose.waitForIdle()

        assertEquals(listOf("approval-1" to true), requests.decisionCalls)
        assertEquals(true, requests.handlerReadiness.lastOrNull())
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsNotEnabled()
        assertEquals(1, requests.decisionCalls.size)
    }

    @Test
    fun denyDispatchesFalse() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(commandApproval()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.deny).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.deny).performClick()
        compose.waitForIdle()

        assertEquals(listOf("approval-1" to false), requests.decisionCalls)
        compose.onNodeWithText(L.settings.companionSheet.deny).assertIsNotEnabled()
    }

    @Test
    fun questionShowsOptionsFreeTextAndSendsSelectedAnswers() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(questionRequest()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("SQLite").assertExists()
        compose.onNodeWithText("Postgres").performClick()
        compose.onNodeWithContentDescription(
            "${L.settings.companionSheet.answerField}: Pick database"
        ).performTextInput("primary cluster")

        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).performClick()
        compose.waitForIdle()

        assertEquals(
            listOf<Pair<String, Map<String, List<String>>?>>(
                "question-1" to mapOf("db" to listOf("Postgres", "primary cluster"))
            ),
            requests.answerCalls
        )
        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).assertIsNotEnabled()
    }

    @Test
    fun skipQuestionDispatchesNullAnswers() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(questionRequest()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.skip).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.skip).performClick()
        compose.waitForIdle()

        assertEquals(
            listOf<Pair<String, Map<String, List<String>>?>>("question-1" to null),
            requests.answerCalls
        )
        compose.onNodeWithText(L.settings.companionSheet.skip).assertIsNotEnabled()
    }

    @Test
    fun questionDraftIsDiscardedWhenRequestChanges() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(questionRequest()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("SQLite").performClick()
        compose.onNodeWithContentDescription(
            "${L.settings.companionSheet.answerField}: Pick database"
        ).performTextInput("stale answer")
        assertEquals(
            "stale answer",
            compose.onNodeWithContentDescription(
                "${L.settings.companionSheet.answerField}: Pick database"
            ).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        )

        compose.runOnIdle {
            requests.setQuestions(
                listOf(
                    questionRequest(
                        key = "question-2",
                        prompt = "Pick region",
                        options = listOf("EU", "US")
                    )
                )
            )
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick region").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Pick database").assertDoesNotExist()
        assertEquals(
            "",
            compose.onNodeWithContentDescription(
                "${L.settings.companionSheet.answerField}: Pick region"
            ).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        )
    }

    @Test
    fun swappingSessionDiscardsQuestionDraft() {
        val sessionA = FakeCompanionSession(initialCanSend = true)
        val sessionB = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(questionRequest()))
        val current = mutableStateOf<CompanionSession>(sessionA)
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = current.value,
                    draftHolder = null,
                    snapshot = null,
                    requests = requests,
                    onDismiss = {}
                )
            }
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(
            "${L.settings.companionSheet.answerField}: Pick database"
        ).performTextInput("session A answer")

        compose.runOnIdle { current.value = sessionB }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(
            "",
            compose.onNodeWithContentDescription(
                "${L.settings.companionSheet.answerField}: Pick database"
            ).fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        )
    }

    @Test
    fun failedApprovalDispatchShowsErrorAndAllowsRetry() {
        var calls = 0
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(
            initialApprovals = listOf(commandApproval()),
            decideResult = { _, _ ->
                calls++
                calls > 1
            }
        )
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.approveOnce).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).performClick()
        compose.waitForIdle()

        compose.onNodeWithText(L.settings.companionSheet.approvalFailed).assertExists()
        assertEquals(1, requests.decisionCalls.size)
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsEnabled()

        compose.onNodeWithText(L.settings.companionSheet.approveOnce).performClick()
        compose.waitForIdle()

        assertEquals(2, requests.decisionCalls.size)
        compose.onNodeWithText(L.settings.companionSheet.approvalFailed).assertDoesNotExist()
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsNotEnabled()
    }

    @Test
    fun failedQuestionAnswerKeepsDraftAndShowsError() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(
            initialQuestions = listOf(questionRequest()),
            answerResult = { _, _ -> false }
        )
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        val field = compose.onNodeWithContentDescription(
            "${L.settings.companionSheet.answerField}: Pick database"
        )
        field.performTextInput("keep my answer")
        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).performClick()
        compose.waitForIdle()

        compose.onNodeWithText(L.settings.companionSheet.answerFailed).assertExists()
        assertEquals(1, requests.answerCalls.size)
        assertEquals(
            "keep my answer",
            field.fetchSemanticsNode().config[SemanticsProperties.EditableText].text
        )
        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).assertIsEnabled()
    }

    @Test
    fun handlerReadinessFollowsResumedLifecycleAndResetsOnDisposal() {
        val owner = object : LifecycleOwner {
            override val lifecycle: LifecycleRegistry = LifecycleRegistry(this)
        }
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(commandApproval()))
        val visible = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                GeminiTheme(darkTheme = false) {
                    if (visible.value) {
                        CompanionSheet(
                            session = session,
                            draftHolder = null,
                            snapshot = null,
                            requests = requests,
                            onDismiss = {}
                        )
                    }
                }
            }
        }
        compose.waitForIdle()
        assertTrue(requests.handlerReadiness.isEmpty())

        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        assertEquals(true, requests.handlerReadiness.lastOrNull())

        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.STARTED }
        compose.waitForIdle()
        assertEquals(false, requests.handlerReadiness.lastOrNull())

        compose.runOnIdle { owner.lifecycle.currentState = Lifecycle.State.RESUMED }
        compose.waitForIdle()
        assertEquals(true, requests.handlerReadiness.lastOrNull())

        compose.runOnIdle { visible.value = false }
        compose.waitForIdle()
        assertEquals(false, requests.handlerReadiness.lastOrNull())
    }

    @Test
    fun sameApprovalKeyWithNewRequestIdentityResetsSubmitting() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(
            initialApprovals = listOf(
                commandApproval(key = "approval-1", command = "echo first", turnId = "turn-1")
            )
        )
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("$ echo first").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).performClick()
        compose.waitForIdle()
        assertEquals(1, requests.decisionCalls.size)
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsNotEnabled()

        compose.runOnIdle {
            requests.setApprovals(
                listOf(
                    commandApproval(key = "approval-1", command = "echo second", turnId = "turn-2")
                )
            )
        }

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("$ echo second").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsEnabled()
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).performClick()
        compose.waitForIdle()

        assertEquals(2, requests.decisionCalls.size)
        assertEquals("turn-2", (requests.decisionRequests.last().token as CodexPending).turnId)
    }

    @Test
    fun sameKeyNewRequestIdentityOrOwnerResetsQuestionDraft() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requestsA = FakeCompanionRequests(
            initialQuestions = listOf(
                questionRequest(key = "question-1", prompt = "Pick database", turnId = "turn-1")
            )
        )
        val currentRequests = mutableStateOf<CompanionRequests>(requestsA)
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = session,
                    draftHolder = null,
                    snapshot = null,
                    requests = currentRequests.value,
                    onDismiss = {}
                )
            }
        }

        val databaseField = "${L.settings.companionSheet.answerField}: Pick database"
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(databaseField).performTextInput("draft one")
        assertEquals("draft one", compose.editableText(databaseField))

        compose.runOnIdle {
            requestsA.setQuestions(
                listOf(
                    questionRequest(key = "question-1", prompt = "Pick database", turnId = "turn-2")
                )
            )
        }
        compose.awaitEditableText(databaseField, "")

        compose.onNodeWithContentDescription(databaseField).performTextInput("draft two")
        compose.runOnIdle {
            requestsA.setQuestions(
                listOf(
                    questionRequest(
                        key = "question-1",
                        prompt = "Pick region",
                        options = listOf("EU", "US"),
                        turnId = "turn-2"
                    )
                )
            )
        }

        val regionField = "${L.settings.companionSheet.answerField}: Pick region"
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick region").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals("", compose.editableText(regionField))

        compose.onNodeWithContentDescription(regionField).performTextInput("draft three")
        val requestsB = FakeCompanionRequests(
            initialQuestions = listOf(
                questionRequest(
                    key = "question-1",
                    prompt = "Pick region",
                    options = listOf("EU", "US"),
                    turnId = "turn-2"
                )
            )
        )
        compose.runOnIdle { currentRequests.value = requestsB }

        compose.awaitEditableText(regionField, "")
        assertEquals(false, requestsA.handlerReadiness.lastOrNull())
        assertEquals(true, requestsB.handlerReadiness.lastOrNull())
    }

    @Test
    fun unknownApprovalDisablesAllowButKeepsDeny() {
        val request = pending(
            "unknown-1",
            "item/unknown/requestApproval",
            buildJsonObject { put("reason", "Something opaque") }
        )
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(request))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.approvalNeeded).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsNotEnabled()
        compose.onNodeWithText(L.settings.companionSheet.detailsUnavailable).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.deny).assertIsEnabled()

        compose.onNodeWithText(L.settings.companionSheet.deny).performClick()
        compose.waitForIdle()

        assertEquals(listOf("unknown-1" to false), requests.decisionCalls)
    }

    @Test
    fun approvalWithMissingCommandDisablesAllow() {
        val request = pending(
            "approval-missing-command",
            "item/commandExecution/requestApproval",
            buildJsonObject { put("cwd", "/tmp/project") }
        )
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(request))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.approvalNeeded).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertIsNotEnabled()
        compose.onNodeWithText(L.settings.companionSheet.detailsUnavailable).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.deny).assertIsEnabled()
    }

    @Test
    fun permissionsApprovalShowsTurnLabelAndRequestedTargets() {
        val request = pending(
            "permissions-1",
            "item/permissions/requestApproval",
            buildJsonObject {
                put("reason", "Need network and files")
                put(
                    "permissions",
                    buildJsonObject {
                        put("network", buildJsonObject { put("enabled", true) })
                        put(
                            "fileSystem",
                            buildJsonObject {
                                put("read", JsonArray(listOf(JsonPrimitive("/tmp/input.csv"))))
                                put("write", JsonArray(listOf(JsonPrimitive("/tmp/output.txt"))))
                            }
                        )
                    }
                )
            }
        )
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(request))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.approveTurn).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveTurn).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.approveOnce).assertDoesNotExist()
        compose.onNodeWithText(L.settings.companionSheet.deny).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.networkAccess, substring = true).assertExists()
        compose.onNodeWithText("/tmp/input.csv").assertExists()
        compose.onNodeWithText("/tmp/output.txt").assertExists()
        compose.onNodeWithText("Need network and files").assertExists()

        compose.onNodeWithText(L.settings.companionSheet.approveTurn).performClick()
        compose.waitForIdle()

        assertEquals(listOf("permissions-1" to true), requests.decisionCalls)
    }

    @Test
    fun permissionsApprovalWithoutTargetsDisablesAllowButKeepsDeny() {
        val request = pending(
            "permissions-empty",
            "item/permissions/requestApproval",
            buildJsonObject {
                put("permissions", buildJsonObject {})
            }
        )
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialApprovals = listOf(request))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText(L.settings.companionSheet.approveTurn).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText(L.settings.companionSheet.approveTurn).assertIsNotEnabled()
        compose.onNodeWithText(L.settings.companionSheet.detailsUnavailable).assertExists()
        compose.onNodeWithText(L.settings.companionSheet.deny).assertIsEnabled()

        compose.onNodeWithText(L.settings.companionSheet.deny).performClick()
        compose.waitForIdle()

        assertEquals(listOf("permissions-empty" to false), requests.decisionCalls)
    }

    @Test
    fun incompleteRequiredQuestionsCannotBePartiallySubmitted() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(twoQuestionRequest()))
        compose.setCompanion(session, requests = requests)

        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("SQLite").performClick()
        compose.waitForIdle()

        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).assertIsNotEnabled()
        compose.onNodeWithText(L.settings.companionSheet.skip).assertIsEnabled()

        compose.onNodeWithText("EU").performClick()
        compose.waitForIdle()
        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).assertIsEnabled()

        compose.onNodeWithText(L.settings.companionSheet.sendAnswer).performClick()
        compose.waitForIdle()

        assertEquals(
            listOf<Pair<String, Map<String, List<String>>?>>(
                "question-multi" to mapOf(
                    "db" to listOf("SQLite"),
                    "region" to listOf("EU")
                )
            ),
            requests.answerCalls
        )
    }

    @Test
    fun equalRecompositionRetainsQuestionDraft() {
        val session = FakeCompanionSession(initialCanSend = true)
        val requests = FakeCompanionRequests(initialQuestions = listOf(questionRequest()))
        val running = mutableStateOf(0)
        compose.setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(
                    session = session,
                    draftHolder = null,
                    snapshot = CompanionActivitySnapshot(
                        running = running.value,
                        approvals = 0,
                        questions = 0,
                        activeWorkers = 0,
                        hubOnline = true
                    ),
                    requests = requests,
                    onDismiss = {}
                )
            }
        }

        val field = "${L.settings.companionSheet.answerField}: Pick database"
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("Pick database").fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithContentDescription(field).performTextInput("keep across recomposition")
        assertEquals("keep across recomposition", compose.editableText(field))

        compose.runOnIdle { running.value = 2 }
        compose.waitUntil(timeoutMillis = 5_000) {
            compose.onAllNodesWithText("${L.settings.companionSheet.running} 2")
                .fetchSemanticsNodes().isNotEmpty()
        }

        assertEquals("keep across recomposition", compose.editableText(field))
    }
}
