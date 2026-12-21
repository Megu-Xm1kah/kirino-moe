package ai.antigem.data.remote.core.hubws

import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.core.AgyOkHttpClient
import ai.antigem.data.remote.inspector.NetworkInspectorManager
import ai.antigem.data.remote.inspector.NetworkLogEntry
import android.util.Log
import com.squareup.wire.GrpcException
import com.squareup.wire.GrpcStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.utf8Size
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * The hub's WebSocket transport: ONE socket to `ws://<hub>/connect-websocket` carries every call, as in the hub's own
 * web UI (agy 1.5.19+). Verified live 2026-11-29 (agy 1.5.19 desktop, 1.5.20 phone):
 *
 *  - The upgrade needs no token; each call carries its own headers (the CSRF one too) inside its frames.
 *  - start: {"streamId","type":"start","procedure":"/exa.language_server_pb.LanguageServerService/X","stream":bool,
 *    "headers":{"Content-Type":["application/json" | "application/connect+json"],…},"payload":{proto3 JSON}}
 *  - the hub: {"streamId","type":"data","payload":{…}} (one per message), then
 *    {"streamId","type":"end","statusCode":200} or statusCode >= 400 with "error":{"code":"unauthenticated",…};
 *    an unknown procedure ends with 404 and no error.
 *  - cancel: {"streamId","type":"cancel"}; {"type":"ping"} is answered with {"type":"pong"}; WebSocket pings too.
 *  - Only proto3 JSON works (binary protobuf is fed to the hub's binary codec as JSON text and fails), and a call sends
 *    one request message (the web UI does the same; every stream the app uses is server-streaming).
 *  - The hub closes the WHOLE socket (1009) on a frame over 32 MiB, and OkHttp on more than 16 MiB queued: frames
 *    over [MAX_FRAME_BYTES] are refused before they are sent.
 *  - Invalid JSON also closes the socket: every frame is built by this class.
 *
 * When the socket drops, every call on it ends with UNAVAILABLE, so the app's stream loops reconnect as they do when
 * an HTTP/2 connection drops. The next call dials again (spaced out after failed dials).
 */
internal class HubWebSocket(hubHttpUrl: String, private val client: OkHttpClient) {

    companion object {
        private const val TAG = "HubWebSocket"
        const val MAX_FRAME_BYTES = 15L * 1024 * 1024
        private const val DIAL_TIMEOUT_MS = 10_000L
        private const val MAX_BACKOFF_MS = 5_000L

        /** The hub's JSON error code ("unauthenticated", "invalid_argument", …), or else its HTTP status. */
        fun statusOf(statusCode: Int, code: String?): GrpcStatus {
            code?.let { c ->
                when (c.trim().lowercase().replace('-', '_')) {
                    "canceled", "cancelled" -> return GrpcStatus.CANCELLED
                    "unknown" -> return GrpcStatus.UNKNOWN
                    "invalid_argument" -> return GrpcStatus.INVALID_ARGUMENT
                    "deadline_exceeded" -> return GrpcStatus.DEADLINE_EXCEEDED
                    "not_found" -> return GrpcStatus.NOT_FOUND
                    "already_exists" -> return GrpcStatus.ALREADY_EXISTS
                    "permission_denied" -> return GrpcStatus.PERMISSION_DENIED
                    "resource_exhausted" -> return GrpcStatus.RESOURCE_EXHAUSTED
                    "failed_precondition" -> return GrpcStatus.FAILED_PRECONDITION
                    "aborted" -> return GrpcStatus.ABORTED
                    "out_of_range" -> return GrpcStatus.OUT_OF_RANGE
                    "unimplemented" -> return GrpcStatus.UNIMPLEMENTED
                    "internal" -> return GrpcStatus.INTERNAL
                    "unavailable" -> return GrpcStatus.UNAVAILABLE
                    "data_loss" -> return GrpcStatus.DATA_LOSS
                    "unauthenticated" -> return GrpcStatus.UNAUTHENTICATED
                }
            }
            return when (statusCode) {
                in 200..299 -> if (code == null) GrpcStatus.OK else GrpcStatus.UNKNOWN
                400 -> GrpcStatus.INTERNAL
                401 -> GrpcStatus.UNAUTHENTICATED
                403 -> GrpcStatus.PERMISSION_DENIED
                404, 501 -> GrpcStatus.UNIMPLEMENTED // the hub's answer for a procedure it doesn't have
                408 -> GrpcStatus.DEADLINE_EXCEEDED
                429, 502, 503, 504 -> GrpcStatus.UNAVAILABLE
                else -> GrpcStatus.UNKNOWN
            }
        }

        /** "http://127.0.0.1:1239" → "ws://127.0.0.1:1239/connect-websocket" ("https" → "wss", a bare host → "wss"). */
        fun socketUrlOf(hubHttpUrl: String): String {
            val base = hubHttpUrl.trimEnd('/')
            val ws = when {
                base.startsWith("https://", ignoreCase = true) -> "wss://" + base.substring(8)
                base.startsWith("http://", ignoreCase = true) -> "ws://" + base.substring(7)
                else -> "wss://$base"
            }
            return "$ws/connect-websocket"
        }
    }

    val url: String = socketUrlOf(hubHttpUrl)

    /** One call on the socket. The callbacks run on the socket's reader thread. */
    interface CallSink {
        fun onData(text: String, start: Int, end: Int)
        fun onEnd(statusCode: Int, errorCode: String?, errorMessage: String?)
        fun onSocketClosed(error: GrpcException)
    }

    /** The WebSocket upgrade itself failed: [httpCode] is the HTTP answer (404 = this agy has no WebSocket), 0 = none. */
    class UpgradeFailedException(val httpCode: Int, message: String) :
        java.io.IOException(message)

    inner class Connection {
        @Volatile var socket: WebSocket? = null
        @Volatile var open = false
        @Volatile var closed = false
        val calls = ConcurrentHashMap<String, CallSink>()

        fun send(text: String): Boolean = socket?.send(text) == true
    }

    private val lock = Any()
    private var current: Connection? = null
    private var dialing: CompletableDeferred<Connection>? = null
    private var dialFailures = 0
    private var lastDialFailureAt = 0L

    /** The open socket, or a new one (shared by all callers waiting at the same time). */
    suspend fun connection(timeoutMs: Long = DIAL_TIMEOUT_MS): Connection {
        val dial: CompletableDeferred<Connection>
        var waitMs = 0L
        synchronized(lock) {
            current?.let { if (it.open && !it.closed) return it }
            val pending = dialing
            if (pending != null) {
                dial = pending
            } else {
                dial = CompletableDeferred()
                dialing = dial
                if (dialFailures > 0) {
                    val backoff = minOf(MAX_BACKOFF_MS, 250L shl minOf(dialFailures - 1, 5))
                    waitMs = (lastDialFailureAt + backoff - System.currentTimeMillis()).coerceAtLeast(0)
                }
                startDial(dial, waitMs)
            }
        }
        return try {
            withTimeout(timeoutMs + waitMs) { dial.await() }
        } catch (e: TimeoutCancellationException) {
            throw GrpcException(GrpcStatus.UNAVAILABLE, "WebSocket to the hub ($url) did not open in ${timeoutMs}ms", null, url)
        }
    }

    private fun startDial(dial: CompletableDeferred<Connection>, delayMs: Long) {
        val conn = Connection()
        val listener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                conn.socket = webSocket
                conn.open = true
                synchronized(lock) {
                    current = conn
                    if (dialing === dial) dialing = null
                    dialFailures = 0
                }
                Log.i(TAG, "connected to $url")
                dial.complete(conn)
            }

            override fun onMessage(webSocket: WebSocket, text: String) = dispatch(conn, text)
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) = dispatch(conn, bytes.utf8())

            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                webSocket.close(1000, null)
                closed(conn, "closed by the hub ($code${if (reason.isNotBlank()) " $reason" else ""})")
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = closed(conn, "closed ($code)")

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                val code = response?.code ?: 0
                val what = if (response != null) "HTTP ${response.code}" else (t.message ?: t.javaClass.simpleName)
                if (!conn.open) {
                    synchronized(lock) {
                        if (dialing === dial) dialing = null
                        dialFailures++
                        lastDialFailureAt = System.currentTimeMillis()
                    }
                    Log.w(TAG, "could not open $url: $what")
                    dial.completeExceptionally(
                        if (code != 0) UpgradeFailedException(code, "the hub refused the WebSocket ($url): $what")
                        else GrpcException(GrpcStatus.UNAVAILABLE, "WebSocket to the hub failed ($url): $what", null, url),
                    )
                }
                closed(conn, what)
            }
        }
        val request = Request.Builder().url(url)
            .header("User-Agent", "antiGem-Android-Native")
            .apply { AuthPreferences.edgeHeader()?.let { (n, v) -> header(n, v) } }
            .build()
        // spaced out after failed dials (the callers wait on [dial])
        timer.schedule({ conn.socket = client.newWebSocket(request, listener) }, delayMs, TimeUnit.MILLISECONDS)
        // a server that takes the connection but never answers the upgrade (the client has no read timeout):
        // the dial is given up, so the next call dials again instead of waiting on it forever
        timer.schedule({ if (!conn.open && !conn.closed) conn.socket?.cancel() }, delayMs + DIAL_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    private val timer: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "hubws-dial").apply { isDaemon = true } }
    }

    private fun closed(conn: Connection, reason: String) {
        synchronized(lock) {
            if (conn.closed) return
            conn.closed = true
            conn.open = false
            if (current === conn) current = null
        }
        if (conn.calls.isNotEmpty()) Log.w(TAG, "socket closed with ${conn.calls.size} calls open: $reason")
        val error = GrpcException(GrpcStatus.UNAVAILABLE, "WebSocket to the hub closed: $reason", null, url)
        for (id in conn.calls.keys.toList()) conn.calls.remove(id)?.let { runCatching { it.onSocketClosed(error) } }
    }

    /** Reads a frame's envelope (the payload is only located here; its call decodes it). */
    private fun dispatch(conn: Connection, text: String) {
        var id: String? = null
        var type: String? = null
        var payloadStart = -1
        var payloadEnd = -1
        var statusCode = 0
        var errorCode: String? = null
        var errorMessage: String? = null
        try {
            val c = HubProtoJson.JsonCursor(text, 0, text.length)
            c.beginObject()
            while (true) {
                when (c.nextKey() ?: break) {
                    "streamId" -> id = c.readScalarText()
                    "type" -> type = c.readScalarText()
                    "payload" -> {
                        c.skipWs(); payloadStart = c.pos
                        // A data frame's payload is the last big field: its call decodes it and stops at the value's
                        // own end, so it is not scanned here a second time. Other frames still need their end.
                        if (type == "data" && id != null) { payloadEnd = text.length; break }
                        c.skipValue(); payloadEnd = c.pos
                    }
                    "statusCode" -> statusCode = c.readScalarText()?.toIntOrNull() ?: 0
                    "error" -> if (c.peek() == '{') {
                        c.beginObject()
                        while (true) {
                            when (c.nextKey() ?: break) {
                                "code" -> errorCode = c.readScalarText()
                                "message" -> errorMessage = c.readScalarText()
                                else -> c.skipValue()
                            }
                        }
                    } else c.skipValue()
                    else -> c.skipValue()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "unreadable frame (${text.length} chars): ${e.message}")
            id?.let { conn.calls.remove(it) }?.onEnd(500, "internal", "unreadable reply from the hub: ${e.message}")
            return
        }
        val sink = id?.let { conn.calls[it] } ?: return
        when (type) {
            "data" -> if (payloadStart >= 0) sink.onData(text, payloadStart, payloadEnd) else sink.onData("{}", 0, 2)
            "end" -> { conn.calls.remove(id); sink.onEnd(statusCode, errorCode, errorMessage) }
        }
    }

    fun newStreamId(): String = UUID.randomUUID().toString()

    /**
     * The start frame of a call. [payloadJson] is the request as proto3 JSON (HubProtoJson). The CSRF header goes in
     * the call's headers, as the HTTP interceptor sends it ([AgyOkHttpClient.resolveCsrfToken], blocking).
     */
    fun startFrame(id: String, procedure: String, stream: Boolean, payloadJson: String, metadata: Map<String, String>, timeoutMs: Long?): String {
        val token = AgyOkHttpClient.resolveCsrfToken()
        val headers = LinkedHashMap<String, String>()
        headers["Content-Type"] = if (stream) "application/connect+json" else "application/json"
        if (timeoutMs != null) headers["Connect-Timeout-Ms"] = minOf(timeoutMs, 9_999_999_999L).toString()
        headers[AuthPreferences.currentFramedHeader] = token.ifBlank { "true" }
        // Connect to PC: the standard agy reads the usual header
        if (AuthPreferences.pcOverride != null && token.isNotBlank()) headers["x-codeium-csrf-token"] = token
        for ((k, v) in metadata) headers.putIfAbsent(k, v)
        val sb = StringBuilder(payloadJson.length + 256)
        sb.append("{\"streamId\":").append(quote(id))
            .append(",\"type\":\"start\",\"procedure\":").append(quote(procedure))
            .append(",\"stream\":").append(stream)
            .append(",\"headers\":{")
        headers.entries.forEachIndexed { i, (k, v) -> if (i > 0) sb.append(','); sb.append(quote(k)).append(":[").append(quote(v)).append(']') }
        sb.append("},\"payload\":").append(payloadJson).append('}')
        return sb.toString()
    }

    fun cancelFrame(id: String): String = "{\"streamId\":${quote(id)},\"type\":\"cancel\"}"

    /** Sends a start frame; false (nothing sent) when it is too big for the socket or the socket is gone. */
    fun sendStart(conn: Connection, frame: String): GrpcException? {
        val size = frame.utf8Size()
        if (size > MAX_FRAME_BYTES) {
            return GrpcException(GrpcStatus.RESOURCE_EXHAUSTED, "request too large for the hub's WebSocket (${size / 1024 / 1024} MB)", null, url)
        }
        return if (conn.send(frame)) null
        else GrpcException(GrpcStatus.UNAVAILABLE, "WebSocket to the hub closed before the call was sent", null, url)
    }

    // ---- network inspector: one entry per call, like the gRPC interceptor's ----

    fun inspectorStart(id: String, procedure: String, stream: Boolean): Long {
        val now = System.currentTimeMillis()
        if (!NetworkInspectorManager.isEnabled) return now
        runCatching {
            NetworkInspectorManager.recordStart(
                NetworkLogEntry(
                    id = id, timestamp = now, url = url + procedure, path = procedure, method = "WS",
                    protocol = "WebSocket", serviceType = "AGY Daemon (WebSocket)", startTimeMs = now, isStreaming = stream,
                    requestHeaders = mapOf("Content-Type" to if (stream) "application/connect+json" else "application/json"),
                ),
            )
        }
        return now
    }

    fun inspectorEnd(id: String, startedAt: Long, statusCode: Int, status: GrpcStatus, error: String?) {
        if (!NetworkInspectorManager.isEnabled) return
        runCatching {
            val ms = System.currentTimeMillis() - startedAt
            if (error != null && status != GrpcStatus.OK) NetworkInspectorManager.recordError(id, error, ms)
            else NetworkInspectorManager.recordComplete(id, statusCode, status.code.toString(), ms)
        }
    }

    private fun quote(s: String): String {
        val sb = StringBuilder(s.length + 2).append('"')
        for (c in s) {
            when {
                c == '"' -> sb.append("\\\"")
                c == '\\' -> sb.append("\\\\")
                c < ' ' -> sb.append(String.format("\\u%04x", c.code))
                else -> sb.append(c)
            }
        }
        return sb.append('"').toString()
    }
}
