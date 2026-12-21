package ai.antigem.data.agent.fx

import ai.antigem.data.agent.a
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.remote.HostFileUri
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.ChoiceOption
import ai.antigem.domain.model.ChoiceQuestion
import ai.antigem.domain.model.ChoiceQuestionnaire
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/**
 * One fx chat (an ACP session) as the app shows it. Both a live turn and the history `session/load` replays
 * arrive as the same `session/update` notifications, so they are folded in the same way: user chunks open a user
 * message, agent chunks / thoughts / tool calls extend the assistant message that follows, and a tool call is
 * updated in place by its id.
 *
 * Not thread safe: the backend touches one transcript from its event handler only.
 */
class FxTranscript(var conversationId: String = "") {
    private class Entry(val id: String, val role: MessageRole, val at: Long, val local: Boolean = false) {
        val text = StringBuilder()
        val thought = StringBuilder()
        val tools = LinkedHashMap<String, ToolCall>()
        val attachments = ArrayList<ChatAttachment>()
        var streaming = true
        /** Leading startup notices not sorted yet: a line can arrive in pieces across chunks. */
        val pending = StringBuilder()
        var sawDiagnostic = false
        var diagnosticsDone = false

        // the message made last time (see toMessage): made again only after a change touched this entry
        var version = 0
        var cached: ChatMessage? = null
        var cachedVersion = -1
        fun touch() {
            version++
        }
    }

    private val entries = ArrayList<Entry>()

    /** Clears it for [conversationId] (a history replay starts). */
    fun reset(conversationId: String) {
        this.conversationId = conversationId
        entries.clear()
    }

    /** The chat got its ACP id (a fresh chat's first message): the messages follow it. */
    fun retag(conversationId: String) {
        if (this.conversationId == conversationId) return
        this.conversationId = conversationId
        // every message carries the conversation id: the ones made before it are stale
        entries.forEach { it.touch() }
    }

    /** Nothing is streaming any more (the turn ended, was stopped or the connection closed). */
    fun finishTurn() {
        entries.lastOrNull { it.role == MessageRole.ASSISTANT }?.let {
            flushPending(it)
            it.streaming = false
            it.touch()
        }
    }

    /** The prompt the app sent: ACP does not echo it live, so it is added here (history replay brings its own). */
    fun onLocalUser(text: String, attachments: List<ChatAttachment>) {
        val entry = Entry("fxu_" + UUID.randomUUID(), MessageRole.USER, System.currentTimeMillis(), local = true)
        entry.text.append(text)
        entry.attachments.addAll(attachments)
        entry.streaming = false
        entry.touch()
        // a reply that follows is a new message
        entries.lastOrNull { it.role == MessageRole.ASSISTANT }?.let {
            flushPending(it)
            it.streaming = false
            it.touch()
        }
        entries.add(entry)
    }

    fun onUserChunk(messageId: String?, content: JsonObject?) {
        val entry = entries.lastOrNull()?.takeIf {
            it.role == MessageRole.USER && it.streaming && (messageId == null || it.id == messageId)
        } ?: Entry(messageId ?: "fxu_" + UUID.randomUUID(), MessageRole.USER, System.currentTimeMillis()).also {
            entries.lastOrNull { e -> e.role == MessageRole.ASSISTANT }?.let { prev ->
                flushPending(prev)
                prev.streaming = false
                prev.touch()
            }
            entries.add(it)
        }
        appendContent(entry, content)
    }

    fun onAgentChunk(content: JsonObject?) {
        val last = entries.lastOrNull()
        val entry = last?.takeIf { it.role == MessageRole.ASSISTANT && it.streaming }
            ?: Entry("fxa_" + UUID.randomUUID(), MessageRole.ASSISTANT, System.currentTimeMillis()).also { entries.add(it) }
        if (content != null && content.str("type") == "text") {
            appendAgentText(entry, content.str("text").orEmpty())
        } else {
            // anything that is not text is real content: what was held back ends here
            flushPending(entry)
            appendContent(entry, content)
        }
    }

    fun onThoughtChunk(content: JsonObject?) {
        val entry = assistant()
        when (content.str("type")) {
            "text" -> entry.thought.append(content.str("text").orEmpty())
            else -> content.str("text")?.let { entry.thought.append(it) }
        }
        entry.touch()
    }

