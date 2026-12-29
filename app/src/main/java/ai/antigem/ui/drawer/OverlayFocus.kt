package ai.antigem.ui.drawer

import ai.antigem.theme.DrawerBackdrop
import ai.antigem.theme.rememberMaterialBlurDisabled
import android.animation.ValueAnimator
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.View
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.PopupProperties

// Only the presenting Compose view is affected. The popup/dialog owns a different view.
// One animator per presenter, even when a menu hands off to a dialog during dismissal.
private data class Look(val radius: Float, val tint: Int, val paused: Boolean)
private val presenters = mutableMapOf<View, Presenter>()
private val pausedViews = mutableStateMapOf<View, Boolean>()

@Composable
internal fun overlayPaused(): Boolean = pausedViews[LocalView.current] == true

private class Presenter(private val view: View) {
    private val entries = linkedMapOf<Any, Look>()
    private val shade = ColorDrawable()
    private var radius = 0f
    private var tint = 0
    private var animation: ValueAnimator? = null
    private val bounds = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
        shade.setBounds(0, 0, view.width, view.height)
    }

    fun change(token: Any, look: Look?, exitMs: Int = DEFAULT_FOCUS_EXIT_MS) {
        val before = entries.values.lastOrNull()
        if (look == null) entries.remove(token) else entries[token] = look
        val after = entries.values.lastOrNull()
        if (before == after) return
        if (after?.paused == true) pausedViews[view] = true else pausedViews.remove(view)
        animation?.removeAllListeners()
        animation?.cancel()
        if (after == null && exitMs <= 0) {
            radius = 0f
            tint = 0
            if (Build.VERSION.SDK_INT >= 31) view.setRenderEffect(null)
            view.overlay.remove(shade)
            view.removeOnLayoutChangeListener(bounds)
            presenters.remove(view)
            return
        }
        if (before == null) {
            view.addOnLayoutChangeListener(bounds)
            shade.setBounds(0, 0, view.width, view.height)
            view.overlay.add(shade)
        }
        val from = radius
        val startTint = tint
        val end = after?.tint ?: (startTint and 0x00ffffff)
        val target = after?.radius ?: 0f
        animation = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = if (after == null) exitMs.toLong() else 220L
            if (after == null) interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                val t = it.animatedFraction
                tint = androidx.core.graphics.ColorUtils.blendARGB(startTint, end, t)
                shade.color = tint
                val next = from + (target - from) * t
                if (next != radius && Build.VERSION.SDK_INT >= 31) {
                    view.setRenderEffect(if (next < .5f) null else android.graphics.RenderEffect
                        .createBlurEffect(next, next, android.graphics.Shader.TileMode.CLAMP))
                }
                radius = next
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    if (entries.isEmpty()) {
                        view.overlay.remove(shade)
                        view.removeOnLayoutChangeListener(bounds)
                        presenters.remove(view)
                    }
                }
            })
            start()
        }
    }
}

@Composable
internal fun Focus(target: FocusTarget) {
    val parent = LocalView.current
    val options = panelOptions()
    val spec = options.resolved(target)
    val allowed = DrawerBackdrop.contentBlurAllowed(options.eco || rememberMaterialBlurDisabled())
    val px = with(LocalDensity.current) { spec.radius.dp.toPx() }
    val look = Look(if (allowed) px else 0f, spec.scrim(allowed).toArgb(), options.pause || options.eco)
    val exitMs by rememberUpdatedState(options.exitMs)
    val token = remember(parent) { Any() }
    DisposableEffect(parent) {
        onDispose { presenters[parent]?.change(token, null, exitMs) }
    }
    SideEffect { presenters.getOrPut(parent) { Presenter(parent) }.change(token, look, exitMs) }
}

// The shared shade replaces Android's default dim, including when the user sets dim to zero.
@Composable
private fun ClearWindowDim() {
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window
    DisposableEffect(window) {
        window?.setDimAmount(0f)
        onDispose { }
    }
}

@Composable
internal fun FocusDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    Focus(FocusTarget.Dialog)
    androidx.compose.ui.window.Dialog(onDismissRequest, properties) {
        ClearWindowDim()
        content()
    }
}

@Composable
internal fun FocusAlertDialog(
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    icon: (@Composable () -> Unit)? = null,
    title: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    shape: Shape = AlertDialogDefaults.shape,
    containerColor: Color = AlertDialogDefaults.containerColor,
    properties: DialogProperties = DialogProperties()
) {
    Focus(FocusTarget.Dialog)
    AlertDialog(onDismissRequest = onDismissRequest, modifier = modifier,
        confirmButton = { ClearWindowDim(); confirmButton() }, dismissButton = dismissButton,
        icon = icon, title = title, text = text, shape = shape, containerColor = containerColor,
        properties = properties)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun FocusSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState,
    shape: Shape = BottomSheetDefaults.ExpandedShape,
    containerColor: Color = BottomSheetDefaults.ContainerColor,
    tonalElevation: Dp = 0.dp,
    dragHandle: (@Composable () -> Unit)? = { BottomSheetDefaults.DragHandle() },
    contentWindowInsets: @Composable () -> WindowInsets = { BottomSheetDefaults.modalWindowInsets },
    content: @Composable ColumnScope.() -> Unit
) {
    if (sheetState.targetValue != SheetValue.Hidden) Focus(FocusTarget.Sheet)
    ModalBottomSheet(onDismissRequest = onDismissRequest, sheetState = sheetState,
        shape = shape, containerColor = containerColor, tonalElevation = tonalElevation,
        dragHandle = dragHandle, contentWindowInsets = contentWindowInsets,
        scrimColor = Color.Transparent, content = content)
}

@Composable
internal fun FocusMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    properties: PopupProperties = PopupProperties(focusable = true),
    shape: Shape = MenuDefaults.shape,
    containerColor: Color = MenuDefaults.containerColor,
    shadowElevation: Dp = MenuDefaults.ShadowElevation,
    border: androidx.compose.foundation.BorderStroke? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    if (expanded) Focus(FocusTarget.Menu)
    DropdownMenu(expanded = expanded, onDismissRequest = onDismissRequest, modifier = modifier,
        properties = properties, shape = shape, containerColor = containerColor,
        shadowElevation = shadowElevation, border = border, content = content)
}
