package ai.antigem.companion.runtime

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.data.agent.AgentChatBackend
import ai.antigem.data.agent.ChatHandle
import ai.antigem.data.agent.ChatRegistry
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import java.util.Collections
import java.util.IdentityHashMap

/** Counts-only snapshot of in-memory companion activity. Contains no names, messages, paths or IDs. */
data class CompanionActivitySnapshot(
    val running: Int = 0,
    val approvals: Int = 0,
    val questions: Int = 0,
    val activeWorkers: Int = 0,
    val hubOnline: Boolean = false,
) {
    /** True when at least one chat is waiting for user approval or a question response. */
    val hasPendingAction: Boolean get() = approvals > 0 || questions > 0

    /** True when any chat is actively streaming or waiting on user input. */
    val isBusy: Boolean get() = running > 0 || hasPendingAction

    /** Concise human-readable status line when active, or null when idle. */
    val summaryLine: String?
        get() {
            val parts = ArrayList<String>(4)
            if (approvals > 0) parts += "$approvals approval${if (approvals == 1) "" else "s"}"
            if (questions > 0) parts += "$questions question${if (questions == 1) "" else "s"}"
            if (running > 0) parts += "$running running"
            if (activeWorkers > 0) parts += "$activeWorkers worker${if (activeWorkers == 1) "" else "s"}"
            return if (parts.isEmpty()) null else parts.joinToString(", ")
        }

    /** Compact bounded counts-only text summary for future UI, marked as partial visibility. */
    val summary: String get() = CompanionActivityMapper.summary(this)
}

/**
 * One conversation's summary activity input for the pure mapper.
 *
 * [Conversation.activity] only carries `STREAMING` / `IDLE`; live approval/question activity of
 * the currently attached chat comes from [CompanionBackendLive] (registered backends) or the
 * unregistered current chat entry supplied to [CompanionActivityMapper.merge].
 */
data class CompanionActivityEntry(
    val id: String,
    val activity: ChatActivity,
    val agent: AgentKind,
    val parentConversationId: String? = null,
)

/**
 * Identity link between a registry chat handle and the backend that serves it.
 * [backendToken] is compared by reference identity (`===`), so two different backend instances
 * are never merged, while every conversation listed by the same backend instance shares one token.
 */
data class CompanionChatHandle(
    val id: String,
    val backendToken: Any,
    val agent: AgentKind,
    val parentConversationId: String? = null,
)

/**
 * Live activity of one distinct backend instance, read from its `currentConversation` and
 * `activity` flows. [currentConversationId] is the only conversation this activity may be
 * attributed to; null means the backend currently has no attached conversation.
 */
data class CompanionBackendLive(
    val backendToken: Any,
    val currentConversationId: String?,
    val activity: ChatActivity,
)

/**
 * Lifecycle-aware observer of the app's in-memory companion activity.
 *
 * Sources (all public, lifecycle-bound with [collectAsStateWithLifecycle]):
 * - [ChatViewModel.allConversations] and [ChatViewModel.systemConnectionState] (the same
 *   sources as [ai.antigem.data.agent.ChatCompletionMonitor]): summaries and `isHubOnline`
 * - [ChatViewModel.chatRegistry]`.chats`: the registered chat handles
 * - one dynamic subscription per distinct registered backend to its `currentConversation` and
 *   `activity` StateFlows (deduplicated by backend identity and cancelled when the backend is no
 *   longer in the registry, or when the lifecycle drops below STARTED)
 * - [ChatViewModel.currentConversation] and [ChatViewModel.chatActivity] for the current chat
 *   when it is not registered in the registry yet
 *
 * No message/prompt reads, model calls, disk writes, polling or success/error inference happen
 * here.
 */
