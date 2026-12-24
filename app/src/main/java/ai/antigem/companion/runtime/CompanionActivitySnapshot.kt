package ai.antigem.companion.runtime

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.Conversation
import ai.antigem.ui.chat.ChatViewModel

/** Counts-only snapshot of in-memory companion activity. Contains no names, messages, paths or IDs. */
data class CompanionActivitySnapshot(
    val running: Int = 0,
    val approvals: Int = 0,
    val questions: Int = 0,
    val activeWorkers: Int = 0,
    val hubOnline: Boolean = false,
) {
    /** Compact bounded counts-only text summary for future UI. */
    val summary: String get() = CompanionActivityMapper.summary(this)
}

/**
 * One conversation's activity input for the pure mapper.
 *
 * [Conversation.activity] only carries `STREAMING` / `IDLE`, so the runtime projection uses
 * [CompanionActivityMapper.fromConversations]; the entry type lets the mapper (and tests) handle
 * `WAITING_APPROVAL` and `WAITING_QUESTION` once a richer summary is available.
 */
data class CompanionActivityEntry(
    val id: String,
    val activity: ChatActivity,
    val agent: AgentKind,
    val parentConversationId: String? = null,
)

/**
 * Lifecycle-aware observer of the app's in-memory conversation activity.
 *
 * It reads the same public sources as [ai.antigem.data.agent.ChatCompletionMonitor] and hands them
 * to [CompanionActivityMapper]: [ChatViewModel.allConversations] (already filtered to enabled
 * agents and deduplicated per id by the view model) and
 * [ChatViewModel.systemConnectionState] for `isHubOnline`.
 *
 * No model calls, disk access, polling, or success/error inference are performed.
 */
@Composable
fun rememberCompanionActivitySnapshot(viewModel: ChatViewModel): CompanionActivitySnapshot {
    val conversations by viewModel.allConversations.collectAsStateWithLifecycle()
    val connection by viewModel.systemConnectionState.collectAsStateWithLifecycle()
    return CompanionActivityMapper.fromConversations(
        conversations = conversations,
        hubOnline = connection.isHubOnline,
    )
}

/**
 * Pure mapper and bounded text formatter for [CompanionActivitySnapshot].
 */
object CompanionActivityMapper {
    /** Upper bound of [summary] for non-negative Int counts (10 digits each + fixed labels). */
    const val MAX_SUMMARY_LENGTH: Int = 96

    /**
     * Maps raw conversation activity to counts.
     *
     * Rules:
     * - Distinct conversation IDs only; duplicate entries for one id are merged with approval
     *   precedence: `WAITING_APPROVAL` > `WAITING_QUESTION` > `STREAMING` > `IDLE`.
     * - A conversation counts only while active (`activity != IDLE`). Each active ID lands in
     *   exactly one bucket: `running` (STREAMING), `approvals` (WAITING_APPROVAL) or `questions`
     *   (WAITING_QUESTION).
     * - Offline AGY activity is stale and excluded completely: when [hubOnline] is false, entries
     *   with `agent == AgentKind.AGY` are ignored (same rule as `ChatCompletionMonitor`).
     * - `activeWorkers` is the subset of counted active IDs (after dedup and offline exclusion)
     *   that have a valid parent link (`parentConversationId` non-blank and not the entry's own id),
     *   regardless of which activity bucket they are in.
     */
    fun map(
        entries: List<CompanionActivityEntry>,
        hubOnline: Boolean,
    ): CompanionActivitySnapshot {
        val merged = LinkedHashMap<String, MergedEntry>()
        for (entry in entries) {
            if (entry.id.isEmpty()) continue
            val isWorker = isWorkerLink(entry.id, entry.parentConversationId)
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
                val activity = if (newPriority > existingPriority) entry.activity else existing.activity
                val agent = if (newPriority > existingPriority) entry.agent else existing.agent
                merged[entry.id] = MergedEntry(
                    activity = activity,
                    agent = agent,
                    isWorker = existing.isWorker || isWorker,
                )
            }
        }

        var running = 0
        var approvals = 0
        var questions = 0
        var activeWorkers = 0
        for (entry in merged.values) {
            if (!entry.activity.isActive) continue
            // Offline Antigravity summaries can stay RUNNING after the hub drops: ignore them.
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
     * Compact, bounded, counts-only summary. Contains no conversation names, messages, paths or
     * IDs, and its length is at most [MAX_SUMMARY_LENGTH].
     *
     * Format: `running=<n> approvals=<n> questions=<n> workers=<n> hub=<online|offline>`
     */
    fun summary(snapshot: CompanionActivitySnapshot): String {
        val running = snapshot.running.coerceAtLeast(0)
        val approvals = snapshot.approvals.coerceAtLeast(0)
        val questions = snapshot.questions.coerceAtLeast(0)
        val workers = snapshot.activeWorkers.coerceAtLeast(0)
        val hub = if (snapshot.hubOnline) "online" else "offline"
        return "running=$running approvals=$approvals questions=$questions workers=$workers hub=$hub"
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
