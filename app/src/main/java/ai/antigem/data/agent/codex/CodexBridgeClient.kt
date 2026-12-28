package ai.antigem.data.agent.codex

import ai.antigem.ui.chat.ChatPerf
import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.bool
import ai.antigem.data.agent.long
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit

val CodexJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = true }

/** Codex is turned off on the bridge, or the bridge has no Codex support yet. */
class CodexUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

/** An error Codex answered (a JSON-RPC error), or the bridge could not reach Codex at all ([unavailable]). */
class CodexRpcException(message: String, val code: Int? = null, val unavailable: Boolean = false) : Exception(message)

@Serializable
data class CodexStatus(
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
    val uptime_seconds: Long? = null,
    /** Codex comes from the Termux package repository (`pkg install codex`). */
    val termux_package: Boolean = false
)

/** An install / update of Codex running on the bridge (its log grows while it runs). */
@Serializable
data class CodexCliJob(
    val kind: String = "",
    val running: Boolean = false,
    val exit_code: Int? = null,
    val log: String = ""
)

@Serializable
private data class CliJobResponse(val success: Boolean = false, val error: String? = null, val job: CodexCliJob? = null)

data class CodexFeatureFlag(val name: String, val stage: String, val enabled: Boolean)
data class CodexRemoteControlResult(val result: JsonElement?, val output: String)

@Serializable
private data class SimpleResponse(val success: Boolean = false, val error: String? = null)

/** A turn's model and token use as Codex recorded them (history has neither). */
data class CodexTurnMeta(
    val model: String?,
    val effort: String?,
    val usage: ai.antigem.domain.model.TokenUsage?,
    val durationMs: Long?
)

/** One frame of the bridge's Codex event stream (see the bridge's pkg/codex). */
sealed class CodexSocketEvent {
    data object Opened : CodexSocketEvent()
    /** `bridge_state` (attached / spawned / exited) or `bridge_line` (one Codex notification or request). */
    data class Frame(val frame: JsonObject) : CodexSocketEvent()
    data class Closed(val error: String?, val disabled: Boolean = false, val outdated: Boolean = false) : CodexSocketEvent()
}

/**
 * Talks to the bridge's `/api/codex/` endpoints. The bridge runs one `codex app-server` (OpenAI's JSON-RPC protocol,
 * the one the VSCode extension speaks) for every Codex chat: [rpc] calls one of its methods, [events] follows every
 * notification and request it sends, and [reply] answers a request (approval, question).
 */
