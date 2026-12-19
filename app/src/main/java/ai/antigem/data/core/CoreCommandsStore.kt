package ai.antigem.data.core

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonArray
import java.util.UUID

/** Where a saved command runs: the phone's local environment, the Lab, or both. */
enum class CommandScope { PHONE, LAB, BOTH }

/**
 * A command the user saved in the Run tab. [tag] is an optional short category ("sail", "dev", "sync") used by the
 * filter chips; [path] is an optional script file the editor can open.
 */
data class SavedCommand(
    val id: String,
    val label: String,
    val command: String,
    val scope: CommandScope = CommandScope.PHONE,
    val tag: String? = null,
    val path: String? = null
)

/** Limits of a saved command list and of each field. */
internal const val MAX_SAVED_COMMANDS = 100
internal const val MAX_COMMAND_LABEL = 80
internal const val MAX_COMMAND_TEXT = 4000
internal const val MAX_COMMAND_TAG = 24
internal const val MAX_COMMAND_PATH = 500

private val commandsJson = Json {
    ignoreUnknownKeys = true
    isLenient = true
    explicitNulls = false
}

/** The stored shape: plain strings, so one corrupt field skips one entry instead of the whole list. */
@Serializable
private data class SavedCommandJson(
    val id: String = "",
    val label: String = "",
    val command: String = "",
    val scope: String = "",
    val tag: String? = null,
    val path: String? = null
)

/** "phone" / "lab" / "both" (any case) as a [CommandScope]; anything else is the phone's. */
internal fun parseCommandScope(raw: String?): CommandScope =
    when (raw?.trim()?.uppercase()) {
        "LAB" -> CommandScope.LAB
        "BOTH" -> CommandScope.BOTH
        else -> CommandScope.PHONE
    }

/** A tag as shown and filtered: trimmed, lowercase, words joined by "-", letters, digits, "_" and "-". */
internal fun normalizeCommandTag(raw: String?): String? {
    val text = raw?.trim()?.lowercase().orEmpty()
    if (text.isEmpty()) return null
    val clean = buildString {
        var dash = false
        for (c in text) {
            when {
                c.isLetterOrDigit() || c == '_' -> {
                    append(c)
                    dash = false
                }
                (c == '-' || c.isWhitespace()) && isNotEmpty() && !dash -> {
                    append('-')
                    dash = true
                }
            }
        }
    }.trim('-')
    return clean.ifEmpty { null }
}

/**
 * Why [command] cannot be saved, or null when it can: a blank field, or a label, command, tag or path over its limit.
 * Oversized values are refused, never cut down (cutting a command or a path changes what it means).
 */
internal fun validateCommand(command: SavedCommand): String? {
    val label = command.label.trim()
    val text = command.command.trim()
    val tag = normalizeCommandTag(command.tag).orEmpty()
    val path = command.path?.trim().orEmpty()
    return when {
        label.isBlank() -> "A label is required."
        text.isBlank() -> "A command is required."
        label.length > MAX_COMMAND_LABEL -> "The label is too long (max $MAX_COMMAND_LABEL characters)."
        text.length > MAX_COMMAND_TEXT -> "The command is too long (max $MAX_COMMAND_TEXT characters)."
        tag.length > MAX_COMMAND_TAG -> "The tag is too long (max $MAX_COMMAND_TAG characters)."
        path.length > MAX_COMMAND_PATH -> "The script path is too long (max $MAX_COMMAND_PATH characters)."
        else -> null
    }
}

/**
 * [command] cleaned for storage: trimmed fields and a normalized tag, when [validateCommand] accepts it. With [newId]
 * a blank id becomes a new UUID; without it (decoding) a blank id is a corrupt entry and gives null.
 */
internal fun sanitizeCommand(command: SavedCommand, newId: Boolean = false): SavedCommand? {
    if (validateCommand(command) != null) return null
    val id = command.id.trim().ifBlank { if (newId) UUID.randomUUID().toString() else return null }
    val path = command.path?.trim()?.takeIf { it.isNotEmpty() }
    return SavedCommand(id, command.label.trim(), command.command.trim(), command.scope, normalizeCommandTag(command.tag), path)
}

/** The saved commands as a compact JSON array. */
internal fun encodeCommands(commands: List<SavedCommand>): String =
    commandsJson.encodeToString(
        commands.map { SavedCommandJson(it.id, it.label, it.command, it.scope.name, it.tag, it.path) }
    )

/**
 * The commands in [raw] (JSON): corrupt entries (blank id, label or command, wrong shapes) are skipped, tags and
 * scopes normalized, duplicates by id dropped (the first wins) and at most [MAX_SAVED_COMMANDS] kept.
 */
internal fun decodeCommands(raw: String?): List<SavedCommand> {
    if (raw.isNullOrBlank()) return emptyList()
    val entries = runCatching { commandsJson.parseToJsonElement(raw).jsonArray }.getOrNull() ?: return emptyList()
    return entries.asSequence()
        // one bad element (a string, a wrong field type) skips that entry, not the whole list
        .mapNotNull { element ->
            val e = runCatching { commandsJson.decodeFromJsonElement<SavedCommandJson>(element) }.getOrNull()
                ?: return@mapNotNull null
            sanitizeCommand(SavedCommand(e.id, e.label, e.command, parseCommandScope(e.scope), e.tag, e.path))
        }
        .distinctBy { it.id }
        .take(MAX_SAVED_COMMANDS)
        .toList()
}

/**
 * The user's saved commands, kept as JSON in SharedPreferences and published as a [StateFlow], like
 * [CorePinnedStore]: every change is a read-modify-write under one lock, so two callers cannot lose each other's
 * update. Entries are validated and capped by [sanitizeCommand].
 */
object CoreCommandsStore {
    private const val PREFS = "core_commands"
    private const val KEY_COMMANDS = "commands"
    private val lock = Any()
    private var sp: SharedPreferences? = null

    private val _commands = MutableStateFlow<List<SavedCommand>>(emptyList())
    val commands: StateFlow<List<SavedCommand>> = _commands.asStateFlow()

    /** Loads the saved commands once; safe to call again. */
    fun init(context: Context) {
        synchronized(lock) {
            if (sp != null) return
            val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            sp = prefs
            _commands.value = decodeCommands(prefs.getString(KEY_COMMANDS, null))
        }
    }

    /** Reads the list from disk again; no-op before [init]. */
    fun reload() = synchronized(lock) {
        _commands.value = decodeCommands(sp?.getString(KEY_COMMANDS, null))
    }

    fun find(id: String): SavedCommand? =
        synchronized(lock) { _commands.value.firstOrNull { it.id == id } }

    /** Inserts [command], or replaces the entry with its id. Null when invalid or the list is full. */
    fun save(context: Context, command: SavedCommand): SavedCommand? = synchronized(lock) {
        init(context)
        val clean = sanitizeCommand(command, newId = true) ?: return null
        val current = _commands.value
        val index = current.indexOfFirst { it.id == clean.id }
        val next = when {
            index >= 0 -> current.toMutableList().also { it[index] = clean }
            current.size < MAX_SAVED_COMMANDS -> current + clean
            else -> return null
        }
        publish(next)
        clean
    }

    /** Removes the command with [id]; true when it was there. */
    fun delete(context: Context, id: String): Boolean = synchronized(lock) {
        init(context)
        val next = _commands.value.filterNot { it.id == id }
        if (next.size == _commands.value.size) return false
        publish(next)
        true
    }

    private fun publish(list: List<SavedCommand>) {
        _commands.value = list
        sp?.edit()?.putString(KEY_COMMANDS, encodeCommands(list))?.apply()
    }
}
