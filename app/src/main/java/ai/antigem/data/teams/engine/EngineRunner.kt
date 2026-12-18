package ai.antigem.data.teams.engine

import android.app.Application
import android.util.Log
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.claude.ClaudeBridgeClient
import ai.antigem.data.agent.claude.ClaudeChatBackend
import ai.antigem.data.agent.claude.CrewSpawnFrame
import ai.antigem.data.agent.codex.CodexBridgeClient
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.dsh.DshBridgeClient
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.dsh.DshMcpServer
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.data.remote.LocalServerAuth
import ai.antigem.data.teams.Access
import ai.antigem.data.teams.TeamCore
import ai.antigem.domain.model.AgentKind
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Starts and re-attaches member sessions on every agent, each with the member's setup (docs/teams/02-runtime.md § Engine
 * adapters): persona, its own `team_mcp` identity, tool limits. Uses the agents' own chat backends without a screen, like
 * Jarvis' task chats, but never touches the user's defaults (choices are not remembered).
 */
class EngineRunner(private val app: Application, private val scope: CoroutineScope, private val vm: ChatViewModel) {

    /** Everything an agent needs to run a member's session. */
    data class Setup(
        /** Changes whenever anything below changes (the agent then gets the new persona). */
        val key: String,
        /** Our session id (`team_mcp` identity and OpenCode's agent name). */
        val sessionId: String,
        val persona: String,
        /** `<sessionId>.<mac>` for `/team/s/<token>` or the `me` argument. */
        val token: String,
        val access: String,
        val folder: String?,
        val model: String,
        val effort: String,
        val title: String
    )

    private val hub by lazy { AgyHubClient() }

    private val baseUrl get() = "http://127.0.0.1:${AndroidLocalBridgeServer.DEFAULT_PORT}"
    private val deviceHeaders: Map<String, String>
        get() = LocalServerAuth.key(app).takeIf { it.isNotBlank() }?.let { mapOf("X-Device-Id" to it) }.orEmpty()

    // ------------------------------------------------------------------ start a new native chat

    /** Creates the member's native chat with [s] and returns it (nothing sent yet, except on AGY where the chat exists at once). */
    suspend fun start(agent: AgentKind, s: Setup, allowGlobal: Boolean): EngineSession = when (agent) {
        AgentKind.CLAUDE -> {
            val b = newClaude()
            b.startNewChat()
            delay(150)
            val id = b.currentConversation.value?.id ?: error("Could not create the Claude chat")
            s.folder?.let { b.setWorkspaceOfNewChat(it) }
            s.model.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
            s.effort.takeIf { it.isNotBlank() }?.let { b.setEffort(it) }
            // edits run, everything else asks and the team's broker decides by the member's level (09-safety.md)
            if (s.access != Access.TALK && s.access != Access.READ) b.setPermissionMode("acceptEdits")
            b.teamSetup = claudeSetup(s)
            ClaudeSession(b, id)
        }
        AgentKind.CODEX -> {
            val b = newCodex()
            if (b.state.value.isBlocking) b.refreshStatus()
            if (b.state.value.isBlocking) { b.stop(); error("Codex is not available: ${b.state.value.label}") }
            b.teamSetup = codexSetup(s)
            val id = runCatching { b.createChatNow(s.folder, s.model.ifBlank { null }) }.getOrElse { b.stop(); throw it }
            s.effort.takeIf { it.isNotBlank() }?.let { b.selectEffort(it) }
            CodexSession(b, id)
        }
        AgentKind.OPENCODE -> {
            val b = newOpenCode()
            if (b.state.value.isBlocking) b.refreshStatus()
            if (b.state.value.isBlocking) { b.stop(); error("OpenCode is not available: ${b.state.value.label}") }
            applyOpenCodeAgent(s)
            b.teamAgent = openCodeAgentId(s.sessionId)
            b.startNewChat()
            delay(150)
            val id = b.currentConversation.value?.id ?: run { b.stop(); error("Could not create the OpenCode chat") }
            s.folder?.let { b.setWorkspaceOfNewChat(it) }
            s.model.takeIf { it.isNotBlank() }?.let { b.selectModel(it) }
            OpenCodeSession(b, id)
        }
        AgentKind.DSH -> {
            syncGlobalTools(AgentKind.DSH, install = allowGlobal)
            val b = newDsh()
            if (b.state.value.isBlocking) b.refreshStatus()
            if (b.state.value.isBlocking) { b.stop(); error("DeepSeek Harness is not available: ${b.state.value.label}") }
            val id = runCatching { b.createChatNow(s.folder, s.model.ifBlank { null }) }.getOrElse { b.stop(); throw it }
            s.effort.takeIf { it.isNotBlank() }?.let { b.selectEffort(it) }
            DshSession(b, id)
        }
        AgentKind.FX -> {
            val remote = vm.dshPrefs.newChatBoxTarget.value && vm.dshPrefs.isRemoteConfigured()
            val b = newFx(remote)
            val (persona, servers) = fxTeamContext(s, remote)
            // the permanent session id, with its persona and MCP servers attached before session/new
            val id = runCatching { b.createChatNow(s.folder, s.model.ifBlank { null }, persona, servers) }
                .getOrElse { b.stop(); throw it }
            if (remote) vm.dshPrefs.addBoxFxId(id)
            FxSession(b, id)
        }
        AgentKind.AGY -> {
            syncGlobalTools(AgentKind.AGY, install = allowGlobal)
            val id = java.util.UUID.randomUUID().toString()
            val chosen = s.model.ifBlank { vm.agyBackend.selectedModelId.value }
            val enum = AgyHubClient.resolveModelEnum(chosen)
            val ws = s.folder ?: ai.antigem.data.local.LocalEnvironmentManager.getHomeDir(app).absolutePath
            hub.startCascade(id, enum, if (ws.startsWith("file://")) ws else "file://$ws").getOrThrow()
            vm.agyBackend.rememberChatModel(id, chosen)
            AgySession(vm, hub, id, enum)
        }
        AgentKind.LOCAL -> error("On-device chats can't be team members")
    }

