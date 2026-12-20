package ai.antigem.data.agent

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch

/** The machine a chat's backend runs on. */
enum class ChatHost { PHONE, BOX }

/** One chat's live backend and what the registry knows about it. */
data class ChatHandle(
    val id: String,
    val backend: AgentChatBackend,
    val agent: AgentKind,
    val host: ChatHost = ChatHost.PHONE,
    val conversation: Conversation? = null,
)

/** What changed in the [ChatRegistry]: a chat id moved, or a chat is gone. */
sealed interface ChatRegistryEvent {
    /**
     * [oldId] is now [newId] (a backend adopted its real session id). [handle] is the moved chat, or the
     * described one when neither id was indexed; null when the caller gave no agent.
     */
    data class Remapped(val oldId: String, val newId: String, val handle: ChatHandle?) : ChatRegistryEvent

    /** Chat [id] is gone. [handle] is its last known backend, or null when it was never indexed. */
    data class Deleted(val id: String, val handle: ChatHandle?) : ChatRegistryEvent
}

/** Receives [ChatRegistryEvent]s synchronously, on the thread that changed the registry. */
fun interface ChatRegistryListener {
    fun onEvent(event: ChatRegistryEvent)
}

/**
 * The one owner of "which backend serves chat X".
 *
 * Every long-lived backend is registered once with its agent and machine. A registered backend's listed
 * conversations are indexed here under their chat id, so consumers ask the registry instead of stitching
 * the per-agent lists with `?:` chains. Explicit [put], [remap] and [remove] are the only operations that
 * emit events: a backend's list refresh is a silent cache update, never a delete.
 *
 * One lock guards every map. Listeners are copied under it and run outside it, so a listener may call back
 * into the registry. There is no UI or Android dependency: the domain models and coroutines only.
 *
 * TODO(phase 2): JarvisDriver, JarvisTasks and ChatMcp still keep their own per-chat backend maps and
 * `?:` chains. Moving them here is blocked on three things:
 *  - those maps hold concrete backend types (ClaudeChatBackend, CodexChatBackend, …) whose members are
 *    not on [AgentChatBackend], and AgentChatBackend.kt is outside this change;
 *  - one chat id can have several live backends at once (screen, Jarvis driver, Jarvis task), while this
 *    registry keeps one handle per id: it needs owner-scoped handles and a precedence order first;
 *  - JarvisDriver/JarvisTasks are process-wide objects but this registry belongs to one ChatViewModel
 *    (the floating window has a second one), so moving their state here would tie it to one screen.
 */
class ChatRegistry(private val scope: CoroutineScope? = null) {
    private val lock = Any()
    /** backend by (agent, machine): the long-lived instances, registered once. */
    private val backends = LinkedHashMap<Pair<AgentKind, ChatHost>, AgentChatBackend>()
    /** chat id -> handle, as each backend lists it (silently refreshed). */
    private val indexed = LinkedHashMap<String, ChatHandle>()
    /** chat id -> handle put by a caller for a chat no backend lists yet (a fresh chat, a consumer's own). */
    private val explicit = LinkedHashMap<String, ChatHandle>()
    /** The id each backend listed last, to know when a tombstone is no longer needed. */
    private val listed = HashMap<Pair<AgentKind, ChatHost>, Set<String>>()
    /** Ids that must not come back from a stale list (a remapped-away id) while a list still has them. */
    private val tombstones = HashSet<String>()
    private val listeners = LinkedHashSet<ChatRegistryListener>()
    /** The list collector of each registered backend, cancelled when a registration is replaced. */
    private val collectors = HashMap<Pair<AgentKind, ChatHost>, Job>()

    private val _chats = MutableStateFlow<Map<String, ChatHandle>>(emptyMap())
    /** Snapshot of the chat index (explicit handles win over listed ones). */
    val chats: StateFlow<Map<String, ChatHandle>> = _chats.asStateFlow()

    /**
     * Registers [backend] for [agent] on [host]. With a scope, its [AgentChatBackend.conversations] are
     * followed and indexed from now on.
     */
    fun register(backend: AgentChatBackend, agent: AgentKind, host: ChatHost = ChatHost.PHONE) {
        val key = agent to host
        var previous: Job? = null
        synchronized(lock) {
            backends[key] = backend
            previous = collectors.remove(key)
        }
        // one collector per (agent, host): a re-registration replaces it instead of orphaning it
        previous?.cancel()
        val job = scope?.launch { backend.conversations.collect { index(backend, agent, host, it) } }
        if (job != null) synchronized(lock) { collectors[key] = job }
    }

    /** The registered backend of [agent] on [host], if any. */
    fun backend(agent: AgentKind, host: ChatHost = ChatHost.PHONE): AgentChatBackend? =
        synchronized(lock) { backends[agent to host] }

    /** The handle of chat [id], listed by a backend or put explicitly. */
    fun get(id: String): ChatHandle? = synchronized(lock) { explicit[id] ?: indexed[id] }

    /** The backend that serves chat [id], if it is known. */
    fun backendOf(id: String): AgentChatBackend? = get(id)?.backend

