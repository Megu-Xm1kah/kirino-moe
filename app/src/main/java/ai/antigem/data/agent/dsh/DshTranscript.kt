package ai.antigem.data.agent.dsh

import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import ai.antigem.domain.chat.ChatMarkup
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChoiceOption
import ai.antigem.domain.model.ChoiceQuestion
import ai.antigem.domain.model.ChoiceQuestionnaire
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.TokenUsage
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.util.TreeMap
import ai.antigem.i18n.L

/**
 * One DeepSeek Harness chat (session) as the app shows it. dsh describes a chat as an append-only log of session events
 * (`user/message`, one `assistant/message` per model step, `tool/call`, `tool/result`, `turn/end`…). The saved log
 * (`/transcript`, a page of the newest turns first) and live `session.event` notifications fill the same ordered map
 * here, keyed by the event's own sequence number (the log's), so the two never duplicate. It is rendered into
 * [ChatMessage]s: every prompt the user typed is one message, and everything a turn did after it is one assistant
 * message (like a Codex turn). The model's text while it is written comes from the bridge's live stream ([applyLive]).
 *
 * Not thread safe: the backend only touches it on its single worker.
 */
class DshTranscript(var sessionId: String = "") {

    /** A prompt sent from the app that dsh has not logged as a user message yet. */
    class LocalPrompt(
        val clientId: String, val text: String, val attachmentNames: List<String>, val created: Long,
        /** Pictures sent with it, shown as previews until dsh logs the message. */
        val images: List<ChatAttachment> = emptyList(),
        /** dsh's id of the message, once `session/query` answered. */
        var messageId: String? = null
    )

    /** A question dsh asked (`user-question/ask`, plan reviews included), answered in the chat's question card. */
    class Question(val key: String, val questions: List<JsonObject>)

    private val events = TreeMap<Long, JsonObject>()
    /** The log's first line: `{type:"session", id, createdAt, cwd, delegationDepth, origin?, parentSession?}`. */
    var header: JsonObject? = null
        private set
    private val localPrompts = LinkedHashMap<String, LocalPrompt>()
    /**
     * Pictures sent from the app, by dsh's message id: the confirmed message keeps showing them instead of blanking
     * out while the bridge's copy loads. Only for messages sent in this chat while it is open.
     */
    private val sentImages = HashMap<String, List<ChatAttachment>>()
    private val errorCards = mutableListOf<Pair<Long, Pair<String, String>>>()
    /** A turn/start without its turn/end yet. */
    private var turnOpen = false
    /** The oldest seq loaded (older turns exist when [hasOlder]). */
    var firstSeq = -1L
        private set
    var hasOlder = false
        private set

    // the model step being written right now (the bridge's live-only `antigem/stream` items); its finished
    // `assistant/message` replaces it
    private var liveStep = false
    private val liveText = StringBuilder()
    private val liveReasoning = StringBuilder()
    /** Tool calls being written: callId → (name, arguments so far). */
    private val liveTools = LinkedHashMap<String, Pair<String, String>>()
    private var liveStartedAt = 0L
    /** The provider failed and dsh retries (`llm/retry`): shown as a status line until the step goes on. */
    private var retryLine: String? = null
    /** The app asked dsh to compact the chat and waits for its answer (the "summarizing" card shows meanwhile). */
    var compactPending = false
    /** dsh itself is starting (the bridge starts it on first use): a status line under the prompt that waits for it. */
    var startLine: String? = null

    /** dsh says the session is working (`session.status`). */
    var running = false

    /** A turn runs, a prompt sent from the app waits for its turn, or a compaction asked from the app runs (Stop shows). */
    val isTurnActive: Boolean get() = localPrompts.isNotEmpty() || turnOpen || running || compactPending

    val isEmpty get() = events.isEmpty() && localPrompts.isEmpty()

    /** The newest seq held (-1: none). */
    val lastSeq: Long get() = events.descendingKeySet().firstOrNull { it % 4 == 0L }?.div(4) ?: -1L

    // ------------------------------------------------------------------ input

    /**
     * Puts a page of the saved log in ([page]'s events, header first when it has one). A page older than what is held
     * ([older]) extends it backwards; otherwise live events seen meanwhile stay (same seq: the stored copy wins).
     * [active]: dsh says the session is working.
     */
    fun loadHistory(page: DshTranscriptPage, active: Boolean, older: Boolean = false) {
        // a page can replace events or add older ones before what is held: the folded passes start over
        invalidateFolds()
        page.header?.let { header = it }
        if (!older) {
            hasOlder = page.has_more
            if (page.first_seq >= 0 && (firstSeq < 0 || page.first_seq < firstSeq || events.isEmpty())) firstSeq = page.first_seq
        } else {
            hasOlder = page.has_more
            if (page.first_seq >= 0) firstSeq = page.first_seq
        }
        for (ev in page.events) {
            val seq = ev.long("seq") ?: continue
            events[seq * 4] = ev
        }
        if (older) return
        turnOpen = false
        for (ev in events.descendingMap().values) {
            when (ev.str("type")) {
                "turn/end" -> break
                "turn/start" -> { turnOpen = true; break }
            }
        }
        running = active
        if (!active) turnOpen = false
        // prompts sent a moment ago stay until their user message shows up
        if (localPrompts.isNotEmpty()) for (ev in events.values) if (ev.str("type") == "user/message") confirm(ev.o("data"))
    }

    /** Applies one live session event (`{type, seq, time, data}`); true when something visible changed. */
    fun apply(ev: JsonObject): Boolean {
        val type = ev.str("type") ?: return false
        if (type == "session") { header = ev; return false }
        val seq = ev.long("seq")
        val key = if (seq != null) seq * 4 else (events.lastKeyOrNull() ?: 0L) + 1
        // a key already folded in (or replaced) changes what came before it: the folded passes start over
        if (key <= foldedThrough || events.containsKey(key)) invalidateFolds()
        events[key] = ev
        when (type) {
            "turn/start" -> { turnOpen = true; retryLine = null }
            "turn/end" -> { turnOpen = false; clearLive(); retryLine = null }
            "assistant/message" -> { clearLive(); retryLine = null }
            "step/start" -> retryLine = null
            "user/message" -> confirm(ev.o("data"))
            "llm/retry", "llm/retry-started" -> {
                val d = ev.o("data")
                val n = d.long("retry") ?: d.long("attempt")
                val max = d.long("maxRetries")
                val why = d.o("failure").str("message") ?: d.o("error").str("message")
                retryLine = buildString {
                    append(if (n != null && max != null) L.agent.dshTranscript.retryingNOfMax(n, max) else L.agent.dshTranscript.retrying)
                    why?.takeIf { it.isNotBlank() }?.let { append(" ").append(it.lineSequence().first().take(160)) }
                }
                return true
            }
        }
        return type in VISIBLE
    }

    private fun TreeMap<Long, JsonObject>.lastKeyOrNull(): Long? = if (isEmpty()) null else lastKey()

    /**
     * Applies one live item of the step being written (`{type: start | text | reasoning | block | tool | end, text?,
     * blockType?, callId?, name?, argsSoFar?}`); true when something visible changed.
     */
    fun applyLive(item: JsonObject): Boolean {
        when (item.str("type")) {
            "start" -> {
                clearLive()
                liveStep = true
                liveStartedAt = System.currentTimeMillis()
                return false
            }
            "text" -> {
                val delta = item.str("text") ?: return false
                if (liveText.isEmpty() && delta.isBlank()) return false
                liveStep = true
                retryLine = null
                liveText.append(delta)
            }
            "reasoning" -> {
                val delta = item.str("text") ?: return false
                liveStep = true
                retryLine = null
                liveReasoning.append(delta)
            }
            "block" -> when (item.str("blockType")) {
                // a new block of the same kind starts a new paragraph
                "text" -> if (liveText.isNotEmpty()) liveText.append("\n\n") else return false
                "reasoning" -> if (liveReasoning.isNotEmpty()) liveReasoning.append("\n\n") else return false
                else -> return false
            }
            "tool" -> {
                val id = item.str("callId") ?: return false
                liveStep = true
                liveTools[id] = (item.str("name") ?: liveTools[id]?.first.orEmpty()) to (item.str("argsSoFar") ?: liveTools[id]?.second.orEmpty())
            }
            // the finished step follows as its assistant/message: the partial stays on screen until then
            "end" -> return false
            else -> return false
        }
        if (liveStartedAt == 0L) liveStartedAt = System.currentTimeMillis()
        return true
    }

