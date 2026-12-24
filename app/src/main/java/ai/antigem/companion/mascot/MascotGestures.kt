package ai.antigem.companion.mascot

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalViewConfiguration

/**
 * Gesture handling for the mascot hitbox only (attach it to the sprite-sized node, never to the
 * full-screen overlay root so touches outside the sprite pass through):
 *
 * - tap -> [onTap] (opens the companion chat)
 * - double tap -> [onDoubleTap] (pets the mascot)
 * - long press -> [onLongPress] (opens the quick menu)
 * - drag past the system touch slop -> [onDragStart], then [onDrag] with the total offset from
 *   the down point, ending with [onDragEnd] carrying the pointer velocity in px/s. If the pointer
 *   is cancelled (e.g. lifecycle pause or pointer loss) [onDragCancel] is called instead.
 *
 * Tap, double-tap and long-press come from Compose's [detectTapGestures]; drag runs in a second
 * pointer input that ignores the consumed down event and consumes moves only after the touch slop,
 * which cancels the pending tap (so a drag never also fires [onTap] or [onLongPress]).
 */
@Composable
fun Modifier.mascotGestures(
    enabled: Boolean = true,
    onTap: () -> Unit,
    onDoubleTap: () -> Unit,
    onLongPress: () -> Unit,
    onDragStart: () -> Unit,
    onDrag: (totalOffset: Offset) -> Unit,
    onDragEnd: (velocity: Offset) -> Unit,
    onDragCancel: () -> Unit,
): Modifier {
    val currentOnTap by rememberUpdatedState(onTap)
    val currentOnDoubleTap by rememberUpdatedState(onDoubleTap)
    val currentOnLongPress by rememberUpdatedState(onLongPress)
    val currentOnDragStart by rememberUpdatedState(onDragStart)
    val currentOnDrag by rememberUpdatedState(onDrag)
    val currentOnDragEnd by rememberUpdatedState(onDragEnd)
    val currentOnDragCancel by rememberUpdatedState(onDragCancel)
    val viewConfiguration = LocalViewConfiguration.current

    return this
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            detectTapGestures(
                onDoubleTap = { currentOnDoubleTap() },
                onLongPress = { currentOnLongPress() },
                onTap = { currentOnTap() },
            )
        }
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false)
                val tracker = VelocityTracker()
                tracker.addPosition(down.uptimeMillis, down.position)
                var dragging = false
                var finished = false
                var total = Offset.Zero
                try {
                    while (true) {
                        val event = awaitPointerEvent()
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        // The hitbox moves with the drag, so local positions reset each frame;
                        // accumulate frame deltas instead to get a stable total offset, and feed
                        // the stable position to the velocity tracker.
                        total += change.positionChange()
                        tracker.addPosition(change.uptimeMillis, down.position + total)

                        if (!change.pressed) {
                            if (dragging) {
                                change.consume()
                                val velocity = tracker.calculateVelocity()
                                currentOnDragEnd(Offset(velocity.x, velocity.y))
                            }
                            finished = true
                            break
                        }

                        if (!dragging && change.isConsumed) {
                            // Another gesture (for example a long press) took over this pointer.
                            break
                        }

                        if (!dragging) {
                            if (total.getDistance() > viewConfiguration.touchSlop) {
                                dragging = true
                                currentOnDragStart()
                                change.consume()
                                currentOnDrag(total)
                            }
                        } else {
                            change.consume()
                            currentOnDrag(total)
                        }
                    }
                } finally {
                    if (dragging && !finished) currentOnDragCancel()
                }
            }
        }
}
