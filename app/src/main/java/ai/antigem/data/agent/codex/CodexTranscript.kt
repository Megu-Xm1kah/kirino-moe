package ai.antigem.data.agent.codex

import ai.antigem.data.agent.a
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.domain.chat.ChatMarkup
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChatAttachment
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
import ai.antigem.i18n.L

/**
 * One Codex chat (thread) as the app shows it. Codex describes a chat as turns, each a list of items (the user's
 * message, the agent's messages and reasoning, commands, file changes, tool calls…). History (`thread/turns/list`)
 * and live events (`item/started`, deltas, `item/completed`, `turn/completed`…) fill the same model here, which is
 * rendered into [ChatMessage]s: every user message is one message, and the items between two user messages become
 * one assistant message (like a Claude turn).
 *
 * Not thread safe: the backend only touches it on its single worker.
 */
class CodexTranscript(var threadId: String = "") {

    class Item(val id: String, var type: String, var json: JsonObject) {
        /** agentMessage / plan text (deltas while it streams). */
        val text = StringBuilder()
        /** reasoning summary parts. */
        val summary = mutableListOf<StringBuilder>()
        /** raw reasoning text (only some models send it). */
        val reasoning = StringBuilder()
        /** command output while it runs. */
        val output = StringBuilder()
        var streaming = false
        var startedAt: Long? = null
        var completedAt: Long? = null
        /** Its big outputs came cut (a history page's preview): opening its card reads it whole ([applyFullItem]). */
        var detailPending = false
    }

    class Turn(val id: String) {
        val items = LinkedHashMap<String, Item>()
        /** The turn this one belongs to (a review runs as an inner turn of the review/start turn). */
        var rootTurnId: String? = null
        /** The model that ran this turn (live: the chat's model when it started; history: Codex's record). */
        var model: String? = null
        var status = "inProgress"
        var error: JsonObject? = null
        var startedAt: Long? = null
        var completedAt: Long? = null
        var durationMs: Long? = null
        /** Codex's todo list for this turn (`turn/plan/updated`). */
        var plan: List<Pair<String, String>>? = null
        var diff: String? = null
        /** Token use of this turn (live turns only: history has none). */
        var usage: TokenUsage? = null
        /** Thread total before this turn's first model request. */
        var usageBase: JsonObject? = null
    }

    /** A prompt sent from the app that Codex has not shown as a user message yet. */
    class LocalPrompt(
        val clientId: String, val text: String, val attachmentNames: List<String>, val created: Long,
        /** Images sent with it, shown as previews until Codex confirms the message. */
        val images: List<ai.antigem.domain.model.ChatAttachment> = emptyList()
    )

    /** A question Codex asked (`item/tool/requestUserInput`), answered in the chat's question card. */
    class Question(val key: String, val turnId: String?, val questions: List<JsonObject>)

    /** One question of an async question message (`request_user_input_async`), normalized from either wire shape. */
    private class AsyncQuestion(val title: String, val options: List<ChoiceOption>, val multiSelect: Boolean)

    /** Async question cards dismissed in a thread and their answers: kept when the chat is left and reopened. */
    data class QuestionState(val dismissed: Set<String> = emptySet(), val answers: Map<String, String> = emptyMap())

    private val turns = LinkedHashMap<String, Turn>()
    private val localPrompts = LinkedHashMap<String, LocalPrompt>()
    private val errorCards = mutableListOf<Pair<Long, Pair<String, String>>>()
    /** A prompt was sent and its turn has not started yet. */
    private var awaitingStart = false
    /** Async questions already answered or cancelled: their cards stay closed for the session. */
    private val dismissedQuestions = mutableSetOf<String>()
    /** What was answered on each async question (its card's summary), by item id. */
    private val questionAnswers = mutableMapOf<String, String>()

    /** The model of the chat (Codex does not say per reply). */
    var model: String? = null

    val isTurnActive: Boolean get() = awaitingStart || turns.values.any { it.status == "inProgress" }

    /** The running turn's id, if any (steer, interrupt). */
    val activeTurnId: String? get() = turns.values.lastOrNull { it.status == "inProgress" }?.id

    val isEmpty get() = turns.isEmpty() && localPrompts.isEmpty()

    fun reset(id: String) {
        threadId = id
        turns.clear()
        made = HashMap()
        localPrompts.clear()
        errorCards.clear()
        awaitingStart = false
        dismissedQuestions.clear()
        questionAnswers.clear()
        model = null
    }

    // ------------------------------------------------------------------ history

    /** Replaces everything with stored turns (oldest first). [active]: the thread has a turn running. */
    fun loadHistory(stored: List<JsonObject>, active: Boolean) = applyHistory(stored, active, partial = false)

    /**
     * True when [page] (the newest stored turns, newest first as Codex lists them) reaches back to a turn this
     * transcript already holds: then [mergeHistory] with it is enough, nothing between is missing.
     */
    fun reachesKnown(page: List<JsonObject>): Boolean {
        val oldest = page.lastOrNull()?.str("id") ?: return false
        return turns.containsKey(oldest)
    }

    /**
     * Brings the transcript up to date with the newest stored turns only ([stored], oldest first; see [reachesKnown]):
     * they replace what is held from the oldest of them on (a turn removed there since, e.g. rolled back elsewhere,
     * goes too), older turns stay as they are. Everything else as in [loadHistory].
     */
    fun mergeHistory(stored: List<JsonObject>, active: Boolean) = applyHistory(stored, active, partial = true)

    private fun applyHistory(stored: List<JsonObject>, active: Boolean, partial: Boolean) {
        // usage and model of turns seen live survive a reload (history has neither; [applyMeta] adds Codex's record)
        val previous = LinkedHashMap(turns)
        turns.clear()
        if (partial) {
            // the turns before the page's oldest stay as they are
            val pageIds = stored.mapNotNull { it.str("id") }.toHashSet()
            for ((id, t) in previous) {
                if (id in pageIds) break
                turns[id] = t
            }
        }
        for (t in stored) {
            val turn = turnOf(t)
            previous[turn.id]?.let { p ->
                turn.usage = p.usage
                turn.model = p.model
                turn.diff = p.diff
            }
            turns[turn.id] = turn
        }
        if (active) {
            // Codex saves an item only once it is finished: the running turn's answer so far (streamed while this
            // chat was not on screen) is only in what was seen live. Merge it into the stored turn.
            for ((id, p) in previous) {
                if (p.status != "inProgress") continue
                val turn = turns[id]
                if (turn == null) {
                    turns[id] = p
                    continue
                }
                for ((itemId, live) in p.items) {
                    val stored = turn.items[itemId]
                    if (stored == null) {
                        turn.items[itemId] = live
                    } else {
                        if (stored.text.isEmpty() && live.text.isNotEmpty()) stored.text.append(live.text)
                        if (stored.summary.all { it.isEmpty() } && live.summary.any { it.isNotEmpty() }) {
                            stored.summary.clear(); stored.summary.addAll(live.summary)
                        }
                        if (stored.output.isEmpty() && live.output.isNotEmpty()) stored.output.append(live.output)
                        if (stored.completedAt == null) stored.streaming = live.streaming
                    }
                }
                if (turn.plan == null) turn.plan = p.plan
            }
        }
        if (!active) {
            for (t in turns.values) if (t.status == "inProgress") t.status = "interrupted"
            awaitingStart = false
        }
        // prompts sent a moment ago stay until their user message shows up
        val seen = turns.values.flatMap { t -> t.items.values.mapNotNull { it.json.str("clientId") } }.toSet()
        localPrompts.keys.removeAll(seen)
        for (t in turns.values) finishStreaming(t, t.status == "inProgress")
    }

