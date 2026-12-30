package ai.antigem.ui.components

import androidx.compose.runtime.mutableStateMapOf
import ai.antigem.domain.model.ToolCall

/**
 * In-RAM expansion state cache for tool calls in chat.
 * Survives LazyColumn item recycling/scrolling.
 * Clears automatically when the user switches to a different conversation.
 */
object ToolCallExpansionCache {
    private var activeChatId: String? = null
    private var restored = false
    val expansionMap = mutableStateMapOf<String, Boolean>()

    fun setChat(chatId: String?) {
        if (chatId != activeChatId) {
            val previousChatId = activeChatId
            if (previousChatId != null) {
                ChatViewStash.saveTools(previousChatId, expansionMap.toMap())
            }
            activeChatId = chatId
            expansionMap.clear()
            // back from a chat opened from this one (a subagent's): the cards that were open are open again
            val stashed = ChatViewStash.takeTools(chatId)
            stashed?.let { expansionMap.putAll(it) }
            restored = stashed != null
        }
    }

    /**
     * A part of a card opened on its own ("Show all N lines", "Show full command"): kept with the cards' own state, so
     * it is per chat (another chat's card with the same step number stays folded) and goes when the chat is left.
     */
    fun isPartOpen(toolCall: ToolCall, part: String): Boolean = expansionMap["$part:" + getKey(toolCall)] == true

    fun togglePart(toolCall: ToolCall, part: String) {
        val key = "$part:" + getKey(toolCall)
        expansionMap[key] = expansionMap[key] != true
    }

    fun isExpanded(toolCall: ToolCall, default: Boolean = false): Boolean {
        checkChatContext(toolCall)
        val key = getKey(toolCall)
        return expansionMap[key] ?: default
    }

    fun setExpanded(toolCall: ToolCall, expanded: Boolean) {
        checkChatContext(toolCall)
        val key = getKey(toolCall)
        expansionMap[key] = expanded
    }

    fun toggle(toolCall: ToolCall, default: Boolean = false): Boolean {
        val next = !isExpanded(toolCall, default)
        setExpanded(toolCall, next)
        return next
    }

    private fun checkChatContext(toolCall: ToolCall) {
        val convId = toolCall.trajectoryId?.takeIf { it.isNotBlank() }
        if (convId != null && activeChatId != null && convId != activeChatId) {
            val previousChatId = activeChatId
            activeChatId = convId
            // (a chat just put back as it was left keeps its open cards: its cards name the chat by another id)
            if (restored) {
                restored = false
            } else {
                if (previousChatId != null) {
                    ChatViewStash.saveTools(previousChatId, expansionMap.toMap())
                }
                expansionMap.clear()
                val stashed = ChatViewStash.takeTools(convId)
                stashed?.let { expansionMap.putAll(it) }
                restored = stashed != null
            }
        }
    }

    fun getKey(toolCall: ToolCall): String {
        return if (toolCall.stepIndex != null) {
            "step_${toolCall.stepIndex}"
        } else {
            "id_${toolCall.id}"
        }
    }

    fun clear() {
        activeChatId = null
        expansionMap.clear()
    }
}

/**
 * In-RAM expansion state cache for code blocks in chat.
 * Survives LazyColumn recycling when scrolled out of view.
 * Clears automatically when switching conversations.
 */
object CodeBlockExpansionCache {
    private var activeChatId: String? = null
    val expansionMap = mutableStateMapOf<String, Boolean>()

    fun setChat(chatId: String?) {
        if (chatId != activeChatId) {
            val previousChatId = activeChatId
            if (previousChatId != null) {
                ChatViewStash.saveCode(previousChatId, expansionMap.toMap())
            }
            activeChatId = chatId
            expansionMap.clear()
            ChatViewStash.takeCode(chatId)?.let { expansionMap.putAll(it) }
        }
    }

    fun isExpanded(key: String, default: Boolean = false): Boolean {
        return expansionMap[key] ?: default
    }

    fun setExpanded(key: String, expanded: Boolean) {
        expansionMap[key] = expanded
    }

    fun toggle(key: String, default: Boolean = false): Boolean {
        val next = !isExpanded(key, default)
        setExpanded(key, next)
        return next
    }

    fun clear() {
        activeChatId = null
        expansionMap.clear()
    }
}


data class ChatScrollState(
    val anchorKey: String?,
    val firstVisibleIndex: Int,
    val scrollOffset: Int,
    val atBottom: Boolean
)

/**
 * Per-chat view state (open tool/code cards, open step groups, and scroll position) kept in memory across chat
 * switches so returning to a chat restores the view exactly as it was left.
 */
object ChatViewStash {
    private const val MAX_CHATS = 32
    private val lock = Any()

    private fun <V> recent(): LinkedHashMap<String, V> = object : LinkedHashMap<String, V>(MAX_CHATS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>?) = size > MAX_CHATS
    }

    private val tools = recent<Map<String, Boolean>>()
    private val code = recent<Map<String, Boolean>>()
    private val groups = recent<Set<String>>()
    private val scrolls = recent<ChatScrollState>()

    fun save(chatId: String, openGroups: Set<String>, scroll: ChatScrollState? = null) {
        val toolsSnap = ToolCallExpansionCache.expansionMap.toMap()
        val codeSnap = CodeBlockExpansionCache.expansionMap.toMap()
        synchronized(lock) {
            tools[chatId] = toolsSnap
            code[chatId] = codeSnap
            groups[chatId] = openGroups
            if (scroll != null) scrolls[chatId] = scroll
        }
    }

    /** Saves the state the composable itself owns, without reading the live expansion caches (by then they may be another chat's). */
    fun saveViewState(chatId: String, openGroups: Set<String>, scroll: ChatScrollState? = null) {
        synchronized(lock) {
            groups[chatId] = openGroups
            if (scroll != null) scrolls[chatId] = scroll
        }
    }

    fun saveTools(chatId: String, map: Map<String, Boolean>) {
        synchronized(lock) { tools[chatId] = map }
    }

    fun saveCode(chatId: String, map: Map<String, Boolean>) {
        synchronized(lock) { code[chatId] = map }
    }

    fun saveScroll(chatId: String, state: ChatScrollState) {
        synchronized(lock) { scrolls[chatId] = state }
    }

    fun peekScroll(chatId: String?): ChatScrollState? = chatId?.let {
        synchronized(lock) { scrolls[it] }
    }

    fun clearScroll(chatId: String?) {
        if (chatId == null) return
        synchronized(lock) { scrolls.remove(chatId) }
    }

    fun resolveScrollTarget(saved: ChatScrollState, itemKeys: List<Any>): Pair<Int, Int>? {
        if (saved.atBottom || itemKeys.isEmpty()) return null
        val offset = saved.scrollOffset.coerceAtLeast(0)
        val anchorKey = saved.anchorKey
        if (anchorKey != null) {
            val exactIndex = itemKeys.indexOfFirst { it == anchorKey }
            if (exactIndex >= 0) return exactIndex to offset
        }
        return saved.firstVisibleIndex.coerceIn(0, itemKeys.lastIndex) to offset
    }

    fun takeTools(chatId: String?): Map<String, Boolean>? = chatId?.let {
        synchronized(lock) { tools.remove(it) }
    }

    fun takeCode(chatId: String?): Map<String, Boolean>? = chatId?.let {
        synchronized(lock) { code.remove(it) }
    }

    fun takeGroups(chatId: String?): Set<String>? = chatId?.let {
        synchronized(lock) { groups.remove(it) }
    }
}
