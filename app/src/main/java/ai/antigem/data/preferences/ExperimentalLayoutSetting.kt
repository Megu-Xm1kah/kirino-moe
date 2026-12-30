package ai.antigem.data.preferences

import android.content.Context
import androidx.compose.runtime.mutableStateOf

internal object ExperimentalLayoutSetting {
    private const val KEY = "experimental_layout"
    private val enabled = mutableStateOf<Boolean?>(null)

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences("anti_gem_sync_prefs", Context.MODE_PRIVATE)

    fun read(context: Context): Boolean {
        return enabled.value ?: preferences(context).getBoolean(KEY, false)
    }

    fun set(context: Context, value: Boolean) {
        preferences(context).edit().putBoolean(KEY, value).apply()
        enabled.value = value
    }
}
