package ai.antigem.data.agent.dsh

import android.content.Context
import android.util.Base64
import android.util.Log
import ai.antigem.data.box.Box
import ai.antigem.data.box.BoxRegistry
import ai.antigem.data.remote.AndroidLocalBridgeServer
import ai.antigem.data.remote.KirinoMcpAccess
import ai.antigem.data.remote.LocalServerAuth
import ai.antigem.ui.cloud.CloudDesktopPrefs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/** Where the reverse MCP relay connection is in its life (see [DshMcpRelayClient.state]). */
sealed interface RelayState {
    /** Relay switched off, or no remote bridge URL/token configured. */
    data object Disabled : RelayState
    /** Dialing (or redialing after a backoff). */
    data object Connecting : RelayState
    /** The phone socket to the remote bridge is up; local MCP calls are forwarded. */
    data object Connected : RelayState
    /** The socket dropped; a redial follows after a backoff. */
    data object Disconnected : RelayState
    /** Dialing failed (bad URL, rejected token, …); a redial follows after a backoff. */
    data class Error(val message: String) : RelayState
}

/** One request frame, daemon → phone (`http_req` in `cmd/dsh-bridge/mcp_relay.go`). */
@Serializable
private data class RelayRequestFrame(
    val type: String = "",
    val id: String = "",
    val method: String = "",
    val path: String = "",
    val query: String = "",
    val headers: Map<String, String> = emptyMap(),
    val body_b64: String = ""
)

/** One answer frame, phone → daemon (`http_res` / `http_err` / `pong`). */
@Serializable
private data class RelayResponseFrame(
    val type: String = "",
    val id: String = "",
    val status: Int = 0,
    val headers: Map<String, String> = emptyMap(),
    val body_b64: String = "",
    val error: String = ""
)

/**
 * Normalizes a relay path the way the daemon's allowlist check does: collapses `.`/`..`/empty segments, so
 * `/kirino/../etc` can never smuggle a disallowed path past either side.
 */
internal fun normalizeRelayPath(raw: String): String {
    val parts = mutableListOf<String>()
    for (segment in raw.split('/')) {
        when {
            segment.isEmpty() || segment == "." -> Unit
            segment == ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.lastIndex)
            else -> parts.add(segment)
        }
    }
    return "/" + parts.joinToString("/")
}

/** The only paths dsh on the remote host may reach on this phone (same allowlist as the daemon's listener). */
internal fun relayPathAllowed(normalizedPath: String): Boolean =
    normalizedPath == "/chat" || normalizedPath.startsWith("/chat/") ||
        normalizedPath == "/kirino/dsh" || normalizedPath.startsWith("/kirino/")

private val relayHopByHop = setOf(
    "connection", "keep-alive", "proxy-connection", "proxy-authenticate", "proxy-authorization",
    "te", "trailer", "transfer-encoding", "upgrade", "content-length"
)

/**
 * The phone side of the reverse MCP relay: `dsh` on the remote host calls Kirino's local MCP endpoints
 * (`/kirino/dsh`, `/chat`) over a loopback listener on the bridge host, and the bridge forwards each call over
 * this WebSocket (`GET /api/dsh/mcp-relay`, same remote URL/token merging and Bearer auth as
 * [DshBridgeClient]) to be executed against [AndroidLocalBridgeServer] on this phone — no SSH tunnel needed.
 * One socket from this phone replaces any previous one on the bridge.
 *
 * Local forwarding attaches the credentials the local server itself requires, read live per request:
 * `X-Device-Id: [LocalServerAuth.key]` always, plus `X-Kirino-Mcp-Key: [KirinoMcpAccess.credential]` for the
 * exact `/kirino/dsh` profile route, to `http://127.0.0.1:[AndroidLocalBridgeServer.boundPort]`.
 */
object DshMcpRelayClient {

