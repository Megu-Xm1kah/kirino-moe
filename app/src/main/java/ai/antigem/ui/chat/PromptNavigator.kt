package ai.antigem.ui.chat

import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatMessage
import ai.antigem.i18n.L
import ai.antigem.theme.LocalWindowColors
import ai.antigem.ui.components.accent
import ai.antigem.ui.components.parseAgentPrompt
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FormatListNumbered
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.a11yMinTouchTarget

/**
 * A jump to a prompt pauses "follow the reply" for its chat list ([FollowTail] checks it), so a reply that is still
 * streaming doesn't pull the chat back to the end. Released when the list is back at its end (the user scrolled
 * there, sent a message, or the jump itself landed there), when the next jump starts, or when the chat closes.
 */
internal object PromptJumpHold {
    private var held by mutableStateOf<LazyListState?>(null)

    fun holds(list: LazyListState): Boolean = held === list

    fun hold(list: LazyListState) {
        held = list
    }

    fun release(list: LazyListState) {
        if (held === list) held = null
    }
}

/**
 * The navigator's state, shared with the Prompts chip in the agents' chip rows ([PromptsChip]: they don't have the
 * chat's list). [PromptNavigator] sets [available] and resets it all when the chat changes or closes.
 */
internal object PromptNav {
    /** The chat on screen has rows: the chip shows only then. */
    var available by mutableStateOf(false)
    var listOpen by mutableStateOf(false)
    var arrowsOn by mutableStateOf(false)

    fun reset() {
        available = false
        listOpen = false
        arrowsOn = false
    }
}

/** Same rule as the chat's own "at bottom": the last row (or the working row after it) is on screen. */
private fun isAtEnd(list: LazyListState): Boolean {
    val info = list.layoutInfo
    val total = info.totalItemsCount
    if (total <= 1) return true
    val last = info.visibleItemsInfo.lastOrNull() ?: return false
    return last.index >= total - 2
}

/** The row positions of the prompts in a chat's rows, worked out again only when the rows are a new list. */
private class PromptRows {
    private var rows: List<ChatFeedItem>? = null
    private var positions = IntArray(0)

    fun of(current: List<ChatFeedItem>): IntArray {
        if (current !== rows) {
            // only the user's own prompts: callbacks and cross-agent messages arrive as user rows too
            val mine = current.withIndex().filter { (_, r) -> r is ChatFeedItem.User && !isAgentMessage(r.message.content) }
            val out = IntArray(mine.size)
            mine.forEachIndexed { j, (i, _) -> out[j] = i }
            rows = current
            positions = out
        }
        return positions
    }
}

/** Where the top of the chat is among its prompts: the prompt being read ([current], 1-based, 0 = before the first). */
@Immutable
private data class PromptPosition(val current: Int, val total: Int, val previousRow: Int, val nextRow: Int)

private fun positionOf(prompts: IntArray, topIndex: Int, topOffset: Int): PromptPosition {
    val found = java.util.Arrays.binarySearch(prompts, topIndex)
    // prompts at or above the top row
    val atOrAbove = if (found >= 0) found + 1 else -(found + 1)
    val previousRow = when {
        // a prompt is the top row but scrolled partly away: "previous" brings back its start
        found >= 0 && topOffset > 0 -> prompts[found]
        found >= 0 -> if (found > 0) prompts[found - 1] else -1
        else -> if (atOrAbove > 0) prompts[atOrAbove - 1] else -1
    }
    val nextRow = if (atOrAbove < prompts.size) prompts[atOrAbove] else -1
    return PromptPosition(atOrAbove, prompts.size, previousRow, nextRow)
}

/** What a prompt entry is: the user's own prompt, or one another agent sent (a chat_prompt or a reply_to callback). */
private enum class PromptKind { USER, AGENT }

/** The tone of a callback's status pill; the colors come from the theme in the UI. */
private enum class PromptTone { DONE, WAITING, FAILED, NEUTRAL }