    /** Drops the partial step (its final message arrived, the turn ended, dsh exited, or the stream reconnected). */
    fun clearLive(): Boolean {
        val had = liveStep && (liveText.isNotEmpty() || liveReasoning.isNotEmpty() || liveTools.isNotEmpty())
        liveStep = false
        liveText.setLength(0)
        liveReasoning.setLength(0)
        liveTools.clear()
        liveStartedAt = 0L
        return had
    }

    /** A user message dsh logged: the app's own copy of it (matched by id, else by text) is no longer needed. */
    private fun confirm(d: JsonObject?) {
        if (d.o("source").str("kind") != "user" || localPrompts.isEmpty()) return
        val id = d.str("id")
        val text = textOf(d.a("content")).trim()
        val lp = localPrompts.values.firstOrNull { id != null && it.messageId == id }
            ?: localPrompts.values.firstOrNull { it.messageId == null && it.text.trim() == text }
            ?: return
        localPrompts.remove(lp.clientId)
        // (a picture kept as a file is shown from it: its data is not held in memory)
        if (id != null && lp.images.isNotEmpty()) sentImages[id] = lp.images.map { if (it.localUri != null) it.copy(base64 = null) else it }
    }

    /** The prompt was sent from the app: shown at once (its user message replaces it). */
    fun addLocalPrompt(clientId: String, text: String, attachmentNames: List<String>, images: List<ChatAttachment> = emptyList()) {
        localPrompts[clientId] = LocalPrompt(clientId, text, attachmentNames, System.currentTimeMillis(), images)
    }

    /** dsh took the prompt as message [messageId] (its user message may already be here). */
    fun bindLocalPrompt(clientId: String, messageId: String) {
        val lp = localPrompts[clientId] ?: return
        lp.messageId = messageId
        events.values.firstOrNull { it.str("type") == "user/message" && it.o("data").str("id") == messageId }?.let { confirm(it.o("data")) }
    }

    fun removeLocalPrompt(clientId: String) {
        localPrompts.remove(clientId)
    }

    /** A failure the app found itself (could not send…): an error card at the end. */
    fun addError(title: String, message: String) {
        errorCards.add(System.currentTimeMillis() to (title to message))
    }

    /** dsh says the session is idle, or it exited: nothing can still be running. */
    fun settleAll() {
        running = false
        turnOpen = false
        retryLine = null
        clearLive()
    }

    // ------------------------------------------------------------------ facts

    /** "provider/model" the chat last ran on (or was switched to), or null. */
    fun lastModel(): String? {
        for (ev in events.descendingMap().values) {
            val d = ev.o("data")
            when (ev.str("type")) {
                "model/selection" -> return DshPreferences.join(d.str("provider"), d.str("model")).ifBlank { null }
                "assistant/message" -> {
                    val src = d.o("message").o("source")
                    return DshPreferences.join(src.str("provider"), src.str("model")).ifBlank { null }
                }
            }
        }
        return null
    }

    /** Reasoning effort of the newest model switch, or null. */
    fun lastEffort(): String? =
        events.descendingMap().values.firstOrNull { it.str("type") == "model/selection" }?.o("data").str("reasoningEffort")

    /** Plan mode as the newest `plan/mode` event says, or null when the chat never switched it. */
    fun planMode(): Boolean? =
        events.descendingMap().values.firstOrNull { it.str("type") == "plan/mode" }?.o("data").bool("active")

    /** The newest title dsh gave the chat, or null. */
    fun title(): String? =
        events.descendingMap().values.firstOrNull { it.str("type") == "session/title" }?.o("data").str("title")?.takeIf { it.isNotBlank() }

    /** The newest todo list (`todo/write`): (text, status pending | in_progress | completed). */
    fun todos(): List<Pair<String, String>>? =
        events.descendingMap().values.firstOrNull { it.str("type") == "todo/write" }?.o("data").a("todos")
            ?.mapNotNull { it.obj()?.let { t -> t.str("content").orEmpty() to (t.str("status") ?: "pending") } }

    /**
     * What filled the context in the last model request (the context dialog): input not cached, read from and written
     * to the prompt cache, and the reply; [compacted]: the chat was compacted since (its size is known after the next
     * request).
     */
    data class ContextInfo(val tokens: Long = 0, val window: Long = 0, val input: Long = 0, val cacheRead: Long = 0,
                           val cacheWrite: Long = 0, val output: Long = 0, val compacted: Boolean = false)

    fun contextInfo(): ContextInfo {
        var window = 0L
        var usage: JsonObject? = null
        var compacted = false
        for (ev in events.descendingMap().values) {
            val d = ev.o("data")
            when (ev.str("type")) {
                // (the usage from before a compaction no longer says how full the context is)
                "assistant/message" -> if (usage == null && !compacted) d.o("usage")?.let { usage = it }
                "request/context" -> if (window == 0L) window = d.long("contextWindow") ?: 0L
                "compaction/end" -> if (usage == null && d.o("error") == null && d.str("error") == null) compacted = true
            }
            if ((usage != null || compacted) && window > 0) break
        }
        val u = usage ?: return ContextInfo(window = window, compacted = compacted)
        val input = u.long("inputTokens") ?: 0
        val read = u.long("cacheReadTokens") ?: 0
        val write = u.long("cacheWriteTokens") ?: 0
        val out = u.long("outputTokens") ?: 0
        val total = (u.long("totalTokens") ?: 0L).takeIf { it > 0 } ?: (input + read + write + out)
        return ContextInfo(total, window, input, read, write, out, compacted)
    }

    /** Context use of the last model request: (tokens, window); either may be 0 when unknown. */
    fun contextUse(): Pair<Long, Long> {
        var tokens = 0L
        var window = 0L
        for (ev in events.descendingMap().values) {
            val d = ev.o("data")
            when (ev.str("type")) {
                "assistant/message" -> if (tokens == 0L) d.o("usage")?.let { u ->
                    tokens = (u.long("totalTokens") ?: 0L).takeIf { it > 0 }
                        ?: ((u.long("inputTokens") ?: 0) + (u.long("cacheReadTokens") ?: 0) + (u.long("cacheWriteTokens") ?: 0) + (u.long("outputTokens") ?: 0))
                }
                "request/context" -> if (window == 0L) window = d.long("contextWindow") ?: 0L
                "compaction/end" -> if (tokens == 0L) return 0L to window
            }
            if (tokens > 0 && window > 0) break
        }
        return tokens to window
    }

    /** What was asked in each turn, oldest first (as sent: hidden blocks included). */
    fun prompts(): List<String> = events.values.filter { it.str("type") == "user/message" && it.o("data").o("source").str("kind") == "user" }
        .map { textOf(it.o("data").a("content")) }

    /** The text of the user message [messageId] (as sent), or null. */
    fun promptText(messageId: String): String? = events.values.firstOrNull {
        it.str("type") == "user/message" && it.o("data").str("id") == messageId
    }?.let { textOf(it.o("data").a("content")) }

