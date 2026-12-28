package ai.antigem.ui.onboarding

import ai.antigem.i18n.L
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import kotlinx.coroutines.delay

/**
 * Wraps the chat's menu button: right after the first setup (once), when nothing else is on screen ([StartupGate]),
 * a ring pulses round it and a small bubble under it says that the chats, agents and Settings are in this menu.
 * "Got it", tapping the button, the menu opening ([menuOpen]) or 15 seconds put it away for good. Touches elsewhere
 * pass through.
 */
@Composable
fun MenuTipAnchor(enabled: Boolean, menuOpen: Boolean, content: @Composable () -> Unit) {
    val pending by FirstSetup.menuTip.collectAsState()
    val quiet by StartupGate.quiet.collectAsState()
    // the tip is a window of its own: only while the chat is the page shown
    val page by ai.antigem.data.jarvis.JarvisController.screen.collectAsState()
    val onChat = page == "chat"
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(menuOpen) { if (menuOpen) FirstSetup.dismissMenuTip() }
    LaunchedEffect(pending, quiet, enabled, onChat) {
        if (pending && quiet && enabled && onChat) {
            // the chat settles first
            delay(900)
            shown = true
            // not left on screen forever (other questions, like the agy update, wait for it)
            delay(15_000)
            FirstSetup.dismissMenuTip()
        } else {
            shown = false
        }
    }
    Box(contentAlignment = Alignment.Center) {
        if (shown) PulseRing()
        content()
        if (shown) {
            ai.antigem.ui.drawer.Focus(ai.antigem.ui.drawer.FocusTarget.Menu)
            val y = with(LocalDensity.current) { 46.dp.roundToPx() }
            val x = with(LocalDensity.current) { 4.dp.roundToPx() }
            Popup(alignment = Alignment.TopStart, offset = IntOffset(x, y), properties = PopupProperties(focusable = false)) {
                val appear = remember { MutableTransitionState(false).apply { targetState = true } }
                AnimatedVisibility(
                    visibleState = appear,
                    enter = fadeIn(tween(240)) + scaleIn(tween(320, easing = EnterEasing), initialScale = 0.85f, transformOrigin = TransformOrigin(0.08f, 0f)),
                    exit = fadeOut(tween(160)) + scaleOut(tween(160), targetScale = 0.9f)
                ) {
                    TipBubble(onGotIt = { FirstSetup.dismissMenuTip() })
                }
            }
        }
    }
}

@Composable
private fun PulseRing() {
    val pulse = rememberInfiniteTransition(label = "menuTipPulse")
    val p by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1500)), label = "menuTipPulseP")
    Box(
        Modifier
            .size(40.dp)
            .graphicsLayer {
                val s = 0.9f + 0.4f * p
                scaleX = s; scaleY = s
                alpha = 1f - p
            }
            .border(2.dp, MaterialTheme.colorScheme.primary, CircleShape)
            .clearAndSetSemantics { }
    )
}

/** An arrow up to the button, then the bubble. */
@Composable
private fun TipBubble(onGotIt: () -> Unit) {
    val color = MaterialTheme.colorScheme.primary
    Column(Modifier.width(250.dp)) {
        Surface(
            color = color,
            shape = GenericShape { size, _ ->
                moveTo(size.width / 2f, 0f)
                lineTo(size.width, size.height)
                lineTo(0f, size.height)
                close()
            },
            modifier = Modifier.padding(start = 14.dp).size(width = 14.dp, height = 8.dp)
        ) {}
        Surface(color = color, shape = RoundedCornerShape(14.dp), shadowElevation = 6.dp) {
            Column(Modifier.padding(start = 14.dp, end = 6.dp, top = 12.dp, bottom = 2.dp)) {
                Text(
                    L.onboarding.menuTip.text,
                    fontSize = 13.5.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.padding(end = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }
                )
                Spacer(Modifier.height(2.dp))
                TextButton(onClick = onGotIt, modifier = Modifier.align(Alignment.End)) {
                    Text(L.onboarding.menuTip.gotIt, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
