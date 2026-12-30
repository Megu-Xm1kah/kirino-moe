package ai.antigem.ui.chat

import androidx.compose.runtime.Immutable
import ai.antigem.domain.chat.ChatMarkup
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.isFeedText
import ai.antigem.ui.components.parseMarkdownBlocks
import ai.antigem.ui.components.CodeBlockCache
import ai.antigem.ui.components.MarkdownTextCache
import java.util.concurrent.ConcurrentHashMap
import ai.antigem.i18n.L

@Immutable
sealed class ChatFeedItem(val key: String, val contentType: String) {
    @Immutable
    data class Summary(val message: ChatMessage) : ChatFeedItem("summary_${message.id}", "SUMMARY")
    @Immutable
    data class User(
        val message: ChatMessage,
        val connectedAbove: Boolean = false,
        val connectedBelow: Boolean = false
    ) : ChatFeedItem("user_${message.id}", "USER") {
        // Computed once per cached message, outside the streaming grouping loop.
        val callbackAgent = if (message.content.trimStart().startsWith("[from")) {
            ai.antigem.ui.components.parseAgentPrompt(message.content, strictCallback = true)
                ?.takeIf { it.callbackChatId != null }?.agent
        } else null
        val callback = callbackAgent != null
    }
    /** News Jarvis' teams sent to a Jarvis chat (shown as a card, not as the user's words). */
    @Immutable
    data class JarvisEvent(val message: ChatMessage) : ChatFeedItem("jarvis_event_${message.id}", "JARVIS_EVENT")
    @Immutable
    data class AssistantThinking(val messageId: String, val thoughtText: String, val durationMs: Long?, val isStreaming: Boolean) : ChatFeedItem("thought_$messageId", "THOUGHT")
    @Immutable
    data class AssistantBlock(val messageId: String, val blockIndex: Int, val block: MarkdownBlock, val isFirst: Boolean, val isLast: Boolean, val timelineEnd: Boolean? = null) : ChatFeedItem("block_${messageId}_$blockIndex", block.javaClass.simpleName)
    @Immutable
    data class AssistantTyping(val messageId: String, val modelId: String) : ChatFeedItem("active_assistant_typing", "TYPING")
    @Immutable
    data class AssistantFooter(val message: ChatMessage, val onTimeline: Boolean = false) : ChatFeedItem("footer_${message.id}", "FOOTER")
    @Immutable
    data class StreamingMessage(val message: ChatMessage) : ChatFeedItem("streaming_${message.id}", "STREAMING")
    /**
     * The top row while older messages of the chat have no rows yet (see [FeedWindow]): they are built when the list
     * comes near it, so it is seen only on a fast fling to the top.
     */
    @Immutable
    data object OlderLoader : ChatFeedItem("older_loader", "OLDER_LOADER")
    /** A wavy-line divider with a label: a new day, or a model switch. */
    @Immutable
    data class Divider(val id: String, val label: String) : ChatFeedItem("divider_$id", "DIVIDER")
    /**
     * An Antigravity voice call in the chat, as a wavy-line divider ("Voice call · 2:11 PM · 3m 01s"): a saved call
     * opens its transcript ([record]); a [live] one opens the call.
     */
    @Immutable
    data class VoiceCall(
        val id: String,
        val startedAt: Long,
        val durationMs: Long?,
        val live: Boolean,
        val record: ai.antigem.data.voice.VoiceChatRecord?
    ) : ChatFeedItem("voicecall_$id", "VOICE_CALL")
    /**
     * A run of a reply's thinking and tool steps folded into one pill (Settings → Appearance → Agent steps: Group).
     * [id] is the key of its first step. When [expanded], the [steps] follow the pill in the list as usual.
     * [live]: the agent is still working on this run; [startedAt] / [endedAt]: when it was seen to start / end (0 = unknown).
     */
    @Immutable
    data class StepGroup(
        val id: String,
        val steps: List<AssistantBlock>,
        val expanded: Boolean,
        val live: Boolean,
        val startedAt: Long,
        val endedAt: Long,
        val connectedAbove: Boolean = false,
        val connectedBelow: Boolean = false,
        val waiting: Boolean = false
    ) : ChatFeedItem("steps_$id", "STEP_GROUP")
}

/**
 * Folds the thinking and tool steps of replies (Settings → Appearance → Group Agent Steps, on by default; off: every
 * step is its own tile). A run of steps (no reply text between them) becomes one pill when it has at least the
 * "Fold after" number of steps (AuthPreferences.groupStepsMin, default 2; 1 = every run); shorter runs stay as they are. A pill the user opens stays open while
 * they stay in that chat (ChatScreen keeps which ones; opening another chat closes them all again).
 * Steps that need the user (an approval, a question), show a picture or are system notices always stay full tiles.
 */
object StepGroups {
    private val startedAt = ConcurrentHashMap<String, Long>()
    private val endedAt = ConcurrentHashMap<String, Long>()

    private val IMAGE_FILE = Regex(".*\\.(png|jpe?g|webp|gif)(\\?.*)?$", RegexOption.IGNORE_CASE)

