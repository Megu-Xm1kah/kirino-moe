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

internal enum class CoreIntent { Wait, Pull, Yield }

internal fun coreIntent(inward: Float, vertical: Float, slop: Float): CoreIntent = when {
    abs(inward) <= slop && abs(vertical) <= slop -> CoreIntent.Wait
    inward > abs(vertical) -> CoreIntent.Pull
    else -> CoreIntent.Yield
}

internal class CorePull {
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
    val edge = with(density) { 72.dp.toPx() }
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
    }.pointerInput(rtl, edge, classic, ratio) {
        val initial = PointerEventPass.Initial
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = initial)
            val distance = if (rtl) down.position.x else size.width - down.position.x
            if (distance > minOf(edge, size.width / 4f)) return@awaitEachGesture
            var claimed = false
            val tracker = VelocityTracker().apply { addPointerInputChange(down) }
            val travel = minOf(420.dp.toPx(), size.width * ratio) +
                (if (classic) 24.dp else 34.dp).toPx()
            try {
              while (true) {
                val change = awaitPointerEvent(initial).changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                tracker.addPointerInputChange(change)
                val delta = change.position - down.position
                val inward = if (rtl) delta.x else -delta.x
                if (!claimed) {
                    when (coreIntent(inward, delta.y, viewConfiguration.touchSlop)) {
                        CoreIntent.Wait -> if (!change.pressed) break else continue
                        CoreIntent.Yield -> break
                        CoreIntent.Pull -> claimed = true
                    }
                }
                pull.active = true
                pull.fraction = (inward / travel).coerceIn(0f, 1f)
                change.consume()
                if (!change.pressed) {
                    val velocity = tracker.calculateVelocity().x * (if (rtl) 1f else -1f)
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
