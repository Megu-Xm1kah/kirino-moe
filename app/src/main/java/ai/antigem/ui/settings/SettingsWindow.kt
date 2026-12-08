package ai.antigem.ui.settings

import androidx.compose.runtime.mutableStateOf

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
