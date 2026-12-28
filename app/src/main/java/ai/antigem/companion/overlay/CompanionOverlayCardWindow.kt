package ai.antigem.companion.overlay
import ai.antigem.companion.chat.withFocus

import android.app.Application
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.KeyEvent
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.OnBackPressedCallback
import androidx.activity.OnBackPressedDispatcher
import androidx.activity.OnBackPressedDispatcherOwner
import androidx.activity.setViewTreeOnBackPressedDispatcherOwner
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import ai.antigem.AppViewMode
import ai.antigem.companion.chat.CompanionHostPhase
import ai.antigem.companion.chat.CompanionPendingRequest
import ai.antigem.companion.chat.CompanionSheet
import ai.antigem.companion.chat.LocalCompanionOverlayMode
import ai.antigem.companion.chat.LocalCompanionSidebarState
import ai.antigem.companion.chat.companionAgentName
import ai.antigem.companion.chat.companionMascotActivity
import ai.antigem.companion.chat.companionProjectName
import ai.antigem.companion.chat.companionScreenName
import ai.antigem.companion.chat.rememberCompanionSidebarState
import ai.antigem.companion.chat.rememberCompanionWindowController
import ai.antigem.companion.mascot.MascotPreferences
import ai.antigem.companion.mascot.rememberMascotActivity
import ai.antigem.companion.runtime.buildCompanionRuntimeDigest
import ai.antigem.companion.runtime.rememberCompanionActivitySnapshot
import ai.antigem.data.agent.HiddenChats
import ai.antigem.data.remote.AgyBridgeService
import ai.antigem.i18n.L
import ai.antigem.theme.AppFontScale
import ai.antigem.theme.GeminiTheme
import ai.antigem.theme.LocalAppFontScale
import ai.antigem.theme.isSystemInDarkThemeRobust
import ai.antigem.theme.rememberWindowThemeScope
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.rememberTalkBackOn
import ai.antigem.ui.overlay.canOverlay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * True `TYPE_APPLICATION_OVERLAY` Compose window hosting Gemini Chan's floating Glass Card and
 * Info Sidebar directly over other Android apps with zero task switching and zero black screen.
 */
object CompanionOverlayCardWindow {

    private val mainHandler = Handler(Looper.getMainLooper())

    private var windowManager: WindowManager? = null
    private var rootView: FrameLayout? = null
    private var owner: OverlayComposeOwner? = null
    private var dismissCallback: (() -> Unit)? = null

    fun show(context: Context, onDismissed: () -> Unit = {}) {
        val appContext = context.applicationContext
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { show(appContext, onDismissed) }
            return
        }
        if (!appContext.canOverlay()) {
            onDismissed()
            return
        }
        if (rootView != null) {
            dismissCallback = onDismissed
            return
        }
        val app = appContext as? Application ?: run {
            onDismissed()
            return
        }
        val wm = appContext.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
            onDismissed()
            return
        }

        val composeOwner = OverlayComposeOwner { hide() }
        val initialSettings = MascotPreferences.read(appContext)
        val density = appContext.resources.displayMetrics.density
        val initialBlurPx = if (initialSettings.blurOverlayBackground) {
            (initialSettings.overlayBackgroundBlurDp.coerceIn(0f, 32f) * density).roundToInt()
        } else {
            0
        }

        var flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && initialBlurPx > 0) {
            flags = flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            } else {
                @Suppress("DEPRECATION")
                WindowManager.LayoutParams.TYPE_PHONE
            },
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
            title = "Kirino Companion Card"
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                blurBehindRadius = initialBlurPx
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }

        val container = object : FrameLayout(appContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.keyCode == KeyEvent.KEYCODE_BACK) {
                    if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) {
                        composeOwner.onBackPressedDispatcher.onBackPressed()
                    }
                    return true
                }
                return super.dispatchKeyEvent(event)
            }
        }.apply {
            isFocusableInTouchMode = true
            setViewTreeLifecycleOwner(composeOwner)
            setViewTreeSavedStateRegistryOwner(composeOwner)
            setViewTreeViewModelStoreOwner(composeOwner)
            setViewTreeOnBackPressedDispatcherOwner(composeOwner)
        }

        val chatViewModel = ChatViewModelHolder.get(app)
        val appFontScale = AppFontScale.read(appContext)

        val composeView = ComposeView(appContext).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setViewTreeLifecycleOwner(composeOwner)
            setViewTreeSavedStateRegistryOwner(composeOwner)
            setViewTreeViewModelStoreOwner(composeOwner)
            setViewTreeOnBackPressedDispatcherOwner(composeOwner)
            setContent {
                val initialThemeMode = remember { chatViewModel.authPreferences.getThemeModeSync() }
                val themeMode by chatViewModel.themeMode.collectAsState(initial = initialThemeMode)
                val isSystemDark = isSystemInDarkThemeRobust()
                val useDarkTheme = when (themeMode) {
                    "DARK" -> true
                    "LIGHT" -> false
                    else -> isSystemDark
                }

                val mascotSettings = MascotPreferences.current().withFocus()
                LaunchedEffect(Unit) {
                    if (!AgyBridgeService.instance.systemConnectionState.value.isReady) {
                        withContext(Dispatchers.IO) {
                            runCatching { AgyBridgeService.instance.reconcileServerStatus() }
                        }
                    }
                }
                LaunchedEffect(
                    mascotSettings.blurOverlayBackground,
                    mascotSettings.overlayBackgroundBlurDp
                ) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && container.isAttachedToWindow) {
                        runCatching {
                            val blurPx = if (mascotSettings.blurOverlayBackground) {
                                (mascotSettings.overlayBackgroundBlurDp.coerceIn(0f, 32f) * density).roundToInt()
                            } else {
                                0
                            }
                            if (blurPx > 0) {
                                params.flags = params.flags or WindowManager.LayoutParams.FLAG_BLUR_BEHIND
                                params.blurBehindRadius = blurPx
                            } else {
                                params.flags = params.flags and WindowManager.LayoutParams.FLAG_BLUR_BEHIND.inv()
                                params.blurBehindRadius = 0
                            }
                            wm.updateViewLayout(container, params)
                        }
                    }
                }

                val talkBackOnRoot = rememberTalkBackOn()
                CompositionLocalProvider(
                    LocalAppFontScale provides appFontScale,
                    LocalTalkBackOn provides talkBackOnRoot,
                    LocalCompanionOverlayMode provides true
                ) {
                    GeminiTheme(
                        darkTheme = useDarkTheme,
                        scope = rememberWindowThemeScope(chatViewModel)
                    ) {
                        CompanionOverlayCardContent(
                            chatViewModel = chatViewModel,
                            onDismissOverlay = { hide() }
                        )
                    }
                }
            }
        }

        container.addView(
            composeView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        composeOwner.moveToResumed()
        val added = runCatching { wm.addView(container, params) }.isSuccess
        if (!added) {
            composeOwner.destroy()
            onDismissed()
            return
        }

        windowManager = wm
        rootView = container
        owner = composeOwner
        dismissCallback = onDismissed
        container.requestFocus()
    }

    fun hide() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post { hide() }
            return
        }
        val view = rootView
        val wm = windowManager
        val composeOwner = owner
        val onDismissed = dismissCallback

        rootView = null
        windowManager = null
        owner = null
        dismissCallback = null

        if (view != null && wm != null) {
            runCatching {
                if (view.isAttachedToWindow) {
                    wm.removeView(view)
                }
            }
        }
        composeOwner?.destroy()
        onDismissed?.invoke()
    }

    fun isShowing(): Boolean = rootView != null
}

