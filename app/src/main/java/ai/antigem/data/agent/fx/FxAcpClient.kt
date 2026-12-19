package ai.antigem.data.agent.fx

import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.data.agent.opencode.long
import ai.antigem.data.agent.opencode.o
import ai.antigem.data.agent.opencode.obj
import ai.antigem.data.agent.opencode.str
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** The bridge has no fx endpoint (old bridge), has fx turned off, or its URL/token is not configured. */
class FxUnavailableException(message: String, val disabled: Boolean = false, val outdated: Boolean = false) : Exception(message)

/** fx answered a JSON-RPC error (or the connection closed under a request). */
class FxRpcException(message: String, val code: Int? = null, val data: JsonElement? = null) : Exception(message)

/** One JSON-RPC error fx answered. */
data class FxRpcError(val code: Int? = null, val message: String = "fx error", val data: JsonElement? = null)

/** One JSON-RPC object the fx agent sent over the ACP socket. */
sealed class FxIncoming {
    data object Opened : FxIncoming()
    data class Request(val id: JsonElement, val method: String, val params: JsonObject) : FxIncoming()
    data class Notification(val method: String, val params: JsonObject) : FxIncoming()
    /**
     * The answer to one of our requests. It travels through the same ordered stream as notifications, so the
     * collector settles it only after every update fx sent before it was handled (a reply never completes
     * ahead of its own last tool call).
     */
    data class Response(val id: Long, val result: JsonElement? = null, val error: FxRpcError? = null) : FxIncoming()
    data class Closed(val error: String?, val disabled: Boolean = false, val outdated: Boolean = false) : FxIncoming()
}

/** The ACP JSON dialect: unknown fields are kept out of the way, absent values stay absent. */
internal val FxJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true; isLenient = true }

/** A model id as a launch parameter may carry it (the bridge re-checks membership per provider). */
internal val FX_MODEL_ID = Regex("^[A-Za-z0-9][A-Za-z0-9._:/-]{0,255}$")

/**
 * `GET /api/fx/acp` on the bridge, as the WebSocket URL: the provider plus the launch flags the fx process
 * takes ([model] when the saved choice is well-shaped, [effort], [speed] as fast/ultrafast). The bridge
 * resolves model and effort against the provider's configured models and per-model levels; a stale saved
 * model is ignored there, an effort the running model does not offer is answered 400 before any process
 * starts, so nothing unchecked ever reaches fx-ds's argv.
 */
internal fun fxAcpUrl(
    base: HttpUrl,
    provider: String,
    effort: String = "",
    speed: String = FxPreferences.SPEED_STANDARD,
    model: String = ""
): HttpUrl {
    val query = ArrayList<Pair<String, String>>()
    query.add("provider" to FxPreferences.normalizeProvider(provider))
    model.trim().takeIf { FX_MODEL_ID.matches(it) }?.let { query.add("model" to it) }
    FxPreferences.launchEffort(effort).takeIf { it.isNotEmpty() }?.let { query.add("effort" to it) }
    when (FxPreferences.normalizeSpeed(speed)) {
        FxPreferences.SPEED_FAST -> {
            query.add("fast" to "true")
            query.add("ultrafast" to "false")
        }
        FxPreferences.SPEED_ULTRAFAST -> {
            query.add("fast" to "false")
            query.add("ultrafast" to "true")
        }
        else -> {
            query.add("fast" to "false")
            query.add("ultrafast" to "false")
        }
    }
    return dshRemoteUrl(base, "/api/fx/acp", query)
}

/** One incoming text frame as an event (a response included: it is settled in order by the collector). */
internal fun fxIncomingOf(o: JsonObject): FxIncoming? {
    val method = o.str("method")
    val rawId = o["id"]
    val params = o.o("params") ?: JsonObject(emptyMap())
    if (method != null) {
        return if (rawId != null) FxIncoming.Request(rawId, method, params) else FxIncoming.Notification(method, params)
    }
    val id = (rawId as? JsonPrimitive)?.longOrNull ?: return null
    if (!o.containsKey("result") && !o.containsKey("error")) return null
    val error = o.o("error")?.let {
        FxRpcError(it.long("code")?.toInt(), it.str("message") ?: "fx error", it["data"])
    }
    return FxIncoming.Response(id, o["result"], error)
}

internal fun parseFxFrame(text: String): FxIncoming? =
    runCatching { FxJson.parseToJsonElement(text).obj() }.getOrNull()?.let { fxIncomingOf(it) }

/**
 * One entry of `GET /api/fx/providers` as [FxProviderInfo], or null without a usable id. `model_efforts`
 * (model id -> level names) is read when the bridge sends it; an old bridge that omits it leaves every
 * model unknown, and the pickers fall back to the generic ladder.
 */
