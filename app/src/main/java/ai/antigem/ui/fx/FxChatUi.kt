package ai.antigem.ui.fx

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import ai.antigem.data.agent.fx.FxChatBackend
import ai.antigem.data.agent.fx.FxPendingPermission
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.ui.agents.ApprovalChoice
import ai.antigem.ui.agents.ApprovalItem

/**
 * fx's ACP permission requests as approval-panel items: allow answers the agent's allow option, deny answers
 * its reject option (with the note as feedback). A request with no matching option is cancelled, never allowed.
 */
fun fxApprovalItems(pending: List<FxPendingPermission>, backend: FxChatBackend): List<ApprovalItem> =
    pending.map { p ->
        // the transcript's card id is what the backend answers permissions by
        val call = p.toToolCall()
        ApprovalItem(
            key = p.cardId,
            agent = AgentKind.FX,
            icon = Icons.Outlined.Shield,
            title = p.title.ifBlank { L.agents.agyApprovals.allowName(p.toolName) },
            subtitle = p.toolName.takeIf { it.isNotBlank() },
            preview = p.options.joinToString("\n") { o -> o.name.ifBlank { o.kind } }.takeIf { it.isNotBlank() },
            primary = ApprovalChoice(L.common.allow) { backend.approveTool(call) },
            onDeny = { feedback -> backend.rejectTool(call, feedback) }
        )
    }

/** Allows every waiting fx permission (the panel's allow-all). */
fun fxApproveAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.forEach { backend.approveTool(it.toToolCall()) }

/** Denies every waiting fx permission (the panel's deny-all). */
fun fxDenyAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.forEach { backend.rejectTool(it.toToolCall()) }

private fun FxPendingPermission.toToolCall(): ToolCall =
    ToolCall(id = cardId, name = toolName.ifBlank { "fx" }, command = title)
