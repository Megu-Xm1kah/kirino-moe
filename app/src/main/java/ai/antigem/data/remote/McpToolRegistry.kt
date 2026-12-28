package ai.antigem.data.remote

import org.json.JSONArray

/**
 * The one owner of the in-app MCP server taxonomy: which servers exist, where each is served, which schema and
 * instructions it publishes, and the policy every consumer applies to it (Kirino Ultra Max presets, mini-app reach,
 * blocked groups).
 *
 * It describes only: the JSON-RPC handlers and the tool execution still live in [AndroidLocalBridgeServer].
 * [KirinoMcpAccess], [MiniAppMcpAccess] and [McpManagerMcp] read their policy from here instead of keeping their own
 * copies, so a new server or a new rule is one edit.
 */
object McpToolRegistry {

    /** One in-app MCP server: its MCP identity and the HTTP path the local bridge serves it on. */
    enum class McpEndpoint(val serverName: String, val route: String) {
        BROWSER("browser_mcp", "/browser"),
        TERMINAL("terminal_mcp", "/terminal"),
        NOTES("notes_mcp", "/notes"),
        APP("app_mcp", "/app"),
        CHAT("chat_mcp", "/chat"),
        AGENTS("agents_mcp", "/agents"),
        AUTOMATION("automation_mcp", "/automation"),
        FILES("files_mcp", "/files"),
        THEME("theme_mcp", "/theme"),
        LANGUAGE("language_mcp", "/language"),
        MINI_APP_DEVELOPER("mini_app_developer_mcp", "/mini_app_developer"),
        /** The XFCE/LXQt desktop on Termux:X11: control, desktop apps, display preferences and the AI lock overlay. */
        X11("x11_mcp", "/x11"),
        /** The MCP servers of every harness and the Kirino Ultra Max grants: strictly opt-in, never for mini apps. */
        MCP_MANAGER("mcp_mcp", "/mcp"),
        /** Teams' member tools. In Ultra Max as an opt-in group; never for mini apps (see [AndroidLocalBridgeServer.callMcpInProcess]). */
        TEAM("team_mcp", "/team");

        /** This server's URL on a bridge listening at [baseUrl] (the local loopback or the DSH relay). */
        fun urlAt(baseUrl: String): String = baseUrl.trimEnd('/') + route
    }

    /**
     * What one server is: where its schema and instructions come from, and every policy flag that used to be a
     * separate list somewhere else. [schema] and [instructions] are lambdas so reading the registry never initializes
     * the server objects it points at.
     */
    data class Descriptor(
        /** Builds this server's tools/list schemas; null while the bridge still owns them (terminal). */
        val schema: (suspend () -> JSONArray)? = null,
        /** The initialize instructions this server sends, when it has any. */
        val instructions: (() -> String)? = null,
        /** Requests to this server may carry upload-sized bodies (files_mcp's base64 uploads). */
        val largeBody: Boolean = false,
        /** Never reachable from a mini app, under the server name or [aliases]. */
        val miniAppBlocked: Boolean = false,
        /** Runs commands, drives the phone or reads private data: a mini app needs an OK before each call. */
        val miniAppSensitive: Boolean = false,
        /** Its writing tools need the typed confirmation even though the server itself is not sensitive. */
        val writeGuarded: Boolean = false,
        /** Tools a mini app can never call, whatever its manifest declares. */
        val neverTools: Set<String> = emptySet(),
        /** Tools a mini app may use under a whole-server read-only grant. */
        val readOnlyTools: Set<String> = emptySet(),
        /** Strictly opt-in: no bulk preset turns it on. */
        val optIn: Boolean = false,
        /** Part of the Orchestrator template's server set. */
        val orchestrator: Boolean = false,
        /** Other names this server is known by (today the blocked aliases of team_mcp). */
        val aliases: Set<String> = emptySet(),
    )

