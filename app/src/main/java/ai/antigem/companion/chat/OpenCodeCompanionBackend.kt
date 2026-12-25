package ai.antigem.companion.chat

import ai.antigem.companion.profile.CompanionSessionBinding
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.agent.opencode.OpenCodeTranscript
import ai.antigem.i18n.L
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Collections

/** Maps one native OpenCode permission request to the companion request model. */
internal fun openCodePendingRequest(permission: OpenCodeTranscript.Permission): CompanionPendingRequest {
    val resources = permission.resources.filter { it.isNotBlank() }
    return CompanionPendingRequest(
        id = permission.id,
        harness = OPENCODE_COMPANION_HARNESS,
        isQuestion = false,
        approvalSpec = CompanionApprovalSpec(
            title = L.settings.companionSheet.allowAction,
            target = permission.action.takeIf { it.isNotBlank() },
            fields = resources.map { CompanionRequestField(L.settings.companionSheet.request, it) },
            allowAllowed = permission.action.isNotBlank() || resources.isNotEmpty()
        ),
        rawPayload = permission.id,
        token = permission
    )
}

/**
 * One isolated OpenCode companion backend. Pending permissions are filtered to this companion's exact
 * conversation, and decisions are rechecked against the exact live permission before one-time
 * `once` / `reject` dispatch. Question forms are not exposed, so [answer] fails closed.
 */
class OpenCodeCompanionBackend internal constructor(
    companionId: String,
    binding: CompanionSessionBinding,
    val backend: OpenCodeChatBackend,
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
    private val claimedPermissionIds: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    init {
        pendingJob = backendScope.launch {
            combine(backend.pendingPermissions, session.conversationId) { permissions, conversationId ->
                if (conversationId.isBlank()) return@combine emptyList()
                permissions
                    .filter { it.sessionId == conversationId && it.id !in claimedPermissionIds }
                    .map(::openCodePendingRequest)
            }.collect { approvals ->
                setPendingRequests(approvals, emptyList())
            }
        }
        registerProfileInvalidation()
    }

    override fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean {
        if (!isAvailable() || request.harness != OPENCODE_COMPANION_HARNESS || request.isQuestion) return false
        val permission = request.token as? OpenCodeTranscript.Permission ?: return false
        if (request != openCodePendingRequest(permission)) return false
        val conversationId = session.conversationId.value
        if (conversationId.isBlank() || permission.sessionId != conversationId) return false
        val live = backend.pendingPermissions.value.firstOrNull { it.id == permission.id } ?: return false
        if (live !== permission) return false
        if (!claimedPermissionIds.add(permission.id)) return false
        return try {
            backend.replyPermission(permission.id, if (allow) "once" else "reject")
            dropPendingApproval(permission.id)
            true
        } catch (e: CancellationException) {
            claimedPermissionIds.remove(permission.id)
            throw e
        } catch (_: Exception) {
            claimedPermissionIds.remove(permission.id)
            false
        }
    }

    override fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean = false

    override fun stopBackend() {
        safely { backend.stop() }
        safely { backend.detach() }
    }
}