    /** The log seq of the result of the tool shown as card [toolId] (null: none). */
    fun resultSeqOf(toolId: String): Long? = events.values.firstOrNull { ev ->
        ev.str("type") == "tool/result" && (ev.o("data").o("message").str("toolCallId") ?: ev.o("data").str("callId"))?.let { safeId(it) } == toolId
    }?.long("seq")

    /** [ev] is a logged event in full (a card whose result came as a preview was opened): it replaces the preview. */
    fun replaceEvent(ev: JsonObject): Boolean {
        val seq = ev.long("seq") ?: return false
        if (!events.containsKey(seq * 4)) return false
        events[seq * 4] = ev
        invalidateFolds()
        return true
    }

    /** The child chat a subagent call ran in, by the call's [name] (`subagent/catalog`). */
    fun childIds(): Set<String> = events.values.filter { it.str("type") == "subagent/catalog" }.mapNotNull { it.o("data").str("childId") }.toSet()

    // ------------------------------------------------------------------ output

    private class ToolResult(
        val text: String, val isError: Boolean, val errorReason: String?, val meta: JsonObject?, val content: JsonArray?, val time: Long?, val ref: Any,
        /** dsh's error class ("AbortError" when the turn was stopped). */
        val errorName: String? = null,
        /** The event came cut (a page's preview): opening the card reads it whole ([replaceEvent]). */
        val preview: Boolean = false
    )

    /** One reply in the making: the events between two user messages (or a turn's end). */
    private class Group(val id: String, val startedAt: Long) {
        val events = mutableListOf<JsonObject>()
        var ended = false
        var aborted = false
    }

    private sealed class Seg {
        class User(val key: Long, val ev: JsonObject) : Seg()
        /** [live]: the compaction is still running (the "summarizing" card). */
        class Summary(val key: Long, val ev: JsonObject, val text: String?, val live: Boolean = false) : Seg()
        class Reply(val g: Group) : Seg()
    }

    /** A `job/settled` event's exit code (null: it has none), cached with the results. */
    private class ExitCode(val value: Int?)
    /** Pass 1 of [toChatMessages] per event object: its [ToolResult] or [ExitCode]. */
    private var resultCache = java.util.IdentityHashMap<JsonObject, Any>()

    /** A message made last time and what it was made from ([fingerprint]), by message id. */
    private class Made(val fingerprint: Long, val message: ChatMessage)
    private var made = HashMap<String, Made>()
    /** Each tool call's arguments, parsed once. */
    private val argsCache = HashMap<String, JsonObject?>()

    /** The last event key folded into the passes below, Long.MIN_VALUE when nothing is. */
    private var foldedThrough = Long.MIN_VALUE
    // pass 1's output, carried from one call to the next (only new events are folded in)
    private val toolResults = HashMap<String, ToolResult>()
    private val toolExitCodes = HashMap<String, Int>()
    private val toolJobTimes = HashMap<String, Pair<Long, Long>>()
    private val toolChildren = HashMap<String, ArrayDeque<String>>()
    private val toolPresented = HashMap<String, List<JsonObject>>()
    /** Pass 2's segments; [segBaseSize] is where the live tail added at the end of a call starts. */
    private val segs = mutableListOf<Seg>()
    private var segBaseSize = 0
    private var segG: Group? = null
    private var segBoundary = "start"
    private var segStepStartAt = 0L
    private var segSummarySinceStart = false
    private var segCompacting: Pair<Long, JsonObject>? = null

    /** Throws away what the passes made from the events: an event was replaced or a page was loaded. */
    private fun invalidateFolds() {
        foldedThrough = Long.MIN_VALUE
        toolResults.clear()
        toolExitCodes.clear()
        toolJobTimes.clear()
        toolChildren.clear()
        toolPresented.clear()
        resultCache = java.util.IdentityHashMap()
        segs.clear()
        segBaseSize = 0
        segG = null
        segBoundary = "start"
        segStepStartAt = 0L
        segSummarySinceStart = false
        segCompacting = null
    }

    /**
     * Passes 1 and 2 over the events added since the last call only: a reply streaming gets one event per update,
     * and folding it in is O(1) instead of walking the whole log again (it also allocated six maps and an identity
     * map per update). Results are still made once per event object ([resultCache]).
     */
    private fun foldNewEvents() {
        if (events.isEmpty()) return
        for ((key, ev) in events.tailMap(foldedThrough, false)) {
            foldResult(ev)
            foldSegment(key, ev)
            foldedThrough = key
        }
        segBaseSize = segs.size
    }

    /** Pass 1 for one event: what its tool call returned, its exit code, job time, child chats, files presented. */
    private fun foldResult(ev: JsonObject) {
        val d = ev.o("data")
        when (ev.str("type")) {
            "tool/result" -> {
                val m = d.o("message")
                val id = m.str("toolCallId") ?: d.str("callId") ?: return
                val r = (resultCache[ev] as? ToolResult) ?: ToolResult(textOf(m.a("content")), m.bool("isError") == true,
                    d.o("error")?.let { it.str("message") ?: it.str("reason") ?: it.str("name") }, d.o("meta"), m.a("content"), ev.long("time"), ev,
                    d.o("error").str("name") ?: d.o("error").str("code"), ev.containsKey("antigem_full_size"))
                resultCache[ev] = r
                toolResults[id] = r
            }
            "job/settled" -> {
                val id = d.o("toolCall").str("callId") ?: return
                val code = (resultCache[ev] as? ExitCode)
                    ?: ExitCode(EXIT_CODE.find(d.str("detail").orEmpty())?.groupValues?.get(1)?.toIntOrNull())
                resultCache[ev] = code
                code.value?.let { toolExitCodes[id] = it }
                val s = d.long("startedAt")
                val e = d.long("finishedAt")
                if (s != null && e != null) toolJobTimes[id] = s to e
            }
            "subagent/catalog" -> {
                val name = d.str("name") ?: return
                val child = d.str("childId") ?: return
                toolChildren.getOrPut(name) { ArrayDeque() }.addLast(child)
            }
            "deliverables/presented" -> {
                val id = d.str("callId") ?: return
                toolPresented[id] = d.a("files").orEmpty().mapNotNull { it.obj() }
            }
        }
    }

    /** Pass 2 for one event: the ordered segments (a prompt, a summary, or a reply in the making). */
    private fun foldSegment(key: Long, ev: JsonObject) {
        val d = ev.o("data")
        val t = ev.long("time") ?: 0L
        fun group(): Group = segG ?: Group("a_$segBoundary", segStepStartAt.takeIf { it in 1..t } ?: t).also {
            segG = it
            segs.add(Seg.Reply(it))
            segStepStartAt = 0L
        }
        when (ev.str("type")) {
            "user/message" -> when (d.o("source").str("kind").orEmpty()) {
                "user" -> {
                    segG = null
                    segs.add(Seg.User(key, ev))
                    segBoundary = key.toString()
                }
                in NOTICE_KINDS -> group().events.add(ev)
            }
            "assistant/message", "tool/call", "goal/change", "command/done" -> group().events.add(ev)
            "turn/start" -> segStepStartAt = t
            "step/start" -> if (segG == null && segStepStartAt == 0L) segStepStartAt = t
            "compaction/start" -> { segSummarySinceStart = false; segCompacting = key to ev }
            "compaction/summary" -> {
                segG = null
                segSummarySinceStart = true
                segCompacting = null
                segs.add(Seg.Summary(key, ev, textOf(d.a("summary")).trim().ifBlank { null }))
                segBoundary = key.toString()
            }
            "compaction/end" -> {
                segCompacting = null
                if (d.str("error") != null || d.o("error") != null) group().events.add(ev)
                else if (!segSummarySinceStart) {
                    segG = null
                    segs.add(Seg.Summary(key, ev, null))
                    segBoundary = key.toString()
                }
                segSummarySinceStart = true
            }
            "turn/end" -> {
                val kind = d.o("reason").str("kind")
                if (kind == "error" || kind == "max-tokens") group().events.add(ev)
                segG?.let {
                    it.ended = true
                    if (kind == "aborted" || kind == "interrupted") it.aborted = true
                }
                segG = null
                segStepStartAt = 0L
                segBoundary = key.toString()
            }
        }
    }

