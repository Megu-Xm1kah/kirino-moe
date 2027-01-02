package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import java.io.File

/**
 * The newest part of chats opened before ("kept tails", docs/chat_fixes 3.7 and Phase 5), shown at once when one is
 * opened again, while its agent loads it: a re-open shows its rows in the first frame (often already parsed), and
 * after an app start the last chats show before the bridge answers. The agent's own messages take their place as soon
 * as they come; the ones that did not change are shown as the kept objects, so their rows are not parsed again.
 *
 * Kept when a chat is left: the messages from a prompt about [FeedWindow.START_MESSAGES] before the end, in memory for
 * the last [KEPT_IN_MEMORY] chats and on disk (`files/chat_tails/<agent>/<chat>.json`, written off the main thread,
 * through a temp file) for the last [KEPT_ON_DISK] within [DISK_BYTES]; the open chat's is written when the app goes to
 * the background too. On-device chats are left out (they are on the phone already). A deleted chat's goes with it.
 *
 * [pick] runs for every update of the chat screen's messages (on the main thread): it is what the screen shows.
 */
internal object ChatTails {
    private const val KEPT_IN_MEMORY = 6
    private const val KEPT_ON_DISK = 8
    private const val DISK_BYTES = 2L shl 20
    /**
     * A chat's file holds whole turns up to this many chars (its newest turn alone up to [FILE_MAX_CHARS]). Kept about
     * as big as an agent's first page: after an app start the file's messages are parsed before they show, and a bigger
     * file (a Claude chat once had 31 messages here against Claude's own 13) made that first open slower, not faster.
     */
    private const val FILE_CHARS = 160 shl 10
    private const val FILE_MAX_CHARS = 1 shl 20
    /** A chat's newest part bigger than this is not kept in memory when it is left (only its file, cut to fit). */
    private const val MEMORY_MAX_CHARS = 1L shl 20
    /** How long a chat whose agent said "done loading" still waits for that agent's messages before it counts as empty. */
    private const val GRACE_MS = 800L

    private val UNSAFE = Regex("[^A-Za-z0-9._-]")

    @Serializable
    private class DiskTail(val v: Int = 1, val chatId: String, val cut: Boolean = false, val messages: List<ChatMessage> = emptyList())

    /** [cut]: older messages of the chat are not in it (its rows start at its first message when it is shown). */
    private class Tail(val chatId: String, val agent: AgentKind, val messages: List<ChatMessage>, val cut: Boolean)

    private val json = Json { ignoreUnknownKeys = true }
    // one write or read at a time, in order
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    @Volatile private var dir: File? = null
    // the last message and count written per chat (only touched on [io]): an unchanged tail is not written again
    private val written = HashMap<String, Pair<ChatMessage, Int>>()

    // chat id → its kept tail, the most recently kept last (guarded by itself)
    private val memory = LinkedHashMap<String, Tail>(16, 0.75f, true)

    // ---- the chat on screen (main thread) ----
    private var openId: String? = null
    private var openAgent: AgentKind? = null
    /** The open chat's messages as its agent last sent them (kept as its tail when it is left). */
    private var lastSeen: List<ChatMessage>? = null
    /** What the screen was last given from the agent's messages for the open chat (kept while the agent reloads it). */
    private var lastOut: List<ChatMessage>? = null
    private class Showing(val chatId: String, val messages: List<ChatMessage>) {
        /** Its agent was seen loading the chat: when that ends without messages, the tail goes. */
        var sawLoading = false
        /** The tail's message ids: the agent's list holds its history once one of them is in it. */
        val ids: Set<String> by lazy { messages.mapTo(HashSet()) { it.id } }
    }
    @Volatile private var showing: Showing? = null
    /** The tail shown, until the agent's first messages for the chat are compared with it ([merged]). */
    private var mergeFrom: List<ChatMessage>? = null
    /** The agent's message → the kept one with the same content, shown instead (its rows are parsed already). */
    private var subst: java.util.IdentityHashMap<ChatMessage, ChatMessage>? = null
    private var loadingNow = false
    /** The open chat's agent was seen loading it, and when it said done (0: not yet); see [pick]. */
    private var sawLoadingOpen = false
    private var loadEndedAt = 0L
    @Volatile private var waitingNow = false
    private val main = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private val _version = MutableStateFlow(0)
    /** Bumped when a tail read from disk is to be shown: the screen's messages are picked again. */
    val version: StateFlow<Int> = _version.asStateFlow()