    /**
     * Forgets the timers of the step groups of these messages (their chat's parsed items were dropped from
     * [ChatFeedCache]), so the timer maps don't grow for the whole app session. A group's key is
     * "steps_block_<messageId>_<blockIndex>".
     */
    fun forget(messageIds: Collection<String>) {
        if (messageIds.isEmpty()) return
        val ids = messageIds.toHashSet()
        fun owner(key: String): String? =
            if (key.startsWith(GROUP_KEY_PREFIX)) key.substring(GROUP_KEY_PREFIX.length).substringBeforeLast('_') else null
        startedAt.keys.removeAll { owner(it) in ids }
        endedAt.keys.removeAll { owner(it) in ids }
    }

    private const val GROUP_KEY_PREFIX = "steps_block_"

    private fun MarkdownBlock.AgentTool.isNotice() =
        toolCall.toolType == ToolType.SYSTEM_NOTIFICATION || toolCall.name == "system_notice"

    private fun MarkdownBlock.AgentTool.isImageBoundary(): Boolean {
        val call = toolCall
        return call.toolType == ToolType.GENERATE_IMAGE || call.images.isNotEmpty() ||
            ai.antigem.ui.components.isPreviewImageUri(call.output, call.name) ||
            (call.output.startsWith("file://") && call.output.matches(IMAGE_FILE))
    }

    fun isStep(item: ChatFeedItem): Boolean {
        if (item !is ChatFeedItem.AssistantBlock) return false
        return when (val block = item.block) {
            is MarkdownBlock.AgentThought -> true
            is MarkdownBlock.AgentTool -> {
                val t = block.toolCall
                t.status != "PENDING_APPROVAL" && t.status != "AWAITING_CHOICE" &&
                    t.toolType != ToolType.ASK_CHOICE && !block.isNotice() && !block.isImageBoundary()
            }
            else -> false
        }
    }

    fun isRunning(step: ChatFeedItem.AssistantBlock): Boolean = when (val block = step.block) {
        is MarkdownBlock.AgentThought -> block.isStreaming
        is MarkdownBlock.AgentTool -> block.toolCall.status == "RUNNING"
        else -> false
    }

    /**
     * [items] from [ChatFeedCache.buildFeedItems] with runs of at least [minSteps] steps folded when [enabled];
     * [expandedKeys]: the opened pills' keys.
     */
    fun apply(items: List<ChatFeedItem>, enabled: Boolean, minSteps: Int, expandedKeys: Set<String>, messages: List<ChatMessage>): List<ChatFeedItem> {
        val byId by lazy { messages.associateBy { it.id } }
        val out = ArrayList<ChatFeedItem>(items.size)
        val messagesWithRun = HashSet<String>()
        var previousHeader = -1
        // Commit intervening rows only when the next anchor is known.
        fun connectPrevious(): Boolean {
            if (previousHeader < 0) return false
            val previous = out[previousHeader]
            out[previousHeader] = when (previous) {
                is ChatFeedItem.StepGroup -> previous.copy(connectedBelow = true)
                is ChatFeedItem.User -> previous.copy(connectedBelow = true)
                else -> error("Unexpected timeline anchor: ${previous.contentType}")
            }
            for (index in previousHeader + 1 until out.size) {
                out[index] = when (val row = out[index]) {
                    is ChatFeedItem.AssistantBlock -> row.copy(timelineEnd = false)
                    is ChatFeedItem.AssistantFooter -> row.copy(onTimeline = true)
                    else -> row
                }
            }
            return true
        }
        var i = 0
        while (i < items.size) {
            val item = items[i]
            if (item is ChatFeedItem.User && item.callback) {
                val connected = connectPrevious()
                previousHeader = out.size
                out.add(if (connected) item.copy(connectedAbove = true) else item)
                i++
                continue
            }
            if (!isStep(item)) {
                // A turn can span several assistant messages, each with its own action footer.
                // Only these rows may bridge groups. User prompts and other feed boundaries reset the run.
                val block = (item as? ChatFeedItem.AssistantBlock)?.block
                if (item !is ChatFeedItem.AssistantFooter && block?.isFeedText != true &&
                    block !is MarkdownBlock.HorizontalRule &&
                    !(block is MarkdownBlock.AgentTool && block.isNotice())
                ) {
                    previousHeader = -1
                }
                out.add(item)
                i++
                continue
            }
            val start = i
            var j = i
            val run = ArrayList<ChatFeedItem.AssistantBlock>()
            var waiting = false
            while (j < items.size) {
                val row = items[j]
                when {
                    isStep(row) -> {
                        run.add(row as ChatFeedItem.AssistantBlock)
                        i = j + 1
                    }
                    row is ChatFeedItem.AssistantBlock && row.block is MarkdownBlock.AgentTool -> {
                        if (row.block.isImageBoundary()) break
                        val status = row.block.toolCall.status
                        if (row.messageId == run.last().messageId &&
                            (status == "PENDING_APPROVAL" || status == "AWAITING_CHOICE")) waiting = true
                    }
                    row is ChatFeedItem.AssistantBlock && row.block is MarkdownBlock.AgentError -> Unit
                    row is ChatFeedItem.AssistantFooter || row is ChatFeedItem.Summary ||
                        row is ChatFeedItem.JarvisEvent || row is ChatFeedItem.Divider -> Unit
                    else -> break
                }
                j++
            }
            val next = items.getOrNull(j)
            val first = run.first()
            val firstOfReply = messagesWithRun.add(first.messageId)
            run.forEach { messagesWithRun.add(it.messageId) }
            if (!enabled || run.size < minSteps) {
                out.addAll(items.subList(start, i))
                continue
            }
            val msg = byId[first.messageId]
            // still working: a step runs, or the run is the end of a reply that is still coming in (between two steps)
            val atReplyEnd = next !is ChatFeedItem.AssistantBlock || next.messageId != run.last().messageId
            val live = !waiting && (run.any { isRunning(it) } || (byId[run.last().messageId]?.isStreaming == true && atReplyEnd))
            val key = "steps_${first.key}"
            val now = System.currentTimeMillis()
            val started: Long
            val ended: Long
            if (live) {
                // the first run of a reply starts with the reply
                started = startedAt.getOrPut(key) {
                    val created = msg?.createdAt ?: 0L
                    if (firstOfReply && created in 1..now) created else now
                }
                endedAt.remove(key)
                ended = 0L
            } else {
                started = startedAt[key] ?: 0L
                ended = if (started > 0) endedAt.getOrPut(key) { now } else 0L
            }
            val open = key in expandedKeys
            // Defer marking progress until the next header so leading and trailing prose stays full width.
            val connected = connectPrevious()
            previousHeader = out.size
            out.add(ChatFeedItem.StepGroup(first.key, run, open, live, started, ended,
                connectedAbove = connected, waiting = waiting))
            for (index in start until i) {
                val row = items[index]
                when {
                    row is ChatFeedItem.AssistantFooter -> out.add(if (open) row.copy(onTimeline = true) else row)
                    row !is ChatFeedItem.AssistantBlock -> out.add(row)
                    open -> out.add(row.copy(timelineEnd = index == i - 1))
                    !isStep(row) -> out.add(row)
                }
            }
        }
        return out
    }
}

