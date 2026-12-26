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
import android.os.SystemClock
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.OvershootInterpolator
import ai.antigem.companion.mascot.CompanionAwarenessLevel
import ai.antigem.companion.mascot.DragShakeDetector
import ai.antigem.companion.mascot.HardSlamTracker
import ai.antigem.companion.mascot.MascotDockState
import ai.antigem.companion.mascot.MascotFlingStep
import ai.antigem.companion.mascot.MascotParticleSystem
import ai.antigem.companion.mascot.MascotPhysics
import ai.antigem.companion.mascot.MascotPoint
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSfx
import ai.antigem.companion.mascot.MascotSoundEffects
import ai.antigem.companion.mascot.RawVelocityTracker
import ai.antigem.companion.mascot.isWithinQuietHours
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
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

/**
 * System-wide Android `WindowManager` overlay for Gemini Chan when Kirino is in the background.
 *
 * Reuses [OverlayWindow], [canOverlay], [overlayArea], and [overlayParams] so the mascot floats
 * freely over other apps with true screen-space fling/glide physics, elastic 4-wall bounces,
 * mid-air spin, shake-to-angry and hard-slam-to-dizzy reactions, particle VFX, cozy procedural SFX,
 * autonomous Shimeji roaming, and 1-tap / 2-tap / 3-tap gestures.
 */
object CompanionSystemOverlay {
    private const val ASSET_DIR = "companions/gemini-chan"
    private const val TAP_DISAMBIGUATION_WINDOW_MS = 260L
    private const val INTERACTION_DURATION_MS = 1_100L
    private const val SURPRISED_DURATION_MS = 900L
    private const val LANDING_DURATION_MS = 420L
    private const val DIZZY_DURATION_MS = 1_800L
    private const val ANGRY_DURATION_MS = 2_400L
    private const val WAVE_DURATION_MS = 1_400L
    private const val NAP_DURATION_MS = 4_500L
    private const val IDLE_FIDGET_DURATION_MS = 1_350L
    private const val FRAME_TICK_MS = 125L
    private const val FAST_FRAME_TICK_MS = 83L
    private const val WINDOW_MARGIN_DP = 14f

    private var appInForeground = false
    private var overlayCardOpen = false

    private var win: OverlayWindow? = null
    private var spriteView: CompanionOverlaySpriteView? = null
    private var flingFrame: Choreographer.FrameCallback? = null
    private var cruiseFrame: Choreographer.FrameCallback? = null
    private var tuckFrame: Choreographer.FrameCallback? = null
    private var vfxFrame: Choreographer.FrameCallback? = null
    private var overlayScope: CoroutineScope? = null
    private var systemReceiver: BroadcastReceiver? = null
    private var receiverContext: Context? = null
    private var pendingTapRunnable: Runnable? = null
    private var tapCount = 0
    private var poseResetRunnable: Runnable? = null
    private var roamRunnable: Runnable? = null
    private var tickRunnable: Runnable? = null
    private var screenOff = false
    private var quietMode = false
    private var dragging = false
    private var temporaryPoseActive = false
    private var activeTempPose: CompanionOverlayPose? = null
    private var edgeStripPx = 48
    private var spriteMarginPx = 28
    private var spriteSizePx = 200
    private var lastAreaWidth = 0
    private var lastAreaHeight = 0
    private var lastInteraction: OverlayInteraction? = null
    private var lastRoamAction: OverlayRoamAction? = null
    private var recentSlamCount = 0
    private var lastSlamUptimeMs = 0L

