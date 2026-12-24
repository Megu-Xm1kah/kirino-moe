package ai.antigem.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Per-chat and per-project theme overrides. Each side (light / dark) is stored separately for an exact theme id;
 * resolution never changes the global theme and never deletes dangling ids.
 */
object ThemeOverrides {
    private const val PREFS = "theme_overrides"
    private const val KEY_CHAT = "chat"
    private const val KEY_PROJECT = "project"
    private const val KEY_LIGHT = "light"
    private const val KEY_DARK = "dark"

    private data class Entry(val lightId: String? = null, val darkId: String? = null) {
        fun forSide(dark: Boolean): String? = (if (dark) darkId else lightId)?.takeIf { it.isNotBlank() }

        fun withSide(dark: Boolean, themeId: String?): Entry =
            if (dark) copy(darkId = themeId) else copy(lightId = themeId)

        val isEmpty: Boolean get() = lightId == null && darkId == null
    }

    private val lock = Any()
    private var prefs: SharedPreferences? = null
    private val _chatOverrides = MutableStateFlow<Map<String, Entry>>(emptyMap())
    private val _projectOverrides = MutableStateFlow<Map<String, Entry>>(emptyMap())

    /** Loads the saved overrides once; safe to call again and before any write. */
    fun init(context: Context) {
        if (prefs != null) return
        synchronized(lock) {
            if (prefs != null) return
            val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val loadedChat = parse(p.getString(KEY_CHAT, null))
            val loadedProject = parse(p.getString(KEY_PROJECT, null))
            // values written before init are newer than what was on disk: keep them on top
            _chatOverrides.value = merge(loadedChat, _chatOverrides.value)
            _projectOverrides.value = merge(loadedProject, _projectOverrides.value)
            prefs = p
            if (_chatOverrides.value != loadedChat || _projectOverrides.value != loadedProject) persistLocked()
        }
    }

    /** Sets (or clears, with a null/blank id) the theme override for chat [id] on the light or dark side. */
    fun setChat(id: String, dark: Boolean, themeId: String?) {
        val key = id.trim()
        if (key.isEmpty()) return
        synchronized(lock) {
            val current = _chatOverrides.value
            val next = updated(current, key, dark, themeId)
            if (next === current) return
            _chatOverrides.value = next
            persistLocked()
        }
    }

    /** Sets (or clears, with a null/blank id) the theme override for project [key] on the light or dark side. */
    fun setProject(key: String, dark: Boolean, themeId: String?) {
        val k = key.trim()
        if (k.isEmpty()) return
        synchronized(lock) {
            val current = _projectOverrides.value
            val next = updated(current, k, dark, themeId)
            if (next === current) return
            _projectOverrides.value = next
            persistLocked()
        }
    }

    /** The stored theme id for chat [id] on one side, or null. Dangling ids are reported as stored. */
    fun chatIdFor(id: String, dark: Boolean): String? {
        val key = id.trim()
        if (key.isEmpty()) return null
        synchronized(lock) { return _chatOverrides.value[key]?.forSide(dark) }
    }

    /** The stored theme id for project [key] on one side, or null. Dangling ids are reported as stored. */
    fun projectIdFor(key: String, dark: Boolean): String? {
        val k = key.trim()
        if (k.isEmpty()) return null
        synchronized(lock) { return _projectOverrides.value[k]?.forSide(dark) }
    }

    /**
     * The theme of this window: chat override, else project override, else [fallback], for the current side.
     * Only an exact [AppTheme.id] with matching darkness is accepted; a missing or wrong-side id is skipped
     * without deleting it.
     */
    @Composable
    fun resolve(scope: ThemeScope, dark: Boolean, fallback: AppTheme): AppTheme {
        val context = LocalContext.current
        remember(context) { init(context) }
        val chatOverrides by _chatOverrides.collectAsStateWithLifecycle()
        val projectOverrides by _projectOverrides.collectAsStateWithLifecycle()
        val chatId = scope.chatId?.trim()?.takeIf { it.isNotEmpty() }
        val projectKey = scope.projectKey?.trim()?.takeIf { it.isNotEmpty() }
        return exactTheme(chatId?.let { chatOverrides[it]?.forSide(dark) }, dark)
            ?: exactTheme(projectKey?.let { projectOverrides[it]?.forSide(dark) }, dark)
            ?: fallback
    }

