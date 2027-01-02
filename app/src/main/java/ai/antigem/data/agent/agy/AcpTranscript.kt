package ai.antigem.data.agent.agy

import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.str
import ai.antigem.domain.model.*
import ai.antigem.i18n.L
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*

@Serializable
internal data class AcpEvent(val seq: Long, val kind: String, val data: JsonElement, val historyBefore: Int? = null)

@Serializable
internal data class AcpPage(
    val success: Boolean,
    val error: String? = null,
    val events: List<AcpEvent> = emptyList(),
    val next: Long = 0,
    val more: Boolean = false,
    val reset: Boolean = false,
    val truncated: Boolean = false,
    val busy: Boolean = false,
    val stopReason: String = "",
    val lastError: String = "",
    val permissions: List<AgyRemotePermission> = emptyList()
)

internal fun decodeAcpPage(body: String) = DshJson.decodeFromString<AcpPage>(body).also {
    check(it.success) { it.error ?: "AGY event request failed" }
}

internal fun acpAttachments(files: List<ChatAttachment>) = buildJsonArray {
    for (file in files) addJsonObject {
        val mime = file.mimeType?.takeIf { it.isNotBlank() } ?: when {
            file.isImage -> "image/jpeg"
            file.isAudio -> "audio/mpeg"
            else -> "application/octet-stream"
        }
        val uri = file.url ?: ai.antigem.data.remote.HostFileUri.of(file.path.ifBlank { "/${file.name}" })
        val data = file.base64?.takeIf { it.isNotBlank() } ?: if (file.reference || file.url != null) null else {
            val source = java.io.File(file.localUri?.takeIf { it.startsWith("file://") }?.removePrefix("file://") ?: file.path)
            require(source.isFile && source.length() in 1..17_000_000L) { "Unavailable or oversized attachment: ${file.name}" }
            android.util.Base64.encodeToString(source.readBytes(), android.util.Base64.NO_WRAP)
        }
        when {
            data == null -> {
                put("type", "resource_link")
                put("uri", uri)
                put("name", file.name)
            }
            mime.startsWith("image/") || mime.startsWith("audio/") -> {
                put("type", mime.substringBefore('/'))
                put("mimeType", mime)
                put("data", data)
            }
            else -> {
                put("type", "resource")
                putJsonObject("resource") {
                    put("uri", uri)
                    put("mimeType", mime)
                    put("blob", data)
                }
            }
        }
    }
}

private fun JsonObject.attachment(): ChatAttachment? {
    val type = str("type")
    if (type !in listOf("image", "audio", "resource", "resource_link")) return null
    val source = this["resource"] as? JsonObject ?: this
    val uri = source.str("uri").orEmpty()
    return ChatAttachment(name = str("name") ?: uri.substringAfterLast('/').ifBlank { type.orEmpty() },
        path = uri, isImage = type == "image", isAudio = type == "audio",
        mimeType = source.str("mimeType"), base64 = source.str("data") ?: source.str("blob"),
        reference = type == "resource_link")
}