@Composable
fun rememberCompanionActivitySnapshot(viewModel: ChatViewModel): CompanionActivitySnapshot {
    val conversations by viewModel.allConversations.collectAsStateWithLifecycle()
    val connection by viewModel.systemConnectionState.collectAsStateWithLifecycle()
    val registryChats by viewModel.chatRegistry.chats.collectAsStateWithLifecycle()
    val currentConversation by viewModel.currentConversation.collectAsStateWithLifecycle()
    val currentActivity by viewModel.chatActivity.collectAsStateWithLifecycle()

    val liveBackends by remember(viewModel) { observeBackendActivities(viewModel.chatRegistry) }
        .collectAsStateWithLifecycle(initialValue = emptyList<CompanionBackendLive>())

    val summaries = remember(conversations) {
        conversations.map { conversation ->
            CompanionActivityEntry(
                id = conversation.id,
                activity = conversation.activity,
                agent = conversation.agent,
                parentConversationId = conversation.parentConversationId,
            )
        }
    }
    val handles = remember(registryChats) {
        registryChats.mapValues { (_, handle) ->
            CompanionChatHandle(
                id = handle.id,
                backendToken = handle.backend,
                agent = handle.agent,
                parentConversationId = handle.conversation?.parentConversationId,
            )
        }
    }
    val unregisteredCurrent = remember(currentConversation, currentActivity) {
        val conversation = currentConversation
        if (conversation == null || conversation.id.isBlank()) {
            null
        } else {
            CompanionActivityEntry(
                id = conversation.id,
                activity = currentActivity,
                agent = conversation.agent,
                parentConversationId = conversation.parentConversationId,
            )
        }
    }

    return CompanionActivityMapper.merge(
        summaries = summaries,
        handles = handles,
        liveBackends = liveBackends,
        unregisteredCurrent = unregisteredCurrent,
        hubOnline = connection.isHubOnline,
    )
}

/**
 * One subscription per distinct backend instance: subscribes to a backend's
 * `currentConversation` + `activity` only while that backend owns at least one handle in
 * [ChatRegistry.chats], and switches/cancels subscriptions as the registry changes.
 */
@OptIn(ExperimentalCoroutinesApi::class)
private fun observeBackendActivities(chatRegistry: ChatRegistry): Flow<List<CompanionBackendLive>> =
    chatRegistry.chats.flatMapLatest { chats ->
        val backends = distinctBackends(chats)
        if (backends.isEmpty()) {
            flowOf(emptyList())
        } else {
            val flows = backends.map { backend ->
                combine(backend.currentConversation, backend.activity) { conversation, activity ->
                    CompanionBackendLive(
                        backendToken = backend,
                        currentConversationId = conversation?.id?.takeIf { it.isNotBlank() },
                        activity = activity,
                    )
                }
            }
            combine(flows) { statuses: Array<CompanionBackendLive> -> statuses.toList() }
        }
    }.distinctUntilChanged()

/** Distinct backend instances (by reference identity) behind the registry handles, in map order. */
private fun distinctBackends(chats: Map<String, ChatHandle>): List<AgentChatBackend> {
    val seen = Collections.newSetFromMap(IdentityHashMap<AgentChatBackend, Boolean>())
    val out = ArrayList<AgentChatBackend>()
    for (handle in chats.values) {
        val backend = handle.backend
        if (seen.add(backend)) out += backend
    }
    return out
}

/**
 * Pure mapper and bounded text formatter for [CompanionActivitySnapshot].
 */
object CompanionActivityMapper {
    /**
     * Upper bound of [summary] for non-negative Int counts (10 digits each + fixed labels and the
     * partial-visibility prefix).
     */
    const val MAX_SUMMARY_LENGTH: Int = 160

