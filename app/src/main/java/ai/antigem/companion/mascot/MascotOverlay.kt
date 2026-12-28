package ai.antigem.companion.mascot

import android.content.Context
import android.graphics.BitmapFactory
import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt
import kotlin.random.Random

private val MascotSettleSpring = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

private val MascotSquashSpring = spring<Float>(
    dampingRatio = 0.4f,
    stiffness = Spring.StiffnessMedium,
)

private val MascotSparkleBurst: List<MascotParticle> = MascotPhysics.burstParticles(sparkles = 8, hearts = 0)
private val MascotSparkleGold = Color(0xFFFFD54F)
private val MascotSparkleLavender = Color(0xFFC7B3FF)

/** Pixel distance from a safe edge within which a settled mascot peeks off that edge. */
private val MascotEdgeDockThreshold = 18.dp

/** Pixel distance from the safe bottom within which a settled mascot perches on the composer. */
private val MascotPerchThreshold = 32.dp

/** Idle duration without interaction while free and idle before entering `sleep`. */
private const val MascotSleepIdleTimeoutMs = 45_000L

/** Fallback hold durations for non-looping `wave` and `surprised` reactions when not set in manifest. */
private const val MascotWaveHoldMs = 1_400L
private const val MascotSurprisedHoldMs = 900L
private const val MascotDizzyHoldMs = 1_800L
private const val MascotAngryHoldMs = 2_400L
private const val MascotStateDizzy = "dizzy"
private const val MascotStateAngry = "angry"
private const val MascotStateFly = "fly"
private const val MascotStateIdleFidget = "idle_fidget"
private const val MascotHandFightSlipMs = 1_200L

private const val COMPANION_PORTRAIT_ASSET = "companions/gemini-chan/portrait.png"

private object CompanionPortraitCache {
    private val lock = Mutex()
    @Volatile private var loaded = false
    @Volatile private var cached: ImageBitmap? = null

