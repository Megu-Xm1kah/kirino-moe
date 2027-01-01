package ai.antigem.data.agent.agy

import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.str
import ai.antigem.domain.model.*
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.*

@Serializable
internal data class AcpEvent(val seq: Long, val kind: String, val data: JsonElement)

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

internal class AcpTranscript(private val id: String) {
    private val rows = mutableListOf<ChatMessage>()
    private val tools = mutableMapOf<String, Int>()
    private val edits = mutableMapOf<Int, LinkedHashMap<String, JsonObject>>()
    private val outputs = mutableMapOf<Int, String>()
    private val raw = mutableMapOf<Int, MutableList<JsonElement>>()
    private val beforeFirstMessage = mutableListOf<JsonElement>()
    private val dirty = mutableSetOf<Int>()
    private var boundary = true
    var next = 0L
        private set

    fun applyPage(page: AcpPage) {
        if (page.reset) {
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
        for (event in page.events) {
            if (event.seq <= next) continue
            when (event.kind) {
                "prompt" -> {
                    val blocks = (event.data as? JsonArray).orEmpty().filterIsInstance<JsonObject>()
                    val i = row(event, MessageRole.USER, true)
                    rows[i] = rows[i].copy(content = blocks.joinToString("") { it.str("text").orEmpty() },
                        attachments = blocks.mapNotNull { it.attachment() })
                }
                "update" -> update(event, event.data as? JsonObject ?: continue)
                "exit", "error", "done" -> boundary = true
            }
        }
        next = page.next
    }

    private fun row(event: AcpEvent, role: MessageRole, separate: Boolean = false): Int {
        if (boundary || separate || rows.lastOrNull()?.role != role || rows.last().toolCalls.isNotEmpty()) {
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
        rows[i] = when (kind) {
            "tool_call", "tool_call_update" -> old.copy(toolCalls = tool(u, old, i))
            "agent_thought_chunk" -> old.copy(thoughtText = old.thoughtText.orEmpty() + text)
            "agent_message_chunk", "user_message_chunk" -> old.copy(content = old.content + text,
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
        other.joinToString("\n") { part ->
            (part["content"] as? JsonObject).str("text") ?: part.str("text").orEmpty()
        }.ifBlank { u["rawOutput"]?.toString().orEmpty() }.takeIf { it.isNotBlank() }?.let { outputs[index] = it }
        val base = ToolCall(id = u.str("toolCallId") ?: row.id, name = u.str("kind") ?: prev?.name ?: "tool",
            command = input.str("command") ?: u.str("title") ?: prev?.command ?: path ?: "Tool",
            toolType = when (u.str("kind")) {
                "edit", "delete", "move" -> ToolType.EDIT_FILE
                "execute" -> ToolType.BASH
                "read", "search" -> ToolType.VIEW_FILE
                "fetch" -> ToolType.READ_URL
                else -> prev?.toolType ?: ToolType.UNKNOWN
            },
            status = when (u.str("status")) {
                "completed" -> "SUCCESS"
                "failed" -> "FAILED"
                "pending", "in_progress" -> "RUNNING"
                else -> prev?.status ?: "RUNNING"
            },
            stepIndex = index, filePath = path,
            output = outputs[index].orEmpty(),
            images = parts.mapNotNull { (it["content"] as? JsonObject)?.attachment() }.ifEmpty { prev?.images.orEmpty() })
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
        return rows.mapIndexed { i, row ->
            if (busy && i == rows.lastIndex && row.role == MessageRole.ASSISTANT) row.copy(isStreaming = true)
            else row
        }
    }
}

/** Only prepend text history before an unambiguous user turn shared with the retained event tail. */
internal fun restoreAcpHistory(id: String, history: List<AgyRemoteMessage>, tail: List<ChatMessage>): List<ChatMessage> {
    val anchor = tail.indexOfFirst { it.role == MessageRole.USER && it.content.isNotBlank() }
    if (anchor != 0 && tail.isNotEmpty()) return tail
    val count = if (anchor < 0) history.size else history.indices.singleOrNull {
        history[it].role == "user" && history[it].text == tail[anchor].content
    } ?: return tail
    return history.take(count).mapIndexed { i, msg ->
        ChatMessage(id = "agy-$id-history-$i", conversationId = id, content = msg.text,
            createdAt = msg.time, role = if (msg.role == "user") MessageRole.USER else MessageRole.ASSISTANT)
    } + tail
}