    /** `tool_call`: a new card (or the same id sent again with more fields). */
    fun onToolCall(update: JsonObject) {
        val entry = assistant()
        val id = update.str("toolCallId") ?: "fxt_" + UUID.randomUUID()
        entry.tools[id] = mergeTool(entry.tools[id], update)
        entry.touch()
        entry.marker(id)
    }

    /** `tool_call_update`: status, output, locations of a card already shown. */
    fun onToolCallUpdate(update: JsonObject) {
        val id = update.str("toolCallId") ?: return
        for (entry in entries) {
            val existing = entry.tools[id] ?: continue
            entry.tools[id] = mergeTool(existing, update)
            entry.touch()
            return
        }
        // an update for a call whose tool_call was not shown (an old history page): keep it as its own card
        val entry = assistant()
        entry.tools[id] = mergeTool(null, update)
        entry.touch()
        entry.marker(id)
    }

    /** A plan fx wrote: one card listing its steps. */
    fun onPlan(update: JsonObject) {
        val lines = update.a("entries").orEmpty().mapNotNull { it.obj() }.map { e ->
            val status = e.str("status")?.takeIf { it.isNotBlank() }?.let { "[$it] " }.orEmpty()
            status + e.str("content").orEmpty()
        }.filter { it.isNotBlank() }
        if (lines.isEmpty()) return
        val entry = assistant()
        entry.tools["plan"] = ToolCall(id = "plan", name = "plan", toolType = ToolType.UNKNOWN,
            command = "Plan", status = "SUCCESS", output = lines.joinToString("\n"))
        entry.touch()
        entry.marker("plan")
    }

    /**
     * A permission fx waits on, as a card with one question whose options are fx's own (their ids are answered
     * back unchanged). Returns the card's tool call id.
     */
    fun addPermissionCard(requestKey: String, title: String, toolName: String, toolType: ToolType,
                          options: List<ChoiceOption>, command: String, filePath: String?): String {
        val cardId = permissionCardId(requestKey)
        val entry = assistant()
        val questionnaire = ChoiceQuestionnaire(
            title = title.ifBlank { "Permission needed" },
            questions = listOf(
                ChoiceQuestion(
                    id = "permission",
                    prompt = title.ifBlank { "Allow this action?" },
                    isMultiSelect = false,
                    options = options,
                    allowCustomAnswer = false
                )
            ),
            allowCustomNote = false
        )
        entry.tools[cardId] = ToolCall(
            id = cardId,
            name = toolName.ifBlank { "permission" },
            toolType = toolType,
            command = command.ifBlank { title },
            status = "AWAITING_CHOICE",
            interactionType = "fx",
            questionnaire = questionnaire,
            filePath = filePath
        )
        entry.touch()
        entry.marker(cardId)
        return cardId
    }

    /** The permission was answered: the card shows what was picked (or that it was cancelled). */
    fun answerPermissionCard(cardId: String, answer: String, allowed: Boolean) {
        for (entry in entries) {
            val card = entry.tools[cardId] ?: continue
            val prompt = card.questionnaire?.questions?.firstOrNull()?.prompt ?: card.command
            val quoted = "\"" + prompt.replace("\\", "\\\\").replace("\"", "\\\"") + "\"=\"" +
                answer.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
            entry.tools[cardId] = card.copy(
                // SUCCESS closes the form for both answers: the card's output says which one it was
                status = "SUCCESS",
                output = quoted,
                permission = if (allowed) "Allowed" else "Declined"
            )
            entry.touch()
            return
        }
    }

    /** An error the chat shows as the assistant's message (connection, prompt refused, process gone). */
    fun addError(title: String, detail: String) {
        entries.lastOrNull { it.role == MessageRole.ASSISTANT }?.let {
            flushPending(it)
            it.streaming = false
            it.touch()
        }
        val entry = Entry("fxe_" + UUID.randomUUID(), MessageRole.ASSISTANT, System.currentTimeMillis(), local = true)
        entry.text.append(title)
        if (detail.isNotBlank()) {
            if (entry.text.isNotEmpty()) entry.text.append("\n\n")
            entry.text.append(detail)
        }
        entry.streaming = false
        entry.touch()
        entries.add(entry)
    }