    private val rawTracker = RawVelocityTracker()
    private val shakeDetector = DragShakeDetector()
    private val hardSlamTracker = HardSlamTracker()
    private val particles = MascotParticleSystem()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun onAppForegrounded() {
        appInForeground = true
        CompanionOverlayCardWindow.hide()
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
        temporaryPoseActive = false
        activeTempPose = null
        tapCount = 0
        rawTracker.reset()
        shakeDetector.reset()
        hardSlamTracker.reset()
        particles.clear()

        val metrics = app.resources.displayMetrics
        val density = metrics.density
        edgeStripPx = (OVERLAY_EDGE_STRIP_DP * density).roundToInt().coerceAtLeast(1)
        spriteMarginPx = (WINDOW_MARGIN_DP * density).roundToInt().coerceAtLeast(8)
        val spriteSize = (settings.sizeDp * density).roundToInt().coerceAtLeast((48 * density).roundToInt())
        spriteSizePx = spriteSize
        val windowSize = spriteSize + spriteMarginPx * 2
        val area = app.overlayArea() ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        lastAreaWidth = area.width()
        lastAreaHeight = area.height()

        val (initX, initY) = normalizedToOverlayPx(
            normalized = MascotPreferences.readPosition(app),
            width = windowSize,
            height = windowSize,
            areaLeft = area.left,
            areaTop = area.top,
            areaRight = area.right,
            areaBottom = area.bottom,
        )
        val p = overlayParams(
            width = windowSize,
            height = windowSize,
            flags = WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            title = "Gemini Chan",
        ).apply {
            x = initX
            y = initY
        }

        val view = CompanionOverlaySpriteView(app, spriteMarginPx, particles).apply {
            alpha = settings.opacity.coerceIn(0.1f, 1f)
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
        var fightingHand = false
        var fightStartMs = 0L
        var fightSfxPlayed = false
        var fightEscapeChecked = false
        var slippedFree = false
        val slop = 8 * density

        view.setOnTouchListener { v, e ->
            if (!app.canOverlay()) {
                hide(savePlace = false)
                return@setOnTouchListener false
            }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    reclampIfAreaChanged(app)
                    dragging = true
                    cancelRoamTimer()
                    cancelCruise()
                    cancelTuckAnim()
                    cancelTemporaryPose()
                    rawTracker.reset()
                    rawTracker.addSample(e.rawX, e.rawY, e.eventTime)
                    shakeDetector.reset()
                    downX = e.rawX
                    downY = e.rawY
                    startX = p.x
                    startY = p.y
                    moved = false
                    slippedFree = false
                    fightStartMs = 0L
                    fightSfxPlayed = false
                    fightEscapeChecked = false
                    if (SystemClock.uptimeMillis() - lastSlamUptimeMs > 12_000L) {
                        recentSlamCount = 0
                    }
                    fightingHand = !quietMode && shouldFightHand(recentSlamCount, Random.nextInt())
                    cancelFling()
                    v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    if (slippedFree) return@setOnTouchListener true
                    rawTracker.addSample(e.rawX, e.rawY, e.eventTime)
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && (abs(dx) > slop || abs(dy) > slop)) {
                        moved = true
                        cancelPendingTap()
                        cancelTemporaryPose()
                        if (fightingHand) {
                            fightStartMs = e.eventTime
                            if (!fightSfxPlayed) {
                                fightSfxPlayed = true
                                MascotSoundEffects.play(app, MascotSfx.ANGRY_HMPH)
                                particles.emitAngryPuff(view.width / 2f, view.height * 0.25f)
                                ensureVfxLoop()
                            }
                            view.setPose(CompanionOverlayPose.ANGRY, mirror = false)
                        } else {
                            MascotSoundEffects.play(app, MascotSfx.PICKUP)
                            view.setPose(CompanionOverlayPose.DRAG, mirror = false)
                        }
                    }
                    if (moved) {
                        if (fightingHand && fightStartMs > 0L && !fightEscapeChecked && e.eventTime - fightStartMs > 1_200L) {
                            fightEscapeChecked = true
                            if (Random.nextInt(100) < 18) {
                                slippedFree = true
                                dragging = false
                                v.animate().scaleX(1f).scaleY(1f).setDuration(120).start()
                                MascotSoundEffects.play(app, MascotSfx.WHOOSH)
                                particles.emitSpeedTrail(view.width / 2f, view.height / 2f)
                                ensureVfxLoop()
                                val escapeVx = if (dx >= 0f) -1_250f else 1_250f
                                val escapeVy = -680f
                                triggerTemporaryPose(view, CompanionOverlayPose.SURPRISED, SURPRISED_DURATION_MS)
                                startFlingGlide(escapeVx, escapeVy)
                                return@setOnTouchListener true
                            }
                        }
                        val liveArea = app.overlayArea() ?: area
                        var struggleX = 0f
                        var struggleY = 0f
                        if (fightingHand && fightStartMs > 0L) {
                            val elapsed = (e.eventTime - fightStartMs).toFloat()
                            val wave = kotlin.math.sin(elapsed * 0.045f) * 8f * density
                            struggleX = wave
                            struggleY = kotlin.math.cos(elapsed * 0.06f) * 5f * density
                        }
                        val targetX = (startX + dx + struggleX).roundToInt()
                        val targetY = (startY + dy + struggleY).roundToInt()
                        // Spring-tethered keychain follow for silky drag feel.
                        val lerpedX = p.x + ((targetX - p.x) * 0.72f).roundToInt()
                        val lerpedY = p.y + ((targetY - p.y) * 0.72f).roundToInt()
                        val dragTuckPx = (spriteSize * MascotPhysics.EDGE_PEEK_TUCK_FRACTION).roundToInt() + spriteMarginPx
                        val (clampedX, clampedY) = clampOverlayPosition(
                            x = lerpedX,
                            y = lerpedY,
                            width = windowSize,
                            height = windowSize,
                            areaLeft = liveArea.left,
                            areaTop = liveArea.top,
                            areaRight = liveArea.right,
                            areaBottom = liveArea.bottom,
                            horizontalTuckPx = dragTuckPx,
                        )
                        p.x = clampedX
                        p.y = clampedY
                        safeUpdateWindow(win)
                        if (!quietMode) {
                            val targetTilt = if (fightingHand && fightStartMs > 0L) {
                                kotlin.math.sin((e.eventTime - fightStartMs) * 0.055f) * 14f
                            } else {
                                computeOverlayVelocityTilt(rawTracker.vx)
                            }
                            v.rotation = v.rotation + (targetTilt - v.rotation) * 0.35f
                            if (shakeDetector.onMove(e.rawX, e.eventTime)) {
                                triggerAngryReaction(v, view)
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (slippedFree) return@setOnTouchListener true
                    dragging = false
                    rawTracker.addSample(e.rawX, e.rawY, e.eventTime)
                    v.animate().scaleX(1f).scaleY(1f).setInterpolator(OvershootInterpolator(2f)).setDuration(200).start()
                    val vx = rawTracker.vx.coerceIn(-MascotPhysics.MAX_FLING_SPEED_PX_S, MascotPhysics.MAX_FLING_SPEED_PX_S)
                    val vy = rawTracker.vy.coerceIn(-MascotPhysics.MAX_FLING_SPEED_PX_S, MascotPhysics.MAX_FLING_SPEED_PX_S)
                    if (e.actionMasked == MotionEvent.ACTION_UP && !moved) {
                        handleTapUp(v, view)
                        scheduleNextRoam(app)
                    } else if (moved) {
                        val fastSpin = !quietMode && MascotPhysics.fastThrowAngularVelocity(vx, vy) != 0f
                        if (!quietMode && activeTempPose != CompanionOverlayPose.ANGRY) {
                            if (fastSpin) {
                                MascotSoundEffects.play(app, MascotSfx.WHOOSH)
                                triggerTemporaryPose(view, CompanionOverlayPose.SURPRISED, SURPRISED_DURATION_MS)
                            } else if (isFastOverlayFling(vx, vy)) {
                                triggerTemporaryPose(view, CompanionOverlayPose.SURPRISED, SURPRISED_DURATION_MS)
                            }
                        }
                        if (quietMode) {
                            v.rotation = 0f
                            applyRestingPose(view)
                            savePlace()
                        } else {
                            startFlingGlide(vx, vy)
                        }
                    } else {
                        scheduleNextRoam(app)
                    }
                    true
                }
                else -> false
            }
        }

        val added = OverlayWindow.add(app, view, p)
        if (added == null) {
            scope.cancel()
            overlayScope = null
            spriteView = null
            return
        }
        win = added
        if (!quietMode) {
            triggerTemporaryPose(view, CompanionOverlayPose.WAVE, WAVE_DURATION_MS)
        } else {
            applyRestingPose(view)
        }
        registerSystemReceiver(app)
        startFrameLoop()
        scheduleNextRoam(app)
    }

    fun hide(savePlace: Boolean = true) {
        dragging = false
        cancelRoamTimer()
        cancelCruise()
        cancelTuckAnim()
        cancelFling()
        cancelVfxLoop()
        cancelPendingTap()
        cancelTemporaryPose()
        stopFrameLoop()
        unregisterSystemReceiver()
        overlayScope?.cancel()
        overlayScope = null
        particles.clear()
        if (savePlace) savePlace()
        win?.remove()
        win = null
        spriteView = null
    }

    private fun handleTapUp(v: View, view: CompanionOverlaySpriteView) {
        tapCount += 1
        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null

        if (tapCount >= 3) {
            tapCount = 0
            triggerRandomInteraction(v, view)
            return
        }

        val runnable = Runnable {
            pendingTapRunnable = null
            val action = resolveOverlayTapAction(tapCount)
            tapCount = 0
            when (action) {
                OverlayTapAction.OPEN_MINI_SHEET -> openMiniSheet(v)
                OverlayTapAction.OPEN_APP -> openKirinoApp(v)
                OverlayTapAction.RANDOM_INTERACTION -> triggerRandomInteraction(v, view)
                OverlayTapAction.NONE -> Unit
            }
        }
        pendingTapRunnable = runnable
        mainHandler.postDelayed(runnable, TAP_DISAMBIGUATION_WINDOW_MS)
    }

    private fun cancelPendingTap() {
        pendingTapRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingTapRunnable = null
        tapCount = 0
    }

    private fun openMiniSheet(v: View) {
        val ctx = v.context.applicationContext
        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        MascotSoundEffects.play(ctx, MascotSfx.TAP)
        overlayCardOpen = true
        hide(savePlace = true)
        runCatching {
            CompanionOverlayCardWindow.show(ctx) {
                onOverlayCardClosed(ctx)
            }
        }.onFailure {
            overlayCardOpen = false
        }
    }

    private fun openKirinoApp(v: View) {
        val ctx = v.context.applicationContext
        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        MascotSoundEffects.play(ctx, MascotSfx.OPEN_APP)
        hide(savePlace = true)
        runCatching {
            val intent = Intent(ctx, ai.antigem.MainActivity::class.java).addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
            )
            ctx.startActivity(intent)
        }
    }

    private fun triggerAngryReaction(v: View, view: CompanionOverlaySpriteView) {
        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
        MascotSoundEffects.play(v.context.applicationContext, MascotSfx.ANGRY_HMPH)
        if (!quietMode) {
            particles.emitAngryPuff(view.width / 2f, view.height * 0.25f)
            ensureVfxLoop()
            playHopSquash(v, liftPx = 10f * v.resources.displayMetrics.density)
        }
        triggerTemporaryPose(view, CompanionOverlayPose.ANGRY, ANGRY_DURATION_MS)
    }

    private fun triggerRandomInteraction(v: View, view: CompanionOverlaySpriteView) {
        val interaction = pickRandomOverlayInteraction(lastInteraction, Random.nextInt())
        lastInteraction = interaction
        v.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)

