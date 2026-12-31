package ai.antigem.ui.chat

import ai.antigem.data.chat.WorkerConfig
import ai.antigem.domain.model.ToolCall
import ai.antigem.domain.model.ToolType
import ai.antigem.ui.components.CallbackModel
import ai.antigem.ui.components.workerDispatchOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WorkerIdentityTest {
    @Test fun compactLabelsSuppressOnlyIndependentUnambiguousMatches() {
        val config = WorkerConfig("provider/gpt-6.3", "max")
        assertEquals(CallbackModel("", null), compactWorkerIdentity(config, "Astra 6.3 Max Code reviewer"))
        assertEquals(CallbackModel("", "max"), compactWorkerIdentity(config, "GPT-6.3 reviewer"))
        assertEquals(CallbackModel("gpt-6.3", null), compactWorkerIdentity(config, "Reviewer · effort: Max"))
        assertEquals(CallbackModel("gpt-6.3", "max"), compactWorkerIdentity(config, "Release 6.3 changes"))
        assertEquals(CallbackModel("gpt-6.3", "max"), compactWorkerIdentity(config, "GPT-6.30 Max"))
        val high = config.copy(effort = "high")
        assertEquals(CallbackModel("gpt-6.3", "high"), compactWorkerIdentity(high, "High priority"))
        assertEquals(CallbackModel("", "high"), compactWorkerIdentity(high, "GPT-6.3 High priority"))
        assertEquals(CallbackModel("", "high"), compactWorkerIdentity(high, "GPT-6.3 XHigh"))
        assertEquals(CallbackModel("", null), compactWorkerIdentity(WorkerConfig(), "High priority"))
    }

    private fun call(action: String, body: String) = ToolCall(
        name = "mcp__kirino__$action", command = "", toolType = ToolType.MCP, status = "SUCCESS",
        output = """{"id":"worker123","model":"latest","dispatch":$body}"""
    )

    @Test fun promptsKeepSeparateConfigurationsEvenForOneWorker() {
        val first = """{"version":1,"action":"chat_new","event":"dispatch1","model":"provider/a","effort":"high"}"""
        val second = """{"version":1,"action":"chat_prompt","event":"dispatch2","model":"provider/b","effort":"low"}"""
        val events = listOf(call("chat_new", first), call("chat_prompt", second)).mapNotNull(::workerDispatchOf)
        assertEquals(listOf("worker123", "worker123"), events.map { it.first })
        assertEquals(listOf(WorkerConfig("provider/a", "high"), WorkerConfig("provider/b", "low")),
            events.map { it.second.config })
        assertNull(workerDispatchOf(call("chat_status", first)))
        assertNull(workerDispatchOf(call("chat_prompt", first)))
        assertNull(workerDispatchOf(call("chat_new", first).copy(status = "FAILED")))
        assertNull(workerDispatchOf(call("chat_prompt", "null")))
        assertNull(workerDispatchOf(call("chat_prompt", second.replace("version\":1", "version\":2"))))
    }
}
