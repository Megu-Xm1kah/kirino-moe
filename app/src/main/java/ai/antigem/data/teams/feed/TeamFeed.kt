package ai.antigem.data.teams.feed

import ai.antigem.data.teams.ChatItem
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Markers a harness puts in front of a message that is not plain words (see ChatMessage.content). */
const val THOUGHT_MARKER = "<!-- thought -->"
const val TOOL_CALL_MARKER = "<!-- tool_call:"

/**
 * The feed items of one member turn: what the harness returned after the prompt (thinking, replies, tool cards, media).
 * The line keeps the routing and the final words; these items are what the user sees (docs/teams/03-conversations.md).
 * Shared by every place that turns a native session into a feed (Teams chats, and Jarvis later).
 */
fun chatItemsOf(author: String, chatId: String, msgs: List<ChatMessage>): List<ChatItem> =
    msgs.filter { it.role == MessageRole.ASSISTANT || it.role == MessageRole.TOOL }.map { msg ->
        // some harnesses send thinking as a normal reply with a marker: it is reasoning, not words
        val thought = msg.content.startsWith(THOUGHT_MARKER)
        ChatItem(
            lineSeq = 0, chatId = chatId, author = author, role = msg.role.name.lowercase(),
            text = if (thought) "" else msg.content,
            reasoning = msg.thoughtText ?: if (thought) msg.content.removePrefix(THOUGHT_MARKER).trim() else null,
            toolCalls = msg.toolCalls.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            media = msg.attachments.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            model = msg.modelId, at = msg.createdAt
        )
    }