    /** The descriptors, one per server. This table is the taxonomy: every accessor below reads it. */
    private val DESCRIPTORS: Map<McpEndpoint, Descriptor> = mapOf(
        McpEndpoint.BROWSER to Descriptor(
            schema = { ai.antigem.ui.browser.mcp.BrowserMcp.tools() },
            instructions = { ai.antigem.ui.browser.mcp.BrowserMcp.INSTRUCTIONS },
            miniAppSensitive = true,
            readOnlyTools = setOf(
                "browser_list_tabs", "browser_read_page", "browser_find", "browser_get_page_text",
                "browser_get_console_logs", "browser_read_network", "browser_wait",
            ),
        ),
        McpEndpoint.TERMINAL to Descriptor(
            miniAppSensitive = true,
            readOnlyTools = setOf("terminal_list_sessions", "terminal_read_output"),
        ),
        McpEndpoint.NOTES to Descriptor(
            schema = { ai.antigem.data.notes.NotesMcp.tools() },
            instructions = { ai.antigem.data.notes.NotesMcp.INSTRUCTIONS },
            writeGuarded = true,
            readOnlyTools = setOf("notes_list", "notes_get"),
        ),
        McpEndpoint.APP to Descriptor(
            schema = { ai.antigem.data.app.KirinoAppMcp.tools() },
            instructions = { ai.antigem.data.app.KirinoAppMcp.INSTRUCTIONS },
            miniAppBlocked = true,
        ),
        McpEndpoint.CHAT to Descriptor(
            schema = { ai.antigem.data.chat.ChatMcp.tools() },
            instructions = { ai.antigem.data.chat.ChatMcp.INSTRUCTIONS },
            miniAppBlocked = true,
            orchestrator = true,
        ),
        McpEndpoint.AGENTS to Descriptor(
            schema = { ai.antigem.data.agents.AgentsMcp.tools() },
            instructions = { ai.antigem.data.agents.AgentsMcp.INSTRUCTIONS },
            miniAppBlocked = true,
            orchestrator = true,
        ),
        McpEndpoint.AUTOMATION to Descriptor(
            schema = { ai.antigem.data.automation.AutomationMcp.tools() },
            instructions = { ai.antigem.data.automation.AutomationMcp.INSTRUCTIONS },
            miniAppBlocked = true,
            orchestrator = true,
        ),
        McpEndpoint.FILES to Descriptor(
            schema = { ai.antigem.data.files.FilesMcp.tools() },
            instructions = { ai.antigem.data.files.FilesMcp.INSTRUCTIONS },
            largeBody = true,
            miniAppBlocked = true,
            orchestrator = true,
        ),
        McpEndpoint.THEME to Descriptor(
            schema = { ai.antigem.theme.ThemeMcp.tools() },
            instructions = { ai.antigem.theme.ThemeMcp.INSTRUCTIONS },
            writeGuarded = true,
            readOnlyTools = setOf("theme_list", "theme_get", "theme_tokens", "theme_export",
                "theme_schema", "theme_inspect", "theme_resolve", "theme_validate", "theme_diff",
                "theme_effect_list", "theme_audit"),
        ),
        McpEndpoint.LANGUAGE to Descriptor(
            schema = { ai.antigem.i18n.LanguageMcp.tools() },
            instructions = { ai.antigem.i18n.LanguageMcp.INSTRUCTIONS },
            writeGuarded = true,
            neverTools = setOf("language_set_ai_reply"),
            readOnlyTools = setOf(
                "language_list", "language_catalog", "language_sections",
                "language_missing", "language_get", "language_export",
            ),
        ),
        McpEndpoint.MINI_APP_DEVELOPER to Descriptor(
            schema = { ai.antigem.ui.miniapps.MiniAppDevMcp.tools() },
            instructions = { ai.antigem.ui.miniapps.MiniAppDevMcp.INSTRUCTIONS },
            miniAppBlocked = true,
        ),
        McpEndpoint.X11 to Descriptor(
            schema = { ai.antigem.data.x11.X11Mcp.tools() },
            instructions = { ai.antigem.data.x11.X11Mcp.INSTRUCTIONS },
            miniAppBlocked = true,
            miniAppSensitive = true,
        ),
        McpEndpoint.MCP_MANAGER to Descriptor(
            schema = { McpManagerMcp.tools() },
            instructions = { McpManagerMcp.INSTRUCTIONS },
            miniAppBlocked = true,
            miniAppSensitive = true,
            optIn = true,
        ),
        McpEndpoint.TEAM to Descriptor(
            // the member tools only: team_admin_* is served on /team/admin in debug builds, never through Ultra Max
            schema = { ai.antigem.data.teams.mcp.TeamTools.tools() },
            instructions = { ai.antigem.data.teams.mcp.TeamMcp.INSTRUCTIONS },
            miniAppBlocked = true,
            writeGuarded = true,
            readOnlyTools = setOf("team_info"),
            aliases = setOf("team", "antigem_team"),
        ),
    )