object ChatFeedCache {
    /**
     * How many chats keep their parsed items: the open one and the ones visited just before it, so switching back
     * and forth stays instant. Chats beyond that are dropped (they parse again, like a first open, when reopened).
     */
    private const val MAX_CHATS = 3

    /** One version per message id. Keep the latest object for the identity fast path. */
    private class Slot(
        val message: ChatMessage,
        val items: List<ChatFeedItem>
    ) {
        /** Theme the inline text and code of [items] were prewarmed for: 0 = not yet, 1 = light, 2 = dark. */
        @Volatile var warmed = 0
    }

    private class ChatSlots {
        /** message id → its slot */
        val slots = ConcurrentHashMap<String, Slot>()
        /** When the chat list last drew this chat (0 = only prewarmed, never drawn): the least recent goes first. */
        var shownAt = 0L
    }

    /** conversation id → its parsed messages; guarded by itself. */
    private val chats = HashMap<String, ChatSlots>()
    private var showCounter = 0L
    /** The chat the list draws now: never dropped. */
    @Volatile private var currentChat: String? = null

    /** The slots of [conversationId]; [shown]: the chat list is drawing it (it becomes the current chat). */
    private fun slotsFor(conversationId: String, shown: Boolean): ConcurrentHashMap<String, Slot> {
        val dropped = ArrayList<ChatSlots>(1)
        val slots = synchronized(chats) {
            val chat = chats.getOrPut(conversationId) { ChatSlots() }
            if (shown) {
                chat.shownAt = ++showCounter
                currentChat = conversationId
            }
            // over the limit: drop the chats drawn longest ago (prewarmed-only ones first), never this or the current one
            while (chats.size > MAX_CHATS) {
                val victim = chats.entries
                    .filter { it.key != conversationId && it.key != currentChat }
                    .minByOrNull { it.value.shownAt } ?: break
                chats.remove(victim.key)
                dropped.add(victim.value)
            }
            chat.slots
        }
        dropped.forEach { StepGroups.forget(it.slots.keys) }
        return slots
    }

    fun getOrParse(msg: ChatMessage): List<ChatFeedItem> = getOrParse(msg, slotsFor(msg.conversationId, shown = false))

    private fun getOrParse(msg: ChatMessage, slots: ConcurrentHashMap<String, Slot>): List<ChatFeedItem> =
        slotOf(msg, slots).items

    private fun slotOf(msg: ChatMessage, slots: ConcurrentHashMap<String, Slot>): Slot {
        val slot = slots[msg.id]
        // the very same message object as last time (Claude and Antigravity reuse unchanged messages): nothing to check
        if (slot != null && slot.message === msg) return slot
        if (slot != null) {
            val old = slot.message
            val reused = when {
                old == msg -> slot.items
                // Only the footer holds the full assistant message. Metadata changes can reuse markdown.
                msg.role == MessageRole.ASSISTANT && old.role == msg.role &&
                    old.content == msg.content && old.toolCalls == msg.toolCalls &&
                    old.thoughtText == msg.thoughtText && old.thoughtDurationMs == msg.thoughtDurationMs ->
                    slot.items.map { if (it is ChatFeedItem.AssistantFooter) ChatFeedItem.AssistantFooter(msg) else it }
                else -> null
            }
            if (reused != null) {
                return Slot(msg, reused).also {
                    it.warmed = slot.warmed
                    slots[msg.id] = it
                }
            }
        }
        // new or changed: parse it; the new slot replaces the old version
        return Slot(msg, parse(msg)).also { slots[msg.id] = it }
    }

