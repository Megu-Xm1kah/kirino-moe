package ai.antigem.ui.settings

import androidx.compose.runtime.mutableStateOf

/** Visibility shared by the main chat and its floating switcher. */
class SettingsWindow {
    val open = mutableStateOf(false)
}
