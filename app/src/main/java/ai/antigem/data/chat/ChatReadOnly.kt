package ai.antigem.data.chat

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Chats an orchestrator marked read-only: while one is open, the user gets a compact viewer strip instead of
 * the composer, until they take it over. App level: only conversation ids are kept (ids are unique across
 * agents), so it works the same for every harness without an agent knowing about it.
 */
object ChatReadOnly {
    private const val PREFS = "chat_read_only"
    private const val KEY = "read_only_ids"
    /** init, reads and the read-modify-write of a change share it, so two callers cannot lose one's update. */
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private val _ids = MutableStateFlow<Set<String>>(emptySet())

    /** The chats currently marked read-only, observed by the chat screen and the chat_mcp tools. */
    val readOnlyIds: StateFlow<Set<String>> = _ids

    /** Loads the saved ids once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp = p
        // getStringSet hands out the prefs' own set: copy it before anyone can see it
        _ids.value = p.getStringSet(KEY, emptySet())?.toSet().orEmpty()
    }

    fun isReadOnly(chatId: String): Boolean = synchronized(lock) { chatId.isNotBlank() && chatId in _ids.value }

    fun setReadOnly(chatId: String, readOnly: Boolean): Unit = synchronized(lock) {
        if (chatId.isBlank()) return
        val next = if (readOnly) _ids.value + chatId else _ids.value - chatId
        if (next == _ids.value) return
        _ids.value = next
        sp?.edit()?.putStringSet(KEY, next)?.apply()
    }

    /** A deleted chat leaves the set (the deletion path calls it). */
    fun forget(chatId: String) = setReadOnly(chatId, false)

    /** The app replaced a temporary chat id with the agent's permanent one: the mark moves with it. */
    fun remap(oldId: String, newId: String): Unit = synchronized(lock) {
        if (oldId.isBlank() || newId.isBlank() || oldId == newId || oldId !in _ids.value) return
        val next = _ids.value - oldId + newId
        _ids.value = next
        sp?.edit()?.putStringSet(KEY, next)?.apply()
    }
}
