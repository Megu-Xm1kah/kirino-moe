package ai.antigem.ui.browser.mcp

import ai.antigem.i18n.L
import ai.antigem.ui.browser.BrowserIdentity
import ai.antigem.ui.browser.BrowserSessionManager
import ai.antigem.ui.browser.BrowserTabSession
import android.content.Context
import android.graphics.Bitmap
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.concurrent.thread
import kotlin.math.roundToInt

/** WebSocket framing for AntiGem's DevTools endpoint: whole messages in, single frames out. */
internal object Ws {
    class Message(val opcode: Int, val data: ByteArray)

    private val random = SecureRandom()

    fun readExactly(input: InputStream, size: Int): ByteArray {
        val out = ByteArray(size)
        var read = 0
        while (read < size) {
            val n = input.read(out, read, size - read)
            if (n < 0) throw EOFException("connection closed")
            read += n
        }
        return out
    }

    /** The HTTP head up to the blank line (ISO-8859-1), or null when the connection closed before it. */
    fun readHead(input: InputStream): String? {
        val buf = ByteArrayOutputStream()
        var matched = 0
        while (true) {
            val b = input.read()
            if (b < 0) return if (buf.size() == 0) null else throw EOFException("connection closed in the head")
            buf.write(b)
            matched = when {
                (matched == 0 || matched == 2) && b == '\r'.code -> matched + 1
                (matched == 1 || matched == 3) && b == '\n'.code -> matched + 1
                b == '\r'.code -> 1
                else -> 0
            }
            if (matched == 4) return buf.toString("ISO-8859-1")
            if (buf.size() > 64 * 1024) throw IOException("head too large")
        }
    }

    /** One whole message (fragments joined, masks removed); pings are answered through [pong]. Null when the peer closed. */
    fun read(input: InputStream, max: Long, pong: (ByteArray) -> Unit): Message? {
        var opcode = -1
        val buf = ByteArrayOutputStream()
        while (true) {
            val b0 = input.read()
            if (b0 < 0) return null
            val b1 = input.read()
            if (b1 < 0) return null
            var length = (b1 and 0x7f).toLong()
            if (length == 126L) {
                val ext = readExactly(input, 2)
                length = ((ext[0].toInt() and 0xff) shl 8 or (ext[1].toInt() and 0xff)).toLong()
            } else if (length == 127L) {
                val ext = readExactly(input, 8)
                length = 0
                for (b in ext) length = (length shl 8) or (b.toLong() and 0xff)
            }
            if (length < 0 || length + buf.size() > max) throw IOException("DevTools message too large ($length bytes)")
            val mask = if (b1 and 0x80 != 0) readExactly(input, 4) else null
            val payload = readExactly(input, length.toInt())
            if (mask != null) for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i and 3].toInt()).toByte()
            when (val op = b0 and 0x0f) {
                0x8 -> return null
                0x9 -> { pong(payload); continue }
                0xA -> continue
                0x0 -> buf.write(payload)
                else -> { opcode = op; buf.reset(); buf.write(payload) }
            }
            if (b0 and 0x80 != 0 && opcode >= 0) return Message(opcode, buf.toByteArray())
        }
    }

    /** The header of one final frame of [length] bytes; [mask] (client side) is added after it. */
    fun header(opcode: Int, length: Int, mask: ByteArray?): ByteArray {
        val out = ByteArrayOutputStream(14)
        out.write(0x80 or opcode)
        val m = if (mask != null) 0x80 else 0
        when {
            length < 126 -> out.write(m or length)
            length <= 0xffff -> { out.write(m or 126); out.write(length shr 8); out.write(length and 0xff) }
            else -> { out.write(m or 127); for (i in 7 downTo 0) out.write(((length.toLong() shr (8 * i)) and 0xff).toInt()) }
        }
        if (mask != null) out.write(mask)
        return out.toByteArray()
    }

    /** Writes one client-side (masked) frame. */
    fun writeMasked(out: OutputStream, opcode: Int, payload: ByteArray) {
        val mask = ByteArray(4).also { random.nextBytes(it) }
        val data = ByteArray(payload.size) { i -> (payload[i].toInt() xor mask[i and 3].toInt()).toByte() }
        out.write(header(opcode, data.size, mask))
        out.write(data)
        out.flush()
    }

    fun acceptKey(key: String): String = Base64.encodeToString(
        MessageDigest.getInstance("SHA-1").digest((key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray(Charsets.ISO_8859_1)),
        Base64.NO_WRAP
    )

    fun newId(): String {
        val bytes = ByteArray(16).also { random.nextBytes(it) }
        return bytes.joinToString("") { "%02X".format(it.toInt() and 0xff) }
    }
}

/** A WebSocket from AntiGem to one of the WebView's DevTools sockets (a page, or the browser), with its own reader thread. */
internal class UpstreamSocket private constructor(private val socket: LocalSocket, val path: String) {
    private val input = BufferedInputStream(socket.inputStream, 64 * 1024)
    private val output = socket.outputStream
    private val writeLock = Any()
    @Volatile var closed = false
        private set

