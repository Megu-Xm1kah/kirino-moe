package ai.antigem.data.chat

import java.util.UUID
import org.json.JSONObject
import ai.antigem.data.remote.PromptExpansion
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole

/** Kept by the watch only. Neither the anchor nor the user prompt goes into MCP metadata. */
internal class DispatchBoundary private constructor(
    private val expected: String,
    private val previous: String?,
    private val knownStart: Boolean
) {
    companion object {
        fun fromTranscript(prompt: String, transcript: List<ChatMessage>?, draft: Boolean,
                           belongs: (ChatMessage) -> Boolean): DispatchBoundary {
            val matching = transcript?.filter(belongs).orEmpty()
            return capture(prompt, matching, newChat = draft || transcript?.isEmpty() == true)
        }

        fun capture(prompt: String, before: List<ChatMessage>, newChat: Boolean = false): DispatchBoundary {
            val anchor = before.lastOrNull()?.id?.takeIf { it.isNotBlank() }
            return DispatchBoundary(PromptExpansion.collapse(prompt).trim(), anchor, newChat && before.isEmpty())
        }
    }

    // Pin the first verified turn across delivery retries. A later identical prompt is a different execution.
    private var userId: String? = null

    fun execution(history: List<ChatMessage>): List<ChatMessage> {
        val pinned = userId
        val start = if (pinned != null) {
            history.indices.singleOrNull { history[it].role == MessageRole.USER && history[it].id == pinned }
        } else {
            val after = when {
                previous != null -> (history.indices.singleOrNull { history[it].id == previous } ?: return emptyList()) + 1
                knownStart -> 0
                else -> return emptyList()
            }
            (after until history.size).firstOrNull { history[it].role == MessageRole.USER }
        } ?: return emptyList()
        val user = history[start]
        if (user.id.isBlank() || expected.isEmpty() || PromptExpansion.collapse(user.content).trim() != expected) return emptyList()
        userId = user.id
        val end = (start + 1 until history.size).firstOrNull { history[it].role == MessageRole.USER } ?: history.size
        return history.subList(start, end)
    }
}

internal data class WatchedDispatch(val metadata: JSONObject, val boundary: DispatchBoundary)

internal data class WorkerConfig(
    val model: String? = null,
    val effort: String? = null,
    val display: String? = null,
    val mode: String? = null,
    val target: String? = null,
    val profile: String? = null
) {
    fun asDispatch(action: String) = JSONObject().apply {
        put("version", 1)
        put("event", UUID.randomUUID().toString())
        put("action", action)
        put("model", model)
        put("effort", effort)
        put("display", display?.takeUnless { it == model || it.isBlank() })
        put("mode", mode)
        put("target", target)
        profile?.let { put("profile", it) }
    }
}
