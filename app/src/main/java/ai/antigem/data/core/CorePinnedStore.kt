package ai.antigem.data.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** A file or folder the user pinned in the Core panel, with its own label. Identity is (scope, path). */
data class CorePin(
    val path: String,
    val label: String,
    val kind: CoreEntryKind,
    val scope: CoreScope
)

/**
 * The user's Core pins, kept as JSON in SharedPreferences and published as a [StateFlow]. Every change is a
 * read-modify-write under one lock, so two callers cannot lose each other's update.
 */
object CorePinnedStore {
    private const val PREFS = "core_pins"
    private const val KEY_PINS = "pins"
    private val lock = Any()
    private var sp: SharedPreferences? = null

    private val _pins = MutableStateFlow<List<CorePin>>(emptyList())
    val pins: StateFlow<List<CorePin>> = _pins.asStateFlow()

    /** Loads the saved pins once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp = prefs
        _pins.value = load(prefs.getString(KEY_PINS, null))
    }

    /**
     * Pins [path] with [label] (default: its last path segment). Returns the new pin, or null when the path is blank
     * or already pinned on that scope (duplicate detection).
     */
    fun add(path: String, label: String, kind: CoreEntryKind, scope: CoreScope): CorePin? = synchronized(lock) {
        val clean = normalize(path)
        if (clean.isBlank()) return null
        if (_pins.value.any { it.scope == scope && it.path == clean }) return null
        val pin = CorePin(clean, label.trim().ifBlank { defaultLabel(clean) }, kind, scope)
        publish(_pins.value + pin)
        pin
    }

    /** Changes a pin's label; blank labels and unknown pins are ignored. */
    fun rename(path: String, label: String, scope: CoreScope): Unit = synchronized(lock) {
        val clean = normalize(path)
        val text = label.trim()
        if (text.isBlank() || _pins.value.none { it.scope == scope && it.path == clean }) return
        publish(_pins.value.map { if (it.scope == scope && it.path == clean) it.copy(label = text) else it })
    }

    fun remove(path: String, scope: CoreScope): Unit = synchronized(lock) {
        val clean = normalize(path)
        if (_pins.value.none { it.scope == scope && it.path == clean }) return
        publish(_pins.value.filterNot { it.scope == scope && it.path == clean })
    }

    fun isPinned(path: String, scope: CoreScope): Boolean {
        val clean = normalize(path)
        return synchronized(lock) { _pins.value.any { it.scope == scope && it.path == clean } }
    }

    fun find(path: String, scope: CoreScope): CorePin? {
        val clean = normalize(path)
        return synchronized(lock) { _pins.value.firstOrNull { it.scope == scope && it.path == clean } }
    }

    // ---------------------------------------------------------------- storage

    private fun publish(list: List<CorePin>) {
        _pins.value = list
        sp?.edit()?.putString(KEY_PINS, save(list))?.apply()
    }

    private fun save(list: List<CorePin>): String {
        val array = JSONArray()
        list.forEach { pin ->
            array.put(
                JSONObject()
                    .put("path", pin.path)
                    .put("label", pin.label)
                    .put("kind", pin.kind.name)
                    .put("scope", pin.scope.name)
            )
        }
        return array.toString()
    }

    private fun load(raw: String?): List<CorePin> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val path = normalize(o.optString("path"))
            if (path.isBlank()) return@mapNotNull null
            val scope = runCatching { CoreScope.valueOf(o.optString("scope")) }.getOrDefault(CoreScope.PHONE)
            val kind = runCatching { CoreEntryKind.valueOf(o.optString("kind")) }.getOrDefault(CoreEntryKind.FILE)
            CorePin(path, o.optString("label").ifBlank { defaultLabel(path) }, kind, scope)
        }.distinctBy { it.scope to it.path }
    }

    private fun normalize(path: String): String {
        val trimmed = path.trim()
        return if (trimmed.length > 1) trimmed.trimEnd('/') else trimmed
    }

    private fun defaultLabel(path: String): String =
        path.trimEnd('/').substringAfterLast('/').ifBlank { path }
}
