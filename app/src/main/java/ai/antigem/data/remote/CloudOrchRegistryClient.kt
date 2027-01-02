package ai.antigem.data.remote

import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.dsh.dshApplyAuth
import ai.antigem.data.agent.dsh.dshRemoteBaseUrl
import ai.antigem.data.agent.dsh.dshRemoteUrl
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.Conversation
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

private const val TAG = "CloudOrch"

/** `GET /api/cloud-orch/snapshot` (docs/ORCH-CONTRACT.md §5). */
private const val SNAPSHOT_PATH = "/api/cloud-orch/snapshot"

/** `POST /api/cloud-orch/ack`, body `{"ids":["cb_1"]}`. */
private const val ACK_PATH = "/api/cloud-orch/ack"

/** How often the registry is pulled while a remote bridge is configured. */
private const val DEFAULT_INTERVAL_MS = 30_000L

/** A chat running or waiting on the user still works in the background: both read as running. */
private const val STATE_RUNNING = "running"
private const val STATE_WAITING = "waiting"

/** The tree role a chat with a parent gets (as the dsh backend does). */
private const val SUBAGENT_ROLE = "subagent"

/** One orchestrated chat in the daemon registry (`ChatRecord`, docs/ORCH-CONTRACT.md §2). */
@Serializable
data class RegistryChat(
    val id: String = "",
    val agent: String = "",
    val workspace: String = "",
    val parent: String = "",
    val title: String = "",
    /** running | waiting | idle | error (empty = unknown). */
    val state: String = "",
    @SerialName("updated_at") val updatedAt: Long = 0,
    val model: String = ""
)

/** One callback waiting for an orchestrator chat (`InboxEntry`, docs/ORCH-CONTRACT.md §2). */
@Serializable
data class InboxEntry(
    val id: String = "",
    @SerialName("chat_id") val chatId: String = "",
    val parent: String = "",
    /** finished | waiting | error. */
    val kind: String = "",
    val summary: String = "",
    @SerialName("created_at") val createdAt: Long = 0,
    val acked: Boolean = false
)

/** `GET /api/cloud-orch/snapshot`: the daemon's registry and unacked inbox at [now] (unix ms). */
@Serializable
data class CloudOrchSnapshot(
    val now: Long = 0,
    val registry: List<RegistryChat> = emptyList(),
    val inbox: List<InboxEntry> = emptyList()
)

@Serializable
private data class AckRequest(val ids: List<String>)

/** Captured from one Box record. Keep endpoint details out of generated toString output. */
class RegistryTarget(
    internal val url: String,
    internal val token: String,
    machine: String,
    private val boxId: String = ""
) {
    val key = CloudCooldownTracker.qualifiedKey(machine, CloudCooldownTracker.hostKeyFor(url))

    internal fun matches(other: RegistryTarget): Boolean =
        key == other.key && boxId == other.boxId && url == other.url && token == other.token
}

/**
 * The app side of the daemon's cloud-orchestration registry (docs/ORCH-CONTRACT.md §5, lane E): reads
 * `GET /api/cloud-orch/snapshot` over the remote bridge URL/token and the HTTP pool of
 * [ai.antigem.data.agent.dsh.DshBridgeClient], merges its chats into the app's chat list by id
 * ([mergeConversations]) and holds its unacked callbacks in [inbox] ([storeInbox]).
 *
 * Nothing here throws into the chat: without a remote bridge, or on any network/HTTP error, a pull
 * returns null (logged) and the next tick tries again. [remote] is read on every call (the active box's
 * URL/token can change under a long-lived client).
 */