    /**
     * The chat as messages. [awaiting]: tool call ids waiting for an approval; [question]: a question dsh is waiting
     * on (shown as a choice card at the end of the running reply).
     */
    fun toChatMessages(conversationId: String, awaiting: Set<String>, question: Question?): List<ChatMessage> {
        // the live tail added at the end of the last call is made again; the folded part stays
        while (segs.size > segBaseSize) segs.removeAt(segs.lastIndex)
        // passes 1 and 2: only the events added since the last call are folded in (see foldNewEvents)
        foldNewEvents()

        // pass 2 continues. A reply is named after the event it follows (a user message, a turn's end…): the same id
        // while it is being written live and once its saved events arrive
        var g: Group? = segG
        // a reply starts when the model began its first step: dsh logs a step's message only once it is written, so
        // the turn's / step's start time is used (the reply's duration counts the first step's thinking too)
        var stepStartAt = segStepStartAt
        fun group(t: Long): Group = g ?: Group("a_$segBoundary", stepStartAt.takeIf { it in 1..t } ?: t).also {
            g = it
            segs.add(Seg.Reply(it))
            stepStartAt = 0L
        }
        // a compaction that is still running: the "summarizing" card at the end
        val runningCompaction = segCompacting?.takeIf { isTurnActive || compactPending }
            ?: if (compactPending) (Long.MAX_VALUE / 2) to buildJsonObject { put("type", "compaction/start") } else null
        runningCompaction?.let { (key, ev) -> segs.add(Seg.Summary(key, ev, null, live = true)) }
        // the step the model is writing right now, a retry, or a question: at the end of the running reply
        val hasLive = liveStep && (liveText.isNotEmpty() || liveReasoning.isNotEmpty() || liveTools.isNotEmpty())
        if ((hasLive || retryLine != null || question != null) && g == null) {
            group(liveStartedAt.takeIf { it > 0 } ?: System.currentTimeMillis())
        }
        val liveGroup = g
        val active = isTurnActive

        // pass 3: messages, the unchanged ones reused
        val lastMade = made
        val nextMade = HashMap<String, Made>(lastMade.size + 8)
        val out = ArrayList<ChatMessage>(segs.size + localPrompts.size + errorCards.size)
        for (seg in segs) {
            when (seg) {
                is Seg.User -> {
                    val id = seg.ev.o("data").str("id") ?: "u_${seg.key}"
                    val fp = mix(mix(0x2545F4914F6CDD1DL, ref(seg.ev)), seg.key)
                    out.add(reuse(lastMade, nextMade, id, fp, conversationId) { userMessage(conversationId, seg.ev, seg.key) })
                }
                is Seg.Summary -> {
                    val id = if (seg.live) "s_live_${seg.key}" else "s_${seg.key}"
                    val fp = mix(ref(seg.ev), seg.key)
                    out.add(reuse(lastMade, nextMade, id, fp, conversationId) {
                        ChatMessage(id = id, conversationId = conversationId, role = MessageRole.SUMMARY, content = seg.text ?: COMPACTED,
                            contextSummary = seg.text ?: COMPACTED, createdAt = seg.ev.long("time") ?: 0L, isStreaming = seg.live)
                    })
                }
                is Seg.Reply -> {
                    val grp = seg.g
                    val live = grp === liveGroup && active && !grp.ended
                    val calls = callIdsOf(grp)
                    val waits = calls.any { it in awaiting } || (question != null && grp === liveGroup)
                    if (live || waits) {
                        out.add(replyMessage(conversationId, grp, live, awaiting, toolResults, toolExitCodes, toolJobTimes, toolChildren, toolPresented,
                            if (grp === liveGroup) question else null, if (grp === liveGroup) hasLive else false))
                        continue
                    }
                    var fp = mix(0x51A7E2B4C3D5F607L, grp.events.size.toLong())
                    for (ev in grp.events) fp = mix(fp, ref(ev))
                    for (c in calls) {
                        fp = mix(fp, ref(toolResults[c]?.ref))
                        fp = mix(fp, (toolExitCodes[c] ?: -999).toLong())
                        fp = mix(fp, (toolPresented[c]?.size ?: -1).toLong())
                    }
                    fp = mix(fp, if (grp.ended) 1 else 0)
                    fp = mix(fp, if (grp.aborted) 1 else 0)
                    fp = mix(fp, toolChildren.values.sumOf { it.size }.toLong())
                    out.add(reuse(lastMade, nextMade, grp.id, fp, conversationId) {
                        replyMessage(conversationId, grp, false, awaiting, toolResults, toolExitCodes, toolJobTimes, toolChildren, toolPresented, null, false)
                    })
                }
            }
        }
        made = nextMade
        for (lp in localPrompts.values) {
            val (text, files) = ai.antigem.data.files.AttachedFiles.extract(lp.text, "local_" + lp.clientId)
            out.add(ChatMessage(id = "local_" + lp.clientId, conversationId = conversationId, role = MessageRole.USER,
                content = text + attachmentsSuffix(lp.attachmentNames), attachments = lp.images + files, createdAt = lp.created,
                checkpointKey = lp.clientId))
        }
        // dsh is starting for the prompt that waits (or just started and the model has not answered yet): say so under
        // it, the first message after a start is slow
        if (startLine != null && isTurnActive && (localPrompts.isNotEmpty() || segs.lastOrNull() is Seg.User)) {
            out.add(ChatMessage(id = "dsh_starting", conversationId = conversationId, role = MessageRole.ASSISTANT,
                content = "*$startLine*", createdAt = System.currentTimeMillis(), isStreaming = true))
        }
        for ((at, e) in errorCards) {
            out.add(ChatMessage(id = "err_$at", conversationId = conversationId, role = MessageRole.ASSISTANT,
                content = errorMarker(e.first, e.second), createdAt = at))
        }
        return out
    }

    private inline fun reuse(
        lastMade: Map<String, Made>, nextMade: HashMap<String, Made>, id: String, fingerprint: Long, conversationId: String,
        make: () -> ChatMessage
    ): ChatMessage {
        val known = lastMade[id]
        val msg = if (known != null && known.fingerprint == fingerprint && known.message.conversationId == conversationId) known.message else make()
        nextMade[id] = Made(fingerprint, msg)
        return msg
    }

    private fun ref(o: Any?): Long = if (o == null) 0L else System.identityHashCode(o).toLong()

    private fun mix(h0: Long, v: Long): Long {
        var h = (h0 xor v) * -0x61c8864680b583ebL
        h = h xor (h ushr 31)
        return h
    }

    private fun callIdsOf(grp: Group): List<String> {
        val out = ArrayList<String>()
        for (ev in grp.events) {
            val d = ev.o("data")
            when (ev.str("type")) {
                "assistant/message" -> for (b in d.o("message").a("content").orEmpty()) {
                    val block = b.obj() ?: continue
                    if (block.str("type") == "tool-call") block.str("id")?.let { out.add(it) }
                }
                "tool/call" -> d.str("callId")?.let { out.add(it) }
            }
        }
        return out
    }

    private fun attachmentsSuffix(names: List<String>) = names.takeIf { it.isNotEmpty() }?.let { "\n\n📎 " + it.joinToString(", ") }.orEmpty()

