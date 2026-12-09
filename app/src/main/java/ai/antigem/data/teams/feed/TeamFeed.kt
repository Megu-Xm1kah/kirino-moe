package ai.antigem.data.teams.feed

import ai.antigem.data.teams.ChatItem
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The feed items of one member turn: what the harness returned after the prompt (thinking, replies, tool cards, media).
 * The line keeps the routing and the final words; these items are what the user sees (docs/teams/03-conversations.md).
 * Shared by every place that turns a native session into a feed (Teams chats, and Jarvis later).
 */
fun chatItemsOf(author: String, chatId: String, msgs: List<ChatMessage>): List<ChatItem> =
    msgs.filter { it.role == MessageRole.ASSISTANT || it.role == MessageRole.TOOL }.map { msg ->
        ChatItem(
            lineSeq = 0, chatId = chatId, author = author, role = msg.role.name.lowercase(),
            text = msg.content, reasoning = msg.thoughtText,
            toolCalls = msg.toolCalls.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            media = msg.attachments.takeIf { it.isNotEmpty() }?.let { Json.encodeToString(it) },
            model = msg.modelId, at = msg.createdAt
        )
    }
