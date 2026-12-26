package ai.antigem.ui.core

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import ai.antigem.data.core.CoreScope
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.agents.AgentStatusEntry
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.settings.SettingsSection

/**
 * The Core panel: a clean-slate right-edge drawer shell over the chat.
 *
 * Only the drawer mechanics live here (slide-in, scrim, swipe-to-close, Back, minimal header). The body is an
 * empty canvas ready for new content; the callback parameters are kept for call-site compatibility.
 */
@Composable
fun CoreSidebar(
    visible: Boolean,
    /** While a swipe from the chat is in progress: 0 = closed, 1 = fully open - the panel follows it. */
    dragOpen: Float? = null,
    onClose: () -> Unit,
    entries: List<AgentStatusEntry>,
    modifier: Modifier = Modifier,
    viewModel: ChatViewModel? = null,
    conversations: List<Conversation> = emptyList(),
    projectPath: String? = null,
    /** The project CI runs for (the active project); falls back to [projectPath]. */
    ciProjectPath: String? = null,
    onOpenAgentsMenu: (AgentKind?) -> Unit = {},
    onAddBox: () -> Unit = {},
    onOpenFile: (path: String, scope: CoreScope, isDir: Boolean) -> Unit = { _, _, _ -> },
    onOpenFolder: (path: String, scope: CoreScope) -> Unit = { _, _ -> },
    onOpenSettings: (SettingsSection) -> Unit = {},
    onOpenChat: (String) -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onEditScript: (String) -> Unit = {}
) {
    // Swipe right to close: the panel follows the finger, then closes or snaps back. 0 at rest.
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val swipeDrag = rememberDraggableState { delta ->
        swipeOffset = (swipeOffset + delta).coerceAtLeast(0f)
    }
    val swipeClosePx = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(visible) { if (visible) swipeOffset = 0f }

    // 0 = closed, 1 = fully open. A swipe from the chat drives it while the finger is down (dragOpen);
    // a tap on the Core icon animates it. The panel follows the finger exactly like the left drawer.
    val slide = remember { Animatable(if (visible) 1f else 0f) }
    var shown by remember { mutableStateOf(visible) }
    LaunchedEffect(visible, dragOpen) {
        when {
            dragOpen != null -> { shown = true; slide.snapTo(dragOpen.coerceIn(0f, 1f)) }
            visible -> { shown = true; slide.animateTo(1f, tween(260)) }
            shown -> { slide.animateTo(0f, tween(220)); shown = false }
        }
    }
    // The panel is its own window while it is open, so an app-level floating overlay (the app switcher pill
    // on the right edge) can never draw over it. It stays up through the slide-out, then leaves composition.
    if (shown) {
        Dialog(
            onDismissRequest = onClose,
            properties = DialogProperties(
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
                dismissOnClickOutside = false
            )
        ) {
            // the scrim below is the dim: the window itself stays clear
            val window = (LocalView.current.parent as? DialogWindowProvider)?.window
            DisposableEffect(window) {
                window?.setDimAmount(0f)
                onDispose { }
            }

            BoxWithConstraints(modifier.fillMaxSize()) {
                // min(400.dp, 92%) in portrait, capped at 420.dp on wide windows.
                val panelWidth = if (maxWidth >= 600.dp) 420.dp else minOf(400.dp, maxWidth * 0.92f)

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // the dim follows the slide without recomposing the panel per frame
                        .graphicsLayer { alpha = slide.value * 0.5f }
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClose
                        )
                )

                Surface(
                    modifier = Modifier
                        .align(Alignment.CenterEnd)
                        .fillMaxHeight()
                        .width(panelWidth)
                        // the open swipe from the chat and the close swipe both drive it: the panel
                        // follows the finger, then settles open or closed
                        .graphicsLayer { translationX = (1f - slide.value) * size.width + swipeOffset }
                        .draggable(
                            state = swipeDrag,
                            orientation = Orientation.Horizontal,
                            enabled = visible,
                            onDragStopped = { velocity ->
                                if (swipeOffset > swipeClosePx || velocity > 900f) {
                                    onClose()
                                } else {
                                    animate(
                                        initialValue = swipeOffset,
                                        targetValue = 0f,
                                        animationSpec = tween(180)
                                    ) { value, _ -> swipeOffset = value }
                                }
                            }
                        ),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.14f)),
                    shadowElevation = 16.dp
                ) {
                    // Back inside the panel wins over the chat's own Back handlers (it composes after them).
                    BackHandler(enabled = visible, onBack = onClose)

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LocalWindowColors.current.background)
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        // ------------------------------------------------------------ header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Core",
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = onClose) {
                                Icon(Icons.Outlined.Close, L.common.close, modifier = Modifier.size(19.dp))
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))

                        // ------------------------------------------------------------ body
                        // Clean-slate canvas: new Core content goes here.
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth()
                        )
                    }
                }
            }
        }
    }
}