    /** Makes room: keeps the newest [keep] messages when there are more than [max]. */
    fun trimToNewest(max: Int, keep: Int) {
        if (entries.size <= max) return
        val newest = entries.takeLast(keep)
        entries.clear()
        entries.addAll(newest)
    }

    /**
     * The local-only messages at the end (an attempted prompt that never reached fx, its error), removed from
     * here: a history replay would not have them, so the backend puts them back after it.
     */
    fun takeLocalTail(): List<ChatMessage> {
        val taken = ArrayList<ChatMessage>()
        while (entries.isNotEmpty() && entries.last().local) {
            taken.add(0, toMessage(entries.removeAt(entries.lastIndex)))
        }
        return taken
    }

    /** Puts back what [takeLocalTail] took, after a replayed history. */
    fun restoreLocalTail(messages: List<ChatMessage>) {
        for (message in messages) {
            val entry = Entry(message.id, message.role, message.createdAt, local = true).also { entries.add(it) }
            entry.text.append(message.content)
            message.thoughtText?.let { entry.thought.append(it) }
            for (call in message.toolCalls) entry.tools[call.id] = call
            entry.attachments.addAll(message.attachments)
            entry.streaming = false
            entry.touch()
        }
    }

    /**
     * The prompt a retry of [messageId] sends: the message itself when it is a user message, else the user
     * message the reply answered. Null when it is unknown.
     */
    fun retryPromptOf(messageId: String): ChatMessage? {
        val index = entries.indexOfFirst { it.id == messageId }
        if (index < 0) return null
        val target = entries[index]
        if (target.role == MessageRole.USER) return toMessage(target)
        return entries.subList(0, index).lastOrNull { it.role == MessageRole.USER }?.let { toMessage(it) }
    }

    fun toChatMessages(): List<ChatMessage> = entries.map { toMessage(it) }

    private fun toMessage(entry: Entry): ChatMessage {
        entry.cached?.let { if (entry.cachedVersion == entry.version) return it }
        val message = ChatMessage(
            id = entry.id,
            conversationId = conversationId,
            role = entry.role,
            content = entry.text.toString() + entry.pending,
            thoughtText = entry.thought.toString().takeIf { it.isNotBlank() },
            toolCalls = entry.tools.values.toList(),
            isStreaming = entry.streaming && entry.role == MessageRole.ASSISTANT,
            attachments = entry.attachments.toList(),
            createdAt = entry.at
        )
        entry.cached = message
        entry.cachedVersion = entry.version
        return message
    }

    private fun assistant(): Entry = entries.lastOrNull()?.takeIf { it.role == MessageRole.ASSISTANT && it.streaming }
        ?: Entry("fxa_" + UUID.randomUUID(), MessageRole.ASSISTANT, System.currentTimeMillis()).also { entries.add(it) }

    /** The chat UI draws a tool card where its marker is in the message text: one marker per card, in order. */
    private fun Entry.marker(id: String) {
        // a held-back line belongs before the marker, never after it
        flushPending(this)
        val tag = "<!-- tool_call:$id -->"
        if (text.contains(tag)) return
        if (text.isNotEmpty() && !text.endsWith("\n")) text.append('\n')
        text.append(tag).append('\n')
        touch()
    }

    private fun appendContent(entry: Entry, content: JsonObject?) {
        if (content == null) return
        when (content.str("type")) {
            "text" -> entry.text.append(content.str("text").orEmpty())
            "image", "audio", "resource_link", "resource" -> {
                val attachment = attachmentOf(content) ?: return
                entry.attachments.add(attachment)
                if (entry.text.isNotEmpty()) entry.text.append('\n')
                entry.text.append(attachmentLabel(attachment))
            }
            else -> content.str("text")?.let { entry.text.append(it) }
        }
        entry.touch()
    }