    /** Listens to an existing member chat again (after an app restart) with the current [s]. */
    fun attach(agent: AgentKind, nativeId: String, s: Setup): EngineSession = when (agent) {
        AgentKind.CLAUDE -> newClaude().also { it.teamSetup = claudeSetup(s); it.selectConversation(nativeId) }.let { ClaudeSession(it, nativeId) }
        AgentKind.CODEX -> newCodex().also { it.teamSetup = codexSetup(s); it.selectConversation(nativeId) }.let { CodexSession(it, nativeId) }
        AgentKind.OPENCODE -> newOpenCode().also { it.teamAgent = openCodeAgentId(s.sessionId); it.selectConversation(nativeId) }.let { OpenCodeSession(it, nativeId) }
        AgentKind.DSH -> newDsh().also { it.selectConversation(nativeId) }.let { DshSession(it, nativeId) }
        AgentKind.FX -> {
            val remote = vm.fxBackendFor(nativeId) === vm.remoteFxBackend
            val (persona, servers) = fxTeamContext(s, remote)
            // the team context goes in before the session resumes, so the load already carries it
            newFx(remote)
                .also { it.setTeamContext(nativeId, persona, servers) }
                .also { it.selectConversation(nativeId) }
                .let { FxSession(it, nativeId) }
        }
        AgentKind.AGY -> AgySession(vm, hub, nativeId, AgyHubClient.resolveModelEnum(s.model.ifBlank { vm.agyBackend.selectedModelId.value }))
        AgentKind.LOCAL -> error("On-device chats can't be team members")
    }

    /** Agents that only get the persona as a hidden block in the message (no system prompt of their own). */
    fun personaInMessage(agent: AgentKind) = agent == AgentKind.AGY || agent == AgentKind.DSH

    /** Agents whose `team_mcp` is one shared entry: calls carry `me`. */
    fun sharedTools(agent: AgentKind) = agent == AgentKind.AGY || agent == AgentKind.DSH

    // ------------------------------------------------------------------ per agent setup

    private fun newClaude() = ClaudeChatBackend(app, scope, ChatSessionStore(), vm.claudePrefs, ClaudeBridgeClient())

    private fun newCodex() = CodexChatBackend(app, scope, ChatSessionStore(), vm.codexPrefs, CodexBridgeClient(),
        rememberChoices = false, skipQuestions = true).also { it.start() }

    private fun newOpenCode() = OpenCodeChatBackend(app, scope, ChatSessionStore(), vm.openCodePrefs, OpenCodeBridgeClient(),
        rememberChoices = false,
        extraRules = listOf(buildJsonObject { put("action", "question"); put("resource", "*"); put("effect", "deny") })
    ).also { it.start() }

    private fun newDsh() = DshChatBackend(app, scope, ChatSessionStore(), vm.dshPrefs, DshBridgeClient(vm.dshPrefs),
        rememberChoices = false, skipQuestions = true).also { it.start() }

    private fun newFx(remote: Boolean = false) = ai.antigem.data.agent.fx.FxChatBackend(
        app, scope, ChatSessionStore(), ai.antigem.data.agent.fx.FxPreferences(app, remote = remote)
    ).also { it.start() }

