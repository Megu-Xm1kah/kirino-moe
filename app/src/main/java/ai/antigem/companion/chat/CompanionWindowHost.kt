package ai.antigem.companion.chat

import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.imeAnimationTarget
import androidx.compose.foundation.layout.systemBars
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.State
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.dp
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.antigem.AppViewMode
import ai.antigem.companion.mascot.MascotActivity
import ai.antigem.companion.mascot.MascotHost
import ai.antigem.companion.mascot.MascotMetaEvent
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.MascotReaction
import ai.antigem.companion.mascot.MascotRuntime
import ai.antigem.companion.mascot.MascotStates
import ai.antigem.companion.mascot.isWithinQuietHours
import ai.antigem.companion.mascot.rememberMascotActivity
import java.util.Calendar
import ai.antigem.companion.profile.CompanionProfiles
import ai.antigem.companion.runtime.CompanionActivitySnapshot
import ai.antigem.companion.runtime.CompanionMetaQuipEngine
import ai.antigem.companion.runtime.CompanionMetaTrigger
import ai.antigem.companion.runtime.CompanionQuip
import ai.antigem.companion.runtime.buildCompanionRuntimeDigest
import ai.antigem.companion.runtime.rememberCompanionActivitySnapshot
import ai.antigem.data.agent.HiddenChats
import ai.antigem.domain.model.AgentKind
import ai.antigem.domain.model.ChatActivity
import ai.antigem.domain.model.ChatMessage
import ai.antigem.domain.model.MessageRole
import ai.antigem.i18n.L
import ai.antigem.ui.chat.ChatViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Window-local explicit entry point for opening Gemini Chan. Settings can use it even while the
 * mascot is hidden or disabled; it never opens a session on its own.
 */
val LocalOpenCompanion: ProvidableCompositionLocal<(() -> Unit)?> = compositionLocalOf { null }

/** One live companion connection as the window host needs it. */
internal interface CompanionWindowConnection {
    val session: CompanionSession
    val requests: CompanionRequests
    val conversationId: StateFlow<String>
    val requiresReopen: StateFlow<Boolean>
    val streaming: StateFlow<Boolean>
    val pendingApprovals: StateFlow<List<CompanionPendingRequest>>
    val pendingQuestions: StateFlow<List<CompanionPendingRequest>>
    fun close()
}

private class BackendWindowConnection(private val backend: CompanionBackend) : CompanionWindowConnection {
    override val session: CompanionSession get() = backend.session
    override val requests: CompanionRequests get() = backend
    override val conversationId: StateFlow<String> get() = backend.session.conversationId
    override val requiresReopen: StateFlow<Boolean> get() = backend.requiresReopen
    override val streaming: StateFlow<Boolean> get() = backend.session.streaming
    override val pendingApprovals: StateFlow<List<CompanionPendingRequest>> get() = backend.pendingApprovals
    override val pendingQuestions: StateFlow<List<CompanionPendingRequest>> get() = backend.pendingQuestions
    override fun close() = backend.close()
}

/** Outcome of one explicit open attempt, injectable for tests. */
internal sealed interface CompanionOpenOutcome {
    data class Ready(val connection: CompanionWindowConnection) : CompanionOpenOutcome
    data class Unavailable(val reason: CompanionUnavailableReason) : CompanionOpenOutcome
}

/** What the window host currently shows for the companion. */
enum class CompanionHostPhase {
    CLOSED,
    OPENING,
    READY,
    SETUP_NEEDED,
    FAILED,
    PROFILE_CHANGED
}

internal fun companionHostPhaseFor(reason: CompanionUnavailableReason): CompanionHostPhase = when (reason) {
    CompanionUnavailableReason.PROFILE_NOT_FOUND,
    CompanionUnavailableReason.UNSUPPORTED_HARNESS,
    CompanionUnavailableReason.UNSUPPORTED_MODEL,
    CompanionUnavailableReason.PERSONA_MISSING -> CompanionHostPhase.SETUP_NEEDED
    CompanionUnavailableReason.PROFILE_CHANGED -> CompanionHostPhase.PROFILE_CHANGED
    else -> CompanionHostPhase.FAILED
}