    private fun turnOf(t: JsonObject): Turn {
        val turn = Turn(t.str("id").orEmpty())
        applyTurnFields(turn, t)
        for (it in t.a("items").orEmpty()) {
            val o = it.obj() ?: continue
            val item = itemOf(o)
            turn.items[item.id] = item
        }
        return turn
    }

    private fun applyTurnFields(turn: Turn, t: JsonObject) {
        t.str("status")?.let { turn.status = it }
        t.str("rootTurnId")?.takeIf { it != turn.id }?.let { turn.rootTurnId = it }
        turn.error = t.o("error") ?: turn.error
        t.long("startedAt")?.let { turn.startedAt = it * 1000 }
        t.long("completedAt")?.let { turn.completedAt = it * 1000 }
        t.long("durationMs")?.let { turn.durationMs = it }
    }

    /**
     * A user message's pictures sent as data URLs are kept as files (see InlineMediaStore): each such part becomes
     * {"type":"image", [STORED_IMAGE_KEY]: "file://…", "mime": …}, so the transcript doesn't hold their data for the
     * whole chat. [o] itself when it has none (or they cannot be stored).
     */
    private fun withStoredImages(o: JsonObject): JsonObject {
        val content = o["content"] as? JsonArray ?: return o
        if (content.none { (it as? JsonObject)?.let { p -> p.str("type") == "image" && p.str("url")?.startsWith("data:") == true } == true }) return o
        var changed = false
        val parts = content.map { el ->
            val p = el as? JsonObject ?: return@map el
            val url = p.str("url")
            if (p.str("type") != "image" || url == null || !url.startsWith("data:") || !url.contains(";base64,")) return@map p
            val stored = ai.antigem.data.media.InlineMediaStore.storedDataUri(url)
            if (stored == url) return@map p
            changed = true
            JsonObject(p - "url" + mapOf(STORED_IMAGE_KEY to JsonPrimitive(stored), "mime" to JsonPrimitive(url.substringAfter("data:").substringBefore(';'))))
        }
        return if (changed) JsonObject(o + ("content" to JsonArray(parts))) else o
    }

    private fun itemOf(o: JsonObject): Item {
        val item = Item(o.str("id").orEmpty(), o.str("type").orEmpty(), o)
        fillFromJson(item, o)
        return item
    }

    /**
     * Codex's item in the shape the app renders: the internal `AgentMessage` becomes the app-server's `agentMessage`,
     * and its `content` text parts become `text` (both wire formats then render the same, questions included).
     */
    private fun normalizeItem(o: JsonObject): JsonObject {
        val type = o.str("type") ?: return o
        if (type != "AgentMessage" && type != "agentMessage") return o
        var out = if (type == "agentMessage") o else JsonObject(o + ("type" to JsonPrimitive("agentMessage")))
        if (out.str("text").isNullOrEmpty()) {
            contentText(out.a("content"))?.let { out = JsonObject(out + ("text" to JsonPrimitive(it))) }
        }
        return out
    }

    /** The text parts of a message's `content` array (agent message content). */
    private fun contentText(content: JsonArray?): String? {
        val parts = content.orEmpty().mapNotNull { el ->
            when (el) {
                is JsonPrimitive -> el.contentOrNull
                is JsonObject -> when (el.str("type")) {
                    "Text", "text", "input_text", "output_text", "inputText", "outputText" -> el.str("text")
                    else -> null
                }
                else -> null
            }
        }
        return parts.joinToString("").takeIf { it.isNotEmpty() }
    }

    private fun fillFromJson(item: Item, o: JsonObject) {
        val n = normalizeItem(o)
        item.type = n.str("type") ?: item.type
        item.detailPending = n.containsKey("antigem_full_size")
        item.json = if (item.type == "userMessage") withStoredImages(n) else n
        n.long("startedAtMs")?.let { item.startedAt = it }
        n.long("completedAtMs")?.let { item.completedAt = it }
        when (item.type) {
            "agentMessage", "plan" -> n.str("text")?.takeIf { it.isNotEmpty() || item.text.isEmpty() }?.let { item.text.setLength(0); item.text.append(it) }
            "reasoning" -> {
                val parts = n.a("summary").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                if (parts.isNotEmpty()) {
                    item.summary.clear()
                    parts.forEach { item.summary.add(StringBuilder(it)) }
                }
                val content = n.a("content").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.joinToString("\n")
                if (content.isNotEmpty()) { item.reasoning.setLength(0); item.reasoning.append(content) }
            }
            "commandExecution" -> n.str("aggregatedOutput")?.let { item.output.setLength(0); item.output.append(it) }
        }
    }

    // ------------------------------------------------------------------ live events

    /** The prompt was sent from the app: shown at once (its user message replaces it, matched by [clientId]). */
    fun addLocalPrompt(
        clientId: String, text: String, attachmentNames: List<String>, startsTurn: Boolean,
        images: List<ai.antigem.domain.model.ChatAttachment> = emptyList()
    ) {
        localPrompts[clientId] = LocalPrompt(clientId, text, attachmentNames, System.currentTimeMillis(), images)
        if (startsTurn) awaitingStart = true
    }

    fun removeLocalPrompt(clientId: String) {
        localPrompts.remove(clientId)
        awaitingStart = false
    }

    /** A failure the app found itself (could not send…): an error card at the end. */
    fun addError(title: String, message: String) {
        errorCards.add(System.currentTimeMillis() to (title to message))
        awaitingStart = false
    }

    /** The async question item shown as card [toolId] (null: none). */
    fun asyncQuestionItemId(toolId: String): String? = turns.values.firstNotNullOfOrNull { t ->
        t.items.values.firstOrNull { it.type == "agentMessage" && asyncQuestionToolId(it.id) == toolId }?.id
    }

    /** Closes an async question's card for the session: [answer] is its summary (none for a cancelled one). */
    fun dismissQuestion(itemId: String, answer: String? = null) {
        dismissedQuestions.add(itemId)
        if (answer != null) questionAnswers[itemId] = answer else questionAnswers.putIfAbsent(itemId, "")
    }