    /**
     * Moves a chat's override to its confirmed id (draft -> persisted session, Codex adoption, rekey). An existing
     * override under [newId] is kept on each side it already has; the move is a no-op when [oldId] has no override.
     */
    fun remapChat(oldId: String, newId: String): Boolean {
        val from = oldId.trim()
        val to = newId.trim()
        if (from.isEmpty() || to.isEmpty() || from == to) return false
        synchronized(lock) {
            val current = _chatOverrides.value
            val moved = current[from] ?: return false
            val existing = current[to]
            val merged = if (existing == null) moved else Entry(
                lightId = existing.lightId ?: moved.lightId,
                darkId = existing.darkId ?: moved.darkId
            )
            val next = current.toMutableMap()
            next.remove(from)
            next[to] = merged
            _chatOverrides.value = next
            persistLocked()
            return true
        }
    }

    /** Drops a deleted chat's override. */
    fun forgetChat(id: String): Boolean {
        val key = id.trim()
        if (key.isEmpty()) return false
        synchronized(lock) {
            val current = _chatOverrides.value
            if (key !in current) return false
            _chatOverrides.value = current - key
            persistLocked()
            return true
        }
    }

    /** Drops a deleted project's override. */
    fun forgetProject(key: String): Boolean {
        val k = key.trim()
        if (k.isEmpty()) return false
        synchronized(lock) {
            val current = _projectOverrides.value
            if (k !in current) return false
            _projectOverrides.value = current - k
            persistLocked()
            return true
        }
    }

    private fun exactTheme(themeId: String?, dark: Boolean): AppTheme? {
        val wanted = themeId?.trim().orEmpty()
        if (wanted.isEmpty()) return null
        return ThemeManager.all().firstOrNull { it.id == wanted && it.dark == dark }
    }

    private fun updated(map: Map<String, Entry>, key: String, dark: Boolean, themeId: String?): Map<String, Entry> {
        val cleaned = themeId?.trim()?.takeIf { it.isNotEmpty() }
        val old = map[key] ?: Entry()
        val entry = old.withSide(dark, cleaned)
        if (entry == old) return map
        val next = map.toMutableMap()
        if (entry.isEmpty) next.remove(key) else next[key] = entry
        return next
    }

    private fun merge(loaded: Map<String, Entry>, inMemory: Map<String, Entry>): Map<String, Entry> {
        if (inMemory.isEmpty()) return loaded
        val out = loaded.toMutableMap()
        inMemory.forEach { (key, entry) -> out[key] = entry }
        return out
    }

    private fun parse(raw: String?): Map<String, Entry> {
        if (raw.isNullOrBlank()) return emptyMap()
        return runCatching {
            val root = JSONObject(raw)
            val out = LinkedHashMap<String, Entry>()
            root.keys().forEach { key ->
                val k = key.trim()
                if (k.isEmpty()) return@forEach
                val o = root.optJSONObject(key) ?: return@forEach
                val entry = Entry(
                    lightId = o.optString(KEY_LIGHT).trim().takeIf { it.isNotEmpty() },
                    darkId = o.optString(KEY_DARK).trim().takeIf { it.isNotEmpty() }
                )
                if (!entry.isEmpty) out[k] = entry
            }
            out
        }.getOrDefault(emptyMap())
    }

    private fun serialize(map: Map<String, Entry>): String {
        val root = JSONObject()
        map.forEach { (key, entry) ->
            val o = JSONObject()
            entry.lightId?.let { o.put(KEY_LIGHT, it) }
            entry.darkId?.let { o.put(KEY_DARK, it) }
            if (o.length() > 0) root.put(key, o)
        }
        return root.toString()
    }

    private fun persistLocked() {
        val p = prefs ?: return
        p.edit()
            .putString(KEY_CHAT, serialize(_chatOverrides.value))
            .putString(KEY_PROJECT, serialize(_projectOverrides.value))
            .apply()
    }
}