        val ctx = v.context.applicationContext
        val (pose, sfx, durationMs) = when (interaction) {
            OverlayInteraction.HAPPY_JUMP -> Triple(CompanionOverlayPose.HAPPY_JUMP, MascotSfx.HAPPY_CHIME, 1_100L)
            OverlayInteraction.TWIRL -> Triple(CompanionOverlayPose.TWIRL, MascotSfx.HAPPY_CHIME, 1_100L)
            OverlayInteraction.GIGGLE -> Triple(CompanionOverlayPose.GIGGLE, MascotSfx.GIGGLE, 1_050L)
            OverlayInteraction.PET_HEART -> Triple(CompanionOverlayPose.PET, MascotSfx.PET_SPARKLE, 1_100L)
            OverlayInteraction.WAVE_HELLO -> Triple(CompanionOverlayPose.WAVE, MascotSfx.HAPPY_CHIME, 1_200L)
            OverlayInteraction.STARTLE_HOP -> Triple(CompanionOverlayPose.SURPRISED, MascotSfx.GIGGLE, 1_000L)
        }
        MascotSoundEffects.play(ctx, sfx)

        if (!quietMode) {
            if (interaction == OverlayInteraction.PET_HEART || interaction == OverlayInteraction.GIGGLE) {
                particles.emitPetBurst(view.width / 2f, view.height * 0.35f)
                ensureVfxLoop()
            }
            when (interaction) {
                OverlayInteraction.TWIRL -> {
                    v.animate()
                        .rotationBy(360f)
                        .scaleX(1.08f)
                        .scaleY(1.08f)
                        .setDuration(420)
                        .withEndAction {
                            v.rotation = 0f
                            v.animate()
                                .scaleX(1f)
                                .scaleY(1f)
                                .setInterpolator(OvershootInterpolator(2f))
                                .setDuration(200)
                                .start()
                        }
                        .start()
                }
                OverlayInteraction.HAPPY_JUMP, OverlayInteraction.STARTLE_HOP -> {
                    playHopSquash(v, liftPx = 16f * v.resources.displayMetrics.density)
                }
                else -> {
                    playSquashPulse(v)
                }
            }
        }
        triggerTemporaryPose(view, pose, durationMs)
    }

    private fun playSquashPulse(v: View) {
        v.animate()
            .scaleX(1.12f)
            .scaleY(0.88f)
            .setDuration(90)
            .withEndAction {
                v.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setInterpolator(OvershootInterpolator(2.4f))
                    .setDuration(240)
                    .start()
            }
            .start()
    }

    private fun playHopSquash(v: View, liftPx: Float) {
        v.animate()
            .translationY(-liftPx)
            .scaleX(0.92f)
            .scaleY(1.10f)
            .setDuration(140)
            .withEndAction {
                v.animate()
                    .translationY(0f)
                    .scaleX(1.10f)
                    .scaleY(0.90f)
                    .setDuration(130)
                    .withEndAction {
                        v.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setInterpolator(OvershootInterpolator(2.2f))
                            .setDuration(200)
                            .start()
                    }
                    .start()
            }
            .start()
    }

    private fun triggerTemporaryPose(
        view: CompanionOverlaySpriteView,
        pose: CompanionOverlayPose,
        durationMs: Long,
    ) {
        cancelTemporaryPose()
        temporaryPoseActive = true
        activeTempPose = pose
        view.setPose(pose, mirror = false)
        val reset = Runnable {
            poseResetRunnable = null
            temporaryPoseActive = false
            activeTempPose = null
            if (spriteView === view) {
                applyRestingPose(view)
            }
        }
        poseResetRunnable = reset
        mainHandler.postDelayed(reset, durationMs)
    }

    private fun cancelTemporaryPose() {
        poseResetRunnable?.let { mainHandler.removeCallbacks(it) }
        poseResetRunnable = null
        temporaryPoseActive = false
        activeTempPose = null
    }

    private fun applyRestingPose(view: CompanionOverlaySpriteView) {
        val w = win ?: return
        val area = w.view.context.overlayArea()
        if (area == null) {
            view.setPose(CompanionOverlayPose.IDLE, mirror = false)
            return
        }
        val spriteLeftX = w.params.x + spriteMarginPx
        val restEdge = resolveOverlayRestEdge(spriteLeftX, spriteSizePx, area.left, area.right, edgeStripPx)
        when (restEdge) {
            OverlayRestEdge.PEEK_LEFT -> {
                val targetX = MascotPhysics.computeEdgeTuckedX(
                    edge = MascotDockState.PEEK_LEFT,
                    spriteSizePx = spriteSizePx.toFloat(),
                    areaLeftPx = area.left.toFloat(),
                    areaRightPx = area.right.toFloat(),
                    marginPx = spriteMarginPx.toFloat(),
                ).roundToInt()
                view.setPose(CompanionOverlayPose.PEEK, mirror = shouldMirrorOverlayPeek(restEdge))
                animateToTuckedX(targetX)
            }
            OverlayRestEdge.PEEK_RIGHT -> {
                val targetX = MascotPhysics.computeEdgeTuckedX(
                    edge = MascotDockState.PEEK_RIGHT,
                    spriteSizePx = spriteSizePx.toFloat(),
                    areaLeftPx = area.left.toFloat(),
                    areaRightPx = area.right.toFloat(),
                    marginPx = spriteMarginPx.toFloat(),
                ).roundToInt()
                view.setPose(CompanionOverlayPose.PEEK, mirror = shouldMirrorOverlayPeek(restEdge))
                animateToTuckedX(targetX)
            }
            OverlayRestEdge.FREE -> {
                cancelTuckAnim()
                view.setPose(CompanionOverlayPose.IDLE, mirror = false)
            }
        }
    }

    private fun animateToTuckedX(targetX: Int) {
        val w = win ?: return
        cancelTuckAnim()
        if (quietMode || abs(w.params.x - targetX) <= 1) {
            w.params.x = targetX
            safeUpdateWindow(w)
            return
        }
        val startX = w.params.x.toFloat()
        val deltaX = targetX - startX
        val durationNanos = 180_000_000L
        var startNanos = 0L
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                if (win !== w) return
                if (startNanos == 0L) startNanos = nanos
                val t = ((nanos - startNanos).toFloat() / durationNanos.toFloat()).coerceIn(0f, 1f)
                // Smooth cubic ease-out into the bezel.
                val eased = 1f - (1f - t) * (1f - t) * (1f - t)
                w.params.x = (startX + deltaX * eased).roundToInt()
                if (!safeUpdateWindow(w)) {
                    tuckFrame = null
                    return
                }
                if (t < 1f) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    w.params.x = targetX
                    safeUpdateWindow(w)
                    tuckFrame = null
                }
            }
        }
        tuckFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun cancelTuckAnim() {
        tuckFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        tuckFrame = null
    }

    /**
     * Smooth 60-120Hz Choreographer-driven 2D fling glide with exponential air friction, elastic
     * 4-wall bounces, mid-air spin/tumble, particle VFX, dizzy/angry slam escalation, and
     * free-float settling.
     */
    private fun startFlingGlide(initialVx: Float, initialVy: Float) {
        val w = win ?: return
        val view = spriteView ?: return
        val p = w.params
        cancelCruise()
        cancelTuckAnim()
        cancelFling()

        var posX = p.x.toFloat()
        var posY = p.y.toFloat()
        var vx = initialVx
        var vy = initialVy
        var angularVel = MascotPhysics.fastThrowAngularVelocity(vx, vy)
        var spinAngle = view.rotation
        var trailTick = 0
        var lastNanos = 0L

        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                if (win !== w) return
                val dt = if (lastNanos == 0L) 1f / 60f else ((nanos - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
                lastNanos = nanos

                val ctx = w.view.context
                if (!ctx.canOverlay()) {
                    hide(savePlace = false)
                    return
                }
                val area = ctx.overlayArea()
                if (area == null) {
                    flingFrame = null
                    view.rotation = 0f
                    if (!temporaryPoseActive) applyRestingPose(view)
                    savePlace()
                    return
                }
                val maxX = (area.right - p.width).coerceAtLeast(area.left)
                val maxY = (area.bottom - p.height).coerceAtLeast(area.top)

                val step = stepOverlayFling(
                    x = posX,
                    y = posY,
                    vx = vx,
                    vy = vy,
                    minX = area.left.toFloat(),
                    maxX = maxX.toFloat(),
                    minY = area.top.toFloat(),
                    maxY = maxY.toFloat(),
                    dtSeconds = dt,
                )
                posX = step.x
                posY = step.y
                vx = step.vx
                vy = step.vy

                p.x = posX.roundToInt().coerceIn(area.left, maxX)
                p.y = posY.roundToInt().coerceIn(area.top, maxY)
                if (!safeUpdateWindow(w)) {
                    flingFrame = null
                    return
                }

                val speed = hypot(vx, vy)
                if (angularVel != 0f) {
                    if (abs(angularVel) < 120f && speed < 220f) {
                        angularVel = 0f
                        spinAngle = MascotPhysics.shortestAngleToUpright(spinAngle)
                        view.rotation = spinAngle
                    } else {
                        val (nextRot, nextAng) = MascotPhysics.stepSpin(spinAngle, angularVel, dt)
                        spinAngle = nextRot
                        angularVel = nextAng
                        view.rotation = spinAngle
                    }
                } else if (abs(spinAngle) > 0.5f) {
                    spinAngle = MascotPhysics.shortestAngleToUpright(spinAngle) * kotlin.math.exp(-12f * dt)
                    if (abs(spinAngle) < 0.5f) spinAngle = 0f
                    view.rotation = spinAngle
                } else {
                    val targetTilt = computeOverlayVelocityTilt(vx)
                    view.rotation = view.rotation + (targetTilt - view.rotation) * 0.25f
                }

                if ((speed > 1_500f || abs(angularVel) > 240f) && (++trailTick % 3 == 0)) {
                    particles.emitSpeedTrail(view.width / 2f, view.height / 2f)
                    ensureVfxLoop()
                }

                if (step.bouncedHorizontal || step.bouncedVertical) {
                    val bounceDir = if (vx != 0f) (if (vx < 0f) -1f else 1f) else (if (vy < 0f) -1f else 1f)
                    angularVel = MascotPhysics.computeBounceSpinBoost(step.impactSpeed, angularVel, bounceDir)
                    val impactStrength = (step.impactSpeed / 1_400f).coerceIn(0.6f, 1.8f)
                    particles.emitBounceImpact(view.width / 2f, view.height / 2f, impactStrength)
                    ensureVfxLoop()

                    val nowMs = SystemClock.uptimeMillis()
                    when {
                        step.impactSpeed >= MascotPhysics.HARD_SLAM_SPEED_PX_S -> {
                            recentSlamCount += 1
                            lastSlamUptimeMs = nowMs
                            triggerBounceSquash(view, horizontal = step.bouncedHorizontal, heavy = true)
                            if (hardSlamTracker.recordSlam(nowMs)) {
                                triggerAngryReaction(view, view)
                            } else {
                                view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                                MascotSoundEffects.play(ctx, MascotSfx.BONK_STUN)
                                particles.emitDizzyStars(view.width / 2f, spriteMarginPx + (view.height - spriteMarginPx * 2) * 0.15f)
                                ensureVfxLoop()
                                triggerTemporaryPose(view, CompanionOverlayPose.DIZZY, DIZZY_DURATION_MS)
                            }
                        }
                        step.impactSpeed >= OVERLAY_STRONG_BOUNCE_SPEED_PX_S -> {
                            triggerBounceSquash(view, horizontal = step.bouncedHorizontal, heavy = false)
                            view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                            MascotSoundEffects.play(ctx, MascotSfx.BOUNCE)
                            if (activeTempPose != CompanionOverlayPose.DIZZY && activeTempPose != CompanionOverlayPose.ANGRY) {
                                triggerTemporaryPose(view, CompanionOverlayPose.SURPRISED, SURPRISED_DURATION_MS)
                            }
                        }
                        else -> {
                            triggerBounceSquash(view, horizontal = step.bouncedHorizontal, heavy = false)
                            MascotSoundEffects.play(ctx, MascotSfx.BOUNCE)
                        }
                    }
                }

                if (!step.settled) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    flingFrame = null
                    view.rotation = MascotPhysics.shortestAngleToUpright(view.rotation)
                    view.animate().rotation(0f).setDuration(140).start()
                    particles.emitLandDust(view.width / 2f, (view.height - spriteMarginPx).toFloat())
                    ensureVfxLoop()
                    if (hypot(initialVx, initialVy) > 160f) {
                        MascotSoundEffects.play(ctx, MascotSfx.LAND_SOFT)
                    }
                    if (!temporaryPoseActive) {
                        triggerTemporaryPose(view, CompanionOverlayPose.LANDING, LANDING_DURATION_MS)
                    }
                    savePlace()
                    scheduleNextRoam(ctx)
                }
            }
        }
        flingFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun ensureVfxLoop() {
        if (vfxFrame != null || win == null || screenOff || quietMode) return
        var lastNanos = 0L
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                val view = spriteView
                if (win == null || view == null || screenOff || quietMode) {
                    vfxFrame = null
                    return
                }
                val dt = if (lastNanos == 0L) 1f / 60f else ((nanos - lastNanos) / 1e9f).coerceIn(0f, 0.05f)
                lastNanos = nanos
                val stillActive = particles.step(dt)
                view.invalidate()
                if (stillActive) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    vfxFrame = null
                }
            }
        }
        vfxFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun cancelVfxLoop() {
        vfxFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        vfxFrame = null
    }

    private fun triggerBounceSquash(view: View, horizontal: Boolean, heavy: Boolean) {
        val sx = if (horizontal) (if (heavy) 0.78f else 0.86f) else (if (heavy) 1.22f else 1.14f)
        val sy = if (horizontal) (if (heavy) 1.22f else 1.14f) else (if (heavy) 0.78f else 0.86f)
        view.animate()
            .scaleX(sx)
            .scaleY(sy)
            .setDuration(70)
            .withEndAction {
                view.animate()
                    .scaleX(1f)
                    .scaleY(1f)
                    .setInterpolator(OvershootInterpolator(2.2f))
                    .setDuration(220)
                    .start()
            }
            .start()
    }

    private fun cancelFling() {
        flingFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        flingFrame = null
    }

    private fun cancelCruise() {
        cruiseFrame?.let { Choreographer.getInstance().removeFrameCallback(it) }
        cruiseFrame = null
    }

    /**
     * Slow, free Superman-style flight across the safe screen area with a gentle vertical sine-wave
     * bob, flight-direction facing, soft climb/dive banking, and sparkle trails.
     */
    private fun startSupermanCruise(app: Context, area: Rect) {
        val w = win ?: return
        val view = spriteView ?: return
        val p = w.params
        cancelCruise()
        cancelTuckAnim()
        cancelFling()
        cancelTemporaryPose()

        val maxX = (area.right - p.width).coerceAtLeast(area.left)
        val maxY = (area.bottom - p.height).coerceAtLeast(area.top)
        val startX = p.x.toFloat()
        val startY = p.y.toFloat()
        var destX = area.left + Random.nextFloat() * (maxX - area.left).coerceAtLeast(1)
        var destY = area.top + Random.nextFloat() * (maxY - area.top).coerceAtLeast(1)
        if (hypot(destX - startX, destY - startY) < 180f) {
            destX = if (startX < (area.left + maxX) * 0.5f) maxX.toFloat() else area.left.toFloat()
        }

        val dx = destX - startX
        val dy = destY - startY
        val dist = hypot(dx, dy).coerceAtLeast(1f)
        val cruiseSpeedPxS = 160f + Random.nextFloat() * 80f // 160..240 px/s
        val durationSec = (dist / cruiseSpeedPxS).coerceIn(1.8f, 3.2f)
        val bobAmpPx = 18f + Random.nextFloat() * 8f
        val mirror = computeSupermanFlightMirror(dx)
        val bankDeg = ((dy / dist) * 12f).coerceIn(-12f, 12f)

        view.setPose(CompanionOverlayPose.FLY, mirror = mirror)
        var startNanos = 0L
        var trailTick = 0

        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                if (win !== w) return
                if (!app.canOverlay()) {
                    hide(savePlace = false)
                    return
                }
                if (startNanos == 0L) startNanos = nanos
                val elapsedSec = (nanos - startNanos) / 1e9f
                val t = (elapsedSec / durationSec).coerceIn(0f, 1f)
                // Smooth cubic ease-in-out
                val eased = if (t < 0.5f) 4f * t * t * t else 1f - (-2f * t + 2f).let { it * it * it } / 2f
                val bob = kotlin.math.sin(t * Math.PI.toFloat() * 3f) * bobAmpPx * kotlin.math.sin(t * Math.PI.toFloat())
                val curX = (startX + dx * eased).roundToInt().coerceIn(area.left, maxX)
                val curY = (startY + dy * eased + bob).roundToInt().coerceIn(area.top, maxY)
                p.x = curX
                p.y = curY
                if (!safeUpdateWindow(w)) {
                    cruiseFrame = null
                    return
                }
                val targetRot = bankDeg * kotlin.math.sin(t * Math.PI.toFloat())
                view.rotation = view.rotation + (targetRot - view.rotation) * 0.2f
                if (++trailTick % 6 == 0) {
                    particles.emitSpeedTrail(view.width / 2f, view.height / 2f)
                    ensureVfxLoop()
                }
                if (t < 1f) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    cruiseFrame = null
                    view.animate().rotation(0f).setDuration(180).start()
                    applyRestingPose(view)
                    savePlace()
                    scheduleNextRoam(app)
                }
            }
        }
        cruiseFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    /** Slides partway down the nearest left/right bezel with tiny sparks, then kicks off into flight. */
    private fun startEdgeSlide(app: Context, area: Rect) {
        val w = win ?: return
        val view = spriteView ?: return
        val p = w.params
        cancelCruise()
        cancelTuckAnim()
        cancelFling()
        cancelTemporaryPose()

        val maxX = (area.right - p.width).coerceAtLeast(area.left)
        val maxY = (area.bottom - p.height).coerceAtLeast(area.top)
        val onLeft = (p.x - area.left) <= (maxX - p.x)
        val edgeX = if (onLeft) area.left else maxX
        val startY = p.y.toFloat()
        val slideDist = (180f + Random.nextFloat() * 180f)
        val destY = if (startY + slideDist <= maxY) startY + slideDist else (startY - slideDist).coerceAtLeast(area.top.toFloat())
        val durationSec = 0.75f
        view.setPose(CompanionOverlayPose.PEEK, mirror = !onLeft)

        var startNanos = 0L
        var sparkTick = 0
        val frame = object : Choreographer.FrameCallback {
            override fun doFrame(nanos: Long) {
                if (win !== w) return
                if (startNanos == 0L) startNanos = nanos
                val t = (((nanos - startNanos) / 1e9f) / durationSec).coerceIn(0f, 1f)
                p.x = edgeX
                p.y = (startY + (destY - startY) * t).roundToInt().coerceIn(area.top, maxY)
                if (!safeUpdateWindow(w)) {
                    cruiseFrame = null
                    return
                }
                if (++sparkTick % 4 == 0) {
                    particles.emitSpeedTrail(if (onLeft) spriteMarginPx.toFloat() else (view.width - spriteMarginPx).toFloat(), view.height / 2f)
                    ensureVfxLoop()
                }
                if (t < 1f) {
                    Choreographer.getInstance().postFrameCallback(this)
                } else {
                    cruiseFrame = null
                    startSupermanCruise(app, area)
                }
            }
        }
        cruiseFrame = frame
        Choreographer.getInstance().postFrameCallback(frame)
    }

    private fun cancelRoamTimer() {
        roamRunnable?.let { mainHandler.removeCallbacks(it) }
        roamRunnable = null
    }

    private fun scheduleNextRoam(context: Context) {
        cancelRoamTimer()
        val app = context.applicationContext
        if (win == null || screenOff) return
        val settings = MascotPreferences.read(app)
        if (!settings.playfulRoamEnabled || settings.quiet || settings.awarenessLevel == CompanionAwarenessLevel.SILENT) {
            return
        }
        val delayMs = nextOverlayRoamDelayMs(settings.awarenessLevel, Random.nextInt())
        if (delayMs == Long.MAX_VALUE) return

        val runnable = Runnable {
            roamRunnable = null
            executeRoamStep(app)
        }
        roamRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun executeRoamStep(app: Context) {
        val w = win ?: return
        val view = spriteView ?: return
        val settings = MascotPreferences.read(app)
        val inQuietHours = isWithinQuietHours(
            hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
            enabled = settings.quietHoursEnabled,
            startHour = settings.quietStartHour,
            endHour = settings.quietEndHour,
        )
        if (!shouldRunOverlayRoam(
                roamEnabled = settings.playfulRoamEnabled,
                quietMode = settings.quiet,
                inQuietHours = inQuietHours,
                awarenessLevel = settings.awarenessLevel,
                screenOn = !screenOff,
                dragging = dragging,
                flinging = flingFrame != null || cruiseFrame != null,
                cardOpen = overlayCardOpen,
            )
        ) {
            scheduleNextRoam(app)
            return
        }

        val action = pickOverlayRoamAction(lastRoamAction, Random.nextInt())
        lastRoamAction = action
        val area = app.overlayArea()
        val (vx, vy) = if (area != null) {
            computeRoamImpulse(
                action = action,
                posX = w.params.x.toFloat(),
                posY = w.params.y.toFloat(),
                areaLeft = area.left.toFloat(),
                areaTop = area.top.toFloat(),
                areaRight = area.right.toFloat(),
                areaBottom = area.bottom.toFloat(),
                sizePx = w.params.width.toFloat(),
                seed = Random.nextInt(),
            )
        } else {
            0f to 0f
        }

        when (action) {
            OverlayRoamAction.SUPERMAN_CRUISE -> {
                if (area != null) {
                    startSupermanCruise(app, area)
                } else {
                    scheduleNextRoam(app)
                }
            }
            OverlayRoamAction.PINBALL_ZOOMIES -> {
                MascotSoundEffects.play(app, MascotSfx.WHOOSH)
                triggerTemporaryPose(view, CompanionOverlayPose.SURPRISED, SURPRISED_DURATION_MS)
                startFlingGlide(vx, vy)
            }
            OverlayRoamAction.EDGE_SLIDE -> {
                if (area != null) {
                    startEdgeSlide(app, area)
                } else {
                    scheduleNextRoam(app)
                }
            }
            OverlayRoamAction.SELF_YEET_FLIP -> {
                MascotSoundEffects.play(app, MascotSfx.HAPPY_CHIME)
                particles.emitPetBurst(view.width / 2f, view.height * 0.4f)
                ensureVfxLoop()
                view.animate().rotationBy(360f).setDuration(420).withEndAction { view.rotation = 0f }.start()
                triggerTemporaryPose(view, CompanionOverlayPose.HAPPY_JUMP, 850L)
                startFlingGlide(vx, vy)
            }
            OverlayRoamAction.ZOOM_ACROSS -> {
                triggerTemporaryPose(view, CompanionOverlayPose.HAPPY_JUMP, SURPRISED_DURATION_MS)
                startFlingGlide(vx, vy)
            }
            OverlayRoamAction.HOP_NEARBY -> {
                triggerTemporaryPose(view, CompanionOverlayPose.HAPPY_JUMP, 750L)
                startFlingGlide(vx, vy)
            }
            OverlayRoamAction.CROSS_TO_OPPOSITE_EDGE -> {
                triggerTemporaryPose(view, CompanionOverlayPose.WAVE, 900L)
                startFlingGlide(vx, vy)
            }
            OverlayRoamAction.PLAY_TRICK -> {
                if (Random.nextInt(4) == 0) {
                    triggerTemporaryPose(view, CompanionOverlayPose.IDLE_FIDGET, IDLE_FIDGET_DURATION_MS)
                } else {
                    triggerRandomInteraction(view, view)
                }
                scheduleNextRoam(app)
            }
            OverlayRoamAction.NAP_SLEEP -> {
                if (Random.nextInt(3) == 0) {
                    triggerTemporaryPose(view, CompanionOverlayPose.IDLE_FIDGET, IDLE_FIDGET_DURATION_MS)
                } else {
                    triggerTemporaryPose(view, CompanionOverlayPose.SLEEP, NAP_DURATION_MS)
                }
                scheduleNextRoam(app)
            }
        }
    }

    private fun safeUpdateWindow(w: OverlayWindow?): Boolean {
        val target = w ?: return false
        if (!target.view.isAttachedToWindow) return false
        if (!target.view.context.canOverlay()) {
            hide(savePlace = false)
            return false
        }
        return runCatching { target.update() }.getOrDefault(false)
    }

    private fun reclampIfAreaChanged(context: Context) {
        val w = win ?: return
        val area = context.overlayArea() ?: return
        if (area.width() == lastAreaWidth && area.height() == lastAreaHeight) return
        lastAreaWidth = area.width()
        lastAreaHeight = area.height()
        reclampToCurrentArea(context)
    }

    private fun reclampToCurrentArea(context: Context) {
        val w = win ?: return
        if (!context.canOverlay()) {
            hide(savePlace = false)
            return
        }
        val area = context.overlayArea() ?: return
        lastAreaWidth = area.width()
        lastAreaHeight = area.height()
        val (clampedX, clampedY) = clampOverlayPosition(
            x = w.params.x,
            y = w.params.y,
            width = w.params.width,
            height = w.params.height,
            areaLeft = area.left,
            areaTop = area.top,
            areaRight = area.right,
            areaBottom = area.bottom,
        )
        if (clampedX != w.params.x || clampedY != w.params.y) {
            w.params.x = clampedX
            w.params.y = clampedY
            safeUpdateWindow(w)
            spriteView?.let { if (!temporaryPoseActive) applyRestingPose(it) }
            savePlace()
        }
    }

    private fun startFrameLoop() {
        stopFrameLoop()
        if (quietMode || screenOff || win == null) return
        val runnable = object : Runnable {
            override fun run() {
                val w = win ?: return
                if (screenOff || quietMode) return
                reclampIfAreaChanged(w.view.context)
                val v = spriteView
                v?.advanceFrame(quiet = quietMode)
                val delayMs = when (v?.currentPose()) {
                    CompanionOverlayPose.FLY,
                    CompanionOverlayPose.IDLE_FIDGET -> FAST_FRAME_TICK_MS
                    else -> FRAME_TICK_MS
                }
                mainHandler.postDelayed(this, delayMs)
            }
        }
        tickRunnable = runnable
        mainHandler.postDelayed(runnable, FRAME_TICK_MS)
    }

    private fun stopFrameLoop() {
        tickRunnable?.let { mainHandler.removeCallbacks(it) }
        tickRunnable = null
    }

    private fun registerSystemReceiver(app: Context) {
        unregisterSystemReceiver()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> {
                        screenOff = true
                        stopFrameLoop()
                        cancelVfxLoop()
                        cancelRoamTimer()
                    }
                    Intent.ACTION_SCREEN_ON -> {
                        screenOff = false
                        startFrameLoop()
                        scheduleNextRoam(app)
                    }
                    Intent.ACTION_CONFIGURATION_CHANGED -> {
                        reclampToCurrentArea(app)
                    }
                }
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_CONFIGURATION_CHANGED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                app.registerReceiver(receiver, filter)
            }
            systemReceiver = receiver
            receiverContext = app
        }
    }

    private fun unregisterSystemReceiver() {
        val receiver = systemReceiver ?: return
        val ctx = receiverContext
        systemReceiver = null
        receiverContext = null
        if (ctx != null) {
            runCatching { ctx.unregisterReceiver(receiver) }
        }
    }

    private fun savePlace() {
        val w = win ?: return
        val app = w.view.context.applicationContext
        val metrics = app.resources.displayMetrics
        val area = app.overlayArea() ?: Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
        val normalized = overlayPxToNormalized(
            x = w.params.x,
            y = w.params.y,
            width = w.params.width,
            height = w.params.height,
            areaLeft = area.left,
            areaTop = area.top,
            areaRight = area.right,
            areaBottom = area.bottom,
        )
        MascotPreferences.updatePosition(app, normalized)
    }

    private fun loadSpriteSheets(context: Context): Map<CompanionOverlayPose, Bitmap> {
        val idle = decodeAssetBitmap(context, "$ASSET_DIR/idle.png")
        val peek = decodeAssetBitmap(context, "$ASSET_DIR/peek.png") ?: idle
        val pet = decodeAssetBitmap(context, "$ASSET_DIR/pet.png") ?: idle
        val surprised = decodeAssetBitmap(context, "$ASSET_DIR/surprised.png") ?: idle
        val wave = decodeAssetBitmap(context, "$ASSET_DIR/wave.png") ?: idle
        val happyJump = decodeAssetBitmap(context, "$ASSET_DIR/happy_jump.png") ?: pet ?: wave ?: idle
        val twirl = decodeAssetBitmap(context, "$ASSET_DIR/twirl.png") ?: wave ?: pet ?: idle
        val giggle = decodeAssetBitmap(context, "$ASSET_DIR/giggle.png") ?: pet ?: idle
        val sleep = decodeAssetBitmap(context, "$ASSET_DIR/sleep.png") ?: idle
        val drag = decodeAssetBitmap(context, "$ASSET_DIR/drag.png") ?: idle
        val landing = decodeAssetBitmap(context, "$ASSET_DIR/landing.png") ?: idle
        val dizzy = decodeAssetBitmap(context, "$ASSET_DIR/dizzy.png") ?: surprised ?: idle
        val angry = decodeAssetBitmap(context, "$ASSET_DIR/angry.png") ?: surprised ?: idle
        val fly = decodeAssetBitmap(context, "$ASSET_DIR/fly.png") ?: drag ?: idle
        val idleFidget = decodeAssetBitmap(context, "$ASSET_DIR/idle_fidget.png") ?: idle
        val map = HashMap<CompanionOverlayPose, Bitmap>(15)
        if (idle != null) map[CompanionOverlayPose.IDLE] = idle
        if (peek != null) map[CompanionOverlayPose.PEEK] = peek
        if (pet != null) map[CompanionOverlayPose.PET] = pet
        if (surprised != null) map[CompanionOverlayPose.SURPRISED] = surprised
        if (wave != null) map[CompanionOverlayPose.WAVE] = wave
        if (happyJump != null) map[CompanionOverlayPose.HAPPY_JUMP] = happyJump
        if (twirl != null) map[CompanionOverlayPose.TWIRL] = twirl
        if (giggle != null) map[CompanionOverlayPose.GIGGLE] = giggle
        if (sleep != null) map[CompanionOverlayPose.SLEEP] = sleep
        if (drag != null) map[CompanionOverlayPose.DRAG] = drag
        if (landing != null) map[CompanionOverlayPose.LANDING] = landing
        if (dizzy != null) map[CompanionOverlayPose.DIZZY] = dizzy
        if (angry != null) map[CompanionOverlayPose.ANGRY] = angry
        if (fly != null) map[CompanionOverlayPose.FLY] = fly
        if (idleFidget != null) map[CompanionOverlayPose.IDLE_FIDGET] = idleFidget
        return map
    }

    private fun decodeAssetBitmap(context: Context, assetPath: String): Bitmap? =
        runCatching {
            context.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
}

