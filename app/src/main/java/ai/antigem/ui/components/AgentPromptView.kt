package ai.antigem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L

/**
 * A user-role prompt another agent sent ([ai.antigem.data.chat.ChatMcp]'s chat_prompt) or a reply_to callback,
 * split into what the bubble shows: who sent it, and for a callback the settled title, status, latest reply and
 * waiting reason. The raw text stays on the message; only the display is cleaned.
 */
internal data class AgentPromptView(
    val agent: AgentKind?,
    val agentName: String,
    val isCallback: Boolean,
    val title: String = "",
    val status: String = "",
    val timedOut: Boolean = false,
    val latestReply: String = "",
    val waiting: String = "",
    /** The prompt after the tag, for a plain agent-to-agent message. */
    val body: String = ""
)

// "[from codex chat 1234-…]" at the very start; the rest is the prompt
private val FROM_TAG = Regex("^\\[from\\s+([^\\s\\]]+)\\s+chat\\s+([^\\]\\s]+)\\]\\s*")
private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")

/** The prompt another agent sent, or null for a normal user message. */
internal fun parseAgentPrompt(content: String): AgentPromptView? {
    val text = content.trimStart()
    val match = FROM_TAG.find(text) ?: return null
    val token = match.groupValues[1]
    val chatId = match.groupValues[2]
    val agent = AgentKind.entries.firstOrNull { it.name.equals(token, ignoreCase = true) }
    val agentName = agent?.label() ?: token.replaceFirstChar { it.uppercase() }
    val rest = text.substring(match.range.last + 1).trimStart()
    if (!rest.startsWith("[callback]", ignoreCase = true)) {
        return AgentPromptView(agent = agent, agentName = agentName, isCallback = false, body = rest.trim())
    }

    val payload = rest.substring("[callback]".length).trimStart()
    val head = payload.lineSequence().firstOrNull().orEmpty()
    val timedOut = head.startsWith("still busy after ")
    val title = when {
        head.startsWith("settled: ") -> head.removePrefix("settled: ")
        timedOut -> head.substringAfter(": ", "")
        else -> head
    }.trim().takeUnless { it.isBlank() || it == chatId || UUID.matches(it) }.orEmpty()
    val status = payload.lineSequence()
        .firstOrNull { it.startsWith("status: ") }
        ?.removePrefix("status: ")?.trim().orEmpty()
    // Details is always the last line ChatMcp adds; cut there so a reply may hold anything
    val detailsAt = payload.lastIndexOf("\nDetails: ")
    val useful = if (detailsAt >= 0) payload.substring(0, detailsAt) else payload
    val waitingAt = useful.lastIndexOf("\nwaiting: ")
    val waiting = if (waitingAt >= 0) useful.substring(waitingAt + "\nwaiting: ".length).trim().take(300) else ""
    val replyPart = if (waitingAt >= 0) useful.substring(0, waitingAt) else useful
    val replyMarker = "\nlatest reply: "
    val replyAt = replyPart.lastIndexOf(replyMarker)
    val latestReply = if (replyAt >= 0) replyPart.substring(replyAt + replyMarker.length).trim() else ""

    return AgentPromptView(
        agent = agent,
        agentName = agentName,
        isCallback = true,
        title = title,
        status = status,
        timedOut = timedOut,
        latestReply = latestReply,
        waiting = waiting
    )
}

/** The clean text of an agent prompt for the bubble: the body, or a callback's title, status, reply and waiting reason. */
internal fun agentPromptDisplay(view: AgentPromptView): String {
    if (!view.isCallback) return view.body
    val status = buildString {
        append(view.status)
        if (view.timedOut) {
            if (isNotEmpty()) append(" · ")
            append(L.components.messageBubble.agentTimedOut)
        }
    }
    return listOfNotNull(
        view.title.takeIf { it.isNotBlank() },
        status.takeIf { it.isNotBlank() },
        view.latestReply.takeIf { it.isNotBlank() }?.let { L.components.messageBubble.latestReply + "\n" + it },
        view.waiting.takeIf { it.isNotBlank() }?.let { L.components.messageBubble.waitingOn(it) }
    ).joinToString("\n\n")
}

/** One line for a queued-message preview: no "[from …]" tag, no chat id, no plumbing. */
internal fun agentPromptPreview(content: String): String {
    val view = parseAgentPrompt(content) ?: return content
    return if (view.isCallback) {
        listOfNotNull(
            L.components.messageBubble.callbackAgent(view.agentName),
            view.title.takeIf { it.isNotBlank() },
            view.latestReply.takeIf { it.isNotBlank() }
        ).joinToString(": ")
    } else {
        listOf(view.agentName, view.body).filter { it.isNotBlank() }.joinToString(": ")
    }
}

/** The harness-colored header of an agent prompt: "From Codex" or "Callback · OpenCode". */
@Composable
internal fun AgentPromptBadge(view: AgentPromptView) {
    val accent = view.agent?.accent() ?: MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        shape = RoundedCornerShape(50),
        color = accent.copy(alpha = 0.14f)
    ) {
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(6.dp).background(accent, RoundedCornerShape(50)))
            Spacer(Modifier.width(5.dp))
            Text(
                if (view.isCallback) L.components.messageBubble.callbackAgent(view.agentName)
                else L.components.messageBubble.fromAgent(view.agentName),
                fontSize = 10.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = accent
            )
        }
    }
}