    /** A prompt is being sent: async questions still open are no longer waiting for an answer. */
    fun dismissOpenAsyncQuestions() {
        for (t in turns.values) for (it in t.items.values) {
            if (it.type != "agentMessage" || questionsOf(it.json).isEmpty()) continue
            dismissedQuestions.add(it.id)
            questionAnswers.putIfAbsent(it.id, "")
        }
    }

    /** What was dismissed in this chat, to keep it when the chat is left (a new transcript is made on return). */
    fun questionState(): QuestionState = QuestionState(dismissedQuestions.toSet(), questionAnswers.toMap())

    fun restoreQuestionState(state: QuestionState) {
        dismissedQuestions.addAll(state.dismissed)
        for ((id, answer) in state.answers) questionAnswers.putIfAbsent(id, answer)
    }

    private fun turn(id: String?): Turn? {
        if (id.isNullOrBlank()) return null
        return turns.getOrPut(id) { Turn(id).also { it.startedAt = System.currentTimeMillis() } }
    }

    /** The turn id and Codex id of the item shown as card [toolId] (null: none). */
    fun itemOf(toolId: String): Pair<String, String>? = turns.values.firstNotNullOfOrNull { t ->
        t.items.values.firstOrNull { safeId(it.id) == toolId }?.let { t.id to it.id }
    }

    /** [o] is an item of turn [turnId] in full (its card was opened, see [Item.detailPending]): it replaces the preview. */
    fun applyFullItem(turnId: String, o: JsonObject): Boolean {
        val item = turns[turnId]?.items?.get(o.str("id") ?: return false) ?: return false
        fillFromJson(item, o)
        return true
    }

    private fun item(turnId: String?, itemId: String?, type: String): Item? {
        if (itemId.isNullOrBlank()) return null
        val t = turn(turnId) ?: turns.values.lastOrNull() ?: return null
        t.items[itemId]?.let { return it }
        // an item of this id in another turn (history loaded mid-turn)
        for (other in turns.values) other.items[itemId]?.let { return it }
        return Item(itemId, type, buildJsonObject { put("id", itemId); put("type", type) }).also { t.items[itemId] = it }
    }

    /** Applies one notification of this thread; true when something visible changed. */
    fun apply(method: String, p: JsonObject): Boolean {
        val turnId = p.str("turnId")
        when (method) {
            "turn/started" -> {
                val t = p.o("turn") ?: return false
                val turn = turn(t.str("id")) ?: return false
                applyTurnFields(turn, t)
                turn.status = "inProgress"
                // the chat's model right now runs this turn (a model switch comes as thread/settings/updated first)
                if (turn.model == null) turn.model = model
                awaitingStart = false
            }
            "thread/settings/updated" -> {
                p.o("threadSettings").str("model")?.takeIf { it.isNotBlank() }?.let { model = it }
                return false
            }
            "model/rerouted" -> {
                // Codex moved the turn to another model (e.g. the requested one is busy)
                turns[turnId ?: return false]?.let { t -> p.str("toModel")?.let { t.model = it } } ?: return false
            }
            "turn/completed" -> {
                val t = p.o("turn") ?: return false
                val turn = turn(t.str("id")) ?: return false
                applyTurnFields(turn, t)
                if (turn.status == "inProgress") turn.status = "completed"
                finishStreaming(turn, false)
                // a review's inner turn ends with its outer turn (only the outer one reports turn/completed)
                for (other in turns.values) {
                    if (other.rootTurnId == turn.id && other.status == "inProgress") {
                        other.status = turn.status
                        finishStreaming(other, false)
                    }
                }
            }
            "item/started", "item/completed" -> {
                val o = p.o("item") ?: return false
                val t = turn(turnId) ?: return false
                val id = o.str("id") ?: return false
                val existing = t.items[id]
                if (existing == null) t.items[id] = itemOf(o) else fillFromJson(existing, o)
                val it = t.items[id]!!
                it.streaming = method == "item/started"
                if (it.type == "userMessage") {
                    it.json.str("clientId")?.let { cid -> localPrompts.remove(cid) }
                }
            }
            "item/agentMessage/delta", "item/plan/delta" -> {
                val it = item(turnId, p.str("itemId"), if (method == "item/plan/delta") "plan" else "agentMessage") ?: return false
                it.text.append(p.str("delta").orEmpty())
                it.streaming = true
            }
            "item/reasoning/summaryPartAdded" -> {
                val it = item(turnId, p.str("itemId"), "reasoning") ?: return false
                val i = p.long("summaryIndex")?.toInt() ?: it.summary.size
                while (it.summary.size <= i) it.summary.add(StringBuilder())
            }
            "item/reasoning/summaryTextDelta" -> {
                val it = item(turnId, p.str("itemId"), "reasoning") ?: return false
                val i = p.long("summaryIndex")?.toInt() ?: 0
                while (it.summary.size <= i) it.summary.add(StringBuilder())
                it.summary[i].append(p.str("delta").orEmpty())
                it.streaming = true
            }
            "item/reasoning/textDelta" -> {
                val it = item(turnId, p.str("itemId"), "reasoning") ?: return false
                it.reasoning.append(p.str("delta").orEmpty())
                it.streaming = true
            }
            "item/commandExecution/outputDelta" -> {
                val it = item(turnId, p.str("itemId"), "commandExecution") ?: return false
                it.output.append(p.str("delta").orEmpty())
                if (it.output.length > MAX_OUTPUT) it.output.delete(0, it.output.length - MAX_OUTPUT)
            }
            "item/fileChange/patchUpdated" -> {
                val it = item(turnId, p.str("itemId"), "fileChange") ?: return false
                val changes = p.a("changes") ?: return false
                it.json = JsonObject(it.json + ("changes" to changes))
            }
            "turn/plan/updated" -> {
                val t = turns[turnId ?: return false] ?: return false
                t.plan = p.a("plan").orEmpty().mapNotNull { s -> s.obj()?.let { (it.str("step").orEmpty()) to (it.str("status") ?: "pending") } }
                // the plan card sits where the plan first came
                if (t.items[planKey(t.id)] == null) {
                    t.items[planKey(t.id)] = Item(planKey(t.id), PLAN_TYPE, JsonObject(emptyMap()))
                }
            }
            "turn/diff/updated" -> {
                val t = turns[turnId ?: return false] ?: return false
                t.diff = p.str("diff")
            }
            "thread/tokenUsage/updated" -> {
                // only a turn already known: on resume Codex repeats the last usage of an old turn
                val t = turns[turnId ?: return false] ?: return false
                val usage = p.o("tokenUsage") ?: return false
                val total = usage.o("total") ?: return false
                if (t.usageBase == null) {
                    // the total before this request is the total minus this request
                    val last = usage.o("last")
                    t.usageBase = buildJsonObject {
                        for (k in USAGE_KEYS) put(k, (total.long(k) ?: 0) - (last.long(k) ?: 0))
                    }
                }
                val base = t.usageBase!!
                fun d(k: String) = ((total.long(k) ?: 0) - (base.long(k) ?: 0)).coerceAtLeast(0)
                val input = d("inputTokens")
                val cached = d("cachedInputTokens")
                t.usage = TokenUsage(
                    promptTokens = (input - cached).coerceAtLeast(0).toInt(),
                    outputTokens = d("outputTokens").toInt(),
                    cachedTokens = cached.toInt(),
                    cacheCreationTokens = d("cacheWriteInputTokens").toInt(),
                    totalTokens = d("totalTokens").toInt(),
                    reasoningTokens = d("reasoningOutputTokens").toInt(),
                    durationMs = t.durationMs ?: t.startedAt?.let { start ->
                        ((t.completedAt ?: System.currentTimeMillis()) - start).coerceAtLeast(0L)
                    } ?: 0L,
                    model = t.model ?: model
                )
                return false
            }
            "error" -> {
                if (p.str("willRetry") == "true") return false
                val t = turns[turnId ?: return false] ?: return false
                p.o("error")?.let { t.error = it }
            }
            else -> return false
        }
        return true
    }