    private fun parse(msg: ChatMessage): List<ChatFeedItem> {
        if (ChatPerf.on) ChatPerf.parses.incrementAndGet()
        val msgItems = mutableListOf<ChatFeedItem>()
        when (msg.role) {
            MessageRole.SUMMARY -> {
                msgItems.add(ChatFeedItem.Summary(msg))
            }
            MessageRole.USER -> {
                if (ai.antigem.data.jarvis.JarvisEvents.isEventMessage(msg.content)) {
                    msgItems.add(ChatFeedItem.JarvisEvent(msg))
                } else {
                    // Show the slash command the user typed, not the instructions it expanded to
                    val shown = ai.antigem.data.remote.PromptExpansion.collapse(msg.content)
                    // (the full text stays along for "View full prompt")
                    msgItems.add(ChatFeedItem.User(if (shown === msg.content) msg else msg.copy(content = shown, sentContent = msg.content)))
                }
            }
            MessageRole.ASSISTANT -> {
                val durTag = if (msg.thoughtDurationMs != null && msg.thoughtDurationMs > 0) ":${msg.thoughtDurationMs}" else ""
                val thoughtText = ChatMarkup.visibleReasoning(msg.thoughtText.orEmpty())
                val contentToParse = if (thoughtText.isNotBlank() && !hasEmbeddedThoughtBlock(msg.content)) {
                    ChatMarkup.thought(thoughtText, durTag) + "\n" + ChatMarkup.text(msg.content)
                } else {
                    msg.content
                }
                if (contentToParse.isNotEmpty() || msg.toolCalls.isNotEmpty()) {
                    val blocks = parseMarkdownBlocks(contentToParse, msg.toolCalls)
                    for (i in blocks.indices) {
                        msgItems.add(ChatFeedItem.AssistantBlock(
                            messageId = msg.id,
                            blockIndex = i,
                            block = blocks[i],
                            isFirst = i == 0,
                            isLast = i == blocks.lastIndex
                        ))
                    }
                }
                if (msg.content.isNotEmpty()) {
                    msgItems.add(ChatFeedItem.AssistantFooter(msg))
                }
            }
            else -> {}
        }
        return msgItems
    }

    /**
     * The last parse of a reply that is still coming in: the list is often rebuilt while that reply did not change
     * (another state changed), and then its text is not parsed again.
     *
     * [completedEnd] is the end of the reply's completed prefix: a blank-line boundary where the text before it
     * parses into blocks on its own ([completedBlocks]) and the text after it cannot change them. Appended text
     * only parses the tail; any edit, open fence, open `<details>`, footnote definition or tool call falls back to
     * a full parse.
     */
    private class StreamingParse(
        val messageId: String,
        val text: String,
        val toolCalls: List<ai.antigem.domain.model.ToolCall>,
        val blocks: List<MarkdownBlock>,
        val completedEnd: Int = 0,
        val completedBlocks: List<MarkdownBlock> = emptyList()
    )
    @Volatile private var lastStreamingParse: StreamingParse? = null

    private fun parseStreaming(messageId: String, text: String, toolCalls: List<ai.antigem.domain.model.ToolCall>): List<MarkdownBlock> {
        val last = lastStreamingParse
        if (last != null && last.messageId == messageId && last.toolCalls == toolCalls) {
            if (last.text == text) return last.blocks
            // appended text only: reuse the completed prefix when the boundary is certainly safe
            if (text.startsWith(last.text)) {
                val reused = parseAppended(last, messageId, text, toolCalls)
                if (reused != null) return reused
            }
        }
        return parseWhole(messageId, text, toolCalls).also { lastStreamingParse = it }.blocks
    }

    /** A full parse, still split at safe boundaries so the next update can reuse the completed prefix. */
    private fun parseWhole(messageId: String, text: String, toolCalls: List<ai.antigem.domain.model.ToolCall>): StreamingParse {
        val reuse = canReuse(text, toolCalls)
        var end = 0
        val completed = mutableListOf<MarkdownBlock>()
        if (reuse) {
            while (true) {
                val next = nextSafeBoundary(text, end) ?: break
                if (!segmentIsSafe(text, end, next)) break
                completed += parseMarkdownBlocks(text.substring(end, next), toolCalls)
                end = next
            }
        }
        val tail = if (end < text.length || toolCalls.isNotEmpty()) {
            parseMarkdownBlocks(text.substring(end), toolCalls)
        } else emptyList()
        val blocks = if (end == 0) tail else completed + tail
        return StreamingParse(messageId, text, toolCalls, blocks, end, completed)
    }

    /** Parses only the appended text of [text] after [last]'s completed prefix; null when reuse is unsafe. */
    private fun parseAppended(
        last: StreamingParse,
        messageId: String,
        text: String,
        toolCalls: List<ai.antigem.domain.model.ToolCall>
    ): List<MarkdownBlock>? {
        if (!canReuse(text, toolCalls)) return null
        var end = last.completedEnd
        // the completed blocks are copied at most once per update, then appended in place
        var completed: MutableList<MarkdownBlock>? = null
        while (true) {
            val next = nextSafeBoundary(text, end) ?: break
            if (!segmentIsSafe(text, end, next)) break
            val list = completed ?: last.completedBlocks.toMutableList()
            list += parseMarkdownBlocks(text.substring(end, next), toolCalls)
            completed = list
            end = next
        }
        val completedBlocks: List<MarkdownBlock> = completed ?: last.completedBlocks
        val tail = if (end < text.length) parseMarkdownBlocks(text.substring(end), toolCalls) else emptyList()
        val blocks = if (end == 0) tail else completedBlocks + tail
        lastStreamingParse = StreamingParse(messageId, text, toolCalls, blocks, end, completedBlocks)
        return blocks
    }

