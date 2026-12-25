package ai.antigem.companion.chat

import ai.antigem.AppViewMode
import ai.antigem.companion.mascot.MascotActivity
import ai.antigem.companion.mascot.MascotMetaEvent
import ai.antigem.companion.runtime.CompanionMetaTrigger
import ai.antigem.companion.mascot.MascotEvent
import ai.antigem.companion.mascot.MascotStates
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CompanionWindowHostTest {

    @Test
    fun metaTriggerForEventMapsEveryEvent() {
        assertEquals(CompanionMetaTrigger.PETTED, metaTriggerForEvent(MascotMetaEvent.PETTED))
        assertEquals(CompanionMetaTrigger.DOCKED_EDGE, metaTriggerForEvent(MascotMetaEvent.DOCKED_EDGE))
        assertEquals(CompanionMetaTrigger.PERCHED_COMPOSER, metaTriggerForEvent(MascotMetaEvent.PERCHED_COMPOSER))
        assertEquals(CompanionMetaTrigger.FLUNG, metaTriggerForEvent(MascotMetaEvent.FLUNG))
    }

    @Test
    fun metaTriggerForViewModeMapsScreensAndIgnoresOthers() {
        assertEquals(CompanionMetaTrigger.SCREEN_TERMINAL, metaTriggerForViewMode(AppViewMode.TERMINAL))
        assertEquals(CompanionMetaTrigger.SCREEN_IDE, metaTriggerForViewMode(AppViewMode.IDE))
        assertEquals(CompanionMetaTrigger.SCREEN_BROWSER, metaTriggerForViewMode(AppViewMode.BROWSER))
        assertEquals(CompanionMetaTrigger.SCREEN_SETTINGS, metaTriggerForViewMode(AppViewMode.SETTINGS))
        assertNull(metaTriggerForViewMode(AppViewMode.CHAT))
        assertNull(metaTriggerForViewMode(AppViewMode.NOTES))
    }

    private class FakeSession : CompanionSession {
        override val messages = MutableStateFlow<List<ChatMessage>>(emptyList())
        override val streaming = MutableStateFlow(false)
        override val canSend = MutableStateFlow(true)
        override val problem = MutableStateFlow<String?>(null)
        override fun send(text: String): Boolean = true
        override fun stop() {}
    }

    private class FakeRequests : CompanionRequests {
        override val pendingApprovals = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
        override val pendingQuestions = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
        override fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean = false
        override fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean = false
        override fun setApprovalHandlerAvailable(available: Boolean) {}
    }

    private class FakeConnection : CompanionWindowConnection {
        override val session = FakeSession()
        override val requests = FakeRequests()
        override val conversationId = MutableStateFlow("companion-conv")
        override val requiresReopen = MutableStateFlow(false)
        override val streaming = MutableStateFlow(false)
        override val pendingApprovals = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
        override val pendingQuestions = MutableStateFlow<List<CompanionPendingRequest>>(emptyList())
        var closeCalls = 0
        override fun close() {
            closeCalls++
        }
    }

    @Test
    fun explicitOpenIsDeduplicatedWhileOpeningAndShowsSheetWhenReady() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val gate = kotlinx.coroutines.CompletableDeferred<CompanionOpenOutcome>()
        var opens = 0
        val conn = FakeConnection()
        val controller = CompanionWindowController(scope) {
            opens++
            gate.await()
        }

        controller.open()
        runCurrent()
        assertEquals(1, opens)
        assertEquals(CompanionHostPhase.OPENING, controller.phase.value)
        assertFalse(controller.sheetVisible.value)

        controller.open()
        controller.open()
        runCurrent()
        assertEquals(1, opens)

        gate.complete(CompanionOpenOutcome.Ready(conn))
        advanceUntilIdle()
        assertEquals(CompanionHostPhase.READY, controller.phase.value)
        assertTrue(controller.sheetVisible.value)
        assertEquals(conn, controller.connection.value)
        assertEquals(0, conn.closeCalls)
        controller.release()
    }

    @Test
    fun dismissAndReopenPreserveSameConnectionAndDraft() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        var opens = 0
        val conn = FakeConnection()
        val controller = CompanionWindowController(scope) {
            opens++
            CompanionOpenOutcome.Ready(conn)
        }

        controller.open()
        advanceUntilIdle()
        assertTrue(controller.sheetVisible.value)
        controller.draftHolder.text = "unsent draft"

        controller.dismissSheet()
        assertFalse(controller.sheetVisible.value)
        assertEquals("unsent draft", controller.draftHolder.text)
        assertEquals(conn, controller.connection.value)
        assertEquals(1, opens)
        assertEquals(0, conn.closeCalls)

        controller.open()
        assertTrue(controller.sheetVisible.value)
        assertEquals("unsent draft", controller.draftHolder.text)
        assertEquals(conn, controller.connection.value)
        assertEquals(1, opens)
        controller.release()
    }

    @Test
    fun profileRevisionChangeClosesStaleBackendAndRequiresExplicitReopen() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val conn1 = FakeConnection()
        val conn2 = FakeConnection()
        var opens = 0
        val controller = CompanionWindowController(scope) {
            opens++
            CompanionOpenOutcome.Ready(if (opens == 1) conn1 else conn2)
        }

        controller.open()
        advanceUntilIdle()
        controller.draftHolder.text = "private draft"
        assertEquals(1, opens)

        conn1.requiresReopen.value = true
        advanceUntilIdle()

        assertEquals(1, opens)
        assertEquals(1, conn1.closeCalls)
        assertNull(controller.connection.value)
        assertFalse(controller.sheetVisible.value)
        assertEquals("", controller.draftHolder.text)
        assertEquals(CompanionHostPhase.PROFILE_CHANGED, controller.phase.value)

        controller.retry()
        advanceUntilIdle()
        assertEquals(2, opens)
        assertEquals(conn2, controller.connection.value)
        assertEquals(CompanionHostPhase.READY, controller.phase.value)
        assertTrue(controller.sheetVisible.value)
        controller.release()
        assertEquals(1, conn2.closeCalls)
    }

    @Test
    fun lateReadyResultAfterCloseIsDisposedWithoutBecomingCurrent() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        var resume: ((CompanionOpenOutcome) -> Unit)? = null
        val conn = FakeConnection()
        val controller = CompanionWindowController(scope) {
            suspendCoroutine<CompanionOpenOutcome> { continuation ->
                resume = { outcome -> continuation.resume(outcome) }
            }
        }

        controller.open()
        runCurrent()
        assertEquals(CompanionHostPhase.OPENING, controller.phase.value)

        controller.closeOrCancel()
        assertEquals(CompanionHostPhase.CLOSED, controller.phase.value)
        resume!!.invoke(CompanionOpenOutcome.Ready(conn))
        advanceUntilIdle()

        assertEquals(1, conn.closeCalls)
        assertNull(controller.connection.value)
        assertEquals(CompanionHostPhase.CLOSED, controller.phase.value)
        controller.release()
    }

    @Test
    fun closeDuringOpeningCancelsAndReleaseIsIdempotent() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        val gate = kotlinx.coroutines.CompletableDeferred<CompanionOpenOutcome>()
        var opens = 0
        val controller = CompanionWindowController(scope) {
            opens++
            gate.await()
        }

        controller.open()
        runCurrent()
        controller.closeOrCancel()
        controller.closeOrCancel()
        assertEquals(CompanionHostPhase.CLOSED, controller.phase.value)
        controller.release()
        controller.release()
        controller.open()
        advanceUntilIdle()
        assertEquals(1, opens)
        assertNull(controller.connection.value)
    }

    @Test
    fun unavailableReasonsMapToSetupFailureAndProfileChangedPhases() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        var outcome: CompanionOpenOutcome =
            CompanionOpenOutcome.Unavailable(CompanionUnavailableReason.PROFILE_NOT_FOUND)
        val controller = CompanionWindowController(scope) { outcome }

        controller.open()
        advanceUntilIdle()
        assertEquals(CompanionHostPhase.SETUP_NEEDED, controller.phase.value)
        assertFalse(controller.sheetVisible.value)

        outcome = CompanionOpenOutcome.Unavailable(CompanionUnavailableReason.SESSION_CREATE_FAILED)
        controller.retry()
        advanceUntilIdle()
        assertEquals(CompanionHostPhase.FAILED, controller.phase.value)

        outcome = CompanionOpenOutcome.Unavailable(CompanionUnavailableReason.PROFILE_CHANGED)
        controller.retry()
        advanceUntilIdle()
        assertEquals(CompanionHostPhase.PROFILE_CHANGED, controller.phase.value)
        controller.release()
    }

    @Test
    fun resetSessionClosesConnectionClearsBindingAndOpensFresh() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        var opens = 0
        var clears = 0
        val first = FakeConnection()
        val second = FakeConnection()
        val controller = CompanionWindowController(
            scope = scope,
            openConnection = {
                opens++
                CompanionOpenOutcome.Ready(if (opens == 1) first else second)
            },
            clearSessionBinding = { clears++ }
        )

        controller.open()
        advanceUntilIdle()
        assertEquals(1, opens)
        assertEquals(first, controller.connection.value)

        controller.resetSession()
        advanceUntilIdle()
        assertEquals(1, first.closeCalls)
        assertEquals(1, clears)
        assertEquals(2, opens)
        assertEquals(second, controller.connection.value)
        assertEquals(CompanionHostPhase.READY, controller.phase.value)
        assertTrue(controller.sheetVisible.value)

        controller.release()
        assertEquals(1, second.closeCalls)
    }

    @Test
    fun releaseClosesActiveConnectionAndBlocksFurtherOpens() = runTest {
        val scope = CoroutineScope(StandardTestDispatcher(testScheduler))
        var opens = 0
        val conn = FakeConnection()
        val controller = CompanionWindowController(scope) {
            opens++
            CompanionOpenOutcome.Ready(conn)
        }

        controller.open()
        advanceUntilIdle()
        controller.release()

        assertEquals(1, conn.closeCalls)
        assertNull(controller.connection.value)
        assertEquals(CompanionHostPhase.CLOSED, controller.phase.value)
        controller.open()
        advanceUntilIdle()
        assertEquals(1, opens)
        assertNull(controller.connection.value)
    }

    @Test
    fun companionActivityPrioritizesPendingRequestsAndStreaming() {
        val idle = MascotActivity()
        assertEquals(MascotStates.APPROVAL, companionMascotActivity(idle, 1, 0, false).ongoing)
        assertEquals(MascotStates.WAITING, companionMascotActivity(idle, 0, 1, false).ongoing)
        assertEquals(MascotStates.THINKING, companionMascotActivity(idle, 0, 0, true).ongoing)
        assertEquals(MascotStates.IDLE, companionMascotActivity(idle, 0, 0, false).ongoing)
        assertEquals(MascotStates.APPROVAL, companionMascotActivity(idle, 1, 1, true).ongoing)

        val event = MascotEvent(id = 7L, state = MascotStates.SUCCESS)
        val working = MascotActivity(ongoing = MascotStates.WORKING, event = event)
        val streamed = companionMascotActivity(working, 0, 0, true)
        assertEquals(MascotStates.THINKING, streamed.ongoing)
        assertEquals(event, streamed.event)
        assertEquals(working, companionMascotActivity(working, 0, 0, false))

        val mainApproval = MascotActivity(ongoing = MascotStates.APPROVAL)
        assertEquals(MascotStates.APPROVAL, companionMascotActivity(mainApproval, 0, 1, true).ongoing)
    }

    private fun assistant(id: String, content: String) = ChatMessage(
        id = id,
        conversationId = "conversation",
        role = MessageRole.ASSISTANT,
        content = content
    )

    @Test
    fun bubbleTextPrioritizesApprovalsThenQuestionsOverReplies() {
        val messages = listOf(assistant("a1", "A reply"))

        val approval = deriveCompanionBubbleText(messages, 1, 1, null, null)
        assertEquals("approval", approval?.first)
        assertEquals(L.settings.companionSheet.approvalNeeded, approval?.second)

        val question = deriveCompanionBubbleText(messages, 0, 1, null, null)
        assertEquals("question", question?.first)
        assertEquals(L.settings.companionSheet.questionNeeded, question?.second)

        val reply = deriveCompanionBubbleText(messages, 0, 0, null, null)
        assertEquals("a1", reply?.first)
        assertEquals("A reply", reply?.second)
    }

    @Test
    fun bubbleTextShowsNewerAssistantSnippetNormalizedAndTruncated() {
        val longContent = "  First line\n\n\tsecond   " + "word ".repeat(40)
        val messages = listOf(
            assistant("a1", "Old reply"),
            assistant("a2", longContent)
        )

        val bubble = deriveCompanionBubbleText(messages, 0, 0, lastSeenAssistantId = "a1", dismissedBubbleKey = null)
        assertEquals("a2", bubble?.first)
        val text = bubble!!.second
        assertTrue(text.length <= 110)
        assertTrue(text.startsWith("First line second word"))
        assertFalse(text.contains("\n"))
        assertTrue(text.endsWith("…"))
    }

    @Test
    fun bubbleTextNullWhenSeenDismissedOrNoNonBlankReply() {
        val messages = listOf(
            assistant("a1", "Visible reply"),
            assistant("a2", "   ")
        )
        assertEquals(null, deriveCompanionBubbleText(messages, 0, 0, "a1", null))
        val bubble = deriveCompanionBubbleText(messages, 0, 0, null, null)!!
        assertEquals("a1", bubble.first)
        assertNull(deriveCompanionBubbleText(messages, 0, 0, null, bubble.first))
        assertNull(deriveCompanionBubbleText(listOf(assistant("a1", " ")), 0, 0, null, null))
        assertNull(
            deriveCompanionBubbleText(messages, 1, 0, null, "approval")
        )
    }

    @Test
    fun bubbleSnippetStripsAgyThoughtBlocksThinkTagsAndSectionTags() {
        val agyReply = "<!-- thought:9642 -->\nInternal reasoning\nline 2\n<!-- /thought -->\n[ANSWER] All set!"
        assertEquals("All set!", companionBubbleSnippet(agyReply))

        val thinkReply = "<think>step 1\nstep 2</think>\n[DONE] [NOTE] Build is green."
        assertEquals("Build is green.", companionBubbleSnippet(thinkReply))

        val unclosedThought = "<!-- thought:streaming:1200 -->\nStill thinking about it..."
        assertEquals("", companionBubbleSnippet(unclosedThought))
    }

    @Test
    fun bubbleTextReturnsNullForThoughtOnlyAssistantReply() {
        val thoughtOnly = listOf(
            assistant("a1", "<!-- thought:9642 -->\nOnly internal thoughts\n<!-- /thought -->")
        )
        assertNull(deriveCompanionBubbleText(thoughtOnly, 0, 0, null, null))

        val thinkOnly = listOf(
            assistant("a2", "<think>Just thinking</think>   ")
        )
        assertNull(deriveCompanionBubbleText(thinkOnly, 0, 0, null, null))

        val withProse = listOf(
            assistant("a3", "<!-- thought:42 -->hidden<!-- /thought -->\n[UPDATE] Ready to help!")
        )
        val bubble = deriveCompanionBubbleText(withProse, 0, 0, null, null)
        assertEquals("a3", bubble?.first)
        assertEquals("Ready to help!", bubble?.second)
    }

    @Test
    fun bubbleTextStripsToolCallAndHtmlCommentMarkers() {
        val markersOnly = listOf(
            assistant("a1", "<!-- tool_call:4 --> <!-- tool_call:5 -->")
        )
        assertNull(deriveCompanionBubbleText(markersOnly, 0, 0, null, null))

        val withProse = listOf(
            assistant("a2", "<!-- tool_call:4 --> Done!")
        )
        val bubble = deriveCompanionBubbleText(withProse, 0, 0, null, null)
        assertEquals("a2", bubble?.first)
        assertEquals("Done!", bubble?.second)
    }
}
