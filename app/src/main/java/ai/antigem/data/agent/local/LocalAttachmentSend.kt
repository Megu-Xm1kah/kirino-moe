package ai.antigem.data.agent.local

import ai.antigem.domain.model.ChatAttachment
import java.io.File

internal data class FailedLocalSubmission(val text: String, val images: List<ChatAttachment>)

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