    // ------------------------------------------------------------------ identity

    /** The server served at [path], if any ("/team" also covers "/team/..."). */
    fun serverForPath(path: String): McpEndpoint? = when {
        path == "/team" || path.startsWith("/team/") -> McpEndpoint.TEAM
        else -> McpEndpoint.entries.firstOrNull { it.route == path }
    }

    /** Paths answered as MCP before they had a server: kept so their error shape does not change. */
    private val LEGACY_MCP_PATHS = setOf("/jarvis")

    /** Whether [path] is answered as an MCP endpoint (the JSON-RPC error shape depends on it). */
    fun isMcpPath(path: String): Boolean = serverForPath(path) != null || path in LEGACY_MCP_PATHS

    /** A server by its exact MCP name (aliases are only for the mini-app blocked check). */
    fun endpointFor(name: String): McpEndpoint? = McpEndpoint.entries.firstOrNull { it.serverName == name }

    /** The descriptor of [endpoint]. */
    fun descriptorOf(endpoint: McpEndpoint): Descriptor = DESCRIPTORS.getValue(endpoint)

    /** This server's tools/list schemas, or null when the bridge still owns them. */
    suspend fun toolsOf(endpoint: McpEndpoint): JSONArray? = descriptorOf(endpoint).schema?.invoke()

    /** This server's initialize instructions, or null when it has none. */
    fun instructionsOf(endpoint: McpEndpoint): String? = descriptorOf(endpoint).instructions?.invoke()

    /** Whether requests to the server at [path] may carry upload-sized bodies. */
    fun acceptsLargeBody(path: String): Boolean =
        serverForPath(path)?.let { descriptorOf(it).largeBody } == true

    // ------------------------------------------------------------------ tool ownership

    /** One dispatch prefix group: the tool names one server serves through [AndroidLocalBridgeServer.executeMcpToolCall]. */
    private data class ToolRoute(val server: McpEndpoint, val prefixes: List<String>, val names: Set<String> = emptySet()) {
        fun matches(tool: String): Boolean = tool in names || prefixes.any { tool.startsWith(it) }
    }

    /** In the bridge's dispatch order: the first match wins, exactly like the if-chain it replaces. */
    private val TOOL_ROUTES = listOf(
        ToolRoute(McpEndpoint.NOTES, listOf("notes_")),
        ToolRoute(McpEndpoint.APP, listOf("app_")),
        ToolRoute(McpEndpoint.CHAT, listOf("chat_"), setOf("cloud_pull_file", "cloud_status", "cloud_sleep")),
        ToolRoute(McpEndpoint.AGENTS, listOf("agent_", "model_")),
        ToolRoute(McpEndpoint.AUTOMATION, listOf("schedule_", "routine_", "attention_")),
        ToolRoute(McpEndpoint.FILES, listOf("checkpoint_", "file_diff_")),
        ToolRoute(McpEndpoint.THEME, listOf("theme_")),
        ToolRoute(McpEndpoint.LANGUAGE, listOf("language_")),
        ToolRoute(McpEndpoint.X11, listOf("x11_")),
        ToolRoute(McpEndpoint.MCP_MANAGER, listOf("mcp_")),
        ToolRoute(McpEndpoint.MINI_APP_DEVELOPER, listOf("miniapp_")),
        ToolRoute(McpEndpoint.BROWSER, listOf("browser_")),
        ToolRoute(McpEndpoint.TERMINAL, listOf("terminal_")),
    )

