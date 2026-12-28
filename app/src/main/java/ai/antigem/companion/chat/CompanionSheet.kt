package ai.antigem.companion.chat

import android.content.Context
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.CloseFullscreen
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.OpenInFull
import androidx.compose.material3.CircularProgressIndicator
import ai.antigem.ui.drawer.FocusMenu as DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.companion.mascot.BundledMascot
import ai.antigem.companion.mascot.CompanionCardStyle
import ai.antigem.companion.mascot.parseCompanionTintColor
import ai.antigem.companion.mascot.BundledMascotResult
import ai.antigem.companion.mascot.MascotActivity
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotSettings
import ai.antigem.companion.mascot.MascotSprite
import ai.antigem.companion.mascot.MascotSpriteSet
import ai.antigem.companion.mascot.rememberCompanionPortrait
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.domain.model.ToolCall
import ai.antigem.i18n.L
import ai.antigem.theme.AppearanceEdge
import ai.antigem.theme.ChatBubbleMaterial
import ai.antigem.theme.ComponentStyles
import ai.antigem.theme.LocalChatFontFamily
import ai.antigem.theme.LocalChatFontTuning
import ai.antigem.theme.LocalWindowColors
import ai.antigem.theme.LocalWindowTheme
import ai.antigem.theme.SurfaceKind
import ai.antigem.theme.SurfaceMaterial
import ai.antigem.theme.appearanceBorder
import ai.antigem.theme.chatBubbleBackground
import ai.antigem.theme.chatBubbleFallbackFill
import ai.antigem.theme.componentMaterial
import ai.antigem.theme.componentOverride
import ai.antigem.theme.componentStyle
import ai.antigem.theme.parseAppearanceBorderColor
import ai.antigem.theme.rememberChatBubbleMaterial
import ai.antigem.theme.rememberSurfaceMaterial
import ai.antigem.theme.resolveComponentShape
import ai.antigem.theme.shouldApplyComponentMaterial
import ai.antigem.theme.wallpaperBackdropMaterial
import ai.antigem.theme.withFontTuning
import ai.antigem.ui.components.MarkdownContent
import ai.antigem.ui.components.a11yMinTouchTarget
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.abs
import kotlin.math.roundToInt

/** True when [CompanionSheet] is hosted inside the translucent system-wide overlay activity. */
val LocalCompanionOverlayMode = compositionLocalOf { false }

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

private const val COMPANION_CONTEXT_CLOSING_TAG = "</companion_context>"
private const val RUNTIME_STATE_OPEN_TAG = "<runtime_state>"
private const val RUNTIME_STATE_CLOSE_TAG = "</runtime_state>"

private val COMPANION_LEADING_THOUGHT_PREFIX = Regex(
    pattern = """^(?:\s*(?:<!--\s*thought\b[^>]*-->.*?<!--\s*/thought\s*-->|<(think|thought|thinking)\b[^>]*>.*?</\1\s*>)\s*)+""",
    options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)

private val COMPANION_ASSISTANT_SECTION_TAG_PREFIX = Regex(
    pattern = """^\s*(?:\[(?:ANSWER|DONE|UPDATE|NOTE|NEXT|PLAN|VERIFY|EXECUTE|ASSUME|RISK|DEFER|FAIL|BLOCKED|QUESTION)\]\s*)+""",
    option = RegexOption.IGNORE_CASE
)

private val COMPANION_ANY_THOUGHT_COMMENT_BLOCK = Regex(
    pattern = """<!--\s*thought\b[^>]*-->.*?(?:<!--\s*/thought\s*-->|\z)""",
    options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)

private val COMPANION_ANY_THOUGHT_COMMENT_TAG = Regex(
    pattern = """<!--\s*/?thought\b[^>]*-->""",
    option = RegexOption.IGNORE_CASE
)

private val COMPANION_ANY_THINK_TAG_BLOCK = Regex(
    pattern = """<(think|thought|thinking)\b[^>]*>.*?(?:</\1\s*>|\z)""",
    options = setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)

private val COMPANION_TOOL_CALL_COMMENT = Regex(
    pattern = """<!--\s*tool_call\b[^>]*-->""",
    option = RegexOption.IGNORE_CASE
)

/**
 * Formats an assistant message body for [CompanionSheet]:
 * - Always strips raw `<!-- tool_call:... -->` HTML comment markers so they never leak into prose.
 * - When [showThinking] is false, strips thought/think blocks cleanly so `Thought for ...` cards stay hidden.
 * - Strips stray leading engineering section tags via [stripCompanionAssistantPrefix].
 */
internal fun formatCompanionAssistantContent(content: String, showThinking: Boolean): String {
    var text = content.replace(COMPANION_TOOL_CALL_COMMENT, "")
    if (!showThinking) {
        text = text
            .replace(COMPANION_ANY_THOUGHT_COMMENT_BLOCK, "")
            .replace(COMPANION_ANY_THOUGHT_COMMENT_TAG, "")
            .replace(COMPANION_ANY_THINK_TAG_BLOCK, "")
    }
    text = text.replace(Regex("\n{3,}"), "\n\n").trim()
    if (text.isEmpty()) return ""
    return stripCompanionAssistantPrefix(text).trim()
}

/**
 * Strips stray leading engineering section tags (such as `[ANSWER]` or `[DONE]`) from assistant
 * replies so companion messages read as natural prose. Any leading thought blocks are preserved
 * verbatim so Kirino's collapsible thought UI keeps working; tags appearing mid-sentence are
 * preserved, and tag-only prose is returned unchanged rather than blanking the bubble.
 */
