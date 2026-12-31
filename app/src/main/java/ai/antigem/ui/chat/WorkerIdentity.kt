package ai.antigem.ui.chat

import ai.antigem.data.chat.ChatMcp
import ai.antigem.data.chat.WorkerConfig
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.ui.components.CallbackModel
import ai.antigem.ui.components.formatCallbackModel
import ai.antigem.ui.components.parseAgentPrompt
import ai.antigem.ui.components.workerDispatchOf
import ai.antigem.ui.teams.readableAccentOn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

internal val LocalWorkerMessages = compositionLocalOf<State<List<ChatMessage>>?> { null }

private val separators = Regex("[ _-]+")
private val gptVersion = Regex("""^gpt (\d+\.\d+)$""")
private val priority = Regex("""^\s*(?:priority|risk|impact|level|quality|performance)\b""")

internal fun WorkerConfig.hasCompactIdentity(title: String): Boolean =
    compactWorkerIdentity(this, title).let { it.model.isNotBlank() || !it.effort.isNullOrBlank() }

internal fun compactWorkerIdentity(config: WorkerConfig, title: String): CallbackModel {
    val short = config.display?.takeIf { it.isNotBlank() } ?: config.model?.substringAfterLast('/')
    val info = formatCallbackModel(short, config.effort)
    fun normalize(value: String) = value.lowercase().replace(separators, " ").trim()
    val heading = normalize(title)
    val model = normalize(info.model)
    val effort = info.effort?.let(::normalize)
    fun token(value: String) = """(?<![\p{L}\p{N}.])${Regex.escape(value)}(?![\p{L}\p{N}.])"""
    val modelMatch = if (model.length >= 3 && model.any(Char::isLetter)) Regex(token(model)).find(heading)
        ?: (if (model == "gpt 6.3 astra") Regex(token("astra 6.3")).find(heading) else null)
        else null
    val version = gptVersion.matchEntire(model)?.groupValues?.get(1)
    // A version alone could be a release number. Only accept the paired version + effort shorthand.
    val versionMatch = if (version != null && effort != null) Regex(token(version)).find(heading) else null
    val tail = (modelMatch ?: versionMatch)?.let { heading.substring(it.range.last + 1) }
    val adjacent = if (tail != null && effort != null)
        Regex("""^[\s·:,(\[]*${token(effort)}""").find(tail)?.let {
            !priority.containsMatchIn(tail.substring(it.range.last + 1))
        } == true else false
    val explicit = effort != null && Regex("""\b(?:effort|reasoning)\s*[:=]\s*${token(effort)}""").containsMatchIn(heading)
    return CallbackModel(
        if (modelMatch != null || versionMatch != null && adjacent) "" else info.model,
        info.effort?.takeUnless { adjacent || explicit }
    )
}

private fun location(target: String?) = when (target) {
    "cloud" -> L.chat.remoteTarget.cloud
    "phone" -> L.chat.remoteTarget.phone
    else -> null
}

@Composable
internal fun WorkerIdentity(config: WorkerConfig, title: String, surface: Color, compact: Boolean) {
    val info = remember(config, title, compact) {
        if (compact) compactWorkerIdentity(config, title)
        else CallbackModel(config.model ?: config.display.orEmpty(), config.effort)
    }
    val style = MaterialTheme.typography.labelSmall
    val muted = MaterialTheme.colorScheme.onSurfaceVariant.readableAccentOn(surface)
    if (!compact) location(config.target)?.let { Text(it, style = style, color = muted) }
    if (!compact) config.mode?.let { Text(it, style = style, color = muted) }
    val displayModel = if (compact && info.model.equals("gpt-6.3-astra", ignoreCase = true)) "Astra 6.3" else info.model
    if (displayModel.isNotBlank()) Text(displayModel, style = style, color = muted)
    info.effort?.let { effort ->
        val tint = MaterialTheme.colorScheme.primary
        val fill = tint.copy(alpha = 0.13f).compositeOver(surface)
        val description = "${L.common.reasoning} · $effort"
        Text(effort, Modifier.background(fill, RoundedCornerShape(5.dp))
            .padding(horizontal = 5.dp, vertical = 2.dp).semantics { contentDescription = description },
            style = style, color = tint.readableAccentOn(fill))
    }
}

private fun configText(config: WorkerConfig) = listOfNotNull(
    config.model, config.display?.takeUnless { it == config.model },
    config.effort?.let { "${L.common.reasoning} · $it" },
    config.mode, location(config.target)
).joinToString(" · ")

@Composable
internal fun WorkerConfiguration(config: WorkerConfig) {
    val text = configText(config)
    if (text.isNotBlank()) Text("${L.components.chatTelemetry.configured} · $text", style = MaterialTheme.typography.bodySmall)
}

internal data class WorkerExecution(
    val time: Long, val action: String, val config: WorkerConfig?, val status: String? = null,
    val reportedModel: String? = null
)

// Only project event metadata already present in the parent's feed. Never copy prompts or replies.
internal fun workerExecutions(messages: List<ChatMessage>, worker: String): List<WorkerExecution> = buildList {
    val id = ChatMcp.resolveId(worker)
    val seen = mutableSetOf<String>()
    for (message in messages) {
        if (message.role == MessageRole.USER) {
            if (!message.content.startsWith("[from ", ignoreCase = true)) continue
            val view = parseAgentPrompt(message.content, strictCallback = true) ?: continue
            val sender = view.callbackChatId ?: continue
            if (ChatMcp.resolveId(sender) != id) continue
            add(WorkerExecution(message.createdAt, "callback", view.dispatch?.config, view.status, view.workerModel))
        } else {
            for (call in message.toolCalls) {
                val (target, event) = workerDispatchOf(call) ?: continue
                if (ChatMcp.resolveId(target) != id || !seen.add(event.event)) continue
                add(WorkerExecution(message.createdAt, event.action, event.config))
            }
        }
    }
}

@Composable
internal fun WorkerExecutionHistory(worker: String) {
    val messages = LocalWorkerMessages.current?.value ?: return
    val aliases = LocalWorkerAliases.current
    val rows by produceState(emptyList<WorkerExecution>(), worker, messages, aliases) {
        value = withContext(Dispatchers.Default) { workerExecutions(messages, worker) }
    }
    if (rows.isEmpty()) return
    Text(L.components.messageBubble.workerHistory, style = MaterialTheme.typography.titleSmall)
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
    rows.forEach { row ->
        val label = when (row.action) {
            "chat_new" -> L.components.chatMcp.chatNew
            "chat_prompt" -> L.components.chatMcp.chatPrompt
            else -> L.components.messageBubble.callback
        }
        val fields = listOfNotNull(date.format(Date(row.time)), label, row.status,
            row.config?.let(::configText)?.takeIf { it.isNotBlank() },
            row.reportedModel?.let { "${L.components.messageBubble.reportedModel} · $it" })
        Text(fields.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
    }
}
