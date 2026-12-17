package ai.antigem.ui.cloud

import android.content.Context
import android.util.Base64
import android.util.Log
import ai.antigem.data.security.LocalPorts
import okhttp3.Call
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.ArrayDeque
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * A machine as InstaBox reports it: its [id], display [name], lowercased [state], the optional
 * cooldown / run-window fields (ISO-8601 UTC strings, [maxRunMinutes] in minutes), and the hardware
 * spec ([vcpus], [memMiB], [rootDiskGiB], [persistentDiskGiB]) with the [templateId] and whether the
 * persistent disk is [storageSynced], when present.
 */
data class MachineStatus(
    val id: String,
    val name: String,
    val state: String,
    val cooldownUntil: String? = null,
    val runStartedAt: String? = null,
    val maxRunMinutes: Int? = null,
    val vcpus: Int? = null,
    val memMiB: Int? = null,
    val rootDiskGiB: Int? = null,
    val persistentDiskGiB: Int? = null,
    val templateId: String? = null,
    val storageSynced: Boolean? = null
)

/**
 * Where the viewer's WebSocket tunnel goes: an InstaBox machine's VNC port (looked up and resumed
 * through the InstaBox API), or a direct WebSocket URL with its own headers (Colab's authenticated
 * VNC proxy). Either way the local loopback server and the viewer are the same.
 */
sealed class CloudDesktopBackend {
    data class InstaBox(val machine: String, val apiKey: String) : CloudDesktopBackend()
    data class DirectWebSocket(
        val url: String,
        val headers: Map<String, String> = emptyMap()
    ) : CloudDesktopBackend()
}

/** Fails with a fixed message: the caller may show it, so it never carries untrusted text. */
internal class CloudException(message: String) : IOException(message)

/**
 * The native half of Cloud Desktop: a loopback HTTP server for the viewer and a WebSocket tunnel to the machine's
 * VNC port in InstaBox.
 *
 * Security model (loopback is not private on a phone: any app can scan ports, and a website can point a name at
 * 127.0.0.1):
 *  - every path carries a random ticket ([start] returns it once); it is compared in constant time and never logged;
 *  - the Host header must be exactly this server's authority, and a WebSocket upgrade also needs the matching Origin;
 *  - only files under `assets/cloud/` (validated, bounded path segments) and the single `/<ticket>/view` upgrade are
 *    served: no directory listing, no debug endpoint;
 *  - the InstaBox key stays in native memory: it is sent as `X-API-Key` on the upstream TLS WebSocket only, never to
 *    the viewer;
 *  - the ticket lives for [LIFETIME_MS]; closing the server closes its sockets and workers.
 *
 * [start] blocks (machine lookup, a possible resume, the socket bind): call it off the main thread.
 */
