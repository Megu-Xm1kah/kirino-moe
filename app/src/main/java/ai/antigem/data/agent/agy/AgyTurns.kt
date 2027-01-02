package ai.antigem.data.agent.agy

import kotlinx.serialization.Serializable
import kotlinx.coroutines.ensureActive

@Serializable
internal data class AgyTurn(
    val id: String, val scope: String, val ticket: Long,
    val prompt: Long, val done: Long, val reply: String = "", val replySeq: Long = 0,
    val stopReason: String = "", val error: String = ""
) {
    fun ticketFor(chat: String): AgyTurn = apply {
        check(id == chat && scope.matches(Regex("[a-f0-9]{32}")) && ticket > 0 &&
            prompt == 0L && done == 0L && reply.isEmpty() && replySeq == 0L &&
            stopReason.isEmpty() && error.isEmpty()) { "Invalid AGY turn ticket" }
    }

    fun acceptedBy(receipt: AgyTurn): AgyTurn {
        check(receipt.prompt > 0 && receipt == copy(prompt = receipt.prompt)) { "Invalid AGY admission receipt" }
        return receipt
    }

    fun completion(result: AgyTurn): AgyTurn? {
        check(prompt > 0 && done == 0L && result.copy(done = 0, reply = "", replySeq = 0, stopReason = "", error = "") == this) {
            "AGY turn identity changed"
        }
        if (result == this) return null
        check(result.done > prompt && (if (result.reply.isEmpty()) result.replySeq == 0L
            else result.replySeq > prompt && result.replySeq < result.done)) { "Invalid AGY completion" }
        return result
    }
}

// Only idempotent reads may be retried after a transport failure.
internal suspend fun <T> readTurnState(
    valid: () -> Boolean, pause: suspend () -> Unit = { kotlinx.coroutines.delay(1000) },
    read: suspend () -> T
): T {
    val failures = WatchFailures()
    while (true) {
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        check(valid()) { "AGY callback expired" }
        try {
            return read()
        } catch (e: java.io.IOException) {
            if (!failures.retry()) throw e
            pause()
        }
    }
}

internal fun Throwable.receiverBusy(id: String) =
    this is IllegalStateException && message == "agy: session $id is already running a turn"

internal class ApprovalNotices {
    private val seen = mutableSetOf<String>()
    fun fresh(keys: List<String>) = keys.filter { seen.add(it) }
}

class AgyQueueCallback internal constructor(
    internal val bind: suspend (RemoteAgyClient) -> AgyTurnListener
)

internal class AgyTurnListener(
    val valid: () -> Boolean,
    val start: (String?) -> AgyDelivery
)

internal fun interface AgyDelivery {
    suspend fun deliver(client: RemoteAgyClient, turn: AgyTurn, valid: () -> Boolean, waiting: List<String>)
}

internal class AgyQueuedTurn(val scope: String, val listener: AgyTurnListener) {
    private val claimed = java.util.concurrent.atomic.AtomicBoolean()
    fun valid() = listener.valid()
    fun claimDelivery() = valid() && claimed.compareAndSet(false, true)
    fun retry() = AgyQueuedTurn(scope, listener)
}
