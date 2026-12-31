package ai.antigem.companion.chat

import ai.antigem.data.agent.a
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.agent.codex.CodexPending
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * One harness-agnostic approval or question request shown by the companion sheet.
 *
 * [token] is the backend's exact live request object used for fail-closed equality checks when deciding or
 * answering; [approvalSpec] and [questionSpecs] are the already-normalized display data. No raw backend JSON is
 * ever rendered from [rawPayload].
 */
data class CompanionPendingRequest(
    val id: String,
    val harness: String,
    val isQuestion: Boolean,
    val approvalSpec: CompanionApprovalSpec? = null,
    val questionSpecs: List<CompanionQuestionSpec> = emptyList(),
    val rawPayload: String? = null,
    val token: Any? = null
)

/**
 * The approval and question requests of one companion session.
 *
 * [decide] only ever sends an explicit one-time allow or deny, and [answer] answers or skips one exact native
 * question request. Both return true only when the request was accepted for dispatch: callers still render the
 * pending state from the filtered flows, and stale, duplicate, foreign, unsupported or closed-session calls are
 * refused without touching any backend.
 */
interface CompanionRequests {
    /** Approvals of the companion's own current conversation/turn. */
    val pendingApprovals: StateFlow<List<CompanionPendingRequest>>

    /** Native user-input questions of the companion's own current conversation/turn. */
    val pendingQuestions: StateFlow<List<CompanionPendingRequest>>

    /** Explicit one-time allow ([allow] = true) or deny for one exact pending approval. */
    fun decide(request: CompanionPendingRequest, allow: Boolean): Boolean
    suspend fun awaitDecision(request: CompanionPendingRequest, allow: Boolean): Boolean = decide(request, allow)

    /** Answers one exact pending question request; `null` [answers] is the explicit skip. */
    fun answer(request: CompanionPendingRequest, answers: Map<String, List<String>>?): Boolean

    /** Tells the companion whether its approval/question handlers are wired and ready. */
    fun setApprovalHandlerAvailable(available: Boolean)
}

/** Adapts one native Codex pending request to the harness-agnostic companion request model. */
internal fun codexPendingRequest(request: CodexPending): CompanionPendingRequest =
    CompanionPendingRequest(
        id = request.key,
        harness = CODEX_COMPANION_HARNESS,
        isQuestion = request.isQuestion,
        approvalSpec = if (request.isQuestion) null else companionApprovalSpec(request),
        questionSpecs = if (request.isQuestion) companionQuestionSpecs(request) else emptyList(),
        rawPayload = request.params.toString(),
        token = request
    )

/** Approval methods this companion backend can answer with an explicit one-time allow or deny. */
internal val COMPANION_APPROVAL_METHODS: Set<String> = setOf(
    "item/commandExecution/requestApproval",
    "item/fileChange/requestApproval",
    "item/permissions/requestApproval",
    "mcpServer/elicitation/request",
    "applyPatchApproval",
    "execCommandApproval"
)

/** Keeps only requests explicitly bound to [ownerThreadId] and its running [ownerTurnId]. */
internal fun ownedPendingRequests(
    requests: List<CodexPending>,
    ownerThreadId: String,
    ownerTurnId: String?
): List<CodexPending> {
    if (ownerThreadId.isBlank() || ownerTurnId.isNullOrBlank()) return emptyList()
    return requests.filter { it.threadId == ownerThreadId && it.turnId == ownerTurnId }
}

/** True only when [request] is the exact live request [live] of the owned thread and turn. */
internal fun isExactOwnedRequest(
    request: CodexPending,
    live: CodexPending?,
    ownerThreadId: String,
    ownerTurnId: String?
): Boolean =
    live != null &&
        live == request &&
        ownerThreadId.isNotBlank() &&
        !ownerTurnId.isNullOrBlank() &&
        request.threadId == ownerThreadId &&
        request.turnId == ownerTurnId

/**
 * The native Codex reply for an explicit one-time allow or deny, or null when [request] is not a supported
 * approval. It never produces a session/global grant: permissions are granted for the turn only and command or
 * patch approvals use the one-time decision.
 */
internal fun companionApprovalResult(request: CodexPending, allow: Boolean): JsonElement? {
    if (request.isQuestion || request.method !in COMPANION_APPROVAL_METHODS) return null
    return when (request.method) {
        "item/permissions/requestApproval" -> buildJsonObject {
            put("permissions", if (allow) request.params.o("permissions") ?: JsonObject(emptyMap()) else JsonObject(emptyMap()))
            put("scope", "turn")
        }
        "mcpServer/elicitation/request" -> buildJsonObject {
            put("action", if (allow) "accept" else "decline")
            put("content", JsonNull)
            put("_meta", JsonNull)
        }
        "applyPatchApproval", "execCommandApproval" -> buildJsonObject {
            put("decision", if (allow) "approved" else "denied")
        }
        else -> buildJsonObject {
            put("decision", if (allow) "accept" else "decline")
        }
    }
}

/**
 * The native Codex reply for one exact question request, or null when [request] is not a supported question or
 * [answers] do not answer any of its questions. A `null` map is the explicit skip (`{"answers":{}}`).
 */
internal fun companionQuestionResult(
    request: CodexPending,
    answers: Map<String, List<String>>?
): JsonElement? {
    if (!request.isQuestion) return null
    val questionIds = request.params.a("questions").orEmpty()
        .mapNotNull { it.obj()?.str("id")?.takeIf { id -> id.isNotBlank() } }
        .toSet()
    if (questionIds.isEmpty()) return null
    if (answers == null) {
        return buildJsonObject { put("answers", JsonObject(emptyMap())) }
    }
    if (answers.isEmpty()) return null
    val result = LinkedHashMap<String, JsonElement>()
    for ((questionId, values) in answers) {
        if (questionId !in questionIds) return null
        if (values.isEmpty() || values.any { it.isBlank() }) return null
        result[questionId] = buildJsonObject {
            put("answers", JsonArray(values.map { JsonPrimitive(it) }))
        }
    }
    return buildJsonObject { put("answers", JsonObject(result)) }
}
