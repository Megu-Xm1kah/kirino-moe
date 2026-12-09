package ai.antigem.data.teams.safety

import ai.antigem.data.attention.AttentionHub
import ai.antigem.data.teams.TeamCore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Needs you (docs/teams/08-ui.md § Needs you sheet): everything waiting on the user from every member, one list. Approvals
 * and questions of members' own chats, members that can't work while the user's work waits, the daily budget, setup
 * questions. Each item says who, what and why; the user's answer goes back where it came from.
 */
object TeamNeeds {
    /** approval | question | setup | budget */
    data class Item(
        val id: String,
        val kind: String,
        val memberId: String?,
        val taskId: String?,
        /** For approvals and questions: the member's native chat. */
        val chatId: String?,
        val itemId: String,
        /** The command, file or question. */
        val text: String,
        val tool: String,
        /** Where and for what ("for task #12 …", "in Core"). */
        val why: String,
        val options: List<String>,
        val createdAt: Long
    )

    private val c get() = TeamCore
    private val _items = MutableStateFlow<List<Item>>(emptyList())
    val items: StateFlow<List<Item>> = _items.asStateFlow()

    fun reload() {
        if (!c.attached) return
        _items.value = c.db.openNeeds().map { r ->
            val p = runCatching { JSONObject(r[5] as String? ?: "{}") }.getOrDefault(JSONObject())
            Item(id = r[0] as String, kind = r[1] as String, memberId = r[2] as String?, taskId = r[3] as String?, chatId = r[4] as String?,
                itemId = p.optString("item"), text = p.optString("text"), tool = p.optString("tool"), why = p.optString("why"),
                options = p.optJSONArray("options")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty(), createdAt = r[7] as Long)
        }
        ai.antigem.data.attention.AgentNotifier.setTeamWaiting(_items.value.size)
    }

    /** The open approvals and questions raised in [chatId] (a Teams chat id): shown inline in that chat. */
    fun forChat(chatId: String): List<Item> {
        if (!c.attached) return emptyList()
        return _items.value.filter { item ->
            val native = item.chatId
            (item.kind == "approval" || item.kind == "question") && native != null &&
                c.db.sessionByNative(native)?.chatId == chatId
        }
    }

    /** [quiet]: a level-1 item (team rule suggestions, lessons to approve): in the list, never a notification. */
    fun add(id: String, kind: String, memberId: String?, taskId: String?, chatId: String?, itemId: String, text: String, tool: String,
            why: String, options: List<String> = emptyList(), quiet: Boolean = false) {
        if (_items.value.any { it.id == id }) return
        val payload = JSONObject().put("item", itemId).put("text", text.take(2_000)).put("tool", tool).put("why", why)
            .put("options", JSONArray(options))
        c.db.putNeed(id, kind, memberId, taskId, chatId, payload.toString(), if (quiet) 1 else 3)
        reload()
        val item = _items.value.firstOrNull { it.id == id } ?: return
        if (!quiet) ai.antigem.data.teams.attention.TeamNotifier.onNeeds(item)
        c.bump()
    }

    /** The request went away by itself (answered in the chat, the turn ended). */
    fun drop(id: String) {
        if (_items.value.none { it.id == id }) return
        c.db.resolveNeed(id)
        ai.antigem.data.teams.attention.TeamNotifier.clearNeeds(id)
        reload()
        c.bump()
    }

    /**
     * The user's answer: [action] approve / deny / always (approve and remember for this member and command) / an option or
     * text for a question / allow and decline for setup items / raise and wait for the budget.
     */
    fun answer(item: Item, action: String, text: String? = null) {
        c.scope.launch {
            when (item.kind) {
                "approval" -> {
                    if (action == "always" && item.memberId != null) c.db.addAllow(item.memberId, Policy.keyOf(item.tool, item.text))
                    val chat = item.chatId
                    if (chat != null) AttentionHub.answer(chat, item.itemId, if (action == "deny") "deny" else "approve",
                        message = if (action == "deny") text ?: "The user said no." else null)
                }
                "question" -> item.chatId?.let { AttentionHub.answer(it, item.itemId, "answer", answer = text ?: action) }
                "setup" -> {
                    val agent = runCatching { ai.antigem.domain.model.AgentKind.valueOf(item.itemId) }.getOrNull()
                    if (agent != null) {
                        val co = c.files.readCompany()
                        c.saveCompany(co.copy(globalTools = co.globalTools + (agent.name to if (action == "allow") "allowed" else "declined")))
                    }
                }
                // a lead's team rule suggestion / a lesson the user wanted to see first (docs/teams/05-growth.md)
                "rule" -> ai.antigem.data.teams.growth.Growth.answerRule(item, accept = action == "accept", text = text?.takeIf { it.isNotBlank() })
                "lesson" -> ai.antigem.data.teams.growth.Growth.answerLesson(item, keep = action == "accept", text = text?.takeIf { it.isNotBlank() })
                // a member's routine suggestion: only the user's Accept creates it (docs/teams/04-tasks.md § Recurring)
                "routine" -> ai.antigem.data.teams.timers.Routines.answerSuggestion(item, accept = action == "accept")
                "budget" -> if (action == "raise") {
                    val co = c.files.readCompany()
                    c.saveCompany(co.copy(capRaisedOn = Budget.today()))
                    ai.antigem.data.teams.mail.Scheduler.kick()
                }
            }
            c.db.resolveNeed(item.id)
            ai.antigem.data.teams.attention.TeamNotifier.clearNeeds(item.id)
            reload()
            c.bump()
        }
    }
}
