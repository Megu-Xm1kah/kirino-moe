package ai.antigem.data.agent

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Agent chats that are isolated from the main chat list and/or generic chat alerts:
 * - Teams chats (docs/teams/06-notifications.md § Step 1): every native chat a team member works in
 *   is a [team] chat. Kept out of the chat list unless Settings → Teams enables showing them.
 * - Companion chats (AGY, OpenCode, Codex): always hidden from the main chat list and always quiet
 *   (no completion banners or generic alerts), regardless of Teams' list visibility setting.
 */
object HiddenChats {
    private val _team = MutableStateFlow<Set<String>>(emptySet())
    private val _hiddenFromList = MutableStateFlow<Set<String>>(emptySet())

    /** Every native chat id of a team member's session. */
    val team: StateFlow<Set<String>> = _team.asStateFlow()

    /** Chats not shown in the main chat list (companion chats always, plus team chats unless shown). */
    val hiddenFromList: StateFlow<Set<String>> = _hiddenFromList.asStateFlow()

    fun isTeam(id: String?): Boolean = id != null && id in _team.value

    /** True for native backend chat ids owned by a companion session. */
    fun isCompanion(id: String?): Boolean = id != null && id in companions

    /**
     * A chat the generic alerts, buzz and completion banners must ignore: every team member-made
     * chat (excluding user-opened DMs) and every companion chat.
     */
    fun isQuiet(id: String?): Boolean = id != null && id in quiet

    @Volatile
    private var quiet: Set<String> = emptySet()

    @Volatile
    private var companions: Set<String> = emptySet()

    private var teamIds: Set<String> = emptySet()
    private var teamUserDms: Set<String> = emptySet()
    private val recovered = mutableSetOf<String>()
    private val companionIds = mutableSetOf<String>()
    private var showInList = false

    private fun recompute() {
        val owned = teamIds + recovered
        val comp = companionIds.toSet()
        companions = comp
        quiet = (owned - teamUserDms) + comp
        _team.value = owned
        // Companion chats always stay hidden from the main list even when Teams shows team chats.
        _hiddenFromList.value = if (showInList) comp else owned + comp
    }

    /** Replaces the tracked companion conversation IDs. Blank IDs are ignored. */
    @Synchronized
    fun setCompanionIds(ids: Set<String>) {
        companionIds.clear()
        ids.forEach { id -> if (id.isNotBlank()) companionIds.add(id) }
        recompute()
    }

    /** Registers a companion conversation ID so it stays hidden and quiet. Blank IDs are ignored. */
    @Synchronized
    fun addCompanionId(id: String) {
        if (id.isBlank()) return
        if (companionIds.add(id)) {
            recompute()
        }
    }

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
        recompute()
    }

    /**
     * Called by the Team core whenever its sessions change: [team] every member chat, [userDms] the DMs the user opened,
     * [showAllInList] Settings → Teams → "Show team chats in the chat list" (listing only; alerts stay quiet).
     */
    @Synchronized
    fun set(team: Set<String>, userDms: Set<String>, showAllInList: Boolean = false) {
        showInList = showAllInList
        teamIds = team
        teamUserDms = userDms
        recompute()
    }
}
