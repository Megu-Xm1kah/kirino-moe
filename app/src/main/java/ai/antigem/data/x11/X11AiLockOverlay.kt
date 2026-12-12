package ai.antigem.data.x11

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import ai.antigem.ui.overlay.overlayArea
import ai.antigem.ui.overlay.overlayParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The AI lock over the X11 desktop: a glowing border and a small pill ("AI controlling X11 · Take control")
 * drawn over Termux:X11 while an agent drives the desktop.
 *
 * The lock is logical and always tracked, even without the overlay permission: the MCP tool then reports
 * `overlay_visible: false, needs_overlay_permission: true` and the agent can still work. Tapping "Take control"
 * unlocks at once, so the user can always take the screen back.
 *
 * Plain Android views on purpose (a custom border [View] and a pill [LinearLayout]): a ComposeView has its own
 * lifecycle inside a standalone WindowManager overlay, and this is little more than a border and two texts.
 */
object X11AiLockOverlay {

    data class LockState(
        val locked: Boolean = false,
        val label: String? = null,
        /** The user tapped "Take control" (as opposed to the agent unlocking). */
        val userUnlocked: Boolean = false,
        val hasOverlayPermission: Boolean = false
    )

    private val GLOW = 0xFF7C8CF8.toInt()
    private val WARNING = 0xFFFFB86C.toInt()
    private val PILL = 0xB30C0E14.toInt()

    private val _state = MutableStateFlow(LockState())
    val state: StateFlow<LockState> = _state.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile private var attached = false
    private var windowManager: WindowManager? = null
    private var borderView: GlowBorderView? = null
    private var pillView: LinearLayout? = null
    private var animator: ValueAnimator? = null

    /** Whether the border and the pill are really on screen (not just the logical lock). */
    val overlayVisible: Boolean get() = attached

    /** Draws the lock over the X11 desktop; without the overlay permission only the logical lock is kept. */
    suspend fun lock(context: Context, label: String = "AI controlling X11", blockTouches: Boolean = true) {
        withContext(Dispatchers.Main.immediate) {
            removeOverlay()
            val canOverlay = Settings.canDrawOverlays(context)
            _state.value = LockState(locked = true, label = label, userUnlocked = false, hasOverlayPermission = canOverlay)
            if (canOverlay) attach(context.applicationContext, label, blockTouches)
        }
    }

    /** Removes the overlay. [userInitiated] is true when the user tapped "Take control". */
    suspend fun unlock(userInitiated: Boolean = false) {
        withContext(Dispatchers.Main.immediate) {
            removeOverlay()
            _state.update { it.copy(locked = false, label = null, userUnlocked = userInitiated) }
        }
    }

    private fun attach(context: Context, label: String, blockTouches: Boolean) {
        val wm = context.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val border = GlowBorderView(context, GLOW, WARNING)
        val borderParams = overlayParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            flags = if (blockTouches) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            title = "X11 AI lock border"
        )
        // Blocks everything outside the pill (the pill is a second window, above this one).
        if (blockTouches) border.setOnTouchListener { _, _ -> true }

        val pill = buildPill(context, label)
        val pillParams = overlayParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            title = "X11 AI lock pill"
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = (context.overlayArea()?.top ?: 0) + dp(context, 10)
        }

        val borderAdded = runCatching { wm.addView(border, borderParams) }.isSuccess
        val pillAdded = borderAdded && runCatching { wm.addView(pill, pillParams) }.isSuccess
        if (!pillAdded) {
            if (borderAdded) runCatching { wm.removeViewImmediate(border) }
            return
        }
        windowManager = wm
        borderView = border
        pillView = pill
        attached = true
        animator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 3400
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { border.setPhase(it.animatedValue as Float) }
            start()
        }
    }

    private fun removeOverlay() {
        animator?.cancel()
        animator = null
        val wm = windowManager
        // unconditional: a view registered a moment ago may not be attached yet, and must still be removed
        pillView?.let { runCatching { wm?.removeViewImmediate(it) } }
        borderView?.let { runCatching { wm?.removeViewImmediate(it) } }
        pillView = null
        borderView = null
        windowManager = null
        attached = false
    }

    private fun buildPill(context: Context, label: String): LinearLayout {
        fun px(value: Int) = dp(context, value)
        val pill = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                setColor(PILL)
                setStroke(px(1), 0x33FFFFFF)
            }
            setPadding(px(12), px(5), px(2), px(5))
            elevation = px(6).toFloat()
        }
        pill.addView(View(context).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(GLOW) }
        }, LinearLayout.LayoutParams(px(7), px(7)).apply { marginEnd = px(8) })
        pill.addView(TextView(context).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            // never let a long label crowd out the Take control button
            maxWidth = (context.resources.displayMetrics.widthPixels * 0.5f).roundToInt().coerceAtLeast(px(120))
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        pill.addView(TextView(context).apply {
            text = "Take control"
            setTextColor(WARNING)
            textSize = 12.5f
            typeface = Typeface.create("sans-serif", Typeface.BOLD)
            setPadding(px(10), px(4), px(10), px(4))
            isClickable = true
            isFocusable = true
            setOnClickListener { scope.launch { unlock(userInitiated = true) } }
        }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        return pill
    }

    private fun dp(context: Context, value: Int): Int = (value * context.resources.displayMetrics.density).roundToInt()

    /** The glowing border: a sweep of the accent color that travels around the screen edges. */
    private class GlowBorderView(context: Context, private val glow: Int, private val warning: Int) : View(context) {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val rect = RectF()
        private val matrix = Matrix()
        private var shader: SweepGradient? = null
        private var phase = 0f

        fun setPhase(fraction: Float) {
            phase = fraction
            invalidate()
        }

        override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
            super.onSizeChanged(w, h, oldw, oldh)
            val inset = 2.5f * resources.displayMetrics.density
            rect.set(inset, inset, w - inset, h - inset)
            shader = SweepGradient(
                w / 2f, h / 2f,
                intArrayOf(Color.TRANSPARENT, glow, Color.TRANSPARENT, warning, Color.TRANSPARENT), null
            )
            paint.shader = shader
        }

        override fun onDraw(canvas: Canvas) {
            val d = resources.displayMetrics.density
            matrix.setRotate(phase * 360f, width / 2f, height / 2f)
            shader?.setLocalMatrix(matrix)
            paint.strokeWidth = 14f * d
            paint.alpha = 45
            canvas.drawRoundRect(rect, 22f * d, 22f * d, paint)
            paint.strokeWidth = 6f * d
            paint.alpha = 90
            canvas.drawRoundRect(rect, 20f * d, 20f * d, paint)
            paint.strokeWidth = 2.2f * d
            paint.alpha = 230
            canvas.drawRoundRect(rect, 18f * d, 18f * d, paint)
        }
    }
}