    /** Codex's record of each turn (model, token use, duration), which history leaves out. */
    fun applyMeta(meta: Map<String, CodexTurnMeta>) {
        for (t in turns.values) {
            val m = meta[t.id] ?: continue
            m.model?.let { t.model = it }
            m.durationMs?.let { if (t.durationMs == null || t.durationMs == 0L) t.durationMs = it }
            m.usage?.takeIf { it.totalTokens > 0 }?.let { t.usage = it.copy(model = t.model ?: it.model) }
        }
    }

    /** Codex says the thread is idle: nothing can still be running (a lost turn/completed would otherwise spin forever). */
    fun settleAll() {
        awaitingStart = false
        for (t in turns.values) if (t.status == "inProgress") {
            t.status = "completed"
            finishStreaming(t, false)
        }
    }

    /** The turn holding item [itemId] (a chat message id: a user message, or the first item of a reply). */
    fun turnOfItem(itemId: String): Turn? {
        val raw = itemId.removePrefix("turn_")
        turns[raw]?.let { return it }
        return turns.values.firstOrNull { t -> t.items.containsKey(itemId) }
    }

    /** The text of the first user message of [turn] (what was asked). */
    fun promptOf(turn: Turn): String? = turn.items.values.firstOrNull { it.type == "userMessage" }?.let { item ->
        item.json.a("content").orEmpty().mapNotNull { it.obj() }.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text").orEmpty() }
    }

    /** The ids of the turns, oldest first. */
    fun turnIds(): List<String> = turns.keys.toList()

    /** What was asked in each turn, oldest first (as sent: hidden blocks included). */
    fun prompts(): List<String> = turns.values.mapNotNull { promptOf(it) }

    /** The last plan Codex proposed (plan mode), if the newest finished turn has one. */
    val lastPlan: String?
        get() = turns.values.lastOrNull { it.status != "inProgress" }?.items?.values?.lastOrNull { it.type == "plan" }?.text?.toString()?.takeIf { it.isNotBlank() }

    private fun finishStreaming(t: Turn, running: Boolean) {
        for (it in t.items.values) {
            if (!running) it.streaming = false
        }
    }

    // ------------------------------------------------------------------ output

    /**
     * The chat as messages. [awaiting]: item ids waiting for an approval; [question]: a question Codex is waiting on
     * (shown as a choice card at the end of its turn).
     */
    fun toChatMessages(conversationId: String, awaiting: Set<String>, question: Question?): List<ChatMessage> {
        val out = mutableListOf<ChatMessage>()
        val group = mutableListOf<Item>()
        var groupTurn: Turn? = null
        val lastMade = made
        val nextMade = HashMap<String, Made>(lastMade.size + 8)
        fun reuse(key: String, fingerprint: Long, make: () -> ChatMessage): ChatMessage {
            val known = lastMade[key]
            val msg = if (known != null && known.fingerprint == fingerprint && known.message.conversationId == conversationId) known.message else make()
            nextMade[key] = Made(fingerprint, msg)
            return msg
        }
        fun flush(turnEnd: Boolean) {
            val t = groupTurn
            if (t != null && (group.isNotEmpty() || (turnEnd && (t.diff != null || t.error != null || (question != null && question.turnId == t.id))))) {
                val items = group.toList()
                // a running turn, or one waiting for an approval or an answer, depends on more than its items: made anew
                val settled = t.status != "inProgress" && items.none { it.id in awaiting } && !(question != null && question.turnId == t.id)
                out.add(
                    if (settled) {
                        reuse(items.firstOrNull()?.id ?: "turn_${t.id}", fingerprint(t, items, turnEnd)) {
                            assistantMessage(conversationId, t, items, turnEnd, awaiting, question)
                        }
                    } else assistantMessage(conversationId, t, items, turnEnd, awaiting, question)
                )
            }
            group.clear()
        }
        for (t in turns.values) {
            groupTurn = t
            for (item in t.items.values) {
                when (item.type) {
                    "userMessage" -> {
                        flush(false)
                        out.add(reuse(item.id, fingerprint(t, listOf(item), false)) { userMessage(conversationId, item, t) })
                    }
                    "contextCompaction" -> {
                        flush(false)
                        out.add(ChatMessage(id = item.id, conversationId = conversationId, role = MessageRole.SUMMARY,
                            content = L.agent.codexTranscript.theConversationWasCompacted, contextSummary = L.agent.codexTranscript.theConversationWasCompacted,
                            createdAt = item.startedAt ?: t.startedAt ?: 0L))
                    }
                    else -> group.add(item)
                }
            }
            flush(true)
        }
        made = nextMade
        for (lp in localPrompts.values) {
            val (text, files) = ai.antigem.data.files.AttachedFiles.extract(lp.text, "local_" + lp.clientId)
            out.add(ChatMessage(id = "local_" + lp.clientId, conversationId = conversationId, role = MessageRole.USER,
                content = text + attachmentsSuffix(lp.attachmentNames), attachments = lp.images + files, createdAt = lp.created,
                checkpointKey = lp.clientId))
        }
        for ((at, e) in errorCards) {
            out.add(ChatMessage(id = "err_$at", conversationId = conversationId, role = MessageRole.ASSISTANT,
                content = errorMarker(e.first, e.second, null), createdAt = at))
        }
        return out
    }

    /** A message made last time and what it was made from ([fingerprint]), by message id. */
    private class Made(val fingerprint: Long, val message: ChatMessage)

    /**
     * Messages made by the last [toChatMessages]. A prompt, or a reply of a finished turn that waits for nothing, whose
     * turn and items did not change since is handed out again as the very same object: the chat then skips it instead
     * of joining its text and comparing it again on every update. Anything that changes (a late item, a status, a
     * reload that makes new items) changes the fingerprint, and it is made anew.
     */
    private var made = HashMap<String, Made>()

