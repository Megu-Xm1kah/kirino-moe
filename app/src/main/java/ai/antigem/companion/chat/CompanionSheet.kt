package ai.antigem.companion.chat

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.companion.mascot.BundledMascot
import ai.antigem.companion.mascot.BundledMascotResult
import ai.antigem.companion.mascot.MascotActivity
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSprite
import ai.antigem.companion.mascot.MascotSpriteSet
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.MarkdownContent
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
 * The companion conversation in a themed floating glass card that can expand to full screen.
 *
 * Closing the card only calls [onDismiss]: it never stops the running session. The draft is cleared only after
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
    onDismiss: () -> Unit,
    mascotActivity: MascotActivity = MascotActivity()
) {
    // Everything below is recreated per session, so error/draft/list state from a previous session never flashes.
    key(session) {
        val localDraft = remember { CompanionDraftHolder() }
        CompanionSheetContent(session, draftHolder ?: localDraft, snapshot, requests, onDismiss, mascotActivity)
    }
}

/**
 * One process-wide sprite cache so reopening the card does not re-read and re-decode the bundled pack.
 * The mascot itself is composed by [MascotSprite] with the same sprite set [MascotHost] uses.
 */
private object CompanionMascotCache {
    private val lock = Mutex()
    @Volatile private var cached: MascotSpriteSet? = null

    suspend fun load(context: Context): MascotSpriteSet? {
        cached?.let { return it }
        return lock.withLock {
            cached ?: when (val result = BundledMascot.load(context.applicationContext)) {
                is BundledMascotResult.Ready -> result.mascot.also { cached = it }
                is BundledMascotResult.Unavailable -> null
            }
        }
    }
}

@Composable
private fun CompanionSheetContent(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder,
    snapshot: CompanionActivitySnapshot?,
    requests: CompanionRequests?,
    onDismiss: () -> Unit,
    mascotActivity: MascotActivity
) {
    val windowColors = LocalWindowColors.current
    val context = LocalContext.current
    val messages by session.messages.collectAsStateWithLifecycle()
    val streaming by session.streaming.collectAsStateWithLifecycle()
    val canSend by session.canSend.collectAsStateWithLifecycle()
    val problem by session.problem.collectAsStateWithLifecycle()
    val emptyRequests = remember { MutableStateFlow<List<CompanionPendingRequest>>(emptyList()) }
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
    val reducedMotion = rememberCompanionSystemReducedMotion() || MascotPreferences.current().quiet
    var expanded by remember { mutableStateOf(false) }
    var mascotSprite by remember { mutableStateOf<MascotSpriteSet?>(null) }
    val scrimInteraction = remember { MutableInteractionSource() }
    val cardInteraction = remember { MutableInteractionSource() }

    LaunchedEffect(context) {
        mascotSprite = CompanionMascotCache.load(context)
    }

    LaunchedEffect(visibleMessages.size) {
        if (visibleMessages.isEmpty()) return@LaunchedEffect
        // Follow new messages only while already near the bottom; reading history never gets yanked down.
        val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index
        val nearBottom = lastVisible == null || lastVisible >= visibleMessages.size - 2
        if (nearBottom) listState.animateScrollToItem(visibleMessages.lastIndex)
    }

    BackHandler {
        if (expanded) expanded = false else onDismiss()
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxCardHeight = maxHeight * 0.62f
        if (expanded) {
            Surface(
                modifier = Modifier.fillMaxSize(),
                color = windowColors.background,
                contentColor = windowColors.onBackground,
                tonalElevation = 0.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .imePadding()
                        .padding(horizontal = 18.dp)
                        .padding(top = 10.dp, bottom = 14.dp)
                ) {
                    CompanionSheetHeader(
                        mascotSprite = mascotSprite,
                        mascotActivity = mascotActivity,
                        expanded = true,
                        onToggleExpanded = { expanded = false },
                        onDismiss = onDismiss,
                        talkBackOn = talkBackOn,
                        reducedMotion = reducedMotion,
                        compact = true
                    )
                    if (snapshot != null) {
                        CompanionActivityHeader(snapshot)
                    }
                    CompanionSheetBody(
                        session = session,
                        draftHolder = draftHolder,
                        requests = requests,
                        pendingApprovals = pendingApprovals,
                        pendingQuestions = pendingQuestions,
                        hasPendingRequests = hasPendingRequests,
                        requestHandlerAvailable = requestHandlerAvailable,
                        problem = problem,
                        visibleMessages = visibleMessages,
                        listState = listState,
                        streaming = streaming,
                        canSend = canSend,
                        talkBackOn = talkBackOn,
                        fillAvailable = true
                    )
                }
            }
        } else {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
                    .clickable(
                        interactionSource = scrimInteraction,
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 24.dp)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = (maxCardHeight - 24.dp).coerceAtLeast(120.dp))
                            .clickable(
                                interactionSource = cardInteraction,
                                indication = null,
                                onClick = {}
                            ),
                        shape = RoundedCornerShape(24.dp),
                        color = windowColors.surface.copy(alpha = 0.88f),
                        contentColor = windowColors.onBackground,
                        border = BorderStroke(1.dp, windowColors.border.copy(alpha = 0.7f)),
                        tonalElevation = 0.dp,
                        shadowElevation = 12.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 18.dp)
                                .padding(top = 34.dp, bottom = 14.dp)
                        ) {
                            CompanionSheetHeader(
                                mascotSprite = null,
                                mascotActivity = mascotActivity,
                                expanded = false,
                                onToggleExpanded = { expanded = true },
                                onDismiss = onDismiss,
                                talkBackOn = talkBackOn,
                                reducedMotion = reducedMotion,
                                compact = false
                            )
                            if (snapshot != null) {
                                CompanionActivityHeader(snapshot)
                            }
                            CompanionSheetBody(
                                session = session,
                                draftHolder = draftHolder,
                                requests = requests,
                                pendingApprovals = pendingApprovals,
                                pendingQuestions = pendingQuestions,
                                hasPendingRequests = hasPendingRequests,
                                requestHandlerAvailable = requestHandlerAvailable,
                                problem = problem,
                                visibleMessages = visibleMessages,
                                listState = listState,
                                streaming = streaming,
                                canSend = canSend,
                                talkBackOn = talkBackOn,
                                fillAvailable = false
                            )
                        }
                    }
                }
                if (mascotSprite != null) {
                    MascotSprite(
                        sprite = mascotSprite,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .size(56.dp),
                        requestedState = mascotActivity.ongoing,
                        reducedMotion = reducedMotion,
                        contentDescription = L.settings.mascot.title
                    )
                }
            }
        }
    }
}