internal const val OVERLAY_SURPRISED_SPEED_PX_S: Float = 1_400f
internal const val OVERLAY_STRONG_BOUNCE_SPEED_PX_S: Float = MascotPhysics.STRONG_BOUNCE_SPEED_PX_S
internal const val OVERLAY_MAX_TILT_DEGREES: Float = 16f
internal const val OVERLAY_EDGE_STRIP_DP: Float = 18f

internal enum class CompanionOverlayPose {
    IDLE,
    PEEK,
    PET,
    SURPRISED,
    WAVE,
    HAPPY_JUMP,
    TWIRL,
    GIGGLE,
    SLEEP,
    DRAG,
    LANDING,
    DIZZY,
    ANGRY,
    FLY,
    IDLE_FIDGET,
}

internal enum class OverlayRoamAction {
    SUPERMAN_CRUISE,
    PINBALL_ZOOMIES,
    EDGE_SLIDE,
    SELF_YEET_FLIP,
    ZOOM_ACROSS,
    HOP_NEARBY,
    CROSS_TO_OPPOSITE_EDGE,
    PLAY_TRICK,
    NAP_SLEEP,
}

/**
 * `fly.png` faces right when unflipped; mirror horizontally when flying left (`vx < 0f`).
 */
internal fun computeSupermanFlightMirror(vx: Float): Boolean = vx < 0f

