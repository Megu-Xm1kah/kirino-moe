package ai.antigem.ui.studio

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/** Which Studio sidebar is currently open over the live preview canvas. */
internal enum class StudioDrawerSide {
    NONE,
    LEFT,
    RIGHT
}

/**
 * Full-viewport container with two detached sidebars (Left + Right) that open via a horizontal swipe
 * from ANYWHERE on screen (not restricted to the system back-gesture edge). Vertical scrolling inside
 * [content] or the sidebars stays unblocked because horizontal touch slop must be crossed first.
 */
@Composable
internal fun DualSidebarContainer(
    activeSide: StudioDrawerSide,
    onActiveSideChange: (StudioDrawerSide) -> Unit,
    gesturesEnabled: Boolean,
    leftSidebar: @Composable () -> Unit,
    rightSidebar: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current

    BackHandler(enabled = activeSide != StudioDrawerSide.NONE) {
        onActiveSideChange(StudioDrawerSide.NONE)
    }

    BoxWithConstraints(modifier.fillMaxSize()) {
        val maxWidthPx = with(density) { maxWidth.toPx().coerceAtLeast(1f) }
        val leftWidthDp = (maxWidth * 0.84f).coerceAtMost(316.dp)
        val rightWidthDp = (maxWidth * 0.88f).coerceAtMost(344.dp)
        val leftWidthPx = with(density) { leftWidthDp.toPx().coerceAtLeast(1f) }
        val rightWidthPx = with(density) { rightWidthDp.toPx().coerceAtLeast(1f) }

        // Signed progress in [-1f, 1f]: -1f = right sidebar fully open, 0f = closed, +1f = left sidebar fully open.
        val progress = remember { Animatable(0f) }
        val isDragging = remember { androidx.compose.runtime.mutableStateOf(false) }

        LaunchedEffect(activeSide, isDragging.value) {
            if (isDragging.value) return@LaunchedEffect
            val target = when (activeSide) {
                StudioDrawerSide.LEFT -> 1f
                StudioDrawerSide.RIGHT -> -1f
                StudioDrawerSide.NONE -> 0f
            }
            if (abs(progress.value - target) > 0.001f) {
                progress.animateTo(
                    target,
                    spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow)
                )
            }
        }

        val gestureModifier = if (!gesturesEnabled) Modifier else Modifier.pointerInput(
            leftWidthPx,
            rightWidthPx,
            maxWidthPx
        ) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                var dragMode = StudioDrawerSide.NONE
                var totalDx = 0f
                val slopChange: PointerInputChange? = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                    val current = progress.value
                    val candidate = when {
                        current > 0.05f -> StudioDrawerSide.LEFT
                        current < -0.05f -> StudioDrawerSide.RIGHT
                        over > 0f -> StudioDrawerSide.LEFT
                        over < 0f -> StudioDrawerSide.RIGHT
                        else -> StudioDrawerSide.NONE
                    }
                    if (candidate != StudioDrawerSide.NONE) {
                        dragMode = candidate
                        change.consume()
                        totalDx = over
                    }
                }
                if (slopChange == null || dragMode == StudioDrawerSide.NONE) return@awaitEachGesture

                isDragging.value = true
                val widthPx = if (dragMode == StudioDrawerSide.LEFT) leftWidthPx else rightWidthPx
                val startProgress = progress.value
                var lastDx = totalDx

                suspend fun snapFor(dx: Float) {
                    val delta = dx / widthPx
                    val next = when (dragMode) {
                        StudioDrawerSide.LEFT -> (startProgress + delta).coerceIn(0f, 1f)
                        StudioDrawerSide.RIGHT -> (startProgress + delta).coerceIn(-1f, 0f)
                        StudioDrawerSide.NONE -> 0f
                    }
                    progress.snapTo(next)
                }

                try {
                    snapFor(totalDx)
                    val pointerId = slopChange.id
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                        if (!change.pressed) break
                        val dx = change.positionChange().x
                        if (dx != 0f) {
                            change.consume()
                            totalDx += dx
                            lastDx = dx
                            snapFor(totalDx)
                        }
                    }

                    val current = progress.value
                    val nextSide = when (dragMode) {
                        StudioDrawerSide.LEFT -> when {
                            lastDx > 14f -> StudioDrawerSide.LEFT
                            lastDx < -14f -> StudioDrawerSide.NONE
                            current >= 0.35f -> StudioDrawerSide.LEFT
                            else -> StudioDrawerSide.NONE
                        }
                        StudioDrawerSide.RIGHT -> when {
                            lastDx < -14f -> StudioDrawerSide.RIGHT
                            lastDx > 14f -> StudioDrawerSide.NONE
                            current <= -0.35f -> StudioDrawerSide.RIGHT
                            else -> StudioDrawerSide.NONE
                        }
                        StudioDrawerSide.NONE -> StudioDrawerSide.NONE
                    }

                    onActiveSideChange(nextSide)
                    if (nextSide == activeSide) {
                        val settleTarget = when (nextSide) {
                            StudioDrawerSide.LEFT -> 1f
                            StudioDrawerSide.RIGHT -> -1f
                            StudioDrawerSide.NONE -> 0f
                        }
                        scope.launch {
                            progress.animateTo(
                                settleTarget,
                                spring(dampingRatio = 0.90f, stiffness = Spring.StiffnessMediumLow)
                            )
                        }
                    }
                } finally {
                    isDragging.value = false
                }
            }
        }

        Box(Modifier.fillMaxSize().then(gestureModifier)) {
            // Full-viewport real UI canvas.
            content()

            val p = progress.value
            val scrimAlpha = (abs(p) * 0.42f).coerceIn(0f, 0.42f)
            if (scrimAlpha > 0.005f) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = scrimAlpha))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null
                        ) {
                            onActiveSideChange(StudioDrawerSide.NONE)
                        }
                )
            }

            // Detached Left Sidebar (Scenes, Showcase/Live toggle, Themes, Scopes).
            if (p > 0.005f) {
                val xOffset = ((-1f + p) * (leftWidthPx + 32f)).roundToInt()
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .offset { IntOffset(xOffset, 0) }
                        .fillMaxHeight()
                        .widthIn(max = leftWidthDp)
                        .fillMaxWidth(0.84f)
                        .padding(start = 8.dp, top = 8.dp, bottom = 8.dp, end = 4.dp)
                        .pointerInput(Unit) { detectTapGestures { } }
                ) {
                    leftSidebar()
                }
            }

            // Detached Right Sidebar (Unified Inspector controls).
            if (p < -0.005f) {
                val rightProgress = -p
                val xOffset = ((1f - rightProgress) * (rightWidthPx + 32f)).roundToInt()
                Surface(
                    shape = RoundedCornerShape(22.dp),
                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.95f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.11f)),
                    shadowElevation = 12.dp,
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .offset { IntOffset(xOffset, 0) }
                        .fillMaxHeight()
                        .widthIn(max = rightWidthDp)
                        .fillMaxWidth(0.88f)
                        .padding(start = 4.dp, top = 8.dp, bottom = 8.dp, end = 8.dp)
                        .pointerInput(Unit) { detectTapGestures { } }
                ) {
                    rightSidebar()
                }
            }
        }
    }
}
