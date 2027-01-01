package ai.antigem.data.agent.agy

import org.junit.Assert.*
import org.junit.Test
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.QueuedMessage

class AgyWorkersTest {
    @Test fun unownedCallbackNeverEnqueuesOrFallsThroughEvenBehindHeldIdenticalPrompt() {
        val queue = AgyQueue()
        var immediate = 0
        val receipts = mutableListOf<String>()
        for (busy in listOf(true, false)) {
            if (!busy) {
                queue.enqueue(queued("prior"))
                queue.hold("one", "chat")
            }
            val before = queue.state.value
            val failure = runCatching {
                if (!queueAgyIfNeeded(busy, before.isNotEmpty(), false, true, { receipts.add(it) }) {
                    queue.enqueue(queued("new"))
                    "new"
                }) immediate++
            }.exceptionOrNull()
            assertTrue(failure is IllegalStateException)
            assertTrue(failure?.message.orEmpty().contains("prompt event sequence"))
            assertSame(before, queue.state.value)
        }
        assertEquals(0, immediate)
        assertTrue(receipts.isEmpty())
    }

    @Test fun queueReceiptOnlyFollowsAcceptedPhoneEnqueue() {
        val calls = mutableListOf<String>()
        val receipt: (String) -> Unit = { calls.add(it) }
        val insert = { calls.add("insert"); "item" }
        assertFalse(queueAgyIfNeeded(false, false, false, true, receipt, insert))
        assertFalse(queueAgyIfNeeded(false, true, false, true, null, insert))
        assertTrue(runCatching { queueAgyIfNeeded(true, false, false, false, null, insert) }.isFailure)
        assertTrue(runCatching { queueAgyIfNeeded(true, false, true, false, receipt, insert) }.isFailure)
        assertTrue(calls.isEmpty())
        assertTrue(queueAgyIfNeeded(true, false, false, false, receipt, insert))
        assertEquals(listOf("insert", "item"), calls)
    }

    @Test fun ambiguousOrMisleadingOptionsNeverGrantAccess() {
        val once = AgyRemotePermissionOption("x", "Run", "allow_once")
        val persistent = AgyRemotePermissionOption("x", "Allow once", "allow_always")
        for (options in listOf(
            listOf(persistent),
            listOf(once, persistent),
            listOf(once, once.copy(optionId = "other")),
            listOf(once.copy(optionId = " ")),
            listOf(once.copy(optionId = "cancelled")),
            listOf(once.copy(kind = "unknown", name = "Approve"))
        )) {
            val request = AgyRemotePermission(options = options)
            assertNull(request.allowOption())
            assertTrue(runCatching { request.once(true) }.isFailure)
            assertEquals("cancelled", request.once(false))
        }
    }

    @Test fun existingBoxIdsRequireTheirPersistedOwner() {
        assertTrue(agyOwnerMatches(false, null, "a"))
        assertTrue(agyOwnerMatches(true, "a", "a"))
        assertFalse(agyOwnerMatches(true, "a", "b"))
        assertFalse(agyOwnerMatches(true, null, "b"))
        assertFalse(agyOwnerMatches(false, "a", "b"))
        assertFalse(agyOwnerMatches(true, "", ""))
    }

    @Test fun installedAloneDoesNotEnableReplay() {
        val legacy = AgyRemoteStatus(success = true, installed = true)
        assertFalse(legacy.acpReady)
        val verified = legacy.copy(verified = true)
        assertTrue(verified.acpReady)
        assertFalse(verified.copy(stopped = true).acpReady)
        assertFalse(verified.copy(installed = false).acpReady)
    }

    @Test fun failedPermissionReplyRemainsRetryable() {
        val request = AgyRemotePermission(key = "a", session_id = "s")
        val other = request.copy(key = "b")
        val pending = listOf(request, other)
        assertEquals(pending, pending.afterReply(request, Result.failure(IllegalStateException())))
        assertEquals(listOf(other), pending.afterReply(request, Result.success(Unit)))
    }

    @Test fun watchBudgetResetsOnlyAfterSuccess() {
        val failures = WatchFailures()
        repeat(19) { assertTrue(failures.retry()) }
        failures.reset()
        repeat(19) { assertTrue(failures.retry()) }
        assertFalse(failures.retry())
    }

    private fun queued(id: String, host: String = "one") = AgyQueue.Item(
        host, "chat", QueuedMessage(id, "original text", 1, canSendNow = false),
        listOf(ChatAttachment(name = "image", path = "attachment.png"))
    )