/** Which entries the sheet shows: the user's own, the agents' messages, or both. */
private enum class PromptFilter { MINE, ALL, CALLBACKS }

/** One prompt in the list sheet: a user prompt or a cleaned agent message. */
@Immutable
private class PromptEntry(
    val key: String,
    val kind: PromptKind,
    /** 1-based count among the user's own prompts; 0 for an agent message. */
    val number: Int,
    val text: String,
    val time: String,
    val agentName: String = "",
    val agent: AgentKind? = null,
    val title: String = "",
    val statusLabel: String = "",
    val tone: PromptTone = PromptTone.NEUTRAL,
    val preview: String = "",
    val attachmentLabel: String = ""
)

private val WHITESPACE = Regex("\\s+")

/**
 * Whether a user-role row was sent by another agent (a [ai.antigem.data.chat.ChatMcp] chat_prompt or a reply_to
 * callback) rather than typed here. The quick prefix check keeps ordinary prompts off the regex.
 */
private fun isAgentMessage(content: String): Boolean =
    content.trimStart().startsWith("[from ", ignoreCase = true) && parseAgentPrompt(content) != null

/** "2 images · 1 file" for a prompt's attachments, or "" when it has none. */
private fun attachmentLabelOf(msg: ChatMessage): String {
    if (msg.attachments.isEmpty()) return ""
    val images = msg.attachments.count { it.isImage }
    val files = msg.attachments.size - images
    return buildList {
        if (images > 0) add(if (images == 1) "1 image" else "$images images")
        if (files > 0) add(if (files == 1) "1 file" else "$files files")
    }.joinToString(" · ")
}

private fun entriesOf(rows: List<ChatFeedItem>): List<PromptEntry> {
    val now = System.currentTimeMillis()
    val out = ArrayList<PromptEntry>()
    var number = 0
    for (r in rows) {
        if (r !is ChatFeedItem.User) continue
        val msg = r.message
        val time = if (msg.createdAt > 0) {
            android.text.format.DateUtils.formatSameDayTime(msg.createdAt, now, java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).toString()
        } else ""
        val attachmentLabel = attachmentLabelOf(msg)
        // the same parsing the bubble uses: the "[from …]" tag and callback plumbing are never shown raw
        val agentPrompt = parseAgentPrompt(msg.content)
        if (agentPrompt == null) {
            number++
            // only the start is shown: a long pasted prompt is never scanned whole
            val text = msg.content.take(300).trim().replace(WHITESPACE, " ")
                .ifEmpty { if (msg.attachments.isNotEmpty()) "📎 " + L.chat.promptNav.attachmentOnly else "" }
            out.add(
                PromptEntry(
                    key = r.key,
                    kind = PromptKind.USER,
                    number = number,
                    text = text,
                    time = time,
                    attachmentLabel = if (text.isNotEmpty()) attachmentLabel else ""
                )
            )
            continue
        }
        val callback = agentPrompt.isCallback
        val tone = when {
            agentPrompt.timedOut -> PromptTone.FAILED
            agentPrompt.waiting.isNotBlank() -> PromptTone.WAITING
            agentPrompt.status.contains("busy", ignoreCase = true) ||
                agentPrompt.status.contains("wait", ignoreCase = true) -> PromptTone.WAITING
            callback -> PromptTone.DONE
            else -> PromptTone.NEUTRAL
        }
        val statusLabel = when {
            !callback -> ""
            agentPrompt.timedOut -> L.components.messageBubble.agentTimedOut.replaceFirstChar { it.uppercase() }
            agentPrompt.waiting.isNotBlank() -> "Waiting"
            tone == PromptTone.WAITING -> agentPrompt.status.substringBefore(' ').replaceFirstChar { it.uppercase() }
            else -> "Settled"
        }
        val preview = (if (callback) agentPrompt.latestReply.ifBlank { agentPrompt.waiting } else agentPrompt.body)
            .take(300).trim().replace(WHITESPACE, " ")
        out.add(
            PromptEntry(
                key = r.key,
                kind = PromptKind.AGENT,
                number = 0,
                text = "",
                time = time,
                agentName = agentPrompt.agentName,
                agent = agentPrompt.agent,
                title = if (callback) agentPrompt.title else "",
                statusLabel = statusLabel,
                tone = tone,
                preview = preview,
                attachmentLabel = attachmentLabel
            )
        )
    }
    return out
}

