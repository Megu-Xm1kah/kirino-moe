package ai.antigem.ui.cloud

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import ai.antigem.ui.components.ChatWebViewCache
import java.io.ByteArrayInputStream
import java.util.Locale
import kotlinx.coroutines.delay

/** Locked-down viewer window content: the WebView screen, its client/chrome, and the fragment URL builder. */


@Composable
internal fun ViewerScreen(
    session: CloudDesktopSessionHolder,
    connectingLabel: String,
    onOpenSetup: () -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val state = session.state
    val baseUrl = session.baseUrl
    val error = session.error

    // Preferences are read when the viewer opens; changing them happens on the setup screen,
    // which reopens the viewer (and this composable) afterwards.
    val speed = remember { CloudDesktopPrefs.speed(context) }
    val resolution = remember { CloudDesktopPrefs.resolution(context) }
    val keepRailOpen = remember { CloudDesktopPrefs.keepRailOpen(context) }
    val keepQuickOpen = remember { CloudDesktopPrefs.keepQuickOpen(context) }
    val showScrollStrip = remember { CloudDesktopPrefs.showScrollStrip(context) }
    val quickKeys = remember { CloudDesktopPrefs.quickKeys(context) }
    // The viewer can change it (its checkbox updates the fragment): the renewal follows, but the
    // loaded URL must not change with it (that would reload the page).
    var reconnect by remember { mutableStateOf(CloudDesktopPrefs.reconnect(context)) }
    val pageUrl = remember(baseUrl) {
        baseUrl?.let {
            viewerUrl(it, speed, resolution, reconnect, keepRailOpen, keepQuickOpen, showScrollStrip, quickKeys)
        }
    }

    var rendererKey by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    /** The local server's 30 minutes ran out (only shown when reconnect is off). */
    var expired by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { session.start(context) }

    // The server's ticket lives 30 minutes. Renew it before then, instead of letting the
    // viewer retry a dead link; with reconnect off, say it expired and wait for the user.
    // Only while the desktop is in front: a background stop resets startedAtElapsed.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val startedAt = session.startedAtElapsed
    LaunchedEffect(startedAt, reconnect) {
        if (startedAt == 0L) return@LaunchedEffect
        val deadline = startedAt + if (reconnect) RENEW_AFTER_MS else EXPIRE_AFTER_MS
        val wait = deadline - SystemClock.elapsedRealtime()
        if (wait > 0) delay(wait)
        // Only while the desktop is in front (paused or stopped waits here).
        while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) delay(250)
        // A stop/start while this waited (background, manual disconnect) is not ours to renew.
        if (session.startedAtElapsed != startedAt) return@LaunchedEffect
        if (reconnect) {
            expired = false
            pageError = null
            session.stop()
            session.start(context)
        } else {
            expired = true
            pageError = "The secure link expired. Renew it to continue."
        }
    }

    val localView = LocalView.current
    DisposableEffect(localView) {
        val window = (localView.context as? android.app.Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(ViewerBackground)
            // the IME takes its space; the settings screen and the viewer both resize with it
            .imePadding()
    ) {
        val base = baseUrl
        val startUrl = pageUrl
        if (base != null && startUrl != null) {
            // a new ticket or a rebuilt renderer is a new WebView (its origin rules match it)
            key(rendererKey, startUrl) {
                var viewerRef by remember { mutableStateOf<WebView?>(null) }
                DisposableEffect(lifecycle, viewerRef) {
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            viewerRef?.onResume()
                            viewerRef?.resumeTimers()
                        }
                    }
                    lifecycle.addObserver(observer)
                    onDispose { lifecycle.removeObserver(observer) }
                }
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        createViewerWebView(
                            context = ctx,
                            allowed = Uri.parse(base),
                            onRendererGone = {
                                rendererKey++
                                pageError = "The web viewer stopped. Retry to open it again."
                            },
                            onPageError = { pageError = it },
                            // the viewer's ./setup link reopens setup without stopping the session
                            onOpenSetup = onOpenSetup,
                            // the viewer's Disconnect is a navigation to ./disconnect
                            onDisconnect = onDisconnect,
                            // its reconnect checkbox rewrites the fragment: follow the renewal
                            onReconnectChanged = { enabled ->
                                if (reconnect != enabled) {
                                    reconnect = enabled
                                    CloudDesktopPrefs.setReconnect(context, enabled)
                                }
                            }
                        ).apply {
                            onResume()
                            resumeTimers()
                            viewerRef = this
                            loadUrl(startUrl)
                        }
                    },
                    onRelease = {
                        viewerRef = null
                        ChatWebViewCache.destroyView(it)
                    }
                )
            }
        }

        val failure = when {
            state == CloudViewerState.Failed -> error ?: "The desktop could not start."
            pageError != null -> pageError
            else -> null
        }
        when {
            failure != null -> ViewerMessage(
                title = when {
                    state == CloudViewerState.Failed -> "Could not connect"
                    expired -> "The secure link expired"
                    else -> "The desktop page failed"
                },
                detail = failure,
                busy = false,
                onRetry = {
                    pageError = null
                    if (expired) {
                        expired = false
                        session.stop()
                        session.start(context)
                    } else if (state == CloudViewerState.Ready && base != null) {
                        rendererKey++
                    } else {
                        session.stop()
                        session.start(context)
                    }
                },
                onSettings = onOpenSetup
            )
            state == CloudViewerState.Starting && base == null -> ViewerMessage(
                title = "Connecting…",
                detail = "Starting the secure local tunnel to $connectingLabel.",
                busy = true,
                onRetry = null,
                onSettings = onOpenSetup
            )
        }
    }
}

