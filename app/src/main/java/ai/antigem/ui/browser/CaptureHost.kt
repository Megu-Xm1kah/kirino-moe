package ai.antigem.ui.browser

import android.content.Context
import android.app.Presentation
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
internal class CaptureHost(
    private var original: ViewGroup?,
    context: Context,
    private val privateDisplay: Boolean
) : FrameLayout(context) {
    fun release(container: ViewGroup) {
        if (original === container) original = null
    }

    fun canRestore(parent: ViewGroup, root: ViewGroup?) =
        original === parent && parent.isAttachedToWindow && parent.rootView === root

    init {
        descendantFocusability = FOCUS_BLOCK_DESCENDANTS
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }

    private var markFrame = false

    fun requestMarkedFrame() {
        markFrame = true
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (privateDisplay) {
            super.dispatchDraw(canvas)
            // One extra row belongs to the host alone. A queued pre-request buffer
            // cannot contain this mark. The WebView and returned bitmap exclude it.
            if (markFrame) {
                val paint = android.graphics.Paint()
                paint.color = android.graphics.Color.MAGENTA
                canvas.drawRect(0f, height - 1f, width.toFloat(), height.toFloat(), paint)
            }
            return
        }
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
    private var waiting: CompletableDeferred<Image>? = null
    private var display: VirtualDisplay? = null
    private var presentation: Presentation? = null

    fun show(context: Context, host: CaptureHost, width: Int, height: Int) {
        val output = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        reader = output
        output.setOnImageAvailableListener({ source ->
            if (reader === source) {
                val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
                val request = waiting
                if (request == null || request.isCompleted || !image.hasCaptureMark() ||
                    !request.complete(image)) image.close()
            }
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
        dialog.window?.setLayout(width, height)
        dialog.show()
    }

    // Read only this display's own content, never the activity or a device screen.
    private fun Image.hasCaptureMark(): Boolean {
        val plane = planes.singleOrNull() ?: return false
        val offset = (height - 1) * plane.rowStride
        val bytes = plane.buffer
        return plane.pixelStride == 4 && offset >= 0 && offset <= bytes.limit() - 4 &&
            bytes.get(offset).toInt() == -1 && bytes.get(offset + 1).toInt() == 0 &&
            bytes.get(offset + 2).toInt() == -1 && bytes.get(offset + 3).toInt() == -1
    }

    suspend fun copyViewport(host: CaptureHost, view: WebView, target: Bitmap): Boolean {
        val position = IntArray(2)
        view.getLocationOnScreen(position)
        if (position.any { it != 0 } || view.width != target.width || view.height != target.height) return false
        val next = CompletableDeferred<Image>()
        waiting = next
        try {
            view.invalidate()
            host.requestMarkedFrame()
            val image = withTimeoutOrNull(350L) { next.await() } ?: return false
            return withContext(Dispatchers.Default) {
                val plane = image.planes.singleOrNull() ?: return@withContext false
                val bytes = plane.buffer
                val row = target.rowBytes
                if (image.width != target.width || image.height != target.height + 1 ||
                    plane.pixelStride != 4 || plane.rowStride < row) return@withContext false
                if (plane.rowStride == row) {
                    target.copyPixelsFromBuffer(bytes)
                } else {
                    val packed = java.nio.ByteBuffer.allocate(target.byteCount)
                    for (y in 0 until target.height) {
                        val start = y * plane.rowStride
                        bytes.limit(start + row)
                        bytes.position(start)
                        packed.put(bytes)
                    }
                    packed.rewind()
                    target.copyPixelsFromBuffer(packed)
                }
                true
            }
        } finally {
            waiting = null
            // A timeout can win the race after the listener transferred ownership.
            if (next.isCompleted) next.await().close()
        }
    }

    fun close() {
        runCatching { presentation?.dismiss() }
        runCatching { display?.release() }
        val output = reader
        reader = null
        output?.close()
    }
}

/** Keep the host attached until drawing and validation finish. */
internal suspend fun <T> BrowserTabSession.withCaptureHost(
    view: WebView,
    retry: Boolean,
    block: suspend (Boolean, suspend (Bitmap) -> Boolean) -> T
): T {
    if (isVisibleOnScreen()) {
        awaitVisualFrame(view)
        if (!isVisibleOnScreen() || webView !== view)
            throw CaptureUnavailable("Visible browser window changed during capture.")
        return block(true) { false }
    }
    val width = view.width
    val height = view.height
    if (width <= 0 || height <= 0) throw CaptureUnavailable("Empty browser viewport.")
    val parent = view.parent as? ViewGroup
    val root = parent?.rootView as? ViewGroup
    val activityRoot = root?.takeIf { it.isAttachedToWindow && it.windowVisibility == View.VISIBLE }
    val appContext = view.context.applicationContext ?: view.context
    val useOverlay = activityRoot == null
    val privateWindow = if (retry || (useOverlay && !appContext.canOverlay())) PrivateWindow() else null

    val hostHeight = if (privateWindow == null) height else height + 1
    val host = CaptureHost(parent, if (useOverlay) appContext else view.context, privateWindow != null)
    val index = if (parent != null) parent.indexOfChild(view) else -1
    val params = view.layoutParams
    var windowManager: WindowManager? = null
    var captureStarted = false
    captureOwnsView = true
    try {
        if (privateWindow != null) {
            try {
                privateWindow.show(appContext, host, width, hostHeight)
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
            View.MeasureSpec.makeMeasureSpec(hostHeight, View.MeasureSpec.EXACTLY)
        )
        host.layout(0, 0, width, hostHeight)
        captureStarted = true
        beginCapturePlayback()
        // A WebView moved into a window is attached on the next traversal.
        fun attached() = webView === view && view.parent === host && view.isAttachedToWindow &&
            view.isShown && view.windowVisibility == View.VISIBLE
        withTimeoutOrNull(500L) {
            while (!attached()) delay(16)
        } ?: throw CaptureUnavailable("Browser window did not become visible.")
        awaitVisualFrame(view, if (retry && privateWindow != null) 1800L else 800L)
        if (!attached() || host.width != width || host.height != hostHeight)
            throw CaptureUnavailable("Browser window changed during capture.")
        return block(true) { target ->
            privateWindow?.copyViewport(host, view, target) == true && attached()
        }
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

private fun requireVisualFrame(ready: Boolean) {
    if (!ready) throw CaptureUnavailable("WebView did not confirm a fresh frame before timeout.")
}

private suspend fun awaitVisualFrame(view: WebView, timeoutMs: Long = 800L) {
    val ready = CompletableDeferred<Unit>()
    view.invalidate()
    view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
        override fun onComplete(requestId: Long) { ready.complete(Unit) }
    })
    requireVisualFrame(withTimeoutOrNull(timeoutMs) { ready.await() } != null)
}

private fun removeCaptureWindow(windowManager: WindowManager?, host: CaptureHost, activityRoot: ViewGroup?) {
    if (windowManager != null) {
        if (runCatching { windowManager.removeViewImmediate(host) }.isFailure) {
            runCatching { windowManager.removeView(host) }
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

internal suspend fun freshCapture(
    ready: Boolean,
    fullPage: Boolean,
    draw: suspend () -> Boolean,
    copyViewport: suspend () -> Boolean
): Boolean {
    // The private host marker identifies a buffer, never Chromium readiness.
    requireVisualFrame(ready)
    return draw() || (!fullPage && copyViewport())
}

internal fun matchesSolidBackground(pixel: Int, evidence: String?): Boolean =
    pixel ushr 24 == 255 && evidence?.toIntOrNull() == (pixel and 0xffffff)

// Only certify a plain background when no visible foreground intersects the capture.
// Fail closed on complex painting, excessive DOM work or missing renderer evidence.
internal fun solidBackgroundScript(fullPage: Boolean) = """
    (() => {
      const body = document.body, root = document.documentElement;
      if (!body || document.readyState !== 'complete') return null;
      const vp = window.visualViewport;
      const full = $fullPage;
      const left = full ? -window.scrollX : vp.offsetLeft;
      const top = full ? -window.scrollY : vp.offsetTop;
      const right = left + (full ? Math.max(root.scrollWidth, body.scrollWidth, innerWidth) : vp.width);
      const bottom = top + (full ? Math.max(root.scrollHeight, body.scrollHeight, innerHeight) : vp.height);
      if (!(right > left && bottom > top)) return null;
      const intersects = r => r.width && r.height && (full ||
        (r.bottom > top && r.top < bottom && r.right > left && r.left < right));
      const covers = r => r.left <= left && r.top <= top && r.right >= right && r.bottom >= bottom;
      const transparent = 'rgba(0, 0, 0, 0)';
      const complex = s => s.transform !== 'none' || s.clipPath !== 'none' ||
        (s.clip && s.clip !== 'auto') || (s.maskImage || s.webkitMaskImage || 'none') !== 'none' ||
        s.mixBlendMode !== 'normal' || s.filter !== 'none' || s.opacity !== '1' ||
        s.borderRadius !== '0px' || s.perspective !== 'none' ||
        [s.rotate, s.scale, s.translate].some(v => v && v !== 'none');
      function paintsCapture(n, s) {
        const rects = n.getClientRects();
        if (rects.length !== 1 || !covers(rects[0]) || s.backgroundClip !== 'border-box' ||
            parseInt(s.zIndex, 10) < 0) return false;
        for (let p = n.parentElement; p; p = p.parentElement) {
          const a = getComputedStyle(p);
          if (complex(a) || a.contain !== 'none' || parseInt(a.zIndex, 10) < 0 ||
              (p !== root && (a.overflowX !== 'visible' || a.overflowY !== 'visible'))) return false;
        }
        return true;
      }
      const walker = document.createTreeWalker(root, NodeFilter.SHOW_ELEMENT | NodeFilter.SHOW_TEXT);
      const range = document.createRange();
      let background = 'rgb(255, 255, 255)', count = 0, painted = false;
      for (let n = root; n; n = walker.nextNode()) {
        if (++count > 2500) return null;
        if (n.nodeType === 3) {
          if (!n.data.trim()) continue;
          range.selectNodeContents(n);
          if (Array.from(range.getClientRects()).some(intersects)) return null;
          continue;
        }
        if (n !== root && n !== body && !intersects(n.getBoundingClientRect())) continue;
        const s = getComputedStyle(n);
        if (s.display === 'none' || s.visibility === 'hidden') continue;
        if (n.matches('img,video,iframe,canvas,svg,object,embed,input,button,select,textarea,hr') ||
            n.shadowRoot || s.backgroundImage !== 'none' || s.boxShadow !== 'none' ||
            complex(s) || s.outlineStyle !== 'none' || s.display === 'list-item' ||
            ['Top','Right','Bottom','Left'].some(side => parseFloat(s['border'+side+'Width'])) ||
            ['::before','::after'].some(p => getComputedStyle(n,p).content !== 'none')) return null;
        if (s.backgroundColor === transparent) continue;
        if (!s.backgroundColor.startsWith('rgb(')) return null;
        // HTML propagates the body's background to a transparent document canvas.
        const canvas = n === root || (n === body && getComputedStyle(root).backgroundColor === transparent &&
          s.contain === 'none' && getComputedStyle(root).contain === 'none');
        if (!canvas) {
          // Never let a later covering box erase evidence of another painted layer.
          if (s.backgroundColor !== background && (painted || !paintsCapture(n, s))) return null;
          painted = true;
        }
        background = s.backgroundColor;
      }
      if (!background.startsWith('rgb(')) return null;
      return background.match(/[0-9]+/g).reduce((a,b) => a*256 + Number(b), 0);
    })()
""".trimIndent()

internal fun Bitmap.looksBlank(): Boolean {
    if (width <= 0 || height <= 0) return true
    return uniformPixels(width, height) { y, out -> getPixels(out, 0, width, 0, y, width, 1) }
}