internal fun stripCompanionAssistantPrefix(content: String): String {
    val thoughtEnd = COMPANION_LEADING_THOUGHT_PREFIX.find(content)?.let { it.range.last + 1 } ?: 0
    val prefix = content.substring(0, thoughtEnd)
    val rest = content.substring(thoughtEnd)
    val match = COMPANION_ASSISTANT_SECTION_TAG_PREFIX.find(rest) ?: return content
    val strippedRest = rest.substring(match.range.last + 1)
    return if (strippedRest.isBlank()) content else prefix + strippedRest
}

/**
 * Hides the injected companion context wrapper and live runtime state block from a user bubble.
 *
 * Messages sent with the first fresh turn may be prefixed with the persona/context block ending in
 * `</companion_context>`, and any turn may start with (or follow `</companion_context>` with) a
 * `<runtime_state>...</runtime_state>` digest. Both leading injected blocks (case-insensitive) and
 * surrounding whitespace are removed so only the user's real message is displayed. Literal mentions of
 * `</companion_context>` or `</runtime_state>` mid-sentence in a normal user message are preserved; a
 * prefix-only message becomes blank instead of throwing.
 */
internal fun stripCompanionContextPrefix(content: String): String {
    var remaining = content
    var stripped = false

    val trimmed = remaining.trimStart()
    val hasContextPrefix = trimmed.startsWith("<companion_context>", ignoreCase = true) ||
        trimmed.startsWith("You are Gemini Chan", ignoreCase = true)
    if (hasContextPrefix) {
        val closeIndex = remaining.indexOf(COMPANION_CONTEXT_CLOSING_TAG, ignoreCase = true)
        if (closeIndex >= 0) {
            remaining = remaining.substring(closeIndex + COMPANION_CONTEXT_CLOSING_TAG.length)
            stripped = true
        }
    }

    val afterContextTrimmed = remaining.trimStart()
    if (afterContextTrimmed.startsWith(RUNTIME_STATE_OPEN_TAG, ignoreCase = true)) {
        val closeIndex = afterContextTrimmed.indexOf(RUNTIME_STATE_CLOSE_TAG, ignoreCase = true)
        if (closeIndex >= 0) {
            remaining = afterContextTrimmed.substring(closeIndex + RUNTIME_STATE_CLOSE_TAG.length)
            stripped = true
        }
    }

    return if (stripped) remaining.trim() else content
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
 *
 * The header Info sidebar reads [LocalCompanionSidebarState], provided by the caller around this sheet;
 * its defaults render an empty, inactive panel.
 */
@Composable
fun CompanionSheet(
    session: CompanionSession,
    draftHolder: CompanionDraftHolder?,
    snapshot: CompanionActivitySnapshot?,
    requests: CompanionRequests? = null,
    onDismiss: () -> Unit,
    mascotActivity: MascotActivity = MascotActivity(),
    onResetSession: (() -> Unit)? = null
) {
    // Everything below is recreated per session, so error/draft/list state from a previous session never flashes.
    key(session) {
        val localDraft = remember { CompanionDraftHolder() }
        CompanionSheetContent(session, draftHolder ?: localDraft, snapshot, requests, onDismiss, mascotActivity, onResetSession)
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
    mascotActivity: MascotActivity,
    onResetSession: (() -> Unit)?
) {
    val windowColors = LocalWindowColors.current
    val appearance = LocalWindowTheme.current.appearance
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

    val listState = rememberLazyListState()
    val talkBackOn = rememberTalkBackOn()
    val mascotSettings = MascotPreferences.current()
    val showThinking = mascotSettings.showSheetThinking
    val showToolCalls = mascotSettings.showSheetToolCalls
    val onUpdateMascotSettings: (MascotSettings) -> Unit = { MascotPreferences.update(context, it) }
    val mascotSizeDp = mascotSettings.sizeDp
    val reducedMotion = rememberCompanionSystemReducedMotion() || mascotSettings.quiet
    // Only user/assistant text (and assistant tool-call messages when enabled) reach the UI and scroll logic.
    val visibleMessages = messages.filter {
        when (it.role) {
            MessageRole.USER -> it.content.isNotBlank()
            MessageRole.ASSISTANT -> it.content.isNotBlank() || (showToolCalls && it.toolCalls.isNotEmpty())
            else -> false
        }
    }
    var expanded by remember { mutableStateOf(false) }
    var infoOpen by remember { mutableStateOf(false) }
    val sidebarState = LocalCompanionSidebarState.current
    var mascotSprite by remember { mutableStateOf<MascotSpriteSet?>(null) }
    val portrait = rememberCompanionPortrait()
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
        when {
            infoOpen -> infoOpen = false
            expanded -> expanded = false
            else -> onDismiss()
        }
    }

    val isOverlayMode = LocalCompanionOverlayMode.current
    val cardStyle = appearance?.chat
    val cardShape = RoundedCornerShape(mascotSettings.cardCornerDp.dp)
    val themeCardOpacity = cardStyle?.opacity?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 1f
    val cardOpacity = mascotSettings.cardOpacity * themeCardOpacity
    val cardLook = mascotSettings.cardStyle
    val cardTint = parseCompanionTintColor(mascotSettings.cardTintHex)
    val cardAccent = cardTint ?: windowColors.primary
    val cardBaseSurface = cardTint?.copy(alpha = 0.14f)?.compositeOver(windowColors.surface) ?: windowColors.surface
    val cardFillColor = when (cardLook) {
        CompanionCardStyle.GLASS ->
            cardAccent.copy(alpha = 0.08f)
                .compositeOver(cardBaseSurface.copy(alpha = cardOpacity.coerceAtLeast(0.72f)))
        CompanionCardStyle.SOLID -> cardBaseSurface.copy(alpha = (cardOpacity + 0.08f).coerceAtMost(1f))
        CompanionCardStyle.MINIMAL ->
            (cardTint?.copy(alpha = 0.08f)?.compositeOver(windowColors.background) ?: windowColors.background)
                .copy(alpha = (cardOpacity * 0.96f).coerceAtLeast(0.45f))
    }
    val cardBorderColor = when (cardLook) {
        CompanionCardStyle.GLASS -> cardAccent.copy(alpha = 0.35f)
        CompanionCardStyle.SOLID -> cardTint?.copy(alpha = 0.55f) ?: windowColors.border
        CompanionCardStyle.MINIMAL -> (cardTint ?: windowColors.border).copy(alpha = 0.4f)
    }
    val cardScrimBlurDp = mascotSettings.featherDp
    val cardScrimColor = windowColors.background
    val cardElevation = when (cardLook) {
        CompanionCardStyle.GLASS -> 16.dp
        CompanionCardStyle.SOLID -> 10.dp
        CompanionCardStyle.MINIMAL -> 4.dp
    }
    val cardHorizontalPadding = if (cardLook == CompanionCardStyle.MINIMAL) 14.dp else 18.dp
    val cardBottomPadding = if (cardLook == CompanionCardStyle.MINIMAL) 10.dp else 14.dp
    val entrance = remember { Animatable(if (reducedMotion) 1f else 0f) }
    LaunchedEffect(reducedMotion) {
        if (reducedMotion) {
            entrance.snapTo(1f)
        } else {
            entrance.animateTo(
                1f,
                spring(dampingRatio = .82f, stiffness = 420f)
            )
        }
    }
    val perchTopPadding = (mascotSizeDp * 0.55f).dp
    val cardHeaderTopPadding = (mascotSizeDp * 0.5f).dp

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val maxCardHeight = maxHeight * mascotSettings.cardHeightFraction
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
                        portrait = portrait,
                        mascotActivity = mascotActivity,
                        mascotSettings = mascotSettings,
                        onUpdateMascotSettings = onUpdateMascotSettings,
                        onResetSession = onResetSession,
                        expanded = true,
                        infoOpen = infoOpen,
                        onToggleInfo = { infoOpen = !infoOpen },
                        onToggleExpanded = { expanded = false },
                        onDismiss = onDismiss,
                        talkBackOn = talkBackOn,
                        reducedMotion = reducedMotion,
                        compact = true
                    )
                    if (snapshot != null) {
                        CompanionActivityHeader(snapshot)
                    }
                    CompanionInfoPanel(
                        state = sidebarState,
                        visible = infoOpen,
                        expanded = true,
                        maxHeight = 340.dp,
                        accent = cardAccent,
                        reducedMotion = reducedMotion,
                        talkBackOn = talkBackOn,
                        onResetSession = onResetSession
                    )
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
                        fillAvailable = true,
                        expanded = true,
                        cardAccent = cardAccent,
                        showThinking = showThinking,
                        showToolCalls = showToolCalls,
                        onResetSession = onResetSession
                    )
                }
            }
        } else {
            val backdropAlpha = mascotSettings.withFocus().focusDim
            val bounds = if (isOverlayMode) null else LocalGlassBounds.current
            androidx.compose.runtime.DisposableEffect(bounds) {
                onDispose { bounds?.value = androidx.compose.ui.geometry.Rect.Zero }
            }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = backdropAlpha))
                    .clickable(
                        interactionSource = scrimInteraction,
                        indication = null,
                        onClick = onDismiss
                    )
            )
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .graphicsLayer {
                        val progress = entrance.value
                        val scale = 0.94f + 0.06f * progress
                        scaleX = scale
                        scaleY = scale
                        translationY = 24.dp.toPx() * (1f - progress)
                        alpha = progress.coerceIn(0f, 1f)
                    }
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(horizontal = 12.dp)
                    .padding(bottom = 10.dp)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = perchTopPadding)
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = (maxCardHeight - perchTopPadding).coerceAtLeast(120.dp))
                            .onGloballyPositioned { bounds?.value = it.boundsInRoot() }
                            .companionFrostedScrim(cardScrimBlurDp, cardScrimColor)
                            .clickable(
                                interactionSource = cardInteraction,
                                indication = null,
                                onClick = {}
                            )
                            .appearanceBorder(
                                style = cardStyle,
                                edge = AppearanceEdge.COMPONENT,
                                shape = cardShape,
                                fallbackColor = cardBorderColor,
                                fallbackWidth = 1.dp
                            ),
                        shape = cardShape,
                        color = cardFillColor,
                        contentColor = windowColors.onBackground,
                        tonalElevation = 0.dp,
                        shadowElevation = cardElevation
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = cardHorizontalPadding)
                                .padding(top = cardHeaderTopPadding, bottom = cardBottomPadding)
                        ) {
                            CompanionSheetHeader(
                                mascotSprite = null,
                                portrait = null,
                                mascotActivity = mascotActivity,
                                mascotSettings = mascotSettings,
                                onUpdateMascotSettings = onUpdateMascotSettings,
                                onResetSession = onResetSession,
                                expanded = false,
                                infoOpen = infoOpen,
                                onToggleInfo = { infoOpen = !infoOpen },
                                onToggleExpanded = { expanded = true },
                                onDismiss = onDismiss,
                                talkBackOn = talkBackOn,
                                reducedMotion = reducedMotion,
                                compact = false
                            )
                            if (snapshot != null) {
                                CompanionActivityHeader(snapshot)
                            }
                            CompanionInfoPanel(
                                state = sidebarState,
                                visible = infoOpen,
                                expanded = false,
                                maxHeight = (maxCardHeight - perchTopPadding - 180.dp).coerceIn(96.dp, 200.dp),
                                accent = cardAccent,
                                reducedMotion = reducedMotion,
                                talkBackOn = talkBackOn,
                                onResetSession = onResetSession
                            )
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
                                fillAvailable = false,
                                expanded = false,
                                cardAccent = cardAccent,
                                showThinking = showThinking,
                                showToolCalls = showToolCalls,
                                onResetSession = onResetSession
                            )
                        }
                    }
                }
                if (mascotSprite != null) {
                    MascotSprite(
                        sprite = mascotSprite,
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .size(mascotSizeDp.dp),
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
    portrait: ImageBitmap?,
    mascotActivity: MascotActivity,
    mascotSettings: MascotSettings,
    onUpdateMascotSettings: (MascotSettings) -> Unit,
    onResetSession: (() -> Unit)?,
    expanded: Boolean,
    infoOpen: Boolean,
    onToggleInfo: () -> Unit,
    onToggleExpanded: () -> Unit,
    onDismiss: () -> Unit,
    talkBackOn: Boolean,
    reducedMotion: Boolean,
    compact: Boolean
) {
    val windowColors = LocalWindowColors.current
    var gearOpen by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (compact) {
            if (portrait != null) {
                Image(
                    bitmap = portrait,
                    contentDescription = L.settings.mascot.title,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(36.dp)
                        .clip(CircleShape)
                        .border(1.dp, windowColors.primary.copy(alpha = 0.35f), CircleShape)
                )
            } else if (mascotSprite != null) {
                MascotSprite(
                    sprite = mascotSprite,
                    modifier = Modifier
                        .padding(end = 8.dp)
                        .size(36.dp),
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
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() }
        )
        Box {
            IconButton(
                onClick = { gearOpen = !gearOpen },
                modifier = Modifier.a11yMinTouchTarget(talkBackOn)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = L.common.settings,
                    tint = if (gearOpen) windowColors.primary else windowColors.onBackground.copy(alpha = 0.75f)
                )
            }
            DropdownMenu(
                expanded = gearOpen,
                onDismissRequest = { gearOpen = false },
                containerColor = windowColors.surface,
                shape = RoundedCornerShape(14.dp),
                border = BorderStroke(1.dp, windowColors.border.copy(alpha = 0.4f)),
                modifier = Modifier
                    .width(276.dp)
                    .heightIn(max = 480.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateMascotSettings(mascotSettings.copy(showSheetThinking = !mascotSettings.showSheetThinking))
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Show thinking",
                        fontSize = 13.sp,
                        color = windowColors.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = mascotSettings.showSheetThinking,
                        onCheckedChange = {
                            onUpdateMascotSettings(mascotSettings.copy(showSheetThinking = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateMascotSettings(mascotSettings.copy(showSheetToolCalls = !mascotSettings.showSheetToolCalls))
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Show tool calls",
                        fontSize = 13.sp,
                        color = windowColors.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = mascotSettings.showSheetToolCalls,
                        onCheckedChange = {
                            onUpdateMascotSettings(mascotSettings.copy(showSheetToolCalls = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateMascotSettings(mascotSettings.copy(soundEffectsEnabled = !mascotSettings.soundEffectsEnabled))
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Sound effects",
                        fontSize = 13.sp,
                        color = windowColors.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = mascotSettings.soundEffectsEnabled,
                        onCheckedChange = {
                            onUpdateMascotSettings(mascotSettings.copy(soundEffectsEnabled = it))
                        }
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateMascotSettings(mascotSettings.copy(playfulRoamEnabled = !mascotSettings.playfulRoamEnabled))
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Playful roam",
                        fontSize = 13.sp,
                        color = windowColors.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = mascotSettings.playfulRoamEnabled,
                        onCheckedChange = {
                            onUpdateMascotSettings(mascotSettings.copy(playfulRoamEnabled = it))
                        }
                    )
                }
                val effectiveFocus = mascotSettings.withFocus()
                val manual = if (!mascotSettings.inheritFocus) mascotSettings else mascotSettings.copy(
                    inheritFocus = false, blurOverlayBackground = effectiveFocus.blurOverlayBackground,
                    overlayBackgroundBlurDp = effectiveFocus.overlayBackgroundBlurDp, focusDim = effectiveFocus.focusDim)
                val choices = listOf(
                    L.workspacePanel.clearCard to manual.copy(blurOverlayBackground = false, cardBlurDp = 0f, focusDim = 0f, featherDp = 0f),
                    L.workspacePanel.frostCard to manual.copy(blurOverlayBackground = false, cardBlurDp = 24f,
                        focusDim = .12f, cardOpacity = .64f, cardStyle = CompanionCardStyle.GLASS),
                    L.workspacePanel.spotCard to manual.copy(blurOverlayBackground = false, cardBlurDp = 0f, focusDim = .62f),
                    L.workspacePanel.deepCard to manual.copy(blurOverlayBackground = true, overlayBackgroundBlurDp = 30f,
                        focusDim = .62f, cardOpacity = .94f),
                    L.workspacePanel.glass to manual.copy(blurOverlayBackground = true, overlayBackgroundBlurDp = 12f,
                        cardBlurDp = 28f, focusDim = .25f, cardOpacity = .55f, cardStyle = CompanionCardStyle.GLASS),
                    L.workspacePanel.customCard to manual
                )
                choices.chunked(3).forEach { group ->
                    Row(Modifier.fillMaxWidth()) {
                        for ((label, next) in group) TextButton({ onUpdateMascotSettings(next) }, Modifier.weight(1f)) {
                            Text(label, fontSize = 11.sp)
                        }
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(L.workspacePanel.overlayFocus + " · " + L.workspacePanel.base, Modifier.weight(1f))
                    androidx.compose.material3.Switch(mascotSettings.inheritFocus, {
                        onUpdateMascotSettings(mascotSettings.copy(inheritFocus = it,
                            focusDim = effectiveFocus.focusDim, overlayBackgroundBlurDp = effectiveFocus.overlayBackgroundBlurDp,
                            blurOverlayBackground = effectiveFocus.blurOverlayBackground))
                    })
                }
                Text("${L.workspacePanel.dim} · ${(effectiveFocus.focusDim * 100).roundToInt()}%")
                Slider(value = effectiveFocus.focusDim, valueRange = 0f..0.8f, onValueChange = {
                    onUpdateMascotSettings(manual.copy(focusDim = it))
                })
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            onUpdateMascotSettings(manual.copy(blurOverlayBackground = !effectiveFocus.blurOverlayBackground))
                        }
                        .padding(horizontal = 14.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Blur background",
                        fontSize = 13.sp,
                        color = windowColors.onBackground,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(
                        checked = effectiveFocus.blurOverlayBackground,
                        onCheckedChange = {
                            onUpdateMascotSettings(manual.copy(blurOverlayBackground = it))
                        }
                    )
                }
                if (effectiveFocus.blurOverlayBackground) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 2.dp)
                    ) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "BG Blur",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = windowColors.textSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${effectiveFocus.overlayBackgroundBlurDp.roundToInt()} dp",
                                fontSize = 11.sp,
                                color = windowColors.textSecondary
                            )
                        }
                        Slider(
                            value = effectiveFocus.overlayBackgroundBlurDp.coerceIn(0f, 32f),
                            onValueChange = { raw ->
                                val bounded = raw.roundToInt().toFloat().coerceIn(0f, 32f)
                                if (bounded != effectiveFocus.overlayBackgroundBlurDp) {
                                    onUpdateMascotSettings(mascotSettings.copy(inheritFocus = false, blurOverlayBackground = true,
                                        focusDim = effectiveFocus.focusDim, overlayBackgroundBlurDp = bounded))
                                }
                            },
                            valueRange = 0f..32f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                HorizontalDivider(
                    color = windowColors.border.copy(alpha = 0.3f),
                    modifier = Modifier.padding(vertical = 4.dp)
                )
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = L.settings.mascot.cardStyle,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CompanionCardStyle.entries.forEach { style ->
                            val selected = mascotSettings.cardStyle == style
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) windowColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) windowColors.primary.copy(alpha = 0.7f)
                                    else windowColors.border.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        if (!selected) onUpdateMascotSettings(mascotSettings.copy(cardStyle = style))
                                    }
                            ) {
                                Text(
                                    text = when (style) {
                                        CompanionCardStyle.GLASS -> L.settings.mascot.cardStyleGlass
                                        CompanionCardStyle.SOLID -> L.settings.mascot.cardStyleSolid
                                        CompanionCardStyle.MINIMAL -> L.settings.mascot.cardStyleMinimal
                                    },
                                    fontSize = 11.5.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) windowColors.primary else windowColors.onBackground,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    // Live Opacity slider (45% - 100%)
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "Opacity",
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = windowColors.textSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${(mascotSettings.cardOpacity * 100).roundToInt()}%",
                                fontSize = 11.sp,
                                color = windowColors.textSecondary
                            )
                        }
                        Slider(
                            value = mascotSettings.cardOpacity.coerceIn(0.45f, 1f),
                            onValueChange = { raw ->
                                val bounded = ((raw * 100).roundToInt() / 100f).coerceIn(0.45f, 1f)
                                if (bounded != mascotSettings.cardOpacity) {
                                    onUpdateMascotSettings(mascotSettings.copy(cardOpacity = bounded))
                                }
                            },
                            valueRange = 0.45f..1f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    Text("${L.workspacePanel.cardFeather} · ${mascotSettings.featherDp.roundToInt()} dp")
                    Slider(value = mascotSettings.featherDp, valueRange = 0f..28f, onValueChange = {
                        onUpdateMascotSettings(mascotSettings.copy(featherDp = it))
                    })
                    // Live Blur slider (0 - 28 dp)
                    Column {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = L.workspacePanel.cardFrost,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = windowColors.textSecondary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = "${mascotSettings.cardBlurDp.roundToInt()} dp",
                                fontSize = 11.sp,
                                color = windowColors.textSecondary
                            )
                        }
                        Slider(
                            value = mascotSettings.cardBlurDp.coerceIn(0f, 28f),
                            onValueChange = { raw ->
                                val bounded = raw.roundToInt().toFloat().coerceIn(0f, 28f)
                                if (bounded != mascotSettings.cardBlurDp) {
                                    onUpdateMascotSettings(mascotSettings.copy(cardBlurDp = bounded))
                                }
                            },
                            valueRange = 0f..28f,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    // Live Tint color swatches
                    Text(
                        text = "Tint",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val tints = listOf(
                            "" to "None",
                            "#7C5CFF" to "Lavender",
                            "#EC4899" to "Rose",
                            "#38BDF8" to "Sky",
                            "#34D399" to "Mint",
                            "#F59E0B" to "Amber"
                        )
                        tints.forEach { (hex, _) ->
                            val selected = mascotSettings.cardTintHex.equals(hex, ignoreCase = true)
                            val swatch = parseCompanionTintColor(hex)
                            Box(
                                modifier = Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(swatch ?: windowColors.background)
                                    .border(
                                        width = if (selected) 2.dp else 1.dp,
                                        color = if (selected) windowColors.primary else windowColors.border.copy(alpha = 0.5f),
                                        shape = CircleShape
                                    )
                                    .clickable {
                                        if (!selected) onUpdateMascotSettings(mascotSettings.copy(cardTintHex = hex))
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (swatch == null) {
                                    Text("×", fontSize = 11.sp, color = windowColors.textSecondary)
                                }
                            }
                        }
                    }

                    // Live Height presets (Compact / Medium / Tall)
                    Text(
                        text = "Height",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val heights = listOf(
                            "Compact" to 0.48f,
                            "Medium" to 0.62f,
                            "Tall" to 0.78f
                        )
                        heights.forEach { (label, frac) ->
                            val selected = abs(mascotSettings.cardHeightFraction - frac) < 0.03f
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) windowColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) windowColors.primary.copy(alpha = 0.7f)
                                    else windowColors.border.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        onUpdateMascotSettings(mascotSettings.copy(cardHeightFraction = frac))
                                    }
                            ) {
                                Text(
                                    text = label,
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) windowColors.primary else windowColors.onBackground,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }

                    // Live Corner roundness presets (16 / 24 / 32 dp)
                    Text(
                        text = "Corners",
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = windowColors.textSecondary
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        val corners = listOf(16f, 24f, 32f)
                        corners.forEach { dp ->
                            val selected = abs(mascotSettings.cardCornerDp - dp) < 1f
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = if (selected) windowColors.primary.copy(alpha = 0.16f) else Color.Transparent,
                                border = BorderStroke(
                                    1.dp,
                                    if (selected) windowColors.primary.copy(alpha = 0.7f)
                                    else windowColors.border.copy(alpha = 0.4f)
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable {
                                        onUpdateMascotSettings(mascotSettings.copy(cardCornerDp = dp))
                                    }
                            ) {
                                Text(
                                    text = "${dp.toInt()}dp",
                                    fontSize = 11.sp,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                                    color = if (selected) windowColors.primary else windowColors.onBackground,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 4.dp, vertical = 6.dp)
                                )
                            }
                        }
                    }
                }
                if (onResetSession != null) {
                    HorizontalDivider(
                        color = windowColors.border.copy(alpha = 0.3f),
                        modifier = Modifier.padding(vertical = 4.dp)
                    )
                    DropdownMenuItem(
                        text = {
                            Text(
                                text = L.components.terminalSessionsDrawer.newSession,
                                fontSize = 13.sp,
                                color = windowColors.onBackground
                            )
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Outlined.Refresh,
                                contentDescription = null,
                                tint = windowColors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        },
                        onClick = {
                            gearOpen = false
                            onResetSession()
                        }
                    )
                }
            }
        }
        IconToggleButton(
            checked = infoOpen,
            onCheckedChange = { onToggleInfo() },
            modifier = Modifier.a11yMinTouchTarget(talkBackOn)
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = L.settings.companionSheet.infoToggle,
                tint = if (infoOpen) windowColors.primary else windowColors.onBackground.copy(alpha = 0.75f)
            )
        }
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
    fillAvailable: Boolean,
    expanded: Boolean,
    cardAccent: Color,
    showThinking: Boolean,
    showToolCalls: Boolean,
    onResetSession: (() -> Unit)?
) {
    val windowColors = LocalWindowColors.current
    val appearance = LocalWindowTheme.current.appearance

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
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = if (onResetSession != null) 4.dp else 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = message,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = windowColors.danger,
                    modifier = Modifier
                        .weight(1f)
                        .padding(vertical = 5.dp)
                )
                if (onResetSession != null) {
                    TextButton(onClick = onResetSession) {
                        Text(
                            text = L.components.terminalSessionsDrawer.newSession,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = windowColors.danger
                        )
                    }
                }
            }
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
                CompanionQuickActions(
                    enabled = canSend && !hasPendingRequests,
                    onPick = { session.send(it) }
                )
            }
        }
        items(visibleMessages, key = { it.id }) { message ->
            CompanionMessageRow(
                message = message,
                showThinking = showThinking,
                showToolCalls = showToolCalls
            )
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
    val composerOverride = appearance?.componentOverride(ComponentStyles.COMPOSER)
    val composerStyle = appearance?.componentStyle(ComponentStyles.COMPOSER)
    val chatMaterial = rememberSurfaceMaterial(SurfaceKind.CHAT)
    val composerShape = resolveComponentShape(
        composerStyle?.cornerDp,
        chatMaterial.cornerDp?.let { RoundedCornerShape(it) } ?: RoundedCornerShape(18.dp)
    )
    val themeComposerBorder = parseAppearanceBorderColor(composerStyle?.borderColor)
        ?: windowColors.border.copy(alpha = 0.65f)
    val composerBorderWidth = composerStyle?.borderDp?.let { it.dp } ?: chatMaterial.borderDp ?: 1.dp
    val composerUsesComponentMaterial = shouldApplyComponentMaterial(
        hasRawOverride = composerOverride != null,
        tintColor = composerStyle?.tintColor
    )
    val floatingComposerFill = cardAccent.copy(alpha = 0.08f)
        .compositeOver(windowColors.background.copy(alpha = 0.58f))
    val floatingComposerBorder = BorderStroke(1.dp, cardAccent.copy(alpha = 0.28f))
    val composerSurfaceColor = if (expanded) {
        if (composerUsesComponentMaterial || chatMaterial.customized) Color.Transparent else windowColors.card
    } else {
        floatingComposerFill
    }
    val composerModifier = if (expanded) {
        when {
            composerUsesComponentMaterial -> Modifier.componentMaterial(
                key = ComponentStyles.COMPOSER,
                shape = composerShape,
                fallbackFill = windowColors.card,
                fallbackWidth = composerBorderWidth
            )
            chatMaterial.customized -> Modifier
                .wallpaperBackdropMaterial(
                    surface = SurfaceKind.CHAT,
                    shape = composerShape,
                    fill = windowColors.card,
                    opacity = chatMaterial.opacity,
                    borderWidth = 0.dp,
                    borderColor = Color.Transparent,
                    blurDp = chatMaterial.blurDp
                )
                .appearanceBorder(
                    style = composerStyle,
                    edge = AppearanceEdge.COMPONENT,
                    shape = composerShape,
                    fallbackColor = themeComposerBorder,
                    fallbackWidth = composerBorderWidth
                )
            else -> Modifier.appearanceBorder(
                style = composerStyle,
                edge = AppearanceEdge.COMPONENT,
                shape = composerShape,
                fallbackColor = themeComposerBorder,
                fallbackWidth = composerBorderWidth
            )
        }
    } else {
        Modifier
    }

    Spacer(Modifier.height(8.dp))
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Bottom
    ) {
        Surface(
            modifier = Modifier
                .weight(1f)
                .then(composerModifier),
            shape = composerShape,
            color = composerSurfaceColor,
            border = if (expanded) null else floatingComposerBorder
        ) {
            OutlinedTextField(
                value = draftHolder.text,
                onValueChange = { draftHolder.text = it },
                modifier = Modifier.fillMaxWidth(),
                placeholder = {
                    Text(
                        text = L.settings.companionSheet.placeholder,
                        fontSize = 14.sp,
                        color = windowColors.textSecondary
                    )
                },
                maxLines = 4,
                shape = composerShape,
                textStyle = companionChatBodyStyle(
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = windowColors.onBackground
                ),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = windowColors.onBackground,
                    unfocusedTextColor = windowColors.onBackground,
                    focusedContainerColor = Color.Transparent,
                    unfocusedContainerColor = Color.Transparent,
                    disabledContainerColor = Color.Transparent,
                    focusedBorderColor = Color.Transparent,
                    unfocusedBorderColor = Color.Transparent,
                    disabledBorderColor = Color.Transparent,
                    cursorColor = windowColors.primary
                )
            )
        }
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

