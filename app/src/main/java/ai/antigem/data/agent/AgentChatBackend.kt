package ai.antigem.data.agent

import ai.antigem.data.remote.dto.AskQuestionResponseItemDto
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.domain.model.ToolCall
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Chat lifecycle every agent backend (Antigravity, Claude Code) implements. */
interface AgentChatBackend {
    val kind: AgentKind
    val conversations: StateFlow<List<Conversation>>
    val currentConversation: StateFlow<Conversation?>
    val messages: StateFlow<List<ChatMessage>>
    val isStreaming: StateFlow<Boolean>

    /**
     * What the chat on screen is doing, as one state: streaming, or waiting on a tool approval or a question
     * ([ChatActivity]). A backend with approval/question state of its own overrides it; the default maps [isStreaming].
     */
    val activity: StateFlow<ChatActivity>
        get() = StreamingChatActivity(isStreaming)
    val isLoadingConversation: StateFlow<Boolean>
    val conversationError: StateFlow<String?>

    fun startNewChat()
    fun selectConversation(id: String)
    fun sendMessage(content: String)

    /**
     * Sends [content] with exactly [attachments], and never reads, changes or clears the attachments the user is
     * adding in the input box (the one-argument [sendMessage] takes those). For prompts sent by another agent, which
     * brings its own files.
     *
     * Returns true when the backend took the message, false when it refused it (busy, not available, the model does
     * not take these attachments, the chat is not this backend's): the backend reports the reason itself.
     */
    fun sendMessage(content: String, attachments: List<ChatAttachment>): Boolean
    fun stopStreaming()
    fun deleteConversation(id: String)
    fun forkConversation(id: String)
    fun retryConnections()
    fun onAppForegrounded()

    /**
     * The id a project checkpoint of this user [message] was saved under (see ProjectCheckpoints.beforeTurn), or null
     * when the message has none.
     */
    fun checkpointKey(message: ChatMessage): String? = message.checkpointKey

    /**
     * Chat [id] (the open one) has older messages that are not loaded: a long chat opens on its newest part, and the
     * chat screen asks for more with [loadOlder] when its list comes near the top of what is loaded.
     */
    fun hasOlderHistory(id: String): Boolean = false

    /** Loads older messages of the open chat (they come before the loaded ones in [messages]); does nothing when there are none or a load runs. */
    fun loadOlder() {}

    /**
     * The open chat holds much more than its newest part (it was scrolled far up, or it ran for hours): back to that
     * part, so its memory does not keep growing. The chat screen calls it while it shows the end of the chat and no
     * reply runs; does nothing when the chat is small, busy or loading.
     */
    fun trimToNewest() {}

    /**
     * A card of the open chat whose output came cut ([ToolCall.detailPending]: a preview, or Antigravity's step without
     * its detail) was opened: read that one result in full and show it. Does nothing for an agent without previews.
     */
    fun requestToolDetail(toolCall: ai.antigem.domain.model.ToolCall) {}

    // ------------------------------------------------------------------ live control surface
    // What the long-lived consumers (JarvisDriver, JarvisTasks, ChatMcp) drive a chat with, whichever agent
    // runs it. Every member has a default, so a backend adopts one at a time and keeps working meanwhile.

    /** The models this backend offers now (empty: it lists none). */
    val availableModels: StateFlow<List<AiModel>> get() = NO_MODELS

    /** The model the next turn uses. */
    val selectedModelId: StateFlow<String> get() = NO_MODEL

    /** Picks the model of the next turn (a no-op for a backend that cannot switch). */
    fun selectModel(modelId: String) {}

    /** Whether this backend's chat is working on a turn right now (the default reads [isStreaming]). */
    val isCurrentChatActivelyRunning: StateFlow<Boolean> get() = isStreaming

    /** Whether the harness is in plan mode, where it has one. */
    val planMode: StateFlow<Boolean> get() = NOT_PLAN_MODE

    /** The chat's permission mode, where the harness has one. */
    val permissionMode: StateFlow<String> get() = NO_MODE

