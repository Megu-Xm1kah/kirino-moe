package ai.antigem.ui.drawer

import ai.antigem.theme.DrawerBackdrop
import ai.antigem.theme.rememberMaterialBlurDisabled
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp

/** Apply only to siblings behind an in-window panel. Its input and the panel stay sharp. */
@Composable
internal fun Modifier.inlineFocus(active: Boolean, target: FocusTarget = FocusTarget.Menu): Modifier {
    val options = panelOptions()
    val exitMs = options.exitMs
    val progress = animateFloatAsState(
        targetValue = if (active) 1f else 0f,
        animationSpec = if (active) tween(220) else if (exitMs <= 0) snap() else tween(exitMs),
        label = "Panel focus"
    )
    if (!active && (exitMs <= 0 || progress.value == 0f)) return this
    val spec = options.resolved(target)
    val allowed = DrawerBackdrop.contentBlurAllowed(options.eco || rememberMaterialBlurDisabled())
    val tint = spec.scrim(allowed)
    val radius = with(LocalDensity.current) { spec.radius.dp.toPx() }
    val shaded = drawWithContent {
        drawContent()
        drawRect(tint.copy(alpha = tint.alpha * progress.value))
    }
    if (!allowed || radius == 0f) return shaded
    return shaded.graphicsLayer {
        val px = radius * progress.value
        renderEffect = if (px < .5f) null else BlurEffect(px, px, TileMode.Clamp)
    }
}