/**
 * Decides whether Gemini Chan playfully fights the user's hand on grab (~25% base chance,
 * ~55% if she was recently slammed/tossed).
 */
internal fun shouldFightHand(recentSlams: Int, seed: Int): Boolean {
    val roll = Math.floorMod(seed, 100)
    val threshold = if (recentSlams > 0) 55 else 25
    return roll < threshold
}

/**
 * Pure gate deciding whether autonomous Shimeji-style roaming may execute right now.
 */
internal fun shouldRunOverlayRoam(
    roamEnabled: Boolean,
    quietMode: Boolean,
    inQuietHours: Boolean,
    awarenessLevel: CompanionAwarenessLevel,
    screenOn: Boolean,
    dragging: Boolean,
    flinging: Boolean,
    cardOpen: Boolean,
): Boolean = roamEnabled &&
    !quietMode &&
    !inQuietHours &&
    awarenessLevel != CompanionAwarenessLevel.SILENT &&
    screenOn &&
    !dragging &&
    !flinging &&
    !cardOpen

/**
 * Computes the next autonomous roam delay based on [awarenessLevel] and a deterministic [seed].
 */
internal fun nextOverlayRoamDelayMs(awarenessLevel: CompanionAwarenessLevel, seed: Int): Long = when (awarenessLevel) {
    CompanionAwarenessLevel.EXPRESSIVE -> 10_000L + Math.floorMod(seed, 8_001).toLong()
    CompanionAwarenessLevel.AWARE -> 14_000L + Math.floorMod(seed, 10_001).toLong()
    CompanionAwarenessLevel.SILENT -> Long.MAX_VALUE
}