@Composable
private fun ViewerMessage(
    title: String,
    detail: String,
    busy: Boolean,
    onRetry: (() -> Unit)?,
    onSettings: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(ViewerBackground.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 3.dp,
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
        ) {
            Column(
                Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 3.dp)
                } else {
                    Icon(
                        Icons.Outlined.Cloud,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                if (detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        detail,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onRetry != null) Button(onClick = onRetry) { Text("Retry") }
                    OutlinedButton(onClick = onSettings) { Text("Settings") }
                }
            }
        }
    }
}

/**
 * The locked-down viewer. It may only reach the server's own origin (the exact host, port and
 * ticket prefix it was started with); every other request is refused, there is no bridge, and
 * files, autofill, zooming and console output are off.
 */
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun createViewerWebView(
    context: Context,
    allowed: Uri,
    onRendererGone: () -> Unit,
    onPageError: (String?) -> Unit,
    onOpenSetup: () -> Unit,
    onDisconnect: () -> Unit,
    onReconnectChanged: (Boolean) -> Unit
): WebView {
    val host = allowed.host ?: "127.0.0.1"
    val port = allowed.port
    val path = allowed.encodedPath.orEmpty()
    val prefix = if (path.endsWith("/")) path else path.substringBeforeLast('/', "") + "/"

    return WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setBackgroundColor(0xFF100F17.toInt())
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        isVerticalScrollBarEnabled = false
        isFocusableInTouchMode = true
        // finger slides belong to the page (trackpad gestures), never to a parent scroller
        setOnTouchListener { v, _ ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        settings.apply {
            javaScriptEnabled = true
            // noVNC may use localStorage; the changing port/ticket makes it start empty each time,
            // which is why the native settings travel in the fragment instead.
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = false
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            saveFormData = false
            savePassword = false
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            setNeedInitialFocus(false)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(settings, false)
        }
        webViewClient = CloudViewerClient(
            host,
            port,
            prefix,
            onRendererGone,
            onPageError,
            onOpenSetup,
            onDisconnect,
            onReconnectChanged
        )
        webChromeClient = CloudViewerChrome()
    }
}

