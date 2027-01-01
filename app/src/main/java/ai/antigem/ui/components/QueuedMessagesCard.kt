package ai.antigem.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.rounded.Forum
import androidx.compose.material.icons.rounded.SouthWest
import androidx.compose.runtime.key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Flag
import androidx.compose.material.icons.rounded.ArrowUpward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.antigem.domain.model.QueuedMessage
import ai.antigem.i18n.L
import ai.antigem.data.chat.ChatMcp
import androidx.compose.ui.graphics.luminance
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.theme.LocalWindowColors
// Only genuine callback envelopes belong on the callback tab.

internal fun queuedCallback(msg: QueuedMessage): AgentPromptView? {
    if (msg.attachmentCount != 0) return null
    return parseAgentPrompt(msg.text, strictCallback = true)?.takeIf { it.callbackChatId != null }
}

private data class QueuedDisplay(
    val singleLine: String,
    val multiLine: String,
    val isCallback: Boolean,
    val isAttachmentOnly: Boolean,
    val callbackAccent: Color?
)

private val WHITESPACE_RUN = Regex("\\s+")

private fun formatQueuedDisplay(msg: QueuedMessage): QueuedDisplay {
    val callback = queuedCallback(msg)
    if (callback != null) {
        val rawModel = callback.workerModel?.takeIf { !it.startsWith("MODEL_", ignoreCase = true) }
        val formatted = rawModel?.let { formatCallbackModel(it, callback.configuredEffort) }
        val workerLabel = formatted?.model?.takeIf { it.isNotBlank() }?.let { model ->
            val effort = formatted.effort?.replaceFirstChar { it.uppercase() }
            if (effort != null) "$model $effort" else model
        } ?: callback.agentName
        val detail = callback.title.ifBlank {
            callbackReplyPreview(callback.latestReply).ifBlank { callback.waiting }.ifBlank { callback.status }
        }
        val clean = listOf(workerLabel, detail)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
            .replace(WHITESPACE_RUN, " ")
            .trim()
        return QueuedDisplay(
            singleLine = clean,
            multiLine = clean,
            isCallback = true,
            isAttachmentOnly = false,
            callbackAccent = callback.agent?.accent()
        )
    }

    // hidden instructions (Jarvis' note, expanded commands) are not part of what the user wrote
    val collapsed = ai.antigem.data.remote.PromptExpansion.collapse(msg.text).trim()
    val attachmentOnly = collapsed.isBlank()
    val rawLabel = if (attachmentOnly) {
        L.components.queuedMessagesCard.attachmentsCount(msg.attachmentCount)
    } else {
        // a prompt another agent sent: no "[from …]" tag or callback plumbing in the preview
        agentPromptPreview(collapsed).trim()
    }
    return QueuedDisplay(
        singleLine = rawLabel.replace(WHITESPACE_RUN, " ").trim(),
        multiLine = rawLabel,
        isCallback = false,
        isAttachmentOnly = attachmentOnly,
        callbackAccent = null
    )
}

internal data class QueueSelection(
    val receiver: String,
    val showCallbacks: Boolean = false,
    val expanded: Boolean = false
) {
    fun reconcile(target: String, aliases: Map<String, String>, messages: Int, callbacks: Int): QueueSelection {
        // ChatMcp compresses alias chains. Re-resolve the previous ID after promotion too.
        val sameChat = (aliases[receiver] ?: receiver) == target
        return QueueSelection(
            receiver = target,
            showCallbacks = callbacks > 0 && (messages == 0 || (sameChat && showCallbacks)),
            expanded = sameChat && expanded && (messages > 0 || callbacks > 0)
        )
    }
}