/** Codex and OpenCode load the newest part of a long chat: whether the chat on screen has older prompts not loaded. */
private fun olderPromptsNotLoaded(): Boolean {
    // the screen has no rows yet for the chat's older messages (they come as the list is scrolled up)
    if (FeedWindow.current?.hasAbove == true) return true
    val vm = ChatViewModelHolder.peek() ?: return false
    val conv = vm.currentConversation.value ?: return false
    return when (conv.agent) {
        ai.antigem.domain.model.AgentKind.CODEX -> vm.codexBackend.hasOlderHistory(conv.id)
        ai.antigem.domain.model.AgentKind.DSH -> vm.dshBackend.hasOlderHistory(conv.id)
        ai.antigem.domain.model.AgentKind.OPENCODE -> vm.openCodeBackend.hasOlderHistory(conv.id)
        else -> false
    }
}

/**
 * The chat's prompt navigator, for every agent (they all draw prompts as [ChatFeedItem.User] rows): the list of the
 * user's prompts and the previous / next arrows' pill. [PromptsChip] in the agents' chip rows opens them (tap: the
 * list, long press: the arrows).
 *
 * Costs nothing until used: the prompts are found only when the sheet opens or the arrows are on screen, from the rows
 * already in memory. Its state is its own and [PromptNav]'s (ChatScreen's content lambda is at its capture limit).
 */
@Composable
fun PromptNavigator(
    listState: LazyListState,
    rows: List<ChatFeedItem>,
    arrowsModifier: Modifier
) {
    // the rows as they are now, read on a tap (this composable takes every new list, its parts don't)
    val latestRows = rememberUpdatedState(rows)
    val hasRows = rows.isNotEmpty()
    val cache = remember(listState) { PromptRows() }
    val scope = rememberCoroutineScope()
    val jumpJob = remember(listState) { arrayOfNulls<Job>(1) }

    // leaving the chat (or a new list for it): its list must not stay held, the sheet and arrows close
    DisposableEffect(listState) {
        onDispose {
            PromptJumpHold.release(listState)
            PromptNav.reset()
        }
    }
    // the Prompts chip shows while the chat has rows (runs only when that changes, after the reset above)
    LaunchedEffect(listState, hasRows) { PromptNav.available = hasRows }

    val jumpToRow: (Int) -> Unit = remember(listState) {
        { row: Int ->
            jumpJob[0]?.cancel()
            jumpJob[0] = scope.launch {
                PromptJumpHold.hold(listState)
                listState.scrollToItem(row)
                // after the jump is laid out: at the end already, or wait until the user gets back there
                withFrameNanos { }
                if (!isAtEnd(listState)) snapshotFlow { isAtEnd(listState) }.first { it }
                PromptJumpHold.release(listState)
            }
        }
    }

    // the arrows close once the user is back at the end of the chat (after having left it)
    if (PromptNav.arrowsOn) {
        LaunchedEffect(listState) {
            snapshotFlow { isAtEnd(listState) }.dropWhile { it }.first { it }
            PromptNav.arrowsOn = false
        }
    }

    if (PromptNav.arrowsOn && hasRows) {
        PromptArrows(
            listState = listState,
            rows = latestRows,
            cache = cache,
            modifier = arrowsModifier,
            onJump = jumpToRow,
            onOpenList = { PromptNav.listOpen = true },
            onClose = { PromptNav.arrowsOn = false }
        )
    }

    if (PromptNav.listOpen) {
        PromptListSheet(
            listState = listState,
            rows = latestRows,
            cache = cache,
            onPick = { key ->
                PromptNav.listOpen = false
                // found by key in the rows as they are now (a row may have moved while the sheet was open)
                val row = latestRows.value.indexOfFirst { it.key == key }
                if (row >= 0) {
                    jumpToRow(row)
                    PromptNav.arrowsOn = true
                }
            },
            onDismiss = { PromptNav.listOpen = false }
        )
    }
}

