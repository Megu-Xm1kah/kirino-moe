package ai.antigem.data.remote

import android.app.Application
import android.content.Context
import ai.antigem.BuildConfig
import ai.antigem.data.agent.ChatSessionStore
import ai.antigem.data.agent.codex.CodexBridgeClient
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.codex.CodexPreferences
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshBridgeClient
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.dsh.DshMcpServer
import ai.antigem.data.agent.opencode.OpenCodeBridgeClient
import ai.antigem.data.daemon.IdeApiClient
import ai.antigem.data.local.chroot.ChrootManager
import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray as KJsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import org.json.JSONArray
import org.json.JSONObject

/**
 * mcp_mcp: the MCP servers of Kirino's harnesses (agy, opencode, codex, dsh) as a management surface, plus the
 * Kirino Ultra Max per-harness tool grants. It reads and writes each harness's own config through the same APIs its
 * settings page uses, and never prints a secret header or environment value.
 *
 * Served by AndroidLocalBridgeServer at /mcp, included in the aggregated Kirino Ultra Max endpoint as a strictly
 * opt-in group, and never reachable from a mini app. Disabling or deleting the Kirino connection itself requires
 * force_self=true.
 */
object McpManagerMcp {

    const val INSTRUCTIONS = "Manages the MCP servers of Kirino's harnesses (agy, opencode, codex, dsh): list them " +
        "(mcp_list), create or update one (mcp_upsert), turn one on or off (mcp_toggle), delete one (mcp_delete), and " +
        "reload one (mcp_refresh). It also manages which Kirino Ultra Max tool groups an agent may use " +
        "(mcp_kirino_groups, mcp_kirino_set). Secret headers and environment values are shown redacted. Turning off or " +
        "deleting the Kirino connection itself, or removing mcp_mcp from a profile, needs force_self=true."

    private enum class Agent(val id: String) {
        AGY("agy"), OPENCODE("opencode"), CODEX("codex"), DSH("dsh");

        companion object {
            fun parse(value: String): Agent =
                entries.firstOrNull { it.id == value.trim().lowercase() }
                    ?: error("agent must be one of ${entries.joinToString { it.id }} (got \"$value\")")
        }
    }

    /** The MCP entries that are this app's own connection: guarded against turning them off or deleting them. */
    private val SELF_SERVERS = setOf("kirino", "mcp_mcp")

    /** Header, environment, URL or CLI names whose value is never printed. */
    private val SECRET_NAME = Regex("(?i)(authorization|api[-_]?key|token|secret|password|credential|cookie|device[-_]?id|x-kirino-mcp-key)")

    /** Values that are a credential whatever they are called (provider keys, GitHub/Slack tokens, JWTs, bearer). */
    private val SECRET_VALUE = Regex("^(sk-|ghp_|gho_|xox[baprs]-|AKIA|ya29\\.|eyJ|Bearer\\s)", RegexOption.IGNORE_CASE)

    /** Server names reach harness config files and URLs, so keep them to one safe path segment. */
    private val SERVER_NAME = Regex("[A-Za-z0-9._-]+")

    // ------------------------------------------------------------------ tools

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun arrayProp(description: String) = JSONObject().apply {
        put("type", "array"); put("items", JSONObject().put("type", "string")); put("description", description)
    }

    private fun mapProp(description: String) = JSONObject().apply {
        put("type", "object"); put("additionalProperties", JSONObject().put("type", "string")); put("description", description)
    }

    private fun commandProp() = JSONObject().apply {
        put("type", JSONArray().put("string").put("array"))
        put("items", JSONObject().put("type", "string"))
        put("description", "The executable, or the full argv as an array. args are appended.")
    }

