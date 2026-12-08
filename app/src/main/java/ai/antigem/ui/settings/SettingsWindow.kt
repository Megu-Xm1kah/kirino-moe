package ai.antigem.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.saveable.rememberSaveableStateHolder

internal val LocalSettingsWindow = staticCompositionLocalOf<SettingsWindow?> { null }

@Composable
internal fun rememberSettingsWindow(): SettingsWindow {
    val shared = LocalSettingsWindow.current
    return shared ?: remember { SettingsWindow() }
}

@Composable
internal fun SettingsLeaveGuard(onLeave: (() -> Unit) -> Unit) {
    val window = LocalSettingsWindow.current ?: return
    val latestLeave by rememberUpdatedState(onLeave)
    DisposableEffect(window) {
        window.confirmLeave = { latestLeave(it) }
        onDispose { window.confirmLeave = null }
    }
}

/** The main activity selects a page. Floating chat keeps its own visibility. */
internal class SettingsWindow(
    private val readPage: (() -> Boolean)? = null,
    private val selectPage: ((Boolean) -> Unit)? = null,
) {
    private val floatingOpen = mutableStateOf(false)
    var confirmLeave: ((() -> Unit) -> Unit)? = null

    var open: Boolean
        get() = readPage?.invoke() ?: floatingOpen.value
        set(value) {
            val select = selectPage
            if (select != null) select(value) else floatingOpen.value = value
        }

    operator fun getValue(owner: Any?, property: kotlin.reflect.KProperty<*>): Boolean = open

    operator fun setValue(owner: Any?, property: kotlin.reflect.KProperty<*>, value: Boolean) {
        open = value
    }
}

/** Save page navigation and scroll position while the page is out of the switcher foreground. */
@Composable
internal fun SettingsPageHost(open: Boolean, content: @Composable () -> Unit) {
    val state = rememberSaveableStateHolder()
    if (open) {
        state.SaveableStateProvider("settings", content)
    }
}