    suspend fun load(context: Context): ImageBitmap? {
        if (loaded) return cached
        return lock.withLock {
            if (loaded) return@withLock cached
            val decoded = withContext(Dispatchers.IO) {
                try {
                    context.applicationContext.assets.open(COMPANION_PORTRAIT_ASSET).use { stream ->
                        BitmapFactory.decodeStream(stream)?.asImageBitmap()
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    null
                }
            }
            cached = decoded
            loaded = true
            decoded
        }
    }
}

/** Loads and caches Gemini Chan's bundled portrait avatar on [Dispatchers.IO], or null if unavailable. */
@Composable
fun rememberCompanionPortrait(): ImageBitmap? {
    val context = LocalContext.current
    var portrait by remember { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(context) {
        portrait = CompanionPortraitCache.load(context)
    }
    return portrait
}

/**
 * Reusable full-screen, non-interactive mascot overlay.
 *
 * Layout and touch:
 * - The overlay root is a plain full-size [Box] with no pointer input, so only the sprite-sized
 *   hitbox consumes touches; every other pixel passes through to the content underneath.
 * - [sprite] is a loaded [MascotSpriteSet]; when it is null the overlay draws nothing and
 *   intercepts nothing.
 * - The hitbox is `size` wide and `size * frameHeight / frameWidth` tall, drawn with [opacity]
 *   and given [contentDescription] plus a semantics click action ([onOpen]) for accessibility.
 *
 * Reactions:
 * - tap -> [onOpen]
 * - double tap -> [onPet] plus a brief floating heart burst above the sprite (skipped when
 *   [reducedMotion] is true)
 * - long press -> [onMenu]
 * - double tap also plays a golden/lavender sparkle burst, a squash-and-stretch and a small hop
 *   (all skipped under [reducedMotion] / quiet mode)
 * - when [petActionLabel] is non-null, accessibility services also get a custom pet action
 * - drag past touch slop -> `drag` pose while dragging and while the bounded fling settles;
 *   release projects a bounded fling target (from pointer velocity), springs to it, reports the
 *   settled normalized position through [onSettled], plays `landing` (non-looping) and returns to
 *   `idle`. Cancellation restores the last resting position and `idle`.
 *
 * Bounds and insets:
 * - System bars and display cutout define the stable [MascotPosition] layout bounds that
 *   [initialPositionNormalized] and [onSettled] refer to.
 * - IME and [composerInset] temporarily shrink the safe bounds used for clamping and fling
 *   targets. They are never folded into the stored normalized position, so opening/closing the
 *   keyboard does not drift the mascot after it closes.
 * - Container resizes (rotation, window size changes) re-clamp from the same normalized position.
 *
 * External activity:
 * - [activity] defaults to idle. Its ongoing state (`thinking`, `working`, `waiting`,
 *   `approval`) plays while the sprite is at rest. Drag/settle and `landing` always take
 *   precedence, after which the latest ongoing state resumes. One-shot events (`success`,
 *   `error`) play once per monotonically increasing [MascotEvent.id] and never repeat on
 *   recomposition; when reduced motion is active they are skipped and consumed.
 *
 * Motion:
 * - No playback clock runs while the host lifecycle is not RESUMED or while [reducedMotion] is
 *   true; a non-looping `landing` state is reset to `idle` in that case so it can never stay
 *   stuck. With reduced motion, drag release snaps to the clamped position with no fling/spring
 *   and `landing` is skipped.
 *
 * Docking and living motion:
 * - When a drag/fling settles, [resolveMascotDock] decides whether she peeks off the left/right
 *   edge (~38% hidden, inward tilt), perches flush on the composer bar (only when
 *   [composerInset] > 0) or rests free. The dock is display-only: [onSettled] still reports the
 *   clamped in-bounds position. Tapping while peeking calls [onOpen]; dragging breaks free.
 * - While dragging she dangles with a tilt proportional to horizontal velocity; landing and pet
 *   play a spring squash-and-stretch. At rest (free or perched) she breathes with a subtle bob.
 *   None of this runs while [reducedMotion] is true or the lifecycle is not RESUMED.
 * - [onMetaInteraction] (optional) reports pet, edge dock, composer perch and fling milestones.
 *
 * This composable performs no persistence and no root wiring; the caller holds the position and
 * decides what the callbacks do.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MascotOverlay(
    sprite: MascotSpriteSet?,
    contentDescription: String,
    modifier: Modifier = Modifier,
    size: Dp = MascotSpriteSize,
    opacity: Float = 1f,
    reducedMotion: Boolean = false,
    initialPositionNormalized: MascotPoint = MascotPoint.Center,
    composerInset: Dp = 0.dp,
    onSettled: ((MascotPoint) -> Unit)? = null,
    onOpen: () -> Unit = {},
    onPet: () -> Unit = {},
    onMenu: () -> Unit = {},
    petActionLabel: String? = null,
    activity: MascotActivity = MascotActivity(),
    bubbleText: String? = null,
    onBubbleTap: (() -> Unit)? = null,
    onBubbleDismiss: (() -> Unit)? = null,
    hidden: Boolean = false,
    onMetaInteraction: ((MascotMetaEvent) -> Unit)? = null,
) {
    val loaded = sprite ?: return

    val density = LocalDensity.current
    val context = LocalContext.current
    val layoutDirection = LocalLayoutDirection.current
    val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    val resumed = lifecycleState.isAtLeast(Lifecycle.State.RESUMED)
    val motionAllowed = resumed && !reducedMotion

    val aspectRatio = if (loaded.manifest.frameWidth > 0) {
        loaded.manifest.frameHeight.toFloat() / loaded.manifest.frameWidth.toFloat()
    } else {
        1f
    }
    val spriteWidthPx = with(density) { size.toPx() }
    val spriteHeightPx = with(density) { (size * aspectRatio).toPx() }

    // System bars and cutout are the stable layout bounds; IME and composer inset only clamp the
    // rendered position and fling targets, never the stored normalized position.
    val systemBars = WindowInsets.systemBars
    val cutout = WindowInsets.displayCutout
    val ime = WindowInsets.imeAnimationTarget
    val leftInset = maxOf(
        systemBars.getLeft(density, layoutDirection),
        cutout.getLeft(density, layoutDirection),
    ).toFloat()
    val topInset = maxOf(systemBars.getTop(density), cutout.getTop(density)).toFloat()
    val rightInset = maxOf(
        systemBars.getRight(density, layoutDirection),
        cutout.getRight(density, layoutDirection),
    ).toFloat()
    val barsBottom = maxOf(systemBars.getBottom(density), cutout.getBottom(density)).toFloat()
    val imeBottom = ime.getBottom(density).toFloat()
    val composerInsetPx = with(density) { composerInset.toPx() }.coerceAtLeast(0f)
    val bottomInset = MascotPosition.bottomInset(barsBottom, imeBottom, composerInsetPx)

    var containerSize by remember { mutableStateOf(IntSize.Zero) }
    val speechBubble = bubbleText?.takeIf { it.isNotBlank() }
    var bubbleSize by remember(speechBubble) { mutableStateOf(IntSize.Zero) }
    val layoutInsets = MascotInsets(left = leftInset, top = topInset, right = rightInset, bottom = barsBottom)
    val safeInsets = MascotInsets(left = leftInset, top = topInset, right = rightInset, bottom = bottomInset)
    val layoutBounds = MascotPosition.safeBounds(
        containerWidth = containerSize.width.toFloat(),
        containerHeight = containerSize.height.toFloat(),
        insets = layoutInsets,
    )
    val safeBounds = MascotPosition.safeBounds(
        containerWidth = containerSize.width.toFloat(),
        containerHeight = containerSize.height.toFloat(),
        insets = safeInsets,
    )

    // Authoritative resting position: normalized against the stable layout bounds and unaffected
    // by transient IME/composer clamping.
    var restingNormalized by remember {
        mutableStateOf(MascotPosition.clampNormalized(initialPositionNormalized))
    }
    // Pixel position while dragging or while the release spring is running; null at rest.
    var livePosition by remember { mutableStateOf<MascotPoint?>(null) }
    var dragStartPx by remember { mutableStateOf(MascotPoint.Zero) }
    // `landing` plays after a drag/fling settles; `petting` plays on double-tap pet; a one-shot
    // event may play in between and the ongoing activity. All are overridden while
    // `livePosition != null` (drag/settle).
    var landing by remember { mutableStateOf(false) }
    var petting by remember { mutableStateOf(false) }
    var hasWavedOnMount by rememberSaveable { mutableStateOf(false) }
    var waveUntilMs by remember { mutableLongStateOf(0L) }
    var waving by remember { mutableStateOf(false) }
    var surprisedUntilMs by remember { mutableLongStateOf(0L) }
    var surprised by remember { mutableStateOf(false) }
    var dizzyUntilMs by remember { mutableLongStateOf(0L) }
    var dizzy by remember { mutableStateOf(false) }
    var angryUntilMs by remember { mutableLongStateOf(0L) }
    var angry by remember { mutableStateOf(false) }
    var spinRotation by remember { mutableFloatStateOf(0f) }
    var isSupermanFlying by remember { mutableStateOf(false) }
    var flightFacingLeft by remember { mutableStateOf(false) }
    var flightBankDeg by remember { mutableFloatStateOf(0f) }
    var roamTrickState by remember { mutableStateOf<String?>(null) }
    var idleFidgetActive by remember { mutableStateOf(false) }
    var lastRoamAction by remember { mutableStateOf<InAppRoamAction?>(null) }
    var isFightingHand by remember { mutableStateOf(false) }
    var fightStartMs by remember { mutableLongStateOf(0L) }
    var recentSlamCount by remember { mutableIntStateOf(0) }
    val mascotSettings = MascotPreferences.current()
    val particles = remember { MascotParticleSystem() }
    var particleSignal by remember { mutableIntStateOf(0) }
    var particleFrameNonce by remember { mutableIntStateOf(0) }
    val shakeDetector = remember { DragShakeDetector() }
    val hardSlamTracker = remember { HardSlamTracker() }
    var playingEvent by remember { mutableStateOf<MascotEvent?>(null) }
    var lastConsumedEventId by rememberSaveable { mutableLongStateOf(MascotReaction.NO_EVENT_ID) }
    var isSleeping by remember { mutableStateOf(false) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var petPulse by remember { mutableIntStateOf(0) }
    var petProgress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    val currentOnMeta by rememberUpdatedState(onMetaInteraction)

    // Display-only dock; never folded into the stored normalized position.
    var dockState by remember { mutableStateOf(MascotDockState.FREE) }
    var lastSettledNormalized by remember { mutableStateOf<MascotPoint?>(null) }
    var dragging by remember { mutableStateOf(false) }
    var dragVelocityX by remember { mutableFloatStateOf(0f) }
    var lastDragTotalX by remember { mutableFloatStateOf(0f) }
    var lastDragUptime by remember { mutableLongStateOf(0L) }
    val squash = remember { Animatable(0f) }
    val hop = remember { Animatable(0f) }
    var hopJob by remember { mutableStateOf<Job?>(null) }
    val hopPx = with(density) { 14.dp.toPx() }
    val handFightAmpPx = with(density) { 8.dp.toPx() }
    val breathLiftPx = with(density) { 2.5.dp.toPx() }
    val edgeThresholdPx = with(density) { MascotEdgeDockThreshold.toPx() }
    val perchThresholdPx = with(density) { MascotPerchThreshold.toPx() }

    // An external position change (e.g. system overlay drag while backgrounded, or reset position)
    // that we did not report ourselves immediately syncs restingNormalized (when not dragging) and
    // drops any stale dock or in-flight settle so she reappears seamlessly at the new coordinates.
    LaunchedEffect(initialPositionNormalized) {
        val requested = MascotPosition.clampNormalized(initialPositionNormalized)
        if (dragging) return@LaunchedEffect
        val last = lastSettledNormalized
        if (last == null || abs(last.x - requested.x) > 0.001f || abs(last.y - requested.y) > 0.001f) {
            settleJob?.cancel()
            settleJob = null
            livePosition = null
            restingNormalized = requested
            lastSettledNormalized = requested
            dockState = MascotDockState.FREE
        }
    }

    // Dangle relaxes when the finger pauses (no move events arrive while it is still).
    LaunchedEffect(dragVelocityX, dragging) {
        if (dragging && dragVelocityX != 0f) {
            delay(90)
            dragVelocityX = 0f
        }
    }

    // Brief floating heart burst on pet; skipped entirely under reduced motion / quiet mode.
    LaunchedEffect(petPulse, reducedMotion) {
        petProgress = 0f
        if (petPulse == 0 || reducedMotion) return@LaunchedEffect
        Animatable(0f).animateTo(1f, animationSpec = tween(durationMillis = 700)) {
            petProgress = value
        }
        petProgress = 0f
    }

    val restingPx = MascotPosition.fromNormalized(
        normalized = restingNormalized,
        bounds = layoutBounds,
        itemWidth = spriteWidthPx,
        itemHeight = spriteHeightPx,
    )
    val displayPx = safeBounds.clamp(
        position = livePosition ?: restingPx,
        itemWidth = spriteWidthPx,
        itemHeight = spriteHeightPx,
    )

    val currentLayoutBounds by rememberUpdatedState(layoutBounds)
    val currentSafeBounds by rememberUpdatedState(safeBounds)
    val currentSpriteWidth by rememberUpdatedState(spriteWidthPx)
    val currentSpriteHeight by rememberUpdatedState(spriteHeightPx)
    val currentMotionAllowed by rememberUpdatedState(motionAllowed)
    val currentComposerInset by rememberUpdatedState(composerInsetPx)

    val effectiveDock = when {
        livePosition != null -> MascotDockState.FREE
        dockState == MascotDockState.COMPOSER_PERCH && composerInsetPx <= 0f -> MascotDockState.FREE
        else -> dockState
    }
    val dockedPx = MascotPhysics.dockedPosition(
        state = effectiveDock,
        positionPx = displayPx.toOffset(),
        spriteWidthPx = spriteWidthPx,
        spriteHeightPx = spriteHeightPx,
        bounds = safeBounds,
    )
    val dockSpec: AnimationSpec<Float> = if (motionAllowed) {
        spring(dampingRatio = Spring.DampingRatioMediumBouncy, stiffness = Spring.StiffnessMediumLow)
    } else {
        snap()
    }
    val dockShiftX = animateFloatAsState(
        targetValue = dockedPx.x - displayPx.x,
        animationSpec = dockSpec,
        label = "mascotDockShiftX",
    )
    val dockShiftY = animateFloatAsState(
        targetValue = dockedPx.y - displayPx.y,
        animationSpec = dockSpec,
        label = "mascotDockShiftY",
    )
    val tilt = animateFloatAsState(
        targetValue = if ((dragging || livePosition != null) && motionAllowed) {
            MascotPhysics.dragTilt(dragVelocityX)
        } else {
            MascotPhysics.dockTilt(effectiveDock)
        },
        animationSpec = dockSpec,
        label = "mascotTilt",
    )
    val breathPhase = rememberMascotBreathPhase(
        active = motionAllowed && !hidden && livePosition == null &&
            (effectiveDock == MascotDockState.FREE || effectiveDock == MascotDockState.COMPOSER_PERCH),
    )

    fun playSquash(strength: Float = 1f) {
        if (!currentMotionAllowed) return
        scope.launch {
            squash.snapTo(strength.coerceIn(.2f, 1.35f))
            squash.animateTo(0f, animationSpec = MascotSquashSpring)
        }
    }

    fun playPetHop() {
        if (!currentMotionAllowed) return
        hopJob?.cancel()
        hopJob = scope.launch {
            // Keep the rebound above the floor and leave room for the sprite at the top edge.
            val rise = minOf(hopPx, (displayPx.y - currentSafeBounds.top).coerceAtLeast(0f))
            playSquash(.7f)
            hop.animateTo(-rise, tween(145, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            hop.animateTo(0f, tween(125, easing = androidx.compose.animation.core.FastOutLinearInEasing))
            playSquash()
            hop.animateTo(-rise * .28f, tween(90, easing = androidx.compose.animation.core.LinearOutSlowInEasing))
            hop.animateTo(0f, tween(85, easing = androidx.compose.animation.core.FastOutLinearInEasing))
            playSquash(.36f)
        }
    }

    fun settleDock(at: MascotPoint) {
        val dock = resolveMascotDock(
            positionPx = at.toOffset(),
            spriteWidthPx = currentSpriteWidth,
            spriteHeightPx = currentSpriteHeight,
            safeBounds = currentSafeBounds,
            composerInsetPx = currentComposerInset,
            edgeThresholdPx = edgeThresholdPx,
            bottomThresholdPx = perchThresholdPx,
        )
        dockState = dock.state
        when (dock.state) {
            MascotDockState.PEEK_LEFT, MascotDockState.PEEK_RIGHT ->
                currentOnMeta?.invoke(MascotMetaEvent.DOCKED_EDGE)
            MascotDockState.COMPOSER_PERCH -> currentOnMeta?.invoke(MascotMetaEvent.PERCHED_COMPOSER)
            MascotDockState.FREE -> Unit
        }
    }

    // Play `wave` once briefly on initial app-open mount when motion is allowed and the pack has it.
    LaunchedEffect(motionAllowed, hidden) {
        if (!hasWavedOnMount && motionAllowed && !hidden && loaded.manifest.hasState(MascotStates.WAVE)) {
            hasWavedOnMount = true
            val holdMs = loaded.manifest.states[MascotStates.WAVE]?.holdMs?.toLong() ?: MascotWaveHoldMs
            waveUntilMs = SystemClock.uptimeMillis() + holdMs
        }
    }

    LaunchedEffect(waveUntilMs, motionAllowed) {
        if (!motionAllowed || waveUntilMs <= 0L) {
            waving = false
            return@LaunchedEffect
        }
        val remaining = waveUntilMs - SystemClock.uptimeMillis()
        if (remaining <= 0L) {
            waving = false
            waveUntilMs = 0L
            return@LaunchedEffect
        }
        waving = true
        delay(remaining)
        waving = false
        waveUntilMs = 0L
    }

    LaunchedEffect(surprisedUntilMs, motionAllowed) {
        if (!motionAllowed || surprisedUntilMs <= 0L) {
            surprised = false
            return@LaunchedEffect
        }
        val remaining = surprisedUntilMs - SystemClock.uptimeMillis()
        if (remaining <= 0L) {
            surprised = false
            surprisedUntilMs = 0L
            return@LaunchedEffect
        }
        surprised = true
        delay(remaining)
        surprised = false
        surprisedUntilMs = 0L
    }

    LaunchedEffect(dizzyUntilMs, motionAllowed) {
        if (!motionAllowed || dizzyUntilMs <= 0L) {
            dizzy = false
            return@LaunchedEffect
        }
        val remaining = dizzyUntilMs - SystemClock.uptimeMillis()
        if (remaining <= 0L) {
            dizzy = false
            dizzyUntilMs = 0L
            return@LaunchedEffect
        }
        dizzy = true
        delay(remaining)
        dizzy = false
        dizzyUntilMs = 0L
    }

    LaunchedEffect(angryUntilMs, motionAllowed) {
        if (!motionAllowed || angryUntilMs <= 0L) {
            angry = false
            return@LaunchedEffect
        }
        val remaining = angryUntilMs - SystemClock.uptimeMillis()
        if (remaining <= 0L) {
            angry = false
            angryUntilMs = 0L
            return@LaunchedEffect
        }
        angry = true
        delay(remaining)
        angry = false
        angryUntilMs = 0L
    }

    LaunchedEffect(particleSignal, motionAllowed) {
        if (!motionAllowed) {
            particles.clear()
            particleFrameNonce += 1
            return@LaunchedEffect
        }
        var lastNanos = 0L
        while (particles.activeCount > 0) {
            val dt = withFrameNanos { nanos ->
                val delta = if (lastNanos == 0L) 1f / 60f else (nanos - lastNanos) / 1e9f
                lastNanos = nanos
                delta.coerceIn(0f, 0.05f)
            }
            particles.step(dt)
            particleFrameNonce += 1
        }
    }

    fun launchInAppFling(startPx: MascotPoint, initialVx: Float, initialVy: Float) {
        settleJob?.cancel()
        settleJob = scope.launch {
            var posX = startPx.x
            var posY = startPx.y
            var vx = initialVx.coerceIn(-MascotPhysics.MAX_FLING_SPEED_PX_S, MascotPhysics.MAX_FLING_SPEED_PX_S)
            var vy = initialVy.coerceIn(-MascotPhysics.MAX_FLING_SPEED_PX_S, MascotPhysics.MAX_FLING_SPEED_PX_S)
            var angularVel = MascotPhysics.fastThrowAngularVelocity(vx, vy)
            if (angularVel != 0f) {
                MascotSoundEffects.play(context, MascotSfx.WHOOSH)
            }
            var trailTick = 0
            var lastNanos = 0L
            while (true) {
                val dt = withFrameNanos { nanos ->
                    val delta = if (lastNanos == 0L) 1f / 60f else (nanos - lastNanos) / 1e9f
                    lastNanos = nanos
                    delta.coerceIn(0f, 0.05f)
                }
                val bounds = currentSafeBounds
                val maxX = (bounds.right - currentSpriteWidth).coerceAtLeast(bounds.left)
                val maxY = (bounds.bottom - currentSpriteHeight).coerceAtLeast(bounds.top)
                val step = MascotPhysics.stepFling(
                    x = posX,
                    y = posY,
                    vx = vx,
                    vy = vy,
                    minX = bounds.left,
                    maxX = maxX,
                    minY = bounds.top,
                    maxY = maxY,
                    dtSeconds = dt,
                )
                posX = step.x
                posY = step.y
                vx = step.vx
                vy = step.vy
                dragVelocityX = vx
                livePosition = MascotPoint(posX, posY)

                val speed = hypot(vx, vy)
                if (angularVel != 0f) {
                    if (abs(angularVel) < 120f && speed < 220f) {
                        angularVel = 0f
                        spinRotation = MascotPhysics.shortestAngleToUpright(spinRotation)
                    } else {
                        val (nextRot, nextAng) = MascotPhysics.stepSpin(spinRotation, angularVel, dt)
                        spinRotation = nextRot
                        angularVel = nextAng
                    }
                } else if (spinRotation != 0f) {
                    spinRotation = MascotPhysics.shortestAngleToUpright(spinRotation) * kotlin.math.exp(-12f * dt)
                    if (abs(spinRotation) < 0.5f) spinRotation = 0f
                }

                if ((speed > 1_500f || abs(angularVel) > 240f) && (++trailTick % 3 == 0)) {
                    particles.emitSpeedTrail(currentSpriteWidth / 2f, currentSpriteHeight / 2f)
                    particleSignal += 1
                }

                if (step.bouncedHorizontal || step.bouncedVertical) {
                    val bounceDir = if (vx != 0f) (if (vx < 0f) -1f else 1f) else (if (vy < 0f) -1f else 1f)
                    angularVel = MascotPhysics.computeBounceSpinBoost(step.impactSpeed, angularVel, bounceDir)
                    val impactStrength = (step.impactSpeed / 1_400f).coerceIn(0.6f, 1.8f)
                    playSquash(impactStrength)
                    particles.emitBounceImpact(currentSpriteWidth / 2f, currentSpriteHeight / 2f, impactStrength)
                    particleSignal += 1
                    val nowMs = SystemClock.uptimeMillis()
                    when {
                        step.impactSpeed >= MascotPhysics.HARD_SLAM_SPEED_PX_S -> {
                            recentSlamCount += 1
                            if (hardSlamTracker.recordSlam(nowMs)) {
                                angryUntilMs = nowMs + MascotAngryHoldMs
                                angry = true
                                dizzy = false
                                dizzyUntilMs = 0L
                                MascotSoundEffects.play(context, MascotSfx.ANGRY_HMPH)
                                particles.emitAngryPuff(currentSpriteWidth / 2f, currentSpriteHeight * 0.25f)
                                particleSignal += 1
                            } else {
                                dizzyUntilMs = nowMs + MascotDizzyHoldMs
                                dizzy = true
                                MascotSoundEffects.play(context, MascotSfx.BONK_STUN)
                                particles.emitDizzyStars(currentSpriteWidth / 2f, currentSpriteHeight * 0.15f)
                                particleSignal += 1
                            }
                        }
                        step.impactSpeed >= MascotPhysics.STRONG_BOUNCE_SPEED_PX_S -> {
                            MascotSoundEffects.play(context, MascotSfx.BOUNCE)
                            if (loaded.manifest.hasState(MascotStates.SURPRISED)) {
                                val holdMs = loaded.manifest.states[MascotStates.SURPRISED]?.holdMs?.toLong()
                                    ?: MascotSurprisedHoldMs
                                surprisedUntilMs = nowMs + holdMs
                                surprised = true
                            }
                        }
                    }
                }
                if (step.settled) break
            }
            dragVelocityX = 0f
            spinRotation = 0f
            val finalPx = currentSafeBounds.clamp(
                position = MascotPoint(posX, posY),
                itemWidth = currentSpriteWidth,
                itemHeight = currentSpriteHeight,
            )
            val normalized = MascotPosition.toNormalized(
                position = finalPx,
                bounds = currentLayoutBounds,
                itemWidth = currentSpriteWidth,
                itemHeight = currentSpriteHeight,
            )
            restingNormalized = normalized
            livePosition = null
            landing = currentMotionAllowed && !dizzy && !angry
            settleDock(finalPx)
            playSquash()
            particles.emitLandDust(currentSpriteWidth / 2f, currentSpriteHeight)
            particleSignal += 1
            MascotSoundEffects.play(context, MascotSfx.LAND_SOFT)
            lastSettledNormalized = normalized
            onSettled?.invoke(normalized)
            settleJob = null
        }
    }

    // Chaotic Playful Roam & slow free Superman flight inside Kirino.
    LaunchedEffect(mascotSettings.playfulRoamEnabled, motionAllowed, hidden, dragging, settleJob != null) {
        if (!mascotSettings.playfulRoamEnabled || !motionAllowed || hidden || dragging || settleJob != null) {
            return@LaunchedEffect
        }
        while (true) {
            delay(MascotPhysics.nextInAppRoamDelayMs(Random.nextInt()))
            val inQuietHours = isWithinQuietHours(
                hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
                enabled = mascotSettings.quietHoursEnabled,
                startHour = mascotSettings.quietStartHour,
                endHour = mascotSettings.quietEndHour,
            )
            if (inQuietHours || dragging || settleJob != null || dizzy || angry || isSupermanFlying) continue
            if (MascotReaction.ongoingState(activity.ongoing, loaded.manifest) != MascotStates.IDLE) continue
            val bounds = currentSafeBounds
            val maxX = bounds.right - currentSpriteWidth
            val maxY = bounds.bottom - currentSpriteHeight
            if (maxX <= bounds.left || maxY <= bounds.top) continue

            // Occasionally play star-toss idle_fidget between normal idle loops.
            if (loaded.manifest.hasState(MascotStateIdleFidget) && Random.nextInt(4) == 0) {
                idleFidgetActive = true
                delay(1_300L)
                idleFidgetActive = false
                continue
            }

            val action = MascotPhysics.pickInAppRoamAction(lastRoamAction, Random.nextInt())
            lastRoamAction = action
            val startPx = bounds.clamp(
                position = livePosition ?: restingPx,
                itemWidth = currentSpriteWidth,
                itemHeight = currentSpriteHeight,
            )
            when (action) {
                InAppRoamAction.SUPERMAN_CRUISE -> {
                    val targetX = bounds.left + Random.nextFloat() * (maxX - bounds.left)
                    val targetY = bounds.top + Random.nextFloat() * (maxY - bounds.top)
                    val dist = hypot(targetX - startPx.x, targetY - startPx.y)
                    val durationSec = (dist / 200f).coerceIn(1.8f, 3.2f)
                    dockState = MascotDockState.FREE
                    isSupermanFlying = true
                    flightFacingLeft = MascotPhysics.shouldMirrorSupermanFlight(targetX - startPx.x)
                    flightBankDeg = if (flightFacingLeft) -12f else 12f
                    var elapsedSec = 0f
                    var lastNanos = 0L
                    var trailTick = 0
                    try {
                        while (elapsedSec < durationSec && currentMotionAllowed && !dragging) {
                            val dt = withFrameNanos { nanos ->
                                val delta = if (lastNanos == 0L) 1f / 60f else (nanos - lastNanos) / 1e9f
                                lastNanos = nanos
                                delta.coerceIn(0f, 0.05f)
                            }
                            elapsedSec += dt
                            val progress = (elapsedSec / durationSec).coerceIn(0f, 1f)
                            val (cx, cy) = MascotPhysics.computeSupermanCruisePoint(
                                startX = startPx.x,
                                startY = startPx.y,
                                targetX = targetX,
                                targetY = targetY,
                                progress = progress,
                            )
                            livePosition = bounds.clamp(MascotPoint(cx, cy), currentSpriteWidth, currentSpriteHeight)
                            if (++trailTick % 6 == 0) {
                                particles.emitSpeedTrail(currentSpriteWidth / 2f, currentSpriteHeight / 2f)
                                particleSignal += 1
                            }
                        }
                    } finally {
                        isSupermanFlying = false
                        flightBankDeg = 0f
                    }
                    val finalPx = bounds.clamp(
                        position = livePosition ?: MascotPoint(targetX, targetY),
                        itemWidth = currentSpriteWidth,
                        itemHeight = currentSpriteHeight,
                    )
                    val normalized = MascotPosition.toNormalized(
                        position = finalPx,
                        bounds = currentLayoutBounds,
                        itemWidth = currentSpriteWidth,
                        itemHeight = currentSpriteHeight,
                    )
                    restingNormalized = normalized
                    livePosition = null
                    settleDock(finalPx)
                    lastSettledNormalized = normalized
                    onSettled?.invoke(normalized)
                }
                InAppRoamAction.PINBALL_ZOOMIES -> {
                    val dirX = if (startPx.x + currentSpriteWidth / 2f < (bounds.left + bounds.right) / 2f) 1f else -1f
                    val dirY = if (Random.nextBoolean()) 1f else -1f
                    val speedX = 1_800f + Random.nextFloat() * 600f
                    val speedY = (600f + Random.nextFloat() * 500f) * dirY
                    dockState = MascotDockState.FREE
                    launchInAppFling(startPx, dirX * speedX, speedY)
                }
                InAppRoamAction.EDGE_SNEAK_PEEK -> {
                    val goRight = startPx.x + currentSpriteWidth / 2f < (bounds.left + bounds.right) / 2f
                    dockState = MascotDockState.FREE
                    launchInAppFling(startPx, if (goRight) 1_450f else -1_450f, -150f)
                }
                InAppRoamAction.SELF_YEET_FLIP -> {
                    MascotSoundEffects.play(context, MascotSfx.HAPPY_CHIME)
                    particles.emitPetBurst(currentSpriteWidth / 2f, currentSpriteHeight * 0.4f)
                    particleSignal += 1
                    playPetHop()
                    val flip = Animatable(0f)
                    flip.animateTo(360f, animationSpec = tween(durationMillis = 480)) {
                        spinRotation = value
                    }
                    spinRotation = 0f
                }
                InAppRoamAction.PLAY_TRICK -> {
                    val tricks = listOf(MascotStates.HAPPY_JUMP, MascotStates.TWIRL, MascotStates.GIGGLE)
                        .filter { loaded.manifest.hasState(it) }
                    if (tricks.isNotEmpty()) {
                        val chosen = tricks[Random.nextInt(tricks.size)]
                        roamTrickState = chosen
                        MascotSoundEffects.play(
                            context,
                            if (chosen == MascotStates.GIGGLE) MascotSfx.GIGGLE else MascotSfx.HAPPY_CHIME,
                        )
                        particles.emitPetBurst(currentSpriteWidth / 2f, currentSpriteHeight * 0.35f)
                        particleSignal += 1
                        delay(1_100L)
                        roamTrickState = null
                    }
                }
            }
        }
    }

    val canSleep = motionAllowed &&
        !hidden &&
        livePosition == null &&
        !landing &&
        !petting &&
        !surprised &&
        !waving &&
        playingEvent == null &&
        effectiveDock == MascotDockState.FREE &&
        MascotReaction.ongoingState(activity.ongoing, loaded.manifest) == MascotStates.IDLE &&
        loaded.manifest.hasState(MascotStates.SLEEP)

    LaunchedEffect(canSleep, interactionNonce, activity.event?.id) {
        isSleeping = false
        if (!canSleep) return@LaunchedEffect
        delay(MascotSleepIdleTimeoutMs)
        isSleeping = true
    }

    val reaction = MascotReaction.reduce(
        manifest = loaded.manifest,
        activity = activity,
        dragging = dragging || (livePosition != null && !surprised && !dizzy && !angry),
        landing = landing,
        playingEvent = playingEvent,
        lastConsumedEventId = lastConsumedEventId,
        motionAllowed = motionAllowed,
        petting = petting,
        dockState = effectiveDock,
        sleeping = isSleeping,
        surprised = surprised,
        waving = waving,
    )
    val requestedState = when {
        motionAllowed && isSupermanFlying -> when {
            loaded.manifest.hasState(MascotStateFly) -> MascotStateFly
            loaded.manifest.hasState(MascotStates.DRAG) -> MascotStates.DRAG
            else -> MascotStates.IDLE
        }
        motionAllowed && (angry || isFightingHand) -> when {
            loaded.manifest.hasState(MascotStateAngry) -> MascotStateAngry
            loaded.manifest.hasState(MascotStates.SURPRISED) -> MascotStates.SURPRISED
            loaded.manifest.hasState(MascotStates.ERROR) -> MascotStates.ERROR
            else -> reaction.state
        }
        motionAllowed && dizzy -> when {
            loaded.manifest.hasState(MascotStateDizzy) -> MascotStateDizzy
            loaded.manifest.hasState(MascotStates.SURPRISED) -> MascotStates.SURPRISED
            else -> reaction.state
        }
        motionAllowed && roamTrickState != null -> roamTrickState!!
        motionAllowed && idleFidgetActive && reaction.state == MascotStates.IDLE &&
            loaded.manifest.hasState(MascotStateIdleFidget) -> MascotStateIdleFidget
        else -> reaction.state
    }

    // Commit the reaction bookkeeping after composition: consume event ids exactly once and start
    // pending one-shots only while motion is allowed.
    LaunchedEffect(reaction.playingEvent?.id, reaction.lastConsumedEventId, motionAllowed) {
        if (reaction.lastConsumedEventId != lastConsumedEventId) {
            lastConsumedEventId = reaction.lastConsumedEventId
        }
        if (!motionAllowed) {
            playingEvent = null
        } else {
            val next = reaction.playingEvent
            if (next != null && playingEvent?.id != next.id) playingEvent = next
        }
    }

    // Stop any in-flight settle and never leave a non-looping state (landing/pet/one-shot/wave/surprised)
    // frozen on a paused clock (backgrounded lifecycle, reduced motion or quiet mode).
    LaunchedEffect(motionAllowed) {
        if (!motionAllowed) {
            landing = false
            petting = false
            waving = false
            waveUntilMs = 0L
            surprised = false
            surprisedUntilMs = 0L
            dizzy = false
            dizzyUntilMs = 0L
            angry = false
            angryUntilMs = 0L
            spinRotation = 0f
            particles.clear()
            playingEvent = null
            isSleeping = false
            dragVelocityX = 0f
            squash.snapTo(0f)
            hopJob?.cancel()
            hop.snapTo(0f)
            val pending = settleJob
            if (pending != null) {
                pending.cancel()
                settleJob = null
                val at = currentSafeBounds.clamp(
                    position = livePosition ?: restingPx,
                    itemWidth = currentSpriteWidth,
                    itemHeight = currentSpriteHeight,
                )
                val normalized = MascotPosition.toNormalized(
                    position = at,
                    bounds = currentLayoutBounds,
                    itemWidth = currentSpriteWidth,
                    itemHeight = currentSpriteHeight,
                )
                restingNormalized = normalized
                livePosition = null
                lastSettledNormalized = normalized
                onSettled?.invoke(normalized)
            }
        }
    }

    val description = contentDescription
    val visibilityAlpha by animateFloatAsState(
        targetValue = if (hidden) 0f else 1f,
        animationSpec = if (reducedMotion) tween(0) else tween(160),
        label = "mascotVisibility",
    )
    val hitboxSemantics = if (hidden) {
        Modifier
    } else {
        Modifier.semantics(mergeDescendants = true) {
            this.contentDescription = description
            role = Role.Button
            onClick(label = description) {
                isSleeping = false
                interactionNonce += 1
                onOpen()
                true
            }
            if (petActionLabel != null) {
                customActions = listOf(
                    CustomAccessibilityAction(label = petActionLabel) {
                        isSleeping = false
                        interactionNonce += 1
                        onPet()
                        if (!reducedMotion && loaded.manifest.hasState(MascotStates.PET)) {
                            playingEvent = null
                            petting = true
                        }
                        currentOnMeta?.invoke(MascotMetaEvent.PETTED)
                        true
                    },
                )
            }
        }
    }
    val hitboxGestures = if (hidden) {
        Modifier
    } else {
        Modifier.mascotGestures(
            enabled = resumed,
            onTap = {
                isSleeping = false
                waving = false
                waveUntilMs = 0L
                angry = false
                angryUntilMs = 0L
                dizzy = false
                dizzyUntilMs = 0L
                interactionNonce += 1
                MascotSoundEffects.play(context, MascotSfx.TAP)
                playSquash(.45f)
                onOpen()
            },
            onDoubleTap = {
                isSleeping = false
                waving = false
                waveUntilMs = 0L
                angry = false
                angryUntilMs = 0L
                dizzy = false
                dizzyUntilMs = 0L
                interactionNonce += 1
                onPet()
                MascotSoundEffects.play(context, MascotSfx.PET_SPARKLE)
                if (!reducedMotion) {
                    petPulse += 1
                    playPetHop()
                    particles.emitPetBurst(currentSpriteWidth / 2f, currentSpriteHeight * 0.35f)
                    particleSignal += 1
                    if (loaded.manifest.hasState(MascotStates.PET)) {
                        playingEvent = null
                        petting = true
                    }
                }
                currentOnMeta?.invoke(MascotMetaEvent.PETTED)
            },
            onLongPress = {
                isSleeping = false
                waving = false
                waveUntilMs = 0L
                interactionNonce += 1
                onMenu()
            },
            onDragStart = {
                isSleeping = false
                waving = false
                waveUntilMs = 0L
                surprised = false
                surprisedUntilMs = 0L
                dizzy = false
                dizzyUntilMs = 0L
                isSupermanFlying = false
                flightBankDeg = 0f
                roamTrickState = null
                idleFidgetActive = false
                spinRotation = 0f
                interactionNonce += 1
                settleJob?.cancel()
                settleJob = null
                shakeDetector.reset()
                val resist = currentMotionAllowed && MascotPhysics.shouldResistDrag(recentSlamCount, Random.nextInt())
                isFightingHand = resist
                fightStartMs = SystemClock.uptimeMillis()
                if (resist) {
                    MascotSoundEffects.play(context, MascotSfx.ANGRY_HMPH)
                    particles.emitAngryPuff(currentSpriteWidth / 2f, currentSpriteHeight * 0.25f)
                    particleSignal += 1
                } else {
                    MascotSoundEffects.play(context, MascotSfx.PICKUP)
                }
                // Drag takes precedence over landing, pet, and any one-shot event already playing.
                landing = false
                petting = false
                playingEvent = null
                // Dragging breaks free of any dock immediately; the dock offset springs back to 0.
                dockState = MascotDockState.FREE
                hopJob?.cancel()
                scope.launch { hop.snapTo(0f) }
                dragging = true
                dragVelocityX = 0f
                lastDragTotalX = 0f
                lastDragUptime = SystemClock.uptimeMillis()
                livePosition = displayPx
                dragStartPx = displayPx
            },
            onDrag = { total ->
                val now = SystemClock.uptimeMillis()
                val dt = now - lastDragUptime
                if (dt > 0L) {
                    val sample = (total.x - lastDragTotalX) / dt.toFloat() * 1000f
                    dragVelocityX = MascotPhysics.smoothVelocity(dragVelocityX, sample)
                    lastDragTotalX = total.x
                    lastDragUptime = now
                }
                if (currentMotionAllowed && shakeDetector.onMove(total.x, now)) {
                    angryUntilMs = now + MascotAngryHoldMs
                    angry = true
                    MascotSoundEffects.play(context, MascotSfx.ANGRY_HMPH)
                    particles.emitAngryPuff(currentSpriteWidth / 2f, currentSpriteHeight * 0.25f)
                    particleSignal += 1
                }
                val (jx, jy) = if (isFightingHand && currentMotionAllowed) {
                    MascotPhysics.computeHandFightJitterPx(now - fightStartMs, handFightAmpPx)
                } else {
                    0f to 0f
                }
                val candidate = MascotPoint(
                    x = dragStartPx.x + total.x + jx,
                    y = dragStartPx.y + total.y + jy,
                )
                livePosition = safeBounds.clamp(candidate, spriteWidthPx, spriteHeightPx)
                if (isFightingHand && currentMotionAllowed && now - fightStartMs > MascotHandFightSlipMs) {
                    isFightingHand = false
                    dragging = false
                    val slipPos = livePosition ?: displayPx
                    val slipVx = if (Random.nextBoolean()) 950f else -950f
                    MascotSoundEffects.play(context, MascotSfx.WHOOSH)
                    launchInAppFling(slipPos, slipVx, -850f)
                }
            },
            onDragEnd = { velocity ->
                dragging = false
                isFightingHand = false
                dragVelocityX = 0f
                val released = safeBounds.clamp(
                    position = livePosition ?: displayPx,
                    itemWidth = spriteWidthPx,
                    itemHeight = spriteHeightPx,
                )
                if (!currentMotionAllowed) {
                    // Reduced motion / not resumed: snap, never fling or play landing.
                    val normalized = MascotPosition.toNormalized(
                        position = released,
                        bounds = currentLayoutBounds,
                        itemWidth = currentSpriteWidth,
                        itemHeight = currentSpriteHeight,
                    )
                    restingNormalized = normalized
                    livePosition = null
                    landing = false
                    settleDock(released)
                    lastSettledNormalized = normalized
                    onSettled?.invoke(normalized)
                } else {
                    if (MascotPhysics.isFling(velocity.x, velocity.y)) {
                        currentOnMeta?.invoke(MascotMetaEvent.FLUNG)
                        if (loaded.manifest.hasState(MascotStates.SURPRISED)) {
                            val holdMs = loaded.manifest.states[MascotStates.SURPRISED]?.holdMs?.toLong()
                                ?: MascotSurprisedHoldMs
                            surprisedUntilMs = SystemClock.uptimeMillis() + holdMs
                            surprised = true
                        }
                    }
                    launchInAppFling(released, velocity.x, velocity.y)
                }
            },
            onDragCancel = {
                settleJob?.cancel()
                settleJob = null
                dragging = false
                isFightingHand = false
                dragVelocityX = 0f
                livePosition = null
                landing = false
            },
        )
    }
    val spriteModifier = Modifier
        .size(width = size, height = size * aspectRatio)
        .graphicsLayer { alpha = opacity.coerceIn(0f, 1f) * visibilityAlpha }
        .then(hitboxSemantics)
        .then(hitboxGestures)

    Box(
        modifier = modifier
            .fillMaxSize()
            .onSizeChanged { containerSize = it },
    ) {
        Box(
            modifier = Modifier
                .offset {
                    IntOffset(
                        (displayPx.x + dockShiftX.value).roundToInt(),
                        (displayPx.y + dockShiftY.value).roundToInt(),
                    )
                }
                .then(spriteModifier),
        ) {
            // `peek.png` naturally peeks out from the LEFT edge (facing right), and `fly.png` faces right,
            // so mirror horizontally when peeking on the RIGHT edge or flying left.
            val effectiveState = loaded.manifest.effectiveStateName(requestedState)
            val mirrorHorizontal =
                (effectiveDock == MascotDockState.PEEK_RIGHT && effectiveState == MascotStates.PEEK) ||
                    (isSupermanFlying && flightFacingLeft)
            // Outer layer: body-center pivot (0.5, 0.5) for drag tilt, 360° spin, flight banking, and flip.
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        transformOrigin = TransformOrigin.Center
                        rotationZ = tilt.value + spinRotation + flightBankDeg
                        scaleX = if (mirrorHorizontal) -1f else 1f
                    },
            ) {
                // Inner layer: feet-anchored pivot (0.5, 1.0) for breathing, landing squash, and hop.
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            val breath = breathPhase?.value ?: 0f
                            val squashScale = MascotPhysics.squashScale(squash.value)
                            transformOrigin = TransformOrigin(0.5f, 1f)
                            scaleX = squashScale.x
                            scaleY = squashScale.y * MascotPhysics.breathScaleY(breath)
                            translationY = hop.value - breathLiftPx * breath
                        },
                ) {
                    if (containerSize.width > 0 && containerSize.height > 0) {
                        MascotSprite(
                            sprite = loaded,
                            modifier = Modifier.fillMaxSize(),
                            requestedState = requestedState,
                            reducedMotion = reducedMotion,
                            onStateFinished = { finishedState ->
                                when {
                                    finishedState == MascotStates.LANDING -> landing = false
                                    finishedState == MascotStates.PET -> petting = false
                                    playingEvent?.state == finishedState -> playingEvent = null
                                }
                            },
                        )
                    }
                    // Read the particle clock only in draw, keeping the mascot tree out of each frame.
                    if (motionAllowed && !hidden) {
                        Canvas(Modifier.fillMaxSize()) {
                            @Suppress("UNUSED_EXPRESSION")
                            particleFrameNonce
                            if (petProgress > 0f) {
                                drawMascotPetHearts(petProgress)
                                drawMascotSparkles(petProgress)
                            }
                            particles.drawOnCompose(this)
                        }
                    }
                }
            }
        }
        if (!hidden && speechBubble != null && livePosition == null) {
            val placement = computeSpeechBubblePlacement(
                containerSize = containerSize,
                safeInsets = safeInsets,
                spriteX = displayPx.x + dockShiftX.value,
                spriteY = displayPx.y + dockShiftY.value,
                spriteWidth = spriteWidthPx,
                spriteHeight = spriteHeightPx,
                bubbleWidth = bubbleSize.width.toFloat(),
                bubbleHeight = bubbleSize.height.toFloat(),
                gapPx = with(density) { 7.dp.toPx() },
                tailMarginPx = with(density) { 25.dp.toPx() },
            )
            MascotSpeechBubble(
                text = speechBubble,
                placedAbove = placement.placedAbove,
                tailOffsetPx = placement.tailOffsetPx,
                reducedMotion = reducedMotion,
                onTap = { if (onBubbleTap != null) onBubbleTap() else onOpen() },
                onDismiss = { onBubbleDismiss?.invoke() },
                modifier = Modifier
                    .offset { placement.offset }
                    .onSizeChanged { bubbleSize = it }
                    .graphicsLayer { alpha = if (bubbleSize.width > 0) 1f else 0f },
            )
        }
    }
}

private fun MascotPoint.toOffset(): Offset = Offset(x, y)

/**
 * Breathing phase in `-1..1` as a [State] (read it inside a draw/layer lambda so only the layer
 * invalidates). Returns null, and runs no infinite transition at all, when [active] is false.
 */
@Composable
private fun rememberMascotBreathPhase(active: Boolean): State<Float>? {
    if (!active) return null
    val transition = rememberInfiniteTransition(label = "mascotBreath")
    return transition.animateFloat(
        initialValue = -1f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1800, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "mascotBreathPhase",
    )
}

private fun DrawScope.drawMascotSparkles(progress: Float) {
    val centerX = size.width / 2f
    val centerY = size.height * 0.45f
    val unit = size.minDimension
    MascotSparkleBurst.forEachIndexed { index, particle ->
        val local = MascotPhysics.particleProgress(progress, particle.delay)
        if (local <= 0f) return@forEachIndexed
        val alpha = (1f - local).coerceIn(0f, 1f)
        val travel = unit * particle.distance * local
        val x = centerX + particle.directionX * travel
        val y = centerY + particle.directionY * travel
        val base = if (index % 2 == 0) MascotSparkleGold else MascotSparkleLavender
        // Pops in quickly, then shrinks as it fades.
        val grow = (local * 4f).coerceAtMost(1f) * (1f - 0.4f * local)
        drawMascotSparkle(x, y, unit * particle.size * grow, base.copy(alpha = alpha))
    }
}

private fun DrawScope.drawMascotSparkle(x: Float, y: Float, r: Float, color: Color) {
    if (r <= 0f) return
    val waist = r * 0.28f
    val path = Path().apply {
        moveTo(x, y - r)
        lineTo(x + waist, y - waist)
        lineTo(x + r, y)
        lineTo(x + waist, y + waist)
        lineTo(x, y + r)
        lineTo(x - waist, y + waist)
        lineTo(x - r, y)
        lineTo(x - waist, y - waist)
        close()
    }
    drawPath(path, color)
}

private fun DrawScope.drawMascotPetHearts(progress: Float) {
    val alpha = (1f - progress).coerceIn(0f, 1f)
    val rise = size.height * (0.1f + 0.55f * progress)
    val heartSize = size.minDimension * 0.11f
    val color = Color(0xFFFF6F91).copy(alpha = alpha)
    val centerX = size.width / 2f
    val baseY = size.height * 0.42f - rise
    drawMascotHeart(centerX - heartSize * 0.9f, baseY + heartSize * 0.45f, heartSize * 0.85f, color)
    drawMascotHeart(centerX + heartSize * 0.9f, baseY, heartSize, color)
}

private fun DrawScope.drawMascotHeart(x: Float, y: Float, s: Float, color: Color) {
    val path = Path().apply {
        moveTo(x, y + s * 0.9f)
        cubicTo(x - s * 1.3f, y, x - s * 0.7f, y - s, x, y - s * 0.35f)
        cubicTo(x + s * 0.7f, y - s, x + s * 1.3f, y, x, y + s * 0.9f)
        close()
    }
    drawPath(path, color)
}
