package ai.antigem.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalSettingsWindow = staticCompositionLocalOf<SettingsWindow?> { null }

/**
 * Settings' navigation state (page stack, search, leave guard), made once by the shell: MainActivity owns
 * the Settings page, so it owns the navigator and its leave guard too. Null outside the main shell.
 */
internal val LocalSettingsNavigator = staticCompositionLocalOf<SettingsNavigator?> { null }

@Composable
internal fun rememberSettingsWindow(): SettingsWindow {
    val shared = LocalSettingsWindow.current
    return shared ?: remember { SettingsWindow() }
}

/** The shell's navigator, or one of its own (a preview or a host without the main activity). */
@Composable
internal fun rememberSettingsNavigator(): SettingsNavigator {
    val shared = LocalSettingsNavigator.current
    return shared ?: rememberSaveable(saver = SettingsNavigator.Saver) { SettingsNavigator() }
}

/** The dialog lends its Back to the navigator, so app_mcp's app_back walks the same steps as the Back button. */
@Composable
internal fun SettingsBackGuard(onBack: () -> Unit) {
    val navigator = LocalSettingsNavigator.current ?: return
    val latestBack by rememberUpdatedState(onBack)
    DisposableEffect(navigator) {
        navigator.backStep = { latestBack() }
        onDispose { navigator.backStep = null }
    }
}

/** The main activity selects a page. Floating chat keeps its own visibility. */
internal class SettingsWindow(
    private val readPage: (() -> Boolean)? = null,
    private val selectPage: ((Boolean) -> Unit)? = null,
) {
    private val floatingOpen = mutableStateOf(false)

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