    /**
     * Merges conversation summaries with live backend activity.
     *
     * Live attribution rules:
     * - Backends are deduplicated by identity (`backendToken ===`).
     * - A live backend's [CompanionBackendLive.activity] is assigned ONLY to the conversation id
     *   equal to its [CompanionBackendLive.currentConversationId], and only when that id's
     *   [CompanionChatHandle] points to the same backend token (`===`). A shared backend's
     *   activity is never copied to its other listed conversations.
     * - [unregisteredCurrent] (the current chat from `viewModel.currentConversation` +
     *   `viewModel.chatActivity`) is used only when its id has no handle in [handles].
     * - Live activity overrides summary activity for the matched id, including `IDLE` (a live
     *   idle wins over a stale running summary).
     * - Summary and handle parent links are preserved, and offline Antigravity (`AGY`) activity
     *   is excluded when [hubOnline] is false.
     *
     * Summary accounting:
     * - Duplicate ids are merged with precedence
     *   `WAITING_APPROVAL` > `WAITING_QUESTION` > `STREAMING` > `IDLE`, then live activity
     *   overrides the merged summary for that id.
     * - Each active id lands in exactly one bucket: `running` (STREAMING), `approvals`
     *   (WAITING_APPROVAL) or `questions` (WAITING_QUESTION).
     * - `activeWorkers` is the subset of counted active ids (after dedup and offline exclusion)
     *   with a valid parent link (`parentConversationId` non-blank and not the id itself).
     */
    fun merge(
        summaries: List<CompanionActivityEntry>,
        handles: Map<String, CompanionChatHandle> = emptyMap(),
        liveBackends: List<CompanionBackendLive> = emptyList(),
        unregisteredCurrent: CompanionActivityEntry? = null,
        hubOnline: Boolean,
    ): CompanionActivitySnapshot {
        // 1. Deduplicate live backends by identity and attribute only to the matching handle id.
        val liveById = LinkedHashMap<String, ChatActivity>()
        for (live in distinctLiveByIdentity(liveBackends)) {
            val id = live.currentConversationId?.takeIf { it.isNotEmpty() } ?: continue
            val handle = handles[id] ?: continue
            if (handle.backendToken !== live.backendToken) continue
            val existing = liveById[id]
            if (existing == null || priority(live.activity) > priority(existing)) {
                liveById[id] = live.activity
            }
        }

        // 2. The unregistered current chat may use the routed viewModel.chatActivity only when
        //    the registry has no handle for that id (otherwise the backend flow is authoritative).
        val current = unregisteredCurrent?.takeIf { it.id.isNotEmpty() && it.id !in handles }
        if (current != null) {
            val existing = liveById[current.id]
            if (existing == null || priority(current.activity) > priority(existing)) {
                liveById[current.id] = current.activity
            }
        }

        // 3. Merge summaries by id (highest activity wins, worker links are kept).
        val merged = LinkedHashMap<String, MergedEntry>()
        for (entry in summaries) {
            if (entry.id.isEmpty()) continue
            val fromHandle = handles[entry.id]?.let { isWorkerLink(entry.id, it.parentConversationId) } == true
            val fromCurrent = current?.takeIf { it.id == entry.id }?.let { isWorkerLink(entry.id, it.parentConversationId) } == true
            val isWorker = isWorkerLink(entry.id, entry.parentConversationId) || fromHandle || fromCurrent
            val existing = merged[entry.id]
            if (existing == null) {
                merged[entry.id] = MergedEntry(
                    activity = entry.activity,
                    agent = entry.agent,
                    isWorker = isWorker,
                )
            } else {
                val existingPriority = priority(existing.activity)
                val newPriority = priority(entry.activity)
                merged[entry.id] = MergedEntry(
                    activity = if (newPriority > existingPriority) entry.activity else existing.activity,
                    agent = if (newPriority > existingPriority) entry.agent else existing.agent,
                    isWorker = existing.isWorker || isWorker,
                )
            }
        }

        // 4. Overlay live activity (or add a live-only id that has no summary yet).
        for ((id, liveActivity) in liveById) {
            val existing = merged[id]
            val handle = handles[id]
            if (existing != null) {
                merged[id] = MergedEntry(
                    activity = liveActivity,
                    agent = handle?.agent ?: existing.agent,
                    isWorker = existing.isWorker ||
                        (handle != null && isWorkerLink(id, handle.parentConversationId)) ||
                        (current != null && current.id == id && isWorkerLink(id, current.parentConversationId)),
                )

            } else {
                val agent = handle?.agent ?: current?.takeIf { it.id == id }?.agent ?: continue
                val parentId = handle?.parentConversationId
                    ?: current?.takeIf { it.id == id }?.parentConversationId
                merged[id] = MergedEntry(
                    activity = liveActivity,
                    agent = agent,
                    isWorker = isWorkerLink(id, parentId),
                )
            }
        }

        // 5. Count visible active ids, suppressing offline AGY activity.
        var running = 0
        var approvals = 0
        var questions = 0
        var activeWorkers = 0
        for (entry in merged.values) {
            if (!entry.activity.isActive) continue
            // Offline Antigravity activity is stale: require hubOnline for AGY entries.
            if (entry.agent == AgentKind.AGY && !hubOnline) continue
            when (entry.activity) {
                ChatActivity.WAITING_APPROVAL -> approvals++
                ChatActivity.WAITING_QUESTION -> questions++
                ChatActivity.STREAMING -> running++
                ChatActivity.IDLE -> Unit
            }
            if (entry.isWorker) activeWorkers++
        }
        return CompanionActivitySnapshot(
            running = running,
            approvals = approvals,
            questions = questions,
            activeWorkers = activeWorkers,
            hubOnline = hubOnline,
        )
    }

