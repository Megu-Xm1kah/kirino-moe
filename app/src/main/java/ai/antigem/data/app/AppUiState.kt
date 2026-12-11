package ai.antigem.data.app

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The live UI state app_mcp reports and the rest of the app does not track: whether the main window is in front,
 * whether the page overview covers the pages, and the Settings page the dialog shows. MainActivity and SettingsDialog
 * write it as the user moves around.
 */
object AppUiState {
    /** The main activity is resumed: a page switch is visible. */
    val foreground = MutableStateFlow(false)

    /** The page overview is open over the pages. */
    val overview = MutableStateFlow(false)

    /** The Settings page showing in the dialog (a [SettingsSection] name), null while it is closed. */
    val settingsSection = MutableStateFlow<String?>(null)

    /** The page the floating chat window shows (its own, separate from MainActivity's). */
    val floatingPage = MutableStateFlow("chat")
}