    private const val TAG = "DshMcpRelay"
    /** How long an on-demand relay lease stays alive after the last cloud activity when autoConnectCloud is off. */
    private const val ON_DEMAND_LEASE_MS = 20L * 60L * 1_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<RelayState>(RelayState.Disabled)
    /** The relay connection state (see [RelayState]); reconnects happen behind it automatically. */
    val state: StateFlow<RelayState> = _state.asStateFlow()

    private val lock = Any()
    @Volatile
    private var appContext: Context? = null
    private var watchJob: Job? = null
    private var connJob: Job? = null
    private var socket: WebSocket? = null
    private val leaseActive = MutableStateFlow(false)
    private var leaseJob: Job? = null

    /** Serializes every WebSocket send (responses and pongs from concurrent local calls never interleave). */
    private val sendMutex = Mutex()

    private val wsClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .build()

    /**
     * Points the relay at the saved remote config and (re)starts its watcher: the connection follows the
     * active box's host/token in [BoxRegistry] (and the legacy [DshPreferences.remoteUrl] /
     * [DshPreferences.remoteToken] slots while no box exists), [DshPreferences.mcpRelayEnabled] and
     * [DshPreferences.autoConnectCloud] as they change, messages arrive while enabled and configured, and
     * the socket closes when they stop being. Idempotent; called by the chat backend when DSH starts and by
     * Settings after a save.
     */
    fun syncConfig(context: Context) {
        val ctx = context.applicationContext
        synchronized(lock) {
            appContext = ctx
            if (watchJob?.isActive == true) return
            watchJob = scope.launch { watchConfig(ctx) }
        }
    }

    /** Starts (or keeps) the relay watcher for [context]; see [syncConfig]. */
    fun start(context: Context) = syncConfig(context)

    /**
     * Marks active cloud usage (a remote bridge request or incoming relayed MCP call). When
     * `autoConnectCloud` is off, this brings the reverse MCP relay online on demand for
     * [ON_DEMAND_LEASE_MS] of idle time so cloud agents can reach phone MCP tools without
     * requiring background auto-connect on startup.
     */
    fun noteCloudActivity(context: Context? = null) {
        if (context != null) syncConfig(context)
        synchronized(lock) {
            if (appContext == null) return
            leaseActive.value = true
            leaseJob?.cancel()
            leaseJob = scope.launch {
                delay(ON_DEMAND_LEASE_MS)
                synchronized(lock) {
                    leaseActive.value = false
                    leaseJob = null
                }
            }
        }
    }

    /** Immediately drops any on-demand lease (e.g. when the user puts the cloud box to sleep). */
    fun releaseCloudActivity() {
        synchronized(lock) {
            leaseJob?.cancel(); leaseJob = null
            leaseActive.value = false
        }
    }

    /** Stops watching the config and closes the phone socket. [syncConfig]/[start] bring it back. */
    fun stop() {
        synchronized(lock) {
            watchJob?.cancel(); watchJob = null
            connJob?.cancel(); connJob = null
            leaseJob?.cancel(); leaseJob = null
            leaseActive.value = false
            socket?.close(1000, null); socket = null
        }
        _state.value = RelayState.Disabled
    }

