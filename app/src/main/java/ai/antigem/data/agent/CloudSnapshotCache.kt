package ai.antigem.data.agent

import ai.antigem.domain.model.ChatMessage
import java.util.concurrent.atomic.AtomicLong

/**
 * The box a Cloud request belongs to, and the attachment generation it was started in.
 *
 * A backend captures one when it attaches to a chat (or starts a request) and checks it again
 * before applying an answer: a late answer from Box A never fills Box B's cache or UI.
 */
data class CloudBoxScope(val boxKey: String, val generation: Long)

/**
 * Follows the box a Cloud backend is attached to. [attach] opens a new generation, [detach] ends it,
 * and [isCurrent] accepts only the scope captured for the attachment that is still live on the box
 * that is still configured.
 */
class CloudBoxScopeTracker(private val boxKey: () -> String) {
    private val generation = AtomicLong(0)
    @Volatile private var current: CloudBoxScope? = null

    /** Starts a generation for the box configured now and returns its scope. */
    @Synchronized
    fun attach(): CloudBoxScope {
        val scope = CloudBoxScope(boxKey(), generation.incrementAndGet())
        current = scope
        return scope
    }

    /** Ends the attachment: every in-flight answer is stale from now on. */
    @Synchronized
    fun detach() {
        generation.incrementAndGet()
        current = null
    }

    /** True while [scope] is the live attachment on the box that is still configured. */
    @Synchronized
    fun isCurrent(scope: CloudBoxScope?): Boolean {
        val c = current ?: return false
        return scope != null && scope.generation == c.generation && scope.boxKey == boxKey()
    }
}

/**
 * A small in-memory cache of the messages of Cloud chats (stale-while-revalidate): opening a chat
 * again draws its last snapshot at once, while its backend refreshes it over the network and the
 * newer answer replaces it in place.
 *
 * Entries are keyed by (boxKey, harness, conversationId), so two boxes or two harnesses never read
 * each other's snapshot, and hold only what the chat screen already shows: no tokens, URLs or
 * request bodies are stored. The least recently used conversations are dropped past
 * [MAX_CONVERSATIONS], past [MAX_MESSAGES] messages or past [MAX_BYTES] estimated UTF-16 bytes in
 * total, so a long session cannot grow it without bound; one snapshot larger than
 * [MAX_SNAPSHOT_BYTES] is never kept.
 */
object CloudSnapshotCache {
    /** Conversations kept at most. */
    const val MAX_CONVERSATIONS = 32

    /** Messages kept at most across every conversation. */
    const val MAX_MESSAGES = 4_000

    /** Estimated UTF-16 bytes kept at most across every conversation. */
    const val MAX_BYTES = 8 * 1024 * 1024

    /** Largest single snapshot kept: a chat bigger than this is not cached. */
    const val MAX_SNAPSHOT_BYTES = 1 * 1024 * 1024

    /** One chat's saved messages, when they were saved and their estimated size. */
    data class Snapshot(val messages: List<ChatMessage>, val savedAtMs: Long, val bytes: Int)

    // accessOrder = true: a read or a write moves the entry to the end, so the eldest is the LRU one
    private val entries = object : LinkedHashMap<String, Snapshot>(16, 0.75f, true) {}

    // the totals of what entries holds, kept as entries come and go: trim() and totalBytes() never rescan them
    private var messagesTotal = 0
    private var bytesTotal = 0L

    /** The cache key of one conversation on one harness of one box. */
    fun key(boxKey: String, harness: String, conversationId: String): String =
        "$boxKey|${harness.lowercase()}|$conversationId"

    /** The last snapshot saved for [key], or null. Never refreshes anything. */
    @Synchronized
    fun get(key: String): Snapshot? = entries[key]

    /**
     * Saves [messages] for [key] and returns true when that replaced a different snapshot. An empty
     * list (nothing to show), an identical one, or one over [MAX_SNAPSHOT_BYTES] is a no-op, so a
     * refresh never replaces a snapshot with the same content and one huge chat is never kept.
     */
    @Synchronized
    fun put(key: String, messages: List<ChatMessage>): Boolean {
        if (key.isBlank() || messages.isEmpty()) return false
        val old = entries[key]
        // the very list, or the same content: nothing to replace (the deep compare only runs when it can differ)
        if (old != null && (old.messages === messages || old.messages == messages)) return false
        val bytes = estimatedBytes(messages)
        if (bytes > MAX_SNAPSHOT_BYTES) return false
        entries[key] = Snapshot(messages, System.currentTimeMillis(), bytes)
        messagesTotal += messages.size - (old?.messages?.size ?: 0)
        bytesTotal += bytes.toLong() - (old?.bytes ?: 0).toLong()
        trim()
        return true
    }

    /**
     * Saves a server's authoritative list for [key]: like [put], but an empty list drops the
     * snapshot instead of leaving a stale one (the chat was cleared, rolled back or deleted).
     */
    @Synchronized
    fun putAuthoritative(key: String, messages: List<ChatMessage>): Boolean {
        if (messages.isEmpty()) return invalidate(key)
        // too big to keep: never leave the older snapshot behind as if it were this answer
        if (estimatedBytes(messages) > MAX_SNAPSHOT_BYTES) return invalidate(key)
        return put(key, messages)
    }

    /** Drops one conversation's snapshot (deleted, or the server says it is empty). */
    @Synchronized
    fun invalidate(key: String): Boolean {
        val old = entries.remove(key) ?: return false
        messagesTotal -= old.messages.size
        bytesTotal -= old.bytes
        return true
    }

    /** Drops every snapshot of [boxKey] (its chats changed host), leaving other boxes' alone. */
    @Synchronized
    fun clearBox(boxKey: String) {
        val prefix = "$boxKey|"
        val it = entries.entries.iterator()
        while (it.hasNext()) {
            val entry = it.next()
            if (!entry.key.startsWith(prefix)) continue
            messagesTotal -= entry.value.messages.size
            bytesTotal -= entry.value.bytes
            it.remove()
        }
    }

    /** Drops every snapshot. */
    @Synchronized
    fun clear() {
        entries.clear()
        messagesTotal = 0
        bytesTotal = 0L
    }

    /** How many conversations are cached (diagnostics and tests). */
    @Synchronized
    fun size(): Int = entries.size

    /** The estimated bytes cached in total (diagnostics and tests). */
    @Synchronized
    fun totalBytes(): Int = bytesTotal.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

    /** Drops the least recently used entries until every cap holds. */
    private fun trim() {
        val it = entries.entries.iterator()
        while (it.hasNext() && (entries.size > MAX_CONVERSATIONS || messagesTotal > MAX_MESSAGES || bytesTotal > MAX_BYTES)) {
            val entry = it.next()
            messagesTotal -= entry.value.messages.size
            bytesTotal -= entry.value.bytes
            it.remove()
        }
    }

    /** UTF-16 estimate (2 bytes per char) of the text one snapshot retains. */
    internal fun estimatedBytes(messages: List<ChatMessage>): Int {
        var chars = 0L
        for (m in messages) {
            chars += m.content.length + (m.thoughtText?.length ?: 0) + (m.rawContent?.length ?: 0) +
                (m.rawPayload?.length ?: 0) + (m.contextSummary?.length ?: 0)
            for (t in m.toolCalls) {
                chars += t.name.length + t.command.length + t.output.length
                t.questionnaire?.let { chars += it.toString().length }
                for (img in t.images) chars += img.name.length + (img.base64?.length ?: 0)
            }
            for (a in m.attachments) chars += a.name.length + (a.base64?.length ?: 0)
        }
        return (chars * 2).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
