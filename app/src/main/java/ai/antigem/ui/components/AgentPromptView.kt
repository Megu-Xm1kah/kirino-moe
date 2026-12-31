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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.AgentKind
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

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
    val body: String = "",
    val callbackChatId: String? = null,
    val replyTruncated: Boolean = false,
    val errorKind: String? = null,
    val workerModel: String? = null,
    val configuredEffort: String? = null,
    val dispatch: WorkerDispatch? = null,
    val replyId: String? = null
)

// "[from codex chat 1234-…]" at the very start; the rest is the prompt. Only a known harness and a
// chat-like id count, so ordinary text such as "[from Alice chat example]" is left alone.
private val FROM_TAG = Regex("^\\[from\\s+([^\\s\\]]+)\\s+chat\\s+([^\\]\\s]+)\\]\\s*")
private val HARNESS_NAMES = setOf("agy", "codex", "opencode", "claude", "dsh")
// a UUID, a backend session id (ses_…, dsh_…), or a hex/slug id of at least 8 characters
private val CHAT_ID = Regex(
    "^(?:[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}" +
        "|(?:ses|dsh)_[A-Za-z0-9_-]{4,}" +
        "|[0-9a-fA-F]{8,}" +
        "|[A-Za-z0-9][A-Za-z0-9_-]{7,})$"
)
private val UUID = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private const val DETAILS_PREFIX = "Details: chat_status with id "
private const val DETAILS_CONTINUE = "; continue: chat_prompt with id "
private const val REPLY_PREFIX = "latest reply: "
private const val WORKER_PREFIX = "worker: "

private fun JsonObject.workerField(key: String): String? =
    (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }

/** The prompt another agent sent, or null for a normal user message. */
internal fun parseAgentPrompt(content: String, strictCallback: Boolean = false): AgentPromptView? {
    val text = content.trimStart()
    val match = FROM_TAG.find(text) ?: return null
    val token = match.groupValues[1].lowercase()
    val chatId = match.groupValues[2]
    if (token !in HARNESS_NAMES || !CHAT_ID.matches(chatId)) return null
    val agent = AgentKind.entries.firstOrNull { it.name.equals(token, ignoreCase = true) }
    val agentName = agent?.label() ?: token.replaceFirstChar { it.uppercase() }
    val rest = text.substring(match.range.last + 1).trimStart()
    if (!rest.startsWith("[callback]", ignoreCase = true)) {
        return AgentPromptView(agent = agent, agentName = agentName, isCallback = false, body = rest.trim())
    }

    val payload = rest.substring("[callback]".length).trimStart()
    // only the trailing Details line ChatMcp appends is plumbing: a reply may quote one itself
    val detailsAt = trailingDetailsAt(payload)
    val useful = if (detailsAt >= 0) payload.substring(0, detailsAt) else payload
    val fields = useful.removeSuffix("\n")
    val errorKind = fields.substringAfterLast('\n').removePrefix("error_kind: ").takeIf {
        fields.endsWith("\nerror_kind: $it") && it in setOf("quota", "cooldown", "auth", "offline")
    }
    val body = if (errorKind == null) fields else fields.substringBeforeLast('\n')
    val lines = body.lines()

    // head, chat, status, [worker], [waiting], [latest reply + body]
    var at = 0
    val head = lines.getOrNull(at).orEmpty().trim().also { at++ }
    val timedOut = head.startsWith("still busy after ")
    var truncated = false
    if (strictCallback) {
        // Only the sender ID can be a navigation target. Reply text may quote other chats.
        val details = if (detailsAt >= 0) payload.substring(detailsAt).trimEnd() else ""
        val prefix = DETAILS_PREFIX + chatId
        val suffix = DETAILS_CONTINUE + chatId + "."
        truncated = details == prefix + "; chat_messages with id $chatId for the full reply" + suffix
        val validDetails = details == prefix + suffix || truncated
        if (!validDetails || agent == null ||
            !(head.startsWith("settled: ") || (timedOut && head.contains(": "))) ||
            lines.getOrNull(1) != "chat: $chatId" ||
            lines.getOrNull(2)?.startsWith("status: ") != true ||
            lines[2].removePrefix("status: ").isBlank()
        ) return null
    }
    val title = when {
        head.startsWith("settled: ") -> head.removePrefix("settled: ")
        timedOut -> head.substringAfter(": ", "")
        else -> head
    }.trim().takeUnless { it.isBlank() || it == chatId || UUID.matches(it) }.orEmpty()
    var status = ""
    var waiting = ""
    var latestReply = ""
    var worker: JsonObject? = null
    while (at < lines.size) {
        val line = lines[at]
        when {
            at == 3 && status.isNotBlank() && line.startsWith(WORKER_PREFIX) -> {
                // Optional metadata can be damaged without invalidating the rest of the envelope.
                worker = runCatching {
                    Json.parseToJsonElement(line.removePrefix(WORKER_PREFIX)) as? JsonObject
                }.getOrNull()
                at++
            }
            line.startsWith("chat: ") -> {
                if (strictCallback && at != 1) return null
                at++
            }
            line.startsWith("status: ") -> {
                if (strictCallback && at != 2) return null
                status = line.removePrefix("status: ").trim()
                at++
            }
            // a waiting line before the reply is a header; one after it belongs to the reply
            line.startsWith("waiting: ") -> {
                waiting = line.removePrefix("waiting: ").trim()
                at++
            }
            line.startsWith(REPLY_PREFIX) -> {
                latestReply = body.substringAfter("\n$REPLY_PREFIX").trim()
                at = lines.size
            }
            line.isBlank() -> at++
            // not a header we know: keep it as the body rather than dropping text
            else -> {
                latestReply = lines.drop(at).joinToString("\n").trim()
                at = lines.size
            }
        }
    }

    return AgentPromptView(
        agent = agent,
        agentName = agentName,
        isCallback = true,
        title = title,
        status = status,
        timedOut = timedOut,
        latestReply = latestReply,
        waiting = waiting,
        callbackChatId = if (strictCallback) chatId else null,
        replyTruncated = truncated,
        errorKind = errorKind,
        workerModel = worker?.workerField("model"),
        configuredEffort = worker?.workerField("configured_effort"),
        dispatch = worker?.workerDispatch(),
        replyId = worker?.workerField("reply_id")
    )
}