/**
 * Window-host state for the companion: idempotent explicit open, race-safe disposal of late opens,
 * same-session/draft preservation across sheet dismissal, and teardown with an explicit-reopen
 * signal when the profile changes. No code here sends a message or reconnects automatically.
 */
internal class CompanionWindowController(
    private val scope: CoroutineScope,
    private val clearSessionBinding: suspend () -> Unit = {},
    private val openConnection: suspend () -> CompanionOpenOutcome
) {
    val phase = MutableStateFlow(CompanionHostPhase.CLOSED)
    val connection = MutableStateFlow<CompanionWindowConnection?>(null)
    val sheetVisible = MutableStateFlow(false)
    val draftHolder = CompanionDraftHolder()
    @Volatile var runtimeDigestProvider: (() -> String?)? = null

    private var openJob: Job? = null
    private var connectionJob: Job? = null
    private var generation = 0L
    @Volatile private var released = false

    /** Explicit open from the mascot or settings; while ready it only re-shows the same session. */
    fun open() {
        if (released) return
        val existing = connection.value
        if (existing != null) {
            if (existing.requiresReopen.value) {
                handleProfileChanged(existing)
                return
            }
            phase.value = CompanionHostPhase.READY
            sheetVisible.value = true
            return
        }
        if (openJob?.isActive == true) return
        startOpen()
    }

    fun retry() = open()

    /**
     * Ends the companion's current session: closes the live connection, clears the persisted
     * session binding so the next open does not resume it, and opens a fresh session explicitly.
     */
    fun resetSession() {
        if (released) return
        generation++
        openJob?.cancel()
        openJob = null
        connectionJob?.cancel()
        connectionJob = null
        val existing = connection.value
        connection.value = null
        sheetVisible.value = false
        clearPrivateState()
        if (existing != null) safelyClose(existing)
        phase.value = CompanionHostPhase.CLOSED
        val gen = generation
        scope.launch {
            try {
                clearSessionBinding()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // clearing metadata is best effort; an explicit open still starts a new host attempt
            }
            if (!released && gen == generation) open()
        }
    }

    /** Hides the sheet without closing the session or clearing its in-memory draft. */
    fun dismissSheet() {
        val existing = connection.value
        if (existing != null && existing.requiresReopen.value) {
            handleProfileChanged(existing)
            return
        }
        sheetVisible.value = false
    }

    /** Cancels an opening or closes a non-ready host state; a ready session is closed and cleared. */
    fun closeOrCancel() {
        if (released) return
        generation++
        openJob?.cancel()
        openJob = null
        connectionJob?.cancel()
        connectionJob = null
        val existing = connection.value
        connection.value = null
        sheetVisible.value = false
        clearPrivateState()
        if (existing != null) safelyClose(existing)
        phase.value = CompanionHostPhase.CLOSED
    }

    /** Releases the active connection and cancels owned host work; safe to call more than once. */
    fun release() {
        if (released) return
        released = true
        generation++
        openJob?.cancel()
        openJob = null
        connectionJob?.cancel()
        connectionJob = null
        val existing = connection.value
        connection.value = null
        sheetVisible.value = false
        clearPrivateState()
        if (existing != null) safelyClose(existing)
        phase.value = CompanionHostPhase.CLOSED
    }

    private fun startOpen() {
        val gen = ++generation
        phase.value = CompanionHostPhase.OPENING
        sheetVisible.value = false
        openJob = scope.launch {
            val outcome = try {
                openConnection()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                CompanionOpenOutcome.Unavailable(CompanionUnavailableReason.SESSION_CREATE_FAILED)
            }
            if (released || gen != generation || phase.value != CompanionHostPhase.OPENING) {
                if (outcome is CompanionOpenOutcome.Ready) safelyClose(outcome.connection)
                return@launch
            }
            when (outcome) {
                is CompanionOpenOutcome.Unavailable -> {
                    connection.value = null
                    sheetVisible.value = false
                    phase.value = companionHostPhaseFor(outcome.reason)
                }
                is CompanionOpenOutcome.Ready -> {
                    val conn = outcome.connection
                    if (conn.requiresReopen.value) {
                        safelyClose(conn)
                        connection.value = null
                        sheetVisible.value = false
                        clearPrivateState()
                        phase.value = CompanionHostPhase.PROFILE_CHANGED
                        return@launch
                    }
                    connection.value = conn
                    phase.value = CompanionHostPhase.READY
                    sheetVisible.value = true
                    observeRequiresReopen(conn, gen)
                }
            }
        }
    }

    private fun observeRequiresReopen(conn: CompanionWindowConnection, gen: Long) {
        connectionJob?.cancel()
        connectionJob = scope.launch {
            conn.requiresReopen.collect { stale ->
                if (stale) {
                    if (!released && gen == generation && connection.value === conn) {
                        handleProfileChanged(conn)
                    }
                    return@collect
                }
            }
        }
    }

    private fun handleProfileChanged(conn: CompanionWindowConnection) {
        if (connection.value !== conn) return
        generation++
        openJob?.cancel()
        openJob = null
        connectionJob?.cancel()
        connectionJob = null
        connection.value = null
        sheetVisible.value = false
        clearPrivateState()
        safelyClose(conn)
        phase.value = CompanionHostPhase.PROFILE_CHANGED
    }

    private fun clearPrivateState() {
        draftHolder.text = ""
    }

    private fun safelyClose(connection: CompanionWindowConnection) {
        try {
            connection.close()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // best effort: the stale connection is already dropped from the host
        }
    }
}

