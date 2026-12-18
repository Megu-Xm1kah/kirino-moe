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
 * fx's ACP permission requests for the chat on screen as approval-panel items.
 *
 * Only requests of the current session are shown, and every action checks the session again when tapped: a
 * request left by another chat (or by the chat the user just left) can never be approved from here.
 *
 * The backend's [FxChatBackend.approveTool] answers only a one-time allow (`allow_once`). A permanent allow
 * (`allow_always`) is offered only as its own explicitly named button, answered by [FxChatBackend.submitChoices]
 * with exactly that option id; no other allow variant is ever matched, and bulk approval never grants one.
 * A request with no allow option offers a deny action instead of a false Allow.
 */
fun fxApprovalItems(pending: List<FxPendingPermission>, backend: FxChatBackend): List<ApprovalItem> =
    pending.filter { fxIsOnScreen(it, backend.currentConversation.value?.id) }.map { p ->
        // the transcript's card id is what the backend answers permissions by
        val call = p.toToolCall()
        val oneTime = fxOneTimeAllow(p)
        val permanent = fxAlwaysAllow(p)
        val reject = fxRejectOption(p)
        /** Runs [action] only while [p] is still the open chat's request. */
        fun guarded(action: () -> Unit): () -> Unit = {
            if (fxIsOnScreen(p, backend.currentConversation.value?.id)) action()
        }
        val primary = when {
            oneTime != null -> ApprovalChoice(L.common.allow, onClick = guarded { backend.approveTool(call, expectedSessionId = null) })
            permanent != null -> ApprovalChoice(permanent.name.ifBlank { L.fx.approval.alwaysAllow }, onClick = guarded {
                grantAlways(backend, call, permanent)
            })
            // reject only: never show an Allow that cannot work
            else -> ApprovalChoice(
                reject?.name?.takeIf { it.isNotBlank() } ?: L.agents.agentApproval.deny,
                onClick = guarded { backend.rejectTool(call, reason = null, expectedSessionId = null) }
            )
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
            onDeny = { feedback ->
                if (fxIsOnScreen(p, backend.currentConversation.value?.id)) {
                    backend.rejectTool(call, reason = feedback, expectedSessionId = null)
                }
            }
        )
    }

/** Answers one explicit permanent allow with exactly its option id (never a guessed allow variant). */
private fun grantAlways(backend: FxChatBackend, call: ToolCall, option: FxPermissionOption) {
    backend.submitChoices(
        call,
        listOf(fxAlwaysResponse(call, option)),
        expectedSessionId = null
    )
}

/** The one answer a permanent grant sends: exactly the chosen option id, never a range of them. */
internal fun fxAlwaysResponse(call: ToolCall, option: FxPermissionOption): AskQuestionResponseItemDto =
    AskQuestionResponseItemDto(
        question = call.command,
        selectedOptionIds = listOf(option.optionId),
        isMultiSelect = false
    )

/**
 * Allows every waiting fx permission of the open chat that has a one-time allow (the panel's allow-all).
 * Requests of other sessions are skipped, and so is a permanent-only allow: it needs its own explicit tap.
 */
fun fxApproveAll(pending: List<FxPendingPermission>, backend: FxChatBackend) {
    val sessionId = backend.currentConversation.value?.id
    pending.filter { fxBulkApprovable(it, sessionId) }.forEach { backend.approveTool(it.toToolCall(), expectedSessionId = null) }
}

/** Denies every waiting fx permission of the open chat (the panel's deny-all); other chats are left alone. */
fun fxDenyAll(pending: List<FxPendingPermission>, backend: FxChatBackend) {
    val sessionId = backend.currentConversation.value?.id
    pending.filter { fxIsOnScreen(it, sessionId) }.forEach { backend.rejectTool(it.toToolCall(), expectedSessionId = null) }
}

/** True when [p] belongs to the chat [sessionId] that is open now. */
internal fun fxIsOnScreen(p: FxPendingPermission, sessionId: String?): Boolean =
    !sessionId.isNullOrBlank() && p.sessionId == sessionId

/** True when allow-all may answer [p]: it is the open chat's and offers a one-time allow. */
internal fun fxBulkApprovable(p: FxPendingPermission, sessionId: String?): Boolean =
    fxIsOnScreen(p, sessionId) && fxHasOneTimeAllow(p)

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
