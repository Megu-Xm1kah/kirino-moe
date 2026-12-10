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

    /**
     * Called by the Team core whenever its sessions change: [team] every member chat, [userDms] the DMs the user opened,
     * [showAllInList] Settings → Teams → "Show team chats in the chat list" (listing only; alerts stay quiet).
     */
    fun set(team: Set<String>, userDms: Set<String>, showAllInList: Boolean = false) {
        quiet = team - userDms
        _team.value = team
        // every member chat lives in the Teams drawer now; the chat list only gets them when the setting asks
        _hiddenFromList.value = if (showAllInList) emptySet() else team
    }
}