internal fun fxProviderInfoOf(provider: JsonObject): FxProviderInfo? {
    val id = provider.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val models = (provider["models"] as? JsonArray).orEmpty()
        .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { model -> model.isNotEmpty() } }
    val efforts = (provider["model_efforts"] as? JsonObject).orEmpty().mapValues { (_, levels) ->
        (levels as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { level -> level.isNotEmpty() } }
    }
    return FxProviderInfo(id, provider.str("label").orEmpty().trim().ifBlank { id }, models, efforts)
}

/**
 * Requests waiting for an answer, and answers already received but not yet settled by the ordered collector.
 * A disconnect fails only the requests with no answer; answers still queued stay for the collector, and a
 * collector being replaced drops the rest so no caller waits forever.
 */
internal class FxResponseInbox<T : Any> {
    private val pending = ConcurrentHashMap<Long, T>()
    private val settling = ConcurrentHashMap<Long, T>()

    fun add(id: Long, value: T) {
        pending[id] = value
    }

    /** An answer frame arrived: it waits for the collector, in stream order. */
    fun received(id: Long) {
        pending.remove(id)?.let { settling[id] = it }
    }

    /** The collector reached the answer: its caller gets it. */
    fun settle(id: Long): T? = settling.remove(id) ?: pending.remove(id)

    /** The request ended (timeout, cancellation): forget it. */
    fun forget(id: Long) {
        pending.remove(id)
        settling.remove(id)
    }

    /** Unanswered requests of a connection that ended. */
    fun failPending(select: (T) -> Boolean): List<T> = take(pending, select)

    /** Answers the collector never settled (it is being replaced): they must not wait forever. */
    fun dropSettling(select: (T) -> Boolean = { true }): List<T> = take(settling, select)

    private fun take(map: ConcurrentHashMap<Long, T>, select: (T) -> Boolean): List<T> {
        val taken = ArrayList<T>()
        for (key in map.keys.toList()) {
            val value = map[key] ?: continue
            if (select(value) && map.remove(key) != null) taken.add(value)
        }
        return taken
    }
}

/**
 * The ACP side of an fx chat: one authenticated WebSocket to the bridge's `/api/fx/acp` (which runs one fx
 * process per connection), carrying one raw JSON-RPC object per text frame both ways.
 *
 * [request] sends a JSON-RPC request and waits for its answer; [events] publishes what the agent sends on its
 * own (notifications) and what it asks the client (permission, file system, terminal requests). [respond] answers
 * an agent request with its own id, unchanged.
 */
class FxAcpClient(private val prefs: FxPreferences) {
    /** What a connection dials: the exact URL (machine and provider) and the auth it was opened with. */
    private data class Target(val url: String, val token: String, val remote: Boolean) {
        // the token is a credential: it never goes into a log line
        override fun toString(): String = if (remote) "remote($url)" else "phone($url)"
    }

    /** One WebSocket and its own event channel: a late callback of an old socket never touches the new one. */
    private class Conn(val id: Long, val target: Target) {
        val events = Channel<FxIncoming>(Channel.UNLIMITED)
        val opened = CompletableDeferred<Unit>()
        @Volatile var socket: WebSocket? = null
        @Volatile var open = false
        @Volatile var ended = false
    }

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        // a redirect is never followed with the bridge's credential attached
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    private val nextId = AtomicLong(1)
    private val nextConnId = AtomicLong(1)
    private val inbox = FxResponseInbox<Pending>()
    private val connectLock = Mutex()

    private class Pending(val conn: Conn, val deferred: CompletableDeferred<JsonElement>)

    @Volatile private var conn: Conn? = null

    /** Whether a socket is open right now. */
    val isOpen: Boolean get() = conn?.open == true

    /** Identifies the current connection: it changes on every reconnect (machine, provider or auth). */
    val connectionId: Long get() = conn?.id ?: 0L

    /** What the current connection sends; empty before [connect] and after [close]. */
    fun events(): Flow<FxIncoming> = conn?.events?.receiveAsFlow() ?: emptyFlow()