class CloudOrchRegistryClient(
    private val remote: () -> RegistryTarget,
    /** Ids of merged rows deleted in the app, kept out while the daemon still lists them; the caller persists it. */
    private val forgotten: MutableSet<String> = HashSet()
) {
    // a periodic pull: bounded like DshBridgeClient's quick reads, so an unreachable box never holds it long
    private val client = CloudHttpPool.client(connectTimeoutSec = 15, readTimeoutSec = 20, writeTimeoutSec = 15)
        .newBuilder()
        .callTimeout(25, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json".toMediaType()

    private val _inbox = MutableStateFlow<List<InboxEntry>>(emptyList())

    /**
     * The snapshot's unacked callbacks, newest first: replaced on every pull, never accumulated. The
     * daemon acks a callback when it delivers it, so entries stay here until the daemon stops sending them.
     */
    val inbox: StateFlow<List<InboxEntry>> = _inbox.asStateFlow()

    /**
     * id → the daemon row last applied: only these rows are refreshed or removed. A placeholder
     * (below) maps to the row itself instead, so identity says whether it is still this merge's.
     */
    private val owned = HashMap<String, Conversation>()

    /** Owned ids that exist only as the parent row a merged child nests under (see [mergeOwned]). */
    private val placeholders = HashSet<String>()

    /** The bridge host [owned] belongs to: a switch drops its rows. */
    private var ownedHost = ""

    /** The daemon's snapshot, or null when it is not configured/reachable (logged, never thrown). */
    suspend fun snapshot(target: RegistryTarget = remote()): CloudOrchSnapshot? = withContext(Dispatchers.IO) {
        val url = target.url
        val token = target.token
        val base = dshRemoteBaseUrl(url) ?: return@withContext null
        if (token.isBlank()) return@withContext null
        try {
            val request = dshApplyAuth(Request.Builder().url(dshRemoteUrl(base, SNAPSHOT_PATH)), base, token).get().build()
            client.newCall(request).execute().use { resp ->
                val text = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    Log.w(TAG, "snapshot: HTTP ${resp.code} ${text.take(200)}")
                    return@withContext null
                }
                DshJson.decodeFromString(CloudOrchSnapshot.serializer(), text)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "snapshot: ${e.message}")
            null
        }
    }

    /**
     * Acks inbox [ids] on the daemon. Not called by this lane: acking is the daemon's delivery claim
     * (`RunCallbacks` prompts the parent, then acks), so the phone acking would steal entries nothing
     * delivered to it. Kept for a later phase that durably consumes them.
     */
    suspend fun ack(ids: List<String>): Boolean {
        val clean = ids.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        if (clean.isEmpty()) return true
        val target = remote()
        val url = target.url
        val token = target.token
        val base = dshRemoteBaseUrl(url) ?: return false
        if (token.isBlank()) return false
        return withContext(Dispatchers.IO) {
            try {
                val body = DshJson.encodeToString(AckRequest.serializer(), AckRequest(clean)).toRequestBody(jsonType)
                val request = dshApplyAuth(Request.Builder().url(dshRemoteUrl(base, ACK_PATH)), base, token).post(body).build()
                client.newCall(request).execute().use { resp ->
                    if (!resp.isSuccessful) Log.w(TAG, "ack: HTTP ${resp.code}")
                    resp.isSuccessful
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "ack: ${e.message}")
                false
            }
        }
    }

    /**
     * [existing] with the daemon registry merged in, idempotently by chat id.
     *
     * Ownership is by id: rows this merge created are tracked and refreshed on every pull, removed when
     * their record leaves the snapshot, and dropped wholesale when [target] changes Box. User-editable fields
     * (title, model, agent, parent) keep whatever changed since the last daemon row; every other field
     * follows the daemon. A row this merge does not own is never overwritten (at most its missing parent
     * link is filled), and a row another backend lists ([isOwnedElsewhere]) is never shadowed.
     * A merged child whose parent the registry knows but nothing lists gets a placeholder parent row
     * ([mergeOwned]): it is owned like any other row and follows its children.
     * [pin]/[unpin] follow ownership (the Box pin sets: a registry chat lives on the bridge host).
     */
    @Synchronized
    fun mergeConversations(
        existing: List<Conversation>,
        registry: List<RegistryChat>,
        isOwnedElsewhere: (String) -> Boolean = { false },
        target: RegistryTarget = remote(),
        pin: (Conversation) -> Unit = {},
        unpin: (String) -> Unit = {}
    ): List<Conversation> {
        if (!isCurrent(target)) return existing
        val host = target.key
        val before = owned.keys.toSet()
        var base = existing
        if (host != ownedHost) {
            // another bridge host (or none): the previous host's merged rows are not these chats
            val stale = owned.keys.toSet()
            if (stale.isNotEmpty()) {
                base = existing.filterNot { it.id in stale }
                // the old host's deleted marks go with its rows; a process' first merge keeps the persisted ones
                forgotten.clear()
            }
            owned.clear()
            placeholders.clear()
            ownedHost = host
        }
        val previous = base.associateBy { it.id }
        val merged = mergeOwned(base, registry, owned, forgotten, isOwnedElsewhere, placeholders)
        // a row that left ownership loses its pin unless its real backend lists it now (that pin is its own)
        for (id in before - owned.keys) if (!isOwnedElsewhere(id)) unpin(id)
        val mergedById = merged.associateBy { it.id }
        // a row whose agent changed (a placeholder follows its children) moves to that agent's pin
        for (id in owned.keys) {
            val old = previous[id] ?: continue
            if (old.agent != mergedById[id]?.agent) unpin(id)
        }
        for (id in owned.keys) mergedById[id]?.let(pin)
        return merged
    }

    /** Stores the snapshot's unacked entries in [inbox] (deduped, newest first). Nothing is acked here. */
    fun storeInbox(entries: List<InboxEntry>) {
        _inbox.value = entries
            .filter { !it.acked && it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
    }

    internal fun isCurrent(target: RegistryTarget) = target.matches(remote())

    internal suspend fun pullOnce(
        target: RegistryTarget = remote(),
        fetch: suspend (RegistryTarget) -> CloudOrchSnapshot? = ::snapshot,
        mergeRegistry: (List<RegistryChat>, RegistryTarget) -> Unit
    ) {
        if (!isCurrent(target)) return
        val snap = fetch(target) ?: return
        if (!isCurrent(target)) return
        storeInbox(snap.inbox)
        if (isCurrent(target)) mergeRegistry(snap.registry, target)
    }

    /** Whether the bridge host changed since the owned rows were merged (the next merge drops them). */
    @Synchronized
    private fun hostChanged(host: String): Boolean = host != ownedHost

    /**
     * Every [intervalMs], while [autoConnect] allows dialing: reads the remote URL once, drops the rows of
     * a previous host even when the new one cannot answer, then pulls and merges. [mergeRegistry] gets
     * the registry chats of one snapshot and the host that snapshot came from.
     */
    fun startPeriodicSync(
        scope: CoroutineScope,
        autoConnect: () -> Boolean = { true },
        intervalMs: Long = DEFAULT_INTERVAL_MS,
        mergeRegistry: (List<RegistryChat>, RegistryTarget) -> Unit
    ): Job = scope.launch {
        while (currentCoroutineContext().isActive) {
            // one reading per tick: a box switch mid-pull cannot misattribute the snapshot
            val target = remote()
            try {
                // a switched box drops the old rows even with auto-connect off or nothing to pull from the new one
                if (hostChanged(target.key) && isCurrent(target)) mergeRegistry(emptyList(), target)
                // auto-connect off: never dial the host behind the user's back (as DshChatBackend's loops)
                if (autoConnect() && target.token.isNotBlank() && dshRemoteBaseUrl(target.url) != null) {
                    pullOnce(target, mergeRegistry = mergeRegistry)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "pull: ${e.message}")
            }
            delay(intervalMs)
        }
    }

    companion object {
        /** Parent hops a registry chain is walked before it is treated as broken (a cycle, bad data). */
        private const val MAX_PARENT_HOPS = 64

        /**
         * Collects `(parentId to childId)` sidebar parent links from a cloud-orchestration [registry]
         * snapshot for chats whose parent edge is not yet recorded in [existingLinks].
         *
         * Runs independently of backend ownership so cloud children owned by other backends (e.g.
         * OpenCode, Codex, DSH) still nest under their summoning parent in the sidebar without
         * overwriting manual reparents, resurrecting [forgotten] chats, or introducing self-links
         * or direct 2-node cycles.
         */
        internal fun collectCloudParentLinks(
            registry: List<RegistryChat>,
            forgotten: Set<String>,
            existingLinks: Map<String, String>
        ): List<Pair<String, String>> {
            val effectiveLinks = HashMap(existingLinks)
            val result = ArrayList<Pair<String, String>>()
            for (record in registry) {
                val childId = record.id.trim()
                if (childId.isEmpty() || childId in forgotten || childId in effectiveLinks) continue
                val parentId = record.parent.trim()
                if (parentId.isEmpty() || parentId == childId) continue
                if (effectiveLinks[parentId] == childId) continue
                effectiveLinks[childId] = parentId
                result += parentId to childId
            }
            return result
        }

        /**
         * The pure merge behind [mergeConversations]: [owned] maps each id this merge owns to the daemon
         * row it last applied, [forgotten] holds ids deleted in the app, [placeholders] the owned ids
         * that only exist as a parent row for a merged child. Only owned rows are refreshed or
         * removed; foreign rows are left alone apart from a missing parent link.
         */
        internal fun mergeOwned(
            existing: List<Conversation>,
            registry: List<RegistryChat>,
            owned: MutableMap<String, Conversation>,
            forgotten: MutableSet<String> = HashSet(),
            isOwnedElsewhere: (String) -> Boolean = { false },
            placeholders: MutableSet<String> = HashSet()
        ): List<Conversation> {
            val byId = existing.associateBy { it.id }.toMutableMap()
            val records = LinkedHashMap<String, RegistryChat>()
            for (record in registry) {
                val id = record.id.trim()
                if (id.isNotEmpty() && id !in records) records[id] = record
            }
            var changed = false

            // rows this merge owns: follow the snapshot, or go when the record is gone or the real owner lists it
            for (id in owned.keys.toList()) {
                var mine = owned[id] ?: continue
                val current = byId[id]
                if (current == null) {
                    // deleted in the app: not resurrected while the daemon still lists it
                    owned.remove(id)
                    placeholders.remove(id)
                    forgotten.add(id)
                    continue
                }
                // A placeholder maps to the row itself, never to a daemon view, so a different
                // instance is another writer's copy of it. If that copy changed what the daemon owns
                // (state, running flags, time, workspace) it is the AGY hub's row: relinquish it
                // instead of reconciling over it, and never remove it. A copy that only changed
                // user-editable fields (title, model, archived, parent) is an in-place edit: keep it
                // owned, re-baselined on the copy so it is not read as a permanent user change.
                if (id in placeholders && current !== mine) {
                    if (current.changedDaemonFields(mine)) {
                        owned.remove(id)
                        placeholders.remove(id)
                        continue
                    }
                    mine = current
                    owned[id] = current
                }
                val record = records[id]
                if (record == null || isOwnedElsewhere(id)) {
                    byId.remove(id)
                    owned.remove(id)
                    placeholders.remove(id)
                    changed = true
                    continue
                }
                val daemon = record.daemonRow(mine)
                val next = reconcile(current, mine, daemon)
                if (id in placeholders) {
                    // keep the exact instance the list holds, or the identity check above misfires
                    if (next != current) {
                        byId[id] = next
                        owned[id] = next
                        changed = true
                    }
                } else {
                    owned[id] = daemon
                    if (next != current) {
                        byId[id] = next
                        changed = true
                    }
                }
            }
            forgotten.retainAll { it in records }

            // registry chats nobody owns yet: add the unknown ones, never shadow another backend's row
            for ((id, record) in records) {
                if (id in owned || id in forgotten) continue
                val known = byId[id]
                if (known != null) {
                    if (!isOwnedElsewhere(id)) {
                        val filled = record.fillParent(known)
                        if (filled != null) {
                            byId[id] = filled
                            changed = true
                        }
                    }
                    continue
                }
                if (isOwnedElsewhere(id)) continue
                val row = record.toConversation() ?: continue
                byId[id] = row
                owned[id] = row
                changed = true
            }

            // The drawer nests a child only under a parent row that is in the list. A parent the
            // registry knows can have no row of its own (its agent maps to nothing here, so the loop
            // above skipped it): give it a minimal owned row so the tree holds. One pass over the rows
            // this merge owns (a foreign row never justifies one, so a parent deleted through its own
            // backend is not resurrected), and one level only: a placeholder's own parent is not
            // chased. A placeholder follows its children: it is dropped when none nests under it, and
            // its agent is the record's, or when that maps to nothing the children's (see deriveAgent).
            //
            // A placeholder whose record's agent maps now is promoted to a plain owned row in place:
            // kept a placeholder, it would be dropped (with its pin) for one pull once its last child
            // leaves, then re-added as a full row on the next.
            for (id in placeholders.toList()) {
                if (records[id]?.let { agentKind(it.agent) } != null) placeholders.remove(id)
            }
            val children = LinkedHashMap<String, MutableList<Conversation>>()
            for (id in owned.keys) {
                if (id in placeholders) continue
                val row = byId[id] ?: continue
                val parentId = row.parentConversationId?.trim()?.takeIf { it.isNotEmpty() && it != id } ?: continue
                children.getOrPut(parentId) { ArrayList() }.add(row)
            }
            for (id in placeholders.toList()) {
                if (id in children) continue
                byId.remove(id)
                owned.remove(id)
                placeholders.remove(id)
                changed = true
            }
            for ((parentId, kids) in children) {
                val record = records[parentId] ?: continue
                if (isOwnedElsewhere(parentId)) continue
                val known = byId[parentId]
                if (known != null && parentId !in placeholders) continue
                val kind = agentKind(record.agent) ?: deriveAgent(kids)
                if (known != null) {
                    // the record's agent still maps to nothing: follow the children instead of keeping
                    // the agent of a child that may be gone
                    if (known.agent != kind) {
                        val next = known.copy(agent = kind)
                        byId[parentId] = next
                        owned[parentId] = next
                        changed = true
                    }
                    continue
                }
                if (parentId in forgotten) continue
                if (closesCycle(parentId, kids.mapTo(HashSet()) { it.id }, records)) continue
                val row = record.placeholderRow(kind)
                byId[parentId] = row
                owned[parentId] = row
                placeholders.add(parentId)
                changed = true
            }

            return if (!changed) existing else byId.values.sortedByDescending { it.updatedAt }
        }

        /**
         * Whether [current] changed a field the daemon owns compared to [mine]: the state (as its running
         * flags), the time and the workspace. Title, model, archive and parent are the user-editable ones.
         */
        private fun Conversation.changedDaemonFields(mine: Conversation): Boolean =
            updatedAt != mine.updatedAt || workspaceUri != mine.workspaceUri ||
                isRunning != mine.isRunning || notFullyIdle != mine.notFullyIdle ||
                hasActivity != mine.hasActivity

        /** A placeholder's agent when its record's maps to nothing: its children's, the lowest id's when they differ. */
        private fun deriveAgent(children: List<Conversation>): AgentKind =
            children.map { it.agent }.distinct().singleOrNull() ?: children.minBy { it.id }.agent

        /**
         * Whether a parent row for [parentId] would close a parent cycle: walking the registry's
         * parent chain from it comes back to it or reaches one of its [childIds]. Capped, so bad
         * data always ends.
         */
        private fun closesCycle(parentId: String, childIds: Set<String>, records: Map<String, RegistryChat>): Boolean {
            var cur = records[parentId]?.parentId()
            var hops = 0
            while (cur != null && hops++ < MAX_PARENT_HOPS) {
                if (cur == parentId || cur in childIds) return true
                cur = records[cur]?.parentId()
            }
            return false
        }

        private fun RegistryChat.millis(): Long? = updatedAt.takeIf { it > 0 }
            // updated_at is unix ms (a seconds value from an older daemon is normalized, as the dsh backend does)
            ?.let { if (it < 100_000_000_000L) it * 1000 else it }

        private fun RegistryChat.parentId(): String? {
            val id = id.trim()
            return parent.trim().takeIf { it.isNotEmpty() && it != id }
        }

        private fun RegistryChat.workspaceUri(): String = workspace.trim().takeIf { it.isNotEmpty() }
            ?.let { if (it.startsWith("file://")) it else "file://$it" }.orEmpty()

        /** A new row for this record, or null when its agent is one this app does not know (never guessed). */
        private fun RegistryChat.toConversation(): Conversation? {
            val kind = agentKind(agent) ?: return null
            val id = id.trim()
            val st = state.lowercase()
            val time = millis() ?: System.currentTimeMillis()
            val parentId = parentId()
            val base = Conversation(id = id, sessionId = id, agent = kind)
            return base.copy(
                title = title.ifBlank { base.title },
                modelId = model,
                createdAt = time,
                updatedAt = time,
                isRunning = st == STATE_RUNNING || st == STATE_WAITING,
                notFullyIdle = st == STATE_WAITING,
                hasActivity = st == STATE_RUNNING || st == STATE_WAITING,
                workspaceUri = workspaceUri(),
                parentConversationId = parentId,
                subagentRole = if (parentId != null) SUBAGENT_ROLE else null,
                nestingDepth = if (parentId != null) 1 else 0
            )
        }

        /**
         * The smallest row for a parent that is known to the registry but has no row of its own, so a
         * child can nest under it: its id and title, [kind] (its own agent, or its children's when
         * that maps to nothing), and the record's tree link and state. The fields [daemonRow] owns are
         * filled the same way as [toConversation]'s, so a second merge of the same snapshot is a no-op.
         */
        private fun RegistryChat.placeholderRow(kind: AgentKind): Conversation {
            val id = id.trim()
            val st = state.lowercase()
            val time = millis() ?: System.currentTimeMillis()
            val parentId = parentId()
            return Conversation(
                id = id,
                sessionId = id,
                title = title.ifBlank { id },
                modelId = model,
                agent = kind,
                createdAt = time,
                updatedAt = time,
                isRunning = st == STATE_RUNNING || st == STATE_WAITING,
                notFullyIdle = st == STATE_WAITING,
                hasActivity = st == STATE_RUNNING || st == STATE_WAITING,
                workspaceUri = workspaceUri(),
                parentConversationId = parentId,
                subagentRole = if (parentId != null) SUBAGENT_ROLE else null,
                nestingDepth = if (parentId != null) 1 else 0
            )
        }

        /** The daemon's view of a record on top of [previous]: every daemon-owned field follows the record. */
        private fun RegistryChat.daemonRow(previous: Conversation): Conversation {
            val kind = agentKind(agent) ?: previous.agent
            val st = state.lowercase()
            val parentId = parentId()
            return previous.copy(
                title = title.ifBlank { previous.title },
                modelId = model.ifBlank { previous.modelId },
                agent = kind,
                updatedAt = millis() ?: previous.updatedAt,
                isRunning = st == STATE_RUNNING || st == STATE_WAITING,
                notFullyIdle = st == STATE_WAITING,
                hasActivity = st == STATE_RUNNING || st == STATE_WAITING,
                parentConversationId = parentId,
                workspaceUri = workspaceUri(),
                subagentRole = if (parentId != null) SUBAGENT_ROLE else null,
                nestingDepth = if (parentId != null) 1 else 0
            )
        }

        /**
         * [current] with the daemon's fields from [daemon], keeping what changed since the daemon row
         * [mine] in the user-editable fields (a rename, a model pick, a parent set elsewhere): those are
         * never overwritten by a later pull.
         */
        private fun reconcile(current: Conversation, mine: Conversation, daemon: Conversation): Conversation {
            val title = if (current.title != mine.title) current.title else daemon.title
            val model = if (current.modelId != mine.modelId) current.modelId else daemon.modelId
            val agent = if (current.agent != mine.agent) current.agent else daemon.agent
            val parent = if (current.parentConversationId != mine.parentConversationId) {
                current.parentConversationId
            } else {
                daemon.parentConversationId
            }
            return current.copy(
                title = title,
                modelId = model,
                agent = agent,
                workspaceUri = daemon.workspaceUri,
                updatedAt = daemon.updatedAt,
                isRunning = daemon.isRunning,
                notFullyIdle = daemon.notFullyIdle,
                hasActivity = daemon.hasActivity,
                parentConversationId = parent,
                subagentRole = if (parent != null) SUBAGENT_ROLE else null,
                nestingDepth = if (parent != null) 1 else 0
            )
        }

        /** [known] with a missing parent link filled from the record, or null when there is nothing to fill. */
        private fun RegistryChat.fillParent(known: Conversation): Conversation? {
            if (!known.parentConversationId.isNullOrBlank()) return null
            val parentId = parentId() ?: return null
            return known.copy(
                parentConversationId = parentId,
                subagentRole = known.subagentRole ?: SUBAGENT_ROLE,
                nestingDepth = if (known.nestingDepth == 0) 1 else known.nestingDepth
            )
        }

        /** The app's agent for a daemon agent name; null for one this app does not know (never guessed). */
        private fun agentKind(agent: String): AgentKind? = when (agent.trim().lowercase()) {
            "agy", "antigravity" -> AgentKind.AGY
            "claude", "claude-code" -> AgentKind.CLAUDE
            "opencode" -> AgentKind.OPENCODE
            "codex" -> AgentKind.CODEX
            "dsh" -> AgentKind.DSH
            "local" -> AgentKind.LOCAL
            else -> null
        }
    }
}