private val COMPANION_QUICK_ACTIONS = listOf("Hey Gemini Chan!", "What's running?", "Check my session")

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompanionQuickActions(enabled: Boolean, onPick: (String) -> Unit) {
    val windowColors = LocalWindowColors.current
    FlowRow(
        modifier = Modifier
            .fillMaxWidth()
            .padding(bottom = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        COMPANION_QUICK_ACTIONS.forEach { label ->
            val tint = if (enabled) windowColors.primary else windowColors.textSecondary
            Surface(
                shape = RoundedCornerShape(16.dp),
                color = tint.copy(alpha = 0.12f),
                border = BorderStroke(1.dp, tint.copy(alpha = 0.3f)),
                modifier = Modifier.clickable(enabled = enabled) { onPick(label) }
            ) {
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.Medium,
                    color = tint,
                    maxLines = 1,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 7.dp)
                )
            }
        }
    }
}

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
private fun companionChatBodyStyle(fontSize: TextUnit, lineHeight: TextUnit, color: Color): TextStyle {
    val tuning = LocalChatFontTuning.current
    val family = LocalChatFontFamily.current
    return remember(fontSize, lineHeight, color, tuning, family) {
        TextStyle(fontSize = fontSize, lineHeight = lineHeight, color = color)
            .withFontTuning(tuning, family)
    }
}