class CloudDesktopServer(
    context: Context,
    private val backend: CloudDesktopBackend,
) : Closeable {

    /** The InstaBox callers keep working unchanged; the backend is an [CloudDesktopBackend.InstaBox]. */
    constructor(context: Context, machine: String, apiKey: String) :
        this(context, CloudDesktopBackend.InstaBox(machine, apiKey))

    /** The InstaBox backend, or null for a direct WebSocket. */
    private val instaBox: CloudDesktopBackend.InstaBox?
        get() = backend as? CloudDesktopBackend.InstaBox

    /** The InstaBox API key (empty for a direct WebSocket, which never reaches the InstaBox API). */
    private val apiKey: String
        get() = instaBox?.apiKey.orEmpty()

    /** The InstaBox machine name (empty for a direct WebSocket). */
    private val machine: String
        get() = instaBox?.machine.orEmpty()

    companion object {
        const val TAG = "CloudDesktop"

        const val API_HOST = "api.instabox.sh"
        const val ASSET_DIR = "cloud"
        const val CLOSED_MESSAGE = "The Cloud Desktop server was closed"

        const val TICKET_BYTES = 32
        const val LIFETIME_MS = 30 * 60 * 1000L
        const val RESUME_TIMEOUT_MS = 60_000L
        const val RESUME_POLL_MS = 2_000L

        const val MAX_HEAD = 32 * 1024
        const val MAX_LINE = 8 * 1024
        const val MAX_HEADERS = 64
        const val MAX_TARGET = 1024
        const val MAX_ASSET_BYTES = 8 * 1024 * 1024
        const val MAX_LOCAL_MESSAGE = 16 * 1024 * 1024
        const val MAX_UPSTREAM_MESSAGE = 64 * 1024 * 1024
        const val MAX_PENDING_BYTES = 4 * 1024 * 1024
        const val MAX_UPSTREAM_QUEUE = 4L * 1024 * 1024
        const val SEND_WAIT_MS = 30_000L
        const val WS_OPEN_TIMEOUT_MS = 20_000L
        const val MAX_WORKERS = 64

        const val FRAME_CONTINUATION = 0x0
        const val FRAME_TEXT = 0x1
        const val FRAME_BINARY = 0x2
        const val FRAME_CLOSE = 0x8
        const val FRAME_PING = 0x9
        const val FRAME_PONG = 0xA

        const val WS_GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11"

        val JSON = "application/json".toMediaType()
        val SEGMENT = Regex("[A-Za-z0-9_-][A-Za-z0-9._-]{0,127}")
        val HEADER_NAME = Regex("[a-z0-9!#$%&'*+.^_|~-]+")
        val MACHINE_ID = Regex("[A-Za-z0-9_-]{1,128}")

        val MIME = mapOf(
            "html" to "text/html; charset=utf-8",
            "htm" to "text/html; charset=utf-8",
            "js" to "text/javascript; charset=utf-8",
            "mjs" to "text/javascript; charset=utf-8",
            "css" to "text/css; charset=utf-8",
            "json" to "application/json; charset=utf-8",
            "map" to "application/json; charset=utf-8",
            "txt" to "text/plain; charset=utf-8",
            "svg" to "image/svg+xml",
            "png" to "image/png",
            "jpg" to "image/jpeg",
            "jpeg" to "image/jpeg",
            "gif" to "image/gif",
            "webp" to "image/webp",
            "ico" to "image/x-icon",
            "woff" to "font/woff",
            "woff2" to "font/woff2",
            "ttf" to "font/ttf",
            "otf" to "font/otf",
            "wasm" to "application/wasm",
        )

        val random = SecureRandom()

        /** Short-timeout client for the one-shot status/suspend calls below. */
        private val statusClient = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()

        private fun machineApiUrl(vararg segments: String): HttpUrl = try {
            HttpUrl.Builder()
                .scheme("https")
                .host(API_HOST)
                .addPathSegment("v1")
                .addPathSegment("machines")
                .apply { segments.forEach { addPathSegment(it) } }
                .build()
        } catch (_: IllegalArgumentException) {
            throw CloudException("The machine name is not usable")
        }

        /**
         * The live status of [machine] from InstaBox. Blocks: call it off the main thread.
         * Every failure is a [CloudException] with a fixed message; the API key is never echoed.
         */
        fun fetchMachineStatus(machine: String, apiKey: String): MachineStatus {
            if (machine.isBlank()) throw CloudException("No Cloud Desktop machine")
            if (apiKey.isBlank()) throw CloudException("No InstaBox API key")
            // OkHttp refuses control characters in a header; say so without ever echoing the key
            if (!apiKey.all { it == '\t' || it.code in 0x20..0x7e }) {
                throw CloudException("The InstaBox API key has unsupported characters")
            }
            val request = Request.Builder()
                .url(machineApiUrl(machine.trim()))
                .header("X-API-Key", apiKey)
                .get()
                .build()
            val response = try {
                statusClient.newCall(request).execute()
            } catch (_: IOException) {
                throw CloudException("Could not reach InstaBox")
            }
            response.use {
                if (!it.isSuccessful) throw CloudException("InstaBox answered ${it.code}")
                val text = try {
                    it.body?.string().orEmpty()
                } catch (_: IOException) {
                    throw CloudException("Could not read InstaBox's answer")
                }
                val json = try {
                    JSONObject(text)
                } catch (_: Exception) {
                    throw CloudException("InstaBox returned an unreadable answer")
                }
                val id = json.optString("id").trim()
                if (!MACHINE_ID.matches(id)) throw CloudException("InstaBox returned an invalid machine id")
                val spec = json.optJSONObject("spec")
                val template = json.optJSONObject("template")
                val storage = json.optJSONObject("storage")
                return MachineStatus(
                    id = id,
                    name = json.optString("name"),
                    state = json.optString("state").trim().lowercase(Locale.ROOT),
                    cooldownUntil = json.optString("cooldownUntil").takeIf { it.isNotBlank() },
                    runStartedAt = json.optString("runStartedAt").takeIf { it.isNotBlank() },
                    maxRunMinutes = if (json.has("maxRunMinutes") && !json.isNull("maxRunMinutes")) {
                        json.optInt("maxRunMinutes").takeIf { it > 0 }
                    } else null,
                    vcpus = spec?.optInt("vcpus")?.takeIf { it > 0 },
                    memMiB = spec?.optInt("memMiB")?.takeIf { it > 0 },
                    rootDiskGiB = spec?.optInt("rootDiskGiB")?.takeIf { it > 0 },
                    persistentDiskGiB = spec?.optInt("persistentDiskGiB")?.takeIf { it > 0 },
                    templateId = template?.takeIf { it.has("id") && !it.isNull("id") }
                        ?.optString("id")?.trim()?.takeIf { it.isNotBlank() },
                    storageSynced = storage?.takeIf { it.has("synced") && !it.isNull("synced") }
                        ?.optBoolean("synced")
                )
            }
        }

        /**
         * Suspends (powers off) [machine] in InstaBox, unless it is already suspended. Blocks:
         * call it off the main thread. Every failure is a [CloudException] with a fixed message.
         */
        fun suspendMachine(machine: String, apiKey: String): MachineStatus {
            val status = fetchMachineStatus(machine, apiKey)
            if (status.state == "suspended") return status
            val request = Request.Builder()
                .url(machineApiUrl(status.id, "suspend"))
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .post("{}".toRequestBody(JSON))
                .build()
            val response = try {
                statusClient.newCall(request).execute()
            } catch (_: IOException) {
                throw CloudException("Could not reach InstaBox")
            }
            response.use {
                if (!it.isSuccessful) {
                    throw CloudException("InstaBox could not suspend the machine (HTTP ${it.code})")
                }
            }
            return status.copy(state = "suspended")
        }

        /**
         * Resumes (wakes) a suspended [machine] in InstaBox with one resume request and returns its
         * refreshed status. Blocks: call it off the main thread. Every failure is a [CloudException].
         */
        fun resumeMachine(machine: String, apiKey: String): MachineStatus {
            val status = fetchMachineStatus(machine, apiKey)
            if (status.state == "running") return status
            val request = Request.Builder()
                .url(machineApiUrl(status.id, "resume"))
                .header("X-API-Key", apiKey)
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .post("{}".toRequestBody(JSON))
                .build()
            val response = try {
                statusClient.newCall(request).execute()
            } catch (_: IOException) {
                throw CloudException("Could not reach InstaBox")
            }
            response.use {
                if (!it.isSuccessful) {
                    throw CloudException("InstaBox could not resume the machine (HTTP ${it.code})")
                }
            }
            return runCatching { fetchMachineStatus(machine, apiKey) }.getOrElse { status.copy(state = "starting") }
        }
    }

    private val assets = context.applicationContext.assets
    private val startLock = Any()
    private val bindLock = Any()
    private val closed = AtomicBoolean(false)
    private val sockets: MutableSet<Socket> = Collections.newSetFromMap(ConcurrentHashMap<Socket, Boolean>())
    private val upstreams: MutableSet<WebSocket> = Collections.newSetFromMap(ConcurrentHashMap<WebSocket, Boolean>())
    private val activeCalls: MutableSet<Call> = Collections.newSetFromMap(ConcurrentHashMap<Call, Boolean>())

    private val pool: ExecutorService = Executors.newFixedThreadPool(MAX_WORKERS) { runnable ->
        Thread(runnable, "cloud-desktop-worker").apply { isDaemon = true }
    }

    private val apiClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .writeTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    private val wsClient = OkHttpClient.Builder()
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .pingInterval(20, TimeUnit.SECONDS)
        .build()

    @Volatile private var serverSocket: ServerSocket? = null
    @Volatile private var port = 0
    @Volatile private var ticket = ""
    @Volatile private var url: String? = null
    @Volatile private var expiresAtNanos = Long.MAX_VALUE
    @Volatile private var expiryThread: Thread? = null
    @Volatile private var startThread: Thread? = null
    @Volatile private var machineId = ""

    /**
     * For InstaBox, resolves the machine (resuming a suspended one on this explicit Connect); a
     * direct WebSocket skips the lookup. Either way this binds the loopback server and returns the
     * viewer link `http://127.0.0.1:<port>/<ticket>/index.html`. Blocks: call it off the main thread. [close] may run
     * on any thread while this blocks: it cancels the calls and the polling, and this method then fails.
     */
    fun start(): String = synchronized(startLock) {
        check(!closed.get()) { CLOSED_MESSAGE }
        url?.let { return it }
        when (val current = backend) {
            is CloudDesktopBackend.InstaBox -> {
                require(current.machine.isNotBlank()) { "No Cloud Desktop machine" }
                require(current.apiKey.isNotBlank()) { "No InstaBox API key" }
                // OkHttp refuses control characters in a header; say so without ever echoing the key
                require(current.apiKey.all { it == '\t' || it.code in 0x20..0x7e }) { "The InstaBox API key has unsupported characters" }
            }
            is CloudDesktopBackend.DirectWebSocket -> {
                val target = current.url.trim()
                require(target.isNotEmpty()) { "No desktop address" }
                require(
                    target.startsWith("http://") || target.startsWith("https://") ||
                        target.startsWith("ws://") || target.startsWith("wss://")
                ) { "The desktop address is not usable" }
                // OkHttp refuses control characters in a header; say so without ever echoing a value
                require(current.headers.all { (name, value) ->
                    name.isNotBlank() &&
                        name.none { it == ':' || it.isWhitespace() || it.code < 0x20 || it.code == 0x7f } &&
                        value.all { it == '\t' || it.code in 0x20..0x7e }
                }) { "The desktop headers have unsupported characters" }
            }
        }

        startThread = Thread.currentThread()
        try {
            if (backend is CloudDesktopBackend.InstaBox) {
                val resolved = getMachine(listOf(machine.trim()))
                checkOpen()
                when (resolved.state) {
                    "running" -> Unit
                    "suspended" -> resume(resolved)
                    else -> throw CloudException("The machine is not running; start it in InstaBox first")
                }
                machineId = resolved.id
                checkOpen()
            }

            val server = try {
                ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
            } catch (_: IOException) {
                throw CloudException("The viewer server could not start")
            }
            synchronized(bindLock) {
                // close() may have run between the check above and the bind: never leave the socket behind
                if (closed.get()) {
                    runCatching { server.close() }
                    throw CloudException(CLOSED_MESSAGE)
                }
                serverSocket = server
                port = server.localPort
            }
            LocalPorts.add(port)
            checkOpen()

            ticket = newTicket()
            expiresAtNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(LIFETIME_MS)
            acceptLoop(server)
            startExpiry()
            val link = "http://127.0.0.1:$port/$ticket/index.html"
            synchronized(bindLock) {
                if (closed.get()) throw CloudException(CLOSED_MESSAGE)
                url = link
            }
            Log.i(TAG, "Cloud Desktop viewer started")
            link
        } catch (e: CloudException) {
            close()
            throw e
        } catch (_: Exception) {
            // never hand a caller (or the UI) an exception's raw, possibly remote, text
            val message = if (closed.get()) CLOSED_MESSAGE else "Cloud Desktop could not start"
            close()
            throw CloudException(message)
        } finally {
            if (startThread === Thread.currentThread()) startThread = null
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        // first: a start() blocked on a lookup, resume or poll gets its call cancelled and its thread woken
        activeCalls.toList().forEach { runCatching { it.cancel() } }
        activeCalls.clear()
        startThread?.let { if (it !== Thread.currentThread()) it.interrupt() }
        startThread = null
        synchronized(bindLock) {
            url = null
            serverSocket?.let { runCatching { it.close() } }
            serverSocket = null
        }
        upstreams.toList().forEach { runCatching { it.cancel() } }
        upstreams.clear()
        sockets.toList().forEach { runCatching { it.close() } }
        sockets.clear()
        pool.shutdownNow()
        expiryThread?.let { if (it !== Thread.currentThread()) it.interrupt() }
        expiryThread = null
        runCatching { apiClient.dispatcher.executorService.shutdown() }
        runCatching { apiClient.connectionPool.evictAll() }
        runCatching { wsClient.dispatcher.executorService.shutdown() }
        runCatching { wsClient.connectionPool.evictAll() }
        Log.i(TAG, "Cloud Desktop viewer closed")
    }

    // ---- InstaBox machine API ----

    private data class Machine(val id: String, val name: String, val state: String)

    private fun checkOpen() {
        if (closed.get()) throw CloudException(CLOSED_MESSAGE)
    }

    private fun machineUrl(vararg segments: String): HttpUrl = try {
        HttpUrl.Builder()
            .scheme("https")
            .host(API_HOST)
            .addPathSegment("v1")
            .addPathSegment("machines")
            .apply { segments.forEach { addPathSegment(it) } }
            .build()
    } catch (_: IllegalArgumentException) {
        throw CloudException("The machine name is not usable")
    }

    /** Runs one API call, registered so [close] can cancel it, and maps every failure to a fixed message. */
    private fun <T> withApi(request: Request, block: (Response) -> T): T {
        checkOpen()
        val call = apiClient.newCall(request)
        activeCalls.add(call)
        try {
            if (closed.get()) {
                call.cancel()
                throw CloudException(CLOSED_MESSAGE)
            }
            val response = try {
                call.execute()
            } catch (_: IOException) {
                throw CloudException(if (closed.get()) CLOSED_MESSAGE else "Could not reach InstaBox")
            }
            response.use { return block(it) }
        } finally {
            activeCalls.remove(call)
        }
    }

    private fun getMachine(path: List<String>): Machine {
        val request = Request.Builder()
            .url(machineUrl(*path.toTypedArray()))
            .header("X-API-Key", apiKey)
            .get()
            .build()
        return withApi(request) { response ->
            if (!response.isSuccessful) throw CloudException("InstaBox answered ${response.code}")
            val text = try {
                response.body?.string().orEmpty()
            } catch (_: IOException) {
                throw CloudException(if (closed.get()) CLOSED_MESSAGE else "Could not read InstaBox's answer")
            }
            val json = try {
                JSONObject(text)
            } catch (_: Exception) {
                throw CloudException("InstaBox returned an unreadable answer")
            }
            parseMachine(json)
        }
    }

    private fun parseMachine(json: JSONObject): Machine {
        val id = json.optString("id").trim()
        if (!MACHINE_ID.matches(id)) throw CloudException("InstaBox returned an invalid machine id")
        val name = json.optString("name")
        if (name.isNotEmpty() && name != machine.trim()) throw CloudException("InstaBox returned another machine")
        return Machine(id, name, json.optString("state").trim().lowercase(Locale.ROOT))
    }

    /** Resumes a suspended machine once (idempotency key) and waits for it to run; the desktop itself is assumed. */
    private fun resume(machine: Machine) {
        val request = Request.Builder()
            .url(machineUrl(machine.id, "resume"))
            .header("X-API-Key", apiKey)
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .post("{}".toRequestBody(JSON))
            .build()
        withApi(request) { response ->
            if (!response.isSuccessful) throw CloudException("InstaBox could not start the machine (HTTP ${response.code})")
        }
        val deadline = System.currentTimeMillis() + RESUME_TIMEOUT_MS
        while (true) {
            checkOpen()
            when (getMachine(listOf(machine.id)).state) {
                "running" -> return
                "suspended", "starting", "resuming", "pending" -> Unit
                else -> throw CloudException("The machine could not start; open InstaBox to check it")
            }
            if (System.currentTimeMillis() >= deadline) throw CloudException("The machine did not start in time")
            try {
                Thread.sleep(RESUME_POLL_MS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw CloudException(if (closed.get()) CLOSED_MESSAGE else "Interrupted while starting the machine")
            }
        }
    }

    // ---- loopback server ----

    private fun acceptLoop(server: ServerSocket) {
        thread(name = "cloud-desktop-accept", isDaemon = true) {
            while (!closed.get() && !server.isClosed) {
                val socket = try {
                    server.accept()
                } catch (_: IOException) {
                    break
                }
                try {
                    pool.execute { handle(socket) }
                } catch (_: RejectedExecutionException) {
                    runCatching { socket.close() }
                }
            }
        }
    }

    private fun startExpiry() {
        expiryThread = thread(name = "cloud-desktop-expiry", isDaemon = true) {
            val left = expiresAtNanos - System.nanoTime()
            try {
                Thread.sleep((left / 1_000_000L).coerceAtLeast(0L))
            } catch (_: InterruptedException) {
                return@thread
            }
            if (!closed.get()) close()
        }
    }

    private fun newTicket(): String {
        val bytes = ByteArray(TICKET_BYTES)
        random.nextBytes(bytes)
        return Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
    }

    private fun sameTicket(candidate: String): Boolean = MessageDigest.isEqual(
        candidate.toByteArray(Charsets.ISO_8859_1),
        ticket.toByteArray(Charsets.ISO_8859_1),
    )

    private fun handle(socket: Socket) {
        try {
            track(socket)
            socket.soTimeout = 15_000
            socket.tcpNoDelay = true
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())

            val requestLine = try {
                readLine(input, MAX_LINE) ?: return
            } catch (_: IOException) {
                return
            }
            val parts = requestLine.split(' ')
            if (parts.size != 3) {
                respond(output, 400, "Bad Request")
                return
            }
            val method = parts[0]
            val target = parts[1]
            val version = parts[2]
            if (version != "HTTP/1.1" && version != "HTTP/1.0") {
                respond(output, 400, "Bad Request")
                return
            }
            val headers = try {
                readHeaders(input)
            } catch (_: IOException) {
                respond(output, 400, "Bad Request")
                return
            }

            if (System.nanoTime() - expiresAtNanos >= 0) {
                respond(output, 403, "Forbidden")
                return
            }
            // only this viewer's own authority: a website's name pointing at 127.0.0.1 (DNS rebinding) is refused
            if (headers["host"]?.singleOrNull() != "127.0.0.1:$port") {
                respond(output, 403, "Forbidden")
                return
            }
            if (target.length > MAX_TARGET || !target.startsWith('/') ||
                target.any { it == '?' || it == '#' || it == '%' || it == '\\' || it == '\u0000' }
            ) {
                respond(output, 400, "Bad Request")
                return
            }
            val segments = target.split('/')
            if (segments.first() != "") {
                respond(output, 400, "Bad Request")
                return
            }
            val ticketPart = segments.getOrNull(1)
            if (ticketPart == null || !sameTicket(ticketPart)) {
                respond(output, 403, "Forbidden")
                return
            }
            val rest = segments.drop(2)
            if (rest == listOf("view")) {
                handleView(method, socket, input, output, headers)
            } else {
                handleAsset(method, rest, output)
            }
        } catch (_: Exception) {
            // a request URL carries the ticket: nothing about it is logged
        } finally {
            untrack(socket)
        }
    }

    private fun handleAsset(method: String, rest: List<String>, output: OutputStream) {
        val headOnly = method.equals("HEAD", ignoreCase = true)
        if (!method.equals("GET", ignoreCase = true) && !headOnly) {
            respond(output, 405, "Method Not Allowed", mapOf("Allow" to "GET, HEAD"))
            return
        }
        val path = when {
            rest.isEmpty() -> listOf("index.html")
            rest.last().isEmpty() -> rest.dropLast(1) + "index.html"
            else -> rest
        }
        if (path.size > 12 || path.any { !SEGMENT.matches(it) }) {
            respond(output, 404, "Not Found")
            return
        }
        val name = path.joinToString("/")
        val body = readAsset(name)
        if (body == null) {
            respond(output, 404, "Not Found")
            return
        }
        val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val type = MIME[extension] ?: "application/octet-stream"
        val headers = linkedMapOf(
            "Content-Type" to type,
            "Cache-Control" to "no-store",
            "Referrer-Policy" to "no-referrer",
            "X-Content-Type-Options" to "nosniff",
        )
        if (type.startsWith("text/html")) headers["Content-Security-Policy"] = csp()
        respond(output, 200, "OK", headers, body, headOnly)
    }

    private fun handleView(
        method: String,
        socket: Socket,
        input: InputStream,
        output: OutputStream,
        headers: Map<String, List<String>>,
    ) {
        if (!method.equals("GET", ignoreCase = true)) {
            respond(output, 405, "Method Not Allowed", mapOf("Allow" to "GET"))
            return
        }
        if (closed.get()) return
        if (!isUpgrade(headers)) {
            respond(output, 400, "Bad Request")
            return
        }
        if (headers["origin"]?.singleOrNull() != "http://127.0.0.1:$port") {
            respond(output, 403, "Forbidden")
            return
        }
        if (headers["sec-websocket-version"]?.singleOrNull() != "13") {
            respond(output, 426, "Upgrade Required", mapOf("Sec-WebSocket-Version" to "13"))
            return
        }
        val key = headers["sec-websocket-key"]?.singleOrNull()
        if (key == null || !validKey(key)) {
            respond(output, 400, "Bad Request")
            return
        }
        Bridge(socket, input, output, key).run()
    }

    private fun isUpgrade(headers: Map<String, List<String>>): Boolean {
        fun tokens(name: String): List<String> = headers[name].orEmpty()
            .flatMap { it.split(',') }
            .map { it.trim().lowercase(Locale.ROOT) }
        return "websocket" in tokens("upgrade") && "upgrade" in tokens("connection")
    }

    private fun validKey(key: String): Boolean {
        if (key.length !in 20..32) return false
        return try {
            Base64.decode(key, Base64.DEFAULT).size == 16
        } catch (_: IllegalArgumentException) {
            false
        }
    }

    private fun acceptKey(key: String): String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-1")
            .digest((key.trim() + WS_GUID).toByteArray(Charsets.ISO_8859_1)),
        Base64.NO_WRAP,
    )

    private fun csp(): String =
        "default-src 'self'; script-src 'self' 'unsafe-inline'; style-src 'self' 'unsafe-inline'; " +
            "img-src 'self' data: blob:; font-src 'self' data:; connect-src ws://127.0.0.1:$port; " +
            "worker-src 'self' blob:; frame-ancestors 'none'; base-uri 'none'; form-action 'none'"

    private fun readAsset(name: String): ByteArray? {
        val stream = try {
            assets.open("$ASSET_DIR/$name")
        } catch (_: IOException) {
            return null
        }
        return stream.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_ASSET_BYTES) return null
            }
            out.toByteArray()
        }
    }

    private fun track(socket: Socket) {
        sockets.add(socket)
        if (closed.get()) {
            sockets.remove(socket)
            runCatching { socket.close() }
            throw IOException("The Cloud Desktop server is closed")
        }
    }

    private fun untrack(socket: Socket) {
        sockets.remove(socket)
        runCatching { socket.close() }
    }

    // ---- local WebSocket ----

    private inner class Bridge(
        private val socket: Socket,
        private val input: InputStream,
        private val output: OutputStream,
        private val key: String,
    ) {
        private val writeLock = Any()
        private val pending = ArrayDeque<Pair<Int, ByteArray>>()
        private var pendingBytes = 0
        private var ready = false
        private val closeSent = AtomicBoolean(false)

        fun run() {
            if (closed.get()) return
            val ws = try {
                openUpstream()
            } catch (_: Exception) {
                respond(output, 502, "Bad Gateway")
                return
            }
            upstreams.add(ws)
            // close() may have run while the upgrade was in flight: it must not leave this socket open
            if (closed.get() && upstreams.remove(ws)) {
                runCatching { ws.cancel() }
                return
            }
            try {
                synchronized(writeLock) {
                    output.write(
                        (
                            "HTTP/1.1 101 Switching Protocols\r\n" +
                                "Upgrade: websocket\r\n" +
                                "Connection: Upgrade\r\n" +
                                "Sec-WebSocket-Accept: ${acceptKey(key)}\r\n\r\n"
                            ).toByteArray(Charsets.ISO_8859_1)
                    )
                    output.flush()
                    ready = true
                    while (pending.isNotEmpty()) {
                        val (opcode, data) = pending.removeFirst()
                        pendingBytes -= data.size
                        writeFrameLocked(opcode, data)
                    }
                }
                socket.soTimeout = 0
                readLoop(ws)
            } catch (_: Exception) {
                // the client went away or the tunnel broke: both ends are closed below
            } finally {
                runCatching { ws.close(1000, null) }
                upstreams.remove(ws)
                runCatching { socket.close() }
            }
        }

        private fun openUpstream(): WebSocket {
            val latch = CountDownLatch(1)
            val opened = AtomicReference<WebSocket>()
            val failure = AtomicReference<Throwable>()
            val builder = Request.Builder()
            when (val current = backend) {
                is CloudDesktopBackend.InstaBox ->
                    builder.url(machineUrl(machineId, "vnc")).header("X-API-Key", current.apiKey)
                is CloudDesktopBackend.DirectWebSocket -> {
                    val target = current.url.trim()
                    builder.url(
                        when {
                            target.startsWith("ws://") -> "http://" + target.removePrefix("ws://")
                            target.startsWith("wss://") -> "https://" + target.removePrefix("wss://")
                            else -> target
                        }
                    )
                    current.headers.forEach { (name, value) -> builder.header(name, value) }
                }
            }
            val request = builder.header("User-Agent", "Kirino-Android").build()
            val ws = wsClient.newWebSocket(request, object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    opened.set(webSocket)
                    latch.countDown()
                }

                override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
                    deliver(FRAME_BINARY, bytes.toByteArray())

                override fun onMessage(webSocket: WebSocket, text: String) =
                    deliver(FRAME_TEXT, text.toByteArray(Charsets.UTF_8))

                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(if (code in 1000..4999) code else 1000, null)
                    upstreamGone(code)
                }

                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = upstreamGone(code)

                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    failure.compareAndSet(null, if (response != null) IOException("InstaBox answered HTTP ${response.code}") else t)
                    latch.countDown()
                    upstreamGone(1001)
                }
            })
            try {
                if (!latch.await(WS_OPEN_TIMEOUT_MS, TimeUnit.MILLISECONDS)) {
                    ws.cancel()
                    throw IOException("The desktop did not answer in time")
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                ws.cancel()
                throw IOException("Interrupted while connecting")
            }
            failure.get()?.let {
                ws.cancel()
                throw (it as? IOException ?: IOException("Could not connect to the desktop", it))
            }
            return opened.get() ?: ws
        }

        /** Upstream messages wait here (bounded) until the 101 is written, then go out in order. */
        private fun deliver(opcode: Int, data: ByteArray) {
            if (data.size > MAX_UPSTREAM_MESSAGE) {
                runCatching { socket.close() }
                return
            }
            synchronized(writeLock) {
                if (!ready) {
                    if (pendingBytes + data.size > MAX_PENDING_BYTES) {
                        runCatching { socket.close() }
                        return
                    }
                    pending.addLast(opcode to data)
                    pendingBytes += data.size
                    return
                }
                if (socket.isClosed) return
                try {
                    writeFrameLocked(opcode, data)
                } catch (_: IOException) {
                    runCatching { socket.close() }
                }
            }
        }

        private fun upstreamGone(code: Int) {
            synchronized(writeLock) {
                if (ready && closeSent.compareAndSet(false, true) && !socket.isClosed) {
                    runCatching { writeFrameLocked(FRAME_CLOSE, closePayload(code)) }
                }
            }
            runCatching { socket.close() }
        }

        private fun readLoop(ws: WebSocket) {
            var messageOpcode = -1
            val message = ByteArrayOutputStream()
            while (!closed.get() && !socket.isClosed) {
                val frame = readFrame() ?: break
                when (frame.opcode) {
                    FRAME_CLOSE -> {
                        echoClose(frame.payload)
                        break
                    }
                    FRAME_PING -> synchronized(writeLock) {
                        if (!socket.isClosed) writeFrameLocked(FRAME_PONG, frame.payload)
                    }
                    FRAME_PONG -> Unit
                    FRAME_CONTINUATION -> {
                        if (messageOpcode < 0) throw IOException("Unexpected continuation frame")
                        message.write(frame.payload)
                        if (message.size() > MAX_LOCAL_MESSAGE) throw IOException("Message too large")
                        if (frame.fin) {
                            forward(ws, messageOpcode, message.toByteArray())
                            messageOpcode = -1
                            message.reset()
                        }
                    }
                    FRAME_TEXT, FRAME_BINARY -> {
                        if (messageOpcode >= 0) throw IOException("Interleaved message")
                        if (frame.fin) {
                            forward(ws, frame.opcode, frame.payload)
                        } else {
                            messageOpcode = frame.opcode
                            message.reset()
                            message.write(frame.payload)
                        }
                    }
                    else -> throw IOException("Unknown frame")
                }
            }
        }

        private fun echoClose(payload: ByteArray) {
            if (closeSent.compareAndSet(false, true)) {
                val body = if (payload.size >= 2) payload.take(125).toByteArray() else ByteArray(0)
                synchronized(writeLock) {
                    if (!socket.isClosed) runCatching { writeFrameLocked(FRAME_CLOSE, body) }
                }
            }
            runCatching { socket.close() }
        }

        private fun forward(ws: WebSocket, opcode: Int, data: ByteArray) {
            val deadline = System.currentTimeMillis() + SEND_WAIT_MS
            while (!closed.get() && ws.queueSize() > MAX_UPSTREAM_QUEUE) {
                if (System.currentTimeMillis() >= deadline) throw IOException("The desktop is not keeping up")
                try {
                    Thread.sleep(10)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("Interrupted")
                }
            }
            val sent = if (opcode == FRAME_TEXT) ws.send(String(data, Charsets.UTF_8)) else ws.send(data.toByteString())
            if (!sent) throw IOException("The desktop closed the connection")
        }

        private fun readFrame(): Frame? {
            val first = input.read()
            if (first < 0) return null
            val second = input.read()
            if (second < 0) return null
            val fin = first and 0x80 != 0
            val opcode = first and 0x0f
            val masked = second and 0x80 != 0
            var length = (second and 0x7f).toLong()
            if (length == 126L) {
                length = (readByte().toLong() shl 8) or readByte().toLong()
            } else if (length == 127L) {
                length = 0
                repeat(8) { length = (length shl 8) or readByte().toLong() }
            }
            if (length < 0 || length > MAX_LOCAL_MESSAGE) throw IOException("Frame too large")
            if (!masked) throw IOException("Unmasked client frame")
            if (opcode in 0x8..0xA && (!fin || length > 125)) throw IOException("Bad control frame")
            val mask = readExactly(input, 4)
            val payload = readExactly(input, length.toInt())
            for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            return Frame(fin, opcode, payload)
        }

        private fun readByte(): Int {
            val value = input.read()
            if (value < 0) throw EOFException("Connection closed")
            return value
        }

        private fun writeFrameLocked(opcode: Int, payload: ByteArray) {
            output.write(0x80 or opcode)
            when {
                payload.size < 126 -> output.write(payload.size)
                payload.size <= 0xffff -> {
                    output.write(126)
                    output.write(payload.size shr 8)
                    output.write(payload.size and 0xff)
                }
                else -> {
                    output.write(127)
                    val size = payload.size.toLong()
                    for (i in 7 downTo 0) output.write(((size shr (8 * i)) and 0xff).toInt())
                }
            }
            output.write(payload)
            output.flush()
        }

        private fun closePayload(code: Int): ByteArray {
            val value = if (code in 1000..4999) code else 1001
            return byteArrayOf((value shr 8).toByte(), value.toByte())
        }
    }

    private class Frame(val fin: Boolean, val opcode: Int, val payload: ByteArray)

    // ---- HTTP plumbing ----

    private fun readHeaders(input: InputStream): Map<String, List<String>> {
        val headers = LinkedHashMap<String, MutableList<String>>()
        var total = 0
        var count = 0
        while (true) {
            val line = readLine(input, MAX_LINE) ?: throw EOFException("Connection closed in the headers")
            total += line.length + 2
            if (total > MAX_HEAD) throw IOException("Headers too large")
            if (line.isEmpty()) break
            if (++count > MAX_HEADERS) throw IOException("Too many headers")
            val colon = line.indexOf(':')
            if (colon <= 0) throw IOException("Bad header")
            val name = line.substring(0, colon).trim().lowercase(Locale.ROOT)
            if (!HEADER_NAME.matches(name)) throw IOException("Bad header")
            val value = line.substring(colon + 1).trim()
            if (value.any { it == '\u0000' || it == '\r' || it == '\n' }) throw IOException("Bad header")
            headers.getOrPut(name) { mutableListOf() }.add(value)
        }
        return headers
    }

    private fun readLine(input: InputStream, max: Int): String? {
        val line = StringBuilder()
        while (true) {
            val value = input.read()
            if (value < 0) {
                if (line.isEmpty()) return null
                throw EOFException("Connection closed mid-line")
            }
            if (value == '\n'.code) return line.toString().trimEnd('\r')
            line.append(value.toChar())
            if (line.length > max) throw IOException("Line too long")
        }
    }

    private fun readExactly(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var read = 0
        while (read < size) {
            val count = input.read(out, read, size - read)
            if (count < 0) throw EOFException("Connection closed")
            read += count
        }
        return out
    }

    private fun respond(
        out: OutputStream,
        code: Int,
        reason: String,
        headers: Map<String, String> = emptyMap(),
        body: ByteArray = ByteArray(0),
        headOnly: Boolean = false,
    ) {
        runCatching {
            val head = StringBuilder(256)
            head.append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
            head.append("Content-Length: ").append(body.size).append("\r\n")
            head.append("Connection: close\r\n")
            headers.forEach { (name, value) ->
                head.append(name).append(": ").append(value.replace("\r", "").replace("\n", "")).append("\r\n")
            }
            head.append("\r\n")
            out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
            if (!headOnly) out.write(body)
            out.flush()
        }
    }
}
