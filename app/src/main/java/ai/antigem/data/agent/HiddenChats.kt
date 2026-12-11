package ai.antigem.data.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Agent chats that belong to Teams (docs/teams/06-notifications.md § Step 1). Every native chat a team member works in
 * is a [team] chat: the generic chat alerts, the completion buzz and the pet never react to it (Teams has its own
 * attention rules). They are also kept out of the chat list: the Teams drawer lists them, and Settings → Teams can
 * show them all in the list instead.
 */
object HiddenChats {
    private val _team = MutableStateFlow<Set<String>>(emptySet())
    private val _hiddenFromList = MutableStateFlow<Set<String>>(emptySet())

    /** Every native chat id of a team member's session. */
    val team: StateFlow<Set<String>> = _team.asStateFlow()

    /** Team chats that are not shown in the chat list (all of them, unless the setting shows them). */
    val hiddenFromList: StateFlow<Set<String>> = _hiddenFromList.asStateFlow()

    fun isTeam(id: String?): Boolean = id != null && id in _team.value

    /**
     * A team chat the generic alerts, buzz and pet must ignore: every member-made one. DMs the user opened notify like
     * normal chats (one alert per chat, none while on screen: the DM rule of docs/teams/06-notifications.md).
     */
    fun isQuiet(id: String?): Boolean = id != null && id in quiet

    @Volatile
    private var quiet: Set<String> = emptySet()

    private val recovered = mutableSetOf<String>()
    private var showInList = false

    /** Older Codex versions could create a second thread while reopening a team seat. */
    @Synchronized
    fun recognizeCodexThread(id: String, preview: String?) {
        if (preview == null || id in _team.value || !preview.startsWith("<antigem-expansion command=\"\">\n")) return
        val body = preview.substringAfter('\n')
        val header = body.lineSequence().first()
        val room = header.startsWith("You are in a group chat \"") || header.startsWith("You are in your team's chat \"") ||
            header.startsWith("You are in a side chat between colleagues (the user can read it) \"")
        val complete = body.contains("\n\nWrite only your message for this chat:") &&
            body.contains("\n\nYour turn in \"") && body.trimEnd().endsWith("</antigem-expansion>")
        if (!(room && header.contains("\" with: ") || complete)) return
        recovered.add(id)
        quiet = quiet + id
        _team.value += id
        if (!showInList) _hiddenFromList.value += id
    }

    /**
     * Called by the Team core whenever its sessions change: [team] every member chat, [userDms] the DMs the user opened,
     * [showAllInList] Settings → Teams → "Show team chats in the chat list" (listing only; alerts stay quiet).
     */
    @Synchronized
    fun set(team: Set<String>, userDms: Set<String>, showAllInList: Boolean = false) {
        showInList = showAllInList
        val owned = team + recovered
        quiet = owned - userDms
        _team.value = owned
        // every member chat lives in the Teams drawer now; the chat list only gets them when the setting asks
        _hiddenFromList.value = if (showAllInList) emptySet() else owned
    }
}
