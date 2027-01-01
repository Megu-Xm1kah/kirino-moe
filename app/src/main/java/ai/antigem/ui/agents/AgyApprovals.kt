package ai.antigem.ui.agents

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.TravelExplore
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.chat.PendingToolApproval
import ai.antigem.i18n.L

/** Only explicit, one-time ACP decisions are available here. */
fun agyApprovalItems(
    pending: List<PendingToolApproval>,
    reply: (PendingToolApproval, Boolean) -> Unit
): List<ApprovalItem> = pending.map { approval ->
    val call = approval.toolCall
    val (icon, title) = when (call.toolType) {
        ToolType.BASH -> Icons.Outlined.Terminal to L.common.runACommand
        ToolType.EDIT_FILE -> Icons.Outlined.EditNote to L.agents.agyApprovals.editAFile
        ToolType.VIEW_FILE, ToolType.LIST_DIR, ToolType.FIND, ToolType.GREP_SEARCH -> Icons.Outlined.FolderOpen to L.agents.agyApprovals.readFiles
        ToolType.SEARCH_WEB -> Icons.Outlined.TravelExplore to L.common.searchTheWeb
        ToolType.READ_URL -> Icons.Outlined.Language to L.agents.agyApprovals.openAWebPage
        ToolType.GENERATE_IMAGE -> Icons.Outlined.Image to L.agents.agyApprovals.generateAnImage
        ToolType.MCP -> Icons.Outlined.Extension to L.agents.agyApprovals.useName(call.name.substringAfterLast("__"))
        else -> Icons.Outlined.Shield to L.agents.agyApprovals.allowName(call.name)
    }
    val body = call.command.ifBlank { call.output }
    val request = requireNotNull(approval.acp)
    ApprovalItem(
        key = "${approval.boxScope}:${request.session_id}:${request.key}",
        agent = AgentKind.AGY,
        icon = icon,
        title = title,
        subtitle = call.name,
        preview = if (call.toolType == ToolType.BASH) "$ $body" else body,
        primary = ApprovalChoice(L.agents.agyApprovals.allowOnce) { reply(approval, true) },
        canApprove = request.allowOption() != null,
        denyLabel = if (request.rejectOption() == null) L.common.cancel else L.agents.agentApproval.deny,
        onDeny = { reply(approval, false) }
    )
}
