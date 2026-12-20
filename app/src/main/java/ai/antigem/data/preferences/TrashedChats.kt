package ai.antigem.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Chats moved to the Trash. App level like [PinnedChats]: ids are unique across agents, so one trash
 * serves every harness. The agent keeps the chat's data until the entry is purged, so a restore is
 * just dropping the id.
 *
 * Only the root of a deleted tree is stored. The sidebar hides the root's descendants with it
 * (the ancestor walk follows the same parent edges as the tree), and deleting a tree for real
 * deletes every chat in it, since not every agent cascades.
 */
object TrashedChats {
    data class Entry(
        val id: String,
        val title: String,
        val agent: String,
        val deletedAt: Long
    )

    /** How long a chat stays recoverable. */
    const val KEEP_MS = 7L * 24 * 3600 * 1000

    private const val KEY = "entries"
    private val lock = Any()
    private var sp: SharedPreferences? = null
    private val _entries = MutableStateFlow<List<Entry>>(emptyList())
    val entries: StateFlow<List<Entry>> = _entries

    /** Loads the saved entries once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("trashed_chats", Context.MODE_PRIVATE)
        sp = p
        _entries.value = parse(p.getString(KEY, null))
    }

    /** Adds (or refreshes) entries. Newest deletion first. */
    fun trash(entries: List<Entry>): Unit = synchronized(lock) {
        if (entries.isEmpty()) return
        val byId = _entries.value.associateBy { it.id }.toMutableMap()
        entries.forEach { byId[it.id] = it }
        save(byId.values.toList())
    }

    fun remove(ids: Set<String>): Unit = synchronized(lock) {
        if (ids.isEmpty()) return
        save(_entries.value.filterNot { it.id in ids })
    }

    /** Entries past [KEEP_MS]: the caller deletes their data, then calls [remove]. */
    fun expired(now: Long = System.currentTimeMillis()): List<Entry> =
        _entries.value.filter { now - it.deletedAt >= KEEP_MS }

    private fun save(list: List<Entry>) {
        _entries.value = list.sortedByDescending { it.deletedAt }
        sp?.edit()?.putString(KEY, serialize(_entries.value))?.apply()
    }

    private fun serialize(list: List<Entry>): String {
        val arr = JSONArray()
        list.forEach { e ->
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("title", e.title)
                put("agent", e.agent)
                put("at", e.deletedAt)
            })
        }
        return arr.toString()
    }

    private fun parse(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                Entry(
                    id = id,
                    title = o.optString("title"),
                    agent = o.optString("agent"),
                    deletedAt = o.optLong("at")
                )
            }
        }.getOrDefault(emptyList())
    }
}
