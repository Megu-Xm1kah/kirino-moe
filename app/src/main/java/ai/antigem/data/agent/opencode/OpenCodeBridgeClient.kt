package ai.antigem.data.agent.opencode

import ai.antigem.ui.chat.ChatPerf
import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.a
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.o
import ai.antigem.data.agent.obj
import ai.antigem.data.agent.str
import ai.antigem.data.agent.dsh.DshPreferences
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteBaseUrl
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.agent.dsh.dshRouteParts
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.domain.model.McpToolInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/** OpenCode is turned off on the bridge, or the bridge has no OpenCode support yet. */
class OpenCodeUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

@Serializable
data class OpenCodeStatus(
    val success: Boolean = false,
    val installed: Boolean = false,
    val running: Boolean = false,
    val starting: Boolean = false,
    /** The user pressed Stop: nothing starts it again until Start. */
    val stopped_by_user: Boolean = false,
    val binary: String? = null,
    val version: String? = null,
    val error: String? = null,
    val logs: List<String>? = null,
    val uptime_seconds: Long? = null
)

@Serializable
data class OpenCodeCustomModel(
    val id: String,
    val name: String? = null,
    val context_length: Long? = null,
    val max_output_tokens: Long? = null,
    val reasoning: Boolean = false,
    val no_tools: Boolean = false,
    val images: Boolean = false,
    /** Fetched models only: where the bridge found what the model can do ("endpoint", "ollama", "models.dev"); never saved. */
    val detected: String? = null
)

@Serializable
data class OpenCodeCustomProvider(
    val id: String = "",
    val name: String = "",
    /** "openai" (chat/completions) or "anthropic" (messages). */
    val kind: String = "openai",
    val base_url: String = "",
    /** Only sent when saving (blank keeps the saved key, "-" clears it); the bridge never returns it. */
    val api_key: String? = null,
    val has_api_key: Boolean = false,
    val api_key_hint: String? = null,
    val headers: Map<String, String>? = null,
    val models: List<OpenCodeCustomModel> = emptyList()
)

@Serializable
private data class CustomProvidersResponse(
    val success: Boolean = false,
    val error: String? = null,
    val providers: List<OpenCodeCustomProvider> = emptyList()
)

@Serializable
private data class CustomProviderResponse(val success: Boolean = false, val error: String? = null, val provider: OpenCodeCustomProvider? = null)

@Serializable
private data class FetchModelsResponse(val success: Boolean = false, val error: String? = null, val models: List<OpenCodeCustomModel> = emptyList())

@Serializable
private data class FetchModelsRequest(val kind: String, val base_url: String, val api_key: String, val id: String)

/** An install / update of OpenCode running on the bridge (its log grows while it runs). */
@Serializable
data class OpenCodeCliJob(
    val kind: String = "",
    val running: Boolean = false,
    val exit_code: Int? = null,
    val log: String = ""
)

@Serializable
private data class CliJobResponse(val success: Boolean = false, val error: String? = null, val job: OpenCodeCliJob? = null)

@Serializable
private data class SimpleResponse(val success: Boolean = false, val error: String? = null)

/**
 * Talks to the bridge's `/api/opencode/` endpoints. `/x/...` is OpenCode's own v2 API relayed by the bridge (which
 * runs `opencode serve` and adds its password); the rest is the bridge's own (status, custom providers).
 */