    /**
     * What a message is made from, as one number: the turn and its items (by object), their state and the length of
     * their texts. A text replaced (not appended to) comes with a new item json, which is part of it too. Cheap: no
     * text is read.
     */
    private fun fingerprint(t: Turn, items: List<Item>, turnEnd: Boolean): Long {
        var h = 0x5bd1e9955bd1e995L
        fun mixLong(v: Long) {
            h = (h xor v) * -0x61c8864680b583ebL
            h = h xor (h ushr 31)
        }
        fun mixInt(v: Int) = mixLong(v.toLong())
        fun mixRef(v: Any?) = mixLong(if (v == null) 0L else System.identityHashCode(v).toLong())
        fun mixStr(v: String?) = mixLong((v?.hashCode() ?: 0).toLong())
        mixRef(t); mixStr(t.id); mixStr(t.status); mixRef(t.error); mixRef(t.usage); mixStr(t.model); mixStr(model)
        mixLong(t.durationMs ?: -1L); mixLong(t.startedAt ?: -1L); mixLong(t.completedAt ?: -1L); mixRef(t.plan)
        if (turnEnd) mixRef(t.diff)
        mixInt(if (turnEnd) 1 else 0)
        mixInt(items.size)
        for (item in items) {
            mixRef(item); mixStr(item.type); mixRef(item.json)
            mixInt(item.text.length); mixInt(item.reasoning.length); mixInt(item.output.length)
            mixInt(item.summary.size)
            for (part in item.summary) { mixRef(part); mixInt(part.length) }
            mixInt(if (item.streaming) 1 else 0)
            mixInt(if (item.detailPending) 1 else 0)
            // an async question's card changes when it stops waiting (a follow-up turn) or is answered
            if (item.type == "agentMessage" && item.json.a("questions").orEmpty().isNotEmpty()) {
                mixInt(if (isQuestionActive(item)) 1 else 0)
                mixStr(questionAnswers[item.id])
            }
            mixLong(item.startedAt ?: -1L); mixLong(item.completedAt ?: -1L)
        }
        return h
    }

    private fun attachmentsSuffix(names: List<String>) = names.takeIf { it.isNotEmpty() }?.let { "\n\n📎 " + it.joinToString(", ") }.orEmpty()

    private fun userMessage(conversationId: String, item: Item, t: Turn): ChatMessage {
        val parts = item.json.a("content").orEmpty().mapNotNull { it.obj() }
        // files sent by path are listed in the message's hidden text: shown as cards
        val (text, files) = ai.antigem.data.files.AttachedFiles.extract(
            parts.filter { it.str("type") == "text" }.joinToString("\n") { it.str("text").orEmpty() }, item.id
        )
        // images show as previews: a localImage is a file on the bridge machine, an image a data URL
        val images = parts.mapIndexedNotNull { i, p ->
            when (p.str("type")) {
                "localImage" -> p.str("path")?.takeIf { it.isNotBlank() }?.let { path ->
                    ai.antigem.domain.model.ChatAttachment(
                        id = "${item.id}_img_$i", name = path.substringAfterLast('/'), path = path, isImage = true,
                        url = ai.antigem.data.files.FileExplorerApi.rawUrl(path),
                        mimeType = ai.antigem.data.files.AttachedFiles.mimeOf(path)
                    )
                }
                "image" -> p.str(STORED_IMAGE_KEY)?.let { file ->
                    // kept as a file when the message came in (see withStoredImages)
                    ai.antigem.domain.model.ChatAttachment(
                        id = "${item.id}_img_$i", name = "image", path = "", isImage = true, localUri = file, mimeType = p.str("mime")
                    )
                } ?: p.str("url")?.takeIf { it.startsWith("data:") && it.contains(";base64,") }?.let { url ->
                    ai.antigem.domain.model.ChatAttachment(
                        id = "${item.id}_img_$i", name = "image", path = "", isImage = true,
                        mimeType = url.substringAfter("data:").substringBefore(';'), base64 = url.substringAfter(";base64,")
                    )
                }
                else -> null
            }
        }
        val names = parts.mapNotNull { p ->
            when (p.str("type")) {
                "localAudio" -> p.str("path")?.substringAfterLast('/')
                "image" -> if (p.str("url")?.startsWith("data:") == true || p.str(STORED_IMAGE_KEY) != null) null else "image"
                "mention" -> "@" + p.str("name").orEmpty()
                "skill" -> "$" + p.str("name").orEmpty()
                else -> null
            }
        }
        return ChatMessage(id = item.id, conversationId = conversationId, role = MessageRole.USER,
            content = text + attachmentsSuffix(names), attachments = images + files, createdAt = item.startedAt ?: t.startedAt ?: 0L,
            checkpointKey = t.id)
    }