/**
 * Picks an autonomous [OverlayRoamAction] without repeating [last] twice in a row, weighted
 * generously toward [OverlayRoamAction.SUPERMAN_CRUISE].
 */
internal fun pickOverlayRoamAction(last: OverlayRoamAction?, seed: Int): OverlayRoamAction {
    val weighted = listOf(
        OverlayRoamAction.SUPERMAN_CRUISE,
        OverlayRoamAction.SUPERMAN_CRUISE,
        OverlayRoamAction.PINBALL_ZOOMIES,
        OverlayRoamAction.EDGE_SLIDE,
        OverlayRoamAction.SELF_YEET_FLIP,
        OverlayRoamAction.ZOOM_ACROSS,
        OverlayRoamAction.HOP_NEARBY,
        OverlayRoamAction.CROSS_TO_OPPOSITE_EDGE,
        OverlayRoamAction.PLAY_TRICK,
        OverlayRoamAction.NAP_SLEEP,
    )
    val candidates = if (last != null) weighted.filter { it != last } else weighted
    val idx = Math.floorMod(seed, candidates.size)
    return candidates[idx]
}

/**
 * Computes a `(velX, velY)` impulse in px/s for an autonomous [action] that feeds straight into
 * the 2D fling/bounce physics engine.
 */
internal fun computeRoamImpulse(
    action: OverlayRoamAction,
    posX: Float,
    posY: Float,
    areaLeft: Float,
    areaTop: Float,
    areaRight: Float,
    areaBottom: Float,
    sizePx: Float,
    seed: Int,
): Pair<Float, Float> {
    val centerX = posX + sizePx / 2f
    val areaCenterX = areaLeft + (areaRight - areaLeft) / 2f
    val towardFartherX = if (centerX < areaCenterX) 1f else -1f

    return when (action) {
        OverlayRoamAction.PINBALL_ZOOMIES -> {
            val speed = 1_800f + Math.floorMod(seed, 601).toFloat()
            val dirY = if (Math.floorMod(seed * 13 + 5, 2) == 0) -1f else 1f
            (towardFartherX * speed * 0.8f) to (dirY * speed * 0.6f)
        }
        OverlayRoamAction.SELF_YEET_FLIP -> {
            val dirX = if (Math.floorMod(seed, 2) == 0) 1f else -1f
            (dirX * 320f) to -780f
        }
        OverlayRoamAction.ZOOM_ACROSS -> {
            val speedX = 1_400f + Math.floorMod(seed, 801).toFloat()
            val vy = -650f + Math.floorMod(seed * 31 + 7, 1_301).toFloat()
            (towardFartherX * speedX) to vy
        }
        OverlayRoamAction.HOP_NEARBY -> {
            val dirX = when {
                posX - areaLeft < sizePx -> 1f
                (areaRight - (posX + sizePx)) < sizePx -> -1f
                else -> if (Math.floorMod(seed, 2) == 0) 1f else -1f
            }
            (dirX * 450f) to -550f
        }
        OverlayRoamAction.CROSS_TO_OPPOSITE_EDGE -> {
            val speedX = 1_100f + Math.floorMod(seed, 401).toFloat()
            val vy = -120f + Math.floorMod(seed * 17 + 3, 241).toFloat()
            (towardFartherX * speedX) to vy
        }
        OverlayRoamAction.SUPERMAN_CRUISE,
        OverlayRoamAction.EDGE_SLIDE,
        OverlayRoamAction.PLAY_TRICK,
        OverlayRoamAction.NAP_SLEEP -> 0f to 0f
    }
}

