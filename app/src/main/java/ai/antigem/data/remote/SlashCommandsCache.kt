package ai.antigem.data.remote

import android.util.Log
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.data.remote.services.AgyChatService
import ai.antigem.data.remote.services.AgyProjectService
import exa.language_server_pb.SlashCommandInfo
import exa.language_server_pb.SlashCommandType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ai.antigem.i18n.L

data class SlashCommandItem(
    val name: String,
    val command: String,
    val description: String,
    val type: String = "skill", // "skill" or "command"
    val pluginName: String? = null,
    val path: String = "",
    /** What the command expects after its name (Claude's `argumentHint`); blank = it runs as is. */
    val argumentHint: String = ""
)

/**
 * Antigravity's "/" menu: the commands and skills the hub lists for the open chat (GetSlashCommands, the list the agy
 * CLI shows), plus `/context`, which the app answers itself. A sent message that starts with one of the hub's commands
 * goes out as its scope item ([leadingCommands]): the hub runs a command only that way, never from plain text.
 */
object SlashCommandsCache {
    private const val TAG = "SlashCommandsCache"
    private val mutex = Mutex()

    /** What the list is read for: the open chat ([cascadeId] blank while the hub doesn't have it yet), its folder, its model. */
    data class Request(val cascadeId: String, val workspaceUri: String, val modelEnum: String)

    /** Set by the Antigravity backend: the request for the chat on screen (null: no Antigravity chat to ask for). */
    @Volatile
    var requestProvider: (() -> Request?)? = null

    /** `/context` (Antigravity): the app's context window dialog. */
    const val APP_CONTEXT = "context"
    /** Antigravity's own `/compact`: summarizes the chat now (alone), or first and then answers the text after it. */
    const val COMPACT = "compact"

    // the hub's commands by lowercase name, as the hub described them (a sent command carries its info back)
    @Volatile
    private var infos: Map<String, SlashCommandInfo> = emptyMap()
    @Volatile
    private var loadedFor: Request? = null
    @Volatile
    private var loaded = false
    @Volatile
    private var localLoadedKey: String? = null

    private val appItems
        get() = listOf(SlashCommandItem(APP_CONTEXT, "/$APP_CONTEXT", L.remote.slashCommandsCache.contextWindowUsageWhatFills, "app"))

    private val _commands = MutableStateFlow(appItems)
    /** Antigravity's "/" menu; updated by every read. */
    val commands: StateFlow<List<SlashCommandItem>> = _commands