    /** Messages waiting for the running turn to end. */
    val queuedMessages: StateFlow<List<QueuedMessage>> get() = NO_QUEUE

    /** Starts (or resumes) the backend's connection. */
    fun start() {}

    /** Stops the backend and releases what it holds. */
    fun stop() {}

    /** Stops listening but keeps the backend (a kept chat reattaches later). */
    fun detach() {}

    /** Sends queued message [id] now, ahead of the rest. */
    fun sendQueuedNow(id: String) {}

    /** Drops queued message [id]. */
    fun deleteQueued(id: String) {}

    /** Allows the action a waiting approval asks about, once. */
    fun approveTool(toolCall: ToolCall) {}

    /** Rejects a waiting approval, with an optional reason for the agent. */
    fun rejectTool(toolCall: ToolCall, reason: String? = null) {}

    /** Answers a waiting choice question. */
    fun submitChoices(toolCall: ToolCall, responses: List<AskQuestionResponseItemDto>) {}

    /** Switches the chat to plan mode, where the harness has one. */
    fun setPlanMode(on: Boolean) {}

    /** Switches the chat's permission mode. */
    fun setPermissionMode(mode: String) {}

    /** Picks the reasoning effort of the selected model. */
    fun selectEffort(effort: String) {}

    /** Picks the reasoning effort ([level] null: the model's default). */
    fun setEffort(level: String?) {}

    /** The efforts [modelId] supports (empty: unknown or none). */
    fun effortsOf(modelId: String): List<String> = emptyList()

    /** Sets the workspace of a chat that has not started yet. */
    fun setWorkspaceOfNewChat(path: String) {}

    /**
     * Creates the chat now and returns its session id, for a backend whose agent names the session on creation
     * (a task or driver knows its id before the first turn). The default refuses: most agents name it later.
     */
    suspend fun createChatNow(projectPath: String? = null, modelId: String? = null): String =
        error("${kind.name.lowercase()} cannot create a chat before its first turn")

    /** Re-reads the agent's thread list (Codex). */
    suspend fun refreshThreads() {}

    /** Switches the model of chat [id] on a live backend. */
    suspend fun switchModelOf(id: String, modelId: String): Result<Unit> =
        Result.failure(UnsupportedOperationException("${kind.name.lowercase()} cannot switch a chat's model"))

    /** Compacts the chat's context now. */
    fun compact() {}

    /** Compacts the chat's context now (the name OpenCode uses). */
    fun compactNow() {}

    /** Renames chat [id]. */
    fun renameConversation(id: String, title: String) {}

    /** Archives or unarchives chat [id]. */
    fun setArchived(id: String, archived: Boolean) {}
}

private val NO_MODELS: StateFlow<List<AiModel>> = MutableStateFlow(emptyList())
private val NO_MODEL: StateFlow<String> = MutableStateFlow("")
private val NO_QUEUE: StateFlow<List<QueuedMessage>> = MutableStateFlow(emptyList())
private val NOT_PLAN_MODE: StateFlow<Boolean> = MutableStateFlow(false)
private val NO_MODE: StateFlow<String> = MutableStateFlow("")

/**
 * [streaming] as a [ChatActivity] (STREAMING while it streams, IDLE otherwise): the default [AgentChatBackend.activity]
 * for a backend with no approval or question state to add. It maps the flow lazily, so it always reads its latest value.
 */
private class StreamingChatActivity(private val streaming: StateFlow<Boolean>) : StateFlow<ChatActivity> {
    override val value: ChatActivity get() = if (streaming.value) ChatActivity.STREAMING else ChatActivity.IDLE
    override val replayCache: List<ChatActivity> get() = listOf(value)

    override suspend fun collect(collector: kotlinx.coroutines.flow.FlowCollector<ChatActivity>): Nothing {
        var last: ChatActivity? = null
        streaming.collect {
            val now = if (it) ChatActivity.STREAMING else ChatActivity.IDLE
            if (now != last) {
                last = now
                collector.emit(now)
            }
        }
        throw IllegalStateException("A StateFlow never completes")
    }
}
