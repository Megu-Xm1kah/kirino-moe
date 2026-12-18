package ai.antigem.data.teams.engine

import ai.antigem.data.agent.claude.ClaudeChatBackend
import ai.antigem.data.agent.codex.CodexChatBackend
import ai.antigem.data.agent.dsh.DshChatBackend
import ai.antigem.data.agent.opencode.OpenCodeChatBackend
import ai.antigem.data.remote.AgyHubClient
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.flow.first

/**
 * One member session on its agent (docs/teams/02-runtime.md § Sessions): a native chat driven without a screen, the
 * way Jarvis' task chats are (JarvisTasks), but owned by Teams. Each agent's backend instance is used only for this chat.
 */
abstract class EngineSession(val agent: AgentKind, val nativeId: String) {

    /** What the turn watcher needs, read cheaply every few hundred ms. */
    data class Snapshot(
        val running: Boolean,
        val needsApproval: Boolean,
        val error: String?,
        /** Changes whenever the chat visibly moves (new text, a tool started or finished). */
        val sig: String,
        val messageCount: Int
    )

    abstract fun snapshot(): Snapshot

    /** The chat's messages (may read them from the agent). */
    abstract suspend fun messages(): List<ChatMessage>

    abstract suspend fun send(text: String)

    abstract suspend fun stop()

    /** Stops listening to the chat (the chat itself stays). */
    abstract fun release()

    /**
     * Approves waiting calls of the member's own team tools (they never ask, docs/teams/09-safety.md § The approval broker);
     * agents that can't pre-approve them in their config ask, and this answers. True when something was approved.
     */
    open fun approveTeamTools(): Boolean = false

    protected fun isTeamTool(name: String) = name.contains(EngineRunner.GLOBAL_NAME) || name.contains("mcp__${EngineRunner.MCP_NAME}__")

    protected fun sigOf(msgs: List<ChatMessage>): String {
        val last = msgs.lastOrNull()
        return "${msgs.size}:${last?.id}:${last?.content.hashCode()}:${last?.thoughtText.hashCode()}:${last?.toolCalls.hashCode()}:${last?.attachments.hashCode()}"
    }

    /** Agents report a failed turn as an error card in the reply. */
    protected fun errorCard(msgs: List<ChatMessage>, running: Boolean): String? =
        msgs.lastOrNull()?.takeIf { !running && it.role == MessageRole.ASSISTANT && it.content.contains("<!-- error -->") }
            ?.let { m -> Regex("\"userMessage\":\"((?:[^\"\\\\]|\\\\.)*)\"").find(m.content)?.groupValues?.get(1) ?: "the agent failed" }
}

class ClaudeSession(val b: ClaudeChatBackend, id: String) : EngineSession(AgentKind.CLAUDE, id) {
    override fun snapshot(): Snapshot {
        val msgs = b.messages.value
        val running = b.isCurrentChatActivelyRunning.value
        return Snapshot(running, b.pendingPermissions.value.isNotEmpty(), b.conversationError.value, sigOf(msgs), msgs.size)
    }
    override suspend fun messages() = b.messages.value
    override suspend fun send(text: String) = b.sendMessage(text)
    override suspend fun stop() = b.stopStreaming()
    override fun release() = b.detach()
}

class CodexSession(val b: CodexChatBackend, id: String) : EngineSession(AgentKind.CODEX, id) {
    override fun snapshot(): Snapshot {
        val msgs = b.messages.value
        val running = b.isCurrentChatActivelyRunning.value
        return Snapshot(running, b.pendingApprovals.value.isNotEmpty(), b.conversationError.value ?: errorCard(msgs, running), sigOf(msgs), msgs.size)
    }
    override suspend fun messages(): List<ChatMessage> {
        b.isLoadingConversation.first { !it }
        return b.messages.value
    }
    override suspend fun send(text: String) = b.sendMessage(text)
    override suspend fun stop() = b.stopStreaming()
    override fun release() = b.stop()
}