/**
 * Creates the single window-local companion host controller. The factory is only ever asked to
 * connect from [CompanionWindowController.open], on an explicit tap or settings action.
 */
@Composable
internal fun rememberCompanionWindowController(lifecycleOwner: LifecycleOwner): CompanionWindowController {
    val context = LocalContext.current
    val factory = remember(context) { CompanionBackendFactory(context) }
    val scope = rememberCoroutineScope()
    return remember(factory, scope, lifecycleOwner) {
        var controllerRef: CompanionWindowController? = null
        CompanionWindowController(
            scope = scope,
            openConnection = {
                when (val result = factory.connect(
                    companionId = CompanionProfiles.DEFAULT_ID,
                    lifecycleOwner = lifecycleOwner,
                    runtimeDigestProvider = { controllerRef?.runtimeDigestProvider?.invoke() }
                )) {
                    is CompanionBackendResult.Ready ->
                        CompanionOpenOutcome.Ready(BackendWindowConnection(result.backend))
                    is CompanionBackendResult.Unavailable ->
                        CompanionOpenOutcome.Unavailable(result.reason)
                }
            },
            clearSessionBinding = {
                factory.resetSessionBinding(CompanionProfiles.DEFAULT_ID)
            }
        ).also { controllerRef = it }
    }
}

/**
 * Merges the main chat's [rememberMascotActivity] state with the companion's real pending
 * approval/question/streaming activity, even while the sheet is dismissed. No success/error
 * outcome is inferred; the main activity's explicit event is preserved.
 */
internal fun companionMascotActivity(
    main: MascotActivity,
    pendingApprovals: Int,
    pendingQuestions: Int,
    streaming: Boolean
): MascotActivity {
    val companion = MascotRuntime.map(
        chatActivity = when {
            pendingQuestions > 0 -> ChatActivity.WAITING_QUESTION
            streaming -> ChatActivity.STREAMING
            else -> ChatActivity.IDLE
        },
        pendingApprovals = pendingApprovals.coerceAtLeast(0)
    )
    val ongoing = if (mascotPriority(companion.ongoing) > mascotPriority(main.ongoing)) {
        companion.ongoing
    } else {
        main.ongoing
    }
    return MascotActivity(ongoing = ongoing, event = main.event)
}

private fun mascotPriority(state: String): Int {
    if (!MascotReaction.isOngoingState(state)) return 0
    return when (state) {
        MascotStates.APPROVAL -> 4
        MascotStates.WAITING -> 3
        MascotStates.THINKING -> 2
        MascotStates.WORKING -> 1
        else -> 0
    }
}

