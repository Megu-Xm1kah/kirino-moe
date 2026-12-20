package ai.antigem.ui.miniapps

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.net.http.SslError
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.MimeTypeMap
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import ai.antigem.data.miniapps.MiniApp
import ai.antigem.data.miniapps.MiniAppApiContext
import ai.antigem.data.miniapps.MiniAppBackgroundRun
import ai.antigem.data.miniapps.MiniAppConsole
import ai.antigem.data.miniapps.MiniAppError
import ai.antigem.data.miniapps.MiniAppFs
import ai.antigem.data.miniapps.MiniAppMediaItem
import ai.antigem.data.miniapps.MiniAppNativeApi
import ai.antigem.data.miniapps.MiniAppNet
import ai.antigem.data.miniapps.MiniAppPageHandle
import ai.antigem.data.miniapps.MiniAppPermissions
import ai.antigem.data.miniapps.MiniAppRuntime
import ai.antigem.data.miniapps.MiniAppSheetItem
import ai.antigem.data.miniapps.MiniApps
import ai.antigem.theme.ThemeManager
import ai.antigem.ui.browser.ErudaHelper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.util.Locale
import java.util.UUID
import ai.antigem.i18n.L

/**
 * One page of a mini app: a WebView that only renders. Everything else goes through the native API registry
 * ([MiniAppNativeApi]):
 *  - files of the app are served from disk on the app's own https origin (no server), with the SDK injected first
 *  - a strict CSP: the page itself can only connect to its own origin, so all networking goes through native code
 *  - JS ⇄ native messages over a WebMessageListener (origin-locked), replies matched by id, events pushed back
 */
@SuppressLint("SetJavaScriptEnabled")
/** A background task run in this page: [onDone] gets (ok, error) when the app's handler finishes. */
class BackgroundTask(val name: String, val reason: String, override val runId: String, val data: String? = null, val onDone: (Boolean, String) -> Unit) : MiniAppBackgroundRun {
    override fun done(ok: Boolean, error: String) = onDone(ok, error)
}

class MiniAppPage(private val host: MiniAppHost, app: MiniApp, override val path: String, private val task: BackgroundTask? = null) : MiniAppPageHandle, MiniAppApiContext {
    override val pageId: String = UUID.randomUUID().toString()
    override var app: MiniApp = app
        private set
    override val appId: String get() = app.id
    override val isForeground: Boolean get() = !destroyed && task == null && host.isForeground
    override val isDark: Boolean get() = host.isDark
    /** The page has loaded (its scripts ran): events can be delivered. */
    @Volatile private var ready = false

    private val ctx: Context = host.context.applicationContext
    override val context: Context get() = ctx
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val main = Handler(Looper.getMainLooper())
    /** sessionStorage of this page: survives reloads, dies with the page (like a browser tab). */
    override val session: MutableMap<String, String> = LinkedHashMap()
    override val backgroundRun: MiniAppBackgroundRun? get() = task
    override val mcpTools: MutableMap<String, JSONArray> = HashMap()
    private var mainProxy: JavaScriptReplyProxy? = null
    private var legacy = false
    @Volatile private var devtools = false
    @Volatile private var destroyed = false
    /** When the user last touched the page (clipboard writes need a tap). */
    private val touch = ai.antigem.ui.components.TouchClock()
    val webView: WebView = createWebView().also { touch.attach(it) }

    init { MiniAppRuntime.attach(ctx, app, this) }

    // ---------------------------------------------------------------- WebView

