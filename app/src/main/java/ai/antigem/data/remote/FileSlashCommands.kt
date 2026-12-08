package ai.antigem.data.remote

import android.content.Context
import android.util.Log
import androidx.compose.runtime.mutableStateListOf
import ai.antigem.data.local.LocalEnvironmentManager
import java.io.File

/**
 * Slash commands as files: `~/.antigem/commands/<name>.md`, one command per file, so they can be written or
 * changed from the terminal, the editor or a chat and show up the next time the "/" menu opens (no restart).
 *
 * The file is the same text Settings → Slash Commands edits:
 *
 * ```
 * ---
 * description: What the command does
 * plugin: optional-plugin-id
 * skill: optional-skill-name
 * ---
 * What the command sends instead of /name. $ARGUMENTS is what the user typed after the name.
 * ```
 *
 * Without the front matter the first line is the description and the rest is the expansion.
 */
object FileSlashCommands {
    private const val TAG = "FileSlashCommands"
    private const val DIR = ".antigem/commands"

    /** The commands on disk, reloaded by [reload]; a file wins over the same name in the preferences. */
    val commands = mutableStateListOf<CustomSlashCommand>()

    private var appContext: Context? = null
    private var lastLoadedAt = 0L

    fun init(context: Context) {
        appContext = context.applicationContext
        reload(force = true)
    }

    private fun dir(): File? {
        val context = appContext ?: return null
        return File(LocalEnvironmentManager.getHomeDir(context), DIR)
    }

    /** Re-reads the folder. Cheap (a handful of small files), called every time the "/" menu opens. */
    fun reload(force: Boolean = false) {
        if (!force && System.currentTimeMillis() - lastLoadedAt < 1_000) return
        lastLoadedAt = System.currentTimeMillis()
        val dir = dir() ?: return
        val files = dir.listFiles { f -> f.isFile && f.name.endsWith(".md", ignoreCase = true) } ?: return
        val loaded = files.sortedBy { it.name.lowercase() }.mapNotNull { read(it) }
        if (loaded.map { it.name.lowercase() } != commands.map { it.name.lowercase() } ||
            loaded != commands.toList()
        ) {
            commands.clear()
            commands.addAll(loaded)
        }
    }

    private fun read(file: File): CustomSlashCommand? {
        val name = file.nameWithoutExtension
        if (!CustomSlashCommands.NAME.matches(name)) return null
        val text = runCatching { file.readText() }.getOrElse {
            Log.w(TAG, "read ${file.name} failed: ${it.message}")
            return null
        }
        var description = ""
        var pluginId = ""
        var skill = ""
        var body = text.trim()
        if (text.startsWith("---")) {
            val end = text.indexOf("\n---", startIndex = 3)
            if (end > 0) {
                for (line in text.substring(3, end).lines()) {
                    val i = line.indexOf(':')
                    if (i <= 0) continue
                    val key = line.substring(0, i).trim().lowercase()
                    val value = line.substring(i + 1).trim()
                    when (key) {
                        "description" -> description = value
                        "plugin" -> pluginId = value
                        "skill" -> skill = value
                    }
                }
                body = text.substring(end + 4).trim()
            }
        } else {
            val first = body.lineSequence().firstOrNull().orEmpty().trim()
            description = first
            body = body.removePrefix(first).trim()
        }
        if (body.isBlank() && pluginId.isBlank()) return null
        return CustomSlashCommand(name, description, body, pluginId, skill)
    }

    /** Writes the command as a file (Settings → Slash Commands saves both). */
    fun write(command: CustomSlashCommand) {
        val dir = dir() ?: return
        runCatching {
            dir.mkdirs()
            val text = buildString {
                appendLine("---")
                if (command.description.isNotBlank()) appendLine("description: ${command.description}")
                if (command.pluginId.isNotBlank()) appendLine("plugin: ${command.pluginId}")
                if (command.skill.isNotBlank()) appendLine("skill: ${command.skill}")
                appendLine("---")
                appendLine(command.expansion)
            }
            File(dir, "${command.name}.md").writeText(text)
            reload(force = true)
        }.onFailure { Log.w(TAG, "write ${command.name} failed: ${it.message}") }
    }

    fun delete(name: String) {
        val dir = dir() ?: return
        runCatching {
            File(dir, "$name.md").delete()
            reload(force = true)
        }.onFailure { Log.w(TAG, "delete $name failed: ${it.message}") }
    }

    /** The first start after this feature: the commands already in the preferences become files, once each. */
    fun syncFromPrefs(list: List<CustomSlashCommand>) {
        val dir = dir() ?: return
        if (dir.exists() && dir.listFiles { f -> f.isFile && f.name.endsWith(".md") }?.isNotEmpty() == true) return
        list.forEach { write(it) }
    }
}