internal enum class OverlayRestEdge {
    FREE,
    PEEK_LEFT,
    PEEK_RIGHT,
}

internal enum class OverlayTapAction {
    NONE,
    OPEN_MINI_SHEET,
    OPEN_APP,
    RANDOM_INTERACTION,
}

internal enum class OverlayInteraction {
    HAPPY_JUMP,
    TWIRL,
    GIGGLE,
    PET_HEART,
    WAVE_HELLO,
    STARTLE_HOP,
}

/** Maps a completed tap count to the corresponding overlay gesture action. */
internal fun resolveOverlayTapAction(tapCount: Int): OverlayTapAction = when {
    tapCount <= 0 -> OverlayTapAction.NONE
    tapCount == 1 -> OverlayTapAction.OPEN_MINI_SHEET
    tapCount == 2 -> OverlayTapAction.OPEN_APP
    else -> OverlayTapAction.RANDOM_INTERACTION
}

/**
 * Picks a playful [OverlayInteraction] using [seed], avoiding repeating [last] twice in a row
 * whenever more than one interaction exists.
 */
internal fun pickRandomOverlayInteraction(last: OverlayInteraction?, seed: Int): OverlayInteraction {
    val all = OverlayInteraction.entries
    val candidates = if (last != null && all.size > 1) all.filter { it != last } else all
    val idx = Math.floorMod(seed, candidates.size)
    return candidates[idx]
}

