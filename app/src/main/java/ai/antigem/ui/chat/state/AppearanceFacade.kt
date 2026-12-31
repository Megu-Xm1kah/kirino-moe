package ai.antigem.ui.chat.state

import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Appearance and feed-display preferences: theme, chat and app text size, agent-step
 * grouping, message stats, drawer filter pills and sidebar grouping, with their setters.
 */
class AppearanceFacade(private val prefs: AuthPreferences, private val scope: CoroutineScope) {
    val chatFontScale = prefs.chatFontScale

    val themeMode: StateFlow<String> = prefs.themeMode
        .stateIn(scope, SharingStarted.Eagerly, prefs.getThemeModeSync())

    val groupChatsByWorkspace: StateFlow<Boolean> = prefs.groupChatsByWorkspace
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), false)

    /** Drawer filter pills order and wrapping, shared by every drawer open. */
    val drawerFilterOrder: StateFlow<List<String>> = prefs.drawerFilterOrder
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), emptyList())

    val drawerFilterWrap: StateFlow<Boolean> = prefs.drawerFilterWrap
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), false)

    /** Fold runs of agent steps into pills: see [ai.antigem.ui.chat.StepGroups]. */
    val groupConsecutiveTools: StateFlow<Boolean> = prefs.groupConsecutiveTools
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getGroupConsecutiveToolsSync())
    val groupAgentSteps: StateFlow<Boolean> = prefs.groupAgentSteps
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getGroupAgentStepsSync())

    /** How many steps in a row fold into a pill (Group Agent Steps → Fold after). */
    val groupStepsMin: StateFlow<Int> = prefs.groupStepsMin
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getGroupStepsMinSync())

    val showMessageStats: StateFlow<Boolean> = prefs.showMessageStats
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getShowMessageStatsSync())

    fun setGroupChatsByWorkspace(enabled: Boolean) {
        scope.launch {
            prefs.saveGroupChatsByWorkspace(enabled)
        }
    }

    fun setDrawerFilterOrder(keys: List<String>) {
        scope.launch { prefs.saveDrawerFilterOrder(keys) }
    }

    fun setDrawerFilterWrap(enabled: Boolean) {
        scope.launch { prefs.saveDrawerFilterWrap(enabled) }
    }

    fun setGroupConsecutiveTools(enabled: Boolean) {
        scope.launch { prefs.saveGroupConsecutiveTools(enabled) }
    }
    fun setGroupAgentSteps(enabled: Boolean) {
        scope.launch { prefs.saveGroupAgentSteps(enabled) }
    }

    fun setGroupStepsMin(steps: Int) {
        scope.launch { prefs.saveGroupStepsMin(steps) }
    }

    fun setShowMessageStats(show: Boolean) {
        scope.launch { prefs.saveShowMessageStats(show) }
    }

    fun setThemeMode(mode: String) {
        scope.launch {
            prefs.saveThemeMode(mode)
        }
    }

    fun setChatFontScale(scale: Float) {
        scope.launch {
            prefs.saveChatFontScale(scale)
        }
    }

    /** Settings → Appearance → App text size; the caller restarts the activity right after (AppFontScale.restart). */
    fun setAppFontScale(scale: Float) {
        val v = scale.coerceIn(ai.antigem.theme.AppFontScale.MIN, ai.antigem.theme.AppFontScale.MAX)
        prefs.saveAppFontScaleSync(v)
        scope.launch {
            prefs.saveAppFontScale(v)
        }
    }
}