    /** The server that owns [toolName] in the bridge's dispatch, or null when the bridge's local tools answer it. */
    fun ownerOf(toolName: String): McpEndpoint? = TOOL_ROUTES.firstOrNull { it.matches(toolName) }?.server

    // ------------------------------------------------------------------ policy

    /** Tools that Kirino's schemas mark readOnlyHint; a different policy from a server's [Descriptor.readOnlyTools]. */
    val ANNOTATED_READ_ONLY_TOOLS = setOf(
        "app_screen", "app_state", "app_wait", "app_ui_snapshot", "app_ui_find", "app_ui_wait",
        "chat_list", "chat_status", "chat_messages", "chat_search", "chat_models",
        "agent_list", "model_quota",
        "schedule_list", "cloud_status",
    )

    /** Tools that act on the user's chats or projects beyond changing a page (the picker's S tier). */
    val SENSITIVE_TOOLS = setOf(
        "schedule_create", "checkpoint_restore", "chat_approve", "chat_reject", "chat_delete",
        "cloud_pull_file", "cloud_sleep",
    )

    /** Strictly opt-in groups: no bulk preset turns them on. */
    val OPT_IN_SERVERS: Set<String> =
        McpEndpoint.entries.filter { descriptorOf(it).optIn }.map { it.serverName }.toSet()

    /** The Orchestrator template's server set. */
    val ORCHESTRATOR_SERVERS: Set<String> =
        McpEndpoint.entries.filter { descriptorOf(it).orchestrator }.map { it.serverName }.toSet()

    /**
     * Everything a mini app may never reach, under the server names and their blocked aliases: installing plugins,
     * controlling the app, building mini apps, team membership (also `team` / `antigem_team`), agent accounts,
     * automation, project files, chats, the X11 desktop and the MCP configs.
     */
    val MINI_APP_BLOCKED: Set<String> = McpEndpoint.entries
        .filter { descriptorOf(it).miniAppBlocked }
        .flatMap { listOf(it.serverName) + descriptorOf(it).aliases }
        .toSet()

    /** Name parts that make any server (even an unknown one) sensitive to a mini app. */
    private val SENSITIVE_NAME_PARTS = listOf("terminal", "browser", "shell")

    /** Whether a mini app may never reach [server] (its name or a blocked alias). */
    fun isMiniAppBlocked(server: String): Boolean =
        endpointFor(server)?.let { descriptorOf(it).miniAppBlocked } == true ||
            McpEndpoint.entries.any { server in descriptorOf(it).aliases }

    /** A server that runs commands, drives the phone or reads private data. */
    fun isMiniAppSensitive(server: String): Boolean =
        endpointFor(server)?.let { descriptorOf(it).miniAppSensitive } == true ||
            SENSITIVE_NAME_PARTS.any { server.contains(it) }

    /**
     * Whether a mini app needs the typed confirmation and, by default, an OK before calling [tool] of [server]
     * (null: the whole server): a sensitive server, or a writing tool of a write-guarded one.
     */
    fun isMiniAppSensitiveTool(server: String, tool: String?): Boolean {
        if (isMiniAppSensitive(server)) return true
        val endpoint = endpointFor(server) ?: return false
        val descriptor = descriptorOf(endpoint)
        if (!descriptor.writeGuarded) return false
        return tool == null || tool !in descriptor.readOnlyTools
    }

    /** Whether a mini app may never call [tool] of [server], whatever its manifest says. */
    fun isNeverTool(server: String, tool: String): Boolean =
        endpointFor(server)?.let { tool in descriptorOf(it).neverTools } == true

    /** Whether [tool] only reads: its own readOnlyHint ([annotated]) or the server's built-in list. */
    fun isReadOnly(server: String, tool: String, annotated: Boolean): Boolean =
        annotated || endpointFor(server)?.let { tool in descriptorOf(it).readOnlyTools } == true

    /** The picker's sensitive flag: a mini-app-sensitive call, or one of Kirino's own sensitive tools. */
    fun isSensitiveTool(server: String, tool: String): Boolean =
        isMiniAppSensitiveTool(server, tool) || tool in SENSITIVE_TOOLS
}
