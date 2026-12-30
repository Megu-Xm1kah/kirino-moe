package ai.antigem.ui.components

import android.os.Build
import android.view.WindowManager
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogWindowProvider
import ai.antigem.data.chat.ChatMcp
import ai.antigem.data.jarvis.JarvisText
import ai.antigem.domain.model.ChatMessage
import ai.antigem.i18n.L
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.rememberMaterialBlurDisabled
import ai.antigem.theme.rememberSurfaceMaterial
import ai.antigem.theme.shouldUseMaterialBackdropBlur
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

    Dialog(onDismissRequest = dismiss) {
        CallbackBackdrop()
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.fillMaxWidth().heightIn(max = 600.dp).padding(20.dp)) {
                Text(L.common.details, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                SelectionContainer(Modifier.weight(1f, fill = false)) {
                    Column(
                        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        if (view.title.isNotBlank()) Text(view.title, style = MaterialTheme.typography.titleLarge)
                        CallbackMetadata(view, matchedModel)
                        view.errorKind?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                        if (view.waiting.isNotBlank()) Text(L.components.messageBubble.waitingOn(view.waiting))
                        if (loading) {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        } else {
                            if (view.replyTruncated && original == null) {
                                Text(L.nativefeed.truncated, color = MaterialTheme.colorScheme.error)
                            }
                            val reply = original ?: view.latestReply
                            if (reply.isNotBlank()) CallbackMarkdown(reply)
                        }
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

@Composable
private fun CallbackBackdrop() {
    val blur = rememberSurfaceMaterial(SurfaceKind.CHAT).blurDp
    val enabled = shouldUseMaterialBackdropBlur(
        blur, rememberMaterialBlurDisabled() || ai.antigem.ui.drawer.panelOptions().eco, Build.VERSION.SDK_INT
    )
    val radius = with(LocalDensity.current) { if (enabled) (blur ?: 0.dp).roundToPx() else 0 }
    val window = (LocalView.current.parent as? DialogWindowProvider)?.window ?: return
    LaunchedEffect(window, radius) {
        window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setDimAmount(0.45f)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            if (radius > 0 && window.windowManager.isCrossWindowBlurEnabled) {
                window.attributes = window.attributes.apply { blurBehindRadius = radius }
                window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                window.attributes = window.attributes.apply { blurBehindRadius = 0 }
            }
        }
    }
}
