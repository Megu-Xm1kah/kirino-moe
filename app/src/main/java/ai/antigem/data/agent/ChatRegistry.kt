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

/**
 * Who holds a handle for one chat id. One chat can have several live backends at once (the screen, Jarvis'
 * driver and a Jarvis task), so the registry keeps one handle per owner instead of one per id.
 *
 * Lookup precedence when no owner is named, highest first: [SCREEN], [JARVIS_DRIVER], [JARVIS_TASK]. The screen
 * wins because it is the backend the user sees and types into; the driver is the chat's own long-lived session;
 * a task backend is a worker that may share the chat.
 */
enum class ChatOwner {
    SCREEN,
    JARVIS_DRIVER,
    JARVIS_TASK;

    companion object {
        /** Highest first: the order an owner-less lookup uses. */
        val precedence: List<ChatOwner> = listOf(SCREEN, JARVIS_DRIVER, JARVIS_TASK)
    }
}

/** One chat's live backend and what the registry knows about it. */
data class ChatHandle(
    val id: String,
    val backend: AgentChatBackend,
    val agent: AgentKind,
    val host: ChatHost = ChatHost.PHONE,
    val conversation: Conversation? = null,
    val owner: ChatOwner = ChatOwner.SCREEN,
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
 * Every long-lived backend is registered once with its agent, machine and owner. A registered backend's
 * listed conversations are indexed here under their chat id and owner, so consumers ask the registry instead
 * of stitching the per-agent lists with `?:` chains. Explicit [put], [remap] and [remove] are the only
 * operations that emit events: a backend's list refresh is a silent cache update, never a delete.
 *
 * Several owners may hold a handle for the same chat id. [get] with no owner keeps the phase-1 behavior (the
 * SCREEN handle); [handleOf] returns the highest-precedence one and [handles] returns all of them.
 *
 * One lock guards every map. Listeners are copied under it and run outside it, so a listener may call back
 * into the registry. There is no UI or Android dependency: the domain models and coroutines only.
 *
 * TODO(phase 2, next round): JarvisDriver, JarvisTasks and ChatMcp still keep their own per-chat backend maps
 * and `?:` chains. The prerequisites are now in place: [AgentChatBackend] carries the shared control surface,
 * [ChatOwner] scopes handles, and [shared] is a process-wide registry. What remains is migrating the three
 * consumers onto them (and deleting their maps), not changing this API.
 */
class ChatRegistry(private val scope: CoroutineScope? = null) {
    companion object {
        /**
         * The process-wide registry, for consumers that outlive one screen (Jarvis' driver and tasks).
         * It follows no conversation list (it has no scope): callers put, remap and remove their own handles.
         * The per-ViewModel instance ([ai.antigem.ui.chat.ChatViewModel.chatRegistry]) still serves the screen.
         */
        val shared: ChatRegistry by lazy { ChatRegistry() }
    }

    private val lock = Any()

    /** One registered backend: the same agent and machine can be live once per owner (screen, driver, task). */
    private data class BackendKey(val agent: AgentKind, val host: ChatHost, val owner: ChatOwner)

    /** The long-lived backend of each (agent, machine, owner), registered once. */
    private val backends = LinkedHashMap<BackendKey, AgentChatBackend>()

    /** chat id -> owner -> handle, as each backend lists it (silently refreshed). */
    private val indexed = LinkedHashMap<String, LinkedHashMap<ChatOwner, ChatHandle>>()

    /** chat id -> owner -> handle put by a caller for a chat no backend lists yet (a fresh chat, a consumer's own). */
    private val explicit = LinkedHashMap<String, LinkedHashMap<ChatOwner, ChatHandle>>()

    /** The id each backend listed last, to know when a tombstone is no longer needed. */
    private val listed = HashMap<BackendKey, Set<String>>()

    /** Ids that must not come back from a stale list (a remapped-away id) while a list still has them. */
    private val tombstones = HashSet<String>()
    private val listeners = LinkedHashSet<ChatRegistryListener>()

    /** The list collector of each registered backend, cancelled when a registration is replaced. */
    private val collectors = HashMap<BackendKey, Job>()

    private val _chats = MutableStateFlow<Map<String, ChatHandle>>(emptyMap())

    /** Snapshot of the chat index, one handle per id: the highest-precedence owner, explicit over listed for it. */
    val chats: StateFlow<Map<String, ChatHandle>> = _chats.asStateFlow()

    /**
     * Registers [backend] for [agent] on [host], under [owner]. With a scope, its
     * [AgentChatBackend.conversations] are followed and indexed from now on.
     */
    fun register(backend: AgentChatBackend, agent: AgentKind, host: ChatHost = ChatHost.PHONE, owner: ChatOwner = ChatOwner.SCREEN) {
        val key = BackendKey(agent, host, owner)
        var previous: Job? = null
        synchronized(lock) {
            backends[key] = backend
            previous = collectors.remove(key)
        }
        // one collector per (agent, host, owner): a re-registration replaces it instead of orphaning it
        previous?.cancel()
        val job = scope?.launch { backend.conversations.collect { index(key, backend, it) } }
        if (job != null) synchronized(lock) { collectors[key] = job }
    }

    /**
     * The registered backend of [agent] on [host]. With no [owner], the highest-precedence one (the screen's
     * when it is registered), so the phase-1 single-owner callers keep their answer.
     */
    fun backend(agent: AgentKind, host: ChatHost = ChatHost.PHONE, owner: ChatOwner? = null): AgentChatBackend? =
        synchronized(lock) {
            if (owner != null) return@synchronized backends[BackendKey(agent, host, owner)]
            ChatOwner.precedence.firstNotNullOfOrNull { backends[BackendKey(agent, host, it)] }
        }

    /**
     * The handle of chat [id] for [owner], the screen by default (the phase-1 single-handle behavior).
     * [handleOf] is the owner-aware lookup when the caller does not know whose handle it wants.
     */
    fun get(id: String, owner: ChatOwner = ChatOwner.SCREEN): ChatHandle? =
        synchronized(lock) { explicit[id]?.get(owner) ?: indexed[id]?.get(owner) }

    /** The highest-precedence handle of chat [id] (see [ChatOwner.precedence]), or null. */
    fun handleOf(id: String): ChatHandle? = synchronized(lock) { bestLocked(id) }

    /** Every owner's handle of chat [id], highest precedence first (a copy). */
    fun handles(id: String): Map<ChatOwner, ChatHandle> = synchronized(lock) {
        val out = LinkedHashMap<ChatOwner, ChatHandle>()
        for (owner in ChatOwner.precedence) {
            (explicit[id]?.get(owner) ?: indexed[id]?.get(owner))?.let { out[owner] = it }
        }
        out
    }

    /** The backend that serves chat [id] for [owner], if it is known. */
    fun backendOf(id: String, owner: ChatOwner = ChatOwner.SCREEN): AgentChatBackend? = get(id, owner)?.backend

    /** The agent of chat [id] for [owner], if it is known. */
    fun agentOf(id: String, owner: ChatOwner = ChatOwner.SCREEN): AgentKind? = get(id, owner)?.agent

    /** Records a handle explicitly (a chat a backend does not list yet, or a consumer's own backend). */
    fun put(handle: ChatHandle) {
        if (handle.id.isBlank()) return
        synchronized(lock) {
            explicit.getOrPut(handle.id) { LinkedHashMap() }[handle.owner] = handle
            tombstones.remove(handle.id)
            publishLocked()
        }
    }

    /**
     * Drops chat [id] and tells the listeners. With [owner], only that owner's handle goes (the chat stays
     * while another owner has it, and Deleted is sent only when the last one is gone); without, every owner's
     * handle goes and Deleted is always sent, even for an id the registry never indexed: the per-store
     * cleanup on the other side of the event needs it for drafts and chats deleted before their first list.
     * Returns the highest-precedence removed handle.
     */
    fun remove(id: String, owner: ChatOwner? = null): ChatHandle? {
        var handle: ChatHandle? = null
        var deleted = false
        synchronized(lock) {
            if (owner == null) {
                handle = bestLocked(id)
                explicit.remove(id)
                indexed.remove(id)
                deleted = true
            } else {
                val fromExplicit = explicit[id]?.remove(owner)
                val fromIndexed = indexed[id]?.remove(owner)
                handle = fromExplicit ?: fromIndexed
                if (explicit[id].isNullOrEmpty()) explicit.remove(id)
                if (indexed[id].isNullOrEmpty()) indexed.remove(id)
                deleted = explicit[id] == null && indexed[id] == null
            }
            publishLocked()
        }
        if (deleted) dispatch(ChatRegistryEvent.Deleted(id, handle))
        return handle
    }

    /**
     * Drops chat [id] silently: a backend deleted it on its side, so it is not a chat the user deleted in
     * the app and no Deleted event is sent. Clears every owner's indexed and explicit handle.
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
     * Every owner's handle moves with the chat.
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
                val oldExplicit = explicit.remove(oldId).orEmpty()
                val oldIndexed = indexed.remove(oldId).orEmpty()
                val existing = bestOf(oldExplicit, oldIndexed)
                moved = existing?.let { h ->
                    h.copy(id = newId, conversation = h.conversation?.copy(id = newId))
                } ?: agent?.let { a ->
                    val h = host ?: ChatHost.PHONE
                    backend(a, h)?.let { backend -> ChatHandle(newId, backend, a, h) }
                }
                if (existing != null) {
                    // every owner moves with its chat; for one owner explicit still wins over listed
                    oldIndexed.forEach { (owner, h) ->
                        indexed.getOrPut(newId) { LinkedHashMap() }[owner] =
                            h.copy(id = newId, conversation = h.conversation?.copy(id = newId))
                    }
                    oldExplicit.forEach { (owner, h) ->
                        explicit.getOrPut(newId) { LinkedHashMap() }[owner] =
                            h.copy(id = newId, conversation = h.conversation?.copy(id = newId))
                    }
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
     * Reconciles one backend's list: new chats are indexed under [owner], chats it stopped listing leave
     * silently, and tombstones of ids no backend lists any more are dropped.
     */
    private fun index(
        key: BackendKey,
        backend: AgentChatBackend,
        conversations: List<Conversation>
    ) {
        synchronized(lock) {
            val owner = key.owner
            val host = key.host
            val ids = conversations.mapTo(LinkedHashSet()) { it.id }
            listed[key] = ids
            // a tombstone lives only while a list still has its id: a stale list must not resurrect a chat
            tombstones.retainAll { tombstone -> listed.values.any { tombstone in it } }
            for (conversation in conversations) {
                val id = conversation.id
                if (id.isBlank() || id in tombstones) continue
                indexed.getOrPut(id) { LinkedHashMap() }[owner] =
                    ChatHandle(id, backend, conversation.agent, host, conversation, owner)
            }
            // this backend no longer lists these: hand each owner's handle to another backend of the same
            // owner that still does (the phone and Box pair), or drop it
            val dropped = indexed.entries.flatMap { (id, byOwner) ->
                byOwner.values.filter { it.backend === backend && it.id !in ids }.map { id to it.owner }
            }
            for ((id, droppedOwner) in dropped) {
                val byOwner = indexed[id] ?: continue
                val current = byOwner[droppedOwner] ?: continue
                if (current.backend !== backend) continue
                val otherKey = listed.keys.firstOrNull { it.owner == droppedOwner && id in listed[it].orEmpty() }
                val other = otherKey?.let { backends[it] }
                if (otherKey != null && other != null) {
                    byOwner[droppedOwner] = current.copy(backend = other, host = otherKey.host)
                } else {
                    byOwner.remove(droppedOwner)
                    if (byOwner.isEmpty()) indexed.remove(id)
                }
            }
            publishLocked()
        }
    }

    private fun publishLocked() {
        val snapshot = LinkedHashMap<String, ChatHandle>()
        val ids = LinkedHashSet<String>().apply {
            addAll(indexed.keys)
            addAll(explicit.keys)
        }
        for (id in ids) bestLocked(id)?.let { snapshot[id] = it }
        _chats.value = snapshot
    }

    /** The highest-precedence handle of [id]: owner precedence first, then explicit over listed for that owner. */
    private fun bestLocked(id: String): ChatHandle? = bestOf(explicit[id].orEmpty(), indexed[id].orEmpty())

    private fun bestOf(
        explicit: Map<ChatOwner, ChatHandle>,
        indexed: Map<ChatOwner, ChatHandle>
    ): ChatHandle? {
        for (owner in ChatOwner.precedence) {
            explicit[owner]?.let { return it }
            indexed[owner]?.let { return it }
        }
        return null
    }

    private fun dispatch(event: ChatRegistryEvent) {
        val snapshot = synchronized(lock) { listeners.toList() }
        for (listener in snapshot) listener.onEvent(event)
    }
}
