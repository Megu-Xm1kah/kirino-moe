package ai.antigem.companion.chat

import ai.antigem.data.agent.codex.CodexPending
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic request-policy tests: no Android, no backend and no model calls. */
class CompanionRequestsTest {

    private fun approval(
        method: String = "item/commandExecution/requestApproval",
        params: JsonObject = JsonObject(emptyMap()),
        key: String = "req-1",
        threadId: String? = "thread-1",
        turnId: String? = "turn-1"
    ) = CodexPending(
        key = key,
        method = method,
        params = params,
        threadId = threadId,
        turnId = turnId,
        itemId = "item-1"
    )

    private fun question(
        params: JsonObject = buildJsonObject {
            put("questions", buildJsonArray {
                add(buildJsonObject { put("id", "q1") })
                add(buildJsonObject { put("id", "q2") })
            })
        },
        key: String = "q-1",
        threadId: String? = "thread-1",
        turnId: String? = "turn-1"
    ) = CodexPending(
        key = key,
        method = "item/tool/requestUserInput",
        params = params,
        threadId = threadId,
        turnId = turnId,
        itemId = "q-item"
    )

    @Test
    fun ownedRequestsRequireExactThreadAndTurn() {
        val owned = approval(key = "owned")
        val foreignThread = approval(key = "foreign", threadId = "thread-2")
        val foreignTurn = approval(key = "old-turn", turnId = "turn-2")
        val noThread = approval(key = "no-thread", threadId = null)
        val noTurn = approval(key = "no-turn", turnId = null)
        val all = listOf(owned, foreignThread, foreignTurn, noThread, noTurn)

        assertEquals(listOf(owned), ownedPendingRequests(all, "thread-1", "turn-1"))
        assertTrue(ownedPendingRequests(all, "", "turn-1").isEmpty())
        assertTrue(ownedPendingRequests(all, "thread-1", null).isEmpty())
        assertTrue(ownedPendingRequests(all, "thread-1", "").isEmpty())
    }

    @Test
    fun exactIdentityRequiresEveryFieldAndOwner() {
        val request = approval(params = buildJsonObject { put("reason", "run") })
        assertTrue(isExactOwnedRequest(request, request.copy(), "thread-1", "turn-1"))
        assertFalse(isExactOwnedRequest(request, null, "thread-1", "turn-1"))
        assertFalse(isExactOwnedRequest(request, request.copy(params = buildJsonObject { put("reason", "other") }), "thread-1", "turn-1"))
        assertFalse(isExactOwnedRequest(request, request.copy(key = "req-2"), "thread-1", "turn-1"))
        assertFalse(isExactOwnedRequest(request, request, "thread-2", "turn-1"))
        assertFalse(isExactOwnedRequest(request, request, "thread-1", "turn-2"))
        assertFalse(isExactOwnedRequest(request, request, "thread-1", null))
    }

    @Test
    fun approvalsOnlyProduceOneTimeAllowOrDeny() {
        assertEquals(
            buildJsonObject { put("decision", "accept") },
            companionApprovalResult(approval("item/commandExecution/requestApproval"), true)
        )
        assertEquals(
            buildJsonObject { put("decision", "decline") },
            companionApprovalResult(approval("item/commandExecution/requestApproval"), false)
        )
        assertEquals(
            buildJsonObject { put("decision", "accept") },
            companionApprovalResult(approval("item/fileChange/requestApproval"), true)
        )
        assertEquals(
            buildJsonObject { put("decision", "approved") },
            companionApprovalResult(approval("applyPatchApproval"), true)
        )
        assertEquals(
            buildJsonObject { put("decision", "denied") },
            companionApprovalResult(approval("execCommandApproval"), false)
        )
        assertEquals(
            buildJsonObject {
                put("permissions", buildJsonObject { put("network", true) })
                put("scope", "turn")
            },
            companionApprovalResult(
                approval(
                    "item/permissions/requestApproval",
                    buildJsonObject { put("permissions", buildJsonObject { put("network", true) }) }
                ),
                true
            )
        )
        assertEquals(
            buildJsonObject {
                put("permissions", JsonObject(emptyMap()))
                put("scope", "turn")
            },
            companionApprovalResult(approval("item/permissions/requestApproval"), false)
        )
        assertEquals(
            buildJsonObject {
                put("action", "accept")
                put("content", JsonNull)
                put("_meta", JsonNull)
            },
            companionApprovalResult(approval("mcpServer/elicitation/request"), true)
        )
        assertEquals(
            buildJsonObject {
                put("action", "decline")
                put("content", JsonNull)
                put("_meta", JsonNull)
            },
            companionApprovalResult(approval("mcpServer/elicitation/request"), false)
        )
    }

    @Test
    fun unsupportedOrQuestionApprovalsAreRejected() {
        assertNull(companionApprovalResult(approval("unsupported/approval"), true))
        assertNull(companionApprovalResult(approval("unsupported/approval"), false))
        assertNull(companionApprovalResult(question(), true))
        assertNull(companionApprovalResult(question(), false))
    }

    @Test
    fun questionNullAnswersIsExplicitSkip() {
        val result = companionQuestionResult(question(), null)
        assertEquals(
            buildJsonObject { put("answers", JsonObject(emptyMap())) },
            result
        )
    }

    @Test
    fun questionAnswersUseNativeCodexShape() {
        val result = companionQuestionResult(
            question(),
            mapOf("q1" to listOf("A", "B"), "q2" to listOf("custom"))
        )
        assertEquals(
            buildJsonObject {
                put("answers", buildJsonObject {
                    put("q1", buildJsonObject { put("answers", JsonArray(listOf(JsonPrimitive("A"), JsonPrimitive("B")))) })
                    put("q2", buildJsonObject { put("answers", JsonArray(listOf(JsonPrimitive("custom")))) })
                })
            },
            result
        )
    }

    @Test
    fun invalidQuestionAnswersAreRejected() {
        assertNull(companionQuestionResult(question(), emptyMap()))
        assertNull(companionQuestionResult(question(), mapOf("unknown" to listOf("A"))))
        assertNull(companionQuestionResult(question(), mapOf("q1" to emptyList())))
        assertNull(companionQuestionResult(question(), mapOf("q1" to listOf(""))))
        assertNull(companionQuestionResult(question(params = JsonObject(emptyMap())), null))
        assertNull(companionQuestionResult(approval(), mapOf("q1" to listOf("A"))))
    }
}
