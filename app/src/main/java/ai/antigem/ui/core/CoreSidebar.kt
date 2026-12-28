package ai.antigem.ui.core

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import ai.antigem.ui.drawer.PanelMode
import ai.antigem.ui.drawer.panelOptions
import ai.antigem.ui.drawer.scrim
import ai.antigem.theme.*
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
import androidx.compose.material.icons.outlined.Dashboard
import androidx.compose.material.icons.outlined.Settings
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

/** End-edge workspace. Only mount the toolbox while the panel is on screen. */
@Composable
internal fun CoreSidebar(
    visible: Boolean,
    pull: CorePull,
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
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    var swipeOffset by remember { mutableFloatStateOf(0f) }
    val swipeDrag = rememberDraggableState { delta ->
        swipeOffset = (swipeOffset + delta * direction).coerceAtLeast(0f)
    }
    val swipeClosePx = with(LocalDensity.current) { 64.dp.toPx() }
    LaunchedEffect(visible) { if (visible) swipeOffset = 0f }

    val slide = remember { Animatable(0f) }
    var shown by remember { mutableStateOf(visible) }
    var returning by remember { mutableStateOf(false) }
    LaunchedEffect(visible, pull.active, pull.release) {
        if (pull.active) return@LaunchedEffect
        val velocity = if (pull.fraction > 0f) pull.velocity else 0f
        val settle = androidx.compose.animation.core.spring<Float>(dampingRatio = 1f, stiffness = 480f)
        if (pull.fraction > 0f) {
            returning = !visible
            slide.snapTo(pull.fraction)
            pull.fraction = 0f
        }
        if (visible) {
            returning = false
            shown = true
            slide.animateTo(1f, settle, initialVelocity = velocity)
        } else if (shown || returning) {
            slide.animateTo(0f, settle, initialVelocity = velocity)
            shown = false
            returning = false
        }
    }
    // Keep the original window under the pointer until release. Opening a dialog mid-drag
    // can cancel Android's touch stream before the user lifts their finger.
    val tracking = pull.active || pull.fraction > 0f || returning
    if (shown || tracking || visible) {
        val registry = ai.antigem.ui.drawer.LocalDrawerVisibility.current
        DisposableEffect(registry) {
            registry?.setOpen(pull, true)
            onDispose { registry?.clear(pull) }
        }
        CoreWindow(inlinePreview = tracking, onClose = onClose) {
            BoxWithConstraints(modifier.fillMaxSize()) {
                val panels = panelOptions()
                val mode = panels.core
                val floating = mode == PanelMode.Floating
                val detached = mode != PanelMode.Classic
                val focus = panels.rightFocus
                val panelWidth = minOf(420.dp, maxWidth * (focus.width / 100f))
                val scrim = focus.scrim(DrawerBackdrop.contentBlurAllowed(rememberMaterialBlurDisabled() || panels.eco))
                val glass = focus.preset == 6
                val style = SurfaceWallpaper.styleOf(LocalWindowTheme.current, SurfaceKind.SIDEBAR)
                val shape = RoundedCornerShape(if (detached) style?.cornerDp?.coerceIn(0f, 48f)?.dp ?: 28.dp else 0.dp)
                val frame = if (detached) Modifier.windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(end = 10.dp, top = 8.dp, bottom = 8.dp) else Modifier

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        // the dim follows the slide without recomposing the panel per frame
                        .graphicsLayer {
                            val progress = if (pull.active || pull.fraction > 0f) pull.fraction else slide.value
                            alpha = (progress - swipeOffset / panelWidth.toPx()).coerceIn(0f, 1f) *
                                scrim.alpha
                        }
                        .background(scrim.copy(alpha = 1f))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClose
                        )
                )

                Surface(
                    modifier = Modifier
                        .align(BiasAlignment(1f, if (floating) panels.coreBias else 0f))
                        .graphicsLayer {
                            val progress = if (pull.active || pull.fraction > 0f) pull.fraction else slide.value
                            translationX = direction * ((1f - progress) * (size.width + 24.dp.toPx()) + swipeOffset)
                        }
                        .then(frame)
                        .fillMaxHeight(if (floating && maxHeight > 480.dp) panels.coreHeight else 1f)
                        .width(panelWidth)
                        .appearanceBorder(
                            style, AppearanceEdge.COMPONENT, shape,
                            MaterialTheme.colorScheme.primary.copy(alpha = if (detached) .4f else .14f),
                            if (focus.preset == 5) 0.dp else 1.dp
                        )
                        .draggable(
                            state = swipeDrag,
                            orientation = Orientation.Horizontal,
                            enabled = visible,
                            onDragStopped = { velocity ->
                                if (swipeOffset > swipeClosePx || velocity * direction > 900f) {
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
                    color = if (glass) Color.Transparent else MaterialTheme.colorScheme.surface,
                    shape = shape,
                    shadowElevation = 16.dp
                ) {
                    // Back inside the panel wins over the chat's own Back handlers (it composes after them).
                    BackHandler(enabled = visible, onBack = onClose)

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(LocalWindowColors.current.background.copy(alpha = if (glass) .86f else 1f))
                            .statusBarsPadding()
                            .navigationBarsPadding()
                    ) {
                        // ------------------------------------------------------------ header
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 16.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Outlined.Dashboard, null, Modifier.padding(end = 10.dp).size(20.dp),
                                tint = MaterialTheme.colorScheme.primary)
                            Text(
                                text = L.workspacePanel.core,
                                fontSize = 16.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            IconButton(onClick = { onClose(); onOpenSettings(SettingsSection.APPEARANCE) }) {
                                Icon(Icons.Outlined.Settings, L.common.settings, Modifier.size(19.dp))
                            }
                            IconButton(onClick = onClose) {
                                Icon(Icons.Outlined.Close, L.common.close, modifier = Modifier.size(19.dp))
                            }
                        }

                        HorizontalDivider(color = MaterialTheme.colorScheme.outline.copy(alpha = 0.12f))

                        // ------------------------------------------------------------ body
                        if (!tracking) CoreToolbox(
                            project = projectPath ?: ciProjectPath,
                            agents = { onClose(); onOpenAgentsMenu(null) },
                            logs = { onClose(); onOpenLogs() },
                            open = { path, source, folder -> onClose(); onOpenFile(path, source, folder) },
                            commands = { CoreCommands(it) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CoreWindow(inlinePreview: Boolean, onClose: () -> Unit, content: @Composable () -> Unit) {
    if (inlinePreview) {
        content()
        return
    }
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false
        )
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        DisposableEffect(window) {
            window?.setDimAmount(0f)
            onDispose { }
        }
        content()
    }
}