private class OverlayComposeOwner(
    onFallbackBack: () -> Unit
) : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner, OnBackPressedDispatcherOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    override val onBackPressedDispatcher = OnBackPressedDispatcher(onFallbackBack)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    init {
        savedStateController.performAttach()
        savedStateController.performRestore(null)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    onFallbackBack()
                }
            }
        )
    }

    fun moveToResumed() {
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
    }

    fun destroy() {
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        store.clear()
    }
}

@Composable
private fun CompanionOverlayCardContent(
    chatViewModel: ChatViewModel,
    onDismissOverlay: () -> Unit
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val controller = rememberCompanionWindowController(lifecycleOwner)
    val activitySnapshot = rememberCompanionActivitySnapshot(chatViewModel)

    DisposableEffect(controller, chatViewModel, activitySnapshot) {
        controller.runtimeDigestProvider = {
            val conv = chatViewModel.currentConversation.value
            val activeAgent = conv?.agent ?: chatViewModel.activeAgent.value
            val activeModel = chatViewModel.selectedModelId.value
                .ifBlank { conv?.modelId.orEmpty() }
                .takeIf { it.isNotBlank() }
            buildCompanionRuntimeDigest(
                screenName = companionScreenName(AppViewMode.CHAT),
                snapshot = activitySnapshot,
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

    LaunchedEffect(controller) {
        controller.open()
    }

    val phase by controller.phase.collectAsStateWithLifecycle()
    val sheetVisible by controller.sheetVisible.collectAsStateWithLifecycle()
    val activeConnection by controller.connection.collectAsStateWithLifecycle()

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
    val pendingApprovals by (activeConnection?.pendingApprovals ?: emptyApprovals).collectAsStateWithLifecycle()
    val pendingQuestions by (activeConnection?.pendingQuestions ?: emptyQuestions).collectAsStateWithLifecycle()
    val companionStreaming by (activeConnection?.streaming ?: emptyStreaming).collectAsStateWithLifecycle()

    val mainActivity = rememberMascotActivity(chatViewModel)
    val mascotActivity = companionMascotActivity(
        main = mainActivity,
        pendingApprovals = pendingApprovals.size,
        pendingQuestions = pendingQuestions.size,
        streaming = companionStreaming
    )

    val hostReady = activeConnection != null && phase == CompanionHostPhase.READY
    var showOpeningNotice by remember { mutableStateOf(false) }
    LaunchedEffect(phase) {
        if (phase == CompanionHostPhase.OPENING) {
            showOpeningNotice = false
            kotlinx.coroutines.delay(450L)
            showOpeningNotice = true
        } else {
            showOpeningNotice = false
        }
    }
    if (hostReady && activeConnection != null && sheetVisible) {
        val sidebarState = rememberCompanionSidebarState(
            viewModel = chatViewModel,
            snapshot = activitySnapshot,
            viewMode = AppViewMode.CHAT
        )
        CompositionLocalProvider(LocalCompanionSidebarState provides sidebarState) {
            CompanionSheet(
                session = activeConnection!!.session,
                draftHolder = controller.draftHolder,
                snapshot = activitySnapshot,
                requests = activeConnection!!.requests,
                onDismiss = {
                    controller.dismissSheet()
                    onDismissOverlay()
                },
                mascotActivity = mascotActivity,
                onResetSession = { controller.resetSession() }
            )
        }
    } else if (phase != CompanionHostPhase.CLOSED && phase != CompanionHostPhase.READY &&
        (phase != CompanionHostPhase.OPENING || showOpeningNotice)
    ) {
        CompanionOverlayCardStatusDialog(
            phase = phase,
            onRetry = { controller.retry() },
            onClose = {
                controller.closeOrCancel()
                onDismissOverlay()
            }
        )
    }
}

@Composable
private fun CompanionOverlayCardStatusDialog(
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