/**
 * The Prompts chip in the agents' chip rows (last: rarely used, a swipe away): tap for the list of the user's
 * prompts, long press for the previous / next arrows. Shown while the chat has rows ([PromptNavigator] says so).
 */
@Composable
fun PromptsChip() {
    if (!PromptNav.available) return
    val haptics = LocalHapticFeedback.current
    ai.antigem.ui.claude.ControlChip(
        text = L.chat.promptNav.prompts,
        icon = Icons.Filled.FormatListNumbered,
        onClick = { PromptNav.listOpen = true },
        onLongClickLabel = L.chat.promptNav.showArrows,
        onLongClick = {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            PromptNav.arrowsOn = true
        }
    )
}

@Composable
private fun PromptArrows(
    listState: LazyListState,
    rows: State<List<ChatFeedItem>>,
    cache: PromptRows,
    modifier: Modifier,
    onJump: (Int) -> Unit,
    onOpenList: () -> Unit,
    onClose: () -> Unit
) {
    // read while the pill is on screen only: a binary search over the prompts' rows, redrawn when the result changes
    val position by remember(listState) {
        derivedStateOf { positionOf(cache.of(rows.value), listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset) }
    }
    val p = position
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 6.dp,
        shadowElevation = 6.dp,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.12f))
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(horizontal = 4.dp)) {
            ArrowButton(Icons.Filled.KeyboardArrowUp, L.chat.promptNav.previousPrompt, enabled = p.previousRow >= 0) { onJump(p.previousRow) }
            // above the first prompt counts as the first (a date row can sit before it)
            val shown = if (p.total == 0) 0 else p.current.coerceAtLeast(1)
            val label = L.chat.promptNav.promptOf(shown, p.total)
            Text(
                text = "$shown/${p.total}",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .a11yMinTouchTarget(LocalTalkBackOn.current)
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(role = Role.Button, onClickLabel = L.chat.promptNav.yourPrompts, onClick = onOpenList)
                    .semantics { contentDescription = label }
                    .padding(horizontal = 6.dp, vertical = 6.dp)
            )
            ArrowButton(Icons.Filled.KeyboardArrowDown, L.chat.promptNav.nextPrompt, enabled = p.nextRow >= 0) { onJump(p.nextRow) }
            ArrowButton(Icons.Filled.Close, L.chat.promptNav.closeArrows, enabled = true, iconSize = 16, onClick = onClose)
        }
    }
}

