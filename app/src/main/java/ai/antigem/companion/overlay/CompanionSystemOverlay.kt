package ai.antigem.companion.overlay

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.animation.OvershootInterpolator
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.ui.overlay.OverlayWindow
import ai.antigem.ui.overlay.canOverlay
import ai.antigem.ui.overlay.openOverlaySettings
import ai.antigem.ui.overlay.overlayArea
import ai.antigem.ui.overlay.overlayParams
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * System-wide Android `WindowManager` overlay for Gemini Chan when Kirino is in the background.
 *
 * Reuses [OverlayWindow], [canOverlay], [overlayArea], and [overlayParams] so the mascot floats
 * cleanly over other apps without taking focus, snaps to screen edges with a damped spring,
 * supports double-tap petting, and opens [CompanionOverlayActivity] on single tap.
 */
object CompanionSystemOverlay {
    private const val PREFS = "companion_system_overlay"
    private const val KEY_X = "overlay_x"
    private const val KEY_Y = "overlay_y"

    private const val ASSET_DIR = "companions/gemini-chan"
    private const val SPRING_K = 300f
    private const val SPRING_C = 18f
    private const val DOUBLE_TAP_WINDOW_MS = 260L
    private const val PET_DURATION_MS = 900L
    private const val FRAME_TICK_MS = 140L

    private var appInForeground = false
    private var overlayCardOpen = false

    private var win: OverlayWindow? = null
    private var spriteView: CompanionOverlaySpriteView? = null
    private var springFrame: Choreographer.FrameCallback? = null
    private var tracker: VelocityTracker? = null
    private var overlayScope: CoroutineScope? = null
    private var screenReceiver: BroadcastReceiver? = null
    private var receiverContext: Context? = null
    private var pendingSingleTap: Runnable? = null
    private var petResetRunnable: Runnable? = null
    private var tickRunnable: Runnable? = null
    private var screenOff = false
    private var quietMode = false

    private val mainHandler = Handler(Looper.getMainLooper())

    fun onAppForegrounded() {
        appInForeground = true
        hide(savePlace = true)
    }

    fun onAppBackgrounded(context: Context) {
        appInForeground = false
        val settings = MascotPreferences.read(context)
        if (settings.systemOverlayEnabled && settings.enabled && !overlayCardOpen && context.canOverlay()) {
            show(context)
        }
    }

    fun onOverlayCardClosed(context: Context) {
        overlayCardOpen = false
        val settings = MascotPreferences.read(context)
        if (!appInForeground && settings.systemOverlayEnabled && settings.enabled && context.canOverlay()) {
            show(context)
        }
    }

    fun openOverlayPermissionSettings(context: Context) {
        context.openOverlaySettings()
    }

