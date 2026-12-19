package ai.antigem.data.agent

import ai.antigem.domain.model.ChatMessage

/**
 * A small in-memory cache of the messages of Cloud chats (stale-while-revalidate): opening a chat
 * again draws its last snapshot at once, while its backend refreshes it over the network and the
 * newer answer replaces it in place.
 *
 * Entries are keyed by (boxKey, harness, conversationId), so two boxes or two harnesses never read
 * each other's snapshot, and hold only what the chat screen already shows: no tokens, URLs or
 * request bodies are stored. The least recently used conversations are dropped past
 * [MAX_CONVERSATIONS], and past [MAX_MESSAGES] messages in total, so a long session cannot grow it
 * without bound.
 */
object CloudSnapshotCache {
    /** Conversations kept at most. */
    const val MAX_CONVERSATIONS = 32

    /** Messages kept at most across every conversation. */
    const val MAX_MESSAGES = 4_000

    /** One chat's saved messages and when they were saved. */
    data class Snapshot(val messages: List<ChatMessage>, val savedAtMs: Long)

    // accessOrder = true: a read or a write moves the entry to the end, so the eldest is the LRU one
    private val entries = object : LinkedHashMap<String, Snapshot>(16, 0.75f, true) {}

    /** The cache key of one conversation on one harness of one box. */
    fun key(boxKey: String, harness: String, conversationId: String): String =
        "$boxKey|${harness.lowercase()}|$conversationId"

    /** The last snapshot saved for [key], or null. Never refreshes anything. */
    @Synchronized
    fun get(key: String): Snapshot? = entries[key]

    /**
     * Saves [messages] for [key] and returns true when that replaced a different snapshot. An empty
     * list (nothing to show) or an identical one is a no-op, so a refresh never replaces a snapshot
     * with the same content.
     */
    @Synchronized
    fun put(key: String, messages: List<ChatMessage>): Boolean {
        if (key.isBlank() || messages.isEmpty()) return false
        val old = entries[key]
        if (old != null && old.messages == messages) return false
        entries[key] = Snapshot(messages, System.currentTimeMillis())
        trim()
        return true
    }

    /** Drops every snapshot of [boxKey] (its chats changed host), leaving other boxes' alone. */
    @Synchronized
    fun clearBox(boxKey: String) {
        entries.keys.removeAll { it.startsWith("$boxKey|") }
    }

    /** Drops every snapshot. */
    @Synchronized
    fun clear() = entries.clear()

    /** How many conversations are cached (diagnostics and tests). */
    @Synchronized
    fun size(): Int = entries.size

    /** Drops the least recently used entries until both caps hold. */
    private fun trim() {
        val it = entries.entries.iterator()
        while (it.hasNext() && (entries.size > MAX_CONVERSATIONS || totalMessages() > MAX_MESSAGES)) {
            it.next()
            it.remove()
        }
    }

    private fun totalMessages(): Int = entries.values.sumOf { it.messages.size }
}
