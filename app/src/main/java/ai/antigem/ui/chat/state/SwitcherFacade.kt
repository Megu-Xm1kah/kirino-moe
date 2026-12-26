package ai.antigem.ui.chat.state

import ai.antigem.data.preferences.AuthPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * The floating switcher, the chat header and the floating window's own toggles: their saved
 * preferences as flows, and the setters the settings pages and the switcher itself call.
 */
class SwitcherFacade(private val prefs: AuthPreferences, private val scope: CoroutineScope) {
    val isFloatingBubbleEnabled: StateFlow<Boolean> = prefs.isFloatingBubbleEnabled
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingBubbleEnabledSync())

    val autoShowFloatingBubbleOnMinimize: StateFlow<Boolean> = prefs.autoShowFloatingBubbleOnMinimize
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getAutoShowFloatingBubbleOnMinimizeSync())

    val isFloatingSwitcherEnabled: StateFlow<Boolean> = prefs.isFloatingSwitcherEnabled
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherEnabledSync())

    val switcherDocked = prefs.switcherDocked
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getSwitcherDockedSync())

    fun setSwitcherDocked(docked: Boolean) {
        scope.launch { prefs.saveSwitcherDocked(docked) }
    }

    val floatingSwitcherOrientation: StateFlow<String> = prefs.floatingSwitcherOrientation
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherOrientationSync())

    val floatingSwitcherHandleIcon: StateFlow<String> = prefs.floatingSwitcherHandleIcon
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherHandleIconSync())

    val floatingSwitcherItems: StateFlow<List<String>> = prefs.floatingSwitcherItems
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherItemsSync())

    val chatHeaderItems: StateFlow<List<String>> = prefs.chatHeaderItems
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getChatHeaderItemsSync())

    val chatHeaderHidden: StateFlow<Boolean> = prefs.chatHeaderHidden
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getChatHeaderHiddenSync())

    val chatHeaderLabels: StateFlow<Map<String, String>> = prefs.chatHeaderLabels
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getChatHeaderLabelsSync())

    val floatingSwitcherAutoCollapseSec: StateFlow<Int> = prefs.floatingSwitcherAutoCollapseSec
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherAutoCollapseSecSync())

    val floatingSwitcherPosX: StateFlow<Float> = prefs.floatingSwitcherPosX
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherPositionSync().first)

    val floatingSwitcherPosY: StateFlow<Float> = prefs.floatingSwitcherPosY
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingSwitcherPositionSync().second)

    fun setFloatingSwitcherEnabled(enabled: Boolean) {
        scope.launch {
            prefs.saveFloatingSwitcherEnabled(enabled)
        }
    }

    fun setFloatingSwitcherOrientation(orientation: String) {
        scope.launch {
            prefs.saveFloatingSwitcherOrientation(orientation)
        }
    }

    fun setFloatingSwitcherHandleIcon(icon: String) {
        scope.launch {
            prefs.saveFloatingSwitcherHandleIcon(icon)
        }
    }

    fun setFloatingSwitcherItems(items: List<String>) {
        scope.launch {
            prefs.saveFloatingSwitcherItems(items)
        }
    }

    fun setChatHeaderItems(items: List<String>) {
        scope.launch {
            prefs.saveChatHeaderItems(items)
        }
    }

    fun setChatHeaderHidden(hidden: Boolean) {
        scope.launch {
            prefs.saveChatHeaderHidden(hidden)
        }
    }

    fun setChatHeaderLabels(labels: Map<String, String>) {
        scope.launch {
            prefs.saveChatHeaderLabels(labels)
        }
    }

    fun setFloatingSwitcherAutoCollapseSec(sec: Int) {
        scope.launch {
            prefs.saveFloatingSwitcherAutoCollapseSec(sec)
        }
    }

    private var saveFloatingSwitcherJob: Job? = null

    fun saveFloatingSwitcherPosition(x: Float, y: Float) {
        saveFloatingSwitcherJob?.cancel()
        saveFloatingSwitcherJob = scope.launch(Dispatchers.IO) {
            delay(250)
            prefs.saveFloatingSwitcherPosition(x, y)
        }
    }

    fun resetFloatingSwitcherPosition() {
        saveFloatingSwitcherJob?.cancel()
        scope.launch {
            prefs.saveFloatingSwitcherPosition(0.95f, 0.50f)
        }
    }

    fun setFloatingBubbleEnabled(enabled: Boolean) {
        scope.launch {
            prefs.saveFloatingBubbleEnabled(enabled)
        }
    }

    fun setAutoShowFloatingBubbleOnMinimize(enabled: Boolean) {
        scope.launch {
            prefs.saveAutoShowFloatingBubbleOnMinimize(enabled)
        }
    }

    val isFloatingDiagnosticsEnabled: StateFlow<Boolean> = prefs.isFloatingDiagnosticsEnabled
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingDiagnosticsEnabledSync())

    fun setFloatingDiagnosticsEnabled(enabled: Boolean) {
        scope.launch {
            prefs.saveFloatingDiagnosticsEnabled(enabled)
        }
    }

    val isNetworkInspectorEnabled: StateFlow<Boolean> = prefs.isNetworkInspectorEnabled
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getNetworkInspectorEnabledSync())

    fun setNetworkInspectorEnabled(enabled: Boolean) {
        scope.launch {
            prefs.saveNetworkInspectorEnabled(enabled)
        }
    }

    val isFloatingNetworkInspectorEnabled: StateFlow<Boolean> = prefs.isFloatingNetworkInspectorEnabled
        .stateIn(scope, SharingStarted.WhileSubscribed(5000), prefs.getFloatingNetworkInspectorEnabledSync())

    fun setFloatingNetworkInspectorEnabled(enabled: Boolean) {
        scope.launch {
            prefs.saveFloatingNetworkInspectorEnabled(enabled)
        }
    }
}