    /**
     * Maps raw summary entries only (no live registry data). Kept for callers/tests that do not
     * have backend handles; equivalent to [merge] with no handles, live backends or current chat.
     */
    fun map(
        entries: List<CompanionActivityEntry>,
        hubOnline: Boolean,
    ): CompanionActivitySnapshot = merge(
        summaries = entries,
        handles = emptyMap(),
        liveBackends = emptyList(),
        unregisteredCurrent = null,
        hubOnline = hubOnline,
    )

    /** Projects [Conversation] summaries onto [CompanionActivityEntry] and maps them. */
    fun fromConversations(
        conversations: List<Conversation>,
        hubOnline: Boolean,
    ): CompanionActivitySnapshot = map(
        entries = conversations.map { conversation ->
            CompanionActivityEntry(
                id = conversation.id,
                activity = conversation.activity,
                agent = conversation.agent,
                parentConversationId = conversation.parentConversationId,
            )
        },
        hubOnline = hubOnline,
    )

    /**
     * Compact, bounded, counts-only summary explicitly marked as partial visibility (a chat whose
     * backend is not attached/registered cannot expose a pending approval or question, so counts
     * are only the known waiting chats, never a claim of completeness).
     *
     * Contains no conversation names, messages, paths or IDs, and its length is at most
     * [MAX_SUMMARY_LENGTH].
     *
     * Format:
     * `known counts only (visibility incomplete): running=<n> approvals=<n> questions=<n> workers=<n> hub=<online|offline>`
     */
    fun summary(snapshot: CompanionActivitySnapshot): String {
        val running = snapshot.running.coerceAtLeast(0)
        val approvals = snapshot.approvals.coerceAtLeast(0)
        val questions = snapshot.questions.coerceAtLeast(0)
        val workers = snapshot.activeWorkers.coerceAtLeast(0)
        val hub = if (snapshot.hubOnline) "online" else "offline"
        return "known counts only (visibility incomplete): running=$running approvals=$approvals " +
            "questions=$questions workers=$workers hub=$hub"
    }

    private fun distinctLiveByIdentity(liveBackends: List<CompanionBackendLive>): List<CompanionBackendLive> {
        val seen = Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())
        val out = ArrayList<CompanionBackendLive>()
        for (live in liveBackends) {
            if (seen.add(live.backendToken)) out += live
        }
        return out
    }

    private fun isWorkerLink(id: String, parentConversationId: String?): Boolean {
        if (parentConversationId.isNullOrBlank()) return false
        return parentConversationId != id
    }

    private fun priority(activity: ChatActivity): Int = when (activity) {
        ChatActivity.IDLE -> 0
        ChatActivity.STREAMING -> 1
        ChatActivity.WAITING_QUESTION -> 2
        ChatActivity.WAITING_APPROVAL -> 3
    }

    private data class MergedEntry(
        val activity: ChatActivity,
        val agent: AgentKind,
        val isWorker: Boolean,
    )
}
