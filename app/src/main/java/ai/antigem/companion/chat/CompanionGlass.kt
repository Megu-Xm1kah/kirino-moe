package ai.antigem.companion.chat

import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.ui.drawer.FocusTarget
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.theme.rememberMaterialBlurDisabled
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp

internal val LocalGlassBounds = staticCompositionLocalOf<MutableState<Rect>?> { null }

@Composable
internal fun MascotSettings.withFocus(): MascotSettings {
    val options = panelOptions()
    val global = options.resolved(FocusTarget.Global)
    val enabled = if (inheritFocus) global.radius > 0 else blurOverlayBackground
    val paused = options.eco || rememberMaterialBlurDisabled()
    val radius = if (inheritFocus) global.radius.toFloat() else overlayBackgroundBlurDp
    val dim = if (inheritFocus) global.dim / 100f else focusDim
    return copy(blurOverlayBackground = enabled && !paused, overlayBackgroundBlurDp = radius,
        focusDim = if (paused && enabled) maxOf(.35f, dim) else dim,
        cardBlurDp = if (paused) 0f else cardBlurDp)
}

// Replay a single workspace recording through a second, clipped layer only for local frost.
@Composable
internal fun Modifier.companionGlass(): Modifier {
    val bounds = LocalGlassBounds.current ?: return this
    val visible by remember(bounds) { derivedStateOf { !bounds.value.isEmpty } }
    if (!visible || android.os.Build.VERSION.SDK_INT < 31) return this
    val settings = MascotPreferences.current().withFocus()
    val outside = if (settings.blurOverlayBackground) settings.overlayBackgroundBlurDp else 0f
    val inside = maxOf(outside, settings.cardBlurDp)
    if (inside == 0f) return this
    val origin = remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val source = rememberGraphicsLayer()
    val glass = rememberGraphicsLayer()
    return onGloballyPositioned { origin.value = it.boundsInRoot().topLeft }
        .drawWithContent {
            source.record { this@drawWithContent.drawContent() }
            fun effect(dp: Float): BlurEffect? {
                val px = dp.dp.toPx()
                return if (px > 0f) BlurEffect(px, px, TileMode.Clamp) else null
            }
            source.renderEffect = effect(outside)
            drawLayer(source)
            if (inside > outside) {
                val rect = bounds.value.translate(-origin.value)
                val clip = Path().apply { addRoundRect(RoundRect(rect, CornerRadius(settings.cardCornerDp.dp.toPx()))) }
                glass.record { drawLayer(source) }
                glass.renderEffect = effect(kotlin.math.sqrt(inside * inside - outside * outside))
                clipPath(clip) { drawLayer(glass) }
            }
        }
}
