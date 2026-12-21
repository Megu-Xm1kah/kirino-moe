package ai.antigem.data.remote

import ai.antigem.data.agent.CloudHttpPool
import ai.antigem.data.agent.dsh.CloudCooldownTracker
import ai.antigem.data.agent.dsh.DshJson
import ai.antigem.data.agent.dsh.DshPreferences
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
    private val remote: () -> Pair<String, String> = { DshPreferences.remoteSnapshot() }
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

    /** The rows this merge wrote, as it last wrote them (id → row), and the bridge host they belong to. */
    private val owned = HashMap<String, Conversation>()
    private var ownedHost = ""
    /** Ids whose merged row was deleted in the app: not resurrected while the daemon still lists them. */
    private val forgotten = HashSet<String>()

    /** The bridge base URL and token, or null when the remote bridge is not configured. */
    private fun configured(): Pair<HttpUrl, String>? {
        val (url, token) = remote()
        if (token.isBlank()) return null
        val base = dshRemoteBaseUrl(url) ?: return null
        return base to token
    }

    /** The daemon's snapshot, or null when it is not configured/reachable (logged, never thrown). */
    suspend fun snapshot(): CloudOrchSnapshot? = withContext(Dispatchers.IO) {
        val (base, token) = configured() ?: return@withContext null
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
        val (base, token) = configured() ?: return false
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
     * Ownership: rows this merge created are tracked (with the exact row it wrote) and refreshed on
     * every pull (title, model, state, updatedAt, parent), removed when their record leaves the
     * snapshot, and dropped wholesale when the configured bridge host changes. A row this merge does
     * not own is never overwritten: at most its missing parent link is filled. A row another backend
     * lists ([isOwnedElsewhere]) is never shadowed.
     */
    @Synchronized
    fun mergeConversations(
        existing: List<Conversation>,
        registry: List<RegistryChat>,
        isOwnedElsewhere: (String) -> Boolean = { false }
    ): List<Conversation> {
        val host = CloudCooldownTracker.hostKeyFor(remote().first)
        var base = existing
        if (host != ownedHost) {
            // another bridge host (or none): the previous host's merged rows are not these chats
            val stale = owned.keys.toSet()
            if (stale.isNotEmpty()) base = existing.filterNot { it.id in stale }
            owned.clear()
            forgotten.clear()
            ownedHost = host
        }
        return mergeOwned(base, registry, owned, forgotten, isOwnedElsewhere)
    }

    /** Stores the snapshot's unacked entries in [inbox] (deduped, newest first). Nothing is acked here. */
    fun storeInbox(entries: List<InboxEntry>) {
        _inbox.value = entries
            .filter { !it.acked && it.id.isNotBlank() }
            .distinctBy { it.id }
            .sortedByDescending { it.createdAt }
    }

    /**
     * One pull: stores the snapshot's unacked inbox and merges its registry. Nothing is acked here: the
     * daemon acks a callback when it delivers it (`RunCallbacks`), not when the phone has seen it.
     */
    suspend fun pullOnce(mergeRegistry: (List<RegistryChat>) -> Unit) {
        val snap = snapshot() ?: return
        storeInbox(snap.inbox)
        mergeRegistry(snap.registry)
    }

    /**
     * Pulls every [intervalMs] while [autoConnect] allows it and a remote bridge is configured, in
     * [scope]. [mergeRegistry] runs with the registry chats of one snapshot; the pull is idempotent, so
     * overlapping ticks are harmless.
     */
    fun startPeriodicSync(
        scope: CoroutineScope,
        autoConnect: () -> Boolean = { true },
        intervalMs: Long = DEFAULT_INTERVAL_MS,
        mergeRegistry: (List<RegistryChat>) -> Unit
    ): Job = scope.launch {
        while (currentCoroutineContext().isActive) {
            // auto-connect off: never dial the host behind the user's back (as DshChatBackend's loops)
            if (autoConnect() && configured() != null) {
                try {
                    pullOnce(mergeRegistry)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "pull: ${e.message}")
                }
            }
            delay(intervalMs)
        }
    }

    companion object {
        /**
         * The pure merge behind [mergeConversations]: [owned] maps each id this merge owns to the row it
         * last wrote, [forgotten] holds ids deleted in the app. Only owned rows are refreshed/removed;
         * foreign rows are left alone apart from a missing parent link.
         */
        internal fun mergeOwned(
            existing: List<Conversation>,
            registry: List<RegistryChat>,
            owned: MutableMap<String, Conversation>,
            forgotten: MutableSet<String> = HashSet(),
            isOwnedElsewhere: (String) -> Boolean = { false }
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
                val mine = owned[id] ?: continue
                val current = byId[id]
                if (current == null || current != mine) {
                    // deleted in the app, or replaced by the backend that really owns it: never touch it again
                    owned.remove(id)
                    if (current == null) forgotten.add(id)
                    continue
                }
                val record = records[id]
                if (record == null || isOwnedElsewhere(id)) {
                    byId.remove(id)
                    owned.remove(id)
                    changed = true
                    continue
                }
                val refreshed = record.refresh(current)
                if (refreshed != current) {
                    byId[id] = refreshed
                    owned[id] = refreshed
                    changed = true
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

            return if (!changed) existing else byId.values.sortedByDescending { it.updatedAt }
        }

        private fun RegistryChat.millis(): Long? = updatedAt.takeIf { it > 0 }
            // updated_at is unix ms (a seconds value from an older daemon is normalized, as the dsh backend does)
            ?.let { if (it < 100_000_000_000L) it * 1000 else it }

        private fun RegistryChat.parentId(): String? = parent.trim().takeIf { it.isNotEmpty() && it != id }

        private fun RegistryChat.toConversation(): Conversation? {
            val kind = agentKind(agent) ?: return null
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
                workspaceUri = workspace.trim().takeIf { it.isNotEmpty() }
                    ?.let { if (it.startsWith("file://")) it else "file://$it" }.orEmpty(),
                parentConversationId = parentId,
                subagentRole = if (parentId != null) "subagent" else null,
                nestingDepth = if (parentId != null) 1 else 0
            )
        }

        /** [current] (a row this merge owns) with the record's live fields. */
        private fun RegistryChat.refresh(current: Conversation): Conversation {
            val st = state.lowercase()
            val parentId = parentId()
            return current.copy(
                title = title.ifBlank { current.title },
                modelId = model.ifBlank { current.modelId },
                updatedAt = millis() ?: current.updatedAt,
                isRunning = st == STATE_RUNNING || st == STATE_WAITING,
                notFullyIdle = st == STATE_WAITING,
                hasActivity = st == STATE_RUNNING || st == STATE_WAITING,
                parentConversationId = parentId,
                subagentRole = if (parentId != null) "subagent" else null,
                nestingDepth = if (parentId != null) 1 else 0
            )
        }

        /** [known] with a missing parent link filled from the record, or null when there is nothing to fill. */
        private fun RegistryChat.fillParent(known: Conversation): Conversation? {
            if (!known.parentConversationId.isNullOrBlank()) return null
            val parentId = parentId() ?: return null
            return known.copy(
                parentConversationId = parentId,
                subagentRole = known.subagentRole ?: "subagent",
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
            "fx" -> AgentKind.FX
            "local" -> AgentKind.LOCAL
            else -> null
        }
    }
}
