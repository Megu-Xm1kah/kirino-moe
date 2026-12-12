package ai.antigem.data.preferences

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Which chat started which other chat across harnesses (a chat summoned from another agent).
 * App level and display only: only the conversation ids are kept here (ids are unique across
 * agents), so the sidebar can nest a cross-harness child under its summoning chat without
 * changing any agent's session data. Promoting it to a real parent later is a copy of this map.
 */
object SummonedChatLinks {
    // v2: the first key held guessed parents (the chat on screen), so it is dropped instead of migrated
    private const val KEY = "links_v2"
    // one-time: the repair pass (SummonedChatRepair) matched old edges exactly, so it need not run again
    private const val REPAIRED = "repaired_v1"
    private var sp: SharedPreferences? = null
    private val _links = MutableStateFlow<Map<String, String>>(emptyMap())

    /** child conversation id -> parent (summoning) conversation id. */
    val links: StateFlow<Map<String, String>> = _links

    /** Loads the saved links once; safe to call again. */
    fun init(context: Context) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences("summoned_chats", Context.MODE_PRIVATE)
        sp = p
        _links.value = p.getStringSet(KEY, emptySet()).orEmpty().mapNotNull { line ->
            val child = line.substringBefore('=', "").trim()
            val parent = line.substringAfter('=', "").trim()
            if (child.isNotBlank() && parent.isNotBlank() && child != parent) child to parent else null
        }.toMap()
    }

    /** Records that [parentId] started [childId]. */
    fun link(parentId: String, childId: String) {
        if (parentId.isBlank() || childId.isBlank() || parentId == childId) return
        if (_links.value[childId] == parentId) return
        val next = _links.value + (childId to parentId)
        _links.value = next
        save(next)
    }

    /** Drops the edge above [childId]: it shows as a root again. */
    fun unlink(childId: String) {
        if (childId.isBlank()) return
        val next = _links.value - childId
        if (next == _links.value) return
        _links.value = next
        save(next)
    }

    /** A deleted chat takes its edge with it: as a child, and as a parent (its children become roots). */
    fun forget(id: String) {
        if (id.isBlank()) return
        val next = _links.value.filterKeys { it != id }.filterValues { it != id }
        if (next == _links.value) return
        _links.value = next
        save(next)
    }

    /** True until the one-time repair pass has run on this install. */
    fun needsRepair(): Boolean = sp?.getBoolean(REPAIRED, false) != true

    fun markRepaired() {
        sp?.edit()?.putBoolean(REPAIRED, true)?.apply()
    }

    private fun save(links: Map<String, String>) {
        sp?.edit()?.putStringSet(KEY, links.map { (child, parent) -> "$child=$parent" }.toSet())?.apply()
    }
}