    private fun userMessage(conversationId: String, ev: JsonObject, key: Long): ChatMessage {
        val d = ev.o("data")
        val id = d.str("id") ?: "u_$key"
        val parts = d.a("content").orEmpty().mapNotNull { it.obj() }
        // files sent by path are listed in the message's hidden text: shown as cards
        val (text, files) = ai.antigem.data.files.AttachedFiles.extract(
            parts.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text").orEmpty() }, id
        )
        // pictures sent: dsh keeps them by their sha256 (the bridge serves them back); just sent from here: the app's copy
        val images = sentImages[id]?.takeIf { sent -> sent.size == parts.count { it.str("type") == "image" } } ?: parts.mapIndexedNotNull { i, p ->
            if (p.str("type") != "image") return@mapIndexedNotNull null
            val att = p.o("attachment")
            val sha = att.str("attachmentId") ?: return@mapIndexedNotNull null
            ChatAttachment(
                id = "${id}_img_$i", name = att.str("name") ?: "image", path = "", isImage = true,
                url = attachmentUrl(sha), mimeType = att.str("mediaType") ?: "image/webp", size = att.long("bytes") ?: 0L
            )
        }
        val names = parts.mapNotNull { p ->
            when (p.str("type")) {
                "image" -> if (p.o("attachment").str("attachmentId") != null) null else "image"
                "file" -> p.o("attachment").str("name") ?: "file"
                else -> null
            }
        }
        return ChatMessage(id = id, conversationId = conversationId, role = MessageRole.USER,
            content = text + attachmentsSuffix(names), attachments = images + files, createdAt = ev.long("time") ?: 0L, checkpointKey = id)
    }

    private fun replyMessage(
        conversationId: String, grp: Group, live: Boolean, awaiting: Set<String>,
        results: Map<String, ToolResult>, exitCodes: Map<String, Int>, jobTimes: Map<String, Pair<Long, Long>>,
        children: Map<String, ArrayDeque<String>>, presented: Map<String, List<JsonObject>>,
        question: Question?, withLive: Boolean
    ): ChatMessage {
        val content = mutableListOf<String>()
        val thoughts = mutableListOf<String>()
        val tools = mutableListOf<ToolCall>()
        val seen = HashSet<String>()
        var usage: TokenUsage? = null
        val calls = mutableListOf<ai.antigem.domain.model.ApiCallUsage>()
        var model: String? = null
        var bareModel: String? = null
        var lastAt = grp.startedAt
        var stopReason: String? = null
        var steps = 0
        // the subagent calls of this reply take their child chats in order of the catalog
        val childTaken = HashMap<String, Int>()
        fun addTool(callId: String, name: String, rawArgs: String, at: Long?) {
            if (!seen.add(callId)) return
            if (name == "ask_user_question") {
                // asked: the docked question card; answered: the questions and the answers stay in the reply, as with
                // the other agents
                val res = results[callId] ?: return
                answeredQuestion(callId, rawArgs, res)?.let { call ->
                    tools.add(call)
                    content.add("<!-- tool_call:${call.id} -->")
                }
                return
            }
            val child = if (name == "subagent") {
                val argName = args(callId, rawArgs).str("name")
                argName?.let { n ->
                    val q = children[n]
                    val i = childTaken.getOrDefault(n, 0)
                    childTaken[n] = i + 1
                    q?.getOrNull(i)
                }
            } else null
            val call = toolCall(callId, name, rawArgs, at, live && !grp.aborted, awaiting, results[callId], exitCodes[callId],
                jobTimes[callId], child, presented[callId])
            tools.add(call)
            content.add("<!-- tool_call:${call.id} -->")
        }
        for (ev in grp.events) {
            val d = ev.o("data")
            val t = ev.long("time") ?: 0L
            when (ev.str("type")) {
                "assistant/message" -> {
                    steps++
                    val msg = d.o("message")
                    for (b in msg.a("content").orEmpty()) {
                        val block = b.obj() ?: continue
                        when (block.str("type")) {
                            "reasoning" -> block.str("text")?.trim()?.let { ChatMarkup.visibleReasoning(it) }?.takeIf { it.isNotBlank() }?.let {
                                content.add(ChatMarkup.thought(it))
                                thoughts.add(it)
                            }
                            "text" -> block.str("text")?.trim()?.takeIf { it.isNotBlank() }?.let { content.add(ChatMarkup.text(it)) }
                            "tool-call" -> block.str("id")?.let { addTool(it, block.str("name").orEmpty(), argText(block), t) }
                        }
                    }
                    val src = msg.o("source")
                    DshPreferences.join(src.str("provider"), src.str("model")).ifBlank { null }?.let { model = it }
                    src.str("model")?.let { bareModel = it }
                    d.o("usage")?.let { u ->
                        calls.add(ai.antigem.domain.model.ApiCallUsage(
                            input = (u.long("inputTokens") ?: 0).toInt(), output = (u.long("outputTokens") ?: 0).toInt(),
                            cacheRead = (u.long("cacheReadTokens") ?: 0).toInt(), cacheWrite = (u.long("cacheWriteTokens") ?: 0).toInt()
                        ))
                        val prev = usage ?: TokenUsage()
                        usage = prev.copy(
                            promptTokens = prev.promptTokens + (u.long("inputTokens") ?: 0).toInt(),
                            outputTokens = prev.outputTokens + (u.long("outputTokens") ?: 0).toInt(),
                            cachedTokens = prev.cachedTokens + (u.long("cacheReadTokens") ?: 0).toInt(),
                            cacheCreationTokens = prev.cacheCreationTokens + (u.long("cacheWriteTokens") ?: 0).toInt(),
                            totalTokens = prev.totalTokens + (u.long("totalTokens") ?: 0).toInt()
                        )
                    }
                    if (t > 0) lastAt = t
                }
                // normally announced by its assistant message already
                "tool/call" -> d.str("callId")?.let { addTool(it, d.str("name").orEmpty(), argText(d), t) }
                "user/message" -> {
                    val kind = d.o("source").str("kind").orEmpty()
                    val text = textOf(d.a("content")).trim()
                    val id = safeId("n_" + (d.str("id") ?: ev.long("seq")?.toString() ?: kind + t))
                    val title = when (kind) {
                        "subagent-settled" -> text.lineSequence().firstOrNull { it.isNotBlank() }?.take(120) ?: L.agent.dshTranscript.subagentFinished
                        "tool-jobs" -> text.lineSequence().firstOrNull { it.isNotBlank() }?.take(120) ?: L.agent.dshTranscript.backgroundCommandFinished
                        else -> text.lineSequence().firstOrNull { it.isNotBlank() }?.take(120) ?: L.agent.dshTranscript.planMode
                    }
                    tools.add(ToolCall(id = id, name = "system_notice", toolType = ToolType.SYSTEM_NOTIFICATION, command = title,
                        status = "SUCCESS", output = text, interactionType = "dsh"))
                    content.add("<!-- tool_call:$id -->")
                }
                "goal/change" -> {
                    val goal = d.o("goal")
                    val objective = goal.str("objective").orEmpty()
                    content.add(when (d.str("operation")) {
                        null -> "*" + L.agent.dshTranscript.goalCleared + "*"
                        "complete" -> "*" + L.agent.dshTranscript.goalComplete(objective) + "*"
                        "pause" -> "*" + L.agent.dshTranscript.goalPaused + "*"
                        "resume" -> "*" + L.agent.dshTranscript.goalResumed(objective) + "*"
                        "block" -> "*" + L.agent.dshTranscript.goalBlocked(objective) + "*"
                        else -> "*" + L.agent.dshTranscript.goalObjective(objective) + "*"
                    })
                }
                // (a compaction the user stopped: its end says so once, quietly)
                "command/done" -> if (d.str("kind") == "error" && !isStopNotice(d.str("text"))) {
                    content.add(errorMarker(L.agent.dshTranscript.commandFailed, d.str("text").orEmpty().ifBlank { L.agent.dshTranscript.deepseekHarnessCouldNotRunThe }))
                }
                "compaction/end" -> {
                    val err = d.str("error") ?: d.o("error").str("message")
                    if (err != null) {
                        if (isStopNotice(err)) content.add("*${L.agent.dshTranscript.compactionStopped}*")
                        else content.add(errorMarker(L.agent.dshTranscript.couldNotCompactTheChat, err))
                    }
                }
                "turn/end" -> {
                    val reason = d.o("reason")
                    stopReason = reason.str("kind")
                    when (reason.str("kind")) {
                        "error" -> {
                            val e = reason.o("error")
                            content.add(errorMarker(errorTitle(e), e.str("message") ?: L.agent.dshTranscript.theModelRequestFailed))
                        }
                        "max-tokens" -> content.add(errorMarker(L.agent.dshTranscript.replyCutOff,
                            L.agent.dshTranscript.theReplyReachedItsOutputToken))
                    }
                    if (t > 0) lastAt = t
                }
            }
        }
        if (withLive) {
            val reasoning = ChatMarkup.visibleReasoning(liveReasoning.toString().trim())
            val text = liveText.toString().trim()
            if (reasoning.isNotBlank()) {
                // still thinking until the text starts
                val tag = if (text.isEmpty() && liveTools.isEmpty()) ":streaming" else ""
                content.add(ChatMarkup.thought(reasoning, tag))
                thoughts.add(reasoning)
            }
            if (text.isNotBlank()) content.add(ChatMarkup.text(text))
            for ((callId, call) in liveTools) {
                if (callId in seen) continue
                val c = liveToolCall(callId, call.first, call.second)
                tools.add(c)
                content.add("<!-- tool_call:${c.id} -->")
            }
        }
        if (live) retryLine?.let { content.add("*$it*") }
        if (question != null) questionnaireOf(question)?.let { q ->
            val id = questionToolId(question.key)
            tools.add(ToolCall(id = id, name = "question", toolType = ToolType.ASK_CHOICE, command = q.title,
                status = "AWAITING_CHOICE", interactionType = "dsh", questionnaire = q))
            content.add("<!-- tool_call:$id -->")
        }
        val u = usage
        val tokenUsage = if (live || u == null || u.totalTokens <= 0 || steps == 0) null else u.copy(
            durationMs = (lastAt - grp.startedAt).coerceAtLeast(0), model = bareModel, stopReason = stopReason,
            apiCalls = if (calls.size > 1) calls.toList() else emptyList()
        )
        return ChatMessage(
            id = grp.id,
            conversationId = conversationId,
            role = MessageRole.ASSISTANT,
            content = content.joinToString("\n\n").trim(),
            thoughtText = thoughts.joinToString("\n\n").trim().takeIf { it.isNotBlank() },
            toolCalls = tools,
            isStreaming = live,
            tokenUsage = tokenUsage,
            createdAt = grp.startedAt,
            modelId = model
        )
    }

