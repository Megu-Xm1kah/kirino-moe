package ai.antigem.data.remote.services

import ai.antigem.data.remote.KirinoMcpAccess
import ai.antigem.data.remote.McpToolRegistry
import exa.language_server_pb.GetMcpServerStatesRequest
import exa.language_server_pb.McpServerSpec

/** Reuse the server already registered with the local Hub. Never mint credentials or change grants. */
internal object AgyOrchestration {
    private val endpoints = setOf(McpToolRegistry.McpEndpoint.CHAT, McpToolRegistry.McpEndpoint.AGENTS)
    private val compact = setOf(KirinoMcpAccess.COMPACT_SEARCH, KirinoMcpAccess.COMPACT_CALL, KirinoMcpAccess.COMPACT_BATCH)

    fun scoped(spec: McpServerSpec, live: List<String>): McpServerSpec? {
        if (spec.disabled || spec.server_name != KirinoMcpAccess.SERVER_NAME ||
            !KirinoMcpAccess.ownsUrl(KirinoMcpAccess.Profile.AGY, spec.server_url) ||
            spec.command.isNotBlank()) return null
        val names = live.distinct().filter {
            (spec.enabled_tools.isEmpty() || it in spec.enabled_tools) && it !in spec.disabled_tools
        }
        val selected = if (KirinoMcpAccess.COMPACT_CALL in names && KirinoMcpAccess.COMPACT_SEARCH in names) {
            names.filter { it in compact }
        } else {
            if ("chat_new" !in names || "chat_prompt" !in names || "agent_list" !in names) return null
            names.filter { McpToolRegistry.ownerOf(it) in endpoints }
        }
        return spec.copy(
            enabled_tools = selected,
            headers = spec.headers + (KirinoMcpAccess.ORCHESTRATION_HEADER to "1")
        )
    }

    suspend fun server(): McpServerSpec? {
        val app = ai.antigem.data.agent.agy.AgyProfiles.context ?: return null
        val profile = KirinoMcpAccess.Profile.AGY
        val grants = KirinoMcpAccess.allowed(app, profile)
        if (!grants.containsAll(setOf("chat_mcp/chat_new", "chat_mcp/chat_prompt", "agents_mcp/agent_list"))) return null
        val result = AgyLanguageService.GetMcpServerStates().executeSafely(GetMcpServerStatesRequest())
        return result.getOrNull()?.states?.firstNotNullOfOrNull { state ->
            state.spec?.takeIf { it.server_url == KirinoMcpAccess.url(profile) }
                ?.let { spec -> scoped(spec, state.tools.map { it.name }) }
        }
    }
}
