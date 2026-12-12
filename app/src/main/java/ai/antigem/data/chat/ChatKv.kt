package ai.antigem.data.chat

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONObject

/**
 * The tree-scoped blackboard behind chat_kv: one JSON object per root chat, kept in SharedPreferences so a
 * handoff survives the app being restarted. A caller may name any chat in the tree; ChatMcp resolves it to
 * the tree's root first, and this store only ever sees root ids.
 */
object ChatKv {
    private const val PREFS = "chat_kv"
    private const val PREFIX = "root:"
    const val MAX_KEYS = 200
    const val MAX_KEY_CHARS = 120
    const val MAX_VALUE_CHARS = 32_000

    private var sp: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        sp ?: context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { sp = it }

    private fun entries(context: Context, root: String): JSONObject {
        val raw = prefs(context).getString(PREFIX + root, null) ?: return JSONObject()
        return runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
    }

    private fun save(context: Context, root: String, entries: JSONObject) {
        prefs(context).edit().putString(PREFIX + root, entries.toString()).apply()
    }

    /** The key check every op shares: blank or oversized keys are refused before the store is touched. */
    fun keyProblem(key: String): String? = when {
        key.isBlank() -> "Pass key: the entry's name."
        key.length > MAX_KEY_CHARS -> "That key is ${key.length} characters; the limit is $MAX_KEY_CHARS."
        else -> null
    }

    @Synchronized
    fun get(context: Context, root: String, key: String): String? {
        val all = entries(context, root)
        return if (all.has(key)) all.optString(key) else null
    }

    /** Stores [value]; returns why it was refused, or null when it was kept. */
    @Synchronized
    fun set(context: Context, root: String, key: String, value: String): String? {
        val all = entries(context, root)
        if (!all.has(key) && all.length() >= MAX_KEYS) {
            return "This tree's blackboard already holds ${all.length()} entries; the limit is $MAX_KEYS."
        }
        if (value.length > MAX_VALUE_CHARS) {
            return "That value is ${value.length} characters; the limit is $MAX_VALUE_CHARS."
        }
        all.put(key, value)
        save(context, root, all)
        return null
    }

    @Synchronized
    fun delete(context: Context, root: String, key: String): Boolean {
        val all = entries(context, root)
        if (!all.has(key)) return false
        all.remove(key)
        save(context, root, all)
        return true
    }

    @Synchronized
    fun list(context: Context, root: String): List<String> =
        entries(context, root).keys().asSequence().sorted().toList()
}