    private fun assistantMessage(conversationId: String, t: Turn, items: List<Item>, turnEnd: Boolean, awaiting: Set<String>, question: Question?): ChatMessage {
        val content = mutableListOf<String>()
        val thoughts = mutableListOf<String>()
        val tools = mutableListOf<ToolCall>()
        val running = t.status == "inProgress"
        for (item in items) {
            when (item.type) {
                "agentMessage", "plan" -> {
                    // an async question (request_user_input_async) is an agent message carrying its questions
                    val questions = if (item.type == "agentMessage") questionsOf(item.json) else emptyList()
                    val text = if (questions.isEmpty()) item.text.toString().trim() else visibleQuestionText(item.text.toString(), questions)
                    text.takeIf { it.isNotBlank() }?.let { content.add(ChatMarkup.text(it)) }
                    if (questions.isNotEmpty()) asyncQuestionnaireOf(questions)?.let { q ->
                        val id = asyncQuestionToolId(item.id)
                        val active = isQuestionActive(item)
                        tools.add(ToolCall(id = id, name = "question", toolType = ToolType.ASK_CHOICE, command = q.title,
                            status = if (active) "AWAITING_CHOICE" else "SUCCESS",
                            output = if (active) "" else questionAnswers[item.id].orEmpty().ifBlank { L.components.choiceQuestionnaireCard.questionDismissed },
                            interactionType = "codex", questionnaire = q))
                        content.add("<!-- tool_call:$id -->")
                    }
                }
                "reasoning" -> {
                    val text = ChatMarkup.visibleReasoning(item.summary.joinToString("\n\n") { it.toString().trim() }.trim().ifBlank { item.reasoning.toString().trim() })
                    if (text.isNotBlank()) {
                        val tag = if (item.streaming && running) ":streaming" else ""
                        content.add(ChatMarkup.thought(text, tag))
                        thoughts.add(text)
                    }
                }
                "enteredReviewMode" -> content.add("*Reviewing: ${item.json.str("review").orEmpty()}*")
                "exitedReviewMode" -> item.json.str("review")?.takeIf { it.isNotBlank() }?.let { content.add(ChatMarkup.text(it)) }
                "userMessage", "contextCompaction", "hookPrompt", "sleep" -> Unit
                else -> toolCall(item, t, awaiting, running)?.let { call ->
                    if (tools.none { it.id == call.id }) {
                        tools.add(call)
                        content.add("<!-- tool_call:${call.id} -->")
                    }
                }
            }
        }
        if (turnEnd) {
            val changes = t.items.values.filter { it.type == "fileChange" && it.json.str("status") == "completed" }
                .flatMap { it.json.a("changes").orEmpty().mapNotNull { change -> change.obj() } }
            val paths = changes.mapNotNull { it.str("path") }.distinct()
            val diff = t.diff?.takeIf { it.isNotBlank() } ?: if (paths.size > 1) {
                changes.joinToString("\n") { "▸ ${it.str("path").orEmpty()}\n${diffOf(it)}" }
            } else ""
            if (diff.isNotBlank() && (paths.size > 1 || diff.lineSequence().count { it.startsWith("diff --git ") } > 1)) {
                val id = safeId("turn_diff_${t.id}")
                tools.add(ToolCall(id = id, name = "files_changed", toolType = ToolType.EDIT_FILE,
                    command = "Files changed", status = if (running) "RUNNING" else "SUCCESS",
                    output = diff, interactionType = "codex"))
                content.add("<!-- tool_call:$id -->")
            }
        }
        if (turnEnd && question != null && question.turnId == t.id) {
            questionnaireOf(question)?.let { q ->
                val id = questionToolId(question.key)
                tools.add(ToolCall(id = id, name = "question", toolType = ToolType.ASK_CHOICE, command = q.title,
                    status = "AWAITING_CHOICE", interactionType = "codex", questionnaire = q))
                content.add("<!-- tool_call:$id -->")
            }
        }
        if (turnEnd) t.error?.let { e -> content.add(errorMarker(errorTitle(e), e.str("message").orEmpty(), e.str("additionalDetails"))) }
        val streaming = running && turnEnd
        val started = items.firstOrNull()?.startedAt ?: t.startedAt ?: 0L
        val usage = t.usage
        val turnModel = t.model ?: model
        return ChatMessage(
            id = items.firstOrNull()?.id ?: "turn_${t.id}",
            conversationId = conversationId,
            role = MessageRole.ASSISTANT,
            content = content.joinToString("\n\n").trim(),
            thoughtText = thoughts.joinToString("\n\n").trim().takeIf { it.isNotBlank() },
            toolCalls = tools,
            isStreaming = streaming,
            tokenUsage = if (!turnEnd || running || usage == null || usage.totalTokens == 0) null
            else usage.copy(durationMs = t.durationMs ?: usage.durationMs, model = turnModel),
            createdAt = started,
            modelId = turnModel
        )
    }