    /** A tool-call block's or tool/call event's arguments as text (dsh sends a JSON string; an object is accepted too). */
    private fun argText(o: JsonObject?): String {
        val a = o?.get("arguments") ?: return ""
        return (a as? JsonPrimitive)?.contentOrNull ?: a.toString()
    }

    private fun args(callId: String, raw: String): JsonObject? =
        argsCache.getOrPut(callId) { runCatching { DshJson.parseToJsonElement(raw).obj() }.getOrNull() }

    /** A tool call while the model writes it: "Editing calc.py…" once the file is in its arguments. */
    private fun liveToolCall(callId: String, name: String, argsSoFar: String): ToolCall {
        fun field(key: String): String? = Regex("\"$key\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)").find(argsSoFar)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\\\", "\\")
        val n = name.lowercase()
        val path = field("file_path") ?: field("path")
        val (type, command) = when {
            n == "bash" -> ToolType.BASH to (field("command") ?: "")
            n == "read" || n == "read_image" -> ToolType.VIEW_FILE to (path ?: "")
            n == "write" || n == "edit" || n == "apply_patch" -> ToolType.EDIT_FILE to (path?.substringAfterLast('/') ?: "")
            n == "grep" -> ToolType.GREP_SEARCH to (field("pattern") ?: "")
            n == "glob" -> ToolType.FIND to (field("pattern") ?: "")
            n == "web_fetch" -> ToolType.READ_URL to (field("url") ?: "")
            n == "web_search" -> ToolType.SEARCH_WEB to (field("query") ?: "")
            n.startsWith("mcp__") -> ToolType.MCP to name.removePrefix("mcp__").let { r -> r.substringBefore("__") + " · " + r.substringAfter("__", r) }
            else -> ToolType.UNKNOWN to name
        }
        return ToolCall(id = safeId(callId), name = name.ifBlank { "tool" }, toolType = type, command = command.ifBlank { name }, status = "RUNNING",
            filePath = path, interactionType = "dsh")
    }

