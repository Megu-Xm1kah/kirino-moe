package ai.antigem.ui.components

import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.i18n.L
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.ui.graphics.vector.ImageVector

internal enum class ChatMcpAction(val label: () -> String, val icon: ImageVector, val targetField: String? = null) {
    CHAT_NEW({ L.components.chatMcp.chatNew }, Icons.Default.Add, "id"),
    CHAT_PROMPT({ L.components.chatMcp.chatPrompt }, Icons.Default.Chat, "id"),
    CHAT_STATUS({ L.components.chatMcp.chatStatus }, Icons.Default.Info, "id"),
    CHAT_MESSAGES({ L.components.chatMcp.chatMessages }, Icons.Default.Chat, "chat_id"),
    CHAT_ANSWER({ L.components.chatMcp.chatAnswer }, Icons.Default.QuestionAnswer, "id"),
    CHAT_COMPACT({ L.components.chatMcp.chatCompact }, Icons.Default.Compress, "id"),
    CHAT_STOP({ L.components.chatMcp.chatStop }, Icons.Default.Stop, "id"),
    CHAT_RENAME({ L.components.chatMcp.chatRename }, Icons.Default.Edit, "id"),
    CHAT_MODELS({ L.components.chatMcp.chatModels }, Icons.Default.Tune),
    CHAT_MODEL({ L.components.chatMcp.chatModel }, Icons.Default.Tune, "id"),
    CHAT_LIST({ L.components.chatMcp.chatList }, Icons.Default.List),
    CHAT_SEARCH({ L.components.chatMcp.chatSearch }, Icons.Default.Search),
    CHAT_OPEN({ L.components.chatMcp.chatOpen }, Icons.Default.Chat, "chat_id"),
    CHAT_OPEN_WINDOW({ L.components.chatMcp.chatOpenWindow }, Icons.Default.OpenInNew, "chat_id"),
    CHAT_FORK({ L.components.chatMcp.chatFork }, Icons.Default.ContentCopy, "chat_id"),
    CHAT_DELETE({ L.components.chatMcp.chatDelete }, Icons.Default.Delete),
    CHAT_ARCHIVE({ L.components.chatMcp.chatArchive }, Icons.Default.Archive, "id"),
    CHAT_PIN({ L.components.chatMcp.chatPin }, Icons.Default.PushPin, "id"),
    CHAT_MODE({ L.components.chatMcp.chatMode }, Icons.Default.Tune, "chat_id"),
    CHAT_APPROVE({ L.components.chatMcp.chatApprove }, Icons.Default.Check, "chat_id"),
    CHAT_REJECT({ L.components.chatMcp.chatReject }, Icons.Default.Close, "chat_id"),
    CHAT_REPARENT({ L.components.chatMcp.chatReparent }, Icons.Default.AccountTree, "id"),
    CHAT_STOP_TREE({ L.components.chatMcp.chatStopTree }, Icons.Default.Stop, "id"),
    CHAT_PENDING({ L.components.chatMcp.chatPending }, Icons.Default.Schedule, "id"),
    CHAT_RESULTS({ L.components.chatMcp.chatResults }, Icons.Default.Chat),
    CHAT_WAIT({ L.components.chatMcp.chatWait }, Icons.Default.Schedule),
    CHAT_KV({ L.components.chatMcp.chatKv }, Icons.Default.Storage),
    AGENT_LIST({ L.components.chatMcp.agentList }, Icons.Default.Group),
    AGENT_APPROVALS({ L.components.chatMcp.agentApprovals }, Icons.Default.VerifiedUser),
    MODEL_QUOTA({ L.components.chatMcp.modelQuota }, Icons.Default.Speed),
    MODEL_REASONING({ L.components.chatMcp.modelReasoning }, Icons.Default.Psychology, "chat_id")
}

private val actions by lazy { ChatMcpAction.values().associateBy { it.name.lowercase() } }

internal fun chatMcpAction(call: ToolCall): ChatMcpAction? {
    if (call.toolType != ToolType.MCP && call.toolType != ToolType.UNKNOWN) return null
    val name = call.name
    if (name.length > 96) return null
    val operation = when {
        name.startsWith("mcp__kirino__") -> name.removePrefix("mcp__kirino__")
        name.startsWith("mcp_kirino_") -> name.removePrefix("mcp_kirino_")
        name.startsWith("kirino_") -> name.removePrefix("kirino_")
        name.equals("execute", ignoreCase = true) -> {
            val calls = extractExecuteToolCalls(call.command, call.output)
            val single = calls.singleOrNull() ?: return null
            if (single.startsWith("kirino.")) single.removePrefix("kirino.")
            else if (single.startsWith("kirino_")) single.removePrefix("kirino_")
            else return null
        }
        call.toolType == ToolType.MCP && name in setOf("call_mcp_tool", "mcp_tool", "mcp") -> {
            val header = call.command.take(96).substringBefore('(').substringBefore('\n')
            when {
                header.startsWith("kirino / ") -> header.removePrefix("kirino / ")
                header.startsWith("kirino · ") -> header.removePrefix("kirino · ")
                else -> return null
            }
        }
        else -> return null
    }
    return actions[operation]
}

internal fun chatMcpOperation(call: ToolCall): String? = chatMcpAction(call)?.name?.lowercase()
