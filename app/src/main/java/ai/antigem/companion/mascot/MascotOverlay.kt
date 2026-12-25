package ai.antigem.companion.mascot

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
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
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val MascotSettleSpring = spring<Offset>(
    dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow,
)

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
) {
    val loaded = sprite ?: return

    val density = LocalDensity.current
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
    var restingNormalized by remember(initialPositionNormalized) {
        mutableStateOf(MascotPosition.clampNormalized(initialPositionNormalized))
    }
    // Pixel position while dragging or while the release spring is running; null at rest.
    var livePosition by remember { mutableStateOf<MascotPoint?>(null) }
    var dragStartPx by remember { mutableStateOf(MascotPoint.Zero) }
    // `landing` plays after a drag/fling settles; a one-shot event may play in between landing
    // and the ongoing activity. Both are overridden while `livePosition != null` (drag/settle).
    var landing by remember { mutableStateOf(false) }
    var playingEvent by remember { mutableStateOf<MascotEvent?>(null) }
    var lastConsumedEventId by rememberSaveable { mutableLongStateOf(MascotReaction.NO_EVENT_ID) }
    var settleJob by remember { mutableStateOf<Job?>(null) }
    var petPulse by remember { mutableIntStateOf(0) }
    var petProgress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()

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

    val reaction = MascotReaction.reduce(
        manifest = loaded.manifest,
        activity = activity,
        dragging = livePosition != null,
        landing = landing,
        playingEvent = playingEvent,
        lastConsumedEventId = lastConsumedEventId,
        motionAllowed = motionAllowed,
    )
    val requestedState = reaction.state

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

    // Stop any in-flight settle and never leave a non-looping state (landing/one-shot) frozen on a
    // paused clock (backgrounded lifecycle, reduced motion or quiet mode).
    LaunchedEffect(motionAllowed) {
        if (!motionAllowed) {
            landing = false
            playingEvent = null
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
                onOpen()
                true
            }
            if (petActionLabel != null) {
                customActions = listOf(
                    CustomAccessibilityAction(label = petActionLabel) {
                        onPet()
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
            onTap = onOpen,
            onDoubleTap = {
                onPet()
                if (!reducedMotion) petPulse += 1
            },
            onLongPress = onMenu,
            onDragStart = {
                settleJob?.cancel()
                settleJob = null
                // Drag takes precedence over landing and any one-shot event already playing.
                landing = false
                playingEvent = null
                livePosition = displayPx
                dragStartPx = displayPx
            },
            onDrag = { total ->
                val candidate = MascotPoint(
                    x = dragStartPx.x + total.x,
                    y = dragStartPx.y + total.y,
                )
                livePosition = safeBounds.clamp(candidate, spriteWidthPx, spriteHeightPx)
            },
            onDragEnd = { velocity ->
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
                    onSettled?.invoke(normalized)
                } else {
                    val target = MascotPosition.flingTarget(
                        start = released,
                        velocityX = velocity.x,
                        velocityY = velocity.y,
                        bounds = currentSafeBounds,
                        itemWidth = currentSpriteWidth,
                        itemHeight = currentSpriteHeight,
                    )
                    settleJob = scope.launch {
                        val animatable = Animatable(released.toOffset(), Offset.VectorConverter)
                        animatable.animateTo(
                            targetValue = target.toOffset(),
                            animationSpec = MascotSettleSpring,
                            initialVelocity = velocity,
                        ) {
                            livePosition = currentSafeBounds.clamp(
                                position = MascotPoint(value.x, value.y),
                                itemWidth = currentSpriteWidth,
                                itemHeight = currentSpriteHeight,
                            )
                        }
                        val finalPx = currentSafeBounds.clamp(
                            position = target,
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
                        landing = currentMotionAllowed
                        onSettled?.invoke(normalized)
                        settleJob = null
                    }
                }
            },
            onDragCancel = {
                settleJob?.cancel()
                settleJob = null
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
                .offset { IntOffset(displayPx.x.roundToInt(), displayPx.y.roundToInt()) }
                .then(spriteModifier),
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
                            playingEvent?.state == finishedState -> playingEvent = null
                        }
                    },
                )
            }
            if (petProgress > 0f && !reducedMotion) {
                Canvas(Modifier.fillMaxSize()) {
                    drawMascotPetHearts(petProgress)
                }
            }
        }
        if (!hidden && speechBubble != null && livePosition == null) {
            val placement = computeSpeechBubblePlacement(
                containerSize = containerSize,
                safeInsets = safeInsets,
                spriteX = displayPx.x,
                spriteY = displayPx.y,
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