    /**
     * Opens the socket (provider nano or sail picks the fx process on the bridge) and waits until it is up.
     * A URL/token that is not configured fails with [FxUnavailableException] before dialing.
     */
    suspend fun connect(provider: String): Result<Unit> = connectLock.withLock {
        val dial = try {
            // one snapshot: URL and token always belong to the same machine
            val (bridgeUrl, bridgeToken) = prefs.bridgeTarget()
            val url = bridgeUrl.toHttpUrlOrNull()
                ?: throw FxUnavailableException("The fx bridge is not configured: set the server URL and token in Settings.", disabled = true)
            val wsUrl = fxAcpUrl(url, provider, prefs.currentEffort(), prefs.currentSpeed(), prefs.currentModel())
                .toString().replaceFirst("http", "ws")
            Triple(url, bridgeToken, wsUrl)
        } catch (e: FxUnavailableException) {
            return@withLock Result.failure(e)
        }
        val base = dial.first
        val token = dial.second
        val wsUrl = dial.third
        // this phone's bridge authenticates with the framed header of its own token (never a PC
        // override's), and only ever to a loopback host; a Box uses the bridge token.
        val framed = if (prefs.remote || !fxIsPhoneHost(base.host)) "" else prefs.phoneFramedHeader()
        val target = Target(wsUrl, if (prefs.remote) token else framed, prefs.remote)
        val existing = conn
        if (existing?.open == true && existing.target == target) return@withLock Result.success(Unit)
        close()
        val c = Conn(nextConnId.getAndIncrement(), target)
        conn = c
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                c.open = true
                c.opened.complete(Unit)
                c.events.trySend(FxIncoming.Opened)
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                handleFrame(c, text)
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                finish(c, FxIncoming.Closed(reason.takeIf { it.isNotBlank() }))
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val body = runCatching { response?.peekBody(4096)?.string() }.getOrNull().orEmpty()
                val serverError = runCatching { FxJson.parseToJsonElement(body).obj()?.str("error") }.getOrNull()
                val disabled = response?.code == 503 && body.contains("\"disabled\":true")
                val outdated = response?.code == 404
                val hint = when {
                    disabled -> "fx is turned off on the server"
                    outdated -> "This server has no fx support yet"
                    response?.code == 401 -> "The bridge rejected the token (401)"
                    !serverError.isNullOrBlank() -> serverError
                    else -> t.message ?: "The fx connection failed"
                }
                finish(c, FxIncoming.Closed(hint, disabled = disabled, outdated = outdated))
            }
        }
        val request = if (prefs.remote) {
            dshApplyAuth(Request.Builder().url(wsUrl), base, token)
        } else {
            // this phone's own bridge: the framed header (a non-empty value) is its credential
            Request.Builder().url(wsUrl).apply {
                if (framed.isNotBlank()) header(framed, "true")
            }
        }
        c.socket = wsClient.newWebSocket(request.build(), listener)
        return@withLock try {
            withTimeout(CONNECT_TIMEOUT_MS) { c.opened.await() }
            Result.success(Unit)
        } catch (e: Exception) {
            closeConn(c)
            Result.failure(
                if (e is FxUnavailableException) e
                else FxUnavailableException(e.message ?: "Could not connect to the fx bridge")
            )
        }
    }

    /**
     * `GET /api/fx/providers`: the providers fx's own config names, with their models. A plain HTTP read (no ACP
     * process is started), authenticated like the socket, and it never carries a key back.
     */
    suspend fun providers(): Result<List<FxProviderInfo>> = withContext(Dispatchers.IO) {
        runCatching {
            // one snapshot: URL and token always belong to the same machine
            val (bridgeUrl, bridgeToken) = prefs.bridgeTarget()
            val base = bridgeUrl.toHttpUrlOrNull()
                ?: throw FxUnavailableException("The fx bridge is not configured: set the server URL and token in Settings.", disabled = true)
            val url = dshRemoteUrl(base, "/api/fx/providers")
            val framed = if (prefs.remote || !fxIsPhoneHost(base.host)) "" else prefs.phoneFramedHeader()
            val request = if (prefs.remote) {
                dshApplyAuth(Request.Builder().url(url), base, bridgeToken)
            } else {
                Request.Builder().url(url).apply {
                    if (framed.isNotBlank()) header(framed, "true")
                }
            }
            val text = wsClient.newCall(request.build()).execute().use { response ->
                val body = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    val reason = runCatching { FxJson.parseToJsonElement(body).obj()?.str("error") }.getOrNull()
                    throw FxUnavailableException(
                        reason?.takeIf { it.isNotBlank() } ?: "The fx bridge answered HTTP ${response.code} for its providers"
                    )
                }
                body
            }
            val answer = FxJson.parseToJsonElement(text).obj()
                ?: throw FxUnavailableException("The fx bridge sent no provider list")
            if ((answer["success"] as? JsonPrimitive)?.booleanOrNull != true) {
                throw FxUnavailableException(answer.str("error")?.takeIf { it.isNotBlank() } ?: "The fx bridge sent no provider list")
            }
            (answer["providers"] as? JsonArray).orEmpty().mapNotNull { it.obj() }.mapNotNull { fxProviderInfoOf(it) }
        }
    }

    /**
     * Sends one JSON-RPC request and returns its `result` ([JsonNull] when fx sent none).
     * [timeoutMs] null waits as long as fx takes (a prompt runs until its turn ends).
     */
    suspend fun request(method: String, params: JsonObject = JsonObject(emptyMap()), timeoutMs: Long? = REQUEST_TIMEOUT_MS): JsonElement {
        val c = conn ?: throw FxRpcException("The fx connection is not open")
        val socket = c.socket ?: throw FxRpcException("The fx connection is not open")
        val id = nextId.getAndIncrement()
        val deferred = CompletableDeferred<JsonElement>()
        inbox.add(id, Pending(c, deferred))
        val frame = buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            put("params", params)
        }
        if (!socket.send(frame.toString())) {
            inbox.forget(id)
            throw FxRpcException("Could not send to fx")
        }
        return try {
            if (timeoutMs == null) deferred.await() else withTimeout(timeoutMs) { deferred.await() }
        } finally {
            inbox.forget(id)
        }
    }

    /** Sends a notification: no id, no answer. */
    fun notify(method: String, params: JsonObject = JsonObject(emptyMap())) {
        val socket = conn?.socket ?: return
        socket.send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("method", method)
            put("params", params)
        }.toString())
    }

    /** Answers an agent request ([id] exactly as it came). */
    fun respond(id: JsonElement, result: JsonElement) {
        val socket = conn?.socket ?: return
        socket.send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            put("result", result)
        }.toString())
    }

    /** Refuses an agent request (an unsupported capability, a file the app cannot reach). */
    fun respondError(id: JsonElement, code: Int, message: String) {
        val socket = conn?.socket ?: return
        socket.send(buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", id)
            putJsonObject("error") {
                put("code", code)
                put("message", message)
            }
        }.toString())
    }

    /** Closes the socket (the bridge ends its fx process) and fails every waiting request. */
    fun close() {
        val c = conn ?: return
        conn = null
        closeConn(c)
    }

    private fun closeConn(c: Conn) {
        c.open = false
        runCatching { c.socket?.close(1000, null) }
        c.socket = null
        if (!c.ended) {
            c.ended = true
            c.events.close()
        }
        if (!c.opened.isCompleted) c.opened.completeExceptionally(FxRpcException("The fx connection was closed"))
        failPending(c, "The fx connection was closed", includeSettling = true)
        if (conn === c) conn = null
    }

    private fun handleFrame(c: Conn, text: String) {
        val o = runCatching { FxJson.parseToJsonElement(text).obj() }.getOrNull() ?: return
        val event = fxIncomingOf(o) ?: return
        // a received response is kept apart until the collector settles it: the socket ending
        // must not turn it into a failure first
        if (event is FxIncoming.Response) inbox.received(event.id)
        c.events.trySend(event)
    }

    /**
     * Completes the request a [FxIncoming.Response] answers. The event collector calls it in order, so every
     * update fx sent before the response was handled first.
     */
    fun settle(response: FxIncoming.Response) {
        val waiting = inbox.settle(response.id) ?: return
        val error = response.error
        if (error != null) {
            waiting.deferred.completeExceptionally(FxRpcException(error.message, error.code, error.data))
        } else {
            waiting.deferred.complete(response.result ?: JsonNull)
        }
    }

    /** The socket ended: waiting requests fail, the event flow ends with [closed]. */
    private fun finish(c: Conn, closed: FxIncoming.Closed) {
        c.open = false
        c.socket = null
        if (!c.ended) {
            c.ended = true
            c.events.trySend(closed)
            c.events.close()
        }
        if (!c.opened.isCompleted) c.opened.completeExceptionally(FxRpcException(closed.error ?: "The fx connection closed"))
        if (conn === c) conn = null
        failPending(c, closed.error ?: "The fx connection closed")
    }

    /** Fails only the requests sent on [c]: a late callback of an old socket never touches the new one. */
    private fun failPending(c: Conn, reason: String, includeSettling: Boolean = false) {
        val error = FxRpcException(reason)
        inbox.failPending { it.conn === c }.forEach { it.deferred.completeExceptionally(error) }
        // a response already in the ordered stream still settles normally; only an intentional
        // close discards it
        if (includeSettling) inbox.dropSettling { it.conn === c }.forEach { it.deferred.completeExceptionally(error) }
    }

    /**
     * A collector is being replaced: answers it had not settled yet (from connections other than the live
     * one) are failed, so a prompt that already got its reply cannot wait forever.
     */
    internal fun failUnsettled(reason: String) {
        val live = conn
        val error = FxRpcException(reason)
        inbox.dropSettling { it.conn !== live }.forEach { it.deferred.completeExceptionally(error) }
    }

    companion object {
        /** A normal request (initialize, session list, config) answers in seconds; a prompt passes null. */
        const val REQUEST_TIMEOUT_MS = 60_000L
        private const val CONNECT_TIMEOUT_MS = 30_000L
    }
}
