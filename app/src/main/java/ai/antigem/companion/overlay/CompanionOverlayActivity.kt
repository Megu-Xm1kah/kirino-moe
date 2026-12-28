package ai.antigem.companion.overlay
import ai.antigem.companion.chat.withFocus

import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
import ai.antigem.i18n.L
import ai.antigem.theme.AppFontScale
import ai.antigem.theme.GeminiTheme
import ai.antigem.theme.LocalAppFontScale
import ai.antigem.theme.isSystemInDarkThemeRobust
import ai.antigem.theme.rememberWindowThemeScope
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.components.LocalTalkBackOn
import ai.antigem.ui.components.SafeActionModeLayout
import ai.antigem.ui.components.rememberTalkBackOn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.roundToInt

/**
 * Translucent overlay activity hosting Gemini Chan's floating card and Info Sidebar
 * directly over other Android apps when tapped from [CompanionSystemOverlay].
 */
class CompanionOverlayActivity : ComponentActivity() {

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, CompanionOverlayActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }

    private val chatViewModel: ChatViewModel by lazy { ChatViewModelHolder.get(application) }

    private var appFontScale = 1f
    private var appFontScaleSaved = 1f

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(newBase)
        appFontScaleSaved = AppFontScale.read(newBase)
        appFontScale = AppFontScale.applyTo(this, newBase)
    }

    override fun onResume() {
        super.onResume()
        if (AppFontScale.read(this) != appFontScaleSaved) recreate()
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        overridePendingTransition(0, 0)
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setFormat(PixelFormat.TRANSLUCENT)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        window.decorView.setBackgroundColor(android.graphics.Color.TRANSPARENT)

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            findViewById<View>(android.R.id.content).isFocusableInTouchMode = true
        }

        setContent {
            val initialThemeMode = remember { chatViewModel.authPreferences.getThemeModeSync() }
            val themeMode by chatViewModel.themeMode.collectAsState(initial = initialThemeMode)
            val isSystemDark = isSystemInDarkThemeRobust()
            val useDarkTheme = when (themeMode) {
                "DARK" -> true
                "LIGHT" -> false
                else -> isSystemDark
            }

            val focus = MascotPreferences.current().withFocus()
            val cardBlurDp = if (focus.blurOverlayBackground) focus.overlayBackgroundBlurDp else 0f
            val density = resources.displayMetrics.density
            LaunchedEffect(cardBlurDp) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    runCatching {
                        val blurPx = (cardBlurDp.coerceIn(0f, 32f) * density).roundToInt()
                        if (blurPx > 0) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                            window.attributes = window.attributes.apply {
                                blurBehindRadius = blurPx
                            }
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
                            window.attributes = window.attributes.apply {
                                blurBehindRadius = 0
                            }
                        }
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
                    CompanionOverlayContent(
                        chatViewModel = chatViewModel,
                        onDismissActivity = { finish() }
                    )
                }
            }
        }
        SafeActionModeLayout.wrapContent(this)
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }

    override fun onDestroy() {
        super.onDestroy()
        if (!isChangingConfigurations) {
            CompanionSystemOverlay.onOverlayCardClosed(applicationContext)
        }
    }
}

@Composable
private fun CompanionOverlayContent(
    chatViewModel: ChatViewModel,
    onDismissActivity: () -> Unit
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

    BackHandler {
        controller.dismissSheet()
        onDismissActivity()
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
                    onDismissActivity()
                },
                mascotActivity = mascotActivity,
                onResetSession = { controller.resetSession() }
            )
        }
    } else if (phase != CompanionHostPhase.CLOSED && phase != CompanionHostPhase.READY) {
        CompanionOverlayStatusDialog(
            phase = phase,
            onRetry = { controller.retry() },
            onClose = {
                controller.closeOrCancel()
                onDismissActivity()
            }
        )
    }
}

@Composable
private fun CompanionOverlayStatusDialog(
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
