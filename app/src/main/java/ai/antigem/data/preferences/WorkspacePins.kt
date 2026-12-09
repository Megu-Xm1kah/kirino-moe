package ai.antigem.data.preferences

import android.content.Context
import java.io.File

/** Pinned workspace roots and hidden folders for Select Workspace. */
object WorkspacePins {
    private const val PREFS = "workspace_pins"
    private const val KEY_PINS = "pins"
    private const val KEY_HIDDEN = "hidden"

    fun parent(context: Context): File = File(context.filesDir, "home/projects")

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun pins(context: Context): List<String> =
        prefs(context).getStringSet(KEY_PINS, emptySet()).orEmpty().sorted()

    fun isPinned(context: Context, path: String): Boolean =
        pins(context).any { it == path }

    fun pin(context: Context, path: String) {
        val prefs = prefs(context)
        prefs.edit()
            .putStringSet(KEY_PINS, pins(context).toSet() + path)
            .putStringSet(KEY_HIDDEN, prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty() - path)
            .apply()
    }

    fun unpin(context: Context, path: String) {
        prefs(context).edit().putStringSet(KEY_PINS, pins(context).toSet() - path).apply()
    }

    fun hide(context: Context, path: String) {
        val prefs = prefs(context)
        prefs.edit()
            .putStringSet(KEY_PINS, pins(context).toSet() - path)
            .putStringSet(KEY_HIDDEN, prefs.getStringSet(KEY_HIDDEN, emptySet()).orEmpty() + path)
            .apply()
    }

    fun label(context: Context, path: String): String {
        val homePath = File(context.filesDir, "home").absolutePath
        return if (path.startsWith("$homePath/")) "~/" + path.removePrefix("$homePath/") else path
    }

    /** The selected root followed by its visible direct children. */
    fun folders(context: Context, path: String): List<Pair<String, String>> {
        val hidden = prefs(context).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()
        val root = File(path)
        val children = root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && it.absolutePath !in hidden }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        return (listOf(root) + children).map { label(context, it.absolutePath) to it.absolutePath }
    }
}
