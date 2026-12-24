package ai.antigem.companion.chat

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.MarkdownContent
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Optional caller-owned draft holder for [CompanionSheet].
 *
 * Kept in memory only (never saved across process death). Callers that want the draft to survive the sheet closing
 * should create one instance per [CompanionSession], keep it, and pass it again; the sheet itself uses a private
 * session-keyed holder when this is null.
 */
@Stable
class CompanionDraftHolder(initialText: String = "") {
    var text by mutableStateOf(initialText)
}

/**
 * The companion conversation in an accessible, expandable Material3 bottom sheet.
 *
 * Closing the sheet only calls [onDismiss]: it never stops the running session. The draft is cleared only after
 * [CompanionSession.send] accepts it. Nothing is sent automatically. Pending approval and question requests are
 * shown only when a [CompanionRequests] source is supplied.
 */
@Composable
fun CompanionSheet(session: CompanionSession, onDismiss: () -> Unit) {
    CompanionSheet(session, null, null, null, onDismiss)
}

/**
 * Same as [CompanionSheet] with an optional memory-only [draftHolder] scoped by the caller to [session].
 */
@Composable
fun CompanionSheet(session: CompanionSession, draftHolder: CompanionDraftHolder?, onDismiss: () -> Unit) {
    CompanionSheet(session, draftHolder, null, null, onDismiss)
}

/**
 * Same as [CompanionSheet] with an optional runtime activity [snapshot] shown as compact,
 * non-interactive status labels under the header.
 */
@Composable
fun CompanionSheet(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder?,
    snapshot: CompanionActivitySnapshot?,
    onDismiss: () -> Unit
) {
    CompanionSheet(session, draftHolder, snapshot, null, onDismiss)
}

/**
 * Same as [CompanionSheet] with an optional [requests] source for pending approval and question cards.
 * Handler readiness is reported only while the sheet is visible and resumed, and reset on disposal.
 */
@Composable
fun CompanionSheet(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder?,
    snapshot: CompanionActivitySnapshot?,
    requests: CompanionRequests? = null,
    onDismiss: () -> Unit
) {
    // Everything below is recreated per session, so error/draft/list state from a previous session never flashes.
    key(session) {
        val localDraft = remember { CompanionDraftHolder() }
        CompanionSheetContent(session, draftHolder ?: localDraft, snapshot, requests, onDismiss)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompanionSheetContent(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder,
    snapshot: CompanionActivitySnapshot?,
    requests: CompanionRequests?,
    onDismiss: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val messages by session.messages.collectAsStateWithLifecycle()
    val streaming by session.streaming.collectAsStateWithLifecycle()
    val canSend by session.canSend.collectAsStateWithLifecycle()
    val problem by session.problem.collectAsStateWithLifecycle()
    val emptyRequests = remember { MutableStateFlow<List<ai.antigem.data.agent.codex.CodexPending>>(emptyList()) }
    val pendingApprovals by (requests?.pendingApprovals ?: emptyRequests).collectAsStateWithLifecycle()
    val pendingQuestions by (requests?.pendingQuestions ?: emptyRequests).collectAsStateWithLifecycle()
    val hasPendingRequests = pendingApprovals.isNotEmpty() || pendingQuestions.isNotEmpty()
    val requestHandlerAvailable = rememberCompanionRequestHandlerAvailable(requests)

    // Only user/assistant text is shown: raw tool, system and summary messages never reach the UI or scroll logic.
    val visibleMessages = messages.filter {
        (it.role == MessageRole.USER || it.role == MessageRole.ASSISTANT) && it.content.isNotBlank()
    }
    val listState = rememberLazyListState()
    val talkBackOn = rememberTalkBackOn()
    val sheetState = rememberSheetStateFullUnderTalkBack()

    LaunchedEffect(visibleMessages.size) {
        if (visibleMessages.isEmpty()) return@LaunchedEffect
        // Follow new messages only while already near the bottom; reading history never gets yanked down.
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        val nearBottom = lastVisible == null || lastVisible >= visibleMessages.size - 2
        if (nearBottom) listState.animateScrollToItem(visibleMessages.lastIndex)
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = windowColors.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        dragHandle = { BottomSheetDefaults.DragHandle() }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .imePadding()
                .padding(horizontal = 18.dp)
                .padding(bottom = 14.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = L.settings.companionSheet.title,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = windowColors.onBackground,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() }
                )
                IconButton(
                    onClick = onDismiss,
                    modifier = Modifier.a11yMinTouchTarget(talkBackOn)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = L.settings.companionSheet.close,
                        tint = windowColors.onBackground.copy(alpha = 0.75f)
                    )
                }
            }

            if (snapshot != null) {
                CompanionActivityHeader(snapshot)
            }

            if (requests != null && hasPendingRequests) {
                CompanionRequestPanel(
                    requests = requests,
                    approvals = pendingApprovals,
                    questions = pendingQuestions,
                    enabled = requestHandlerAvailable
                )
            }

            problem?.takeIf { it.isNotBlank() }?.let { message ->
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = windowColors.danger.copy(alpha = 0.12f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = message,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = windowColors.danger,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp)
                    )
                }
                Spacer(Modifier.height(8.dp))
            }

            LazyColumn(
                state = listState,
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (visibleMessages.isEmpty()) {
                    item(key = "empty") {
                        Text(
                            text = L.settings.companionSheet.empty,
                            fontSize = 13.sp,
                            color = windowColors.textSecondary,
                            modifier = Modifier.padding(vertical = 12.dp)
                        )
                    }
                }
                items(visibleMessages, key = { it.id }) { message ->
                    CompanionMessageRow(message)
                }
                if (streaming) {
                    item(key = "streaming") {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = windowColors.primary
                            )
                            Spacer(Modifier.width(8.dp))
                            Text(
                                text = L.settings.companionSheet.streaming,
                                fontSize = 12.5.sp,
                                color = windowColors.textSecondary
                            )
                        }
                    }
                }
            }

            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = draftHolder.text,
                    onValueChange = { draftHolder.text = it },
                    modifier = Modifier.weight(1f),
                    placeholder = {
                        Text(
                            text = L.settings.companionSheet.placeholder,
                            fontSize = 14.sp
                        )
                    },
                    maxLines = 4,
                    shape = RoundedCornerShape(18.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = windowColors.primary,
                        cursorColor = windowColors.primary
                    )
                )
                Spacer(Modifier.width(8.dp))
                if (streaming) {
                    FilledIconButton(
                        onClick = { session.stop() },
                        modifier = Modifier.a11yMinTouchTarget(talkBackOn),
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError
                        )
                    ) {
                        Icon(
                            imageVector = Icons.Default.Stop,
                            contentDescription = L.settings.companionSheet.stop
                        )
                    }
                } else {
                    val outgoing = draftHolder.text.trim()
                    val sendEnabled = canSend && outgoing.isNotEmpty() && !hasPendingRequests
                    FilledIconButton(
                        onClick = {
                            if (sendEnabled) {
                                val accepted = try {
                                    session.send(outgoing)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Throwable) {
                                    false
                                }
                                if (accepted) draftHolder.text = ""
                            }
                        },
                        enabled = sendEnabled,
                        modifier = Modifier.a11yMinTouchTarget(talkBackOn)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Send,
                            contentDescription = L.settings.companionSheet.send
                        )
                    }
                }
            }
        }
    }
}

