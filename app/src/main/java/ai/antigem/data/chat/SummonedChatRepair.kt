package ai.antigem.data.chat

import ai.antigem.data.preferences.SummonedChatLinks
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation

/**
 * Repairs old summon edges from the transcripts themselves.
 *
 * A chat started with chat_new gets a JSON row back that contains its own id, and the parent keeps that
 * tool output. So for a child with no recorded parent, its exact parent is the chat whose transcript holds
 * a chat_new call whose output contains the child's id. No text matching, no guessing: no match, or more
 * than one, leaves the child alone.
 *
 * Runs once per install ([SummonedChatLinks.needsRepair]): old links were guessed or missing, while new
 * ones are exact because chat_new requires the parent.
 */
object SummonedChatRepair {

    /**
     * One pass over [conversations]. [readMessages] returns a chat's messages (empty when it cannot be
     * read). [linked] is the edges already recorded. Returns how many edges were added.
     */
    suspend fun repair(
        conversations: List<Conversation>,
        linked: Map<String, String>,
        readMessages: suspend (String) -> List<ChatMessage>,
    ): Int {
        val wanted = conversations
            .filter { it.id !in linked && it.parentConversationId.isNullOrBlank() }
            .map { it.id }
            .toSet()
        if (wanted.isEmpty()) return 0
        // a parent was touched at or after the child it started: older chats cannot be its parent.
        // An unlinked chat can still be a parent (a leaked chat that summoned others), so it is scanned too.
        val oldest = conversations.filter { it.id in wanted }.minOf { it.createdAt }
        val candidates = conversations
            .filter { it.updatedAt >= oldest }
            .sortedByDescending { it.updatedAt }
        val found = HashMap<String, String>()
        val ambiguous = HashSet<String>()
        for (parent in candidates) {
            for (message in readMessages(parent.id)) for (call in message.toolCalls) {
                if (!call.name.contains("chat_new", ignoreCase = true) &&
                    !call.command.contains("chat_new", ignoreCase = true)
                ) continue
                if (call.output.isBlank()) continue
                for (child in wanted) {
                    if (child == parent.id || child in ambiguous || found[child] == parent.id ||
                        !call.output.contains(child)
                    ) continue
                    when {
                        found[child] == null -> found[child] = parent.id
                        found[child] == parent.id -> Unit
                        // two chats claiming one child: never a guess
                        else -> { found.remove(child); ambiguous.add(child) }
                    }
                }
            }
        }
        found.forEach { (child, parent) -> SummonedChatLinks.link(parent, child) }
        return found.size
    }
}
