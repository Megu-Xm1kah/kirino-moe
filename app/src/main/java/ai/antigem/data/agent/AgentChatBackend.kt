package ai.antigem.data.agent

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatAttachment
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.Conversation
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
}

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