/**
 * Clamps an overlay window's `(x, y)` inside `[areaLeft - horizontalTuckPx..areaRight - width + horizontalTuckPx]`
 * horizontally while keeping `y` strictly inside `[areaTop..areaBottom - height]` (safe status/nav bars).
 */
internal fun clampOverlayPosition(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    areaLeft: Int,
    areaTop: Int,
    areaRight: Int,
    areaBottom: Int,
    horizontalTuckPx: Int = 0,
): Pair<Int, Int> {
    val tuck = horizontalTuckPx.coerceAtLeast(0)
    val minX = areaLeft - tuck
    val maxX = (areaRight - width + tuck).coerceAtLeast(minX)
    val maxY = (areaBottom - height).coerceAtLeast(areaTop)
    return x.coerceIn(minX, maxX) to y.coerceIn(areaTop, maxY)
}

/**
 * `peek.png` is drawn peeking out from the LEFT edge (cut-off wall on the left, facing right),
 * so flip horizontally on [OverlayRestEdge.PEEK_RIGHT] and keep unflipped on [OverlayRestEdge.PEEK_LEFT].
 */
internal fun shouldMirrorOverlayPeek(edge: OverlayRestEdge): Boolean = edge == OverlayRestEdge.PEEK_RIGHT

/** Converts overlay window top-left pixels inside an overlay area into normalized `0f..1f` coordinates. */
internal fun overlayPxToNormalized(
    x: Int,
    y: Int,
    width: Int,
    height: Int,
    areaLeft: Int,
    areaTop: Int,
    areaRight: Int,
    areaBottom: Int,
): MascotPoint {
    val availW = (areaRight - areaLeft - width).toFloat()
    val availH = (areaBottom - areaTop - height).toFloat()
    val normX = if (availW > 0f) ((x - areaLeft) / availW).coerceIn(0f, 1f) else 0f
    val normY = if (availH > 0f) ((y - areaTop) / availH).coerceIn(0f, 1f) else 0f
    return MascotPoint(normX, normY)
}

/** Maps normalized `0f..1f` coordinates into clamped overlay window top-left pixels inside an overlay area. */
internal fun normalizedToOverlayPx(
    normalized: MascotPoint,
    width: Int,
    height: Int,
    areaLeft: Int,
    areaTop: Int,
    areaRight: Int,
    areaBottom: Int,
): Pair<Int, Int> {
    val availW = (areaRight - areaLeft - width).coerceAtLeast(0)
    val availH = (areaBottom - areaTop - height).coerceAtLeast(0)
    val normX = if (normalized.x.isFinite()) normalized.x.coerceIn(0f, 1f) else 0f
    val normY = if (normalized.y.isFinite()) normalized.y.coerceIn(0f, 1f) else 0f
    val px = areaLeft + (availW * normX).roundToInt()
    val py = areaTop + (availH * normY).roundToInt()
    return px to py
}

/**
 * Advances one 2D fling step for the system overlay using exponential air friction and elastic
 * 4-wall bounces.
 */
internal fun stepOverlayFling(
    x: Float,
    y: Float,
    vx: Float,
    vy: Float,
    minX: Float,
    maxX: Float,
    minY: Float,
    maxY: Float,
    dtSeconds: Float,
): MascotFlingStep = MascotPhysics.stepFling(
    x = x,
    y = y,
    vx = vx,
    vy = vy,
    minX = minX,
    maxX = maxX,
    minY = minY,
    maxY = maxY,
    dtSeconds = dtSeconds,
)

/** Velocity-reactive rotation (degrees) proportional to horizontal velocity, clamped to ±16°. */
internal fun computeOverlayVelocityTilt(velX: Float): Float {
    if (!velX.isFinite()) return 0f
    return (velX / 2200f).coerceIn(-1f, 1f) * OVERLAY_MAX_TILT_DEGREES
}

/** True when a fling release is fast enough to trigger the `surprised` pose. */
internal fun isFastOverlayFling(velX: Float, velY: Float): Boolean {
    if (!velX.isFinite() || !velY.isFinite()) return false
    return hypot(velX, velY) > OVERLAY_SURPRISED_SPEED_PX_S
}

/**
 * Decides whether a settled system-overlay mascot should peek at the left/right edge or stay
 * upright in [OverlayRestEdge.FREE] (only peeking when parked within [edgeStripPx] of an edge).
 */
internal fun resolveOverlayRestEdge(
    x: Int,
    width: Int,
    areaLeft: Int,
    areaRight: Int,
    edgeStripPx: Int,
): OverlayRestEdge {
    val strip = edgeStripPx.coerceAtLeast(0)
    val leftGap = x - areaLeft
    val rightGap = areaRight - (x + width)
    val nearLeft = leftGap <= strip
    val nearRight = rightGap <= strip
    return when {
        nearLeft && nearRight -> if (abs(leftGap) <= abs(rightGap)) OverlayRestEdge.PEEK_LEFT else OverlayRestEdge.PEEK_RIGHT
        nearLeft -> OverlayRestEdge.PEEK_LEFT
        nearRight -> OverlayRestEdge.PEEK_RIGHT
        else -> OverlayRestEdge.FREE
    }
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

/**
 * Lightweight custom `View` rendering Gemini Chan's pixel-art sprite sheets centered inside a
 * padded transparent margin alongside [MascotParticleSystem] VFX so spin/rings/stars never clip.
 */
private class CompanionOverlaySpriteView(
    context: Context,
    private val marginPx: Int,
    private val particles: MascotParticleSystem,
) : View(context) {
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

    fun currentPose(): CompanionOverlayPose = pose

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
        val bmp = activeBitmap()
        if (bmp != null && !bmp.isRecycled && width > 0 && height > 0) {
            val count = spriteFrameCount(bmp.width, bmp.height)
            val safeFrame = frameIndex.coerceIn(0, count - 1)
            val frameW = (bmp.width / count).coerceAtLeast(1)

            val pad = marginPx.coerceIn(0, (minOf(width, height) / 3))
            srcRect.set(safeFrame * frameW, 0, (safeFrame + 1) * frameW, bmp.height)
            dstRect.set(pad, pad, width - pad, height - pad)

            if (mirrorHorizontal) {
                canvas.save()
                canvas.scale(-1f, 1f, width / 2f, height / 2f)
                canvas.drawBitmap(bmp, srcRect, dstRect, pixelPaint)
                canvas.restore()
            } else {
                canvas.drawBitmap(bmp, srcRect, dstRect, pixelPaint)
            }
        }
        particles.drawOnAndroidCanvas(canvas)
    }
}