    /**
     * Follows the saved remote config. The URL and token belong to the active box in [BoxRegistry] now (the
     * `dsh_prefs` file keeps only the relay switches and the old single-box slots), so the registry is watched
     * too: a box switch, or a host/token edit on the active box, reconnects the relay. The file listener stays
     * because [DshPreferences] instances write the same file but only update their own flows, and the switches
     * (plus the legacy slots while no box exists) live there.
     */
    private suspend fun watchConfig(context: Context) {
        val sp = context.applicationContext.getSharedPreferences("dsh_prefs", Context.MODE_PRIVATE)
        val registry = BoxRegistry.of(context)
        fun readConfig(active: Box? = registry.active.value) = RelayConfig(
            // the same machine resolution as ChatMcp's cloud tools: the box's machine, else the legacy slot
            machine = active?.instaboxMachine?.trim()?.ifBlank { CloudDesktopPrefs.DEFAULT_MACHINE }
                ?: CloudDesktopPrefs.machine(context).trim(),
            url = active?.dshUrl ?: sp.getString(DshPreferences.KEY_REMOTE_URL, "").orEmpty(),
            token = active?.dshToken ?: sp.getString(DshPreferences.KEY_REMOTE_TOKEN, "").orEmpty(),
            relayEnabled = sp.getBoolean(DshPreferences.KEY_MCP_RELAY, true),
            autoConnect = sp.getBoolean(DshPreferences.KEY_AUTO_CONNECT_CLOUD, true)
        )
        val config = MutableStateFlow(readConfig())
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == DshPreferences.KEY_REMOTE_URL || key == DshPreferences.KEY_REMOTE_TOKEN ||
                key == DshPreferences.KEY_MCP_RELAY || key == DshPreferences.KEY_AUTO_CONNECT_CLOUD
            ) {
                config.value = readConfig()
            }
        }
        sp.registerOnSharedPreferenceChangeListener(listener)
        // the registry persists to another prefs file, invisible to the listener above: follow the active id
        // and the boxes list (the latter also carries host/token edits on the active box)
        val boxWatch = scope.launch {
            combine(registry.activeId, registry.boxes) { id, boxes -> boxes.firstOrNull { it.id == id } }
                .collect { box -> config.value = readConfig(box) }
        }
        try {
            combine(config, leaseActive) { cfg, leased -> cfg to leased }
                .distinctUntilChanged { old, new ->
                    val oldActive = old.first.relayEnabled && (old.first.autoConnect || old.second) &&
                        old.first.url.isNotBlank() && old.first.token.isNotBlank()
                    val newActive = new.first.relayEnabled && (new.first.autoConnect || new.second) &&
                        new.first.url.isNotBlank() && new.first.token.isNotBlank()
                    oldActive == newActive &&
                        old.first.url == new.first.url &&
                        old.first.token == new.first.token &&
                        old.first.machine == new.first.machine
                }
                .collect { (cfg, leased) ->
                    synchronized(lock) {
                        connJob?.cancel(); connJob = null
                        socket?.close(1000, null); socket = null
                    }
                    if (!cfg.relayEnabled || (!cfg.autoConnect && !leased) || cfg.url.isBlank() || cfg.token.isBlank()) {
                        // autoConnectCloud off and no active cloud lease: stay idle (no background reconnects)
                        _state.value = RelayState.Disabled
                    } else {
                        val job = scope.launch { connectLoop(cfg.url, cfg.token, cfg.machine) }
                        synchronized(lock) { connJob = job }
                    }
                }
        } finally {
            boxWatch.cancel()
            sp.unregisterOnSharedPreferenceChangeListener(listener)
        }
    }

    private data class RelayConfig(
        val machine: String,
        val url: String,
        val token: String,
        val relayEnabled: Boolean,
        val autoConnect: Boolean
    )

    private suspend fun connectLoop(url: String, token: String, machine: String) {
        val base = dshRemoteBaseUrl(url)
        if (base == null) {
            _state.value = RelayState.Error("Remote DeepSeek Harness URL '$url' is not a valid http(s) URL")
            return
        }
        // the same machine+host key the Cloud tab uses: one box's cooldown never backs off another box's dials
        val hostKey = CloudCooldownTracker.boxKeyFor(machine, url)
        var backoffMs = 1_000L
        while (currentCoroutineContext().isActive) {
            // autoConnectCloud can be turned off without the watcher cancelling us yet (or before the
            // preference listener runs): never dial the remote host behind the user's back
            val ctx = appContext
            if (ctx != null && !DshPreferences.isAutoConnectCloud(ctx) && !leaseActive.value) {
                _state.value = RelayState.Disabled
                return
            }
            // An InstaBox machine cooldown: don't dial the gateway at all until it expires (the
            // chunked cancellable sleep keeps stop()/config changes responsive; capped so a wrong
            // gateway clock can't stall reconnects forever, then re-checks and dials again).
            while (currentCoroutineContext().isActive) {
                val cooldown = CloudCooldownTracker.remainingMs(hostKey)
                if (cooldown <= 0L) break
                _state.value = RelayState.Error("Machine is cooling down until ${CloudCooldownTracker.formattedUntilLocal() ?: "soon"}")
                delay(minOf(cooldown + 250L, 60_000L))
            }
            if (!currentCoroutineContext().isActive) break
            _state.value = RelayState.Connecting
            val outcome = runConnection(base, token, hostKey)
            if (!currentCoroutineContext().isActive) break
            _state.value = outcome.error?.let { RelayState.Error(it) } ?: RelayState.Disconnected
            if (outcome.opened) {
                backoffMs = 1_000L
            } else {
                backoffMs = (backoffMs * 2).coerceAtMost(30_000L)
            }
            // if the failed upgrade reported a cooldown, loop straight into the cooldown wait
            if (CloudCooldownTracker.remainingMs(hostKey) > 0L) continue
            delay(backoffMs)
        }
    }

    private data class ConnectionOutcome(val opened: Boolean, val error: String?)

    /**
     * One socket's life: dials, reports frames to handlers (each on its own child, so a slow local call never
     * blocks the reader or a protocol pong), and suspends until the socket closes or this job is cancelled.
     */
    private suspend fun runConnection(base: okhttp3.HttpUrl, token: String, hostKey: String): ConnectionOutcome {
        // merged URL (instabox `_token` stripped into headers by dshApplyAuth below — a 303 would break the upgrade)
        val wsUrl = dshRemoteUrl(base, "/api/dsh/mcp-relay").toString().replaceFirst("http", "ws")
        // Bounded: when the local calls fall behind, the reader waits for room (the daemon slows down) instead of
        // the phone retaining every frame it can receive.
        val messages = Channel<String>(64)
        var opened = false
        return suspendCancellableCoroutine { cont ->
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened = true
                    CloudCooldownTracker.clear(hostKey)
                    synchronized(lock) { socket = webSocket }
                    _state.value = RelayState.Connected
                }

                override fun onMessage(webSocket: WebSocket, text: String) {
                    if (messages.trySend(text).isSuccess) return
                    // no frame is dropped: wait for the handler loop to make room
                    kotlinx.coroutines.runBlocking { runCatching { messages.send(text) } }
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                    messages.close()
                    if (cont.isActive) cont.resume(ConnectionOutcome(opened, null))
                }

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    messages.close()
                    if (response != null && !response.isSuccessful) {
                        // a rejected upgrade often carries the gateway's machine_cooldown body
                        runCatching { CloudCooldownTracker.recordFromError(response.peekBody(4096).string(), hostKey) }
                        val cooldown = CloudCooldownTracker.formattedUntilLocal()
                        if (cooldown != null) {
                            _state.value = RelayState.Error("Machine is cooling down until $cooldown")
                        }
                    }
                    if (cont.isActive) {
                        val where = response?.let { "HTTP ${it.code}" }
                        cont.resume(ConnectionOutcome(opened, listOfNotNull(t.message, where).joinToString(" ").ifBlank { "connection failed" }))
                    }
                }
            }
            val request = dshApplyAuth(Request.Builder().url(wsUrl), base, token).build()
            val webSocket = wsClient.newWebSocket(request, listener)
            synchronized(lock) { socket = webSocket }
            cont.invokeOnCancellation {
                messages.close()
                runCatching { webSocket.close(1000, null) }
            }
            // handler loop for this socket's lifetime (child of the calling coroutine via scope)
            scope.launch {
                // at most 4 local MCP calls at once: a queued frame costs a channel slot, not a thread
                val handlers = kotlinx.coroutines.sync.Semaphore(4)
                for (text in messages) {
                    handlers.acquire()
                    launch {
                        try { handleFrame(webSocket, text) } finally { handlers.release() }
                    }
                }
            }
        }
    }

    private suspend fun handleFrame(webSocket: WebSocket, text: String) {
        val frame = runCatching { DshJson.decodeFromString<RelayRequestFrame>(text) }.getOrNull() ?: return
        when (frame.type) {
            "ping" -> sendFrame(webSocket, RelayResponseFrame(type = "pong"))
            "http_req" -> {
                noteCloudActivity()
                val answer = runCatching { forwardLocal(frame) }
                    .getOrElse { e ->
                        if (e is CancellationException) throw e
                        RelayResponseFrame(type = "http_err", id = frame.id, error = e.message ?: "local MCP call failed")
                    }
                sendFrame(webSocket, answer)
            }
            else -> Unit // pong and anything unknown: nothing to do
        }
    }

    private suspend fun sendFrame(webSocket: WebSocket, frame: RelayResponseFrame) {
        val payload = DshJson.encodeToString(RelayResponseFrame.serializer(), frame)
        sendMutex.withLock {
            runCatching { webSocket.send(payload) }
        }
    }

    /**
     * Executes one forwarded request against the local bridge server and frames its answer. The path is
     * normalized and allowlisted again here (the daemon checks too; neither side trusts the other's word).
     */
    private suspend fun forwardLocal(frame: RelayRequestFrame): RelayResponseFrame {
        fun err(message: String) = RelayResponseFrame(type = "http_err", id = frame.id, error = message)

        val context = appContext ?: return err("Kirino local MCP server is not available")
        val normalized = normalizeRelayPath(frame.path)
        if (!relayPathAllowed(normalized)) return err("path not allowed: ${frame.path}")

        val body = if (frame.body_b64.isBlank()) ByteArray(0)
        else try {
            Base64.decode(frame.body_b64, Base64.DEFAULT)
        } catch (e: Exception) {
            return err("bad body_b64: ${e.message}")
        }

        val port = AndroidLocalBridgeServer.instance.boundPort
        val localUrl = buildString {
            append("http://127.0.0.1:").append(port).append(normalized)
            if (frame.query.isNotBlank()) append('?').append(frame.query)
        }
        val httpUrl = localUrl.toHttpUrlOrNull() ?: return err("bad local url for $normalized")

        val builder = Request.Builder().url(httpUrl)
        for ((name, value) in frame.headers) {
            val key = name.lowercase()
            // hop-by-hop never forwards; auth headers are replaced below with this phone's live credentials
            if (key in relayHopByHop || key == "authorization" || key == "x-device-id" ||
                key == KirinoMcpAccess.TOKEN_HEADER.lowercase()
            ) continue
            builder.header(name, value)
        }
        builder.header("X-Device-Id", LocalServerAuth.key(context))
        KirinoMcpAccess.profileFor(normalized)?.let { profile ->
            builder.header(KirinoMcpAccess.TOKEN_HEADER, KirinoMcpAccess.credential(context, profile))
        }

        val method = frame.method.uppercase().ifBlank { "GET" }
        val requestBody = body.toRequestBody(null)
        when (method) {
            "GET", "HEAD" -> builder.method(method, null)
            "POST", "PUT", "PATCH" -> builder.method(method, requestBody)
            else -> builder.method(method, if (body.isEmpty()) null else requestBody)
        }

        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(builder.build()).execute().use { resp ->
                    val respBody = resp.body?.bytes() ?: ByteArray(0)
                    RelayResponseFrame(
                        type = "http_res",
                        id = frame.id,
                        status = resp.code,
                        headers = resp.headers.toMap(),
                        body_b64 = Base64.encodeToString(respBody, Base64.NO_WRAP)
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "local MCP call to $normalized failed: ${e.message}")
                err(e.message ?: "local MCP call failed")
            }
        }
    }
}