    private fun createWebView(): WebView = WebView(host.context).apply {
        // MATCH_PARENT: with Compose's default WRAP_CONTENT the WebView sizes CSS viewport units from its content,
        // so 100vh came out as 0
        layoutParams = android.view.ViewGroup.LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, android.view.ViewGroup.LayoutParams.MATCH_PARENT)
        with(settings) {
            javaScriptEnabled = true
            domStorageEnabled = false // localStorage / sessionStorage are native (core.js)
            @Suppress("DEPRECATION") databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false); builtInZoomControls = false; displayZoomControls = false
            textZoom = 100
            useWideViewPort = true; loadWithOverviewMode = true
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            userAgentString = "$userAgentString AntiGemMiniApp/${MiniApps.SDK_VERSION}"
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) WebSettingsCompat.setSafeBrowsingEnabled(settings, false)
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        setBackgroundColor(host.backgroundColor)
        webViewClient = Client()
        webChromeClient = Chrome()
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "__antigemNative", setOf(app.origin)) { _, message, _, isMainFrame, proxy ->
                val text = message.data ?: return@addWebMessageListener
                onMessage(text, isMainFrame) { json -> proxy.postMessage(json) }
                if (isMainFrame && mainProxy !== proxy && text.contains("\"m\":\"hello\"")) mainProxy = proxy
            }
        } else {
            // an old WebView has no origin-locked bridge: addJavascriptInterface would hand the app's permissions to
            // every frame (data:, sandboxed, other sites). No bridge: load() asks to update Android System WebView
            legacy = true
        }
        applyDark(this, host.isDark)
    }

    fun applyDark(dark: Boolean) = applyDark(webView, dark)

    @Suppress("DEPRECATION")
    private fun applyDark(view: WebView, dark: Boolean) {
        // targetSdk 28: this is what makes `prefers-color-scheme: dark` match, without darkening the page itself
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK_STRATEGY))
            WebSettingsCompat.setForceDarkStrategy(view.settings, WebSettingsCompat.DARK_STRATEGY_WEB_THEME_DARKENING_ONLY)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.FORCE_DARK))
            WebSettingsCompat.setForceDark(view.settings, if (dark) WebSettingsCompat.FORCE_DARK_ON else WebSettingsCompat.FORCE_DARK_OFF)
    }

    fun load() {
        logManifestWarnings()
        if (legacy) {
            val msg = L.miniapps.miniApp.miniAppsNeedANewerAndroid.replace("&", "&amp;").replace("<", "&lt;")
            webView.loadDataWithBaseURL(null, "<!doctype html><meta name=viewport content='width=device-width'><body style='font:16px system-ui;padding:24px'><p>$msg</p>", "text/html", "utf-8", null)
            return
        }
        webView.loadUrl(app.origin + "/" + path.trimStart('/'))
    }

    /** Manifest entries that were ignored or look wrong, once per load of the app's first page. */
    private fun logManifestWarnings() {
        if (task == null && !host.isPushed) app.warnings.forEach { log("warn", "manifest.json: $it") }
    }

    override fun reload() = webView.reload()

    override val isBackgroundTask: Boolean get() = task != null

    override fun devEval(js: String, cb: (String?) -> Unit) = onMain { if (destroyed) cb(null) else webView.evaluateJavascript(js) { cb(it) } }

    /** The page's window as it is on screen (PixelCopy, so the WebView's GPU layers are included). */
    override suspend fun capture(): Bitmap? = kotlinx.coroutines.withContext(Dispatchers.Main) {
        if (destroyed) return@withContext null
        val window = (host.context as? android.app.Activity)?.window
        val view = window?.decorView
        if (window != null && view != null && view.width > 0 && android.os.Build.VERSION.SDK_INT >= 26) {
            val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            kotlinx.coroutines.suspendCancellableCoroutine { c ->
                android.view.PixelCopy.request(window, bmp, { r -> if (c.isActive) c.resumeWith(Result.success(if (r == android.view.PixelCopy.SUCCESS) bmp else null)) }, main)
            }
        } else runCatching {
            Bitmap.createBitmap(webView.width, webView.height, Bitmap.Config.ARGB_8888).also { webView.draw(android.graphics.Canvas(it)) }
        }.getOrNull()
    }

    private fun evalReply(json: String) {
        if (!destroyed) webView.evaluateJavascript("window.__AG&&__AG._recv(${JSONObject.quote(json)})", null)
    }

    private fun onMain(block: () -> Unit) = if (Looper.myLooper() == Looper.getMainLooper()) block() else { main.post(block); Unit }

    override fun emit(event: String, data: Any?) {
        val json = JSONObject().put("ev", event).put("d", data ?: JSONObject.NULL).toString()
        onMain {
            if (destroyed) return@onMain
            if (legacy) evalReply(json) else runCatching { mainProxy?.postMessage(json) }
        }
    }

    /** Notification events that waited for the app to open (or come back on screen). */
    fun flushPendingEvents() {
        if (!ready || task != null || destroyed) return
        // to every open page of the app, not just the one that came back first
        MiniAppRuntime.takePendingEvents(app.id).forEach { MiniAppRuntime.broadcast(app.id, it.optString("ev"), it.optJSONObject("d")) }
    }

    override fun log(level: String, message: String) = MiniAppConsole.add(ctx, app.id, level, message, "runtime")

    override fun onFilesChanged(cssOnly: Boolean, manifestChanged: Boolean) = onMain {
        if (destroyed || task != null) return@onMain
        if (manifestChanged) { app = MiniApps.reload(ctx, app); host.onManifestChanged(app); logManifestWarnings() }
        if (cssOnly) { emit("hotcss", null); log("info", "↻ CSS updated") } else { log("info", "↻ Reloaded: files changed"); webView.reload() }
    }

    override fun openDevtools() {
        devtools = true
        ErudaHelper.inject(webView, true)
    }

    /** Back: the app's onBack handler first, then the page history, else [done] gets false (leave the page). */
    fun handleBack(done: (Boolean) -> Unit) {
        webView.evaluateJavascript("(function(){try{return !!(window.__AG&&__AG._back&&__AG._back())}catch(e){return false}})()") { r ->
            when {
                r == "true" -> done(true)
                webView.canGoBack() -> { webView.goBack(); done(true) }
                else -> done(false)
            }
        }
    }

    fun evaluate(code: String, result: (String) -> Unit) {
        webView.evaluateJavascript("(function(){try{var r=eval(${JSONObject.quote(code)});try{return typeof r==='string'?r:JSON.stringify(r)}catch(e){return String(r)}}catch(e){return 'Uncaught '+e}})()") { r ->
            result(runCatching { JSONArray("[$r]").get(0).toString() }.getOrDefault(r ?: "undefined"))
        }
    }

    fun destroy() {
        if (destroyed) return
        destroyed = true
        MiniAppRuntime.detach(this)
        MiniAppNet.pageClosed(pageId)
        scope.cancel()
        webView.stopLoading()
        (webView.parent as? ViewGroup)?.removeView(webView)
        webView.destroy()
    }

    // ---------------------------------------------------------------- serving files

    private val csp = listOf(
        "default-src 'self'",
        // scripts only from the app itself (and blobs it made): this origin holds the native bridge
        "script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:",
        "style-src 'self' 'unsafe-inline' https:",
        "img-src 'self' data: blob: https:",
        "font-src 'self' data: https:",
        "media-src 'self' data: blob: https:",
        // fetch / XHR / WebSocket only to the app itself: everything else goes through the native network layer
        "connect-src 'self' data: blob:",
        "frame-src 'self' blob: data:",
        "worker-src 'self' blob:",
        "object-src 'none'",
        "base-uri 'self'",
        "form-action 'self'",
    ).joinToString("; ")

    // No COOP/COEP: Android WebView doesn't grant cross-origin isolation (so no SharedArrayBuffer) even with them.
    private fun headers(extra: Map<String, String> = emptyMap()) = mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to csp) + extra

    private fun text(mime: String, code: Int, reason: String, body: String) =
        WebResourceResponse(mime, "utf-8", code, reason, headers(), ByteArrayInputStream(body.toByteArray()))

    private fun intercept(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url
        val scheme = url.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return null // data:, blob:
        if (scheme == "https" && url.host == app.host) return serveLocal(request)
        return MiniAppNet.proxy(ctx, app, request, devtools) { log("warn", it) }
    }

    private fun serveLocal(request: WebResourceRequest): WebResourceResponse {
        val url = request.url
        val path = url.path ?: "/"
        return try {
            when {
                path == "/_antigem/sdk.js" -> text("text/javascript", 200, "OK", sdkScript())
                path == "/_antigem/worker-sdk.js" -> text("text/javascript", 200, "OK", workerSdkScript())
                path == "/_antigem/ui.css" -> text("text/css", 200, "OK", Sdk.asset(ctx, "ui.css"))
                path.startsWith("/_antigem/net/") -> MiniAppNet.openStream(path.removePrefix("/_antigem/net/")) ?: text("text/plain", 404, "Not Found", "Gone")  // i18n: keep (HTTP reason phrase: ASCII only)
                path == "/_antigem/fs" -> MiniAppFs.serve(ctx, app, url.getQueryParameter("p").orEmpty(), request.requestHeaders?.entries?.firstOrNull { it.key.equals("range", true) }?.value,
                    url.getQueryParameter("thumb")?.toIntOrNull())
                path == "/_antigem/background.html" && task != null -> text("text/html", 200, "OK", inject(backgroundHtml()))
                path == "/_antigem/icon" -> app.iconFile?.let { WebResourceResponse(MiniAppNet.guessMime(it.name), null, 200, "OK", headers(), FileInputStream(it)) } ?: text("text/plain", 404, "Not Found", "")  // i18n: keep (HTTP reason phrase: ASCII only)
                path.startsWith("/_antigem/") -> text("text/plain", 404, "Not Found", "")  // i18n: keep (HTTP reason phrase: ASCII only)
                else -> serveFile(path, url.getQueryParameter("__agw"))
            }
        } catch (e: Exception) {
            log("error", "Serving $path failed: ${e.message}")
            text("text/plain", 500, "Error", e.message.orEmpty())
        }
    }

    /** [worker]: "c" / "m" when the file is loaded as a classic / module worker (threads.js marks it): the SDK goes first. */
    private fun serveFile(rawPath: String, worker: String? = null): WebResourceResponse {
        val root = app.folder.canonicalFile
        var rel = rawPath.trimStart('/')
        if (rel.isEmpty()) rel = app.entry
        if (rel.split('/').any { it.startsWith(".") }) return notFound(rawPath)
        var f = File(root, rel).canonicalFile
        if (!insideRoot(root, f)) return notFound(rawPath)
        if (f.isDirectory) f = File(f, "index.html")
        // single-page apps: unknown routes without an extension get the entry page
        if (!f.isFile && !rel.substringAfterLast('/').contains('.')) f = File(root, app.entry).canonicalFile
        if (!insideRoot(root, f)) return notFound(rawPath)
        if (!f.isFile) return notFound(rawPath)
        // an installed app only ever runs the files its developer signed
        if (app.signed) {
            val rel = f.path.removePrefix(root.path + File.separator)
            if (!ai.antigem.data.miniapps.MiniAppInstaller.isIntact(ctx, app, rel, f)) {
                log("error", "Refused /$rel: it isn't the file ${app.developer} signed (modified after install)")
                return text("text/plain", 403, "Forbidden", "Modified file")  // i18n: keep (HTTP reason phrase: ASCII only)
            }
        }
        val mime = MiniAppNet.guessMime(f.name)
        if (mime == "text/html") return text("text/html", 200, "OK", inject(f.readText()))
        if (worker != null && mime == "text/javascript") return text("text/javascript", 200, "OK", injectWorker(f.readText(), module = worker == "m"))
        val charset = if (mime.startsWith("text/") || mime == "application/json") "utf-8" else null
        return WebResourceResponse(mime, charset, 200, "OK", headers(), FileInputStream(f))
    }

    private fun insideRoot(root: File, f: File): Boolean =
        f.path == root.path || f.path.startsWith(root.path + File.separator)

    private fun notFound(path: String): WebResourceResponse {
        // the WebView asks for a favicon on its own: not the app's mistake, so no console noise
        if (path == "/favicon.ico") return text("text/plain", 404, "Not Found", "")  // i18n: keep (HTTP reason phrase: ASCII only)
        log("warn", "404 $path")
        // the path comes from the URL (an exported link can carry any text): escaped, and the page may run no script
        val safePath = path.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&#39;")
        val body = "<!doctype html><meta name=viewport content='width=device-width'><body style='font:16px system-ui;padding:24px'><h3>Not found</h3><p>$safePath</p>"  // i18n: keep (HTTP reason phrase: ASCII only)
        return WebResourceResponse("text/html", "utf-8", 404, "Not Found",  // i18n: keep (HTTP reason phrase: ASCII only)
            headers(mapOf("Content-Security-Policy" to "default-src 'none'; style-src 'unsafe-inline'")), ByteArrayInputStream(body.toByteArray()))
    }

    private val headRe = Regex("<head(\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private val htmlRe = Regex("<html(\\s[^>]*)?>", RegexOption.IGNORE_CASE)
    private val doctypeRe = Regex("<!doctype[^>]*>", RegexOption.IGNORE_CASE)
    private val viewportRe = Regex("<meta[^>]+name\\s*=\\s*[\"']?viewport", RegexOption.IGNORE_CASE)

    /** Puts the SDK (and a viewport, when missing) first in <head>, before any app script runs. */
    private fun inject(html: String): String {
        val viewport = if (viewportRe.containsMatchIn(html)) "" else "<meta name=\"viewport\" content=\"width=device-width, initial-scale=1, maximum-scale=1, user-scalable=no, viewport-fit=cover\">"
        val tags = "$viewport<script src=\"/_antigem/sdk.js\"></script>"
        val at = (headRe.find(html) ?: htmlRe.find(html) ?: doctypeRe.find(html))?.range?.last?.plus(1) ?: 0
        return html.substring(0, at) + tags + html.substring(at)
    }

    /**
     * The SDK on the first line of a worker file (same line, so error line numbers stay right; after a
     * "use strict" directive so it stays a directive).
     */
    private fun injectWorker(js: String, module: Boolean): String {
        val load = if (module) "import \"/_antigem/worker-sdk.js\";" else "importScripts(\"/_antigem/worker-sdk.js\");"
        val directive = Regex("^\\s*(['\"])use strict\\1;?").find(js)
        return if (directive != null) js.substring(0, directive.range.last + 1) + load + js.substring(directive.range.last + 1) else load + js
    }

    private fun workerSdkScript(): String {
        val boot = JSONObject()
            .put("sdk", MiniApps.SDK_VERSION)
            .put("app", JSONObject().put("id", app.id).put("name", app.name).put("version", app.version).put("origin", app.origin))
            .put("perms", permsJson())
        return "globalThis.__AG_BOOT=$boot;\n" + Sdk.workerBundle(ctx)
    }

    /** The (invisible) page a background task runs in: just the app's background script, after the SDK. */
    private fun backgroundHtml(): String {
        val src = "/" + (app.backgroundScript ?: "background.js")
        val type = if (app.backgroundModule) " type=\"module\"" else ""
        return "<!doctype html><html><head><meta charset=\"utf-8\"><title>${app.name} background</title></head><body><script$type src=\"$src\"></script></body></html>"
    }

    private fun sdkScript(): String {
        val state = MiniAppRuntime.state(ctx, app.id)
        val q = path.substringAfter('?', "")
        val params = JSONObject()
        if (q.isNotEmpty()) Uri.parse("x://x/?$q").let { u -> u.queryParameterNames.forEach { params.put(it, u.getQueryParameter(it)) } }
        val boot = JSONObject()
            .put("sdk", MiniApps.SDK_VERSION)
            .put("app", JSONObject().put("id", app.id).put("name", app.name).put("version", app.version).put("origin", app.origin))
            .put("page", JSONObject().put("id", pageId).put("path", path.substringBefore('?')).put("params", params).put("root", !host.isPushed).put("background", task != null))
            .put("task", task?.let { t ->
                JSONObject().put("name", t.name).put("reason", t.reason).put("runId", t.runId)
                    .put("data", t.data?.let { d -> runCatching { JSONObject(d) }.getOrNull() } ?: JSONObject.NULL)
            } ?: JSONObject.NULL)
            .put("kv", state.kv.snapshot())
            .put("ss", JSONObject(session as Map<*, *>))
            .put("theme", themeJson())
            .put("perms", permsJson())
            .put("legacy", legacy)
        return "window.__AG_BOOT=$boot;\n" + Sdk.bundle(ctx)
    }

    // ---------------------------------------------------------------- theme & permissions

    fun themeJson(): JSONObject {
        val dark = host.isDark
        val colors = JSONObject()
        ThemeManager.resolvedColors(ThemeManager.themeFor(dark)).forEach { (k, v) -> colors.put(k, cssColor(v)) }
        return JSONObject().put("dark", dark).put("colors", colors)
            .put("appColor", app.themeColor?.let { cssColor(it.toLong() and 0xFFFFFFFFL) } ?: colors.optString("background"))
    }

    private fun cssColor(argb: Long): String {
        val a = (argb shr 24) and 0xFF
        val r = (argb shr 16) and 0xFF; val g = (argb shr 8) and 0xFF; val b = argb and 0xFF
        return if (a == 0xFFL) "#%02x%02x%02x".format(r, g, b) else "rgba($r, $g, $b, ${"%.3f".format(Locale.US, a / 255.0)})"
    }

    fun pushTheme() {
        applyDark(host.isDark)
        emit("theme", themeJson())
    }

    /** Every declared permission's state, plus "storage" for all storage folders together (so query('storage') works). */
    override fun permsJson() = JSONObject().apply {
        MiniAppPermissions.all(ctx, app).forEach { (k, v) -> put(k, v.js) }
        if (!has("storage")) MiniAppPermissions.state(ctx, app, "storage").takeIf { it != MiniAppPermissions.State.UNDECLARED }?.let { put("storage", it.js) }
    }

    // ---------------------------------------------------------------- messages

    private fun onMessage(text: String, isMainFrame: Boolean, reply: (String) -> Unit) {
        // only the app's own page: an iframe (srcdoc / blob: of the same origin, e.g. untrusted HTML an app shows)
        // never gets the app's permissions
        if (destroyed || !isMainFrame) return
        val msg = runCatching { JSONObject(text) }.getOrNull() ?: return
        val id = msg.opt("i")?.takeIf { it != JSONObject.NULL }
        val method = msg.optString("m")
        val params = msg.optJSONObject("p") ?: JSONObject()
        if (method == "hello") { if (id != null) reply(JSONObject().put("i", id).put("r", JSONObject.NULL).toString()); return }
        scope.launch {
            val result = try { Result.success(MiniAppNativeApi.call(this@MiniAppPage, method, params)) } catch (e: CancellationException) { throw e } catch (e: Throwable) { Result.failure(e) }
            if (id == null) {
                result.exceptionOrNull()?.let { log("error", "$method: ${it.message}") }
                return@launch
            }
            val out = JSONObject().put("i", id)
            result.fold(
                onSuccess = { out.put("r", it ?: JSONObject.NULL) },
                onFailure = { e ->
                    out.put("e", JSONObject().put("name", (e as? MiniAppError)?.errorName ?: "Error").put("message", e.message ?: e.javaClass.simpleName))
                },
            )
            val json = out.toString()
            onMain { if (!destroyed) reply(json) }
        }
    }

    // ---------------------------------------------------------------- the native API's context

    override fun broadcast(event: String, data: Any?) = MiniAppRuntime.broadcast(app.id, event, data, except = this)

    override fun recentTouch(): Boolean = touch.recent()

    override fun performHaptic(feedback: Int) {
        webView.performHapticFeedback(feedback)
    }

    override suspend fun requestPermission(name: String) = host.requestPermission(app, name)
    override suspend fun androidPermissions(perms: Array<String>) = host.androidPermissions(perms)
    override suspend fun pickFiles(accept: String, multiple: Boolean) = host.pickFiles(accept, multiple)
    override suspend fun pickFolder(title: String) = host.pickFolder(title)
    override suspend fun pickDate(value: String, title: String) = host.pickDate(value, title)
    override suspend fun pickTime(value: String) = host.pickTime(value)

    override fun toast(text: String, long: Boolean) = host.toast(text, long)
    override fun setStatusBar(color: String) = host.setStatusBar(color)
    override fun push(path: String) = host.push(path)
    override fun closePage() = host.closePage()
    override fun closeApp() = host.closeApp()
    override fun showConsole() = host.showConsole()
    override fun startActivity(intent: Intent) = host.startActivity(intent)
    override fun shareFile(file: File, type: String) = MiniAppPackages.share(host.context, file, type)
    override fun launchMiniApp(appId: String) = MiniAppActivity.launch(host.context, appId)

    override suspend fun showAlert(title: String, message: String, ok: String) {
        host.showDialog(NativeDialog.Alert(title, message, ok))
    }

    override suspend fun showConfirm(title: String, message: String, ok: String, cancel: String, destructive: Boolean): Boolean =
        host.showDialog(NativeDialog.Confirm(title, message, ok, cancel, destructive)) == true

    override suspend fun showPrompt(title: String, message: String, value: String, placeholder: String, ok: String, cancel: String): Any? =
        host.showDialog(NativeDialog.Prompt(title, message, value, placeholder, ok, cancel))

    override suspend fun showSheet(title: String, items: List<MiniAppSheetItem>): Any? =
        host.showDialog(NativeDialog.Sheet(title, items.map { NativeDialog.SheetItem(it.id, it.label, it.icon, it.destructive) }))

    override suspend fun showMediaViewer(items: List<MiniAppMediaItem>, index: Int): Int? =
        host.showDialog(NativeDialog.MediaViewer(items.map { MediaItem(it.file, it.url, it.video, it.title) }, index)) as? Int

    override suspend fun showMcpCall(server: String, tool: String, description: String, args: String): Any? =
        host.showDialog(NativeDialog.McpCall(app, server, tool, description, args))

    override suspend fun typedConfirm(name: String): Boolean = host.showDialog(NativeDialog.TypedConfirm(app, name)) == true

    // ---------------------------------------------------------------- clients

    private inner class Client : WebViewClient() {
        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? = intercept(request)

        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val u = request.url
            if (u.scheme == "https" && u.host == app.host) return false
            // leaving the app: only a tap on a link may do it, and it opens outside
            if (request.isForMainFrame && request.hasGesture()) {
                scope.launch { runCatching { MiniAppNativeApi.openUrl(this@MiniAppPage, u.toString()) }.onFailure { log("warn", "Did not open $u: ${it.message}") } }
            } else log("warn", "Blocked navigation to $u")
            return true
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) { ready = false }
        override fun onPageCommitVisible(view: WebView, url: String) = host.onPageVisible(this@MiniAppPage)
        override fun onPageFinished(view: WebView, url: String) {
            host.onPageVisible(this@MiniAppPage)
            ready = true
            flushPendingEvents()
        }

        override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) = handler.cancel()

        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
            log("error", "The page crashed (renderer ${if (detail.didCrash()) "crashed" else "was killed"}); reopening")
            host.onRendererGone(this@MiniAppPage)
            return true
        }
    }

    private inner class Chrome : WebChromeClient() {
        override fun onConsoleMessage(m: ConsoleMessage): Boolean {
            val level = when (m.messageLevel()) {
                ConsoleMessage.MessageLevel.ERROR -> "error"
                ConsoleMessage.MessageLevel.WARNING -> "warn"
                ConsoleMessage.MessageLevel.DEBUG -> "debug"
                else -> "log"
            }
            val src = m.sourceId().orEmpty().substringAfter(app.host).ifBlank { m.sourceId().orEmpty() }
            MiniAppConsole.add(ctx, app.id, level, m.message(), if (src.isBlank()) "" else "$src:${m.lineNumber()}")
            return true
        }

        // In a background task there is nobody to answer: alert() returns at once, confirm() and prompt() cancel
        // (instead of the page waiting until the task's time limit).
        private suspend fun dialog(d: NativeDialog, what: String): Any? = runCatching { host.showDialog(d) }
            .onFailure { log("warn", "$what() isn't available here (${it.message}): it returned at once") }.getOrNull()

        override fun onJsAlert(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            scope.launch { dialog(NativeDialog.Alert(app.name, message.orEmpty(), "OK"), "alert"); result.confirm() }
            return true
        }

        override fun onJsConfirm(view: WebView, url: String?, message: String?, result: JsResult): Boolean {
            scope.launch { if (dialog(NativeDialog.Confirm(app.name, message.orEmpty(), "OK", L.common.cancel, false), "confirm") == true) result.confirm() else result.cancel() }
            return true
        }

        override fun onJsPrompt(view: WebView, url: String?, message: String?, defaultValue: String?, result: JsPromptResult): Boolean {
            scope.launch {
                val v = dialog(NativeDialog.Prompt(app.name, message.orEmpty(), defaultValue.orEmpty(), "", "OK", L.common.cancel), "prompt")
                if (v is String) result.confirm(v) else result.cancel()
            }
            return true
        }

        override fun onShowFileChooser(webView: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
            val accept = params.acceptTypes.orEmpty().flatMap { it.split(',') }.map { it.trim() }.firstOrNull { it.isNotEmpty() }?.let { t ->
                if (t.startsWith(".")) MimeTypeMap.getSingleton().getMimeTypeFromExtension(t.drop(1)) ?: "*/*" else t
            } ?: "*/*"
            scope.launch {
                // <input capture>: the camera, when the app declares "camera" and the user allows it
                val camera = params.isCaptureEnabled && (accept.startsWith("image/") || accept.startsWith("video/") || accept == "*/*") && run {
                    val ok = host.requestPermission(app, "camera") == MiniAppPermissions.State.GRANTED &&
                        host.androidPermissions(arrayOf(android.Manifest.permission.CAMERA))
                    if (!ok) log("warn", "<input capture> needs the \"camera\" permission: the file picker opened instead")
                    ok
                }
                val uris = if (camera) listOfNotNull(runCatching { host.capture(video = accept.startsWith("video/")) }.getOrNull())
                    else runCatching { host.pickFiles(accept, params.mode == FileChooserParams.MODE_OPEN_MULTIPLE) }.getOrDefault(emptyList())
                callback.onReceiveValue(uris.toTypedArray())
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val wanted = request.resources.mapNotNull {
                when (it) { PermissionRequest.RESOURCE_VIDEO_CAPTURE -> "camera"; PermissionRequest.RESOURCE_AUDIO_CAPTURE -> "microphone"; else -> null }
            }
            if (wanted.isEmpty() || wanted.size != request.resources.size) return request.deny()
            scope.launch {
                val ok = wanted.all { host.requestPermission(app, it) == MiniAppPermissions.State.GRANTED } &&
                    host.androidPermissions(wanted.map { if (it == "camera") android.Manifest.permission.CAMERA else android.Manifest.permission.RECORD_AUDIO }.toTypedArray())
                if (ok) request.grant(request.resources) else request.deny()
            }
        }

        override fun onGeolocationPermissionsShowPrompt(origin: String?, callback: GeolocationPermissions.Callback) = callback.invoke(origin, false, false)

        // no grey "play" image before a video starts
        override fun getDefaultVideoPoster(): Bitmap = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)

        override fun onShowCustomView(view: View, callback: CustomViewCallback) = host.showFullscreen(view, callback)
        override fun onHideCustomView() = host.hideFullscreen()
    }

    /** The SDK files from assets, read once. */
    private object Sdk {
        private val cache = HashMap<String, String>()
        fun asset(context: Context, name: String): String = synchronized(cache) {
            cache.getOrPut(name) { runCatching { context.assets.open("miniapp-sdk/$name").bufferedReader().use { it.readText() } }.getOrDefault("") }
        }
        fun bundle(context: Context) = listOf("core.js", "net.js", "idb.js", "threads.js").joinToString("\n;\n") { asset(context, it) }
        fun workerBundle(context: Context) = listOf("worker-core.js", "net.js", "idb.js", "threads.js").joinToString("\n;\n") { asset(context, it) }
    }
}
