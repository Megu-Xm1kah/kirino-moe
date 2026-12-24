package ai.antigem.companion.chat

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
import androidx.test.ext.junit.runners.AndroidJUnit4
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.theme.GeminiTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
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

    private fun message(id: String, role: MessageRole, content: String): ChatMessage =
        ChatMessage(id = id, conversationId = "companion-test", role = role, content = content)

    private fun ComposeContentTestRule.setCompanion(session: CompanionSession, onDismiss: () -> Unit = {}) {
        setContent {
            GeminiTheme(darkTheme = false) {
                CompanionSheet(session = session, onDismiss = onDismiss)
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
}
