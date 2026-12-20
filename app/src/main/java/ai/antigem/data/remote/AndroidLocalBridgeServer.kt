package ai.antigem.data.remote

import android.content.Context
import android.util.Log
import android.view.KeyEvent
import ai.antigem.data.local.LocalTerminalBridge
import ai.antigem.ui.browser.BrowserSessionManager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.Executors

/**
 * Embedded Local Bridge Server providing JSON-RPC 2.0 MCP and REST APIs
 * for Browser Automation (Screenshots, DOM Inspection, Interactions, Logs)
 * and Live Terminal Control (Commands, Keystrokes, Output inspection).
 */
class AndroidLocalBridgeServer private constructor() {

    enum class McpEndpoint(val serverName: String) {
        BROWSER("browser_mcp"),
        TERMINAL("terminal_mcp"),
        NOTES("notes_mcp"),
        APP("app_mcp"),
        CHAT("chat_mcp"),
        AGENTS("agents_mcp"),
        AUTOMATION("automation_mcp"),
        FILES("files_mcp"),
        THEME("theme_mcp"),
        LANGUAGE("language_mcp"),
        MINI_APP_DEVELOPER("mini_app_developer_mcp"),
        /** The XFCE/LXQt desktop on Termux:X11: control, desktop apps, display preferences and the AI lock overlay. */
        X11("x11_mcp"),
        /** The MCP servers of every harness and the Kirino Ultra Max grants: strictly opt-in, never for mini apps. */
        MCP_MANAGER("mcp_mcp"),
        /** Teams' member tools. In Ultra Max as an opt-in group; never for mini apps (see [callMcpInProcess]). */
        TEAM("team_mcp")
    }

    companion object {
        const val NOTES_MCP_NAME = "notes_mcp"
        const val THEME_MCP_NAME = "theme_mcp"
        const val LANGUAGE_MCP_NAME = "language_mcp"
        const val MINI_APP_DEVELOPER_MCP_NAME = "mini_app_developer_mcp"
        private const val TAG = "AndroidBridgeServer"
        private const val MAX_HEADER_BYTES = 64 * 1024
        /** The usual MCP JSON-RPC body: prompts, tool arguments and small base64 blobs. */
        private const val MAX_BODY_BYTES = 16L * 1024 * 1024
        /** Uploads arrive as base64 in JSON: only files_mcp may send this much, but not unbounded either. */
        private const val MAX_UPLOAD_BODY_BYTES = 512L * 1024 * 1024
        /** How long a client gets to send its request head (and so its key) after connecting. */
        private const val HEADER_TIMEOUT_MS = 10_000
        /** Sockets served at once; more are closed at accept, so pre-auth clients can't grow threads without limit. */
        private const val MAX_CONNECTIONS = 64
        /** Differs from the old com.termux build's port so both apps can run together. */
        val DEFAULT_PORT = ai.antigem.BuildConfig.BROWSER_MCP_PORT
        val instance: AndroidLocalBridgeServer by lazy { AndroidLocalBridgeServer() }
    }

    private var serverSocket: ServerSocket? = null
    private var isRunning = false
    private val serverScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    // one thread per open request: Flow calls wait up to ~50 s each, so a fixed pool would make parallel calls queue.
    // The semaphore is the real bound: at most MAX_CONNECTIONS requests exist, however many sockets are offered.
    private val clientThreadPool = Executors.newCachedThreadPool()
    private val connectionSlots = java.util.concurrent.Semaphore(MAX_CONNECTIONS)
    /** Times of the wrong-key requests in the last minute (see the key check in handleClient). */
    private val authFailures = ArrayDeque<Long>()
    private val AUTH_FAILURES_PER_MINUTE = 20
    private var appContext: Context? = null
    var boundPort: Int = DEFAULT_PORT
        private set

    fun start(context: Context, port: Int = DEFAULT_PORT) {
        if (isRunning) return
        appContext = context.applicationContext
        LocalServerAuth.key(context) // created now, so the first request does not wait for it
        BrowserSessionManager.instance.init(context)
        LocalTerminalBridge.instance.init(context)
        ai.antigem.data.remote.CustomSlashCommands.init(context)

        serverScope.launch {
            try {
                // Bind to localhost only for security
                val bindAddr = InetAddress.getByName("127.0.0.1")
                var currentPort = port
                var socket: ServerSocket? = null
                for (attempt in 0..5) {
                    try {
                        socket = ServerSocket(currentPort, 50, bindAddr)
                        boundPort = currentPort
                        break
                    } catch (e: Exception) {
                        currentPort++
                    }
                }
                serverSocket = socket ?: ServerSocket(0, 50, bindAddr).also { boundPort = it.localPort }
                ai.antigem.data.security.LocalPorts.add(boundPort)
                isRunning = true
                Log.i(TAG, "Bridge MCP / REST Server running on http://127.0.0.1:$boundPort")
                // a server (Remote mode) reaches this MCP server through an SSH reverse tunnel: point it at the bound port
                ai.antigem.data.remote.RemoteServerManager.resyncTunnels()
                // rish reads the port from a file: rewrite it when it isn't the default one
                appContext?.let { ctx -> runCatching { ai.antigem.data.adb.DeviceAccess.ensureTerminalCommands(ctx) } }

                while (isRunning && !serverSocket!!.isClosed) {
                    val client = serverSocket!!.accept()
                    if (!connectionSlots.tryAcquire()) {
                        // over the cap: refuse at once instead of queueing another thread for an unauthenticated socket
                        runCatching { client.close() }
                        continue
                    }
                    try {
                        clientThreadPool.execute {
                            try {
                                handleClient(client)
                            } finally {
                                connectionSlots.release()
                            }
                        }
                    } catch (e: Exception) {
                        connectionSlots.release()
                        runCatching { client.close() }
                    }
                }
            } catch (e: Exception) {
                if (isRunning) {
                    Log.e(TAG, "Server accept error", e)
                }
            }
        }
    }

    fun stop() {
        isRunning = false
        try {
            serverSocket?.close()
        } catch (_: Exception) {}
        serverSocket = null
        Log.i(TAG, "Bridge Server stopped")
    }

    /** Remembers whether anything was written, so a failure after a response never writes a second one. */
    private class TrackingOutputStream(private val out: OutputStream) : OutputStream() {
        @Volatile var used = false
            private set
        override fun write(b: Int) { used = true; out.write(b) }
        override fun write(b: ByteArray, off: Int, len: Int) { used = true; out.write(b, off, len) }
        override fun flush() = out.flush()
    }

    /** The request line and headers of one request; the body is read later, after the key was checked. */
    private class HttpHead(val method: String, val rawPath: String, val headers: Map<String, String>)

    /** Thrown when a body is bigger than its route allows (answered with 413, not 500). */
    private class BodyTooLarge(message: String) : java.io.IOException(message)

    /**
     * Reads the header block up to the blank line (nothing of the body). Content-Length counts bytes, so the body
     * must never be read as characters: a prompt with any non-ASCII character would otherwise wait for bytes that
     * never come.
     */
    private fun readHead(input: InputStream): HttpHead? {
        val head = ByteArrayOutputStream()
        val startedAt = System.currentTimeMillis()
        while (true) {
            val b = input.read()
            // a total deadline, not only the socket's per-read timeout: a dribbling client can't hold a worker
            if (System.currentTimeMillis() - startedAt > HEADER_TIMEOUT_MS) throw java.io.IOException("request head took too long")
            if (b == -1) return null
            head.write(b)
            if (head.size() > MAX_HEADER_BYTES) throw java.io.IOException("request headers too large")
            val bytes = head.size()
            if (b == '\n'.code) {
                val arr = head.toByteArray()
                val endsCrlf = bytes >= 4 && arr[bytes - 2] == '\r'.code.toByte() && arr[bytes - 3] == '\n'.code.toByte() && arr[bytes - 4] == '\r'.code.toByte()
                val endsLf = bytes >= 2 && arr[bytes - 2] == '\n'.code.toByte()
                if (endsCrlf || endsLf) break
                // a request may start with stray blank lines
                if (bytes <= 2 && arr.all { it == '\r'.code.toByte() || it == '\n'.code.toByte() }) head.reset()
            }
        }
        val lines = String(head.toByteArray(), Charsets.UTF_8).split('\n').map { it.trimEnd('\r') }
        val requestLine = lines.firstOrNull()?.split(" ")?.takeIf { it.size >= 2 } ?: return null
        val headers = mutableMapOf<String, String>()
        for (line in lines.drop(1)) {
            val colon = line.indexOf(':')
            if (colon > 0) headers[line.substring(0, colon).trim().lowercase()] = line.substring(colon + 1).trim()
        }
        return HttpHead(requestLine[0].uppercase(), requestLine[1], headers)
    }

