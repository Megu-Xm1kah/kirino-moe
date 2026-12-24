package ai.antigem.companion.chat

import ai.antigem.domain.model.ChatMessage
import kotlinx.coroutines.flow.StateFlow

/** The state and controls the companion sheet needs from an isolated companion chat session. */
interface CompanionSession {
    val messages: StateFlow<List<ChatMessage>>
    val streaming: StateFlow<Boolean>
    val canSend: StateFlow<Boolean>
    val problem: StateFlow<String?>
    fun send(text: String): Boolean
    fun stop()
}