private const val COMPANION_BUBBLE_MAX_CHARS = 110

private val COMPANION_THOUGHT_COMMENT_BLOCK = Regex(
    "<!--\\s*thought\\b[^>]*-->.*?(?:<!--\\s*/thought\\s*-->|\\z)",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val COMPANION_THOUGHT_COMMENT_TAG = Regex(
    "<!--\\s*/?thought\\b[^>]*-->",
    RegexOption.IGNORE_CASE
)
private val COMPANION_THINK_TAG_BLOCK = Regex(
    "<(think|thought|thinking)\\b[^>]*>.*?(?:</\\1\\s*>|\\z)",
    setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
)
private val COMPANION_HTML_COMMENT = Regex(
    "<!--.*?-->",
    setOf(RegexOption.DOT_MATCHES_ALL)
)
private val COMPANION_LEADING_SECTION_TAGS = Regex(
    "^\\s*(?:\\[(?:ANSWER|DONE|UPDATE|NOTE|NEXT|PLAN|VERIFY|EXECUTE|ASSUME|RISK|DEFER|FAIL|BLOCKED|QUESTION)\\]\\s*)+",
    RegexOption.IGNORE_CASE
)

/**
 * What the collapsed mascot's speech cloud should say, as `key to displayText`, or null for nothing.
 *
 * Approval and question prompts take priority over an assistant reply; a reply is shown only while it is
 * newer than [lastSeenAssistantId]. A key matching [dismissedBubbleKey] is suppressed.
 */
internal fun deriveCompanionBubbleText(
    messages: List<ChatMessage>,
    pendingApprovals: Int,
    pendingQuestions: Int,
    lastSeenAssistantId: String?,
    dismissedBubbleKey: String?
): Pair<String, String>? {
    val key: String
    val text: String
    if (pendingApprovals > 0) {
        key = "approval"
        text = L.settings.companionSheet.approvalNeeded
    } else if (pendingQuestions > 0) {
        key = "question"
        text = L.settings.companionSheet.questionNeeded
    } else {
        val message = messages.lastOrNull {
            it.role == MessageRole.ASSISTANT && it.content.isNotBlank()
        } ?: return null
        if (message.id == lastSeenAssistantId) return null
        key = message.id
        text = companionBubbleSnippet(message.content)
        if (text.isBlank()) return null
    }
    if (key == dismissedBubbleKey) return null
    return key to text
}

internal fun metaTriggerForEvent(event: MascotMetaEvent): CompanionMetaTrigger = when (event) {
    MascotMetaEvent.PETTED -> CompanionMetaTrigger.PETTED
    MascotMetaEvent.DOCKED_EDGE -> CompanionMetaTrigger.DOCKED_EDGE
    MascotMetaEvent.PERCHED_COMPOSER -> CompanionMetaTrigger.PERCHED_COMPOSER
    MascotMetaEvent.FLUNG -> CompanionMetaTrigger.FLUNG
}

internal fun metaTriggerForViewMode(mode: AppViewMode): CompanionMetaTrigger? = when (mode) {
    AppViewMode.TERMINAL -> CompanionMetaTrigger.SCREEN_TERMINAL
    AppViewMode.IDE -> CompanionMetaTrigger.SCREEN_IDE
    AppViewMode.BROWSER -> CompanionMetaTrigger.SCREEN_BROWSER
    AppViewMode.SETTINGS -> CompanionMetaTrigger.SCREEN_SETTINGS
    else -> null
}

internal fun companionBubbleSnippet(content: String): String {
    val cleaned = content
        .replace(COMPANION_THOUGHT_COMMENT_BLOCK, " ")
        .replace(COMPANION_THOUGHT_COMMENT_TAG, " ")
        .replace(COMPANION_THINK_TAG_BLOCK, " ")
        .replace(COMPANION_HTML_COMMENT, " ")
        .replace(COMPANION_LEADING_SECTION_TAGS, "")
    val normalized = cleaned.replace(Regex("\\s+"), " ").trim()
    if (normalized.length <= COMPANION_BUBBLE_MAX_CHARS) return normalized
    return normalized.take(COMPANION_BUBBLE_MAX_CHARS - 1).trimEnd() + "…"
}

private class CompanionRuntimeStateRef(
    @Volatile var viewMode: AppViewMode,
    @Volatile var snapshot: CompanionActivitySnapshot
)

internal fun companionScreenName(mode: AppViewMode): String = when (mode) {
    AppViewMode.CHAT -> "Chat"
    AppViewMode.SETTINGS -> "Settings"
    AppViewMode.IDE -> "IDE"
    AppViewMode.TERMINAL -> "Terminal"
    AppViewMode.BROWSER -> "Browser"
    AppViewMode.NOTES -> "Notes"
    AppViewMode.FILES -> "Files"
    AppViewMode.RUN -> "Run"
    AppViewMode.PRIVATE_SPACE -> "Private Space"
    AppViewMode.TEAMS -> "Teams"
}

internal fun companionAgentName(kind: AgentKind): String = when (kind) {
    AgentKind.AGY -> "Antigravity"
    AgentKind.CLAUDE -> "Claude"
    AgentKind.OPENCODE -> "OpenCode"
    AgentKind.CODEX -> "Codex"
    AgentKind.DSH -> "DeepSeek Harness"
    AgentKind.LOCAL -> "Local"
}

internal fun companionProjectName(workspaceUri: String?): String? {
    val cleaned = workspaceUri?.trim()?.trimEnd('/', '\\') ?: return null
    if (cleaned.isEmpty()) return null
    return cleaned.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotBlank() }
}