@Composable
private fun ArrowButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    description: String,
    enabled: Boolean,
    iconSize: Int = 22,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .a11yMinTouchTarget(LocalTalkBackOn.current)
            .size(36.dp)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = description,
            tint = if (enabled) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
            modifier = Modifier.size(iconSize.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PromptListSheet(
    listState: LazyListState,
    rows: State<List<ChatFeedItem>>,
    cache: PromptRows,
    onPick: (key: String) -> Unit,
    onDismiss: () -> Unit
) {
    // from the rows in memory (nothing is fetched); again when a page comes in from the load action below
    val windowColors = LocalWindowColors.current
    val entries = remember(rows.value) { entriesOf(rows.value) }
    val userCount = remember(entries) { entries.count { it.kind == PromptKind.USER } }
    val callbackCount = entries.size - userCount
    // Mine first: the user's own prompts, cleanly numbered. All and Callbacks only when agents wrote in this chat.
    var filter by remember { mutableStateOf(PromptFilter.MINE) }
    var query by remember { mutableStateOf("") }
    val visible = remember(entries, filter, query) {
        val q = query.trim().lowercase()
        entries.filter { e ->
            val byKind = when (filter) {
                PromptFilter.MINE -> e.kind == PromptKind.USER
                PromptFilter.CALLBACKS -> e.kind == PromptKind.AGENT
                PromptFilter.ALL -> true
            }
            byKind && (q.isEmpty() ||
                (e.text + " " + e.title + " " + e.preview + " " + e.agentName).lowercase().contains(q))
        }
    }
    val current = remember {
        positionOf(cache.of(rows.value), listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset).current
    }
    // the prompt being read, by key: its number moves when older prompts come in above it
    val currentKey = remember { entries.firstOrNull { it.kind == PromptKind.USER && it.number == current }?.key }
    val olderNotLoaded = remember(rows.value) { olderPromptsNotLoaded() }
    // the agent holds older messages it can load now (the same question the chat's loader row asks)
    val canLoadOlder = remember(rows.value) {
        val vm = ChatViewModelHolder.peek()
        val id = vm?.currentConversation?.value?.id
        vm != null && id != null && vm.hasOlderToLoad(id)
    }
    // a load was asked for from here: the action shows it until the rows change (or the wait runs out)
    var loadingOlder by remember { mutableStateOf(false) }
    LaunchedEffect(rows.value) { loadingOlder = false }
    LaunchedEffect(loadingOlder) {
        if (loadingOlder) {
            delay(15_000)
            loadingOlder = false
        }
    }
    val sheetList = rememberLazyListState(initialFirstVisibleItemIndex = (current - 3).coerceIn(0, maxOf(0, visible.size - 1)))

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = ai.antigem.ui.components.rememberSheetStateFullUnderTalkBack(),
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        dragHandle = { BottomSheetDefaults.DragHandle() },
        shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp)
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = L.chat.promptNav.yourPrompts,
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() }
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    text = entries.size.toString(),
                    fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
                )
            }
            if (olderNotLoaded) {
                Spacer(Modifier.height(6.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = L.chat.promptNav.olderNotLoaded,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.weight(1f)
                    )
                    if (canLoadOlder) {
                        if (loadingOlder) {
                            CircularProgressIndicator(Modifier.size(12.dp), strokeWidth = 1.5.dp, color = windowColors.primary)
                            Spacer(Modifier.width(6.dp))
                        }
                        TextButton(
                            onClick = load@{
                                val vm = ChatViewModelHolder.peek() ?: return@load
                                val id = vm.currentConversation.value?.id ?: return@load
                                loadingOlder = true
                                vm.loadOlderMessages(id)
                            },
                            enabled = !loadingOlder
                        ) {
                            Text(L.chat.promptNav.loadOlder, fontSize = 12.sp)
                        }
                    }
                }
            }
            // a chat with no agent messages stays minimal: no filter bar at all
            if (callbackCount > 0) {
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    PromptFilterChip("Mine", userCount, filter == PromptFilter.MINE) { filter = PromptFilter.MINE }
                    PromptFilterChip("All", entries.size, filter == PromptFilter.ALL) { filter = PromptFilter.ALL }
                    PromptFilterChip("Callbacks", callbackCount, filter == PromptFilter.CALLBACKS) {
                        filter = PromptFilter.CALLBACKS
                    }
                }
            }
            if (entries.size >= 5) {
                Spacer(Modifier.height(8.dp))
                PromptSearchField(query) { query = it }
            }
            Spacer(Modifier.height(10.dp))
        }
        LazyColumn(
            state = sheetList,
            // top padding: the first (or selected) row never clips against the header or the older banner above
            contentPadding = PaddingValues(start = 12.dp, top = 2.dp, end = 12.dp, bottom = 24.dp)
        ) {
            if (visible.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = "No prompts match",
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 16.dp)
                    )
                }
            }
            itemsIndexed(visible, key = { _, e -> e.key }) { _, e ->
                val isCurrent = e.key == currentKey
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 1.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .then(if (isCurrent) Modifier.background(windowColors.primary.copy(alpha = 0.10f)) else Modifier)
                        .clickable(role = Role.Button) { onPick(e.key) }
                        .padding(horizontal = 8.dp, vertical = 10.dp)
                ) {
                    if (e.kind == PromptKind.USER) {
                        Row(verticalAlignment = Alignment.Top) {
                            Text(
                                text = e.number.toString(),
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = if (isCurrent) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f),
                                modifier = Modifier.width(32.dp)
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = e.text,
                                    fontSize = 14.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                                PromptMeta(e.time, e.attachmentLabel)
                            }
                        }
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            PromptAgentBadge(e.agentName, e.agent)
                            if (e.title.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = e.title,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                            } else {
                                Spacer(Modifier.weight(1f))
                            }
                            if (e.statusLabel.isNotEmpty()) {
                                Spacer(Modifier.width(6.dp))
                                PromptStatusPill(e.statusLabel, e.tone)
                            }
                        }
                        if (e.preview.isNotEmpty()) {
                            Text(
                                text = e.preview,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.75f),
                                modifier = Modifier.padding(top = 3.dp)
                            )
                        }
                        PromptMeta(e.time, e.attachmentLabel)
                    }
                }
            }
        }
    }
}

