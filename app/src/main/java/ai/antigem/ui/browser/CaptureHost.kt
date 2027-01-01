package ai.antigem.ui.browser

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.PixelFormat
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import ai.antigem.ui.overlay.canOverlay
import ai.antigem.ui.overlay.overlayParams
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A window for capturing a WebView that is not on screen.
 *
 * Chromium only produces a frame for a WebView attached to a visible window. A hidden
 * Activity window, or a WebView that was never attached, makes WebView.draw() fill the
 * canvas with the page background instead of its content (white, or black for dark pages).
 * The host is therefore added to the live Activity's root overlay when that window is
 * visible (the browser sits behind another in-app page), and to a temporary transparent
 * application overlay window when the app itself is in the background.
 */
// ViewGroupOverlay participates in drawing but receives no input. Keep the view
// in window coordinates and discard the layer only at compositing time.
internal class CaptureHost(view: WebView, private var original: ViewGroup?, context: Context = view.context) : FrameLayout(context) {
    fun release(container: ViewGroup) {
        if (original === container) original = null
    }

    fun canRestore(parent: ViewGroup, root: ViewGroup?) =
        original === parent && parent.isAttachedToWindow && parent.rootView === root

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    override fun dispatchDraw(canvas: Canvas) {
        val save = canvas.saveLayerAlpha(0f, 0f, width.toFloat(), height.toFloat(), 0)
        try {
            super.dispatchDraw(canvas)
        } finally {
            canvas.restoreToCount(save)
        }
    }
}

/**
 * True when the tab is really on screen: the browser screen shows it and its WebView is
 * attached to a visible window. [BrowserTabSession.isOnScreen] is Compose state and stays
 * true while the whole app is in the background. Call on the main thread.
 */
internal fun BrowserTabSession.isVisibleOnScreen(): Boolean {
    val view = webView ?: return false
    return isOnScreen && view.isAttachedToWindow && view.isShown && view.windowVisibility == View.VISIBLE
}

/**
 * Runs [block] with [view] attached to a window Chromium can draw into.
 *
 * Nothing is moved when the view is already visible on screen. Otherwise the view is
 * briefly hosted (and resumed) for the draw, then restored to its original container and
 * playback state.
 */
internal suspend fun <T> BrowserTabSession.withCaptureHost(view: WebView, block: suspend () -> T): T {
    if (isVisibleOnScreen()) return block()
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) return block()
    val parent = view.parent as? ViewGroup
    val root = parent?.rootView as? ViewGroup
    val activityRoot = root?.takeIf { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }
    val appContext = view.context.applicationContext ?: view.context
    val useOverlay = activityRoot == null
    if (useOverlay && !appContext.canOverlay()) return block()

    val host = CaptureHost(view, parent, if (useOverlay) appContext else view.context)
    val index = if (parent != null) parent.indexOfChild(view) else -1
    val params = view.layoutParams
    var windowManager: WindowManager? = null
    var captureStarted = false
    captureOwnsView = true
    try {
        if (useOverlay) {
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return block()
            val overlay = overlayParams(
                width, height,
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                    WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
                "Kirino browser capture"
            ).apply {
                format = PixelFormat.TRANSLUCENT
                // Invisible, but still a visible window to Chromium so the page renders.
                alpha = 0f
            }
            if (runCatching { wm.addView(host, overlay) }.isFailure) {
                runCatching { wm.removeView(host) }
                return block()
            }
            windowManager = wm
        } else {
            try {
                activityRoot!!.overlay.add(host)
            } catch (_: Throwable) {
                return block()
            }
        }
        parent?.removeView(view)
        host.addView(view, width, height)
        host.measure(
            View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
        )
        host.layout(0, 0, width, height)
        captureStarted = true
        beginCapturePlayback()
        // A WebView moved into a window is attached on the next traversal.
        withTimeoutOrNull(300L) {
            while (webView !== view || view.parent !== host || !view.isAttachedToWindow) delay(8)
        }
        val ready = CompletableDeferred<Unit>()
        view.invalidate()
        withTimeoutOrNull(900L) {
            delay(64)
            if (webView === view && view.parent === host && view.isAttachedToWindow) {
                runCatching {
                    view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) { ready.complete(Unit) }
                    })
                }.onFailure { ready.complete(Unit) }
                ready.await()
                delay(32)
            }
        }
        return block()
    } finally {
        try {
            if (view.parent === host) host.removeView(view)
            if (webView === view && view.parent == null && parent != null && index >= 0 && host.canRestore(parent, root)) {
                parent.addView(view, index.coerceIn(0, parent.childCount), params)
            }
        } finally {
            if (captureStarted) endCapturePlayback()
            captureOwnsView = false
            val wm = windowManager
            if (wm != null) {
                if (runCatching { wm.removeViewImmediate(host) }.isFailure) {
                    runCatching { wm.removeView(host) }
                }
            } else {
                runCatching { activityRoot?.overlay?.remove(host) }
            }
        }
    }
}

/**
 * True when every pixel of the frame equals the first one: no page content was drawn.
 * Covers a fully transparent frame, a solid white page, and the solid background colour
 * WebView fills with when Chromium could not draw (black for dark pages or dark web pages).
 */
internal fun uniformPixels(width: Int, height: Int, readRow: (y: Int, out: IntArray) -> Unit): Boolean {
    if (width <= 0 || height <= 0) return true
    val row = IntArray(width)
    readRow(0, row)
    val first = row[0]
    for (x in 1 until width) if (row[x] != first) return false
    for (y in 1 until height) {
        readRow(y, row)
        for (x in 0 until width) if (row[x] != first) return false
    }
    return true
}

// A retry/failure hint only. Solid pages (including about:blank) are valid results when on screen.
internal fun Bitmap.looksBlank(): Boolean {
    if (width <= 0 || height <= 0) return true
    return uniformPixels(width, height) { y, out -> getPixels(out, 0, width, 0, y, width, 1) }
}