    /** Bumped when the agent's messages took the place of a shown tail (the screen keeps the end in view for them). */
    val handOvers = mutableIntStateOf(0)

    fun init(context: android.content.Context) {
        if (dir == null) dir = File(context.filesDir, "chat_tails")
    }

    /** True while chat [chatId] shows its kept tail (its agent is still loading it: more of it is not known yet). */
    fun isShowing(chatId: String): Boolean = showing?.chatId == chatId

    /**
     * What the chat screen shows for chat [chatId] (on [agent]) when its agent's list is [msgs] and it is [loading]:
     * the agent's own messages once they are this chat's, else the chat's kept tail while the agent loads it.
     */
    fun pick(chatId: String?, agent: AgentKind?, msgs: List<ChatMessage>, loading: Boolean): List<ChatMessage> {
        val id = chatId?.takeIf { agent != null && agent != AgentKind.LOCAL }
        onChat(id, agent)
        loadingNow = loading
        if (id == null) {
            waitingNow = false
            return msgs
        }
        // the agent's "done loading" can arrive before its messages (two separate updates): until the messages come, or
        // [GRACE_MS] after it said done, the chat still counts as loading (its kept tail stays; no empty chat flashes)
        val now = android.os.SystemClock.uptimeMillis()
        if (loading) {
            sawLoadingOpen = true
            loadEndedAt = 0L
        } else if (sawLoadingOpen && loadEndedAt == 0L) {
            loadEndedAt = now
            recheckAfter(GRACE_MS)
        }
        if (msgs.isNotEmpty() && msgs.last().conversationId == id) {
            waitingNow = false
            val s = showing
            if (s != null && loading && msgs.none { it.id in s.ids }) {
                // the agent has only what was sent while it loads the chat (a prompt), not its history yet: shown
                // under the tail until the history comes (it is not kept as the chat's tail either)
                s.sawLoading = true
                return s.messages + msgs
            }
            lastSeen = msgs
            if (showing != null) {
                showing = null
                handOvers.intValue++
            }
            return merged(msgs).also { lastOut = it }
        }
        val waiting = lastSeen == null && sawLoadingOpen && (loading || now - loadEndedAt < GRACE_MS)
        waitingNow = waiting
        val s = showing
        if (s == null) {
            // the open chat's agent emptied its list to load the chat again (a regenerate, a rewind, a reconnect): what
            // the chat showed stays until the new messages come (else it flashed empty), or GRACE_MS after the load
            // ended without any (it was emptied for good)
            val shown = lastOut
            if (shown != null && msgs.isEmpty() && (loading || (loadEndedAt != 0L && now - loadEndedAt < GRACE_MS))) return shown
            return msgs
        }
        if (loading) {
            s.sawLoading = true
        } else if (s.sawLoading && !waiting) {
            // its load ended with nothing (an empty chat, an error) and no messages came after it: what the agent has
            showing = null
            mergeFrom = null
            return msgs
        }
        return s.messages
    }

    /**
     * True while chat [chatId] (the one on screen) waits for its agent's messages: still loading, or done loading but its
     * messages have not come yet (see [GRACE_MS]). The screen shows it as loading meanwhile.
     */
    fun awaitingAgent(chatId: String?): Boolean = chatId != null && chatId == openId && waitingNow

    /** The open chat is looked at again after [ms] (its agent may have said "done" and sent nothing). */
    private fun recheckAfter(ms: Long) {
        main.launch {
            kotlinx.coroutines.delay(ms)
            _version.value++
        }
    }

    /** Another chat is on screen: the one left is kept; the new one shows its kept tail (from memory, or read from disk). */
    private fun onChat(id: String?, agent: AgentKind?) {
        if (id == openId) return
        val left = openId
        val leftAgent = openAgent
        val seen = lastSeen
        if (left != null && leftAgent != null && seen != null) keep(left, leftAgent, seen)
        openId = id
        openAgent = agent
        lastSeen = null
        lastOut = null
        sawLoadingOpen = false
        loadEndedAt = 0L
        waitingNow = false
        showing = null
        mergeFrom = null
        subst = null
        if (id == null || agent == null) return
        val kept = synchronized(memory) { memory[id] }
        if (kept != null) {
            showing = Showing(id, kept.messages)
            mergeFrom = kept.messages
        } else {
            readDisk(id, agent)
        }
    }