    /** The agent of chat [id], if it is known. */
    fun agentOf(id: String): AgentKind? = get(id)?.agent

    /** Records a handle explicitly (a chat a backend does not list yet, or a consumer's own backend). */
    fun put(handle: ChatHandle) {
        if (handle.id.isBlank()) return
        synchronized(lock) {
            explicit[handle.id] = handle
            tombstones.remove(handle.id)
            publishLocked()
        }
    }

    /** Drops chat [id] and tells the listeners. Returns its last known handle. */
    fun remove(id: String): ChatHandle? {
        var handle: ChatHandle? = null
        synchronized(lock) {
            val fromExplicit = explicit.remove(id)
            val fromIndexed = indexed.remove(id)
            handle = fromExplicit ?: fromIndexed
            // no tombstone: if the backend still lists the chat (a refused delete), the index takes it back
            publishLocked()
        }
        dispatch(ChatRegistryEvent.Deleted(id, handle))
        return handle
    }

    /**
     * Drops chat [id] silently: a backend deleted it on its side, so it is not a chat the user deleted in
     * the app and no Deleted event is sent. Clears both an indexed and an explicit handle.
     */
    fun forget(id: String) {
        synchronized(lock) {
            val fromExplicit = explicit.remove(id)
            val fromIndexed = indexed.remove(id)
            if (fromExplicit != null || fromIndexed != null) publishLocked()
        }
    }

    /**
     * Moves chat [oldId] to [newId] and tells the listeners. [agent] and [host] describe the chat when
     * neither id is indexed yet (a just-created chat adopting its session id); an indexed handle wins.
     */
    fun remap(oldId: String, newId: String, agent: AgentKind? = null, host: ChatHost? = null): ChatHandle? {
        if (oldId.isBlank() || newId.isBlank() || oldId == newId) return null
        var moved: ChatHandle? = null
        var skipped = false
        synchronized(lock) {
            if (oldId in tombstones) {
                // a chat already gone does not come back under another id
                skipped = true
            } else {
                val fromExplicit = explicit.containsKey(oldId)
                val existingExplicit = explicit.remove(oldId)
                val existingIndexed = indexed.remove(oldId)
                val existing = existingExplicit ?: existingIndexed
                moved = existing?.let { h ->
                    h.copy(id = newId, conversation = h.conversation?.copy(id = newId))
                } ?: agent?.let { a ->
                    val h = host ?: ChatHost.PHONE
                    backends[a to h]?.let { backend -> ChatHandle(newId, backend, a, h) }
                }
                val target = moved
                if (target != null && existing != null) {
                    if (fromExplicit) explicit[newId] = target else indexed[newId] = target
                }
                tombstones += oldId
                tombstones -= newId
                publishLocked()
            }
        }
        if (skipped) return null
        dispatch(ChatRegistryEvent.Remapped(oldId, newId, moved))
        return moved
    }

    /** Adds a listener; it runs on the thread that later changes the registry. */
    fun addListener(listener: ChatRegistryListener) {
        synchronized(lock) { listeners += listener }
    }

    fun removeListener(listener: ChatRegistryListener) {
        synchronized(lock) { listeners -= listener }
    }

    /**
     * Reconciles one backend's list: new chats are indexed, chats it stopped listing leave silently, and
     * tombstones of ids no backend lists any more are dropped.
     */
    private fun index(backend: AgentChatBackend, agent: AgentKind, host: ChatHost, conversations: List<Conversation>) {
        val key = agent to host
        synchronized(lock) {
            val ids = conversations.mapTo(LinkedHashSet()) { it.id }
            listed[key] = ids
            // a tombstone lives only while a list still has its id: a stale list must not resurrect a chat
            tombstones.retainAll { tombstone -> listed.values.any { tombstone in it } }
            for (conversation in conversations) {
                val id = conversation.id
                if (id.isBlank() || id in tombstones) continue
                indexed[id] = ChatHandle(id, backend, conversation.agent, host, conversation)
            }
            // this backend no longer lists these: hand them to a backend that still does, or drop them
            // silently (a list refresh is not a delete, and a duplicate id may still live elsewhere)
            val dropped = indexed.values.filter { it.backend === backend && it.id !in ids }.toList()
            for (handle in dropped) {
                val ownerKey = listed.entries.firstOrNull { (_, ownerIds) -> handle.id in ownerIds }?.key
                val owner = ownerKey?.let { backends[it] }
                if (ownerKey != null && owner != null) {
                    indexed[handle.id] = handle.copy(backend = owner, host = ownerKey.second)
                } else {
                    indexed.remove(handle.id)
                }
            }
            publishLocked()
        }
    }

    private fun publishLocked() {
        val snapshot = LinkedHashMap(indexed)
        snapshot.putAll(explicit)
        _chats.value = snapshot
    }

    private fun dispatch(event: ChatRegistryEvent) {
        val snapshot = synchronized(lock) { listeners.toList() }
        for (listener in snapshot) listener.onEvent(event)
    }
}