    /**
     * Whether a reply may be parsed in pieces at all. Footnote definitions anywhere resolve references earlier
     * in the text, and interactive app markers regroup code blocks after the whole parse: both need the whole
     * reply. Tool cards are resolved per parse invocation, so reuse waits until the reply has no tool calls.
     */
    internal fun canReuse(text: String, toolCalls: List<ai.antigem.domain.model.ToolCall>): Boolean {
        if (toolCalls.isNotEmpty()) return false
        if (FOOTNOTE_DEFINITION.containsMatchIn(text)) return false
        if (text.contains("interactive_ui", ignoreCase = true) ||
            text.contains("render_ui", ignoreCase = true) ||
            text.contains("interactive_app", ignoreCase = true) ||
            text.contains("create_interactive_app", ignoreCase = true)
        ) return false
        if (containsAppBlock(text)) return false
        return true
    }

    /**
     * App languages of `MarkdownContent.APP_LANGS` (private there; keep the two sets equal). An app block and its
     * supporting files may be separated by blank lines, so reuse across one of those boundaries would split them.
     */
    private val APP_LANGS = setOf("interactive_ui", "interactive_app", "html_app", "canvas_app", "widget", "ui", "mini_app")

    /** True when [text] opens a fenced code block whose language is an app language. */
    private fun containsAppBlock(text: String): Boolean {
        for (line in text.lineSequence()) {
            val trimmed = line.trimStart()
            val fence = when {
                trimmed.startsWith("```") -> '`'
                trimmed.startsWith("~~~") -> '~'
                else -> continue
            }
            val info = trimmed.dropWhile { it == fence }.trim()
            if (info.isEmpty()) continue
            val lang = info.substringBefore(':').substringBefore(' ').lowercase()
            if (lang in APP_LANGS) return true
        }
        return false
    }

    private val FOOTNOTE_DEFINITION = Regex("(?m)^ {0,3}\\[\\^[^\\]]+\\]:")

    /**
     * The start of the first non-blank line after a blank line at or after [from]: the prefix ending there is a
     * completed block, and the next line starts a fresh one. Scanning starts at [from] (always a line start from a
     * previous boundary), so a streaming update only walks the appended text.
     */
    internal fun nextSafeBoundary(text: String, from: Int): Int? {
        var lineStart = from.coerceIn(0, text.length)
        var sawBlank = false
        while (lineStart <= text.length) {
            val lineEnd = text.indexOf('\n', lineStart).let { if (it < 0) text.length else it }
            val blank = text.substring(lineStart, lineEnd).isBlank()
            if (blank) sawBlank = true else if (sawBlank) return lineStart
            if (lineEnd >= text.length) break
            lineStart = lineEnd + 1
        }
        return null
    }

    /**
     * True when [text]`[start, end)` can be parsed on its own at this boundary: it is balanced (no open code
     * fence, `<details>`, thought, error or HTML comment), and its first line starts a block that cannot attach
     * to the one before (no indentation, blockquote, table row or separator, reference or footnote definition).
     */
    private fun segmentIsSafe(text: String, start: Int, end: Int): Boolean {
        if (end <= start) return false
        val segment = text.substring(start, end)
        if (!segmentBalanced(segment)) return false
        val firstLine = segment.lineSequence().firstOrNull { it.isNotBlank() } ?: return false
        if (firstLine.first().isWhitespace()) return false
        val trimmed = firstLine.trimStart()
        if (trimmed.startsWith(">")) return false
        if (trimmed.startsWith("</")) return false
        if (trimmed.startsWith("|")) return false
        if (TABLE_SEPARATOR.matches(trimmed)) return false
        if (trimmed.startsWith("[^")) return false
        if (LINK_REFERENCE.matches(trimmed)) return false
        return true
    }

    private val TABLE_SEPARATOR = Regex("^\\|?[\\s:|-]*-[\\s:|-]*$")
    private val LINK_REFERENCE = Regex("^\\[[^\\]]+\\]:")
    private val THOUGHT_COMMENT_START = Regex("^<!--\\s*thought(?:[:\\s][^>]*?)?\\s*-->$", RegexOption.IGNORE_CASE)
    private val THOUGHT_COMMENT_END = Regex("^<!--\\s*/thought\\s*-->$", RegexOption.IGNORE_CASE)
    private val ERROR_COMMENT_START = Regex("^<!--\\s*error(?:[:\\s][^>]*?)?\\s*-->$", RegexOption.IGNORE_CASE)
    private val ERROR_COMMENT_END = Regex("^<!--\\s*/error\\s*-->$", RegexOption.IGNORE_CASE)

    internal fun hasEmbeddedThoughtBlock(content: String): Boolean =
        ChatMarkup.thoughtActivity(content).count > 0

