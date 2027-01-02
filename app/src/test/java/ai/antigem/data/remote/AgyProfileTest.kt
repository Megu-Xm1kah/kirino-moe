package ai.antigem.data.remote

import ai.antigem.data.agent.agy.AgyProfile
import ai.antigem.data.agent.agy.AgyProfiles
import ai.antigem.data.remote.services.AgyOrchestration
import exa.language_server_pb.CustomAgentSpec
import exa.language_server_pb.McpServerSpec
import org.junit.Assert.*
import org.junit.Test

class AgyProfileTest {
    private val kirino = McpServerSpec(server_name = "kirino", server_url = "http://127.0.0.1:9000/kirino/agy")
    private val workerTools = listOf("chat_new", "chat_prompt", "agent_list", "model_quota", "chat_status")

    @Test fun fullKeepsBuiltinAndCustomProfilesRoundTrip() {
        val full = AgyProfile.FULL.spec("")
        assertTrue(full.builtin_agent?.default_agent?.is_interactive == true)
        assertNull(full.custom_agent)
        val tools = mapOf(
            AgyProfile.CHAT to emptyList(),
            AgyProfile.READ to listOf("read_file"),
            AgyProfile.CODE to listOf("read_file", "edit_file", "write_file", "run_command"),
            AgyProfile.IMAGE to listOf("generate_image"),
            AgyProfile.ORCHESTRATE to emptyList()
        )
        for ((profile, names) in tools) {
            val wire = CustomAgentSpec.ADAPTER
            val spec = wire.decode(wire.encode(profile.spec("file:///home/test%20folder")))
            assertNull(spec.builtin_agent)
            val config = requireNotNull(spec.custom_agent)
            assertTrue(config.exclude_default_components)
            assertEquals(names, config.tool_names)
            if ("read_file" in names) assertTrue(config.system_prompt_sections.single().content.contains("/home/test folder"))
        }
    }

    @Test fun profileNamesRoundTripAndUnknownNamesAreRejected() {
        AgyProfile.entries.forEach { assertEquals(it, AgyProfile.parse(" " + it.label + " ")) }
        assertNull(AgyProfile.parse("plan"))
        assertNull(AgyProfile.parse(""))
    }

    @Test fun orchestrationUsesOnlyGrantedChatAndAgentTools() {
        val live = workerTools + listOf("browser_open_url", "mcp_toggle", "terminal_write")
        val selected = requireNotNull(AgyOrchestration.scoped(kirino, live))
        assertEquals(workerTools, selected.enabled_tools)
        assertEquals("1", selected.headers[KirinoMcpAccess.ORCHESTRATION_HEADER])
        assertTrue(kirino.headers.isEmpty())
        assertNull(AgyOrchestration.scoped(kirino.copy(disabled = true), live))
        assertNull(AgyOrchestration.scoped(kirino.copy(disabled_tools = listOf("chat_new")), live))
        assertNull(AgyOrchestration.scoped(kirino.copy(enabled_tools = listOf("chat_prompt")), live))
        assertNull(AgyOrchestration.scoped(kirino.copy(server_url = "https://example.org/kirino/agy"), live))
        assertNull(AgyOrchestration.scoped(kirino, emptyList()))
    }

    @Test fun compactCallsAreAlsoScopedAtTheBridge() {
        val compact = listOf("kirino_search", "kirino_call", "kirino_batch")
        val selected = requireNotNull(AgyOrchestration.scoped(kirino, compact + "browser_open_url"))
        assertEquals(compact, selected.enabled_tools)
        val wanted = setOf("agents_mcp/agent_list", "chat_mcp/chat_new")
        assertEquals(wanted, KirinoMcpAccess.orchestrationGrants(wanted + setOf("mcp_mcp/mcp_toggle", "browser_mcp/browser_open_url")))
    }

    @Test fun uninitializedProfilesStoreIsSafeAndDefaultsToFull() {
        assertEquals(AgyProfile.FULL, AgyProfiles.default)
        assertEquals(AgyProfile.FULL, AgyProfiles.of("chat-1"))
        AgyProfiles.setDefault(AgyProfile.CODE)
        AgyProfiles.select("chat-1", AgyProfile.ORCHESTRATE)
        AgyProfiles.workspace("chat-1", "file:///home/test")
        AgyProfiles.forget("chat-1")
        assertEquals(AgyProfile.FULL, AgyProfiles.default)
        assertEquals(AgyProfile.FULL, AgyProfiles.of("chat-1"))
    }
}
