package ai.antigem.ui.browser

import android.content.Context
import android.app.Presentation
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.os.Handler
import android.os.Looper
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
internal class CaptureUnavailable(message: String) : IllegalStateException(message)

/** Retry once, after the first host has restored the view and released its window. */
internal suspend fun <T> captureWithRecovery(current: () -> Boolean, attempt: suspend (Boolean) -> T): T {
    return try {
        attempt(false)
    } catch (failure: CaptureUnavailable) {
        delay(120)
        if (!current()) throw failure
        attempt(true)
    }
}

/** Own-content display only. Drain the compositor queue while WebView.draw reads the page. */
private class PrivateWindow {
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    fun show(context: Context, host: CaptureHost, width: Int, height: Int) {
        val output = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = output
        output.setOnImageAvailableListener({ source ->
            if (reader === source) source.acquireLatestImage()?.close()
        }, Handler(Looper.getMainLooper()))
        val screen = context.getSystemService(DisplayManager::class.java)?.createVirtualDisplay(
            "Kirino page capture", width, height, context.resources.displayMetrics.densityDpi,
            output.surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY or
                DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION
        ) ?: throw CaptureUnavailable("Android could not create a private browser display.")
        display = screen
        val dialog = Presentation(context, screen.display, android.R.style.Theme_Material_NoActionBar_Fullscreen)
        presentation = dialog
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED or
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        dialog.setContentView(host)
        dialog.show()
    }

    fun close() {
        runCatching { presentation?.dismiss() }
        runCatching { display?.release() }
        val output = reader
        reader = null
        output?.close()
    }
}

internal suspend fun <T> BrowserTabSession.withCaptureHost(view: WebView, retry: Boolean, block: suspend () -> T): T {
    if (isVisibleOnScreen()) return block()
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) return block()
    val parent = view.parent as? ViewGroup
    val root = parent?.rootView as? ViewGroup
    val activityRoot = root?.takeIf { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }
    val appContext = view.context.applicationContext ?: view.context
    val useOverlay = activityRoot == null
    val privateWindow = if (retry || (useOverlay && !appContext.canOverlay())) PrivateWindow() else null

    val host = CaptureHost(view, parent, if (useOverlay) appContext else view.context)
    val index = if (parent != null) parent.indexOfChild(view) else -1
    val params = view.layoutParams
    var windowManager: WindowManager? = null
    var captureStarted = false
    captureOwnsView = true
    try {
        if (privateWindow != null) {
            try {
                privateWindow.show(appContext, host, width, height)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                throw CaptureUnavailable("Private browser display unavailable. Bring Kirino to the front and retry.")
            }
        } else if (useOverlay) {
            val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager
                ?: throw CaptureUnavailable("No browser window manager.")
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
                throw CaptureUnavailable("Browser overlay unavailable.")
            }
            windowManager = wm
        } else {
            try {
                activityRoot!!.overlay.add(host)
            } catch (_: Throwable) {
                throw CaptureUnavailable("Browser activity window unavailable.")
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
        fun attached() = webView === view && view.parent === host && view.isAttachedToWindow &&
            view.isShown && view.windowVisibility == View.VISIBLE
        withTimeoutOrNull(500L) {
            while (!attached()) delay(16)
        } ?: throw CaptureUnavailable("Browser window did not become visible.")
        val ready = CompletableDeferred<Unit>()
        view.invalidate()
        view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
            override fun onComplete(requestId: Long) { ready.complete(Unit) }
        })
        withTimeoutOrNull(if (retry) 1800L else 900L) { ready.await() }
            ?: throw CaptureUnavailable("WebView did not confirm a rendered frame. Bring Kirino to the front and retry.")
        if (!attached()) throw CaptureUnavailable("Browser window changed during capture.")
        return block()
    } finally {
        try {
            if (view.parent === host) host.removeView(view)
            if (webView === view && view.parent == null && parent != null && index >= 0 && host.canRestore(parent, root)) {
                parent.addView(view, index.coerceIn(0, parent.childCount), params)
            }
        } finally {
            try {
                if (captureStarted) endCapturePlayback()
            } finally {
                captureOwnsView = false
                privateWindow?.close()
                removeCaptureWindow(windowManager, host, activityRoot)
            }
        }
    }
}

private fun removeCaptureWindow(windowManager: WindowManager?, host: CaptureHost, activityRoot: ViewGroup?) {
            val wm = windowManager
            if (wm != null) {
                if (runCatching { wm.removeViewImmediate(host) }.isFailure) {
                    runCatching { wm.removeView(host) }
                }
            } else {
                runCatching { activityRoot?.overlay?.remove(host) }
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