    /** No multiline construct left open at the end of [segment]. */
    internal fun segmentBalanced(segment: String): Boolean {
        var opener = 0
        var inThoughtComment = false
        var inErrorComment = false
        var doubleDollars = 0
        var bracketOpen = 0
        var bracketClose = 0
        for (line in segment.lineSequence()) {
            val trimmed = line.trim()
            if (opener == 0) {
                val ticks = trimmed.takeWhile { it == '`' }.length
                if (ticks >= 3) {
                    opener = ticks
                    continue
                }
                if (trimmed.startsWith("~~~")) {
                    opener = -1
                    continue
                }
                if (inThoughtComment) {
                    if (THOUGHT_COMMENT_END.matches(trimmed)) inThoughtComment = false
                    continue
                }
                if (inErrorComment) {
                    if (ERROR_COMMENT_END.matches(trimmed)) inErrorComment = false
                    continue
                }
                if (THOUGHT_COMMENT_START.matches(trimmed)) {
                    inThoughtComment = true
                    continue
                }
                if (ERROR_COMMENT_START.matches(trimmed)) {
                    inErrorComment = true
                    continue
                }
                // display math spans lines: a blank line inside $$ or \[ ... \] is not a boundary
                doubleDollars += countOccurrences(line, "$$", false)
                bracketOpen += countOccurrences(line, "\\[", false)
                bracketClose += countOccurrences(line, "\\]", false)
            } else if (opener > 0) {
                val ticks = trimmed.takeWhile { it == '`' }.length
                if (ticks >= opener && trimmed.substring(ticks).isBlank()) opener = 0
            } else if (trimmed.startsWith("~~~")) {
                opener = 0
            }
        }
        if (opener != 0) return false
        if (inThoughtComment || inErrorComment) return false
        if (doubleDollars % 2 != 0) return false
        if (bracketOpen != bracketClose) return false
        if (countOccurrences(segment, "<details", true) != countOccurrences(segment, "</details>", true)) return false
        if (countOccurrences(segment, "<thought", true) != countOccurrences(segment, "</thought>", true)) return false
        if (countOccurrences(segment, "<error", true) != countOccurrences(segment, "</error>", true)) return false
        if (countOccurrences(segment, "<!--", false) != countOccurrences(segment, "-->", false)) return false
        return true
    }

    private fun countOccurrences(text: String, needle: String, ignoreCase: Boolean): Int {
        var count = 0
        var index = text.indexOf(needle, ignoreCase = ignoreCase)
        while (index >= 0) {
            count++
            index = text.indexOf(needle, index + needle.length, ignoreCase = ignoreCase)
        }
        return count
    }

    /**
     * Prewarm markdown blocks asynchronously on Dispatchers.Default for the most recent
     * window of messages (last 12 messages by default) so the UI thread has zero parsing work
     * during composition, without wasting memory/CPU on the entire chat history.
     */
    fun prewarm(messages: List<ChatMessage>, windowSize: Int = 12, isDark: Boolean = true) {
        if (messages.isEmpty()) return
        val targetMessages = if (messages.size > windowSize) messages.takeLast(windowSize) else messages
        val theme = if (isDark) 2 else 1
        var slotsChat: String? = null
        var slots: ConcurrentHashMap<String, Slot>? = null
        for (msg in targetMessages) {
            if (msg.isStreaming) continue
            if (slots == null || slotsChat != msg.conversationId) {
                slotsChat = msg.conversationId
                slots = slotsFor(msg.conversationId, shown = false)
            }
            val slot = slotOf(msg, slots)
            // this version's text and code were already prepared for this theme
            if (slot.warmed == theme) continue
            for (item in slot.items) {
                if (item is ChatFeedItem.AssistantBlock) {
                    when (val block = item.block) {
                        is MarkdownBlock.Code -> CodeBlockCache.prewarm(block.code, block.language)
                        is MarkdownBlock.Paragraph -> MarkdownTextCache.prewarm(block.text, isDark)
                        is MarkdownBlock.Header -> MarkdownTextCache.prewarm(block.text, isDark)
                        is MarkdownBlock.Bullet -> MarkdownTextCache.prewarm(block.text, isDark)
                        is MarkdownBlock.Numbered -> MarkdownTextCache.prewarm(block.text, isDark)
                        is MarkdownBlock.Blockquote -> MarkdownTextCache.prewarm(block.text, isDark)
                        is MarkdownBlock.Task -> MarkdownTextCache.prewarm(block.text, isDark)
                        else -> {}
                    }
                }
            }
            slot.warmed = theme
        }
    }

