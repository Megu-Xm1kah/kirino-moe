package ai.antigem.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The drawer's filter row: whether the chips show only their mark, the custom name of each chip
 * (keyed by its filter key, with "needs" and "running" for the status chips), and which chips are
 * hidden. App level like [DrawerSwipePrefs]; the Filter tabs dialog writes it.
 */
object DrawerTabPrefs {
    data class Config(
        val iconsOnly: Boolean = false,
        val labels: Map<String, String> = emptyMap(),
        val hidden: Set<String> = emptySet()
    )

    private const val KEY_ICONS = "icons_only"
    private const val KEY_LABELS = "labels"
    private const val KEY_HIDDEN = "hidden"
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private val _config = MutableStateFlow(Config())
    val config: StateFlow<Config> = _config

    /** Loads the saved choice once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("drawer_tabs", Context.MODE_PRIVATE)
        sp = p
        _config.value = Config(
            iconsOnly = p.getBoolean(KEY_ICONS, false),
            labels = parseLabels(p.getString(KEY_LABELS, null)),
            hidden = p.getStringSet(KEY_HIDDEN, emptySet())?.toSet() ?: emptySet()
        )
    }

    fun setIconsOnly(iconsOnly: Boolean): Unit = synchronized(lock) {
        if (_config.value.iconsOnly == iconsOnly) return
        _config.value = _config.value.copy(iconsOnly = iconsOnly)
        sp?.edit()?.putBoolean(KEY_ICONS, iconsOnly)?.apply()
    }

    /** A blank name removes the custom label and brings the built-in one back. */
    fun setLabel(key: String, label: String?): Unit = synchronized(lock) {
        if (key.isBlank()) return
        val clean = label?.trim()?.takeIf { it.isNotEmpty() }
        val next = if (clean == null) _config.value.labels - key else _config.value.labels + (key to clean)
        if (next == _config.value.labels) return
        _config.value = _config.value.copy(labels = next)
        sp?.edit()?.putString(KEY_LABELS, serializeLabels(next))?.apply()
    }

    /** Shows or hides one chip in the filter row (the "all"/harness/Jarvis/Teams pills, "needs", "running"). */
    fun setHidden(key: String, hidden: Boolean): Unit = synchronized(lock) {
        if (key.isBlank()) return
        val next = if (hidden) _config.value.hidden + key else _config.value.hidden - key
        if (next == _config.value.hidden) return
        _config.value = _config.value.copy(hidden = next)
        sp?.edit()?.putStringSet(KEY_HIDDEN, next)?.apply()
    }

    private fun serializeLabels(labels: Map<String, String>): String =
        labels.entries.joinToString("\u0001") { "${it.key}\u0002${it.value}" }

    private fun parseLabels(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split('\u0001').mapNotNull { part ->
            val i = part.indexOf('\u0002')
            if (i <= 0) null else part.substring(0, i) to part.substring(i + 1)
        }.toMap()
    }
}