class OpenCodeBridgeClient(
    private val bridge: AgyBridgeService = AgyBridgeService.instance,
    /** Remote (Box) mode: the standalone dsh-bridge on the configured remote host serves `/api/opencode/`; the local bridge is never used. */
    val remote: Boolean = false,
    private val remotePrefs: DshPreferences? = null
) {
    private val jsonType = "application/json".toMediaType()

    private fun remoteBase(): HttpUrl = dshRemoteBaseUrl(remotePrefs?.remoteUrl?.value ?: DshPreferences.remoteSnapshot().first)
        ?: throw OpenCodeUnavailableException("Remote OpenCode is not configured: set the remote host in Settings → DeepSeek Harness.", disabled = true)

    private fun remoteToken(): String =
        (remotePrefs?.remoteToken?.value ?: DshPreferences.remoteSnapshot().second).trim().takeIf { it.isNotBlank() }
            ?: throw OpenCodeUnavailableException("Remote OpenCode token is not set: set it in Settings → DeepSeek Harness.", disabled = true)

    private fun url(path: String): String {
        if (!remote) return AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/opencode" + path
        val (routePath, routeQuery) = dshRouteParts(path)
        return dshRemoteUrl(remoteBase(), "/api/opencode$routePath", routeQuery).toString()
    }

    /** A builder for [path] with the remote bridge's auth headers (see `dshApplyAuth`); unused on the local bridge. */
    private fun authBuilder(path: String): Request.Builder =
        dshApplyAuth(Request.Builder().url(url(path)), remoteBase(), remoteToken())

    private fun uploadUrl(): String =
        if (!remote) AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/upload"
        else dshRemoteUrl(remoteBase(), "/api/upload").toString()

    /** Cold starts of `opencode serve` can take a while on a phone. */
    private val client by lazy {
        if (remote) CloudHttpPool.client(connectTimeoutSec = 15, readTimeoutSec = 75, writeTimeoutSec = 60)
        else bridge.client.newBuilder().readTimeout(75, TimeUnit.SECONDS).build()
    }

    /** The event stream: OpenCode sends a heartbeat every 15 s, so a minute of silence means the connection is dead. */
    private val streamClient by lazy {
        if (remote) CloudHttpPool.client(connectTimeoutSec = 15, readTimeoutSec = 60, writeTimeoutSec = 60)
        else bridge.client.newBuilder().readTimeout(60, TimeUnit.SECONDS).retryOnConnectionFailure(true).build()
    }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        // remote calls always carry the bridge token (and the InstaBox gate token when the URL has one):
        // applied here, the one choke point every HTTP request goes through, exactly as DshBridgeClient does
        if (remote) ai.antigem.data.agent.dsh.DshMcpRelayClient.noteCloudActivity()
        val authed = if (remote) dshApplyAuth(request.newBuilder(), remoteBase(), remoteToken()).build() else request
        client.newCall(authed).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (remote && resp.code == 401) {
                throw OpenCodeUnavailableException("Remote OpenCode rejected the token (401). Check it in Settings → DeepSeek Harness.", disabled = true)
            }
            if (resp.code == 404 && !isJson) throw OpenCodeUnavailableException("This server has no OpenCode support yet. Update and restart the server.", outdated = true)
            if (resp.code == 503 && text.contains("\"disabled\":true")) {
                throw OpenCodeUnavailableException("The server was started with OpenCode turned off. Restart it to use OpenCode.", disabled = true)
            }
            if (!resp.isSuccessful) {
                val msg = runCatching { OpenCodeJson.parseToJsonElement(text).obj() }.getOrNull()
                    ?.let { it.str("error") ?: it.o("error")?.str("message") ?: it.str("message") }
                    ?: text.trim().take(200)
                error(msg.ifBlank { "HTTP ${resp.code}" })
            }
            text
        }
    }

    // ---- OpenCode API (relayed)

    /** One request to OpenCode's `/api{path}`; the JSON answer (JsonNull for an empty one). */
    suspend fun api(method: String, path: String, body: JsonElement? = null): Result<JsonElement> = runCatching {
        val rb = when {
            body != null -> OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)
            method == "POST" || method == "PUT" || method == "PATCH" -> "{}".toRequestBody(jsonType)
            else -> null
        }
        val perfStart = if (ChatPerf.on) System.nanoTime() else 0L
        val text = execute(Request.Builder().url(url("/x$path")).method(method, rb).build())
        if (!ChatPerf.on) return@runCatching if (text.isBlank()) JsonNull else OpenCodeJson.parseToJsonElement(text)
        val perfFetched = System.nanoTime()
        val parsed = if (text.isBlank()) JsonNull else OpenCodeJson.parseToJsonElement(text)
        ChatPerf.net("opencode $method ${path.substringBefore('?')}", text.length.toLong(), (perfFetched - perfStart) / 1_000_000, (System.nanoTime() - perfFetched) / 1_000_000)
        parsed
    }

    suspend fun get(path: String) = api("GET", path)

    /** [get], with the size of the answer in chars (a chat's messages are read in pages up to a size). */
    suspend fun getSized(path: String): Result<Pair<JsonElement, Int>> = runCatching {
        val text = execute(Request.Builder().url(url("/x$path")).get().build())
        (if (text.isBlank()) JsonNull else OpenCodeJson.parseToJsonElement(text)) to text.length
    }
    suspend fun post(path: String, body: JsonElement? = null) = api("POST", path, body)

    /**
     * OpenCode's live events (every session), reconnecting until the collector stops. [onConnected] runs after each
     * (re)connection so the caller can resync what it may have missed.
     */
    fun events(onConnected: suspend () -> Unit, onDisconnected: (Throwable?) -> Unit): Flow<JsonObject> = flow {
        var backoff = 1_000L
        while (currentCoroutineContext().isActive) {
            var failure: Throwable? = null
            try {
                val req = (if (remote) authBuilder("/x/event") else Request.Builder().url(url("/x/event")))
                    .header("Accept", "text/event-stream").get().build()
                streamClient.newCall(req).execute().use { resp ->
                    if (resp.code == 503 && resp.peekBody(4096).string().contains("\"disabled\":true")) {
                        throw OpenCodeUnavailableException("OpenCode is turned off on the server.", disabled = true)
                    }
                    if (!resp.isSuccessful) error("HTTP ${resp.code}")
                    val source = resp.body?.source() ?: error("no body")
                    backoff = 1_000L
                    onConnected()
                    val data = StringBuilder()
                    while (currentCoroutineContext().isActive) {
                        val line = source.readUtf8Line() ?: break
                        when {
                            line.isEmpty() -> {
                                if (data.isNotEmpty()) {
                                    runCatching { OpenCodeJson.parseToJsonElement(data.toString()).obj() }.getOrNull()?.let { emit(it) }
                                    data.setLength(0)
                                }
                            }
                            line.startsWith("data:") -> {
                                if (data.isNotEmpty()) data.append('\n')
                                data.append(line.removePrefix("data:").removePrefix(" "))
                            }
                            // ": heartbeat" comments and other fields are ignored
                        }
                    }
                }
            } catch (e: OpenCodeUnavailableException) {
                onDisconnected(e)
                if (e.disabled || e.outdated) delay(60_000) else delay(backoff)
                continue
            } catch (e: Exception) {
                if (!currentCoroutineContext().isActive) break
                failure = e
            }
            onDisconnected(failure)
            delay(backoff)
            backoff = (backoff * 2).coerceAtMost(15_000L)
        }
    }.flowOn(Dispatchers.IO)

    // ---- bridge endpoints

    suspend fun status(): Result<OpenCodeStatus> = runCatching {
        OpenCodeJson.decodeFromString<OpenCodeStatus>(execute(Request.Builder().url(url("/status")).get().build()))
    }

    @Serializable
    data class OpenCodeNamedItem(val id: String, val display: String)

    @Serializable
    data class FeatureResponse(
        val success: Boolean = false,
        val error: String? = null,
        val output: String = "",
        val plugins: List<String> = emptyList(),
        val machines: List<String> = emptyList(),
        val items: List<OpenCodeNamedItem> = (plugins + machines).map { OpenCodeNamedItem(it, it) },
        val links: List<String> = emptyList(),
        val reloaded: Boolean = false,
        val message: String? = null,
        val source: String? = null,
        val data: JsonElement? = null
    )

    private suspend fun feature(path: String, body: JsonObject? = null): Result<FeatureResponse> = runCatching {
        val request = Request.Builder().url(url(path))
        if (body != null) request.post(body.toString().toRequestBody(jsonType))
        val response = OpenCodeJson.decodeFromString<FeatureResponse>(execute(request.build()))
        if (!response.success) error(response.error ?: "OpenCode request failed ($path)")
        response
    }

    suspend fun reload() = feature("/reload", buildJsonObject {})
    suspend fun plugins() = feature("/plugins")
    suspend fun addPlugin(pkg: String) = feature("/plugins/add", buildJsonObject { put("pkg", pkg) })
    suspend fun checkPlugins() = feature("/plugins/check", buildJsonObject {})
    suspend fun updatePlugins(pkg: String = "") = feature("/plugins/update", buildJsonObject { put("pkg", pkg) })
    suspend fun removePlugin(pkg: String) = feature("/plugins/remove", buildJsonObject { put("pkg", pkg) })

    suspend fun pair(remote: Boolean = false, externalUrl: String = "") = feature("/pair", buildJsonObject {
        put("remote", remote)
        put("url", externalUrl)
    })

    suspend fun stats(days: Int? = null, project: String? = null): Result<FeatureResponse> {
        val params = listOfNotNull(
            days?.takeIf { it > 0 }?.let { "days=$it" },
            project?.let { "project=" + java.net.URLEncoder.encode(it, "UTF-8") }
        )
        return feature("/stats" + if (params.isEmpty()) "" else params.joinToString("&", "?"))
    }

    suspend fun machines() = feature("/machines")
    suspend fun addMachine(name: String) = feature("/machines/add", buildJsonObject { put("name", name) })
    suspend fun removeMachine(name: String) = feature("/machines/remove", buildJsonObject { put("name", name) })
    suspend fun updateMachine(name: String = "") = feature("/machines/update", buildJsonObject { put("name", name) })

    suspend fun restart(): Result<Unit> = runCatching {
        val r = OpenCodeJson.decodeFromString<SimpleResponse>(execute(Request.Builder().url(url("/restart")).post("{}".toRequestBody(jsonType)).build()))
        if (!r.success) error(r.error ?: "OpenCode did not restart")
    }

    /** Stops the server; it stays stopped (also across restarts) until a start or restart. */
    suspend fun stop(): Result<Unit> = runCatching {
        val r = OpenCodeJson.decodeFromString<SimpleResponse>(execute(Request.Builder().url(url("/stop")).post("{}".toRequestBody(jsonType)).build()))
        if (!r.success) error(r.error ?: "OpenCode did not stop")
    }

    /** Starts installing ("install") or updating ("update") OpenCode on the server. */
    suspend fun startCliJob(action: String): Result<OpenCodeCliJob> = runCatching {
        val r = OpenCodeJson.decodeFromString<CliJobResponse>(execute(Request.Builder().url(url("/cli/$action")).post("{}".toRequestBody(jsonType)).build()))
        if (!r.success) error(r.error ?: "Could not start the $action")
        r.job ?: OpenCodeCliJob(kind = action, running = true)
    }

    suspend fun cliJob(): Result<OpenCodeCliJob?> = runCatching {
        OpenCodeJson.decodeFromString<CliJobResponse>(execute(Request.Builder().url(url("/cli/job")).get().build())).job
    }

    // ---- provider sign-in

    suspend fun integrations(): Result<List<OpenCodeAuth.Integration>> =
        get("/integration").map { OpenCodeAuth.integrations(it.obj().a("data")) }

    /** Starts an OAuth sign-in ([answer]: the method's form). */
    suspend fun startOAuth(integrationId: String, methodId: String, answer: Map<String, JsonElement>): Result<OpenCodeAuth.Attempt> =
        post("/integration/$integrationId/connect/oauth", kotlinx.serialization.json.buildJsonObject {
            put("methodID", kotlinx.serialization.json.JsonPrimitive(methodId))
            if (answer.isNotEmpty()) put("answer", JsonObject(answer))
            put("label", kotlinx.serialization.json.JsonPrimitive("Added from Kirino"))
        }).mapCatching { OpenCodeAuth.attempt(it.obj()) ?: error("OpenCode did not start the sign-in") }

    suspend fun oauthStatus(integrationId: String, attemptId: String): Result<OpenCodeAuth.AttemptStatus> =
        get("/integration/$integrationId/connect/oauth/$attemptId").map { OpenCodeAuth.status(it.obj()) }

    /** Finishes a sign-in that gave a code to paste. */
    suspend fun completeOAuth(integrationId: String, attemptId: String, code: String): Result<Unit> =
        post("/integration/$integrationId/connect/oauth/$attemptId/complete", kotlinx.serialization.json.buildJsonObject {
            put("code", kotlinx.serialization.json.JsonPrimitive(code))
        }).map { }

    suspend fun cancelOAuth(integrationId: String, attemptId: String): Result<Unit> =
        api("DELETE", "/integration/$integrationId/connect/oauth/$attemptId").map { }

    /** Uses credentials already on the server (Claude Code's login, an AWS profile, gcloud). */
    suspend fun connectExternal(integrationId: String, methodId: String, answer: Map<String, JsonElement>): Result<Unit> =
        post("/integration/$integrationId/connect/external", kotlinx.serialization.json.buildJsonObject {
            put("methodID", kotlinx.serialization.json.JsonPrimitive(methodId))
            if (answer.isNotEmpty()) put("answer", JsonObject(answer))
            put("label", kotlinx.serialization.json.JsonPrimitive("Added from Kirino"))
        }).map { }

    suspend fun connectKey(integrationId: String, key: String, answer: Map<String, JsonElement> = emptyMap(), label: String = "Added from Kirino"): Result<Unit> =
        post("/integration/$integrationId/connect/key", kotlinx.serialization.json.buildJsonObject {
            put("key", kotlinx.serialization.json.JsonPrimitive(key))
            if (answer.isNotEmpty()) put("answer", JsonObject(answer))
            put("label", kotlinx.serialization.json.JsonPrimitive(label))
        }).map { }

    /** The saved accounts (the bridge leaves their secrets out). */
    suspend fun credentials(): Result<List<OpenCodeAuth.Credential>> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/credentials")).get().build())).obj()
        if (o.bool("success") == false) error(o.str("error") ?: "Could not list the accounts")
        OpenCodeAuth.credentials(o.a("credentials"))
    }

    suspend fun activateCredential(id: String): Result<Unit> = post("/credential/$id/activate").map { }
    suspend fun removeCredential(id: String): Result<Unit> = api("DELETE", "/credential/$id").map { }

    /** Server mode: hands the 127.0.0.1 address a browser sign-in came back to over to the server (see the bridge). */
    suspend fun forwardOAuthCallback(callbackUrl: String): Result<Unit> = runCatching {
        val body = OpenCodeJson.encodeToString(JsonElement.serializer(), kotlinx.serialization.json.buildJsonObject {
            put("url", kotlinx.serialization.json.JsonPrimitive(callbackUrl))
        }).toRequestBody(jsonType)
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/oauth-callback")).post(body).build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "The server could not finish the sign-in")
    }

    /** Names of the MCP servers the app added (kept in the bridge's OpenCode config). */
    suspend fun mcpServers(): Result<Set<String>> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp")).get().build())).obj()
        if (o.bool("success") == false) error(o.str("error") ?: "Could not list the MCP servers")
        o.o("servers")?.keys ?: emptySet()
    }

    /** One MCP server as Settings shows it. [saved]: added from the app (it can be removed there). */
    data class McpServer(
        val name: String,
        val saved: Boolean,
        val config: JsonObject?,
        val status: String?,
        val error: String?,
        val tools: List<McpToolInfo> = emptyList()
    )

    private fun openCodeMcpTools(o: JsonObject?): Map<String, List<McpToolInfo>> {
        val map = o ?: return emptyMap()
        return map.entries.associate { (server, value) ->
            val tools = (value as? JsonArray).orEmpty().mapNotNull { element ->
                val tool = element.obj() ?: return@mapNotNull null
                val name = tool.str("name")?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val schemaElement = tool["inputSchema"]
                val schema = when (schemaElement) {
                    null, is JsonNull -> "{}"
                    is kotlinx.serialization.json.JsonPrimitive -> tool.str("inputSchema")?.takeIf { it.isNotBlank() } ?: "{}"
                    else -> schemaElement.toString()
                }
                McpToolInfo(name = name, description = tool.str("description").orEmpty(), inputSchema = schema)
            }.sortedBy { it.name }.distinctBy { it.name }
            server to tools
        }
    }

    /** The servers the app added plus every server OpenCode reports (the user's own config included), with their status. */
    suspend fun mcpList(): Result<List<McpServer>> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp")).get().build())).obj()
        if (o.bool("success") == false) error(o.str("error") ?: "Could not list the MCP servers")
        val saved = o.o("servers") ?: JsonObject(emptyMap())
        val live = o.o("status").a("data").orEmpty().mapNotNull { it.obj() }.associateBy { it.str("name").orEmpty() }
        // turned off in the app: OpenCode leaves them out of its live list, the bridge names them
        val off = o.a("off").orEmpty().mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }.toSet()
        val toolsByServer = openCodeMcpTools(o.o("tools"))
        (saved.keys + live.keys + off).filter { it.isNotBlank() }.distinct().sorted().map { name ->
            val st = live[name]?.o("status")
            val tools = toolsByServer[name].orEmpty()
            if (name in off) McpServer(name, name in saved.keys, saved[name]?.obj(), "disabled", null, tools)
            else McpServer(name, name in saved.keys, saved[name]?.obj(), st.str("status"), st.str("error"), tools)
        }
    }

    /** Turns server [name] off or on for every OpenCode chat (an OpenCode policy; works for the user's own config's servers too). */
    suspend fun setMcpEnabled(name: String, enabled: Boolean): Result<Unit> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject { put("enabled", kotlinx.serialization.json.JsonPrimitive(enabled)) }
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp/" + java.net.URLEncoder.encode(name, "UTF-8").replace("+", "%20")))
            .patch(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not change the MCP server")
    }

    /** Adds (or replaces) a local MCP server (a command OpenCode starts) for every OpenCode chat. */
    suspend fun addLocalMcp(name: String, command: List<String>, env: Map<String, String>): Result<Unit> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("local"))
            put("command", kotlinx.serialization.json.JsonArray(command.map { kotlinx.serialization.json.JsonPrimitive(it) }))
            if (env.isNotEmpty()) put("environment", JsonObject(env.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
        }
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp/$name"))
            .put(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not add the MCP server")
    }

    suspend fun removeMcp(name: String): Result<Unit> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp/$name")).delete().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not remove the MCP server")
    }

    /**
     * Teams: hidden `crew-…` agents (a member's persona and tool rules), extra MCP servers and tool patterns denied to every
     * other chat (the bridge's /api/opencode/crew; a null value removes an entry). The bridge rewrites the config and reloads.
     */
    suspend fun crew(change: JsonObject): Result<Unit> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/crew"))
            .post(OpenCodeJson.encodeToString(JsonElement.serializer(), change).toRequestBody(jsonType)).build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not set up the team member")
    }

    /** Adds (or replaces) a remote MCP server for every OpenCode chat. */
    suspend fun addRemoteMcp(name: String, url: String, headers: Map<String, String>): Result<Unit> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("remote"))
            put("url", kotlinx.serialization.json.JsonPrimitive(url))
            if (headers.isNotEmpty()) put("headers", kotlinx.serialization.json.JsonObject(headers.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
        }
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/mcp/$name"))
            .put(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not add the MCP server")
    }

    suspend fun customProviders(): Result<List<OpenCodeCustomProvider>> = runCatching {
        val r = OpenCodeJson.decodeFromString<CustomProvidersResponse>(execute(Request.Builder().url(url("/custom-providers")).get().build()))
        if (!r.success) error(r.error ?: "Could not load the custom providers")
        r.providers
    }

    /** Adds [p] (blank id) or updates it. */
    suspend fun saveCustomProvider(p: OpenCodeCustomProvider): Result<OpenCodeCustomProvider> = runCatching {
        val body = OpenCodeJson.encodeToString(p).toRequestBody(jsonType)
        val req = if (p.id.isBlank()) Request.Builder().url(url("/custom-providers")).post(body).build()
        else Request.Builder().url(url("/custom-providers/${p.id}")).put(body).build()
        val r = OpenCodeJson.decodeFromString<CustomProviderResponse>(execute(req))
        if (!r.success) error(r.error ?: "Could not save the provider")
        r.provider ?: p
    }

    suspend fun deleteCustomProvider(id: String): Result<Unit> = runCatching {
        val r = OpenCodeJson.decodeFromString<SimpleResponse>(execute(Request.Builder().url(url("/custom-providers/$id")).delete().build()))
        if (!r.success) error(r.error ?: "Could not remove the provider")
    }

    /** Saves a file on the server (the bridge's `/api/upload`: `<project>/.gemini/attachments`); its path there. */
    suspend fun upload(fileName: String, base64: String, projectPath: String): Result<String> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("filename", kotlinx.serialization.json.JsonPrimitive(fileName))
            put("base64Data", kotlinx.serialization.json.JsonPrimitive(base64))
            if (projectPath.isNotBlank()) put("projectPath", kotlinx.serialization.json.JsonPrimitive(projectPath))
        }
        val req = Request.Builder().url(uploadUrl())
            .post(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        OpenCodeJson.parseToJsonElement(execute(req)).obj().str("path") ?: error("the server did not save the file")
    }

    /** The model ids an endpoint lists (`GET {base}/models`). [savedId]: use that provider's saved key when [apiKey] is blank. */
    suspend fun fetchModels(kind: String, baseUrl: String, apiKey: String, savedId: String = ""): Result<List<OpenCodeCustomModel>> = runCatching {
        val body = OpenCodeJson.encodeToString(FetchModelsRequest(kind, baseUrl, apiKey, savedId)).toRequestBody(jsonType)
        val r = OpenCodeJson.decodeFromString<FetchModelsResponse>(execute(Request.Builder().url(url("/custom-providers/fetch-models")).post(body).build()))
        if (!r.success) error(r.error ?: "Could not list the models")
        r.models
    }

    /** Privacy gateway availability and per-provider levels on this client's host (Phone or Cloud). */
    suspend fun privacyStatus(): Result<Pair<Boolean, Map<String, PrivacyLevel>>> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/privacy")).get().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not read privacy status")
        val available = o.bool("available") == true
        val levelsObj = o.o("levels")
        val map = linkedMapOf<String, PrivacyLevel>()
        levelsObj?.forEach { (pid, elem) ->
            val lvl = PrivacyLevel.fromKey((elem as? kotlinx.serialization.json.JsonPrimitive)?.content)
            if (lvl != PrivacyLevel.OFF) map[pid] = lvl
        }
        available to map
    }

    /** Updates a provider's privacy gateway level on this client's host (Phone or Cloud). */
    suspend fun setPrivacyLevel(providerId: String, level: PrivacyLevel): Result<Map<String, PrivacyLevel>> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("provider_id", kotlinx.serialization.json.JsonPrimitive(providerId))
            put("level", kotlinx.serialization.json.JsonPrimitive(level.key))
        }
        val req = Request.Builder().url(url("/privacy"))
            .post(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        val o = OpenCodeJson.parseToJsonElement(execute(req)).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not update privacy level")
        val map = linkedMapOf<String, PrivacyLevel>()
        o.o("levels")?.forEach { (pid, elem) ->
            val lvl = PrivacyLevel.fromKey((elem as? kotlinx.serialization.json.JsonPrimitive)?.content)
            if (lvl != PrivacyLevel.OFF) map[pid] = lvl
        }
        map
    }

    /** Editable provider IDs and `"providerId/modelId"` keys from `opencode.jsonc` on this client's host. */
    suspend fun configBlocksIndex(): Result<EditableConfigIndex> = runCatching {
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/config-blocks")).get().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not read opencode.jsonc index")
        val pIds = o.a("provider_ids")?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.toSet().orEmpty()
        val mKeys = o.a("model_keys")?.mapNotNull { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }?.toSet().orEmpty()
        EditableConfigIndex(providerIds = pIds, modelKeys = mKeys)
    }

    /** Reads a provider or model JSON block from `opencode.jsonc` on this client's host. */
    suspend fun readConfigBlock(providerId: String, modelId: String? = null): Result<String> = runCatching {
        val q = buildString {
            append("?provider_id=").append(URLEncoder.encode(providerId, "UTF-8"))
            if (!modelId.isNullOrBlank()) append("&model_id=").append(URLEncoder.encode(modelId, "UTF-8"))
        }
        val o = OpenCodeJson.parseToJsonElement(execute(Request.Builder().url(url("/config-blocks$q")).get().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not load config block")
        o.str("json") ?: error("Empty config block")
    }

    /** Saves an edited provider or model JSON block in `opencode.jsonc` on this client's host; returns backup name. */
    suspend fun saveConfigBlock(providerId: String, modelId: String? = null, rawJson: String): Result<String?> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("provider_id", kotlinx.serialization.json.JsonPrimitive(providerId))
            if (!modelId.isNullOrBlank()) put("model_id", kotlinx.serialization.json.JsonPrimitive(modelId))
            put("json", kotlinx.serialization.json.JsonPrimitive(rawJson))
        }
        val req = Request.Builder().url(url("/config-blocks"))
            .put(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        val o = OpenCodeJson.parseToJsonElement(execute(req)).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not save config block")
        o.str("backup")?.takeIf { it.isNotBlank() }
    }

    /** Deletes a provider or model block from `opencode.jsonc` on this client's host; returns backup name. */
    suspend fun deleteConfigBlock(providerId: String, modelId: String? = null): Result<String?> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("provider_id", kotlinx.serialization.json.JsonPrimitive(providerId))
            if (!modelId.isNullOrBlank()) put("model_id", kotlinx.serialization.json.JsonPrimitive(modelId))
        }
        val req = Request.Builder().url(url("/config-blocks"))
            .delete(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        val o = OpenCodeJson.parseToJsonElement(execute(req)).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not delete config block")
        o.str("backup")?.takeIf { it.isNotBlank() }
    }

    /** Restores a backup created by [saveConfigBlock] or [deleteConfigBlock] on this client's host. */
    suspend fun restoreConfigBackup(backupName: String): Result<Unit> = runCatching {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("backup", kotlinx.serialization.json.JsonPrimitive(backupName))
        }
        val req = Request.Builder().url(url("/config-blocks/restore"))
            .post(OpenCodeJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        val o = OpenCodeJson.parseToJsonElement(execute(req)).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Could not restore backup")
    }
}