private fun JsonObject.acpUsage(): TokenUsage? {
    val meta = this["_meta"] as? JsonObject
    val agy = meta?.get("antigravity") as? JsonObject
    val turn = agy?.get("turnUsage") as? JsonObject ?: return null
    fun count(key: String) = (turn[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
    // Context used/size are not reply counts. Thinking is already included in output.
    val input = count("inputTokens") ?: return null
    val output = count("outputTokens") ?: return null
    return TokenUsage(
        promptTokens = input, outputTokens = output,
        cachedTokens = count("cachedReadTokens") ?: 0,
        cacheCreationTokens = count("cachedWriteTokens") ?: 0,
        reasoningTokens = count("thoughtTokens") ?: 0,
        totalTokens = count("totalTokens") ?: 0,
        isAcpTurn = true
    )
}

/**
 * ACP `session/load` replays conversation chunks without per-turn `turnUsage`.
 * Restore previously observed [TokenUsage] onto replayed assistant text rows that lack usage,
 * without overwriting any live usage reported by ACP.
 */
internal fun preserveAcpTokenUsage(
    previous: List<ChatMessage>,
    incoming: List<ChatMessage>
): List<ChatMessage> {
    if (previous.isEmpty() || incoming.isEmpty()) return incoming
    val byText = HashMap<String, ArrayDeque<TokenUsage>>()
    for (m in previous) {
        val usage = m.tokenUsage ?: continue
        if (m.role != MessageRole.ASSISTANT || m.content.isBlank()) continue
        byText.getOrPut(m.content.trim()) { ArrayDeque() }.addLast(usage)
    }
    if (byText.isEmpty()) return incoming
    var changed = false
    val merged = incoming.map { m ->
        if (m.role != MessageRole.ASSISTANT || m.content.isBlank() || m.tokenUsage != null) {
            m
        } else {
            val queue = byText[m.content.trim()]
            val saved = if (queue != null && queue.isNotEmpty()) queue.removeFirst() else null
            if (saved != null) {
                changed = true
                m.copy(tokenUsage = saved)
            } else m
        }
    }
    return if (changed) merged else incoming
}

private fun isCompactCommand(text: String, hasAttachments: Boolean) =
    !hasAttachments && text.trim().equals("/compact", ignoreCase = true)

internal class AcpTranscript(private val id: String) {
    private val rows = mutableListOf<ChatMessage>()
    private val tools = mutableMapOf<String, Int>()
    private val edits = mutableMapOf<Int, LinkedHashMap<String, JsonObject>>()
    private val outputs = mutableMapOf<Int, String>()
    private val raw = mutableMapOf<Int, MutableList<JsonElement>>()
    private val beforeFirstMessage = mutableListOf<JsonElement>()
    private val dirty = mutableSetOf<Int>()
    private var boundary = true
    private var reply: Int? = null
    private var snapshot: TokenUsage? = null

    private fun clearTurn() {
        reply = null
        snapshot = null
    }

    var historyBefore: Int? = null
        private set
    var next = 0L
        private set

    fun applyPage(page: AcpPage) {
        if (page.reset) {
            clearTurn()
            rows.clear()
            tools.clear()
            edits.clear()
            outputs.clear()
            raw.clear()
            dirty.clear()
            beforeFirstMessage.clear()
            boundary = true
            next = 0
        }
        if (next == 0L) historyBefore = page.events.firstOrNull()?.historyBefore
        for (event in page.events) {
            if (event.seq <= next) continue
            when (event.kind) {
                "prompt" -> {
                    val blocks = (event.data as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    val text = blocks.joinToString("") { it.str("text").orEmpty() }
                    val attachments = blocks.mapNotNull { it.attachment() }
                    if (isCompactCommand(text, attachments.isNotEmpty())) {
                        val i = row(event, MessageRole.SUMMARY, true)
                        val compacted = L.agent.codexTranscript.theConversationWasCompacted
                        rows[i] = rows[i].copy(content = compacted, contextSummary = compacted)
                    } else {
                        val i = row(event, MessageRole.USER, true)
                        rows[i] = rows[i].copy(content = text, attachments = attachments)
                    }
                }
                "update" -> update(event, event.data as? JsonObject ?: continue)
                "exit", "error", "done" -> {
                    clearTurn()
                    boundary = true
                }
            }
        }
        next = page.next
    }

    private fun row(event: AcpEvent, role: MessageRole, separate: Boolean = false): Int {
        if (boundary || separate || rows.lastOrNull()?.role != role || rows.last().toolCalls.isNotEmpty()) {
            if (role == MessageRole.USER || role == MessageRole.SUMMARY) clearTurn()
            if (rows.isEmpty() && beforeFirstMessage.isNotEmpty()) {
                raw[0] = beforeFirstMessage.toMutableList()
                beforeFirstMessage.clear()
                dirty.add(0)
            }
            rows += ChatMessage(id = "agy-$id-${event.seq}", conversationId = id, role = role,
                content = "", stepIndex = rows.size)
        }
        boundary = false
        return rows.lastIndex
    }

    private fun update(event: AcpEvent, u: JsonObject) {
        val kind = u.str("sessionUpdate")
        val block = u["content"] as? JsonObject
        val text = block.str("text").orEmpty()
        val i = when (kind) {
            "tool_call", "tool_call_update" -> tools.getOrPut(u.str("toolCallId") ?: event.seq.toString()) {
                row(event, MessageRole.ASSISTANT, true)
            }
            "user_message_chunk" -> row(event, MessageRole.USER)
            "agent_message_chunk", "agent_thought_chunk" -> row(event, MessageRole.ASSISTANT,
                kind == "agent_thought_chunk" && !rows.lastOrNull()?.content.isNullOrEmpty())
            else -> rows.lastIndex
        }
        if (i < 0) {
            beforeFirstMessage.add(u)
            return
        }
        dirty.add(i)
        val old = rows[i]
        raw.getOrPut(i) { mutableListOf() }.add(u)
        // Each snapshot replaces the last one. Only text rows have a reply footer.
        if (kind == "usage_update" && !boundary) {
            u.acpUsage()?.let { usage ->
                snapshot = usage
                reply?.let { index -> rows[index] = rows[index].copy(tokenUsage = usage) }
            }
            return
        }
        if (kind == "agent_message_chunk" && text.isNotEmpty() && reply != i) {
            reply?.let { index -> rows[index] = rows[index].copy(tokenUsage = null) }
            reply = i
        }
        rows[i] = when (kind) {
            "tool_call", "tool_call_update" -> old.copy(toolCalls = tool(u, old, i))
            "agent_thought_chunk" -> old.copy(thoughtText = old.thoughtText.orEmpty() + text)
            "agent_message_chunk", "user_message_chunk" -> old.copy(content = old.content + text,
                tokenUsage = if (reply == i) snapshot else old.tokenUsage,
                attachments = old.attachments + listOfNotNull(block?.attachment()))
            else -> old
        }
    }

    private fun tool(u: JsonObject, row: ChatMessage, index: Int): List<ToolCall> {
        val prev = row.toolCalls.firstOrNull()
        val parts = (u["content"] as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
        val location = (u["locations"] as? JsonArray)?.firstOrNull() as? JsonObject
        val path = location.str("path") ?: prev?.filePath
        val input = u["rawInput"] as? JsonObject
        val files = edits.getOrPut(index) { linkedMapOf() }
        val (diffs, other) = parts.partition { it.str("type") == "diff" }
        diffs.forEachIndexed { n, part ->
            files[part.str("path") ?: "#$n"] = part
        }
        val textOut = other.joinToString("\n") { part ->
            (part["content"] as? JsonObject).str("text") ?: part.str("text").orEmpty()
        }.trim()
        val rawOut = when (val r = u["rawOutput"]) {
            is JsonPrimitive -> if (r.isString) r.content else r.toString()
            null -> ""
            else -> r.toString()
        }.trim()
        val partAttachments = parts.mapNotNull { (it["content"] as? JsonObject)?.attachment() }
        val resourceUri = partAttachments.firstOrNull { !it.isImage && it.path.isNotBlank() }?.path.orEmpty()
        textOut.ifBlank { rawOut }.ifBlank { resourceUri }.takeIf { it.isNotBlank() }?.let { outputs[index] = it }

        val kind = u.str("kind")
        val title = u.str("title").orEmpty().trim()
        val isMcpTitle = title.startsWith("MCP Tool ", ignoreCase = true) || title.equals("MCP Tool", ignoreCase = true)
        val mcpName = if (isMcpTitle) title.drop("MCP Tool".length).trim().ifBlank { "mcp_tool" } else null
        val cleanTitle = when {
            mcpName != null -> if (input != null && input.isNotEmpty()) "$mcpName\n$input" else mcpName
            kind in listOf("read", "edit", "delete", "move") && title.startsWith("File ") -> title.removePrefix("File ").trim()
            kind == "other" && title.startsWith("Run ") -> title.removePrefix("Run ").trim()
            else -> title
        }.takeIf { it.isNotBlank() }
        val toolName = when {
            mcpName != null -> mcpName
            kind == "other" && title.startsWith("Run ") -> title.removePrefix("Run ").trim().ifBlank { "other" }
            else -> kind ?: prev?.name ?: "tool"
        }
        val toolType = when {
            isMcpTitle -> ToolType.MCP
            kind in listOf("edit", "delete", "move") -> ToolType.EDIT_FILE
            kind == "execute" -> ToolType.BASH
            kind in listOf("read", "search") -> ToolType.VIEW_FILE
            kind == "fetch" -> ToolType.READ_URL
            else -> prev?.toolType ?: ToolType.UNKNOWN
        }
        val realImages = partAttachments.filter { it.isImage || it.mimeType?.startsWith("image/", ignoreCase = true) == true }
        val base = ToolCall(id = u.str("toolCallId") ?: row.id, name = toolName,
            command = input.str("command") ?: cleanTitle ?: prev?.command ?: path ?: "Tool",
            toolType = toolType,
            status = when (u.str("status")) {
                "completed" -> "SUCCESS"
                "failed" -> "FAILED"
                "pending", "in_progress" -> "RUNNING"
                else -> prev?.status ?: "RUNNING"
            },
            stepIndex = index, filePath = path,
            output = outputs[index].orEmpty(),
            images = realImages.ifEmpty { prev?.images.orEmpty() })
        if (files.isEmpty()) return listOf(base)
        val cards = files.values.mapIndexed { n, diff ->
            val patch = listOfNotNull(
                diff.str("oldText")?.trimEnd('\n')?.lines()?.joinToString("\n") { "-$it" },
                diff.str("newText")?.trimEnd('\n')?.lines()?.joinToString("\n") { "+$it" }
            ).joinToString("\n")
            base.copy(id = if (n == 0) base.id else "${base.id}:diff:$n", toolType = ToolType.EDIT_FILE,
                filePath = diff.str("path") ?: path, createdFile = diff.str("oldText") == null,
                output = patch, images = if (n == 0) base.images else emptyList())
        }
        if (base.output.isBlank()) return cards
        return cards + base.copy(id = "${base.id}:output", toolType = ToolType.UNKNOWN,
            filePath = null, images = emptyList())
    }

    fun messages(busy: Boolean): List<ChatMessage> {
        for (i in dirty) rows[i] = rows[i].copy(rawPayload = raw[i]?.let { JsonArray(it).toString() })
        dirty.clear()
        val compacted = L.agent.codexTranscript.theConversationWasCompacted
        return rows.mapIndexed { i, row ->
            when {
                row.role == MessageRole.USER && isCompactCommand(row.content, row.attachments.isNotEmpty()) ->
                    row.copy(role = MessageRole.SUMMARY, content = compacted, contextSummary = compacted)
                busy && i == rows.lastIndex && row.role == MessageRole.ASSISTANT -> row.copy(isStreaming = true)
                else -> row
            }
        }
    }
}

/** The bridge counts complete text rows. Older bridges need a unique user turn. */
internal fun restoreAcpHistory(id: String, history: List<AgyRemoteMessage>, tail: List<ChatMessage>,
                              historyBefore: Int? = null): List<ChatMessage> {
    val count = if (historyBefore != null) {
        if (historyBefore !in 0..history.size) return tail
        historyBefore
    } else {
        val anchor = tail.indexOfFirst { it.role == MessageRole.USER && it.content.isNotBlank() }
        if (anchor != 0 && tail.isNotEmpty()) return tail
        if (anchor < 0) history.size else history.indices.singleOrNull {
            history[it].role == "user" && history[it].text == tail[anchor].content
        } ?: return tail
    }
    val compacted = L.agent.codexTranscript.theConversationWasCompacted
    return history.take(count).mapIndexed { i, msg ->
        if (msg.role == "user" && isCompactCommand(msg.text, false)) {
            ChatMessage(id = "agy-$id-history-$i", conversationId = id, content = compacted,
                contextSummary = compacted, createdAt = msg.time, role = MessageRole.SUMMARY)
        } else {
            ChatMessage(id = "agy-$id-history-$i", conversationId = id, content = msg.text,
                createdAt = msg.time, role = if (msg.role == "user") MessageRole.USER else MessageRole.ASSISTANT)
        }
    } + tail
}