@Composable
fun QueuedMessagesCard(
    receiver: String,
    messages: List<QueuedMessage>,
    onSendNow: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val aliases by ChatMcp.workerAliases.collectAsStateWithLifecycle()
    val target = aliases[receiver] ?: receiver
    val pending = if (receiver.isBlank() || receiver == "new") emptyList() else {
        val all by ChatMcp.pendingCallbacks.collectAsStateWithLifecycle()
        all.values.filter { (aliases[it.receiver] ?: it.receiver) == target }
    }
    if (messages.isEmpty() && pending.isEmpty()) return

    val (callbacks, regular) = remember(messages) {
        messages.map { it to formatQueuedDisplay(it) }.partition { it.second.isCallback }
    }
    val callbackCount = callbacks.size + pending.size
    var previous by remember { mutableStateOf(QueueSelection(target)) }
    val selection = previous.reconcile(target, aliases, regular.size, callbackCount)
    if (selection != previous) SideEffect { previous = selection }
    val showCallbacks = selection.showCallbacks
    val expanded = selection.expanded
    val talkBack = rememberTalkBackOn()
    val colors = MaterialTheme.colorScheme
    val dark = colors.surface.luminance() < .5f
    val violet = if (dark) Color(0xFFC4ACFF) else Color(0xFF6336AB)
    val cyan = if (dark) Color(0xFF49DDF5) else Color(0xFF006577)
    val action = if (expanded) L.common.collapse else L.common.expand
    val state = if (expanded) L.components.a11y.expanded else L.components.a11y.collapsed
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = colors.onSurface.copy(alpha = .04f).compositeOver(colors.background),
        border = BorderStroke(1.dp, colors.outlineVariant.copy(alpha = .55f))
    ) {
        Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).selectableGroup()) {
                    QueueTab(Modifier.weight(1f), L.components.queuedMessagesCard.messages,
                        regular.size, Icons.Rounded.Forum, violet, expanded && !showCallbacks) {
                        previous = selection.copy(showCallbacks = false, expanded = true)
                    }
                    QueueTab(Modifier.weight(1f), L.components.queuedMessagesCard.callbacks,
                        callbackCount, Icons.Rounded.SouthWest, cyan, expanded && showCallbacks) {
                        previous = selection.copy(showCallbacks = true, expanded = true)
                    }
                }
                Box(
                    Modifier.a11yMinTouchTarget(talkBack).size(40.dp)
                        .clickable(role = Role.Button) { previous = selection.copy(expanded = !expanded) }
                        .semantics { stateDescription = state },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.Filled.KeyboardArrowDown, action,
                        Modifier.size(20.dp).graphicsLayer { rotationZ = if (expanded) 0f else 180f })
                }
            }
            if (expanded) key(showCallbacks) {
                val keyboard = WindowInsets.ime.getBottom(LocalDensity.current) > 0
                val compact = keyboard || LocalConfiguration.current.screenHeightDp < 500
                val rows = if (showCallbacks) callbacks else regular
                Column(Modifier.fillMaxWidth().heightIn(max = if (compact) 76.dp else 148.dp)
                    .verticalScroll(rememberScrollState())) {
                    rows.forEachIndexed { index, (msg, display) ->
                        HorizontalDivider(color = colors.outlineVariant.copy(alpha = .45f))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            if (!showCallbacks) Text((index + 1).toString(),
                                Modifier.padding(start = 12.dp), color = violet, fontSize = 12.sp)
                            QueuedRow(msg, display, if (compact) 1 else 2, talkBack, onSendNow, onDelete)
                        }
                    }
                    if (showCallbacks && pending.isNotEmpty()) {
                        HorizontalDivider(color = cyan.copy(alpha = .25f))
                        Text(L.components.queuedMessagesCard.callbacksPending(pending.size),
                            Modifier.padding(horizontal = 12.dp, vertical = 4.dp), color = cyan, fontSize = 12.sp)
                        pending.forEach { row ->
                            Text(row.title, Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueTab(
    modifier: Modifier,
    label: String,
    count: Int,
    icon: ImageVector,
    accent: Color,
    selected: Boolean,
    onSelect: () -> Unit
) {
    val enabled = count > 0
    Column(modifier.alpha(if (enabled) 1f else .45f)
        .selectable(selected, enabled = enabled, role = Role.Tab, onClick = onSelect)
        .a11yMinTouchTarget(rememberTalkBackOn()),
        verticalArrangement = Arrangement.Center
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(horizontal = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
            Icon(icon, null, Modifier.size(16.dp), tint = accent)
            Text(label, Modifier.weight(1f, fill = false), fontSize = 12.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(count.toString(), color = accent, fontSize = 12.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.fillMaxWidth().height(2.dp).background(if (selected) accent else Color.Transparent))
    }
}

@Composable
private fun QueuedPreviewLabel(
    display: QueuedDisplay,
    maxLines: Int,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val text = if (maxLines == 1) display.singleLine else display.multiLine
    val textColor = if (display.isAttachmentOnly) windowColors.textSecondary else windowColors.onBackground

    if (display.isCallback) {
        Row(
            modifier = modifier,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = Icons.Outlined.Flag,
                contentDescription = null,
                tint = display.callbackAccent ?: colors.primary,
                modifier = Modifier.size(13.dp)
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = text,
                fontSize = 12.5.sp,
                color = textColor,
                maxLines = maxLines,
                overflow = TextOverflow.Ellipsis
            )
        }
    } else {
        Text(
            text = text,
            fontSize = 12.5.sp,
            color = textColor,
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
        )
    }
}

@Composable
private fun QueuedRow(
    msg: QueuedMessage,
    display: QueuedDisplay,
    maxLines: Int,
    talkBackOn: Boolean,
    onSendNow: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 32.dp)
            .padding(start = 10.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        QueuedPreviewLabel(
            display = display,
            maxLines = maxLines,
            modifier = Modifier
                .weight(1f)
                .padding(vertical = 2.dp)
        )
        QueuedItemActions(
            msg = msg,
            label = display.singleLine,
            talkBackOn = talkBackOn,
            onSendNow = onSendNow,
            onDelete = onDelete
        )
    }
}

@Composable
private fun QueuedItemActions(
    msg: QueuedMessage,
    label: String,
    talkBackOn: Boolean,
    onSendNow: (String) -> Unit,
    onDelete: (String) -> Unit
) {
    val windowColors = LocalWindowColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        if (msg.isPending) {
            // sent from here, not confirmed by the agent yet
            CircularProgressIndicator(
                strokeWidth = 1.5.dp,
                color = windowColors.textSecondary,
                modifier = Modifier
                    .padding(horizontal = 6.dp)
                    .size(13.dp)
                    .clearAndSetSemantics { contentDescription = L.common.loading }
            )
        }
        if (msg.canSendNow) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .a11yMinTouchTarget(talkBackOn)
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onSendNow(msg.id) }
            ) {
                Icon(
                    imageVector = Icons.Rounded.ArrowUpward,
                    contentDescription = L.components.queuedMessagesCard.sendNowValue(label.take(60)),
                    tint = windowColors.onBackground,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
        if (msg.canDelete) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .a11yMinTouchTarget(talkBackOn)
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button) { onDelete(msg.id) }
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = L.components.queuedMessagesCard.deleteValue(label.take(60)),
                    tint = windowColors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}