@Composable
private fun CompanionSheetHeader(
    mascotSprite: MascotSpriteSet?,
    mascotActivity: MascotActivity,
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    onDismiss: () -> Unit,
    talkBackOn: Boolean,
    reducedMotion: Boolean,
    compact: Boolean
) {
    val windowColors = LocalWindowColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (compact) {
            if (mascotSprite != null) {
                MascotSprite(
                    sprite = mascotSprite,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(30.dp),
                    requestedState = mascotActivity.ongoing,
                    reducedMotion = reducedMotion,
                    contentDescription = L.settings.mascot.title
                )
            }
        }
        Text(
            text = L.settings.companionSheet.title,
            fontSize = if (compact) 16.sp else 17.sp,
            fontWeight = FontWeight.Bold,
            color = windowColors.onBackground,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        IconButton(
            onClick = onToggleExpanded,
            modifier = Modifier.a11yMinTouchTarget(talkBackOn)
        ) {
            Icon(
                imageVector = if (expanded) Icons.Rounded.CloseFullscreen else Icons.Rounded.OpenInFull,
                contentDescription = if (expanded) L.common.collapse else L.common.expand,
                tint = windowColors.onBackground.copy(alpha = 0.75f)
            )
        }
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
}

@Composable
private fun ColumnScope.CompanionSheetBody(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder,
    requests: CompanionRequests?,
    pendingApprovals: List<CompanionPendingRequest>,
    pendingQuestions: List<CompanionPendingRequest>,
    hasPendingRequests: Boolean,
    requestHandlerAvailable: Boolean,
    problem: String?,
    visibleMessages: List<ChatMessage>,
    listState: LazyListState,
    streaming: Boolean,
    canSend: Boolean,
    talkBackOn: Boolean,
    fillAvailable: Boolean
) {
    val windowColors = LocalWindowColors.current

    if (requests != null && hasPendingRequests) {
        Spacer(Modifier.height(6.dp))
        CompanionRequestPanel(
            requests = requests,
            approvals = pendingApprovals,
            questions = pendingQuestions,
            enabled = requestHandlerAvailable
        )
    }

    problem?.takeIf { it.isNotBlank() }?.let { message ->
        Spacer(Modifier.height(6.dp))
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
            .weight(1f, fill = fillAvailable)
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

/** System "remove animations" / reduced motion, observed while the sheet is composed. */
@Composable
private fun rememberCompanionSystemReducedMotion(): Boolean {
    val context = LocalContext.current.applicationContext
    fun read(): Boolean {
        val resolver = context.contentResolver
        return try {
            val animatorScale = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            val transitionScale = Settings.Global.getFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
            animatorScale == 0f || transitionScale == 0f
        } catch (_: Throwable) {
            false
        }
    }
    var reduced by remember { mutableStateOf(read()) }
    DisposableEffect(context) {
        val resolver = context.contentResolver
        val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                reduced = read()
            }
        }
        try {
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.ANIMATOR_DURATION_SCALE),
                false,
                observer
            )
            resolver.registerContentObserver(
                Settings.Global.getUriFor(Settings.Global.TRANSITION_ANIMATION_SCALE),
                false,
                observer
            )
        } catch (_: Throwable) {
            // Settings provider unavailable: keep the value read at composition time.
        }
        onDispose {
            try {
                resolver.unregisterContentObserver(observer)
            } catch (_: Throwable) {
                // Ignore.
            }
        }
    }
    return reduced
}