/**
 * The single main-window Gemini Chan mount: preserves the chat composer inset, MascotHost
 * visibility/controls/disabled default, and hosts the isolated companion sheet plus its explicit
 * status dialog. It is composed above the normal screens (under the switcher, overview and app
 * dialogs) exactly where the previous mascot mount was.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompanionWindowHost(
    controller: CompanionWindowController,
    chatViewModel: ChatViewModel,
    chatBottomAreaTop: State<Float?>,
    currentViewMode: AppViewMode,
    avoidDrawer: Boolean = false,
    onOverview: (() -> Unit)? = null,
    onAvailability: (Boolean) -> Unit = {}
) {
    val activitySnapshot = rememberCompanionActivitySnapshot(chatViewModel)
    val runtimeStateRef = remember { CompanionRuntimeStateRef(currentViewMode, activitySnapshot) }
    runtimeStateRef.viewMode = currentViewMode
    runtimeStateRef.snapshot = activitySnapshot

    DisposableEffect(controller, chatViewModel, runtimeStateRef) {
        controller.runtimeDigestProvider = {
            val conv = chatViewModel.currentConversation.value
            val activeAgent = conv?.agent ?: chatViewModel.activeAgent.value
            val activeModel = chatViewModel.selectedModelId.value
                .ifBlank { conv?.modelId.orEmpty() }
                .takeIf { it.isNotBlank() }
            buildCompanionRuntimeDigest(
                screenName = companionScreenName(runtimeStateRef.viewMode),
                snapshot = runtimeStateRef.snapshot,
                projectName = companionProjectName(conv?.workspaceUri),
                activeAgentName = companionAgentName(activeAgent),
                activeModelName = activeModel
            )
        }
        onDispose {
            controller.runtimeDigestProvider = null
        }
    }

    DisposableEffect(controller) {
        onDispose { controller.release() }
    }

    val context = LocalContext.current
    LaunchedEffect(context) {
        val ids = try {
            CompanionProfiles.store(context).allBindingConversationIds(CompanionProfiles.DEFAULT_ID)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptySet()
        }
        ids.forEach(HiddenChats::addCompanionId)
    }

    val phase by controller.phase.collectAsStateWithLifecycle()
    val sheetVisible by controller.sheetVisible.collectAsStateWithLifecycle()
    val connection by controller.connection.collectAsStateWithLifecycle()

    val activeConnection = connection
    val emptyConversationId = remember { MutableStateFlow("") }
    val activeConversationId by (activeConnection?.conversationId ?: emptyConversationId).collectAsStateWithLifecycle()
    LaunchedEffect(activeConversationId) {
        if (activeConversationId.isNotBlank()) {
            HiddenChats.addCompanionId(activeConversationId)
        }
    }
    val emptyApprovals = remember { MutableStateFlow<List<CompanionPendingRequest>>(emptyList()) }
    val emptyQuestions = remember { MutableStateFlow<List<CompanionPendingRequest>>(emptyList()) }
    val emptyStreaming = remember { MutableStateFlow(false) }
    val emptyMessages = remember { MutableStateFlow<List<ChatMessage>>(emptyList()) }
    val pendingApprovals by (activeConnection?.pendingApprovals ?: emptyApprovals).collectAsStateWithLifecycle()
    val pendingQuestions by (activeConnection?.pendingQuestions ?: emptyQuestions).collectAsStateWithLifecycle()
    val companionStreaming by (activeConnection?.streaming ?: emptyStreaming).collectAsStateWithLifecycle()
    val messages by (activeConnection?.session?.messages ?: emptyMessages).collectAsStateWithLifecycle()

    var lastSeenAssistantId by remember(activeConnection) { mutableStateOf<String?>(null) }
    var dismissedBubbleKey by remember(activeConnection) { mutableStateOf<String?>(null) }
    val latestAssistantId = messages.lastOrNull {
        it.role == MessageRole.ASSISTANT && it.content.isNotBlank()
    }?.id
    LaunchedEffect(activeConnection, sheetVisible, latestAssistantId) {
        if (sheetVisible && latestAssistantId != null) {
            lastSeenAssistantId = latestAssistantId
        }
    }
    val bubble = deriveCompanionBubbleText(
        messages = messages,
        pendingApprovals = pendingApprovals.size,
        pendingQuestions = pendingQuestions.size,
        lastSeenAssistantId = lastSeenAssistantId,
        dismissedBubbleKey = dismissedBubbleKey
    )

    val mainActivity = rememberMascotActivity(chatViewModel)
    val mascotActivity = companionMascotActivity(
        main = mainActivity,
        pendingApprovals = pendingApprovals.size,
        pendingQuestions = pendingQuestions.size,
        streaming = companionStreaming
    )

    val quipEngine = remember { CompanionMetaQuipEngine() }
    var activeQuip by remember { mutableStateOf<CompanionQuip?>(null) }
    val mascotSettings = MascotPreferences.current()
    val fireQuip: (CompanionMetaTrigger) -> Unit = { trigger ->
        if (!sheetVisible) {
            val inQuietHours = isWithinQuietHours(
                hourOfDay = Calendar.getInstance().get(Calendar.HOUR_OF_DAY),
                enabled = mascotSettings.quietHoursEnabled,
                startHour = mascotSettings.quietStartHour,
                endHour = mascotSettings.quietEndHour,
            )
            quipEngine.maybeQuip(
                trigger = trigger,
                nowMs = System.currentTimeMillis(),
                quietMode = mascotSettings.quiet,
                awarenessLevel = mascotSettings.awarenessLevel,
                inQuietHours = inQuietHours,
            )?.let { activeQuip = it }
        }
    }

    // Cold start stays quiet: the initial mode / event id are captured, only later changes trigger.
    var lastViewMode by remember { mutableStateOf(currentViewMode) }
    LaunchedEffect(currentViewMode) {
        if (currentViewMode != lastViewMode) {
            lastViewMode = currentViewMode
            metaTriggerForViewMode(currentViewMode)?.let(fireQuip)
        }
    }
    val activityEventId = mascotActivity.event?.id
    var lastActivityEventId by remember { mutableStateOf(activityEventId) }
    LaunchedEffect(activityEventId) {
        if (activityEventId != lastActivityEventId) {
            lastActivityEventId = activityEventId
            when (mascotActivity.event?.state) {
                MascotStates.SUCCESS -> fireQuip(CompanionMetaTrigger.TASK_COMPLETED)
                MascotStates.ERROR -> fireQuip(CompanionMetaTrigger.TASK_ERROR)
                else -> Unit
            }
        }
    }
    LaunchedEffect(activeQuip?.key) {
        val quip = activeQuip ?: return@LaunchedEffect
        delay(quip.ttlMs)
        if (activeQuip?.key == quip.key) activeQuip = null
    }
    LaunchedEffect(sheetVisible) {
        if (sheetVisible) activeQuip = null
    }

    val density = LocalDensity.current
    val containerHeight = LocalWindowInfo.current.containerSize.height
    val composerTopPx = if (currentViewMode == AppViewMode.CHAT) chatBottomAreaTop.value else null
    val composerInset = if (composerTopPx != null && containerHeight > 0) {
        val baseBottomPx = maxOf(
            WindowInsets.systemBars.getBottom(density),
            WindowInsets.displayCutout.getBottom(density),
            WindowInsets.imeAnimationTarget.getBottom(density)
        )
        with(density) {
            (containerHeight - baseBottomPx - composerTopPx).coerceAtLeast(0f).toDp()
        }
    } else {
        0.dp
    }

    val hostReady = activeConnection != null && phase == CompanionHostPhase.READY
    MascotHost(
        composerInset = composerInset,
        onOpen = { controller.open() },
        activity = mascotActivity,
        bubbleText = if (!sheetVisible) (bubble?.second ?: activeQuip?.text) else null,
        onBubbleTap = { controller.open() },
        onBubbleDismiss = {
            val key = bubble?.first
            if (key != null) dismissedBubbleKey = key else activeQuip = null
        },
        hidden = avoidDrawer || (hostReady && sheetVisible),
        onOverview = onOverview,
        onAvailability = onAvailability,
        onMetaInteraction = { event -> fireQuip(metaTriggerForEvent(event)) }
    )

    if (hostReady && activeConnection != null && sheetVisible) {
        // Live info-sidebar state is provided outside CompanionSheet: the sheet itself only reads it.
        val sidebarState = rememberCompanionSidebarState(
            viewModel = chatViewModel,
            snapshot = activitySnapshot,
            viewMode = currentViewMode
        )
        CompositionLocalProvider(LocalCompanionSidebarState provides sidebarState) {
            CompanionSheet(
                session = activeConnection.session,
                draftHolder = controller.draftHolder,
                snapshot = activitySnapshot,
                requests = activeConnection.requests,
                onDismiss = { controller.dismissSheet() },
                mascotActivity = mascotActivity,
                onResetSession = { controller.resetSession() }
            )
        }
    }

    if (phase != CompanionHostPhase.CLOSED && phase != CompanionHostPhase.READY) {
        CompanionStatusDialog(
            phase = phase,
            onRetry = { controller.retry() },
            onClose = { controller.closeOrCancel() }
        )
    }
}

@Composable
private fun CompanionStatusDialog(
    phase: CompanionHostPhase,
    onRetry: () -> Unit,
    onClose: () -> Unit
) {
    val message = when (phase) {
        CompanionHostPhase.OPENING -> L.settings.companionHost.opening
        CompanionHostPhase.SETUP_NEEDED -> L.settings.companionHost.setupNeeded
        CompanionHostPhase.PROFILE_CHANGED -> L.settings.companionHost.profileChanged
        CompanionHostPhase.FAILED -> L.settings.companionHost.openFailed
        else -> return
    }
    AlertDialog(
        onDismissRequest = onClose,
        text = { Text(message) },
        confirmButton = {
            when (phase) {
                CompanionHostPhase.OPENING -> TextButton(onClick = onClose) {
                    Text(L.settings.companionHost.close)
                }
                CompanionHostPhase.SETUP_NEEDED, CompanionHostPhase.FAILED -> TextButton(onClick = onRetry) {
                    Text(L.settings.companionHost.retry)
                }
                CompanionHostPhase.PROFILE_CHANGED -> TextButton(onClick = onRetry) {
                    Text(L.settings.companionHost.reopen)
                }
                else -> Unit
            }
        },
        dismissButton = {
            if (phase != CompanionHostPhase.OPENING) {
                TextButton(onClick = onClose) {
                    Text(L.settings.companionHost.close)
                }
            }
        }
    )
}
