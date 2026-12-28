package ai.antigem.ui.core

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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

@Composable
internal fun Modifier.coreEdgeSwipe(enabled: Boolean, rtl: Boolean, onOpen: () -> Unit): Modifier {
    if (!enabled) return this
    val open by rememberUpdatedState(onOpen)
    val density = LocalDensity.current
    val edge = with(density) { 72.dp.toPx() }
    val band = with(density) { 200.dp.toPx() }
    return systemGestureExclusion { coords ->
        // Leave the upper and lower stretches of the edge available for system Back.
        val width = coords.size.width.toFloat()
        val height = coords.size.height.toFloat()
        val top = ((height - band) / 2f).coerceAtLeast(0f)
        val strip = minOf(edge, width / 4f)
        if (rtl) Rect(0f, top, strip, height - top)
        else Rect(width - strip, top, width, height - top)
    }.pointerInput(rtl, edge) {
        val initial = PointerEventPass.Initial
        val threshold = 40.dp.toPx()
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = initial)
            val distance = if (rtl) down.position.x else size.width - down.position.x
            if (distance > minOf(edge, size.width / 4f)) return@awaitEachGesture
            var claimed = false
            while (true) {
                val change = awaitPointerEvent(initial).changes.singleOrNull() ?: break
                if (change.id != down.id || change.isConsumed) break
                val delta = change.position - down.position
                val inward = if (rtl) delta.x else -delta.x
                if (!claimed) {
                    when (coreIntent(inward, delta.y, viewConfiguration.touchSlop)) {
                        CoreIntent.Wait -> if (!change.pressed) break else continue
                        CoreIntent.Yield -> break
                        CoreIntent.Pull -> claimed = true
                    }
                }
                change.consume()
                if (!change.pressed) {
                    if (inward >= threshold) open()
                    break
                }
            }
        }
    }
}