    private fun tool(
        name: String, description: String, readOnly: Boolean, required: List<String> = emptyList(),
        vararg props: Pair<String, JSONObject>
    ) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
            put("additionalProperties", false)
        })
        put("annotations", JSONObject().put("readOnlyHint", readOnly))
    }

    private val AGENT_ENUM = listOf("agy", "opencode", "codex", "dsh")

    fun tools(): JSONArray = KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("mcp_list",
            "List the MCP servers configured for one harness or all of them (agy, opencode, codex, dsh): name, " +
                "transport (stdio/http/sse), whether it is enabled, its live status, command/args or URL, tool count " +
                "where the harness reports it, and redacted headers/env.",
            true, emptyList(),
            "agent" to prop("string", "Which harness (default all).", AGENT_ENUM + "all"),
            "fresh" to prop("boolean", "Bypass the 15 s per-agent status cache and probe live (default false).")))
        put(tool("mcp_upsert",
            "Create or replace an MCP server on one harness. Pass command (local/stdio) or url (remote/http/sse); " +
                "the transport is inferred when omitted. enabled=false adds it turned off. Replacing Kirino's own " +
                "entry (kirino or mcp_mcp) needs force_self=true.",
            false, listOf("agent", "name"),
            "agent" to prop("string", "Which harness to write.", AGENT_ENUM),
            "name" to prop("string", "Server name (letters, digits, '.', '_' and '-')."),
            "transport" to prop("string", "local/stdio or remote/http/sse (inferred from command vs url).",
                listOf("local", "stdio", "remote", "http", "sse")),
            "command" to commandProp(),
            "args" to arrayProp("Arguments appended to command."),
            "env" to mapProp("Environment variables for a local server."),
            "url" to prop("string", "The server URL for a remote server."),
            "headers" to mapProp("HTTP headers for a remote server."),
            "enabled" to prop("boolean", "Turn it on (default true)."),
            "force_self" to prop("boolean", "Allow replacing the Kirino connection's own entry (kirino or mcp_mcp) (default false).")))
        put(tool("mcp_toggle",
            "Turn one MCP server on or off on a harness. Refuses to turn off the Kirino connection (kirino or " +
                "mcp_mcp) unless force_self=true.",
            false, listOf("agent", "name", "enabled"),
            "agent" to prop("string", "Which harness.", AGENT_ENUM),
            "name" to prop("string", "Server name."),
            "enabled" to prop("boolean", "true turns it on, false turns it off."),
            "force_self" to prop("boolean", "Allow turning off the Kirino connection itself (default false).")))
        put(tool("mcp_delete",
            "Delete one MCP server from a harness. Refuses to delete the Kirino connection (kirino or mcp_mcp) " +
                "unless force_self=true.",
            false, listOf("agent", "name"),
            "agent" to prop("string", "Which harness.", AGENT_ENUM),
            "name" to prop("string", "Server name."),
            "force_self" to prop("boolean", "Allow deleting the Kirino connection itself (default false).")))
        put(tool("mcp_refresh",
            "Reload a harness's MCP servers and report the current list. AGY refreshes its daemon (optionally " +
                "reporting one server); Codex reloads its MCP servers; OpenCode and dsh re-read their config.",
            false, listOf("agent"),
            "agent" to prop("string", "Which harness.", AGENT_ENUM),
            "name" to prop("string", "AGY only: report this server after the refresh.")))
        put(tool("mcp_kirino_groups",
            "List the Kirino Ultra Max tool groups this agent may use, with enabled/total counts per group and the " +
                "available presets (orchestrator, read_only, app_control, all, none).",
            true, listOf("agent"),
            "agent" to prop("string", "The Kirino profile. Claude has its own MCP settings, not an Ultra Max profile.",
                AGENT_ENUM + "claude")))
        put(tool("mcp_kirino_set",
            "Change this agent's Kirino Ultra Max grants: apply a preset, add/remove whole groups, or add/remove " +
                "single tools (server/tool or a unique tool name). Removing mcp_mcp needs force_self=true.",
            false, listOf("agent"),
            "agent" to prop("string", "The Kirino profile. Claude has its own MCP settings, not an Ultra Max profile.",
                AGENT_ENUM + "claude"),
            "preset" to prop("string", "Replace the grants with a preset (orchestrator = chat, agents, automation and files; all skips strictly opt-in groups).",
                listOf("orchestrator", "read_only", "app_control", "all", "none")),
            "add_groups" to arrayProp("Group names to turn on (e.g. files_mcp)."),
            "remove_groups" to arrayProp("Group names to turn off."),
            "add_tools" to arrayProp("Tools to turn on (server/tool, or a unique tool name)."),
            "remove_tools" to arrayProp("Tools to turn off."),
            "force_self" to prop("boolean", "Allow dropping mcp_mcp from this profile (default false).")))
    })

    // ------------------------------------------------------------------ dispatch

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject = try {
        val result = when (name) {
            "mcp_list" -> list(context, args)
            "mcp_upsert" -> upsert(context, args)
            "mcp_toggle" -> toggle(context, args)
            "mcp_delete" -> delete(context, args)
            "mcp_refresh" -> refresh(context, args)
            "mcp_kirino_groups" -> kirinoGroups(context, args)
            "mcp_kirino_set" -> kirinoSet(context, args)
            else -> error("Unknown mcp_mcp tool \"$name\".")
        }
        // every answer is an MCP content result: a payload tool is wrapped here, once
        if (result.has("content")) result else json(result)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        failure(e.message ?: e.javaClass.simpleName)
    }

    // ------------------------------------------------------------------ list

    /** Snapshot of one agent's successful listing: [snapshot] is the JSONArray text, parsed fresh on every read. */
    private data class CachedAgentList(val snapshot: String, val fetchedAtMs: Long)

    /** Cache key: the agent plus the host it was probed against, so switching hosts never serves the old host's list. */
    private data class CacheKey(val agent: Agent, val hostKey: String)

    /** Successful lists per agent+host, short-lived so a repeated mcp_list does not re-probe slow harnesses. */
    private val CACHE_TTL_MS = 15_000L
    // one lock guards the cache map, the generation counter and every check-then-insert on them
    private val cacheLock = Any()
    private val listCache = HashMap<CacheKey, CachedAgentList>()
    // bumped under cacheLock on every invalidation: a probe that started before it may not write stale data
    private var cacheGeneration = 0L

    /** Drops the cached list for [agent] (or every agent when null): called on every mutation and refresh. */
    private fun invalidateCache(agent: Agent? = null) {
        synchronized(cacheLock) {
            cacheGeneration++
            if (agent == null) listCache.clear() else listCache.keys.removeAll { it.agent == agent }
        }
    }

    /** The host identity an agent's list is probed against (the normalized remote host for Cloud, "local" otherwise). */
    private fun hostKeyFor(agent: Agent, dshPrefs: DshPreferences?): String = when (agent) {
        Agent.DSH -> CloudCooldownTracker.hostKeyFor(dshPrefs?.remoteUrl?.value).ifBlank { "local" }
        else -> "local"
    }

    private suspend fun list(context: Context, args: JSONObject): JSONObject {
        val requested = args.optString("agent", "all").trim().lowercase().ifBlank { "all" }
        val agents = if (requested == "all") Agent.entries else listOf(Agent.parse(requested))
        val fresh = args.optBoolean("fresh", false)
        // every requested agent is probed concurrently; awaitAll keeps the deterministic Agent.entries order
        val entries = coroutineScope {
            agents.map { agent ->
                async {
                    val entry = JSONObject().put("agent", agent.id)
                    val startedAt = System.currentTimeMillis()
                    // one prefs instance for this probe: the cache key host and the dsh call see the same remote config
                    val dshPrefs = if (agent == Agent.DSH) DshPreferences(context) else null
                    val hostKey = hostKeyFor(agent, dshPrefs)
                    val key = CacheKey(agent, hostKey)
                    val hit = if (fresh) null else synchronized(cacheLock) {
                        listCache[key]?.takeIf { startedAt - it.fetchedAtMs < CACHE_TTL_MS }
                    }
                    if (hit != null) {
                        entry.put("servers", JSONArray(hit.snapshot))
                        entry.put("cached", true)
                        entry.put("duration_ms", System.currentTimeMillis() - startedAt)
                    } else {
                        try {
                            // the generation is read under the same lock that bumps it and guards the insert below:
                            // a mutation/refresh/cloud-switch during the probe makes this result skip the cache
                            val gen = synchronized(cacheLock) { cacheGeneration }
                            val servers = listAgent(context, agent, dshPrefs)
                            synchronized(cacheLock) {
                                // only store when nothing invalidated since the probe started AND the host this
                                // probe was keyed for is still the configured one (a cloud switch mid-probe)
                                val currentHost = hostKeyFor(agent, if (agent == Agent.DSH) DshPreferences(context) else null)
                                if (cacheGeneration == gen && currentHost == hostKey) {
                                    // only successful results are cached, so a recovered harness answers immediately
                                    listCache[key] = CachedAgentList(servers.toString(), System.currentTimeMillis())
                                }
                            }
                            entry.put("servers", servers)
                            entry.put("cached", false)
                            entry.put("duration_ms", System.currentTimeMillis() - startedAt)
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            entry.put("error", e.message ?: e.javaClass.simpleName)
                            entry.put("cached", false)
                            entry.put("duration_ms", System.currentTimeMillis() - startedAt)
                        }
                    }
                    entry
                }
            }.awaitAll()
        }
        val output = JSONArray()
        entries.forEach { output.put(it) }
        return json(JSONObject().put("agents", output))
    }

    private suspend fun listAgent(context: Context, agent: Agent, dshPrefs: DshPreferences? = null): JSONArray = when (agent) {
        Agent.AGY -> agyList()
        Agent.OPENCODE -> openCodeList()
        Agent.CODEX -> codexList(context)
        // the probe uses the same captured prefs whose URL produced this probe's cache key
        Agent.DSH -> dshList(context, dshPrefs ?: DshPreferences(context))
    }

    private fun server(
        name: String, transport: String, enabled: Boolean, status: String?, command: String = "",
        args: List<String> = emptyList(), env: Map<String, String> = emptyMap(), url: String = "",
        headers: Map<String, String> = emptyMap(), toolsCount: Int? = null, error: String? = null
    ) = JSONObject().apply {
        put("name", name)
        put("transport", transport)
        put("enabled", enabled)
        status?.takeIf { it.isNotBlank() }?.let { put("status", it) }
        if (command.isNotBlank()) put("command", command)
        if (args.isNotEmpty()) put("args", JSONArray(redactArgv(args)))
        if (url.isNotBlank()) put("url", redactUrl(url))
        if (env.isNotEmpty()) put("env", redacted(env))
        if (headers.isNotEmpty()) put("headers", redacted(headers))
        toolsCount?.let { put("tools_count", it) }
        error?.takeIf { it.isNotBlank() }?.let { put("error", it) }
    }

    private fun redacted(values: Map<String, String>): JSONObject = JSONObject().apply {
        values.forEach { (key, value) ->
            put(key, if (SECRET_NAME.containsMatchIn(key) || SECRET_VALUE.containsMatchIn(value)) "<redacted>" else value)
        }
    }

    /** Masks URL userinfo, every query value (and bare query tokens) and the whole fragment: a credential there never prints. */
    private fun redactUrl(raw: String): String {
        if (raw.isBlank()) return raw
        val hash = raw.indexOf('#')
        val withoutFragment = if (hash >= 0) raw.substring(0, hash) else raw
        val queryStart = withoutFragment.indexOf('?')
        val rawBase = if (queryStart >= 0) withoutFragment.substring(0, queryStart) else withoutFragment
        val base = Regex("(?i)(://)[^/@\\s]+@").replace(rawBase) { m -> m.groupValues[1] + "<redacted>@" }
        val cleanQuery = if (queryStart >= 0) {
            val query = withoutFragment.substring(queryStart + 1)
            "?" + query.split('&').joinToString("&") { part ->
                when {
                    part.isEmpty() -> ""
                    part.contains('=') -> "${part.substringBefore('=')}=<redacted>"
                    else -> "<redacted>"
                }
            }
        } else ""
        return base + cleanQuery + if (hash >= 0) "#<redacted>" else ""
    }

    /**
     * Masks the value of a secret-looking CLI argument: `--api-key x`, `--token=x`, `Authorization: ...`,
     * `MY_TOKEN=...`, and URLs embedded in an argument.
     */
    private fun redactArgv(argv: List<String>): List<String> {
        val out = mutableListOf<String>()
        var hideNext = false
        for (arg in argv) {
            if (hideNext && !arg.startsWith("-")) {
                out += "<redacted>"
                hideNext = false
                continue
            }
            hideNext = false
            if (arg.startsWith("http://") || arg.startsWith("https://")) {
                out += redactUrl(arg)
                continue
            }
            val eq = arg.indexOf('=')
            if (eq > 0) {
                val key = arg.substring(0, eq)
                val value = arg.substring(eq + 1)
                if (SECRET_NAME.containsMatchIn(key.trimStart('-', '/'))) {
                    out += "$key=<redacted>"
                    continue
                }
                if (value.startsWith("http://") || value.startsWith("https://")) {
                    out += "$key=${redactUrl(value)}"
                    continue
                }
                if (SECRET_VALUE.containsMatchIn(value)) {
                    out += "$key=<redacted>"
                    continue
                }
            }
            val colon = arg.indexOf(':')
            if (colon > 0 && SECRET_NAME.containsMatchIn(arg.substring(0, colon))) {
                out += arg.substring(0, colon) + ": <redacted>"
                continue
            }
            if (arg.startsWith("-") && SECRET_NAME.containsMatchIn(arg.trimStart('-'))) {
                out += arg
                hideNext = true
                continue
            }
            out += if (SECRET_VALUE.containsMatchIn(arg)) "<redacted>" else arg
        }
        return out
    }

    private fun shortStatus(status: String?): String? =
        status?.removePrefix("MCP_SERVER_STATUS_")?.lowercase()?.takeIf { it.isNotBlank() && it != "unknown" }

    // ---- AGY

    /** Parses AGY's config: an explicitly empty file is empty, a malformed one is an error (never silently dropped). */
    private fun parseAgyConfig(raw: String): JSONObject {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return JSONObject()
        if (!trimmed.startsWith("{")) error("AGY's mcp_config.json is not a JSON object")
        return runCatching { JSONObject(trimmed) }
            .getOrElse { error("AGY's mcp_config.json could not be parsed: ${it.message}") }
    }

    /** The config for a write: a failed read or parse aborts, so an existing server list is never erased. */
    private suspend fun readAgyConfigForWrite(): JSONObject {
        val raw = IdeApiClient.getMcpConfig()
            ?: error("Could not read AGY's mcp_config.json (the IDE daemon may be offline); nothing was changed.")
        return runCatching { parseAgyConfig(raw) }
            .getOrElse { error("${it.message}; nothing was changed.") }
    }

    private fun agyServers(config: JSONObject): JSONObject = config.optJSONObject("mcpServers") ?: JSONObject()

    /** The servers object of a write: a malformed `mcpServers` is an error, never replaced by an empty one. */
    private fun agyServersForWrite(config: JSONObject): JSONObject {
        if (!config.has("mcpServers")) return JSONObject().also { config.put("mcpServers", it) }
        return config.opt("mcpServers") as? JSONObject
            ?: error("AGY's mcp_config.json has a malformed \"mcpServers\" field (not an object); nothing was changed.")
    }

    private suspend fun agyList(): JSONArray {
        val live: List<ai.antigem.domain.model.McpServerState> =
            AgyHubClient().getMcpServerStates().getOrElse { emptyList<ai.antigem.domain.model.McpServerState>() }
        val raw = IdeApiClient.getMcpConfig()
        val servers = agyServers(raw?.let { parseAgyConfig(it) } ?: JSONObject())
        if (raw == null && live.isEmpty()) error("AGY's mcp_config.json could not be read (is the IDE daemon running?)")
        val names = LinkedHashSet<String>()
        val keys = servers.keys()
        while (keys.hasNext()) names += keys.next()
        live.map { it.name }.filter { it.isNotBlank() }.forEach { names += it }
        return JSONArray().apply {
            for (name in names.sortedBy { it.lowercase() }) {
                val entry = servers.optJSONObject(name)
                val state = live.firstOrNull { it.name.equals(name, ignoreCase = true) }
                val spec = state?.spec
                val command = spec?.command?.takeIf { it.isNotBlank() } ?: entry?.optString("command").orEmpty()
                val args = spec?.args?.takeIf { it.isNotEmpty() } ?: stringList(entry?.optJSONArray("args"))
                val env = spec?.env?.takeIf { it.isNotEmpty() } ?: stringMap(entry?.optJSONObject("env"))
                val url = spec?.serverUrl?.takeIf { it.isNotBlank() }
                    ?: entry?.optString("serverUrl")?.takeIf { it.isNotBlank() }
                    ?: entry?.optString("url").orEmpty()
                val headers = spec?.headers?.takeIf { it.isNotEmpty() } ?: stringMap(entry?.optJSONObject("headers"))
                val disabled = entry?.optBoolean("disabled", false) ?: false
                val enabled = state?.isEnabled ?: !disabled
                put(server(
                    name = name,
                    transport = if (url.isNotBlank()) "sse" else "stdio",
                    enabled = enabled,
                    status = if (!enabled) "disabled" else shortStatus(state?.status),
                    command = command, args = args, env = env, url = url, headers = headers,
                    toolsCount = state?.tools?.size,
                    error = state?.error
                ))
            }
        }
    }

    // ---- OpenCode

    private suspend fun openCodeList(): JSONArray {
        val servers = OpenCodeBridgeClient().mcpList().getOrThrow()
        return JSONArray().apply {
            for (s in servers) {
                val config = s.config
                val command = config.jarray("command").mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                val url = config.jstr("url").orEmpty()
                put(server(
                    name = s.name,
                    transport = if (config.jstr("type") == "local" || command.isNotEmpty()) "stdio" else "http",
                    enabled = s.status != "disabled",
                    status = s.status ?: if (s.saved) "configured" else null,
                    command = command.firstOrNull().orEmpty(), args = command.drop(1),
                    env = config.jobj("environment").stringMap(), url = url,
                    headers = config.jobj("headers").stringMap(),
                    toolsCount = s.tools.size.takeIf { it > 0 }, error = s.error
                ))
            }
        }
    }

    // ---- Codex

    private fun codexBackend(context: Context): CodexChatBackend {
        val app = context.applicationContext as? Application
            ?: error("Codex MCP management needs the app's Application context")
        return CodexChatBackend(
            app, CoroutineScope(SupervisorJob() + Dispatchers.IO), ChatSessionStore(), CodexPreferences(app),
            CodexBridgeClient(), rememberChoices = false
        )
    }

    private suspend fun codexList(context: Context): JSONArray {
        val servers = codexBackend(context).mcpList().getOrThrow()
        return JSONArray().apply {
            for (s in servers) {
                val config = s.config
                val url = config.jstr("url").orEmpty()
                put(server(
                    name = s.name,
                    transport = if (url.isNotBlank()) "http" else "stdio",
                    enabled = config.jbool("enabled") != false,
                    status = s.status,
                    command = config.jstr("command").orEmpty(),
                    args = config.jarray("args").mapNotNull { (it as? JsonPrimitive)?.contentOrNull },
                    env = config.jobj("env").stringMap(), url = url,
                    headers = config.jobj("http_headers").stringMap(),
                    toolsCount = s.toolCount, error = s.error
                ))
            }
        }
    }

    // ---- DeepSeek Harness

    private suspend fun dshList(context: Context, prefs: DshPreferences = DshPreferences(context)): JSONArray {
        val servers = DshBridgeClient(prefs).config().getOrThrow().mcp
        return JSONArray().apply {
            for (s in servers) {
                put(server(
                    name = s.name,
                    transport = if (s.transport == "stdio") "stdio" else "http",
                    enabled = !s.disabled,
                    status = if (s.disabled) "disabled" else "configured",
                    command = s.command, args = s.args, env = s.env, url = s.url, headers = s.headers
                ))
            }
        }
    }

    // ------------------------------------------------------------------ upsert

    private data class Spec(
        val name: String,
        val remote: Boolean,
        val transport: String,
        val argv: List<String>,
        val env: Map<String, String>,
        val url: String,
        val headers: Map<String, String>,
        val enabled: Boolean
    )

    private fun parseSpec(args: JSONObject): Spec {
        val name = args.reqString("name")
        if (!SERVER_NAME.matches(name)) error("name may only use letters, digits, '.', '_' and '-' (got \"$name\")")
        val command = when (val raw = args.opt("command")) {
            is String -> listOf(raw)
            is JSONArray -> (0 until raw.length()).map { raw.optString(it) }.filter { it.isNotBlank() }
            null, JSONObject.NULL -> emptyList()
            else -> error("command must be a string or an array of strings")
        }
        val argv = command + args.stringArray("args")
        val url = args.optString("url").trim()
        val requested = args.optString("transport").trim().lowercase()
        val remote = when (requested) {
            "remote", "http", "sse" -> true
            "local", "stdio" -> false
            "" -> url.isNotBlank()
            else -> error("transport must be local, stdio, remote, http or sse")
        }
        if (remote && url.isBlank()) error("url is required for a remote server")
        if (!remote && argv.isEmpty()) error("command is required for a local server")
        return Spec(
            name = name,
            remote = remote,
            transport = if (!remote) "stdio" else if (requested == "sse") "sse" else "http",
            argv = argv,
            env = stringMap(args.optJSONObject("env")),
            url = url,
            headers = stringMap(args.optJSONObject("headers")),
            enabled = args.optBoolean("enabled", true)
        )
    }

    private suspend fun upsert(context: Context, args: JSONObject): JSONObject {
        val agent = Agent.parse(args.reqString("agent"))
        val spec = parseSpec(args)
        if (!args.optBoolean("force_self", false) && spec.name.lowercase() in SELF_SERVERS) {
            return failure(
                "Refusing to change '${spec.name}': it is the Kirino MCP connection this tool runs through. " +
                    "Pass force_self=true if you really mean it."
            )
        }
        val result = when (agent) {
            Agent.AGY -> agyUpsert(spec)
            Agent.OPENCODE -> openCodeUpsert(spec)
            Agent.CODEX -> codexUpsert(context, spec)
            Agent.DSH -> dshUpsert(context, spec)
        }
        invalidateCache(agent)
        return result
    }

    private suspend fun agyUpsert(spec: Spec): JSONObject {
        val config = readAgyConfigForWrite()
        val servers = agyServersForWrite(config)
        val existed = servers.has(spec.name)
        val entry = JSONObject()
        if (spec.remote) {
            entry.put("serverUrl", spec.url)
            if (spec.headers.isNotEmpty()) entry.put("headers", JSONObject(spec.headers))
        } else {
            entry.put("command", spec.argv.first())
            if (spec.argv.size > 1) entry.put("args", JSONArray(spec.argv.drop(1)))
            val env = agyStdioEnv(spec.env)
            if (env.isNotEmpty()) entry.put("env", JSONObject(env))
        }
        if (!spec.enabled) entry.put("disabled", true)
        servers.put(spec.name, entry)
        if (!IdeApiClient.saveMcpConfig(config.toString(2))) error("AGY did not save mcp_config.json")
        val refresh = runCatching { AgyHubClient().refreshMcpServers() }
        return mutation("agy", spec, if (existed) "updated" else "created", warning = refresh.exceptionOrNull()?.message)
    }

    /**
     * Termux stdio binaries need their loader and PATH on Android. The same defaults AGY's settings page writes
     * (AgyMcpManager.saveMcpServer), so a server added here can actually start.
     */
    private fun agyStdioEnv(env: Map<String, String>): Map<String, String> {
        val out = env.toMutableMap()
        if (!AuthPreferences.currentRemoteMode && !ChrootManager.isActiveNow()) {
            if ("LD_PRELOAD" !in out) out["LD_PRELOAD"] = "/data/data/${BuildConfig.APPLICATION_ID}/files/usr/lib/libtermux-exec.so"
            if ("PATH" !in out) out["PATH"] = "/data/data/${BuildConfig.APPLICATION_ID}/files/home/.local/bin:" +
                "/data/data/${BuildConfig.APPLICATION_ID}/files/usr/bin:/system/bin"
        }
        return out
    }

    private suspend fun openCodeUpsert(spec: Spec): JSONObject {
        val client = OpenCodeBridgeClient()
        val existed = runCatching { spec.name in client.mcpServers().getOrThrow() }.getOrDefault(false)
        if (spec.remote) client.addRemoteMcp(spec.name, spec.url, spec.headers).getOrThrow()
        else client.addLocalMcp(spec.name, spec.argv, spec.env).getOrThrow()
        // an updated server may still be in OpenCode's "off" list: adding the config does not turn it back on
        client.setMcpEnabled(spec.name, spec.enabled).getOrThrow()
        return mutation("opencode", spec, if (existed) "updated" else "created")
    }

    private suspend fun codexUpsert(context: Context, spec: Spec): JSONObject {
        val backend = codexBackend(context)
        val existed = runCatching { spec.name in backend.mcpServerNames().getOrThrow() }.getOrDefault(false)
        if (spec.remote) backend.addRemoteMcp(spec.name, spec.url, spec.headers).getOrThrow()
        else backend.addLocalMcp(spec.name, spec.argv, spec.env).getOrThrow()
        // addLocal/addRemote replace the entry, which drops an old enabled=false; only an explicit off has to be written
        if (!spec.enabled) backend.setMcpEnabled(spec.name, false).getOrThrow()
        return mutation("codex", spec, if (existed) "updated" else "created")
    }

    private suspend fun dshUpsert(context: Context, spec: Spec): JSONObject {
        val client = DshBridgeClient(DshPreferences(context))
        val current = client.config().getOrThrow().mcp
        val existed = current.any { it.name == spec.name }
        val list = current.filterNot { it.name == spec.name } + DshMcpServer(
            name = spec.name,
            transport = if (spec.remote) "streamable-http" else "stdio",
            command = spec.argv.firstOrNull().orEmpty(),
            args = spec.argv.drop(1),
            env = spec.env,
            url = spec.url,
            headers = spec.headers,
            disabled = !spec.enabled
        )
        val saved = client.saveConfig(dshMcpPatch(list)).getOrThrow()
        return mutation("dsh", spec, if (existed) "updated" else "created", restartPending = saved.restartPending)
    }

    private fun mutation(
        agent: String, spec: Spec, action: String, warning: String? = null, restartPending: Boolean? = null
    ) = json(JSONObject().apply {
        put("ok", true)
        put("agent", agent)
        put("name", spec.name)
        put("action", action)
        put("transport", spec.transport)
        put("enabled", spec.enabled)
        val note = warning?.takeIf { it.isNotBlank() }
            ?: "This is the Kirino connection's own entry: if the agent stops reaching Kirino, restore it from its MCP settings."
                .takeIf { spec.name.lowercase() in SELF_SERVERS }
        note?.let { put("warning", it) }
        restartPending?.let {
            put("restart_pending", it)
            if (it) put("note", "dsh applies MCP changes when it restarts (it restarts by itself on its next idle use).")
        }
    })

    // ------------------------------------------------------------------ toggle / delete

    private fun selfGuard(name: String, force: Boolean, action: String): String? =
        if (!force && name.lowercase() in SELF_SERVERS) {
            "Refusing to $action '$name': it is the Kirino MCP connection this tool runs through. " +
                "Pass force_self=true if you really mean it."
        } else null

    private suspend fun toggle(context: Context, args: JSONObject): JSONObject {
        val agent = Agent.parse(args.reqString("agent"))
        val name = args.reqString("name")
        if (!args.has("enabled")) error("enabled is required")
        val enabled = args.optBoolean("enabled")
        if (!enabled) selfGuard(name, args.optBoolean("force_self", false), "turn off")?.let { return failure(it) }
        val result = when (agent) {
            Agent.AGY -> agyToggle(name, enabled)
            Agent.OPENCODE -> {
                OpenCodeBridgeClient().setMcpEnabled(name, enabled).getOrThrow()
                json(simple("opencode", name, "enabled" to enabled))
            }
            Agent.CODEX -> {
                codexBackend(context).setMcpEnabled(name, enabled).getOrThrow()
                json(simple("codex", name, "enabled" to enabled))
            }
            Agent.DSH -> dshToggle(context, name, enabled)
        }
        invalidateCache(agent)
        return result
    }

    private suspend fun agyToggle(name: String, enabled: Boolean): JSONObject {
        val config = readAgyConfigForWrite()
        val servers = agyServersForWrite(config)
        val entry = servers.optJSONObject(name) ?: error("No AGY MCP server named '$name'")
        if (enabled) entry.remove("disabled") else entry.put("disabled", true)
        if (!IdeApiClient.saveMcpConfig(config.toString(2))) error("AGY did not save mcp_config.json")
        val live = runCatching { AgyHubClient().toggleMcpServer(name, enabled) }
        val result = simple("agy", name, "enabled" to enabled)
        live.exceptionOrNull()?.message?.let { result.put("warning", "The config was saved, but the AGY daemon did not apply it: $it") }
        return json(result)
    }

    private suspend fun dshToggle(context: Context, name: String, enabled: Boolean): JSONObject {
        val client = DshBridgeClient(DshPreferences(context))
        val current = client.config().getOrThrow().mcp
        if (current.none { it.name == name }) error("No dsh MCP server named '$name'")
        val saved = client.saveConfig(dshMcpPatch(current.map { if (it.name == name) it.copy(disabled = !enabled) else it })).getOrThrow()
        val result = simple("dsh", name, "enabled" to enabled)
        result.put("restart_pending", saved.restartPending)
        if (saved.restartPending) result.put("note", "dsh applies MCP changes when it restarts (it restarts by itself on its next idle use).")
        return json(result)
    }

    private suspend fun delete(context: Context, args: JSONObject): JSONObject {
        val agent = Agent.parse(args.reqString("agent"))
        val name = args.reqString("name")
        selfGuard(name, args.optBoolean("force_self", false), "delete")?.let { return failure(it) }
        val result = when (agent) {
            Agent.AGY -> agyDelete(name)
            Agent.OPENCODE -> {
                OpenCodeBridgeClient().removeMcp(name).getOrThrow()
                json(simple("opencode", name, "deleted" to true))
            }
            Agent.CODEX -> {
                codexBackend(context).removeMcp(name).getOrThrow()
                json(simple("codex", name, "deleted" to true))
            }
            Agent.DSH -> dshDelete(context, name)
        }
        invalidateCache(agent)
        return result
    }

    private suspend fun agyDelete(name: String): JSONObject {
        val config = readAgyConfigForWrite()
        val servers = agyServersForWrite(config)
        if (!servers.has(name)) error("No AGY MCP server named '$name'")
        servers.remove(name)
        if (!IdeApiClient.saveMcpConfig(config.toString(2))) error("AGY did not save mcp_config.json")
        val refresh = runCatching { AgyHubClient().refreshMcpServers() }
        val result = simple("agy", name, "deleted" to true)
        refresh.exceptionOrNull()?.message?.let { result.put("warning", "Deleted from the config, but the AGY daemon did not refresh: $it") }
        return json(result)
    }

    private suspend fun dshDelete(context: Context, name: String): JSONObject {
        val client = DshBridgeClient(DshPreferences(context))
        val current = client.config().getOrThrow().mcp
        if (current.none { it.name == name }) error("No dsh MCP server named '$name'")
        val saved = client.saveConfig(dshMcpPatch(current.filterNot { it.name == name })).getOrThrow()
        val result = simple("dsh", name, "deleted" to true)
        result.put("restart_pending", saved.restartPending)
        if (saved.restartPending) result.put("note", "dsh applies MCP changes when it restarts (it restarts by itself on its next idle use).")
        return json(result)
    }

    private fun dshMcpPatch(list: List<DshMcpServer>): JsonObject = buildJsonObject {
        put("mcp", buildJsonArray { list.forEach { add(DshJson.encodeToJsonElement(DshMcpServer.serializer(), it)) } })
    }

    private fun simple(agent: String, name: String, vararg fields: Pair<String, Any>) = JSONObject().apply {
        put("ok", true); put("agent", agent); put("name", name)
        fields.forEach { (key, value) -> put(key, value) }
    }

    // ------------------------------------------------------------------ refresh

    private suspend fun refresh(context: Context, args: JSONObject): JSONObject {
        val agent = Agent.parse(args.reqString("agent"))
        val name = args.optString("name").trim()
        // drop the cached list before re-reading, and refresh it from the freshly probed result
        invalidateCache(agent)
        val result = when (agent) {
            Agent.AGY -> {
                AgyHubClient().refreshMcpServers().getOrThrow()
                delay(600)
                val servers = agyList()
                json(JSONObject().put("agent", "agy").put("refreshed", true).put("servers", servers).apply {
                    if (name.isNotBlank()) {
                        val found = servers.objects().firstOrNull { it.optString("name").equals(name, ignoreCase = true) }
                        if (found != null) put("server", found) else put("warning", "No AGY MCP server named '$name'")
                    }
                })
            }
            Agent.OPENCODE -> json(JSONObject().put("agent", "opencode").put("refreshed", false)
                .put("note", "OpenCode reloads MCP servers when its config changes; the current list is below.")
                .put("servers", openCodeList()))
            Agent.CODEX -> {
                val backend = codexBackend(context)
                backend.client.rpc("config/mcpServer/reload").getOrThrow()
                json(JSONObject().put("agent", "codex").put("refreshed", true).put("servers", codexList(context)))
            }
            Agent.DSH -> json(JSONObject().put("agent", "dsh").put("refreshed", true)
                .put("note", "dsh reads its MCP list when it starts; changes apply on its next restart.")
                .put("servers", dshList(context)))
        }
        // keep the cache empty after a refresh so the next mcp_list reports the live state
        invalidateCache(agent)
        return result
    }

    // ------------------------------------------------------------------ Kirino Ultra Max grants

    private fun profileFor(agent: String): KirinoMcpAccess.Profile? =
        KirinoMcpAccess.Profile.entries.firstOrNull { it.route == agent.trim().lowercase() }

    private fun claudeProfileFailure(agent: String) = failure(
        "Claude has no Kirino Ultra Max profile: it manages MCP servers in its own settings. " +
            "Use agy, opencode, codex or dsh (got \"$agent\")."
    )

    private fun presetSets(tools: List<KirinoMcpAccess.Tool>): Map<String, Set<String>> = linkedMapOf(
        "orchestrator" to tools.filter { it.server in McpToolRegistry.ORCHESTRATOR_SERVERS }.map { it.id }.toSet(),
        "read_only" to tools.filter { it.readOnly && it.server !in McpToolRegistry.OPT_IN_SERVERS }.map { it.id }.toSet(),
        "app_control" to tools.filter { !it.sensitive && it.server !in McpToolRegistry.OPT_IN_SERVERS }.map { it.id }.toSet(),
        "all" to tools.filter { it.server !in McpToolRegistry.OPT_IN_SERVERS }.map { it.id }.toSet(),
        "none" to emptySet()
    )

    private suspend fun kirinoGroups(context: Context, args: JSONObject): JSONObject {
        val agent = args.reqString("agent")
        val profile = profileFor(agent) ?: return claudeProfileFailure(agent)
        val catalog = AndroidLocalBridgeServer.instance.kirinoMcpCatalog()
        val allowed = KirinoMcpAccess.allowed(context, profile)
        val groups = catalog.tools.groupBy { it.server }.toSortedMap()
        val groupArray = JSONArray()
        for ((server, tools) in groups) {
            val enabled = tools.count { it.id in allowed }
            groupArray.put(JSONObject().apply {
                put("server", server)
                put("enabled_count", enabled)
                put("total_count", tools.size)
                put("all_enabled", tools.isNotEmpty() && enabled == tools.size)
                put("sensitive_count", tools.count { it.sensitive })
            })
        }
        // grants whose group cannot be read right now: still shown, so they are not invisible
        val known = groups.keys
        for (server in allowed.map { it.substringBefore('/') }.filter { it !in known }.distinct().sorted()) {
            groupArray.put(JSONObject().apply {
                put("server", server)
                put("enabled_count", allowed.count { it.startsWith("$server/") })
                put("total_count", 0)
                put("all_enabled", false)
                put("unavailable", true)
            })
        }
        val presetArray = JSONArray()
        for ((name, set) in presetSets(catalog.tools)) {
            presetArray.put(JSONObject().apply {
                put("name", name)
                put("tool_count", set.size)
                put("enabled", allowed == set)
            })
        }
        val unavailable = JSONArray()
        catalog.unavailable.forEach { unavailable.put(JSONObject().put("server", it.server).put("reason", it.reason)) }
        return json(JSONObject().apply {
            put("agent", profile.route)
            put("enabled_count", allowed.count { id -> catalog.tools.any { it.id == id } })
            put("total_count", catalog.tools.size)
            put("groups", groupArray)
            put("presets", presetArray)
            if (unavailable.length() > 0) put("unavailable", unavailable)
        })
    }

    private suspend fun kirinoSet(context: Context, args: JSONObject): JSONObject {
        val agent = args.reqString("agent")
        val profile = profileFor(agent) ?: return claudeProfileFailure(agent)
        val force = args.optBoolean("force_self", false)
        val catalog = AndroidLocalBridgeServer.instance.kirinoMcpCatalog()
        val tools = catalog.tools
        val current = KirinoMcpAccess.allowed(context, profile)
        val presets = presetSets(tools)

        var next = current
        val preset = args.optString("preset").trim().lowercase()
        if (preset.isNotBlank()) {
            next = presets[preset] ?: return failure("Unknown preset '$preset'. Use ${presets.keys.joinToString()}.")
        }
        for (group in args.stringArray("add_groups")) {
            if (group in McpToolRegistry.OPT_IN_SERVERS) {
                val ids = tools.filter { it.server == group }.map { it.id }
                return failure(
                    "'$group' is strictly opt-in: use add_tools with explicit tool ids" +
                        (if (ids.isEmpty()) "" else " (${ids.joinToString()})") + " instead of add_groups."
                )
            }
            val ids = tools.filter { it.server == group }.map { it.id }.toSet()
            if (ids.isEmpty()) return failure("No Kirino group named '$group' is available right now.")
            next = next + ids
        }
        for (group in args.stringArray("remove_groups")) next = next.filterNot { it.startsWith("$group/") }.toSet()
        for (value in args.stringArray("add_tools")) next = next + resolveTool(value, tools, current)
        for (value in args.stringArray("remove_tools")) next = next - resolveTool(value, tools, current)

        val lostSelf = (current.filter { it.startsWith("mcp_mcp/") } - next).sorted()
        if (lostSelf.isNotEmpty() && !force) {
            return failure(
                "This would remove ${lostSelf.size} mcp_mcp tool(s) (${lostSelf.joinToString()}), and mcp_mcp is the " +
                    "tool you are calling through. Pass force_self=true if you really mean it."
            )
        }
        KirinoMcpAccess.save(context, profile, next)
        // the grants can change what a profile reaches: drop that harness's cached list (or all when unmatched)
        val routeAgent = Agent.entries.firstOrNull { it.id == profile.route }
        if (routeAgent != null) invalidateCache(routeAgent) else invalidateCache()
        return json(JSONObject().apply {
            put("ok", true)
            put("agent", profile.route)
            put("enabled_count", next.size)
            put("added", JSONArray((next - current).sorted()))
            put("removed", JSONArray((current - next).sorted()))
            if (preset.isNotBlank()) put("preset", preset)
        })
    }

    /** A tool id from `server/tool` or a unique tool name, looked up in the catalog and in the current grants. */
    private fun resolveTool(value: String, tools: List<KirinoMcpAccess.Tool>, allowed: Set<String>): String {
        val id = value.trim()
        if (id.isBlank()) error("A tool name cannot be blank")
        if ('/' in id) {
            if (tools.any { it.id == id } || id in allowed) return id
            error("No Kirino tool named '$id'")
        }
        val matches = (tools.filter { it.name == id }.map { it.id } + allowed.filter { it.substringAfter('/') == id }).distinct()
        return when (matches.size) {
            0 -> error("No Kirino tool named '$id'")
            1 -> matches.first()
            else -> error("Tool '$id' is ambiguous: use one of ${matches.joinToString()}")
        }
    }

    // ------------------------------------------------------------------ JSON helpers

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    private fun JSONObject.reqString(name: String): String =
        optString(name).trim().takeIf { it.isNotBlank() } ?: error("$name is required")

    private fun JSONObject.stringArray(name: String): List<String> {
        val array = optJSONArray(name) ?: return emptyList()
        return (0 until array.length()).map { array.optString(it).trim() }.filter { it.isNotBlank() }
    }

    private fun stringList(array: JSONArray?): List<String> =
        array?.let { (0 until it.length()).map { i -> it.optString(i) }.filter { v -> v.isNotBlank() } }.orEmpty()

    private fun stringMap(obj: JSONObject?): Map<String, String> {
        if (obj == null) return emptyMap()
        val out = LinkedHashMap<String, String>()
        val keys = obj.keys()
        while (keys.hasNext()) {
            val key = keys.next()
            out[key] = obj.optString(key)
        }
        return out
    }

    private fun JsonObject?.jstr(name: String): String? =
        (this?.get(name) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject?.jbool(name: String): Boolean? =
        (this?.get(name) as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()

    private fun JsonObject?.jobj(name: String): JsonObject? = this?.get(name) as? JsonObject

    private fun JsonObject?.jarray(name: String): List<JsonElement> = (this?.get(name) as? KJsonArray)?.toList().orEmpty()

    private fun JsonObject?.stringMap(): Map<String, String> =
        this?.mapValues { (_, value) -> (value as? JsonPrimitive)?.contentOrNull.orEmpty() }.orEmpty()

    private fun json(o: JSONObject) = text(o.toString(2))

    private fun text(message: String) =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun failure(message: String) = text(message).put("isError", true)
}
