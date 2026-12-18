package ai.antigem.ui.fx

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Shield
import ai.antigem.data.agent.fx.FxChatBackend
import ai.antigem.data.agent.fx.FxPendingPermission
import ai.antigem.data.agent.fx.FxPermissionOption
import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.ui.agents.ApprovalChoice
import ai.antigem.ui.agents.ApprovalItem

/**
 * fx's ACP permission requests as approval-panel items.
 *
 * The backend's [FxChatBackend.approveTool] answers only a one-time allow (`allow_once`). A permanent allow
 * (`allow_always`) is offered only as its own explicitly named button, answered by [FxChatBackend.submitChoices]
 * with exactly that option id; no other allow variant is ever matched, and bulk approval never grants one.
 * A request with no allow option offers a deny action instead of a false Allow.
 */
fun fxApprovalItems(pending: List<FxPendingPermission>, backend: FxChatBackend): List<ApprovalItem> =
    pending.map { p ->
        // the transcript's card id is what the backend answers permissions by
        val call = p.toToolCall()
        val oneTime = fxOneTimeAllow(p)
        val permanent = fxAlwaysAllow(p)
        val reject = fxRejectOption(p)
        val primary = when {
            oneTime != null -> ApprovalChoice(L.common.allow) { backend.approveTool(call) }
            permanent != null -> ApprovalChoice(permanent.name.ifBlank { L.fx.approval.alwaysAllow }) {
                grantAlways(backend, call, permanent)
            }
            // reject only: never show an Allow that cannot work
            else -> ApprovalChoice(reject?.name?.takeIf { it.isNotBlank() } ?: L.agents.agentApproval.deny) {
                backend.rejectTool(call, null)
            }
        }
        ApprovalItem(
            key = p.cardId,
            agent = AgentKind.FX,
            icon = Icons.Outlined.Shield,
            title = p.title.ifBlank { L.agents.agyApprovals.allowName(p.toolName) },
            subtitle = p.toolName.takeIf { it.isNotBlank() },
            preview = p.options.joinToString("\n") { o -> o.name.ifBlank { o.kind } }.takeIf { it.isNotBlank() },
            reason = if (oneTime == null && permanent != null) L.fx.approval.alwaysAllowNote else null,
            primary = primary,
            // a permanent grant is never a menu default: it is only the explicit button above
            always = emptyList(),
            onDeny = { feedback -> backend.rejectTool(call, feedback) }
        )
    }

/** Answers one explicit permanent allow with exactly its option id (never a guessed allow variant). */
private fun grantAlways(backend: FxChatBackend, call: ToolCall, option: FxPermissionOption) {
    backend.submitChoices(
        call,
        listOf(
            AskQuestionResponseItemDto(
                question = call.command,
                selectedOptionIds = listOf(option.optionId),
                isMultiSelect = false
            )
        )
    )
}

/**
 * Allows every waiting fx permission that has a one-time allow (the panel's allow-all). A request offering only
 * a permanent allow stays: it needs its own explicit tap.
 */
fun fxApproveAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.filter(::fxHasOneTimeAllow).forEach { backend.approveTool(it.toToolCall()) }

fun fxDenyAll(pending: List<FxPendingPermission>, backend: FxChatBackend) =
    pending.forEach { backend.rejectTool(it.toToolCall()) }

/** The one-time allow option [FxChatBackend.approveTool] answers; null when there is none. */
internal fun fxOneTimeAllow(p: FxPendingPermission): FxPermissionOption? =
    p.options.firstOrNull { it.kind == "allow_once" }

/** The explicit permanent allow option; only the exact `allow_always` kind counts. */
internal fun fxAlwaysAllow(p: FxPendingPermission): FxPermissionOption? =
    p.options.firstOrNull { it.kind == "allow_always" }

/** The deny option offered, for a request that has no allow at all. */
internal fun fxRejectOption(p: FxPendingPermission): FxPermissionOption? =
    p.options.firstOrNull { it.kind == "reject_once" } ?: p.options.firstOrNull { it.kind == "reject_always" }

/** True when approving [p] can only be permanent (no one-time allow is offered). */
internal fun fxIsPermanentAllow(p: FxPendingPermission): Boolean =
    fxOneTimeAllow(p) == null && fxAlwaysAllow(p) != null

/** True when [p] can be approved for this one request only. */
internal fun fxHasOneTimeAllow(p: FxPendingPermission): Boolean = fxOneTimeAllow(p) != null

private fun FxPendingPermission.toToolCall(): ToolCall =
    ToolCall(id = cardId, name = toolName.ifBlank { "fx" }, command = title)
