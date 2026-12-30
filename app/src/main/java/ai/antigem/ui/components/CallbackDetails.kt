package ai.antigem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import ai.antigem.data.chat.ChatMcp
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.ui.chat.WorkerTurn
import ai.antigem.ui.chat.workerTurn
import ai.antigem.i18n.L
import ai.antigem.ui.drawer.FocusDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CallbackMatch(val reply: String, val model: String?, val turn: WorkerTurn? = null)

/** Bind metadata to the same unique turn as the text, even for an uncut legacy callback. */
internal fun matchCallback(view: AgentPromptView, assistants: Sequence<ChatMessage>): CallbackMatch? {
    if (view.latestReply.isBlank()) return null
    val history = assistants.toList()
    val index = history.indices.singleOrNull { index ->
        val message = history[index]
        if (message.role != MessageRole.ASSISTANT) return@singleOrNull false
        val reply = JarvisText.reply(message.content).text.trim()
        val matches = if (view.replyTruncated) ChatMcp.matchesCallbackPreview(reply, view.latestReply)
            else reply == view.latestReply
        matches
    } ?: return null
    val message = history[index]
    val model = message.tokenUsage?.model?.takeIf { it.isNotBlank() }
        ?: message.modelId?.takeIf { it.isNotBlank() }
    val turn = workerTurn(message.conversationId, history.subList(0, index + 1), includeCompleted = true)
    return CallbackMatch(JarvisText.reply(message.content).text.trim(), model, turn)
}

internal suspend fun loadCallbackMatch(view: AgentPromptView, receiver: String, sender: String): CallbackMatch? {
    val agent = view.agent ?: return null
    if (view.latestReply.isBlank()) return null
    return try {
        withContext(Dispatchers.IO) {
            val allowed = ChatMcp.callbackHistory(receiver, sender, agent)
            val match = matchCallback(view, allowed.asSequence()) ?: return@withContext null
            // The guard returns assistants only. Recover prompt boundaries for the same snapshot.
            val source = allowed.first().conversationId
            val history = try {
                ai.antigem.data.jarvis.JarvisController.readChat(source)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                return@withContext match
            }
            val replies = history.filter { it.role == MessageRole.ASSISTANT }
            if (history.any { it.conversationId != source } ||
                replies.size != allowed.size || replies.indices.any {
                    replies[it].id != allowed[it].id || replies[it].content != allowed[it].content
                }) return@withContext match
            matchCallback(view, history.asSequence()) ?: match
        }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }
}

@Composable
internal fun CallbackDetails(
    view: AgentPromptView,
    sender: String,
    match: CallbackMatch?,
    loading: Boolean,
    dismiss: () -> Unit
) {
    val links = LocalFileLinkHandler.current
    val original = match?.reply
    val matchedModel = match?.model

    val scrollState = rememberScrollState()
    val dialogSurfaceColor = MaterialTheme.colorScheme.surfaceColorAtElevation(6.dp)
    FocusDialog(onDismissRequest = dismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(20.dp)) {
                Text(L.common.details, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                Box(Modifier.weight(1f, fill = false)) {
                    SelectionContainer {
                        Column(
                            Modifier.fillMaxWidth().verticalScroll(scrollState).padding(bottom = 8.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            if (view.title.isNotBlank()) Text(view.title, style = MaterialTheme.typography.titleLarge)
                            CallbackMetadata(view, matchedModel)
                            view.callbackErrorLabel?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                            if (view.waiting.isNotBlank()) Text(L.components.messageBubble.waitingOn(view.waiting))
                            if (loading) {
                                LinearProgressIndicator(Modifier.fillMaxWidth())
                            } else {
                                if (view.replyTruncated && original == null) {
                                    Text(L.nativefeed.truncated, color = MaterialTheme.colorScheme.error)
                                }
                                val reply = original ?: view.latestReply
                                if (reply.isNotBlank()) {
                                    CompositionLocalProvider(
                                        ai.antigem.ui.components.feedselect.LocalFeedItem provides null,
                                        ai.antigem.ui.components.feedselect.LocalFeedSelection provides null
                                    ) { MarkdownContent(content = reply) }
                                }
                            }
                        }
                    }
                    if (scrollState.canScrollForward) {
                        Box(
                            Modifier
                                .align(Alignment.BottomCenter)
                                .fillMaxWidth()
                                .height(24.dp)
                                .background(Brush.verticalGradient(listOf(Color.Transparent, dialogSurfaceColor)))
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = {
                        dismiss()
                        links.onOpenConversation(ChatMcp.resolveId(sender))
                    }) { Text(L.jarvis.panel.openChat) }
                    TextButton(onClick = dismiss) { Text(L.common.close) }
                }
            }
        }
    }
}
