package ai.antigem.ui.bubble

import android.content.Context
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import ai.antigem.ui.overlay.OverlayWindow
import ai.antigem.ui.overlay.canOverlay
import ai.antigem.ui.overlay.overlayArea
import ai.antigem.ui.overlay.overlayParams
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * The round Kirino bubble the floating chat minimizes into: a logo over other apps that summons the window back
 * when tapped, and can be dragged to either side with a springy snap. A plain overlay window, like the pet's
 * outside ones, so it lives as long as the app's process and needs the overlay permission.
 */
object FloatingChatBubble {
    private const val PREFS = "floating_chat"

    /** The pet's spring feel: stiff and slightly underdamped, so the bubble settles with one small bounce. */
    private const val SPRING_K = 300f
    private const val SPRING_C = 18f

    private var win: OverlayWindow? = null
    private var chatId: String? = null
    private var springFrame: Choreographer.FrameCallback? = null
    private var tracker: VelocityTracker? = null

    /** Shows the bubble for [chatId]; without the overlay permission it does nothing and the window just closes. */
    fun show(context: Context, chatId: String) {
        if (!context.canOverlay()) return
        hide(savePlace = false)
        val app = context.applicationContext
        this.chatId = chatId
        val metrics = app.resources.displayMetrics
        val density = metrics.density
        val size = (56 * density).toInt()
        // the bars and the cutout left out, so the bubble never hides under them
        val area = app.overlayArea() ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = overlayParams(size, size, title = "Kirino chat").apply {
            x = prefs.getInt("bubble_x", area.right - size).coerceIn(area.left, area.right - size)
            y = prefs.getInt("bubble_y", area.centerY() - size / 2).coerceIn(area.top, area.bottom - size)
        }
        val inset = (3 * density).toInt()
        val logo = ImageView(app).apply {
            setImageResource(ai.antigem.R.mipmap.ic_launcher_round)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setPadding(inset, inset, inset, inset)
        }
        val root = FrameLayout(app).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xCC101014.toInt())
                setStroke((1.5f * density).toInt(), 0x66FFFFFF)
            }
            addView(logo, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        val slop = 8 * density
        // one tracker for the bubble's life: recycling it per gesture crashes the next touch ("Already in the pool")
        val tracker = VelocityTracker.obtain()
        this.tracker = tracker

        root.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) tracker.clear()
            tracker.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    springFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
                    springFrame = null
                    v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt().coerceIn(area.left, area.right - size)
                        p.y = (startY + dy).toInt().coerceIn(area.top, area.bottom - size)
                        win?.update()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(2f)).setDuration(220).start()
                    tracker.computeCurrentVelocity(1000)
                    val fling = tracker.xVelocity
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved) {
                        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        open()
                    } else {
                        snapToEdge(fling)
                    }
                    true
                }
                else -> false
            }
        }

        val added = OverlayWindow.add(app, root, p)
        if (added == null) {
            tracker.recycle()
            this.tracker = null
        }
        win = added
    }

    /** Removes the bubble; [savePlace] keeps where it sits for the next one. */
    fun hide(savePlace: Boolean = true) {
        springFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        springFrame = null
        tracker?.recycle()
        tracker = null
        if (savePlace) savePlace()
        win?.remove()
        win = null
    }

    /** Tapped: the window comes back. The bubble goes after the touch, never inside it. */
    private fun open() {
        val id = chatId ?: return
        val v = win?.view ?: return
        v.post {
            val ctx = v.context
            hide(savePlace = false)
            runCatching { ctx.startActivity(FloatingChatActivity.intent(ctx, id)) }
        }
    }

    /** After a drag: the pet's damped spring pulls it to the nearer side, carrying the fling's speed. */
    private fun snapToEdge(fling: Float) {
        val w = win ?: return
        val p = w.params
        val area = w.view.context.overlayArea() ?: return
        val target = if (p.x + p.width / 2 < area.centerX()) area.left else area.right - p.width
        springFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        val sx = Spring1().apply {
            v = p.x.toFloat()
            vel = fling.coerceIn(-8000f, 8000f)
        }
        var last = 0L
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                if (win !== w) return
                val dt = if (last == 0L) 1f / 60f else ((nanos - last) / 1e9f).coerceIn(0f, 0.05f)
                last = nanos
                sx.step(target.toFloat(), SPRING_K, SPRING_C, dt)
                p.x = sx.v.roundToInt().coerceIn(area.left, area.right - p.width)
                w.update()
                if (!sx.settled(0.5f)) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    p.x = target
                    w.update()
                    springFrame = null
                    savePlace()
                }
            }
        }
        springFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun savePlace() {
        val w = win ?: return
        w.view.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("bubble_x", w.params.x)
            .putInt("bubble_y", w.params.y)
            .apply()
    }
}

/** A damped spring on one value (semi-implicit Euler). */
private class Spring1 {
    var v = 0f
    var vel = 0f
    private var target = 0f

    fun step(target: Float, k: Float, c: Float, dt: Float) {
        this.target = target
        vel += (k * (target - v) - c * vel) * dt
        v += vel * dt
    }

    fun settled(eps: Float) = abs(vel) < eps * 4f && abs(v - target) < eps
}