    private fun toolCall(
        callId: String, name: String, rawArgs: String, calledAt: Long?, turnRunning: Boolean,
        awaiting: Set<String>, res: ToolResult?, exit: Int?, jobTime: Pair<Long, Long>?, childId: String?, files: List<JsonObject>?
    ): ToolCall {
        val args = args(callId, rawArgs)
        fun arg(vararg keys: String): String? = keys.firstNotNullOfOrNull { k -> args.str(k)?.takeIf { it.isNotBlank() } }
        val id = safeId(callId)
        val failed = res?.isError == true || (exit != null && exit != 0)
        // stopped by the user (Stop): the call ends with an abort error, it did not fail
        val aborted = res?.isError == true && res.errorName?.contains("Abort", ignoreCase = true) == true
        val status = when {
            callId in awaiting -> "PENDING_APPROVAL"
            aborted -> "TERMINATED"
            res != null -> if (failed) "FAILED" else "SUCCESS"
            turnRunning -> "RUNNING"
            else -> "TERMINATED"
        }
        val output = listOfNotNull(res?.text?.takeIf { it.isNotBlank() }, res?.errorReason?.takeIf { it.isNotBlank() && res.text.isBlank() })
            .joinToString("\n").let { if (it.length > MAX_OUTPUT) it.take(MAX_OUTPUT) + "\n…" else it }
        val duration = jobTime?.let { (s, e) -> (e - s).coerceAtLeast(0) } ?: res?.time?.let { e -> calledAt?.let { s -> (e - s).coerceAtLeast(0) } }
        val meta = res?.meta
        fun card(type: ToolType, command: String, shownName: String = name, out: String = output, filePath: String? = null,
                 firstLine: Int? = null, created: Boolean = false, images: List<ChatAttachment> = emptyList(), linked: String? = null,
                 st: String = status) =
            ToolCall(id = id, name = shownName, toolType = type, command = command, status = st, output = out,
                exitCode = exit, durationMs = duration, interactionType = "dsh", filePath = filePath, firstLine = firstLine,
                createdFile = created, images = images, linkedConversationId = linked, detailPending = res?.preview == true)
        val n = name.lowercase()
        return when {
            n == "bash" -> card(ToolType.BASH, arg("command") ?: rawArgs)
            n == "read" -> {
                val path = meta.str("path") ?: arg("file_path", "path")
                val lines = meta.a("lines").orEmpty().mapNotNull { it.obj() }
                val first = lines.firstOrNull()?.long("number")?.toInt() ?: meta.long("offset")?.toInt()
                val text = if (lines.isNotEmpty()) lines.joinToString("\n") { it.str("text").orEmpty() } else output
                card(ToolType.VIEW_FILE, path ?: rawArgs, out = if (text.length > MAX_OUTPUT) text.take(MAX_OUTPUT) else text, filePath = path, firstLine = first)
            }
            n == "read_image" -> {
                val path = meta.str("path") ?: arg("file_path", "path")
                val pics = res?.content.orEmpty().mapIndexedNotNull { i, b ->
                    val o = b.obj()?.takeIf { it.str("type") == "image" } ?: return@mapIndexedNotNull null
                    val sha = o.o("attachment").str("attachmentId")
                    val data = o.str("data")
                    when {
                        sha != null -> ChatAttachment(id = "${id}_img_$i", name = path?.substringAfterLast('/') ?: "image", path = path.orEmpty(),
                            isImage = true, url = attachmentUrl(sha), mimeType = o.o("attachment").str("mediaType") ?: "image/webp")
                        data != null -> ChatAttachment(id = "${id}_img_$i", name = path?.substringAfterLast('/') ?: "image", path = path.orEmpty(),
                            isImage = true, base64 = data, mimeType = o.str("mimeType") ?: "image/png")
                        else -> null
                    }
                }
                card(ToolType.VIEW_FILE, path ?: rawArgs, filePath = path, images = pics, out = if (pics.isNotEmpty()) "" else output)
            }
            n == "write" -> {
                val path = meta.str("path") ?: arg("file_path", "path")
                val diff = args.str("content")?.trimEnd('\n')?.lines()?.take(MAX_DIFF_LINES)?.joinToString("\n") { "+$it" }.orEmpty()
                card(ToolType.EDIT_FILE, path?.substringAfterLast('/') ?: L.agent.dshTranscript.writeFile, out = diff.ifBlank { output }, filePath = path,
                    created = meta.str("operation") == "create")
            }
            n == "edit" || n == "multi_edit" -> {
                val path = meta.str("path") ?: arg("file_path", "path")
                card(ToolType.EDIT_FILE, path?.substringAfterLast('/') ?: L.agent.dshTranscript.editFile, out = editDiff(args, meta).ifBlank { output }, filePath = path)
            }
            n == "apply_patch" -> {
                val patch = arg("patch", "input") ?: rawArgs
                val paths = PATCH_FILE.findAll(patch).map { it.groupValues[2].trim() }.distinct().toList()
                card(ToolType.EDIT_FILE, paths.joinToString(", ") { it.substringAfterLast('/') }.ifBlank { L.agent.dshTranscript.editFiles },
                    out = cleanDiff(patch).ifBlank { output }, filePath = paths.singleOrNull())
            }
            n == "grep" -> {
                val fileList = meta.a("files").orEmpty().mapNotNull { it.obj() }
                val text = if (fileList.isNotEmpty()) fileList.flatMap { f ->
                    val p = f.str("path").orEmpty()
                    f.a("matches").orEmpty().mapNotNull { it.obj() }.map { m -> "$p:${m.long("lineNumber") ?: ""}: ${m.str("line").orEmpty().trimEnd()}" }
                }.joinToString("\n") else output
                card(ToolType.GREP_SEARCH, (arg("pattern") ?: rawArgs) + (arg("path")?.let { " · $it" } ?: ""), out = text, filePath = arg("path"))
            }
            n == "glob" -> {
                val paths = meta.a("paths").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                card(ToolType.FIND, arg("pattern") ?: rawArgs, out = if (paths.isNotEmpty()) paths.joinToString("\n") else output)
            }
            n == "web_fetch" -> {
                val url = meta.str("url") ?: arg("url") ?: rawArgs
                val code = meta.long("statusCode")
                card(ToolType.READ_URL, if (code != null && code != 200L) "$url ($code)" else url, out = stripWebHeader(output))
            }
            n == "web_search" -> card(ToolType.SEARCH_WEB, arg("query", "q") ?: L.agent.dshTranscript.webSearch)
            n == "todo_write" -> {
                val todos = args.a("todos").orEmpty().mapNotNull { it.obj() }
                val done = todos.count { it.str("status") == "completed" }
                ToolCall(id = id, name = "update_plan", toolType = ToolType.UNKNOWN, command = L.agent.dshTranscript.planDoneOfTotal(done, todos.size),
                    status = if (status == "RUNNING" && done < todos.size) "RUNNING" else if (status == "PENDING_APPROVAL") status else "SUCCESS",
                    output = todos.joinToString("\n") { t ->
                        "${when (t.str("status")) { "completed" -> "☑"; "in_progress" -> "◐"; else -> "☐" }} ${t.str("content").orEmpty()}"
                    },
                    interactionType = "dsh")
            }
            n == "exit_plan_mode" -> {
                // "Keep planning" comes back as an error result ("The user chose to keep planning; their feedback: …"):
                // the user's answer, not a failure
                val kept = res?.isError == true && res.text.contains("keep planning", ignoreCase = true)
                if (!kept) card(ToolType.UNKNOWN, L.agent.dshTranscript.plan, "plan", out = arg("plan") ?: output)
                else {
                    val note = res!!.text.substringAfter("feedback:", "").trim()
                    val plan = arg("plan").orEmpty()
                    card(ToolType.UNKNOWN, L.agent.dshTranscript.planKeptPlanning, "plan", st = "SUCCESS",
                        out = listOf(note.takeIf { it.isNotBlank() }?.let { L.agent.dshTranscript.yourNote(it) }, plan.ifBlank { null })
                            .filterNotNull().joinToString("\n\n"))
                }
            }
            n == "present" -> {
                val list = files ?: args.a("files").orEmpty().mapNotNull { it.obj() }
                val single = list.singleOrNull()?.str("path")
                card(ToolType.UNKNOWN, list.joinToString(", ") { it.str("path").orEmpty().substringAfterLast('/') }.ifBlank { L.agent.dshTranscript.files }, "present",
                    out = list.joinToString("\n") { f -> f.str("path").orEmpty() + (f.str("description")?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: "") },
                    filePath = single)
            }
            n == "subagent" -> card(ToolType.UNKNOWN, arg("description") ?: arg("prompt")?.take(80) ?: L.agent.dshTranscript.subagent, "subagent", linked = childId)
            n == "wait_agent" -> card(ToolType.UNKNOWN, L.agent.dshTranscript.waitForSubagents, "subagent")
            n == "list_agents" -> card(ToolType.UNKNOWN, L.agent.dshTranscript.listSubagents, "subagent")
            n == "send_message" -> card(ToolType.UNKNOWN, arg("message")?.take(80) ?: L.agent.dshTranscript.messageToASubagent, "subagent")
            n == "job_output" || n == "job_list" || n == "job_kill" ->
                card(ToolType.UNKNOWN, listOfNotNull(name, arg("job_id", "jobId")).joinToString(" "))
            n.startsWith("mcp__") -> {
                val rest = name.removePrefix("mcp__")
                val server = rest.substringBefore("__")
                val tool = rest.substringAfter("__", rest)
                card(ToolType.MCP, "$server · $tool", "${server}_$tool")
            }
            else -> card(ToolType.UNKNOWN, if (rawArgs.isBlank() || rawArgs == "{}") name else "$name ${rawArgs.take(160)}")
        }
    }

    /** An edit as the edit card shows it: "-" / "+" lines of each change (dsh does not say the line numbers). */
    private fun editDiff(args: JsonObject?, meta: JsonObject?): String {
        val diffs = meta.a("diffs").orEmpty().mapNotNull { it.obj() }
        val parts = if (diffs.isNotEmpty()) diffs.map { (it.str("oldText") ?: "") to (it.str("newText") ?: "") }
        else {
            val old = args.str("old_string") ?: args.str("oldString")
            val new = args.str("new_string") ?: args.str("newString")
            if (old == null && new == null) emptyList() else listOf(old.orEmpty() to new.orEmpty())
        }
        return parts.joinToString("\n …\n") { (old, new) ->
            (old.trimEnd('\n').takeIf { it.isNotEmpty() }?.lines()?.map { "-$it" }.orEmpty() +
                new.trimEnd('\n').takeIf { it.isNotEmpty() }?.lines()?.map { "+$it" }.orEmpty()).take(MAX_DIFF_LINES).joinToString("\n")
        }
    }

