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
        // approveTool picks allow_once, else the first allow option: say which one the button really is
        val allow = fxAllowOption(p)
        val permanent = fxIsPermanentAllow(p)
        ApprovalItem(
            key = p.cardId,
            agent = AgentKind.FX,
            icon = Icons.Outlined.Shield,
            title = p.title.ifBlank { L.agents.agyApprovals.allowName(p.toolName) },
            subtitle = p.toolName.takeIf { it.isNotBlank() },
            preview = p.options.joinToString("\n") { o -> o.name.ifBlank { o.kind } }.takeIf { it.isNotBlank() },
            reason = if (permanent) L.fx.approval.alwaysAllowNote else null,
            primary = ApprovalChoice(
                if (permanent) allow?.name?.ifBlank { L.fx.approval.alwaysAllow } ?: L.fx.approval.alwaysAllow else L.common.allow
            ) { backend.approveTool(call) },
            onDeny = { feedback -> backend.rejectTool(call, feedback) }
        )
    }

/**
 * Allows every waiting fx permission that has a one-time allow (the panel's allow-all). A request offering only
 * a permanent allow stays: it needs its own explicit tap.
 */
fun fxApproveAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.filter(::fxHasOneTimeAllow).forEach { backend.approveTool(it.toToolCall()) }

/** The option `approveTool` will answer: allow_once first, else the first allow option. */
internal fun fxAllowOption(p: FxPendingPermission): FxPermissionOption? =
    p.options.firstOrNull { it.kind == "allow_once" } ?: p.options.firstOrNull { it.kind.startsWith("allow") }

/** True when approving [p] grants a permanent permission (it offers no one-time allow). */
internal fun fxIsPermanentAllow(p: FxPendingPermission): Boolean =
    fxAllowOption(p)?.kind?.let { it != "allow_once" } == true

/** True when [p] can be approved for this one request only. */
internal fun fxHasOneTimeAllow(p: FxPendingPermission): Boolean =
    p.options.any { it.kind == "allow_once" }

/** Denies every waiting fx permission (the panel's deny-all). */
fun fxDenyAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.forEach { backend.rejectTool(it.toToolCall()) }

private fun FxPendingPermission.toToolCall(): ToolCall =
    ToolCall(id = cardId, name = toolName.ifBlank { "fx" }, command = title)