    private fun toolCall(item: Item, t: Turn, awaiting: Set<String>, turnRunning: Boolean): ToolCall? {
        val j = item.json
        val pendingApproval = item.id in awaiting
        val duration = j.long("durationMs") ?: item.startedAt?.let { s -> item.completedAt?.let { e -> (e - s).coerceAtLeast(0) } }
        fun status(raw: String?, ok: Boolean = true): String = when {
            pendingApproval -> "PENDING_APPROVAL"
            raw == "inProgress" -> if (turnRunning) "RUNNING" else "TERMINATED"
            raw == "declined" -> "REJECTED"
            raw == "failed" -> "FAILED"
            raw == "completed" -> if (ok) "SUCCESS" else "FAILED"
            else -> if (turnRunning) "RUNNING" else "SUCCESS"
        }
        val id = safeId(item.id)
        return when (item.type) {
            "commandExecution" -> {
                val actions = j.a("commandActions").orEmpty().mapNotNull { it.obj() }
                val single = actions.singleOrNull()
                val type = when (single?.str("type")) {
                    "read" -> ToolType.VIEW_FILE
                    "listFiles" -> ToolType.LIST_DIR
                    "search" -> ToolType.GREP_SEARCH
                    else -> ToolType.BASH
                }
                val command = actions.mapNotNull { it.str("command") }.joinToString(" && ").ifBlank { unwrapShell(j.str("command").orEmpty()) }
                val exit = j.long("exitCode")?.toInt()
                ToolCall(id = id, name = "shell", toolType = type, command = command,
                    status = status(j.str("status"), ok = exit == null || exit == 0),
                    output = item.output.toString(), exitCode = exit, durationMs = duration, interactionType = "codex",
                    detailPending = item.detailPending)
            }
            "fileChange" -> {
                val changes = j.a("changes").orEmpty().mapNotNull { it.obj() }
                ToolCall(id = id, name = "apply_patch", toolType = ToolType.EDIT_FILE,
                    command = changes.mapNotNull { it.str("path")?.substringAfterLast('/') }.distinct().joinToString(", ").ifBlank { L.agent.codexTranscript.editFiles },
                    status = status(j.str("status")), output = changes.joinToString("\n") { change ->
                        if (changes.size == 1) diffOf(change) else "▸ ${change.str("path").orEmpty()}\n${diffOf(change)}"
                    }, filePath = changes.singleOrNull().str("path"),
                    durationMs = duration, interactionType = "codex", detailPending = item.detailPending)
            }
            "mcpToolCall" -> {
                val result = j.o("result")
                val err = j.o("error").str("message")
                val content = result.a("content")
                val text = toolResultText(content)
                val structured = result?.get("structuredContent")?.takeUnless { it == kotlinx.serialization.json.JsonNull }
                ToolCall(id = id, name = "${j.str("server").orEmpty()}_${j.str("tool").orEmpty()}", toolType = ToolType.MCP,
                    command = "${j.str("server").orEmpty()} · ${j.str("tool").orEmpty()}",
                    status = status(j.str("status"), ok = err == null && result?.get("isError")?.toString() != "true"),
                    output = listOfNotNull(text.ifBlank { structured?.toString().orEmpty() }.ifBlank { null }, err).joinToString("\n"),
                    images = if (item.detailPending) emptyList() else toolResultImages(content, id),
                    durationMs = duration, interactionType = "codex", detailPending = item.detailPending)
            }
            "dynamicToolCall" -> ToolCall(id = id, name = j.str("tool") ?: "tool", toolType = ToolType.UNKNOWN,
                command = j.str("tool").orEmpty(), status = status(j.str("status"), ok = j["success"]?.toString() != "false"),
                output = toolResultText(j.a("contentItems")),
                images = if (item.detailPending) emptyList() else toolResultImages(j.a("contentItems"), id),
                durationMs = duration, interactionType = "codex", detailPending = item.detailPending)
            "functionCallOutput" -> ToolCall(id = id, name = j.str("name") ?: "tool", toolType = ToolType.UNKNOWN,
                command = j.str("name").orEmpty(), status = "SUCCESS", output = j.str("output") ?: j["output"]?.toString().orEmpty(),
                interactionType = "codex", detailPending = item.detailPending)
            "webSearch" -> ToolCall(id = id, name = "web_search", toolType = ToolType.SEARCH_WEB,
                command = j.str("query")?.ifBlank { null } ?: j.o("action").str("query") ?: j.o("action").str("url") ?: "Web search",
                status = if (turnRunning && item.streaming) "RUNNING" else "SUCCESS",
                output = j.o("action").let { action ->
                    when (action.str("type")) {
                        "openPage" -> action.str("url")?.let { "Opened page: $it" }.orEmpty()
                        "findInPage" -> listOfNotNull(action.str("pattern")?.let { "Find in page: $it" }, action.str("url")).joinToString("\n")
                        else -> (action.a("queries").orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull } +
                            listOfNotNull(action.str("query") ?: j.str("query"))).filter { it.isNotBlank() }.distinct().joinToString("\n")
                    }
                }, interactionType = "codex")
            "imageView" -> {
                val path = j.str("path")
                val name = path?.substringAfterLast('/') ?: "Image"
                val mime = android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase())
                val image = if (path?.startsWith("/") == true && mime?.startsWith("image/") == true) {
                    ChatAttachment(id = "${id}_image", name = name, path = path, isImage = true,
                        mimeType = mime, localUri = android.net.Uri.fromFile(java.io.File(path)).toString())
                } else null
                ToolCall(id = id, name = "view_image", toolType = ToolType.VIEW_FILE, command = name, status = "SUCCESS",
                    images = listOfNotNull(image), filePath = path, interactionType = "codex")
            }
            "imageGeneration" -> ToolCall(id = id, name = "image_generation", toolType = ToolType.GENERATE_IMAGE,
                command = j.str("revisedPrompt") ?: "Generate an image",
                status = if (j.o("failure") != null) "FAILED" else status(j.str("status")),
                output = j.str("savedPath").orEmpty(), interactionType = "codex")
            "collabToolCall", "collabAgentToolCall", "subAgentActivity" -> ToolCall(
                id = id, name = j.str("tool") ?: "subagent", toolType = ToolType.UNKNOWN,
                command = j.str("prompt")?.take(80) ?: j.str("agentPath") ?: j.str("tool") ?: "Sub-agent",
                status = status(j.str("status")), output = j.str("agentStatus") ?: j.o("agentStatus")?.str("message").orEmpty(),
                linkedConversationId = j.str("newThreadId") ?: j.str("receiverThreadId"),
                interactionType = "codex")
            PLAN_TYPE -> {
                val plan = t.plan ?: return null
                val done = plan.count { it.second == "completed" }
                ToolCall(id = id, name = "update_plan", toolType = ToolType.UNKNOWN, command = "Plan ($done/${plan.size} done)",
                    status = if (turnRunning && done < plan.size) "RUNNING" else "SUCCESS",
                    output = plan.joinToString("\n") { (step, st) -> "${when (st) { "completed" -> "☑"; "inProgress" -> "◐"; else -> "☐" }} $step" },
                    interactionType = "codex")
            }
            else -> null
        }
    }

    private fun toolResultText(content: JsonArray?): String = content.orEmpty().mapNotNull { value ->
        val part = value.obj() ?: return@mapNotNull null
        when (part.str("type")) {
            "text", "inputText", "outputText", "input_text", "output_text" -> part.str("text")
            "resource", "resource_link" -> part.o("resource").str("text")
                ?: part.o("resource").str("uri") ?: part.str("uri")
            else -> null
        }
    }.joinToString("\n")

    /**
     * The attachment made for a content item, kept: the newest reply is made again on every streaming update and
     * cutting the base64 payload out of its data uri again would copy the whole picture each time.
     */
    private val imageMemo = java.util.IdentityHashMap<JsonObject, ChatAttachment>()

    private fun toolResultImages(content: JsonArray?, id: String): List<ChatAttachment> =
        content.orEmpty().mapIndexedNotNull { index, value ->
            val part = value.obj() ?: return@mapIndexedNotNull null
            val url = when (part.str("type")) {
                "image" -> {
                    val mime = part.str("mimeType")?.takeIf { it.startsWith("image/") } ?: return@mapIndexedNotNull null
                    val data = part.str("data") ?: return@mapIndexedNotNull null
                    "data:$mime;base64,$data"
                }
                "inputImage", "outputImage", "input_image", "output_image" -> part.str("imageUrl") ?: part.str("image_url")
                else -> null
            } ?: return@mapIndexedNotNull null
            if (!url.startsWith("data:image/") || !url.contains(";base64,")) return@mapIndexedNotNull null
            val imageId = "${id}_image_$index"
            val cached = synchronized(imageMemo) { imageMemo[part]?.takeIf { it.id == imageId } }
            if (cached != null) return@mapIndexedNotNull cached
            val made = ai.antigem.data.media.InlineMediaStore.stored(ChatAttachment(
                id = imageId, name = "Image ${index + 1}", path = "", isImage = true,
                mimeType = url.substringAfter("data:").substringBefore(';'), base64 = url.substringAfter(";base64,")
            ))
            synchronized(imageMemo) {
                if (imageMemo.size >= 32) imageMemo.clear()
                imageMemo[part] = made
            }
            made
        }

    /** The questions of an async question message, normalized (title/question, options as strings or objects). */
    private fun questionsOf(o: JsonObject): List<AsyncQuestion> = o.a("questions").orEmpty().mapIndexedNotNull { _, el ->
        val q = el.obj() ?: return@mapIndexedNotNull null
        val title = q.str("title") ?: q.str("question") ?: q.str("header") ?: return@mapIndexedNotNull null
        val options = q.a("options").orEmpty().mapIndexedNotNull { _, opt ->
            when (opt) {
                is JsonPrimitive -> opt.contentOrNull?.takeIf { it.isNotBlank() }?.let { ChoiceOption(id = it, label = it) }
                is JsonObject -> (opt.str("label") ?: opt.str("title") ?: opt.str("value"))?.takeIf { it.isNotBlank() }?.let { label ->
                    ChoiceOption(id = opt.str("id") ?: label, label = label, description = opt.str("description"))
                }
                else -> null
            }
        }
        AsyncQuestion(title, options, q.str("multiSelect") == "true" || q.str("multi_select") == "true")
    }

    private fun asyncQuestionnaireOf(questions: List<AsyncQuestion>): ChoiceQuestionnaire? {
        if (questions.isEmpty()) return null
        return ChoiceQuestionnaire(
            title = L.agent.codexTranscript.codexHasAQuestion,
            questions = questions.mapIndexed { i, q ->
                ChoiceQuestion(
                    id = "q${i + 1}",
                    prompt = q.title,
                    options = q.options,
                    isMultiSelect = q.multiSelect,
                    allowCustomAnswer = q.options.isEmpty()
                )
            },
            allowCustomNote = false
        )
    }

    /**
     * The message text without the plain-text question Codex adds for clients that cannot draw a card (the card shows
     * it): real prose before it is kept, a message that is only that fallback becomes empty.
     */
    private fun visibleQuestionText(text: String, questions: List<AsyncQuestion>): String {
        val t = text.trim()
        if (t.isEmpty()) return ""
        // longest first: the full title + options block must be tried before the bare title
        for (candidate in questionFallbacks(questions).sortedByDescending { it.trim().length }) {
            val c = candidate.trim()
            if (c.isEmpty()) continue
            if (t == c) return ""
            if (t.endsWith(c)) {
                val rest = t.dropLast(c.length).trim()
                if (rest.isNotEmpty()) return rest
            }
            if (t.startsWith(c)) {
                val rest = t.drop(c.length).trim()
                if (rest.isNotEmpty()) return rest
            }
        }
        return t
    }

    /** The text Codex writes for an async question when it draws no card, in the shapes it has used. */
    private fun questionFallbacks(questions: List<AsyncQuestion>): List<String> {
        val out = mutableListOf<String>()
        if (questions.size == 1) {
            val q = questions.first()
            out.add(q.title)
            if (q.options.isNotEmpty()) {
                val labels = q.options.map { it.label }
                out.add(q.title + "\n" + labels.joinToString("\n") { "- $it" })
                out.add(q.title + "\n\n" + labels.joinToString("\n") { "- $it" })
                out.add(q.title + "\n" + labels.joinToString("\n") { "• $it" })
                out.add(q.title + "\n" + labels.mapIndexed { i, o -> "${i + 1}. $o" }.joinToString("\n"))
            }
        } else {
            out.add(questions.joinToString("\n\n") { q ->
                q.title + if (q.options.isEmpty()) "" else "\n" + q.options.joinToString("\n") { "- ${it.label}" }
            })
            out.add(questions.joinToString("\n") { it.title })
        }
        return out
    }

    /**
     * Whether an async question still waits for an answer: no user message came after it (a follow-up prompt or a
     * steer), and it was not answered or cancelled in this session.
     */
    private fun isQuestionActive(item: Item): Boolean {
        if (item.id in dismissedQuestions) return false
        var after = false
        for (turn in turns.values) for (i in turn.items.values) {
            if (!after) {
                if (i === item) after = true
                continue
            }
            if (i.type == "userMessage") return false
        }
        return after
    }

    private fun questionnaireOf(q: Question): ChoiceQuestionnaire? {
        val questions = q.questions.mapNotNull { o ->
            val qid = o.str("id") ?: return@mapNotNull null
            val opts = o.a("options").orEmpty().mapNotNull { it.obj() }
            ChoiceQuestion(
                id = qid,
                prompt = o.str("question") ?: o.str("header") ?: qid,
                description = o.str("header")?.takeIf { it != o.str("question") },
                options = opts.mapNotNull { op -> op.str("label")?.let { ChoiceOption(id = it, label = it, description = op.str("description")) } },
                allowCustomAnswer = o["isOther"]?.toString() == "true" || opts.isEmpty()
            )
        }
        if (questions.isEmpty()) return null
        return ChoiceQuestionnaire(title = L.agent.codexTranscript.codexHasAQuestion, questions = questions, allowCustomNote = false)
    }

    companion object {
        private const val MAX_OUTPUT = 200_000
        private const val PLAN_TYPE = "__plan"
        private val USAGE_KEYS = listOf("totalTokens", "inputTokens", "cachedInputTokens", "cacheWriteInputTokens", "outputTokens", "reasoningOutputTokens")
        private val UNSAFE_ID = Regex("[^A-Za-z0-9_-]")

        /** Ids as the chat renderer's markers accept them. */
        fun safeId(raw: String): String = raw.replace(UNSAFE_ID, "_")

        fun questionToolId(key: String) = "codexq_" + safeId(key)

        /** The card id of an async question (the agent message item carrying it). */
        fun asyncQuestionToolId(itemId: String) = "codexaq_" + safeId(itemId)

        fun isAsyncQuestionToolId(id: String) = id.startsWith("codexaq_")

        private fun planKey(turnId: String) = "plan_$turnId"

        /** `/bin/bash -lc "cmd"` → `cmd`. */
        fun unwrapShell(command: String): String {
            val m = Regex("^\\S*(?:ba|z)?sh\\s+-l?c\\s+(['\"])(.*)\\1\\s*$", RegexOption.DOT_MATCHES_ALL).find(command.trim())
            return m?.groupValues?.get(2) ?: command
        }

        /** One file change as the edit card shows it: added lines "+", removed "-", hunks "@@ … @@". */
        fun diffOf(change: JsonObject): String {
            val diff = change.str("diff").orEmpty()
            return when (change.o("kind").str("type")) {
                "add" -> diff.trimEnd('\n').lines().joinToString("\n") { "+$it" }
                "delete" -> diff.trimEnd('\n').lines().joinToString("\n") { "-$it" }
                else -> diff.lines().filterNot { it.startsWith("--- ") || it.startsWith("+++ ") || it.startsWith("diff --git") || it.startsWith("index ") }
                    .joinToString("\n").trimEnd('\n')
            }
        }

        fun errorTitle(e: JsonObject): String {
            val info = e["codexErrorInfo"]
            val kind = (info as? JsonPrimitive)?.contentOrNull ?: (info as? JsonObject)?.keys?.firstOrNull().orEmpty()
            return when (kind) {
                "usageLimitExceeded" -> L.agent.codexTranscript.usageLimitReached
                "unauthorized" -> L.agent.codexTranscript.notSignedInToCodex
                "contextWindowExceeded" -> L.agent.codexTranscript.theConversationIsTooLong
                "rateLimitExceeded", "serverOverloaded" -> L.agent.codexTranscript.codexIsBusy
                "modelNotFound" -> L.agent.codexTranscript.modelNotAvailable
                "sandboxError" -> L.agent.codexTranscript.sandboxError
                "httpConnectionFailed", "responseStreamConnectionFailed", "responseStreamDisconnected" -> L.agent.codexTranscript.connectionProblem
                else -> L.agent.codexTranscript.codexError
            }
        }

        fun errorMarker(title: String, message: String, details: String?): String {
            val err = buildJsonObject {
                put("title", title)
                put("userMessage", message)
                put("shortError", message)
                put("fullError", details.orEmpty())
            }
            return "<!-- error -->\n${CodexJson.encodeToString(JsonObject.serializer(), err)}\n<!-- /error -->"
        }
    }
}

/** Key of an image part of a user message whose data URL was kept as a file (its `file://` uri). */
private const val STORED_IMAGE_KEY = "antigemStoredFile"
