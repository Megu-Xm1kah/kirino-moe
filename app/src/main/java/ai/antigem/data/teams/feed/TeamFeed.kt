package ai.antigem.data.teams.feed

import ai.antigem.data.teams.ChatItem
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Markers a harness puts in front of a message that is not plain words (see ChatMessage.content). */
private val thoughtBlock = Regex("(?ms)^<!-- thought(?::streaming)? -->(.*?)(?:^<!-- /thought -->|\\z)")
private val toolMarker = Regex("(?m)^<!--\\s*tool_call:[^>\\n]*-->[ \\t]*$")

/** Native transcripts put control markers on their own lines alongside the visible reply. */
fun ChatItem.separateSteps(): ChatItem {
    if (!text.contains("<!--")) return this
    val thoughts = thoughtBlock.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
    val body = toolMarker.replace(thoughtBlock.replace(text, ""), "").trim('\n', '\r')
    return copy(text = body, reasoning = reasoning ?: thoughts.joinToString("\n\n").ifBlank { null })
}

/**
 * The feed items of one member turn: what the harness returned after the prompt (thinking, replies, tool cards, media).
 * The line keeps the routing and the final words; these items are what the user sees (docs/teams/03-conversations.md).
 * Shared by every place that turns a native session into a feed (Teams chats, and Jarvis later).
 */
fun chatItemsOf(author: String, chatId: String, msgs: List<ChatMessage>): List<ChatItem> =
    msgs.filter { it.role == MessageRole.ASSISTANT || it.role == MessageRole.TOOL }.map { msg ->
        // some harnesses send thinking as a normal reply with a marker: it is reasoning, not words
        ChatItem(
            lineSeq = 0, chatId = chatId, author = author, role = msg.role.name.lowercase(),
            text = msg.content,
            reasoning = msg.thoughtText,
            toolCalls = msg.toolCalls.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            media = msg.attachments.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            model = msg.modelId, at = msg.createdAt
        ).separateSteps()
    }