/** Refuses every navigation and subresource outside the server's own origin. */
private class CloudViewerClient(
    private val host: String,
    private val port: Int,
    private val pathPrefix: String,
    private val onRendererGone: () -> Unit,
    private val onPageError: (String?) -> Unit,
    private val onOpenSetup: () -> Unit,
    private val onDisconnect: () -> Unit,
    private val onReconnectChanged: (Boolean) -> Unit
) : WebViewClient() {

    private fun allowed(uri: Uri): Boolean =
        uri.scheme == "http" &&
            uri.host == host &&
            uri.port == port &&
            (uri.encodedPath ?: "/").startsWith(pathPrefix)

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        // The viewer's explicit Setup link reopens the setup window; the session stays alive.
        if (allowed(uri) && uri.encodedPath == pathPrefix + "setup") {
            onOpenSetup()
            return true
        }
        // The viewer's explicit Disconnect is a link back to the native side, not a page.
        if (allowed(uri) && uri.encodedPath == pathPrefix + "disconnect") {
            onDisconnect()
            return true
        }
        return !allowed(uri)
    }

    /**
     * The viewer rewrites its own fragment with history.replaceState when its settings change
     * (speed, resolution, reconnect, keepRail, keepQuick, scrollStrip). Reconnect decides whether the 30
     * minute link is renewed or the user is asked; the keep-open/scroll-strip flags persist for next time.
     * None of this reloads the page.
     */
    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (url == null || isReload) return
        val uri = Uri.parse(url)
        if (!allowed(uri)) return
        // Encoded form: a percent-encoded "&keepRail=0&" inside a quick-key label stays
        // one value and cannot spoof the real flags parsed below.
        val fragment = uri.encodedFragment ?: return
        val params = fragment.split('&').mapNotNull { part ->
            val name = part.substringBefore('=', "")
            if (name.isEmpty()) null else name to part.substringAfter('=', "")
        }.toMap()
        fun flag(name: String): Boolean? = when (params[name]) {
            "1" -> true
            "0" -> false
            else -> null
        }
        flag("reconnect")?.let(onReconnectChanged)
        params["resolution"]?.let { raw ->
            CloudDesktopPrefs.parseResolution(raw)?.let { (w, h) ->
                CloudDesktopPrefs.setResolution(view.context, "${w}x${h}")
            }
        }
        flag("keepRail")?.let { CloudDesktopPrefs.setKeepRailOpen(view.context, it) }
        flag("keepQuick")?.let { CloudDesktopPrefs.setKeepQuickOpen(view.context, it) }
        flag("scrollStrip")?.let { CloudDesktopPrefs.setShowScrollStrip(view.context, it) }
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val uri = request.url
        if (uri.scheme != "http" && uri.scheme != "https") return null
        if (allowed(uri)) return null
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Forbidden",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        onPageError(null)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        // never the technical detail (net::… codes, hosts): a plain sentence and the actions.
        if (request.isForMainFrame) onPageError("The desktop page could not load.")
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse
    ) {
        if (request.isForMainFrame) onPageError("The desktop page could not load.")
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        // The view cannot be used again: take it away, destroy it, and let Compose build a new one.
        ChatWebViewCache.onRendererGone(view)
        onRendererGone()
        return true
    }
}

/** Denies everything a page could ask the app for; nothing is logged. */
private class CloudViewerChrome : WebChromeClient() {
    override fun onPermissionRequest(request: PermissionRequest) = request.deny()

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?
    ) {
        callback?.invoke(origin, false, false)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        filePathCallback?.onReceiveValue(null)
        return true
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean = false

    // The page can carry the ticket in a console line: keep it out of logcat.
    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
}

private val ViewerBackground = Color(0xFF100F17)

/** The fragment the viewer reads: native settings, since the page's localStorage is per origin. */
private fun viewerUrl(
    base: String,
    speed: Float,
    resolution: String,
    reconnect: Boolean,
    keepRailOpen: Boolean,
    keepQuickOpen: Boolean,
    showScrollStrip: Boolean,
    quickKeys: List<QuickKeyItem>
): String {
    val clean = base.substringBefore('#')
    val speedText = String.format(Locale.US, "%.1f", speed.coerceIn(0.5f, 3f))
    val res = CloudDesktopPrefs.parseResolution(resolution)
        ?.let { (w, h) -> "${w}x${h}" }
        ?: CloudDesktopPrefs.DEFAULT_RESOLUTION
    val quick = Uri.encode(CloudDesktopPrefs.encodeQuickKeysParam(quickKeys))
    return "$clean#speed=$speedText&resolution=$res&reconnect=${if (reconnect) 1 else 0}" +
        "&keepRail=${if (keepRailOpen) 1 else 0}&keepQuick=${if (keepQuickOpen) 1 else 0}" +
        "&scrollStrip=${if (showScrollStrip) 1 else 0}&quick=$quick"
}
