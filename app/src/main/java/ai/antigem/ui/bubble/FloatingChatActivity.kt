package ai.antigem.ui.bubble

import android.content.Context
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlin.math.roundToInt
import ai.antigem.ui.components.hiddenWhileOffscreen
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import ai.antigem.AppViewMode
import ai.antigem.MainActivity
import ai.antigem.theme.GeminiTheme
import ai.antigem.theme.isSystemInDarkThemeRobust
import ai.antigem.ui.browser.BrowserScreen
import ai.antigem.ui.chat.ChatScreen
import ai.antigem.ui.chat.ChatViewModel
import ai.antigem.ui.chat.ChatViewModelHolder
import ai.antigem.ui.components.LocalTerminalContent
import ai.antigem.ui.ide.IdeScreen

class FloatingChatActivity : ComponentActivity() {

    companion object {
        private const val EXTRA_CHAT_ID = "chat_id"

        /** The window on one chat, from a tool or a notification. */
        fun intent(context: android.content.Context, chatId: String): Intent =
            Intent(context, FloatingChatActivity::class.java)
                .putExtra(EXTRA_CHAT_ID, chatId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    // its own view model: a second window can show another chat without moving the main one
    private val chatViewModel: ChatViewModel by lazy { ChatViewModelHolder.getFloating(application) }

    /** The chat this window was opened on, so a new intent can move it. */
    private var windowChatId: String? = null

    /** The app text size this window started with (Settings → Appearance → App text size), and the saved one then. */
    private var appFontScale = 1f
    private var appFontScaleSaved = 1f

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(newBase)
        appFontScaleSaved = ai.antigem.theme.AppFontScale.read(newBase)
        appFontScale = ai.antigem.theme.AppFontScale.applyTo(this, newBase)
    }

    override fun onResume() {
        super.onResume()
        // the app text size was changed in the full app's Settings: start again with it
        if (ai.antigem.theme.AppFontScale.read(this) != appFontScaleSaved) recreate()
        // the window's ChatScreen no longer sees the activity lifecycle itself: refresh its backends on resume here
        chatViewModel.onAppForegrounded()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val id = intent.getStringExtra(EXTRA_CHAT_ID)?.takeIf { it.isNotBlank() && it != windowChatId } ?: return
        windowChatId = id
        chatViewModel.selectConversation(id)
    }

    @Suppress("DEPRECATION")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        windowChatId = intent.getStringExtra(EXTRA_CHAT_ID)?.takeIf { it.isNotBlank() }
        windowChatId?.let { chatViewModel.selectConversation(it) }
        // the window is back: the bubble that summoned it (or an older one) goes away
        FloatingChatBubble.hide()
        enableEdgeToEdge()
        overridePendingTransition(0, 0)
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.statusBarColor = android.graphics.Color.TRANSPARENT
        window.navigationBarColor = android.graphics.Color.TRANSPARENT
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))

        // Android 7-8 focus the first focusable view on their own, which inside Compose is the first text field (the
        // Browser's address bar opens its search panel by itself). The content frame takes that focus instead (see MainActivity).
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.P) {
            findViewById<android.view.View>(android.R.id.content).isFocusableInTouchMode = true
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

            // TalkBack on: small buttons get a 48dp touch target (LocalTalkBackOn; nothing changes while it's off)
            val talkBackOnRoot = ai.antigem.ui.components.rememberTalkBackOn()
            // chat messages divide the app text size out again (Settings → Appearance; see AppFontScale)
            androidx.compose.runtime.CompositionLocalProvider(
                ai.antigem.theme.LocalAppFontScale provides appFontScale,
                ai.antigem.ui.components.LocalTalkBackOn provides talkBackOnRoot
            ) {
            GeminiTheme(
                darkTheme = useDarkTheme,
                scope = ai.antigem.theme.rememberWindowThemeScope(chatViewModel)
            ) {
                FloatingChatWindow(
                    viewModel = chatViewModel,
                    onOpenFullApp = {
                        val intent = Intent(this, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                        }
                        startActivity(intent)
                        finish()
                        overridePendingTransition(0, 0)
                    },
                    onMinimize = {
                        // minimize leaves the bubble behind, so the chat stays one tap away
                        windowChatId?.let { FloatingChatBubble.show(applicationContext, it) }
                        finish()
                    }
                )
            }
            }
        }
        // Guards Android's copy/paste bar bug (crash in LocalFloatingToolbarPopup), see SafeActionModeLayout
        ai.antigem.ui.components.SafeActionModeLayout.wrapContent(this)
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        overridePendingTransition(0, 0)
    }
}

