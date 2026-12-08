package ai.antigem.ui.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf

internal val LocalSettingsWindow = staticCompositionLocalOf<SettingsWindow?> { null }

@Composable
internal fun rememberSettingsWindow(): SettingsWindow {
    val shared = LocalSettingsWindow.current
    return shared ?: remember { SettingsWindow() }
}

@Composable
internal fun SettingsCloseRequestHandler(onClose: () -> Unit) {
    val window = LocalSettingsWindow.current ?: return
    val latestClose by rememberUpdatedState(onClose)
    DisposableEffect(window) {
        window.onCloseRequested = { latestClose() }
        onDispose { window.onCloseRequested = null }
    }
}

/** Visibility shared by the main chat and its floating switcher. */
class SettingsWindow {
    val open = mutableStateOf(false)
    var onCloseRequested: (() -> Unit)? = null

    fun requestClose() {
        if (!open.value) return
        val close = onCloseRequested
        if (close != null) {
            close()
            return
        }
        this.open.value = false
    }
}