    private fun cleanDiff(diff: String): String = diff.lines()
        .filterNot { it.startsWith("--- ") || it.startsWith("+++ ") || it.startsWith("diff --git") || it.startsWith("index ") || it.startsWith("*** ") }
        .take(MAX_DIFF_LINES).joinToString("\n").trimEnd('\n')

    /** dsh's text for work the user stopped ("Request was aborted", "Compaction cancelled."). */
    private fun isStopNotice(text: String?): Boolean {
        val t = text?.lowercase() ?: return false
        return "aborted" in t || "cancelled" in t || "canceled" in t
    }

    /** web_fetch's text without its "Fetched … External web content follows" lead. */
    private fun stripWebHeader(text: String): String {
        val i = text.indexOf("External web content")
        if (i < 0 || i > 400) return text
        val end = text.indexOf('\n', i)
        return if (end < 0) text else text.substring(end + 1).trimStart('\n')
    }

    /**
     * The card of an answered `ask_user_question`: its questions, and the answers (dsh's result `{answers:[{id,
     * selected[], custom?}]}`) as `"Q"="A"` pairs, which the card pairs with its questions. Dismissed: no answers.
     */
    private fun answeredQuestion(callId: String, rawArgs: String, res: ToolResult): ToolCall? {
        val qs = args(callId, rawArgs).a("questions").orEmpty().mapNotNull { it.obj() }
        val q = questionnaireOf(Question("", qs)) ?: return null
        val given = runCatching { ai.antigem.data.agent.dsh.DshJson.parseToJsonElement(res.text).obj() }.getOrNull()
        val byId = given.a("answers").orEmpty().mapNotNull { it.obj() }.associateBy { it.str("id").orEmpty() }
        fun quote(t: String) = "\"" + t.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        val output = q.questions.joinToString(", ") { cq ->
            val a = byId[cq.id]
            val picked = a.a("selected").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString(", ")
            val answer = listOf(picked, a.str("custom")?.trim().orEmpty()).filter { it.isNotBlank() }.joinToString(" · ")
            quote(cq.prompt) + "=" + quote(answer.ifBlank { L.components.choiceQuestionnaireCard.skipped })
        }
        val answered = !res.isError && byId.isNotEmpty()
        return ToolCall(id = safeId(callId), name = "question", toolType = ToolType.ASK_CHOICE, command = q.questions.first().prompt,
            status = if (answered) "SUCCESS" else "TERMINATED", output = if (answered) output else "",
            interactionType = "dsh", questionnaire = q.copy(title = L.agent.dshTranscript.question))
    }

    private fun questionnaireOf(q: Question): ChoiceQuestionnaire? {
        var title = L.agent.dshTranscript.deepseekHarnessHasAQuestion
        val questions = q.questions.mapNotNull { o ->
            val qid = o.str("id") ?: return@mapNotNull null
            val opts = o.a("options").orEmpty().mapNotNull { it.obj() }
            val intent = o.o("intent")
            val review = intent.str("kind") == "plan-review"
            if (review) title = L.agent.dshTranscript.reviewThePlan
            ChoiceQuestion(
                id = qid,
                prompt = o.str("question") ?: o.str("header") ?: qid,
                description = listOfNotNull(o.str("header")?.takeIf { it != o.str("question") && !review }, o.str("detail")).joinToString("\n\n").ifBlank { null },
                isMultiSelect = o.bool("multi_select") == true || o.bool("multiSelect") == true,
                options = opts.mapNotNull { op -> op.str("label")?.let { ChoiceOption(id = it, label = it, description = op.str("description")) } },
                // a plan review takes a note with "Keep planning"; another intent (a permission card) has fixed answers
                allowCustomAnswer = review || intent == null || opts.isEmpty()
            )
        }
        if (questions.isEmpty()) return null
        return ChoiceQuestionnaire(title = title, questions = questions, allowCustomNote = false)
    }

    companion object {
        private const val MAX_OUTPUT = 200_000
        private const val MAX_DIFF_LINES = 400
        private const val COMPACTED = "The conversation was compacted."
        private val UNSAFE_ID = Regex("[^A-Za-z0-9_-]")
        private val EXIT_CODE = Regex("exit code:?\\s*(-?\\d+)")
        private val PATCH_FILE = Regex("^\\*\\*\\* (Add|Update|Delete) File: (.+)$", RegexOption.MULTILINE)

        /** `user/message` kinds shown as a System card in the reply (never folded into its steps). */
        private val NOTICE_KINDS = setOf("subagent-settled", "tool-jobs", "plan-mode")

        /** Event types that change what the chat shows. */
        private val VISIBLE = setOf(
            "user/message", "assistant/message", "tool/call", "tool/result", "job/settled", "turn/start", "turn/end",
            "compaction/start", "compaction/summary", "compaction/end", "goal/change", "command/done", "subagent/catalog",
            "deliverables/presented"
        )

        /** Ids as the chat renderer's markers accept them. */
        fun safeId(raw: String): String = raw.replace(UNSAFE_ID, "_")

        fun questionToolId(key: String) = "dshq_" + safeId(key)

        /** The text blocks of a content array. */
        fun textOf(content: JsonArray?): String =
            content.orEmpty().mapNotNull { b -> b.obj()?.takeIf { it.str("type") == "text" }?.str("text") }.joinToString("\n")

        /**
         * The bridge address of a picture sent in a chat (`sha256:<hex>`): the remote bridge's clean URL (no
         * credential in the query — instabox's `?_token=` would 303). The app's Coil interceptor recognises this
         * host/path and adds both auth headers (`Authorization` + `X-Dsh-Token`, see `dshApplyAuth`) instead.
         * Falls back to the local bridge address when no remote bridge is configured.
         */
        fun attachmentUrl(sha256: String): String {
            val hex = sha256.removePrefix("sha256:")
            val (remoteUrl, _) = DshPreferences.remoteSnapshot()
            val base = remoteUrl.trim().toHttpUrlOrNull()
            if (base != null) {
                return dshRemoteUrl(base, "/api/dsh/attachment", listOf("sha256" to hex)).toString()
            }
            return ai.antigem.data.preferences.AuthPreferences.currentBridgeHttpUrl.trimEnd('/') +
                "/api/dsh/attachment?sha256=" + java.net.URLEncoder.encode(hex, "UTF-8")
        }

        /** A turn error's title, from dsh's error code (or the provider's HTTP status in the message). */
        fun errorTitle(e: JsonObject?): String {
            val code = e.str("code").orEmpty().uppercase()
            val status = e.long("status")?.toInt() ?: Regex("^(\\d{3})\\b").find(e.str("message").orEmpty())?.groupValues?.get(1)?.toIntOrNull()
            return when {
                code == "RATE_LIMIT" || status == 429 -> L.agent.dshTranscript.rateLimited
                code == "QUOTA" || status == 402 -> L.agent.dshTranscript.outOfCredits
                code == "INVALID_CREDENTIAL" || code == "MISSING_CREDENTIAL" || status == 401 || status == 403 -> L.agent.dshTranscript.apiKeyProblem
                code == "UNKNOWN_MODEL" -> L.agent.dshTranscript.modelNotAvailable
                code == "INVALID_REQUEST" -> L.agent.dshTranscript.theProviderRefusedTheRequest
                code.contains("CONTEXT") -> L.agent.dshTranscript.theConversationIsTooLong
                status != null && status >= 500 -> L.agent.dshTranscript.theProviderHadAnError
                else -> L.agent.dshTranscript.deepseekHarnessError
            }
        }

        fun errorMarker(title: String, message: String): String {
            val err = buildJsonObject {
                put("title", title)
                put("userMessage", message)
                put("shortError", message)
                put("fullError", "")
            }
            return "<!-- error -->\n${DshJson.encodeToString(JsonObject.serializer(), err)}\n<!-- /error -->"
        }
    }
}
