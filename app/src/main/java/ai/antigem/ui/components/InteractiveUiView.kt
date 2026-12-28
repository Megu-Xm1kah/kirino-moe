package ai.antigem.ui.components

import ai.antigem.data.clipboard.SafeClipboard
import android.annotation.SuppressLint
import android.content.Context
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.content.Intent
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import ai.antigem.theme.isAppInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import ai.antigem.ui.drawer.FocusDialog as Dialog
import androidx.compose.ui.window.DialogProperties
import ai.antigem.theme.LocalWindowColors
import kotlinx.coroutines.delay
import ai.antigem.i18n.L

private class InteractiveUiJsBridge(
    private val context: Context,
    private val touch: BlockTouch,
    private val onToast: (String) -> Unit
) {

    @JavascriptInterface
    fun showToast(message: String) {
        onToast(message)
    }

    @JavascriptInterface
    fun copyToClipboard(text: String) {
        if (!touch.recent()) return
        // runs on the page's script thread; SafeClipboard shows its error toast on the main thread
        if (SafeClipboard.copy(context, "Interactive UI", text)) onToast(L.components.interactiveUiView.copiedToClipboard)
    }
}

internal class InlineHeight(view: WebView) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    var pixels by mutableIntStateOf(0)
        private set

    init { view.addJavascriptInterface(this, "KirinoHeight") }

    @JavascriptInterface
    fun report(value: Double) {
        if (value.isFinite() && value >= 1) main.post { pixels = value.toInt() }
    }
}

// TouchClock.attach owns the listener slot. Keep its timing here so the clipboard
// gate and gesture ownership share one listener for the lifetime of this view.
private class BlockTouch(val inline: Boolean) : android.view.View.OnTouchListener {
    var interacting = false
    @Volatile private var last = 0L

    fun recent(): Boolean = last != 0L && android.os.SystemClock.uptimeMillis() - last <= 5_000L

    override fun onTouch(v: android.view.View, event: android.view.MotionEvent): Boolean {
        if (inline && !interacting) return false
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_UP ->
                last = android.os.SystemClock.uptimeMillis()
        }
        return inline && inlineTouch.onTouch(v, event)
    }
}

private val inlineTouch = android.view.View.OnTouchListener { v, event ->
    when (event.actionMasked) {
        android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
        android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
            v.parent?.requestDisallowInterceptTouchEvent(false)
    }
    false
}

@Composable
internal fun InlineCanvas(
    part: String, interacting: Boolean, activate: () -> Unit,
    initial: Int, min: Int, max: Int,
    factory: (Context) -> WebView, bind: (WebView) -> InlineHeight
) {
    var bridge by remember { mutableStateOf<InlineHeight?>(null) }
    val target = bridge?.pixels?.takeIf { it > 0 }?.coerceIn(min, max) ?: initial
    val height by androidx.compose.animation.core.animateDpAsState(
        target.dp, androidx.compose.animation.core.tween(180), label = "inlineHeight"
    )
    Box(Modifier.fillMaxWidth().height(height)) {
        KeptWebView(part, factory, Modifier.fillMaxSize(), update = { view ->
            val block = view.tag as? BlockState
            if (block != null) block.touch.interacting = interacting
            else view.setOnTouchListener(if (interacting) inlineTouch else null)
            bridge = bind(view)
        })
        if (!interacting) {
            Box(Modifier.matchParentSize().clickable(
                interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
                indication = null, onClickLabel = L.components.markdown.interact, onClick = activate
            ))
        }
    }
}

