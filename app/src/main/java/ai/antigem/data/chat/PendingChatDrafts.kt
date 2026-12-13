package ai.antigem.data.chat

import android.content.Context
import android.content.SharedPreferences
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Empty chats chat_new started that their agent's own list does not show yet. They are kept as lightweight rows in
 * SharedPreferences so the sidebar still shows them after the app restarts, until the backend lists the real session
 * (the first turn usually does) or the chat is deleted. A listed session always wins: its row is never doubled.
 */
object PendingChatDrafts {
    private const val PREFS = "pending_chat_drafts"
    private const val KEY = "drafts"
    /** init, reads and the read-modify-write of a change share it, so two callers cannot lose one's update. */
    private val lock = Any()
    private var sp: SharedPreferences? = null

    /** What an empty chat was asked to start with, re-applied when it is opened or prompted. */
    data class Config(
        val id: String,
        val model: String = "",
        val effort: String = "",
        val mode: String = "",
        val parent: String = "",
        val workspace: String = "",
        val createdAt: Long = 0L
    )

    private data class Entry(val conversation: Conversation, val config: Config)

    private var entries: List<Entry> = emptyList()
    private val _conversations = MutableStateFlow<List<Conversation>>(emptyList())

    /** The unstarted chats, observed by ChatViewModel's chat list. */
    val conversations: StateFlow<List<Conversation>> = _conversations

    /** Loads the saved drafts once; safe to call again. */
    fun init(context: Context) = synchronized(lock) {
        if (sp != null) return
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        sp = p
        entries = load(p.getString(KEY, null))
        _conversations.value = entries.map { it.conversation }
    }

    /** Keeps (or replaces) a draft, e.g. after chat_new started an empty chat. */
    fun put(conversation: Conversation, config: Config): Unit = synchronized(lock) {
        if (conversation.id.isBlank()) return
        entries = entries.filter { it.conversation.id != conversation.id } + Entry(conversation, config)
        publish()
    }

    /** A deleted chat leaves the store, so it never comes back in the sidebar. */
    fun remove(id: String): Unit = synchronized(lock) {
        if (entries.none { it.conversation.id == id }) return
        entries = entries.filter { it.conversation.id != id }
        publish()
    }

    /** Drops the drafts the agents now list for real: the backend row takes over. */
    fun prune(listedIds: Set<String>): Unit = synchronized(lock) {
        if (entries.none { it.conversation.id in listedIds }) return
        entries = entries.filter { it.conversation.id !in listedIds }
        publish()
    }

    /** The agent replaced a temporary id with its permanent one: the draft moves with it. */
    fun remap(oldId: String, newId: String): Unit = synchronized(lock) {
        if (oldId.isBlank() || newId.isBlank() || oldId == newId) return
        val entry = entries.firstOrNull { it.conversation.id == oldId } ?: return
        val moved = entry.copy(
            conversation = entry.conversation.copy(id = newId, sessionId = newId),
            config = entry.config.copy(id = newId)
        )
        entries = entries.filter { it.conversation.id != oldId && it.conversation.id != newId } + moved
        publish()
    }

    fun has(id: String): Boolean = synchronized(lock) { entries.any { it.conversation.id == id } }

    fun conversationOf(id: String): Conversation? =
        synchronized(lock) { entries.firstOrNull { it.conversation.id == id }?.conversation }

    fun configOf(id: String): Config? =
        synchronized(lock) { entries.firstOrNull { it.conversation.id == id }?.config }

    private fun publish() {
        _conversations.value = entries.map { it.conversation }
        sp?.edit()?.putString(KEY, save())?.apply()
    }

    private fun save(): String {
        val array = JSONArray()
        entries.forEach { entry ->
            val c = entry.conversation
            array.put(JSONObject().apply {
                put("id", c.id)
                put("title", c.title)
                put("agent", c.agent.name)
                put("workspace", c.workspaceUri)
                put("parent", c.parentConversationId ?: entry.config.parent)
                put("created", c.createdAt)
                put("updated", c.updatedAt)
                put("model", entry.config.model)
                put("effort", entry.config.effort)
                put("mode", entry.config.mode)
            })
        }
        return array.toString()
    }

    private fun load(raw: String?): List<Entry> {
        if (raw.isNullOrBlank()) return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val o = array.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val agent = AgentKind.entries.firstOrNull { it.name == o.optString("agent") } ?: AgentKind.AGY
            val created = o.optLong("created")
            val updated = o.optLong("updated").takeIf { it > 0 } ?: created
            val parent = o.optString("parent").takeIf { it.isNotBlank() }
            val model = o.optString("model")
            Entry(
                conversation = Conversation(
                    id = id,
                    title = o.optString("title").ifBlank { "New Chat" },
                    modelId = model,
                    sessionId = id,
                    createdAt = created,
                    updatedAt = updated,
                    workspaceUri = o.optString("workspace"),
                    parentConversationId = parent,
                    agent = agent
                ),
                config = Config(
                    id = id,
                    model = model,
                    effort = o.optString("effort"),
                    mode = o.optString("mode"),
                    parent = parent.orEmpty(),
                    workspace = o.optString("workspace"),
                    createdAt = created
                )
            )
        }
    }
}