    /**
     * The chat as list items. With [dividers], a divider goes before the first prompt of each new day ("Sat, Oct 10")
     * and before the prompt of a reply whose model differs from the previous reply's ("Switched to Sonnet 5.5";
     * [modelName] turns a model id into its display name).
     */
    fun buildFeedItems(
        messages: List<ChatMessage>,
        selectedModelId: String,
        dividers: Boolean = false,
        modelName: (String) -> String = { it },
        /** Antigravity voice calls of the chat, oldest first: each goes before the first prompt sent after it started. */
        voiceCalls: List<ChatFeedItem.VoiceCall> = emptyList(),
        /**
         * Rows start at this message (a prompt; see [FeedWindow]); messages before it are not looked at, not even parsed.
         * Null, or an id not in [messages]: the whole chat.
         */
        fromId: String? = null,
        /** The agent has older messages it did not load: the loader row goes on top too. */
        olderAbove: Boolean = false
    ): List<ChatFeedItem> {
        val from = if (fromId == null) 0 else messages.indexOfLast { it.id == fromId }.coerceAtLeast(0)
        val result = ArrayList<ChatFeedItem>((messages.size - from) * 3 + 1)
        val seenKeys = HashSet<String>()
        // the chat being drawn: its parsed messages are kept (and it is never the one dropped)
        val chatId = messages.firstOrNull()?.conversationId
        val chatSlots = chatId?.let { slotsFor(it, shown = true) }

        fun addItem(item: ChatFeedItem) {
            if (seenKeys.add(item.key)) {
                result.add(item)
            }
        }

        var lastDay: String? = null
        var lastPromptAt = 0L
        var lastModel: String? = null
        var explicitSwitch = false
        // where the latest prompt's items start: a model divider goes right before that prompt
        var promptStart = -1
        var nextCall = 0
        fun addCall(call: ChatFeedItem.VoiceCall) {
            if (dividers) {
                val day = dayKey(call.startedAt)
                if (day != lastDay) {
                    addItem(ChatFeedItem.Divider("day_$day", dayLabel(call.startedAt)))
                    lastDay = day
                }
            }
            addItem(call)
        }
        if (from == 0 && olderAbove) addItem(ChatFeedItem.OlderLoader)
        if (from > 0) {
            addItem(ChatFeedItem.OlderLoader)
            // the first prompt's day divider (and the calls before it) belong to the rows above: they come with them, so
            // nothing is added between rows the user may be reading
            val top = messages[from]
            if (dividers && top.role == MessageRole.USER) lastDay = dayKey(top.createdAt)
            while (nextCall < voiceCalls.size && voiceCalls[nextCall].startedAt <= top.createdAt) nextCall++
        }
        for (index in from until messages.size) {
            val msg = messages[index]
            if (msg.role == MessageRole.USER) {
                while (nextCall < voiceCalls.size && voiceCalls[nextCall].startedAt <= msg.createdAt) addCall(voiceCalls[nextCall++])
            }
            if (dividers && msg.role == MessageRole.USER) {
                val day = dayKey(msg.createdAt)
                if (day != lastDay) {
                    addItem(ChatFeedItem.Divider("day_$day", dayLabel(msg.createdAt)))
                    lastDay = day
                } else if (lastPromptAt > 0 && msg.createdAt - lastPromptAt >= GAP_DIVIDER_MS) {
                    addItem(ChatFeedItem.Divider("gap_${msg.id}", dayLabel(msg.createdAt)))
                }
                lastPromptAt = msg.createdAt
                promptStart = result.size
            }
            val hasSwitch = dividers && msg.toolCalls.any { it.name == "system_notice" &&
                it.command.startsWith(L.agent.openCodeTranscript.modelSwitched + ": ") }
            if (dividers && msg.role == MessageRole.ASSISTANT && msg.modelId != null) {
                val previous = lastModel
                if (!explicitSwitch && !hasSwitch && previous != null && msg.modelId != previous) {
                    val divider = ChatFeedItem.Divider("model_${msg.id}", L.chat.feedCache.switchedToModelname(modelName(msg.modelId)))
                    if (seenKeys.add(divider.key)) result.add(if (promptStart >= 0) promptStart else result.size, divider)
                }
                lastModel = msg.modelId
                explicitSwitch = hasSwitch
            } else if (hasSwitch) {
                // A standalone notice belongs to the next model-bearing reply.
                explicitSwitch = true
            }
            // only the first reply after a prompt may put a divider before that prompt
            if (msg.role == MessageRole.ASSISTANT) promptStart = -1
            if (!msg.isStreaming) {
                val parsed = getOrParse(msg, if (chatSlots != null && msg.conversationId == chatId) chatSlots else slotsFor(msg.conversationId, shown = false))
                for (item in parsed) {
                    addItem(item)
                }
            } else if (msg.role == MessageRole.SUMMARY) {
                // a compaction still running: the "summarizing" card, not reply text
                addItem(ChatFeedItem.Summary(msg))
            } else {
                val hasActiveRunningTool = msg.toolCalls.any {
                    it.status == "RUNNING" || it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE"
                }
                val durTag = if (msg.thoughtDurationMs != null && msg.thoughtDurationMs > 0) ":${msg.thoughtDurationMs}" else ""
                val thoughtText = ChatMarkup.visibleReasoning(msg.thoughtText.orEmpty())
                val contentToParse = if (thoughtText.isNotBlank() && !hasEmbeddedThoughtBlock(msg.content)) {
                    val thought = ChatMarkup.thought(thoughtText, ":streaming$durTag")
                    if (msg.content.isBlank()) {
                        thought
                    } else {
                        thought + "\n" + ChatMarkup.text(msg.content)
                    }
                } else {
                    msg.content
                }
                if (contentToParse.isNotEmpty() || msg.toolCalls.isNotEmpty()) {
                    val blocks = parseStreaming(msg.id, contentToParse, msg.toolCalls)
                    for (i in blocks.indices) {
                        addItem(ChatFeedItem.AssistantBlock(
                            messageId = msg.id,
                            blockIndex = i,
                            block = blocks[i],
                            isFirst = i == 0,
                            isLast = i == blocks.lastIndex
                        ))
                    }
                } else if (!hasActiveRunningTool) {
                    // Only show waiting indicator before ANY output or tool call has appeared
                    addItem(ChatFeedItem.AssistantTyping(msg.id, selectedModelId))
                }
            }
        }
        // calls after the last prompt (or a call going on now) close the chat
        while (nextCall < voiceCalls.size) addCall(voiceCalls[nextCall++])
        // messages gone from the chat (rewind, fork, compaction), or above the rows now (the window moved back down):
        // drop their parsed items now and then, so they stay as many as the rows
        if (chatSlots != null && chatSlots.size > messages.size - from + PRUNE_SLACK) {
            val ids = HashSet<String>((messages.size - from) * 2)
            for (index in from until messages.size) ids.add(messages[index].id)
            val gone = chatSlots.keys.filter { it !in ids }
            gone.forEach { chatSlots.remove(it) }
            StepGroups.forget(gone)
        }
        return result
    }