class CodexBridgeClient(
    private val bridge: AgyBridgeService = AgyBridgeService.instance,
    /** Remote (Box) mode: the standalone dsh-bridge on the configured remote host serves `/api/codex/`; the local bridge is never used. */
    val remote: Boolean = false,
    private val remotePrefs: DshPreferences? = null
) {
    private val jsonType = "application/json".toMediaType()

    private fun remoteBase(): HttpUrl = dshRemoteBaseUrl(remotePrefs?.remoteUrl?.value ?: DshPreferences.remoteSnapshot().first)
        ?: throw CodexUnavailableException("Remote Codex is not configured: set the remote host in Settings → DeepSeek Harness.", disabled = true)

    private fun remoteToken(): String =
        (remotePrefs?.remoteToken?.value ?: DshPreferences.remoteSnapshot().second).trim().takeIf { it.isNotBlank() }
            ?: throw CodexUnavailableException("Remote Codex token is not set: set it in Settings → DeepSeek Harness.", disabled = true)

    private fun url(path: String): String {
        if (!remote) return AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/codex" + path
        val (routePath, routeQuery) = dshRouteParts(path)
        return dshRemoteUrl(remoteBase(), "/api/codex$routePath", routeQuery).toString()
    }

    /** A builder for [path] with the remote bridge's auth headers (see `dshApplyAuth`); unused on the local bridge. */
    private fun authBuilder(path: String): Request.Builder =
        dshApplyAuth(Request.Builder().url(url(path)), remoteBase(), remoteToken())

    private fun uploadUrl(): String =
        if (!remote) AuthPreferences.currentBridgeHttpUrl.trimEnd('/') + "/api/upload"
        else dshRemoteUrl(remoteBase(), "/api/upload").toString()

    /** A cold app-server start can take a while on a phone (the bridge waits up to 45 s). */
    private val client by lazy {
        if (remote) CloudHttpPool.client(connectTimeoutSec = 15, readTimeoutSec = 150, writeTimeoutSec = 60)
        else bridge.client.newBuilder().readTimeout(150, TimeUnit.SECONDS).build()
    }

    /** The remote event socket's client (the local bridge's is only for the phone bridge). */
    private val remoteWsClient by lazy { CloudHttpPool.webSocketClient() }

    private suspend fun execute(request: Request): String = withContext(Dispatchers.IO) {
        // remote calls always carry the bridge token (and the InstaBox gate token when the URL has one):
        // applied here, the one choke point every HTTP request goes through, exactly as DshBridgeClient does
        if (remote) ai.antigem.data.agent.dsh.DshMcpRelayClient.noteCloudActivity()
        val authed = if (remote) dshApplyAuth(request.newBuilder(), remoteBase(), remoteToken()).build() else request
        client.newCall(authed).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val isJson = text.trimStart().let { it.startsWith("{") || it.startsWith("[") }
            if (remote && resp.code == 401) {
                throw CodexUnavailableException("Remote Codex rejected the token (401). Check it in Settings → DeepSeek Harness.", disabled = true)
            }
            if (resp.code == 404 && !isJson) throw CodexUnavailableException("This server has no Codex support yet. Update and restart the server.", outdated = true)
            if (resp.code == 503 && text.contains("\"disabled\":true")) {
                throw CodexUnavailableException("The server was started with Codex turned off. Restart it to use Codex.", disabled = true)
            }
            if (!resp.isSuccessful) {
                val msg = runCatching { CodexJson.parseToJsonElement(text).obj() }.getOrNull()
                    ?.let { it.str("error") ?: it.o("error")?.str("message") ?: it.str("message") }
                    ?: text.trim().take(200)
                error(msg.ifBlank { "HTTP ${resp.code}" })
            }
            text
        }
    }

    private fun post(path: String, body: JsonElement) =
        Request.Builder().url(url(path)).post(CodexJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()

    // ---- Codex protocol (relayed)

    /** Calls one app-server method; its result (JsonNull when it has none). */
    suspend fun rpc(method: String, params: JsonElement? = null, timeoutMs: Long? = null): Result<JsonElement> =
        rpcSized(method, params, timeoutMs).map { it.first }

    /** [rpc], with the size of the answer in chars (a chat's history is read in pages up to a size). */
    suspend fun rpcSized(method: String, params: JsonElement? = null, timeoutMs: Long? = null, preview: Boolean = false): Result<Pair<JsonElement, Int>> = runCatching {
        val body = buildJsonObject {
            put("method", method)
            put("params", params ?: JsonObject(emptyMap()))
            timeoutMs?.let { put("timeout_ms", it) }
        }
        val perfStart = if (ChatPerf.on) System.nanoTime() else 0L
        // preview: big tool outputs of a history page come cut (read whole when a card is opened)
        val text = execute(post(if (preview) "/rpc?preview=1" else "/rpc", body))
        val perfFetched = if (ChatPerf.on) System.nanoTime() else 0L
        val o = CodexJson.parseToJsonElement(text).obj() ?: error("bad answer from the server")
        if (ChatPerf.on) ChatPerf.net("codex $method", text.length.toLong(), (perfFetched - perfStart) / 1_000_000, (System.nanoTime() - perfFetched) / 1_000_000)
        if (o.bool("success") != true) {
            throw CodexRpcException(
                o.str("error")?.take(400) ?: "Codex did not answer",
                code = o.long("code")?.toInt(),
                unavailable = o.bool("codex_unavailable") == true
            )
        }
        (o["result"] ?: JsonNull) to text.length
    }

    /** Answers a waiting request (approval, question) with [result]. */
    suspend fun reply(key: String, result: JsonElement): Result<Unit> = runCatching {
        val o = CodexJson.parseToJsonElement(execute(post("/requests/$key/reply", buildJsonObject { put("result", result) }))).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "Codex did not take the answer")
    }

    /**
     * Codex's live events (every chat) from bridge sequence number [since] on (-1: only new ones). The flow ends when
     * the socket closes; the caller reconnects with the last sequence number it saw.
     */
    fun events(since: Long): Flow<CodexSocketEvent> = callbackFlow {
        val wsUrl = url("/ws?since=$since").replaceFirst("http", "ws")
        // Bounded instead of unlimited: a slower consumer ends the flow rather than growing the heap, and the caller
        // reconnects from its last sequence number, so the bridge replays what was not read (never a lost turn/end).
        fun emit(event: CodexSocketEvent, socket: WebSocket? = null) {
            if (trySend(event).isSuccess) return
            runCatching { socket?.close(1000, null) }
            close()
        }
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                emit(CodexSocketEvent.Opened, webSocket)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                runCatching { CodexJson.parseToJsonElement(text).obj() }.getOrNull()?.let { emit(CodexSocketEvent.Frame(it), webSocket) }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                emit(CodexSocketEvent.Closed(null), webSocket)
                close()
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = runCatching { response?.peekBody(4096)?.string() }.getOrNull().orEmpty()
                emit(
                    CodexSocketEvent.Closed(
                        t.message ?: "connection failed",
                        disabled = response?.code == 503 && body.contains("\"disabled\":true"),
                        outdated = response?.code == 404
                    ),
                    webSocket
                )
                close()
            }
        }
        val ws = if (remote) remoteWsClient.newWebSocket(authBuilder("/ws?since=$since").build(), listener)
            else bridge.wsClient.newWebSocket(Request.Builder().url(wsUrl).build(), listener)
        awaitClose { ws.close(1000, null) }
    }.buffer(256)

    /** Each turn's model, effort, token use and duration (read by the bridge from the thread's record on disk). */
    suspend fun turnsMeta(threadId: String): Result<Map<String, CodexTurnMeta>> = runCatching {
        val o = CodexJson.parseToJsonElement(execute(Request.Builder().url(url("/turns-meta?thread=" + java.net.URLEncoder.encode(threadId, "UTF-8"))).get().build())).obj()
        if (o.bool("success") != true) error(o.str("error") ?: "no turn data")
        parseTurnsMeta(o)
    }

    companion object {
        /** The bridge's turns-meta answer → turn id → model, effort, usage and duration. */
        fun parseTurnsMeta(o: JsonObject?): Map<String, CodexTurnMeta> =
            o.o("turns")?.mapValues { (_, v) ->
                val t = v.obj()
                val u = t.o("usage")
                val model = t.str("model")?.ifBlank { null }
                CodexTurnMeta(
                    model = model,
                    effort = t.str("effort")?.ifBlank { null },
                    usage = u?.let {
                        val input = it.long("input_tokens") ?: 0
                        val cached = it.long("cached_input_tokens") ?: 0
                        ai.antigem.domain.model.TokenUsage(
                            promptTokens = (input - cached).coerceAtLeast(0).toInt(),
                            outputTokens = (it.long("output_tokens") ?: 0).toInt(),
                            cachedTokens = cached.toInt(),
                            cacheCreationTokens = (it.long("cache_write_input_tokens") ?: 0).toInt(),
                            reasoningTokens = (it.long("reasoning_output_tokens") ?: 0).toInt(),
                            totalTokens = (it.long("total_tokens") ?: 0).toInt(),
                            durationMs = t.long("duration_ms") ?: 0L,
                            model = model
                        )
                    },
                    durationMs = t.long("duration_ms")
                )
            }.orEmpty()
    }

    // ---- bridge endpoints

    private suspend fun checkedResponse(request: Request): JsonObject {
        val response = CodexJson.parseToJsonElement(execute(request)).obj() ?: error("Invalid Codex response")
        if (response.bool("success") != true) {
            error(response.str("error") ?: response.str("output") ?: "Codex command failed")
        }
        return response
    }

    suspend fun doctor(networkOnly: Boolean = false): Result<JsonElement> = runCatching {
        val path = if (networkOnly) "/doctor?network_only=true" else "/doctor"
        checkedResponse(Request.Builder().url(url(path)).build())["report"] ?: error("Codex returned no diagnostics report")
    }

    suspend fun features(): Result<List<CodexFeatureFlag>> = runCatching {
        val response = checkedResponse(Request.Builder().url(url("/features")).build())
        val flags = response["features"] as? kotlinx.serialization.json.JsonArray ?: error("Missing feature list")
        flags.map {
            val flag = it.obj()
            CodexFeatureFlag(
                flag.str("name") ?: error("Missing feature name"),
                flag.str("stage").orEmpty(),
                flag.bool("enabled") ?: error("Missing feature state")
            )
        }
    }

    suspend fun setFeature(name: String, enabled: Boolean): Result<String> = runCatching {
        val action = if (enabled) "enable" else "disable"
        checkedResponse(post("/features/$action", buildJsonObject { put("name", name) })).str("output").orEmpty()
    }

    suspend fun remoteControl(action: String): Result<CodexRemoteControlResult> = runCatching {
        require(action in setOf("start", "stop", "pair"))
        val response = checkedResponse(post("/remote-control/$action", buildJsonObject {}))
        CodexRemoteControlResult(response["result"]?.takeUnless { it is kotlinx.serialization.json.JsonNull }, response.str("output").orEmpty())
    }

    suspend fun status(): Result<CodexStatus> = runCatching {
        CodexJson.decodeFromString<CodexStatus>(execute(Request.Builder().url(url("/status")).get().build()))
    }

    suspend fun restart(): Result<Unit> = runCatching {
        val r = CodexJson.decodeFromString<SimpleResponse>(execute(post("/restart", JsonObject(emptyMap()))))
        if (!r.success) error(r.error ?: "Codex did not restart")
    }

    /** Stops app-server; it stays stopped (also across restarts) until a start or restart. */
    suspend fun stop(): Result<Unit> = runCatching {
        val r = CodexJson.decodeFromString<SimpleResponse>(execute(post("/stop", JsonObject(emptyMap()))))
        if (!r.success) error(r.error ?: "Codex did not stop")
    }

    /** Starts installing ("install") or updating ("update") Codex on the server. */
    suspend fun startCliJob(action: String): Result<CodexCliJob> = runCatching {
        val r = CodexJson.decodeFromString<CliJobResponse>(execute(post("/cli/$action", JsonObject(emptyMap()))))
        if (!r.success) error(r.error ?: "Could not start the $action")
        r.job ?: CodexCliJob(kind = action, running = true)
    }

    suspend fun cliJob(): Result<CodexCliJob?> = runCatching {
        CodexJson.decodeFromString<CliJobResponse>(execute(Request.Builder().url(url("/cli/job")).get().build())).job
    }

    // ---- custom providers (the bridge's pkg/codex/providers.go)

    /** The custom providers; [detect] also reads config.toml's own providers (starts Codex if it is not running). */
    suspend fun providers(detect: Boolean = false): Result<CodexProvidersResponse> = runCatching {
        CodexJson.decodeFromString<CodexProvidersResponse>(execute(Request.Builder().url(url("/providers" + if (detect) "?detect=1" else "")).get().build()))
    }

    /** Adds (blank id) or updates [provider]; a blank key keeps the saved one. */
    suspend fun saveProvider(provider: CodexProvider): Result<CodexProviderResponse> = runCatching {
        val body = CodexJson.encodeToString(CodexProvider.serializer(), provider).toRequestBody(jsonType)
        val req = if (provider.id.isBlank()) Request.Builder().url(url("/providers")).post(body).build()
        else Request.Builder().url(url("/providers/${provider.id}")).put(body).build()
        CodexJson.decodeFromString<CodexProviderResponse>(execute(req))
    }

    suspend fun deleteProvider(id: String): Result<Unit> = runCatching {
        val r = CodexJson.decodeFromString<SimpleResponse>(execute(Request.Builder().url(url("/providers/$id")).delete().build()))
        if (!r.success) error(r.error ?: "Could not remove the provider")
    }

    /** One short request to [model] with the form's values (saved or not). */
    suspend fun testProvider(provider: CodexProvider, model: String): Result<CodexProviderTestResult> = runCatching {
        val body = JsonObject(CodexJson.encodeToJsonElement(CodexProvider.serializer(), provider).obj().orEmpty() + ("model" to JsonPrimitive(model)))
        val r = CodexJson.decodeFromString<CodexProviderTestResponse>(execute(post("/providers/_test", body)))
        r.result ?: error(r.error ?: "No answer")
    }

    /** The endpoint's model list and what each model can do, with the form's values (saved or not). */
    suspend fun fetchProviderModels(provider: CodexProvider): Result<CodexFetchModelsResponse> = runCatching {
        CodexJson.decodeFromString<CodexFetchModelsResponse>(execute(post("/providers/_fetch", CodexJson.encodeToJsonElement(CodexProvider.serializer(), provider))))
    }

    /** Copies config.toml's provider [id] in; [chatgptDefault] also makes the ChatGPT login Codex's default again. */
    suspend fun importConfigProvider(id: String, chatgptDefault: Boolean): Result<CodexProviderResponse> = runCatching {
        CodexJson.decodeFromString<CodexProviderResponse>(execute(post("/providers/import-config", buildJsonObject {
            put("id", id); put("chatgpt_default", chatgptDefault)
        })))
    }

    /** Moves chat [threadId] to the provider of [model] (a copy of the chat on it; the old one is archived). */
    suspend fun switchThread(threadId: String, model: String): Result<CodexSwitchResponse> = runCatching {
        val r = CodexJson.decodeFromString<CodexSwitchResponse>(execute(post("/providers/switch", buildJsonObject {
            put("threadId", threadId); put("model", model)
        })))
        if (!r.success) error(r.error ?: "Could not move the chat")
        r
    }

    /** Saves a file on the server (the bridge's `/api/upload`: `<project>/.gemini/attachments`); its path there. */
    suspend fun upload(fileName: String, base64: String, projectPath: String): Result<String> = runCatching {
        val body = buildJsonObject {
            put("filename", JsonPrimitive(fileName))
            put("base64Data", JsonPrimitive(base64))
            if (projectPath.isNotBlank()) put("projectPath", JsonPrimitive(projectPath))
        }
        val req = Request.Builder().url(uploadUrl())
            .post(CodexJson.encodeToString(JsonElement.serializer(), body).toRequestBody(jsonType)).build()
        CodexJson.parseToJsonElement(execute(req)).obj().str("path") ?: error("the server did not save the file")
    }
}
