package ai.antigem.data.app

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The two live UI flags app_mcp reports and the rest of the app does not track: whether the main window is in
 * front, and whether the page overview covers the pages. MainActivity writes them as the user moves around.
 */
object AppUiState {
    /** The main activity is resumed: a page switch is visible. */
    val foreground = MutableStateFlow(false)

    /** The page overview is open over the pages. */
    val overview = MutableStateFlow(false)
}
