package ai.antigem.ui.chat.state

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The navigation channels other screens and app_mcp use to ask a chat window to move:
 * a view mode, a settings section, one level back. Each window (the main activity or the
 * floating chat) consumes only its own channel, so the main one and the floating one
 * never take each other's requests.
 */
class NavRequests {
    val requestedViewMode = MutableStateFlow<String?>(null)

    /** The floating window's page request; the main one keeps [requestedViewMode]. */
    val requestedViewModeFloating = MutableStateFlow<String?>(null)

    fun requestViewMode(mode: String, floating: Boolean) {
        if (floating) requestedViewModeFloating.value = mode else requestedViewMode.value = mode
    }

    fun consumeRequestedViewMode(floating: Boolean) {
        if (floating) requestedViewModeFloating.value = null else requestedViewMode.value = null
    }

    /** A settings page another screen wants shown (a SettingsSection name, e.g. the terminal drawer's gear). */
    val requestedSettingsSection = MutableStateFlow<String?>(null)
    val requestedSettingsSectionFloating = MutableStateFlow<String?>(null)

    fun requestSettingsSection(section: String, floating: Boolean) {
        if (floating) requestedSettingsSectionFloating.value = section else requestedSettingsSection.value = section
    }

    fun consumeRequestedSettingsSection(floating: Boolean) {
        if (floating) requestedSettingsSectionFloating.value = null else requestedSettingsSection.value = null
    }

    /** app_mcp's app_back: one level back. The window does it and resets the counter to 0. */
    val requestedBack = MutableStateFlow(0)
    val requestedBackFloating = MutableStateFlow(0)

    fun requestBack(floating: Boolean) {
        if (floating) requestedBackFloating.value += 1 else requestedBack.value += 1
    }

    fun consumeRequestedBack(floating: Boolean) {
        if (floating) requestedBackFloating.value = 0 else requestedBack.value = 0
    }
}