    /**
     * The menu for the chat on screen. Read again when the chat (or its folder or model) changed, or with [forceRefresh].
     * A failed read keeps the last list; with none yet it falls back to the skills (GetAllSkills), and commands are then
     * sent as typed.
     */
    @Suppress("UNUSED_PARAMETER")
    suspend fun getCommands(
        hubUrl: String = AuthPreferences.currentHubUrl,
        forceRefresh: Boolean = false
    ): List<SlashCommandItem> {
        if (!ai.antigem.data.agent.agy.AgyHubFeatures.available) {
            val ws = requestProvider?.invoke()?.workspaceUri.orEmpty()
            val localAvailable = ai.antigem.data.agent.agy.AgyLocalSkillsStore.isLocalHostAvailable()
            val cacheKey = "${if (localAvailable) "local" else "remote"}|$ws"
            if (!forceRefresh && localLoadedKey == cacheKey) return _commands.value
            return mutex.withLock {
                if (!forceRefresh && localLoadedKey == cacheKey) return@withLock _commands.value
                val localSkills = if (localAvailable) {
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        ai.antigem.data.agent.agy.AgyLocalSkillsStore.discoverSkills(scope = "ALL", workspacePath = ws)
                    }
                } else emptyList()
                val items = buildList {
                    addAll(appItems)
                    val seen = mutableSetOf(APP_CONTEXT)
                    for (s in localSkills) {
                        if (seen.add(s.name.lowercase())) {
                            add(
                                SlashCommandItem(
                                    name = s.name,
                                    command = "/${s.name}",
                                    description = s.description.trim().lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty(),
                                    type = "skill",
                                    pluginName = s.pluginName,
                                    path = s.path
                                )
                            )
                        }
                    }
                }.sortedBy { it.name.lowercase() }
                localLoadedKey = cacheKey
                _commands.value = items
                items
            }
        }
        val request = requestProvider?.invoke()
        if (!forceRefresh && loaded && request == loadedFor) return _commands.value
        return mutex.withLock {
            if (!forceRefresh && loaded && request == loadedFor) return@withLock _commands.value
            // a new chat needs the model; a chat the hub has answers for its own setup
            val defs = request?.takeIf { it.cascadeId.isNotBlank() || it.modelEnum.isNotBlank() }?.let { r ->
                AgyChatService.instance.getSlashCommands(r.cascadeId, r.workspaceUri, r.modelEnum)
                    .onFailure { Log.w(TAG, "GetSlashCommands failed: ${it.message}") }
                    .getOrNull()
            }
            if (defs != null) {
                val byName = LinkedHashMap<String, SlashCommandInfo>()
                val items = mutableListOf<SlashCommandItem>()
                for (d in defs) {
                    val info = d.info ?: continue
                    val name = info.name.trim().takeIf { it.isNotEmpty() } ?: continue
                    if (byName.putIfAbsent(name.lowercase(), info) != null) continue
                    items += SlashCommandItem(
                        name = name,
                        command = "/$name",
                        description = d.description.trim().lines().firstOrNull { it.isNotBlank() }?.trim() ?: d.title,
                        type = if (info.type == SlashCommandType.SLASH_COMMAND_TYPE_SKILL) "skill" else "command",
                        pluginName = info.plugin?.let { p -> p.display_name.ifBlank { p.name } }?.takeIf { it.isNotBlank() },
                        path = info.definition_path,
                        argumentHint = d.arguments.joinToString(" ") { a -> if (a.required) "<${a.name}>" else "[${a.name}]" }
                    )
                }
                if (APP_CONTEXT !in byName) items += appItems
                infos = byName
                loaded = true
                loadedFor = request
                _commands.value = items.sortedBy { it.name.lowercase() }
            } else if (!loaded) {
                val skills = runCatching { AgyProjectService.instance.fetchAllSkills(AuthPreferences.currentHubUrl).getOrNull() }
                    .getOrNull().orEmpty()
                val seen = mutableSetOf<String>()
                val items = skills.filter { seen.add(it.name.lowercase()) }.map { s ->
                    SlashCommandItem(
                        name = s.name,
                        command = "/${s.name}",
                        description = s.description.trim().lines().firstOrNull { it.isNotBlank() } ?: s.description.trim(),
                        type = "skill",
                        pluginName = s.pluginName,
                        path = s.path
                    )
                }
                _commands.value = (items + appItems).sortedBy { it.name.lowercase() }
            }
            _commands.value
        }
    }

    /** Asks the hub again (skills or plugins were added or removed, or the "/" menu opened). */
    suspend fun refresh(hubUrl: String = AuthPreferences.currentHubUrl): List<SlashCommandItem> = getCommands(hubUrl, forceRefresh = true)

    /** The hub listed [name] as a command or skill of the chat on screen. */
    fun isHubCommand(name: String): Boolean = name.lowercase() in infos

    /**
     * The hub's commands at the start of [text] and the text after them (`/plan /grill-me fix it` → plan, grill-me and
     * "fix it"), the way the agy CLI reads a prompt. Only names the hub listed count, so anything else stays text.
     * Null when [text] starts with none.
     */
    fun leadingCommands(text: String): Pair<List<SlashCommandInfo>, String>? {
        var rest = text.trimStart()
        val found = mutableListOf<SlashCommandInfo>()
        while (rest.startsWith("/")) {
            val match = LEADING.find(rest) ?: break
            val info = infos[match.groupValues[1].lowercase()] ?: break
            found += info
            rest = rest.substring(match.range.last + 1).trimStart()
        }
        return if (found.isEmpty()) null else found to rest
    }

    /** The names of the commands at the start of [text] (see [leadingCommands]); empty when there are none. */
    fun leadingCommandNames(text: String): List<String> = leadingCommands(text)?.first?.map { it.name.lowercase() }.orEmpty()

    private val LEADING = Regex("^/([A-Za-z0-9][A-Za-z0-9_.:-]*)(?=\\s|$)")
}