    /** Extra slots a chat may hold before the ones of messages no longer in it are dropped. */
    private const val PRUNE_SLACK = 32

    /**
     * True when every finished message of [messages] is parsed already as this very object: its rows can then be built
     * on the main thread at once without parsing anything (switching back to a chat, a chat that got a new id).
     */
    fun allParsed(messages: List<ChatMessage>, fromId: String? = null): Boolean {
        if (messages.isEmpty()) return true
        val slots = synchronized(chats) { chats[messages.first().conversationId]?.slots } ?: return false
        val from = if (fromId == null) 0 else messages.indexOfLast { it.id == fromId }.coerceAtLeast(0)
        for (index in from until messages.size) {
            val m = messages[index]
            if (m.isStreaming) continue
            if (slots[m.id]?.message !== m) return false
        }
        return true
    }

    /** Drops every parsed message (all chats). */
    fun clear() {
        val dropped = synchronized(chats) {
            val all = chats.values.toList()
            chats.clear()
            all
        }
        lastStreamingParse = null
        dropped.forEach { StepGroups.forget(it.slots.keys) }
    }

    /**
     * Drops the parsed messages of every chat except the one drawn now (Android is short of memory, or the app went to
     * the background); the open chat keeps everything, so its list stays smooth.
     */
    fun trimToCurrent() {
        val keep = currentChat
        val dropped = synchronized(chats) {
            val gone = chats.filterKeys { it != keep }
            gone.keys.forEach { chats.remove(it) }
            gone.values.toList()
        }
        dropped.forEach { StepGroups.forget(it.slots.keys) }
    }

    /**
     * The local calendar day of [millis] (days since 1970 in the phone's time zone at that moment): a new divider starts
     * when it changes. Plain arithmetic, called for every prompt on every build (it used to make a Calendar each time).
     */
    private fun dayKey(millis: Long): String {
        val tz = java.util.TimeZone.getDefault()
        return Math.floorDiv(millis + tz.getOffset(millis), DAY_MS).toString()
    }

    private const val DAY_MS = 24 * 60 * 60 * 1000L

    /** A prompt sent this long after the previous one on the same day gets a divider with the time. */
    private const val GAP_DIVIDER_MS = 60 * 60 * 1000L

    /** "Sat, Oct 10, 15:45" (24-hour time) in the phone's language; the year is added when it is not this year. */
    private fun dayLabel(millis: Long): String {
        val locale = java.util.Locale.getDefault()
        val thisYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR)
        val year = java.util.Calendar.getInstance().apply { timeInMillis = millis }.get(java.util.Calendar.YEAR)
        val skeleton = (if (year == thisYear) "EEEMMMd" else "EEEMMMdyyyy") + "Hmm"
        // one formatter per language and skeleton (rows are built on several threads: a formatter is used by one at a time)
        val key = "${locale.toLanguageTag()}|$skeleton|${java.util.TimeZone.getDefault().id}"
        val format = synchronized(dayFormats) {
            dayFormats.getOrPut(key) {
                java.text.SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton), locale)
            }
        }
        return synchronized(format) { format.format(java.util.Date(millis)) }
    }

    private val dayFormats = HashMap<String, java.text.SimpleDateFormat>()
}

/**
 * What the chat's rows are built from: the chat on screen ([convKey]), its messages and what the dividers need. A new
 * object whenever one of them changes (compared by identity, never field by field).
 */
class FeedInput(
    val convKey: String,
    val messages: List<ChatMessage>,
    val selectedModelId: String,
    val modelName: (String) -> String,
    val voiceCalls: List<ChatFeedItem.VoiceCall>,
    /** The message the rows start at (see [FeedWindow]); null: the whole chat. */
    val rowTopId: String? = null,
    /** The agent has older messages it did not load yet. */
    val olderOnServer: Boolean = false
)

/**
 * The chat's rows together with the exact messages they were built from, for the chat [convKey]. Built off the main
 * thread (ChatScreen), the list and everything that compares messages with rows (end of a reply, following it, the
 * prompt just sent) read one snapshot, so the two can never be a frame apart.
 */
@Immutable
class FeedSnapshot(
    val convKey: String,
    val messages: List<ChatMessage>,
    val rows: List<ChatFeedItem>
) {
    companion object {
        fun build(input: FeedInput): FeedSnapshot {
            val t = if (ChatPerf.on) System.nanoTime() else 0L
            val p = if (ChatPerf.on) ChatPerf.parses.get() else 0
            val snapshot = FeedSnapshot(
                input.convKey,
                input.messages,
                // the date and model dividers are always on
                ChatFeedCache.buildFeedItems(input.messages, input.selectedModelId, dividers = true, modelName = input.modelName, voiceCalls = input.voiceCalls, fromId = input.rowTopId, olderAbove = input.olderOnServer)
            )
            if (ChatPerf.on) ChatPerf.rows(input.convKey, input.messages.size, snapshot.rows.size, ChatPerf.parses.get() - p, System.nanoTime() - t)
            return snapshot
        }
    }
}