    /**
     * fx writes its startup notices into the same agent text stream as the answer. While a reply has not
     * started yet, whole lines are sorted: a diagnostic line goes to the thought block, the blank line after
     * the notices is folded in too, and the first real line ends the interception (everything after it stays
     * in the reply untouched). A line split across chunks waits in [Entry.pending].
     */
    private fun appendAgentText(entry: Entry, chunk: String) {
        if (entry.diagnosticsDone) {
            entry.text.append(chunk)
            entry.touch()
            return
        }
        entry.pending.append(chunk)
        var start = 0
        while (true) {
            val newline = entry.pending.indexOf('\n', start)
            if (newline < 0) break
            val line = entry.pending.substring(start, newline)
            start = newline + 1
            if (isStartupDiagnostic(line)) {
                entry.thought.append(line).append('\n')
                entry.sawDiagnostic = true
                continue
            }
            if (line.isBlank() && entry.sawDiagnostic) {
                entry.thought.append('\n')
                entry.diagnosticsDone = true
                break
            }
            entry.text.append(line).append('\n')
            entry.diagnosticsDone = true
            break
        }
        entry.pending.delete(0, start)
        if (entry.diagnosticsDone) {
            entry.text.append(entry.pending)
            entry.pending.clear()
        }
        entry.touch()
    }

    /** Ends the interception: what is still held goes to the thought block if it is a notice, else the reply. */
    private fun flushPending(entry: Entry) {
        if (entry.pending.isEmpty()) {
            // nothing held, but the reply has started: later notices are not startup ones
            entry.diagnosticsDone = true
            return
        }
        val rest = entry.pending.toString()
        entry.pending.clear()
        if (!entry.diagnosticsDone && isStartupDiagnostic(rest.trimEnd('\n'))) {
            entry.thought.append(rest)
        } else {
            entry.text.append(rest)
        }
        entry.diagnosticsDone = true
        entry.touch()
    }

    /**
     * Only fx's confirmed startup notices, exactly as they lead a line: a reply that merely talks about
     * them (or starts with the bare phrase) is normal assistant text and stays in the reply.
     */
    private fun isStartupDiagnostic(line: String): Boolean =
        line.startsWith("skill discovery warning: candidate \"") ||
            line.startsWith("[context] skill descriptions shortened:")

    private fun attachmentLabel(a: ChatAttachment): String = when {
        a.isImage -> "[image: ${a.name}]"
        a.isAudio -> "[audio: ${a.name}]"
        a.url?.startsWith("file:") == true -> "[file: ${a.path.ifBlank { a.name }}]"
        else -> "[${a.name}]"
    }

    private fun attachmentOf(content: JsonObject): ChatAttachment? {
        val mime = content.str("mimeType").orEmpty()
        val uri = content.str("uri").orEmpty()
        val name = content.str("name")?.takeIf { it.isNotBlank() }
            ?: uri.substringAfterLast('/').takeIf { it.isNotBlank() }
            ?: "attachment"
        val data = content.str("data")
        if (uri.isBlank() && data.isNullOrBlank()) return null
        return ChatAttachment(
            name = name,
            path = uri.takeIf { it.startsWith("file:") }?.let { HostFileUri.toPath(it) }.orEmpty(),
            isImage = content.str("type") == "image" || mime.startsWith("image/"),
            isAudio = content.str("type") == "audio" || mime.startsWith("audio/"),
            mimeType = mime.takeIf { it.isNotBlank() },
            base64 = data,
            url = uri.takeIf { it.isNotBlank() },
            size = content.long("size") ?: 0L
        )
    }

    /** A `tool_call` / `tool_call_update` folded over the card it updates. */
    private fun mergeTool(existing: ToolCall?, update: JsonObject): ToolCall {
        val id = update.str("toolCallId") ?: existing?.id ?: "fxt_" + UUID.randomUUID()
        val kind = update.str("kind").orEmpty()
        val name = update.str("name")?.takeIf { it.isNotBlank() } ?: existing?.name ?: kind.ifBlank { "tool" }
        val rawInput = update.o("rawInput")
        val locations = update.a("locations").orEmpty().mapNotNull { it.obj() }
        val content = toolContent(update.a("content"))
        val rawOutput = update.o("rawOutput")
        val output = content.text.ifBlank { rawOutput?.let { rawText(it) }.orEmpty() }
        val title = update.str("title").orEmpty()
        val command = rawInput?.str("command") ?: rawInput?.str("cmd")
            ?: existing?.command?.takeIf { it.isNotBlank() } ?: title.ifBlank { name }
        val filePath = locations.firstOrNull()?.str("path")
            ?: rawInput?.str("path") ?: rawInput?.str("file_path")
            ?: existing?.filePath
        return ToolCall(
            id = id,
            name = name,
            toolType = existing?.toolType?.takeIf { it != ToolType.UNKNOWN } ?: toolTypeOf(kind, name),
            command = command,
            status = toolStatus(update.str("status")) ?: existing?.status ?: "RUNNING",
            output = if (output.isNotBlank()) output else existing?.output.orEmpty(),
            images = if (content.images.isNotEmpty()) content.images else existing?.images.orEmpty(),
            filePath = filePath,
            permission = existing?.permission
        )
    }

