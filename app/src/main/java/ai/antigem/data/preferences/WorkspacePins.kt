package ai.antigem.data.preferences

import android.content.Context
import java.io.File

/**
 * Select Workspace's pills: `~/projects` and its folders, plus the folders the user pinned with +.
 *
 * Pins work on the folders under `~/projects` (and on any folder picked with +): the parent itself is always
 * there and cannot be pinned or removed. Names read `~/projects` and `~/projects/kirino`.
 */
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

    /** `~/projects` itself, then the pinned folders, then the rest of its folders, by name. */
    fun list(context: Context): List<Pair<String, String>> {
        val parent = parent(context)
        val home = File(context.filesDir, "home")
        fun short(f: File): String {
            val homePath = home.absolutePath
            return if (f.absolutePath.startsWith("$homePath/")) "~/" + f.absolutePath.removePrefix("$homePath/")
            else f.absolutePath
        }
        fun item(f: File) = short(f) to f.absolutePath
        val hidden = prefs(context).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()
        val pinned = pins(context)
        val children = parent.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(".") && it.absolutePath !in hidden }
            ?.sortedBy { it.name.lowercase() }
            .orEmpty()
        val outside = pinned.map { File(it) }
            .filter { f -> f.isDirectory && f.absolutePath != parent.absolutePath && children.none { it.absolutePath == f.absolutePath } }
        val ordered = children.sortedBy { f ->
            when {
                f.absolutePath in pinned -> 0
                else -> 1
            }
        }
        return buildList {
            if (parent.isDirectory) add(item(parent))
            outside.forEach { add(item(it)) }
            ordered.forEach { add(item(it)) }
        }
    }
}
