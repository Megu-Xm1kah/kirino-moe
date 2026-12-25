package ai.antigem.companion.chat

import ai.antigem.companion.mascot.MascotActivity
import ai.antigem.companion.mascot.MascotEvent
import ai.antigem.companion.mascot.MascotStates
import ai.antigem.domain.model.ChatMessage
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
}