    private class ToolContent(val text: String, val images: List<ChatAttachment>)

    private fun toolContent(items: JsonArray?): ToolContent {
        val text = StringBuilder()
        val images = ArrayList<ChatAttachment>()
        for (element in items.orEmpty()) {
            val item = element.obj() ?: continue
            when (item.str("type")) {
                "content" -> when (val content = item.o("content")) {
                    null -> {}
                    else -> when (content.str("type")) {
                        "text" -> text.append(content.str("text").orEmpty()).append('\n')
                        "image", "audio" -> attachmentOf(content)?.let { images.add(it) }
                        "resource_link" -> text.append("File: ${content.str("name") ?: content.str("uri").orEmpty()}").append('\n')
                        "resource" -> content.o("resource")?.let { r ->
                            text.append(r.str("text") ?: "[file ${r.str("uri").orEmpty()}]").append('\n')
                        }
                        else -> content.str("text")?.let { text.append(it).append('\n') }
                    }
                }
                "diff" -> {
                    val path = item.str("path").orEmpty()
                    text.append("File: ").append(path).append('\n')
                    item.str("newText")?.takeIf { it.isNotBlank() }?.let { text.append(it).append('\n') }
                }
                "terminal" -> text.append("[terminal ").append(item.str("terminalId").orEmpty()).append("]\n")
            }
        }
        return ToolContent(text.toString().trimEnd(), images)
    }

    /** A tool's raw output object: its text fields, else the whole object. */
    private fun rawText(o: JsonObject): String {
        o.str("text")?.let { return it }
        o.str("output")?.let { return it }
        o.str("content")?.let { return it }
        return o.toString()
    }

    private fun toolStatus(status: String?): String? = when (status?.trim()?.lowercase()) {
        "pending", "in_progress", "running" -> "RUNNING"
        "completed", "complete", "succeeded" -> "SUCCESS"
        "failed", "error" -> "FAILED"
        "cancelled", "canceled" -> "TERMINATED"
        else -> null
    }

    private fun toolTypeOf(kind: String, name: String): ToolType {
        val n = name.lowercase()
        return when {
            kind == "execute" || n.contains("shell") || n.contains("bash") || n.contains("terminal") || n.contains("exec") -> ToolType.BASH
            kind == "read" || n.startsWith("read") || n.contains("view") -> ToolType.VIEW_FILE
            kind == "edit" || n.contains("edit") || n.contains("write") || n.contains("patch") -> ToolType.EDIT_FILE
            kind == "search" || n.contains("grep") -> ToolType.GREP_SEARCH
            n.contains("glob") || n.contains("find") -> ToolType.FIND
            n.contains("web") || n.contains("search_web") -> ToolType.SEARCH_WEB
            kind == "fetch" || n.contains("fetch") || n.contains("url") -> ToolType.READ_URL
            n.contains("image") -> ToolType.GENERATE_IMAGE
            n.contains("question") || n.contains("ask") -> ToolType.ASK_CHOICE
            kind == "think" -> ToolType.UNKNOWN
            else -> ToolType.UNKNOWN
        }
    }

    companion object {
        /** The chat's card id for one ACP permission request (the backend answers by it). */
        fun permissionCardId(requestKey: String): String =
            "fxp_" + requestKey.replace(Regex("[^A-Za-z0-9_-]"), "_")

        /** One ACP permission option as a questionnaire choice (its id is the ACP optionId). */
        fun choiceOf(optionId: String, name: String, description: String? = null): ChoiceOption =
            ChoiceOption(id = optionId, label = name, description = description)
    }
}
