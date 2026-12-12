package ai.antigem.ui.bubble

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.provider.Settings
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import kotlin.math.abs

/**
 * The round Kirino bubble the floating chat minimizes into: a logo over other apps that summons the window back
 * when tapped, and can be dragged to either side with a springy snap. A plain overlay window, like the pet's
 * outside ones, so it lives as long as the app's process and needs the overlay permission.
 */
object FloatingChatBubble {
    private const val PREFS = "floating_chat"
    private const val TAG = "FloatingChatBubble"

    private var wm: WindowManager? = null
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null
    private var chatId: String? = null
    private var snap: ValueAnimator? = null

    /** Shows the bubble for [chatId]; without the overlay permission it does nothing and the window just closes. */
    fun show(context: Context, chatId: String) {
        if (!Settings.canDrawOverlays(context)) return
        hide(savePlace = false)
        val app = context.applicationContext
        this.chatId = chatId
        val manager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val metrics = app.resources.displayMetrics
        val density = metrics.density
        val size = (56 * density).toInt()
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = WindowManager.LayoutParams(
            size, size,
            if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // where it was left, kept inside this screen
            x = prefs.getInt("bubble_x", metrics.widthPixels - size).coerceIn(0, metrics.widthPixels - size)
            y = prefs.getInt("bubble_y", metrics.heightPixels / 2).coerceIn(0, metrics.heightPixels - size)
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

        root.setOnTouchListener { v, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    snap?.cancel()
                    v.animate().scaleX(0.88f).scaleY(0.88f).setDuration(90).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) moved = true
                    if (moved) {
                        p.x = (startX + dx).toInt().coerceIn(0, metrics.widthPixels - size)
                        p.y = (startY + dy).toInt().coerceIn(0, metrics.heightPixels - size)
                        runCatching { manager.updateViewLayout(v, p) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(2f)).setDuration(220).start()
                    if (moved) {
                        snapToEdge()
                    } else {
                        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                        open()
                    }
                    true
                }
                else -> false
            }
        }

        val added = runCatching { manager.addView(root, p) }
        if (added.isFailure) {
            android.util.Log.w(TAG, "bubble window: ${added.exceptionOrNull()?.message}")
            return
        }
        wm = manager
        view = root
        params = p
    }

    /** Removes the bubble; [savePlace] keeps where it sits for the next one. */
    fun hide(savePlace: Boolean = true) {
        snap?.cancel()
        snap = null
        if (savePlace) savePlace()
        view?.let { runCatching { wm?.removeView(it) } }
        view = null
        params = null
        wm = null
    }

    private fun open() {
        val id = chatId ?: return
        val ctx = view?.context ?: return
        hide(savePlace = false)
        runCatching { ctx.startActivity(FloatingChatActivity.intent(ctx, id)) }
    }

    /** After a drag: a springy slide to the nearer side, then the place is kept. */
    private fun snapToEdge() {
        val v = view ?: return
        val p = params ?: return
        val screenW = v.context.resources.displayMetrics.widthPixels
        val target = if (p.x + p.width / 2 < screenW / 2) 0 else screenW - p.width
        snap = ValueAnimator.ofInt(p.x, target).apply {
            duration = 260
            interpolator = OvershootInterpolator(1.1f)
            addUpdateListener {
                p.x = (it.animatedValue as Int).coerceIn(0, screenW - p.width)
                runCatching { wm?.updateViewLayout(v, p) }
            }
            start()
        }
        v.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("bubble_x", target)
            .putInt("bubble_y", p.y)
            .apply()
    }

    private fun savePlace() {
        val v = view ?: return
        val p = params ?: return
        v.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt("bubble_x", p.x)
            .putInt("bubble_y", p.y)
            .apply()
    }
}
