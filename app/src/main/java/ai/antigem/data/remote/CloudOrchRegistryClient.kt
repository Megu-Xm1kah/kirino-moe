package ai.antigem.data.remote

import ai.antigem.data.agent.CloudHttpPool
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
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody

private const val TAG = "CloudOrch"

/** `GET /api/cloud-orch/snapshot` (docs/ORCH-CONTRACT.md §5). */
private const val SNAPSHOT_PATH = "/api/cloud-orch/snapshot"

/** `POST /api/cloud-orch/ack`, body `{"ids":["cb_1"]}`. */
private const val ACK_PATH = "/api/cloud-orch/ack"

/** How often the registry is pulled while a remote bridge is configured. */
private const val DEFAULT_INTERVAL_MS = 30_000L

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
 * The app side of the daemon's cloud-orchestration registry (docs/ORCH-CONTRACT.md §5, lane E): pulls
 * `GET /api/cloud-orch/snapshot` and acks inbox entries with `POST /api/cloud-orch/ack`, over the same
 * remote bridge URL/token and HTTP pool as [ai.antigem.data.agent.dsh.DshBridgeClient].
 *
 * Nothing here throws into the chat: without a remote bridge, or on any network/HTTP error, a pull
 * returns null (logged) and the next tick tries again. Registry chats merge into the app's chat list
 * idempotently by chat id ([mergeConversations]); callbacks wait in [inbox] and are acked only after
 * they were stored there ([storeInbox]).
 */
class CloudOrchRegistryClient(private val prefs: DshPreferences? = null) {
    // a periodic pull: bounded like DshBridgeClient's quick reads, so an unreachable box never holds it long
    private val client = CloudHttpPool.client(connectTimeoutSec = 15, readTimeoutSec = 20, writeTimeoutSec = 15)
    private val jsonType = "application/json".toMediaType()

    private val _inbox = MutableStateFlow<List<InboxEntry>>(emptyList())

    /**
     * The callbacks the daemon sent, newest first. Entries stay here after their ack (the daemon merely
     * stops resending them) so a screen can still show them; nothing in this lane reads it yet.
     */
    val inbox: StateFlow<List<InboxEntry>> = _inbox.asStateFlow()

    /** The configured remote bridge URL/token: the given prefs, else the process-wide snapshot background callers read. */
    private fun remote(): Pair<String, String> {
        val p = prefs
        return if (p != null) p.remoteUrl.value.trim() to p.remoteToken.value.trim()
        else DshPreferences.remoteSnapshot().let { it.first.trim() to it.second.trim() }
    }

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

    /** Acks inbox [ids] on the daemon (best effort): true when nothing needed sending or it was accepted. */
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
     * [existing] plus every registry chat whose id is unknown. An existing conversation is never replaced:
     * its only possible change is filling a missing [Conversation.parentConversationId]. A chat is created
     * once, so its time never moves afterwards (the same steady time the cloud sync keeps).
     */
    fun mergeConversations(existing: List<Conversation>, registry: List<RegistryChat>): List<Conversation> {
        if (registry.isEmpty()) return existing
        val byId = existing.associateBy { it.id }.toMutableMap()
        var changed = false
        for (record in registry) {
            val id = record.id.trim()
            if (id.isEmpty()) continue
            val known = byId[id]
            if (known == null) {
                byId[id] = record.toConversation()
                changed = true
            } else if (known.parentConversationId.isNullOrBlank()) {
                val parent = record.parent.trim().takeIf { it.isNotEmpty() && it != id } ?: continue
                byId[id] = known.copy(parentConversationId = parent)
                changed = true
            }
        }
        return if (!changed) existing else byId.values.sortedByDescending { it.updatedAt }
    }

    /**
     * Stores the unacked entries in [inbox] (deduped by id) and returns the ids that are stored, so the
     * caller acks them only after this succeeded.
     */
    fun storeInbox(entries: List<InboxEntry>): List<String> {
        val unacked = entries.filter { !it.acked && it.id.isNotBlank() }
        if (unacked.isEmpty()) return emptyList()
        _inbox.update { held ->
            val byId = held.associateBy { it.id }.toMutableMap()
            var changed = false
            for (entry in unacked) {
                if (byId.put(entry.id, entry) == null) changed = true
            }
            if (!changed) held else byId.values.sortedByDescending { it.createdAt }
        }
        return unacked.map { it.id }
    }

    /** One pull: merges the registry through [mergeRegistry], then stores and acks the inbox. */
    suspend fun pullOnce(mergeRegistry: (List<RegistryChat>) -> Unit) {
        val snap = snapshot() ?: return
        mergeRegistry(snap.registry)
        ack(storeInbox(snap.inbox))
    }

    /**
     * Pulls every [intervalMs] while a remote bridge is configured, in [scope]. [mergeRegistry] runs with
     * the registry chats of one snapshot; the pull is idempotent, so overlapping ticks are harmless.
     */
    fun startPeriodicSync(
        scope: CoroutineScope,
        intervalMs: Long = DEFAULT_INTERVAL_MS,
        mergeRegistry: (List<RegistryChat>) -> Unit
    ): Job = scope.launch {
        while (currentCoroutineContext().isActive) {
            if (configured() != null) {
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

    private fun RegistryChat.toConversation(): Conversation {
        val st = state.lowercase()
        // updated_at is unix ms (a seconds value from an older daemon is normalized, as the dsh backend does)
        val time = updatedAt.takeIf { it > 0 }
            ?.let { if (it < 100_000_000_000L) it * 1000 else it }
            ?: System.currentTimeMillis()
        val parentId = parent.trim().takeIf { it.isNotEmpty() && it != id }
        val base = Conversation(id = id, sessionId = id, agent = agentKind(agent))
        return base.copy(
            title = title.ifBlank { base.title },
            modelId = model,
            createdAt = time,
            updatedAt = time,
            isRunning = st == "running" || st == "waiting",
            notFullyIdle = st == "waiting",
            hasActivity = st == "running" || st == "waiting",
            workspaceUri = workspace.trim().takeIf { it.isNotEmpty() }
                ?.let { if (it.startsWith("file://")) it else "file://$it" }.orEmpty(),
            parentConversationId = parentId,
            subagentRole = if (parentId != null) "subagent" else null,
            nestingDepth = if (parentId != null) 1 else 0
        )
    }

    private fun agentKind(agent: String): AgentKind =
        AgentKind.entries.firstOrNull { it.name.equals(agent.trim(), ignoreCase = true) } ?: AgentKind.AGY
}