    /** Reads the body with this route's cap; only called once the request is authenticated. */
    private fun readBody(input: InputStream, headers: Map<String, String>, maxBytes: Long): ByteArray = when {
        headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true -> readChunked(input, maxBytes)
        else -> {
            val length = headers["content-length"]?.toLongOrNull() ?: 0L
            if (length < 0 || length > maxBytes) throw BodyTooLarge("request body too large ($length bytes)")
            readExactly(input, length.toInt())
        }
    }

    private fun readExactly(input: InputStream, length: Int): ByteArray {
        val buf = ByteArray(length)
        var read = 0
        while (read < length) {
            val r = input.read(buf, read, length - read)
            if (r == -1) throw java.io.EOFException("request body ended after $read of $length bytes")
            read += r
        }
        return buf
    }

    private fun readAsciiLine(input: InputStream): String {
        val line = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1 || b == '\n'.code) break
            if (b != '\r'.code) line.write(b)
            if (line.size() > MAX_HEADER_BYTES) throw java.io.IOException("chunk header too large")
        }
        return line.toString(Charsets.US_ASCII.name())
    }

    private fun readChunked(input: InputStream, maxBytes: Long): ByteArray {
        val body = ByteArrayOutputStream()
        while (true) {
            val size = readAsciiLine(input).substringBefore(';').trim().toLongOrNull(16)
                ?: throw java.io.IOException("invalid chunk size")
            if (size == 0L) {
                // optional trailer headers up to the blank line
                while (readAsciiLine(input).isNotEmpty()) Unit
                break
            }
            if (size < 0 || body.size() + size > maxBytes) throw BodyTooLarge("request body too large")
            body.write(readExactly(input, size.toInt()))
            readAsciiLine(input) // CRLF after the chunk
        }
        return body.toByteArray()
    }

    /** Host header values this bridge answers to: only loopback (the server binds 127.0.0.1). */
    private fun isLoopbackHost(host: String?): Boolean {
        if (host.isNullOrBlank()) return false
        val name = when {
            host.startsWith("[") -> host.substringAfter('[').substringBefore(']')
            host.contains(':') -> host.substringBefore(':')
            else -> host
        }
        return name.equals("127.0.0.1", ignoreCase = true) || name.equals("localhost", ignoreCase = true) || name == "::1"
    }

    /** Loggable form of a request path: team member tokens and query strings never reach logcat. */
    private fun safePath(rawPath: String): String {
        val path = rawPath.substringBefore('?')
        return if (path.startsWith("/team/")) "/team/<member>" else path
    }

    /** The most body a route may send: only files_mcp (base64 uploads), direct or through a Kirino profile, needs more. */
    private fun bodyLimit(path: String): Long =
        if (path == "/files" || path.startsWith("/kirino/")) MAX_UPLOAD_BODY_BYTES else MAX_BODY_BYTES

    private fun handleClient(socket: Socket) {
        var head: HttpHead? = null
        var bodyBytes = ByteArray(0)
        var output: TrackingOutputStream? = null
        try {
            // Short deadline until the key is in: a client that connects and sends nothing (or dribbles the head)
            // is dropped instead of holding a worker for 30 s.
            socket.soTimeout = HEADER_TIMEOUT_MS
            val input = java.io.BufferedInputStream(socket.getInputStream(), 64 * 1024)
            val out = TrackingOutputStream(java.io.BufferedOutputStream(socket.getOutputStream(), 64 * 1024))
            output = out
            val req = readHead(input) ?: return
            head = req

            val method = req.method
            val rawPath = req.rawPath
            val path = rawPath.substringBefore("?")
            val queryString = if (rawPath.contains("?")) rawPath.substringAfter("?") else ""
            val headers = req.headers

            // This app is the only caller (loopback), so any other Host name or any Origin is an attack:
            // a web page POSTing to 127.0.0.1, or a DNS-rebinding name, is refused before anything else.
            if (!isLoopbackHost(headers["host"])) {
                sendResponse(out, 403, "application/json", JSONObject().put("error", "Forbidden: the bridge accepts loopback hosts only").toString())
                return
            }
            if (headers.containsKey("origin")) {
                sendResponse(out, 403, "application/json", JSONObject().put("error", "Forbidden: cross-origin requests are not accepted").toString())
                return
            }

            // No CORS: the preflight is answered for local tools, but no origin is ever allowed.
            if (method == "OPTIONS") {
                sendResponse(out, 204, "application/json", "", allow = "GET, POST, OPTIONS")
                return
            }

            // Every non-OPTIONS request needs the local server key (LocalServerAuth) in X-Device-Id
            val ctx = appContext
            val kirinoProfile = KirinoMcpAccess.profileFor(path)
            val authenticated = ctx != null && if (kirinoProfile != null) {
                KirinoMcpAccess.authenticates(ctx, kirinoProfile, headers[KirinoMcpAccess.TOKEN_HEADER.lowercase()])
            } else LocalServerAuth.matches(ctx, headers["x-device-id"])
            if (ctx == null || !authenticated) {
                Log.w(TAG, "Blocked unauthorized request to ${safePath(rawPath)} (missing or invalid bridge credential)")
                // every caller is 127.0.0.1, so the limit is for all of them together: after many wrong keys in a
                // minute each further one waits, which makes guessing the key slow (right keys are never delayed)
                val now = System.currentTimeMillis()
                val recent = synchronized(authFailures) {
                    authFailures.addLast(now)
                    while (authFailures.isNotEmpty() && now - authFailures.first() > 60_000) authFailures.removeFirst()
                    authFailures.size
                }
                if (recent > AUTH_FAILURES_PER_MINUTE) runCatching { Thread.sleep(1_000) }
                val credential = if (kirinoProfile == null) "X-Device-Id header" else "Kirino MCP key"
                sendResponse(out, 401, "application/json", JSONObject().put("error", "Unauthorized: Invalid or missing $credential").toString())
                return
            }

            // Authenticated: only now is the body read, capped by route, so an unauthenticated caller can't make
            // the app allocate the upload limit.
            socket.soTimeout = 30_000
            bodyBytes = try {
                readBody(input, headers, bodyLimit(path))
            } catch (e: BodyTooLarge) {
                sendResponse(out, 413, "application/json", JSONObject().put("error", e.message ?: "Request body too large").toString())
                return
            }
            val body = String(bodyBytes, Charsets.UTF_8)

            // Route request
            runBlocking {
                when {
                    kirinoProfile != null -> handleMcpHttp(null, method, body, out, headers["mcp-session-id"], kirinoProfile)
                    path == "/browser" -> handleMcpHttp(McpEndpoint.BROWSER, method, body, out)
                    path == "/terminal" -> handleMcpHttp(McpEndpoint.TERMINAL, method, body, out)
                    path == "/notes" -> handleMcpHttp(McpEndpoint.NOTES, method, body, out)
                    path == "/app" -> handleMcpHttp(McpEndpoint.APP, method, body, out)
                    path == "/chat" -> handleMcpHttp(McpEndpoint.CHAT, method, body, out)
                    path == "/agents" -> handleMcpHttp(McpEndpoint.AGENTS, method, body, out)
                    path == "/automation" -> handleMcpHttp(McpEndpoint.AUTOMATION, method, body, out)
                    path == "/files" -> handleMcpHttp(McpEndpoint.FILES, method, body, out)
                    path == "/theme" -> handleMcpHttp(McpEndpoint.THEME, method, body, out)
                    path == "/language" -> handleMcpHttp(McpEndpoint.LANGUAGE, method, body, out)
                    path == "/x11" -> handleMcpHttp(McpEndpoint.X11, method, body, out)
                    path == "/mcp" -> handleMcpHttp(McpEndpoint.MCP_MANAGER, method, body, out)
                    path == "/mini_app_developer" -> handleMcpHttp(McpEndpoint.MINI_APP_DEVELOPER, method, body, out)
                    // Teams' member tools: /team (shared entry), /team/s/<token> (a member's own), /team/admin (debug builds)
                    path == "/team" || path.startsWith("/team/") -> {
                        val (code, text) = ai.antigem.data.teams.mcp.TeamMcp.handleHttp(path, method, body)
                        sendResponse(out, code, "application/json", text)
                    }
                    path == "/api/health" -> {
                        val res = JSONObject().apply {
                            put("status", "ok")
                            put("port", boundPort)
                            put("tabsCount", BrowserSessionManager.instance.tabs.size)
                            put("terminalsCount", LocalTerminalBridge.instance.listSessions().size)
                        }
                        sendResponse(out, 200, "application/json", res.toString())
                    }
                    path.startsWith("/api/browser/") -> {
                        handleBrowserRest(path.removePrefix("/api/browser/"), method, body, queryString, out)
                    }
                    path.startsWith("/api/terminal/") -> {
                        handleTerminalRest(path.removePrefix("/api/terminal/"), method, body, queryString, out)
                    }
                    // the terminal's rish (Shizuku) and android-su (root): output streamed back, exit code fetched after
                    path == "/api/device/exec" && method == "POST" -> ai.antigem.data.adb.DeviceAccess.serveExec(headers, bodyBytes, input, out)
                    path == "/api/device/exit" -> ai.antigem.data.adb.DeviceAccess.serveExit(queryString, out)
                    else -> {
                        sendResponse(out, 404, "application/json", "{\"error\": \"Not Found\"}")
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error handling client request ${head?.method} ${head?.rawPath?.let(::safePath)}", t)
            // never close a request without an answer: the client would only see "EOF"
            val out = output
            val req = head
            if (out != null && req != null && !out.used) {
                runCatching {
                    val path = req.rawPath.substringBefore("?")
                    if (KirinoMcpAccess.profileFor(path) != null || path == "/browser" || path == "/terminal" || path == "/notes" || path == "/jarvis" || path == "/app" || path == "/chat" || path == "/agents" || path == "/automation" || path == "/files" || path == "/theme" || path == "/mini_app_developer" || path == "/x11" || path == "/mcp" || path == "/team" || path.startsWith("/team/")) {
                        val id = runCatching { JSONObject(String(bodyBytes, Charsets.UTF_8)).opt("id") }.getOrNull()
                        sendResponse(out, 200, "application/json", jsonRpcError(id, -32603, "Internal error: ${t.message ?: t.javaClass.simpleName}").toString())
                    } else {
                        sendResponse(out, 500, "application/json", JSONObject().put("error", t.message ?: t.javaClass.simpleName).toString())
                    }
                }
            }
        } finally {
            try {
                output?.flush()
            } catch (_: Exception) {}
            try {
                socket.close()
            } catch (_: Exception) {}
        }
    }

    /**
     * MCP over HTTP: a POSTed JSON-RPC request gets its response, notifications (no id) get 202 with no body, a
     * batch gets an array, and GET (the optional server-sent event stream) is not offered (405).
     */
    private suspend fun handleMcpHttp(
        endpoint: McpEndpoint?, method: String, body: String, out: OutputStream, session: String? = null,
        kirinoProfile: KirinoMcpAccess.Profile? = null
    ) {
        if (method != "POST") {
            sendResponse(out, 405, "application/json", jsonRpcError(null, -32600, "Use POST for MCP requests").toString(), allow = "POST, OPTIONS")
            return
        }
        suspend fun dispatch(request: JSONObject): JSONObject =
            if (kirinoProfile != null) handleKirinoMcp(request, kirinoProfile, session)
            else checkNotNull(endpoint).let { runMcpRequest(request, it) }
        val trimmed = body.trim()
        if (trimmed.startsWith("[")) {
            val batch = runCatching { JSONArray(trimmed) }.getOrNull()
            if (batch == null) {
                sendResponse(out, 200, "application/json", jsonRpcError(null, -32700, "Parse error").toString())
                return
            }
            val responses = JSONArray()
            for (i in 0 until batch.length()) {
                val item = batch.optJSONObject(i)
                if (item == null) {
                    responses.put(jsonRpcError(null, -32600, "Invalid request"))
                    continue
                }
                if (!item.has("id")) continue
                responses.put(dispatch(item))
            }
            if (responses.length() == 0) sendResponse(out, 202, "application/json", "")
            else sendResponse(out, 200, "application/json", responses.toString())
            return
        }
        val req = runCatching { JSONObject(trimmed) }.getOrNull()
        when {
            req == null -> sendResponse(out, 200, "application/json", jsonRpcError(null, -32700, "Parse error").toString())
            // a notification (e.g. notifications/initialized) has no id and gets no response
            !req.has("id") -> sendResponse(out, 202, "application/json", "")
            else -> {
                // a new connection of Kirino's endpoint gets its session id with the initialize answer
                val newSession = if (kirinoProfile != null &&
                    req.optString("method") == "initialize") java.util.UUID.randomUUID().toString() else null
                val result = dispatch(req).toString()
                sendResponse(out, 200, "application/json", result, extraHeaders = newSession?.let { mapOf("Mcp-Session-Id" to it) }.orEmpty())
            }
        }
    }

    private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

    internal suspend fun kirinoMcpCatalog(): KirinoMcpAccess.Catalog {
        val context = checkNotNull(appContext) { "Kirino tool bridge is unavailable" }
        val tools = mutableListOf<KirinoMcpAccess.Tool>()
        val unavailable = mutableListOf<KirinoMcpAccess.UnavailableGroup>()
        for (endpoint in McpEndpoint.entries) {
            runCatching { getMcpToolsList(endpoint) }
                .onSuccess { for (tool in it.objects()) tools += describeKirinoTool(endpoint.serverName, tool) }
                .onFailure {
                    Log.w(TAG, "${endpoint.serverName} tools unavailable: ${it.message}")
                    unavailable += KirinoMcpAccess.UnavailableGroup(endpoint.serverName, it.message ?: it.javaClass.simpleName)
                }
        }
        return KirinoMcpAccess.Catalog(tools, unavailable)
    }

    private fun describeKirinoTool(server: String, tool: JSONObject): KirinoMcpAccess.Tool {
        val name = tool.optString("name")
        return KirinoMcpAccess.Tool(
            server, name, tool.optString("description"),
            ai.antigem.data.miniapps.MiniAppMcpAccess.isReadOnly(server, tool),
            // a mini app's rule, plus the tools the picker must never hand out in App control
            ai.antigem.data.miniapps.MiniAppMcpAccess.isSensitiveTool(server, name) || name in KirinoMcpAccess.SENSITIVE_TOOLS,
            surface = tool.optString("x-kirino-surface").takeIf { it.isNotBlank() }
                ?: KirinoMcpAccess.surfaceOf(name),
        )
    }

    private suspend fun handleKirinoMcp(request: JSONObject, profile: KirinoMcpAccess.Profile, session: String?): JSONObject {
        val context = checkNotNull(appContext)
        val id = request.opt("id")
        fun response(result: JSONObject) = JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("result", result)
        val method = request.optString("method")
        val allowed = KirinoMcpAccess.allowed(context, profile)
        val compact = KirinoMcpAccess.isCompactMode(context, profile)
        // a compact meta-tool call answers as a normal tool result (text content), so every MCP client reads it;
        // isError is explicit in both directions so a success is never mistaken for an error and a failure is never hidden
        fun toolTextPayload(obj: JSONObject): JSONObject = JSONObject().apply {
            put("content", JSONArray().put(JSONObject().put("type", "text").put("text", obj.toString(2))))
            put("isError", obj.has("ok") && !obj.optBoolean("ok", true))
        }
        return when (method) {
            "initialize" -> response(JSONObject()
                .put("protocolVersion", "2024-11-05")
                .put("serverInfo", JSONObject().put("name", KirinoMcpAccess.MCP_NAME).put("version", "1.0.0"))
                .put("capabilities", JSONObject().put("tools", JSONObject())))
            "ping" -> response(JSONObject())
            "tools/list" -> response(JSONObject().put("tools", if (compact) compactToolsList() else fullToolsList(allowed)))
            "tools/call" -> {
                val params = request.optJSONObject("params") ?: JSONObject()
                val name = params.optString("name").orEmpty()
                val args = params.optJSONObject("arguments") ?: JSONObject()
                if (compact) {
                    when (name) {
                        KirinoMcpAccess.COMPACT_SEARCH -> response(toolTextPayload(kirinoSearch(allowed, args)))
                        KirinoMcpAccess.COMPACT_CALL -> response(toolTextPayload(kirinoCall(request, id, allowed, args)))
                        KirinoMcpAccess.COMPACT_BATCH -> response(toolTextPayload(kirinoBatch(request, id, allowed, args)))
                        else -> directToolCall(request, id, allowed, name)
                    }
                } else {
                    directToolCall(request, id, allowed, name)
                }
            }
            else -> jsonRpcError(id, -32601, "Method not found: $method")
        }
    }

    /** Every allowed full tool schema (the classic, non-compact list). */
    private suspend fun fullToolsList(allowed: Set<String>): JSONArray {
        val tools = JSONArray()
        val names = mutableSetOf<String>()
        fun append(server: String, entries: List<JSONObject>) {
            for (entry in entries) {
                val name = entry.optString("name")
                if ("$server/$name" in allowed && names.add(name)) tools.put(entry)
            }
        }
        // One broken group must not empty the whole list: its tools are skipped, the rest still load.
        for (endpoint in McpEndpoint.entries) {
            if (allowed.any { it.startsWith("${endpoint.serverName}/") }) {
                runCatching { getMcpToolsList(endpoint) }
                    .onFailure { Log.w(TAG, "${endpoint.serverName} tools unavailable: ${it.message}") }
                    .getOrNull()?.let { append(endpoint.serverName, it.objects()) }
            }
        }
        return tools
    }

    /** Direct tools/call for an allowed full tool name (the non-compact path, also a compact-mode fallback). */
    private suspend fun directToolCall(request: JSONObject, id: Any?, allowed: Set<String>, name: String): JSONObject {
        val endpoint = McpEndpoint.entries.firstOrNull { "${it.serverName}/$name" in allowed }
        return if (endpoint != null) runMcpRequest(request, endpoint)
        else jsonRpcError(id, -32601, "Tool '$name' is not enabled in Kirino MCP")
    }

    /** The 3 compact meta-tools exposed when this profile's compact mode is on. */
    private fun compactToolsList(): JSONArray = JSONArray().apply {
        put(JSONObject().apply {
            put("name", KirinoMcpAccess.COMPACT_SEARCH)
            put("description", "Search the tools this device grants you by name, group or description. Without a query, lists " +
                "the enabled groups and tool names compactly (inputSchema only with include_schema=true).")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("query", JSONObject().put("type", "string").put("description", "Text to match (case-insensitive) in tool names, groups and descriptions"))
                    put("group", JSONObject().put("type", "string").put("description", "Only this group (server name, e.g. chat_mcp)"))
                    put("include_schema", JSONObject().put("type", "boolean").put("description", "Include each match's inputSchema (default true)"))
                    put("limit", JSONObject().put("type", "integer").put("description", "How many tools to return (default 15, max 40)"))
                })
            })
            put("annotations", JSONObject().put("readOnlyHint", true))
            put("x-kirino-surface", "app")
        })
        put(JSONObject().apply {
            put("name", KirinoMcpAccess.COMPACT_CALL)
            put("description", "Call one tool this device grants you, by its exact tool name, with its arguments.")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("tool", JSONObject().put("type", "string").put("description", "Exact tool name from kirino_search"))
                    put("arguments", JSONObject().put("type", "object").put("description", "The tool's arguments (optional)"))
                })
                put("required", JSONArray().put("tool"))
            })
            put("x-kirino-surface", "app")
        })
        put(JSONObject().apply {
            put("name", KirinoMcpAccess.COMPACT_BATCH)
            put("description", "Run up to 12 tool calls in one request (sequentially, or in parallel with parallel=true), " +
                "each checked against your enabled tools. Returns [{index, tool, ok, result|error}].")
            put("inputSchema", JSONObject().apply {
                put("type", "object")
                put("properties", JSONObject().apply {
                    put("calls", JSONObject().put("type", "array").put("description", "Calls: [{tool, arguments?}] (at most 12)")
                        .put("items", JSONObject().apply {
                            put("type", "object")
                            put("properties", JSONObject().apply {
                                put("tool", JSONObject().put("type", "string").put("description", "Exact tool name from kirino_search"))
                                put("arguments", JSONObject().put("type", "object").put("description", "The tool's arguments (optional)"))
                            })
                            put("required", JSONArray().put("tool"))
                        }))
                    put("parallel", JSONObject().put("type", "boolean").put("description", "Run the calls concurrently (default false)"))
                })
                put("required", JSONArray().put("calls"))
            })
            put("x-kirino-surface", "app")
        })
    }

    /** All allowed tools of a profile: (server, entry) pairs from the cached endpoint lists. */
    private suspend fun allowedToolEntries(allowed: Set<String>): List<Pair<String, JSONObject>> {
        val out = ArrayList<Pair<String, JSONObject>>()
        for (endpoint in McpEndpoint.entries) {
            if (!allowed.any { it.startsWith("${endpoint.serverName}/") }) continue
            val entries = runCatching { getMcpToolsList(endpoint) }
                .onFailure { Log.w(TAG, "${endpoint.serverName} tools unavailable: ${it.message}") }
                .getOrNull()?.objects().orEmpty()
            for (entry in entries) {
                val name = entry.optString("name")
                if ("${endpoint.serverName}/$name" in allowed) out.add(endpoint.serverName to entry)
            }
        }
        return out
    }

    /** `kirino_search`: searches only the profile's allowed tools; compact group summary when no query/group. */
    private suspend fun kirinoSearch(allowed: Set<String>, args: JSONObject): JSONObject {
        val query = args.optString("query").trim()
        val group = args.optString("group").trim()
        val limit = args.optInt("limit", 15).coerceIn(1, 40)
        val includeSchema = if (args.has("include_schema")) args.optBoolean("include_schema", true) else (query.isNotBlank() || group.isNotBlank())
        val entries = allowedToolEntries(allowed)
        val filtered = entries.filter { (server, entry) ->
            val name = entry.optString("name")
            val desc = entry.optString("description")
            val groupOk = group.isBlank() || server.equals(group, true) || server.removeSuffix("_mcp").equals(group, true)
            val queryOk = query.isBlank() || name.contains(query, true) || desc.contains(query, true) || server.contains(query, true)
            groupOk && queryOk
        }
        val shown = filtered.take(limit)
        return JSONObject().apply {
            put("ok", true)
            put("count", filtered.size)
            put("returned", shown.size)
            if (filtered.size > shown.size) put("has_more", true)
            put("compact", true)
            put("tools", JSONArray().apply {
                for ((server, entry) in shown) {
                    put(JSONObject().apply {
                        put("name", entry.optString("name"))
                        put("group", server)
                        if (entry.has("description")) put("description", entry.optString("description"))
                        if (includeSchema && entry.has("inputSchema")) put("inputSchema", entry.opt("inputSchema"))
                        entry.optJSONObject("annotations")?.let { put("annotations", it) }
                    })
                }
            })
            if (filtered.size > shown.size) put("note", "Showing $limit of ${filtered.size}; narrow with query/group or raise limit (max 40).")
        }
    }

    /** Compact `kirino_call` body: validate `tool` against the profile's allowed set, then dispatch it. */
    private suspend fun kirinoCall(request: JSONObject, id: Any?, allowed: Set<String>, args: JSONObject): JSONObject {
        val tool = args.optString("tool").trim()
        if (tool.isEmpty()) return runResultObj(jsonRpcError(id, -32602, "kirino_call needs a tool name (see kirino_search)."))
        val endpoint = McpEndpoint.entries.firstOrNull { "${it.serverName}/$tool" in allowed }
            ?: return runResultObj(jsonRpcError(id, -32601, "Tool '$tool' is not enabled in Kirino MCP"))
        if (tool in COMPACT_META_TOOLS) return runResultObj(jsonRpcError(id, -32602, "kirino_call cannot call a compact meta-tool."))
        val toolArgs = args.optJSONObject("arguments") ?: JSONObject()
        val synthetic = JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id ?: JSONObject.NULL)
            put("method", "tools/call")
            put("params", JSONObject().apply {
                put("name", tool)
                put("arguments", toolArgs)
            })
        }
        return runResultObj(runMcpRequest(synthetic, endpoint))
    }

    /** Compact `kirino_batch` body: up to 12 allowed calls, sequential or parallel; compact per-call results. */
    private suspend fun kirinoBatch(request: JSONObject, id: Any?, allowed: Set<String>, args: JSONObject): JSONObject {
        val calls = args.optJSONArray("calls")
            ?: return runResultObj(jsonRpcError(id, -32602, "kirino_batch needs calls: [{tool, arguments?}]."))
        if (calls.length() == 0) return runResultObj(jsonRpcError(id, -32602, "kirino_batch needs at least one call."))
        if (calls.length() > 12) return runResultObj(jsonRpcError(id, -32602, "kirino_batch accepts at most 12 calls per request (got ${calls.length()})."))
        val parallel = args.optBoolean("parallel", false)
        suspend fun one(index: Int, callObj: JSONObject?): JSONObject {
            val tool = callObj?.optString("tool")?.trim().orEmpty()
            val toolArgs = callObj?.optJSONObject("arguments") ?: JSONObject()
            val callId = "batch-$index"
            if (tool.isEmpty()) {
                return JSONObject().put("index", index).put("tool", "").put("ok", false).put("error", "missing tool name")
            }
            val endpoint = McpEndpoint.entries.firstOrNull { "${it.serverName}/$tool" in allowed }
            if (endpoint == null) {
                return JSONObject().put("index", index).put("tool", tool).put("ok", false).put("error", "Tool '$tool' is not enabled in Kirino MCP")
            }
            if (tool in COMPACT_META_TOOLS) {
                return JSONObject().put("index", index).put("tool", tool).put("ok", false).put("error", "kirino_batch cannot run a compact meta-tool.")
            }
            val synthetic = JSONObject().apply {
                put("jsonrpc", "2.0")
                put("id", callId)
                put("method", "tools/call")
                put("params", JSONObject().apply {
                    put("name", tool)
                    put("arguments", toolArgs)
                })
            }
            val res = runMcpRequest(synthetic, endpoint)
            return JSONObject().apply {
                put("index", index)
                put("tool", tool)
                val err = res.optJSONObject("error")
                val result = res.optJSONObject("result")
                if (err != null) {
                    put("ok", false)
                    put("error", err.optString("message").ifBlank { "request failed" })
                } else if (result != null && result.optBoolean("isError", false)) {
                    put("ok", false)
                    put("result", result)
                    put("error", toolResultErrorText(result))
                } else {
                    put("ok", true)
                    put("result", result ?: JSONObject())
                }
            }
        }
        val results: List<JSONObject> = if (parallel) {
            coroutineScope {
                List(calls.length()) { i ->
                    async { one(i, calls.optJSONObject(i)) }
                }.awaitAll()
            }
        } else {
            List(calls.length()) { i -> one(i, calls.optJSONObject(i)) }
        }
        return JSONObject().apply {
            put("ok", true)
            put("compact", true)
            put("parallel", parallel)
            put("count", results.size)
            put("ok_count", results.count { it.optBoolean("ok") })
            put("results", JSONArray().apply { results.forEach { put(it) } })
        }
    }

    /** The error line carried by an MCP tool result's content, or a generic one when none is found. */
    private fun toolResultErrorText(result: JSONObject): String {
        val content = result.optJSONArray("content") ?: return "tool reported an error"
        for (i in 0 until content.length()) {
            val text = content.optJSONObject(i)?.optString("text").orEmpty().trim()
            if (text.isNotEmpty()) return text.take(400)
        }
        return "tool reported an error"
    }

    /**
     * Wraps a JSON-RPC result/error object as the tool's own result payload for compact meta-tools. Both
     * failure shapes are errors: a JSON-RPC `error` object and an MCP tool result with `isError: true`
     * (which carries the failure text in its content), never masked as `ok = true`.
     */
    private fun runResultObj(rpc: JSONObject): JSONObject {
        val err = rpc.optJSONObject("error")
        if (err != null) {
            return JSONObject().apply {
                put("ok", false)
                put("error", err.optString("message").ifBlank { "request failed" })
                put("code", err.optInt("code"))
            }
        }
        val inner = rpc.optJSONObject("result")
        if (inner != null && inner.optBoolean("isError", false)) {
            return JSONObject().apply {
                put("ok", false)
                put("error", toolResultErrorText(inner))
                put("result", inner)
            }
        }
        return JSONObject().apply {
            put("ok", true)
            put("result", inner ?: JSONObject())
        }
    }

    private val COMPACT_META_TOOLS = setOf(
        KirinoMcpAccess.COMPACT_SEARCH, KirinoMcpAccess.COMPACT_CALL, KirinoMcpAccess.COMPACT_BATCH
    )

    /** One JSON-RPC request; a failure becomes a JSON-RPC error instead of a dropped connection. */
    /**
     * Runs one MCP JSON-RPC request in-process for a mini app (no HTTP, no device ID handed out).
     * Null when [serverName] is not one of this server's endpoints.
     */
    suspend fun callMcpInProcess(context: Context, serverName: String, request: JSONObject): JSONObject? {
        // the developer servers install plugins or script other apps; app_mcp controls the app itself;
        // chat_mcp reaches every chat, sends prompts, approves tools and deletes chats;
        // Teams' tools act as a member of the user's company; agents_mcp reads the user's agent accounts and answers approvals;
        // automation_mcp schedules prompts and commands and posts attention; files_mcp restores project files;
        // x11_mcp runs programs on the desktop and can lock the screen; mcp_mcp rewrites the MCP configs of every
        // harness and the Kirino grants: never for a mini app
        val endpoint = McpEndpoint.entries.firstOrNull {
            it.serverName == serverName && it != McpEndpoint.APP &&
                it != McpEndpoint.CHAT && it != McpEndpoint.MINI_APP_DEVELOPER &&
                it != McpEndpoint.TEAM && it != McpEndpoint.AGENTS && it != McpEndpoint.AUTOMATION && it != McpEndpoint.FILES &&
                it != McpEndpoint.X11 && it != McpEndpoint.MCP_MANAGER
        } ?: return null
        if (appContext == null) start(context)
        return runMcpRequest(request, endpoint)
    }

    private suspend fun runMcpRequest(req: JSONObject, endpoint: McpEndpoint): JSONObject = try {
        handleMcpJsonRpc(req.toString(), endpoint)
    } catch (e: CancellationException) {
        throw e
    } catch (t: Throwable) {
        Log.w(TAG, "MCP request ${req.optString("method")} failed", t)
        jsonRpcError(req.opt("id"), -32603, "Internal error: ${t.message ?: t.javaClass.simpleName}")
    }

    private fun jsonRpcError(id: Any?, code: Int, message: String): JSONObject = JSONObject().apply {
        put("jsonrpc", "2.0")
        put("id", id ?: JSONObject.NULL)
        put("error", JSONObject().apply {
            put("code", code)
            put("message", message)
        })
    }

    private fun sendResponse(
        out: OutputStream,
        statusCode: Int,
        contentType: String,
        body: String,
        allow: String? = null,
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val statusText = when (statusCode) {
            200 -> "OK"
            202 -> "Accepted"
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            413 -> "Payload Too Large"
            500 -> "Internal Server Error"
            else -> "OK"
        }
        val header = "HTTP/1.1 $statusCode $statusText\r\n" +
                "Content-Type: $contentType; charset=utf-8\r\n" +
                "Content-Length: ${bytes.size}\r\n" +
                (allow?.let { "Allow: $it\r\n" } ?: "") +
                extraHeaders.entries.joinToString("") { "${it.key}: ${it.value}\r\n" } +
                "Connection: close\r\n\r\n"
        out.write(header.toByteArray(Charsets.UTF_8))
        out.write(bytes)
        out.flush()
    }

    // ==========================================
    // MCP JSON-RPC 2.0 PROTOCOL HANDLER
    // ==========================================

    private suspend fun handleMcpJsonRpc(body: String, endpoint: McpEndpoint): JSONObject {
        val req = try { JSONObject(body) } catch (_: Exception) { JSONObject() }
        val id = req.opt("id")
        val jsonrpc = req.optString("jsonrpc", "2.0")
        val method = req.optString("method", "")

        val res = JSONObject().apply {
            put("jsonrpc", jsonrpc)
            if (id != null) put("id", id)
        }

        // Teams' calls keep the whole request: identity comes from the path token, `me`, or OpenCode's `_meta` session id,
        // and only a live member turn counts (TeamMcp). Its tools are the member ones; the admin tools stay on /team/admin.
        if (endpoint == McpEndpoint.TEAM && method == "tools/call") {
            val (_, text) = ai.antigem.data.teams.mcp.TeamMcp.handleHttp("/team", "POST", body)
            return runCatching { JSONObject(text) }.getOrElse {
                jsonRpcError(id, -32603, "Teams tools failed: ${it.message ?: it.javaClass.simpleName}")
            }
        }

        when (method) {
            "initialize" -> {
                val result = JSONObject().apply {
                    put("protocolVersion", "2024-11-05")
                    if (endpoint == McpEndpoint.NOTES) put("instructions", ai.antigem.data.notes.NotesMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.APP) put("instructions", ai.antigem.data.app.KirinoAppMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.CHAT) put("instructions", ai.antigem.data.chat.ChatMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.AGENTS) put("instructions", ai.antigem.data.agents.AgentsMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.AUTOMATION) put("instructions", ai.antigem.data.automation.AutomationMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.FILES) put("instructions", ai.antigem.data.files.FilesMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.THEME) put("instructions", ai.antigem.theme.ThemeMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.LANGUAGE) put("instructions", ai.antigem.i18n.LanguageMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.X11) put("instructions", ai.antigem.data.x11.X11Mcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.MCP_MANAGER) put("instructions", McpManagerMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.MINI_APP_DEVELOPER) put("instructions", ai.antigem.ui.miniapps.MiniAppDevMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.TEAM) put("instructions", ai.antigem.data.teams.mcp.TeamMcp.INSTRUCTIONS)
                    if (endpoint == McpEndpoint.BROWSER) put("instructions", ai.antigem.ui.browser.mcp.BrowserMcp.INSTRUCTIONS)
                    put("capabilities", JSONObject().apply {
                        put("tools", JSONObject())
                    })
                    put("serverInfo", JSONObject().apply {
                        put("name", endpoint.serverName)
                        put("version", "1.0.0")
                    })
                }
                res.put("result", result)
            }
            "ping" -> {
                res.put("result", JSONObject())
            }
            "tools/list" -> {
                res.put("result", JSONObject().apply {
                    put("tools", getMcpToolsList(endpoint))
                })
            }
            "tools/call" -> {
                val params = req.optJSONObject("params") ?: JSONObject()
                val toolName = params.optString("name", "")
                val availableTools = getMcpToolsList(endpoint)
                val toolExists = (0 until availableTools.length()).any {
                    availableTools.getJSONObject(it).getString("name") == toolName
                } || (endpoint == McpEndpoint.BROWSER && ai.antigem.ui.browser.mcp.BrowserMcp.isHiddenTool(toolName))
                if (!toolExists) {
                    res.put("error", JSONObject().apply {
                        put("code", -32601)
                        put("message", "Tool '$toolName' is not available on ${endpoint.serverName}")
                    })
                } else {
                    val args = params.optJSONObject("arguments") ?: JSONObject()
                    res.put("result", executeMcpToolCall(toolName, args))
                }
            }
            else -> {
                res.put("error", JSONObject().apply {
                    put("code", -32601)
                    put("message", "Method not found: $method")
                })
            }
        }
        return res
    }

    /** Serialized tool lists per endpoint: every endpoint's list is static, so this is computed once. */
    private val mcpToolsCache = java.util.concurrent.ConcurrentHashMap<McpEndpoint, String>()

    /** Cached tool list for [endpoint]; callers get a fresh JSONArray so the cache can never be mutated. */
    private suspend fun getMcpToolsList(endpoint: McpEndpoint): JSONArray {
        mcpToolsCache[endpoint]?.let { return JSONArray(it) }
        val fresh = buildMcpToolsList(endpoint)
        mcpToolsCache.putIfAbsent(endpoint, fresh.toString())
        return fresh
    }

    private suspend fun buildMcpToolsList(endpoint: McpEndpoint): JSONArray {
        if (endpoint == McpEndpoint.NOTES) return ai.antigem.data.notes.NotesMcp.tools()
        if (endpoint == McpEndpoint.APP) return ai.antigem.data.app.KirinoAppMcp.tools()
        if (endpoint == McpEndpoint.CHAT) return ai.antigem.data.chat.ChatMcp.tools()
        if (endpoint == McpEndpoint.AGENTS) return ai.antigem.data.agents.AgentsMcp.tools()
        if (endpoint == McpEndpoint.AUTOMATION) return ai.antigem.data.automation.AutomationMcp.tools()
        if (endpoint == McpEndpoint.FILES) return ai.antigem.data.files.FilesMcp.tools()
        if (endpoint == McpEndpoint.THEME) return ai.antigem.theme.ThemeMcp.tools()
        if (endpoint == McpEndpoint.LANGUAGE) return ai.antigem.i18n.LanguageMcp.tools()
        if (endpoint == McpEndpoint.X11) return ai.antigem.data.x11.X11Mcp.tools()
        if (endpoint == McpEndpoint.MCP_MANAGER) return McpManagerMcp.tools()
        if (endpoint == McpEndpoint.MINI_APP_DEVELOPER) return ai.antigem.ui.miniapps.MiniAppDevMcp.tools()
        if (endpoint == McpEndpoint.BROWSER) return ai.antigem.ui.browser.mcp.BrowserMcp.tools()
        // the member tools only: team_admin_* is served on /team/admin in debug builds, never through Ultra Max
        if (endpoint == McpEndpoint.TEAM) return ai.antigem.data.teams.mcp.TeamTools.tools()
        val tools = JSONArray()
        val terminalEnabled = endpoint == McpEndpoint.TERMINAL

    if (terminalEnabled) {
            // 10. Terminal List Sessions
            tools.put(JSONObject().apply {
                put("name", "terminal_list_sessions")
                put("description", "List all active in-app terminal sessions (tmux windows & local PTYs) with their paths and status.")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject())
                })
            })

            // 11. Terminal Send Command
            tools.put(JSONObject().apply {
                put("name", "terminal_send_command")
                put("description", "Send a command (e.g. npm run dev, git status) or control key (Ctrl+C) to a live in-app terminal session.")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("session_id", JSONObject().apply { put("type", "string"); put("description", "Session ID or name") })
                        put("command", JSONObject().apply { put("type", "string"); put("description", "Command line to execute") })
                        put("control_key", JSONObject().apply { put("type", "string"); put("description", "Optional control key (e.g. CTRL+C, CTRL+D, ENTER)") })
                        put("append_enter", JSONObject().apply { put("type", "boolean"); put("description", "Append Enter key (default true)") })
                    })
                })
            })

            // 12. Terminal Read Output
            tools.put(JSONObject().apply {
                put("name", "terminal_read_output")
                put("description", "Read terminal output from a live in-app terminal session. Supports structured 'last_command' mode (returns last executed command, running status, and its direct output) or 'raw' mode (returns full raw transcript).")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("session_id", JSONObject().apply { put("type", "string"); put("description", "Optional session ID (defaults to active session)") })
                        put("mode", JSONObject().apply {
                            put("type", "string")
                            put("enum", JSONArray().apply { put("last_command"); put("raw") })
                            put("description", "Output mode: 'last_command' (default, returns structured JSON of last command and its output) or 'raw' (returns unparsed transcript buffer).")
                        })
                        put("lines_count", JSONObject().apply { put("type", "integer"); put("description", "Max lines to return (default 100)") })
                    })
                })
            })

            // 13. Terminal Create Session
            tools.put(JSONObject().apply {
                put("name", "terminal_create_session")
                put("description", "Create a new named terminal tab in the app.")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("working_dir", JSONObject().apply { put("type", "string") })
                        put("force_shell", JSONObject().apply { put("type", "string") })
                    })
                })
            })

            // 14. Terminal Kill Process
            tools.put(JSONObject().apply {
                put("name", "terminal_kill_process")
                put("description", "Send a termination signal (SIGINT/Ctrl+C, SIGTERM, or SIGKILL) to stop a running process in the terminal (e.g. npm run dev, python, long tasks).")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("session_id", JSONObject().apply { put("type", "string"); put("description", "Session ID or name") })
                        put("signal", JSONObject().apply {
                            put("type", "string")
                            put("enum", JSONArray().apply { put("SIGINT"); put("SIGTERM"); put("SIGKILL"); put("CTRL+C") })
                            put("description", "Signal to send (default SIGINT / Ctrl+C)")
                        })
                    })
                })
            })

            // 15. Terminal Close Session
            tools.put(JSONObject().apply {
                put("name", "terminal_close_session")
                put("description", "Close and destroy an entire terminal session tab.")
                put("inputSchema", JSONObject().apply {
                    put("type", "object")
                    put("properties", JSONObject().apply {
                        put("session_id", JSONObject().apply { put("type", "string"); put("description", "Session ID to close") })
                    })
                    put("required", JSONArray().apply { put("session_id") })
                })
            })
        }


        return tools
    }

    private suspend fun executeMcpToolCall(toolName: String, args: JSONObject): JSONObject {
        if (toolName.startsWith("notes_")) return ai.antigem.data.notes.NotesMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("app_")) return ai.antigem.data.app.KirinoAppMcp.call(appContext!!, toolName, args)
        if (toolName == "cloud_pull_file" || toolName == "cloud_status" || toolName == "cloud_sleep" ||
            toolName.startsWith("chat_")
        ) return ai.antigem.data.chat.ChatMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("agent_") || toolName.startsWith("model_")) return ai.antigem.data.agents.AgentsMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("schedule_") || toolName.startsWith("routine_") || toolName.startsWith("attention_")) return ai.antigem.data.automation.AutomationMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("checkpoint_") || toolName.startsWith("file_diff_")) return ai.antigem.data.files.FilesMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("theme_")) return ai.antigem.theme.ThemeMcp.call(toolName, args)
        if (toolName.startsWith("language_")) return ai.antigem.i18n.LanguageMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("x11_")) return ai.antigem.data.x11.X11Mcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("mcp_")) return McpManagerMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("miniapp_")) return ai.antigem.ui.miniapps.MiniAppDevMcp.call(appContext!!, toolName, args)
        if (toolName.startsWith("browser_")) return ai.antigem.ui.browser.mcp.BrowserMcp.call(appContext!!, toolName, args)


        val tBridge = LocalTerminalBridge.instance
        val content = JSONArray()

        try {
            when (toolName) {
                "terminal_list_sessions" -> {
                    val sessions = tBridge.listSessionsJson()
                    content.put(JSONObject().apply {
                        put("type", "text")
                        put("text", sessions.toString(2))
                    })
                }
                "terminal_send_command" -> {
                    val sessionId = args.optString("session_id").ifBlank { null }
                    val command = args.optString("command", "")
                    val ctrlKey = args.optString("control_key").ifBlank { null }
                    val appendEnter = args.optBoolean("append_enter", true)

                    if (!ctrlKey.isNullOrBlank()) {
                        val res = tBridge.sendControlKey(sessionId, ctrlKey)
                        content.put(JSONObject().apply {
                            put("type", "text")
                            put("text", if (res.isSuccess) "Sent control key $ctrlKey" else "Failed: ${res.exceptionOrNull()?.message}")
                        })
                    } else {
                        val res = tBridge.sendCommand(sessionId, command, appendEnter)
                        content.put(JSONObject().apply {
                            put("type", "text")
                            put("text", if (res.isSuccess) "Sent command to terminal" else "Failed: ${res.exceptionOrNull()?.message}")
                        })
                    }
                }
                "terminal_kill_process" -> {
                    val sessionId = args.optString("session_id").ifBlank { null }
                    val signal = args.optString("signal", "SIGINT")
                    val res = tBridge.killProcess(sessionId, signal)
                    content.put(JSONObject().apply {
                        put("type", "text")
                        put("text", if (res.isSuccess) "Sent $signal to terminate running process" else "Failed to kill process: ${res.exceptionOrNull()?.message}")
                    })
                }
                "terminal_close_session" -> {
                    val sessionId = args.optString("session_id", "")
                    val res = tBridge.closeSession(sessionId)
                    content.put(JSONObject().apply {
                        put("type", "text")
                        put("text", if (res.isSuccess) "Closed terminal session $sessionId" else "Failed to close session: ${res.exceptionOrNull()?.message}")
                    })
                }
                "terminal_read_output" -> {
                    val sessionId = args.optString("session_id").ifBlank { null }
                    val linesCount = args.optInt("lines_count", 100)
                    val mode = args.optString("mode", "last_command")
                    if (mode == "raw") {
                        val res = tBridge.readTranscript(sessionId, linesCount)
                        content.put(JSONObject().apply {
                            put("type", "text")
                            put("text", if (res.isSuccess) res.getOrNull() ?: "" else "Error: ${res.exceptionOrNull()?.message}")
                        })
                    } else {
                        val res = tBridge.getLastExecution(sessionId, linesCount)
                        content.put(JSONObject().apply {
                            put("type", "text")
                            put("text", if (res.isSuccess) res.getOrNull()!!.toString(2) else "Error: ${res.exceptionOrNull()?.message}")
                        })
                    }
                }
                "terminal_create_session" -> {
                    val workingDir = args.optString("working_dir").ifBlank { null }
                    val forceShell = args.optString("force_shell").ifBlank { null }
                    val res = tBridge.createSession(workingDir, forceShell)
                    content.put(JSONObject().apply {
                        put("type", "text")
                        put("text", if (res.isSuccess) res.getOrNull()!!.toJsonObject().toString(2) else "Error: ${res.exceptionOrNull()?.message}")
                    })
                }
                else -> {
                    return JSONObject().apply {
                        put("isError", true)
                        put("content", JSONArray().apply {
                            put(JSONObject().apply {
                                put("type", "text")
                                put("text", "Unknown tool: $toolName")
                            })
                        })
                    }
                }
            }
        } catch (e: Exception) {
            return JSONObject().apply {
                put("isError", true)
                put("content", JSONArray().apply {
                    put(JSONObject().apply {
                        put("type", "text")
                        put("text", "Tool execution error: ${e.message}")
                    })
                })
            }
        }

        return JSONObject().apply {
            put("content", content)
        }
    }

    // ==========================================
    // REST API HANDLERS
    // ==========================================

    private suspend fun handleBrowserRest(
        subPath: String,
        httpMethod: String,
        body: String,
        query: String,
        out: OutputStream
    ) {
        val bManager = BrowserSessionManager.instance
        val bodyJson = try { JSONObject(body) } catch (_: Exception) { JSONObject() }

        when (subPath) {
            "tabs" -> {
                sendResponse(out, 200, "application/json", bManager.listTabsJson().toString())
            }
            "open" -> {
                val url = bodyJson.optString("url", "")
                val newTab = bodyJson.optBoolean("new_tab", false)
                val tab = withContext(Dispatchers.Main) {
                    val previous = bManager.getActiveTab()?.id
                    val target = bodyJson.optString("tab_id").ifBlank { null }
                    if (target != null && bManager.tabs.none { it.id == target }) throw IllegalArgumentException("Tab not found: $target")
                    bManager.openUrl(url, tabId = target, newTab = newTab, desktopMode = if (bodyJson.has("desktop")) bodyJson.optBoolean("desktop") else null).also {
                        if (!bodyJson.optBoolean("active", true) && previous != null) bManager.switchTab(previous)
                    }
                }
                sendResponse(out, 200, "application/json", tab.toSummaryJson().toString())
            }
            "update" -> {
                val response = withContext(Dispatchers.Main) {
                    val tab = bManager.tabs.firstOrNull { it.id == bodyJson.optString("tab_id") } ?: throw IllegalArgumentException("Tab not found")
                    if (bodyJson.has("url")) bManager.openUrl(bodyJson.getString("url"), tabId = tab.id)
                    if (bodyJson.optBoolean("active")) bManager.switchTab(tab.id)
                    tab.toSummaryJson()
                }
                sendResponse(out, 200, "application/json", response.toString())
            }
            "zoom" -> {
                withContext(Dispatchers.Main) {
                    val tab = bManager.tabs.firstOrNull { it.id == bodyJson.optString("tab_id") } ?: throw IllegalArgumentException("Tab not found")
                    val view = tab.webView ?: throw IllegalStateException("Tab has no WebView")
                    val current = runCatching { JSONObject(bManager.evaluateJs(tab.id, "JSON.stringify({scale:window.visualViewport?.scale||1})").getOrThrow()).getDouble("scale") }.getOrDefault(1.0)
                    view.zoomBy((bodyJson.optDouble("factor", 1.0) / current).toFloat().coerceIn(0.01f, 100f))
                }
                sendResponse(out, 200, "application/json", "{\"success\":true}")
            }
            "automation" -> {
                val tab = withContext(Dispatchers.Main) {
                    val found = bManager.tabs.firstOrNull { it.id == bodyJson.optString("tab_id") } ?: throw IllegalArgumentException("Tab not found")
                    ai.antigem.ui.browser.BrowserAutomationController.update(found, bodyJson.optString("owner"),
                        if (bodyJson.has("busy")) bodyJson.optBoolean("busy") else null,
                        if (bodyJson.has("locked")) bodyJson.optBoolean("locked") else null)
                    found
                }
                bodyJson.optJSONObject("tap")?.let { tap ->
                    bManager.dispatchTap(tab.id, tap.getDouble("fx").toFloat(), tap.getDouble("fy").toFloat()).getOrThrow()
                }
                sendResponse(out, 200, "application/json", "{\"success\":true}")
            }
            "media/frame", "media/info" -> {
                val file = File(bodyJson.getString("path"))
                require(file.isFile) { "Media file not found" }
                val retriever = android.media.MediaMetadataRetriever()
                val result = try {
                    retriever.setDataSource(file.absolutePath)
                    val duration = retriever.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
                    if (subPath == "media/info") JSONObject().put("duration", duration / 1000.0)
                    else {
                        val atMs = (if (bodyJson.has("at_seconds")) (bodyJson.getDouble("at_seconds") * 1000).toLong() else duration - 50).coerceIn(0, maxOf(0, duration - 1))
                        val bitmap = retriever.getFrameAtTime(atMs * 1000, android.media.MediaMetadataRetriever.OPTION_CLOSEST) ?: throw IllegalStateException("Could not extract video frame")
                        val target = File(file.parentFile, "frame_${file.nameWithoutExtension}_${atMs}.png")
                        try { target.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } } finally { bitmap.recycle() }
                        JSONObject().put("path", target.absolutePath)
                    }
                } finally { retriever.release() }
                sendResponse(out, 200, "application/json", result.toString())
            }
            "screenshot" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val fullPage = bodyJson.optBoolean("full_page", false)
                val quality = bodyJson.optInt("quality", 80)
                val res = bManager.captureScreenshotBase64(tabId, fullPage, quality)
                if (res.isSuccess) {
                    val json = JSONObject().apply {
                        put("success", true)
                        put("image", res.getOrNull())
                    }
                    sendResponse(out, 200, "application/json", json.toString())
                } else {
                    sendResponse(out, 500, "application/json", "{\"error\": \"${res.exceptionOrNull()?.message}\"}")
                }
            }
            "inspect" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val res = bManager.inspectDom(tabId)
                if (res.isSuccess) {
                    sendResponse(out, 200, "application/json", res.getOrNull()!!.toString())
                } else {
                    sendResponse(out, 500, "application/json", "{\"error\": \"${res.exceptionOrNull()?.message}\"}")
                }
            }
            "interact" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val action = bodyJson.optString("action", "")
                val selector = bodyJson.optString("selector").ifBlank { null }
                when (action) {
                    "click" -> {
                        val x = if (bodyJson.has("x")) bodyJson.optDouble("x").toFloat() else null
                        val y = if (bodyJson.has("y")) bodyJson.optDouble("y").toFloat() else null
                        val res = bManager.clickElement(tabId, selector, x, y)
                        sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", "{\"success\": ${res.isSuccess}}")
                    }
                    "type" -> {
                        val text = bodyJson.optString("text", "")
                        val clear = bodyJson.optBoolean("clear_first", false)
                        val res = bManager.typeText(tabId, selector ?: "input", text, clear)
                        sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", "{\"success\": ${res.isSuccess}}")
                    }
                    "scroll" -> {
                        val dx = bodyJson.optInt("dx", 0)
                        val dy = bodyJson.optInt("dy", 0)
                        val res = bManager.scrollPage(tabId, dx, dy, selector)
                        sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", "{\"success\": ${res.isSuccess}}")
                    }
                    else -> {
                        sendResponse(out, 400, "application/json", "{\"error\": \"Invalid action\"}")
                    }
                }
            }
            "logs" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val level = bodyJson.optString("level").ifBlank { null }
                val logs = bManager.getConsoleLogs(tabId, level)
                val netErrors = bManager.getNetworkErrors(tabId)
                val res = JSONObject().apply {
                    put("consoleLogs", JSONArray().apply { logs.forEach { put(it.toJsonObject()) } })
                    put("networkErrors", JSONArray().apply { netErrors.forEach { put(it.toJsonObject()) } })
                }
                sendResponse(out, 200, "application/json", res.toString())
            }
            "eval" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val script = bodyJson.optString("script", "")
                val res = bManager.evaluateJs(tabId, script)
                if (res.isSuccess) {
                    val raw = res.getOrNull().orEmpty()
                    val responseJson = JSONObject().apply {
                        put("success", true)
                        put("result", raw)
                    }
                    sendResponse(out, 200, "application/json", responseJson.toString())
                } else {
                    sendResponse(out, 500, "application/json", JSONObject().apply {
                        put("success", false)
                        put("error", res.exceptionOrNull()?.message ?: "evaluateJs failed")
                    }.toString())
                }
            }
            "tap" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val x = bodyJson.optDouble("x", 0.0).toFloat()
                val y = bodyJson.optDouble("y", 0.0).toFloat()
                val tab = if (tabId.isNullOrBlank()) bManager.getActiveTab() else bManager.tabs.find { it.id == tabId }
                val wv = tab?.webView
                val res = if (wv != null && wv.width > 0 && wv.height > 0) {
                    val fx = if (x > 1f) (x / wv.width).coerceIn(0f, 1f) else x.coerceIn(0f, 1f)
                    val fy = if (y > 1f) (y / wv.height).coerceIn(0f, 1f) else y.coerceIn(0f, 1f)
                    bManager.dispatchTap(tabId, fx, fy)
                } else {
                    bManager.dispatchTap(tabId, x.coerceIn(0f, 1f), y.coerceIn(0f, 1f))
                }
                sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", JSONObject().apply {
                    put("success", res.isSuccess)
                    if (res.isFailure) put("error", res.exceptionOrNull()?.message)
                }.toString())
            }
            "upload" -> {
                // file uploads from the browser; paths were checked before
                val paths = bodyJson.optJSONArray("file_paths")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                val res = bManager.uploadFiles(
                    bodyJson.optString("tab_id").ifBlank { null }, paths, bodyJson.optString("selector").ifBlank { null },
                    fx = if (bodyJson.has("fx")) bodyJson.getDouble("fx").toFloat() else null,
                    fy = if (bodyJson.has("fy")) bodyJson.getDouble("fy").toFloat() else null,
                    method = bodyJson.optString("method").ifBlank { "auto" },
                    timeoutMs = bodyJson.optLong("timeout_ms", 10_000).coerceIn(1_000, 30_000)
                )
                sendResponse(out, if (res.isSuccess) 200 else 400, "application/json",
                    (res.getOrNull()?.put("success", true) ?: JSONObject().put("success", false).put("error", res.exceptionOrNull()?.message)).toString())
            }
            "key" -> {
                val tabId = bodyJson.optString("tab_id").ifBlank { null }
                val key = bodyJson.optString("key", "")
                val keyCode = when (key.uppercase()) {
                    "ENTER", "RETURN" -> KeyEvent.KEYCODE_ENTER
                    "ESCAPE", "ESC" -> KeyEvent.KEYCODE_ESCAPE
                    "BACKSPACE" -> KeyEvent.KEYCODE_DEL
                    "TAB" -> KeyEvent.KEYCODE_TAB
                    "SPACE" -> KeyEvent.KEYCODE_SPACE
                    else -> bodyJson.optInt("code", KeyEvent.KEYCODE_UNKNOWN)
                }
                val res = if (keyCode != KeyEvent.KEYCODE_UNKNOWN) {
                    bManager.dispatchKey(tabId, keyCode)
                } else {
                    Result.failure(Exception("Unknown key: $key"))
                }
                sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", JSONObject().apply {
                    put("success", res.isSuccess)
                    if (res.isFailure) put("error", res.exceptionOrNull()?.message)
                }.toString())
            }
            "close" -> {
                val tabId = bodyJson.optString("tab_id", "")
                val closed = withContext(Dispatchers.Main) { if (tabId.isNotBlank()) bManager.closeTab(tabId) else false }
                sendResponse(out, if (closed) 200 else 404, "application/json", JSONObject().apply {
                    put("success", closed)
                }.toString())
            }
            "cookies" -> {
                val url = bodyJson.optString("url", "")
                if (url.isBlank()) {
                    sendResponse(out, 400, "application/json", "{\"error\": \"url is required\"}")
                } else {
                    val cookieMgr = android.webkit.CookieManager.getInstance()
                    if (httpMethod == "POST" && bodyJson.has("cookie")) {
                        val cookieStr = bodyJson.optString("cookie")
                        cookieMgr.setCookie(url, cookieStr)
                        cookieMgr.flush()
                        sendResponse(out, 200, "application/json", "{\"success\": true}")
                    } else {
                        val cookies = cookieMgr.getCookie(url) ?: ""
                        sendResponse(out, 200, "application/json", JSONObject().apply {
                            put("cookies", cookies)
                        }.toString())
                    }
                }
            }
            else -> {
                sendResponse(out, 404, "application/json", "{\"error\": \"Unknown browser API\"}")
            }
        }
    }

    private suspend fun handleTerminalRest(
        subPath: String,
        httpMethod: String,
        body: String,
        query: String,
        out: OutputStream
    ) {
        val tBridge = LocalTerminalBridge.instance
        val bodyJson = try { JSONObject(body) } catch (_: Exception) { JSONObject() }

        when (subPath) {
            "sessions" -> {
                sendResponse(out, 200, "application/json", tBridge.listSessionsJson().toString())
            }
            "send" -> {
                val sessionId = bodyJson.optString("session_id").ifBlank { null }
                val cmd = bodyJson.optString("command", "")
                val ctrlKey = bodyJson.optString("control_key").ifBlank { null }
                val appendEnter = bodyJson.optBoolean("append_enter", true)

                val res = if (!ctrlKey.isNullOrBlank()) {
                    tBridge.sendControlKey(sessionId, ctrlKey)
                } else {
                    tBridge.sendCommand(sessionId, cmd, appendEnter)
                }
                sendResponse(out, if (res.isSuccess) 200 else 500, "application/json", "{\"success\": ${res.isSuccess}}")
            }
            "read" -> {
                val sessionId = bodyJson.optString("session_id").ifBlank { null }
                val lines = bodyJson.optInt("lines_count", 100)
                val mode = bodyJson.optString("mode", "last_command")
                if (mode == "raw") {
                    val res = tBridge.readTranscript(sessionId, lines)
                    if (res.isSuccess) {
                        val json = JSONObject().apply {
                            put("success", true)
                            put("transcript", res.getOrNull())
                        }
                        sendResponse(out, 200, "application/json", json.toString())
                    } else {
                        sendResponse(out, 500, "application/json", "{\"error\": \"${res.exceptionOrNull()?.message}\"}")
                    }
                } else {
                    val res = tBridge.getLastExecution(sessionId, lines)
                    if (res.isSuccess) {
                        val json = JSONObject().apply {
                            put("success", true)
                            put("execution", res.getOrNull())
                        }
                        sendResponse(out, 200, "application/json", json.toString())
                    } else {
                        sendResponse(out, 500, "application/json", "{\"error\": \"${res.exceptionOrNull()?.message}\"}")
                    }
                }
            }
            "create" -> {
                val workingDir = bodyJson.optString("working_dir").ifBlank { null }
                val forceShell = bodyJson.optString("force_shell").ifBlank { null }
                val res = tBridge.createSession(workingDir, forceShell)
                if (res.isSuccess) {
                    sendResponse(out, 200, "application/json", res.getOrNull()!!.toJsonObject().toString())
                } else {
                    sendResponse(out, 500, "application/json", "{\"error\": \"${res.exceptionOrNull()?.message}\"}")
                }
            }
            else -> {
                sendResponse(out, 404, "application/json", "{\"error\": \"Unknown terminal API\"}")
            }
        }
    }
}
