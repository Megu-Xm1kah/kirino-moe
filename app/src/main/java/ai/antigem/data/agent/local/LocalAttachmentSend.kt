package ai.antigem.data.agent.local

import ai.antigem.domain.model.ChatAttachment
import java.io.File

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
