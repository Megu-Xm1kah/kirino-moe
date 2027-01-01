package ai.antigem.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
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
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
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
import ai.antigem.theme.LocalWorkspacePaused
import ai.antigem.ui.chat.LocalStudioReadOnly
import ai.antigem.ui.drawer.panelOptions

@Composable
internal fun PendingCallbackQueue(receiver: String) {
    if (receiver.isBlank() || receiver == "new") return
    val all by ChatMcp.pendingCallbacks.collectAsStateWithLifecycle()
    if (all.isEmpty()) return
    val rows = all.values.filter { ChatMcp.resolveId(it.receiver) == ChatMcp.resolveId(receiver) }
    if (rows.isEmpty()) return
    var expanded by remember(receiver) { mutableStateOf(false) }
    val accent = if (MaterialTheme.colorScheme.surface.luminance() < .5f)
        Color(0xFF49DDF5) else Color(0xFF006577)
    val label = L.components.queuedMessagesCard.callbacksPending(rows.size)
    val action = if (expanded) L.common.collapse else L.common.expand
    Surface(
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        shape = RoundedCornerShape(14.dp),
        color = accent.copy(alpha = .10f).compositeOver(MaterialTheme.colorScheme.surface),
        border = BorderStroke(1.dp, accent.copy(alpha = .35f))
    ) {
        Column {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClickLabel = action) { expanded = !expanded }
                    .padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text("↙", color = accent, fontSize = 18.sp)
                Spacer(Modifier.width(8.dp))
                Text(label, Modifier.weight(1f), color = accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                Icon(Icons.Filled.KeyboardArrowDown, null,
                    Modifier.size(20.dp).graphicsLayer { rotationZ = if (expanded) 180f else 0f }, tint = accent)
            }
            if (expanded) {
                Column(Modifier.fillMaxWidth().heightIn(max = 132.dp)
                    .verticalScroll(rememberScrollState()).padding(horizontal = 12.dp)) {
                    rows.forEach { row ->
                        HorizontalDivider(color = accent.copy(alpha = .18f))
                        Text(row.title, Modifier.padding(vertical = 9.dp), fontSize = 13.sp,
                            color = MaterialTheme.colorScheme.onSurface, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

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
        ?: if (msg.attachmentCount == 0) parseAgentPrompt(msg.text)?.takeIf { it.isCallback } else null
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

/**
 * Compact collapsible dock for messages sent while the agent is working, waiting to be delivered
 * (above the input box). Offers "Send now" (interrupts current work) and "Delete" when allowed.
 */
@Composable
fun QueuedMessagesCard(
    messages: List<QueuedMessage>,
    onSendNow: (String) -> Unit,
    onDelete: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val talkBackOn = rememberTalkBackOn()
    val colors = MaterialTheme.colorScheme
    val windowColors = LocalWindowColors.current
    val motionEnabled = !panelOptions().eco &&
        !rememberReducedMotion() &&
        !LocalWorkspacePaused.current &&
        !LocalStudioReadOnly.current

    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(messages.isEmpty()) {
        if (messages.isEmpty()) expanded = false
    }

    val displays = remember(messages) { messages.map { it to formatQueuedDisplay(it) } }
    var renderedDisplays by remember { mutableStateOf(displays) }
    SideEffect {
        if (displays.isNotEmpty()) renderedDisplays = displays
    }
    val visibleDisplays = if (displays.isNotEmpty()) displays else renderedDisplays
    val safeSendNow: (String) -> Unit = { id -> if (messages.any { it.id == id }) onSendNow(id) }
    val safeDelete: (String) -> Unit = { id -> if (messages.any { it.id == id }) onDelete(id) }
    val enterTransition = if (motionEnabled) fadeIn() + expandVertically() else EnterTransition.None
    val exitTransition = if (motionEnabled) fadeOut() + shrinkVertically() else ExitTransition.None
    val chevronRotation = if (motionEnabled) {
        animateFloatAsState(
            targetValue = if (expanded) 180f else 0f,
            label = "queuedDockChevron"
        ).value
    } else if (expanded) {
        180f
    } else {
        0f
    }

    val dockSurface = colors.onSurface.copy(alpha = 0.04f).compositeOver(colors.background)
    val dockBorder = colors.outlineVariant.copy(alpha = 0.55f)

    AnimatedVisibility(
        visible = messages.isNotEmpty(),
        enter = enterTransition,
        exit = exitTransition,
        modifier = modifier
    ) {
        if (visibleDisplays.isEmpty()) return@AnimatedVisibility

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = dockSurface,
            border = BorderStroke(0.75.dp, dockBorder)
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (visibleDisplays.size == 1 && !expanded) {
                    val (firstMsg, firstDisplay) = visibleDisplays.first()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .padding(start = 10.dp, end = 4.dp, top = 3.dp, bottom = 3.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier
                                .weight(1f)
                                .heightIn(min = 30.dp)
                                .a11yMinTouchTarget(talkBackOn)
                                .clip(RoundedCornerShape(8.dp))
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = L.common.expand
                                ) { expanded = true }
                                .semantics {
                                    heading()
                                    liveRegion = LiveRegionMode.Polite
                                    stateDescription = L.components.a11y.collapsed
                                }
                                .padding(end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Schedule,
                                contentDescription = L.components.queuedMessagesCard.n1QueuedMessage,
                                tint = windowColors.textSecondary,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            QueuedPreviewLabel(
                                display = firstDisplay,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        QueuedItemActions(
                            msg = firstMsg,
                            label = firstDisplay.singleLine,
                            talkBackOn = talkBackOn,
                            onSendNow = safeSendNow,
                            onDelete = safeDelete
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 36.dp)
                            .a11yMinTouchTarget(talkBackOn)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = if (expanded) L.common.collapse else L.common.expand
                            ) { expanded = !expanded }
                            .semantics {
                                stateDescription = if (expanded) {
                                    L.components.a11y.expanded
                                } else {
                                    L.components.a11y.collapsed
                                }
                            }
                            .padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Schedule,
                            contentDescription = null,
                            tint = windowColors.textSecondary,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        QueuedCountPill(count = visibleDisplays.size)
                        if (!expanded) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "·",
                                fontSize = 12.sp,
                                color = windowColors.textSecondary
                            )
                            Spacer(Modifier.width(6.dp))
                            QueuedPreviewLabel(
                                display = visibleDisplays.first().second,
                                maxLines = 1,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(4.dp))
                        } else {
                            Spacer(Modifier.weight(1f))
                        }
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = null,
                            tint = windowColors.textSecondary,
                            modifier = Modifier
                                .size(18.dp)
                                .graphicsLayer { rotationZ = chevronRotation }
                        )
                    }
                }

                AnimatedVisibility(
                    visible = expanded,
                    enter = enterTransition,
                    exit = exitTransition
                ) {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        HorizontalDivider(
                            thickness = 0.5.dp,
                            color = colors.outlineVariant.copy(alpha = 0.45f)
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(max = 148.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(vertical = 2.dp)
                        ) {
                            val itemMaxLines = if (visibleDisplays.size == 1) 3 else 1
                            visibleDisplays.forEach { (msg, display) ->
                                QueuedRow(
                                    msg = msg,
                                    display = display,
                                    maxLines = itemMaxLines,
                                    talkBackOn = talkBackOn,
                                    onSendNow = safeSendNow,
                                    onDelete = safeDelete
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QueuedCountPill(count: Int) {
    val colors = MaterialTheme.colorScheme
    val countLabel = if (count == 1) {
        L.components.queuedMessagesCard.n1QueuedMessage
    } else {
        L.components.queuedMessagesCard.messagescountQueuedMessages(count)
    }
    Surface(
        shape = RoundedCornerShape(6.dp),
        color = colors.onSurface.copy(alpha = 0.08f)
    ) {
        Text(
            text = countLabel,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            modifier = Modifier
                .padding(horizontal = 6.dp, vertical = 1.dp)
                .semantics {
                    heading()
                    liveRegion = LiveRegionMode.Polite
                }
        )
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