    /**
     * The member's persona and ACP MCP servers for fx. On this phone: the scoped Teams server at
     * `/team/s/<token>` with the device header (the same endpoint the other harnesses get, never a token with
     * wider access). On the Box: no servers at all, because there is no scoped relay and the phone's loopback
     * address and device id must never be sent there; the persona says so plainly.
     */
    private fun fxTeamContext(s: Setup, remote: Boolean): Pair<String, JsonArray> {
        if (!TeamCore.teamMcpEnabled(AgentKind.FX)) return s.persona to JsonArray(emptyList())
        if (remote) {
            val note = "This fx session runs on the Cloud Box, where the Teams tools are not available: " +
                "do not call team_message, team_note or any other Teams tool. Answer in the chat; the team runner reads your reply."
            return (s.persona.trimEnd() + "\n\n" + note) to JsonArray(emptyList())
        }
        return s.persona to buildJsonArray {
            add(buildJsonObject {
                put("type", "http")
                put("name", MCP_NAME)
                put("url", "$baseUrl/team/s/${s.token}")
                if (deviceHeaders.isNotEmpty()) put("headers", buildJsonArray {
                    deviceHeaders.forEach { (name, value) ->
                        add(buildJsonObject {
                            put("name", name)
                            put("value", value)
                        })
                    }
                })
            })
        }
    }

    private fun headersJson() = JsonObject(deviceHeaders.mapValues { JsonPrimitive(it.value) })

    /** Claude: the bridge's CrewSpawn. Team tools never ask; Talk = no built-in tools; Read = read tools only. */
    fun claudeSetup(s: Setup): CrewSpawnFrame {
        val teamOn = TeamCore.teamMcpEnabled(AgentKind.CLAUDE)
        return CrewSpawnFrame(
            key = s.key,
            append_system_prompt = s.persona,
            mcp_servers = buildJsonObject {
                if (teamOn) put(MCP_NAME, buildJsonObject {
                    put("type", "http")
                    put("url", "$baseUrl/team/s/${s.token}")
                    put("headers", headersJson())
                })
            },
            strict_mcp = if (s.access == Access.TALK) true else null,
            tools = when (s.access) {
                Access.TALK -> emptyList()
                Access.READ -> listOf("Read", "Grep", "Glob", "WebSearch", "WebFetch", "TodoWrite")
                else -> null
            },
            allowed_tools = if (teamOn) listOf("mcp__$MCP_NAME") else emptyList(),
            // outward commands ask even in auto modes: the broker sends them to Needs you
            ask_tools = ai.antigem.data.teams.safety.Policy.CLAUDE_ASK_RULES
        )
    }

    /** Codex: developer instructions + its own MCP server whose tools are approved without asking. */
    fun codexSetup(s: Setup): CodexChatBackend.TeamThreadSetup {
        val teamOn = TeamCore.teamMcpEnabled(AgentKind.CODEX)
        return CodexChatBackend.TeamThreadSetup(
            instructions = s.persona,
            config = buildJsonObject {
                if (teamOn) put("mcp_servers", buildJsonObject {
                    put(MCP_NAME, buildJsonObject {
                        put("url", "$baseUrl/team/s/${s.token}")
                        if (deviceHeaders.isNotEmpty()) put("http_headers", headersJson())
                        put("default_tools_approval_mode", "approve")
                    })
                })
            }
        )
    }

    /** OpenCode: a hidden agent per session (persona + rules); one shared `antigem_team` server denied to other chats. */
    private suspend fun applyOpenCodeAgent(s: Setup) {
        val teamOn = TeamCore.teamMcpEnabled(AgentKind.OPENCODE)
        val rules = buildJsonArray {
            if (s.access == Access.TALK) add(rule("*", "deny"))
            if (s.access == Access.READ) {
                add(rule("*", "deny"))
                listOf("read", "glob", "grep", "webfetch", "websearch", "skill").forEach { add(rule(it, "allow")) }
            }
            if (teamOn) add(rule("${OPENCODE_SERVER}_*", "allow"))
            // outward commands ask (last match wins): the broker sends them to Needs you
            ai.antigem.data.teams.safety.Policy.OPENCODE_ASK_PREFIXES.forEach { p ->
                add(buildJsonObject { put("action", "shell"); put("resource", "$p*"); put("effect", "ask") })
            }
        }
        val change = buildJsonObject {
            put("agents", buildJsonObject {
                put(openCodeAgentId(s.sessionId), buildJsonObject {
                    put("system", s.persona)
                    put("mode", "primary")
                    put("hidden", true)
                    put("permissions", rules)
                })
            })
            put("servers", buildJsonObject {
                // null removes the entry: with Teams MCP off it does not linger in OpenCode's MCP page
                put(OPENCODE_SERVER, if (teamOn) buildJsonObject {
                    put("type", "remote")
                    put("url", "$baseUrl/team")
                    put("headers", headersJson())
                } else JsonNull)
            })
            put("deny", JsonArray(listOf(JsonPrimitive("${OPENCODE_SERVER}_*"))))
        }
        OpenCodeBridgeClient().crew(change).getOrThrow()
        // the config reload reconnects the MCP servers: give OpenCode a moment before the first prompt
        delay(1500)
    }

