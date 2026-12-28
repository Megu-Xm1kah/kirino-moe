package ai.antigem.ui.core

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import ai.antigem.ui.drawer.SwipeZone

internal fun acceptsSwipe(zone: SwipeZone, distance: Float, width: Float, density: Float) = when (zone) {
    SwipeZone.Edge -> distance <= 24f * density
    SwipeZone.Wide -> distance <= 72f * density
    SwipeZone.Half -> distance <= width / 2f
    SwipeZone.Anywhere -> true
    SwipeZone.Disabled -> false
}

internal enum class CoreIntent { Wait, Pull, Yield }

internal fun coreIntent(inward: Float, vertical: Float, slop: Float): CoreIntent = when {
    abs(inward) <= slop && abs(vertical) <= slop -> CoreIntent.Wait
    inward > abs(vertical) -> CoreIntent.Pull
    else -> CoreIntent.Yield
}

internal class CorePull {
    var velocity = 0f
    var active by mutableStateOf(false)
    var fraction by mutableFloatStateOf(0f)
    var release by mutableStateOf(0)
}

internal fun releaseCore(distanceDp: Float, velocityDp: Float): Boolean =
    velocityDp > -600f && (distanceDp >= 40f || (distanceDp >= 16f && velocityDp >= 700f))

@Composable
internal fun Modifier.coreEdgeSwipe(enabled: Boolean, rtl: Boolean, pull: CorePull, onOpen: () -> Unit): Modifier {
    if (!enabled) return this
    val open by rememberUpdatedState(onOpen)
    val density = LocalDensity.current
    val pixelsPerDp = density.density
    val options = ai.antigem.ui.drawer.panelOptions()
    val core = options.coreZone
    val history = options.historyZone
    val edge = with(density) { (if (core == SwipeZone.Disabled) 0 else 24).dp.toPx() }
    val band = with(density) { 200.dp.toPx() }
    val classic = ai.antigem.ui.drawer.panelOptions().core == ai.antigem.ui.drawer.PanelMode.Classic
    val ratio = ai.antigem.ui.drawer.panelOptions().rightFocus.width / 100f
    return systemGestureExclusion { coords ->
        // Leave the upper and lower stretches of the edge available for system Back.
        val width = coords.size.width.toFloat()
        val height = coords.size.height.toFloat()
        val top = ((height - band) / 2f).coerceAtLeast(0f)
        val strip = minOf(edge, width / 4f)
        if (rtl) Rect(0f, top, strip, height - top)
        else Rect(width - strip, top, width, height - top)
    }.pointerInput(rtl, core, history, classic, ratio) {
        // Inside the Material drawer, Main runs after scrollable children and before History.
        val pass = PointerEventPass.Main
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = pass)
            val distance = if (rtl) down.position.x else size.width - down.position.x
            val width = size.width.toFloat()
            val allowCore = acceptsSwipe(core, distance, width, pixelsPerDp)
            val allowHistory = acceptsSwipe(history, width - distance, width, pixelsPerDp)
            var blockHistory = false
            var claimed = false
            val tracker = VelocityTracker().apply { addPointerInputChange(down) }
            val travel = minOf(420.dp.toPx(), size.width * ratio) +
                (if (classic) 24.dp else 34.dp).toPx()
            try {
              while (true) {
                val change = awaitPointerEvent(pass).changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                tracker.addPointerInputChange(change)
                val delta = change.position - down.position
                val inward = if (rtl) delta.x else -delta.x
                if (!claimed && !allowHistory && -inward > maxOf(abs(delta.y), viewConfiguration.touchSlop)) {
                    blockHistory = true
                }
                if (blockHistory) {
                    change.consume()
                    if (!change.pressed) break
                    continue
                }
                if (!claimed) {
                    when (coreIntent(inward, delta.y, viewConfiguration.touchSlop)) {
                        CoreIntent.Wait -> if (!change.pressed) break else continue
                        CoreIntent.Yield -> break
                        CoreIntent.Pull -> {
                            if (!allowCore) break
                            claimed = true
                            pull.velocity = 0f
                        }
                    }
                }
                pull.active = true
                pull.fraction = (inward / travel).coerceIn(0f, 1f)
                change.consume()
                if (!change.pressed) {
                    val velocity = tracker.calculateVelocity().x * (if (rtl) 1f else -1f)
                    pull.velocity = (velocity / travel).coerceIn(-5f, 5f)
                    if (releaseCore(inward / pixelsPerDp, velocity / pixelsPerDp)) open()
                    break
                }
              }
            } finally {
                if (claimed) {
                    pull.active = false
                    pull.release++
                }
            }
        }
    }
}