    companion object {
        fun connect(path: String): UpstreamSocket {
            val socket = LocalSocket()
            try {
                socket.connect(LocalSocketAddress(CdpSession.socketName(), LocalSocketAddress.Namespace.ABSTRACT))
                socket.soTimeout = 10_000
                val key = Base64.encodeToString(ByteArray(16).also { SecureRandom().nextBytes(it) }, Base64.NO_WRAP)
                socket.outputStream.write(
                    ("GET $path HTTP/1.1\r\nHost: localhost\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n" +
                        "Sec-WebSocket-Key: $key\r\nSec-WebSocket-Version: 13\r\n\r\n").toByteArray(Charsets.ISO_8859_1)
                )
                socket.outputStream.flush()
                val conn = UpstreamSocket(socket, path)
                val head = Ws.readHead(conn.input) ?: throw EOFException("DevTools closed the connection")
                if (!head.startsWith("HTTP/1.1 101") || !head.contains("Sec-WebSocket-Accept: ${Ws.acceptKey(key)}", ignoreCase = true)) {
                    throw IOException("DevTools refused $path: ${head.lineSequence().first()}")
                }
                socket.soTimeout = 0
                return conn
            } catch (e: Exception) {
                runCatching { socket.close() }
                throw e
            }
        }
    }

    /** Reads messages on a thread of its own until the socket ends, then calls [onEnd] once. */
    fun start(name: String, onMessage: (ByteArray) -> Unit, onEnd: () -> Unit) {
        thread(name = name, isDaemon = true) {
            try {
                while (!closed) {
                    val m = Ws.read(input, 256L shl 20) { runCatching { synchronized(writeLock) { Ws.writeMasked(output, 0xA, it) } } } ?: break
                    if (m.opcode == 1) onMessage(m.data)
                }
            } catch (_: IOException) {
            } catch (e: Exception) {
                Log.w("UpstreamSocket", "$path ended: ${e.message}")
            } finally {
                close()
                onEnd()
            }
        }
    }

    fun send(text: ByteArray) = synchronized(writeLock) { Ws.writeMasked(output, 0x1, text) }

    fun close() {
        if (closed) return
        closed = true
        runCatching { socket.shutdownInput() }
        runCatching { socket.close() }
    }
}

/** The browser tabs AntiGem's DevTools endpoint shows, and what it does to them. */
/** Round both edges once, allowing subpixel noise but never clipping a requested pixel. */
internal fun captureSpan(start: Double, extent: Double, ratio: Double, limit: Int): IntRange {
    val first = (start * ratio).roundToInt()
    val end = ((start + extent) * ratio).roundToInt()
    require(first >= 0 && end <= limit && end > first && ratio.isFinite() && ratio > 0) {
        "Requested clip is empty or extends outside the captured bitmap"
    }
    return first until end
}

internal fun screenshotEligible(
    expected: Long, actual: Long, sameTarget: Boolean, restricted: Boolean
) = expected == actual && sameTarget && !restricted

internal fun requireCompleteScreenshot(truncated: Boolean) {
    check(!truncated) { "Full-page screenshot exceeds the capture limit. Request a viewport screenshot." }
}

/** Snapshot synchronously, before dispatching work to a connection coroutine. */
internal class ScreenshotRequest(val tab: BrowserTabSession) {
    private val generation = tab.navGeneration.get()
    private val view = tab.webView
    private val url = tab.url
    private val restricted = BrowserIdentity.isGoogleSignInUrl(url)

    fun bound() = screenshotEligible(generation, tab.navGeneration.get(),
        view != null && tab.webView === view && tab.url == url,
        restricted || BrowserIdentity.isGoogleSignInUrl(tab.url))

    // WebView.url may already reflect a redirect before the tab model does.
    fun current() = bound() && BrowserSessionManager.instance.getTab(tab.id) === tab &&
        !BrowserIdentity.isGoogleSignInUrl(view?.url)

    suspend fun validate() = withContext(Dispatchers.Main.immediate) {
        check(current()) { "Screenshot target changed or is restricted" }
    }
}

internal object CdpTabs {
    private val manager get() = BrowserSessionManager.instance

    /** Tabs with a live WebView that DevTools may see (never a Google sign-in page). */
    suspend fun liveTabs(): List<BrowserTabSession> = withContext(Dispatchers.Main) {
        manager.tabs.filter { it.webView != null && !BrowserIdentity.isGoogleSignInUrl(it.url) }
    }

    /**
     * The DevTools target id of [tab]'s WebView: the browser MCP's connection when it has one, else the page whose
     * window.__antigemTabId (set here through the WebView) names the tab. [known] ids belong to other tabs already.
     */
    suspend fun targetId(tab: BrowserTabSession, known: Set<String>): String? {
        BrowserCdp.targetIdOf(tab.id)?.let { return it }
        repeat(2) {
            manager.evaluateJs(tab.id, "window.__antigemTabId=${JSONObject.quote(tab.id)};true").getOrElse { return null }
            val url = withContext(Dispatchers.Main) { tab.webView?.url.orEmpty() }
            val found = withContext(Dispatchers.IO) {
                val list = runCatching { CdpSession.listTargets() }.getOrNull() ?: return@withContext null
                val pages = (0 until list.length()).mapNotNull { list.optJSONObject(it) }
                    .filter { it.optString("type") == "page" && it.optString("id") !in known && !BrowserIdentity.isGoogleSignInUrl(it.optString("url")) }
                    .sortedBy { if (it.optString("url") == url) 0 else 1 }
                for (page in pages) {
                    val id = page.optString("id")
                    val session = runCatching { CdpSession.open(id) }.getOrNull() ?: continue
                    try {
                        val marker = runCatching {
                            session.send("Runtime.evaluate", JSONObject().put("expression", "window.__antigemTabId").put("returnByValue", true), 3000)
                                .optJSONObject("result")?.optString("value")
                        }.getOrNull()
                        if (marker == tab.id) return@withContext id
                    } finally {
                        session.close()
                    }
                }
                null
            }
            if (found != null) return found
            delay(300)
        }
        return null
    }

