package ai.antigem.ui.teams

import ai.antigem.data.teams.Member
import ai.antigem.data.teams.TeamCore
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** Ways into the Teams page from elsewhere (a chat's member strip, the pet, notifications later). */
object TeamsNav {
    private val _pageWanted = MutableStateFlow(false)
    val pageWanted: StateFlow<Boolean> = _pageWanted.asStateFlow()

    /** A link into the Teams page, and whether it came from outside it (then it replaces the stack instead of pushing). */
    data class TeamsLink(val route: TeamsRoute, val fromOutside: Boolean)

    /** Whether the Teams page is on screen: a link that arrives while it is not comes from outside it. */
    var visible: Boolean = false

    /** The page to show when the Teams page opens; taken once by the page so its stack seeds with it (no flash of Home). */
    private val _pending = MutableStateFlow<TeamsLink?>(null)
    val pending: StateFlow<TeamsLink?> = _pending.asStateFlow()

    /** The pending link, cleared as it is read (main thread only). */
    fun takePending(): TeamsLink? = _pending.value.also { _pending.value = null }

    private fun show(route: TeamsRoute) {
        _pending.value = TeamsLink(route, fromOutside = !visible)
        _pageWanted.value = true
    }

    /** Opens the Teams page at Home, or at a member's page when [memberId] is set. */
    fun open(memberId: String? = null) = show(memberId?.let { TeamsRoute.MemberPage(it) } ?: TeamsRoute.Home)

    fun openChat(chatId: String) = show(TeamsRoute.ChatRoute(chatId))

    fun openTask(taskId: String) = show(TeamsRoute.TaskRoute(taskId))

    /** The new-member editor (the drawer's Add member row). */
    fun newMember() = show(TeamsRoute.Edit(null))

    /** One member's editor, from the room's workspace sheet. */
    fun editMember(id: String) = show(TeamsRoute.Edit(id))

    fun pageShown() { _pageWanted.value = false }

    private val _needs = MutableStateFlow(false)
    /** Show the Needs-you list (a notification, the pet). */
    val needs: StateFlow<Boolean> = _needs.asStateFlow()

    fun openNeeds() {
        _needs.value = true
        _pageWanted.value = true
    }

    fun needsShown() { _needs.value = false }

    private val _viewing = MutableStateFlow<Set<String>>(emptySet())
    /** Team chats on screen now (no notifications for them). */
    val viewingChats: StateFlow<Set<String>> = _viewing.asStateFlow()

    fun viewing(chatId: String) { _viewing.value = _viewing.value + chatId }

    fun notViewing(chatId: String) { _viewing.value = _viewing.value - chatId }

    /**
     * A new chat with [m] on the chat screen: an empty chat of the member's agent, linked to it. Its first message starts
     * the member's new DM topic (the Team core runs it and opens the real chat). The caller shows the chat page.
     */
    suspend fun startChatWith(vm: ChatViewModel, m: Member): Boolean {
        if (!m.hasSupportedAgent) return false
        val before = vm.currentConversation.value?.id
        vm.startNewChat(m.agentKind)
        val conv = withTimeoutOrNull(4_000L) {
            vm.currentConversation.first { it != null && it.id != before && it.agent == m.agentKind }
        } ?: return false
        TeamCore.linkEmptyChat(conv.id, m.id)
        return true
    }
}
