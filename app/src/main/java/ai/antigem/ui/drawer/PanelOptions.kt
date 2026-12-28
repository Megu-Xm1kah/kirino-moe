package ai.antigem.ui.drawer

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal enum class PanelMode { Classic, Inset, Floating }

internal class PanelOptions(context: android.content.Context) {
    private val prefs = context.getSharedPreferences("workspace_panels", 0)
    private fun mode(key: String) = PanelMode.values().firstOrNull { it.name == prefs.getString(key, null) }
        ?: PanelMode.Classic

    var historyHeight by mutableFloatStateOf(prefs.getFloat("historyHeight", .92f).coerceIn(.72f, .96f))
        private set
    var coreHeight by mutableFloatStateOf(prefs.getFloat("coreHeight", .86f).coerceIn(.72f, .96f))
        private set
    var historyBias by mutableFloatStateOf(prefs.getFloat("historyBias", 0f).coerceIn(-1f, 1f))
        private set
    var coreBias by mutableFloatStateOf(prefs.getFloat("coreBias", .3f).coerceIn(-1f, 1f))
        private set

    fun position(historyPanel: Boolean, height: Float, bias: Float) {
        if (historyPanel) {
            historyHeight = height
            historyBias = bias
            prefs.edit().putFloat("historyHeight", height).putFloat("historyBias", bias).apply()
        } else {
            coreHeight = height
            coreBias = bias
            prefs.edit().putFloat("coreHeight", height).putFloat("coreBias", bias).apply()
        }
    }

    var history by mutableStateOf(mode("history"))
        private set
    var core by mutableStateOf(mode("core"))
        private set
    var blur by mutableIntStateOf(prefs.getInt("blur", 0).coerceIn(0, 24))
        private set
    var companionShortcut by mutableStateOf(prefs.getBoolean("companionShortcut", false))
        private set
    var swipe by mutableStateOf(prefs.getBoolean("swipe", true))
        private set

    fun choose(left: Boolean, value: PanelMode) {
        if (left) history = value else core = value
        prefs.edit().putString(if (left) "history" else "core", value.name).apply()
    }

    fun focus(dp: Int) {
        blur = dp.coerceIn(0, 24)
        prefs.edit().putInt("blur", blur).apply()
    }

    fun companion(value: Boolean) {
        companionShortcut = value
        prefs.edit().putBoolean("companionShortcut", value).apply()
    }

    fun gesture(value: Boolean) {
        swipe = value
        prefs.edit().putBoolean("swipe", value).apply()
    }
}

private var sharedOptions: PanelOptions? = null

@Composable
internal fun panelOptions(): PanelOptions {
    val app = LocalContext.current.applicationContext
    return remember(app) { sharedOptions ?: PanelOptions(app).also { sharedOptions = it } }
}
