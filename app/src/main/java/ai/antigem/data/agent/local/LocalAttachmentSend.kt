package ai.antigem.data.agent.local

import ai.antigem.domain.model.ChatAttachment
import java.io.File

// Distinct retries can have identical text and images. Only the offered instance may be consumed.
internal class FailedLocalSubmission(val text: String, val images: List<ChatAttachment>)

internal class LocalSendFailures(
    private val firstSend: Pair<String, FailedLocalSubmission>? = null,
    private val saved: Map<String, FailedLocalSubmission> = emptyMap()
) {
    // A failed first write leaves no drawer row. Keep one transferable draft even if
    // navigation happens after rollback but before the screen observes the failure.
    operator fun get(id: String): FailedLocalSubmission? =
        if (id.startsWith(LocalChatBackend.NEW_PREFIX)) firstSend?.second else saved[id]

    fun record(id: String, failure: FailedLocalSubmission): LocalSendFailures {
        if (id.startsWith(LocalChatBackend.NEW_PREFIX)) return LocalSendFailures(id to failure, saved)
        // Submissions may retain base64 images. Keep only the four most recent saved chats.
        val recent = (saved - id).toList().takeLast(3).toMap() + (id to failure)
        return LocalSendFailures(firstSend, recent)
    }

    fun remove(id: String): LocalSendFailures = when {
        firstSend?.first == id -> LocalSendFailures(null, saved)
        id in saved -> LocalSendFailures(firstSend, saved - id)
        else -> this
    }

    fun consume(id: String, offered: FailedLocalSubmission): LocalSendFailures = when {
        this[id] !== offered -> this
        firstSend?.second === offered -> LocalSendFailures(null, saved)
        else -> remove(id)
    }
}

internal fun sameLocalDraft(first: String, second: String): Boolean {
    fun saved(id: String) = LocalChatBackend.CHAT_PREFIX + id.removePrefix(LocalChatBackend.NEW_PREFIX)
    return (first.startsWith(LocalChatBackend.NEW_PREFIX) && saved(first) == second) ||
        (second.startsWith(LocalChatBackend.NEW_PREFIX) && saved(second) == first)
}

internal fun List<ChatAttachment>.withoutSubmitted(sent: List<ChatAttachment>): List<ChatAttachment> =
    filterNot { current -> sent.any { it === current } }

/** Only track fresh private copies returned by LocalChatStore.saveImage. */
internal class StagedLocalImages : AutoCloseable {
    private val files = mutableListOf<File>()
    var committed = false
        private set

    fun track(path: String): String {
        files.add(File(path))
        return path
    }

    fun commit() {
        committed = true
    }

    override fun close() {
        if (!committed) files.forEach { it.delete() }
    }
}
