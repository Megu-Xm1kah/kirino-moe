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
import ai.antigem.i18n.L
import ai.antigem.ui.drawer.FocusDialog
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class CallbackMatch(val reply: String, val model: String?)

/** Bind metadata to the same unique turn as the text, even for an uncut legacy callback. */
internal fun matchCallback(view: AgentPromptView, assistants: Sequence<ChatMessage>): CallbackMatch? {
    if (view.latestReply.isBlank()) return null
    return assistants.mapNotNull { message ->
        val reply = JarvisText.reply(message.content).text.trim()
        val matches = if (view.replyTruncated) ChatMcp.matchesCallbackPreview(reply, view.latestReply)
            else reply == view.latestReply
        if (!matches) return@mapNotNull null
        val model = message.tokenUsage?.model?.takeIf { it.isNotBlank() }
            ?: message.modelId?.takeIf { it.isNotBlank() }
        CallbackMatch(reply, model)
    }.singleOrNull()
}

@Composable
internal fun CallbackDetails(
    view: AgentPromptView,
    receiver: String,
    sender: String,
    matchedModel: String?,
    onModelMatched: (String) -> Unit,
    dismiss: () -> Unit
) {
    val links = LocalFileLinkHandler.current
    var loading by remember(view, receiver) { mutableStateOf(view.replyTruncated) }
    var original by remember(view, receiver) { mutableStateOf<String?>(null) }
    LaunchedEffect(view, receiver) {
        if (view.latestReply.isBlank()) {
            loading = false
            return@LaunchedEffect
        }
        val match = try {
            withContext(Dispatchers.IO) {
                val history = ChatMcp.callbackHistory(receiver, sender, requireNotNull(view.agent))
                matchCallback(view, history.asSequence())
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        original = match?.reply
        match?.model?.let(onModelMatched)
        loading = false
    }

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
