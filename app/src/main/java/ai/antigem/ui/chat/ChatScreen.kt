package ai.antigem.ui.chat

import ai.antigem.ui.components.HeaderButton
import ai.antigem.ui.components.headerPress

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import ai.antigem.theme.themeWallpaper
import ai.antigem.ui.components.ChatToast
import ai.antigem.ui.components.ChatToastType
import ai.antigem.ui.components.AppToastHelper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.compose.animation.*
import androidx.compose.animation.core.FastOutSlowInEasing
import ai.antigem.ui.components.rememberReducedMotion
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import ai.antigem.ui.core.coreEdgeSwipe
import ai.antigem.ui.drawer.scrim
import ai.antigem.ui.drawer.inlineFocus
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.ui.focus.focusProperties
import ai.antigem.domain.model.AgentKind
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import ai.antigem.ui.components.label
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import ai.antigem.data.preferences.AuthPreferences
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.zIndex
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import ai.antigem.data.daemon.FileNode
import ai.antigem.data.daemon.IdeApiClient
import ai.antigem.data.daemon.ProjectItem
import ai.antigem.data.daemon.IdeDaemonManager
import ai.antigem.domain.model.AiModel
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolType
import ai.antigem.theme.*
import ai.antigem.theme.drawerContentBackdrop
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import ai.antigem.ui.components.ActiveContextSummaryCard
import ai.antigem.ui.components.AttachmentSelectorBottomSheet
import ai.antigem.ui.components.ChatInputBar
import ai.antigem.ui.components.ChatTelemetryDialog
import ai.antigem.ui.components.LiveSummarizingCard
import ai.antigem.ui.components.MessageBubble
import ai.antigem.ui.components.RawPayloadDialog
import ai.antigem.ui.components.TerminalInspectorDialog
import ai.antigem.ui.components.LocalTerminalDialog
import ai.antigem.ui.components.LocalTerminalContent
import ai.antigem.ui.settings.LocalToolsInstallDialog
import ai.antigem.data.local.LocalEnvironmentManager
import ai.antigem.ui.drawer.ChatHistoryDrawer
import ai.antigem.ui.core.CoreSidebar
import ai.antigem.ui.agents.AgentMark
import ai.antigem.ui.models.ModelSelectorBottomSheet
import ai.antigem.ui.models.ThinkingSelectorBottomSheet
import ai.antigem.ui.settings.SettingsDialog
import ai.antigem.ui.components.MarkdownBlock
import ai.antigem.ui.components.MarkdownBlockView
import ai.antigem.ui.components.isSelectableText
import ai.antigem.ui.components.isFeedText
import ai.antigem.ui.components.feedPlainText
import ai.antigem.ui.components.feedselect.FeedSelectionLayer
import ai.antigem.ui.components.feedselect.LocalFeedIsland
import ai.antigem.ui.components.feedselect.LocalFeedItem
import ai.antigem.ui.components.feedselect.rememberFeedSelectionState
import ai.antigem.ui.components.parseMarkdownBlocks
import ai.antigem.ui.components.UserMessageBubble
import ai.antigem.ui.components.AssistantMessageFooter
import ai.antigem.ui.components.ThinkingAccordion
import ai.antigem.ui.components.ConnectionStatusBadge
import ai.antigem.ui.components.FileLinkHandler
import ai.antigem.ui.components.LocalFileLinkHandler
import ai.antigem.ui.components.FileDetailsDialog
import ai.antigem.ui.components.MarkdownDocViewerModal
import ai.antigem.ui.components.SharedChatViewerModal
import ai.antigem.ui.components.SharedChatLoadingDialog
import ai.antigem.ui.components.ProjectPickerDialog
import ai.antigem.ui.components.ToolCallExpansionCache
import ai.antigem.ui.components.CodeBlockExpansionCache
import ai.antigem.ui.bubble.FloatingChatActivity
import android.app.Activity
import ai.antigem.ui.drawer.ArtifactsDrawerContent
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.interaction.MutableInteractionSource
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ai.antigem.ui.cloud.cloudProjectsSection
import ai.antigem.ui.components.hiddenWhileOffscreen
import ai.antigem.i18n.L
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

enum class ScrollDirection { UP, DOWN }

/**
 * Keeps the end of the chat on screen while the agent works ([working]): the scroll is requested in the same
 * composition as the new rows, so it applies in the same layout pass and the end never drops below the screen while a
 * reply grows. It reads the auto-scroll and dragging flags itself: when they flip (every scroll starts and ends with
 * them) only this recomposes, not the chat screen.
 */
@Composable
private fun FollowTail(
    listState: LazyListState,
    // the rows themselves, not their count: a reply growing inside its last row makes a new list of the same size,
    // and the end must be pinned again for it
    rows: List<ChatFeedItem>,
    working: Boolean,
    shouldAutoScroll: () -> Boolean,
    isUserDragging: () -> Boolean
) {
    // a jump to a prompt (prompt list / arrows) pauses following until the list is back at its end; also never
    // pin while a scroll/fling is in progress (an upward fling must not be snapped back mid-motion)
    if (rows.isEmpty() || !working) return
    val reducedMotion = rememberReducedMotion()
    val end = rows.size
    LaunchedEffect(listState, end, reducedMotion) {
        fun canFollow() = shouldAutoScroll() && !isUserDragging() &&
            !listState.isScrollInProgress && !PromptJumpHold.holds(listState)
        var lastFrame = 0L
        while (true) {
            snapshotFlow { canFollow() && listState.canScrollForward }.first { it }
            val now = withFrameNanos { it }
            if (!canFollow() || !listState.canScrollForward) continue
            val layout = listState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull() ?: continue
            if (reducedMotion || last.index < layout.totalItemsCount - 2) {
                listState.requestScrollToItem(end)
            } else {
                val overflow = last.offset + last.size + layout.afterContentPadding - layout.viewportEndOffset
                // Time-based easing keeps line growth smooth on both 60 and 120 Hz displays.
                val elapsed = (now - lastFrame).takeIf { it in 1L..50_000_000L } ?: 16_666_667L
                lastFrame = now
                val fraction = 1f - kotlin.math.exp(-elapsed / 55_000_000f)
                val step = maxOf(overflow * fraction, if (last.index < layout.totalItemsCount - 1) 48f * fraction else 1f)
                listState.scrollBy(step)
            }
        }

    }
}

/** How often the chat screen takes message updates while the newest message is off screen (see [pacedMessages]). */
private const val MESSAGE_PACE_MS = 250L

/** Cap of a Markdown document loaded for the viewer (a multi-MB file would stall the UI and can OOM). */
private const val MAX_MARKDOWN_PREVIEW_CHARS = 2 * 1024 * 1024

/**
 * Reads a Markdown file for the viewer off the main thread, capped: [fallback] (the bridge's read, or the
 * already loaded text) when the file is missing or unreadable.
 */
private suspend fun readMarkdownPreview(path: String, fallback: suspend () -> String = { "" }): String =
    withContext(Dispatchers.IO) {
        val f = File(path)
        if (!f.exists()) return@withContext fallback()
        runCatching {
            f.reader().use { r ->
                val sb = StringBuilder()
                val buf = CharArray(64 * 1024)
                while (sb.length < MAX_MARKDOWN_PREVIEW_CHARS) {
                    val n = r.read(buf)
                    if (n < 0) break
                    sb.append(buf, 0, minOf(n, MAX_MARKDOWN_PREVIEW_CHARS - sb.length))
                }
                if (r.read() >= 0) sb.append("\n\n… (preview truncated at 2 MB)") else sb
            }.toString()
        }.getOrElse { fallback() }
    }

/**
 * The messages for the chat screen. While [slow] (no row of the newest message is on screen: the user reads older
 * messages while a reply may be streaming), updates are passed on at most every [MESSAGE_PACE_MS], always the newest
 * one: the screen and its list rebuild a few times a second instead of on every streamed word. Passed on at once:
 * every update when not [slow], the first list, another chat's list, a list that got shorter or emptied (edit,
 * rewind, reload), and the newest list the moment [slow] ends. Nothing is ever dropped: the last update always
 * arrives, at most [MESSAGE_PACE_MS] late.
 */
private fun pacedMessages(
    source: kotlinx.coroutines.flow.StateFlow<ChatViewModel.ScreenFeed>,
    slow: () -> Boolean
): kotlinx.coroutines.flow.Flow<ChatViewModel.ScreenFeed> = kotlinx.coroutines.flow.channelFlow {
    var sent: ChatViewModel.ScreenFeed? = null
    var sentAt = 0L
    var timer: kotlinx.coroutines.Job? = null
    suspend fun pass(list: ChatViewModel.ScreenFeed) {
        sent = list
        sentAt = android.os.SystemClock.uptimeMillis()
        send(list)
    }
    launch {
        // the newest message came on screen: what was held back follows at once
        snapshotFlow { slow() }.collect { isSlow ->
            if (!isSlow) {
                timer?.cancel()
                timer = null
                val newest = source.value
                if (newest !== sent) pass(newest)
            }
        }
    }
    source.collect { feed ->
        val last = sent
        val list = feed.messages
        val lastList = last?.messages
        // (the loading flag changing passes at once too: it goes with its messages)
        val urgent = last == null || lastList == null || !slow() || feed.loading != last.loading || list.isEmpty() ||
            lastList.isEmpty() || list.size < lastList.size || list.first().conversationId != lastList.first().conversationId
        val wait = MESSAGE_PACE_MS - (android.os.SystemClock.uptimeMillis() - sentAt)
        if (urgent || wait <= 0) {
            timer?.cancel()
            timer = null
            pass(feed)
        } else if (timer == null) {
            timer = launch {
                delay(wait)
                timer = null
                pass(source.value)
            }
        }
    }
}

/**
 * The "+" image picker. Android 10 and newer: unchanged (the phone's gallery or any app that offers images). Android 9
 * and below: Android's own file picker, because many galleries on those phones ignore "pick several" and return one
 * image; the file picker always allows several (long-press the first, then tap more).
 */
private class PickImagesContract : ActivityResultContracts.GetMultipleContents() {
    override fun createIntent(context: android.content.Context, input: String): Intent =
        if (android.os.Build.VERSION.SDK_INT <= android.os.Build.VERSION_CODES.P) {
            Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE)
                .setType(input)
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        } else {
            super.createIntent(context, input)
        }
}

/**
 * Images or files put into the chat box from the keyboard or by Paste become attachments, like ones picked with "+".
 * Top level (passed as `::attachPastedUris`) so ChatScreen's content lambda captures nothing new.
 */
private fun attachPastedUris(uris: List<Uri>) {
    val vm = ChatViewModelHolder.peek() ?: return
    vm.addAttachmentsFromUris(uris, vm.getApplication())
}

/** The index of the first row of the newest message in [rows] (rows.size when no row belongs to a message). */
private fun firstRowOfNewestMessage(rows: List<ChatFeedItem>): Int {
    var newest: String? = null
    var first = rows.size
    for (i in rows.indices.reversed()) {
        val id = rows[i].messageIdOrNull() ?: continue
        if (newest == null) newest = id else if (id != newest) break
        first = i
    }
    return first
}

/** The message a row belongs to (null for dividers and voice-call markers). */
private fun ChatFeedItem.messageIdOrNull(): String? = when (this) {
    is ChatFeedItem.AssistantBlock -> messageId
    is ChatFeedItem.AssistantThinking -> messageId
    is ChatFeedItem.AssistantTyping -> messageId
    is ChatFeedItem.AssistantFooter -> message.id
    is ChatFeedItem.StreamingMessage -> message.id
    is ChatFeedItem.User -> message.id
    is ChatFeedItem.Summary -> message.id
    is ChatFeedItem.JarvisEvent -> message.id
    is ChatFeedItem.StepGroup -> steps.firstOrNull()?.messageId
    else -> null
}

/**
 * The floating "jump to the newest message" button, centered above the input: shown whenever the list is not at its
 * end (as in most chat apps). It reads that flag itself, so while scrolling only the button redraws when it flips.
 */
@Composable
private fun ChatJumpButton(
    isAtBottom: () -> Boolean,
    rowCount: Int,
    modifier: Modifier,
    onJump: () -> Unit
) {
    androidx.compose.animation.AnimatedVisibility(
        visible = !isAtBottom() && rowCount > 2,
        enter = fadeIn() + scaleIn(initialScale = 0.8f),
        exit = fadeOut() + scaleOut(targetScale = 0.8f),
        modifier = modifier
    ) {
        Surface(
            modifier = Modifier
                .a11yMinTouchTarget(LocalTalkBackOn.current)
                .size(38.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button) { onJump() },
            shape = CircleShape,
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            shadowElevation = 6.dp,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.fillMaxSize()
            ) {
                Icon(
                    imageVector = Icons.Default.ArrowDownward,
                    contentDescription = L.chat.screen.jumpToBottom,
                    tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
                    modifier = Modifier.size(20.dp)
                )
            }
        }
    }
}



/**
 * The centered Phone | Cloud segmented switcher of a fresh chat: where the next chat runs (this phone or the
 * remote host). A segment whose mode has no enabled harness is disabled (and dimmed), so an empty mode can
 * never be selected; the pick handlers also move the fresh chat to an agent of the chosen mode.
 */
@Composable
private fun NewChatHostSwitcher(
    cloudSelected: Boolean,
    phoneEnabled: Boolean,
    cloudEnabled: Boolean,
    agent: ai.antigem.domain.model.AgentKind,
    onPhoneSelected: () -> Unit,
    onCloudSelected: () -> Unit,
    modifier: Modifier = Modifier
) {
    val agentAccent = when (agent) {
        ai.antigem.domain.model.AgentKind.OPENCODE -> ai.antigem.ui.components.OpenCodeAccent
        ai.antigem.domain.model.AgentKind.CODEX -> ai.antigem.ui.components.CodexAccent
        ai.antigem.domain.model.AgentKind.DSH -> ai.antigem.ui.components.DshAccent
        ai.antigem.domain.model.AgentKind.CLAUDE -> ai.antigem.ui.components.ClaudeAccent
        ai.antigem.domain.model.AgentKind.LOCAL -> ai.antigem.ui.components.LocalAccent
        else -> ai.antigem.ui.components.AgyAccent
    }
    val phoneSelected = !cloudSelected
    val phoneBg by animateColorAsState(if (phoneSelected) agentAccent.copy(alpha = 0.16f) else Color.Transparent)
    val phoneContent by animateColorAsState(
        when {
            phoneSelected -> agentAccent
            !phoneEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
        }
    )
    val cloudBg by animateColorAsState(if (cloudSelected) agentAccent.copy(alpha = 0.16f) else Color.Transparent)
    val cloudContent by animateColorAsState(
        when {
            cloudSelected -> agentAccent
            !cloudEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            else -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
        }
    )
    // the cloud glyph itself is sky-blue in every state (dimmed only while disabled), like the title's cloud icon
    val cloudIcon by animateColorAsState(
        when {
            cloudSelected -> Color(0xFF38BDF8)
            !cloudEnabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
            else -> Color(0xFF38BDF8).copy(alpha = 0.72f)
        }
    )
    Surface(
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)),
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Surface(
                shape = RoundedCornerShape(50),
                color = phoneBg,
                border = if (phoneSelected) BorderStroke(1.dp, agentAccent.copy(alpha = 0.35f)) else null,
                modifier = Modifier.selectable(selected = phoneSelected, enabled = phoneEnabled, role = Role.RadioButton) {
                    onPhoneSelected()
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Outlined.Smartphone, contentDescription = null, tint = phoneContent, modifier = Modifier.size(15.dp))
                    Text(
                        L.chat.remoteTarget.phone,
                        color = phoneContent,
                        fontSize = 13.sp,
                        fontWeight = if (phoneSelected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
            Surface(
                shape = RoundedCornerShape(50),
                color = cloudBg,
                border = if (cloudSelected) BorderStroke(1.dp, agentAccent.copy(alpha = 0.35f)) else null,
                modifier = Modifier.selectable(selected = cloudSelected, enabled = cloudEnabled, role = Role.RadioButton) {
                    onCloudSelected()
                }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Filled.Cloud, contentDescription = null, tint = cloudIcon, modifier = Modifier.size(15.5.dp))
                    Text(
                        L.chat.remoteTarget.cloud,
                        color = cloudContent,
                        fontSize = 13.sp,
                        fontWeight = if (cloudSelected) FontWeight.SemiBold else FontWeight.Medium
                    )
                }
            }
        }
    }
}

/**
 * The chat page: header, message feed, composer and drawers around one chat, plus its overlays.
 *
 * Split (2026-12-21): the header ([ChatTopBar]), the message list ([ChatFeedSection]), the composer
 * ([ChatComposerBar]), the left drawer ([ChatDrawerHost]) and the Core / artifacts surfaces ([ChatCorePanel],
 * [ChatArtifactsSheet]) are their own composables below this function. Each one takes exactly the state it reads
 * and hands its writes back through on* setters, so the rendered tree and its modifiers are unchanged.
 *
 * Still here: the shared state web (the ~140 collectAsState and the values derived from them) and the inline
 * dialogs/overlays built on it. TODO: give that state small per-area holders (like the ChatViewModel facades)
 * and extract the remaining overlays; that rewrite needs a compile pass to be safe, so it waits for CI.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ChatScreen(
    viewModel: ChatViewModel = viewModel(),
    // which window this is: the main activity or the floating chat, so each takes only its own requests
    surface: ChatViewModel.Surface = ChatViewModel.Surface.MAIN,
    isInFloatingWindow: Boolean = false,
    onOpenFullScreen: () -> Unit = {},
    onMinimizeWindow: () -> Unit = {},
    onNavigateToIde: () -> Unit = {},
    onNavigateToTerminal: () -> Unit = {},
    onNavigateToBrowser: () -> Unit = {},
    // null where that screen doesn't exist (the floating chat window): its header icon is then hidden
    onNavigateToNotes: (() -> Unit)? = null,
    onNavigateToFiles: (() -> Unit)? = null,
    // Y (root px) where the bottom input area starts, including the jump-to-top/bottom button that floats just above
    // it; the floating app switcher keeps above it while the keyboard is open. null while the text box is expanded over
    // the screen: the switcher then stays where the user put it, like on screens without an input box
    onBottomAreaTopChanged: (Float?) -> Unit = {}
) {
    val context = LocalContext.current
    val windowColors = LocalWindowColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val scope = rememberCoroutineScope()
    val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
    // The sidebar is 82% of the screen width, so turning the phone (e.g. a landscape full-screen video)
    // changes its width; the drawer then moves to whichever position is nearest and can open by itself.
    // Remember where it was before the width changed and put it back once the new layout is in.
    val drawerScreenWidthDp = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp
    val drawerValueBeforeResize = remember(drawerScreenWidthDp) { drawerState.targetValue }
    LaunchedEffect(drawerScreenWidthDp) {
        withFrameNanos { }
        withFrameNanos { }
        if (drawerState.currentValue != drawerValueBeforeResize && !drawerState.isAnimationRunning) {
            drawerState.snapTo(drawerValueBeforeResize)
        }
    }
    var showArtifactsDrawer by rememberSaveable { mutableStateOf(false) }

    val lifecycleOwner = LocalLifecycleOwner.current

    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val jarvisConversations by viewModel.jarvisConversations.collectAsStateWithLifecycle()
    val currentConv by viewModel.currentConversation.collectAsStateWithLifecycle()
    // a Claude Code subagent's transcript: it can only be read
    val isSubagentReadOnly = currentConv?.readOnly == true
    // an orchestrator-managed viewer chat: the composer folds into a strip until the user takes it over
    remember(context) { ai.antigem.data.chat.ChatReadOnly.init(context) }
    val readOnlyIds by ai.antigem.data.chat.ChatReadOnly.readOnlyIds.collectAsStateWithLifecycle()
    val isManagedReadOnly = currentConv?.id?.let { it in readOnlyIds } == true
    val isReadOnlyChat = isSubagentReadOnly || isManagedReadOnly
    // the chat above a managed one, for the strip (its agent's own parent first, then a summon link)
    remember(context) { ai.antigem.data.preferences.SummonedChatLinks.init(context) }
    val summonedLinks by ai.antigem.data.preferences.SummonedChatLinks.links.collectAsStateWithLifecycle()
    val readOnlyParentTitle = rememberReadOnlyParentTitle(currentConv, conversations, jarvisConversations, summonedLinks)
    // subagents of the chat on screen (and theirs), newest first: the agents chip of the Claude strip
    val chatSubagents = remember(conversations, currentConv?.id) {
        val root = currentConv?.id
        if (root == null) emptyList() else {
            val byParent = conversations.filter { it.parentConversationId != null }.groupBy { it.parentConversationId }
            val seen = HashSet<String>()
            val out = ArrayList<ai.antigem.domain.model.Conversation>()
            fun collect(id: String) {
                byParent[id].orEmpty().forEach { c -> if (seen.add(c.id)) { out.add(c); collect(c.id) } }
            }
            collect(root)
            out.sortedByDescending { it.createdAt }
        }
    }
    val newChatAgent by viewModel.newChatAgent.collectAsStateWithLifecycle()
    val isClaudeChat = currentConv?.agent == ai.antigem.domain.model.AgentKind.CLAUDE
    val isOpenCodeChat = currentConv?.agent == ai.antigem.domain.model.AgentKind.OPENCODE
    val isCodexChat = currentConv?.agent == ai.antigem.domain.model.AgentKind.CODEX
    /** An on-device chat (the app runs the model itself: no server, tools or app context). */
    val isLocalChat = currentConv?.agent == ai.antigem.domain.model.AgentKind.LOCAL
    /** A DeepSeek Harness chat (inside the content lambdas use ai.antigem.ui.dsh.isDshChatOnScreen(): capture limit). */
    val isDshChat = currentConv?.agent == ai.antigem.domain.model.AgentKind.DSH
    /** The chat on screen is Antigravity's (its hub, bridge banners and sign-in apply). */
    val isAgyChat = !isClaudeChat && !isOpenCodeChat && !isCodexChat && !isLocalChat && !isDshChat
    val activeRemoteTarget by viewModel.activeRemoteTarget.collectAsStateWithLifecycle()
    val dshRemoteUrl by viewModel.dshPrefs.remoteUrl.collectAsStateWithLifecycle()
    val dshRemoteToken by viewModel.dshPrefs.remoteToken.collectAsStateWithLifecycle()
    val isRemoteBoxConfigured = dshRemoteUrl.isNotBlank() && dshRemoteToken.isNotBlank()
    val newChatBoxTarget by viewModel.dshPrefs.newChatBoxTarget.collectAsStateWithLifecycle()
    val openCodeBackend = if (isOpenCodeChat && activeRemoteTarget) viewModel.remoteOpenCodeBackend else viewModel.openCodeBackend
    val openCodePending by openCodeBackend.pendingPermissions.collectAsStateWithLifecycle()
    val openCodeState by openCodeBackend.state.collectAsStateWithLifecycle()
    val openCodeStatus by openCodeBackend.status.collectAsStateWithLifecycle()
    val openCodeModelsError by openCodeBackend.modelsError.collectAsStateWithLifecycle()
    var openOpenCodeSettings by remember { mutableStateOf(false) }
    // the OpenCode page Settings opens on (OpenCode CLI for the Install button, Providers from the model picker)
    val settingsPages = remember { ChatSettingsPages() }
    LaunchedEffect(openCodeBackend) {
        openCodeBackend.toasts.collect {
            ai.antigem.ui.components.AppToastHelper.showToast(it, ai.antigem.ui.components.ChatToastType.INFO)
        }
    }
    val codexBackend = if (isCodexChat && activeRemoteTarget) viewModel.remoteCodexBackend else viewModel.codexBackend
    val codexPending by codexBackend.pendingApprovals.collectAsStateWithLifecycle()
    val codexState by codexBackend.chatState.collectAsStateWithLifecycle()
    val codexStatus by codexBackend.status.collectAsStateWithLifecycle()
    val codexAccount by codexBackend.account.collectAsStateWithLifecycle()
    val codexModelsError by codexBackend.modelsError.collectAsStateWithLifecycle()
    var openCodexSettings by remember { mutableStateOf(false) }
    // the Codex page Settings opens on (Account & CLI for the Install button and Sign in, MCP for /mcp)
    LaunchedEffect(codexBackend) {
        codexBackend.toasts.collect {
            ai.antigem.ui.components.AppToastHelper.showToast(it, ai.antigem.ui.components.ChatToastType.INFO)
        }
    }
    LaunchedEffect(Unit) {
        viewModel.dshBackend.toasts.collect {
            ai.antigem.ui.components.AppToastHelper.showToast(it, ai.antigem.ui.components.ChatToastType.INFO)
        }
    }
    val dshPending by viewModel.dshBackend.pendingApprovals.collectAsStateWithLifecycle()
    val dshState by viewModel.dshBackend.state.collectAsStateWithLifecycle()
    val dshStatus by viewModel.dshBackend.status.collectAsStateWithLifecycle()
    val dshModelsError by viewModel.dshBackend.modelsError.collectAsStateWithLifecycle()
    val isFreshNewChat = currentConv == null || currentConv?.title == "New Chat"
    // AGY runs on the Cloud host (or a fresh chat is aimed there): the phone hub's server / sign-in
    // state must not stand in for it (the Box AGY has its own process and auth on the host)
    val agyOnBox = isAgyChat && (activeRemoteTarget || (isFreshNewChat && newChatBoxTarget && isRemoteBoxConfigured))
    // The workspace picker speaks cloud when this chat runs on the remote host (a DSH chat or a routed box
    // chat), or when a fresh chat is aimed there (Cloud toggle, or DSH picked as the new chat's harness).
    val isCloudWorkspaceMode = (isDshChat || activeRemoteTarget) ||
        (isFreshNewChat && isRemoteBoxConfigured && (newChatBoxTarget || newChatAgent == ai.antigem.domain.model.AgentKind.DSH))
    // switching the agent of a new chat starts it again under a new id: the text typed so far goes along to it (read
    // when the chat changes, see the draft effect below)
    val carryDraftToNewChat = remember { booleanArrayOf(false) }
    val pickAgent: (ai.antigem.domain.model.AgentKind) -> Unit = { agent ->
        // AGY picked while the Cloud switch is on but the fresh chat still runs on the hub:
        // start it again so it is pinned to the Box backend
        val current = currentConv
        val needsRemoteRestart = newChatBoxTarget && isRemoteBoxConfigured &&
            agent == ai.antigem.domain.model.AgentKind.AGY && isFreshNewChat && current != null &&
            !viewModel.isBoxChatId(current.id, ai.antigem.domain.model.AgentKind.AGY)
        if (viewModel.setNewChatAgent(agent)) {
            carryDraftToNewChat[0] = true
        } else if (needsRemoteRestart) {
            carryDraftToNewChat[0] = true
            viewModel.startNewChat(ai.antigem.domain.model.AgentKind.AGY)
        }
    }
    val claudeBackend = viewModel.claudeBackend
    val claudePending by claudeBackend.pendingPermissions.collectAsStateWithLifecycle()
    val claudeStatus by viewModel.claudeAccount.status.collectAsStateWithLifecycle()
    val claudeSlashCommands by claudeBackend.slashCommands.collectAsStateWithLifecycle()
    var showClaudeLogin by remember { mutableStateOf(false) }
    val claudeSettingsDeps = remember(viewModel) {
        ai.antigem.ui.claude.ClaudeSettingsDeps(viewModel.claudeAccount, viewModel.claudeConfig, viewModel.claudeBackend, viewModel.claudePrefs)
    }
    LaunchedEffect(Unit) {
        viewModel.claudeAccount.messages.collect {
            ai.antigem.ui.components.AppToastHelper.showToast(it, ai.antigem.ui.components.ChatToastType.INFO)
        }
    }
    // True while none of the newest message's rows is on screen (the user reads older messages while a reply may be
    // streaming): the screen then takes message updates a few times a second instead of on every streamed word, so
    // scrolling through older messages stays smooth (see pacedMessages). Set further down, from the list's layout.
    val readingOlder = remember { mutableStateOf(false) }
    // the messages and the loading flag come as one value (see ChatViewModel.screenFeed): never one without the other
    val feedSource = viewModel.screenFeed
    val screenFeedState = remember(feedSource) { pacedMessages(feedSource) { readingOlder.value } }
        .collectAsStateWithLifecycle(initialValue = feedSource.value)
    val messages by remember(screenFeedState) { derivedStateOf(referentialEqualityPolicy()) { screenFeedState.value.messages } }
    val artifacts by viewModel.artifacts.collectAsStateWithLifecycle()
    val cloudWorkspaces by viewModel.cloudWorkspaces.collectAsStateWithLifecycle()
    val isLoadingCloudWorkspaces by viewModel.isLoadingCloudWorkspaces.collectAsStateWithLifecycle()
    val selectedCloudWorkspace by viewModel.selectedCloudWorkspace.collectAsStateWithLifecycle()
    val selectedModelId by viewModel.selectedModelId.collectAsStateWithLifecycle()
    val availableModels by viewModel.availableModels.collectAsStateWithLifecycle()
    val enabledModels by viewModel.enabledModels.collectAsStateWithLifecycle()
    val isRefreshingModels by viewModel.isRefreshingModels.collectAsStateWithLifecycle()
    val quotas by viewModel.quotas.collectAsStateWithLifecycle()
    val projectId by viewModel.projectId.collectAsStateWithLifecycle()
    val summarizingModelName by viewModel.summarizingModelName.collectAsStateWithLifecycle()
    val pendingQueuedUserMessage by viewModel.pendingQueuedUserMessage.collectAsStateWithLifecycle()

    val sharedConversationPreview by viewModel.sharedConversationPreview.collectAsStateWithLifecycle()
    val isSharedConversationLoading by viewModel.isSharedConversationLoading.collectAsStateWithLifecycle()
    val incomingMarkdownPreview by viewModel.incomingMarkdownPreview.collectAsStateWithLifecycle()
    val isDevModeEnabled by viewModel.isDevModeEnabled.collectAsStateWithLifecycle()
    val chatFontScale by viewModel.chatFontScale.collectAsStateWithLifecycle(initialValue = 1.0f)
    val claudeCompacting by claudeBackend.isCompacting.collectAsStateWithLifecycle()
    // Antigravity: a /compact the user sent is running; the chat's context window reading (/context, its chip)
    val agyCompacting by viewModel.agyBackend.isCompacting.collectAsStateWithLifecycle()
    var showAgyContext by remember { mutableStateOf(false) }
    var showOpenCodeContext by remember { mutableStateOf(false) }
    var openCodeSideQuestion by remember { mutableStateOf<String?>(null) }
    val bridgeStatusMessage by viewModel.bridgeStatusMessage.collectAsStateWithLifecycle()
    val isServerOnline by viewModel.isServerOnline.collectAsStateWithLifecycle()
    val isReconnecting by viewModel.isReconnecting.collectAsStateWithLifecycle()
    val isBridgeOnline by viewModel.isBridgeOnline.collectAsStateWithLifecycle()
    val connectionState by viewModel.connectionState.collectAsStateWithLifecycle()
    val conversationError by viewModel.conversationError.collectAsStateWithLifecycle()
    val activeInstances by viewModel.activeInstances.collectAsStateWithLifecycle()
    val isActivelyRunning by viewModel.isCurrentChatActivelyRunning.collectAsStateWithLifecycle()
    // TalkBack on: the chat speaks "Reply finished", approvals and questions (ChatTalkBackAnnouncer); off: nothing runs
    val talkBackOn = ai.antigem.ui.components.rememberTalkBackOn()
    val isBackgroundActive by viewModel.isCurrentChatBackgroundActive.collectAsStateWithLifecycle()
    val queuedMessages by viewModel.queuedMessages.collectAsStateWithLifecycle()
    val quotaSummary by viewModel.quotaSummary.collectAsStateWithLifecycle()
    val preferredModelName by viewModel.preferredModelName.collectAsStateWithLifecycle()
    val isLocalToolsEnabled by viewModel.isLocalToolsEnabled.collectAsStateWithLifecycle(initialValue = false)
    val isLocalToolsInstalled by viewModel.isLocalToolsInstalled.collectAsStateWithLifecycle(initialValue = false)
    val useSshTerminal by viewModel.useSshTerminal.collectAsStateWithLifecycle(initialValue = false)
    val themeMode by viewModel.themeMode.collectAsStateWithLifecycle(initialValue = viewModel.authPreferences.getThemeModeSync())
    // the floating theme picker opened from the sidebar's palette button
    var showThemePanel by remember { mutableStateOf(false) }
    // Connect to PC: the side bar's PC button and its sheet
    val pcContext = LocalContext.current
    LaunchedEffect(Unit) { ai.antigem.data.pc.PcConnect.init(pcContext) }
    val pcConnectEnabled by ai.antigem.data.pc.PcConnect.enabled.collectAsStateWithLifecycle()
    var showPcSheet by remember { mutableStateOf(false) }
    val agyHubUrl by viewModel.agyHubUrl.collectAsStateWithLifecycle(initialValue = AuthPreferences.currentHubUrl)
    val groupChatsByWorkspace by viewModel.groupChatsByWorkspace.collectAsStateWithLifecycle()
    val groupAgentSteps by viewModel.groupAgentSteps.collectAsStateWithLifecycle()
    val groupStepsMin by viewModel.groupStepsMin.collectAsStateWithLifecycle()
    val consecutiveTools by viewModel.groupConsecutiveTools.collectAsStateWithLifecycle()
    val showMessageStats by viewModel.showMessageStats.collectAsStateWithLifecycle()
    val showArchivedChats by viewModel.showArchivedChats.collectAsStateWithLifecycle()
    val chatHeaderItems by viewModel.chatHeaderItems.collectAsStateWithLifecycle()
    val chatHeaderHidden by viewModel.chatHeaderHidden.collectAsStateWithLifecycle()
    val nativeHeader = !isInFloatingWindow
    val chatHeaderLabels by viewModel.chatHeaderLabels.collectAsStateWithLifecycle()
    // the right-edge Core panel, and the agents menu it can open (both live above the chat)
    var coreOpen by remember { mutableStateOf(false) }
    val corePull = remember { ai.antigem.ui.core.CorePull() }
    var statusMenuOpen by remember { mutableStateOf(false) }
    // A harness tile names one agent: its row opens instead of dropping the choice into the full menu.
    var focusedStatusAgent by remember { mutableStateOf<ai.antigem.domain.model.AgentKind?>(null) }
    // a chat's actions (rename, archive, export…): the sidebar's long-press sheet and the header's ⋮ menu share them
    val chatDrawerActions = remember(viewModel) {
        ai.antigem.ui.drawer.ClaudeDrawerActions(
            loadMessages = { id ->
                if (viewModel.openCodeBackend.conversations.value.any { it.id == id } ||
                    viewModel.remoteOpenCodeBackend.conversations.value.any { it.id == id }) viewModel.loadOpenCodeMessages(id)
                else if (viewModel.codexBackend.conversations.value.any { it.id == id } ||
                    viewModel.remoteCodexBackend.conversations.value.any { it.id == id }) viewModel.loadCodexMessages(id)
                else if (viewModel.localBackend.conversations.value.any { it.id == id }) viewModel.loadLocalMessages(id)
                else if (viewModel.dshBackend.conversations.value.any { it.id == id }) viewModel.loadDshMessages(id)
                else viewModel.loadClaudeMessages(id)
            },
            rename = { id, title -> viewModel.renameConversation(id, title) },
            archive = { id, archived -> viewModel.setConversationArchived(id, archived) },
            restart = { id, onDone -> viewModel.claudeBackend.restartChat(id, onDone) }
        )
    }
    var showNetworkInspectorDialog by remember { mutableStateOf(false) }
    val isTranscribingAudio by viewModel.isTranscribingAudio.collectAsStateWithLifecycle()
    val pendingLoginUrl by viewModel.pendingLoginUrl.collectAsStateWithLifecycle()
    val agyLoginIssue by viewModel.agyLoginIssue.collectAsStateWithLifecycle()
    val hubStatus by viewModel.hubStatus.collectAsStateWithLifecycle()
    val systemConnectionState by viewModel.systemConnectionState.collectAsStateWithLifecycle()
    val isNetworkConnected by viewModel.isNetworkConnectedState.collectAsStateWithLifecycle()
    val isAnyGenerationOrTaskActive by viewModel.isAnyGenerationOrTaskActive.collectAsStateWithLifecycle()
    // The floating window's own screen-on flag. The main window's is managed by MainActivity: this screen is not
    // composed on every page there, and the user's keep-screen-on setting has to hold from any page. Only while an
    // agent works AND (the chat is the page in front OR the user asked to always keep it on) AND the window is started.
    if (isInFloatingWindow) {
        val floatingPage by ai.antigem.data.app.AppUiState.floatingPage.collectAsStateWithLifecycle()
        val lifecycleState by lifecycleOwner.lifecycle.currentStateAsState()
        // the user's own keep-screen-on setting (Jarvis) keeps it on from any page, as it asks
        val keepScreenOnSetting by ai.antigem.data.jarvis.JarvisController.keepScreenAwake.collectAsStateWithLifecycle()
        DisposableEffect(isAnyGenerationOrTaskActive, floatingPage, lifecycleState, keepScreenOnSetting) {
            val window = (context as? Activity)?.window
            val keepOn = isAnyGenerationOrTaskActive && (floatingPage == "chat" || keepScreenOnSetting) &&
                lifecycleState.isAtLeast(Lifecycle.State.STARTED)
            if (keepOn) {
                window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
            onDispose {
                window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    LaunchedEffect(drawerState.isOpen) {
        if (drawerState.isOpen) {
            // the left chat drawer and the right Core panel never stay open together
            coreOpen = false
            viewModel.onDrawerOpened()
        }
    }

    var showModelSelector by remember { mutableStateOf(false) }
    var showThinkingSelector by remember { mutableStateOf(false) }
    var showTerminalInspector by remember { mutableStateOf(false) }
    var showLocalTerminalDialog by rememberSaveable { mutableStateOf(false) }
    var showLocalToolsInstallDialog by remember { mutableStateOf(false) }
    var showLocalServerOutputDialog by remember { mutableStateOf(false) }
    val serverStatus by ai.antigem.data.local.LocalServerManager.status.collectAsStateWithLifecycle()
    val isLocalRunning = serverStatus is ai.antigem.data.local.LocalServerStatus.Running
    val isLocalStarting = serverStatus is ai.antigem.data.local.LocalServerStatus.Starting
    val isLocalStopped = serverStatus is ai.antigem.data.local.LocalServerStatus.Stopped
    val isLocalError = serverStatus is ai.antigem.data.local.LocalServerStatus.Error
    var showRawPayloadDialog by remember { mutableStateOf<String?>(null) }
    var showChatTelemetryDialog by remember { mutableStateOf(false) }
    var showSettingsDialog by ai.antigem.ui.settings.rememberSettingsWindow()
    // an error card's "Reconnect in Settings" (an OpenCode account the provider rejected)
    LaunchedEffect(Unit) {
        ai.antigem.ui.opencode.OpenCodeUiEvents.openProviders.collect {
            settingsPages.openCode = ai.antigem.ui.opencode.OpenCodeSettingsPage.PROVIDERS
            showSettingsDialog = true
        }
    }
    var showAttachmentSelector by remember { mutableStateOf(false) }
    var showAttachFromFiles by remember { mutableStateOf(false) }
    var showProjectPickerDialog by remember { mutableStateOf(false) }
    LaunchedEffect(showProjectPickerDialog, isCloudWorkspaceMode) {
        if (showProjectPickerDialog && isCloudWorkspaceMode) viewModel.refreshCloudWorkspaces()
    }
    var showGitCloneDialog by remember { mutableStateOf(false) }
    var showWorkspaceFolderBrowserDialog by remember { mutableStateOf(false) }
    // the + pill in Select Workspace pins the folder picked next; "Browse" only uses it
    var pinPickedFolder by remember { mutableStateOf(false) }
    var workspacePickerStartPath by remember { mutableStateOf<String?>(null) }
    var showStopConfirmDialog by remember { mutableStateOf(false) }
    var isInitialGracePeriod by remember { mutableStateOf(true) }

    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(3500)
        isInitialGracePeriod = false
    }

    LaunchedEffect(showSettingsDialog) {
        if (showSettingsDialog) {
            viewModel.loadSecurityAndProjectSettings()
        }
    }

    // a settings page another screen asked for
    var requestedSettingsSection by remember { mutableStateOf<ai.antigem.ui.settings.SettingsSection?>(null) }
    if (showSettingsDialog) {
        DisposableEffect(Unit) {
            onDispose {
                settingsPages.claude = null
                requestedSettingsSection = null
                openOpenCodeSettings = false
                settingsPages.openCode = null
                openCodexSettings = false
                settingsPages.codex = null
                ai.antigem.ui.dsh.DshScreen.settingsPage = null
            }
        }
    }
    // another screen asked to show a settings page (the terminal drawer's gear: Settings → Terminal) in this window
    val settingsRequest = if (surface == ChatViewModel.Surface.FLOATING) viewModel.requestedSettingsSectionFloating else viewModel.requestedSettingsSection
    val screenSettingsRequest by settingsRequest.collectAsStateWithLifecycle()
    LaunchedEffect(screenSettingsRequest) {
        val name = screenSettingsRequest ?: return@LaunchedEffect
        requestedSettingsSection = runCatching { ai.antigem.ui.settings.SettingsSection.valueOf(name) }.getOrNull()
        showSettingsDialog = true
        viewModel.consumeRequestedSettingsSection(surface)
    }
    // the screen restarted for a new app text size from Settings → Appearance: back on that page
    LaunchedEffect(Unit) {
        if (ai.antigem.theme.AppFontScale.consumeReopenSettings(context)) {
            requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.APPEARANCE
            showSettingsDialog = true
        }
    }

    // Antigravity cloud agents (Remote Agents): cloud projects, through the hub
    LaunchedEffect(Unit) { ai.antigem.data.agent.agy.AgyCloud.init(context) }
    val cloudProjects by ai.antigem.data.agent.agy.AgyCloud.projects.collectAsStateWithLifecycle()
    // off by default (Settings → Antigravity → Cloud agents): then nothing cloud is asked for or shown
    val cloudEnabled by ai.antigem.data.agent.agy.AgyCloud.enabled.collectAsStateWithLifecycle()
    LaunchedEffect(systemConnectionState.canSend, cloudEnabled) {
        if (systemConnectionState.canSend && cloudEnabled) ai.antigem.data.agent.agy.AgyCloud.refreshProjects()
    }
    var showCloudProjects by remember { mutableStateOf(false) }
    var showCloudCreate by remember { mutableStateOf(false) }
    var showCloudPreview by remember { mutableStateOf(false) }
    /** The in-app preview on screen: (cloud chat, port). */
    var cloudPreviewInApp by remember { mutableStateOf<Pair<String, Int>?>(null) }
    var showCloudRunCommand by remember { mutableStateOf(false) }
    var showCloudDeployApp by remember { mutableStateOf(false) }

    // Antigravity voice call (a live spoken call with the agent about the chat on screen)
    val voiceCall by ai.antigem.data.voice.AgyVoiceCall.state.collectAsStateWithLifecycle()
    val agyPickedModel by viewModel.agyBackend.selectedModelId.collectAsStateWithLifecycle()
    val beginVoiceCall: () -> Unit = {
        val title = currentConv?.title?.takeIf { it.isNotBlank() && it != "New Chat" } ?: L.chat.screen.voiceChat
        ai.antigem.data.voice.AgyVoiceCall.start(context, title) { viewModel.agyBackend.prepareVoiceCall() }
    }
    val voiceCallPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) beginVoiceCall()
        else ai.antigem.ui.components.AppToastHelper.showToast(
            L.chat.screen.voiceCallsNeedMicrophoneAccess, ai.antigem.ui.components.ChatToastType.ERROR
        )
    }
    val callWithMicPermission: () -> Unit = {
        if (androidx.core.content.ContextCompat.checkSelfPermission(context, android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) beginVoiceCall()
        else voiceCallPermission.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    // before the first call: pick a voice (swipe through them and hear each one)
    var showVoicePicker by remember { mutableStateOf(false) }
    val onStartVoiceCall: () -> Unit = {
        ai.antigem.data.voice.AgyVoicePreferences.init(context)
        when {
            voiceCall.active -> ai.antigem.data.voice.AgyVoiceCall.setMinimized(false)
            !systemConnectionState.canSend -> ai.antigem.ui.components.AppToastHelper.showToast(
                L.chat.screen.startTheServerToCallAntigravity, ai.antigem.ui.components.ChatToastType.ERROR
            )
            // agy refuses voice calls for cloud chats (its /voice/ws answers 404 for them)
            currentConv?.cloudProjectId != null -> ai.antigem.ui.components.AppToastHelper.showToast(
                ai.antigem.data.voice.AgyVoiceCall.CLOUD_CHAT_NO_VOICE, ai.antigem.ui.components.ChatToastType.INFO
            )
            !ai.antigem.data.voice.AgyVoicePreferences.picked.value -> showVoicePicker = true
            else -> callWithMicPermission()
        }
    }
    if (showVoicePicker) {
        ai.antigem.ui.voice.AgyVoicePickerDialog(
            initialVoice = ai.antigem.data.voice.AgyVoicePreferences.voice.value,
            actionLabel = { L.chat.screen.callWithValue(it) },
            onChoose = { name ->
                ai.antigem.data.voice.AgyVoicePreferences.setVoice(name)
                ai.antigem.data.voice.AgyVoicePreferences.setPicked()
                showVoicePicker = false
                callWithMicPermission()
            },
            onDismiss = { showVoicePicker = false }
        )
    }
    // the Voice call tile or shortcut opened the app (it was not running, or not ready to call out of sight): once the
    // server is up, open the last chat that had a call and call as the call button does (voice picker, mic permission)
    val startVoiceCallNow by rememberUpdatedState(onStartVoiceCall)
    LaunchedEffect(Unit) {
        ai.antigem.data.voice.VoiceCallLauncher.pending.collect { at ->
            if (at == 0L) return@collect
            val serverUp = kotlinx.coroutines.withTimeoutOrNull(90_000) {
                viewModel.systemConnectionState.firstOrNull { it.canSend }
            } != null
            if (!ai.antigem.data.voice.VoiceCallLauncher.consumePending()) return@collect
            when {
                ai.antigem.data.voice.AgyVoiceCall.state.value.active -> ai.antigem.data.voice.AgyVoiceCall.setMinimized(false)
                !serverUp -> ai.antigem.ui.components.AppToastHelper.showToast(
                    L.chat.screen.startTheServerToCallAntigravity, ai.antigem.ui.components.ChatToastType.ERROR
                )
                else -> {
                    viewModel.openLastCallChat()
                    startVoiceCallNow()
                }
            }
        }
    }
    // the model picked for the chat changed during the call: the agent plans with it from now on
    LaunchedEffect(agyPickedModel, voiceCall.inCall) {
        if (voiceCall.inCall) ai.antigem.data.voice.AgyVoiceCall.setPlanModel(viewModel.agyBackend.planModelNumber())
    }

    val pendingApprovals by viewModel.pendingApprovals.collectAsStateWithLifecycle()

    var currentToast by remember { mutableStateOf<ChatToast?>(null) }

    fun showToast(message: String, type: ChatToastType? = null) {
        val trimmed = message.trim()
        if (trimmed.isBlank()) return
        val resolvedType = type ?: run {
            val lower = trimmed.lowercase()
            when {
                lower.contains("success") || lower.contains("signed in") || lower.contains("logged in") ||
                lower.contains("saved") || lower.contains("switched") || lower.contains("copied") ||
                lower.contains("connected") || lower.contains("ready") -> ChatToastType.SUCCESS

                lower.contains("error") || lower.contains("fail") || lower.contains("cannot") ||
                lower.contains("can't") || lower.contains("invalid") || lower.contains("refused") ||
                lower.contains("timeout") || lower.contains("exception") || lower.contains("denied") -> ChatToastType.ERROR

                else -> ChatToastType.INFO
            }
        }
        currentToast = ChatToast(message = trimmed, type = resolvedType)
    }

    LaunchedEffect(currentToast) {
        if (currentToast != null) {
            delay(3500)
            currentToast = null
        }
    }

    val agyAuthInfo by viewModel.agyAuthInfo.collectAsStateWithLifecycle()
    val isAuthBusy by viewModel.isAuthBusy.collectAsStateWithLifecycle()

    // Per-agent health for the status dot, accounts, new-chat picker and empty chat (only enabled agents)
    val enabledAgents by viewModel.enabledAgents.collectAsStateWithLifecycle()
    val isApplyingAgents by viewModel.isApplyingAgents.collectAsStateWithLifecycle()
    // Fresh-chat Phone | Cloud mode: Phone offers every harness except DSH (cloud-only), Cloud only the
    // remote-capable ones. Without a configured remote host the mode toggle is hidden, so the picker stays
    // unfiltered (a stale Cloud pref must not hide phone harnesses with no way back).
    val phoneAgents = enabledAgents.filter { it != ai.antigem.domain.model.AgentKind.DSH }
    val cloudAgents = enabledAgents.filter {
        it == ai.antigem.domain.model.AgentKind.AGY ||
            it == ai.antigem.domain.model.AgentKind.OPENCODE || it == ai.antigem.domain.model.AgentKind.CODEX ||
            it == ai.antigem.domain.model.AgentKind.DSH
    }
    val newChatPickerAgents = if (!isRemoteBoxConfigured) enabledAgents else if (newChatBoxTarget) cloudAgents else phoneAgents
    val preferredPhoneAgent = listOf(
        ai.antigem.domain.model.AgentKind.AGY,
        ai.antigem.domain.model.AgentKind.OPENCODE,
        ai.antigem.domain.model.AgentKind.CODEX
    ).firstOrNull { it in phoneAgents } ?: phoneAgents.firstOrNull()
    val preferredCloudAgent = listOf(
        ai.antigem.domain.model.AgentKind.OPENCODE,
        ai.antigem.domain.model.AgentKind.CODEX,
        ai.antigem.domain.model.AgentKind.DSH
    ).firstOrNull { it in cloudAgents } ?: cloudAgents.firstOrNull()
    // Keep the fresh chat's harness inside the selected mode (also covers a restored mode/agent pair).
    LaunchedEffect(isFreshNewChat, isRemoteBoxConfigured, newChatBoxTarget, newChatAgent, currentConv?.agent, enabledAgents) {
        if (!isFreshNewChat || !isRemoteBoxConfigured) return@LaunchedEffect
        val shownAgent = currentConv?.agent ?: newChatAgent
        // an empty mode can never stay selected (or keep the other mode's agent): flip to the mode that has one
        if (phoneAgents.isEmpty() && cloudAgents.isNotEmpty() && !newChatBoxTarget) {
            viewModel.setNewChatRemoteTarget(true)
            if (shownAgent !in cloudAgents) {
                preferredCloudAgent?.let {
                    pickAgent(it)
                    viewModel.ensureRemoteHarnessStarted(it)
                }
            }
            return@LaunchedEffect
        }
        if (cloudAgents.isEmpty() && phoneAgents.isNotEmpty() && newChatBoxTarget) {
            viewModel.setNewChatRemoteTarget(false)
            if (shownAgent !in phoneAgents) preferredPhoneAgent?.let { pickAgent(it) }
            return@LaunchedEffect
        }
        if (newChatBoxTarget) {
            if (shownAgent !in cloudAgents) {
                preferredCloudAgent?.let {
                    pickAgent(it)
                    viewModel.ensureRemoteHarnessStarted(it)
                }
            }
        } else if (shownAgent !in phoneAgents) {
            preferredPhoneAgent?.let { pickAgent(it) }
        }
    }
    // the Phone/Cloud switcher's picks, shared by every fresh-chat screen (greeting, stopped, initializing):
    // each also moves the fresh chat to an agent of the chosen mode and starts that harness when it is remote
    val selectPhoneMode: () -> Unit = {
        viewModel.setNewChatRemoteTarget(false)
        val current = currentConv
        val shownAgent = current?.agent ?: newChatAgent
        if (shownAgent !in phoneAgents) {
            preferredPhoneAgent?.let { pickAgent(it) }
        } else if (shownAgent == ai.antigem.domain.model.AgentKind.AGY && current != null && isFreshNewChat &&
            viewModel.isBoxChatId(current.id, ai.antigem.domain.model.AgentKind.AGY)) {
            // the fresh AGY chat was made on the Box: Phone mode restarts it on the hub backend
            carryDraftToNewChat[0] = true
            viewModel.startNewChat(ai.antigem.domain.model.AgentKind.AGY)
        }
    }
    val selectCloudMode: () -> Unit = {
        viewModel.setNewChatRemoteTarget(true)
        val current = currentConv
        val shownAgent = current?.agent ?: newChatAgent
        val nextAgent = if (shownAgent in cloudAgents) shownAgent else preferredCloudAgent
        if (nextAgent != null) {
            // AGY shown from Phone mode: restart the fresh chat so it is pinned to the Box backend,
            // or it would keep the phone hub backend with the Cloud switch on
            val agyNeedsRestart = nextAgent == ai.antigem.domain.model.AgentKind.AGY && isFreshNewChat &&
                current != null && !viewModel.isBoxChatId(current.id, ai.antigem.domain.model.AgentKind.AGY)
            if (nextAgent != shownAgent) {
                pickAgent(nextAgent)
            } else if (agyNeedsRestart) {
                carryDraftToNewChat[0] = true
                viewModel.startNewChat(ai.antigem.domain.model.AgentKind.AGY)
            }
            viewModel.ensureRemoteHarnessStarted(nextAgent)
        }
    }
    val claudeStartup by claudeBackend.startupStatus.collectAsStateWithLifecycle()
    val claudeModelList by claudeBackend.availableModels.collectAsStateWithLifecycle()
    val claudeModelsError by claudeBackend.modelsError.collectAsStateWithLifecycle()
    val claudeModelsRefreshing by claudeBackend.isRefreshingModels.collectAsStateWithLifecycle()
    var showClaudeUsage by remember { mutableStateOf(false) }
    var showClaudeContext by remember { mutableStateOf(false) }
    val claudeState by viewModel.claudeAccount.state.collectAsStateWithLifecycle()
    // a chat on a custom provider's model needs no Claude login: it can send (and shows no sign-in prompt) signed out
    val claudeChatState = if (
        ai.antigem.data.agent.claude.ClaudeChatBackend.providerOf(selectedModelId).isNotEmpty() &&
        (claudeState == ai.antigem.data.agent.claude.ClaudeStatus.SIGNED_OUT || claudeState == ai.antigem.data.agent.claude.ClaudeStatus.SIGNING_IN)
    ) ai.antigem.data.agent.claude.ClaudeStatus.READY else claudeState
    val claudeStatusError by viewModel.claudeAccount.statusError.collectAsStateWithLifecycle()
    // a reply failed because the Claude sign-in expired while the app stayed open: once the re-check confirms the
    // sign-out, show the sign-in (as after a fresh start) instead of only the error; custom-provider chats need no login
    val claudeNeedsLogin by claudeBackend.needsLogin.collectAsStateWithLifecycle()
    LaunchedEffect(claudeNeedsLogin, claudeChatState) {
        if (claudeNeedsLogin && isClaudeChat && claudeChatState == ai.antigem.data.agent.claude.ClaudeStatus.SIGNED_OUT) showClaudeLogin = true
    }
    val openClaudeSetup = {
        settingsPages.claude = ai.antigem.ui.claude.ClaudeSettingsPage.ACCOUNT
        showSettingsDialog = true
    }
    val serverRestarting = serverStatus is ai.antigem.data.local.LocalServerStatus.Starting ||
        serverStatus is ai.antigem.data.local.LocalServerStatus.Stopping
    val hubStopped by ai.antigem.data.local.LocalServerManager.stoppedByUser.collectAsStateWithLifecycle()
    val restartLocalServer = {
        ai.antigem.ui.components.AppToastHelper.showToast(if (AuthPreferences.currentRemoteMode) L.chat.screen.restartingTheServerOverSsh else L.chat.screen.restartingTheLocalServer, ai.antigem.ui.components.ChatToastType.INFO)
        ai.antigem.data.local.LocalServerManager.restartServer(context)
    }
    // Manual-start triggers: a local harness must boot the local bridge first (and clear its own stop latch
    // once the bridge answers), while an OpenCode/Codex routed to the remote host restarts there only.
    val openCodeIsRemote = openCodeBackend.client.remote
    val codexIsRemote = codexBackend.client.remote
    val startClaudeHarness = {
        ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.CLAUDE)
    }
    val restartClaudeServer = {
        if (!AuthPreferences.currentRemoteMode) {
            ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.CLAUDE)
        } else restartLocalServer()
    }
    val startOpenCodeHarness = {
        if (openCodeIsRemote) openCodeBackend.restartServer()
        else ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.OPENCODE)
    }
    val restartOpenCodeServer = {
        if (openCodeIsRemote) openCodeBackend.restartServer()
        else if (!AuthPreferences.currentRemoteMode) ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.OPENCODE)
        else restartLocalServer()
    }
    val startCodexHarness = {
        if (codexIsRemote) codexBackend.restartServer()
        else ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.CODEX)
    }
    val restartCodexServer = {
        if (codexIsRemote) codexBackend.restartServer()
        else if (!AuthPreferences.currentRemoteMode) ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.CODEX)
        else restartLocalServer()
    }
    val restartDshServer = { viewModel.dshBackend.restartServer() }
    val recheckClaude = {
        ai.antigem.ui.components.AppToastHelper.showToast(L.chat.screen.checkingClaudeCode, ai.antigem.ui.components.ChatToastType.INFO)
        viewModel.claudeAccount.refreshStatus()
    }
    val agyCliInfo by ai.antigem.data.remote.BridgeInfo.agyCli.collectAsStateWithLifecycle()
    val agyNotInstalled = ai.antigem.domain.model.AgentKind.AGY in enabledAgents &&
        ai.antigem.ui.agents.agyNotInstalled(systemConnectionState, agyCliInfo)
    // installs right away; Settings → Antigravity → Account & CLI shows the progress (the hub starts when it is done)
    val installAgy = {
        ai.antigem.data.remote.BridgeInfo.installAgy()
        requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.AGY_CLI
        showSettingsDialog = true
    }
    val agyEntry = if (ai.antigem.domain.model.AgentKind.AGY in enabledAgents) {
        ai.antigem.ui.agents.agyStatusEntry(
            state = systemConnectionState,
            authInfo = agyAuthInfo,
            isAuthBusy = isAuthBusy,
            inStartupGrace = isInitialGracePeriod,
            serverRestarting = serverRestarting,
            onSignIn = { viewModel.loginToAgyHub(force = true) },
            onCheckAuth = { viewModel.checkAgyAuthStatus(userInitiated = true) },
            onRetry = {
                ai.antigem.ui.components.AppToastHelper.showToast(L.chat.screen.reconnectingToAntigravity, ai.antigem.ui.components.ChatToastType.INFO)
                viewModel.retryConnections()
            },
            onRestartServer = {
                if (systemConnectionState is ai.antigem.data.remote.SystemConnectionState.Connected) {
                    ai.antigem.data.remote.BridgeInfo.controlHub("restart")
                } else {
                    restartLocalServer()
                }
            },
            notInstalled = agyNotInstalled,
            onInstall = installAgy,
            stoppedByUser = hubStatus.stoppedByUser ||
                (hubStopped && serverStatus !is ai.antigem.data.local.LocalServerStatus.Running),
            onStop = { ai.antigem.data.remote.BridgeInfo.controlHub("stop") }
        )
    } else null
    val claudeEntry = if (ai.antigem.domain.model.AgentKind.CLAUDE in enabledAgents) {
        ai.antigem.ui.agents.claudeStatusEntry(
            state = claudeState,
            status = claudeStatus,
            error = claudeStatusError,
            serverRestarting = serverRestarting,
            onSignIn = { showClaudeLogin = true },
            onSetup = openClaudeSetup,
            onRestartServer = restartClaudeServer,
            onRetry = recheckClaude,
            onStart = startClaudeHarness,
            onRestart = { viewModel.claudeAccount.restartServer() },
            onStop = { viewModel.claudeAccount.stopServer() }
        )
    } else null
    val openCodeEntry = if (ai.antigem.domain.model.AgentKind.OPENCODE in enabledAgents) {
        ai.antigem.ui.agents.openCodeStatusEntry(
            state = openCodeState,
            status = openCodeStatus,
            serverRestarting = serverRestarting,
            // installs right away; Settings → OpenCode shows the progress
            onSetup = {
                openCodeBackend.startCliJob("install")
                settingsPages.openCode = ai.antigem.ui.opencode.OpenCodeSettingsPage.SERVER
                showSettingsDialog = true
            },
            onRestartServer = restartOpenCodeServer,
            onRetry = { openCodeBackend.retryConnections() },
            onStart = startOpenCodeHarness,
            onRestart = { openCodeBackend.restartServer() },
            onStop = { openCodeBackend.stopServer() }
        )
    } else null
    val codexEntry = if (ai.antigem.domain.model.AgentKind.CODEX in enabledAgents) {
        ai.antigem.ui.agents.codexStatusEntry(
            state = codexState,
            status = codexStatus,
            account = codexAccount,
            serverRestarting = serverRestarting,
            // installs right away; Settings → Codex shows the progress
            onSetup = {
                codexBackend.startCliJob("install")
                settingsPages.codex = ai.antigem.ui.codex.CodexSettingsPage.ACCOUNT
                showSettingsDialog = true
            },
            // starts the sign-in; Settings → Codex shows the code or the browser link
            onSignIn = {
                codexBackend.startLogin(deviceCode = ai.antigem.data.preferences.AuthPreferences.currentRemoteMode)
                settingsPages.codex = ai.antigem.ui.codex.CodexSettingsPage.ACCOUNT
                showSettingsDialog = true
            },
            onRestartServer = restartCodexServer,
            onRetry = { codexBackend.retryConnections() },
            onStart = startCodexHarness,
            onRestart = { codexBackend.restartServer() },
            onStop = { codexBackend.stopServer() }
        )
    } else null
    val dshEntry = if (ai.antigem.domain.model.AgentKind.DSH in enabledAgents) {
        ai.antigem.ui.agents.dshStatusEntry(
            state = dshState,
            status = dshStatus,
            serverRestarting = serverRestarting,
            // asks first (6 minutes, 1.1 GB) on Settings → DeepSeek Harness → Install & server
            onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
            onRestartServer = restartDshServer,
            onRetry = { viewModel.dshBackend.retryConnections() },
            onStart = { viewModel.dshBackend.restartServer() },
            onRestart = { viewModel.dshBackend.restartServer() },
            onStop = { viewModel.dshBackend.stopServer() }
        )
    } else null
    val agentEntries = listOfNotNull(agyEntry, claudeEntry, openCodeEntry, codexEntry, dshEntry)
    // Cloud mode: AGY's mark speaks for the Box AGY (the bridge's /api/agy), not the phone hub
    val cloudAgyOn = newChatBoxTarget && isRemoteBoxConfigured &&
        ai.antigem.domain.model.AgentKind.AGY in cloudAgents
    val remoteAgyState by viewModel.remoteAgyBackend.state.collectAsStateWithLifecycle()
    val remoteAgyStatus by viewModel.remoteAgyBackend.status.collectAsStateWithLifecycle()
    val remoteAgyModel by viewModel.remoteAgyBackend.selectedModelId.collectAsStateWithLifecycle()
    val remoteAgyModels by viewModel.remoteAgyBackend.availableModels.collectAsStateWithLifecycle()
    val remoteAgyModelsLoaded by viewModel.remoteAgyBackend.modelsLoaded.collectAsStateWithLifecycle()
    val remoteAgyModelsError by viewModel.remoteAgyBackend.modelsError.collectAsStateWithLifecycle()
    val remoteAgyModelsRefreshing by viewModel.remoteAgyBackend.isRefreshingModels.collectAsStateWithLifecycle()
    val remoteAgyUsage by viewModel.remoteAgyBackend.usage.collectAsStateWithLifecycle()
    val remoteAgyUsageLoaded by viewModel.remoteAgyBackend.usageLoaded.collectAsStateWithLifecycle()
    val remoteAgyUsageError by viewModel.remoteAgyBackend.usageError.collectAsStateWithLifecycle()
    val remoteAgyUsageRefreshing by viewModel.remoteAgyBackend.isRefreshingUsage.collectAsStateWithLifecycle()
    // A Cloud AGY chat's picker and chip read the Box backend; the phone hub's catalog stays for Phone AGY.
    val agyModelId = if (agyOnBox) remoteAgyModel else selectedModelId
    val agyModelChoices = if (agyOnBox) remoteAgyModels else enabledModels
    // the Box catalog feeds the model sheet and the Thinking pill: load it once when a Cloud AGY chat is on screen
    LaunchedEffect(agyOnBox, remoteAgyModelsLoaded) {
        if (agyOnBox && !remoteAgyModelsLoaded) viewModel.remoteAgyBackend.refreshModels()
    }
    // the sheet also asks for the host's account and quota (kept briefly, so reopening it is cheap)
    LaunchedEffect(showModelSelector, agyOnBox) {
        if (showModelSelector && agyOnBox) viewModel.remoteAgyBackend.refreshUsage()
    }
    val remoteAgyEntry = if (cloudAgyOn) {
        ai.antigem.ui.agents.remoteAgyStatusEntry(
            state = remoteAgyState, status = remoteAgyStatus, model = remoteAgyModel, serverRestarting = false,
            onSetup = { ai.antigem.ui.dsh.openDshSettings(ai.antigem.ui.dsh.DshSettingsPage.SERVER) },
            onRestartServer = { viewModel.remoteAgyBackend.restartServer() },
            onRetry = { viewModel.remoteAgyBackend.retryConnections() },
            onStart = { viewModel.remoteAgyBackend.startServer() },
            onRestart = { viewModel.remoteAgyBackend.restartServer() },
            onStop = { viewModel.remoteAgyBackend.stopServer() }
        )
    } else null
    // the picker's marks follow the selected host: Box AGY in Cloud mode, the phone entries otherwise
    val pickerEntries = if (remoteAgyEntry != null) {
        agentEntries.map { if (it.agent == ai.antigem.domain.model.AgentKind.AGY) remoteAgyEntry else it }
    } else agentEntries
    // harnesses the user stopped: the picker marks them and nothing starts them until they do
    val stoppedAgents = pickerEntries.filter { it.stoppedByUser }.map { it.agent }.toSet()
    val startAgent: (ai.antigem.domain.model.AgentKind) -> Unit = { a ->
        pickerEntries.firstOrNull { it.agent == a }?.onStart?.invoke()
    }

    // The Cloud box can be asleep while this phone's own servers stay green. Its shared machine cooldown
    // (CloudCooldownTracker, fed by the gateway's own answers) and an unreachable DSH gateway are the state
    // the app already has: no new poller here.
    val cloudCooldownUntil by ai.antigem.data.agent.dsh.CloudCooldownTracker.cooldownUntilMs.collectAsStateWithLifecycle()
    // the same machine + host key the Cloud tab and the relay read
    val cloudHostKey = ai.antigem.data.agent.dsh.CloudCooldownTracker.canonicalKeyFor(dshRemoteUrl)
    val cloudCooling = cloudCooldownUntil != null &&
        ai.antigem.data.agent.dsh.CloudCooldownTracker.remainingMs(cloudHostKey) > 0L
    // a suspended box answers nothing: its DSH gateway goes unreachable too (unless the user stopped it)
    val cloudBoxUnreachable = dshStatus?.stopped_by_user != true &&
        (dshState == ai.antigem.data.agent.dsh.DshState.OFFLINE ||
            dshState == ai.antigem.data.agent.dsh.DshState.ERROR)
    val cloudAsleep = isRemoteBoxConfigured && newChatBoxTarget && (cloudCooling || cloudBoxUnreachable)
    // the new-chat picker: while the Cloud box is asleep every Cloud harness mark says so (muted ring,
    // "Asleep" for TalkBack) instead of a Ready borrowed from a backend that cannot even reach the box
    val pickerStatusColors = if (cloudAsleep) {
        newChatPickerAgents.associateWith { ai.antigem.data.remote.SystemStatus.OFFLINE.dotColor }
    } else pickerEntries.associate { it.agent to it.color }
    val pickerStatusLabels = if (cloudAsleep) {
        newChatPickerAgents.associateWith { "Asleep" }
    } else pickerEntries.associate { it.agent to it.label }

    // Codex's "/" commands that open a screen of the app instead of going to Codex
    val handleCodexCommand: (ai.antigem.data.agent.codex.CodexChatBackend.AppCommand) -> Unit = { cmd ->
        when (cmd) {
            ai.antigem.data.agent.codex.CodexChatBackend.AppCommand.MODEL_PICKER -> showModelSelector = true
            ai.antigem.data.agent.codex.CodexChatBackend.AppCommand.SETTINGS -> { openCodexSettings = true; showSettingsDialog = true }
            ai.antigem.data.agent.codex.CodexChatBackend.AppCommand.MCP -> {
                settingsPages.codex = ai.antigem.ui.codex.CodexSettingsPage.MCP
                showSettingsDialog = true
            }
            ai.antigem.data.agent.codex.CodexChatBackend.AppCommand.NEW_CHAT -> viewModel.startNewChat(ai.antigem.domain.model.AgentKind.CODEX)
        }
    }

    // Slash commands Claude's CLI only shows in a terminal: the app opens its own screen instead
    val handleClaudeCommand: (ai.antigem.data.agent.claude.ClaudeAppCommand) -> Unit = { cmd ->
        when (cmd) {
            ai.antigem.data.agent.claude.ClaudeAppCommand.Usage -> showClaudeUsage = true
            ai.antigem.data.agent.claude.ClaudeAppCommand.Context -> showClaudeContext = true
            ai.antigem.data.agent.claude.ClaudeAppCommand.ModelPicker -> showModelSelector = true
            ai.antigem.data.agent.claude.ClaudeAppCommand.Mcp -> {
                settingsPages.claude = ai.antigem.ui.claude.ClaudeSettingsPage.MCP
                showSettingsDialog = true
            }
            ai.antigem.data.agent.claude.ClaudeAppCommand.Settings -> {
                settingsPages.claude = ai.antigem.ui.claude.ClaudeSettingsPage.DEFAULTS
                showSettingsDialog = true
            }
            ai.antigem.data.agent.claude.ClaudeAppCommand.NewChat -> viewModel.startNewChat(ai.antigem.domain.model.AgentKind.CLAUDE)
            is ai.antigem.data.agent.claude.ClaudeAppCommand.Done ->
                ai.antigem.ui.components.AppToastHelper.showToast(cmd.message, ai.antigem.ui.components.ChatToastType.SUCCESS)
        }
    }
    var showAccountsDialog by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        viewModel.authFeedbackMessage.collect { msg ->
            showToast(msg)
        }
    }

    LaunchedEffect(Unit) {
        ai.antigem.ui.components.AppToastHelper.toastFlow.collect { toast ->
            currentToast = toast
        }
    }

    // the star in Select Workspace: the workspace new chats start in
    var defaultWorkspace by remember { mutableStateOf(IdeDaemonManager.defaultProject()) }
    val attachments by viewModel.attachments.collectAsStateWithLifecycle()
    val composerLocked by viewModel.composerLocked.collectAsStateWithLifecycle()
    val isUploadingAttachment by viewModel.isUploadingAttachment.collectAsStateWithLifecycle()
    val attachmentProgress by viewModel.attachmentProgress.collectAsStateWithLifecycle()

    val photoPickerLauncher = rememberLauncherForActivityResult(
        contract = PickImagesContract()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris, context)
        }
    }

    // Settings → Files in other apps → Attachment pickers: an app chosen for photos or files, else Android's picker
    val explicitPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = ai.antigem.data.preferences.AttachmentPickerPrefs.urisFrom(result.data)
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris, context)
        }
    }
    val explicitFileLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val uris = ai.antigem.data.preferences.AttachmentPickerPrefs.urisFrom(result.data)
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris, context)
        }
    }

    var tempCameraUri by remember { mutableStateOf<Uri?>(null) }
    val cameraPhotoLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.TakePicture()
    ) { success ->
        if (success) {
            tempCameraUri?.let { uri ->
                viewModel.addAttachmentsFromUris(listOf(uri), context)
            }
        }
    }

    val launchCamera: () -> Unit = {
        try {
            val photoFile = File.createTempFile("camera_", ".jpg", context.cacheDir)
            val uri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                photoFile
            )
            tempCameraUri = uri
            cameraPhotoLauncher.launch(uri)
        } catch (e: Exception) {
            Log.e("ChatScreen", "Failed to launch camera", e)
        }
    }

    val cameraPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            launchCamera()
        } else {
            launchCamera()
        }
    }

    val onTakePhotoClick: () -> Unit = {
        if (ContextCompat.checkSelfPermission(
                context,
                android.Manifest.permission.CAMERA
            ) == PackageManager.PERMISSION_GRANTED
        ) {
            launchCamera()
        } else {
            cameraPermissionLauncher.launch(android.Manifest.permission.CAMERA)
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.GetMultipleContents()
    ) { uris: List<Uri> ->
        if (uris.isNotEmpty()) {
            viewModel.addAttachmentsFromUris(uris, context)
        }
    }
    var activeConversationKey by remember { mutableStateOf(currentConv?.id ?: "new") }
    // Lock off: the box's content can float to the chat opened next while that chat's own parked draft stays saved.
    var carryingFloatingDraft by remember { mutableStateOf(false) }
    // True while the chat-switch effect moves the key, text and chips together: the sync below must not step in.
    var syncingComposer by remember { mutableStateOf(false) }
    var wasComposerLocked by remember { mutableStateOf(composerLocked) }
    // A send or clear of a floating draft must not wipe the chat's own parked draft.
    val clearDraftIfOwn = { if (!carryingFloatingDraft) viewModel.clearDraft(activeConversationKey) }
    // The keyboard edits this buffer directly (like a native EditText). Holding the text as a TextFieldValue here made
    // every key press round-trip through this screen; with long text that lagged and some keyboards (e.g. Samsung)
    // lost track of the word being typed, merging words ("I a" -> "Ia").
    val inputState = remember {
        viewModel.getDraft(currentConv?.id ?: "new").let { TextFieldState(it.text, it.selection) }
    }
    // the text box expanded over the whole screen (its button shows from the third line); the same inputState, so the
    // text, cursor and keyboard stay as they are
    var inputExpanded by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(currentConv?.id, composerLocked) {
        val newKey = currentConv?.id ?: "new"
        val justLocked = composerLocked && !wasComposerLocked
        wasComposerLocked = composerLocked
        if (newKey != activeConversationKey) {
            // Into a new chat only: a switch that ends up in an existing chat keeps that chat's own draft. With Lock
            // off the box's text and attachments carry to whatever chat opens next; with it on they stay per chat
            // (a chat that just got its id is the same chat, not another one).
            val gainedId = activeConversationKey == "new" && newKey != "new"
            val carryToNewChat = carryDraftToNewChat[0] && currentConv?.title == "New Chat"
            carryDraftToNewChat[0] = false
            val hasContent = inputState.text.isNotEmpty() || viewModel.attachments.value.isNotEmpty()
            syncingComposer = true
            try {
                when {
                    ai.antigem.data.agent.local.sameLocalDraft(activeConversationKey, newKey) -> {
                        // The first local write promotes the draft ID and can roll it back on failure.
                        viewModel.moveComposerState(activeConversationKey, newKey)
                        activeConversationKey = newKey
                    }
                    gainedId || carryToNewChat -> {
                        // the new chat started again with another agent: the text stays in the box and becomes this
                        // chat's draft (the left chat is gone, so is its copy)
                        if (carryingFloatingDraft) {
                            // what was parked under the old key is this same chat's: move it instead of losing it
                            viewModel.moveComposerState(activeConversationKey, newKey)
                        } else {
                            viewModel.clearDraft(activeConversationKey)
                            // the chips carry over: drop the left chat's parked copy so opening it again cannot bring sent files back
                            viewModel.dropParkedComposerAttachments(activeConversationKey)
                        }
                        activeConversationKey = newKey
                    }
                    !composerLocked && hasContent -> {
                        // The content floats on to the next chat. That chat's parked draft and chips stay saved,
                        // and the sync below keeps its hands off them until the box is empty, locked or edited.
                        if (!carryingFloatingDraft) {
                            // the content came from the chat being left: it has nothing parked any more
                            viewModel.clearDraft(activeConversationKey)
                            viewModel.dropParkedComposerAttachments(activeConversationKey)
                        }
                        carryingFloatingDraft = true
                        activeConversationKey = newKey
                    }
                    !composerLocked -> {
                        // An empty box never carries emptiness over the next chat: restore what that chat saved.
                        carryingFloatingDraft = false
                        activeConversationKey = newKey
                        viewModel.restoreComposerAttachments(newKey)
                        val draft = viewModel.getDraft(newKey)
                        inputState.edit {
                            replace(0, length, draft.text)
                            selection = draft.selection
                        }
                    }
                    else -> {
                        // Locked: this chat keeps its text and attachments for when it opens again, and the target
                        // gets its own.
                        carryingFloatingDraft = false
                        viewModel.setDraft(activeConversationKey, TextFieldValue(inputState.text.toString(), inputState.selection))
                        viewModel.parkComposerAttachments(activeConversationKey)
                        activeConversationKey = newKey
                        viewModel.restoreComposerAttachments(newKey)
                        val draft = viewModel.getDraft(newKey)
                        inputState.edit {
                            replace(0, length, draft.text)
                            selection = draft.selection
                        }
                    }
                }
            } finally {
                syncingComposer = false
            }
            inputExpanded = false
            ToolCallExpansionCache.setChat(newKey)
            CodeBlockExpansionCache.setChat(newKey)
        } else if (justLocked) {
            // Lock turned on in place: what the box shows (a floating draft included) becomes this chat's saved
            // draft, and the live chips are their only copy (a stale parked one must not come back later).
            carryingFloatingDraft = false
            viewModel.setDraft(activeConversationKey, TextFieldValue(inputState.text.toString(), inputState.selection))
            viewModel.dropParkedComposerAttachments(activeConversationKey)
        }
    }
    val failedLocalSends by viewModel.localBackend.failedSubmissions.collectAsStateWithLifecycle()
    val failedLocalSend = failedLocalSends[activeConversationKey]
    LaunchedEffect(activeConversationKey, currentConv?.id, failedLocalSend, carryingFloatingDraft) {
        val failure = failedLocalSend ?: return@LaunchedEffect
        val key = activeConversationKey
        snapshotFlow {
            !syncingComposer && !carryingFloatingDraft && inputState.text.isEmpty() && attachments.isEmpty()
        }.collectLatest { empty ->
            if (!empty) return@collectLatest
            // Let the draft collector below record a clear before checking for a parked draft.
            androidx.compose.runtime.withFrameNanos { }
            if (activeConversationKey != key || viewModel.currentConversation.value?.id != key ||
                syncingComposer || carryingFloatingDraft || inputState.text.isNotEmpty() ||
                viewModel.getDraft(key).text.isNotEmpty()
            ) return@collectLatest
            viewModel.localBackend.restoreFailure(key, failure) {
                val restored = TextFieldValue(failure.text, androidx.compose.ui.text.TextRange(failure.text.length))
                viewModel.setDraft(key, restored)
                inputState.edit {
                    replace(0, length, restored.text)
                    selection = restored.selection
                }
                failure.images.forEach(viewModel::addAttachment)
            }
        }
    }

    // Keep the open chat's draft in step with the input, after each frame rather than inside the key press
    LaunchedEffect(inputState) {
        snapshotFlow {
            Triple(
                activeConversationKey,
                TextFieldValue(inputState.text.toString(), inputState.selection),
                attachments.isEmpty()
            )
        }
            .collect { (key, value, noAttachments) ->
                if (!syncingComposer) {
                    if (carryingFloatingDraft && !composerLocked && value.text.isEmpty() && noAttachments) {
                        // The floating draft was sent or cleared: the box goes back to this chat's own saved draft
                        // and chips instead of leaving them exposed to the next keystroke or lock.
                        syncingComposer = true
                        try {
                            carryingFloatingDraft = false
                            viewModel.restoreComposerAttachments(key)
                            val draft = viewModel.getDraft(key)
                            inputState.edit {
                                replace(0, length, draft.text)
                                selection = draft.selection
                            }
                        } finally {
                            syncingComposer = false
                        }
                    } else {
                        // A floating draft is not this chat's own: while it is in the box, the chat's parked draft stays.
                        if (composerLocked || !carryingFloatingDraft) viewModel.setDraft(key, value)
                        if (value.text.isEmpty() && noAttachments) carryingFloatingDraft = false
                    }
                }
                if (value.text.isNotEmpty()) viewModel.onUserStartedTyping()
            }
    }
    // The page is left (another page comes in front) and this composition goes: save the box's text first. A floating
    // draft lives only in the box (the open chat's own parked draft is kept while it floats), so it becomes this
    // chat's draft and the live chips its only copy - otherwise the text was lost and the next chat's parked chips
    // came back under it.
    DisposableEffect(Unit) {
        onDispose {
            if (syncingComposer) return@onDispose
            val value = TextFieldValue(inputState.text.toString(), inputState.selection)
            if (carryingFloatingDraft && !composerLocked) {
                // the chat's own parked draft and chips stay: sending the floating text brings them back, as in the box
                carryingFloatingDraft = false
                viewModel.setDraft(activeConversationKey, value)
            } else if (composerLocked || !carryingFloatingDraft) {
                viewModel.setDraft(activeConversationKey, value)
            }
        }
    }
    // Run panel → "Send to chat": a run's command and output land in the message box (added after any draft), not sent
    if (!isInFloatingWindow) {
        val runHandoff by ai.antigem.data.run.RunPanel.chatHandoff.collectAsStateWithLifecycle()
        LaunchedEffect(runHandoff) {
            val text = runHandoff ?: return@LaunchedEffect
            val current = inputState.text.toString()
            inputState.setTextAndPlaceCursorAtEnd(if (current.isBlank()) text else current.trimEnd() + "\n\n" + text)
            ai.antigem.data.run.RunPanel.chatHandoff.value = null
        }
    }
    val chatInputFocusRequester = remember { androidx.compose.ui.focus.FocusRequester() }
    val slashPicker = remember(inputState, currentConv?.id, currentConv?.agent) {
        SlashPickerState(inputState, chatInputFocusRequester)
    }
    // The popups depend only on the command or mention being typed, so ordinary typing doesn't redraw this screen
    val mentionTrigger by remember {
        derivedStateOf {
            val text = inputState.text
            // The word being typed at the cursor (not just the end of the text), with nothing selected. Its @ must start
            // the text or follow a space, so an email address (user@example.com) is no mention.
            val selection = inputState.selection
            val cursor = selection.end
            val index = if (selection.collapsed) text.subSequence(0, cursor).lastIndexOf('@') else -1
            if (index >= 0 && (index == 0 || text[index - 1].isWhitespace()) &&
                text.subSequence(index + 1, cursor).none { it.isWhitespace() }
            ) {
                MentionTrigger(index, cursor, text.subSequence(index + 1, cursor).toString())
            } else null
        }
    }
    var pendingMessageAction by remember { mutableStateOf<PendingMessageAction?>(null) }
    // Project checkpoints: the open chat's restore points, the "go back" sheet, and the one-time "track this project?"
    val messageCheckpoints by viewModel.messageCheckpoints.collectAsStateWithLifecycle()
    val checkpointSettings by ai.antigem.data.checkpoint.ProjectCheckpoints.settings.collectAsStateWithLifecycle()
    var restoreSheetFor by remember { mutableStateOf<Pair<ChatMessage, ai.antigem.data.checkpoint.CheckpointSummary>?>(null) }
    var trackProjectAsk by remember { mutableStateOf<ai.antigem.data.checkpoint.CheckpointProjectState?>(null) }
    val askedTrackProjects = remember { mutableSetOf<String>() }
    val newChatProjectPath = ai.antigem.data.checkpoint.ProjectCheckpoints.pathOf(currentConv?.workspaceUri)
    val newChatEmpty = messages.isEmpty()
    LaunchedEffect(newChatProjectPath, newChatEmpty, checkpointSettings?.mode, currentConv?.isCloud) {
        val path = newChatProjectPath ?: return@LaunchedEffect
        if (!newChatEmpty || currentConv?.isCloud == true) return@LaunchedEffect
        if (checkpointSettings?.mode != ai.antigem.data.checkpoint.CheckpointSettings.MODE_SELECTED) return@LaunchedEffect
        if (path in askedTrackProjects) return@LaunchedEffect
        delay(400) // the project picker closes first
        val st = ai.antigem.data.checkpoint.ProjectCheckpoints.projectState(path).getOrNull() ?: return@LaunchedEffect
        if (st.shouldAsk) {
            askedTrackProjects.add(path)
            trackProjectAsk = st
        }
    }
    val thinkingPref by viewModel.thinkingPreference.collectAsStateWithLifecycle()
    val terminatedToolDialogState by viewModel.terminatedToolDialog.collectAsStateWithLifecycle()
    val isConversationsLoading by viewModel.isConversationsLoading.collectAsStateWithLifecycle()
    val hasReceivedInitialSync by viewModel.hasReceivedInitialSync.collectAsStateWithLifecycle()
    val isLoadingConversation by remember(screenFeedState) { derivedStateOf { screenFeedState.value.loading } }



    val installedPlugins by viewModel.installedPlugins.collectAsStateWithLifecycle()



    val allSlashCommands by ai.antigem.data.remote.SlashCommandsCache.commands.collectAsStateWithLifecycle()
    val codexSlashCommands by codexBackend.slashCommands.collectAsStateWithLifecycle()
    val openCodeSlashCommands by openCodeBackend.slashCommands.collectAsStateWithLifecycle()
    // each agent's own list (what it really loads: the user's, the plugins' and the project's skills, its commands)
    val dshSlashCommands by viewModel.dshBackend.slashCommands.collectAsStateWithLifecycle()
    val effectiveSlashCommands = when {
        isClaudeChat -> claudeSlashCommands
        isCodexChat -> codexSlashCommands
        isOpenCodeChat && selectedModelId.startsWith("gemini-web/") -> {
            val description = L.chat.profile.imagegen
            remember(openCodeSlashCommands, description) {
                listOf(ai.antigem.data.remote.SlashCommandItem("imagegen", "/imagegen", description, "command")) +
                    openCodeSlashCommands.filterNot { it.name.equals("imagegen", ignoreCase = true) }
            }
        }
        isOpenCodeChat -> openCodeSlashCommands
        isLocalChat -> emptyList()
        isDshChat -> dshSlashCommands
        else -> allSlashCommands
    }

    // the "/" menu follows the open chat's project
    LaunchedEffect(currentConv?.id, currentConv?.workspaceUri, currentConv?.agent) {
        when {
            isClaudeChat -> claudeBackend.refreshInfoForChat()
            isCodexChat -> codexBackend.refreshSkills(force = false)
            isOpenCodeChat -> openCodeBackend.refreshSlashCommands()
            isLocalChat || isDshChat -> {}
            // Antigravity's list is the chat's own (read again only when the chat, its folder or model changed)
            systemConnectionState.isHubOnline -> ai.antigem.data.remote.SlashCommandsCache.getCommands(agyHubUrl)
        }
    }

    LaunchedEffect(agyHubUrl, systemConnectionState) {
        if (systemConnectionState.isHubOnline) {
            ai.antigem.data.remote.SlashCommandsCache.getCommands(agyHubUrl)
            val curId = currentConv?.id
            val isExisting = currentConv != null && currentConv?.title != "New Chat" && conversations.any { it.id == currentConv?.id }
            if (!curId.isNullOrBlank() && curId != "new" && isExisting && messages.isEmpty()) {
                viewModel.startPersistentStream(curId)
            }
        }
    }

    // Granular block-level feed item expansion from pre-warmed background cache (0ms UI thread work)
    // model ids → display names for the "Switched to …" dividers (Claude: resolved ids; Antigravity: enum names)
    val claudeModelInfos by claudeBackend.modelInfos.collectAsStateWithLifecycle()
    val modelNameOf: (String) -> String = remember(isClaudeChat, claudeModelInfos, availableModels) {
        { id ->
            if (isClaudeChat) {
                (claudeModelInfos.firstOrNull { it.resolvedModel == id && it.value != "default" } ?: claudeModelInfos.firstOrNull { it.value == id })
                    ?.displayName?.takeIf { it.isNotBlank() } ?: id.removePrefix("claude-")
            } else {
                availableModels.firstOrNull { it.id == id || it.key == id }?.displayName ?: id
            }
        }
    }
    // Antigravity voice calls of this chat (saved by the hub) and the one going on now, as markers in the chat
    val agyVoiceChats by ai.antigem.data.voice.AgyVoiceChats.chats.collectAsStateWithLifecycle()
    LaunchedEffect(currentConv?.id, isAgyChat) {
        if (isAgyChat) currentConv?.id?.let { ai.antigem.data.voice.AgyVoiceChats.refresh(it) }
    }
    val voiceCallItems = chatVoiceItems(agyVoiceChats, currentConv?.id, isAgyChat, voiceCall)
    var openVoiceTranscript by remember { mutableStateOf<ai.antigem.data.voice.VoiceChatRecord?>(null) }
    openVoiceTranscript?.let { rec ->
        ai.antigem.ui.voice.AgyVoiceTranscriptSheet(rec) { openVoiceTranscript = null }
    }
    // the step pills the user opened (Settings → Appearance → Group Agent Steps): only for this visit of this chat,
    val convKey = currentConv?.id ?: "empty"
    val isStudioReadOnly = LocalStudioReadOnly.current
    // so another chat (or coming back) starts with every pill closed
    // (returning to a chat puts back the pills that were open: see ChatViewStash)
    val openStepGroups = remember(convKey, isStudioReadOnly) {
        mutableStateMapOf<String, Boolean>().apply {
            if (!isStudioReadOnly && convKey != "empty") {
                ai.antigem.ui.components.ChatViewStash.takeGroups(convKey)?.forEach { put(it, true) }
            }
        }
    }
    val expandedStepGroups = openStepGroups.keys.toSet()

    // The chat's rows are built off the main thread: parsing replies (a long one again on every update while it
    // streams, or every message when a big chat opens) never holds up drawing. Updates that come while one is being
    // built are merged: only the newest is built. The rows arrive with the messages they were made from (FeedSnapshot),
    // and everything below that compares messages with rows reads that snapshot, so the two never disagree.
    // rows are made only for the newest part of a chat; older ones as the list comes near its top (FeedWindow)
    val feedWindow = remember(convKey) { FeedWindow.stateFor(convKey) }
    SideEffect { FeedWindow.current = feedWindow }
    val rowTopId = feedWindow.topFor(messages)
    // the agent loaded only the newest part of a long chat (its older messages come as the list nears the top)
    val olderOnServer = messages.isNotEmpty() && viewModel.hasOlderToLoad(convKey)
    val feedInput = remember(convKey, messages, selectedModelId, modelNameOf, voiceCallItems, rowTopId, olderOnServer) {
        FeedInput(convKey, messages, selectedModelId, modelNameOf, voiceCallItems, rowTopId, olderOnServer)
    }
    val latestFeedInput by rememberUpdatedState(feedInput)
    var builtFeed by remember { mutableStateOf<FeedSnapshot?>(null) }
    LaunchedEffect(Unit) {
        snapshotFlow { latestFeedInput }
            .conflate()
            .collect { input ->
                val built = withContext(Dispatchers.Default) {
                    try {
                        FeedSnapshot.build(input)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.e("ChatScreen", "Could not build the chat's rows", e)
                        null
                    }
                }
                if (built != null) builtFeed = built
            }
    }
    // rows built while this chat had no messages yet (the moment it opened) don't count once its messages are here:
    // the loading view stays until the real rows exist, never an empty list in between
    val builtForThisChat = builtFeed?.takeIf { it.convKey == convKey && (it.messages.isNotEmpty() || messages.isEmpty()) }
    // no rows for this chat yet (it was just opened): when every message is parsed already (coming back to it) they
    // are built right here, so there is never a frame without them; otherwise the loading view shows until they come
    val instantFeed = remember(feedInput, builtForThisChat == null) {
        // (only from this chat's own messages: right after a switch the list can still be the chat left, whose rows
        // would show for a moment under this chat's header)
        if (builtForThisChat == null && (messages.isEmpty() || messages.last().conversationId == convKey) &&
            ChatFeedCache.allParsed(messages, rowTopId)) FeedSnapshot.build(feedInput) else null
    }
    // the rows this chat showed last: kept on screen while newer ones are built (the chat opened with its rows built here,
    // then its agent's messages came as new objects before the first rows built in the background: with nothing to show
    // the chat went blank for a few frames and every row came back, its footers fading in again). Only while it has
    // messages: a chat emptied (rewound, cleared) shows no old rows.
    val lastFeed = remember(convKey) { arrayOfNulls<FeedSnapshot>(1) }
    val freshFeed = builtForThisChat ?: instantFeed
    // (never an empty set: rows made while the list was briefly empty would be "kept" as a blank chat)
    if (freshFeed != null && freshFeed.messages.isNotEmpty()) lastFeed[0] = freshFeed
    val feedSnapshot = freshFeed ?: lastFeed[0]?.takeIf { messages.isNotEmpty() }
    /** The messages the rows on screen were made from (the live [messages] may be a frame ahead). */
    val rowMessages = feedSnapshot?.messages ?: emptyList()
    val feedNotReady = feedSnapshot == null && messages.isNotEmpty()
    // folding steps into pills parses nothing: done here, so opening or closing a pill is instant
    val feedItems = remember(feedSnapshot, groupAgentSteps, groupStepsMin, expandedStepGroups, consecutiveTools) {
        StepGroups.apply(feedSnapshot?.rows ?: emptyList(), groupAgentSteps, groupStepsMin, expandedStepGroups, rowMessages)
            .foldToolRuns(consecutiveTools, expandedStepGroups)
    }
    // debug timing (CHAT_PERF): the first frame with rows of a chat just opened
    if (ChatPerf.on && feedItems.isNotEmpty()) SideEffect { ChatPerf.frame(convKey, feedItems.size) }

    // LazyListState per conversation, keyed only on convKey so loading transitions never destroy it.
    // Restores the exact saved anchor row and pixel offset when returning to a chat (see ChatViewStash).
    val savedScroll = remember(convKey, isStudioReadOnly) {
        if (convKey == "empty" || isStudioReadOnly) null else ai.antigem.ui.components.ChatViewStash.peekScroll(convKey)
    }
    val listState = rememberSaveable(convKey, saver = LazyListState.Saver) {
        val initialIndex = when {
            savedScroll != null && !savedScroll.atBottom -> savedScroll.firstVisibleIndex.coerceAtLeast(0)
            feedItems.isNotEmpty() -> feedItems.size
            else -> 0
        }
        val initialOffset = if (savedScroll != null && !savedScroll.atBottom) savedScroll.scrollOffset.coerceAtLeast(0) else 0
        LazyListState(firstVisibleItemIndex = initialIndex, firstVisibleItemScrollOffset = initialOffset)
    }

    // saved too: a restored list while following the tail is put back at the end (messages may have come meanwhile)
    var shouldAutoScroll by rememberSaveable(convKey) { mutableStateOf(savedScroll?.atBottom ?: true) }
    var pendingRestore by remember(convKey) { mutableStateOf(savedScroll?.takeIf { !it.atBottom }) }
    var didInitialBottomScroll by remember(convKey) { mutableStateOf(savedScroll != null && !savedScroll.atBottom) }
    val latestFeedNotReady by rememberUpdatedState(feedNotReady)

    // rows came above while the loader row was on screen (a fling to the top): the row under it goes back where it was,
    // in the same layout pass as the new rows
    feedWindow.anchorFor(feedItems)?.let { (index, offset) -> SideEffect { listState.requestScrollToItem(index, offset) } }
    // older rows are built before the user reaches them: when the list is within PREFETCH_ROWS of its top
    val windowMessages by rememberUpdatedState(messages)
    LaunchedEffect(listState, feedWindow) {
        val chatId = convKey
        // older rows were asked for at this row count: none more is asked for until they came (the count changed), the
        // list left the top part, or [FeedWindow.ASK_AGAIN_MS] passed. A fling to the top scrolls through many positions
        // while one page loads; each asking again stacked page on page (Antigravity restarted its stream each time)
        var askedAtTotal = -1
        var askedAt = 0L
        snapshotFlow {
            if (latestFeedNotReady || pendingRestore != null || !didInitialBottomScroll) {
                null
            } else {
                listState.firstVisibleItemIndex to listState.layoutInfo.totalItemsCount
            }
        }.collect { state ->
            val (first, total) = state ?: return@collect
            if (total == 0 || first > FeedWindow.PREFETCH_ROWS) {
                askedAtTotal = -1
                // (left the top part before the older rows came: nothing to put back later)
                if (first > FeedWindow.PREFETCH_ROWS * 3) feedWindow.dropAnchor()
                return@collect
            }
            val now = android.os.SystemClock.uptimeMillis()
            if (total == askedAtTotal && now - askedAt < FeedWindow.ASK_AGAIN_MS) {
                // still waiting: if the list reached its top meanwhile, the row under the loader goes back in place
                feedWindow.keepInPlace(listState)
                return@collect
            }
            askedAtTotal = total
            askedAt = now
            if (feedWindow.hasAbove) {
                feedWindow.olderStopped = false
                feedWindow.loadEarlier(windowMessages, listState)
            } else if (viewModel.hasOlderToLoad(chatId)) {
                // every loaded message has rows: the agent loads the next older part, unless the chat holds too much
                // already (its loader row then says so)
                feedWindow.olderStopped = FeedWindow.tooMuchLoaded(windowMessages)
                if (!feedWindow.olderStopped) {
                    feedWindow.keepInPlace(listState)
                    viewModel.loadOlderMessages(chatId)
                }
            }
        }
    }

    // Determine whether user is scrolled near the bottom (within the last item)
    val isAtBottomState = remember(listState) {
        derivedStateOf {
            val layoutInfo = listState.layoutInfo
            val totalItems = layoutInfo.totalItemsCount
            if (totalItems <= 1) true
            else {
                val lastVisibleItem = layoutInfo.visibleItemsInfo.lastOrNull()
                if (lastVisibleItem == null) false
                else {
                    lastVisibleItem.index >= totalItems - 2
                }
            }
        }
    }
    val isAtBottom by isAtBottomState

    // The rows' messages as they are right now, for an action that runs on a tap (editing a prompt): read when tapped,
    // so that action is made once and doesn't change on every update
    val latestRowMessages by rememberUpdatedState(rowMessages)

    // C: is any row of the newest message on screen? While none is, message updates are paced (see readingOlder)
    val newestMessageFirstRow = remember(feedItems) { firstRowOfNewestMessage(feedItems) }
    LaunchedEffect(listState, newestMessageFirstRow) {
        snapshotFlow {
            // nothing laid out yet counts as on screen: updates are never held back while a chat opens
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: Int.MAX_VALUE
            lastVisible < newestMessageFirstRow
        }.collect { readingOlder.value = it }
    }

    var isUserDragging by remember { mutableStateOf(false) }

    LaunchedEffect(convKey, savedScroll) {
        if (savedScroll != null && !savedScroll.atBottom) {
            shouldAutoScroll = false
        }
    }

    LaunchedEffect(convKey, feedNotReady, feedItems.size) {
        if (feedNotReady || feedItems.isEmpty()) return@LaunchedEffect
        val restore = pendingRestore
        if (restore != null) {
            val target = ai.antigem.ui.components.ChatViewStash.resolveScrollTarget(restore, feedItems.map { it.key })
            if (target != null) {
                shouldAutoScroll = false
                listState.scrollToItem(target.first, target.second)
            }
            pendingRestore = null
        } else if (!didInitialBottomScroll) {
            didInitialBottomScroll = true
            if (shouldAutoScroll) {
                listState.scrollToItem(feedItems.size)
            }
        }
    }

    val latestHasFeedItems by rememberUpdatedState(feedItems.isNotEmpty())
    val capturedScrollState = remember(convKey) { arrayOfNulls<ai.antigem.ui.components.ChatScrollState>(1) }
    LaunchedEffect(convKey, listState, isStudioReadOnly) {
        if (convKey == "empty" || isStudioReadOnly) return@LaunchedEffect
        snapshotFlow {
            if (latestFeedNotReady || !latestHasFeedItems || pendingRestore != null) return@snapshotFlow null
            val visibleFirst = listState.layoutInfo.visibleItemsInfo.firstOrNull() ?: return@snapshotFlow null
            ai.antigem.ui.components.ChatScrollState(
                anchorKey = visibleFirst.key as? String,
                firstVisibleIndex = listState.firstVisibleItemIndex,
                scrollOffset = listState.firstVisibleItemScrollOffset,
                atBottom = !listState.canScrollForward || shouldAutoScroll
            )
        }.collect { state ->
            if (state != null) {
                capturedScrollState[0] = state
            }
        }
    }
    val saveCurrentScroll: () -> Unit = {
        if (convKey != "empty" && !isStudioReadOnly) {
            ai.antigem.ui.components.ChatViewStash.save(
                chatId = convKey,
                openGroups = openStepGroups.keys.toSet(),
                scroll = capturedScrollState[0]
            )
        }
    }
    val latestSaveCurrentScroll by rememberUpdatedState(saveCurrentScroll)
    // the voice agent moved the call to another chat (it started a new one): show that chat
    LaunchedEffect(Unit) {
        ai.antigem.data.voice.AgyVoiceCall.conversationMoved.collect { id ->
            latestSaveCurrentScroll()
            viewModel.selectConversation(id)
        }
    }
    DisposableEffect(convKey, isStudioReadOnly, capturedScrollState, openStepGroups) {
        onDispose {
            if (convKey != "empty" && !isStudioReadOnly) {
                // The expansion caches may already hold the next chat's maps here: save only what this screen owns.
                ai.antigem.ui.components.ChatViewStash.saveViewState(
                    chatId = convKey,
                    openGroups = openStepGroups.keys.toSet(),
                    scroll = capturedScrollState[0]
                )
            }
        }
    }
    // live references for the scroll callbacks / snapshot flows (they capture once, the flags change every scroll)
    val disableAutoScroll = rememberUpdatedState { shouldAutoScroll = false }
    val isUserDraggingNow = rememberUpdatedState(isUserDragging)
    // catches an upward drag the moment it starts (even near the bottom), before FollowTail can snap back
    val scrollAwayLatch = remember(listState) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                // available.y > 0 scrolls the content up (finger moves down): the user is moving away from the end
                if (source == NestedScrollSource.UserInput && available.y > 0f) {
                    disableAutoScroll.value()
                }
                return Offset.Zero
            }
        }
    }

    val density = LocalDensity.current
    val imeInsets = WindowInsets.imeAnimationTarget
    // read here (a composable) so layout callbacks can measure the content's bottom edge without one
    val navBarsInsets = WindowInsets.navigationBars
    var isKeyboardAnimating by remember { mutableStateOf(false) }
    // Height of everything under the message list (banners, chip strips, composer, viewer bar), measured as the gap
    // between the list's bottom edge and the content's bottom edge (keyboard and nav bar excluded). When it grows the
    // list gets shorter, so the end is pinned again instead of clipping the newest message.
    var contentBottomInRoot by remember { mutableFloatStateOf(0f) }
    var messageAreaBottomInRoot by remember { mutableFloatStateOf(0f) }

    val focusCoordinator = ai.antigem.ui.components.LocalAppFocusCoordinator.current

    DisposableEffect(focusCoordinator) {
        focusCoordinator.registerScreen(
            mode = ai.antigem.AppViewMode.CHAT,
            onRequestFocus = {
                try {
                    chatInputFocusRequester.requestFocus()
                } catch (_: Exception) {}
            },
            onClearFocus = {
                focusManager.clearFocus(force = true)
            }
        )
        onDispose {
            focusCoordinator.unregisterScreen(ai.antigem.AppViewMode.CHAT)
        }
    }

    val emptyScrollState = rememberScrollState()

    // Track user drag interactions so programmatic scrolling never turns off shouldAutoScroll
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { interaction ->
            when (interaction) {
                is DragInteraction.Start -> {
                    isUserDragging = true
                }
                is DragInteraction.Stop, is DragInteraction.Cancel -> {
                    isUserDragging = false
                }
            }
        }
    }

    // Synchronized Chat & Keyboard movement:
    // When keyboard rises, scroll list / empty state up in lockstep with the rising input bar so messages and recent workspaces stay visible.
    // When keyboard hides, Compose & Android handle layout expansion natively.
    LaunchedEffect(imeInsets, density, listState, emptyScrollState) {
        var previousIme = imeInsets.getBottom(density)

        snapshotFlow { imeInsets.getBottom(density) }
            .collect { currentIme ->
                val delta = currentIme - previousIme
                if (delta > 0) {
                    isKeyboardAnimating = true
                    if (feedItems.isNotEmpty()) {
                        // Messages list: scroll up
                        listState.scrollBy(delta.toFloat())
                    } else {
                        // Empty state in new chat: scroll up so recent workspaces remain visible
                        emptyScrollState.scrollBy(delta.toFloat())
                    }
                }
                if (currentIme == 0) {
                    isKeyboardAnimating = false
                    if (feedItems.isEmpty()) {
                        emptyScrollState.scrollTo(0)
                    }
                }
                previousIme = currentIme
            }
    }

    // TalkBack scrolls the list without a drag; read live by the observer below (TalkBack can be turned on or off while it runs)
    val talkBackScrolls by rememberUpdatedState(talkBackOn)

    // Decoupled asynchronous scroll observer - only user drags can change autoscroll state
    LaunchedEffect(listState) {
        var prevIdx = listState.firstVisibleItemIndex
        var prevOff = listState.firstVisibleItemScrollOffset

        snapshotFlow {
            Triple(listState.isScrollInProgress, listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset)
        }.collect { (isScrolling, currentIndex, currentOffset) ->
            if (isScrolling && !isKeyboardAnimating) {
                val newDir = if (currentIndex < prevIdx || (currentIndex == prevIdx && currentOffset < prevOff)) {
                    ScrollDirection.UP
                } else if (currentIndex > prevIdx || (currentIndex == prevIdx && currentOffset > prevOff)) {
                    ScrollDirection.DOWN
                } else null

                // ONLY disable auto-scroll if the USER is actively dragging/swiping upwards (or a fling is already under
                // way, since the finger-lift clears isUserDragging while the fling still runs); with TalkBack on, any
                // upward scroll is the user's (TalkBack moves the list without a drag; following the tail only scrolls down)
                if ((isUserDragging || talkBackScrolls || listState.isScrollInProgress) && newDir == ScrollDirection.UP) {
                    shouldAutoScroll = false
                }
                prevIdx = currentIndex
                prevOff = currentOffset
            }
        }
    }

    // Re-enable auto-scroll only when the user has settled back at the bottom (not while still dragging/flinging, so a
    // drag that starts near the bottom or an upward fling is never re-armed mid-gesture). Watched as a flow, not read by
    // the screen: a flag read here would rebuild the whole screen each time it flips while scrolling
    LaunchedEffect(listState) {
        snapshotFlow {
            // A single thought can fill several screens even when the penultimate row is visible.
            val canReArm = listState.layoutInfo.totalItemsCount > 0 && !listState.canScrollForward && pendingRestore == null
            Triple(canReArm, isUserDragging, listState.isScrollInProgress)
        }.collect { (atBottom, dragging, scrolling) ->
            if (atBottom && !dragging && !scrolling) {
                shouldAutoScroll = true
            }
        }
    }

    // The composer grows (a second line, attachments, a chip strip): the list above it gets shorter. While the user
    // is following the end, pin the end again so the newest message stays clear of the new bottom edge.
    LaunchedEffect(listState) {
        // The at-bottom flag is read BEFORE the resize is acted on: once the composer grew, the newest rows may
        // already be pushed out of view and isAtBottom would read false. Keeping the previous value (and the
        // current one) preserves "the user was following the end" across that frame.
        var previousBottomBarHeight: Float? = null
        var wasAtBottom = false
        snapshotFlow {
            (contentBottomInRoot - messageAreaBottomInRoot).coerceAtLeast(0f) to isAtBottomState.value
        }.collect { (barHeight, atBottom) ->
            val previous = previousBottomBarHeight
            // previous > 0: the first real measurement only records the state, it never jumps a freshly opened chat
            if (previous != null && previous > 0f && barHeight > previous && (wasAtBottom || atBottom) &&
                shouldAutoScroll && pendingRestore == null && !isKeyboardAnimating && !isUserDraggingNow.value && !listState.isScrollInProgress) {
                listState.scrollToItem(listState.layoutInfo.totalItemsCount)
            }
            previousBottomBarHeight = barHeight
            wasAtBottom = atBottom
        }
    }



    var userSentMessageTrigger by remember { mutableStateOf(0) }
    // Antigravity: "Compact now" (context dialog) sends /compact, when the hub has it and the chat is free
    val agyCompact: (() -> Unit)? = if (isAgyChat && !isActivelyRunning && attachments.isEmpty() &&
        allSlashCommands.any { it.type == "command" && it.name.equals(ai.antigem.data.remote.SlashCommandsCache.COMPACT, ignoreCase = true) }
    ) ({
        viewModel.sendMessage("/${ai.antigem.data.remote.SlashCommandsCache.COMPACT}")
        userSentMessageTrigger++
    }) else null

    val isDarkTheme = ai.antigem.theme.isAppInDarkTheme()

    // Background prewarm to ensure zero UI-thread lag during scroll (recent window of 12 messages)
    LaunchedEffect(messages.size, isDarkTheme) {
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            ChatFeedCache.prewarm(messages, windowSize = 12, isDark = isDarkTheme)
        }
    }


    val reducedMotion = rememberReducedMotion()
    suspend fun scrollToBottom() {
        if (reducedMotion) listState.scrollToItem(feedItems.size)
        else listState.animateScrollToItem(feedItems.size)
    }

    // Scroll to bottom when user explicitly sends a message, and once more when the rows hold the prompt
    // just sent (they are built off the main thread, so it may come a frame later); given up after a few seconds
    var promptsAtSend by remember(convKey) { mutableStateOf(-1) }
    LaunchedEffect(userSentMessageTrigger) {
        if (userSentMessageTrigger > 0) {
            pendingRestore = null
            shouldAutoScroll = true
            promptsAtSend = rowMessages.count { it.role == ai.antigem.domain.model.MessageRole.USER }
            if (feedItems.isNotEmpty()) scrollToBottom()
            delay(3_000)
            promptsAtSend = -1
        }
    }
    LaunchedEffect(feedSnapshot) {
        val before = promptsAtSend
        if (before >= 0 && feedItems.isNotEmpty() &&
            rowMessages.count { it.role == ai.antigem.domain.model.MessageRole.USER } > before) {
            promptsAtSend = -1
            if (shouldAutoScroll && !isUserDragging && !listState.isScrollInProgress) {
                scrollToBottom()
            }
        }
    }

    // Smart auto-scroll during streaming & tool execution: follows live stream and tool calls smoothly without getting stuck
    val lastMsg = rowMessages.lastOrNull()
    val lastToolCalls = lastMsg?.toolCalls.orEmpty()
    val isRunningOrStreaming = isActivelyRunning || (lastMsg?.isStreaming == true)

    // memory stays bounded: a while after the end of an idle chat is on screen, the rows and the agent's messages go
    // back to the chat's newest part (what was dropped is far above the screen; it loads again when scrolled to)
    val trimIdle by rememberUpdatedState(!isRunningOrStreaming)
    LaunchedEffect(listState, feedWindow) {
        val chatId = convKey
        snapshotFlow { isAtBottomState.value && trimIdle }.collectLatest { idleAtEnd ->
            if (!idleAtEnd) return@collectLatest
            delay(FeedWindow.TRIM_AFTER_MS)
            feedWindow.shrink(windowMessages)
            viewModel.trimOpenChat(chatId)
        }
    }

    // The end of a turn is one step: the working row stays until the reply's footer (tokens, actions) exists, then
    // the two cross-fade in place while the end of the chat stays pinned (no animated scroll afterwards)
    val lastIsAssistantWithText = lastMsg?.role == ai.antigem.domain.model.MessageRole.ASSISTANT && lastMsg.content.isNotEmpty()
    val footerShown = feedItems.lastOrNull() is ChatFeedItem.AssistantFooter
    var tailFinishing by remember(convKey) { mutableStateOf(false) }
    var wasRunning by remember(convKey) { mutableStateOf(isRunningOrStreaming) }
    LaunchedEffect(convKey, isRunningOrStreaming) {
        val finished = wasRunning && !isRunningOrStreaming
        wasRunning = isRunningOrStreaming
        if (!finished) {
            tailFinishing = false
            return@LaunchedEffect
        }
        tailFinishing = true
        delay(1_000) // safety: never hold the end longer than this
        tailFinishing = false
    }
    LaunchedEffect(tailFinishing, footerShown, lastIsAssistantWithText) {
        if (tailFinishing && (footerShown || !lastIsAssistantWithText)) {
            // keep pinning for the frames in which the footer is laid out and fades in
            delay(300)
            tailFinishing = false
        }
    }
    val holdingTail = tailFinishing && lastIsAssistantWithText && !footerShown
    // a chat shown from its kept newest part (ChatTails) until its agent's messages came: when it was at its end, the
    // end stays in view while their rows come in (replies that came since it was open show under it)
    var tailCatchUp by remember(convKey) { mutableStateOf(false) }
    LaunchedEffect(convKey) {
        snapshotFlow { ChatTails.handOvers.intValue }.drop(1).collectLatest {
            tailCatchUp = true
            delay(2_000) // the new rows are built by then (off the main thread)
            tailCatchUp = false
        }
    }

    // Applied in the same layout pass as the new content (not a frame later), so the end of the chat (the working
    // row) never drops below the screen while the reply grows: the output grows above it
    FollowTail(
        listState = listState,
        rows = feedItems,
        working = isRunningOrStreaming || tailFinishing || tailCatchUp,
        shouldAutoScroll = { shouldAutoScroll && pendingRestore == null },
        isUserDragging = { isUserDragging }
    )

    // The Claude Code-style working row: under the reply for as long as the agent works, but not while it waits for
    // the user (an approval or a question)
    val waitingForUser = (isClaudeChat && claudePending.isNotEmpty()) || (isOpenCodeChat && openCodePending.isNotEmpty()) || (isCodexChat && codexPending.isNotEmpty()) ||
        (isDshChat && dshPending.isNotEmpty()) ||
        lastToolCalls.any { it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE" }
    val showWorkingRow = (isRunningOrStreaming || holdingTail) && !waitingForUser && !footerShown

    val currentModel = if (isClaudeChat) {
        claudeModelList.find { it.id == selectedModelId } ?: AiModel(
            id = selectedModelId.ifBlank { "default" },
            displayName = when {
                claudeModelsRefreshing -> L.chat.screen.loadingModels
                claudeModelsError != null -> L.chat.screen.modelsUnavailable
                else -> L.chat.screen.chooseModel
            },
            family = ai.antigem.domain.model.ModelFamily.CLAUDE
        )
    } else if (isOpenCodeChat) {
        enabledModels.find { it.id == selectedModelId } ?: AiModel(
            id = selectedModelId.ifBlank { "default" },
            displayName = when {
                isRefreshingModels -> L.chat.screen.loadingModels
                openCodeModelsError != null -> L.chat.screen.noModels
                selectedModelId.isNotBlank() -> selectedModelId.substringAfter('/')
                else -> L.chat.screen.chooseModel
            }
        )
    } else if (isCodexChat) {
        enabledModels.find { it.id == selectedModelId } ?: AiModel(
            id = selectedModelId.ifBlank { "default" },
            displayName = when {
                isRefreshingModels -> L.chat.screen.loadingModels
                codexModelsError != null -> L.chat.screen.noModels
                selectedModelId.isNotBlank() -> selectedModelId
                else -> L.chat.screen.chooseModel
            },
            family = ai.antigem.domain.model.ModelFamily.OTHER
        )
    } else if (isDshChat) {
        enabledModels.find { it.id == selectedModelId } ?: AiModel(
            id = selectedModelId.ifBlank { "default" },
            displayName = when {
                selectedModelId.isNotBlank() -> viewModel.dshBackend.modelLabel(selectedModelId)
                isRefreshingModels -> L.chat.screen.loadingModels
                dshModelsError != null -> L.chat.screen.noModels
                else -> L.chat.screen.chooseModel
            },
            family = ai.antigem.domain.model.ModelFamily.OTHER
        )
    } else if (agyOnBox) {
        agyModelChoices.find { it.id == agyModelId || it.key == agyModelId } ?: AiModel(
            id = agyModelId.ifBlank { "agy-cloud" },
            displayName = when {
                remoteAgyModelsRefreshing -> L.chat.screen.loadingModels
                remoteAgyModelsError != null -> L.chat.screen.modelsUnavailable
                agyModelId.isNotBlank() -> agyModelId
                else -> L.chat.screen.chooseModel
            },
            family = ai.antigem.domain.model.ModelFamily.OTHER
        )
    } else AiModel.findInList(enabledModels, selectedModelId, preferredModelName)
    val currentQuota = quotas.find { it.modelId == selectedModelId }

    val activeChatProject by IdeDaemonManager.activeProject.collectAsStateWithLifecycle()
    val usedProjects by IdeDaemonManager.projects.collectAsStateWithLifecycle()
    var showProjectDropdown by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        IdeDaemonManager.loadProjects(conversations)
    }

    LaunchedEffect(Unit) {
        IdeDaemonManager.serverReconnectedEvent.collect {
            IdeDaemonManager.loadProjects(conversations)
        }
    }

    var activeMarkdownDoc by remember { mutableStateOf<Pair<String, String>?>(null) }
    var activeFileDetailsPath by remember { mutableStateOf<String?>(null) }

    val conversationBackStack = rememberSaveable(
        saver = androidx.compose.runtime.saveable.listSaver(
            save = { it.toList() },
            restore = { mutableStateListOf<String>().apply { addAll(it) } }
        )
    ) {
        mutableStateListOf<String>()
    }

    val navigateBackConversation: () -> Unit = {
        while (conversationBackStack.isNotEmpty()) {
            val prevId = conversationBackStack.removeAt(conversationBackStack.lastIndex)
            if (conversations.isEmpty() || conversations.any { it.id.equals(prevId, ignoreCase = true) } ||
                jarvisConversations.any { it.id.equals(prevId, ignoreCase = true) }) {
                latestSaveCurrentScroll()
                viewModel.selectConversation(prevId)
                break
            }
        }
    }

    // (the artifacts ModalBottomSheet handles its own Back press: no screen-level BackHandler for it)

    val drawerHandlesBack by remember(drawerState) {
        derivedStateOf { drawerState.isOpen || drawerState.targetValue == DrawerValue.Open }
    }
    BackHandler(enabled = conversationBackStack.isNotEmpty() && !drawerHandlesBack && !showArtifactsDrawer) {
        navigateBackConversation()
    }

    // Back closes the command picker, then shrinks the expanded text box before leaving the chat.
    BackHandler(enabled = inputExpanded && !drawerState.isOpen && !showArtifactsDrawer) {
        inputExpanded = false
    }
    BackHandler(enabled = slashPicker.search != null && !drawerState.isOpen && !showArtifactsDrawer) {
        slashPicker.search = null
    }

    val currentUriHandler = androidx.compose.ui.platform.LocalUriHandler.current

    // tapped paths that are not Markdown: text opens in the IDE, anything else (video, PDF, archive…) asks which app
    val previewMarkdownFile: (String) -> Unit = { mdPath ->
        scope.launch {
            val chatId = currentConv?.id
            try {
                val content = readMarkdownPreview(mdPath) { requireNotNull(IdeApiClient.readFile(mdPath)) }
                if (currentConv?.id == chatId) activeMarkdownDoc = mdPath to content
            } catch (cancel: kotlinx.coroutines.CancellationException) {
                throw cancel
            } catch (_: Exception) {
                AppToastHelper.showToast(L.files.fileLinkOpener.couldNotOpenName(mdPath.substringAfterLast('/')), ai.antigem.ui.components.ChatToastType.ERROR)
            }
        }
    }
    val showFolderInFiles: ((String) -> Unit)? = onNavigateToFiles?.let { showFiles ->
        { folder: String ->
            ai.antigem.data.files.ExplorerNav.open("screen", folder)
            showFiles()
        }
    }
    val fileLinkOpener = ai.antigem.ui.files.rememberFileLinkOpener(
        onOpenedInIde = onNavigateToIde,
        onPreviewMarkdown = previewMarkdownFile,
        onShowFolder = showFolderInFiles
    )
    // The Core panel names the machine of every path, so each scope gets an opener fixed to it: the shared opener
    // follows the screen (bridge by default), which would read a phone path on the box and the box's on the phone.
    val corePhoneOpener = remember(context, scope) { ai.antigem.ui.files.FileLinkOpener(context, scope) }
    val coreLabOpener = remember(context, scope) { ai.antigem.ui.files.FileLinkOpener(context, scope) }
    corePhoneOpener.side = ai.antigem.data.files.ExplorerSide.PHONE
    coreLabOpener.side = ai.antigem.data.files.ExplorerSide.CLOUD
    listOf(corePhoneOpener, coreLabOpener).forEach { opener ->
        opener.onOpenedInIde = onNavigateToIde
        opener.onPreviewMarkdown = previewMarkdownFile
        opener.onShowFolder = showFolderInFiles
    }

    // What the link handler needs, as it is when a link is tapped. The handler itself is made once: it goes to every
    // row through a static composition local, so a new one rebuilt the whole screen (it was made again whenever
    // "at bottom" flipped, a row was added or the chat list refreshed, which made scrolling and streaming stutter)
    val linkFileOpener by rememberUpdatedState(fileLinkOpener)
    val fileLinkHandler = remember(scope, currentConv?.id, currentConv?.workspaceUri) {
        FileLinkHandler(
            onOpenFile = { rawUrl ->
                try {
                    val decoded = decodeChatFilePath(rawUrl)
                    val cleanPath = resolveChatFileLink(decoded, currentConv?.workspaceUri)
                    val isMd = cleanPath.endsWith(".md", ignoreCase = true) || cleanPath.endsWith(".markdown", ignoreCase = true)
                    if (isMd) {
                        previewMarkdownFile(cleanPath)
                    } else {
                        linkFileOpener.open(cleanPath)
                    }
                } catch (e: Exception) {
                    AppToastHelper.showToast(L.files.fileLinkOpener.couldNotOpenName(rawUrl.substringAfterLast('/')), ai.antigem.ui.components.ChatToastType.ERROR)
                }
            },
            onShowDetails = { rawUrl ->
                val decoded = decodeChatFilePath(rawUrl)
                val cleanPath = resolveChatFileLink(decoded, currentConv?.workspaceUri)
                activeFileDetailsPath = cleanPath
            },
            onOpenConversation = { convId ->
                val cleanId = convId.trim()
                val target = conversations.find { it.id.equals(cleanId, ignoreCase = true) }
                if (target != null) {
                    val currentId = currentConv?.id
                    if (!currentId.isNullOrBlank() && !currentId.equals(target.id, ignoreCase = true)) {
                        latestSaveCurrentScroll()
                        conversationBackStack.add(currentId)
                    }
                    viewModel.selectConversation(target.id)
                    if (drawerState.isOpen) {
                        scope.launch { drawerState.close() }
                    }
                } else {
                    // not in the chat list (yet): a subagent's chat, opened from its tool card. Its agent follows from the
                    // id (Claude "agent-<id>", OpenCode "ses_…") or, for Antigravity, from the chat it was opened in.
                    val kind = when {
                        cleanId.startsWith("agent-") -> ai.antigem.domain.model.AgentKind.CLAUDE
                        cleanId.startsWith("ses_") -> ai.antigem.domain.model.AgentKind.OPENCODE
                        currentConv?.agent == ai.antigem.domain.model.AgentKind.CODEX &&
                            (cleanId.startsWith("thr_") || cleanId.matches(Regex("[0-9a-fA-F-]{36}"))) ->
                            ai.antigem.domain.model.AgentKind.CODEX
                        // a dsh subagent's chat (its id is a bare uuid): opened from a card in a dsh chat
                        currentConv?.agent == ai.antigem.domain.model.AgentKind.DSH -> ai.antigem.domain.model.AgentKind.DSH
                        currentConv?.agent == ai.antigem.domain.model.AgentKind.AGY && cleanId.matches(Regex("[0-9a-fA-F-]{16,}")) ->
                            ai.antigem.domain.model.AgentKind.AGY
                        else -> null
                    }
                    if (kind != null) {
                        currentConv?.id?.takeIf { it.isNotBlank() }?.let { currentId ->
                            latestSaveCurrentScroll()
                            conversationBackStack.add(currentId)
                        }
                        viewModel.selectConversation(cleanId, kind)
                        if (drawerState.isOpen) scope.launch { drawerState.close() }
                    } else {
                        android.widget.Toast.makeText(context, L.chat.screen.thisConversationDoesntExist, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        )
    }

    // the page can be disposed now: markdown elsewhere must not fall back to a handler of a gone composition
    DisposableEffect(fileLinkHandler) {
        ai.antigem.ui.components.ActiveFileLinkHandlerHolder.current = fileLinkHandler
        onDispose {
            if (ai.antigem.ui.components.ActiveFileLinkHandlerHolder.current === fileLinkHandler) {
                ai.antigem.ui.components.ActiveFileLinkHandlerHolder.current = null
            }
        }
    }

    val safeUriHandler = remember(currentUriHandler, fileLinkHandler) {
        object : androidx.compose.ui.platform.UriHandler {
            override fun openUri(uri: String) {
                if (uri.startsWith("file://", ignoreCase = true) || uri.startsWith("/")) {
                    fileLinkHandler.onOpenFile(uri)
                } else if (uri.startsWith("conversation://", ignoreCase = true)) {
                    val convId = uri.removePrefix("conversation://").substringBefore("#").substringBefore("/").trim()
                    fileLinkHandler.onOpenConversation(convId)
                } else {
                    try {
                        currentUriHandler.openUri(uri)
                    } catch (e: Exception) {
                        Log.e("ChatScreen", "Failed to open external URI: $uri", e)
                    }
                }
            }
        }
    }

    val snackbarHostState = remember { SnackbarHostState() }

    val workerParent = currentConv
    val session = if (nativeHeader && !isReadOnlyChat && workerParent != null && !LocalStudioReadOnly.current) {
        workerSession(viewModel, workerParent) { parentId, worker ->
            if (viewModel.currentConversation.value?.id == parentId &&
                parentId.isNotBlank() && !parentId.equals(worker.id, ignoreCase = true)) {
                latestSaveCurrentScroll()
                conversationBackStack.add(parentId)
                viewModel.selectConversation(worker.id, worker.agent)
            }
        }
    } else null
    CompositionLocalProvider(
        LocalWorkerSession provides session,
        LocalWorkerMessages provides rememberUpdatedState(messages),
        LocalWorkerAliases provides ai.antigem.data.chat.ChatMcp.workerAliases.collectAsStateWithLifecycle().value,
        LocalFileLinkHandler provides fileLinkHandler,
        ai.antigem.ui.components.LocalChatWorkspace provides currentConv?.workspaceUri?.takeIf { it.isNotBlank() }?.let { ai.antigem.data.remote.HostFileUri.toPath(it) },
        ai.antigem.ui.components.LocalChatIsBox provides (currentConv?.let { viewModel.isBoxChatId(it.id, it.agent) } == true),
        androidx.compose.ui.platform.LocalUriHandler provides safeUriHandler,
        ai.antigem.ui.components.LocalSnackbarHostState provides snackbarHostState
    ) {
        Box(Modifier.fillMaxSize()) {
            ChatDrawerHost(
                viewModel = viewModel,
                drawerState = drawerState,
                scope = scope,
                coreOpen = coreOpen,
                openCore = { coreOpen = true },
                corePull = corePull,
                hidden = !showSettingsDialog && !showArtifactsDrawer && !(showLocalTerminalDialog && isInFloatingWindow),
                conversationBackStack = conversationBackStack,
                pcConnectEnabled = pcConnectEnabled,
                agyEntry = agyEntry,
                claudeEntry = claudeEntry,
                openCodeEntry = openCodeEntry,
                codexEntry = codexEntry,
                agentEntries = agentEntries,
                codexAccount = codexAccount,
                agyAuthInfo = agyAuthInfo,
                claudeStatus = claudeStatus,
                chatDrawerActions = chatDrawerActions,
                showThemePanel = showThemePanel,
                onShowThemePanelChange = { showThemePanel = it },
                showPcSheet = showPcSheet,
                onShowPcSheetChange = { showPcSheet = it },
                onOpenSettings = { showSettingsDialog = true },
                onOpenAccounts = { showAccountsDialog = true },
                onBeforeSwitchConversation = { latestSaveCurrentScroll() },
            ) {
        ai.antigem.ui.agents.BridgeVersionDialog()
        if (pendingLoginUrl != null) {
            val targetUrl = pendingLoginUrl!!
            val remoteSignIn = AuthPreferences.currentRemoteMode
            var pastedCallback by remember(targetUrl) { mutableStateOf("") }
            var callbackStatus by remember(targetUrl) { mutableStateOf<String?>(null) }
            var callbackBusy by remember(targetUrl) { mutableStateOf(false) }
            AlertDialog(
                onDismissRequest = { viewModel.clearPendingLoginUrl() },
                title = {
                    Text(
                        text = L.chat.screen.signInWithBrowser,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                },
                text = {
                    Column {
                        Text(
                            text = L.chat.screen.antigravityRequiresGoogleAuthentication,
                            fontSize = 13.5.sp,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        if (!remoteSignIn) {
                            Text(
                                text = L.chat.screen.doYouWantToOpenYour,
                                fontSize = 13.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        } else {
                            Text(
                                text = L.chat.screen.n1OpenTheBrowserAndSign,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            OutlinedTextField(
                                value = pastedCallback,
                                onValueChange = { pastedCallback = it; callbackStatus = null },
                                label = { Text("Address starting with http://localhost") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            callbackStatus?.let {
                                Spacer(modifier = Modifier.height(6.dp))
                                Text(
                                    text = it,
                                    fontSize = 12.sp,
                                    color = if (it.startsWith("✓")) windowColors.success else Color.Red
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (remoteSignIn) {
                            Button(
                                onClick = {
                                    callbackBusy = true
                                    callbackStatus = L.chat.screen.sendingToTheServer
                                    viewModel.forwardLoginCallback(pastedCallback) { result ->
                                        callbackBusy = false
                                        result.fold(
                                            {
                                                callbackStatus = L.chat.screen.sentFinishingSignIn
                                                viewModel.clearPendingLoginUrl()
                                            },
                                            { callbackStatus = "✗ ${it.message}" }
                                        )
                                    }
                                },
                                enabled = pastedCallback.isNotBlank() && !callbackBusy,
                                colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                            ) {
                                Text(L.chat.screen.finish, fontWeight = FontWeight.SemiBold)
                            }
                        }
                        Button(
                            onClick = {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(targetUrl)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    android.util.Log.e("ChatScreen", "Failed to open browser: ${e.message}")
                                }
                                // a remote sign-in stays open for the paste step
                                if (!remoteSignIn) viewModel.clearPendingLoginUrl()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                        ) {
                            Text(L.chat.screen.openBrowser, fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
                dismissButton = {
                    TextButton(onClick = { viewModel.clearPendingLoginUrl() }) {
                        Text(L.common.cancel)
                    }
                }
            )
        }
        agyLoginIssue?.let { issue ->
            val verifyUrl = issue.verificationUrl
            AlertDialog(
                onDismissRequest = { viewModel.clearAgyLoginIssue() },
                title = {
                    Text(
                        text = if (verifyUrl != null) L.chat.screen.accountVerificationRequired else L.chat.screen.cantSignInToAntigravity,
                        fontWeight = FontWeight.Bold,
                        fontSize = 17.sp
                    )
                },
                text = {
                    Text(
                        text = issue.message,
                        fontSize = 13.5.sp,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                },
                confirmButton = {
                    if (verifyUrl != null) {
                        Button(
                            onClick = {
                                try {
                                    val intent = Intent(Intent.ACTION_VIEW, Uri.parse(verifyUrl)).apply {
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                    context.startActivity(intent)
                                } catch (e: Exception) {
                                    android.util.Log.e("ChatScreen", "Failed to open browser: ${e.message}")
                                }
                                viewModel.clearAgyLoginIssue()
                            },
                            colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                        ) {
                            Text(L.chat.screen.verifyAccount, fontWeight = FontWeight.SemiBold)
                        }
                    } else {
                        Button(
                            onClick = { viewModel.clearAgyLoginIssue() },
                            colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                        ) {
                            Text(L.common.ok, fontWeight = FontWeight.SemiBold)
                        }
                    }
                },
                dismissButton = if (verifyUrl != null) {
                    {
                        TextButton(onClick = { viewModel.clearAgyLoginIssue() }) {
                            Text(L.common.cancel)
                        }
                    }
                } else null
            )
        }
        Scaffold(
            snackbarHost = {},
            topBar = {
                ChatTopBar(
                    viewModel = viewModel,
                    nativeHeader = nativeHeader,
                    context = context,
                    drawerState = drawerState,
                    scope = scope,
                    listState = listState,
                    messages = messages,
                    currentConv = currentConv,
                    conversations = conversations,
                    jarvisConversations = jarvisConversations,
                    newChatAgent = newChatAgent,
                    headerAgents = if (isFreshNewChat && !isReadOnlyChat) newChatPickerAgents else emptyList(),
                    onPickAgent = pickAgent,
                    cloudProjects = cloudProjects,
                    isCloudWorkspaceMode = isCloudWorkspaceMode,
                    selectedCloudWorkspace = selectedCloudWorkspace,
                    isLocalToolsInstalled = isLocalToolsInstalled,
                    systemConnectionState = systemConnectionState,
                    agentEntries = agentEntries,
                    chatHeaderItems = chatHeaderItems,
                    chatHeaderLabels = chatHeaderLabels,
                    chatHeaderHidden = chatHeaderHidden,
                    chatDrawerActions = chatDrawerActions,
                    conversationBackStack = conversationBackStack,
                    onBeforeSwitchConversation = { latestSaveCurrentScroll() },
                    navigateBackConversation = navigateBackConversation,
                    isInFloatingWindow = isInFloatingWindow,
                    isDevModeEnabled = isDevModeEnabled,
                    useSshTerminal = useSshTerminal,
                    isLocalToolsEnabled = isLocalToolsEnabled,
                    activeRemoteTarget = activeRemoteTarget,
                    inputExpanded = inputExpanded,
                    showSettingsDialog = showSettingsDialog,
                    statusMenuOpen = statusMenuOpen,
                    onStatusMenuOpenChange = { statusMenuOpen = it },
                    focusedStatusAgent = focusedStatusAgent,
                    onFocusedStatusAgentChange = { focusedStatusAgent = it },
                    coreOpen = coreOpen,
                    onCoreOpenChange = { coreOpen = it },
                    showProjectPickerDialog = showProjectPickerDialog,
                    onShowProjectPickerDialogChange = { showProjectPickerDialog = it },
                    showLocalServerOutputDialog = showLocalServerOutputDialog,
                    onShowLocalServerOutputDialogChange = { showLocalServerOutputDialog = it },
                    showChatTelemetryDialog = showChatTelemetryDialog,
                    onShowChatTelemetryDialogChange = { showChatTelemetryDialog = it },
                    showLocalToolsInstallDialog = showLocalToolsInstallDialog,
                    onShowLocalToolsInstallDialogChange = { showLocalToolsInstallDialog = it },
                    onNavigateToIde = onNavigateToIde,
                    onNavigateToTerminal = onNavigateToTerminal,
                    onNavigateToBrowser = onNavigateToBrowser,
                    onNavigateToNotes = onNavigateToNotes,
                    onNavigateToFiles = onNavigateToFiles,
                    onMinimizeWindow = onMinimizeWindow,
                    onOpenFullScreen = onOpenFullScreen,
                )
            },
            containerColor = ai.antigem.theme.chatPartBackground(),
            contentWindowInsets = WindowInsets.statusBars
        ) { paddingValues ->
            // Synchronized container that moves seamlessly with the IME keyboard
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    // before the paddings: the full window bounds, so the inset subtraction below gives the content's
                    // own bottom edge exactly
                    .onGloballyPositioned { coords ->
                        // The content's own bottom edge, above the keyboard and the nav bar: everything between the
                        // message list's bottom and here is the bottom bar (chips, banners, composer, viewer bar).
                        val bottomInset = maxOf(
                            imeInsets.getBottom(density),
                            navBarsInsets.getBottom(density)
                        ).toFloat()
                        contentBottomInRoot = coords.positionInRoot().y + coords.size.height - bottomInset
                    }
                    .padding(paddingValues)
                    .navigationBarsPadding()
                    .windowInsetsPadding(WindowInsets.imeAnimationTarget)
            ) {
                Box(
                    modifier = Modifier
                        // the expanded text box takes the screen: the chat folds to nothing but stays loaded, so its
                        // scroll position is still there when the box shrinks back
                        .then(if (inputExpanded) Modifier.height(0.dp) else Modifier.weight(1f))
                        .fillMaxWidth()
                        .onGloballyPositioned { coords ->
                            // This box ends where the input area starts; the jump button sits 12dp + 38dp above that.
                            // Y only: the chat is hidden by moving it sideways, which doesn't change it.
                            val bottomY = coords.localToRoot(Offset(0f, coords.size.height.toFloat())).y
                            onBottomAreaTopChanged(if (inputExpanded) null else bottomY - with(density) { (12 + 38).dp.toPx() })
                            messageAreaBottomInRoot = bottomY
                        }
                ) {
                    val slash = slashPicker.typed
                    val panelOpen = slashPicker.search != null
                    val isSlashActive = slash != null || panelOpen
                    var fileSuggestions by remember { mutableStateOf<List<ai.antigem.data.files.ExplorerEntry>>(emptyList()) }
                    Box(Modifier.fillMaxSize().inlineFocus(isSlashActive || fileSuggestions.isNotEmpty())) {
                    val sysStatus = systemConnectionState.status
                    val isServerInitializing = sysStatus == ai.antigem.data.remote.SystemStatus.STARTING || sysStatus == ai.antigem.data.remote.SystemStatus.ACQUIRING_CSRF || (sysStatus == ai.antigem.data.remote.SystemStatus.OFFLINE && isInitialGracePeriod)
                    val isServerStopped = sysStatus == ai.antigem.data.remote.SystemStatus.OFFLINE && !isInitialGracePeriod
                    // Jarvis' chats are not in `conversations` (they are hidden and listed apart, under Jarvis), but they are
                    // existing chats too: while one loads, show the loading skeleton like for any other chat
                    val isExistingConversation = currentConv != null && currentConv?.title != "New Chat" &&
                        (conversations.any { it.id == currentConv?.id } || jarvisConversations.any { it.id == currentConv?.id })
                    // agy missing: the hub's "agy is not installed" error is also this chat's error, and an existing chat
                    // never finishes loading. Both step aside for the empty view's "not installed" card with Install.
                    val agyMissingHere = isAgyChat && agyNotInstalled && !agyOnBox
                    val isExistingChat = (messages.isEmpty() && isExistingConversation && isLoadingConversation && !agyMissingHere) ||
                        // the messages are here but their rows are still being built (a big chat just opened)
                        feedNotReady
                    Log.d("CHAT_OPEN_DEBUG", "🖥️ [ChatScreen Render] convId=${currentConv?.id}, title='${currentConv?.title}', isLoading=$isLoadingConversation, isExisting=$isExistingChat, msgCount=${messages.size}, error=$conversationError, isServerStopped=$isServerStopped")

                    if (isAgyChat && isServerStopped && messages.isEmpty() && !agyOnBox) {
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize()
                        ) {
                            val minHeight = maxHeight
                            // the card centered, the new chat's agent picker pinned at the bottom (the last slot, always
                            // there): it doesn't move when the card changes
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(emptyScrollState)
                                    .heightIn(min = minHeight)
                                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = ai.antigem.ui.components.CenteredAbovePinnedLast
                            ) {
                                ai.antigem.ui.components.ServerStoppedPromptCard(
                                    onStart = {
                                        if (systemConnectionState is ai.antigem.data.remote.SystemConnectionState.Connected) {
                                            ai.antigem.data.remote.BridgeInfo.controlHub("start")
                                        } else if (!AuthPreferences.currentRemoteMode) {
                                            ai.antigem.ui.agents.startLocalHarness(context, viewModel, ai.antigem.domain.model.AgentKind.AGY)
                                        } else {
                                            ai.antigem.data.local.LocalServerManager.startServer(context)
                                        }
                                    }
                                )
                                val stoppedAgent = (currentConv?.agent ?: newChatAgent)
                                    .takeIf { it in stoppedAgents && !(it == ai.antigem.domain.model.AgentKind.AGY && isServerStopped) }
                                stoppedAgent?.let { sa ->
                                    ai.antigem.ui.components.HarnessStoppedCard(
                                        agent = sa,
                                        onStart = { startAgent(sa) },
                                        modifier = Modifier.padding(top = 12.dp)
                                    )
                                }
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    if (isFreshNewChat) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            // Phone/Cloud switcher: with the local server stopped, flipping to
                                            // Cloud (and its agent picker) is one tap away
                                            if (isRemoteBoxConfigured) {
                                                NewChatHostSwitcher(
                                                    cloudSelected = newChatBoxTarget,
                                                    phoneEnabled = phoneAgents.isNotEmpty(),
                                                    cloudEnabled = cloudAgents.isNotEmpty(),
                                                    agent = currentConv?.agent ?: newChatAgent,
                                                    onPhoneSelected = selectPhoneMode,
                                                    onCloudSelected = selectCloudMode,
                                                    modifier = Modifier.padding(top = 16.dp)
                                                )
                                            }
                                            ai.antigem.ui.components.AgentPicker(
                                                selected = currentConv?.agent ?: newChatAgent,
                                                onSelect = pickAgent,
                                                modifier = Modifier.padding(top = 16.dp),
                                                agents = newChatPickerAgents,
                                                statusColors = pickerStatusColors,
                                                statusLabels = pickerStatusLabels,
                                                stoppedAgents = stoppedAgents
                                            )
                                            // Teams: this empty chat can be a team member's new chat instead
                                            if (!isInFloatingWindow) ai.antigem.ui.teams.TeamMemberPickerRow(viewModel, Modifier.padding(top = 12.dp))
                                        }
                                    }
                                }
                            }
                        }
                    } else if (isAgyChat && isServerInitializing && messages.isEmpty() && !agyOnBox) {
                        if (isFreshNewChat && enabledAgents.size > 1) {
                            // a new chat keeps its agent picker while Antigravity starts (Claude can be picked and used
                            // meanwhile); before, the whole view was replaced and the picker vanished until the hub was up
                            BoxWithConstraints(
                                modifier = Modifier.fillMaxSize()
                            ) {
                                val minHeight = maxHeight
                                // the warming-up view centered, the agent picker pinned at the bottom (see above)
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .verticalScroll(emptyScrollState)
                                        .heightIn(min = minHeight)
                                        .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = ai.antigem.ui.components.CenteredAbovePinnedLast
                                ) {
                                    ai.antigem.ui.components.EngineWarmingUpView()
                                    if (isRemoteBoxConfigured) {
                                        NewChatHostSwitcher(
                                            cloudSelected = newChatBoxTarget,
                                            phoneEnabled = phoneAgents.isNotEmpty(),
                                            cloudEnabled = cloudAgents.isNotEmpty(),
                                            agent = currentConv?.agent ?: newChatAgent,
                                            onPhoneSelected = selectPhoneMode,
                                            onCloudSelected = selectCloudMode,
                                            modifier = Modifier.padding(top = 16.dp)
                                        )
                                    }
                                    ai.antigem.ui.components.AgentPicker(
                                        selected = currentConv?.agent ?: newChatAgent,
                                        onSelect = pickAgent,
                                        modifier = Modifier.padding(top = 16.dp),
                                        agents = newChatPickerAgents,
                                        statusColors = pickerStatusColors,
                                        statusLabels = pickerStatusLabels,
                                        stoppedAgents = stoppedAgents
                                    )
                                }
                            }
                        } else if (isFreshNewChat && isRemoteBoxConfigured) {
                            Box(Modifier.fillMaxSize()) {
                                ai.antigem.ui.components.EngineWarmingUpView()
                                NewChatHostSwitcher(
                                    cloudSelected = newChatBoxTarget,
                                    phoneEnabled = phoneAgents.isNotEmpty(),
                                    cloudEnabled = cloudAgents.isNotEmpty(),
                                    agent = currentConv?.agent ?: newChatAgent,
                                    onPhoneSelected = selectPhoneMode,
                                    onCloudSelected = selectCloudMode,
                                    modifier = Modifier.align(Alignment.TopCenter).padding(top = 24.dp)
                                )
                            }
                        } else {
                            ai.antigem.ui.components.EngineWarmingUpView()
                        }
                    } else if (!conversationError.isNullOrBlank() && messages.isEmpty() && (isExistingConversation || currentConv != null) && !agyMissingHere) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center
                        ) {
                            Icon(
                                imageVector = Icons.Default.CloudOff,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(48.dp)
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            Text(
                                text = L.chat.screen.unableToLoadChat,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.semantics { heading() }
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            SelectionContainer {
                                Text(
                                    text = conversationError ?: L.chat.screen.failedToLoadConversationMessages,
                                    fontSize = 13.sp,
                                    color = MaterialTheme.colorScheme.error.copy(alpha = 0.9f),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.padding(horizontal = 16.dp)
                                )
                            }
                            Spacer(modifier = Modifier.height(16.dp))
                            Button(
                                onClick = {
                                    val convId = currentConv?.id
                                    if (!convId.isNullOrBlank()) {
                                        viewModel.selectConversation(convId)
                                    } else {
                                        viewModel.retryConnections()
                                    }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(L.common.retry, fontSize = 13.5.sp)
                            }
                        }
                    } else if (isExistingChat) {
                        // an empty area first: rows that come within 150 ms (most opens) never flash the skeleton
                        ai.antigem.ui.components.ConversationLoadingSkeleton(appearAfterMs = 150)
                    } else if (messages.isEmpty() && voiceCallItems.isEmpty()) {
                        BoxWithConstraints(
                            modifier = Modifier.fillMaxSize()
                        ) {
                            val minHeight = maxHeight
                            // the cards / greeting centered, the new chat's agent picker pinned at the bottom (the last
                            // slot, always there): it doesn't move when switching agents changes the card above
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .verticalScroll(emptyScrollState)
                                    .heightIn(min = minHeight)
                                    .padding(start = 24.dp, end = 24.dp, top = 24.dp, bottom = 12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = ai.antigem.ui.components.CenteredAbovePinnedLast
                            ) {
                                if (!isNetworkConnected) {
                                    ai.antigem.ui.components.NewChatOfflinePromptCard(
                                        modifier = Modifier.padding(bottom = 20.dp)
                                    )
                                }

                                if (isClaudeChat && claudeChatState != ai.antigem.data.agent.claude.ClaudeStatus.READY) {
                                    ai.antigem.ui.claude.ClaudeStatusPrompt(
                                        state = claudeChatState,
                                        error = claudeStatusError,
                                        onSignIn = { showClaudeLogin = true },
                                        onSetup = openClaudeSetup,
                                        onRestartServer = restartClaudeServer,
                                        onRetry = { viewModel.claudeAccount.refreshStatus() },
                                        onServerLogs = { showLocalServerOutputDialog = true },
                                        serverStarting = serverRestarting
                                    )
                                } else if (isOpenCodeChat && openCodeState != ai.antigem.data.agent.opencode.OpenCodeState.READY) {
                                    ai.antigem.ui.agents.AgentSetupPrompt(
                                        agent = ai.antigem.domain.model.AgentKind.OPENCODE,
                                        title = when (openCodeState) {
                                            ai.antigem.data.agent.opencode.OpenCodeState.CHECKING -> L.chat.screen.startingOpencode
                                            ai.antigem.data.agent.opencode.OpenCodeState.NOT_INSTALLED -> L.chat.screen.opencodeIsNotInstalled
                                            else -> L.chat.screen.opencodeIsUnavailable
                                        },
                                        message = if (openCodeState == ai.antigem.data.agent.opencode.OpenCodeState.CHECKING)
                                            L.chat.screen.waitingForTheServerToCome
                                        else openCodeEntry?.detail ?: openCodeState.label,
                                        statusColor = openCodeEntry?.color,
                                        actionLabel = openCodeEntry?.action?.label,
                                        onAction = { openCodeEntry?.action?.onClick?.invoke() },
                                        secondaryLabel = if (openCodeState == ai.antigem.data.agent.opencode.OpenCodeState.CHECKING) null else L.common.serverLogs,
                                        onSecondary = { showLocalServerOutputDialog = true }
                                    )
                                } else if (isCodexChat && codexState != ai.antigem.data.agent.codex.CodexState.READY) {
                                    ai.antigem.ui.agents.AgentSetupPrompt(
                                        agent = ai.antigem.domain.model.AgentKind.CODEX,
                                        title = when (codexState) {
                                            ai.antigem.data.agent.codex.CodexState.CHECKING -> L.chat.screen.startingCodex
                                            ai.antigem.data.agent.codex.CodexState.NOT_INSTALLED -> L.chat.screen.codexIsNotInstalled
                                            ai.antigem.data.agent.codex.CodexState.SIGNED_OUT -> L.chat.screen.signInToCodex
                                            else -> L.chat.screen.codexIsUnavailable
                                        },
                                        message = if (codexState == ai.antigem.data.agent.codex.CodexState.CHECKING)
                                            L.chat.screen.waitingForTheServerToCome
                                        else codexEntry?.detail ?: codexState.label,
                                        statusColor = codexEntry?.color,
                                        actionLabel = codexEntry?.action?.label,
                                        onAction = { codexEntry?.action?.onClick?.invoke() },
                                        secondaryLabel = if (codexState == ai.antigem.data.agent.codex.CodexState.CHECKING) null else L.common.serverLogs,
                                        onSecondary = { showLocalServerOutputDialog = true }
                                    )
                                } else if (ai.antigem.ui.dsh.isDshChatOnScreen() && ai.antigem.ui.dsh.dshStateOnScreen() != ai.antigem.data.agent.dsh.DshState.READY) {
                                    ai.antigem.ui.dsh.DshSetupPromptOnScreen(
                                        entry = agentEntries.firstOrNull { it.agent == ai.antigem.domain.model.AgentKind.DSH },
                                        onServerLogs = { showLocalServerOutputDialog = true }
                                    )
                                } else if (ai.antigem.ui.local.isLocalChatOnScreen() && ai.antigem.ui.local.localStateOnScreen() != ai.antigem.data.agent.local.LocalState.READY) {
                                    val localState = ai.antigem.ui.local.localStateOnScreen()
                                    ai.antigem.ui.agents.AgentSetupPrompt(
                                        agent = ai.antigem.domain.model.AgentKind.LOCAL,
                                        title = localState.label,
                                        message = when (localState) {
                                            ai.antigem.data.agent.local.LocalState.UNAVAILABLE -> L.chat.screen.onDeviceModelsRunInsideThis
                                            ai.antigem.data.agent.local.LocalState.NO_RUNTIME, ai.antigem.data.agent.local.LocalState.NO_MODEL -> L.chat.screen.downloadTheRuntimeAndAModel
                                            ai.antigem.data.agent.local.LocalState.OFFLINE -> L.chat.screen.theServerDidNotAnswerStart
                                            else -> L.chat.screen.checkingTheDownloadedModels
                                        },
                                        actionLabel = if (localState == ai.antigem.data.agent.local.LocalState.CHECKING) null else L.chat.screen.openOnDeviceSettings,
                                        onAction = { ai.antigem.ui.local.openLocalSettings() }
                                    )
                                } else if (isAgyChat && agyNotInstalled && !agyOnBox) {
                                    ai.antigem.ui.agents.AgentSetupPrompt(
                                        agent = ai.antigem.domain.model.AgentKind.AGY,
                                        title = L.chat.screen.antigravityIsNotInstalled,
                                        message = agyEntry?.detail ?: L.chat.screen.antigravityAgyIsNotInstalledYet,
                                        statusColor = agyEntry?.color,
                                        actionLabel = agyEntry?.action?.label,
                                        onAction = { agyEntry?.action?.onClick?.invoke() },
                                        secondaryLabel = L.common.serverLogs,
                                        onSecondary = { showLocalServerOutputDialog = true }
                                    )
                                } else if (agyOnBox && (remoteAgyState == ai.antigem.data.agent.agy.RemoteAgyState.OFFLINE ||
                                        remoteAgyState == ai.antigem.data.agent.agy.RemoteAgyState.ERROR ||
                                        remoteAgyState == ai.antigem.data.agent.agy.RemoteAgyState.NOT_INSTALLED)) {
                                    // the Box AGY is unreachable or missing: say so with its own retry,
                                    // never the phone hub's sign-in or install card
                                    ai.antigem.ui.agents.AgentSetupPrompt(
                                        agent = ai.antigem.domain.model.AgentKind.AGY,
                                        title = remoteAgyEntry?.label ?: L.agents.agentStatusUi.error,
                                        message = remoteAgyEntry?.detail ?: remoteAgyStatus?.error ?: L.chat.screen.waitingForTheServerToCome,
                                        statusColor = remoteAgyEntry?.color,
                                        actionLabel = remoteAgyEntry?.action?.label,
                                        onAction = { remoteAgyEntry?.action?.onClick?.invoke() ?: viewModel.remoteAgyBackend.retryConnections() },
                                        secondaryLabel = L.common.serverLogs,
                                        onSecondary = { showLocalServerOutputDialog = true }
                                    )
                                } else when (if (isClaudeChat || isOpenCodeChat || isCodexChat || ai.antigem.ui.local.isLocalChatOnScreen() || ai.antigem.ui.dsh.isDshChatOnScreen() || agyOnBox) null else systemConnectionState.status) {
                                    ai.antigem.data.remote.SystemStatus.CHECKING_AUTH -> {
                                        ai.antigem.ui.components.NewChatCheckingAuthPromptCard()
                                    }
                                    ai.antigem.data.remote.SystemStatus.UNAUTHENTICATED -> {
                                        if (isNetworkConnected) {
                                            ai.antigem.ui.components.NewChatSignInPromptCard(
                                                onSignInClick = { viewModel.loginToAgyHub(force = true) }
                                            )
                                        }
                                    }
                                    else -> {
                                        Text(
                                            text = L.chat.screen.howCanIHelpYouToday,
                                            fontSize = 22.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onSurface,
                                            textAlign = TextAlign.Center,
                                            modifier = Modifier.semantics { heading() }
                                        )
                                        Spacer(modifier = Modifier.height(8.dp))
                                        Text(
                                            text = L.chat.screen.askAQuestionBrainstormIdeasOr,
                                            fontSize = 14.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f),
                                            textAlign = TextAlign.Center
                                        )
                                    }
                                }

                                // Fresh new chat: where the next chat runs (this phone or the remote host); picking a
                                // mode also filters the agent picker below to that mode's harnesses.
                                if (isFreshNewChat && isRemoteBoxConfigured) {
                                    NewChatHostSwitcher(
                                        cloudSelected = newChatBoxTarget,
                                        phoneEnabled = phoneAgents.isNotEmpty(),
                                        cloudEnabled = cloudAgents.isNotEmpty(),
                                        agent = currentConv?.agent ?: newChatAgent,
                                        onPhoneSelected = selectPhoneMode,
                                        onCloudSelected = selectCloudMode,
                                        modifier = Modifier.padding(top = 20.dp)
                                    )
                                }

                                // the last slot (CenteredAbovePinnedLast puts it at the bottom): the new chat's agent picker
                                Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                    if (isFreshNewChat) {
                                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                            ai.antigem.ui.components.AgentPicker(
                                                selected = currentConv?.agent ?: newChatAgent,
                                                onSelect = pickAgent,
                                                modifier = Modifier.padding(top = 16.dp),
                                                agents = newChatPickerAgents,
                                                statusColors = pickerStatusColors,
                                                statusLabels = pickerStatusLabels,
                                                stoppedAgents = stoppedAgents
                                            )
                                            // Teams: this empty chat can be a team member's new chat instead
                                            if (!isInFloatingWindow) ai.antigem.ui.teams.TeamMemberPickerRow(viewModel, Modifier.padding(top = 12.dp))
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        ChatFeedSection(
                            viewModel = viewModel,
                            context = context,
                            listState = listState,
                            feedItems = feedItems,
                            feedWindow = feedWindow,
                            latestRowMessages = latestRowMessages,
                            chatFontScale = chatFontScale,
                            inputState = inputState,
                            scrollAwayLatch = scrollAwayLatch,
                            currentConv = currentConv,
                            selectedModelId = selectedModelId,
                            summarizingModelName = summarizingModelName,
                            pendingQueuedUserMessage = pendingQueuedUserMessage,
                            messageCheckpoints = messageCheckpoints,
                            artifacts = artifacts,
                            showMessageStats = showMessageStats,
                            isDevModeEnabled = isDevModeEnabled,
                            isReadOnlyChat = isReadOnlyChat,
                            isAgyChat = isAgyChat,
                            isClaudeChat = isClaudeChat,
                            isOpenCodeChat = isOpenCodeChat,
                            isCodexChat = isCodexChat,
                            claudeCompacting = claudeCompacting,
                            agyCompacting = agyCompacting,
                            showWorkingRow = showWorkingRow,
                            openStepGroups = openStepGroups,
                            onShowArtifactsDrawerChange = { showArtifactsDrawer = it },
                            onOpenVoiceTranscriptChange = { openVoiceTranscript = it },
                            onPendingMessageActionChange = { pendingMessageAction = it },
                            onRestoreSheetForChange = { restoreSheetFor = it },
                            onShowRawPayloadDialogChange = { showRawPayloadDialog = it },
                            onCarryingFloatingDraftChange = { carryingFloatingDraft = it },
                            onUserSentMessage = { userSentMessageTrigger++ },
                        )
                    }

                    // Floating jump-to-newest button (instant), at the end just above the input while the list is not
                    // at its end: it never sits centered on the last line of text. It reads that flag itself, so only
                    // the button redraws when it flips, not this whole area
                    ChatJumpButton(
                        isAtBottom = { isAtBottom },
                        rowCount = feedItems.size,
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .padding(end = 14.dp, bottom = 12.dp),
                        onJump = {
                            scope.launch { scrollToBottom() }
                        }
                    )

                    // a long DeepSeek Harness chat: its earlier turns, read on a tap at the top (capture-free helper)

                    // The user's prompts: the list and the previous / next arrows, opened by the Prompts chip in the
                    // agent's chip row. Only listState and feedItems, already used here (this lambda is at its capture limit)
                    PromptNavigator(
                        listState = listState,
                        rows = feedItems,
                        arrowsModifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 12.dp)
                    )

                    }

                    // Floating Slash Commands & Skills Autocomplete Suggestions
                    val slashQuery = slashPicker.search?.trim()?.removePrefix("/") ?: slash?.query.orEmpty()
                    val slashAgent = when {
                        isCodexChat -> ai.antigem.domain.model.AgentKind.CODEX
                        isOpenCodeChat -> ai.antigem.domain.model.AgentKind.OPENCODE
                        isClaudeChat -> ai.antigem.domain.model.AgentKind.CLAUDE
                        ai.antigem.ui.local.isLocalChatOnScreen() -> ai.antigem.domain.model.AgentKind.LOCAL
                        ai.antigem.ui.dsh.dshChatOnScreenNow() -> ai.antigem.domain.model.AgentKind.DSH
                        else -> ai.antigem.domain.model.AgentKind.AGY
                    }

                    // opening the "/" menu reads the agent's skills again (at most every 10 s), so ones added meanwhile show
                    var lastSlashRefresh by remember { mutableStateOf(0L) }
                    LaunchedEffect(isSlashActive) {
                        if (!isSlashActive) return@LaunchedEffect
                        // ~/.antigem/commands: a command file written a second ago shows now, no restart
                        ai.antigem.data.remote.FileSlashCommands.init(context)
                        val now = System.currentTimeMillis()
                        if (now - lastSlashRefresh < 10_000) return@LaunchedEffect
                        lastSlashRefresh = now
                        when {
                            isClaudeChat -> viewModel.claudeBackend.refreshInfoForChat()
                            isCodexChat -> codexBackend.refreshSkills()
                            isOpenCodeChat -> openCodeBackend.refreshSlashCommands()
                            ai.antigem.ui.dsh.dshChatOnScreenNow() -> viewModel.dshBackend.refreshSkills()
                            systemConnectionState.isHubOnline -> ai.antigem.data.remote.SlashCommandsCache.refresh(agyHubUrl)
                        }
                    }

                    // custom commands join the normal list
                    val customCommands = ai.antigem.data.remote.CustomSlashCommands.commands.toList() +
                        ai.antigem.data.remote.FileSlashCommands.commands.toList()
                    val slashSuggestions = remember(slashQuery, effectiveSlashCommands, isSlashActive, customCommands, slashAgent) {
                        if (!isSlashActive) emptyList()
                        else {
                            val globals = ai.antigem.data.remote.PromptExpansion.baseSlashItems().map { SlashMenuEntry(it, null) }
                            val commands = effectiveSlashCommands.map { SlashMenuEntry(it, slashAgent) }
                            (globals + commands).mapNotNull { entry ->
                                val item = entry.item
                                val name = item.command.removePrefix("/")
                                val rank = when {
                                    slashQuery.isBlank() || name.equals(slashQuery, ignoreCase = true) -> 0
                                    name.startsWith(slashQuery, ignoreCase = true) -> 1
                                    name.contains(slashQuery, ignoreCase = true) || item.name.contains(slashQuery, ignoreCase = true) -> 2
                                    item.description.contains(slashQuery, ignoreCase = true) -> 3
                                    else -> return@mapNotNull null
                                }
                                rank to entry
                            }.sortedWith(compareBy({ it.first }, { it.second.item.command.lowercase() })).map { it.second }
                        }
                    }

                    // a Claude command that needs no argument runs on tap (when nothing else is typed and no turn runs);
                    // Antigravity's /compact and OpenCode's too (OpenCode's compact is not one of its session commands)
                    val slashRunsOnTap: (ai.antigem.data.remote.SlashCommandItem) -> Boolean = { item ->
                        (isClaudeChat || ((isCodexChat || ai.antigem.ui.dsh.dshChatOnScreenNow()) && item.type == "command") ||
                            (isAgyChat && item.type == "command" && item.name.equals(ai.antigem.data.remote.SlashCommandsCache.COMPACT, ignoreCase = true)) ||
                            (isOpenCodeChat && item.type == "command" && item.name.equals(ai.antigem.data.remote.SlashCommandsCache.COMPACT, ignoreCase = true))) &&
                            item.type != "app" && item.type != "plugin" && item.type != "custom" && item.argumentHint.isBlank() &&
                            !panelOpen && slash?.nothingBefore == true && !isActivelyRunning && attachments.isEmpty()
                    }
                    androidx.compose.animation.AnimatedVisibility(
                        visible = isSlashActive,
                        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 12.dp, vertical = 6.dp)
                    ) {
                        SlashCommandOverlay(
                            items = slashSuggestions,
                            agent = slashAgent,
                            query = slashQuery,
                            runsOnTap = slashRunsOnTap,
                            searchText = slashPicker.search,
                            onQueryChange = if (panelOpen) ({ value -> slashPicker.search = value }) else null,
                            onClose = if (panelOpen) ({ slashPicker.search = null }) else null,
                            onPick = { item ->
                                val before = if (panelOpen) inputState.text.toString()
                                    else inputState.text.substring(0, slash?.index ?: return@SlashCommandOverlay)
                                slashPicker.search = null
                                val appCmd = if (isClaudeChat && item.type == "app") viewModel.claudeBackend.appCommand(item.command) else null
                                val codexCmd = if (isCodexChat && item.type == "app") codexBackend.appCommand(item.command) else null
                                val agyContext = isAgyChat && item.type == "app" && item.name == ai.antigem.data.remote.SlashCommandsCache.APP_CONTEXT
                                val openCodeContext = isOpenCodeChat && item.type == "app" && item.name == ai.antigem.data.remote.SlashCommandsCache.APP_CONTEXT
                                when {
                                    item.type == "app" && ai.antigem.ui.dsh.dshChatOnScreenNow() -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        ai.antigem.ui.dsh.runDshAppCommand(item.command) { showModelSelector = true }
                                    }
                                    agyContext -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        showAgyContext = true
                                    }
                                    openCodeContext -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        showOpenCodeContext = true
                                    }
                                    isOpenCodeChat && item.type == "app" && item.name == "btw" -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        openCodeSideQuestion = ""
                                    }
                                    codexCmd != null -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        handleCodexCommand(codexCmd)
                                    }
                                    appCmd != null -> {
                                        inputState.setTextAndPlaceCursorAtEnd(before)
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                        handleClaudeCommand(appCmd)
                                    }
                                    slashRunsOnTap(item) -> {
                                        // e.g. /compact: Claude Code runs a command sent as a message
                                        viewModel.sendMessage(item.command)
                                        userSentMessageTrigger++
                                        clearDraftIfOwn()
                                        inputState.clearText()
                                        focusManager.clearFocus(force = true)
                                        keyboardController?.hide()
                                    }
                                    else -> {
                                        // "/plu:" and "/plu:<plugin>:" keep the picker open for the next level
                                        val prefix = if (before.isNotEmpty() && !before.last().isWhitespace()) "$before " else before
                                        val newText = if (item.command.endsWith(":")) "$prefix${item.command}" else "$prefix${item.command} "
                                        inputState.setTextAndPlaceCursorAtEnd(newText)
                                        if (panelOpen) {
                                            slashPicker.focusComposer()
                                            keyboardController?.show()
                                        }
                                    }
                                }
                            }
                        )
                    }

                    // Floating File Autocomplete Suggestions when user types @
                    val mention = mentionTrigger
                    val atIndex = mention?.index ?: -1
                    val atEnd = mention?.end ?: -1
                    val isAtMentioning = mention != null && !isSlashActive
                    val atQuery = mention?.query ?: ""

                    // Nothing is loaded before an @mention: the bridge searches the project's files and folders by name
                    // (by path when the text has a "/") once something is typed. A new keystroke (or removing the @,
                    // sending, leaving) cancels the running search.
                    val mentionProjectPath = activeChatProject?.path
                    LaunchedEffect(isAtMentioning, atQuery, mentionProjectPath) {
                        if (!isAtMentioning || atQuery.isBlank() || mentionProjectPath.isNullOrBlank()) {
                            fileSuggestions = emptyList()
                            return@LaunchedEffect
                        }
                        delay(250) // wait for a pause in typing
                        fileSuggestions = ai.antigem.data.files.FileExplorerApi.searchFileNames(mentionProjectPath, atQuery, filesOnly = false).distinctBy { it.path }
                    }

                    androidx.compose.animation.AnimatedVisibility(
                        visible = fileSuggestions.isNotEmpty(),
                        enter = fadeIn() + expandVertically(expandFrom = Alignment.Bottom),
                        exit = fadeOut() + shrinkVertically(shrinkTowards = Alignment.Bottom),
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Surface(
                            // TalkBack announces the list and how many it has (and again when that changes)
                            modifier = Modifier.fillMaxWidth().semantics { paneTitle = "${L.common.files}, ${fileSuggestions.size}" },
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                            shadowElevation = 8.dp,
                            tonalElevation = 6.dp
                        ) {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 220.dp)
                                    .padding(vertical = 4.dp)
                            ) {
                                items(fileSuggestions, key = { file -> file.path }) { file ->
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp) // touch target size for accessibility
                                            .clickable(role = Role.Button) {
                                                // replaces only the "@query" at the cursor: text after it stays. The path
                                                // is relative to the chat's project (the agent runs in it), not the whole
                                                // absolute one; one outside it (shouldn't happen) stays absolute.
                                                val root = mentionProjectPath?.trimEnd('/').orEmpty()
                                                val shown = if (root.isNotEmpty() && file.path.startsWith("$root/")) file.path.removePrefix("$root/") else file.path
                                                val inserted = "@$shown "
                                                inputState.edit {
                                                    if (atIndex in 0..atEnd && atEnd <= length) {
                                                        replace(atIndex, atEnd, inserted)
                                                        placeCursorBeforeCharAt(atIndex + inserted.length)
                                                    }
                                                }
                                            }
                                            .padding(horizontal = 12.dp, vertical = 8.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = if (file.isDir) Icons.Default.Folder else Icons.Default.Description,
                                            contentDescription = if (file.isDir) L.files.fileKinds.folder else null,
                                            tint = windowColors.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Text(
                                            text = file.name,
                                            fontSize = 13.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Spacer(modifier = Modifier.width(6.dp))
                                        Text(
                                            text = file.path,
                                            fontSize = 11.sp,
                                            color = Color.Gray,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Dynamic Bridge / Project / Model Initialization Banner
                AnimatedVisibility(
                    visible = isAgyChat && !bridgeStatusMessage.isNullOrBlank() && !inputExpanded,
                    enter = fadeIn() + expandVertically(),
                    exit = fadeOut() + shrinkVertically()
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 3.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.85f),
                        border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.35f))
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(13.dp),
                                strokeWidth = 2.dp,
                                color = windowColors.primary
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = bridgeStatusMessage ?: "",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                            )
                        }
                    }
                }

                // Disconnection / Reconnecting Inline Banner (Compact, non-intrusive with Reconnect action)
                AnimatedVisibility(
                    visible = isAgyChat && (isServerOnline == false || isReconnecting) && messages.isNotEmpty() && !inputExpanded,
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 3.dp),
                        shape = RoundedCornerShape(10.dp),
                        color = if (isReconnecting) MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.95f) else MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.88f),
                        border = BorderStroke(1.dp, if (isReconnecting) MaterialTheme.colorScheme.outline.copy(alpha = 0.2f) else MaterialTheme.colorScheme.error.copy(alpha = 0.25f))
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f, fill = false)
                            ) {
                                if (isReconnecting) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(12.dp),
                                        strokeWidth = 2.dp,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                } else {
                                    Box(
                                        modifier = Modifier
                                            .size(7.dp)
                                            .background(MaterialTheme.colorScheme.error, CircleShape)
                                    )
                                }
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = if (isReconnecting) L.chat.screen.connectingToAntigravity else L.chat.screen.antigravityDisconnected,
                                    style = MaterialTheme.typography.bodySmall,
                                    fontWeight = FontWeight.Medium,
                                    color = if (isReconnecting) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onErrorContainer,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                )
                            }
                            if (!isReconnecting) {
                                TextButton(
                                    onClick = { viewModel.retryConnections() },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Refresh,
                                        contentDescription = null,
                                        modifier = Modifier.size(13.dp),
                                        tint = MaterialTheme.colorScheme.error
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = L.common.reconnect,
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                // Agent prompts docked above the input (both agents): permission requests, then questions
                val dshPendingNow = viewModel.dshBackend.pendingApprovals.collectAsStateWithLifecycle().value
                val dshOnScreen = ai.antigem.ui.dsh.isDshChatOnScreen()
                val approvalItems = remember(pendingApprovals, claudePending, openCodePending, codexPending, isClaudeChat, isOpenCodeChat, isCodexChat, dshPendingNow, dshOnScreen) {
                    if (dshOnScreen) {
                        ai.antigem.ui.dsh.dshApprovalItems(dshPendingNow, viewModel.dshBackend, messages)
                    } else if (isCodexChat) {
                        ai.antigem.ui.codex.codexApprovalItems(codexPending, codexBackend, messages)
                    } else if (isOpenCodeChat) {
                        ai.antigem.ui.opencode.openCodeApprovalItems(openCodePending, openCodeBackend)
                    } else if (isClaudeChat) {
                        ai.antigem.ui.claude.claudeApprovalItems(claudePending, viewModel.claudeBackend)
                    } else {
                        ai.antigem.ui.agents.agyApprovalItems(
                            pendingApprovals,
                            onApprove = { toolCall, msgId, scope -> viewModel.approveAndExecuteTerminalTool(toolCall, msgId, scope) },
                            onReject = { toolCall, msgId, reason -> viewModel.rejectTerminalTool(toolCall, msgId, reason) }
                        )
                    }
                }
                // keep the last requests on screen while the panel animates away
                val lastApprovalItems = remember { arrayOf(emptyList<ai.antigem.ui.agents.ApprovalItem>()) }
                SideEffect { if (approvalItems.isNotEmpty()) lastApprovalItems[0] = approvalItems }
                AnimatedVisibility(
                    visible = approvalItems.isNotEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    ai.antigem.ui.agents.AgentApprovalPanel(
                        items = approvalItems.ifEmpty { lastApprovalItems[0] },
                        onAllowAll = if (dshOnScreen) {
                            { dshPendingNow.forEach { viewModel.dshBackend.approve(it.key) } }
                        } else if (isCodexChat) {
                            { codexPending.forEach { codexBackend.approve(it.key) } }
                        } else if (isOpenCodeChat) {
                            { openCodePending.forEach { openCodeBackend.replyPermission(it.id, "once") } }
                        } else if (isClaudeChat) {
                            { claudePending.filter { it.toolName != "ExitPlanMode" }.forEach { viewModel.claudeBackend.approveToolAlways(it.toolUseId, -1) } }
                        } else {
                            { viewModel.approveAllPendingTools(pendingApprovals) }
                        },
                        onDenyAll = if (dshOnScreen) {
                            { dshPendingNow.forEach { viewModel.dshBackend.deny(it.key) } }
                        } else if (isCodexChat) {
                            { codexPending.forEach { codexBackend.deny(it.key) } }
                        } else if (isOpenCodeChat) {
                            { openCodePending.forEach { openCodeBackend.replyPermission(it.id, "reject") } }
                        } else if (isClaudeChat) {
                            { claudePending.forEach { viewModel.claudeBackend.rejectToolById(it.toolUseId, null) } }
                        } else {
                            { viewModel.rejectAllPendingTools(pendingApprovals) }
                        }
                    )
                }

                val pendingQuestion = remember(messages, isClaudeChat, isOpenCodeChat, isCodexChat) {
                    ai.antigem.ui.agents.findPendingQuestion(
                        currentConv?.agent ?: ai.antigem.domain.model.AgentKind.AGY,
                        messages
                    )
                }
                if (talkBackOn) {
                    ChatTalkBackAnnouncer(
                        chatKey = currentConv?.id,
                        running = isActivelyRunning,
                        compacting = (isClaudeChat && claudeCompacting) || (isAgyChat && agyCompacting),
                        needsApproval = approvalItems.isNotEmpty(),
                        hasQuestion = pendingQuestion != null,
                        error = conversationError
                    )
                }
                AnimatedVisibility(
                    visible = pendingQuestion != null && approvalItems.isEmpty(),
                    enter = expandVertically() + fadeIn(),
                    exit = shrinkVertically() + fadeOut()
                ) {
                    pendingQuestion?.let { q ->
                        ai.antigem.ui.agents.AgentQuestionPanel(
                            question = q,
                            onSubmit = { responses, summary -> viewModel.submitUserChoices(q.toolCall, q.messageId, responses, summary) },
                            onSkip = { responses -> viewModel.skipUserChoices(q.toolCall, q.messageId, responses) },
                            onCancel = { viewModel.cancelUserChoices(q.toolCall, q.messageId) }
                        )
                    }
                }

                // the agents' strips make room while the text box is expanded
                if (!inputExpanded) {
                    if (session != null) ActiveWorkerStrip(viewModel)
                    // Claude Code chat: status notice (the empty chat shows the full prompt instead) and chat controls
                    if (isClaudeChat) {
                        androidx.compose.animation.AnimatedVisibility(
                            visible = claudeStartup != null,
                            enter = expandVertically() + fadeIn(),
                            exit = shrinkVertically() + fadeOut()
                        ) {
                            ai.antigem.ui.claude.ClaudeStartupNotice(claudeStartup ?: "")
                        }
                        if (messages.isNotEmpty() && !serverRestarting) {
                            ai.antigem.ui.claude.ClaudeStatusBanner(
                                state = claudeChatState,
                                onSignIn = { showClaudeLogin = true },
                                onSetup = openClaudeSetup,
                                onRestartServer = restartClaudeServer,
                                onRetry = { viewModel.claudeAccount.refreshStatus() }
                            )
                        }
                        if (!isReadOnlyChat) ai.antigem.ui.claude.ClaudeControlsStrip(
                            viewModel.claudeBackend, viewModel.claudePrefs,
                            subagents = chatSubagents,
                            // like a conversation:// link: Back returns to this chat
                            onOpenSubagent = { id -> fileLinkHandler.onOpenConversation(id) }
                        )
                    }
                    if (isOpenCodeChat && !(isManagedReadOnly && !isSubagentReadOnly)) {
                        ai.antigem.ui.opencode.OpenCodeControlsStrip(openCodeBackend)
                        val stagedUndo by openCodeBackend.stagedUndo.collectAsStateWithLifecycle()
                        if (!isActivelyRunning && currentConv?.id?.let(stagedUndo::containsKey) == true) {
                            TextButton(onClick = { openCodeBackend.redoUndo() }) { Text("Redo") }
                        }
                    }
                    if (isCodexChat && !(isManagedReadOnly && !isSubagentReadOnly)) {
                        ai.antigem.ui.codex.CodexControlsStrip(codexBackend)
                    }
                    if (ai.antigem.ui.local.isLocalChatOnScreen()) {
                        ai.antigem.ui.local.LocalControlsStripOnScreen()
                    }
                    if (ai.antigem.ui.dsh.isDshChatOnScreen()) {
                        ai.antigem.ui.dsh.DshControlsStripOnScreen()
                    }
                    // Antigravity chat: permission preset, thinking level, context window
                    if (isAgyChat && !isReadOnlyChat) {
                        AgyControlsStrip(
                            viewModel = viewModel,
                            isCloud = currentConv?.isCloud == true,
                            hubOnline = systemConnectionState.isHubOnline,
                            onOpenPermissionSettings = {
                                requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.COMMANDS
                                showSettingsDialog = true
                            },
                            onCompact = agyCompact
                        )
                    }

                    // a Teams member's chat: who it is (tap opens the member's page)
                    if (!isInFloatingWindow) {
                        ai.antigem.ui.teams.TeamMemberStrip(vm = viewModel, chatId = currentConv?.id)
                        ai.antigem.ui.teams.TeamChatMenuDialogs(viewModel)
                    }

                    // a minimized Antigravity voice call
                    ai.antigem.ui.voice.AgyVoiceCallPill(
                        agentWorking = isActivelyRunning && currentConv?.id == voiceCall.conversationId
                    )

                    // an Antigravity cloud chat: its project, web preview, run a command, the chat on the web
                    if (isAgyChat && currentConv?.isCloud == true) {
                        ai.antigem.ui.cloud.CloudChatStrip(
                            projectName = cloudProjects.firstOrNull { it.id == currentConv?.cloudProjectId }?.name,
                            onProject = { showCloudProjects = true },
                            onPreview = {
                                if (messages.isEmpty()) ai.antigem.ui.components.AppToastHelper.showToast(
                                    L.chat.screen.sendTheCloudAgentAMessage, ai.antigem.ui.components.ChatToastType.INFO
                                ) else showCloudPreview = true
                            },
                            onRunCommand = { showCloudRunCommand = true },
                            onDeployApp = { showCloudDeployApp = true }
                        )
                    }
                }

                // a subagent's chat can only be read: a note instead of the input
                if (isSubagentReadOnly) {
                    ai.antigem.ui.claude.ReadOnlySubagentNote(currentConv?.subagentTypeName)
                }

                // an orchestrator-managed chat: one compact line instead of the tall composer.
                // A native read-only chat (a subagent's transcript) cannot be unlocked, so it never gets the
                // viewer strip's Take over: its note above is the whole story.
                if (isManagedReadOnly && !isSubagentReadOnly) {
                    ReadOnlyViewerBar(
                        vm = viewModel,
                        chat = currentConv,
                        parentTitle = readOnlyParentTitle,
                        busy = isActivelyRunning,
                        onStop = { showStopConfirmDialog = true },
                        onTakeOver = { currentConv?.id?.let { ai.antigem.data.chat.ChatReadOnly.setReadOnly(it, false) } }
                    )
                }

                // Chat Input Bar with Bottom Model & Thinking Selector Pills (Claude Android Style)
                    ChatComposerBar(
                        viewModel = viewModel,
                        context = context,
                        focusManager = focusManager,
                        keyboardController = keyboardController,
                        inputState = inputState,
                        slashPicker = slashPicker,
                        chatInputFocusRequester = chatInputFocusRequester,
                        activeConversationKey = activeConversationKey,
                        attachments = attachments,
                        attachmentProgress = attachmentProgress,
                        isUploadingAttachment = isUploadingAttachment,
                        composerLocked = composerLocked,
                        isTranscribingAudio = isTranscribingAudio,
                        currentConv = currentConv,
                        newChatAgent = newChatAgent,
                        currentModel = currentModel,
                        currentQuota = currentQuota,
                        thinkingPref = thinkingPref,
                        enabledModels = enabledModels,
                        queuedMessages = queuedMessages,
                        artifacts = artifacts,
                        isActivelyRunning = isActivelyRunning,
                        isBackgroundActive = isBackgroundActive,
                        claudeBackend = claudeBackend,
                        codexBackend = codexBackend,
                        claudeState = claudeState,
                        claudeChatState = claudeChatState,
                        codexState = codexState,
                        openCodeState = openCodeState,
                        agyNotInstalled = agyNotInstalled,
                        systemConnectionState = systemConnectionState,
                        stoppedAgents = stoppedAgents,
                        voiceCall = voiceCall,
                        onStartVoiceCall = onStartVoiceCall,
                        clearDraftIfOwn = clearDraftIfOwn,
                        handleCodexCommand = handleCodexCommand,
                        handleClaudeCommand = handleClaudeCommand,
                        isAgyChat = isAgyChat,
                        isClaudeChat = isClaudeChat,
                        isCodexChat = isCodexChat,
                        isOpenCodeChat = isOpenCodeChat,
                        isDshChat = isDshChat,
                        isReadOnlyChat = isReadOnlyChat,
                        inputExpanded = inputExpanded,
                        onInputExpandedChange = { inputExpanded = it },
                        onOpenCodeSideQuestionChange = { openCodeSideQuestion = it },
                        onShowAgyContextChange = { showAgyContext = it },
                        onShowOpenCodeContextChange = { showOpenCodeContext = it },
                        onShowModelSelectorChange = { showModelSelector = it },
                        onShowThinkingSelectorChange = { showThinkingSelector = it },
                        onShowStopConfirmDialogChange = { showStopConfirmDialog = it },
                        onShowAttachmentSelectorChange = { showAttachmentSelector = it },
                        onShowArtifactsDrawerChange = { showArtifactsDrawer = it },
                        onUserSentMessage = { userSentMessageTrigger++ },
                    )
            }
        }
    }

    // the Core panel (right sidebar): its content composes only while it is open
    // The panel names the machine of every path (Phone or kirino-lab); each scope has its own opener, so a phone
    // path is never read on the box and the box's path never on the phone.
    ChatCorePanel(
        viewModel = viewModel,
        context = context,
        coreOpen = coreOpen,
        corePull = corePull,
        onCoreOpenChange = { coreOpen = it },
        agentEntries = agentEntries,
        conversations = conversations,
        currentConv = currentConv,
        activeChatProject = activeChatProject,
        corePhoneOpener = corePhoneOpener,
        coreLabOpener = coreLabOpener,
        focusedStatusAgent = focusedStatusAgent,
        onFocusedStatusAgentChange = { focusedStatusAgent = it },
        statusMenuOpen = statusMenuOpen,
        onStatusMenuOpenChange = { statusMenuOpen = it },
        onNavigateToFiles = onNavigateToFiles,
        onRequestedSettingsSectionChange = { requestedSettingsSection = it },
        onShowSettingsDialogChange = { showSettingsDialog = it },
        onShowLocalServerOutputDialogChange = { showLocalServerOutputDialog = it },
        conversationBackStack = conversationBackStack,
        onBeforeSwitchConversation = { latestSaveCurrentScroll() },
    )

    // Antigravity cloud agents: projects and connections, preview, run a command
    if (showCloudProjects || showCloudCreate) {
        ai.antigem.ui.cloud.CloudProjectsDialog(
            startWithCreate = showCloudCreate,
            onStartChatIn = { projectId ->
                latestSaveCurrentScroll()
                showCloudProjects = false
                showCloudCreate = false
                ai.antigem.data.agent.agy.AgyCloud.select(projectId)
                viewModel.startNewChat(ai.antigem.domain.model.AgentKind.AGY)
                viewModel.agyBackend.setNewChatCloudProject(projectId)
            },
            onDismiss = { showCloudProjects = false; showCloudCreate = false }
        )
    }
    if (showCloudPreview && currentConv?.isCloud == true) {
        val previewConvId = currentConv!!.id
        val previewPorts = remember(messages) { ai.antigem.ui.cloud.cloudPreviewPorts(messages) }
        // first: which port, and in the app or in the system browser
        ai.antigem.ui.cloud.CloudPreviewChooser(
            suggestedPorts = previewPorts,
            onOpenInApp = { port -> showCloudPreview = false; cloudPreviewInApp = previewConvId to port },
            onOpenInBrowser = { port ->
                showCloudPreview = false
                runCatching {
                    // served on this phone through the hub, so the system browser can show the VM's page
                    val url = ai.antigem.data.agent.agy.CloudPreviewServer.urlFor(previewConvId, port)
                    context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure {
                    ai.antigem.ui.components.AppToastHelper.showToast(L.chat.screen.couldntOpenTheBrowserMessage(it.message), ai.antigem.ui.components.ChatToastType.ERROR)
                }
            },
            onDismiss = { showCloudPreview = false }
        )
    }
    cloudPreviewInApp?.let { (convId, port) ->
        val previewPorts = remember(messages) { ai.antigem.ui.cloud.cloudPreviewPorts(messages) }
        ai.antigem.ui.cloud.CloudPreviewDialog(
            conversationId = convId,
            suggestedPorts = previewPorts,
            initialPort = port,
            onDismiss = { cloudPreviewInApp = null }
        )
    }
    if (showCloudDeployApp) {
        ai.antigem.ui.cloud.CloudDeployAppDialog(
            onSend = { prompt ->
                viewModel.sendMessage(prompt)
                userSentMessageTrigger++
            },
            onDismiss = { showCloudDeployApp = false }
        )
    }
    if (showCloudRunCommand) {
        ai.antigem.ui.cloud.CloudRunCommandDialog(
            onRun = { cmd ->
                viewModel.sendMessage(ai.antigem.ui.cloud.cloudRunCommandPrompt(cmd))
                userSentMessageTrigger++
            },
            onDismiss = { showCloudRunCommand = false }
        )
    }

    // the Antigravity voice call screen (Back minimizes it to the pill above the message box)
    ai.antigem.ui.voice.AgyVoiceCallScreen(
        agentWorking = isActivelyRunning && currentConv?.id == voiceCall.conversationId,
        onOpenAgySettings = {
            requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.AGY_CLI
            showSettingsDialog = true
        }
    )

    // Model Selector Bottom Sheet (Active Model at Top & Expandable Categories)
    if (isClaudeChat) ai.antigem.ui.claude.ClaudeProviderSwitchDialog(viewModel.claudeBackend)
    if (showModelSelector && isClaudeChat) {
        ai.antigem.ui.claude.ClaudeModelSheet(viewModel.claudeBackend, viewModel.claudeAccount) { showModelSelector = false }
    } else if (showModelSelector && isCodexChat) {
        ai.antigem.ui.codex.CodexModelSheet(
            codexBackend,
            onOpenSettings = { openCodexSettings = true; showSettingsDialog = true }
        ) { showModelSelector = false }
    } else if (showModelSelector && ai.antigem.ui.dsh.isDshChatOnScreen()) {
        ai.antigem.ui.dsh.DshModelSheetOnScreen { showModelSelector = false }
    } else if (showModelSelector && ai.antigem.ui.local.isLocalChatOnScreen()) {
        ai.antigem.ui.local.LocalModelSheet(
            viewModel.localBackend,
            onOpenSettings = { ai.antigem.ui.local.openLocalSettings() }
        ) { showModelSelector = false }
    } else if (showModelSelector && isOpenCodeChat) {
        ai.antigem.ui.opencode.OpenCodeModelSheet(
            openCodeBackend,
            beforeNewChat = viewModel::flushMemoryWait,
            onOpenSettings = { settingsPages.openCode = ai.antigem.ui.opencode.OpenCodeSettingsPage.PROVIDERS; showSettingsDialog = true }
        ) { showModelSelector = false }
    } else if (showModelSelector && agyOnBox) {
        AgyCloudModelSheet(
            models = remoteAgyModels,
            selectedModelId = remoteAgyModel,
            loading = remoteAgyModelsRefreshing || (!remoteAgyModelsLoaded && remoteAgyModelsError == null),
            loaded = remoteAgyModelsLoaded,
            error = remoteAgyModelsError,
            usage = remoteAgyUsage,
            usageLoading = remoteAgyUsageRefreshing,
            usageLoaded = remoteAgyUsageLoaded,
            usageError = remoteAgyUsageError,
            onRefresh = {
                scope.launch {
                    viewModel.remoteAgyBackend.refreshModels()
                    viewModel.remoteAgyBackend.refreshUsage(force = true)
                }
            },
            onRefreshUsage = { scope.launch { viewModel.remoteAgyBackend.refreshUsage(force = true) } },
            onSelectModel = { modelId ->
                viewModel.remoteAgyBackend.selectModel(modelId)
                showModelSelector = false
            },
            onDismiss = { showModelSelector = false }
        )
    } else if (showModelSelector) {
        ModelSelectorBottomSheet(
            selectedModelId = selectedModelId,
            availableModels = enabledModels,
            quotas = quotas,
            quotaSummary = quotaSummary,
            isRefreshing = isRefreshingModels,
            onRefresh = { viewModel.refreshQuotas(force = true, showToastFeedback = true) },
            onSelectModel = { modelId -> viewModel.selectModel(modelId) },
            onDismiss = { showModelSelector = false }
        )
    }

    // Thinking Selector Bottom Sheet
    if (showThinkingSelector) {
        ThinkingSelectorBottomSheet(
            currentPreference = thinkingPref,
            onPreferenceSelected = { pref -> viewModel.setThinkingPreference(pref) },
            onDismiss = { showThinkingSelector = false }
        )
    }

    val studioWorkerSession = if (showSettingsDialog) remember(session) { session?.readOnly() } else null
    CompositionLocalProvider(LocalStudioWorkerSession provides studioWorkerSession) {
        ChatSettingsSurface(
            vm = viewModel,
            visible = showSettingsDialog,
            initialSection = requestedSettingsSection
                ?: if (openOpenCodeSettings) ai.antigem.ui.settings.SettingsSection.OPENCODE
                else if (openCodexSettings) ai.antigem.ui.settings.SettingsSection.CODEX else null,
            agyStatus = agyEntry,
            claudeSettingsDeps = claudeSettingsDeps,
            settingsPages = settingsPages,
            onDismiss = { showSettingsDialog = false },
            onOpenTerminal = onNavigateToTerminal,
            onInstallLocalTools = { showLocalToolsInstallDialog = true },
            onOpenNetworkInspector = { showNetworkInspectorDialog = true }
        )
    }

    if (showClaudeLogin) {
        ai.antigem.ui.claude.ClaudeLoginDialog(viewModel.claudeAccount) { showClaudeLogin = false }
    }

    // (the first-launch agent choice, Terminal icon and Gemmy questions are steps of the setup now, see OnboardingHost)
    if (isApplyingAgents) {
        ai.antigem.ui.agents.AgentsApplyingDialog()
    }
    if (showClaudeUsage) {
        ai.antigem.ui.claude.ClaudeUsageDialog(viewModel.claudeAccount, viewModel.claudeBackend) { showClaudeUsage = false }
    }
    if (showAgyContext) {
        val window = rememberAgyContext(viewModel)
        val usage = window.live
        val limit = if (agyOnBox) usage?.max_context_tokens ?: 0 else currentModel.contextLimit
        AgyContextDialog(usage, limit, agyCompact, window.restored) { showAgyContext = false }
    }
    if (showOpenCodeContext) {
        ai.antigem.ui.opencode.OpenCodeContextDialog(openCodeBackend) { showOpenCodeContext = false }
    }
    openCodeSideQuestion?.let { question ->
        ai.antigem.ui.opencode.OpenCodeSideQuestionDialog(openCodeBackend, question) {
            openCodeSideQuestion = null
        }
    }
    if (showClaudeContext) {
        ai.antigem.ui.claude.ClaudeContextDialog(viewModel.claudeBackend) { showClaudeContext = false }
    }

    if (showAccountsDialog) {
        ai.antigem.ui.agents.AccountsDialog(
            agy = agyEntry,
            claude = claudeEntry,
            agyAuth = agyAuthInfo,
            claudeStatus = claudeStatus,
            onAgySignOut = { viewModel.logoutFromAgyHub() },
            onAgyCancelSignIn = { viewModel.cancelAgyLogin() },
            onAgySettings = {
                scope.launch { drawerState.close() }
                requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.ANTIGRAVITY
                showSettingsDialog = true
            },
            onClaudeSignOut = { viewModel.claudeAccount.logout() },
            onClaudeSettings = {
                scope.launch { drawerState.close() }
                requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.CLAUDE
                showSettingsDialog = true
            },
            onDismiss = { showAccountsDialog = false },
            openCode = openCodeEntry,
            openCodeFacts = listOfNotNull(
                openCodeStatus?.version?.let { "CLI $it" }
            ),
            onOpenCodeSettings = {
                scope.launch { drawerState.close() }
                openOpenCodeSettings = true
                showSettingsDialog = true
            },
            codex = codexEntry,
            codexEmail = codexAccount?.email,
            codexFacts = listOfNotNull(
                codexAccount?.plan?.replaceFirstChar { it.uppercase() }?.let { "$it plan" },
                codexStatus?.version?.let { "CLI $it" }
            ),
            onCodexSignOut = { codexBackend.logout() },
            onCodexSettings = {
                scope.launch { drawerState.close() }
                openCodexSettings = true
                showSettingsDialog = true
            },
            dsh = agentEntries.firstOrNull { it.agent == ai.antigem.domain.model.AgentKind.DSH },
            dshFacts = listOfNotNull(
                viewModel.dshBackend.status.value?.version?.takeIf { it.isNotBlank() }?.let { "dsh $it" },
                viewModel.dshBackend.status.value?.route?.takeIf { it.isNotBlank() }
            ),
            onDshSettings = {
                scope.launch { drawerState.close() }
                ai.antigem.ui.dsh.openDshSettings()
            }
        )
    }



    // Project checkpoints: go back to before a message (files, chat, or both), with a preview
    restoreSheetFor?.let { (msg, cp) ->
        val path = ai.antigem.data.checkpoint.ProjectCheckpoints.pathOf(currentConv?.workspaceUri)
        if (path == null) {
            restoreSheetFor = null
        } else {
            ai.antigem.ui.checkpoint.CheckpointRestoreSheet(
                projectPath = path,
                checkpoint = cp,
                onDismiss = { restoreSheetFor = null },
                onRestoreChat = if (isReadOnlyChat) null else {
                    {
                        viewModel.revertAndEditLastUserMessage(msg) { restoredText ->
                            carryingFloatingDraft = false
                            inputState.setTextAndPlaceCursorAtEnd(restoredText)
                        }
                    }
                },
                agentBusy = isActivelyRunning,
                otherRunningChats = remember(path) { viewModel.runningChatsInProject(path) }
            )
        }
    }
    trackProjectAsk?.let { st ->
        ai.antigem.ui.checkpoint.TrackProjectDialog(st) { answer ->
            trackProjectAsk = null
            if (answer != null) scope.launch { ai.antigem.data.checkpoint.ProjectCheckpoints.setDecision(st.path, answer) }
        }
    }

    // Confirmation Dialog for Edit / Retry when deleting subsequent output
    pendingMessageAction?.let { action ->
        val openCodeUndo = isOpenCodeChat && action.type == MessageActionType.EDIT
        var undoFiles by remember(action.message.id) { mutableStateOf<List<String>?>(null) }
        var undoFileError by remember(action.message.id) { mutableStateOf(false) }
        var restoreOpenCodeFiles by remember(action.message.id) { mutableStateOf(false) }
        if (openCodeUndo) LaunchedEffect(action.message.id) {
            val lastUser = messages.lastOrNull { it.role == MessageRole.USER }?.id
            openCodeBackend.undoFiles(action.message.id, lastUser)
                .onSuccess { undoFiles = it }
                .onFailure { undoFileError = true }
        }
        AlertDialog(
            onDismissRequest = { pendingMessageAction = null },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surface,
            title = {
                Text(
                    text = if (action.type == MessageActionType.EDIT) L.chat.screen.editMessage else L.chat.screen.regenerateResponse,
                    fontWeight = FontWeight.Bold,
                    fontSize = 18.sp
                )
            },
            text = {
                Column {
                    Text(
                        text = when {
                            ai.antigem.ui.dsh.dshChatOnScreenNow() && action.type != MessageActionType.EDIT ->
                                L.chat.screen.theSameQuestionIsSentAgain
                            (isClaudeChat || isOpenCodeChat || isCodexChat) && action.type == MessageActionType.EDIT ->
                                L.chat.screen.thisChatGoesBackToRight
                            isClaudeChat || isOpenCodeChat || isCodexChat ->
                                L.chat.screen.thisChatGoesBackToRight2(if (isOpenCodeChat) "OpenCode" else if (isCodexChat) L.chat.screen.codex else L.chat.screen.claude)
                            action.type == MessageActionType.EDIT ->
                                L.chat.screen.editingThisMessageWillDeleteThe
                            else ->
                                L.chat.screen.retryingWillDeleteTheCurrentResponse
                        },
                        fontSize = 14.5.sp,
                        lineHeight = 21.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
                    )
                    if (openCodeUndo) {
                        val files = undoFiles
                        when {
                            undoFileError -> Text("Could not preview file changes. You can still undo the chat.")
                            files == null -> Text("Checking changed files…")
                            files.isNotEmpty() -> {
                                Text(files.take(5).joinToString("\n"), modifier = Modifier.padding(top = 8.dp))
                                if (files.size > 5) Text("And ${files.size - 5} more")
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    androidx.compose.material3.Checkbox(
                                        checked = restoreOpenCodeFiles,
                                        onCheckedChange = { restoreOpenCodeFiles = it }
                                    )
                                    Text("Restore these files too")
                                }
                            }
                        }
                    }
                    val cp = messageCheckpoints[action.message.id]
                    if (action.type == MessageActionType.EDIT && cp != null) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .padding(top = 12.dp)
                                .a11yMinTouchTarget(LocalTalkBackOn.current)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable(role = Role.Button) {
                                    restoreSheetFor = action.message to cp
                                    pendingMessageAction = null
                                }
                                .padding(horizontal = 6.dp, vertical = 6.dp)
                        ) {
                            Icon(androidx.compose.material.icons.Icons.Outlined.History, null, tint = windowColors.info, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(8.dp))
                            Text(L.chat.screen.putFilesBackTooUseThis, fontSize = 13.5.sp, color = windowColors.info)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val target = action.message
                        if (isOpenCodeChat && action.type == MessageActionType.EDIT) {
                            openCodeBackend.stageUndo(target.id, restoreOpenCodeFiles) { restoredText ->
                                // only once the backend has taken the edit back: a rejected edit leaves the box as it was
                                viewModel.restoreAttachmentsForEdit(target)
                                // the box gets what the user typed, not the hidden context sent with it
                                carryingFloatingDraft = false
                                inputState.setTextAndPlaceCursorAtEnd(viewModel.editableText(restoredText))
                            }
                        } else if ((isClaudeChat || isCodexChat) && action.type == MessageActionType.EDIT) {
                            viewModel.editClaudeMessage(target, restoreCode = false) { restoredText ->
                                carryingFloatingDraft = false
                                inputState.setTextAndPlaceCursorAtEnd(restoredText)
                            }
                        } else if (action.type == MessageActionType.EDIT) {
                            viewModel.revertAndEditLastUserMessage(target) { restoredText ->
                                carryingFloatingDraft = false
                                inputState.setTextAndPlaceCursorAtEnd(restoredText)
                            }
                        } else {
                            viewModel.retryMessage(target.id)
                            userSentMessageTrigger++
                        }
                        pendingMessageAction = null
                    }
                ) {
                    Text(
                        text = when {
                            openCodeUndo -> "Undo to here"
                            action.type == MessageActionType.EDIT && (isClaudeChat || isCodexChat) -> L.common.edit
                            action.type == MessageActionType.EDIT -> L.chat.screen.editDelete
                            else -> L.chat.screen.regenerate
                        },
                        color = windowColors.primary,
                        fontWeight = FontWeight.Bold
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingMessageAction = null }) {
                    Text(text = L.common.cancel, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
                }
            }
        )
    }

    // Confirmation Dialog before stopping active model generation
    if (showStopConfirmDialog) {
        StopGenerationDialog(
            onDismiss = { showStopConfirmDialog = false },
            onStop = { showStopConfirmDialog = false; viewModel.stopStreaming() }
        )
    }

    // Command Terminated Action Dialog (When user clicks Stop during command execution)
    terminatedToolDialogState?.let { (toolCall, msgId) ->
        TerminatedToolDialog(
            toolCall = toolCall,
            onDismiss = { viewModel.dismissTerminatedToolDialog() },
            onProceed = { feedback -> viewModel.proceedAfterTermination(toolCall, msgId, feedback) }
        )
    }




    // Termux Terminal Inspector Dialog
    if (showTerminalInspector) {
        TerminalInspectorDialog(
            authPreferences = viewModel.authPreferences,
            onDismiss = { showTerminalInspector = false }
        )
    }



    // Fully Working Local Terminal (Termux Shell with close button above)
    // the terminal drawer's gear: close the terminal, show Settings → Terminal
    val openTerminalSettingsFromTerminal: () -> Unit = {
        showLocalTerminalDialog = false
        requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.TERMINAL
        showSettingsDialog = true
    }
    if (showLocalTerminalDialog) {
        if (isInFloatingWindow) {
            Surface(
                modifier = Modifier
                    .fillMaxSize()
                    .zIndex(100f),
                color = MaterialTheme.colorScheme.background
            ) {
                LocalTerminalContent(
                    onClose = { showLocalTerminalDialog = false },
                    onOpenSettings = openTerminalSettingsFromTerminal
                )
            }
        } else {
            LocalTerminalDialog(
                onDismiss = { showLocalTerminalDialog = false },
                onOpenSettings = openTerminalSettingsFromTerminal
            )
        }
    }

    // Local Server Output & Logs Dialog
    if (showLocalServerOutputDialog) {
        ai.antigem.ui.components.LocalServerOutputDialog(
            onDismiss = { showLocalServerOutputDialog = false }
        )
    }

    // Local Tools Setup & Progress Dialog
    if (showLocalToolsInstallDialog) {
        LocalToolsInstallDialog(
            authPreferences = viewModel.authPreferences,
            onOpenTerminal = onNavigateToTerminal,
            onDismiss = { showLocalToolsInstallDialog = false }
        )
    }

    // Raw Request Payload Inspector Dialog (Developer Mode)
    if (showRawPayloadDialog != null) {
        RawPayloadDialog(
            payloadJson = showRawPayloadDialog!!,
            onDismiss = { showRawPayloadDialog = null }
        )
    }

    // Attachment Selector Bottom Sheet
    if (showAttachmentSelector) {
        AttachmentSelectorBottomSheet(
            onPickImage = {
                val pkg = ai.antigem.data.preferences.AttachmentPickerPrefs.photoPackage(context)
                val intent = ai.antigem.data.preferences.AttachmentPickerPrefs.intent(context, pkg, "image/*", true)
                if (intent != null) explicitPhotoLauncher.launch(intent) else photoPickerLauncher.launch("image/*")
            },
            onTakePhoto = onTakePhotoClick,
            onPickFile = {
                val pkg = ai.antigem.data.preferences.AttachmentPickerPrefs.filePackage(context)
                val intent = ai.antigem.data.preferences.AttachmentPickerPrefs.intent(context, pkg, "*/*", true)
                if (intent != null) explicitFileLauncher.launch(intent) else filePickerLauncher.launch("*/*")
            },
            onPickFromFiles = { showAttachFromFiles = true },
            onDismiss = { showAttachmentSelector = false }
        )
    }

    // Files on the agent's machine, attached by path (nothing is copied)
    if (showAttachFromFiles) {
        ai.antigem.ui.files.FileExplorerDialog(
            stateKey = "chat_attach",
            title = L.chat.screen.attachFiles,
            onPickFiles = { picked ->
                showAttachFromFiles = false
                viewModel.addExplorerFiles(picked)
            },
            pickFilesLabel = L.chat.screen.attach,
            showClipboard = false,
            onDismiss = { showAttachFromFiles = false }
        )
    }

    // Chat Telemetry & Tokens Dialog (Developer Mode)
    if (showChatTelemetryDialog) {
        ChatTelemetryDialog(
            conversation = currentConv,
            messages = messages,
            onDismiss = { showChatTelemetryDialog = false }
        )
    }

    // Markdown Document Fullscreen Viewer Modal (.md files)
    activeMarkdownDoc?.let { (docPath, docContent) ->
        MarkdownDocViewerModal(
            filePath = docPath,
            content = docContent,
            onDismiss = { activeMarkdownDoc = null },
            onOpenInIde = { path ->
                activeMarkdownDoc = null
                scope.launch {
                    val content = readMarkdownPreview(path) { docContent }
                    IdeDaemonManager.openOrSelectTab(path, File(path).name, content)
                    onNavigateToIde()
                }
            }
        )
    }

    // External / Shared Incoming Markdown Document Viewer
    incomingMarkdownPreview?.let { (docPath, docContent) ->
        MarkdownDocViewerModal(
            filePath = docPath,
            content = docContent,
            onDismiss = { viewModel.dismissIncomingMarkdownPreview() },
            onOpenInIde = { path ->
                viewModel.dismissIncomingMarkdownPreview()
                scope.launch {
                    val content = readMarkdownPreview(path) { docContent }
                    IdeDaemonManager.openOrSelectTab(path, File(path).name, content)
                    onNavigateToIde()
                }
            }
        )
    }

    // Shared Conversation Viewer Modal (.antigem / .jsonl shared chats)
    sharedConversationPreview?.let { previewData ->
        SharedChatViewerModal(
            data = previewData,
            onDismiss = { viewModel.dismissSharedConversation() }
        )
    }

    if (isSharedConversationLoading) {
        SharedChatLoadingDialog(
            onCancel = { viewModel.cancelSharedConversationLoading() }
        )
    }

    // "Open with" sheet, archive contents and progress for tapped file paths
    ai.antigem.ui.files.FileLinkOpenerHost(fileLinkOpener)
    // the Core panel's openers, one per machine (see openCorePath)
    ai.antigem.ui.files.FileLinkOpenerHost(corePhoneOpener)
    ai.antigem.ui.files.FileLinkOpenerHost(coreLabOpener)

    // File Details & Quick Action Dialog (Long press / metadata)
    activeFileDetailsPath?.let { path ->
        FileDetailsDialog(
            filePath = path,
            onDismiss = { activeFileDetailsPath = null },
            onOpenInIde = { filePath ->
                activeFileDetailsPath = null
                fileLinkOpener.open(filePath)
            },
            onOpenWith = { filePath ->
                activeFileDetailsPath = null
                fileLinkOpener.openWith(filePath)
            },
            onOpenMarkdownViewer = { filePath ->
                activeFileDetailsPath = null
                scope.launch {
                    val content = readMarkdownPreview(filePath) { IdeApiClient.readFile(filePath) ?: "" }
                    activeMarkdownDoc = filePath to content
                }
            }
        )
    }

    if (showProjectPickerDialog) {
        val currentConvPath = currentConv?.workspaceUri?.let { ai.antigem.data.remote.HostFileUri.toPath(it) }?.trimEnd('/') ?: ""
        val activeProj = if (currentConvPath.isNotBlank()) {
            usedProjects.find { ai.antigem.data.remote.HostFileUri.sameFolder(it.path, currentConvPath) }
                ?: ProjectItem(ai.antigem.data.remote.HostFileUri.name(currentConvPath), currentConvPath)
        } else null
        // Cloud mode highlights the picked remote folder (never the phone's active project): the selection
        // first, then this conversation's own remote folder when it already runs in one.
        val cloudActiveProj = (selectedCloudWorkspace?.takeIf { it.isNotBlank() }
            ?: currentConvPath.takeIf { it.startsWith("/data/workspace") })
            ?.let { ProjectItem(ai.antigem.data.remote.HostFileUri.name(it), it) }

        val cloudSelectedId by ai.antigem.data.agent.agy.AgyCloud.selectedProjectId.collectAsStateWithLifecycle()
        val cloudError by ai.antigem.data.agent.agy.AgyCloud.error.collectAsStateWithLifecycle()
        val chatCloudId = if (isAgyChat) currentConv?.cloudProjectId ?: cloudSelectedId else null
        val cloudPickerSection: (androidx.compose.foundation.lazy.LazyListScope.() -> Unit)? = if (!isAgyChat || !cloudEnabled) null else fun androidx.compose.foundation.lazy.LazyListScope.() {
            cloudProjectsSection(
                projects = cloudProjects,
                selectedId = chatCloudId,
                error = cloudError,
                onSelect = { id ->
                    viewModel.agyBackend.setNewChatCloudProject(id)
                    showProjectPickerDialog = false
                },
                onCreate = { showProjectPickerDialog = false; showCloudCreate = true },
                onManage = { showProjectPickerDialog = false; showCloudProjects = true }
            )
        }
        ProjectPickerDialog(
            projects = usedProjects,
            activeProject = if (chatCloudId != null) null else if (isCloudWorkspaceMode) cloudActiveProj else activeProj,
            onSelectProject = { proj ->
                if (isCloudWorkspaceMode) {
                    // a remote folder stays out of the phone's project prefs entirely
                    viewModel.selectCloudWorkspace(proj?.path)
                } else {
                    if (isAgyChat) viewModel.agyBackend.setNewChatCloudProject(null)
                    IdeDaemonManager.setActiveProject(proj)
                    viewModel.onProjectChanged(proj?.path ?: "")
                }
                showProjectPickerDialog = false
            },
            // Antigravity chats can also run in Google's cloud (Remote Agents) with a cloud project's repos
            cloudSection = cloudPickerSection,
            cloudSelected = chatCloudId != null,
            remoteBoxMode = isCloudWorkspaceMode,
            remoteWorkspaces = cloudWorkspaces,
            isLoadingRemoteWorkspaces = isLoadingCloudWorkspaces,
            onBrowseFolder = {
                showProjectPickerDialog = false
                pinPickedFolder = false
                showWorkspaceFolderBrowserDialog = true
            },
            onAddFolder = { root ->
                workspacePickerStartPath = root
                showProjectPickerDialog = false
                pinPickedFolder = true
                showWorkspaceFolderBrowserDialog = true
            },
            onCloneRepo = {
                showProjectPickerDialog = false
                showGitCloneDialog = true
            },
            onRefresh = {
                if (isCloudWorkspaceMode) {
                    viewModel.refreshCloudWorkspaces()
                } else {
                    scope.launch {
                        IdeDaemonManager.loadProjects(conversations)
                    }
                }
            },
            defaultProjectPath = defaultWorkspace?.path,
            initialFolderPath = workspacePickerStartPath,
            onSetDefaultProject = { proj ->
                IdeDaemonManager.setDefaultProject(proj)
                defaultWorkspace = proj
            },
            onHideProject = { proj ->
                scope.launch {
                    if (IdeDaemonManager.hideProject(proj)) {
                        android.widget.Toast.makeText(context, L.components.projectPickerBottom.removedFromTheList, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            },
            onDismiss = {
                showProjectPickerDialog = false
                workspacePickerStartPath = null
            }
        )
    }

    if (showGitCloneDialog) {
        ai.antigem.ui.components.GitCloneDialog(
            onCloned = { clonedProj ->
                showGitCloneDialog = false
                IdeDaemonManager.setActiveProject(clonedProj)
                viewModel.onProjectChanged(clonedProj.path)
            },
            onDismiss = { showGitCloneDialog = false }
        )
    }

    if (showWorkspaceFolderBrowserDialog) {
        ai.antigem.ui.files.FileExplorerDialog(
            stateKey = "chat_workspace",
            title = L.chat.screen.chooseTheChatsProjectFolder,
            confirmLabel = L.chat.screen.useThisFolder,
            onConfirmFolder = { folder ->
                showWorkspaceFolderBrowserDialog = false
                if (pinPickedFolder) {
                    val path = File(folder).absolutePath
                    ai.antigem.data.preferences.WorkspacePins.pin(context, path)
                    workspacePickerStartPath = path
                    showProjectPickerDialog = true
                } else {
                    val selectedProj = ProjectItem(File(folder).name.ifBlank { folder }, folder)
                    IdeDaemonManager.setActiveProject(selectedProj)
                    viewModel.onProjectChanged(selectedProj.path)
                }
            },
            onOpenedInIde = {
                showWorkspaceFolderBrowserDialog = false
                workspacePickerStartPath = null
                onNavigateToIde()
            },
            onProjectCreated = { created ->
                showWorkspaceFolderBrowserDialog = false
                if (pinPickedFolder) {
                    ai.antigem.data.preferences.WorkspacePins.pin(context, created.path)
                    workspacePickerStartPath = created.path
                    showProjectPickerDialog = true
                } else {
                    IdeDaemonManager.setActiveProject(created)
                    viewModel.onProjectChanged(created.path)
                }
            },
            onDismiss = {
                showWorkspaceFolderBrowserDialog = false
                if (pinPickedFolder) showProjectPickerDialog = true
            }
        )
    }

    // Artifacts: a bottom sheet (its own ModalBottomSheet handles scrim tap and Back press)
    ChatArtifactsSheet(
        showArtifactsDrawer = showArtifactsDrawer,
        onShowArtifactsDrawerChange = { showArtifactsDrawer = it },
        artifacts = artifacts,
        currentConv = currentConv,
        viewModel = viewModel,
    )

    // Bottom-Level Floating Toast Banner (Renders above all drawers, sidebar, dialogs, and scaffolds)
    AnimatedVisibility(
        visible = currentToast != null,
        enter = slideInVertically(initialOffsetY = { it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it }) + fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .zIndex(99999f)
    ) {
        currentToast?.let { toast ->
            ChatToastBanner(
                toast = toast,
                onDismiss = { currentToast = null },
                modifier = Modifier
                    .navigationBarsPadding()
                    .windowInsetsPadding(WindowInsets.imeAnimationTarget)
                    .padding(horizontal = 16.dp, vertical = 12.dp)
            )
        }
    }

    // Bottom-Level SnackbarHost (Renders above all drawers, sidebar, dialogs, and scaffolds with Open button)
    SnackbarHost(
        hostState = snackbarHostState,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .windowInsetsPadding(WindowInsets.imeAnimationTarget)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .zIndex(99999f)
    ) { data ->
        Snackbar(
            snackbarData = data,
            shape = RoundedCornerShape(12.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            contentColor = MaterialTheme.colorScheme.onSurface,
            actionColor = windowColors.primary,
            actionContentColor = windowColors.primary,
            dismissActionContentColor = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    // Network Inspector Dialog (DevTools from Settings)
    if (showNetworkInspectorDialog) {
        ai.antigem.ui.components.NetworkInspectorDialog(
            onDismiss = { showNetworkInspectorDialog = false }
        )
    }

    // Connect to PC: a PC in use that cannot be reached after the app opened asks what to do
    if (pcConnectEnabled) ai.antigem.ui.pc.PcUnreachablePrompt()

    // Connect to PC: the side bar's sheet (switch PC, add one, back to this phone)
    if (showPcSheet) {
        ai.antigem.ui.pc.PcQuickSheet(
            onDismiss = { showPcSheet = false },
            onManage = {
                showPcSheet = false
                requestedSettingsSection = ai.antigem.ui.settings.SettingsSection.CONNECT_PC
                showSettingsDialog = true
                scope.launch { drawerState.close() }
            }
        )
    }

    // Floating theme picker: above the sidebar and the chat, touches outside it still reach them
    if (showThemePanel) {
        ai.antigem.ui.settings.ThemeQuickPanel(
            themeMode = themeMode,
            onSetThemeMode = { viewModel.setThemeMode(it) },
            onClose = { showThemePanel = false },
            modifier = Modifier.align(Alignment.BottomCenter).zIndex(9999f)
        )
    }
    } // End of Box
    } // End of CompositionLocalProvider
} // End of fun ChatScreen

@Composable
fun ChatToastBanner(
    toast: ChatToast,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val bgColor = when (toast.type) {
        ChatToastType.SUCCESS -> windowColors.successContainer
        ChatToastType.ERROR -> windowColors.dangerContainer
        ChatToastType.INFO -> windowColors.card
    }
    val borderColor = when (toast.type) {
        ChatToastType.SUCCESS -> windowColors.success.copy(alpha = 0.7f)
        ChatToastType.ERROR -> windowColors.danger.copy(alpha = 0.7f)
        ChatToastType.INFO -> windowColors.primary.copy(alpha = 0.7f)
    }
    val iconColor = when (toast.type) {
        ChatToastType.SUCCESS -> windowColors.success
        ChatToastType.ERROR -> windowColors.danger
        ChatToastType.INFO -> windowColors.primary
    }
    val icon = when (toast.type) {
        ChatToastType.SUCCESS -> Icons.Outlined.CheckCircle
        ChatToastType.ERROR -> Icons.Outlined.ErrorOutline
        ChatToastType.INFO -> Icons.Outlined.Info
    }
    val textColor = windowColors.onBackground

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .shadow(elevation = 12.dp, shape = RoundedCornerShape(14.dp)),
        shape = RoundedCornerShape(14.dp),
        color = bgColor,
        border = BorderStroke(1.dp, borderColor)
    ) {
        Row(
            modifier = Modifier
                .padding(horizontal = 14.dp, vertical = 10.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconColor,
                modifier = Modifier.size(20.dp)
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = toast.message,
                color = textColor,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 18.sp,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
                maxLines = 3,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(modifier = Modifier.width(8.dp))
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(24.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = L.common.dismiss,
                    tint = textColor.copy(alpha = 0.6f),
                    modifier = Modifier.size(16.dp)
                )
            }
        }
    }
}

enum class MessageActionType { EDIT, RETRY }
data class PendingMessageAction(val type: MessageActionType, val message: ChatMessage)

// Keep agent page choices together so the chat content captures them as one value.
internal class ChatSettingsPages {
    var openCode by mutableStateOf<ai.antigem.ui.opencode.OpenCodeSettingsPage?>(null)
    var codex by mutableStateOf<ai.antigem.ui.codex.CodexSettingsPage?>(null)
    var claude by mutableStateOf<ai.antigem.ui.claude.ClaudeSettingsPage?>(null)
}

/** A `/command` being typed (no space after it yet): where its `/` is, the text after it, and whether only blanks precede it. */
private data class SlashTrigger(val index: Int, val query: String, val nothingBefore: Boolean)

private class SlashPickerState(input: TextFieldState, private val composer: androidx.compose.ui.focus.FocusRequester) {
    var search by mutableStateOf<String?>(null)
    fun focusComposer() {
        composer.requestFocus()
    }
    val typed by derivedStateOf {
        val text = input.text
        val index = text.lastIndexOf('/')
        val isCommand = index == 0 || (index > 0 && text[index - 1].isWhitespace())
        if (isCommand && text.subSequence(index + 1, text.length).none { it.isWhitespace() }) {
            SlashTrigger(index, text.subSequence(index + 1, text.length).toString(), text.subSequence(0, index).isBlank())
        } else null
    }
}

/** An `@file` mention being typed at the cursor (no space in it yet): where its `@` is, where it ends (the cursor) and
 * the text between. */
private data class MentionTrigger(val index: Int, val end: Int, val query: String)

/**
 * A file link from a chat as a full path: a relative one ([Foo.kt](src/Foo.kt), as VS Code chats write them) is a file
 * in the chat's project folder (on the phone, or on the PC / server the bridge runs on). A Windows one (`/c:/x` once
 * `file://` is cut off, or `c:\x`) becomes `c:/x`, which the bridge on Windows reads (`/c:/x` it takes as relative).
 */
internal fun decodeChatFilePath(raw: String): String {
    val path = if (raw.startsWith("file://", true)) raw.drop(7) else raw
    // Split literal fragments before decoding, so escaped and percent-encoded hashes survive.
    val escaped = Regex("""\\([ ()#\\])|#.*""").replace(path) { it.groupValues[1] }
    val safe = escaped.replace("+", "%2B").replace(Regex("%(?![0-9a-fA-F]{2})"), "%25")
    return java.net.URLDecoder.decode(safe, "UTF-8")
}

internal fun resolveChatFileLink(path: String, workspaceUri: String?): String {
    if (ai.antigem.data.remote.HostFileUri.isWindowsPath(path)) return ai.antigem.data.remote.HostFileUri.toPath(path)
    if (path.startsWith("/") || path.isBlank()) return path
    val base = workspaceUri?.let { ai.antigem.data.remote.HostFileUri.toPath(it) }?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return path
    // a Windows project: its drive (`c:`) stays in front, and a `\` in the link is a separator too
    val drive = base.takeIf { ai.antigem.data.remote.HostFileUri.isWindowsPath(it) }?.substringBefore('/')
    val parts = ArrayDeque((if (drive != null) base.removePrefix(drive) else base).split('/').filter { it.isNotEmpty() })
    for (seg in if (drive != null) path.split('/', '\\') else path.split('/')) {
        when (seg) {
            "", "." -> {}
            ".." -> if (parts.isNotEmpty()) parts.removeLast()
            else -> parts.addLast(seg)
        }
    }
    return (drive ?: "") + "/" + parts.joinToString("/")
}

/**
 * The chat's item keys → places, for its text selection: built on the first lookup after the feed changed (so only while
 * text is selected), not on every streamed word.
 */
private class FeedIndex {
    private var list: List<ChatFeedItem>? = null
    private var map: HashMap<String, Int> = HashMap()

    fun indexOf(items: List<ChatFeedItem>, key: String): Int {
        if (items !== list) {
            map = HashMap<String, Int>(items.size * 2).apply { items.forEachIndexed { i, item -> put(item.key, i) } }
            list = items
        }
        return map[key] ?: -1
    }
}

/**
 * An item's text as shown, for copying a selection over an item that was never on screen ([format]: Markdown inline
 * text → shown text). Tool cards, thinking and the rest give nothing (a selection in the reply skips them).
 */
private fun feedItemPlainText(item: ChatFeedItem, format: (String) -> String): String? = when (item) {
    is ChatFeedItem.User -> item.message.content.trim().takeIf { it.isNotEmpty() }
    is ChatFeedItem.StreamingMessage -> ai.antigem.ui.components.MemoryBlocks.strip(item.message.content).takeIf { it.isNotEmpty() }
    is ChatFeedItem.AssistantBlock -> item.block.feedPlainText(format)
    else -> null
}

/** The first and last text item of the reply (or the user message) at [index], for Select all; tool cards are skipped. */
private fun feedReplyBounds(feedItems: List<ChatFeedItem>, index: Int, key: String): Pair<String, String>? {
    val item = feedItems.getOrNull(index) ?: return null
    return when (item) {
        is ChatFeedItem.User, is ChatFeedItem.StreamingMessage -> key to key
        is ChatFeedItem.AssistantBlock -> {
            // a reply's rows are next to each other (its blocks, thinking and folded step pills): walk out from here
            val msgId = item.messageId
            fun sameReply(i: Int) = when (val f = feedItems.getOrNull(i)) {
                is ChatFeedItem.AssistantBlock -> f.messageId == msgId
                is ChatFeedItem.AssistantThinking -> f.messageId == msgId
                is ChatFeedItem.StepGroup -> f.steps.firstOrNull()?.messageId == msgId
                else -> false
            }
            var a = index
            while (sameReply(a - 1)) a--
            var b = index
            while (sameReply(b + 1)) b++
            val texts = (a..b).mapNotNull { i -> (feedItems[i] as? ChatFeedItem.AssistantBlock)?.takeIf { it.block.isFeedText } }
            if (texts.isEmpty()) key to key else texts.first().key to texts.last().key
        }
        else -> null
    }
}



/** Confirms stopping the running answer. */
@Composable
private fun StopGenerationDialog(onDismiss: () -> Unit, onStop: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Cancel,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = L.chat.screen.stopGeneration,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.5.sp
                )
            }
        },
        text = {
            Text(
                text = L.chat.screen.doYouWantToStopThe,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f)
            )
        },
        confirmButton = {
            Button(
                onClick = onStop,
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(
                    text = L.chat.screen.stopOutput,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onError
                )
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = L.common.cancel, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
            }
        }
    )
}

/** After Stop during a command: explain or give new instructions, then continue the turn. */
@Composable
private fun TerminatedToolDialog(
    toolCall: ai.antigem.domain.model.ToolCall,
    onDismiss: () -> Unit,
    onProceed: (String) -> Unit
) {
    val windowColors = LocalWindowColors.current
    var userFeedback by remember(toolCall.id) { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(16.dp),
        containerColor = MaterialTheme.colorScheme.surface,
        title = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Default.Cancel,
                    contentDescription = null,
                    tint = windowColors.danger,
                    modifier = Modifier.size(22.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = L.chat.screen.commandTerminated,
                    fontWeight = FontWeight.Bold,
                    fontSize = 17.sp
                )
            }
        },
        text = {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = L.chat.screen.youStoppedTheRunningCommand,
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = windowColors.terminalBg,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "$ ${toolCall.command}",
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.primary,
                        modifier = Modifier.padding(10.dp)
                    )
                }
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = L.chat.screen.explainWhyOrGiveNewInstructions,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(6.dp))
                OutlinedTextField(
                    value = userFeedback,
                    onValueChange = { userFeedback = it },
                    placeholder = { Text(L.chat.screen.eGItWasTakingToo, fontSize = 12.5.sp) },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 13.sp),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 3,
                    shape = RoundedCornerShape(8.dp)
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onProceed(userFeedback) },
                colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary),
                shape = RoundedCornerShape(8.dp)
            ) {
                Text(text = L.chat.screen.sendToAiProceed, fontWeight = FontWeight.Bold, fontSize = 12.5.sp)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = L.chat.screen.stopTurnHere, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), fontSize = 12.5.sp)
            }
        }
    )
}

/**
 * The model picker of an AGY chat on the Cloud host: the bridge's `/api/agy/models` catalog, never the phone
 * hub's. Its states are the honest ones of that call: loading, an empty catalog, and an unreachable bridge
 * (with the bridge's own message); refresh asks the bridge again.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AgyCloudModelSheet(
    models: List<AiModel>,
    selectedModelId: String,
    loading: Boolean,
    loaded: Boolean,
    error: String?,
    usage: ai.antigem.data.agent.agy.AgyRemoteUsage?,
    usageLoading: Boolean,
    usageLoaded: Boolean,
    usageError: String?,
    onRefresh: () -> Unit,
    onRefreshUsage: () -> Unit,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var expandedFamily by rememberSaveable { mutableStateOf<String?>(null) }
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) }
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            ai.antigem.ui.models.CompactModelPickerColumn(
                Modifier.fillMaxWidth()
                    .heightIn(max = (maxHeight - statusBarTop).coerceAtLeast(0.dp))
                    .padding(horizontal = 18.dp)
                    .padding(bottom = 16.dp)
                    .navigationBarsPadding()
            ) {
                ai.antigem.ui.agents.AgentSheetHeader(
                    ai.antigem.domain.model.AgentKind.AGY,
                    title = L.common.selectModel,
                    detail = when {
                        models.isNotEmpty() -> L.codex.providers.modelsCount(models.size)
                        error != null -> L.chat.screen.modelsUnavailable
                        loading -> L.chat.screen.loadingModels
                        loaded -> L.chat.screen.noModels
                        else -> L.chat.screen.loadingModels
                    },
                    refreshing = loading,
                    onRefresh = onRefresh
                )
                LazyColumn(Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    item(key = "usage") {
                        AgyCloudUsageSection(
                            usage = usage,
                            loading = usageLoading,
                            loaded = usageLoaded,
                            error = usageError,
                            onRefresh = onRefreshUsage
                        )
                    }
                    if (models.isNotEmpty()) {
                        item(key = "models_title") {
                            Text(
                                L.common.models,
                                modifier = Modifier.padding(top = 14.dp, bottom = 6.dp),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.Bold,
                                letterSpacing = 1.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                            )
                        }
                        if (error != null) {
                            item(key = "models_error") {
                                AgyCloudSheetNote(error, isError = true, onRetry = onRefresh)
                            }
                        }
                        val families = models.groupBy {
                            if (it.groupKey.isBlank() || it.levelKey.isBlank()) "model/${it.id}" else "family/${it.groupKey}"
                        }
                        items(families.keys.toList(), key = { "cloud/$it" }) { key ->
                            val variants = families.getValue(key)
                            val active = variants.firstOrNull { it.id == selectedModelId }
                            val efforts = variants.map { it.id }.takeIf { it.size > 1 }.orEmpty()
                            val effortNames = variants.associate { it.id to it.tier.orEmpty().ifBlank { it.levelKey } }
                            val profileState = ai.antigem.ui.models.rememberModelProfile(
                                ai.antigem.domain.model.AgentKind.AGY, "cloud/$key", efforts
                            )
                            val preferred = variants.firstOrNull { it.id == profileState.profile.effort }
                            val visible = if (preferred == null) variants else listOf(preferred)
                            visible.forEachIndexed { index, model ->
                                val selected = if (preferred == null) model.id == selectedModelId else active != null
                                val canExpand = active == null && index == 0 && efforts.isNotEmpty()
                                AgyCloudModelRow(
                                    model = model,
                                    selected = selected,
                                    expanded = expandedFamily == key,
                                    onToggleDefaults = if (canExpand) ({
                                        expandedFamily = if (expandedFamily == key) null else key
                                    }) else null,
                                    profileControl = if (efforts.isNotEmpty() && (selected || (canExpand && expandedFamily == key))) {
                                        {
                                            ai.antigem.ui.models.ModelDefaultsRow(
                                                state = profileState,
                                                modes = emptyList(),
                                                efforts = efforts,
                                                accent = ai.antigem.ui.models.agyBlue(),
                                                effortNames = effortNames
                                            )
                                        }
                                    } else null,
                                    onSelect = { onSelectModel(model.id) }
                                )
                            }
                        }
                    } else {
                        item(key = "models_state") {
                            Spacer(Modifier.height(14.dp))
                            when {
                                error != null -> AgyCloudSheetNote(error, isError = true, onRetry = onRefresh)
                                loading || !loaded -> AgyCloudSheetNote(L.chat.screen.loadingModels, showSpinner = true)
                                else -> AgyCloudSheetNote(L.models.modelSelectorBottom.noModelsLoaded2, onRetry = onRefresh)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AgyCloudUsageSection(
    usage: ai.antigem.data.agent.agy.AgyRemoteUsage?,
    loading: Boolean,
    loaded: Boolean,
    error: String?,
    onRefresh: () -> Unit
) {
    val accent = ai.antigem.ui.models.agyBlue()
    val muted = MaterialTheme.colorScheme.onSurface
    Column(Modifier.fillMaxWidth().padding(top = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.AccountCircle, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    L.common.account.uppercase(),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    color = muted.copy(alpha = 0.6f)
                )
                Text(
                    usage?.account?.takeIf { it.isNotBlank() } ?: when {
                        loading -> L.common.loading
                        error != null -> L.common.failed
                        !loaded -> L.common.loading
                        !usage?.groups.isNullOrEmpty() -> L.common.signedIn
                        else -> L.common.needsSignIn
                    },
                    fontSize = 12.5.sp,
                    color = if (usage?.account.isNullOrBlank() && error == null && !loading) muted.copy(alpha = 0.55f) else muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (loading) {
                CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            } else {
                IconButton(
                    onClick = onRefresh,
                    modifier = Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(34.dp)
                ) {
                    Icon(Icons.Outlined.Refresh, contentDescription = L.common.refresh, tint = accent, modifier = Modifier.size(18.dp))
                }
            }
        }
        val groups = usage?.groups.orEmpty()
        if (groups.isNotEmpty()) {
            groups.forEach { AgyCloudQuotaGroup(it) }
            if (error != null) {
                Spacer(Modifier.height(8.dp))
                AgyCloudSheetNote(error, isError = true, onRetry = onRefresh)
            }
        } else {
            Spacer(Modifier.height(8.dp))
            when {
                error != null -> AgyCloudSheetNote(error, isError = true, onRetry = onRefresh)
                loading || !loaded -> AgyCloudSheetNote(L.common.loading, showSpinner = true)
                else -> AgyCloudSheetNote(
                    if (usage?.account.isNullOrBlank()) L.common.needsSignIn else "No usage reported",
                    onRetry = onRefresh
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AgyCloudQuotaGroup(group: ai.antigem.data.agent.agy.AgyRemoteUsageGroup) {
    val windows = listOfNotNull(
        group.fiveHour?.toQuotaWindow("5h"),
        group.weekly?.toQuotaWindow("7d")
    )
    if (windows.isEmpty()) return
    val accent = ai.antigem.ui.models.agyBlue()
    Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(accent))
            Spacer(Modifier.width(8.dp))
            Text(
                group.title.ifBlank { L.common.models }.uppercase(),
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { heading() }
            )
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            windows.forEach { ai.antigem.ui.models.QuotaMeter(it) }
        }
    }
}

private fun ai.antigem.data.agent.agy.AgyRemoteUsageWindow.toQuotaWindow(label: String): ai.antigem.domain.model.QuotaWindowUi? {
    val pct = remainingPercent ?: return null
    return ai.antigem.domain.model.QuotaWindowUi(
        label = label,
        remaining = (pct / 100.0).toFloat().coerceIn(0f, 1f),
        resetIso = resetsAt?.takeIf { it.isNotBlank() }
    )
}

@Composable
private fun AgyCloudSheetNote(
    text: String,
    isError: Boolean = false,
    showSpinner: Boolean = false,
    onRetry: (() -> Unit)? = null
) {
    val windowColors = LocalWindowColors.current
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = windowColors.card,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(18.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            if (showSpinner) {
                CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.dp)
                Spacer(Modifier.height(10.dp))
            }
            Text(
                text,
                fontSize = 12.sp,
                textAlign = TextAlign.Center,
                color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
            )
            if (onRetry != null) {
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text(if (isError) L.common.retry else L.common.refresh) }
            }
        }
    }
}

@Composable
private fun AgyCloudModelRow(
    model: AiModel,
    selected: Boolean,
    expanded: Boolean,
    onToggleDefaults: (() -> Unit)?,
    profileControl: (@Composable () -> Unit)? = null,
    onSelect: () -> Unit
) {
    val accent = ai.antigem.ui.models.agyBlue()
    androidx.compose.material3.HorizontalDivider(color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f))
    Surface(
        onClick = onSelect,
        shape = RoundedCornerShape(10.dp),
        color = if (selected) accent.copy(alpha = 0.10f) else Color.Transparent,
        modifier = Modifier.fillMaxWidth().semantics { this.selected = selected }
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.Center
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(
                        model.displayName.ifBlank { model.id },
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (model.description.isNotBlank()) {
                        Text(
                            model.description,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (selected) {
                    Spacer(Modifier.width(8.dp))
                    Icon(Icons.Filled.Check, contentDescription = null, tint = accent, modifier = Modifier.size(18.dp))
                } else if (onToggleDefaults != null) {
                    ai.antigem.ui.models.AgyDefaultsToggle(
                        model.displayName.ifBlank { model.id }, expanded, onToggleDefaults
                    )
                }
            }
            if (profileControl != null) {
                Spacer(Modifier.height(7.dp))
                profileControl()
            }
        }
    }
}

@Composable
private fun HeaderAgentHealth(entries: List<ai.antigem.ui.agents.AgentStatusEntry>) {
    val colors = MaterialTheme.colorScheme
    val ready = entries.count { it.isReady && !it.pending }
    val (glyph, tint) = when {
        entries.isEmpty() || entries.all { it.pending } -> Icons.Outlined.MoreHoriz to colors.onSurfaceVariant
        ready == entries.size -> Icons.Outlined.CheckCircle to colors.primary
        ready > 0 || entries.any { it.running || it.pending } -> Icons.Outlined.ErrorOutline to colors.secondary
        else -> Icons.Outlined.RemoveCircleOutline to colors.error.copy(alpha = 0.82f)
    }
    // The enclosing button announces each agent's actual status.
    Icon(glyph, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
}

/** Chat title, workspace and agent controls, and the user's header shortcuts. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatTopBar(
    viewModel: ChatViewModel,
    nativeHeader: Boolean,
    context: android.content.Context,
    drawerState: androidx.compose.material3.DrawerState,
    scope: kotlinx.coroutines.CoroutineScope,
    listState: androidx.compose.foundation.lazy.LazyListState,
    messages: List<ai.antigem.domain.model.ChatMessage>,
    currentConv: ai.antigem.domain.model.Conversation?,
    conversations: List<ai.antigem.domain.model.Conversation>,
    jarvisConversations: List<ai.antigem.domain.model.Conversation>,
    newChatAgent: ai.antigem.domain.model.AgentKind,
    headerAgents: Collection<AgentKind>,
    onPickAgent: (AgentKind) -> Unit,
    cloudProjects: List<ai.antigem.data.agent.agy.AgyCloud.CloudProject>,
    isCloudWorkspaceMode: Boolean,
    selectedCloudWorkspace: String?,
    isLocalToolsInstalled: Boolean,
    systemConnectionState: ai.antigem.data.remote.SystemConnectionState,
    agentEntries: List<ai.antigem.ui.agents.AgentStatusEntry>,
    chatHeaderItems: List<String>,
    chatHeaderLabels: Map<String, String>,
    chatHeaderHidden: Boolean,
    chatDrawerActions: ai.antigem.ui.drawer.ClaudeDrawerActions,
    conversationBackStack: androidx.compose.runtime.snapshots.SnapshotStateList<String>,
    onBeforeSwitchConversation: () -> Unit,
    navigateBackConversation: () -> Unit,
    isInFloatingWindow: Boolean,
    isDevModeEnabled: Boolean,
    useSshTerminal: Boolean,
    isLocalToolsEnabled: Boolean,
    activeRemoteTarget: Boolean,
    inputExpanded: Boolean,
    showSettingsDialog: Boolean,
    statusMenuOpen: Boolean,
    onStatusMenuOpenChange: (Boolean) -> Unit,
    focusedStatusAgent: ai.antigem.domain.model.AgentKind?,
    onFocusedStatusAgentChange: (ai.antigem.domain.model.AgentKind?) -> Unit,
    coreOpen: Boolean,
    onCoreOpenChange: (Boolean) -> Unit,
    showProjectPickerDialog: Boolean,
    onShowProjectPickerDialogChange: (Boolean) -> Unit,
    showLocalServerOutputDialog: Boolean,
    onShowLocalServerOutputDialogChange: (Boolean) -> Unit,
    showChatTelemetryDialog: Boolean,
    onShowChatTelemetryDialogChange: (Boolean) -> Unit,
    showLocalToolsInstallDialog: Boolean,
    onShowLocalToolsInstallDialogChange: (Boolean) -> Unit,
    onNavigateToIde: () -> Unit,
    onNavigateToTerminal: () -> Unit,
    onNavigateToBrowser: () -> Unit,
    onNavigateToNotes: (() -> Unit)?,
    onNavigateToFiles: (() -> Unit)?,
    onMinimizeWindow: () -> Unit,
    onOpenFullScreen: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    // no bar while the text box is expanded: the box reaches the top of the screen
    if (inputExpanded) return
    // and none when Settings > Appearance > Chat Header Icons hides it, but keep the status bar inset
    if (chatHeaderHidden) {
        Spacer(Modifier.statusBarsPadding())
        return
    }
    ChatHeaderSurface(
        listState = listState,
        messages = messages,
        nativeHeader = nativeHeader,
        title = {
            val displayedChatTitle = chatHeaderTitle(currentConv, conversations)

            val isChatStarted = messages.isNotEmpty()
            val isCloudChat = ai.antigem.ui.dsh.isDshChatOnScreen() || activeRemoteTarget
            val titleAgent = currentConv?.agent ?: newChatAgent
            val displayedProjectName = chatProjectName(currentConv, isChatStarted, isCloudChat,
                isCloudWorkspaceMode, selectedCloudWorkspace, cloudProjects)
            val showAgentStatus = showHeaderStatus(context, isLocalToolsInstalled, systemConnectionState)

            val projectMaxWidth = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 380) 84.dp else 112.dp
            val statusDescription = if (showAgentStatus && agentEntries.isNotEmpty()) L.components.a11y.agentStatusValue(
                agentEntries.joinToString { "${it.agent.label()}: ${it.label}" }
            ) else ""
            val openStatus = {
                onFocusedStatusAgentChange(null)
                onStatusMenuOpenChange(true)
            }
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).padding(end = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                // long-press the title: this chat on the home screen (an icon, or a widget)
                var titleMenuOpen by remember { mutableStateOf(false) }
                // opening Core (header button or edge swipe) closes the title menu too
                LaunchedEffect(coreOpen) { if (coreOpen) titleMenuOpen = false }
                // same rule as the long-press below: TalkBack offers it as its long-press action
                val titleConv = currentConv
                val canPinTitle = titleConv != null && isChatStarted && !titleConv.readOnly && !isInFloatingWindow
                Column(Modifier.weight(1f)) {
                // the real title fades in when the chat gets one (instead of jumping from "New Chat")
                Crossfade(
                    targetState = displayedChatTitle,
                    animationSpec = tween(250),
                    label = "chat_title",
                    modifier = Modifier.pointerInput(currentConv?.id, isChatStarted) {
                        detectTapGestures(onLongPress = {
                            val conv = currentConv
                            if (conv != null && isChatStarted && !conv.readOnly && !isInFloatingWindow) titleMenuOpen = true
                        })
                    }.semantics(mergeDescendants = true) {
                        heading()
                        if (canPinTitle) onLongClick(label = L.common.addToHomeScreen) { titleMenuOpen = true; true }
                    }
                ) { chatTitle ->
                    Box(Modifier.fillMaxWidth().heightIn(min = if (nativeHeader) 20.dp else 48.dp), contentAlignment = Alignment.CenterStart) {
                        ChatTitleLabel(titleAgent, isCloudChat, chatTitle, nativeHeader)
                    }
                }
                DropdownMenu(expanded = titleMenuOpen, onDismissRequest = { titleMenuOpen = false }) {
                    DropdownMenuItem(
                        text = { Text(L.common.addToHomeScreen) },
                        leadingIcon = { Icon(Icons.Outlined.AppShortcut, null, modifier = Modifier.size(18.dp)) },
                        onClick = {
                            titleMenuOpen = false
                            currentConv?.let { ai.antigem.data.homescreen.HomeShortcuts.pinChat(context, it.id, it.agent, displayedChatTitle) }
                        }
                    )
                }
                if (nativeHeader) Box {
                    WorkspaceLine(
                        titleAgent, isCloudWorkspaceMode || isCloudChat || currentConv?.isCloud == true,
                        displayedProjectName, isChatStarted, statusDescription,
                        openStatus = if (showAgentStatus) openStatus else null,
                        choose = { onShowProjectPickerDialogChange(true) },
                        agents = headerAgents, pick = onPickAgent
                    )
                    ai.antigem.ui.agents.AgentStatusMenu(
                        entries = agentEntries,
                        expanded = statusMenuOpen,
                        onDismiss = { onStatusMenuOpenChange(false) },
                        onOpenServerLogs = { onShowLocalServerOutputDialogChange(true) },
                        onRestartServer = { ai.antigem.data.local.LocalServerManager.restartServer(context) },
                        onOpenCloudDesktop = {
                            runCatching {
                                context.startActivity(ai.antigem.ui.cloud.CloudDesktopActivity.intent(context))
                            }
                        },
                        viewModel = viewModel
                    )
                    focusedStatusAgent?.let { focused ->
                        val focusedEntry = agentEntries.firstOrNull { it.agent == focused }
                        DropdownMenu(
                            expanded = true,
                            onDismissRequest = { onFocusedStatusAgentChange(null) },
                            shape = RoundedCornerShape(16.dp),
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            if (focusedEntry != null) {
                                ai.antigem.ui.agents.AgentStatusRow(
                                    entry = focusedEntry,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    onActionDone = { onFocusedStatusAgentChange(null) },
                                    onStopRequest = {
                                        onFocusedStatusAgentChange(null)
                                        onStatusMenuOpenChange(true)
                                    }
                                )
                            }
                        }
                    }
                }
                }
                val talkBackOn = LocalTalkBackOn.current
                val actionSize = if (nativeHeader) 36.dp else 34.dp
                Spacer(modifier = Modifier.width(4.dp))
                Row(
                    modifier = Modifier.chatHeaderControls(nativeHeader),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                Box {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (!nativeHeader && !isChatStarted && showAgentStatus) {
                            HeaderButton(
                                onClick = openStatus,
                                modifier = Modifier.size(48.dp).semantics { contentDescription = statusDescription }
                            ) {
                                HeaderAgentHealth(agentEntries)
                            }
                        }
                        if (!nativeHeader) {
                            // The visible chip stays compact inside its own full-height target.
                            val hasStatus = isChatStarted && showAgentStatus
                            Box(
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, maxWidth = projectMaxWidth, minHeight = 48.dp)
                                    .then(when {
                                        !isChatStarted -> Modifier.headerPress(
                                            onClickLabel = L.chat.screen.chooseProject
                                        ) { onShowProjectPickerDialogChange(true) }
                                        hasStatus -> Modifier.headerPress(
                                            onClickLabel = L.components.a11y.agentsStatus,
                                            onClick = openStatus
                                        )
                                        else -> Modifier
                                    }),
                                contentAlignment = Alignment.Center
                            ) {
                                ChatProjectLabel(displayedProjectName, isChatStarted, hasStatus, statusDescription, agentEntries)
                            }
                        }
                    }
                    if (!nativeHeader) ai.antigem.ui.agents.AgentStatusMenu(
                        entries = agentEntries,
                        expanded = statusMenuOpen,
                        onDismiss = { onStatusMenuOpenChange(false) },
                        onOpenServerLogs = { onShowLocalServerOutputDialogChange(true) },
                        onRestartServer = { ai.antigem.data.local.LocalServerManager.restartServer(context) },
                        // the kirino-lab card's Desktop icon: Kirino's Cloud Desktop screen
                        onOpenCloudDesktop = {
                            runCatching {
                                context.startActivity(ai.antigem.ui.cloud.CloudDesktopActivity.intent(context))
                            }
                        },
                        viewModel = viewModel
                    )
                    // a harness tile names one agent: show that row, since the full menu has no
                    // focus parameter (its Phone | Cloud tab still follows the chat)
                    if (!nativeHeader) focusedStatusAgent?.let { focused ->
                        val focusedEntry = agentEntries.firstOrNull { it.agent == focused }
                        DropdownMenu(
                            expanded = true,
                            onDismissRequest = { onFocusedStatusAgentChange(null) },
                            shape = RoundedCornerShape(16.dp),
                            containerColor = MaterialTheme.colorScheme.surface
                        ) {
                            if (focusedEntry != null) {
                                ai.antigem.ui.agents.AgentStatusRow(
                                    entry = focusedEntry,
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                                    onActionDone = { onFocusedStatusAgentChange(null) },
                                    // stopping asks first in the full menu: hand it over
                                    onStopRequest = {
                                        onFocusedStatusAgentChange(null)
                                        onStatusMenuOpenChange(true)
                                    }
                                )
                            } else {
                                Text(
                                    text = "This harness is not enabled.",
                                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                                    fontSize = 12.5.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
                if (headerCoreVisible(chatHeaderItems, nativeHeader)) {
                    Box(
                        modifier = Modifier
                            .a11yMinTouchTarget(talkBackOn)
                            .size(actionSize)
                            .clip(CircleShape)
                            .headerPress {
                                onStatusMenuOpenChange(false)
                                onFocusedStatusAgentChange(null)
                                titleMenuOpen = false
                                onCoreOpenChange(true)
                                scope.launch { drawerState.close() }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Dashboard,
                            contentDescription = chatHeaderLabels["core"] ?: L.workspacePanel.core,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                // the floating window: one tap from any chat, hidden inside the window itself
                val floatingChatId = currentConv?.id
                val openGemini = headerCompanion()
                if (!isInFloatingWindow && !floatingChatId.isNullOrBlank()) {
                    Box(
                        modifier = Modifier
                            .a11yMinTouchTarget(talkBackOn)
                            .size(actionSize)
                            .clip(CircleShape)
                            .headerPress {
                                if (openGemini != null) openGemini()
                                else context.startActivity(FloatingChatActivity.intent(context, floatingChatId))
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = if (openGemini != null) Icons.Outlined.AutoAwesome else Icons.Outlined.PictureInPictureAlt,
                            contentDescription = if (openGemini != null) L.settings.mascot.openCompanion
                                else L.chat.screen.openInFloatingWindow,
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                            modifier = Modifier.size(19.dp)
                        )
                    }
                }
                // shortcut icons chosen in Settings > Appearance > Chat Header Icons (default: just New chat)
                val headerShortcuts = chatHeaderShortcuts(
                    chatHeaderItems, nativeHeader, onNavigateToNotes != null, onNavigateToFiles != null
                )
                val runsGoing by ai.antigem.data.run.RunManager.runs.collectAsStateWithLifecycle()
                val anyRunGoing = runsGoing.any { it.status == ai.antigem.data.run.RunStatus.RUNNING }
                // ⋮ (Chat menu): the open chat's sidebar actions; a new chat without a message has none, so it does nothing
                val headerMenuConv = currentConv
                    ?.takeIf { "more" in headerShortcuts && messages.isNotEmpty() && it.id.isNotBlank() }
                    ?.let { c -> conversations.firstOrNull { it.id == c.id } ?: jarvisConversations.firstOrNull { it.id == c.id } ?: c }
                    ?.takeIf { ai.antigem.ui.drawer.conversationHasActions(it) }
                var chatMenuOpen by remember(headerMenuConv?.id) { mutableStateOf(false) }
                // opening Core closes the ⋮ menu too (the drawer and Core exclude each other as well)
                LaunchedEffect(coreOpen) { if (coreOpen) chatMenuOpen = false }
                headerShortcuts.forEach { id ->
                    Box(
                        modifier = Modifier
                            .a11yMinTouchTarget(talkBackOn)
                            .size(actionSize)
                            .clip(CircleShape)
                            .headerPress(enabled = id != "more" || headerMenuConv != null) {
                                when (id) {
                                    "more" -> chatMenuOpen = true
                                    "newchat" -> {
                                        // same as the sidebar's New chat
                                        onBeforeSwitchConversation()
                                        conversationBackStack.clear()
                                        viewModel.startNewChat()
                                    }
                                    "ide" -> onNavigateToIde()
                                    "browser" -> onNavigateToBrowser()
                                    "notes" -> onNavigateToNotes?.invoke()
                                    "files" -> onNavigateToFiles?.invoke()
                                    "run" -> ai.antigem.data.run.RunPanel.show()
                                    "terminal" -> {
                                        // like the floating switcher: needs SSH, server mode or the local Linux tools
                                        val ready = useSshTerminal || AuthPreferences.currentRemoteMode ||
                                            (isLocalToolsInstalled && isLocalToolsEnabled)
                                        when {
                                            ready -> onNavigateToTerminal()
                                            isLocalToolsInstalled -> {
                                                viewModel.setLocalToolsEnabled(true)
                                                onNavigateToTerminal()
                                            }
                                            else -> onShowLocalToolsInstallDialogChange(true)
                                        }
                                    }
                                }
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        // a command running: a ring around the Run icon
                        if (id == "run" && anyRunGoing) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(30.dp).clearAndSetSemantics { },
                                strokeWidth = 2.dp,
                                color = windowColors.primary
                            )
                        }
                        Icon(
                            imageVector = chatShortcutIcon(id),
                            contentDescription = chatHeaderLabels[id] ?: when (id) {
                                "ide" -> L.chat.screen.openIde
                                "terminal" -> L.chat.screen.openTerminal
                                "browser" -> L.chat.screen.openBrowser
                                "notes" -> L.chat.screen.openNotes
                                "files" -> L.chat.screen.openFiles
                                "run" -> if (anyRunGoing) L.chat.screen.runACommandIsRunning else L.chat.screen.openRunPanel
                                "more" -> L.chat.screen.chatMenu
                                else -> L.chat.screen.newChat
                            },
                            tint = if (id == "run" && anyRunGoing) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f),
                            modifier = Modifier.size(19.dp)
                        )
                        // same actions as a long press on the chat in the sidebar, as a dropdown under the button
                        if (id == "more") ai.antigem.ui.drawer.ChatHeaderActionsMenu(
                            conv = headerMenuConv,
                            expanded = chatMenuOpen,
                            onDismiss = { chatMenuOpen = false },
                            claudeActions = chatDrawerActions,
                            onForkConversation = { forkId ->
                                onBeforeSwitchConversation()
                                conversationBackStack.clear()
                                viewModel.forkConversation(forkId)
                            },
                            onDeleteConversation = { deleteId ->
                                FeedWindow.forget(deleteId)
                                conversationBackStack.removeAll { it.equals(deleteId, ignoreCase = true) }
                                viewModel.deleteConversation(deleteId)
                            }
                        )
                    }
                }
                }
            }
        },
        navigationIcon = {
            if (conversationBackStack.isNotEmpty()) {
                Box(
                    modifier = Modifier
                        .a11yMinTouchTarget(LocalTalkBackOn.current)
                        .size(width = 36.dp, height = 44.dp)
                        .clip(CircleShape)
                        .headerPress(onClick = navigateBackConversation),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = L.common.back,
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(22.dp)
                    )
                }
            } else {
                // right after the first setup: a one-time tip on this button (see MenuTipAnchor)
                ai.antigem.ui.onboarding.MenuTipAnchor(enabled = !isInFloatingWindow && !showSettingsDialog, menuOpen = drawerState.isOpen) {
                    HeaderButton(onClick = {
                        ai.antigem.ui.onboarding.FirstSetup.dismissMenuTip()
                        scope.launch { drawerState.open() }
                    }) {
                        Icon(
                            imageVector = Icons.Default.Menu,
                            contentDescription = L.chat.screen.openDrawer,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }
        },
        actions = {
            // Browser, Terminal and the IDE are in the floating switcher (always on)
            if (isInFloatingWindow) {
                HeaderButton(onClick = onMinimizeWindow) {
                    Icon(
                        imageVector = Icons.Default.Remove,
                        contentDescription = L.chat.screen.minimizeToBubble,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f)
                    )
                }
                HeaderButton(onClick = onOpenFullScreen) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                        contentDescription = L.chat.screen.openFullScreen,
                        tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
                    )
                }
            }
            if (isDevModeEnabled) {
                HeaderButton(onClick = { onShowChatTelemetryDialogChange(true) }) {
                    Icon(
                        imageVector = Icons.Outlined.Analytics,
                        contentDescription = L.chat.screen.chatTelemetryTokens,
                        tint = windowColors.primary
                    )
                }
            }
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatHeaderSurface(
    listState: LazyListState,
    messages: List<ChatMessage>,
    nativeHeader: Boolean,
    title: @Composable () -> Unit,
    navigationIcon: @Composable () -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    val scrolledUnder by remember(listState) { derivedStateOf { listState.canScrollBackward } }
    val topBarLineAlpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (scrolledUnder && messages.isNotEmpty()) 1f else 0f,
        animationSpec = tween(180),
        label = "top_bar_line"
    )
    val topBarLineColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val headerStyle = LocalWindowTheme.current.appearance?.componentStyle("topBar")
    val chatMaterial = remember(headerStyle) { DrawerBackdrop.materialOf(headerStyle) }
    val headerTint = DrawerBackdrop.tintColorOf(headerStyle)
    val materialShape: Shape = chatMaterial.cornerDp?.let { DrawerBackdrop.headerShape(it) } ?: RectangleShape
    val hasBlur = (chatMaterial.blurDp ?: 0.dp) > 0.dp
    val materialBaseFill = if (!hasBlur && chatMaterial.opacity == null && hasThemeWallpaper()) Color.Transparent
        else MaterialTheme.colorScheme.background
    val materialBorderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.7f)
    val explicitHeaderBorder = DrawerBackdrop.hasExplicitBorder(headerStyle)
    val materialModifier = if (chatMaterial.customized) {
        Modifier.wallpaperBackdropMaterial(
            surface = SurfaceKind.CHAT,
            shape = materialShape,
            fill = materialBaseFill,
            opacity = chatMaterial.opacity,
            borderWidth = 0.dp,
            borderColor = materialBorderColor,
            blurDp = chatMaterial.blurDp
        )
    } else Modifier
    TopAppBar(
        // Allow both lines to grow with system text scaling, keeping the normal bar compact.
        expandedHeight = if (nativeHeader) with(LocalDensity.current) {
            maxOf(64.dp, maxOf(24.dp, 20.sp.toDp()) +
                maxOf(if (LocalTalkBackOn.current) 48.dp else 28.dp, 16.sp.toDp()) + 8.dp)
        } else 52.dp,
        modifier = Modifier
            .then(materialModifier)
            .appearanceTintBehind(headerTint, materialShape)
            .appearanceBorder(
                style = headerStyle,
                edge = AppearanceEdge.HEADER,
                shape = materialShape,
                fallbackColor = materialBorderColor,
                fallbackWidth = 0.dp
            )
            .drawWithContent {
                drawContent()
                if (!explicitHeaderBorder && topBarLineAlpha > 0f) {
                    drawLine(
                        color = topBarLineColor.copy(alpha = topBarLineColor.alpha * topBarLineAlpha),
                        start = androidx.compose.ui.geometry.Offset(0f, size.height - 0.5f),
                        end = androidx.compose.ui.geometry.Offset(size.width, size.height - 0.5f),
                        strokeWidth = 1f
                    )
                }
            },
        title = title,
        navigationIcon = navigationIcon,
        actions = actions,
        colors = TopAppBarDefaults.topAppBarColors(
            // see-through over the theme's wallpaper (TEST, see ThemeExtras); a custom material or tint paints its own layer
            containerColor = if (chatMaterial.customized || headerTint != null) Color.Transparent else ai.antigem.theme.chatPartBackground()
        )
    )
}

internal val LocalStudioReadOnly = androidx.compose.runtime.staticCompositionLocalOf { false }

@Composable
private fun chatVoiceItems(
    agyVoiceChats: Map<String, List<ai.antigem.data.voice.VoiceChatRecord>>,
    id: String?,
    isAgyChat: Boolean,
    voiceCall: ai.antigem.data.voice.AgyVoiceCall.State
): List<ChatFeedItem.VoiceCall> = remember(agyVoiceChats, id, isAgyChat, voiceCall.active, voiceCall.conversationId, voiceCall.startedAtWall) {
    if (!isAgyChat || id == null) emptyList() else {
        val live = voiceCall.active && voiceCall.conversationId == id && voiceCall.startedAtWall > 0
        buildList {
            agyVoiceChats[id].orEmpty().forEach { r ->
                val start = r.startedAtMs ?: return@forEach
                // the call going on now is shown live, not from an unfinished saved copy
                if (live && r.stoppedAtMs == null) return@forEach
                add(ChatFeedItem.VoiceCall("${id}_$start", start, r.durationMs, live = false, record = r))
            }
            if (live) add(ChatFeedItem.VoiceCall("${id}_live", voiceCall.startedAtWall, null, live = true, record = null))
        }.sortedBy { it.startedAt }
    }
}

@Composable
private fun chatHeaderTitle(
    currentConv: ai.antigem.domain.model.Conversation?,
    conversations: List<ai.antigem.domain.model.Conversation>
): String = remember(currentConv?.title, conversations, currentConv?.id) {
    val fromList = conversations.firstOrNull { it.id == currentConv?.id }
    val listTitle = fromList?.title?.takeIf {
        it.isNotBlank() && it != "New Chat" && it != "Conversation"
    }
    val activeTitle = currentConv?.title?.takeIf {
        it.isNotBlank() && it != "New Chat" && it != "Conversation"
    }
    listTitle ?: activeTitle ?: currentConv?.title?.takeIf { it.isNotBlank() } ?: L.chat.screen.antigravityChat
}

@Composable
private fun chatProjectName(
    currentConv: ai.antigem.domain.model.Conversation?,
    isChatStarted: Boolean,
    isCloudChat: Boolean,
    isCloudWorkspaceMode: Boolean,
    selectedCloudWorkspace: String?,
    cloudProjects: List<ai.antigem.data.agent.agy.AgyCloud.CloudProject>
): String = remember(currentConv?.workspaceUri, isChatStarted, currentConv?.isCloud, currentConv?.cloudProjectId, cloudProjects, isCloudChat, isCloudWorkspaceMode, selectedCloudWorkspace) {
    val convUri = currentConv?.workspaceUri
    if (currentConv?.isCloud == true) {
        // an Antigravity cloud chat: its cloud project
        "☁ " + (ai.antigem.data.agent.agy.AgyCloud.projectName(currentConv?.cloudProjectId) ?: L.chat.screen.cloud)
    } else if (!convUri.isNullOrBlank()) {
        val workspaceName = ai.antigem.data.remote.HostFileUri.name(convUri).ifBlank { L.common.workspace }
        // on a cloud chat the root projects folder is the remote workspace folder, not "projects"
        if (isCloudChat && ai.antigem.data.remote.HostFileUri.toPath(convUri).trimEnd('/').endsWith("/home/projects")) "workspace" else workspaceName
    } else if (isCloudWorkspaceMode && !selectedCloudWorkspace.isNullOrBlank()) {
        // fresh cloud chat with no folder of its own yet: the picked remote folder names the pill
        ai.antigem.data.remote.HostFileUri.name(selectedCloudWorkspace!!).ifBlank { L.common.workspace }
    } else {
        if (isChatStarted) L.chat.screen.outside else L.chat.screen.selectProject
    }
}

@Composable
private fun ChatTitleLabel(
    titleAgent: AgentKind,
    isCloudChat: Boolean,
    chatTitle: String,
    nativeHeader: Boolean
) {
    if (nativeHeader) {
        Text(
            chatTitle, fontSize = 15.5.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        AgentMark(titleAgent, size = 18.dp)
        if (isCloudChat) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                Icons.Filled.Cloud,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.5.dp)
            )
        }
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = chatTitle,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}

@Composable
private fun headerCoreVisible(items: List<String>, native: Boolean) = showCoreButton(
    items, native, ai.antigem.ui.drawer.panelOptions().coreZone == ai.antigem.ui.drawer.SwipeZone.Disabled,
    LocalTalkBackOn.current
)

@Composable
private fun WorkspaceRow(content: @Composable RowScope.(Boolean) -> Unit) {
    BoxWithConstraints {
        val compact = maxWidth < with(LocalDensity.current) { 248.sp.toDp() }
        Row(verticalAlignment = Alignment.CenterVertically) {
            content(compact)
        }
    }
}

@Composable
private fun WorkspaceLine(
    agent: AgentKind, remote: Boolean, project: String, started: Boolean,
    statusDescription: String,
    openStatus: (() -> Unit)? = null,
    choose: (() -> Unit)? = null,
    agents: Collection<AgentKind> = emptyList(),
    pick: ((AgentKind) -> Unit)? = null
) {
    val tint = MaterialTheme.colorScheme.onSurfaceVariant
    val target = if (remote) L.chat.remoteTarget.cloud else L.chat.remoteTarget.phone
    var picking by remember(agent, started, agents) { mutableStateOf(false) }
    val switchable = !started && agents.size > 1 && pick != null
    val talkBackOn = LocalTalkBackOn.current
    // clickable expands touch bounds to the platform minimum without increasing line height.
    val segment = Modifier.heightIn(min = if (talkBackOn) 48.dp else 20.dp)
    val pillMinHeight = if (talkBackOn) 48.dp else 22.dp
    val pillShape = RoundedCornerShape(999.dp)
    val pillBg = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f)
    val pillBorder = BorderStroke(0.75.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.10f))
    val projectCap = if (androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 380) 84.dp else 112.dp
    val canChoose = !started && choose != null
    val agentName = agent.label()
    val center = Alignment.CenterVertically
    val gap = Arrangement.spacedBy(4.dp)
    val style = MaterialTheme.typography.labelSmall.copy(fontSize = 11.5.sp, lineHeight = 15.sp)
    val pillDescription = buildString {
        append(agentName)
        append(", ")
        append(target)
        if (statusDescription.isNotBlank()) {
            append(", ")
            append(statusDescription)
        }
    }
    WorkspaceRow { compact ->
        val innerSegment = if (compact) segment.widthIn(min = 36.dp) else segment
        // Unified harness · target pill on both empty and active chats: no middle chevron,
        // tapping anywhere opens the aligned AgentStatusMenu popup.
        if (true || !switchable) {
            Surface(
                shape = pillShape,
                color = pillBg,
                border = pillBorder,
                modifier = Modifier
                    .heightIn(min = pillMinHeight)
                    .clip(pillShape)
                    .then(
                        if (openStatus != null) Modifier.headerPress(
                            onClickLabel = L.components.a11y.agentsStatus,
                            onClick = openStatus
                        ) else Modifier
                    )
                    .clearAndSetSemantics { contentDescription = pillDescription }
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = center,
                    horizontalArrangement = gap
                ) {
                    AgentMark(agent, size = 13.dp)
                    if (!compact) {
                        Text(
                            agentName,
                            modifier = Modifier.widthIn(max = 112.dp),
                            color = tint,
                            style = style,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text("·", color = tint.copy(alpha = 0.65f), style = style)
                    }
                    if (remote || compact) {
                        Icon(
                            if (remote) Icons.Filled.Cloud else Icons.Outlined.Smartphone,
                            null,
                            Modifier.size(12.dp),
                            tint = tint
                        )
                    }
                    if (!compact) {
                        Text(target, color = tint, style = style, maxLines = 1)
                    }
                }
            }
        } else {
            Surface(
                shape = pillShape,
                color = pillBg,
                border = pillBorder,
                modifier = Modifier.heightIn(min = pillMinHeight)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp),
                    verticalAlignment = center,
                    horizontalArrangement = gap
                ) {
                    Box {
                        Row(
                            modifier = innerSegment
                                .headerPress(
                                    onClickLabel = L.agents.agyAccountsUi.switch,
                                    onClick = { picking = true }
                                )
                                .clearAndSetSemantics { contentDescription = agentName },
                            verticalAlignment = center,
                            horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                        ) {
                            AgentMark(agent, size = 13.dp)
                            if (!compact) {
                                Text(
                                    agentName,
                                    modifier = Modifier.widthIn(max = 112.dp),
                                    color = tint,
                                    style = style,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Icon(
                                Icons.Default.KeyboardArrowDown,
                                null,
                                Modifier.size(12.dp),
                                tint = tint.copy(alpha = 0.7f)
                            )
                        }
                        if (picking) DropdownMenu(true, { picking = false }) {
                            agents.forEach { option ->
                                DropdownMenuItem(
                                    text = { Text(option.label()) },
                                    leadingIcon = { AgentMark(option, size = 18.dp) },
                                    onClick = { picking = false; pick?.invoke(option) }
                                )
                            }
                        }
                    }
                    if (!compact) {
                        Text("·", Modifier.clearAndSetSemantics {}, color = tint.copy(alpha = 0.65f), style = style)
                    }
                    Row(
                        modifier = innerSegment
                            .then(
                                if (openStatus != null) Modifier.headerPress(
                                    onClickLabel = L.components.a11y.agentsStatus,
                                    onClick = openStatus
                                ) else Modifier
                            )
                            .clearAndSetSemantics {
                                contentDescription = if (statusDescription.isBlank()) target else "$target, $statusDescription"
                            },
                        verticalAlignment = center,
                        horizontalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterHorizontally)
                    ) {
                        if (remote || compact) {
                            Icon(
                                if (remote) Icons.Filled.Cloud else Icons.Outlined.Smartphone,
                                null,
                                Modifier.size(12.dp),
                                tint = tint
                            )
                        }
                        if (!compact) Text(target, color = tint, style = style, maxLines = 1)
                    }
                }
            }
        }
        Spacer(Modifier.width(if (compact) 4.dp else 6.dp))
        Row(
            segment.weight(1f, fill = false).then(if (canChoose) Modifier.headerPress(
                onClickLabel = L.chat.screen.chooseProject, onClick = choose!!
            ) else Modifier),
            verticalAlignment = center, horizontalArrangement = gap
        ) {
            if (!compact) Icon(Icons.Outlined.Folder, null, Modifier.size(13.dp), tint = tint)
            Text(project, Modifier.weight(1f, fill = false).widthIn(max = projectCap), color = tint, style = style,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (canChoose) Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(14.dp), tint = tint)
        }
    }
}

@Composable
private fun ChatProjectLabel(
    displayedProjectName: String,
    isChatStarted: Boolean,
    hasStatus: Boolean = false,
    statusDescription: String = "",
    agentEntries: List<ai.antigem.ui.agents.AgentStatusEntry> = emptyList()
) {
    Row(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .heightIn(min = 30.dp)
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (hasStatus) {
            Box(Modifier.semantics { contentDescription = statusDescription }) {
                HeaderAgentHealth(agentEntries)
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(
            text = displayedProjectName,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            color = if (isChatStarted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (!isChatStarted) {
            Icon(Icons.Default.KeyboardArrowDown, null, Modifier.size(16.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

private fun chatShortcutIcon(id: String) = when (id) {
    "more" -> Icons.Default.MoreVert
    "run" -> Icons.Outlined.PlayCircle
    "ide" -> Icons.Outlined.Code
    "terminal" -> Icons.Outlined.Terminal
    "browser" -> Icons.Outlined.Language
    "notes" -> Icons.Outlined.EditNote
    "files" -> Icons.Outlined.FolderOpen
    else -> Icons.Outlined.AddComment
}

@Composable
private fun rememberReadOnlyParentTitle(
    currentConv: ai.antigem.domain.model.Conversation?,
    conversations: List<ai.antigem.domain.model.Conversation>,
    jarvisConversations: List<ai.antigem.domain.model.Conversation>,
    summonedLinks: Map<String, String>
): String? = remember(currentConv?.id, currentConv?.parentConversationId, conversations, jarvisConversations, summonedLinks) {
    val known = conversations + jarvisConversations
    // Match the sidebar tree. Prefer a listed native parent, then the summon link.
    val native = currentConv?.parentConversationId?.takeIf { pid -> known.any { it.id == pid } }
    val parentId = native ?: currentConv?.id?.let { summonedLinks[it] }
    parentId?.let { pid -> known.firstOrNull { it.id == pid }?.title?.takeIf { it.isNotBlank() } }
}

// Reserve title space before measuring the shortcuts. Each header owns its scroll position.
@Composable
private fun Modifier.chatHeaderControls(nativeHeader: Boolean, interactive: Boolean = true): Modifier =
    layout { measurable, constraints ->
        val available = constraints.maxWidth
        val reserve = if (nativeHeader) minOf(160.dp.roundToPx(), available / 2)
            else minOf(96.dp.roundToPx(), available / 3)
        val controls = measurable.measure(constraints.copy(maxWidth = available - reserve))
        layout(controls.width, controls.height) { controls.placeRelative(0, 0) }
    }.horizontalScroll(rememberScrollState(), enabled = interactive)

@Composable
private fun headerCompanion(): (() -> Unit)? {
    val shortcut = ai.antigem.ui.drawer.panelOptions().companionShortcut
    return ai.antigem.companion.chat.LocalOpenCompanion.current?.takeIf { shortcut }
}

private fun showHeaderStatus(
    context: android.content.Context,
    installed: Boolean,
    connection: ai.antigem.data.remote.SystemConnectionState
) = installed || AuthPreferences.currentRemoteMode ||
    ai.antigem.data.local.LocalEnvironmentManager.isInstalled(context) ||
    connection.status != ai.antigem.data.remote.SystemStatus.OFFLINE

// Use production status calculations without binding any server, login or setup actions.
@Composable
private fun studioHeaderEntries(
    vm: ChatViewModel,
    agent: AgentKind?,
    remote: Boolean,
    connection: ai.antigem.data.remote.SystemConnectionState
): List<ai.antigem.ui.agents.AgentStatusEntry> {
    val enabled by vm.enabledAgents.collectAsStateWithLifecycle()
    val server by ai.antigem.data.local.LocalServerManager.status.collectAsStateWithLifecycle()
    val restarting = server is ai.antigem.data.local.LocalServerStatus.Starting ||
        server is ai.antigem.data.local.LocalServerStatus.Stopping
    val agy = if (AgentKind.AGY in enabled) {
        val cli by ai.antigem.data.remote.BridgeInfo.agyCli.collectAsStateWithLifecycle()
        val hub by vm.hubStatus.collectAsStateWithLifecycle()
        val stopped by ai.antigem.data.local.LocalServerManager.stoppedByUser.collectAsStateWithLifecycle()
        ai.antigem.ui.agents.agyStatusEntry(
            state = connection, authInfo = vm.agyAuthInfo.collectAsStateWithLifecycle().value,
            isAuthBusy = vm.isAuthBusy.collectAsStateWithLifecycle().value,
            // Entering Studio must not restart the chat screen's startup grace timer.
            inStartupGrace = false, serverRestarting = restarting,
            notInstalled = ai.antigem.ui.agents.agyNotInstalled(connection, cli),
            stoppedByUser = hub.stoppedByUser || (stopped && server !is ai.antigem.data.local.LocalServerStatus.Running),
            onSignIn = {}, onCheckAuth = {}, onRetry = {}, onRestartServer = {}
        )
    } else null
    val claude = if (AgentKind.CLAUDE in enabled) {
        ai.antigem.ui.agents.claudeStatusEntry(
            state = vm.claudeAccount.state.collectAsStateWithLifecycle().value,
            status = vm.claudeAccount.status.collectAsStateWithLifecycle().value,
            error = vm.claudeAccount.statusError.collectAsStateWithLifecycle().value,
            serverRestarting = restarting, onSignIn = {}, onSetup = {}, onRestartServer = {}, onRetry = {}
        )
    } else null
    val openCode = if (AgentKind.OPENCODE in enabled) {
        val backend = if (agent == AgentKind.OPENCODE && remote) vm.remoteOpenCodeBackend else vm.openCodeBackend
        ai.antigem.ui.agents.openCodeStatusEntry(
            state = backend.state.collectAsStateWithLifecycle().value,
            status = backend.status.collectAsStateWithLifecycle().value,
            serverRestarting = restarting, onSetup = {}, onRestartServer = {}, onRetry = {}
        )
    } else null
    val codex = if (AgentKind.CODEX in enabled) {
        val backend = if (agent == AgentKind.CODEX && remote) vm.remoteCodexBackend else vm.codexBackend
        ai.antigem.ui.agents.codexStatusEntry(
            state = backend.chatState.collectAsStateWithLifecycle().value,
            status = backend.status.collectAsStateWithLifecycle().value,
            account = backend.account.collectAsStateWithLifecycle().value,
            serverRestarting = restarting, onSetup = {}, onSignIn = {}, onRestartServer = {}, onRetry = {}
        )
    } else null
    val dsh = if (AgentKind.DSH in enabled) {
        ai.antigem.ui.agents.dshStatusEntry(
            state = vm.dshBackend.state.collectAsStateWithLifecycle().value,
            status = vm.dshBackend.status.collectAsStateWithLifecycle().value,
            serverRestarting = restarting, onSetup = {}, onRestartServer = {}, onRetry = {}
        )
    } else null
    return listOfNotNull(agy, claude, openCode, codex, dsh)
}

@Composable
private fun StudioHeader(vm: ChatViewModel, list: LazyListState, messages: List<ChatMessage>,
                         conversation: ai.antigem.domain.model.Conversation?, agent: AgentKind, remote: Boolean,
                         interactive: Boolean) {
    val conversations by vm.conversations.collectAsStateWithLifecycle()
    val items by vm.chatHeaderItems.collectAsStateWithLifecycle()
    val workspace by vm.selectedCloudWorkspace.collectAsStateWithLifecycle()
    val projects by ai.antigem.data.agent.agy.AgyCloud.projects.collectAsStateWithLifecycle()
    val cloud = agent == AgentKind.DSH || remote
    val fresh = conversation == null || conversation.title == "New Chat"
    val cloudWorkspace = cloud || (fresh &&
        vm.dshPrefs.newChatBoxTarget.collectAsStateWithLifecycle().value && vm.isRemoteBoxConfigured())
    val title = chatHeaderTitle(conversation, conversations)
    val project = chatProjectName(conversation, messages.isNotEmpty(), cloud, cloudWorkspace, workspace, projects)
    val installed by vm.isLocalToolsInstalled.collectAsStateWithLifecycle(initialValue = false)
    val connection by vm.systemConnectionState.collectAsStateWithLifecycle()
    val showStatus = showHeaderStatus(LocalContext.current, installed, connection)
    val entries = if (showStatus) studioHeaderEntries(vm, conversation?.agent, remote, connection) else emptyList()
    val companion = headerCompanion() != null
    ChatHeaderSurface(
        listState = list, messages = messages,
        nativeHeader = true,
        navigationIcon = {
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) {
                Icon(Icons.Default.Menu, null, tint = MaterialTheme.colorScheme.onSurface)
            }
        },
        title = {
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Box(Modifier.heightIn(min = 24.dp), contentAlignment = Alignment.CenterStart) {
                        ChatTitleLabel(agent, cloud, title, nativeHeader = true)
                    }
                    WorkspaceLine(agent, cloudWorkspace || conversation?.isCloud == true, project,
                        messages.isNotEmpty(), if (entries.isEmpty()) "" else L.components.a11y.agentStatusValue(
                            entries.joinToString { "${it.agent.label()}: ${it.label}" }))
                }
                Spacer(Modifier.width(6.dp))
                Row(Modifier.chatHeaderControls(true, interactive), verticalAlignment = Alignment.CenterVertically) {
                    if (headerCoreVisible(items, native = true)) StudioHeaderIcon(Icons.Outlined.Dashboard)
                    if (!conversation?.id.isNullOrBlank()) {
                        StudioHeaderIcon(if (companion) Icons.Outlined.AutoAwesome else Icons.Outlined.PictureInPictureAlt)
                    }
                    chatHeaderShortcuts(items, native = true).forEach { id ->
                        StudioHeaderIcon(chatShortcutIcon(id))
                    }
                }
            }
        },
        actions = {}
    )
}

@Composable
private fun StudioHeaderIcon(icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Spacer(Modifier.width(2.dp))
    Box(Modifier.a11yMinTouchTarget(LocalTalkBackOn.current).size(36.dp), contentAlignment = Alignment.Center) {
        Icon(icon, null, Modifier.size(19.dp), tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.8f))
    }
}

// Raw pointer deltas are negative on swipe up. A non-reversed LazyColumn advances on positive deltas.
internal fun Modifier.studioFeedScroll(list: LazyListState, interactive: Boolean) =
    scrollable(list, Orientation.Vertical, enabled = interactive, reverseDirection = true)
        .pointerInput(Unit) { detectTapGestures {} }

/** The visible chat without ChatScreen's lifecycle, navigation, history loads or send bindings.
 * Only the transparent scroll surface receives gestures. The feed has no mutation target. */
@Composable
internal fun StudioChatContent(vm: ChatViewModel, interactive: Boolean) {
    CompositionLocalProvider(
        LocalStudioReadOnly provides true,
        LocalWorkerSession provides null,
        LocalFileLinkHandler provides remember { FileLinkHandler() }
    ) {
        StudioChatPreview(vm, interactive)
    }
}

@Composable
private fun StudioChatPreview(vm: ChatViewModel, interactive: Boolean) {
    val conversation by vm.currentConversation.collectAsStateWithLifecycle()
    val messages by vm.messages.collectAsStateWithLifecycle()
    val modelId by vm.selectedModelId.collectAsStateWithLifecycle()
    val models by vm.availableModels.collectAsStateWithLifecycle()
    val quotas by vm.quotas.collectAsStateWithLifecycle()
    val thinking by vm.thinkingPreference.collectAsStateWithLifecycle()
    val running by vm.isCurrentChatActivelyRunning.collectAsStateWithLifecycle()
    val agent by vm.activeAgent.collectAsStateWithLifecycle()
    val hideHeader by vm.chatHeaderHidden.collectAsStateWithLifecycle()
    val grouped by vm.groupAgentSteps.collectAsStateWithLifecycle()
    val minimum by vm.groupStepsMin.collectAsStateWithLifecycle()
    val consecutive by vm.groupConsecutiveTools.collectAsStateWithLifecycle()
    val stats by vm.showMessageStats.collectAsStateWithLifecycle()
    val fontScale by vm.chatFontScale.collectAsStateWithLifecycle(initialValue = 1f)
    val remote by vm.activeRemoteTarget.collectAsStateWithLifecycle()
    val checkpoints by vm.messageCheckpoints.collectAsStateWithLifecycle()
    val artifacts by vm.artifacts.collectAsStateWithLifecycle()
    val pending by vm.pendingQueuedUserMessage.collectAsStateWithLifecycle()
    val agy = agent == AgentKind.AGY
    val voice = if (agy) ai.antigem.data.voice.AgyVoiceCall.state.collectAsStateWithLifecycle().value else null
    val calls = if (voice != null) {
        val history by ai.antigem.data.voice.AgyVoiceChats.chats.collectAsStateWithLifecycle()
        chatVoiceItems(history, conversation?.id, true, voice)
    } else emptyList()
    val codex = if (remote) vm.remoteCodexBackend else vm.codexBackend
    val openCode = if (remote) vm.remoteOpenCodeBackend else vm.openCodeBackend
    val waiting = when (agent) {
        AgentKind.CLAUDE -> vm.claudeBackend.pendingPermissions.collectAsStateWithLifecycle().value.isNotEmpty()
        AgentKind.CODEX -> codex.pendingApprovals.collectAsStateWithLifecycle().value.isNotEmpty()
        AgentKind.OPENCODE -> openCode.pendingPermissions.collectAsStateWithLifecycle().value.isNotEmpty()
        AgentKind.DSH -> vm.dshBackend.pendingApprovals.collectAsStateWithLifecycle().value.isNotEmpty()
        else -> false
    } || messages.lastOrNull()?.toolCalls.orEmpty().any {
        it.status == "PENDING_APPROVAL" || it.status == "AWAITING_CHOICE"
    }
    val model = models.firstOrNull { it.id == modelId || it.key == modelId }
        ?: AiModel(modelId, modelId.ifBlank { L.chat.screen.chooseModel })
    val id = conversation?.id.orEmpty()
    key(id, agent) {
        val input = remember { TextFieldState() }
        val groups = remember { mutableStateMapOf<String, Boolean>() }
        val feedInput = remember(messages, modelId, models, calls) {
            FeedInput(id, messages, modelId, { name ->
                models.firstOrNull { it.id == name || it.key == name }?.displayName ?: name
            }, calls)
        }
        val latest by rememberUpdatedState(feedInput)
        val empty = messages.isEmpty() && calls.isEmpty()
        var snapshot by remember(empty) { mutableStateOf<FeedSnapshot?>(null) }
        LaunchedEffect(empty) {
            if (empty) return@LaunchedEffect
            snapshotFlow { latest }.conflate().collect { request ->
                snapshot = withContext(Dispatchers.Default) { FeedSnapshot.build(request) }
            }
        }
        val expanded = groups.keys.toSet()
        val rows = remember(snapshot, grouped, minimum, consecutive, expanded) {
            StepGroups.apply(snapshot?.rows.orEmpty(), grouped, minimum, expanded, snapshot?.messages.orEmpty())
                .foldToolRuns(consecutive, expanded)
        }
        val list = remember(rows.isEmpty()) { LazyListState(rows.size) }
        val latch = remember { object : NestedScrollConnection {} }
        Column(Modifier.fillMaxSize().clearAndSetSemantics {}) {
            if (hideHeader) Spacer(Modifier.statusBarsPadding())
            else StudioHeader(vm, list, messages, conversation, agent, remote, interactive)
            Box(Modifier.weight(1f).fillMaxWidth()) {
                ChatFeedSection(
                    viewModel = null, context = LocalContext.current, listState = list,
                    feedItems = rows, feedWindow = null, latestRowMessages = snapshot?.messages.orEmpty(),
                    chatFontScale = fontScale, inputState = input, scrollAwayLatch = latch,
                    currentConv = conversation, selectedModelId = modelId, summarizingModelName = model.displayName,
                    pendingQueuedUserMessage = pending, messageCheckpoints = checkpoints, artifacts = artifacts,
                    showMessageStats = stats, isDevModeEnabled = false, isReadOnlyChat = true,
                    isAgyChat = agent == AgentKind.AGY, isClaudeChat = agent == AgentKind.CLAUDE,
                    isOpenCodeChat = agent == AgentKind.OPENCODE, isCodexChat = agent == AgentKind.CODEX,
                    claudeCompacting = agent == AgentKind.CLAUDE && vm.claudeBackend.isCompacting.collectAsStateWithLifecycle().value,
                    agyCompacting = agy && vm.agyBackend.isCompacting.collectAsStateWithLifecycle().value,
                    showWorkingRow = (running || messages.lastOrNull()?.isStreaming == true) &&
                        !waiting && rows.lastOrNull() !is ChatFeedItem.AssistantFooter,
                    openStepGroups = groups, onShowArtifactsDrawerChange = {}, onOpenVoiceTranscriptChange = {},
                    onPendingMessageActionChange = {}, onRestoreSheetForChange = {}, onShowRawPayloadDialogChange = {},
                    onCarryingFloatingDraftChange = {}, onUserSentMessage = {}
                )
                Box(Modifier.matchParentSize().studioFeedScroll(list, interactive))
            }
            val managed by ai.antigem.data.chat.ChatReadOnly.readOnlyIds.collectAsStateWithLifecycle()
            if (conversation?.readOnly == true) {
                ai.antigem.ui.claude.ReadOnlySubagentNote(conversation?.subagentTypeName)
            } else Box(Modifier.fillMaxWidth().focusProperties { canFocus = false }) {
                CompositionLocalProvider(LocalStudioReadOnly provides true) {
                    if (id in managed) {
                        val conversations by vm.conversations.collectAsStateWithLifecycle()
                        val jarvis by vm.jarvisConversations.collectAsStateWithLifecycle()
                        val links by ai.antigem.data.preferences.SummonedChatLinks.links.collectAsStateWithLifecycle()
                        val parent = rememberReadOnlyParentTitle(conversation, conversations, jarvis, links)
                        ReadOnlyViewerBar(vm, conversation, parent, running, onStop = {}, onTakeOver = {})
                    } else Column {
                        ActiveWorkerStrip(vm)
                        when (agent) {
                            AgentKind.AGY -> AgyControlsStrip(vm, conversation?.isCloud == true,
                                hubOnline = false, onOpenPermissionSettings = {}, onCompact = null)
                            AgentKind.CLAUDE -> ai.antigem.ui.claude.ClaudeControlsStrip(vm.claudeBackend, vm.claudePrefs)
                            AgentKind.CODEX -> ai.antigem.ui.codex.CodexControlsStrip(codex)
                            AgentKind.OPENCODE -> ai.antigem.ui.opencode.OpenCodeControlsStrip(openCode)
                            AgentKind.LOCAL -> ai.antigem.ui.local.LocalControlsStrip(vm.localBackend)
                            AgentKind.DSH -> ai.antigem.ui.dsh.DshControlsStrip(vm.dshBackend)
                        }
                        val connection by vm.systemConnectionState.collectAsStateWithLifecycle()
                        val locked by vm.composerLocked.collectAsStateWithLifecycle()
                        val queued by vm.queuedMessages.collectAsStateWithLifecycle()
                        val background by vm.isCurrentChatBackgroundActive.collectAsStateWithLifecycle()
                        val enabled by vm.enabledModels.collectAsStateWithLifecycle()
                        val groupedModel = agy && model.groupKey.isNotBlank() && model.baseName.isNotBlank() &&
                            enabled.count { it.groupKey == model.groupKey } > 1
                        ChatInputBar(
                            selectedModel = if (groupedModel) model.copy(displayName = model.baseName) else model,
                            quota = quotas.firstOrNull { it.modelId == modelId },
                            thinkingPreference = thinking, textFieldState = input, isStreaming = running,
                            isBackgroundActive = background, queuedMessages = queued,
                            cascadeId = conversation?.id.orEmpty(),
                            isOnline = !agy || connection.canSend, isAuth = !agy || connection.isAuth,
                            composerLocked = locked, onToggleComposerLock = {},
                            onToggleSlashCommands = if (agent == AgentKind.CLAUDE || agent == AgentKind.LOCAL) null else ({}),
                            onOpenModelSelector = {}, onOpenThinkingSelector = {}, onSendMessage = {},
                            onStopStreaming = {}, voiceEnabled = true, voiceNotesEnabled = agy,
                            onStartVoiceCall = if (agy) ({}) else null, voiceCallActive = voice?.active == true,
                            artifactsCount = artifacts.size, onShowArtifacts = {}
                        )
                    }
                }
                Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures {} })
            }
        }
    }
}


/**
 * The chat's message list: the rows of [feedItems] with the selection layer around them, the working row and
 * the bottom anchor. Extracted verbatim from ChatScreen; it owns its text-selection and WebView-cache state and
 * takes only the values and setters it reads or writes.
 */
@Composable
private fun ChatFeedSection(
    viewModel: ChatViewModel?,
    context: android.content.Context,
    listState: androidx.compose.foundation.lazy.LazyListState,
    feedItems: List<ChatFeedItem>,
    feedWindow: FeedWindowState?,
    latestRowMessages: List<ai.antigem.domain.model.ChatMessage>,
    chatFontScale: Float,
    inputState: androidx.compose.foundation.text.input.TextFieldState,
    scrollAwayLatch: androidx.compose.ui.input.nestedscroll.NestedScrollConnection,
    currentConv: ai.antigem.domain.model.Conversation?,
    selectedModelId: String,
    summarizingModelName: String,
    pendingQueuedUserMessage: String?,
    messageCheckpoints: Map<String, ai.antigem.data.checkpoint.CheckpointSummary>,
    artifacts: List<ai.antigem.domain.model.ArtifactSnapshot>,
    showMessageStats: Boolean,
    isDevModeEnabled: Boolean,
    isReadOnlyChat: Boolean,
    isAgyChat: Boolean,
    isClaudeChat: Boolean,
    isOpenCodeChat: Boolean,
    isCodexChat: Boolean,
    claudeCompacting: Boolean,
    agyCompacting: Boolean,
    showWorkingRow: Boolean,
    openStepGroups: androidx.compose.runtime.snapshots.SnapshotStateMap<String, Boolean>,
    onShowArtifactsDrawerChange: (Boolean) -> Unit,
    onOpenVoiceTranscriptChange: (ai.antigem.data.voice.VoiceChatRecord?) -> Unit,
    onPendingMessageActionChange: (PendingMessageAction?) -> Unit,
    onRestoreSheetForChange: (Pair<ai.antigem.domain.model.ChatMessage, ai.antigem.data.checkpoint.CheckpointSummary>?) -> Unit,
    onShowRawPayloadDialogChange: (String?) -> Unit,
    onCarryingFloatingDraftChange: (Boolean) -> Unit,
    onUserSentMessage: () -> Unit
) {
    val currentDensity = androidx.compose.ui.platform.LocalDensity.current
    // messages keep Android's font size × the chat slider: the app text size is taken back out
    val appFontScale = ai.antigem.theme.LocalAppFontScale.current
    val customDensity = remember(currentDensity, chatFontScale, appFontScale) {
        androidx.compose.ui.unit.Density(
            density = currentDensity.density,
            fontScale = currentDensity.fontScale / appFontScale * chatFontScale
        )
    }

    // web views of this chat's blocks stay alive while the chat is open; all destroyed when it is left
    val chatWebViewCache = remember(currentConv?.id) { ai.antigem.ui.components.ChatWebViewCache(context) }
    DisposableEffect(chatWebViewCache) { onDispose { chatWebViewCache.close() } }

    // The chat's text selection (feedselect). Its index of the feed is built only while text is
    // selected (looked up from then on), so streaming and scrolling cost nothing extra otherwise.
    val feedIndex = remember { FeedIndex() }
    val feedIsDark = ai.antigem.theme.isAppInDarkTheme()
    val feedLinkHandler = ai.antigem.ui.components.LocalFileLinkHandler.current
    val feedSelection = rememberFeedSelectionState(
        indexOf = { key -> feedIndex.indexOf(feedItems, key) },
        keyAt = { i -> feedItems.getOrNull(i)?.key },
        itemText = { key ->
            feedItems.getOrNull(feedIndex.indexOf(feedItems, key))?.let { item ->
                // as shown: Markdown inline text turned into the text on screen
                feedItemPlainText(item) { md ->
                    ai.antigem.ui.components.MarkdownTextCache
                        .getOrCompute(md, false, feedIsDark, customDensity, feedLinkHandler).annotatedString.text
                }
            }
        },
        replyOf = { key -> feedReplyBounds(feedItems, feedIndex.indexOf(feedItems, key), key) }
    )
    // a selection whose first or last item left the chat ends (does nothing while none exists)
    SideEffect { feedSelection.validate() }
    LaunchedEffect(currentConv?.id) { feedSelection.clear() }

    val reducedMotion = rememberReducedMotion()
    val streamingId = latestRowMessages.lastOrNull()?.takeIf { it.isStreaming }?.id

    CompositionLocalProvider(
        androidx.compose.ui.platform.LocalDensity provides customDensity,
        ai.antigem.ui.components.LocalQuestionPanelActive provides true,
        ai.antigem.ui.components.LocalChatWebViewCache provides chatWebViewCache
    ) {
            // iOS-style vertical bounce at the top and bottom (also for a short chat that cannot scroll);
            // only this list: code blocks and other sideways scrollers keep Android's own edge effect
            val chatBounce = ai.antigem.ui.components.rememberBouncyLazyScroll(listState)
            FeedSelectionLayer(
                state = feedSelection,
                listState = listState,
                modifier = Modifier.fillMaxSize()
            ) {
            val expandedOwners = remember(feedItems) {
                buildMap {
                    for (group in feedItems) if (group is ChatFeedItem.StepGroup && group.expanded) {
                        for (step in group.steps) put(step.key, group)
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().then(chatBounce.modifier).nestedScroll(scrollAwayLatch),
                contentPadding = PaddingValues(top = 8.dp, bottom = 12.dp),
                userScrollEnabled = chatBounce.userScrollEnabled,
                overscrollEffect = chatBounce.overscrollEffect
            ) {
                items(
                    count = feedItems.size,
                    key = { feedItems[it].key },
                    contentType = { feedItems[it].contentType }
                ) { index ->
                    when (val feedItem = feedItems[index]) {
                    is ChatFeedItem.Summary -> {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        ) {
                            if (feedItem.message.isStreaming) {
                                LiveSummarizingCard(
                                    // (an agent compacting its own chat: its name)
                                    modelName = summarizingModelName.ifBlank { if (ai.antigem.ui.dsh.isDshChatOnScreen()) L.common.deepseekHarness else "AI" },
                                    pendingQueuedMessage = pendingQueuedUserMessage
                                )
                            } else {
                                // an Antigravity checkpoint is the hub's own summary: read only, with its caption
                                val agyCheckpoint = isAgyChat && feedItem.message.id.startsWith("checkpoint_")
                                // only the app's own summary of an Antigravity chat can be edited or removed here: every
                                // other agent keeps its summary itself (an edit here would change nothing it sees)
                                val appOwned = viewModel != null && isAgyChat && !agyCheckpoint
                                ActiveContextSummaryCard(
                                    summaryText = feedItem.message.content,
                                    onEditSummary = if (!appOwned) null else ({ viewModel?.updateSummaryMessage(feedItem.message.id, it) }),
                                    onDeleteSummary = if (!appOwned) null else ({ viewModel?.deleteSummaryMessage(feedItem.message.id) }),
                                    caption = if (agyCheckpoint) feedItem.message.rawContent else null,
                                    markdown = !appOwned
                                )
                            }
                        }
                    }
                    is ChatFeedItem.Divider -> ai.antigem.ui.components.WaveDivider(label = feedItem.label)
                    is ChatFeedItem.OlderLoader -> FeedOlderLoaderRow(stopped = feedWindow?.olderStopped == true)
                    is ChatFeedItem.VoiceCall -> ai.antigem.ui.voice.VoiceCallMarker(feedItem) {
                        if (feedItem.live && viewModel != null) ai.antigem.data.voice.AgyVoiceCall.setMinimized(false)
                        else onOpenVoiceTranscriptChange(feedItem.record)
                    }
                    is ChatFeedItem.JarvisEvent -> Unit
                    is ChatFeedItem.User -> {
                        CompositionLocalProvider(LocalFeedItem provides feedItem.key) {
                            UserMessageBubble(
                                message = feedItem.message,
                                modifier = feedItem.callbackAgent?.let { Modifier.workerTimelineNode(it, feedItem) } ?: Modifier,
                                isLastUserMessage = true,
                                isDevModeEnabled = isDevModeEnabled,
                                // (dsh can't take a sent message back)
                                canEdit = !isReadOnlyChat && !ai.antigem.ui.dsh.dshChatOnScreenNow(),
                                onEdit = { targetMsg ->
                                    // asks first when replies follow this prompt (editing deletes them):
                                    // judged on the messages on screen when tapped, so the row doesn't
                                    // depend on the message list (it changes on every streamed word)
                                    val rows = latestRowMessages
                                    val willDeleteOutput = rows.indexOfFirst { it.id == feedItem.message.id } < rows.lastIndex
                                    if (willDeleteOutput) {
                                        onPendingMessageActionChange(PendingMessageAction(MessageActionType.EDIT, targetMsg))
                                    } else {
                                        viewModel?.revertAndEditLastUserMessage(targetMsg) { restoredText ->
                                            onCarryingFloatingDraftChange(false)
                                            inputState.setTextAndPlaceCursorAtEnd(restoredText)
                                        }
                                    }
                                },
                                onRetry = { targetMsg ->
                                    // asks first when replies follow this prompt (retrying deletes them)
                                    val rows = latestRowMessages
                                    val willDeleteOutput = rows.indexOfFirst { it.id == feedItem.message.id } < rows.lastIndex
                                    if (willDeleteOutput) {
                                        onPendingMessageActionChange(PendingMessageAction(MessageActionType.RETRY, targetMsg))
                                    } else {
                                        viewModel?.retryMessage(targetMsg.id)
                                    }
                                },
                                onViewRawPayload = { payloadJson ->
                                    onShowRawPayloadDialogChange(payloadJson)
                                },
                                checkpoint = messageCheckpoints[feedItem.message.id],
                                onRestoreCheckpoint = { msg ->
                                    messageCheckpoints[msg.id]?.let { onRestoreSheetForChange(msg to it) }
                                }
                            )
                        }
                    }
                    is ChatFeedItem.AssistantThinking -> {
                        Column(
                            modifier = Modifier.animateItem(fadeInSpec = if (reducedMotion) null else tween(160), placementSpec = null, fadeOutSpec = null)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp)
                        ) {
                            ThinkingAccordion(
                                thoughtText = feedItem.thoughtText,
                                durationMs = feedItem.durationMs,
                                isStreaming = feedItem.isStreaming
                            )
                        }
                    }
                    is ChatFeedItem.AssistantBlock -> {
                        val group = expandedOwners[feedItem.key]
                        val joined = group != null && feedItem.isActivityDetail()
                        val previous = feedItems.getOrNull(index - 1)
                        val next = feedItems.getOrNull(index + 1)
                        val first = joined && previous !== group &&
                            !(previous != null && expandedOwners[previous.key] === group && previous.isActivityDetail())
                        val last = joined && !(next != null && expandedOwners[next.key] === group && next.isActivityDetail())
                        val owner = group?.takeIf { it.steps.last().key == feedItem.key }
                        val hasWorkers = owner != null && owner.hasInlineWorkers()
                        Box(
                            modifier = Modifier.animateItem(fadeInSpec = if (reducedMotion) null else tween(160), placementSpec = null, fadeOutSpec = null)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .stepTimeline(feedItem, joined, hasWorkers)
                                .padding(bottom = if (last) 6.dp else 0.dp)
                                .then(if (joined) Modifier.activitySegment(first, last) else Modifier.padding(vertical = 2.dp))
                        ) {
                            val isTool = viewModel != null && feedItem.block is MarkdownBlock.AgentTool
                            val blockView: @Composable () -> Unit = {
                                MarkdownBlockView(
                                    block = feedItem.block,
                                    isStreaming = feedItem.isLast && feedItem.messageId == streamingId,
                                    onApproveTool = if (isTool) { { toolCall -> viewModel?.approveAndExecuteTerminalTool(toolCall, feedItem.messageId) } } else null,
                                    onRejectTool = if (isTool) { { toolCall -> if (toolCall.toolType == ToolType.ASK_CHOICE) viewModel?.cancelUserChoices(toolCall, feedItem.messageId) else viewModel?.rejectTerminalTool(toolCall, feedItem.messageId) } } else null,
                                    onTerminateTool = if (isTool) { { toolCall -> viewModel?.terminateRunningTerminalTool(toolCall, feedItem.messageId) } } else null,
                                    onSubmitChoices = if (isTool) { { toolCall, responses, summaryPayload -> viewModel?.submitUserChoices(toolCall, feedItem.messageId, responses, summaryPayload) } } else null,
                                    onSkipChoices = if (isTool) { { toolCall, responses -> viewModel?.skipUserChoices(toolCall, feedItem.messageId, responses) } } else null
                                )
                            }
                            // The chat's text selection (feedselect): text, code and details blocks flow
                            // together across blocks and messages; a tool card is an island of its own (a
                            // selection in the reply skips it, one started in it stays in it); thinking,
                            // media and the rest take no part.
                            val island = feedItem.block is MarkdownBlock.AgentTool
                            CompositionLocalProvider(
                                LocalFlatToolRow provides (island && joined),
                                ai.antigem.ui.components.LocalWebViewSlot provides feedItem.key,
                                LocalFeedItem provides if (island || feedItem.block.isFeedText) feedItem.key else null,
                                LocalFeedIsland provides if (island) feedItem.key else null
                            ) {
                                blockView()
                            }
                        }
                        if (owner != null && hasWorkers) DispatchTimeline(owner) {
                            StepWorkers(owner, Modifier.padding(horizontal = 16.dp))
                        }
                    }
                    // with the working animation on, the working row below replaces these dots
                    // progress shows in the working row under the reply (the working animation is always on)
                    is ChatFeedItem.AssistantTyping -> Unit
                    is ChatFeedItem.StepGroup -> DispatchTimeline(feedItem) {
                        StepGroupPill(
                            group = feedItem,
                            joinBelow = feedItem.expanded && feedItems.getOrNull(index + 1)?.let {
                                expandedOwners[it.key] === feedItem && it.isActivityDetail()
                            } == true,
                            onToggle = { if (openStepGroups.remove(feedItem.key) == null) openStepGroups[feedItem.key] = true },
                            modifier = Modifier.animateItem(fadeInSpec = if (reducedMotion) null else tween(160), placementSpec = null, fadeOutSpec = null).padding(horizontal = 16.dp)
                        )
                    }
                    is ChatFeedItem.AssistantFooter -> {
                        AssistantMessageFooter(
                            message = feedItem.message,
                            showStats = showMessageStats,
                            // fades in where the working row fades out (no pop-in at the end of a turn)
                            modifier = Modifier.animateItem(fadeInSpec = if (reducedMotion) null else tween(160), placementSpec = null, fadeOutSpec = null)
                                .stepTimeline(feedItem),
                            isDevModeEnabled = isDevModeEnabled,
                            canRetry = !isReadOnlyChat,
                            onRetry = { targetMsg ->
                                viewModel?.retryMessage(targetMsg.id)
                                onUserSentMessage()
                            },
                            onViewRawPayload = { payloadJson ->
                                onShowRawPayloadDialogChange(payloadJson)
                            },
                            onShowArtifacts = { onShowArtifactsDrawerChange(true) },
                            artifactsCount = artifacts.size
                        )
                    }
                    is ChatFeedItem.StreamingMessage -> {
                        CompositionLocalProvider(LocalFeedItem provides feedItem.key) {
                            MessageBubble(
                                message = feedItem.message,
                                modelId = selectedModelId,
                                showStats = showMessageStats,
                                isDevModeEnabled = isDevModeEnabled,
                                onApproveTool = if (viewModel == null) null else { toolCall, msgId ->
                                    viewModel?.approveAndExecuteTerminalTool(toolCall, msgId)
                                },
                                onRejectTool = if (viewModel == null) null else { toolCall, msgId ->
                                    if (toolCall.toolType == ToolType.ASK_CHOICE) {
                                        viewModel?.cancelUserChoices(toolCall, msgId)
                                    } else {
                                        viewModel?.rejectTerminalTool(toolCall, msgId)
                                    }
                                },
                                onTerminateTool = if (viewModel == null) null else { toolCall, msgId ->
                                    viewModel?.terminateRunningTerminalTool(toolCall, msgId)
                                },
                                onSubmitChoices = if (viewModel == null) null else { toolCall, msgId, responses, summaryPayload ->
                                    viewModel?.submitUserChoices(toolCall, msgId, responses, summaryPayload)
                                },
                                onSkipChoices = if (viewModel == null) null else { toolCall, msgId, responses ->
                                    viewModel?.skipUserChoices(toolCall, msgId, responses)
                                },
                                summarizingModelName = summarizingModelName,
                                pendingQueuedUserMessage = pendingQueuedUserMessage,
                                onShowArtifacts = { onShowArtifactsDrawerChange(true) },
                                artifactsCount = artifacts.size
                            )
                        }
                    }
                    }
                }

                if (showWorkingRow) {
                    item(key = "working_spinner", contentType = "working_spinner") {
                        ai.antigem.ui.components.AgentWorkingSpinner(
                            color = if (isClaudeChat) ai.antigem.ui.components.ClaudeAccent else if (isOpenCodeChat) ai.antigem.ui.components.OpenCodeAccent else if (isCodexChat) ai.antigem.ui.components.CodexAccent else if (ai.antigem.ui.local.isLocalChatOnScreen()) ai.antigem.ui.components.LocalAccent else if (ai.antigem.ui.dsh.isDshChatOnScreen()) ai.antigem.ui.components.DshAccent else ai.antigem.ui.components.AgyAccent,
                            compacting = (isClaudeChat && claudeCompacting) || (isAgyChat && agyCompacting),
                            // "Clauding" only in Claude chats
                            claude = isClaudeChat,
                            // leaves in the frame the reply's footer arrives, which fades in in its place
                            modifier = Modifier.animateItem(fadeInSpec = if (reducedMotion) null else tween(160), placementSpec = null, fadeOutSpec = null)
                        )
                    }
                }

                // Bottom spacer to ensure scrolling reaches comfortably above the input box
                item(key = "bottom_anchor") {
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
            }
    }
}

/**
 * The composer: the ChatInputBar call with its model / thinking pills, send / stop / queue actions, attachment
 * chips, dictation and the "/" menu toggle. Extracted verbatim from ChatScreen; the app screens it can open are
 * handed back through the on* setters.
 */
@Composable
private fun androidx.compose.foundation.layout.ColumnScope.ChatComposerBar(
    viewModel: ChatViewModel,
    context: android.content.Context,
    focusManager: androidx.compose.ui.focus.FocusManager,
    keyboardController: androidx.compose.ui.platform.SoftwareKeyboardController?,
    inputState: androidx.compose.foundation.text.input.TextFieldState,
    slashPicker: SlashPickerState,
    chatInputFocusRequester: androidx.compose.ui.focus.FocusRequester,
    activeConversationKey: String,
    attachments: List<ai.antigem.domain.model.ChatAttachment>,
    attachmentProgress: Map<String, Float>,
    isUploadingAttachment: Boolean,
    composerLocked: Boolean,
    isTranscribingAudio: Boolean,
    currentConv: ai.antigem.domain.model.Conversation?,
    newChatAgent: ai.antigem.domain.model.AgentKind,
    currentModel: AiModel,
    currentQuota: ai.antigem.domain.model.ModelQuota?,
    thinkingPref: ai.antigem.domain.model.ThinkingPreference,
    enabledModels: List<AiModel>,
    queuedMessages: List<ai.antigem.domain.model.QueuedMessage>,
    artifacts: List<ai.antigem.domain.model.ArtifactSnapshot>,
    isActivelyRunning: Boolean,
    isBackgroundActive: Boolean,
    claudeBackend: ai.antigem.data.agent.claude.ClaudeChatBackend,
    codexBackend: ai.antigem.data.agent.codex.CodexChatBackend,
    claudeState: ai.antigem.data.agent.claude.ClaudeStatus,
    claudeChatState: ai.antigem.data.agent.claude.ClaudeStatus,
    codexState: ai.antigem.data.agent.codex.CodexState,
    openCodeState: ai.antigem.data.agent.opencode.OpenCodeState,
    agyNotInstalled: Boolean,
    systemConnectionState: ai.antigem.data.remote.SystemConnectionState,
    stoppedAgents: Set<ai.antigem.domain.model.AgentKind>,
    voiceCall: ai.antigem.data.voice.AgyVoiceCall.State,
    onStartVoiceCall: () -> Unit,
    clearDraftIfOwn: () -> Unit,
    handleCodexCommand: (ai.antigem.data.agent.codex.CodexChatBackend.AppCommand) -> Unit,
    handleClaudeCommand: (ai.antigem.data.agent.claude.ClaudeAppCommand) -> Unit,
    isAgyChat: Boolean,
    isClaudeChat: Boolean,
    isCodexChat: Boolean,
    isOpenCodeChat: Boolean,
    isDshChat: Boolean,
    isReadOnlyChat: Boolean,
    inputExpanded: Boolean,
    onInputExpandedChange: (Boolean) -> Unit,
    onOpenCodeSideQuestionChange: (String?) -> Unit,
    onShowAgyContextChange: (Boolean) -> Unit,
    onShowOpenCodeContextChange: (Boolean) -> Unit,
    onShowModelSelectorChange: (Boolean) -> Unit,
    onShowThinkingSelectorChange: (Boolean) -> Unit,
    onShowStopConfirmDialogChange: (Boolean) -> Unit,
    onShowAttachmentSelectorChange: (Boolean) -> Unit,
    onShowArtifactsDrawerChange: (Boolean) -> Unit,
    onUserSentMessage: () -> Unit
) {
    if (!isReadOnlyChat) ChatInputBar(
        isOnline = if (ai.antigem.ui.local.isLocalChatOnScreen()) ai.antigem.ui.local.localStateOnScreen() == ai.antigem.data.agent.local.LocalState.READY
            else if (ai.antigem.ui.dsh.isDshChatOnScreen()) !ai.antigem.ui.dsh.dshStateOnScreen().isBlocking
            else if (isCodexChat) codexState != ai.antigem.data.agent.codex.CodexState.OFFLINE && codexState != ai.antigem.data.agent.codex.CodexState.NOT_INSTALLED && codexState != ai.antigem.data.agent.codex.CodexState.DISABLED && codexState != ai.antigem.data.agent.codex.CodexState.OUTDATED
            else if (isOpenCodeChat) !openCodeState.isBlocking else if (isClaudeChat) !claudeState.isBlocking else systemConnectionState.canSend,
        isAuth = if (ai.antigem.ui.local.isLocalChatOnScreen() || ai.antigem.ui.dsh.isDshChatOnScreen()) true else if (isCodexChat) codexState != ai.antigem.data.agent.codex.CodexState.SIGNED_OUT else if (isOpenCodeChat) true else if (isClaudeChat) claudeChatState != ai.antigem.data.agent.claude.ClaudeStatus.SIGNED_OUT && claudeChatState != ai.antigem.data.agent.claude.ClaudeStatus.SIGNING_IN else systemConnectionState.isAuth,
        offlineMessage = if (ai.antigem.ui.local.isLocalChatOnScreen()) L.chat.screen.downloadTheRuntimeAndAModel2
        else if (ai.antigem.ui.dsh.isDshChatOnScreen()) when (ai.antigem.ui.dsh.dshStateOnScreen()) {
            ai.antigem.data.agent.dsh.DshState.NOT_INSTALLED -> L.chat.screen.dshIsNotInstalledOnThe
            ai.antigem.data.agent.dsh.DshState.DISABLED, ai.antigem.data.agent.dsh.DshState.OUTDATED -> L.chat.screen.restartTheServerToUseDsh
            else -> L.chat.screen.theServerIsOfflineStartIt
        }
        else if (isCodexChat) when (codexState) {
            ai.antigem.data.agent.codex.CodexState.NOT_INSTALLED -> L.chat.screen.codexIsNotInstalledOnThe
            ai.antigem.data.agent.codex.CodexState.DISABLED, ai.antigem.data.agent.codex.CodexState.OUTDATED -> L.chat.screen.restartTheServerToUseCodex
            else -> L.chat.screen.theServerIsOfflineStartIt
        } else if (isOpenCodeChat) when (openCodeState) {
            ai.antigem.data.agent.opencode.OpenCodeState.NOT_INSTALLED -> L.chat.screen.opencodeIsNotInstalledOnThe
            ai.antigem.data.agent.opencode.OpenCodeState.DISABLED, ai.antigem.data.agent.opencode.OpenCodeState.OUTDATED -> L.chat.screen.restartTheServerToUseOpencode
            else -> L.chat.screen.theServerIsOfflineStartIt
        } else if (isClaudeChat) when (claudeState) {
            ai.antigem.data.agent.claude.ClaudeStatus.NOT_INSTALLED -> L.chat.screen.claudeCodeIsNotInstalledSet
            ai.antigem.data.agent.claude.ClaudeStatus.BRIDGE_OUTDATED -> L.chat.screen.restartTheLocalServerToUse
            else -> L.chat.screen.theLocalServerIsOfflineStart
        } else if (agyNotInstalled) L.chat.screen.antigravityAgyIsNotInstalledInstall
        else L.chat.screen.serverIsOfflineStartTheServer,
        // an Antigravity model the hub groups by thinking level: the pill names the model, its Thinking chip the level
        selectedModel = if (isAgyChat && currentModel.groupKey.isNotBlank() && currentModel.baseName.isNotBlank() &&
            enabledModels.count { it.groupKey == currentModel.groupKey } > 1
        ) currentModel.copy(displayName = currentModel.baseName) else currentModel,
        quota = currentQuota,
        thinkingPreference = thinkingPref,
        textFieldState = inputState,
        onPasteUris = ::attachPastedUris,
        onOpenModelSelector = {
            // a member DM's model is the member's setting: no override from the chat
            val member = currentConv?.id?.let { ai.antigem.data.teams.TeamCore.memberOfChat(it) }
            if (member != null) {
                android.widget.Toast.makeText(context, L.teams.memberStrip.modelSetInProfile(member.name),
                    android.widget.Toast.LENGTH_SHORT).show()
            } else {
                focusManager.clearFocus(force = true)
                keyboardController?.hide()
                onShowModelSelectorChange(true)
            }
        },
        onToggleSlashCommands = if (isAgyChat || isCodexChat || isOpenCodeChat || isDshChat) ({
            slashPicker.search = if (slashPicker.search == null) "" else null
        }) else null,
        slashCommandsOpen = slashPicker.search != null,
        onOpenThinkingSelector = {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
            onShowThinkingSelectorChange(true)
        },
        isStreaming = isActivelyRunning,
        isBackgroundActive = isBackgroundActive,
        onSendMessage = { text ->
            slashPicker.search = null
            // dsh's "/model", "/settings"…: the app's screens
            if (attachments.isEmpty() && ai.antigem.ui.dsh.runDshAppCommand(text) { onShowModelSelectorChange(true) }) {
                clearDraftIfOwn()
                inputState.clearText()
                onInputExpandedChange(false)
                return@ChatInputBar
            }
            val appCmd = if (isClaudeChat && attachments.isEmpty()) viewModel.claudeBackend.appCommand(text) else null
            val codexCmd = if (isCodexChat && attachments.isEmpty()) codexBackend.appCommand(text) else null
            if (codexCmd != null) {
                handleCodexCommand(codexCmd)
                clearDraftIfOwn()
                inputState.clearText()
                onInputExpandedChange(false)
                return@ChatInputBar
            }
            val trimmed = text.trim()
            if (isOpenCodeChat && attachments.isEmpty() && (trimmed == "/btw" || trimmed.startsWith("/btw "))) {
                onOpenCodeSideQuestionChange(trimmed.removePrefix("/btw").trim())
                clearDraftIfOwn()
                inputState.clearText()
                onInputExpandedChange(false)
                return@ChatInputBar
            }
            // OpenCode's /context is the app's dialog too (OpenCode's own lives in its TUI, not in its sessions)
            if (isOpenCodeChat && attachments.isEmpty() && text.trim().equals("/${ai.antigem.data.remote.SlashCommandsCache.APP_CONTEXT}", ignoreCase = true)) {
                onShowOpenCodeContextChange(true)
                clearDraftIfOwn()
                inputState.clearText()
                onInputExpandedChange(false)
                return@ChatInputBar
            }
            // Antigravity's /context is the app's dialog (the hub has no such command)
            if (isAgyChat && attachments.isEmpty() && text.trim().equals("/${ai.antigem.data.remote.SlashCommandsCache.APP_CONTEXT}", ignoreCase = true) &&
                !ai.antigem.data.remote.SlashCommandsCache.isHubCommand(ai.antigem.data.remote.SlashCommandsCache.APP_CONTEXT)) {
                onShowAgyContextChange(true)
                clearDraftIfOwn()
                inputState.clearText()
                onInputExpandedChange(false)
                return@ChatInputBar
            }
            val unreadable = if (isClaudeChat) attachments.filter { a ->
                a.isAudio || a.mimeType?.startsWith("audio/") == true || a.mimeType?.startsWith("video/") == true
            } else emptyList()
            if (unreadable.isNotEmpty()) {
                // Claude models cannot read audio or video: say so instead of sending a file it would reject
                ai.antigem.ui.components.AppToastHelper.showToast(
                    L.chat.screen.claudeCantReadAudioOrVideo,
                    ai.antigem.ui.components.ChatToastType.ERROR
                )
                return@ChatInputBar
            }
            if (appCmd != null) {
                handleClaudeCommand(appCmd)
            } else {
                // a harness the user stopped stays stopped: say so instead of starting it silently
                val stopped = (currentConv?.agent ?: newChatAgent).takeIf { it in stoppedAgents }
                if (stopped != null) {
                    ai.antigem.ui.components.AppToastHelper.showToast(
                        L.agents.agentStatusUi.harnessIsStoppedStartItFirst(stopped.label()),
                        ai.antigem.ui.components.ChatToastType.INFO
                    )
                    return@ChatInputBar
                }
                if (!viewModel.submitComposer(activeConversationKey, text)) return@ChatInputBar
                onUserSentMessage()
            }
            clearDraftIfOwn()
            inputState.clearText()
            onInputExpandedChange(false)
        },
        onStopStreaming = { onShowStopConfirmDialogChange(true) },
        attachments = attachments,
        isUploadingAttachment = isUploadingAttachment,
        attachmentProgress = attachmentProgress,
        onRemoveAttachment = { viewModel.removeAttachment(it) },
        onAddAttachment = { viewModel.addAttachment(it) },
        onAttachClick = { onShowAttachmentSelectorChange(true) },
        composerLocked = composerLocked,
        onToggleComposerLock = { viewModel.setComposerLocked(!composerLocked) },
        isTranscribingAudio = isTranscribingAudio,
        speechManager = if (isClaudeChat) viewModel.claudeVoice else if (isCodexChat || isOpenCodeChat || ai.antigem.ui.local.isLocalChatOnScreen() || ai.antigem.ui.dsh.isDshChatOnScreen()) viewModel.codexVoice else viewModel.speechManager,
        // Claude, Codex, dsh and the on-device chat cannot take audio: a voice note becomes text
        voiceNotesAsText = isClaudeChat || isCodexChat || ai.antigem.ui.local.isLocalChatOnScreen() || ai.antigem.ui.dsh.isDshChatOnScreen(),
        // dictation everywhere (the phone or Claude turns speech into text); voice notes (audio the model
        // hears) only for Antigravity: Claude, Codex, OpenCode and the on-device chat take no audio
        voiceEnabled = true,
        voiceNotesEnabled = isAgyChat,
        cascadeId = activeConversationKey,
        focusRequester = chatInputFocusRequester,
        queuedMessages = queuedMessages,
        onSendQueuedNow = { viewModel.sendQueuedNow(it) },
        onDeleteQueued = { viewModel.deleteQueued(it) },
        onStartVoiceCall = if (isAgyChat) onStartVoiceCall else null,
        voiceCallActive = voiceCall.active,
        artifactsCount = artifacts.size,
        onShowArtifacts = { onShowArtifactsDrawerChange(true) },
        expanded = inputExpanded,
        onExpandedChange = { onInputExpandedChange(it) },
        modifier = if (inputExpanded) Modifier.weight(1f) else Modifier
    )
}

/**
 * The left chat drawer (and the Core-panel gesture's drawer host) around [content]. Extracted verbatim from
 * ChatScreen; the drawer's own content keeps reading the view model, while the flags it toggles are handed
 * back through setters.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatDrawerHost(
    viewModel: ChatViewModel,
    drawerState: androidx.compose.material3.DrawerState,
    scope: kotlinx.coroutines.CoroutineScope,
    hidden: Boolean,
    coreOpen: Boolean,
    openCore: () -> Unit,
    corePull: ai.antigem.ui.core.CorePull,
    conversationBackStack: androidx.compose.runtime.snapshots.SnapshotStateList<String>,
    pcConnectEnabled: Boolean,
    agyEntry: ai.antigem.ui.agents.AgentStatusEntry?,
    claudeEntry: ai.antigem.ui.agents.AgentStatusEntry?,
    openCodeEntry: ai.antigem.ui.agents.AgentStatusEntry?,
    codexEntry: ai.antigem.ui.agents.AgentStatusEntry?,
    agentEntries: List<ai.antigem.ui.agents.AgentStatusEntry>,
    codexAccount: ai.antigem.data.agent.codex.CodexAccount?,
    agyAuthInfo: ai.antigem.data.remote.AgyHubClient.AgyAuthInfo,
    claudeStatus: ai.antigem.data.agent.claude.ClaudeCliStatus?,
    chatDrawerActions: ai.antigem.ui.drawer.ClaudeDrawerActions,
    showThemePanel: Boolean,
    onShowThemePanelChange: (Boolean) -> Unit,
    showPcSheet: Boolean,
    onShowPcSheetChange: (Boolean) -> Unit,
    onOpenSettings: () -> Unit,
    onOpenAccounts: () -> Unit,
    onBeforeSwitchConversation: () -> Unit,
    content: @Composable () -> Unit
) {
    val sidebarMaterial = rememberSurfaceMaterial(SurfaceKind.SIDEBAR)
    val hasSidebarWallpaper = hasSurfaceWallpaper(SurfaceKind.SIDEBAR)
    val panels = ai.antigem.ui.drawer.panelOptions()
    val materialBlurDisabled = rememberMaterialBlurDisabled() || panels.eco
    val focus = if (coreOpen) panels.rightFocus else panels.leftFocus
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val canSwipe = hidden && !coreOpen && !LocalTalkBackOn.current && !showThemePanel && !showPcSheet
    val coreLabel = L.workspacePanel.core
    val coreAction = if (LocalTalkBackOn.current && hidden && !coreOpen && !drawerState.isOpen) {
        Modifier.semantics {
            customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction(coreLabel) {
                openCore()
                true
            })
        }
    } else Modifier
    val sheetWidth = remember(drawerState) { mutableIntStateOf(0) }
    val drawerVisible = remember(drawerState) {
        derivedStateOf(structuralEqualityPolicy()) {
            ai.antigem.ui.drawer.drawerHasVisiblePixels(sheetWidth.intValue, drawerState.currentOffset)
        }
    }
    ModalNavigationDrawer(
        drawerState = drawerState,
        scrimColor = panels.leftFocus.scrim(DrawerBackdrop.contentBlurAllowed(materialBlurDisabled)),
        // Keep TalkBack and D-pad focus on the visible page.
        modifier = Modifier.hiddenWhileOffscreen(hidden),
        gesturesEnabled = drawerState.isOpen || (canSwipe &&
            panels.historyZone != ai.antigem.ui.drawer.SwipeZone.Disabled),
        drawerContent = {
            ai.antigem.ui.drawer.AppDrawerContent(
                vm = viewModel,
                // A partial drag must not start history scrolling or expired-trash cleanup.
                isOpen = drawerState.isOpen,
                visible = drawerVisible,
                modifier = Modifier.onSizeChanged { sheetWidth.intValue = it.width },
                drawerFilters = ai.antigem.ui.drawer.DrawerFilters(
                    order = viewModel.drawerFilterOrder.collectAsStateWithLifecycle().value,
                    wrap = viewModel.drawerFilterWrap.collectAsStateWithLifecycle().value,
                    onOrderChange = { viewModel.setDrawerFilterOrder(it) },
                    onWrapChange = { viewModel.setDrawerFilterWrap(it) },
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                    onNewChatWithMember = { m ->
                        onBeforeSwitchConversation()
                        scope.launch {
                            // close only when the chat was made: startChatWith gives up after 4 s and returns false
                            if (ai.antigem.ui.teams.TeamsNav.startChatWith(viewModel, m)) drawerState.close()
                        }
                    },
                    onAddMember = {
                        ai.antigem.ui.teams.TeamsNav.newMember()
                        scope.launch { drawerState.close() }
                    }
                ),
                onSelectConversation = { id ->
                    Log.d("CHAT_OPEN_DEBUG", "🎯 [ChatScreen] User selected conversation: id=$id")
                    onBeforeSwitchConversation()
                    conversationBackStack.clear()
                    viewModel.selectConversation(id)
                    scope.launch { drawerState.close() }
                },
                onNewChat = {
                    onBeforeSwitchConversation()
                    conversationBackStack.clear()
                    IdeDaemonManager.applyDefaultProject()
                    viewModel.startNewChat()
                    scope.launch { drawerState.close() }
                },
                onDeleteConversation = { id ->
                    FeedWindow.forget(id)
                    conversationBackStack.removeAll { it.equals(id, ignoreCase = true) }
                    viewModel.deleteConversation(id)
                },
                onForkConversation = { id ->
                    onBeforeSwitchConversation()
                    conversationBackStack.clear()
                    viewModel.forkConversation(id)
                    scope.launch { drawerState.close() }
                },
                onOpenSettings = {
                    onOpenSettings()
                    scope.launch { drawerState.close() }
                },
                onOpenTeams = { ai.antigem.ui.teams.TeamsNav.open() },
                // the sidebar stays open: the picker floats over it so the new look shows on the sidebar and the chat
                onOpenThemes = { onShowThemePanelChange(!showThemePanel) },
                pcButton = if (pcConnectEnabled) ({ ai.antigem.ui.pc.PcDrawerButton(onClick = { onShowPcSheetChange(true) }) }) else null,
                accountsButton = {
                    ai.antigem.ui.agents.AccountsButton(
                        agy = agyEntry,
                        claude = claudeEntry,
                        agyAuth = agyAuthInfo,
                        claudeStatus = claudeStatus,
                        onClick = { onOpenAccounts() },
                        openCode = openCodeEntry,
                        codex = codexEntry,
                        codexEmail = codexAccount?.email,
                        dsh = agentEntries.firstOrNull { it.agent == ai.antigem.domain.model.AgentKind.DSH }
                    )
                },
                claudeActions = chatDrawerActions
            )
        }
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(coreAction)
                .coreEdgeSwipe(
                    enabled = canSwipe && !drawerState.isOpen && drawerState.targetValue == DrawerValue.Closed,
                    rtl = rtl, pull = corePull, onOpen = openCore
                )
                .drawerContentBackdrop(
                    material = sidebarMaterial,
                    hasSidebarWallpaper = hasSidebarWallpaper,
                    drawerVisible = drawerVisible,
                    materialBlurDisabled = materialBlurDisabled,
                    focusDp = focus.radius,
                    coreOpen = coreOpen,
                    exitMs = panels.exitMs
                )
        ) {
            CompositionLocalProvider(LocalWorkspacePaused provides
                ((panels.pause || panels.eco) && (coreOpen || drawerVisible.value))) {
                // Keep the wallpaper and its ambient clock inside the same focus layer as the feed.
                Box(Modifier.fillMaxSize().themeWallpaper()) { content() }
            }
        }
    }
}

/**
 * The Core panel (right sidebar) and the per-machine file opener its paths go through. Extracted verbatim
 * from ChatScreen; the panel composes its content only while it is open.
 */
@Composable
private fun ChatCorePanel(
    viewModel: ChatViewModel,
    context: android.content.Context,
    coreOpen: Boolean,
    corePull: ai.antigem.ui.core.CorePull,
    onCoreOpenChange: (Boolean) -> Unit,
    agentEntries: List<ai.antigem.ui.agents.AgentStatusEntry>,
    conversations: List<ai.antigem.domain.model.Conversation>,
    currentConv: ai.antigem.domain.model.Conversation?,
    activeChatProject: ai.antigem.data.daemon.ProjectItem?,
    corePhoneOpener: ai.antigem.ui.files.FileLinkOpener,
    coreLabOpener: ai.antigem.ui.files.FileLinkOpener,
    focusedStatusAgent: ai.antigem.domain.model.AgentKind?,
    onFocusedStatusAgentChange: (ai.antigem.domain.model.AgentKind?) -> Unit,
    statusMenuOpen: Boolean,
    onStatusMenuOpenChange: (Boolean) -> Unit,
    onNavigateToFiles: (() -> Unit)?,
    onRequestedSettingsSectionChange: (ai.antigem.ui.settings.SettingsSection?) -> Unit,
    onShowSettingsDialogChange: (Boolean) -> Unit,
    onShowLocalServerOutputDialogChange: (Boolean) -> Unit,
    conversationBackStack: androidx.compose.runtime.snapshots.SnapshotStateList<String>,
    onBeforeSwitchConversation: () -> Unit
) {
    fun openCorePath(path: String, fileScope: ai.antigem.data.core.CoreScope) {
        when (fileScope) {
            ai.antigem.data.core.CoreScope.PHONE -> corePhoneOpener.open(path)
            ai.antigem.data.core.CoreScope.LAB -> coreLabOpener.open(path)
        }
    }
    CoreSidebar(
        visible = coreOpen,
        pull = corePull,
        onClose = { onCoreOpenChange(false) },
        entries = agentEntries,
        viewModel = viewModel,
        conversations = conversations,
        projectPath = currentConv?.workspaceUri
            ?.takeIf { it.isNotBlank() }
            ?.let { ai.antigem.data.remote.HostFileUri.toPath(it) },
        ciProjectPath = activeChatProject?.path?.let { ai.antigem.data.remote.HostFileUri.toPath(it) },
        // the panel closes before any of these run, so Back from them returns to the chat
        onOpenAgentsMenu = { agent ->
            if (agent == null) {
                onFocusedStatusAgentChange(null)
                onStatusMenuOpenChange(true)
            } else {
                onStatusMenuOpenChange(false)
                onFocusedStatusAgentChange(agent)
            }
        },
        onAddBox = {
            ai.antigem.ui.cloud.CloudDesktopActivity.openSetup(context, ai.antigem.ui.cloud.CloudDesktopActivity.TAB_INSTABOX)
        },
        onOpenFile = { path, fileScope, isDir ->
            when {
                isDir -> {
                    ai.antigem.data.files.ExplorerNav.open("screen", path)
                    onNavigateToFiles?.invoke()
                }
                else -> openCorePath(path, fileScope)
            }
        },
        onOpenFolder = { path, _ ->
            ai.antigem.data.files.ExplorerNav.open("screen", path)
            onNavigateToFiles?.invoke()
        },
        onOpenSettings = { section ->
            onRequestedSettingsSectionChange(section)
            onShowSettingsDialogChange(true)
        },
        onOpenChat = { id ->
            onBeforeSwitchConversation()
            conversationBackStack.clear()
            viewModel.selectConversation(id)
        },
        onOpenLogs = { onShowLocalServerOutputDialogChange(true) },
        // the Run tab's scripts live on this phone's shell, not on the bridge machine
        onEditScript = { path -> corePhoneOpener.open(path) }
    )
}

/** The artifacts bottom sheet (its own ModalBottomSheet handles scrim tap and Back press). Extracted from ChatScreen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatArtifactsSheet(
    showArtifactsDrawer: Boolean,
    onShowArtifactsDrawerChange: (Boolean) -> Unit,
    artifacts: List<ai.antigem.domain.model.ArtifactSnapshot>,
    currentConv: ai.antigem.domain.model.Conversation?,
    viewModel: ChatViewModel
) {
    if (showArtifactsDrawer) {
        ModalBottomSheet(
            onDismissRequest = { onShowArtifactsDrawerChange(false) },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = false),
            containerColor = MaterialTheme.colorScheme.surface,
            shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp),
            dragHandle = {
                Box(
                    Modifier
                        .padding(vertical = 10.dp)
                        .size(width = 36.dp, height = 4.dp)
                        .clip(RoundedCornerShape(2.dp))
                        .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.38f))
                )
            }
        ) {
            // the drawer is outside the chat's provider: give it the same Box flag, so a Box artifact downloads from the Box
            CompositionLocalProvider(
                ai.antigem.ui.components.LocalChatIsBox provides (currentConv?.let { viewModel.isBoxChatId(it.id, it.agent) } == true)
            ) {
                ArtifactsDrawerContent(
                    artifacts = artifacts,
                    onClose = { onShowArtifactsDrawerChange(false) },
                    modifier = Modifier.fillMaxWidth().heightIn(max = 520.dp)
                )
            }
        }
    }
}
