package ai.antigem.ui.drawer

import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext

internal enum class PanelMode { Classic, Inset, Floating }

internal data class PanelFocus(
    val radius: Int, val dim: Int, val tint: Int = 0, val preset: Int = 0, val width: Int = 82
) {
    fun opacity(allowed: Boolean) = if (!allowed && radius > 0) maxOf(.35f, dim / 100f) else dim / 100f
}

@Composable
internal fun PanelFocus.scrim(allowed: Boolean): androidx.compose.ui.graphics.Color {
    val colors = androidx.compose.material3.MaterialTheme.colorScheme
    return when (tint) {
        1 -> colors.primary
        2 -> colors.surface
        else -> androidx.compose.ui.graphics.Color.Black
    }.copy(alpha = opacity(allowed))
}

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
        val editor = prefs.edit()
        if (historyPanel || linked) {
            historyHeight = height
            historyBias = bias
            editor.putFloat("historyHeight", height).putFloat("historyBias", bias)
        }
        if (!historyPanel || linked) {
            coreHeight = height
            coreBias = bias
            editor.putFloat("coreHeight", height).putFloat("coreBias", bias)
        }
        editor.apply()
    }

    var history by mutableStateOf(mode("history"))
        private set
    var core by mutableStateOf(mode("core"))
        private set
    private fun read(prefix: String, left: Boolean) = PanelFocus(
        prefs.getInt(prefix+"Radius", prefs.getInt("blur", 0)).coerceIn(0, 32),
        prefs.getInt(prefix+"Dim", if (left) 32 else 50).coerceIn(0, 80),
        prefs.getInt(prefix+"Tint", 0).coerceIn(0, 2),
        prefs.getInt(prefix+"Preset", 0).coerceIn(0, 6),
        prefs.getInt(prefix+"Width", if (left) 82 else 92).coerceIn(68, 92)
    )
    var leftFocus by mutableStateOf(read("history", true))
        private set
    var rightFocus by mutableStateOf(read("core", false))
        private set
    var linked by mutableStateOf(prefs.getBoolean("linked", false))
        private set
    var eco by mutableStateOf(prefs.getBoolean("eco", false))
        private set
    var pause by mutableStateOf(prefs.getBoolean("pause", false))
        private set

    fun performance(ecoMode: Boolean, paused: Boolean) {
        eco = ecoMode
        pause = paused
        prefs.edit().putBoolean("eco", eco).putBoolean("pause", pause).apply()
    }

    fun link(value: Boolean) {
        linked = value
        prefs.edit().putBoolean("linked", value).apply()
        if (value) {
            choose(true, history)
            position(true, historyHeight, historyBias)
            focus(true, leftFocus)
        }
    }
    var companionShortcut by mutableStateOf(prefs.getBoolean("companionShortcut", false))
        private set
    var swipe by mutableStateOf(prefs.getBoolean("swipe", true))
        private set

    fun choose(left: Boolean, value: PanelMode) {
        if (left || linked) history = value
        if (!left || linked) core = value
        prefs.edit().putString("history", history.name).putString("core", core.name).apply()
    }

    fun focus(left: Boolean, value: PanelFocus) {
        val editor = prefs.edit()
        fun save(prefix: String) {
            editor.putInt(prefix+"Radius", value.radius).putInt(prefix+"Dim", value.dim)
                .putInt(prefix+"Tint", value.tint).putInt(prefix+"Preset", value.preset)
                .putInt(prefix+"Width", value.width)
        }
        if (left || linked) { leftFocus = value; save("history") }
        if (!left || linked) { rightFocus = value; save("core") }
        editor.apply()
    }

    fun preset(left: Boolean, index: Int) {
        choose(left, when (index) {
            0 -> PanelMode.Classic
            1 -> PanelMode.Inset
            else -> PanelMode.Floating
        })
        position(left, when (index) {
            3 -> .72f
            4 -> .80f
            else -> if (left) .92f else .86f
        }, when (index) { 4 -> .9f; 3 -> 0f; else -> if (left) 0f else .3f })
        focus(left, PanelFocus(if (index == 6) 16 else 0, if (index == 5) 15 else 35,
            preset = index, width = if (index == 3) 76 else if (left) 82 else 86))
    }

    var navigation by mutableIntStateOf(prefs.getInt("navigation", 0).coerceIn(0, 4))
        private set

    var dense by mutableStateOf(prefs.getBoolean("dense", false))
        private set
    var contextFirst by mutableStateOf(prefs.getBoolean("contextFirst", false))
        private set

    fun chips(compact: Boolean, prioritizeContext: Boolean) {
        dense = compact
        contextFirst = prioritizeContext
        prefs.edit().putBoolean("dense", compact).putBoolean("contextFirst", prioritizeContext).apply()
    }

    fun navigate(mode: Int) {
        navigation = mode
        prefs.edit().putInt("navigation", mode).apply()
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