    /** A new tab with its WebView made at once, showing about:blank; [activate] puts it in front. */
    suspend fun create(context: Context, activate: Boolean): BrowserTabSession {
        val tab = withContext(Dispatchers.Main) {
            manager.addNewTab(url = "", activate = activate).also { tab ->
                manager.ensureWebViewAttached(context, tab, isDark = true)
                manager.loadUrlInTab(tab, "about:blank", context)
            }
        }
        manager.waitForPageLoad(tab.id, 5_000)
        return tab
    }

    suspend fun navigate(context: Context, tab: BrowserTabSession, url: String) = withContext(Dispatchers.Main) {
        manager.loadUrlInTab(tab, BrowserSessionManager.formatUrl(url), context)
    }

    suspend fun close(tab: BrowserTabSession) = withContext(Dispatchers.Main) { manager.closeTab(tab.id) }

    suspend fun activate(tab: BrowserTabSession) = withContext(Dispatchers.Main) { manager.switchTab(tab.id) }

    /**
     * What Page.captureScreenshot returns, drawn by the WebView itself: DevTools only draws a tab that is on screen.
     * Clip coordinates are document CSS pixels, even for a scrolled viewport.
     */
    suspend fun draw(request: ScreenshotRequest, params: JSONObject): String {
        request.validate()
        val tab = request.tab
        val clip = params.optJSONObject("clip")
        val fullPage = params.optBoolean("captureBeyondViewport", false)
        suspend fun readMetrics(): JSONArray? = withContext(Dispatchers.Main.immediate) {
            request.validate()
            if (clip == null) return@withContext null
            val raw = manager.evaluateJs(tab.id,
                "JSON.stringify(window.visualViewport ? [visualViewport.width,visualViewport.pageLeft,visualViewport.pageTop,visualViewport.height] : [innerWidth,scrollX,scrollY,innerHeight])",
                request::current
            ).getOrThrow()
            JSONArray(if (raw.startsWith("\"")) JSONArray("[$raw]").getString(0) else raw)
        }
        val metrics = readMetrics()
        var truncated = false
        val bitmap = manager.captureScreenshot(tab.id, fullPage, 100, allowed = request::current) {
            truncated = true
        }.getOrThrow()
        var shot = bitmap
        try {
            requireCompleteScreenshot(truncated)
            check(metrics?.toString() == readMetrics()?.toString()) { "Viewport changed during screenshot" }
            return withContext(Dispatchers.Default) {
                request.validate()
                if (clip != null && metrics != null) {
                    val ratio = bitmap.width / metrics.getDouble(0)
                    val x = clip.getDouble("x") - (if (fullPage) 0.0 else metrics.getDouble(1))
                    val y = clip.getDouble("y") - (if (fullPage) 0.0 else metrics.getDouble(2))
                    val horizontal = captureSpan(x, clip.getDouble("width"), ratio, bitmap.width)
                    val vertical = captureSpan(y, clip.getDouble("height"), ratio, bitmap.height)
                    shot = Bitmap.createBitmap(bitmap, horizontal.first, vertical.first, horizontal.count(), vertical.count())
                    val scale = clip.optDouble("scale", 1.0)
                    require(scale.isFinite() && scale > 0)
                    val w = (shot.width * scale).roundToInt().coerceAtLeast(1)
                    val h = (shot.height * scale).roundToInt().coerceAtLeast(1)
                    require(w.toLong() * h <= 16_000_000) { "Scaled clip too large" }
                    if (w != shot.width || h != shot.height) {
                        val scaled = Bitmap.createScaledBitmap(shot, w, h, true)
                        if (shot !== bitmap) shot.recycle()
                        shot = scaled
                    }
                }
                val out = ByteArrayOutputStream()
                when (params.optString("format", "png")) {
                    "jpeg" -> shot.compress(Bitmap.CompressFormat.JPEG, params.optInt("quality", 80).coerceIn(0, 100), out)
                    "webp" -> @Suppress("DEPRECATION") shot.compress(Bitmap.CompressFormat.WEBP, params.optInt("quality", 80).coerceIn(0, 100), out)
                    else -> shot.compress(Bitmap.CompressFormat.PNG, 100, out)
                }
                Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            }
        } finally {
            if (shot !== bitmap) shot.recycle()
            bitmap.recycle()
        }
    }
}

/**
 * The browser-wide DevTools socket of AntiGem's endpoint (ws://127.0.0.1:PORT/<token>/devtools/browser): what Playwright's
 * connectOverCDP and puppeteer.connect attach to.
 *
 * The WebView has a browser socket of its own, but it shows every WebView of the app (chat, mini apps, Google sign-in)
 * and pauses new pages for a debugger that may never let them go. So this one is served here, in flat-session mode, and
 * shows only the browser's tabs:
 * - Targets are the tabs with a live WebView: a "page" target (the WebView's own target id) and, as Chrome has, a "tab"
 *   target above it (the tab's id). Discovery, auto-attach (with filters), attach/detach, createTarget (a new tab),
 *   closeTarget and activateTarget are done here; browser contexts are refused (WebView has one profile).
 * - Messages for a page session go to that tab's own page socket (sessionId removed) and its answers and events come
 *   back with it. Sessions a page opens itself (workers) keep their ids and are routed to the same socket.
 * - Page.captureScreenshot uses the same validated drawing path for visible and hidden tabs.
 * - Browser.getVersion is answered here; the Storage quota query, SystemInfo.* and a few Browser.* commands go to
 *   the WebView's browser socket, which is never asked for targets (cookie Storage calls are refused: the jar is
 *   every account's, not only the browser's tabs).
 * Nothing of this runs until a client connects, and all of it stops when the client leaves.
 */
