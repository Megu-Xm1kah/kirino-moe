package ai.antigem.data.remote

import ai.antigem.data.agent.agy.AgyProfile
import ai.antigem.data.agent.agy.AgyProfiles
import ai.antigem.data.remote.services.AgyOrchestration
import exa.language_server_pb.AgentScriptItem
import exa.language_server_pb.McpServerSpec
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AgyProfileTest {
    private val kirino = McpServerSpec(server_name = "kirino", server_url = "http://127.0.0.1:9000/kirino/agy")
    private val workerTools = listOf("chat_new", "chat_prompt", "agent_list", "model_quota", "chat_status")

    @Test fun fullUsesBuiltinAndCustomProfilesMaterializeAgentMarkdown() {
        val full = AgyProfiles.builtinSpec()
        assertTrue(full.builtin_agent?.default_agent?.is_interactive == true)
        assertNull(full.custom_agent)
        assertEquals("", AgyProfile.FULL.renderAgentMarkdown())

        val tempHome = Files.createTempDirectory("agy-profile-test").toFile()
        try {
            AgyProfiles.homeDirOverride = tempHome
            assertNull(AgyProfiles.agentScript("chat-full", AgyProfile.FULL))

            val tools = mapOf(
                AgyProfile.CHAT to emptyList(),
                AgyProfile.READ to listOf("read_file"),
                AgyProfile.CODE to listOf("read_file", "edit_file", "write_file", "run_command"),
                AgyProfile.IMAGE to listOf("generate_image"),
                AgyProfile.ORCHESTRATE to emptyList()
            )
            for ((profile, names) in tools) {
                val orchSpec = if (profile == AgyProfile.ORCHESTRATE) {
                    requireNotNull(AgyOrchestration.scoped(kirino, workerTools))
                } else null
                val script = requireNotNull(AgyProfiles.agentScript("chat-${profile.key}", profile, orchSpec))
                val roundTripped = AgentScriptItem.ADAPTER.decode(AgentScriptItem.ADAPTER.encode(script))
                assertEquals("kirino-${profile.key}", roundTripped.name)
                assertNull(roundTripped.config)
                val uri = requireNotNull(roundTripped.config_path?.config_path_uri)
                assertTrue(uri.startsWith("file://"))
                val file = File(HostFileUri.toPath(uri))
                assertTrue(file.isFile)
                val md = file.readText()
                assertTrue(md.contains("mainAgent: true"))
                assertTrue(md.contains("hidden: true"))
                assertTrue(md.contains("excludeDefaultComponents: true"))
                assertTrue(md.contains("inheritMcp: false"))
                if (names.isEmpty()) {
                    assertTrue(md.contains("tools: []"))
                } else {
                    names.forEach { assertTrue(md.contains("  - \"$it\"")) }
                }
                if (profile == AgyProfile.ORCHESTRATE) {
                    assertTrue(md.contains("mcpServers:"))
                    assertTrue(md.contains("serverUrl: \"http://127.0.0.1:9000/kirino/agy\""))
                    assertTrue(md.contains("\"X-Kirino-Orchestrate\": \"1\""))
                    assertTrue(md.contains("enabledTools:"))
                }
            }
        } finally {
            AgyProfiles.homeDirOverride = null
            tempHome.deleteRecursively()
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