    /** The newest part of [msgs] (from a prompt, without a reply still being written). */
    private fun tailOf(chatId: String, agent: AgentKind, msgs: List<ChatMessage>): Tail? {
        val start = FeedWindow.startIndex(msgs, msgs.size, FeedWindow.START_MESSAGES)
        val part = msgs.subList(start, msgs.size).filterNot { it.isStreaming }
        return if (part.isEmpty()) null else Tail(chatId, agent, part, cut = start > 0)
    }

    private fun keep(chatId: String, agent: AgentKind, msgs: List<ChatMessage>) {
        val tail = tailOf(chatId, agent, msgs) ?: return
        // a huge newest part (one reply that ran for hours: the tail cannot start later than its prompt) is not held in
        // memory after the chat is left; its file keeps what fits (see write)
        val big = charsOf(tail.messages) > MEMORY_MAX_CHARS
        synchronized(memory) {
            if (big) memory.remove(chatId) else memory[chatId] = tail
            while (memory.size > KEPT_IN_MEMORY) memory.remove(memory.keys.first())
        }
        // its rows start at the tail's first message when it is opened again (the agent's page holds it too)
        if (tail.cut) FeedWindow.remember(chatId, tail.messages.first().id)
        write(tail)
    }

    /**
     * The agent's messages, with each one that is the same as the shown tail's (same id, equal content) replaced by the
     * tail's object: its rows, parsed already, are used again. Compared once, on the agent's first list for the chat;
     * later lists only look the objects up.
     */
    private fun merged(msgs: List<ChatMessage>): List<ChatMessage> {
        mergeFrom?.let { kept ->
            mergeFrom = null
            val byId = kept.associateBy { it.id }
            val map = java.util.IdentityHashMap<ChatMessage, ChatMessage>()
            for (m in msgs) {
                val k = byId[m.id] ?: continue
                if (k !== m && k == m) map[m] = k
            }
            subst = map.takeIf { it.isNotEmpty() }
        }
        val s = subst ?: return msgs
        // one apply only: the kept objects match the list they came from, later lists are new objects anyway
        subst = null
        var any = false
        val out = msgs.map { m -> s[m]?.also { any = true } ?: m }
        return if (any) out else msgs
    }

    /** About how big [msgs] are in memory, in chars (their texts and tool outputs). */
    private fun charsOf(msgs: List<ChatMessage>): Long = msgs.sumOf { m ->
        m.content.length.toLong() + (m.thoughtText?.length ?: 0) + (m.rawContent?.length ?: 0) + (m.rawPayload?.length ?: 0) +
            m.toolCalls.sumOf { it.output.length.toLong() + it.command.length }
    }

    /** The app went to the background: the open chat's tail is written (Android may end the process meanwhile). */
    fun onAppHidden() {
        val id = openId ?: return
        val agent = openAgent ?: return
        val seen = lastSeen ?: return
        tailOf(id, agent, seen)?.let { write(it) }
    }

    /** Memory is short: the tails in memory go (the ones on disk stay). */
    fun trimMemory() {
        synchronized(memory) { memory.clear() }
    }

    /** Returns cached tail messages (in-memory or on disk) for [chatId] without mutating UI state. Call off main thread. */
    internal fun cachedMessages(agent: AgentKind, chatId: String): List<ChatMessage> {
        synchronized(memory) { memory[chatId]?.messages }?.let { return it }
        val root = dir ?: return emptyList()
        val file = fileOf(root, agent, chatId)
        if (!file.isFile) return emptyList()
        val tail = runCatching { json.decodeFromString(DiskTail.serializer(), file.readText()) }.getOrNull()
        return if (tail != null && tail.chatId == chatId) tail.messages else emptyList()
    }

    /** Chat [chatId] was deleted: its tail goes, in memory and on disk. */
    fun forget(chatId: String) {
        synchronized(memory) { memory.remove(chatId) }
        if (openId == chatId) {
            lastSeen = null
            lastOut = null
        }
        val root = dir ?: return
        io.launch {
            written.remove(chatId)
            for (agent in AgentKind.entries) fileOf(root, agent, chatId).delete()
        }
    }