/**
 * Compact activity labels under the sheet header: pending approvals and questions first, then an offline hub
 * notice, then running sessions and the worker subset. Nothing is shown when every field is idle and the hub is
 * online; no label is clickable and no snapshot string is ever rendered.
 */
private data class CompanionActivityLabel(val text: String, val color: Color)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionActivityHeader(snapshot: CompanionActivitySnapshot) {
    val windowColors = LocalWindowColors.current
    val items = buildList {
        if (snapshot.approvals > 0) {
            add(CompanionActivityLabel("${L.settings.companionSheet.approvals} ${snapshot.approvals}", windowColors.warning))
        }
        if (snapshot.questions > 0) {
            add(CompanionActivityLabel("${L.settings.companionSheet.questions} ${snapshot.questions}", windowColors.warning))
        }
        if (!snapshot.hubOnline) {
            add(CompanionActivityLabel(L.settings.companionSheet.hubOffline, windowColors.danger))
        }
        if (snapshot.running > 0) {
            add(CompanionActivityLabel("${L.settings.companionSheet.running} ${snapshot.running}", windowColors.primary))
        }
        // active workers are a subset of running work, never added to the running total
        if (snapshot.activeWorkers > 0) {
            add(CompanionActivityLabel("${L.settings.companionSheet.workers} ${snapshot.activeWorkers}", windowColors.textSecondary))
        }
    }
    if (items.isEmpty()) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            items.forEach { item ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = item.color.copy(alpha = 0.12f),
                    border = BorderStroke(1.dp, item.color.copy(alpha = 0.25f))
                ) {
                    Text(
                        text = item.text,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = item.color,
                        maxLines = 1,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }
        }
        Spacer(Modifier.height(4.dp))
        Text(
            text = L.settings.companionSheet.partialVisibility,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = windowColors.textSecondary.copy(alpha = 0.8f),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun CompanionMessageRow(message: ChatMessage) {
    val windowColors = LocalWindowColors.current
    when (message.role) {
        MessageRole.USER -> {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = windowColors.userBubble,
                    modifier = Modifier.widthIn(max = 320.dp)
                ) {
                    SelectionContainer {
                        Text(
                            text = message.content,
                            fontSize = 15.sp,
                            lineHeight = 22.sp,
                            color = windowColors.onBackground,
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)
                        )
                    }
                }
            }
        }
        MessageRole.ASSISTANT -> {
            if (message.content.isNotBlank()) {
                MarkdownContent(
                    content = message.content,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
        else -> Unit
    }
}