@Composable
private fun Modifier.companionBubbleAppearance(bubbleMaterial: ChatBubbleMaterial): Modifier {
    val appearance = LocalWindowTheme.current.appearance
    val rawOverride = appearance?.componentOverride(ComponentStyles.BUBBLES)
    val style = appearance?.componentStyle(ComponentStyles.BUBBLES)
    if (!shouldApplyComponentMaterial(rawOverride != null, style?.tintColor)) {
        return this.chatBubbleBackground(bubbleMaterial)
    }
    val shape = resolveComponentShape(style?.cornerDp, SurfaceMaterial.bubbleShape(bubbleMaterial))
    val base = MaterialTheme.colorScheme.surfaceVariant
    val primaryContainer = MaterialTheme.colorScheme.primaryContainer
    return this.componentMaterial(
        key = ComponentStyles.BUBBLES,
        shape = shape,
        fallbackFill = chatBubbleFallbackFill(bubbleMaterial, base, primaryContainer),
        fallbackWidth = SurfaceMaterial.borderWidth(bubbleMaterial)
    )
}

@Composable
private fun CompanionMessageRow(
    message: ChatMessage,
    showThinking: Boolean,
    showToolCalls: Boolean
) {
    val windowColors = LocalWindowColors.current
    when (message.role) {
        MessageRole.USER -> {
            val displayed = stripCompanionContextPrefix(message.content)
            if (displayed.isBlank()) return
            val bubbleMaterial = rememberChatBubbleMaterial()
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Box(
                    modifier = Modifier
                        .widthIn(max = 320.dp)
                        .companionBubbleAppearance(bubbleMaterial)
                        .padding(
                            horizontal = bubbleMaterial.density.contentHorizontal,
                            vertical = bubbleMaterial.density.contentVertical
                        )
                ) {
                    SelectionContainer {
                        Text(
                            text = displayed,
                            style = companionChatBodyStyle(
                                fontSize = 15.sp,
                                lineHeight = 22.sp,
                                color = windowColors.onBackground
                            )
                        )
                    }
                }
            }
        }
        MessageRole.ASSISTANT -> {
            val displayed = formatCompanionAssistantContent(message.content, showThinking = showThinking)
            val toolCalls = if (showToolCalls) message.toolCalls else emptyList()
            if (displayed.isBlank() && toolCalls.isEmpty()) return
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (toolCalls.isNotEmpty()) {
                    CompanionToolCallsPill(toolCalls = toolCalls)
                }
                if (displayed.isNotBlank()) {
                    MarkdownContent(
                        content = displayed,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
        else -> Unit
    }
}

@Composable
private fun CompanionToolCallsPill(toolCalls: List<ToolCall>) {
    val windowColors = LocalWindowColors.current
    var expanded by remember { mutableStateOf(false) }
    val count = toolCalls.size
    val label = if (count == 1) "1 tool call" else "$count tool calls"

    Surface(
        shape = RoundedCornerShape(10.dp),
        color = windowColors.primary.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, windowColors.primary.copy(alpha = 0.22f)),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Build,
                    contentDescription = null,
                    tint = windowColors.primary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = label,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = windowColors.onBackground.copy(alpha = 0.85f),
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Rounded.KeyboardArrowUp else Icons.Rounded.KeyboardArrowDown,
                    contentDescription = if (expanded) L.common.collapse else L.common.expand,
                    tint = windowColors.textSecondary,
                    modifier = Modifier.size(16.dp)
                )
            }
            if (expanded) {
                HorizontalDivider(color = windowColors.border.copy(alpha = 0.22f))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    toolCalls.forEach { call ->
                        val preview = call.filePath?.takeIf { it.isNotBlank() }?.substringAfterLast('/')
                            ?: call.command.trim().replace(Regex("\\s+"), " ")
                        val outputPreview = call.output.trim().replace(Regex("\\s+"), " ")
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            when (call.status.uppercase()) {
                                "RUNNING" -> CircularProgressIndicator(
                                    modifier = Modifier.padding(top = 2.dp).size(11.dp),
                                    strokeWidth = 1.5.dp,
                                    color = windowColors.primary
                                )
                                "FAILED", "TERMINATED" -> Icon(
                                    imageVector = Icons.Rounded.ErrorOutline,
                                    contentDescription = call.status,
                                    tint = windowColors.danger,
                                    modifier = Modifier.padding(top = 1.dp).size(13.dp)
                                )
                                else -> Icon(
                                    imageVector = Icons.Rounded.CheckCircle,
                                    contentDescription = call.status,
                                    tint = windowColors.primary.copy(alpha = 0.85f),
                                    modifier = Modifier.padding(top = 1.dp).size(13.dp)
                                )
                            }
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = call.name.ifBlank { "tool" },
                                    fontSize = 11.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = windowColors.onBackground,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (preview.isNotBlank()) {
                                    Text(
                                        text = preview,
                                        fontSize = 11.sp,
                                        color = windowColors.textSecondary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                                if (outputPreview.isNotBlank()) {
                                    Text(
                                        text = outputPreview,
                                        fontSize = 10.5.sp,
                                        color = windowColors.textSecondary.copy(alpha = 0.78f),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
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

/**
 * Soft dark frosted scrim feathered around the card, drawn behind it only (never over the card's
 * own text) so underlying chat content is muted without blurring the card content.
 */
private fun Modifier.companionFrostedScrim(blurDp: Float, color: Color): Modifier {
    if (blurDp <= 0.5f) return this
    return drawBehind {
        val steps = 4
        for (i in steps downTo 1) {
            val grow = blurDp.dp.toPx() * i / steps
            val alpha = 0.14f * (blurDp / 28f).coerceIn(0f, 1f) + 0.03f
            val rect = androidx.compose.ui.geometry.Rect(-grow, -grow, size.width + grow, size.height + grow)
            drawRoundRect(
                color = color.copy(alpha = alpha),
                topLeft = rect.topLeft,
                size = rect.size,
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(24.dp.toPx() + grow)
            )
        }
    }
}