class OpenCodeSession(val b: OpenCodeChatBackend, id: String) : EngineSession(AgentKind.OPENCODE, id) {
    override fun snapshot(): Snapshot {
        val msgs = b.messages.value
        val running = b.isCurrentChatActivelyRunning.value
        return Snapshot(running, b.pendingPermissions.value.isNotEmpty(), b.conversationError.value ?: errorCard(msgs, running), sigOf(msgs), msgs.size)
    }
    override suspend fun messages() = b.messages.value
    override suspend fun send(text: String) = b.sendMessage(text)
    override suspend fun stop() = b.stopStreaming()
    override fun release() = b.stop()
}

class DshSession(val b: DshChatBackend, id: String) : EngineSession(AgentKind.DSH, id) {
    override fun snapshot(): Snapshot {
        val msgs = b.messages.value
        val running = b.isCurrentChatActivelyRunning.value
        return Snapshot(running, b.pendingApprovals.value.isNotEmpty(), b.conversationError.value ?: errorCard(msgs, running), sigOf(msgs), msgs.size)
    }
    override suspend fun messages() = b.messages.value
    override suspend fun send(text: String) = b.sendMessage(text)
    override suspend fun stop() = b.stopStreaming()
    override fun release() = b.stop()
    override fun approveTeamTools(): Boolean {
        val mine = b.pendingApprovals.value.filter { !it.isQuestion && isTeamTool(it.toolName) }
        mine.forEach { b.approve(it.key) }
        return mine.isNotEmpty()
    }
}

class FxSession(val b: ai.antigem.data.agent.fx.FxChatBackend, id: String) : EngineSession(AgentKind.FX, id) {
    override fun snapshot(): Snapshot {
        val msgs = b.messages.value
        val running = b.isStreaming.value
        val approvals = b.pendingPermissions.value
        return Snapshot(running, approvals.isNotEmpty(), b.conversationError.value ?: errorCard(msgs, running), sigOf(msgs), msgs.size)
    }
    override suspend fun messages(): List<ChatMessage> = b.messages.value
    override suspend fun send(text: String) = b.sendMessage(text)
    override suspend fun stop() = b.interrupt(nativeId)
    override fun release() = b.stop()
    override fun approveTeamTools(): Boolean {
        val mine = b.pendingPermissions.value.filter { isTeamTool(it.toolName) }
        mine.forEach { b.approveTool(ai.antigem.domain.model.ToolCall(id = it.cardId, name = it.toolName, command = it.title), expectedSessionId = it.sessionId) }
        return mine.isNotEmpty()
    }
}

/** Antigravity: chats live in the hub; the app's AGY backend lists them, the hub holds their steps. */
class AgySession(private val vm: ChatViewModel, private val hub: AgyHubClient, id: String, private val modelEnum: String) :
    EngineSession(AgentKind.AGY, id) {
    override fun snapshot(): Snapshot {
        val hubOnline = vm.systemConnectionState.value.isHubOnline
        val c = vm.agyBackend.conversations.value.find { it.id == nativeId }
        val running = hubOnline && c != null && (c.isRunning || c.notFullyIdle)
        return Snapshot(running, false, null, "${c?.stepCount}:${c?.updatedAt}", c?.stepCount ?: 0)
    }
    override suspend fun messages(): List<ChatMessage> {
        val steps = hub.getCascadeTrajectorySteps(nativeId).getOrNull().orEmpty()
        return ai.antigem.domain.chat.TrajectoryEngine().ingestStepsDirect(steps, nativeId)
    }
    override suspend fun send(text: String) {
        hub.sendUserPrompt(nativeId, text, modelEnum).getOrThrow()
        vm.agyBackend.syncAgyConversations(force = true)
    }
    override suspend fun stop() {
        hub.cancelCascadeInvocation(nativeId)
    }
    override fun release() {}
}
