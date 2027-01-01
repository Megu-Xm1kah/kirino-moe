package ai.antigem.data.agent.agy

import kotlinx.serialization.Serializable

@Serializable
internal data class AgyTurn(
    val id: String, val scope: String, val ticket: Long,
    val prompt: Long, val done: Long, val reply: String = "", val replySeq: Long = 0
) {
    fun ticketFor(chat: String): AgyTurn = apply {
        check(id == chat && scope.matches(Regex("[a-f0-9]{32}")) && ticket > 0 &&
            prompt == 0L && done == 0L && reply.isEmpty() && replySeq == 0L) { "Invalid AGY turn ticket" }
    }

    fun acceptedBy(receipt: AgyTurn): AgyTurn {
        check(receipt.prompt > 0 && receipt == copy(prompt = receipt.prompt)) { "Invalid AGY admission receipt" }
        return receipt
    }

    fun completion(result: AgyTurn): AgyTurn? {
        check(prompt > 0 && done == 0L && result.copy(done = 0, reply = "", replySeq = 0) == this) {
            "AGY turn identity changed"
        }
        if (result == this) return null
        check(result.done > prompt && (if (result.reply.isEmpty()) result.replySeq == 0L
            else result.replySeq > prompt && result.replySeq < result.done)) { "Invalid AGY completion" }
        return result
    }
}

// Bound only when a send actually needs the phone queue. Immediate sends retain the ordinary watcher.
class AgyQueueCallback internal constructor(
    internal val bind: suspend (RemoteAgyClient) -> AgyTurnListener
)

internal class AgyTurnListener(
    val valid: () -> Boolean,
    val start: (String) -> AgyDelivery
)

internal fun interface AgyDelivery {
    suspend fun deliver(client: RemoteAgyClient, turn: AgyTurn, valid: () -> Boolean)
}

internal class AgyQueuedTurn(val scope: String, val listener: AgyTurnListener) {
    private val claimed = java.util.concurrent.atomic.AtomicBoolean()
    fun valid() = listener.valid()
    fun claimDelivery() = valid() && claimed.compareAndSet(false, true)
    fun retry() = AgyQueuedTurn(scope, listener)
}