    @Test fun terminalFailureRequiresExplicitRetryForEachItem() {
        val queue = AgyQueue()
        val first = queued("first")
        val second = queued("second")
        val failed = WorkerStatus("error", emptyList())
        val busy = WorkerStatus("running", emptyList())
        queue.enqueue(first)
        queue.enqueue(second)
        assertEquals(AgyQueue.Decision.WAIT, first.decide(busy))
        assertEquals(AgyQueue.Decision.HOLD, first.decide(failed))
        queue.hold("one", "chat", first)
        val (held, tail) = queue.state.value
        assertEquals(AgyQueue.Decision.HOLD, held.decide(WorkerStatus("idle", emptyList())))
        assertNull(queue.claim(tail, AgyQueue.Phase.RETRY))
        val retry = requireNotNull(queue.claim(held, AgyQueue.Phase.RETRY))
        assertNull(queue.claim(held, AgyQueue.Phase.RETRY))
        assertSame(first.entry, retry.entry)
        assertSame(first.files, retry.files)
        assertEquals(AgyQueue.Decision.HOLD, retry.decide(busy))
        assertEquals(AgyQueue.Decision.SEND, retry.decide(failed))
        val sent = requireNotNull(queue.claim(retry, AgyQueue.Phase.SENDING))
        assertNull(queue.claim(retry, AgyQueue.Phase.SENDING))
        queue.remove(sent)
        assertEquals(AgyQueue.Phase.HELD, queue.state.value.single().phase)
    }

    @Test fun cancelledDeletedAndStalePollsCannotClaimOrPauseAnotherAttempt() {
        val queue = AgyQueue()
        val old = queued("a")
        val other = queued("b", "two")
        queue.enqueue(old)
        queue.enqueue(other)
        queue.hold("one", "chat")
        val retry = requireNotNull(queue.claim(queue.state.value.first(), AgyQueue.Phase.RETRY))
        queue.hold("one", "chat", old)
        assertNull(queue.claim(old, AgyQueue.Phase.SENDING))
        assertTrue(queue.head(retry))
        queue.remove(retry)
        assertNull(queue.claim(retry, AgyQueue.Phase.SENDING))
        assertSame(other, queue.state.value.single())
    }

    private val session = AgyRemoteSessionStatus(id = "child", state = "idle")
    private val permission = AgyRemotePermission(key = "7:42", session_id = "child", options = listOf(
        AgyRemotePermissionOption("persist", "Allow", "allow_always"),
        AgyRemotePermissionOption("once", "Approve", "allow_once"),
        AgyRemotePermissionOption("deny", "Reject", "reject_once")
    ))

    @Test fun pendingRequestCannotFollowTheSameKeyToAnotherSessionOrHost() {
        val call = ai.antigem.domain.model.ToolCall(id = permission.key, command = "test")
        val phone = ai.antigem.ui.chat.PendingToolApproval(call, "", permission)
        val box = phone.copy(boxScope = ai.antigem.data.agent.CloudBoxScope("box", 1L))
        assertTrue(phone.matchesAgy("child", false))
        assertFalse(phone.matchesAgy("other", false))
        assertFalse(phone.matchesAgy("child", true))
        assertTrue(box.matchesAgy("child", true))
        assertFalse(box.matchesAgy("child", false))
        assertFalse(box.copy(toolCall = call.copy(id = "8:42")).matchesAgy("child", true))
        assertNotEquals(box, box.copy(boxScope = ai.antigem.data.agent.CloudBoxScope("box", 2L)))
    }

    @Test fun pendingWinsOverIdleSnapshot() {
        val state = workerStatus("child", session, listOf(permission))
        assertTrue(state.busy)
        assertEquals("waiting", state.state)
        assertEquals("7:42", state.pending.single().key)
        assertFalse(workerStatus("child", session, emptyList()).busy)
    }

    @Test fun mismatchedOrMissingSessionsNeverSettleAsIdle() {
        assertTrue(runCatching { workerStatus("child", null, emptyList()) }.isFailure)
        assertTrue(runCatching { workerStatus("other", session, emptyList()) }.isFailure)
        assertTrue(runCatching {
            workerStatus("child", session, listOf(permission.copy(session_id = "other")))
        }.isFailure)
    }

    @Test fun neverEscalatesOneTimeApproval() {
        assertEquals("once", permission.once(true))
        assertEquals("deny", permission.once(false))
        val persistent = permission.copy(options = permission.options.take(1))
        assertTrue(runCatching { persistent.once(true) }.isFailure)
        assertEquals("cancelled", persistent.once(false))
    }
}