    /** Removes a session's hidden OpenCode agent (the session was deleted). */
    suspend fun removeOpenCodeAgent(sessionId: String) {
        OpenCodeBridgeClient().crew(buildJsonObject { put("agents", buildJsonObject { put(openCodeAgentId(sessionId), JsonNull) }) })
            .onFailure { Log.w(TAG, "remove OpenCode agent: ${it.message}") }
    }

    private fun rule(action: String, effect: String) = buildJsonObject { put("action", action); put("resource", "*"); put("effect", effect) }

    /**
     * Keeps the one global entry Antigravity and DeepSeek Harness need in step with the Teams MCP grant: added when it
     * is on (and [install] allows it now), removed when the user turns it off, so it never lingers unmanaged.
     */
    internal suspend fun syncGlobalTools(agent: AgentKind, install: Boolean = true) {
        when (agent) {
            AgentKind.AGY -> if (!TeamCore.teamMcpEnabled(agent)) removeAgyTools() else if (install) ensureAgyTools()
            AgentKind.DSH -> if (!TeamCore.teamMcpEnabled(agent)) removeDshTools() else if (install) ensureDshTools()
            else -> {}
        }
    }

    /** Antigravity's global `antigem_team` MCP entry (only while the Teams MCP grant is on). */
    private fun ensureAgyTools() {
        val url = "$baseUrl/team"
        if (vm.mcpServers.value.any { it.name == GLOBAL_NAME && it.spec?.serverUrl == url }) return
        val spec = ai.antigem.domain.model.McpServerSpec(serverName = GLOBAL_NAME, serverUrl = url, headers = deviceHeaders)
        runCatching { vm.saveMcpServer(spec) }.onFailure { Log.w(TAG, "AGY team tools: ${it.message}") }
    }

    /** Removes only the entry this runner made (same name and URL), never another server the user named antigem_team. */
    private fun removeAgyTools() {
        val ours = vm.mcpServers.value.firstOrNull { it.name == GLOBAL_NAME && it.spec?.serverUrl == "$baseUrl/team" } ?: return
        runCatching { vm.deleteMcpServer(ours.name) }.onFailure { Log.w(TAG, "AGY team tools removal: ${it.message}") }
    }

    /** DeepSeek Harness' global `antigem_team` MCP entry (only while the Teams MCP grant is on). */
    private suspend fun ensureDshTools() {
        val settings = vm.dshBackend.settings
        val cfg = settings.load() ?: return
        val wanted = DshMcpServer(name = GLOBAL_NAME, transport = "streamable-http", url = "$baseUrl/team", headers = deviceHeaders)
        if (cfg.mcp.any { it.name == GLOBAL_NAME && it.url == wanted.url && it.headers == wanted.headers && !it.disabled }) return
        settings.saveMcp(cfg.mcp.filter { it.name != GLOBAL_NAME } + wanted)
        delay(500)
    }

    private suspend fun removeDshTools() {
        val settings = vm.dshBackend.settings
        val cfg = settings.load() ?: return
        val ours = cfg.mcp.filter { it.name == GLOBAL_NAME && it.url == "$baseUrl/team" }
        if (ours.isEmpty()) return
        settings.saveMcp(cfg.mcp - ours.toSet())
        delay(500)
    }

    companion object {
        private const val TAG = "TeamsEngine"
        /** Server name in a member's own MCP config (Claude, Codex): tools show as mcp__team__team_info etc. */
        const val MCP_NAME = "team"
        /** OpenCode's shared server: tool ids antigem_team_team_info etc. */
        const val OPENCODE_SERVER = "antigem_team"
        /** Antigravity's and DeepSeek Harness' global entry. */
        const val GLOBAL_NAME = "antigem_team"

        fun openCodeAgentId(sessionId: String) = "crew-" + sessionId.filter { it.isLetterOrDigit() || it == '-' || it == '_' }.take(60)
    }
}
