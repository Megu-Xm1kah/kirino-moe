package ai.antigem.ui.components

import ai.antigem.domain.model.ToolCall
import ai.antigem.data.chat.WorkerConfig
import ai.antigem.i18n.L
import kotlinx.serialization.json.*

// Cap both input size and nesting before the recursive JSON reader sees tool output.
private fun parsePayload(raw: String): JsonElement? {
    if (raw.length !in 2..65536) return null
    var depth = 0
    var quoted = false
    var escaped = false
    for (c in raw) {
        when {
            escaped -> escaped = false
            quoted && c == '\\' -> escaped = true
            c == '"' -> quoted = !quoted
            !quoted && (c == '{' || c == '[') -> if (++depth > 24) return null
            !quoted && (c == '}' || c == ']') -> depth--
        }
    }
    return try {
        Json.parseToJsonElement(raw)
    } catch (_: IllegalArgumentException) {
        null
    }
}

private fun JsonObject.string(key: String) = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
private fun JsonObject.flag(key: String) = (get(key) as? JsonPrimitive)?.booleanOrNull

internal fun chatMcpResult(call: ToolCall): JsonObject? {
    if (call.status != "SUCCESS" || (call.exitCode ?: 0) != 0) return null
    var node = parsePayload(call.output)
    repeat(8) {
        node = when (val current = node) {
            is JsonArray -> current.singleOrNull()
            is JsonPrimitive -> if (current.isString) parsePayload(current.content) else null
            is JsonObject -> when {
                current.flag("isError") == true || current["error"]?.let { it != JsonNull } == true -> return null
                current["structuredContent"] is JsonObject -> current["structuredContent"]
                current["content"] is JsonArray -> current["content"]
                current.string("type") == "text" -> current["text"]
                // chat_stop also has a plain result string alongside the target id.
                current["result"] is JsonObject && "id" !in current || "jsonrpc" in current -> current["result"]
                else -> return current
            }
            else -> return null
        }
    }
    return null
}

private val chatIdPattern = Regex("[a-zA-Z0-9][a-zA-Z0-9_-]{7,127}")

internal data class WorkerDispatch(val event: String, val action: String, val config: WorkerConfig)

internal fun JsonObject.workerDispatch(): WorkerDispatch? {
    val record = this["dispatch"] as? JsonObject ?: return null
    if (record["version"] != JsonPrimitive(1)) return null
    fun field(key: String) = record.string(key)?.trim()?.takeIf {
        it.length in 1..512 && it.none(Char::isISOControl)
    }
    val event = field("event")?.takeIf(chatIdPattern::matches) ?: return null
    val action = field("action")?.takeIf { it == "chat_new" || it == "chat_prompt" } ?: return null
    return WorkerDispatch(event, action, WorkerConfig(
        model = field("model"), effort = field("effort"), display = field("display"),
        mode = field("mode"), target = field("target")?.takeIf { it == "phone" || it == "cloud" }
    ))
}

internal fun workerDispatchOf(call: ToolCall): Pair<String, WorkerDispatch>? {
    val action = chatMcpAction(call) ?: return null
    if (action != ChatMcpAction.CHAT_NEW && action != ChatMcpAction.CHAT_PROMPT) return null
    val result = chatMcpResult(call) ?: return null
    val target = result.target(action) ?: return null
    val event = result.workerDispatch()?.takeIf { it.action == action.name.lowercase() } ?: return null
    return target to event
}

private fun JsonObject.target(action: ChatMcpAction): String? {
    val id = string(action.targetField ?: return null) ?: return null
    if (!chatIdPattern.matches(id) || id.startsWith("sk-")) return null
    if (action == ChatMcpAction.CHAT_FORK && flag("copied") == false) return null
    return id
}

internal fun chatMcpTargetId(call: ToolCall): String? {
    val action = chatMcpAction(call) ?: return null
    return chatMcpResult(call)?.target(action)
}

// Only project known metadata. Never use arbitrary titles, messages, account names or KV contents.
internal fun chatMcpDetail(action: ChatMcpAction, result: JsonObject?): String {
    if (result == null) return ""
    val labels = L.components.chatMcp
    fun size(key: String) = (result[key] as? JsonArray)?.size
    fun number(key: String) = (result[key] as? JsonPrimitive)?.intOrNull?.takeIf { it >= 0 }
    fun total(n: Int?) = n?.let { labels.items(it.toString()) }
    val agent = result.string("agent")?.takeIf { it in setOf("claude", "codex", "agy", "opencode", "dsh", "local") }
    val detail = when (action) {
        ChatMcpAction.CHAT_LIST, ChatMcpAction.CHAT_SEARCH, ChatMcpAction.CHAT_MESSAGES,
        ChatMcpAction.AGENT_APPROVALS -> total(number("total"))
        ChatMcpAction.CHAT_MODELS, ChatMcpAction.AGENT_LIST, ChatMcpAction.MODEL_QUOTA ->
            size("harnesses")?.let { labels.agents(it.toString()) }
        ChatMcpAction.MODEL_REASONING -> result.string("current")?.takeIf {
            it in setOf("none", "minimal", "low", "medium", "high", "xhigh", "max", "auto", "off")
        }
        ChatMcpAction.CHAT_ANSWER -> total(number("responses"))
        ChatMcpAction.CHAT_RESULTS -> total(size("results"))
        ChatMcpAction.CHAT_PENDING -> size("questions")?.let { total(it + (size("approvals") ?: 0)) }
        ChatMcpAction.CHAT_STOP_TREE -> total(number("stopped"))
        ChatMcpAction.CHAT_WAIT -> when (result.flag("settled")) {
            true -> labels.settled
            false -> labels.timeout
            null -> null
        }
        ChatMcpAction.CHAT_KV -> when {
            result.flag("stored") == true -> labels.stored
            result.flag("deleted") == true -> labels.removed
            result.flag("found") == true -> labels.found
            result.flag("found") == false -> labels.missing
            else -> total(number("count"))
        }
        ChatMcpAction.CHAT_STOP -> labels.idle.takeIf { result.flag("was_running") == false }
        ChatMcpAction.CHAT_RENAME -> labels.unchanged.takeIf { result.flag("renamed") == false }
        ChatMcpAction.CHAT_DELETE -> labels.removed.takeIf { result.flag("deleted") == true }
        ChatMcpAction.CHAT_STATUS -> when (result.flag("busy") ?: result.flag("running")) {
            true -> labels.busy
            false -> labels.idle
            null -> null
        }
        ChatMcpAction.CHAT_NEW, ChatMcpAction.CHAT_PROMPT -> labels.watching.takeIf { result.flag("watching") == true }
        else -> null
    }
    return listOfNotNull(agent, detail, result.target(action)?.takeLast(6)?.let { "#$it" }).joinToString(" · ")
}