@Composable
internal fun InlineHeader(
    title: String, app: Boolean, tab: Int, select: (Int) -> Unit,
    interacting: Boolean, toggle: (() -> Unit)?, action: () -> Unit, open: () -> Unit,
    copied: Boolean = false, collapsed: Boolean = false, fold: (() -> Unit)? = null
) {
    val accent = LocalWindowColors.current.accentAlt
    val colors = MaterialTheme.colorScheme
    Row(
        Modifier.fillMaxWidth().height(40.dp).background(colors.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(if (app) Icons.Outlined.Widgets else Icons.Outlined.AccountTree, null, Modifier.size(16.dp), accent)
        Spacer(Modifier.width(5.dp))
        Text(title, Modifier.weight(1f), fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (!collapsed) {
            Row(Modifier.clip(CircleShape).background(colors.surface).padding(2.dp)
                .selectableGroup()) {
                listOf(L.components.markdown.view, L.common.code).forEachIndexed { index, label ->
                    Text(label, Modifier.clip(CircleShape)
                        .background(if (tab == index) colors.primaryContainer else Color.Transparent)
                        .selectable(tab == index, role = Role.Tab) { select(index) }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                        color = if (tab == index) colors.onPrimaryContainer else colors.onSurface,
                        fontSize = 11.sp, lineHeight = 15.sp, maxLines = 1)
                }
            }
            if (toggle != null) {
                IconButton(toggle, Modifier.size(30.dp).clip(CircleShape)
                    .background(if (interacting) accent.copy(alpha = 0.16f) else Color.Transparent)) {
                    Icon(if (interacting) Icons.Outlined.LockOpen else Icons.Outlined.TouchApp,
                        if (interacting) L.components.markdown.preview else L.components.markdown.interact,
                        Modifier.size(17.dp), if (interacting) accent else colors.onSurface)
                }
            }
            IconButton(action, Modifier.size(30.dp)) {
                Icon(when {
                    app -> Icons.Default.Refresh
                    copied -> Icons.Default.Check
                    else -> Icons.Outlined.ContentCopy
                }, when {
                    app -> L.components.interactiveUiView.restartApp
                    copied -> L.common.copied
                    else -> L.common.copy
                }, Modifier.size(16.dp))
            }
        }
        if (fold != null) {
            IconButton(fold, Modifier.size(30.dp)) {
                Icon(if (collapsed) Icons.Default.ExpandMore else Icons.Default.ExpandLess,
                    if (collapsed) L.common.expand else L.common.collapse, Modifier.size(18.dp))
            }
        }
        if (collapsed) {
            Text(L.common.open, Modifier.clickable(onClick = open).padding(8.dp), color = accent, fontSize = 12.sp)
        } else {
            IconButton(open, Modifier.size(30.dp)) {
                Icon(Icons.Outlined.OpenInFull, L.components.interactiveUiView.openFullscreen, Modifier.size(16.dp), accent)
            }
        }
    }
}

/**
 * An ```html_app card. One page ([htmlCode]), a site of several files written in the chat ([files], opened at
 * [entry]), or a site on disk ([sitePath], read through the bridge). [complete]: false while the block (or one of its
 * files) is still streaming in: the card waits instead of reloading the page on every token.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun InteractiveUiView(
    htmlCode: String,
    title: String = L.components.interactiveUiView.interactiveApp,
    files: Map<String, String> = emptyMap(),
    entry: String = "",
    sitePath: String = "",
    complete: Boolean = true,
    modifier: Modifier = Modifier
) {
    val isDark = isAppInDarkTheme()
    val windowColors = LocalWindowColors.current
    var isFullscreen by remember { mutableStateOf(false) }
    var selectedTab by remember { mutableStateOf(0) } // 0 = App, 1 = Code
    var reloadKey by remember { mutableIntStateOf(0) }
    var interacting by remember { mutableStateOf(false) }
    var collapsed by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    // "Run now" on the waiting card (e.g. a reply that stopped before its closing ```)
    var runAnyway by remember { mutableStateOf(false) }
    val ready = complete || runAnyway
    val multi = files.isNotEmpty() && entry.isNotEmpty()
    val onDisk = sitePath.isNotEmpty()

    val displayTitle = remember(title, htmlCode, files, entry) {
        if (title.isBlank() || title == L.components.interactiveUiView.interactiveApp ||
            title == L.components.markdown.interactiveApp) {
            pageTitle(files[entry] ?: htmlCode)
                ?.takeIf { it.isNotBlank() } ?: L.components.interactiveUiView.interactiveApp
        } else title
    }

    // each block its own origin, so one chat's block can't read another's localStorage or cookies. From its code (a
    // site: its first page, so a file arriving later keeps the origin), or from its path on disk (stable across edits)
    val blockOrigin = remember(htmlCode, sitePath) {
        if (onDisk) "https://d" + Integer.toHexString(sitePath.hashCode()) + Integer.toHexString(sitePath.length) + ".antigravity.local/"
        else "https://b" + Integer.toHexString(htmlCode.hashCode()) + Integer.toHexString(htmlCode.length) + ".antigravity.local/"
    }
    val fullHtml = remember(htmlCode, isDark, reloadKey) { themedPage(htmlCode, isDark) }
    val site: BlockSite? = remember(files, entry, sitePath, isDark) {
        when {
            onDisk -> DiskSite(sitePath)
            multi -> InlineSite(files, entry) { themedPage(it, isDark) }
            else -> null
        }
    }
    val pageKey = "$reloadKey:$isDark:" + when {
        onDisk -> sitePath
        multi -> "${files.hashCode()}:${files.size}"
        else -> "${fullHtml.hashCode()}:${fullHtml.length}"
    }
    val load: (WebView) -> Unit = { view ->
        if (site != null) view.loadUrl(blockOrigin + site.startUrlPath)
        else view.loadDataWithBaseURL(blockOrigin, fullHtml, "text/html", "UTF-8", null)
    }
    val subtitle = when {
        onDisk -> sitePath.substringAfterLast('/')
        multi -> L.components.interactiveUiView.countFiles(files.size)
        else -> null
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = if (interacting) BorderStroke(1.5.dp, windowColors.accentAlt.copy(alpha = 0.55f))
            else BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            InlineHeader(
                displayTitle + (subtitle?.let { " · $it" } ?: ""), true, selectedTab,
                select = { selectedTab = it; interacting = false },
                interacting = interacting,
                toggle = if (selectedTab == 0 && ready) ({ interacting = !interacting }) else null,
                action = { reloadKey++ },
                open = { runAnyway = true; isFullscreen = true },
                collapsed = collapsed, fold = { collapsed = !collapsed; interacting = false }
            )
            if (collapsed) return@Column
            if (selectedTab == 0 && !ready) {
                // still streaming in: one load at the end instead of one per token
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(14.dp),
                            strokeWidth = 2.dp,
                            color = windowColors.primary
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = L.components.interactiveUiView.buildingTheApp,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                        )
                    }
                    if (multi) {
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = files.keys.joinToString(" · "),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    TextButton(onClick = { runAnyway = true }) {
                        Text(L.components.interactiveUiView.runNow, color = windowColors.primary, fontSize = 12.sp)
                    }
                }
            } else if (selectedTab == 0) {
                InlineCanvas(
                    "app", interacting, { interacting = true }, 160, 160, 460,
                    factory = { ctx -> newBlockWebView(ctx, blockOrigin, kept = true, zoom = true) },
                    bind = { view ->
                        updateBlockWebView(view, blockOrigin, site, pageKey, load)
                        checkNotNull((view.tag as BlockState).client.heightBridge)
                    }
                )
            } else {
                // Source Code Inspector
                Column(modifier = Modifier.fillMaxWidth()) {
                    when {
                        multi -> {
                            var shown by remember(files.keys) { mutableStateOf(entry) }
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState())
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                files.keys.forEach { name ->
                                    val on = name == shown
                                    Box(
                                        modifier = Modifier
                                            .clip(RoundedCornerShape(6.dp))
                                            .background(if (on) windowColors.primary else MaterialTheme.colorScheme.surface)
                                            .clickable { shown = name }
                                            .padding(horizontal = 8.dp, vertical = 3.dp)
                                    ) {
                                        Text(
                                            text = name,
                                            fontSize = 11.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = if (on) Color.White else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                                        )
                                    }
                                }
                            }
                            CodeBlock(code = files[shown] ?: files.getValue(entry), language = siteLanguage(shown))
                        }
                        onDisk -> CodeBlock(code = sitePath, language = "text")
                        else -> CodeBlock(code = htmlCode, language = "html")
                    }
                }
            }
        }
    }

    // Fullscreen Immersive Dialog for Games & Large Apps
    if (isFullscreen) {
        Dialog(
            onDismissRequest = { isFullscreen = false },
            properties = DialogProperties(usePlatformDefaultWidth = false)
        ) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = MaterialTheme.colorScheme.background
            ) {
                Column(modifier = Modifier.fillMaxSize()) {
                    // Fullscreen Top Bar
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .statusBarsPadding()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f, fill = false)) {
                            Icon(
                                imageVector = Icons.Default.SmartButton,
                                contentDescription = null,
                                tint = windowColors.primary,
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = displayTitle + (subtitle?.let { " · $it" } ?: ""),
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }

                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { reloadKey++ }) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = L.components.interactiveUiView.restartApp,
                                    tint = MaterialTheme.colorScheme.onSurface
                                )
                            }
                            IconButton(onClick = { isFullscreen = false }) {
                                Icon(
                                    imageVector = Icons.Default.FullscreenExit,
                                    contentDescription = L.components.interactiveUiView.exitFullscreen,
                                    tint = windowColors.primary
                                )
                            }
                        }
                    }

                    // Fullscreen WebView Canvas
                    Box(modifier = Modifier.fillMaxSize()) {
                        key(reloadKey, isDark) {
                            AndroidView(
                                factory = { ctx -> newBlockWebView(ctx, blockOrigin, kept = false, zoom = true) },
                                update = { view -> updateBlockWebView(view, blockOrigin, site, pageKey, load) },
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }
                }
            }
        }
    }
}

/** A one-page block (or a site's .html fragment) as a full page, with the chat's theme colours as CSS variables. */
private fun pageTitle(html: String): String? {
    var cursor = 0
    while (true) {
        val start = html.indexOf("<title", cursor, ignoreCase = true)
        if (start < 0) return null
        cursor = start + 6
        val next = html.getOrNull(cursor) ?: return null
        if (next == '>' || next.isWhitespace()) break
    }
    val end = html.indexOf('>', cursor)
    if (end < 0) return null
    var closeCursor = end + 1
    var close = -1
    while (true) {
        val hit = html.indexOf("</title", closeCursor, ignoreCase = true)
        if (hit < 0) return null
        var after = hit + 7
        while (after < html.length && html[after].isWhitespace()) after++
        if (html.getOrNull(after) == '>') {
            close = hit
            break
        }
        closeCursor = hit + 7
    }
    return android.text.Html.fromHtml(html.substring(end + 1, close), 0).toString().trim()
}

private fun themedPage(code: String, isDark: Boolean): String {
    if (code.trimStart().startsWith("<!DOCTYPE", ignoreCase = true) || code.trimStart().startsWith("<html", ignoreCase = true)) {
        return code
    }
    val primaryHex = if (isDark) "#E07A5F" else "#D97757"
    val bgHex = if (isDark) "#1E1E1E" else "#F7F7F8"
    val textHex = if (isDark) "#ECECF1" else "#1A1A1A"
    val cardBgHex = if (isDark) "#2A2A2A" else "#FFFFFF"
    val borderHex = if (isDark) "#3A3A3A" else "#E5E5E5"
    return """
        <!DOCTYPE html>
        <html>
        <head>
            <meta charset="UTF-8">
            <meta name="viewport" content="width=device-width, initial-scale=1.0, maximum-scale=3.0, user-scalable=yes">
            <style>
                :root {
                    --primary: $primaryHex;
                    --bg: $bgHex;
                    --text: $textHex;
                    --card-bg: $cardBgHex;
                    --border: $borderHex;
                }
                * { box-sizing: border-box; margin: 0; padding: 0; }
                body {
                    background-color: var(--bg);
                    color: var(--text);
                    font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, Oxygen, Ubuntu, Cantarell, sans-serif;
                    padding: 12px;
                    display: flex;
                    flex-direction: column;
                    align-items: center;
                    justify-content: center;
                }
                button, input, select, textarea {
                    font-family: inherit;
                }
            </style>
        </head>
        <body>
            $code
        </body>
        </html>
    """.trimIndent()
}

/** What a block's WebView serves and shows now: a kept view outlives the composition that made it. */
private class BlockState(val client: BlockClient, val touch: BlockTouch) {
    var pageKey: String? = null
}

@SuppressLint("SetJavaScriptEnabled")
private fun newBlockWebView(ctx: Context, origin: String, kept: Boolean, zoom: Boolean): WebView = WebView(ctx).apply {
    // no hardware layer: a WebView already draws on the GPU, and a layer of its own is one more full-size off-screen
    // copy, made again each time the card scrolls back on screen (and redrawn whenever the page changes)
    setBackgroundColor(android.graphics.Color.TRANSPARENT)
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        loadWithOverviewMode = true
        useWideViewPort = true
        builtInZoomControls = zoom
        displayZoomControls = false
        cacheMode = WebSettings.LOAD_NO_CACHE
    }
    webChromeClient = WebChromeClient()
    val client = BlockClient(origin, kept)
    webViewClient = client
    val touch = BlockTouch(kept)
    tag = BlockState(client, touch)
    setOnTouchListener(touch)
    if (kept) client.heightBridge = InlineHeight(this)
    installBlockBridge(this, ctx, origin, touch)
}

/** Points the view at the current files and loads the page only when it changed (a kept view comes back running). */
private fun updateBlockWebView(view: WebView, origin: String, site: BlockSite?, pageKey: String, load: (WebView) -> Unit) {
    val state = view.tag as? BlockState
    if (state == null) {
        load(view)
        return
    }
    state.client.origin = origin
    state.client.site = site
    if (state.pageKey != pageKey) {
        state.pageKey = pageKey
        load(view)
    }
}

/**
 * The block page stays the block page: it can't navigate itself (or be navigated by a script) to another site, where
 * it would keep the antiGemini bridge. A web link the user taps opens in the browser; any other scheme is dropped.
 * Frames inside the block load as before. [kept]: the chat's own view (a dead renderer is handed to the cache).
 * [site]: a site of several files, served at [origin] (pages of the site navigate inside the block).
 */
private class BlockClient(@Volatile var origin: String, private val kept: Boolean) : WebViewClient() {
    @Volatile var site: BlockSite? = null
    var heightBridge: InlineHeight? = null

    override fun onPageFinished(view: WebView, url: String?) {
        if (!kept) return
        view.evaluateJavascript("""
            (() => {
                if (window.__kirinoSizing || !document.body || !window.KirinoHeight) return;
                window.__kirinoSizing = true;
                let timer, last = 0;
                function measure() {
                    const body = document.body;
                    const css = getComputedStyle(body);
                    // Root scrollHeight includes the old viewport even after content shrinks.
                    const height = Math.max(body.getBoundingClientRect().height, body.scrollHeight)
                        + (parseFloat(css.marginTop) || 0) + (parseFloat(css.marginBottom) || 0);
                    if (height > 0 && Math.abs(height - last) >= 2) {
                        last = height;
                        KirinoHeight.report(Math.ceil(height));
                    }
                }
                function schedule() {
                    clearTimeout(timer);
                    timer = setTimeout(measure, 140);
                }
                measure();
                window.addEventListener('resize', schedule);
                window.addEventListener('load', schedule);
                const observer = new ResizeObserver(schedule);
                observer.observe(document.body);
                observer.observe(document.documentElement);
            })();
        """.trimIndent(), null)
    }


    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val s = site ?: return null
        if (!request.url.toString().startsWith(origin)) return null
        val path = (request.url.path ?: "").removePrefix("/")
        return runCatching { s.serve(path, request) }.getOrElse { siteError(500, it.message ?: "Error") }
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return false
        val url = request.url
        if (url.toString().startsWith(origin)) return false
        val scheme = url.scheme?.lowercase()
        if (request.hasGesture() && (scheme == "http" || scheme == "https")) {
            runCatching {
                view.context.startActivity(Intent(Intent.ACTION_VIEW, url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
        return true
    }

    // a dead renderer would otherwise crash the app (all of its WebViews share one): the chat's view is dropped and built
    // again by the cache; the fullscreen one is destroyed (closing it and opening it again builds a new one)
    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        ChatWebViewCache.onRendererGone(view)
        return true
    }
}

/**
 * window.antiGemini (showToast, copyToClipboard) for the block's own page only. Where the WebView can, it is a message
 * channel limited to the block's origin and its top frame, so iframes inside the block (other sites, or srcdoc) never
 * get it; old WebViews fall back to the JavascriptInterface (every frame, but it only toasts, and copies after a tap).
 */
private fun installBlockBridge(view: WebView, context: Context, origin: String, touch: BlockTouch) {
    val bridge = InteractiveUiJsBridge(context, touch) { msg -> Toast.makeText(context, msg, Toast.LENGTH_SHORT).show() }
    val rule = setOf(origin.trimEnd('/'))
    if (androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.WEB_MESSAGE_LISTENER) &&
        androidx.webkit.WebViewFeature.isFeatureSupported(androidx.webkit.WebViewFeature.DOCUMENT_START_SCRIPT)
    ) {
        androidx.webkit.WebViewCompat.addWebMessageListener(view, "__agBlock", rule) { _, message, _, isMainFrame, _ ->
            if (!isMainFrame) return@addWebMessageListener
            val o = runCatching { org.json.JSONObject(message.data ?: "") }.getOrNull() ?: return@addWebMessageListener
            when (o.optString("m")) {
                "toast" -> bridge.showToast(o.optString("t"))
                "copy" -> bridge.copyToClipboard(o.optString("t"))
            }
        }
        androidx.webkit.WebViewCompat.addDocumentStartJavaScript(
            view,
            "window.antiGemini={showToast:function(t){__agBlock.postMessage(JSON.stringify({m:'toast',t:String(t)}))}," +
                "copyToClipboard:function(t){__agBlock.postMessage(JSON.stringify({m:'copy',t:String(t)}))}};",
            rule
        )
    } else {
        view.addJavascriptInterface(bridge, "antiGemini")
    }
}