@Composable
fun FloatingChatWindow(
    viewModel: ChatViewModel,
    onOpenFullApp: () -> Unit,
    onMinimize: () -> Unit
) {
    var currentViewMode by rememberSaveable { mutableStateOf(AppViewMode.CHAT) }
    var hasEverOpenedTerminal by rememberSaveable { mutableStateOf(false) }
    // where the user dragged the card and how they sized it, both kept between windows
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("floating_chat", Context.MODE_PRIVATE) }
    var drag by remember {
        mutableStateOf(Offset(prefs.getFloat("drag_x", 0f), prefs.getFloat("drag_y", 0f)))
    }
    var widthFraction by remember { mutableStateOf(prefs.getFloat("width_fraction", 0.98f)) }
    var heightFraction by remember { mutableStateOf(prefs.getFloat("height_fraction", 0.92f)) }
    var container by remember { mutableStateOf(IntSize.Zero) }
    // the corner grips only show in resize mode, so they never sit over the chat's own buttons
    var resizeMode by remember { mutableStateOf(false) }

    // its own page and back requests, separate from MainActivity's
    val floatingMode by viewModel.requestedViewModeFloating.collectAsState()
    LaunchedEffect(floatingMode) {
        floatingMode?.let { mode ->
            currentViewMode = runCatching { AppViewMode.valueOf(mode) }.getOrDefault(AppViewMode.CHAT)
            viewModel.consumeRequestedViewMode(ChatViewModel.Surface.FLOATING)
        }
    }
    val floatingBack by viewModel.requestedBackFloating.collectAsState()
    LaunchedEffect(floatingBack) {
        if (floatingBack == 0) return@LaunchedEffect
        if (currentViewMode != AppViewMode.CHAT) currentViewMode = AppViewMode.CHAT
        viewModel.consumeRequestedBack(ChatViewModel.Surface.FLOATING)
    }
    LaunchedEffect(currentViewMode) {
        ai.antigem.data.app.AppUiState.floatingPage.value = currentViewMode.name.lowercase()
    }

    if (currentViewMode == AppViewMode.TERMINAL) {
        hasEverOpenedTerminal = true
    }

    BackHandler(enabled = currentViewMode == AppViewMode.IDE || currentViewMode == AppViewMode.TERMINAL) {
        currentViewMode = AppViewMode.CHAT
    }

    BackHandler(enabled = currentViewMode == AppViewMode.CHAT) {
        onMinimize()
    }

    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val navInsets = WindowInsets.navigationBars
    val isKeyboardOpen by remember(imeInsets, density) {
        derivedStateOf { imeInsets.getBottom(density) > navInsets.getBottom(density) }
    }

    // the smallest card a corner drag may leave, and how much must always stay on screen
    val minCardWidth = with(density) { 220.dp.toPx() }
    val minCardHeight = with(density) { 220.dp.toPx() }
    val keepOnScreen = with(density) { 96.dp.toPx() }

    fun clampDrag(w: Float, h: Float) {
        if (container.width <= 0 || container.height <= 0) return
        drag = Offset(
            drag.x.coerceIn(-(w - keepOnScreen), container.width - keepOnScreen),
            drag.y.coerceIn(-(h - keepOnScreen), container.height - keepOnScreen)
        )
    }

    fun saveWindow() {
        prefs.edit()
            .putFloat("width_fraction", widthFraction)
            .putFloat("height_fraction", heightFraction)
            .putFloat("drag_x", drag.x)
            .putFloat("drag_y", drag.y)
            .apply()
    }

    // a corner drag: the grabbed corner follows the finger and the opposite edges stay put
    fun resizeFrom(left: Boolean, top: Boolean, dx: Float, dy: Float) {
        if (container.width <= 0 || container.height <= 0) return
        val w = widthFraction * container.width
        val h = heightFraction * container.height
        val nw = (if (left) w - dx else w + dx).coerceIn(minCardWidth, container.width.toFloat())
        val nh = (if (top) h - dy else h + dy).coerceIn(minCardHeight, container.height.toFloat())
        // the card is centered horizontally, so half of a width change moves its left edge
        drag = Offset(
            drag.x + (if (left) w - nw else nw - w) / 2f,
            drag.y + (if (top) h - nh else 0f)
        )
        widthFraction = nw / container.width
        heightFraction = nh / container.height
        clampDrag(nw, nh)
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Transparent)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onMinimize() }
            )
            .statusBarsPadding()
            .imePadding()
            .onSizeChanged {
                container = it
                // a saved size or place may not fit this screen (rotation, keyboard): bring it back
                if (it.width > 0 && it.height > 0) {
                    clampDrag(widthFraction * it.width, heightFraction * it.height)
                }
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(
                    top = 8.dp,
                    bottom = if (isKeyboardOpen) 0.dp else 16.dp
                ),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .offset { IntOffset(drag.x.roundToInt(), drag.y.roundToInt()) }
                    // the user's size, kept between windows; the keyboard shrinking the space shrinks the card
                    .fillMaxWidth(widthFraction)
                    .fillMaxHeight(heightFraction)
            ) {
                // Multitasking Floating Window Card
                Surface(
                    modifier = Modifier
                        .fillMaxSize()
                        .clip(RoundedCornerShape(20.dp))
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = {} // Consume clicks inside card
                        ),
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.background,
                    tonalElevation = 0.dp,
                    shadowElevation = 18.dp,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
                ) {
                    Box(modifier = Modifier.fillMaxSize()) {
                        // Persistent Floating Chat Screen
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val isVisible = currentViewMode == AppViewMode.CHAT
                                    alpha = if (isVisible) 1f else 0f
                                    translationX = if (isVisible) 0f else -20000f
                                }
                                // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                .hiddenWhileOffscreen(currentViewMode == AppViewMode.CHAT)
                        ) {
                            ChatScreen(
                                viewModel = viewModel,
                                surface = ChatViewModel.Surface.FLOATING,
                                isInFloatingWindow = true,
                                onOpenFullScreen = onOpenFullApp,
                                onMinimizeWindow = onMinimize,
                                onNavigateToIde = { currentViewMode = AppViewMode.IDE },
                                onNavigateToTerminal = { currentViewMode = AppViewMode.TERMINAL },
                                onNavigateToBrowser = { currentViewMode = AppViewMode.BROWSER }
                            )
                        }

                        // Persistent Floating IDE Screen
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val isVisible = currentViewMode == AppViewMode.IDE
                                    alpha = if (isVisible) 1f else 0f
                                    translationX = if (isVisible) 0f else 20000f
                                }
                                // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                .hiddenWhileOffscreen(currentViewMode == AppViewMode.IDE)
                        ) {
                            IdeScreen(
                                viewModel = viewModel,
                                isVisible = currentViewMode == AppViewMode.IDE,
                                onNavigateToChat = { currentViewMode = AppViewMode.CHAT },
                                onExecuteRunCommand = { cmd ->
                                    // Connect with terminal / chat execution
                                },
                                onNavigateToTerminal = { currentViewMode = AppViewMode.TERMINAL },
                                onNavigateToBrowser = { currentViewMode = AppViewMode.BROWSER }
                            )
                        }

                        // Persistent Floating Terminal Screen
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val isVisible = currentViewMode == AppViewMode.TERMINAL
                                    alpha = if (isVisible) 1f else 0f
                                    translationX = if (isVisible) 0f else 20000f
                                }
                                // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                .hiddenWhileOffscreen(currentViewMode == AppViewMode.TERMINAL)
                        ) {
                            val terminalSessions by ai.antigem.data.local.LocalTerminalManager.sessions.collectAsState()
                            if (currentViewMode == AppViewMode.TERMINAL || (hasEverOpenedTerminal && terminalSessions.isNotEmpty())) {
                                LocalTerminalContent(
                                    onClose = { currentViewMode = AppViewMode.CHAT },
                                    isVisible = currentViewMode == AppViewMode.TERMINAL,
                                    // the drawer's gear: Settings lives on the chat screen
                                    onOpenSettings = {
                                        currentViewMode = AppViewMode.CHAT
                                        viewModel.requestSettingsSection("TERMINAL", ChatViewModel.Surface.FLOATING)
                                    }
                                )
                            }
                        }

                        // Persistent Floating Browser Screen
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    val isVisible = currentViewMode == AppViewMode.BROWSER
                                    alpha = if (isVisible) 1f else 0f
                                    translationX = if (isVisible) 0f else 20000f
                                }
                                // hidden: out of TalkBack's and the keyboard's reach (draws the same)
                                .hiddenWhileOffscreen(currentViewMode == AppViewMode.BROWSER)
                        ) {
                            BrowserScreen(
                                isVisible = currentViewMode == AppViewMode.BROWSER,
                                onClose = { currentViewMode = AppViewMode.CHAT }
                            )
                        }

                    // drag handle: the card moves, and at least 96 px of it stays on screen
                    Box(
                        Modifier
                            .align(Alignment.TopCenter)
                            .offset(y = 4.dp)
                            .size(width = 72.dp, height = 20.dp)
                            .pointerInput(Unit) {
                                detectTapGestures { resizeMode = !resizeMode }
                            }
                            .pointerInput(container) {
                                detectDragGestures(
                                    onDragEnd = { saveWindow() },
                                    onDrag = { change, move ->
                                        change.consume()
                                        drag = Offset(drag.x + move.x, drag.y + move.y)
                                        clampDrag(widthFraction * container.width, heightFraction * container.height)
                                    }
                                )
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Box(
                            Modifier
                                .size(width = 40.dp, height = 4.dp)
                                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.35f), RoundedCornerShape(2.dp))
                        )
                    }

                    // corner grips: drag any corner to resize; size and place are kept for the next window
                    if (resizeMode) {
                        ResizeCorner(
                            Modifier.align(Alignment.TopStart),
                            onDelta = { dx, dy -> resizeFrom(left = true, top = true, dx = dx, dy = dy) },
                            onEnd = { saveWindow() }
                        )
                        ResizeCorner(
                            Modifier.align(Alignment.TopEnd),
                            onDelta = { dx, dy -> resizeFrom(left = false, top = true, dx = dx, dy = dy) },
                            onEnd = { saveWindow() }
                        )
                        ResizeCorner(
                            Modifier.align(Alignment.BottomStart),
                            onDelta = { dx, dy -> resizeFrom(left = true, top = false, dx = dx, dy = dy) },
                            onEnd = { saveWindow() }
                        )
                        ResizeCorner(
                            Modifier.align(Alignment.BottomEnd),
                            onDelta = { dx, dy -> resizeFrom(left = false, top = false, dx = dx, dy = dy) },
                            onEnd = { saveWindow() }
                        )
                    }
                    }
                }
            }
        }
    }
}

/** One corner grip of the floating card: a 32 dp touch area with a faint dot. */
@Composable
private fun ResizeCorner(
    modifier: Modifier,
    onDelta: (Float, Float) -> Unit,
    onEnd: () -> Unit
) {
    Box(
        modifier
            .size(32.dp)
            .pointerInput(Unit) {
                detectDragGestures(
                    onDragEnd = onEnd,
                    onDrag = { change, drag ->
                        change.consume()
                        onDelta(drag.x, drag.y)
                    }
                )
            },
        contentAlignment = Alignment.Center
    ) {
        Box(
            Modifier
                .size(6.dp)
                .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.18f), RoundedCornerShape(3.dp))
        )
    }
}
