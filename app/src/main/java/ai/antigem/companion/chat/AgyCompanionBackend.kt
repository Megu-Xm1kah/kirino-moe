package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.agy.AgyChatBackend
import ai.antigem.domain.model.ToolType
import ai.antigem.i18n.L
import ai.antigem.ui.chat.PendingToolApproval
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Collections

private const val AGY_ONE_TIME_SCOPE = "PERMISSION_SCOPE_ONCE"

/** Maps one native AGY tool approval to the companion request model. */
internal fun agyPendingRequest(approval: PendingToolApproval): CompanionPendingRequest {
    val tool = approval.toolCall
    return CompanionPendingRequest(
        id = "${approval.messageId}:${tool.id}",
        harness = AGY_COMPANION_HARNESS,
        isQuestion = false,
        approvalSpec = CompanionApprovalSpec(
            title = L.settings.companionSheet.allowAction,
            target = tool.name.takeIf { it.isNotBlank() },
            preview = tool.command.takeIf { it.isNotBlank() }?.let { "$ $it" },
            fields = tool.stepIndex?.let {
                listOf(CompanionRequestField(L.settings.companionSheet.request, it.toString()))
            }.orEmpty(),
            allowAllowed = tool.stepIndex != null && tool.toolType != ToolType.ASK_CHOICE
        ),
        rawPayload = tool.id,
        token = approval
    )
}

/**
 * One isolated AGY companion backend. Its own [ChatSessionStore] keeps the companion conversation out of the
 * main chat screen. Pending approvals are filtered to this companion's exact conversation and decisions are
 * rechecked against the exact live approval before one-time allow/deny dispatch. Questions fail closed.
 */
class AgyCompanionBackend internal constructor(
    companionId: String,
    binding: CompanionSessionBinding,
    val backend: AgyChatBackend,
    backendScope: CoroutineScope,
    session: CompanionSessionController,
    personaConfigured: StateFlow<Boolean>,
    approvalHandler: MutableStateFlow<Boolean>,
    private val profileGuard: CompanionProfileGuard? = null
) : CompanionBackendBase(
    companionId = companionId,
    binding = binding,
    backendScope = backendScope,
    session = session,
    personaConfigured = personaConfigured,
    approvalHandler = approvalHandler,
    profileGuard = profileGuard
) {
    private val claimedApprovals: MutableSet<PendingToolApproval> =
        Collections.synchronizedSet(mutableSetOf())

    init {
        pendingJob = backendScope.launch {
            combine(
                backend.pendingApprovals,
                session.conversationId,
                backend.currentConversation
            ) { approvals, conversationId, current ->
                if (conversationId.isBlank() || current?.id != conversationId) return@combine emptyList()
                approvals
                    .filter {
                        it.toolCall.toolType != ToolType.ASK_CHOICE &&
                            it !in claimedApprovals
                    }
                    .map(::agyPendingRequest)
            }.collect { approvals ->
                setPendingRequests(approvals, emptyList())
            }
        }
        registerProfileInvalidation()
    }

    override fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean {
        if (!isAvailable() || request.harness != AGY_COMPANION_HARNESS || request.isQuestion) return false
        val approval = request.token as? PendingToolApproval ?: return false
        if (request != agyPendingRequest(approval)) return false
        val conversationId = session.conversationId.value
        val current = backend.currentConversation.value
        if (conversationId.isBlank() || current?.id != conversationId) return false
        val tool = approval.toolCall
        if (tool.stepIndex == null || tool.toolType == ToolType.ASK_CHOICE) return false
        if (backend.pendingApprovals.value.none { it == approval }) return false
        if (!claimedApprovals.add(approval)) return false
        return try {
            if (allow) {
                backend.approveAndExecuteTerminalTool(
                    toolCall = tool,
                    messageId = approval.messageId,
                    scope = AGY_ONE_TIME_SCOPE
                )
            } else {
                backend.rejectTerminalTool(
                    toolCall = tool,
                    messageId = approval.messageId,
                    reason = "User rejected this command."
                )
            }
            dropPendingApproval(request.id)
            true
        } catch (e: CancellationException) {
            claimedApprovals.remove(approval)
            throw e
        } catch (_: Exception) {
            claimedApprovals.remove(approval)
            false
        }
    }

    override fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean = false

    override fun stopBackend() {
        safely { backend.stop() }
        safely { backend.detach() }
    }
}
