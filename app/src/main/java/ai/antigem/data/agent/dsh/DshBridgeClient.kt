package ai.antigem.data.agent.dsh

import ai.antigem.ui.chat.ChatPerf
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.long
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.i18n.L

/**
 * Tracks an InstaBox machine cooldown ("machine_cooldown" / "cooling down until <iso>") reported by the
 * remote gateway, so status UIs and reconnect loops back off instead of hammering it until it expires.
 */
object CloudCooldownTracker {
    private val _cooldownUntilMs = MutableStateFlow<Long?>(null)
    /** The cooldown's end in epoch milliseconds, or null when none is known/active. */
    val cooldownUntilMs: StateFlow<Long?> = _cooldownUntilMs.asStateFlow()

    private val _scopeKey = MutableStateFlow("")
    /** The host/machine the stored cooldown belongs to; a new scope clears the previous host's cooldown. */
    val scopeKey: StateFlow<String> = _scopeKey.asStateFlow()

    private val ISO = Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}:\d{2}(?:\.\d+)?(?:Z|[+-]\d{2}:?\d{2})""")
    private val LOCAL_TIME = DateTimeFormatter.ofPattern("HH:mm")

    /**
     * The normalized host identity of a remote bridge URL: `scheme://host:port` (the port is the
     * scheme default when absent). Blank when the URL is unparsable, so every caller shares one key.
     */
    fun hostKeyFor(url: String?): String {
        val u = dshRemoteBaseUrl(url.orEmpty()) ?: return ""
        return "${u.scheme}://${u.host}:${u.port}"
    }

    /** Every box machine resolved for each normalized host; more than one makes the host ambiguous. */
    private val machinesByHost = java.util.concurrent.ConcurrentHashMap<String, MutableSet<String>>()

    /**
     * A cooldown key that tells boxes apart even when they share a bridge host: the InstaBox machine name
     * combined with [hostKeyFor]'s normalized host. A blank part is left out, so a legacy single-box setup
     * keeps exactly its old host key. A deadline recorded under the bare host before any machine was known is
     * moved to the box's key here only when the host has exactly one known machine; with several boxes on it
     * the deadline stays on the bare host key (all of them keep reading it as the fallback) until it expires.
     */
    fun boxKeyFor(instaboxMachine: String, dshUrl: String): String {
        val machine = instaboxMachine.trim()
        val host = hostKeyFor(dshUrl)
        if (machine.isNotEmpty() && host.isNotEmpty()) {
            machinesByHost.computeIfAbsent(host) { java.util.concurrent.CopyOnWriteArraySet<String>() }.add(machine)
        }
        val key = qualifiedKey(machine, host)
        // an ambiguous bare-host deadline belongs to no single box: never assign it to one
        if (machinesByHost[host].orEmpty().size == 1) migrateDeadline(host, key)
        return key
    }

    /** Format an already captured identity without observing or changing the active cooldown scope. */
    internal fun qualifiedKey(machine: String, host: String): String = when {
        machine.isBlank() -> host
        host.isEmpty() -> machine.trim()
        else -> "${machine.trim()}@$host"
    }

    /**
     * The canonical cooldown key for [dshUrl]: the active box's key while its scope names that host, else the
     * one machine resolved for the host, else the plain host key. Several boxes on one host are never guessed
     * between: the bare host key stays, so one box can never inherit another's deadline.
     */
    fun canonicalKeyFor(dshUrl: String?): String {
        val host = hostKeyFor(dshUrl)
        if (host.isEmpty()) return ""
        val scoped = _scopeKey.value
        if (scoped == host || scoped.endsWith("@$host")) return scoped
        val machine = machinesByHost[host]?.singleOrNull() ?: return host
        return boxKeyFor(machine, dshUrl.orEmpty())
    }

    /** The host identity of the configured remote bridge (the same key every caller uses). */
    fun currentHostKey(): String = hostKeyFor(DshPreferences.remoteSnapshot().first)

    /** Points the tracker at [hostKey]; switching machine/host drops any cooldown left from the previous one. */
    private val deadlines = HashMap<String, Long>()

    @Synchronized
    fun switchScope(hostKey: String) {
        if (_scopeKey.value == hostKey) return
        _scopeKey.value = hostKey
        // the existing cleanup: an expired deadline of this key is dropped on switch
        val now = System.currentTimeMillis()
        deadlines[hostKey]?.let { if (it <= now) deadlines.remove(hostKey) }
        publishScopeEffective()
    }

    /**
     * Republishes the active scope's cooldown as its effective deadline: its own key plus the bare-host
     * fallback while several boxes share that host. Stored deadlines are never changed here.
     */
    @Synchronized
    private fun publishScopeEffective() {
        val key = _scopeKey.value
        _cooldownUntilMs.value = if (key.isEmpty()) null
        else effectiveUntilMs(key)?.takeIf { it > System.currentTimeMillis() }
    }

    /**
     * Records the cooldown timestamp from an error body/message mentioning machine_cooldown or
     * "cooling down until". Stored per [hostKey] without switching the active scope, so a late
     * callback from a previous host never erases the current host's cooldown.
     */
    fun recordFromError(text: String?, hostKey: String? = null) {
        if (text.isNullOrBlank()) return
        val lower = text.lowercase()
        if ("machine_cooldown" !in lower && "cooling down until" !in lower) return
        val iso = ISO.find(text)?.value ?: return
        recordUntilIso(iso, hostKey)
    }

    /** Records an ISO-8601 cooldown deadline for [hostKey] (ignored when in the past or unparsable). */
    @Synchronized
    fun recordUntilIso(iso: String?, hostKey: String? = null) {
        if (iso.isNullOrBlank()) return
        val ms = parseMillis(iso.trim()) ?: return
        if (ms <= System.currentTimeMillis()) return
        val key = hostKey ?: _scopeKey.value
        val next = maxOf(deadlines[key] ?: 0L, ms)
        deadlines[key] = next
        if (_scopeKey.value.isEmpty() && key.isNotEmpty()) _scopeKey.value = key
        publishScopeEffective()
    }

    /** Clears the cooldown for [hostKey] without disturbing other hosts. */
    @Synchronized
    fun clear(hostKey: String? = null) {
        val key = hostKey ?: _scopeKey.value
        deadlines.remove(key)
        publishScopeEffective()
    }

    /**
     * Milliseconds left in the cooldown (0 when none). While several boxes share a host, a deadline left
     * on the bare host key applies to all of them: the remaining time is the later of the box's own key
     * and the bare host key. A deadline that has passed is dropped here when read.
     */
    @Synchronized
    fun remainingMs(hostKey: String? = null): Long {
        val key = hostKey ?: _scopeKey.value
        val now = System.currentTimeMillis()
        val until = effectiveUntilMs(key)
        if (until != null && until > now) return until - now
        // the existing cleanup: expired deadlines are dropped when read
        if (deadlines[key]?.let { it <= now } == true) deadlines.remove(key)
        bareHostOf(key)?.let { host ->
            if (deadlines[host]?.let { it <= now } == true) deadlines.remove(host)
        }
        if (key == _scopeKey.value) _cooldownUntilMs.value = null
        return 0L
    }

    /**
     * The deadline that applies to [key]: its own, or the later bare-host one while several boxes share
     * that host. Strictly read-only: an expired entry is ignored, never removed here (the cleanup paths
     * drop it).
     */
    @Synchronized
    private fun effectiveUntilMs(key: String): Long? {
        val now = System.currentTimeMillis()
        val own = deadlines[key]?.takeIf { it > now }
        val host = bareHostOf(key)
        val shared = if (host != null && machinesByHost[host].orEmpty().size > 1) {
            deadlines[host]?.takeIf { it > now }
        } else null
        return listOfNotNull(own, shared).maxOrNull()
    }

    /** The bare host part of a canonical box key ("machine@host"), or null when [key] has no machine. */
    private fun bareHostOf(key: String): String? {
        val at = key.lastIndexOf('@')
        if (at <= 0 || at == key.lastIndex) return null
        return key.substring(at + 1)
    }

    /**
     * The effective deadline for [hostKey] (its own key plus the shared bare-host fallback), or null when
     * none is active. Read-only; UI code uses it without owning a duration-based copy.
     */
    @Synchronized
    fun effectiveDeadlineMs(hostKey: String? = null): Long? =
        effectiveUntilMs(hostKey ?: _scopeKey.value)?.takeIf { it > System.currentTimeMillis() }

    /**
     * Moves a deadline recorded under the bare host (before its box was resolved) to the box's own key,
     * keeping the later one. A deadline already stored for another box on that host is never lowered or
     * dropped, and the active scope follows the move so the countdown does not change.
     */
    @Synchronized
    private fun migrateDeadline(from: String, to: String) {
        if (from.isEmpty() || to.isEmpty() || from == to) return
        val old = deadlines.remove(from) ?: return
        deadlines[to] = maxOf(deadlines[to] ?: 0L, old)
        if (_scopeKey.value == from) _scopeKey.value = to
        publishScopeEffective()
    }

    /** The cooldown's end as device-local "HH:mm" when one is active (shared-host fallback included), else null. */
    fun formattedUntilLocal(): String? {
        val until = effectiveUntilMs(_scopeKey.value)?.takeIf { it > System.currentTimeMillis() } ?: return null
        return LOCAL_TIME.format(Instant.ofEpochMilli(until).atZone(ZoneId.systemDefault()))
    }

    private fun parseMillis(iso: String): Long? =
        runCatching { Instant.parse(iso).toEpochMilli() }
            .recoverCatching { OffsetDateTime.parse(iso).toInstant().toEpochMilli() }
            .getOrNull()
}

/** (A Go nil slice or map comes as null: [coerceInputValues] reads it as the field's default.) */
val DshJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = true; coerceInputValues = true }

/** DeepSeek Harness is turned off on the bridge (`--no-dsh`), or the bridge has no dsh support yet. */
class DshUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

/** An error dsh answered (a JSON-RPC error), or the bridge could not reach dsh at all ([unavailable], [notInstalled]). */
class DshRpcException(message: String, val code: Int? = null, val unavailable: Boolean = false, val notInstalled: Boolean = false) : Exception(message)

/** `GET /api/dsh/status`: install, versions, Node / ripgrep, the running process. */
@Serializable
data class DshStatus(
    val success: Boolean = false,
    val platform: String = "",
    val android: Boolean = false,
    val installed: Boolean = false,
    val version: String = "",
    val pinned_version: String = "",
    val update_available: Boolean = false,
    /** dsh was installed with npm (before 2026-12-05): ask the user to reinstall it, the "update" job does it with pnpm. */
    val reinstall_needed: Boolean = false,
    /** The bridge runs a dsh given with --dsh-bin (installed by hand, not by the app). */
    val custom_bin: String = "",
    val min_node_version: String = "",
    val install_size_bytes: Long = 0,
    val install_needed_bytes: Long = 0,
    val free_bytes: Long = 0,
    val provider: String = "",
    val model: String = "",
    val has_key: Boolean = false,
    val profile: String = "",
    val web: Boolean = false,
    val web_port: Int = 0,
    val node: String = "",
    val node_version: String = "",
    val node_ok: Boolean = false,
    /** Android only (null elsewhere): Termux's ripgrep is there for the grep / glob tools. */
    val ripgrep_ok: Boolean? = null,
    val starting: Boolean = false,
    val running: Boolean = false,
    /** The user pressed Stop: nothing starts it again until Start. */
    val stopped_by_user: Boolean = false,
    val error: String? = null,
    val uptime_seconds: Long? = null,
    val route: String? = null,
    /** Settings changed since dsh started: they apply when it restarts (done on its next idle use). */
    val restart_pending: Boolean = false,
    val pending_requests: Int = 0,
    val running_jobs: Int = 0,
    val statuses: Map<String, String> = emptyMap(),
    val logs: List<String> = emptyList(),
    val job: DshCliJob? = null
)

/** An install / update / remove of dsh running on the bridge (its log grows while it runs; an install takes ~6 min). */
@Serializable
data class DshCliJob(
    val kind: String = "",
    val running: Boolean = false,
    val exit_code: Int? = null,
    val log: String = ""
)

@Serializable
private data class CliJobResponse(val success: Boolean = false, val error: String? = null, val job: DshCliJob? = null)

@Serializable
private data class SimpleResponse(val success: Boolean = false, val error: String? = null)

/** A built-in provider (a pi-ai route, or dsh's own DeepSeek adapter): its key goes in [env]. */
@Serializable
data class DshBuiltinProvider(
    val id: String = "",
    val name: String = "",
    val env: String = "",
    val default_model: String = "",
    val key_url: String = ""
)

/** One model of a custom provider. Efforts are pi-ai thinking levels: off, minimal, low, medium, high, xhigh, max. */
@Serializable
data class DshCustomModel(
    val id: String = "",
    val name: String = "",
    val context: Int = 0,
    val max_tokens: Int = 0,
    val images: Boolean = false,
    val efforts: List<String> = emptyList(),
    /** What this endpoint wants for an effort when it is not the effort's own name (e.g. "off" → "none"). */
    val effort_values: Map<String, String> = emptyMap()
)

/**
 * An endpoint the user adds (Sail, a gateway, a local server…), declared to dsh as a pi-ai route. Its key is saved
 * apart, under `keys[custom_key_envs[id]]` (never sent back). Every model id works, listed or not: the defaults
 * describe the ones that are not listed.
 */
@Serializable
data class DshCustomProvider(
    val id: String = "",
    val name: String = "",
    val base_url: String = "",
    /** [API_CHAT], [API_RESPONSES], [API_ANTHROPIC] or [API_GEMINI]; blank = chat completions. */
    val api: String = "",
    val headers: Map<String, String> = emptyMap(),
    /** pi-ai's switches for endpoints that differ from the API they copy (see [compatSwitches]); values are true/false or text. */
    val compat: Map<String, JsonElement> = emptyMap(),
    val models: List<DshCustomModel> = emptyList(),
    val default_context: Int = 0,
    val default_max_tokens: Int = 0,
    val default_images: Boolean = false,
    /** none | short | long (prompt caching where the API has it); blank = the API's default. */
    val cache_retention: String = "",
    val timeout_sec: Int = 0,
    val idle_timeout_sec: Int = 0
) {
    val apiType: String get() = api.ifBlank { API_CHAT }

    companion object {
        const val API_CHAT = "openai-completions"
        const val API_RESPONSES = "openai-responses"
        const val API_ANTHROPIC = "anthropic-messages"
        const val API_GEMINI = "google-generative-ai"
        val APIS = listOf(API_CHAT, API_RESPONSES, API_ANTHROPIC, API_GEMINI)

        /** Newer Claude models on an Anthropic-type provider need it (else 400 "thinking.type.enabled is not supported"). */
        const val COMPAT_ADAPTIVE_THINKING = "forceAdaptiveThinking"

        /** The on/off switches pi-ai lets a provider set, per API type (the bridge refuses others). */
        fun compatSwitches(api: String): List<String> = when (api.ifBlank { API_CHAT }) {
            API_CHAT -> listOf(
                "supportsStore", "supportsDeveloperRole", "supportsReasoningEffort", "supportsUsageInStreaming",
                "supportsFinishReason", "requiresToolResultName", "requiresAssistantAfterToolResult", "requiresThinkingAsText",
                "requiresReasoningContentOnAssistantMessages", "supportsThinkingTokenBudget", "supportsStrictMode",
                "supportsLongCacheRetention"
            )
            API_RESPONSES -> listOf("supportsDeveloperRole", "supportsMaxOutputTokens", "supportsStrictMode", "supportsLongCacheRetention")
            API_ANTHROPIC -> listOf(
                COMPAT_ADAPTIVE_THINKING, "supportsEagerToolInputStreaming", "supportsLongCacheRetention", "supportsCacheControlOnTools",
                "supportsTemperature", "allowEmptySignature", "supportsStrictTools"
            )
            else -> emptyList()
        }
    }
}

/** One MCP server mounted into every dsh chat; its tools are named `mcp__<name>__<tool>`. */
@Serializable
data class DshMcpServer(
    val name: String = "",
    /** "stdio" or "streamable-http". */
    val transport: String = "stdio",
    val command: String = "",
    val args: List<String> = emptyList(),
    val env: Map<String, String> = emptyMap(),
    val cwd: String = "",
    val url: String = "",
    val headers: Map<String, String> = emptyMap(),
    val disabled: Boolean = false
)

/** `GET /api/dsh/config`: what the app set for dsh (keys only by name). */
@Serializable
data class DshConfig(
    val provider: String = "",
    val model: String = "",
    val reasoning_effort: String = "",
    val max_tokens: Int = 0,
    /** Environment variables that hold a key (built-in providers' and custom providers' [custom_key_envs]). */
    val keys_set: List<String> = emptyList(),
    val custom_providers: List<DshCustomProvider> = emptyList(),
    /** Custom provider id → the variable its key is saved under. */
    val custom_key_envs: Map<String, String> = emptyMap(),
    val mcp: List<DshMcpServer> = emptyList(),
    val model_titles: Boolean = true,
    /** Stop dsh (~300 MB) after this long without a running chat; 0 = keep it running. */
    val idle_stop_minutes: Int = 30,
    /** Browser access: dsh also serves its web UI on 127.0.0.1:[web_port]. */
    val web: Boolean = false,
    val web_port: Int = 0,
    val providers: List<DshBuiltinProvider> = emptyList()
) {
    /** The provider (built-in or custom) has a key saved in the app. */
    fun hasKey(providerId: String): Boolean {
        val env = providers.find { it.id == providerId }?.env ?: custom_key_envs[providerId] ?: return false
        return env in keys_set
    }
}

@Serializable
private data class ConfigResponse(val success: Boolean = false, val error: String? = null, val config: DshConfig? = null, val restart_pending: Boolean = false)

/** A saved config and whether dsh has to restart for it (it does by itself on its next idle use). */
data class DshConfigSaved(val config: DshConfig, val restartPending: Boolean)

/** One model an endpoint offers ("Fetch models"), filled in as far as it is known. */
@Serializable
data class DshFetchedModel(
    val id: String = "",
    val name: String = "",
    val context: Long = 0,
    val max_tokens: Long = 0,
    val images: Boolean = false,
    val reasoning: Boolean = false,
    val efforts: List<String> = emptyList(),
    /** The endpoint says the model cannot call tools (dsh's agent needs them). */
    val no_tools: Boolean = false,
    /** Where its capabilities came from ("endpoint + models.dev"). */
    val detected: String = ""
)

@Serializable
data class DshFetchModelsResponse(val success: Boolean = false, val models: List<DshFetchedModel> = emptyList(), val error: String? = null)

/** "Test": one short message through the provider. */
@Serializable
data class DshProviderTestResult(
    val ok: Boolean = false,
    val status: Int = 0,
    val latency_ms: Long = 0,
    val model: String = "",
    val reply: String = "",
    val error: String = "",
    val hint: String = "",
    val url: String = ""
)

@Serializable
private data class ProviderTestResponse(val success: Boolean = false, val result: DshProviderTestResult? = null, val error: String? = null)

/** One model of `GET /models` (every provider dsh can use right now, with its context and reasoning efforts). */
@Serializable
data class DshModel(
    val provider: String = "",
    val providerName: String = "",
    val id: String = "",
    val name: String = "",
    val description: String = "",
    val input: List<String> = emptyList(),
    val contextWindow: Long = 0,
    val maxTokens: Long = 0,
    val efforts: List<String> = emptyList(),
    val defaultEffort: String = "",
    /** The provider's models could not be listed (no key, endpoint down…). */
    val error: String? = null
)

@Serializable
private data class ModelsResponse(val success: Boolean = false, val error: String? = null, val models: List<DshModel>? = null, val running: Boolean? = null)

@Serializable
data class DshTokenTotals(val uncached_input: Long = 0, val output: Long = 0, val cache_read: Long = 0, val cache_write: Long = 0)

@Serializable
data class DshContextUse(val tokens: Long = 0, val window: Long = 0)

/** One chat on disk (`GET /sessions`, works while dsh is stopped). */
@Serializable
data class DshSession(
    val id: String = "",
    val title: String = "",
    val custom_title: Boolean = false,
    val cwd: String = "",
    val created_at: Long = 0,
    val updated_at: Long = 0,
    val provider: String = "",
    val model: String = "",
    val reasoning_effort: String = "",
    val turns: Int = 0,
    val tokens: DshTokenTotals? = null,
    val context: DshContextUse? = null,
    val todos: JsonElement? = null,
    val plan_active: Boolean = false,
    val goal: JsonElement? = null,
    /** A subagent's chat: the chat that started it. */
    val parent_session: String = "",
    val origin: String = "",
    val archived: Boolean = false,
    val running: Boolean = false,
    val loaded: Boolean = false
)

@Serializable
private data class SessionsResponse(val success: Boolean = false, val error: String? = null, val sessions: List<DshSession> = emptyList())

/** A chat's events, or a page of them (`GET /transcript`). */
@Serializable
data class DshTranscriptPage(
    val session: String = "",
    val header: JsonObject? = null,
    val events: List<JsonObject> = emptyList(),
    /** Older events exist before [first_seq]. */
    val has_more: Boolean = false,
    val first_seq: Long = -1,
    val last_seq: Long = -1,
    val turns: Int = 0
)

@Serializable
private data class TranscriptResponse(val success: Boolean = false, val error: String? = null, val transcript: DshTranscriptPage? = null)

/** `GET /web`: browser access, dsh's login link opening a chat. */
@Serializable
data class DshWebLink(
    val success: Boolean = false,
    val web_enabled: Boolean = false,
    /** Browser access was just turned on while a reply runs: dsh restarts with it once idle (or now, which stops the reply). */
    val restart_required: Boolean = false,
    val url: String = "",
    val origin: String = "",
    val port: Int = 0,
    val error: String? = null
)

/**
 * A plugin manager answer (`/plugins/…`): dsh's own result, plus whether a restart is pending. [cached]: the list as it
 * was last read (dsh was not running; it is starting now and the live list follows).
 */
data class DshPluginsAnswer(val result: JsonElement, val restartPending: Boolean, val requestId: String?, val raw: JsonObject, val cached: Boolean = false)

/**
 * What dsh chats may do before they ask (the bridge's approvals.json): [default] for chats without their own mode,
 * [sessions] each chat's mode, [allow] the tools a chat's user allowed for the rest of that chat.
 * Modes: [ASK], [EDITS], [FULL].
 */
@Serializable
data class DshApprovals(
    val default: String = ASK,
    val sessions: Map<String, String> = emptyMap(),
    val allow: Map<String, List<String>> = emptyMap()
) {
    fun modeOf(sessionId: String?): String = sessionId?.let { sessions[it] } ?: default

    companion object {
        /** Asks before commands, file changes, web access and MCP tools (reads and searches run). */
        const val ASK = "ask"
        /** File changes run without asking; everything else that is not a read asks. */
        const val EDITS = "edits"
        /** Nothing asks. */
        const val FULL = "full"
        val MODES = listOf(ASK, EDITS, FULL)
    }
}

@Serializable
private data class ApprovalsResponse(val success: Boolean = false, val error: String? = null, val approvals: DshApprovals? = null)

/** One frame of the bridge's dsh event stream (see the bridge's pkg/dsh/handlers.go). */
sealed class DshSocketEvent {
    data object Opened : DshSocketEvent()
    /** `bridge_state`, `bridge_line` (one dsh notification or request) or `bridge_live` (typing, tool calls, plugin progress). */
    data class Frame(val frame: JsonObject) : DshSocketEvent()
    data class Closed(val error: String?, val disabled: Boolean = false, val outdated: Boolean = false) : DshSocketEvent()
}

/** Parses a configured remote base URL (`https://xxx.instabox…/?_token=abc`, `http://127.0.0.1:4196`…), or null. */
internal fun dshRemoteBaseUrl(raw: String): HttpUrl? = raw.trim().toHttpUrlOrNull()

/**
 * Builds the remote URL for [routePath] under [base]: the base path (if any) is kept as a prefix, and every query
 * parameter of the base URL is merged in — except names the route itself sets (`since`, `session`, `name`…), which
 * win, and instabox-port's `_token`, which is stripped here and sent as a header instead ([dshApplyAuth]): live
 * testing against `instabox-port publish --private` showed `?_token=` in the query answers `303`, which breaks
 * POSTs and WebSocket upgrades, while `Authorization: Bearer <_token>` passes its gate. Shared with
 * [DshMcpRelayClient], [DshTranscript] and the remote (Box) OpenCode/Codex bridge clients.
 */
internal fun dshRemoteUrl(base: HttpUrl, routePath: String, routeQuery: List<Pair<String, String>> = emptyList()): HttpUrl {
    val prefix = base.encodedPath.trimEnd('/')
    val routeNames = routeQuery.map { it.first }.toSet()
    val builder = base.newBuilder()
        .encodedPath(if (prefix.isEmpty()) routePath else prefix + routePath)
        .query(null)
        .fragment(null)
    for (name in base.queryParameterNames) {
        if (name == "_token" || name in routeNames) continue
        for (value in base.queryParameterValues(name)) builder.addQueryParameter(name, value)
    }
    for ((name, value) in routeQuery) builder.addQueryParameter(name, value)
    return builder.build()
}

/** instabox-port's private-port token embedded in the configured URL's query, or "" when there is none. */
internal fun dshInstaboxToken(base: HttpUrl): String = base.queryParameter("_token")?.trim().orEmpty()

/**
 * The two headers every remote call and socket needs (live-verified against instabox-port `--private`):
 * with an instabox `_token` in the URL, `Authorization: Bearer <_token>` passes InstaBox's gate and
 * `X-Dsh-Token: <remoteToken>` authenticates with dsh-bridge; without one (LAN/Tailscale/public), the bridge
 * token goes in both headers.
 */
internal fun dshApplyAuth(builder: Request.Builder, base: HttpUrl, remoteToken: String): Request.Builder {
    val instabox = dshInstaboxToken(base)
    val token = remoteToken.trim()
    return if (instabox.isNotBlank()) {
        builder.header("Authorization", "Bearer $instabox").header("X-Dsh-Token", token)
    } else {
        builder.header("Authorization", "Bearer $token").header("X-Dsh-Token", token)
    }
}

/** Splits a route string (`/transcript?session=x&tail=2`, as built by the callers below) into path and query pairs. */
internal fun dshRouteParts(route: String): Pair<String, List<Pair<String, String>>> {
    val path = route.substringBefore('?')
    val query = route.substringAfter('?', "")
    if (query.isBlank()) return path to emptyList()
    val params = query.split('&').filter { it.isNotEmpty() }.map { part ->
        URLDecoder.decode(part.substringBefore('='), "UTF-8") to
            URLDecoder.decode(part.substringAfter('=', ""), "UTF-8")
    }
    return path to params
}

/** `GET /api/dsh/mcp-relay/status`: whether the phone's reverse MCP relay is connected to the bridge. */
@Serializable
data class DshMcpRelayStatus(
    val connected: Boolean = false,
    val host: String = "",
    val port: Int = 0
)

/** A clean link check for the settings screen ([DshBridgeClient.testConnection]): health, dsh status, relay state. */
data class DshConnectionTest(
    val healthOk: Boolean,
    val status: DshStatus,
    val relay: DshMcpRelayStatus,
    /** The harnesses the remote bridge itself reports in `/health` (e.g. dsh, opencode, codex); empty when it does not say. */
    val harnesses: List<String> = emptyList()
)

/**
 * Talks to the remote dsh-bridge's `/api/dsh/` endpoints ([DshPreferences.remoteUrl] + `Authorization: Bearer`
 * [DshPreferences.remoteToken]); no local bridge needs to be running. The bridge runs one `dsh` (DeepSeek Harness,
 * its SDK JSON-RPC app) for every dsh chat: [rpc] calls one SDK method, [events] follows every notification and
 * request it sends (plus live typing), [reply] answers a question or an approval. Chats are read from disk by the
 * bridge ([sessions], [transcript]), so the list works before dsh starts.
 */
class DshBridgeClient(private val prefs: DshPreferences) {
    private val jsonType = "application/json".toMediaType()

    /** A cold dsh start can take a while (11–16 s, the bridge waits up to a few minutes). */
    private val client: OkHttpClient = CloudHttpPool.client(
        connectTimeoutSec = 15, readTimeoutSec = 300, writeTimeoutSec = 60
    )

    /**
     * Short-bounded client for quick reads (/status): a suspended or unreachable box must answer with a
     * timeout in seconds, not hold the status row on "Checking…" for the whole 5-minute chat timeout.
     */
    private val quickClient: OkHttpClient = client.newBuilder()
        .readTimeout(20, java.util.concurrent.TimeUnit.SECONDS)
        .callTimeout(25, java.util.concurrent.TimeUnit.SECONDS)
        .build()

    private val wsClient: OkHttpClient = CloudHttpPool.webSocketClient()

    private fun remoteBase(): HttpUrl = dshRemoteBaseUrl(prefs.remoteUrl.value)
        ?: throw DshUnavailableException(
            "Remote DeepSeek Harness is not configured: set its URL in Settings → DeepSeek Harness.", disabled = true
        )

    private fun requireToken(): String = prefs.remoteToken.value.trim().takeIf { it.isNotBlank() }
        ?: throw DshUnavailableException(
            "Remote DeepSeek Harness token is not set: set it in Settings → DeepSeek Harness.", disabled = true
        )

    /**
     * The remote URL for a bridge route: every DSH route lives under `/api/dsh` on the daemon (only `/health`
     * and `/api/upload` sit at the root and are built without this helper), so the prefix is added here unless
     * the route already carries it.
     */
    private fun url(path: String): String {
        val (routePath, routeQuery) = dshRouteParts(path)
        val prefixed = if (routePath == "/api/dsh" || routePath.startsWith("/api/dsh/")) routePath else "/api/dsh$routePath"
        return dshRemoteUrl(remoteBase(), prefixed, routeQuery).toString()
    }

    /** A request to the remote bridge: merged URL (instabox `_token` stripped) plus the auth headers (see [dshApplyAuth]). */
    private fun authBuilder(url: String): Request.Builder =
        dshApplyAuth(Request.Builder().url(url), remoteBase(), requireToken())

    private suspend fun execute(request: Request, quick: Boolean = false): String = withContext(Dispatchers.IO) {
        // the same canonical key the cards, tools and relay use: one cooldown per box, never per bare host
        val hostKey = CloudCooldownTracker.canonicalKeyFor(prefs.remoteUrl.value)
        (if (quick) quickClient else client).newCall(request).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (resp.code == 401) {
                throw DshUnavailableException(
                    "Remote DeepSeek Harness rejected the token (401). Check it in Settings → DeepSeek Harness.", disabled = true
                )
            }
            if (resp.code == 404 && !isJson) throw DshUnavailableException("This server has no DeepSeek Harness support yet. Update and restart the server.", outdated = true)
            if (resp.code == 503 && text.contains("\"disabled\":true")) {
                throw DshUnavailableException("The server was started with DeepSeek Harness turned off. Restart it to use it.", disabled = true)
            }
            if (!resp.isSuccessful) {
                CloudCooldownTracker.recordFromError(text, hostKey)
                val msg = runCatching { DshJson.parseToJsonElement(text).obj() }.getOrNull()
                    ?.let { it.str("error") ?: it.o("error")?.str("message") ?: it.str("message") }
                    ?: text.trim().take(200)
                error(msg.ifBlank { "HTTP ${resp.code}" })
            }
            CloudCooldownTracker.clear(hostKey)
            text
        }
    }

    private fun get(path: String) = authBuilder(url(path)).get().build()

    private fun post(path: String, body: JsonElement = JsonObject(emptyMap())) =
        authBuilder(url(path)).post(DshJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()

    /**
     * Verifies the whole link for the settings screen: the bridge answers `/health`, dsh answers its status, and
     * the reverse MCP relay state is read. The first failure is the result's error.
     */
    suspend fun testConnection(): Result<DshConnectionTest> = runCatching {
        val healthUrl = dshRemoteUrl(remoteBase(), "/health").toString()
        val (healthOk, harnesses) = withContext(Dispatchers.IO) {
            client.newCall(authBuilder(healthUrl).get().build()).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (resp.code != 200) {
                    val msg = runCatching { DshJson.parseToJsonElement(text).obj() }.getOrNull()
                        ?.let { it.str("error") ?: it.o("error")?.str("message") ?: it.str("message") }
                        ?: text.trim().take(200)
                    error("Bridge health check failed: HTTP ${resp.code} $msg")
                }
                val health = DshJson.parseToJsonElement(text).obj()
                (health?.bool("ok") == true) to
                    ((health?.get("harnesses") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }.orEmpty())
            }
        }
        if (!healthOk) error("Bridge health check did not answer ok")
        val st = status().getOrThrow()
        val relayUrl = dshRemoteUrl(remoteBase(), "/api/dsh/mcp-relay/status").toString()
        val relay = DshJson.decodeFromString<DshMcpRelayStatus>(execute(authBuilder(relayUrl).get().build()))
        DshConnectionTest(healthOk = true, status = st, relay = relay, harnesses = harnesses)
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun answer(text: String): JsonObject = DshJson.parseToJsonElement(text).obj() ?: error("bad answer from the server")

    private fun checked(text: String, what: String): JsonObject {
        val o = answer(text)
        if (o.bool("success") != true) error(o.str("error")?.take(400) ?: what)
        return o
    }

    // ---- SDK (relayed)

    /** Calls one SDK method (`session/query`, `session/working-directory/set`…); its result (JsonNull when none). */
    suspend fun rpc(method: String, params: JsonElement? = null, timeoutMs: Long? = null): Result<JsonElement> = runCatching {
        val body = buildJsonObject {
            put("method", method)
            put("params", params ?: JsonObject(emptyMap()))
            timeoutMs?.let { put("timeout_ms", it) }
        }
        val o = answer(execute(post("/rpc", body)))
        if (o.bool("success") != true) {
            throw DshRpcException(
                o.str("error")?.take(400) ?: "DeepSeek Harness did not answer",
                code = o.long("code")?.toInt(),
                unavailable = o.bool("dsh_unavailable") == true,
                notInstalled = o.bool("not_installed") == true
            )
        }
        o["result"] ?: JsonNull
    }

    /** Answers a waiting request (question, approval) with [result]. */
    suspend fun reply(key: String, result: JsonElement): Result<Unit> = runCatching {
        checked(execute(post("/requests/$key/reply", buildJsonObject { put("result", result) })), L.agent.dshBridgeClient.deepseekHarnessDidNotTakeThe)
    }

    /** Requests waiting for an answer (questions, approvals), each `{key, method, params, session_id, seq}`. */
    suspend fun pendingRequests(): Result<List<JsonObject>> = runCatching {
        (checked(execute(get("/requests")), L.agent.dshBridgeClient.noRequests)["requests"] as? JsonArray).orEmpty().mapNotNull { it.obj() }
    }

    /**
     * dsh's events (every chat) from bridge sequence number [since] on (-1: only new ones). The flow ends when the
     * socket closes; the caller reconnects with the last sequence number it saw.
     */
    fun events(since: Long): Flow<DshSocketEvent> = callbackFlow {
        // the same canonical key the cards, tools and relay use: one cooldown per box, never per bare host
        val hostKey = CloudCooldownTracker.canonicalKeyFor(prefs.remoteUrl.value)
        val wsUrl = url("/ws?since=$since").replaceFirst("http", "ws")
        // Bounded instead of unlimited: a slower consumer ends the flow rather than growing the heap, and the caller
        // reconnects from its last sequence number, so the bridge replays what was not read (never a lost turn/end).
        fun emit(event: DshSocketEvent, socket: WebSocket? = null) {
            if (trySend(event).isSuccess) return
            runCatching { socket?.close(1000, null) }
            close()
        }
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                CloudCooldownTracker.clear(hostKey)
                emit(DshSocketEvent.Opened, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { DshJson.parseToJsonElement(text).obj() }.getOrNull()?.let { emit(DshSocketEvent.Frame(it), webSocket) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                emit(DshSocketEvent.Closed(null), webSocket)
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = runCatching { response?.peekBody(4096)?.string() }.getOrNull().orEmpty()
                if (response != null && !response.isSuccessful) {
                    CloudCooldownTracker.recordFromError(body, hostKey)
                }
                emit(
                    DshSocketEvent.Closed(
                        t.message ?: L.agent.dshBridgeClient.connectionFailed,
                        disabled = response?.code == 503 && body.contains("\"disabled\":true"),
                        outdated = response?.code == 404
                    ),
                    webSocket
                )
                close()
            }
        }
        val ws = wsClient.newWebSocket(authBuilder(wsUrl).build(), listener)
        awaitClose { ws.close(1000, null) }
    }.buffer(256)

    // ---- process, install

    suspend fun status(): Result<DshStatus> = runCatching { DshJson.decodeFromString<DshStatus>(execute(get("/status"), quick = true)) }

    suspend fun start(): Result<Unit> = runCatching { checked(execute(post("/start")), L.agent.dshBridgeClient.deepseekHarnessDidNotStart) }

    suspend fun restart(): Result<Unit> = runCatching { checked(execute(post("/restart")), L.agent.dshBridgeClient.deepseekHarnessDidNotRestart) }

    suspend fun stopProcess(): Result<Unit> = runCatching { checked(execute(post("/stop")), L.agent.dshBridgeClient.deepseekHarnessDidNotStop) }

    /** Starts installing ("install"), updating ("update") or removing ("remove") dsh on the server. */
    suspend fun startCliJob(action: String, deleteSettings: Boolean = false): Result<DshCliJob> = runCatching {
        val body = if (action == "remove") buildJsonObject { put("delete_settings", deleteSettings) } else JsonObject(emptyMap())
        val r = DshJson.decodeFromString<CliJobResponse>(execute(post("/cli/$action", body)))
        if (!r.success) error(r.error ?: "Could not start the $action")
        r.job ?: DshCliJob(kind = action, running = true)
    }

    suspend fun cliJob(): Result<DshCliJob?> = runCatching { DshJson.decodeFromString<CliJobResponse>(execute(get("/cli/job"))).job }

    // ---- settings

    suspend fun config(): Result<DshConfig> = runCatching {
        val r = DshJson.decodeFromString<ConfigResponse>(execute(get("/config")))
        if (!r.success) error(r.error ?: "no settings")
        r.config ?: DshConfig()
    }

    /**
     * Saves the fields in [patch] (provider, model, reasoning_effort, max_tokens, keys {ENV: value, "" deletes},
     * custom_providers (the whole list), mcp (the whole list), model_titles, idle_stop_minutes, web).
     */
    suspend fun saveConfig(patch: JsonObject): Result<DshConfigSaved> = runCatching {
        val r = DshJson.decodeFromString<ConfigResponse>(execute(post("/config", patch)))
        if (!r.success) error(r.error ?: "The server did not save the settings")
        DshConfigSaved(r.config ?: DshConfig(), r.restart_pending)
    }

    /** The endpoint's models and what each can do, with the editor's values ([provider] saved or not; blank [apiKey] = the saved one). */
    suspend fun fetchModels(provider: DshCustomProvider, apiKey: String = ""): Result<DshFetchModelsResponse> = runCatching {
        val body = providerBody(provider, apiKey, null)
        DshJson.decodeFromString<DshFetchModelsResponse>(execute(post("/providers/fetch-models", body)))
    }

    /** One short message through [provider] to [model] (blank: its first model). */
    suspend fun testProvider(provider: DshCustomProvider, apiKey: String = "", model: String = ""): Result<DshProviderTestResult> = runCatching {
        val r = DshJson.decodeFromString<ProviderTestResponse>(execute(post("/providers/test", providerBody(provider, apiKey, model))))
        r.result ?: error(r.error ?: "No answer")
    }

    private fun providerBody(provider: DshCustomProvider, apiKey: String, model: String?): JsonObject {
        val fields = DshJson.encodeToJsonElement(DshCustomProvider.serializer(), provider).obj().orEmpty()
        return JsonObject(fields + mapOf("api_key" to JsonPrimitive(apiKey.trim())) + (model?.let { mapOf("model" to JsonPrimitive(it)) } ?: emptyMap()))
    }

    /** Every provider's models (dsh must be running; [start] starts it first). */
    suspend fun models(start: Boolean = false): Result<List<DshModel>> = runCatching {
        val text = execute(get("/models" + if (start) "?start=1" else ""))
        // hundreds of models (OpenRouter alone has 400+): read off the main thread
        val r = withContext(Dispatchers.Default) { DshJson.decodeFromString<ModelsResponse>(text) }
        if (!r.success) error(r.error ?: "no models")
        r.models.orEmpty()
    }

    /** Switches one chat's model (a new chat is created by it). */
    suspend fun setModel(sessionId: String, provider: String, model: String, effort: String?): Result<Unit> = runCatching {
        checked(execute(post("/model", buildJsonObject {
            put("session_id", sessionId); put("provider", provider); put("model", model)
            effort?.takeIf { it.isNotBlank() }?.let { put("reasoning_effort", it) }
        })), L.agent.dshBridgeClient.couldNotSwitchTheModel)
    }

    /** Stop: the chat's turn and its shell jobs. */
    suspend fun cancel(sessionId: String): Result<JsonElement> = runCatching {
        checked(execute(post("/cancel", buildJsonObject { put("session_id", sessionId) })), L.agent.dshBridgeClient.couldNotStop)["result"] ?: JsonNull
    }

    suspend fun killJob(sessionId: String, jobId: String): Result<Unit> = runCatching {
        checked(execute(post("/kill-job", buildJsonObject { put("session_id", sessionId); put("job_id", jobId) })), L.agent.dshBridgeClient.couldNotStopTheCommand)
    }

    // ---- chats on disk

    suspend fun sessions(): Result<List<DshSession>> = runCatching {
        val text = execute(get("/sessions"))
        val r = withContext(Dispatchers.Default) { DshJson.decodeFromString<SessionsResponse>(text) }
        if (!r.success) error(r.error ?: "no chats")
        r.sessions
    }

    /**
     * The last [tail] turns ([beforeSeq]: older than that; [maxBytes] > 0: fewer when they are bigger than that, the
     * newest always), events after [afterSeq], or (both 0/-1) the whole chat. A bridge without `max_bytes` ignores it.
     */
    suspend fun transcript(sessionId: String, tail: Int = 0, beforeSeq: Long = -1, afterSeq: Long = -1, maxBytes: Int = 0, previews: Boolean = false): Result<DshTranscriptPage> = runCatching {
        val q = StringBuilder("/transcript?session=").append(enc(sessionId))
        if (afterSeq >= 0) q.append("&after_seq=").append(afterSeq)
        else if (tail > 0) {
            q.append("&tail=").append(tail)
            if (maxBytes > 0) q.append("&max_bytes=").append(maxBytes)
            // big tool results cut (read whole with event() when a card is opened)
            if (previews) q.append("&preview=1")
            if (beforeSeq >= 0) q.append("&before_seq=").append(beforeSeq)
        }
        val perfStart = if (ChatPerf.on) System.nanoTime() else 0L
        val text = execute(get(q.toString()))
        val perfFetched = if (ChatPerf.on) System.nanoTime() else 0L
        val r = withContext(Dispatchers.Default) { DshJson.decodeFromString<TranscriptResponse>(text) }
        if (ChatPerf.on) ChatPerf.net("dsh transcript tail=$tail before=$beforeSeq after=$afterSeq", text.length.toLong(),
            (perfFetched - perfStart) / 1_000_000, (System.nanoTime() - perfFetched) / 1_000_000)
        if (!r.success) error(r.error ?: "Could not read the chat")
        r.transcript ?: DshTranscriptPage(session = sessionId)
    }

    /** One event of a chat's log, whole (an opened card whose page carried a preview). */
    suspend fun event(sessionId: String, seq: Long): Result<JsonObject> = runCatching {
        val o = answer(execute(get("/event?session=" + enc(sessionId) + "&seq=" + seq)))
        if (o.bool("success") != true) error(o.str("error") ?: "no such event")
        o.o("event") ?: error("no such event")
    }

    /** Address of a picture sent in a chat (`sha256:<hex>` or the hex). */
    fun attachmentUrl(sha256: String): String = url("/attachment?sha256=" + enc(sha256.removePrefix("sha256:")))

    suspend fun renameSession(id: String, title: String): Result<Unit> = runCatching {
        checked(execute(post("/sessions/${enc(id)}/rename", buildJsonObject { put("title", title) })), L.agent.dshBridgeClient.couldNotRename)
    }

    suspend fun archiveSession(id: String, archived: Boolean): Result<Unit> = runCatching {
        checked(execute(post("/sessions/${enc(id)}/archive", buildJsonObject { put("archived", archived) })), L.agent.dshBridgeClient.couldNotArchive)
    }

    /** Deletes the chat and its subagents' chats. */
    suspend fun deleteSession(id: String): Result<Unit> = runCatching {
        checked(execute(post("/sessions/${enc(id)}/delete")), L.agent.dshBridgeClient.couldNotDeleteTheChat)
    }

    // ---- plugins (dsh's own plugin manager, in the running dsh)

    private fun pluginsAnswer(text: String, what: String): DshPluginsAnswer {
        val o = checked(text, what)
        return DshPluginsAnswer(o["result"] ?: JsonNull, o.bool("restart_pending") == true, o.str("request_id"), o, o.bool("cached") == true)
    }

    /** `{result:{bundles[], plugins[]}, managed[], unsupported[]}` (starts dsh when needed). */
    suspend fun plugins(): Result<DshPluginsAnswer> = runCatching { pluginsAnswer(execute(get("/plugins")), L.agent.dshBridgeClient.couldNotListThePlugins) }

    suspend fun inspectPlugin(spec: String): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/inspect", buildJsonObject { put("spec", spec) })), L.agent.dshBridgeClient.couldNotReadThePlugin)
    }

    /** Installs [spec] (npm name, GitHub repo, URL); progress comes live as `plugin` items of the event stream under [requestId]. */
    suspend fun installPlugin(spec: String, requestId: String, approvedBuilds: List<String> = emptyList()): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/install", buildJsonObject {
            put("spec", spec); put("request_id", requestId)
            if (approvedBuilds.isNotEmpty()) put("approved_builds", JsonArray(approvedBuilds.map { JsonPrimitive(it) }))
        })), L.agent.dshBridgeClient.couldNotInstallThePlugin)
    }

    suspend fun cancelPluginInstall(requestId: String): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/cancel", buildJsonObject { put("request_id", requestId) })), L.agent.dshBridgeClient.couldNotCancel)
    }

    suspend fun setBundleEnabled(name: String, enabled: Boolean): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/bundle", buildJsonObject { put("name", name); put("enabled", enabled) })), L.agent.dshBridgeClient.couldNotSwitchTheBundle)
    }

    suspend fun setPluginEnabled(id: String, enabled: Boolean): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/plugin", buildJsonObject { put("id", id); put("enabled", enabled) })), L.agent.dshBridgeClient.couldNotSwitchThePlugin)
    }

    suspend fun updatePlugin(name: String, version: String, requestId: String): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/update", buildJsonObject {
            put("name", name); put("version", version); put("request_id", requestId)
        })), L.agent.dshBridgeClient.couldNotUpdateThePlugin)
    }

    suspend fun removePlugin(name: String): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(post("/plugins/remove", buildJsonObject { put("name", name) })), L.agent.dshBridgeClient.couldNotRemoveThePlugin)
    }

    suspend fun pluginVersions(name: String): Result<DshPluginsAnswer> = runCatching {
        pluginsAnswer(execute(get("/plugins/versions?name=" + enc(name))), L.agent.dshBridgeClient.couldNotListTheVersions)
    }

    // ---- approvals

    suspend fun approvals(): Result<DshApprovals> = runCatching { approvalsOf(execute(get("/approvals"))) }

    /**
     * Changes what chats may do before they ask: [default] for new chats, [mode] of chat [sessionId], [allowTool]: a tool
     * that chat may run from now on without asking.
     */
    suspend fun setApprovals(sessionId: String? = null, mode: String? = null, default: String? = null, allowTool: String? = null): Result<DshApprovals> = runCatching {
        approvalsOf(execute(post("/approvals", buildJsonObject {
            sessionId?.let { put("session_id", it) }
            mode?.let { put("mode", it) }
            default?.let { put("default", it) }
            allowTool?.let { put("allow_tool", it) }
        })))
    }

    private fun approvalsOf(text: String): DshApprovals {
        val r = DshJson.decodeFromString<ApprovalsResponse>(text)
        if (!r.success) error(r.error ?: "the server did not answer")
        return r.approvals ?: DshApprovals()
    }

    // ---- browser access

    /** dsh's login link for the browser, opening chat [sessionId] (null: none). Never throws for "off": see [DshWebLink.web_enabled]. */
    suspend fun webLink(sessionId: String?): Result<DshWebLink> = runCatching {
        DshJson.decodeFromString<DshWebLink>(execute(get("/web" + (sessionId?.let { "?session=" + enc(it) } ?: ""))))
    }

    // ---- files

    /**
     * Saves a file on the server (the bridge's `/api/upload`: `<project>/.gemini/attachments`); its path there.
     * The standalone dsh-bridge has no `/api/upload` yet, so over the remote bridge this fails soft: the caller
     * notes the attachment could not be saved instead of sending it.
     */
    suspend fun upload(fileName: String, base64: String, projectPath: String): Result<String> = runCatching {
        val body = buildJsonObject {
            put("filename", JsonPrimitive(fileName))
            put("base64Data", JsonPrimitive(base64))
            if (projectPath.isNotBlank()) put("projectPath", JsonPrimitive(projectPath))
        }
        val uploadUrl = dshRemoteUrl(remoteBase(), "/api/upload").toString()
        val req = authBuilder(uploadUrl)
            .post(DshJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        DshJson.parseToJsonElement(execute(req)).obj().str("path") ?: error("the server did not save the file")
    }

    /** The remote host's workspace directories (`GET /api/workspaces`): the workspace root first, then its projects. */
    suspend fun listWorkspaces(): Result<List<String>> = runCatching {
        val url = dshRemoteUrl(remoteBase(), "/api/workspaces").toString()
        val obj = DshJson.parseToJsonElement(execute(authBuilder(url).get().build())).obj()
            ?: error("bad answer from the server")
        (obj["directories"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content }
            ?.takeIf { it.isNotEmpty() }
            ?: listOfNotNull(obj.str("workspace")?.takeIf { it.isNotBlank() })
    }
}