internal class CdpBrowserMux(
    private val context: Context,
    private val client: java.net.Socket,
    private val clientIn: InputStream,
    private val clientOut: OutputStream,
    /** The WebView's /json/version. */
    private val version: () -> JSONObject,
    private val onActivity: (String) -> Unit
) {
    companion object {
        private const val TAG = "CdpBrowserMux"
        const val DEFAULT_CONTEXT = "ANTIGEM-DEFAULT-CONTEXT"
        private const val MAX_MESSAGE = 256L shl 20
        private const val WATCH_MS = 500L
        private const val NO_CONTEXTS = "Kirino's browser has one profile, so separate browser contexts (incognito) are not " +
            "available. Use the default context: browser.contexts()[0] in Playwright, the browser itself in Puppeteer."
        /** Browser-level commands the WebView's own browser socket answers. */
        private val FORWARD = setOf(
            "Browser.setDownloadBehavior", "Browser.cancelDownload", "Browser.grantPermissions", "Browser.resetPermissions",
            "Browser.setPermission", "Browser.getHistograms", "Browser.getHistogram"
        )
        private val REFUSED = setOf(
            "Browser.crash", "Browser.crashGpuProcess", "Browser.executeBrowserCommand", "Target.exposeDevToolsProtocol",
            "Target.setRemoteLocations", "Target.sendMessageToTarget", "Target.attachToBrowserTarget", "Target.autoAttachRelated"
        )
        /**
         * Storage.* a browser client may use: only the quota query. Storage.getCookies would return the WebView's
         * whole cookie jar (every signed-in account, not just this browser's tabs), and setCookies/clearCookies
         * would change it for every account.
         */
        private val STORAGE_ALLOWED = setOf("Storage.getUsageAndQuota")

        private val live = CopyOnWriteArraySet<CdpBrowserMux>()

        fun isAttached(tabId: String) = live.any { it.hasTab(tabId) }

        /** Closes every page session on [tabId] (a Google sign-in page is about to load in it). */
        fun releaseTab(tabId: String) = live.forEach { it.dropTab(tabId) }

        /** A blank tab is "about:blank" to DevTools clients, as in Chrome (Puppeteer waits for a URL before using a new page). */
        private fun urlOf(tab: BrowserTabSession) = tab.url.ifBlank { "about:blank" }

        private val SESSION_SUFFIX = Regex(",\"sessionId\":\"([0-9A-Za-z_-]{6,80})\"\\}$")
    }

    private class Target(val tab: BrowserTabSession, val pageId: String, val tabTargetId: String) {
        @Volatile var url: String = urlOf(tab)
        @Volatile var title: String = tab.title
    }

    private abstract class Session(val id: String, val target: Target, val parent: String?)

    /** A session on a "tab" target: it only opens its page as a child session (Puppeteer works this way). */
    private class TabSession(id: String, target: Target) : Session(id, target, null) {
        @Volatile var child: String? = null
    }

    private class PageSession(id: String, target: Target, parent: String?, val socket: UpstreamSocket) :
        Session(id, target, parent)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val ops = Channel<suspend () -> Unit>(Channel.UNLIMITED)
    private val writeLock = Any()
    @Volatile private var closed = false

    // Touched only by the ops loop (one at a time), read by the client and page threads to route messages
    private val targets = ConcurrentHashMap<String, Target>()
    private val sessions = ConcurrentHashMap<String, Session>()
    private val childRoutes = ConcurrentHashMap<String, PageSession>()
    private val autoAttached = HashSet<String>()
    private val browserTargetId = java.util.UUID.randomUUID().toString()
    private var discover = false
    private var discoverFilter: JSONArray? = null
    private var autoAttach = false
    private var autoFilter: JSONArray? = null
    private var watcher: Job? = null
    @Volatile private var refreshQueued = false
    @Volatile private var upstream: UpstreamSocket? = null

    /** Serves the client until it leaves; runs on the endpoint's connection thread. */
    fun run() {
        live.add(this)
        scope.launch {
            for (op in ops) {
                try {
                    op()
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "browser command failed: ${e.message}", e)
                }
            }
        }
        try {
            while (!closed) {
                val m = Ws.read(clientIn, MAX_MESSAGE) { payload -> runCatching { write(0xA, payload) } } ?: break
                if (m.opcode == 1) onClient(String(m.data, Charsets.UTF_8))
            }
        } catch (_: IOException) {
        } catch (e: Exception) {
            Log.w(TAG, "client connection failed: ${e.message}")
        } finally {
            shutdown()
        }
    }

    fun shutdown() {
        if (closed) return
        closed = true
        live.remove(this)
        sessions.values.forEach { (it as? PageSession)?.socket?.close() }
        sessions.clear()
        childRoutes.clear()
        upstream?.close()
        ops.close()
        scope.cancel()
        runCatching { client.close() }
    }

    private fun hasTab(tabId: String) = sessions.values.any { it is PageSession && it.target.tab.id == tabId && !it.socket.closed }

    private fun dropTab(tabId: String) {
        sessions.values.forEach { if (it is PageSession && it.target.tab.id == tabId) it.socket.close() }
    }

    private fun post(op: suspend () -> Unit) {
        if (!closed) ops.trySend(op)
    }

    // ---------------- writing to the client ----------------

    private fun write(opcode: Int, payload: ByteArray) = synchronized(writeLock) {
        clientOut.write(Ws.header(opcode, payload.size, null))
        clientOut.write(payload)
        clientOut.flush()
    }

    private fun send(message: JSONObject) {
        if (closed) return
        try {
            write(0x1, message.toString().toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
            shutdown()
        }
    }

    private fun reply(id: Any?, result: JSONObject, sessionId: String? = null) {
        if (id == null) return
        send(JSONObject().put("id", id).put("result", result).apply { if (sessionId != null) put("sessionId", sessionId) })
    }

    private fun replyError(id: Any?, code: Int, message: String, sessionId: String? = null) {
        if (id == null) return
        send(JSONObject().put("id", id).put("error", JSONObject().put("code", code).put("message", message))
            .apply { if (sessionId != null) put("sessionId", sessionId) })
    }

    private fun event(method: String, params: JSONObject, sessionId: String? = null) =
        send(JSONObject().put("method", method).put("params", params).apply { if (sessionId != null) put("sessionId", sessionId) })

    /** A page socket's message to the client: its own messages get the page's sessionId, its child sessions' pass as they are. */
    private fun fromPage(session: PageSession, data: ByteArray) {
        if (closed) return
        val tail = String(data, maxOf(0, data.size - 100), minOf(100, data.size), Charsets.ISO_8859_1)
        val child = SESSION_SUFFIX.find(tail)?.groupValues?.get(1)
        val head = String(data, 0, minOf(48, data.size), Charsets.ISO_8859_1)
        if (head.startsWith("{\"method\":\"Target.attachedToTarget\"") || head.startsWith("{\"method\":\"Target.detachedFromTarget\"")) {
            // Sessions the page opens itself (workers, frames): route their messages to this page socket
            runCatching {
                val params = JSONObject(String(data, Charsets.UTF_8)).optJSONObject("params")
                val sid = params?.optString("sessionId").orEmpty()
                if (sid.isNotEmpty()) {
                    if (head.contains("attachedTo")) childRoutes[sid] = session else childRoutes.remove(sid)
                }
            }
        }
        try {
            if (child != null || data.isEmpty() || data.last() != '}'.code.toByte()) {
                write(0x1, data)
            } else {
                val suffix = ",\"sessionId\":\"${session.id}\"}".toByteArray(Charsets.ISO_8859_1)
                synchronized(writeLock) {
                    clientOut.write(Ws.header(0x1, data.size - 1 + suffix.size, null))
                    clientOut.write(data, 0, data.size - 1)
                    clientOut.write(suffix)
                    clientOut.flush()
                }
            }
        } catch (_: IOException) {
            shutdown()
        }
    }

    // ---------------- messages from the client ----------------

    private fun onClient(text: String) {
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id: Any? = if (msg.has("id")) msg.opt("id") else null
        val method = msg.optString("method")
        val sid = msg.optString("sessionId").takeIf { it.isNotEmpty() }
        if (sid == null) {
            post { browserCommand(msg, id, method) }
            return
        }
        when (val s = sessions[sid]) {
            is PageSession -> pageCommand(s, msg, id, method)
            is TabSession -> post { tabCommand(s, msg, id, method) }
            else -> {
                val route = childRoutes[sid]
                if (route != null && !route.socket.closed) {
                    runCatching { route.socket.send(text.toByteArray(Charsets.UTF_8)) }
                } else {
                    replyError(id, -32001, "Session with given id not found.", sid)
                }
            }
        }
    }

    private fun pageCommand(s: PageSession, msg: JSONObject, id: Any?, method: String) {
        if (BrowserIdentity.isGoogleSignInUrl(s.target.tab.url)) {
            // never keep DevTools on a Google sign-in page
            replyError(id, -32000, "This tab is on a Google sign-in page: DevTools stay away from it until it leaves.", s.id)
            s.socket.close()
            return
        }
        msg.remove("sessionId")
        val requestId = (id as? Number)?.toInt()
        if (method == "Page.captureScreenshot" && requestId != null) {
            val params = msg.optJSONObject("params") ?: JSONObject()
            val request = ScreenshotRequest(s.target.tab)
            onActivity(L.browser.cdp.screenshotOfValue(s.target.url.ifBlank { s.target.title }))
            scope.launch { answerWithDrawing(s, requestId, params, request) }
            return
        }
        try {
            s.socket.send(msg.toString().toByteArray(Charsets.UTF_8))
        } catch (_: IOException) {
            replyError(id, -32001, "Session with given id not found.", s.id)
        }
    }

    private suspend fun answerWithDrawing(s: PageSession, id: Int, params: JSONObject, request: ScreenshotRequest) {
        try {
            val data = CdpTabs.draw(request, params)
            val bytes = JSONObject().put("id", id).put("result", JSONObject().put("data", data))
                .put("sessionId", s.id).toString().toByteArray(Charsets.UTF_8)
            request.validate()
            synchronized(writeLock) {
                check(!closed && sessions[s.id] === s && request.bound()) { "Screenshot target changed" }
                write(0x1, bytes)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (_: IOException) {
            shutdown()
        } catch (e: Exception) {
            replyError(id, -32000, "Could not draw the tab: ${e.message}", s.id)
        }
    }

    private suspend fun tabCommand(s: TabSession, msg: JSONObject, id: Any?, method: String) {
        val p = msg.optJSONObject("params") ?: JSONObject()
        when (method) {
            "Target.setAutoAttach" -> {
                if (!p.optBoolean("flatten")) return replyError(id, -32000, "Only flatten mode (flatten: true) is supported.", s.id)
                if (p.optBoolean("autoAttach") && allows(p.optJSONArray("filter"), "page") && s.child == null && sessions[s.id] === s) {
                    attachPage(s.target, s)
                }
                reply(id, JSONObject(), s.id)
            }
            "Runtime.runIfWaitingForDebugger" -> reply(id, JSONObject(), s.id)
            "Target.getTargetInfo" -> reply(id, JSONObject().put("targetInfo", tabInfo(s.target)), s.id)
            else -> replyError(id, -32601, "'$method' wasn't found", s.id)
        }
    }

    private suspend fun browserCommand(msg: JSONObject, id: Any?, method: String) {
        val p = msg.optJSONObject("params") ?: JSONObject()
        when (method) {
            "Browser.getVersion" -> {
                val v = runCatching { version() }.getOrElse { JSONObject() }
                reply(id, JSONObject()
                    .put("protocolVersion", v.optString("Protocol-Version", "1.3"))
                    .put("product", v.optString("Browser", "Chrome"))
                    .put("revision", v.optString("WebKit-Version").substringAfter('(', "").substringBefore(')'))
                    .put("userAgent", v.optString("User-Agent"))
                    .put("jsVersion", v.optString("V8-Version")))
            }
            "Browser.close" -> {
                // Leaves AntiGem's browser as it is: only this connection ends
                reply(id, JSONObject())
                shutdown()
            }
            "Target.getBrowserContexts" -> reply(id, JSONObject().put("browserContextIds", JSONArray()).put("defaultBrowserContextId", DEFAULT_CONTEXT))
            "Target.createBrowserContext", "Target.disposeBrowserContext" -> replyError(id, -32000, NO_CONTEXTS)
            "Target.setDiscoverTargets" -> {
                refresh()
                discover = p.optBoolean("discover")
                discoverFilter = p.optJSONArray("filter")
                if (discover) {
                    if (allows(discoverFilter, "browser")) event("Target.targetCreated", JSONObject().put("targetInfo", browserInfo()))
                    targets.values.forEach { created(it) }
                }
                reply(id, JSONObject())
                watch()
            }
            "Target.setAutoAttach" -> {
                if (!p.optBoolean("flatten")) return replyError(id, -32000, "Only flatten mode (flatten: true) is supported, as Playwright and Puppeteer use.")
                refresh()
                autoAttach = p.optBoolean("autoAttach")
                autoFilter = p.optJSONArray("filter")
                if (autoAttach) targets.values.toList().forEach { autoAttachTo(it) }
                reply(id, JSONObject())
                watch()
            }
            "Target.getTargets" -> {
                refresh()
                val filter = p.optJSONArray("filter")
                val infos = JSONArray()
                if (allows(filter, "browser")) infos.put(browserInfo())
                targets.values.forEach { t ->
                    if (allows(filter, "tab")) infos.put(tabInfo(t))
                    if (allows(filter, "page")) infos.put(pageInfo(t))
                }
                reply(id, JSONObject().put("targetInfos", infos))
            }
            "Target.getTargetInfo" -> {
                val tid = p.optString("targetId")
                if (tid.isEmpty() || tid == browserTargetId) return reply(id, JSONObject().put("targetInfo", browserInfo()))
                refresh()
                val page = targets[tid]
                val tab = targets.values.firstOrNull { it.tabTargetId == tid }
                when {
                    page != null -> reply(id, JSONObject().put("targetInfo", pageInfo(page)))
                    tab != null -> reply(id, JSONObject().put("targetInfo", tabInfo(tab)))
                    else -> replyError(id, -32602, "No target with given id found")
                }
            }
            "Target.attachToTarget" -> {
                if (!p.optBoolean("flatten")) return replyError(id, -32000, "Only flatten mode (flatten: true) is supported.")
                val tid = p.optString("targetId")
                if (targets[tid] == null && targets.values.none { it.tabTargetId == tid }) refresh()
                val page = targets[tid]
                val tab = targets.values.firstOrNull { it.tabTargetId == tid }
                val sid = when {
                    page != null -> attachPage(page, null)?.id
                        ?: return replyError(id, -32000, "Could not attach to the tab: its page did not accept DevTools.")
                    tab != null -> attachTab(tab).id
                    else -> return replyError(id, -32602, "No target with given id found")
                }
                reply(id, JSONObject().put("sessionId", sid))
            }
            "Target.detachFromTarget" -> {
                val sid = p.optString("sessionId").ifEmpty {
                    val tid = p.optString("targetId")
                    sessions.values.firstOrNull { it.parent == null && (it.target.pageId == tid || it.target.tabTargetId == tid) }?.id.orEmpty()
                }
                val s = sessions[sid] ?: return replyError(id, -32602, "No session with given id")
                end(s)
                reply(id, JSONObject())
            }
            "Target.createTarget" -> createTarget(p, id)
            "Target.closeTarget" -> {
                val t = find(p.optString("targetId")) ?: return replyError(id, -32602, "No target with given id found")
                onActivity(L.browser.cdp.closedValue(t.url.ifBlank { t.title }))
                CdpTabs.close(t.tab)
                gone(t)
                reply(id, JSONObject().put("success", true))
            }
            "Target.activateTarget" -> {
                val t = find(p.optString("targetId")) ?: return replyError(id, -32602, "No target with given id found")
                CdpTabs.activate(t.tab)
                reply(id, JSONObject())
            }
            in REFUSED -> replyError(id, -32000, "'$method' is not available on Kirino's DevTools endpoint.")
            else -> {
                when {
                    method in STORAGE_ALLOWED || method.startsWith("SystemInfo.") || method in FORWARD -> forward(msg, id)
                    method.startsWith("Storage.") -> replyError(id, -32000,
                        "'$method' is not available: the WebView's cookie jar holds every account, not only the browser's tabs.")
                    else -> replyError(id, -32601, "'$method' wasn't found")
                }
            }
        }
    }

    private suspend fun find(targetId: String): Target? {
        targets[targetId]?.let { return it }
        targets.values.firstOrNull { it.tabTargetId == targetId }?.let { return it }
        refresh()
        return targets[targetId] ?: targets.values.firstOrNull { it.tabTargetId == targetId }
    }

    /** Sends a browser-level command to the WebView's own browser socket (opened on first use, never asked for targets). */
    private fun forward(msg: JSONObject, id: Any?) {
        msg.optJSONObject("params")?.let { if (it.optString("browserContextId") == DEFAULT_CONTEXT) it.remove("browserContextId") }
        val socket = upstream?.takeIf { !it.closed } ?: try {
            UpstreamSocket.connect("/devtools/browser").also { up ->
                upstream = up
                up.start("cdp-endpoint-browser", { data -> runCatching { write(0x1, data) } }, { if (upstream === up) upstream = null })
            }
        } catch (e: Exception) {
            return replyError(id, -32000, "The WebView's DevTools did not answer: ${e.message}")
        }
        try {
            socket.send(msg.toString().toByteArray(Charsets.UTF_8))
        } catch (e: IOException) {
            replyError(id, -32000, "The WebView's DevTools did not answer: ${e.message}")
        }
    }

    private suspend fun createTarget(p: JSONObject, id: Any?) {
        val contextId = p.optString("browserContextId")
        if (contextId.isNotEmpty() && contextId != DEFAULT_CONTEXT) return replyError(id, -32000, NO_CONTEXTS)
        val url = p.optString("url").ifBlank { "about:blank" }
        onActivity(L.browser.cdp.newTabValue(url))
        val tab = CdpTabs.create(context, activate = !p.optBoolean("background", false))
        val pageId = withTimeoutOrNull(10_000) { CdpTabs.targetId(tab, targets.keys.toSet()) }
            ?: return replyError(id, -32000, "The new tab opened, but its page did not show up in DevTools.")
        val t = targets[pageId] ?: Target(tab, pageId, tabTargetId(tab)).also {
            targets[pageId] = it
            added(it)
        }
        if (url != "about:blank") CdpTabs.navigate(context, tab, url)
        reply(id, JSONObject().put("targetId", t.pageId))
    }

    // ---------------- targets ----------------

    private fun tabTargetId(tab: BrowserTabSession) = tab.id.replace("-", "").uppercase()

    private fun openerId(t: Target): String? {
        val opener = t.tab.openerTabId ?: return null
        return targets.values.firstOrNull { it.tab.id == opener }?.pageId
    }

    private fun pageInfo(t: Target) = JSONObject()
        .put("targetId", t.pageId).put("type", "page").put("title", t.title).put("url", t.url)
        .put("attached", sessions.values.any { it is PageSession && it.target === t })
        .apply { openerId(t)?.let { put("openerId", it).put("openerFrameId", it) } }
        .put("canAccessOpener", t.tab.openerTabId != null)
        .put("browserContextId", DEFAULT_CONTEXT)

    private fun tabInfo(t: Target) = JSONObject()
        .put("targetId", t.tabTargetId).put("type", "tab").put("title", t.title).put("url", t.url)
        .put("attached", sessions.values.any { it is TabSession && it.target === t })
        .apply { openerId(t)?.let { put("openerId", it).put("openerFrameId", it) } }
        .put("canAccessOpener", t.tab.openerTabId != null)
        .put("browserContextId", DEFAULT_CONTEXT)

    private fun browserInfo() = JSONObject()
        .put("targetId", browserTargetId).put("type", "browser").put("title", "").put("url", "")
        .put("attached", true).put("canAccessOpener", false)

    /**
     * Whether a target type passes a CDP filter: the first entry naming the type (or naming none) decides. No filter
     * means Chrome's default: everything but "browser" and "tab" targets.
     */
    private fun allows(filter: JSONArray?, type: String): Boolean {
        if (filter == null) return type == "page"
        for (i in 0 until filter.length()) {
            val entry = filter.optJSONObject(i) ?: continue
            val t = entry.optString("type")
            if (t.isEmpty() || t == type) return !entry.optBoolean("exclude", false)
        }
        return false
    }

    /** Brings [targets] up to date with the browser's tabs: new ones announced, closed ones gone, changes reported. */
    private suspend fun refresh() {
        val tabs = CdpTabs.liveTabs()
        targets.values.toList().forEach { t -> if (tabs.none { it === t.tab }) gone(t) }
        for (tab in tabs) {
            if (closed) return
            if (targets.values.any { it.tab === tab }) continue
            // a busy or frozen page must not hold up the client's other commands
            val pageId = withTimeoutOrNull(8_000) { CdpTabs.targetId(tab, targets.keys.toSet()) } ?: continue
            if (targets.containsKey(pageId)) continue
            val t = Target(tab, pageId, tabTargetId(tab))
            targets[pageId] = t
            added(t)
        }
        targets.values.forEach { t ->
            val url = urlOf(t.tab)
            val title = t.tab.title
            if (url != t.url || title != t.title) {
                t.url = url
                t.title = title
                changed(t)
            }
        }
    }

    /** While the client watches targets (discovery or auto-attach), keeps [targets] up to date twice a second. */
    private fun watch() {
        if (watcher != null || !(discover || autoAttach)) return
        watcher = scope.launch {
            while (isActive && !closed) {
                delay(WATCH_MS)
                if (refreshQueued) continue
                refreshQueued = true
                post {
                    refreshQueued = false
                    refresh()
                }
            }
        }
    }

    private fun created(t: Target) {
        if (allows(discoverFilter, "tab")) event("Target.targetCreated", JSONObject().put("targetInfo", tabInfo(t)))
        if (allows(discoverFilter, "page")) event("Target.targetCreated", JSONObject().put("targetInfo", pageInfo(t)))
    }

    private fun changed(t: Target) {
        if (!discover) return
        if (allows(discoverFilter, "tab")) event("Target.targetInfoChanged", JSONObject().put("targetInfo", tabInfo(t)))
        if (allows(discoverFilter, "page")) event("Target.targetInfoChanged", JSONObject().put("targetInfo", pageInfo(t)))
    }

    private suspend fun added(t: Target) {
        if (discover) created(t)
        if (autoAttach) autoAttachTo(t)
    }

    /** Browser-level auto-attach: to the tab target when the filter takes tabs (pages then come under it), else to the page. */
    private suspend fun autoAttachTo(t: Target) {
        if (allows(autoFilter, "tab")) {
            if (autoAttached.add(t.tabTargetId)) attachTab(t)
        } else if (allows(autoFilter, "page")) {
            if (autoAttached.add(t.pageId)) attachPage(t, null)
        }
    }

    private fun gone(t: Target) {
        if (targets.remove(t.pageId) == null) return
        sessions.values.filter { it.target === t && it.parent == null }.forEach { end(it) }
        autoAttached.remove(t.pageId)
        autoAttached.remove(t.tabTargetId)
        if (discover) {
            if (allows(discoverFilter, "page")) event("Target.targetDestroyed", JSONObject().put("targetId", t.pageId))
            if (allows(discoverFilter, "tab")) event("Target.targetDestroyed", JSONObject().put("targetId", t.tabTargetId))
        }
    }

    private fun attachTab(t: Target): TabSession {
        val s = TabSession(Ws.newId(), t)
        sessions[s.id] = s
        changed(t)
        event("Target.attachedToTarget", JSONObject().put("sessionId", s.id).put("targetInfo", tabInfo(t)).put("waitingForDebugger", false))
        return s
    }

    /** Opens [t]'s page socket as a session (a child of [parent] when it comes through a tab session). Null when DevTools refused. */
    private suspend fun attachPage(t: Target, parent: TabSession?): PageSession? {
        if (BrowserIdentity.isGoogleSignInUrl(t.tab.url)) return null
        val socket = try {
            withContext(Dispatchers.IO) { UpstreamSocket.connect("/devtools/page/${t.pageId}") }
        } catch (e: Exception) {
            Log.w(TAG, "could not open the page socket of tab ${t.tab.id}: ${e.message}")
            return null
        }
        val s = PageSession(Ws.newId(), t, parent?.id, socket)
        sessions[s.id] = s
        parent?.child = s.id
        onActivity(L.browser.cdp.attachedToValue(t.url.ifBlank { t.title }))
        changed(t)
        event("Target.attachedToTarget", JSONObject().put("sessionId", s.id).put("targetInfo", pageInfo(t)).put("waitingForDebugger", false), parent?.id)
        socket.start("cdp-endpoint-page", { data -> fromPage(s, data) }, { post { end(s) } })
        return s
    }

    /** Ends a session (and a tab session's page), telling the client. */
    private fun end(s: Session) {
        if (sessions.remove(s.id) == null) return
        when (s) {
            is PageSession -> {
                s.socket.close()
                childRoutes.entries.removeIf { it.value === s }
                (s.parent?.let { sessions[it] } as? TabSession)?.let { if (it.child == s.id) it.child = null }
            }
            is TabSession -> s.child?.let { sessions[it] }?.let { end(it) }
        }
        val targetId = if (s is TabSession) s.target.tabTargetId else s.target.pageId
        event("Target.detachedFromTarget", JSONObject().put("sessionId", s.id).put("targetId", targetId), s.parent)
        if (targets.containsKey(s.target.pageId)) changed(s.target)
    }
}
