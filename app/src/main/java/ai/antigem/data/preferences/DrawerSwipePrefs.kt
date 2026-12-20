package ai.antigem.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The drawer row's swipe actions: each direction is either off or runs one action. App level like
 * [PinnedChats]; the drawer reads it and the Swipe actions dialog writes it.
 */
object DrawerSwipePrefs {
    enum class Action { PIN, ARCHIVE, TRASH, NONE }

    /** Off until the user turns a direction on in Swipe actions. */
    data class Config(
        val rightEnabled: Boolean = false,
        val rightAction: Action = Action.PIN,
        val leftEnabled: Boolean = false,
        val leftAction: Action = Action.ARCHIVE
    )

    // v2: the first version defaulted both directions on, so its saved values must not revive them
    private const val KEY = "config_v2"
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private val _config = MutableStateFlow(Config())
    val config: StateFlow<Config> = _config

    /** Loads the saved choice once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("drawer_swipe", Context.MODE_PRIVATE)
        sp = p
        _config.value = parse(p.getString(KEY, null))
    }

    fun setRight(enabled: Boolean, action: Action) =
        update { it.copy(rightEnabled = enabled, rightAction = action) }

    fun setLeft(enabled: Boolean, action: Action) =
        update { it.copy(leftEnabled = enabled, leftAction = action) }

    private fun update(change: (Config) -> Config): Unit = synchronized(lock) {
        val next = change(_config.value)
        if (next == _config.value) return
        _config.value = next
        sp?.edit()?.putString(KEY, serialize(next))?.apply()
    }

    private fun serialize(c: Config): String =
        "${c.rightEnabled}|${c.rightAction.name}|${c.leftEnabled}|${c.leftAction.name}"

    private fun parse(raw: String?): Config {
        if (raw.isNullOrBlank()) return Config()
        val parts = raw.split('|')
        if (parts.size != 4) return Config()
        fun action(s: String): Action = runCatching { Action.valueOf(s) }.getOrDefault(Action.NONE)
        return Config(
            rightEnabled = parts[0].toBooleanStrictOrNull() ?: false,
            rightAction = action(parts[1]),
            leftEnabled = parts[2].toBooleanStrictOrNull() ?: false,
            leftAction = action(parts[3])
        )
    }
}