/** A compact filter pill above the prompt list ("Mine 4", "All 12", "Callbacks 8"). */
@Composable
private fun PromptFilterChip(label: String, count: Int, selected: Boolean, onClick: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val fg = if (selected) windowColors.primary else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(if (selected) windowColors.primary.copy(alpha = 0.16f) else windowColors.fill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        Text(label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1)
        if (count > 0) {
            Spacer(Modifier.width(4.dp))
            Text(count.toString(), fontSize = 11.sp, color = fg.copy(alpha = 0.7f), maxLines = 1)
        }
    }
}

/** The sender of an agent message: a dot and the agent's name in its harness color. */
@Composable
private fun PromptAgentBadge(name: String, agent: AgentKind?) {
    val tint = agent?.accent() ?: MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(tint.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Box(Modifier.size(5.dp).background(tint, CircleShape))
        Spacer(Modifier.width(4.dp))
        Text(name, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = tint, maxLines = 1)
    }
}

/** A callback's state at a glance: Settled, Waiting, Timed out. */
@Composable
private fun PromptStatusPill(label: String, tone: PromptTone) {
    val windowColors = LocalWindowColors.current
    val color = when (tone) {
        PromptTone.DONE -> windowColors.success
        PromptTone.WAITING -> windowColors.warning
        PromptTone.FAILED -> windowColors.danger
        PromptTone.NEUTRAL -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        Text(label, fontSize = 10.sp, fontWeight = FontWeight.SemiBold, color = color, maxLines = 1)
    }
}

/** The time and the attachment count under an entry, when it has either. */
@Composable
private fun PromptMeta(time: String, attachments: String) {
    if (time.isEmpty() && attachments.isEmpty()) return
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        if (time.isNotEmpty()) {
            Text(time, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.5f), maxLines = 1)
        }
        if (time.isNotEmpty() && attachments.isNotEmpty()) Spacer(Modifier.width(8.dp))
        if (attachments.isNotEmpty()) {
            Text(attachments, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f), maxLines = 1)
        }
    }
}

/** A one-line filter field for a long chat's prompt list. */
@Composable
private fun PromptSearchField(value: String, onValueChange: (String) -> Unit) {
    val windowColors = LocalWindowColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(windowColors.fill)
            .padding(horizontal = 10.dp)
            .height(36.dp)
    ) {
        Icon(Icons.Filled.Search, contentDescription = null, tint = windowColors.textSecondary, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(8.dp))
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) {
                Text("Search prompts", color = windowColors.textSecondary, fontSize = 13.5.sp, maxLines = 1)
            }
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 13.5.sp),
                cursorBrush = SolidColor(windowColors.primary),
                modifier = Modifier.fillMaxWidth()
            )
        }
        if (value.isNotEmpty()) {
            Icon(
                Icons.Filled.Close,
                contentDescription = L.common.clear,
                tint = windowColors.textSecondary,
                modifier = Modifier
                    .size(16.dp)
                    .clip(CircleShape)
                    .clickable { onValueChange("") }
            )
        }
    }
}