/** Where the trailing Details line starts, or -1: only the exact line ChatMcp appends at the end counts. */
private fun trailingDetailsAt(payload: String): Int {
    val end = payload.trimEnd().length
    if (end == 0) return -1
    val start = payload.lastIndexOf('\n', end - 1) + 1
    val line = payload.substring(start, end)
    return if (line.startsWith(DETAILS_PREFIX) && line.contains(DETAILS_CONTINUE)) start else -1
}

internal val AgentPromptView.callbackErrorLabel: String?
    get() = errorKind?.let { L.common.failed }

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
        view.callbackErrorLabel,
        view.latestReply.takeIf { it.isNotBlank() }?.let { L.components.messageBubble.latestReply + "\n" + it },
        view.waiting.takeIf { it.isNotBlank() }?.let { L.components.messageBubble.waitingOn(it) }
    ).joinToString("\n\n")
}

private val outcomeLine = Regex(
    """^(?:\[(?:done|fail|blocked|answer)]|(?:done|completed|committed|implemented|fixed|resolved|failed|blocked|result|finished)\b)""",
    RegexOption.IGNORE_CASE
)

/** Select display text only. The delivered reply remains intact for expansion and copying. */
internal fun callbackReplyPreview(reply: String): String {
    var fence: String? = null
    var outcome: String? = null
    var last: String? = null
    for (raw in reply.lineSequence()) {
        val line = raw.trim()
        if (fence != null) {
            if (line.startsWith(fence)) fence = null
            continue
        }
        if (line.startsWith("~~~") || line.startsWith("```")) {
            fence = line.take(3)
            continue
        }
        if (line.isEmpty() || line.startsWith('>') || line.startsWith("error_kind: ") ||
            line.startsWith("[… ") || line.startsWith(DETAILS_PREFIX)) continue
        last = line
        val plain = line.trimStart('#', '*', '-', ' ').removePrefix("I ").removePrefix("I've ")
        if (outcomeLine.containsMatchIn(plain)) outcome = line
    }
    return outcome ?: last ?: reply
}

/** One line for a queued-message preview: no "[from …]" tag, no chat id, no plumbing. */
internal fun agentPromptPreview(content: String): String {
    val view = parseAgentPrompt(content) ?: return content
    return if (view.isCallback) {
        listOfNotNull(
            L.components.messageBubble.callbackAgent(view.agentName),
            view.title.takeIf { it.isNotBlank() },
            callbackReplyPreview(view.latestReply).ifBlank { view.waiting }.takeIf { it.isNotBlank() }
        ).joinToString(": ")
    } else {
        listOf(view.agentName, view.body).filter { it.isNotBlank() }.joinToString(": ")
    }
}

/**
 * Subtle left-to-right harness-state gradient + thin vertical left accent bar for inline callback rows,
 * keyed by harness × callback outcome (matching ChatMcpWorkers).
 */
@Composable
internal fun Modifier.callbackRowSurface(agent: AgentKind?, outcome: CallbackOutcome): Modifier {
    val windowColors = LocalWindowColors.current
    val accent = agent?.accent() ?: MaterialTheme.colorScheme.onSurfaceVariant
    val (gradientColors, barColor, barWidth) = when (outcome) {
        CallbackOutcome.ERROR -> Triple(
            listOf(windowColors.danger.copy(alpha = 0.12f), windowColors.danger.copy(alpha = 0.02f), Color.Transparent),
            windowColors.danger.copy(alpha = 0.8f),
            2.dp
        )
        CallbackOutcome.WAITING -> Triple(
            listOf(windowColors.warning.copy(alpha = 0.13f), windowColors.warning.copy(alpha = 0.03f), Color.Transparent),
            windowColors.warning.copy(alpha = 0.85f),
            2.dp
        )
        CallbackOutcome.BUSY -> Triple(
            listOf(accent.copy(alpha = 0.12f), accent.copy(alpha = 0.03f), Color.Transparent),
            accent.copy(alpha = 0.8f),
            2.dp
        )
        CallbackOutcome.FINISHED, CallbackOutcome.UNKNOWN -> Triple(
            listOf(accent.copy(alpha = 0.055f), accent.copy(alpha = 0.01f), Color.Transparent),
            accent.copy(alpha = 0.38f),
            1.5.dp
        )
    }
    return this
        .clip(RoundedCornerShape(10.dp))
        .drawBehind {
            val isLtr = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Ltr
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = gradientColors,
                    startX = if (isLtr) 0f else size.width,
                    endX = if (isLtr) size.width else 0f
                )
            )
            val stroke = barWidth.toPx()
            val inset = 4.dp.toPx().coerceAtMost(size.height / 4f)
            val x = if (isLtr) stroke / 2f else size.width - stroke / 2f
            drawLine(
                color = barColor,
                start = Offset(x, inset),
                end = Offset(x, (size.height - inset).coerceAtLeast(inset)),
                strokeWidth = stroke,
                cap = StrokeCap.Round
            )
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