    fun show(context: Context) {
        if (!context.canOverlay()) return
        hide(savePlace = false)

        val app = context.applicationContext
        val settings = MascotPreferences.read(app)
        quietMode = settings.quiet
        screenOff = false

        val metrics = app.resources.displayMetrics
        val density = metrics.density
        val size = (settings.sizeDp * density).roundToInt().coerceAtLeast((48 * density).roundToInt())
        val area = app.overlayArea() ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val maxX = (area.right - size).coerceAtLeast(area.left)
        val maxY = (area.bottom - size).coerceAtLeast(area.top)

        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val p = overlayParams(size, size, title = "Gemini Chan").apply {
            x = prefs.getInt(KEY_X, maxX).coerceIn(area.left, maxX)
            y = prefs.getInt(KEY_Y, area.centerY() - size / 2).coerceIn(area.top, maxY)
        }

        val view = CompanionOverlaySpriteView(app).apply {
            alpha = settings.opacity.coerceIn(0.1f, 1f)
            setPose(
                pose = CompanionOverlayPose.PEEK,
                mirror = shouldMirrorPeek(p.x, size, area.left, area.right),
            )
        }
        spriteView = view

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        overlayScope = scope
        scope.launch {
            val sheets = withContext(Dispatchers.IO) { loadSpriteSheets(app) }
            if (spriteView === view) {
                view.setSheets(sheets)
            }
        }

        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        var lastTapUpAtMs = 0L
        val slop = 8 * density
        val tracker = VelocityTracker.obtain()
        this.tracker = tracker

        view.setOnTouchListener { v, e ->
            if (e.actionMasked == MotionEvent.ACTION_DOWN) tracker.clear()
            tracker.addMovement(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    cancelSpring()
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        cancelPendingSingleTap()
                        view.setPose(CompanionOverlayPose.IDLE, mirror = false)
                    }
                    if (moved) {
                        val liveArea = app.overlayArea() ?: area
                        val curMaxX = (liveArea.right - size).coerceAtLeast(liveArea.left)
                        val curMaxY = (liveArea.bottom - size).coerceAtLeast(liveArea.top)
                        p.x = (startX + dx).roundToInt().coerceIn(liveArea.left, curMaxX)
                        p.y = (startY + dy).roundToInt().coerceIn(liveArea.top, curMaxY)
                        win?.update()
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(2f)).setDuration(200).start()
                    tracker.computeCurrentVelocity(1000)
                    val fling = tracker.xVelocity
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved) {
                        val now = System.currentTimeMillis()
                        if (now - lastTapUpAtMs <= DOUBLE_TAP_WINDOW_MS) {
                            lastTapUpAtMs = 0L
                            cancelPendingSingleTap()
                            triggerPet(v, view)
                        } else {
                            lastTapUpAtMs = now
                            scheduleSingleTap(v)
                        }
                    } else {
                        snapToEdge(fling)
                    }
                    true
                }
                else -> false
            }
        }

        val added = OverlayWindow.add(app, view, p)
        if (added == null) {
            tracker.recycle()
            this.tracker = null
            scope.cancel()
            overlayScope = null
            spriteView = null
            return
        }
        win = added
        registerScreenReceiver(app)
        startFrameLoop()
    }

    fun hide(savePlace: Boolean = true) {
        cancelSpring()
        cancelPendingSingleTap()
        petResetRunnable?.let { mainHandler.removeCallbacks(it) }
        petResetRunnable = null
        stopFrameLoop()
        unregisterScreenReceiver()
        overlayScope?.cancel()
        overlayScope = null
        tracker?.recycle()
        tracker = null
        if (savePlace) savePlace()
        win?.remove()
        win = null
        spriteView = null
    }

    private fun scheduleSingleTap(v: View) {
        cancelPendingSingleTap()
        val runnable = Runnable {
            pendingSingleTap = null
            val ctx = v.context.applicationContext
            v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            overlayCardOpen = true
            hide(savePlace = true)
            runCatching { ctx.startActivity(CompanionOverlayActivity.intent(ctx)) }
                .onFailure { overlayCardOpen = false }
        }
        pendingSingleTap = runnable
        mainHandler.postDelayed(runnable, DOUBLE_TAP_WINDOW_MS)
    }

    private fun cancelPendingSingleTap() {
        pendingSingleTap?.let { mainHandler.removeCallbacks(it) }
        pendingSingleTap = null
    }

    private fun triggerPet(v: View, view: CompanionOverlaySpriteView) {
        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        val w = win
        val area = v.context.overlayArea()
        val mirror = if (w != null && area != null) {
            shouldMirrorPeek(w.params.x, w.params.width, area.left, area.right)
        } else {
            false
        }
        view.setPose(CompanionOverlayPose.PET, mirror = false)
        petResetRunnable?.let { mainHandler.removeCallbacks(it) }
        val reset = Runnable {
            petResetRunnable = null
            if (spriteView === view) {
                view.setPose(CompanionOverlayPose.PEEK, mirror = mirror)
            }
        }
        petResetRunnable = reset
        mainHandler.postDelayed(reset, PET_DURATION_MS)
    }

    private fun snapToEdge(fling: Float) {
        val w = win ?: return
        val p = w.params
        val area = w.view.context.overlayArea() ?: return
        val target = computeEdgeSnapTarget(p.x, p.width, area.left, area.right)
        cancelSpring()
        val sx = OverlaySpring1().apply {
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
                val maxX = (area.right - p.width).coerceAtLeast(area.left)
                p.x = sx.v.roundToInt().coerceIn(area.left, maxX)
                w.update()
                if (!sx.settled(0.5f)) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    p.x = target
                    w.update()
                    springFrame = null
                    spriteView?.setPose(
                        pose = CompanionOverlayPose.PEEK,
                        mirror = shouldMirrorPeek(target, p.width, area.left, area.right),
                    )
                    savePlace()
                }
            }
        }
        springFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun cancelSpring() {
        springFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        springFrame = null
    }

    private fun startFrameLoop() {
        stopFrameLoop()
        if (quietMode || screenOff || win == null) return
        val runnable = object : Runnable {
            override fun run() {
                if (win == null || screenOff || quietMode) return
                spriteView?.advanceFrame(quiet = quietMode)
                mainHandler.postDelayed(this, FRAME_TICK_MS)
            }
        }
        tickRunnable = runnable
        mainHandler.postDelayed(runnable, FRAME_TICK_MS)
    }

    private fun stopFrameLoop() {
        tickRunnable?.let { mainHandler.removeCallbacks(it) }
        tickRunnable = null
    }

    private fun registerScreenReceiver(app: Context) {
        unregisterScreenReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOff = true
                        stopFrameLoop()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOff = false
                        startFrameLoop()
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(receiver, filter)
            }
            screenReceiver = receiver
            receiverContext = app
        }
    }

    private fun unregisterScreenReceiver() {
        val receiver = screenReceiver ?: return
        val ctx = receiverContext
        screenReceiver = null
        receiverContext = null
        if (ctx != null) {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }

    private fun savePlace() {
        val w = win ?: return
        w.view.context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putInt(KEY_X, w.params.x)
            .putInt(KEY_Y, w.params.y)
            .apply()
    }

    private fun loadSpriteSheets(context: Context): Map<CompanionOverlayPose, Bitmap> {
        val idle = decodeAssetBitmap(context, "$ASSET_DIR/idle.png")
        val peek = decodeAssetBitmap(context, "$ASSET_DIR/peek.png") ?: idle
        val pet = decodeAssetBitmap(context, "$ASSET_DIR/pet.png") ?: idle
        val map = HashMap<CompanionOverlayPose, Bitmap>(3)
        if (idle != null) map[CompanionOverlayPose.IDLE] = idle
        if (peek != null) map[CompanionOverlayPose.PEEK] = peek
        if (pet != null) map[CompanionOverlayPose.PET] = pet
        return map
    }

    private fun decodeAssetBitmap(context: Context, assetPath: String): Bitmap? =
        runCatching {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
}

internal enum class CompanionOverlayPose {
    IDLE,
    PEEK,
    PET,
}

/** Computes the nearer left or right edge target X coordinate inside `[areaLeft, areaRight - width]`. */
internal fun computeEdgeSnapTarget(currentX: Int, width: Int, areaLeft: Int, areaRight: Int): Int {
    val rightEdge = (areaRight - width).coerceAtLeast(areaLeft)
    val centerX = currentX + width / 2
    val areaCenterX = areaLeft + (areaRight - areaLeft) / 2
    return if (centerX < areaCenterX) areaLeft else rightEdge
}

/** Returns true when the sprite sits on the right half of the overlay area and should mirror its peek pose. */
internal fun shouldMirrorPeek(x: Int, width: Int, areaLeft: Int, areaRight: Int): Boolean {
    val centerX = x + width / 2
    val areaCenterX = areaLeft + (areaRight - areaLeft) / 2
    return centerX >= areaCenterX
}

/** Derives the horizontal frame count from a square-framed sprite strip. */
internal fun spriteFrameCount(bitmapWidth: Int, bitmapHeight: Int): Int {
    if (bitmapWidth <= 0 || bitmapHeight <= 0) return 1
    return (bitmapWidth / bitmapHeight).coerceAtLeast(1)
}

/** Advances and wraps a sprite frame index, holding frame 0 when [quiet] is true. */
internal fun nextSpriteFrameIndex(currentIndex: Int, frameCount: Int, quiet: Boolean): Int {
    if (quiet || frameCount <= 1) return 0
    val safeCurrent = if (currentIndex < 0) 0 else currentIndex
    return (safeCurrent + 1) % frameCount
}

/** Lightweight custom `View` rendering Gemini Chan's pixel-art sprite sheets without smoothing. */
private class CompanionOverlaySpriteView(context: Context) : View(context) {
    private val pixelPaint = Paint().apply {
        isFilterBitmap = false
        isAntiAlias = false
    }
    private val srcRect = Rect()
    private val dstRect = Rect()

    private var sheets: Map<CompanionOverlayPose, Bitmap> = emptyMap()
    private var pose: CompanionOverlayPose = CompanionOverlayPose.IDLE
    private var mirrorHorizontal: Boolean = false
    private var frameIndex: Int = 0

    fun setSheets(loaded: Map<CompanionOverlayPose, Bitmap>) {
        sheets = loaded
        frameIndex = 0
        invalidate()
    }

    fun setPose(pose: CompanionOverlayPose, mirror: Boolean) {
        if (this.pose == pose && this.mirrorHorizontal == mirror) return
        this.pose = pose
        this.mirrorHorizontal = mirror
        this.frameIndex = 0
        invalidate()
    }

    fun advanceFrame(quiet: Boolean) {
        val bmp = activeBitmap() ?: return
        val count = spriteFrameCount(bmp.width, bmp.height)
        val next = nextSpriteFrameIndex(frameIndex, count, quiet)
        if (next != frameIndex) {
            frameIndex = next
            invalidate()
        }
    }

    private fun activeBitmap(): Bitmap? =
        sheets[pose] ?: sheets[CompanionOverlayPose.IDLE]

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val bmp = activeBitmap() ?: return
        if (bmp.isRecycled || width <= 0 || height <= 0) return

        val count = spriteFrameCount(bmp.width, bmp.height)
        val safeFrame = frameIndex.coerceIn(0, count - 1)
        val frameW = (bmp.width / count).coerceAtLeast(1)

        srcRect.set(safeFrame * frameW, 0, (safeFrame + 1) * frameW, bmp.height)
        dstRect.set(0, 0, width, height)

        if (mirrorHorizontal) {
            canvas.save()
            canvas.scale(-1f, 1f, width / 2f, height / 2f)
            canvas.drawBitmap(bmp, srcRect, dstRect, pixelPaint)
            canvas.restore()
        } else {
            canvas.drawBitmap(bmp, srcRect, dstRect, pixelPaint)
        }
    }
}

/** A damped spring on one value (semi-implicit Euler). */
private class OverlaySpring1 {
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