    private fun fileOf(root: File, agent: AgentKind, chatId: String): File {
        val safe = chatId.replace(UNSAFE, "_")
        val name = if (safe == chatId) safe else safe + "_" + Integer.toHexString(chatId.hashCode())
        return File(File(root, agent.name.lowercase()), name.take(120) + ".json")
    }

    /** Pictures as data and raw agent payloads are left out on disk (pictures are files; neither is needed to show it). */
    private fun forDisk(m: ChatMessage): ChatMessage {
        val atts = m.attachments.takeIf { l -> l.any { it.base64 != null } }?.map { it.copy(base64 = null) }
        val tools = m.toolCalls.takeIf { l -> l.any { t -> t.images.any { it.base64 != null } } }
            ?.map { t -> t.copy(images = t.images.map { it.copy(base64 = null) }) }
        if (m.rawPayload == null && atts == null && tools == null) return m
        return m.copy(rawPayload = null, attachments = atts ?: m.attachments, toolCalls = tools ?: m.toolCalls)
    }

    private fun write(tail: Tail) {
        val root = dir ?: return
        io.launch {
            runCatching {
                val msgs = tail.messages
                if (written[tail.chatId]?.let { (last, n) -> last === msgs.last() && n == msgs.size } == true) return@runCatching
                val file = fileOf(root, tail.agent, tail.chatId)
                val pieces = msgs.map { json.encodeToString(ChatMessage.serializer(), forDisk(it)) }
                // whole turns from the newest back, up to FILE_CHARS (the newest turn alone up to FILE_MAX_CHARS)
                var from = pieces.size
                var chars = 0L
                while (from > 0 && chars + pieces[from - 1].length <= FILE_CHARS) {
                    from--
                    chars += pieces[from].length
                }
                val start = if (from == 0) 0 else (from until msgs.size).firstOrNull { msgs[it].role == MessageRole.USER }
                    ?: msgs.indexOfLast { it.role == MessageRole.USER }.coerceAtLeast(0)
                val size = (start until pieces.size).sumOf { pieces[it].length.toLong() }
                if (size > FILE_MAX_CHARS) {
                    file.delete()
                    return@runCatching
                }
                val text = buildString((size + 128).toInt()) {
                    append("{\"v\":1,\"chatId\":").append(json.encodeToString(String.serializer(), tail.chatId))
                    append(",\"cut\":").append(tail.cut || start > 0).append(",\"messages\":[")
                    for (i in start until pieces.size) {
                        if (i > start) append(',')
                        append(pieces[i])
                    }
                    append("]}")
                }
                file.parentFile?.mkdirs()
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeText(text)
                if (!tmp.renameTo(file)) {
                    file.delete()
                    tmp.renameTo(file)
                }
                written[tail.chatId] = msgs.last() to msgs.size
                prune(root)
            }
        }
    }

    /** At most [KEPT_ON_DISK] files and [DISK_BYTES] in all: the ones written or read longest ago go first. */
    private fun prune(root: File) {
        val files = root.listFiles()?.flatMap { d -> d.listFiles()?.filter { it.name.endsWith(".json") }.orEmpty() }.orEmpty()
            .sortedByDescending { it.lastModified() }
        var total = 0L
        files.forEachIndexed { i, f ->
            total += f.length()
            if (i >= KEPT_ON_DISK || total > DISK_BYTES) f.delete()
        }
    }

    /** Reads chat [id]'s tail from disk; shown only while its agent is still loading it and nothing of it came yet. */
    private fun readDisk(id: String, agent: AgentKind) {
        val root = dir ?: return
        io.launch {
            val file = fileOf(root, agent, id)
            if (!file.isFile) return@launch
            val tail = runCatching { json.decodeFromString(DiskTail.serializer(), file.readText()) }.getOrNull()
            if (tail == null || tail.chatId != id || tail.messages.isEmpty()) {
                file.delete()
                return@launch
            }
            file.setLastModified(System.currentTimeMillis())
            withContext(Dispatchers.Main) {
                if (openId != id || lastSeen != null || showing != null || !loadingNow) return@withContext
                showing = Showing(id, tail.messages).also { it.sawLoading = true }
                mergeFrom = tail.messages
                // its rows start at the tail's first message (not at a part of it chosen as if it were the whole chat)
                if (tail.cut) FeedWindow.startAt(id, tail.messages.first().id)
                _version.value++
            }
        }
    }
}
