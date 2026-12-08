package ai.antigem.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * Settings as its own window in the floating switcher: the gear there opens and closes the same Settings
 * screen the chat opens, and the switcher shows the gear as the active entry while it is up.
 * Back closes it and returns to the chat.
 */
object SettingsWindow {
    var open by mutableStateOf(false)
}
