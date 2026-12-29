package ai.antigem.ui.browser

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

// ViewGroupOverlay participates in drawing but receives no input. Keep the view
// in window coordinates and discard the layer only at compositing time.
internal class CaptureHost(view: WebView, private var original: ViewGroup?) : FrameLayout(view.context) {
    fun release(container: ViewGroup) {
        if (original === container) original = null
    }

    fun canRestore(parent: ViewGroup, root: ViewGroup) =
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

internal suspend fun <T> BrowserTabSession.withCaptureHost(view: WebView, block: suspend () -> T): T {
    val parent = view.parent as? ViewGroup
    val root = view.rootView as? ViewGroup
    if (isOnScreen || parent == null || root == null || !view.isAttachedToWindow) return block()
    val host = CaptureHost(view, parent)
    val index = parent.indexOfChild(view)
    val params = view.layoutParams
    val width = view.width
    val height = view.height
    try {
        captureOwnsView = true
        root.overlay.add(host)
        parent.removeView(view)
        host.addView(view, width, height)
        host.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY))
        host.layout(0, 0, width, height)
        playback.capturing = true
        applyPlayback()
        val ready = CompletableDeferred<Unit>()
        view.invalidate()
        withTimeoutOrNull(900L) {
            delay(64)
            if (webView === view && view.parent === host) {
                view.postVisualStateCallback(0L, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) { ready.complete(Unit) }
                })
                ready.await()
                delay(32)
            }
        }
        return block()
    } finally {
        try {
            if (view.parent === host) host.removeView(view)
            if (webView === view && view.parent == null && host.canRestore(parent, root)) {
                parent.addView(view, index.coerceIn(0, parent.childCount), params)
            }
        } finally {
            playback.capturing = false
            captureOwnsView = false
            try {
                if (webView === view) applyPlayback()
            } finally {
                root.overlay.remove(host)
            }
        }
    }
}

// A retry hint only. Solid pages (including about:blank) are valid results.
internal fun Bitmap.looksBlank(): Boolean {
    for (y in 0 until height step maxOf(1, height / 32)) {
        for (x in 0 until width step maxOf(1, width / 32)) {
            val pixel = getPixel(x, y)
            if (pixel != -1 && pixel != 0) return false
        }
    }
    return true
}
