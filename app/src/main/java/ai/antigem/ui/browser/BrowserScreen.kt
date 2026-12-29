package ai.antigem.ui.browser
import ai.antigem.ui.drawer.inlineFocus

import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
import ai.antigem.ui.drawer.FocusSheet as ModalBottomSheet
import ai.antigem.theme.LocalWindowColors
import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import android.graphics.Bitmap
import android.util.Log
import android.view.ViewGroup
import android.webkit.*
import androidx.activity.compose.BackHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.animation.*
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.AddToHomeScreen
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import ai.antigem.ui.components.hiddenWhileOffscreen
import androidx.compose.ui.graphics.toArgb

import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import java.net.URLEncoder
import kotlinx.coroutines.launch
import ai.antigem.i18n.L
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.foundation.selection.toggleable

/**
 * Tab model representing a live web session with its own state and WebView.
 */
typealias BrowserTab = BrowserTabSession

private fun formatBrowserUrl(input: String): String {
    val trimmed = input.trim()
    if (trimmed.isBlank()) return ""
    if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true) ||
        trimmed.startsWith("file://", ignoreCase = true) ||
        trimmed.startsWith("about:", ignoreCase = true)) {
        return trimmed
    }
    // Check if it's localhost or an IP/host with optional port
    if (trimmed.startsWith("localhost", ignoreCase = true) ||
        trimmed.startsWith("127.0.0.1") ||
        trimmed.startsWith("192.168.") ||
        trimmed.startsWith("10.0.") ||
        trimmed.matches(Regex("^[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,}(/.*)?$")) ||
        (trimmed.contains(":") && trimmed.substringBefore(":").all { it.isLetterOrDigit() || it == '.' })) {
        return "http://$trimmed"
    }
    val encoded = try { URLEncoder.encode(trimmed, "UTF-8") } catch (_: Exception) { trimmed }
    return "https://www.google.com/search?q=$encoded"
}

@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
@Composable
fun BrowserScreen(
    isVisible: Boolean,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val sessionManager = BrowserSessionManager.instance
    val tabs = sessionManager.tabs
    val isDarkTheme = ai.antigem.theme.isAppInDarkTheme()
    var activeTabId by remember { mutableStateOf(sessionManager.activeTabId) }
    
    // Use TextFieldValue to support select-all on click / focus
    var textFieldValue by remember { mutableStateOf(TextFieldValue("")) }
    var isAddressFocused by remember { mutableStateOf(false) }
    var shouldSelectAllOnNextValueChange by remember { mutableStateOf(false) }
    var showTabOverview by remember { mutableStateOf(false) }
    var showMoreMenu by remember { mutableStateOf(false) }
    var showBookmarks by remember { mutableStateOf(false) }
    LaunchedEffect(isDarkTheme) { sessionManager.updateDarkTheme(isDarkTheme) }
    var showClearDataConfirm by remember { mutableStateOf(false) }
    var showCdpEndpoint by remember { mutableStateOf(false) }
    var isControlsVisible by remember { mutableStateOf(true) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    var footerHeightPx by remember { mutableFloatStateOf(0f) }
    // The bottom bar is fixed like the top bar: the page area always ends right above it, so it never covers the page
    val navBarBottomPx = WindowInsets.navigationBars.getBottom(density)
    val footerOverlapDp = with(density) { (footerHeightPx - navBarBottomPx).coerceAtLeast(0f).toDp() }

    val context = LocalContext.current
    val focusRequester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current

    // Initialize speed dial shortcuts and typed history from storage
    LaunchedEffect(Unit) {
        sessionManager.loadShortcutsIfNeeded(context)
        sessionManager.loadHistoryIfNeeded(context)
    }

    // Ensure at least one tab exists when opening browser
    LaunchedEffect(isVisible) {
        if (isVisible && sessionManager.tabs.isEmpty()) {
            val newTab = sessionManager.addNewTab(url = "", title = "New Tab", activate = true)
            activeTabId = newTab.id
        }
    }

    LaunchedEffect(sessionManager.activeTabId) {
        if (sessionManager.activeTabId != null) {
            activeTabId = sessionManager.activeTabId
        }
    }

    val activeTab = tabs.find { it.id == activeTabId } ?: tabs.firstOrNull()
    val isHomePage = activeTab == null || activeTab.url.isBlank() || activeTab.url == "about:blank"

    // When on home page or tab overview or address focused, always show controls
    LaunchedEffect(isHomePage, showTabOverview, isAddressFocused) {
        if (isHomePage || showTabOverview || isAddressFocused) {
            isControlsVisible = true
        }
    }

    // Sync status bar color with header
    val view = LocalView.current
    val barBackgroundColor = MaterialTheme.colorScheme.background
    if (!view.isInEditMode) {
        val activity = view.context as? Activity
        if (activity != null && activity !is ai.antigem.ui.bubble.FloatingChatActivity && isVisible) {
            DisposableEffect(isDarkTheme, isVisible, barBackgroundColor) {
                val window = activity.window
                val insetsController = WindowCompat.getInsetsController(window, view)
                val originalStatusBarColor = window.statusBarColor
                val originalIsLightStatusBars = insetsController.isAppearanceLightStatusBars

                window.statusBarColor = barBackgroundColor.toArgb()
                insetsController.isAppearanceLightStatusBars = !isDarkTheme

                onDispose {
                    window.statusBarColor = originalStatusBarColor
                    insetsController.isAppearanceLightStatusBars = originalIsLightStatusBars
                }
            }
        }
    }

    // Sync address input when active tab changes and address bar is not focused
    LaunchedEffect(activeTab?.url, isAddressFocused) {
        if (!isAddressFocused && activeTab != null) {
            val displayUrl = if (activeTab.url == "about:blank") "" else activeTab.url
            textFieldValue = TextFieldValue(text = displayUrl)
        }
    }

    // Manage WebViews pause/resume: only the active tab of a visible browser runs; every other tab (and all of
    // them while another page is in front) pauses itself via onPause() without calling process-wide pauseTimers(),
    // which would freeze other WebViews in the same process (Cloud Desktop, Colab Desktop, chat apps).
    LaunchedEffect(isVisible, activeTabId, tabs.size) {
        val active = if (isVisible) tabs.find { it.id == activeTabId } ?: tabs.firstOrNull() else null
        tabs.forEach { tab ->
            if (tab.id != active?.id) {
                tab.requestPause(true)
            }
        }
        active?.webView?.let { wv ->
            active.requestPause(false)
            if (!active.playback.stopped) wv.resumeTimers()
        }
    }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, isVisible, activeTabId) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    tabs.forEach { tab ->
                        tab.playback.stopped = false
                        if (tab.playback.capturing) tab.applyPlayback()
                    }
                    // only the tab on screen resumes: a hidden browser resumes nothing
                    if (isVisible) {
                        val active = tabs.find { it.id == activeTabId } ?: tabs.firstOrNull()
                        active?.webView?.let { wv ->
                            active.requestPause(false)
                            wv.resumeTimers()
                        }
                    }
                }
                Lifecycle.Event.ON_STOP -> {
                    tabs.forEach { tab ->
                        tab.playback.stopped = true
                        tab.requestPause(true)
                    }
                    // A temporary unlock of an AI-locked tab ends when the app goes to the background
                    tabs.forEach { it.userUnlocked = false }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Back button behavior:
    // If address bar is focused -> clear focus.
    // If tab overview is shown -> dismiss overview.
    // If active tab WebView has history -> navigate back in history.
    BackHandler(enabled = isVisible) {
        if (isAddressFocused) {
            isAddressFocused = false
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        } else if (showTabOverview) {
            showTabOverview = false
        } else if (activeTab?.webView?.canGoBack() == true) {
            activeTab.webView?.goBack()
        } else {
            onClose()
        }
    }

    fun navigateToUrl(rawUrl: String) {
        val targetUrl = formatBrowserUrl(rawUrl)
        if (targetUrl.isBlank()) return
        // Save to typed history
        sessionManager.addHistory(context, rawUrl, targetUrl)
        textFieldValue = TextFieldValue(text = targetUrl)
        isAddressFocused = false
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
        isControlsVisible = true
        sessionManager.openUrl(targetUrl, tabId = activeTabId, newTab = false)
    }

    fun addNewTab(url: String = "", title: String = "New Tab") {
        activeTab?.capturePreview()
        val newTab = sessionManager.addNewTab(url = url, title = title, activate = true)
        activeTabId = newTab.id
        textFieldValue = TextFieldValue(text = url)
        showTabOverview = false
        isControlsVisible = true
    }

    fun closeTab(tabId: String) {
        sessionManager.closeTab(tabId)
        activeTabId = sessionManager.activeTabId
        if (sessionManager.tabs.isEmpty()) {
            showTabOverview = false
            onClose()
        }
    }



    if (showTabOverview) {
        // Tab Overview Grid Screen (Screenshot 2)
        TabOverviewScreen(
            tabs = tabs,
            activeTabId = activeTabId,
            isDarkTheme = isDarkTheme,
            onSelectTab = { tabId ->
                activeTabId = tabId
                sessionManager.switchTab(tabId)
                showTabOverview = false
            },
            onCloseTab = { tabId ->
                closeTab(tabId)
            },
            onNewTab = {
                addNewTab()
            },
            onDeleteAllTabs = {
                sessionManager.closeAllTabs()
                showTabOverview = false
                onClose()
            },
            onCloseOverview = {
                showTabOverview = false
            }
        )
        return
    }

    val hasActivePage = activeTab != null && activeTab.url.isNotBlank() && activeTab.url != "about:blank"
    val subtleDivider = windowColors.border.copy(alpha = if (isDarkTheme) 0.35f else 0.7f)

    var showFindBar by remember(activeTab?.id, activeTab?.url, isVisible) { mutableStateOf(false) }
    if (showFindBar && activeTab != null && hasActivePage) {
        DisposableEffect(activeTab.id) {
            onDispose { sessionManager.clearFindInPage(activeTab.id) }
        }
        BackHandler { showFindBar = false }
    }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = barBackgroundColor,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = barBackgroundColor
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                ) {
                    val isHttps = activeTab?.url?.startsWith("https://", ignoreCase = true) == true
                    val isLocal = activeTab?.url?.contains("localhost") == true || activeTab?.url?.contains("127.0.0.1") == true
                    val pillBorderColor by animateColorAsState(
                        targetValue = if (isAddressFocused) windowColors.primary.copy(alpha = 0.85f) else Color.Transparent,
                        label = "pillBorder"
                    )
                    val showHostOnly = !isAddressFocused && hasActivePage

                    // Address pill: security badge, host (full URL while editing), reload / clear
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp)
                            .height(44.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClickLabel = L.browser.screen.searchOrTypeUrl
                            ) {
                                if (!isAddressFocused) {
                                    shouldSelectAllOnNextValueChange = true
                                    focusRequester.requestFocus()
                                }
                            },
                        shape = RoundedCornerShape(22.dp),
                        color = windowColors.fill,
                        border = BorderStroke(1.5.dp, pillBorderColor)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(start = 6.dp, end = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            val badgeTint = when {
                                isAddressFocused || !hasActivePage -> MaterialTheme.colorScheme.onSurfaceVariant
                                isHttps -> windowColors.success
                                isLocal -> windowColors.primary
                                else -> windowColors.warning
                            }
                            Box(
                                modifier = Modifier
                                    .size(32.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (isAddressFocused || !hasActivePage) Color.Transparent
                                        else badgeTint.copy(alpha = 0.13f)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = when {
                                        isAddressFocused || !hasActivePage -> Icons.Rounded.Search
                                        isHttps -> Icons.Rounded.Lock
                                        isLocal -> Icons.Rounded.Computer
                                        else -> Icons.Rounded.Language
                                    },
                                    contentDescription = when {
                                        !hasActivePage -> null
                                        isHttps -> L.browser.screen.secureConnection
                                        isLocal -> L.browser.screen.localServer
                                        else -> L.browser.screen.notSecure
                                    },
                                    modifier = Modifier.size(if (isAddressFocused || !hasActivePage) 19.dp else 15.dp),
                                    tint = badgeTint
                                )
                            }

                            Spacer(modifier = Modifier.width(6.dp))

                            BasicTextField(
                                value = textFieldValue,
                                onValueChange = { newVal ->
                                    if (shouldSelectAllOnNextValueChange) {
                                        shouldSelectAllOnNextValueChange = false
                                        if (newVal.text == textFieldValue.text && newVal.text.isNotEmpty()) {
                                            textFieldValue = newVal.copy(selection = TextRange(0, newVal.text.length))
                                        } else {
                                            textFieldValue = newVal
                                        }
                                    } else {
                                        textFieldValue = newVal
                                    }
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .focusRequester(focusRequester)
                                    .onFocusChanged { focusState ->
                                        val wasFocused = isAddressFocused
                                        isAddressFocused = focusState.isFocused
                                        if (focusState.isFocused && !wasFocused) {
                                            shouldSelectAllOnNextValueChange = true
                                            if (textFieldValue.text.isNotEmpty()) {
                                                textFieldValue = textFieldValue.copy(
                                                    selection = TextRange(0, textFieldValue.text.length)
                                                )
                                            }
                                        } else if (!focusState.isFocused) {
                                            shouldSelectAllOnNextValueChange = false
                                        }
                                    },
                                textStyle = TextStyle(
                                    color = MaterialTheme.colorScheme.onSurface,
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Normal
                                ),
                                singleLine = true,
                                cursorBrush = SolidColor(windowColors.primary),
                                keyboardOptions = KeyboardOptions(
                                    keyboardType = KeyboardType.Uri,
                                    imeAction = ImeAction.Go
                                ),
                                keyboardActions = KeyboardActions(
                                    onGo = { navigateToUrl(textFieldValue.text) }
                                ),
                                decorationBox = { innerTextField ->
                                    Box(
                                        modifier = Modifier.fillMaxWidth(),
                                        contentAlignment = Alignment.CenterStart
                                    ) {
                                        if (textFieldValue.text.isEmpty() && !isAddressFocused) {
                                            Text(
                                                text = L.browser.screen.searchOrTypeUrl,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                                fontSize = 14.5.sp,
                                                maxLines = 1
                                            )
                                        }
                                        if (showHostOnly) {
                                            // Resting state shows just the site, like a modern browser; the full URL appears on tap
                                            Text(
                                                text = browserDisplayHost(activeTab?.url.orEmpty()),
                                                color = MaterialTheme.colorScheme.onSurface,
                                                fontSize = 14.5.sp,
                                                fontWeight = FontWeight.Medium,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.clearAndSetSemantics { }
                                            )
                                        }
                                        Box(modifier = Modifier.graphicsLayer { alpha = if (showHostOnly) 0f else 1f }) {
                                            innerTextField()
                                        }
                                    }
                                }
                            )

                            if (isAddressFocused) {
                                if (textFieldValue.text.isNotEmpty()) {
                                    BrowserBarIconButton(
                                        icon = Icons.Rounded.Cancel,
                                        contentDescription = L.common.clear,
                                        onClick = {
                                            textFieldValue = TextFieldValue("")
                                            focusRequester.requestFocus()
                                        },
                                        size = 36.dp,
                                        iconSize = 18.dp,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f)
                                    )
                                }
                            } else if (hasActivePage) {
                                val loading = activeTab?.isLoading == true
                                BrowserBarIconButton(
                                    icon = if (loading) Icons.Rounded.Close else Icons.Rounded.Refresh,
                                    contentDescription = if (loading) L.common.stop else L.common.reload,
                                    onClick = {
                                        if (activeTab?.isLoading == true) {
                                            activeTab.stopLoading(sessionManager.getMainHandler())
                                        } else if (activeTab != null) {
                                            sessionManager.reloadTab(activeTab.id)
                                        }
                                    },
                                    size = 36.dp,
                                    iconSize = 20.dp,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }

                    if (showFindBar && activeTab != null && hasActivePage) {
                        val findFocus = remember { FocusRequester() }
                        LaunchedEffect(Unit) { findFocus.requestFocus() }
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                            BasicTextField(
                                value = activeTab.findQuery,
                                onValueChange = { sessionManager.findInPage(activeTab.id, it) },
                                modifier = Modifier.weight(1f).focusRequester(findFocus),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyMedium.copy(color = MaterialTheme.colorScheme.onSurface),
                                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                keyboardActions = KeyboardActions(onSearch = { sessionManager.findNextInPage(activeTab.id, true) }),
                                decorationBox = { field ->
                                    Box {
                                        if (activeTab.findQuery.isEmpty()) Text(L.browser.screen.findPlaceholder, maxLines = 1)
                                        field()
                                    }
                                }
                            )
                            Text(L.browser.screen.findMatches(activeTab.findActiveMatch, activeTab.findTotalMatches),
                                style = MaterialTheme.typography.labelMedium)
                            IconButton(onClick = { sessionManager.findNextInPage(activeTab.id, false) }) {
                                Icon(Icons.Rounded.KeyboardArrowUp, L.browser.screen.previousMatch)
                            }
                            IconButton(onClick = { sessionManager.findNextInPage(activeTab.id, true) }) {
                                Icon(Icons.Rounded.KeyboardArrowDown, L.browser.screen.nextMatch)
                            }
                            IconButton(onClick = { showFindBar = false }) { Icon(Icons.Rounded.Close, L.common.close) }
                        }
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = subtleDivider)
                }
            }
        },
        bottomBar = {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .onGloballyPositioned { coords ->
                        if (coords.size.height > 0) {
                            footerHeightPx = coords.size.height.toFloat()
                        }
                    },
                color = barBackgroundColor
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    HorizontalDivider(thickness = 0.5.dp, color = subtleDivider)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .height(56.dp)
                            .padding(horizontal = 10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        val canGoBack = activeTab?.canGoBack == true || activeTab?.webView?.canGoBack() == true
                        val canGoForward = activeTab?.canGoForward == true || activeTab?.webView?.canGoForward() == true

                        BrowserBarIconButton(
                            icon = Icons.Rounded.ChevronLeft,
                            contentDescription = L.common.back,
                            enabled = canGoBack,
                            iconSize = 30.dp,
                            onClick = {
                                if (activeTab?.webView?.canGoBack() == true) {
                                    activeTab.webView?.goBack()
                                }
                            }
                        )

                        BrowserBarIconButton(
                            icon = Icons.Rounded.ChevronRight,
                            contentDescription = L.browser.screen.forward,
                            enabled = canGoForward,
                            iconSize = 30.dp,
                            onClick = {
                                if (activeTab?.webView?.canGoForward() == true) {
                                    activeTab.webView?.goForward()
                                }
                            }
                        )

                        BrowserBarIconButton(
                            icon = if (isHomePage) Icons.Rounded.Home else Icons.Outlined.Home,
                            contentDescription = L.common.home,
                            tint = if (isHomePage) windowColors.primary else null,
                            onClick = {
                                sessionManager.openUrl("about:blank", tabId = activeTabId, newTab = false)
                                textFieldValue = TextFieldValue("")
                            }
                        )

                        // Tab switcher: rounded counter square
                        Box(
                            modifier = Modifier
                                .size(48.dp)
                                .clip(CircleShape)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = L.browser.screen.openTabSwitcher
                                ) {
                                    activeTab?.capturePreview()
                                    showTabOverview = true
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            val tabCount = tabs.size.coerceAtLeast(1)
                            Box(
                                modifier = Modifier
                                    .size(23.dp)
                                    .border(
                                        BorderStroke(1.8.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)),
                                        RoundedCornerShape(7.dp)
                                    ),
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = if (tabCount > 99) ":)" else "$tabCount",
                                    fontSize = if (tabCount > 9) 10.sp else 11.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.9f),
                                    modifier = Modifier.clearAndSetSemantics {
                                        contentDescription = L.browser.screen.tabsCount(tabCount)
                                    }
                                )
                            }
                        }

                        BrowserBarIconButton(
                            icon = Icons.Rounded.MoreHoriz,
                            contentDescription = L.browser.screen.moreOptions,
                            tint = if (showMoreMenu) windowColors.primary else null,
                            onClick = { showMoreMenu = true }
                        )
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = paddingValues.calculateTopPadding())
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Persistent WebViews in fixed full-screen overlay architecture
            val coveredForTalkBack = ai.antigem.ui.components.LocalCoveredForTalkBack.current
            tabs.filter { it.id == activeTabId || it.webView != null }.forEach { tab ->
                key(tab.id) {
                    val isActive = tab.id == activeTabId
                    val tabOnScreen = isActive && isVisible && !isHomePage
                    SideEffect {
                        tab.isOnScreen = tabOnScreen
                    }
                    // A temporary unlock ends as soon as the user leaves this tab or the browser screen
                    LaunchedEffect(tabOnScreen) {
                        if (!tabOnScreen) tab.userUnlocked = false
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(bottom = footerOverlapDp)
                            .inlineFocus(isActive && !isHomePage && isAddressFocused)
                            .graphicsLayer {
                                alpha = if (isActive && !isHomePage) 1f else 0f
                                translationX = if (isActive && !isHomePage) 0f else -20000f
                            }
                            // a background tab: out of TalkBack's and the keyboard's reach (draws the same)
                            .hiddenWhileOffscreen(isActive && !isHomePage && !isAddressFocused)
                    ) {
                        AndroidView(
                            factory = { ctx ->
                                // Only update attaches the WebView, including after a capture.
                                android.widget.FrameLayout(ctx).apply {
                                    layoutParams = ViewGroup.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        ViewGroup.LayoutParams.MATCH_PARENT
                                    )
                                }
                            },
                            update = { container ->
                                val wv = sessionManager.ensureWebViewAttached(container.context, tab, isDarkTheme)
                                // Reading Compose state here schedules another update for a
                                // replacement container when the capture releases the view.
                                if (tab.captureOwnsView && !tabOnScreen) return@AndroidView
                                if (wv.parent != container) {
                                    (wv.parent as? ViewGroup)?.removeView(wv)
                                    container.removeAllViews()
                                    container.addView(wv, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                                }
                                tab.webView = wv
                                // the page inside a WebView isn't in Compose's tree: hide a background tab's (or one under
                                // the page overview) from TalkBack here
                                container.importantForAccessibility =
                                    if (tabOnScreen && !isAddressFocused && !coveredForTalkBack) android.view.View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
                                    else android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                                val darkWeb = sessionManager.darkWebPagesEnabled && isDarkTheme
                                wv.setBackgroundColor(if (darkWeb) android.graphics.Color.BLACK else android.graphics.Color.WHITE)
                                @Suppress("DEPRECATION")
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                                    wv.settings.isAlgorithmicDarkeningAllowed = darkWeb
                                } else if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                                    wv.settings.forceDark = if (darkWeb) WebSettings.FORCE_DARK_ON else WebSettings.FORCE_DARK_OFF
                                }

                                wv.setOnScrollChangeListener { _, _, scrollY, _, _ ->
                                    tab.scrollY = scrollY
                                }

                                if (isActive && isVisible && !isHomePage) {
                                    tab.requestPause(false)
                                } else if (!tab.isBackgroundActive) {
                                    tab.requestPause(true)
                                }
                            },
                            onRelease = { container ->
                                (tab.webView?.parent as? CaptureHost)?.release(container)
                                container.removeAllViews()
                            },
                            modifier = Modifier.fillMaxSize().inlineFocus(
                                isActive && tab.pendingDialog != null && !isAddressFocused,
                                ai.antigem.ui.drawer.FocusTarget.Dialog
                            )
                        )

                        // Browser MCP agent: cursor, clicks and a glowing frame drawn over the page
                        ai.antigem.ui.browser.mcp.BrowserAgentOverlay(tab.id, topInset = if (tab.agentLocked) 62.dp else 10.dp)

                        if (tab.blocksUserInput) {
                            BrowserAiLockOverlay(
                                busy = tab.aiBusy,
                                onScreen = isActive && isVisible,
                                onUnlock = { tab.userUnlocked = true }
                            )
                        }

                        // Browser MCP explicit lock (browser_lock): touches blocked, draggable Unlock pill
                        if (tab.agentLocked) {
                            ai.antigem.ui.browser.mcp.BrowserAgentLockOverlay(
                                onUnlock = { ai.antigem.ui.browser.mcp.BrowserAgentLock.unlockByUser(tab) }
                            )
                        }
                        // A page alert/confirm/prompt the tab is waiting on
                        ai.antigem.ui.browser.mcp.BrowserJsDialogCard(tab)
                    }
                }
            }

            // Progress Bar (Pinned right below header)
            val animatedProgress by animateFloatAsState(
                targetValue = if (activeTab?.isLoading == true) (activeTab.progress / 100f).coerceIn(0.06f, 1f) else 0f,
                label = "progress"
            )

            if (activeTab?.isLoading == true && animatedProgress > 0f) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .align(Alignment.TopCenter)
                        .height(2.5.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { animatedProgress },
                        modifier = Modifier.fillMaxSize(),
                        color = windowColors.primary,
                        trackColor = Color.Transparent
                    )
                }
            }

            // Speed Dial Home View
            if (isHomePage) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(bottom = paddingValues.calculateBottomPadding())
                        .inlineFocus(isAddressFocused)
                        .hiddenWhileOffscreen(!isAddressFocused)
                ) {
                    SpeedDialHomeView(
                        shortcuts = sessionManager.shortcuts,
                        onBookmarks = if (sessionManager.bookmarks.isEmpty()) null else ({ showBookmarks = true }),
                        isDark = isDarkTheme,
                        onOpenShortcut = { shortcut ->
                            navigateToUrl(shortcut.url)
                        },
                        onAddShortcut = { title, url ->
                            sessionManager.addShortcut(context, title, url)
                        },
                        onRemoveShortcut = { id ->
                            sessionManager.removeShortcut(context, id)
                        }
                    )
                }
            }

            // Search & Typed History Dropdown Overlay (Shown on search bar focus)
            if (isAddressFocused) {
                SearchHistoryOverlay(
                    currentInput = textFieldValue.text,
                    historyItems = sessionManager.typedHistory,
                    isDark = isDarkTheme,
                    onSelectHistory = { targetUrl ->
                        navigateToUrl(targetUrl)
                    },
                    onInsertHistory = { queryOrUrl ->
                        textFieldValue = TextFieldValue(
                            text = queryOrUrl,
                            selection = TextRange(queryOrUrl.length)
                        )
                    },
                    onRemoveHistory = { id ->
                        sessionManager.removeHistory(context, id)
                    },
                    onClearAllHistory = {
                        sessionManager.clearHistory(context)
                    },
                    onDismiss = {
                        isAddressFocused = false
                        focusManager.clearFocus(force = true)
                        keyboardController?.hide()
                    }
                )
            }
        }
    }

    if (isVisible) {
        sessionManager.fullscreenCustomView?.let { custom ->
            DisposableEffect(custom) { onDispose { sessionManager.exitFullscreen() } }
            BackHandler { sessionManager.exitFullscreen() }
            Box(Modifier.fillMaxSize().background(Color.Black)) {
                AndroidView(factory = {
                    (custom.parent as? ViewGroup)?.removeView(custom)
                    custom
                }, modifier = Modifier.fillMaxSize())
                IconButton(
                    onClick = { sessionManager.exitFullscreen() },
                    modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                ) { Icon(Icons.Rounded.Close, L.browser.screen.exitFullscreen, tint = Color.White) }
            }
        }
    }

    if (showBookmarks) {
        ModalBottomSheet(
            onDismissRequest = { showBookmarks = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Text(L.browser.screen.bookmarks, Modifier.padding(16.dp), style = MaterialTheme.typography.titleLarge)
            if (sessionManager.bookmarks.isEmpty()) Text(L.browser.screen.noBookmarks, Modifier.padding(20.dp))
            LazyColumn(Modifier.fillMaxWidth().navigationBarsPadding()) {
                items(sessionManager.bookmarks, key = { it.id }) { item ->
                    ListItem(
                        headlineContent = { Text(item.title.ifBlank { item.url }, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        supportingContent = { Text(browserDisplayHost(item.url), maxLines = 1) },
                        modifier = Modifier.clickable {
                            showBookmarks = false
                            navigateToUrl(item.url)
                        },
                        trailingContent = {
                            IconButton(onClick = { sessionManager.removeBookmark(context, item.url) }) {
                                Icon(Icons.Rounded.Delete, L.common.delete)
                            }
                        }
                    )
                }
            }
        }
    }

    if (showMoreMenu) {
        BrowserMenuSheet(
            onBookmarks = { showBookmarks = true },
            onFind = { showFindBar = true },
            activeTab = activeTab,
            hasActivePage = hasActivePage,
            onDismiss = { showMoreMenu = false },
            onNewTab = { addNewTab() },
            onReload = {
                if (activeTab != null && hasActivePage) sessionManager.reloadTab(activeTab.id)
            },
            onToggleDesktop = { sessionManager.toggleDesktopMode(activeTab, context) },
            onToggleDevTools = {
                if (activeTab != null) {
                    val wv = activeTab.webView ?: sessionManager.ensureWebViewAttached(context, activeTab, isDarkTheme)
                    if (activeTab.isDevToolsEnabled) {
                        ErudaHelper.toggle(wv)
                    } else {
                        activeTab.isDevToolsEnabled = true
                        ErudaHelper.inject(wv, showImmediately = true)
                    }
                }
            },
            onClearTabCache = {
                activeTab?.webView?.clearCache(true)
                android.widget.Toast.makeText(context, L.browser.screen.tabCacheCleared, android.widget.Toast.LENGTH_SHORT).show()
            },
            onClearBrowsingData = { showClearDataConfirm = true },
            onAutomationEndpoint = { showCdpEndpoint = true },
            onCloseBrowser = { onClose() }
        )
    }

    if (showCdpEndpoint) {
        ai.antigem.ui.browser.mcp.CdpEndpointSheet(onDismiss = { showCdpEndpoint = false })
    }

    if (showClearDataConfirm) {
        AlertDialog(
            onDismissRequest = { showClearDataConfirm = false },
            shape = RoundedCornerShape(24.dp),
            containerColor = MaterialTheme.colorScheme.background,
            icon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.error.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.DeleteForever,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(24.dp)
                    )
                }
            },
            title = { Text(L.browser.screen.clearBrowsingData, fontWeight = FontWeight.SemiBold) },
            text = {
                Text(
                    L.browser.screen.thisDeletesAllCookiesSiteData,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showClearDataConfirm = false
                        sessionManager.clearAllBrowsingData(context) {
                            activeTabId = sessionManager.activeTabId
                            textFieldValue = TextFieldValue("")
                            android.widget.Toast.makeText(context, L.browser.screen.browsingDataCleared, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.browser.screen.clearAll)
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearDataConfirm = false }) {
                    Text(L.common.cancel)
                }
            }
        )
    }
}

/** Host shown in the resting address pill ("github.com", "localhost:8080"); falls back to the raw URL. */
private fun browserDisplayHost(url: String): String {
    val uri = try { android.net.Uri.parse(url) } catch (_: Exception) { null }
    val host = uri?.host
    if (host.isNullOrBlank()) return url
    val port = uri.port
    return host.removePrefix("www.") + if (port > 0) ":$port" else ""
}

@Composable
private fun BrowserBarIconButton(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    enabled: Boolean = true,
    size: androidx.compose.ui.unit.Dp = 48.dp,
    iconSize: androidx.compose.ui.unit.Dp = 24.dp,
    tint: Color? = null
) {
    val baseTint = tint ?: MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    Box(
        modifier = Modifier
            .size(size)
            .clip(CircleShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDescription,
            tint = if (enabled) baseTint else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.25f),
            modifier = Modifier.size(iconSize)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BrowserMenuSheet(
    onBookmarks: () -> Unit,
    onFind: () -> Unit,
    activeTab: BrowserTab?,
    hasActivePage: Boolean,
    onDismiss: () -> Unit,
    onNewTab: () -> Unit,
    onReload: () -> Unit,
    onToggleDesktop: () -> Unit,
    onToggleDevTools: () -> Unit,
    onClearTabCache: () -> Unit,
    onClearBrowsingData: () -> Unit,
    onAutomationEndpoint: () -> Unit,
    onCloseBrowser: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    // Slide the sheet away first, then run the action
    fun closeThen(action: () -> Unit) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            action()
        }
    }

    val manager = BrowserSessionManager.instance
    val context = LocalContext.current
    val dark = ai.antigem.theme.isAppInDarkTheme()
    fun toast(message: String) = Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    fun launchIntent(intent: Intent) {
        runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { toast(L.common.failed) }
    }
    val groupColor = windowColors.fill
    val dividerColor = windowColors.border.copy(alpha = 0.5f)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.background,
        tonalElevation = 0.dp,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        dragHandle = {
            Box(
                modifier = Modifier
                    .padding(top = 10.dp, bottom = 6.dp)
                    .size(width = 36.dp, height = 4.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.2f))
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState())
                .padding(bottom = 20.dp)
        ) {
            // Current page header
            val url = activeTab?.url.orEmpty()
            val isHttps = url.startsWith("https://", ignoreCase = true)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(RoundedCornerShape(13.dp))
                        .background(windowColors.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = when {
                            !hasActivePage -> Icons.Rounded.Home
                            isHttps -> Icons.Rounded.Lock
                            else -> Icons.Rounded.Language
                        },
                        contentDescription = null,
                        tint = windowColors.primary,
                        modifier = Modifier.size(20.dp)
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (hasActivePage) activeTab?.title?.takeIf { it.isNotBlank() } ?: browserDisplayHost(url) else L.browser.screen.newTab,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (hasActivePage) browserDisplayHost(url) else L.browser.screen.startPage,
                        fontSize = 12.5.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            // Quick action tiles
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                BrowserMenuTile(
                    icon = Icons.Rounded.Add,
                    label = L.common.newTab,
                    modifier = Modifier.weight(1f),
                    onClick = { closeThen(onNewTab) }
                )
                BrowserMenuTile(
                    icon = Icons.Rounded.Refresh,
                    label = L.common.reload,
                    enabled = hasActivePage,
                    modifier = Modifier.weight(1f),
                    onClick = { closeThen(onReload) }
                )
                BrowserMenuTile(
                    icon = Icons.Rounded.DesktopWindows,
                    label = L.browser.screen.desktop,
                    active = activeTab?.isDesktopMode == true,
                    isSwitch = true,
                    modifier = Modifier.weight(1f),
                    onClick = { closeThen(onToggleDesktop) }
                )
            }
            Spacer(Modifier.height(10.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                val saved = manager.isBookmarked(url)
                BrowserMenuTile(
                    icon = if (saved) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                    label = if (saved) L.browser.screen.bookmarked else L.browser.screen.bookmarkPage,
                    active = saved,
                    enabled = hasActivePage,
                    modifier = Modifier.weight(1f),
                    onClick = { closeThen {
                        val added = manager.toggleBookmark(context, activeTab?.title.orEmpty(), url)
                        toast(if (added) L.browser.screen.bookmarkAdded else L.browser.screen.bookmarkRemoved)
                    } }
                )
                BrowserMenuTile(Icons.Rounded.Search, L.browser.screen.findInPage, { closeThen(onFind) },
                    modifier = Modifier.weight(1f), enabled = hasActivePage)
                BrowserMenuTile(
                    icon = Icons.Rounded.Code,
                    label = "DevTools",
                    active = activeTab?.isDevToolsEnabled == true,
                    isSwitch = true,
                    modifier = Modifier.weight(1f),
                    onClick = { closeThen(onToggleDevTools) }
                )
            }

            Spacer(modifier = Modifier.height(16.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = groupColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    if (hasActivePage) {
                        BrowserMenuRow(Icons.Rounded.ContentCopy, L.browser.screen.copyUrl, {
                            closeThen {
                                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText(null, url))
                                toast(L.browser.screen.linkCopied)
                            }
                        })
                        BrowserMenuRow(Icons.Rounded.Share, L.browser.screen.sharePage, {
                            closeThen {
                                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, url)
                                launchIntent(Intent.createChooser(send, L.browser.screen.sharePage))
                            }
                        })
                        BrowserMenuRow(Icons.Rounded.OpenInNew, L.browser.screen.openExternal, {
                            closeThen {
                                val uri = Uri.parse(url)
                                if (uri.scheme in listOf("http", "https")) launchIntent(Intent(Intent.ACTION_VIEW, uri))
                                else toast(L.common.failed)
                            }
                        })
                        // an icon on the home screen that opens this page in AntiGem's browser
                        val homeContext = androidx.compose.ui.platform.LocalContext.current
                        BrowserMenuRow(
                            icon = Icons.AutoMirrored.Rounded.AddToHomeScreen,
                            title = L.common.addToHomeScreen,
                            subtitle = L.browser.screen.anIconThatOpensThisPage,
                            onClick = {
                                val pageTitle = activeTab?.title?.takeIf { it.isNotBlank() } ?: browserDisplayHost(url)
                                closeThen { ai.antigem.data.homescreen.HomeShortcuts.pinWeb(homeContext, pageTitle, url) }
                            }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 60.dp),
                            thickness = 0.5.dp,
                            color = dividerColor
                        )
                    }
                    BrowserMenuRow(Icons.Rounded.Bookmarks, L.browser.screen.bookmarks, { closeThen(onBookmarks) },
                        subtitle = manager.bookmarks.size.toString())
                    BrowserMenuRow(Icons.Rounded.Shield, L.browser.screen.blockTrackers,
                        { manager.setBlockTrackers(context, !manager.blockTrackersEnabled) },
                        subtitle = L.browser.screen.blockTrackersHint, checked = manager.blockTrackersEnabled)
                    BrowserMenuRow(Icons.Rounded.DarkMode, L.browser.screen.darkWebPages,
                        { manager.setDarkWebPages(context, !manager.darkWebPagesEnabled, dark) },
                        subtitle = L.browser.screen.darkWebPagesHint, checked = manager.darkWebPagesEnabled)
                    val endpoint by ai.antigem.ui.browser.mcp.CdpEndpoint.state.collectAsState()
                    BrowserMenuRow(
                        icon = Icons.Rounded.Hub,
                        title = L.browser.cdp.menuTitle,
                        subtitle = if (endpoint.enabled) L.browser.cdp.menuOn else L.browser.cdp.menuOff,
                        onClick = { closeThen(onAutomationEndpoint) }
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 60.dp),
                        thickness = 0.5.dp,
                        color = dividerColor
                    )
                    BrowserMenuRow(
                        icon = Icons.Rounded.CleaningServices,
                        title = L.browser.screen.clearTabCache,
                        subtitle = L.browser.screen.reloadThisSitesFilesFresh,
                        onClick = { closeThen(onClearTabCache) }
                    )
                    HorizontalDivider(
                        modifier = Modifier.padding(start = 60.dp),
                        thickness = 0.5.dp,
                        color = dividerColor
                    )
                    BrowserMenuRow(
                        icon = Icons.Rounded.DeleteForever,
                        title = L.browser.screen.clearBrowsingData2,
                        subtitle = L.browser.screen.cookiesLoginsHistoryAndAllTabs,
                        tint = MaterialTheme.colorScheme.error,
                        onClick = { closeThen(onClearBrowsingData) }
                    )
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Surface(
                shape = RoundedCornerShape(18.dp),
                color = groupColor,
                modifier = Modifier.fillMaxWidth()
            ) {
                BrowserMenuRow(
                    icon = Icons.Rounded.PowerSettingsNew,
                    title = L.browser.screen.closeBrowser,
                    tint = MaterialTheme.colorScheme.error,
                    onClick = { closeThen(onCloseBrowser) }
                )
            }
        }
    }
}

@Composable
private fun BrowserMenuTile(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    active: Boolean = false,
    // an on/off tile (Desktop, DevTools): TalkBack says "Switch, On / Off" instead of "Button"
    isSwitch: Boolean = false
) {
    val windowColors = LocalWindowColors.current
    val container by animateColorAsState(
        targetValue = if (active) windowColors.primary.copy(alpha = 0.14f) else windowColors.fill,
        label = "tileBg"
    )
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
        active -> windowColors.primary
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f)
    }
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(container)
            .border(
                BorderStroke(1.dp, if (active) windowColors.primary.copy(alpha = 0.35f) else Color.Transparent),
                RoundedCornerShape(18.dp)
            )
            .then(
                if (isSwitch) Modifier.toggleable(value = active, enabled = enabled, role = Role.Switch, onValueChange = { onClick() })
                else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            )
            .padding(vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = label,
            fontSize = 11.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun BrowserMenuRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    subtitle: String? = null,
    tint: Color? = null,
    checked: Boolean? = null
) {
    val color = tint ?: MaterialTheme.colorScheme.onSurface
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (checked == null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.toggleable(checked, role = Role.Switch) { onClick() })
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (tint != null) color else color.copy(alpha = 0.8f),
            modifier = Modifier.size(22.dp)
        )
        Spacer(modifier = Modifier.width(22.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = color
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        if (checked != null) Switch(checked = checked, onCheckedChange = null)
    }
}

@Composable
private fun SearchHistoryOverlay(
    currentInput: String,
    historyItems: List<BrowserSessionManager.TypedHistoryItem>,
    isDark: Boolean,
    onSelectHistory: (String) -> Unit,
    onInsertHistory: (String) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearAllHistory: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    val windowColors = LocalWindowColors.current
    val trimmed = currentInput.trim()
    val filteredHistory = remember(trimmed, historyItems.size) {
        if (trimmed.isBlank()) {
            historyItems.take(15)
        } else {
            historyItems.filter {
                it.query.contains(trimmed, ignoreCase = true) || it.url.contains(trimmed, ignoreCase = true)
            }.take(15)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // The dim backdrop: a tap outside the card closes it. It is a sibling BEHIND the card, not its parent: a
        // clickable parent would swallow the card's texts ("Recent searches") into one screen-wide "Dismiss" item for
        // TalkBack. The card (a Surface) keeps taps from reaching it; TalkBack reaches it after the card.
        Box(
            modifier = Modifier
                .matchParentSize()
                .clickable(role = Role.Button) { onDismiss() }
                .semantics {
                    contentDescription = L.common.dismiss
                    traversalIndex = 1f
                }
        )
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            shape = RoundedCornerShape(16.dp),
            color = windowColors.card,
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, windowColors.border)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp)
            ) {
                // Header if typing something
                if (trimmed.isNotBlank()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(role = Role.Button) { onSelectHistory(trimmed) }
                            .padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.Search,
                            contentDescription = null,
                            tint = windowColors.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(12.dp))
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = L.browser.screen.searchGoogleForTrimmed(trimmed),
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = L.browser.screen.go,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            modifier = Modifier
                                .size(16.dp)
                                .graphicsLayer { rotationZ = 135f } // North-East Arrow
                        )
                    }
                    HorizontalDivider(color = windowColors.border)
                }

                if (filteredHistory.isEmpty()) {
                    if (trimmed.isBlank()) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 24.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = L.browser.screen.noRecentSearchHistory,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f)
                            )
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (trimmed.isBlank()) L.browser.screen.recentSearches else L.browser.screen.historySuggestions,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            modifier = Modifier.semantics { heading() }
                        )
                        if (trimmed.isBlank() && historyItems.isNotEmpty()) {
                            Text(
                                text = L.browser.screen.clearAll2,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(4.dp))
                                    .clickable(role = Role.Button) { onClearAllHistory() }
                                    .padding(horizontal = 6.dp, vertical = 2.dp)
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 280.dp)
                    ) {
                        items(filteredHistory, key = { it.id }) { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable(role = Role.Button) { onSelectHistory(item.url) }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.History,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                    modifier = Modifier.size(18.dp)
                                )

                                Spacer(modifier = Modifier.width(12.dp))

                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = item.query,
                                        style = MaterialTheme.typography.bodyMedium,
                                        fontWeight = FontWeight.Medium,
                                        color = MaterialTheme.colorScheme.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (item.url != item.query) {
                                        Text(
                                            text = item.url,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }

                                // Copy into input button
                                IconButton(
                                    onClick = { onInsertHistory(item.query) },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                                        contentDescription = L.browser.screen.insert,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier
                                            .size(14.dp)
                                            .graphicsLayer { rotationZ = 45f } // North-West Arrow
                                    )
                                }

                                Spacer(modifier = Modifier.width(4.dp))

                                // Remove individual item
                                IconButton(
                                    onClick = { onRemoveHistory(item.id) },
                                    modifier = Modifier.size(26.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Close,
                                        contentDescription = L.common.delete,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                        modifier = Modifier.size(14.dp)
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

/**
 * Speed Dial Home View (Clean circular layout matching home page design)
 * 5-column circular shortcut items with padding, clean iconography, and add shortcut button.
 */
@Composable
private fun SpeedDialHomeView(
    onBookmarks: (() -> Unit)?,
    shortcuts: List<BrowserSessionManager.SpeedDialShortcut>,
    isDark: Boolean,
    onOpenShortcut: (BrowserSessionManager.SpeedDialShortcut) -> Unit,
    onAddShortcut: (String, String) -> Unit,
    onRemoveShortcut: (String) -> Unit
) {
    val windowColors = LocalWindowColors.current
    var showAddDialog by remember { mutableStateOf(false) }
    var shortcutToDelete by remember { mutableStateOf<BrowserSessionManager.SpeedDialShortcut?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 12.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        if (onBookmarks != null) {
            FilledTonalButton(onClick = onBookmarks) {
                Icon(Icons.Rounded.Bookmarks, null, Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text(L.browser.screen.bookmarks)
            }
            Spacer(Modifier.height(12.dp))
        }
        val itemsList = shortcuts
        val totalCount = itemsList.size + 1 // shortcuts + 1 add button
        val columns = 5
        val rows = (totalCount + columns - 1) / columns

        for (rowIndex in 0 until rows) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.SpaceEvenly
            ) {
                for (colIndex in 0 until columns) {
                    val itemIndex = rowIndex * columns + colIndex
                    if (itemIndex < itemsList.size) {
                        val shortcut = itemsList[itemIndex]
                        ShortcutItemView(
                            shortcut = shortcut,
                            isDark = isDark,
                            onClick = { onOpenShortcut(shortcut) },
                            onLongClick = { shortcutToDelete = shortcut }
                        )
                    } else if (itemIndex == itemsList.size) {
                        AddShortcutItemView(
                            isDark = isDark,
                            onClick = { showAddDialog = true }
                        )
                    } else {
                        Spacer(modifier = Modifier.width(62.dp))
                    }
                }
            }
        }
    }

    // Add Shortcut Dialog
    if (showAddDialog) {
        var newTitle by remember { mutableStateOf("") }
        var newUrl by remember { mutableStateOf("") }

        AlertDialog(
            onDismissRequest = { showAddDialog = false },
            title = { Text(L.browser.screen.addShortcut, fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = newTitle,
                        onValueChange = { newTitle = it },
                        label = { Text(L.common.name) },
                        placeholder = { Text("e.g. GitHub") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = newUrl,
                        onValueChange = { newUrl = it },
                        label = { Text(L.common.url) },
                        placeholder = { Text("https://github.com") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (newTitle.isNotBlank() && newUrl.isNotBlank()) {
                            onAddShortcut(newTitle.trim(), newUrl.trim())
                            showAddDialog = false
                        }
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = windowColors.primary)
                ) {
                    Text(L.common.add)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddDialog = false }) {
                    Text(L.common.cancel)
                }
            }
        )
    }

    // Delete Shortcut Confirmation Dialog
    shortcutToDelete?.let { sc ->
        AlertDialog(
            onDismissRequest = { shortcutToDelete = null },
            title = { Text(L.browser.screen.removeShortcut) },
            text = { Text(L.browser.screen.removeTitleFromYourHomeShortcuts(sc.title)) },
            confirmButton = {
                Button(
                    onClick = {
                        onRemoveShortcut(sc.id)
                        shortcutToDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.common.remove)
                }
            },
            dismissButton = {
                TextButton(onClick = { shortcutToDelete = null }) {
                    Text(L.common.cancel)
                }
            }
        )
    }
}

/**
 * Individual Speed Dial Circular Shortcut Item (with padded circle and clean typography)
 */
@Composable
private fun ShortcutItemView(
    shortcut: BrowserSessionManager.SpeedDialShortcut,
    isDark: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val circleBg = windowColors.fill
    val circleBorder = windowColors.border

    val isGoogle = shortcut.title.equals("google", ignoreCase = true)
    val isYouTube = shortcut.title.equals("youtube", ignoreCase = true)

    Column(
        modifier = Modifier
            .width(62.dp)
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick(label = L.common.open) { onClick(); true }
                onLongClick(label = L.browser.screen.removeShortcut) { onLongClick(); true }
            }
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { onClick() },
                    onLongPress = { onLongClick() }
                )
            },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(circleBg)
                .border(BorderStroke(1.dp, circleBorder), CircleShape)
                .clearAndSetSemantics { },
            contentAlignment = Alignment.Center
        ) {
            when {
                isGoogle -> {
                    Text(
                        text = "G",
                        fontSize = 22.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFF4285F4),
                        fontFamily = FontFamily.SansSerif
                    )
                }
                isYouTube -> {
                    Text(
                        text = "▶",
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFF0000)
                    )
                }
                else -> {
                    Text(
                        text = shortcut.title.take(1).uppercase(),
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(5.dp))

        Text(
            text = shortcut.title,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Normal,
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center
        )
    }
}

/**
 * "+" Button for Adding Speed Dial Shortcut
 */
@Composable
private fun AddShortcutItemView(
    isDark: Boolean,
    onClick: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    val circleBg = windowColors.fill
    val circleBorder = windowColors.border

    Column(
        modifier = Modifier
            .width(62.dp)
            .clickable(role = Role.Button) { onClick() },
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(52.dp)
                .clip(CircleShape)
                .background(circleBg)
                .border(BorderStroke(1.dp, circleBorder), CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = Icons.Default.Add,
                contentDescription = L.browser.screen.addShortcut2,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.size(22.dp)
            )
        }

        Spacer(modifier = Modifier.height(5.dp))

        Text(
            text = L.common.add,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Normal,
            fontSize = 11.5.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.85f),
            maxLines = 1,
            textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

/**
 * Tab Overview Screen (Matches Screenshot 2)
 * Features a 2-column card grid with preview thumbnails, active outline, and bottom "Delete all" / "New tab".
 */
@Composable
private fun TabOverviewScreen(
    tabs: List<BrowserTabSession>,
    activeTabId: String?,
    isDarkTheme: Boolean,
    onSelectTab: (String) -> Unit,
    onCloseTab: (String) -> Unit,
    onNewTab: () -> Unit,
    onDeleteAllTabs: () -> Unit,
    onCloseOverview: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    var showDeleteAllConfirm by remember { mutableStateOf(false) }
    var recentlyClosedTab by remember { mutableStateOf<BrowserTabSession?>(null) }
    var showUndoSnackbar by remember { mutableStateOf(false) }

    fun handleCloseTab(tabId: String) {
        val tab = tabs.find { it.id == tabId }
        if (tab != null) {
            recentlyClosedTab = tab
            showUndoSnackbar = true
        }
        onCloseTab(tabId)
    }

    LaunchedEffect(showUndoSnackbar) {
        if (showUndoSnackbar) {
            kotlinx.coroutines.delay(4000)
            showUndoSnackbar = false
            recentlyClosedTab = null
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = windowColors.background,
        topBar = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = windowColors.card,
                shadowElevation = 2.dp
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .height(56.dp)
                        .padding(horizontal = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    IconButton(onClick = onCloseOverview) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = L.common.back,
                            tint = MaterialTheme.colorScheme.onSurface
                        )
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Surface(
                            modifier = Modifier.size(26.dp).clearAndSetSemantics { },
                            shape = RoundedCornerShape(6.dp),
                            color = Color.Transparent,
                            border = BorderStroke(1.8.dp, MaterialTheme.colorScheme.onSurface)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Text(
                                    text = "${tabs.size}",
                                    fontSize = 12.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }

                        Text(
                            text = L.browser.screen.tabsTitle(tabs.size),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.semantics { heading() }
                        )
                    }

                    TextButton(onClick = onCloseOverview) {
                        Text(L.common.done, fontWeight = FontWeight.Bold, color = windowColors.primary)
                    }
                }
            }
        },
        bottomBar = {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = windowColors.card,
                shadowElevation = 8.dp,
                border = if (!isDarkTheme) BorderStroke(0.5.dp, windowColors.border) else null
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .height(54.dp)
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    // "Delete all" on bottom left
                    TextButton(
                        onClick = { showDeleteAllConfirm = true },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        )
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(L.browser.screen.deleteAll, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }

                    // "+" New Tab on bottom right
                    Button(
                        onClick = onNewTab,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = windowColors.primary,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(20.dp),
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(L.common.newTab, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    ) { paddingValues ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            contentAlignment = Alignment.BottomCenter
        ) {
            LazyVerticalGrid(
                columns = GridCells.Fixed(2),
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom)
            ) {
                items(tabs, key = { it.id }) { tab ->
                    val isSelected = tab.id == activeTabId
                    TabCardView(
                        tab = tab,
                        isSelected = isSelected,
                        isDark = isDarkTheme,
                        onClick = { onSelectTab(tab.id) },
                        onClose = { handleCloseTab(tab.id) }
                    )
                }
            }

            // Floating Undo Banner for closed tab
            AnimatedVisibility(
                visible = showUndoSnackbar && recentlyClosedTab != null,
                enter = fadeIn() + slideInVertically { it },
                exit = fadeOut() + slideOutVertically { it },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 12.dp)
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = windowColors.inverseSurface,
                    shadowElevation = 8.dp,
                    border = BorderStroke(1.dp, windowColors.border)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        Text(
                            text = L.browser.screen.tabClosed,
                            color = Color.White,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        )
                        Text(
                            text = L.common.undo,
                            color = windowColors.primary,
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier
                                .clip(RoundedCornerShape(4.dp))
                                .clickable(role = Role.Button) {
                                    val toRestore = recentlyClosedTab
                                    if (toRestore != null) {
                                        BrowserSessionManager.instance.addNewTab(
                                            url = toRestore.url,
                                            title = toRestore.title,
                                            activate = true,
                                            desktopMode = toRestore.isDesktopMode
                                        )
                                    }
                                    showUndoSnackbar = false
                                    recentlyClosedTab = null
                                }
                                .padding(horizontal = 4.dp, vertical = 2.dp)
                        )
                    }
                }
            }
        }
    }

    if (showDeleteAllConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteAllConfirm = false },
            title = { Text(L.browser.screen.closeAllTabs) },
            text = { Text(L.browser.screen.areYouSureYouWantTo) },
            confirmButton = {
                Button(
                    onClick = {
                        showDeleteAllConfirm = false
                        onDeleteAllTabs()
                    },
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(L.browser.screen.closeAll)
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllConfirm = false }) {
                    Text(L.common.cancel)
                }
            }
        )
    }
}

/**
 * Individual Tab Card in 2-Column Overview Grid (Screenshot 2)
 */
@Composable
private fun TabCardView(
    tab: BrowserTabSession,
    isSelected: Boolean,
    isDark: Boolean,
    onClick: () -> Unit,
    onClose: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    var offsetX by remember { mutableStateOf(0f) }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .height(260.dp)
            .graphicsLayer {
                translationX = offsetX
                alpha = (1f - (kotlin.math.abs(offsetX) / 280f)).coerceIn(0f, 1f)
            }
            .pointerInput(tab.id) {
                detectHorizontalDragGestures(
                    onDragEnd = {
                        if (kotlin.math.abs(offsetX) > 90f) {
                            onClose()
                        } else {
                            offsetX = 0f
                        }
                    },
                    onDragCancel = {
                        offsetX = 0f
                    },
                    onHorizontalDrag = { _, dragAmount ->
                        offsetX += dragAmount
                    }
                )
            }
            .semantics {
                if (isSelected) stateDescription = L.browser.screen.selectedTab
                customActions = listOf(
                    CustomAccessibilityAction(L.browser.screen.closeTab) { onClose(); true }
                )
            }
            .clickable(role = Role.Button) { onClick() },
        shape = RoundedCornerShape(14.dp),
        color = windowColors.card,
        border = BorderStroke(
            if (isSelected) 2.dp else 1.dp,
            if (isSelected) windowColors.primary else windowColors.border
        ),
        shadowElevation = if (isSelected) 4.dp else 1.dp
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            // Card Header: Favicon/Icon + Title + Close Button
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(38.dp)
                    .background(windowColors.fill)
                    .padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(
                        imageVector = if (tab.url.startsWith("https://")) Icons.Default.Lock else Icons.Outlined.Language,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = if (tab.url.startsWith("https://")) windowColors.success else MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        // "New Tab" is the stored placeholder title (compared elsewhere): shown in the app's language
                        text = (if (tab.title == "New Tab") L.common.newTab else tab.title).ifBlank { if (tab.url.isBlank()) L.common.home else tab.url },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                // The browser MCP agent holds this tab (browser_lock); unlock it from the pill inside the tab
                if (tab.agentLocked) {
                    Row(
                        modifier = Modifier
                            .padding(horizontal = 4.dp)
                            .background(windowColors.primary.copy(alpha = 0.16f), RoundedCornerShape(50))
                            .padding(horizontal = 6.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.SmartToy,
                            contentDescription = L.browser.screen.lockedByAi,
                            tint = windowColors.primary,
                            modifier = Modifier.size(12.dp)
                        )
                        Spacer(modifier = Modifier.width(3.dp))
                        Text(
                            text = L.browser.screen.ai,
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = windowColors.primary,
                            modifier = Modifier.clearAndSetSemantics { }
                        )
                    }
                }

                IconButton(
                    onClick = onClose,
                    modifier = Modifier.size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = L.browser.screen.closeTab,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }

            // Card Body: Live Preview Screenshot or Placeholder
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(windowColors.background),
                contentAlignment = Alignment.TopCenter
            ) {
                val preview = tab.previewBitmap
                if (preview != null && !preview.isRecycled) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        alignment = Alignment.TopCenter,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                        modifier = Modifier.padding(8.dp)
                    ) {
                        Icon(
                            imageVector = if (tab.url.isBlank() || tab.url == "about:blank") Icons.Outlined.Home else Icons.Outlined.Language,
                            contentDescription = null,
                            tint = windowColors.primary.copy(alpha = 0.5f),
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (tab.url.isBlank() || tab.url == "about:blank") L.common.home else tab.url.substringAfter("://").substringBefore("/"),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

/**
 * Diagnostic Error & Stall Overlay shown when a web page fails to load or hangs.
 */
@Composable
fun BrowserDiagnosticOverlay(
    tab: BrowserTabSession,
    isDark: Boolean,
    onReload: () -> Unit,
    onSearchGoogle: () -> Unit,
    onDismiss: () -> Unit
) {
    val windowColors = LocalWindowColors.current
    var showDetails by remember { mutableStateOf(false) }
    val lastErr = tab.lastError
    val isStalled = tab.isStalled
    val targetUrl = lastErr?.url ?: tab.url

    val title = when {
        isStalled -> L.browser.screen.pageLoadingStalled
        lastErr?.description?.contains("SSL", ignoreCase = true) == true -> L.browser.screen.sslSecurityWarning
        lastErr?.errorCode == -1 -> L.browser.screen.rendererProcessCrashed
        else -> L.browser.screen.unableToLoadPage
    }

    val description = when {
        isStalled -> L.browser.screen.thePageIsTakingUnusuallyLong
        !lastErr?.description.isNullOrBlank() -> lastErr?.description ?: L.browser.screen.anUnexpectedNetworkOrConnectionError
        else -> L.browser.screen.couldNotConnectToTheServer
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (isDark) windowColors.background.copy(alpha = 0.94f)
                else windowColors.background.copy(alpha = 0.96f)
            )
            .padding(20.dp),
        contentAlignment = Alignment.Center
    ) {
        Card(
            shape = RoundedCornerShape(20.dp),
            colors = CardDefaults.cardColors(
                containerColor = windowColors.card
            ),
            border = BorderStroke(1.dp, windowColors.border),
            elevation = CardDefaults.cardElevation(defaultElevation = 6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 480.dp)
                .verticalScroll(rememberScrollState())
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                // Header Icon
                Box(
                    modifier = Modifier
                        .size(54.dp)
                        .clip(CircleShape)
                        .background(windowColors.primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isStalled) Icons.Outlined.HourglassEmpty else Icons.Outlined.WarningAmber,
                        contentDescription = null,
                        tint = windowColors.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }

                Spacer(modifier = Modifier.height(14.dp))

                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = windowColors.onBackground,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.semantics {
                        heading()
                        liveRegion = LiveRegionMode.Polite
                    }
                )

                Spacer(modifier = Modifier.height(8.dp))

                // Failing URL Pill
                if (targetUrl.isNotBlank() && targetUrl != "about:blank") {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = windowColors.fill,
                        border = BorderStroke(0.8.dp, windowColors.border),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = targetUrl,
                            style = TextStyle(
                                fontFamily = FontFamily.Monospace,
                                fontSize = 12.sp,
                                color = windowColors.onBackground
                            ),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                            textAlign = TextAlign.Center
                        )
                    }
                    Spacer(modifier = Modifier.height(10.dp))
                }

                // Error Description
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = windowColors.textSecondary,
                    textAlign = TextAlign.Center,
                    lineHeight = 20.sp
                )

                Spacer(modifier = Modifier.height(18.dp))

                // Expandable Telemetry / Console Logs
                val logCount = tab.consoleLogs.size
                val netCount = tab.networkErrors.size
                val recentLogs = remember(logCount, netCount) {
                    tab.consoleLogs.toList().takeLast(5)
                }
                if (recentLogs.isNotEmpty()) {
                    Surface(
                        onClick = { showDetails = !showDetails },
                        shape = RoundedCornerShape(8.dp),
                        color = Color.Transparent,
                        modifier = Modifier
                            .fillMaxWidth()
                            .semantics {
                                stateDescription = if (showDetails) L.components.a11y.expanded else L.components.a11y.collapsed
                            }
                    ) {
                        Row(
                            modifier = Modifier.padding(vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.Center
                        ) {
                            Text(
                                text = if (showDetails) L.browser.screen.hideDiagnosticLogs else L.browser.screen.showDiagnosticLogsCount(recentLogs.size),
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                color = windowColors.primary
                            )
                            Icon(
                                imageVector = if (showDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                                contentDescription = null,
                                tint = windowColors.primary,
                                modifier = Modifier.size(16.dp)
                            )
                        }
                    }

                    AnimatedVisibility(visible = showDetails) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = windowColors.fill,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 8.dp)
                        ) {
                            Column(modifier = Modifier.padding(10.dp)) {
                                for (log in recentLogs) {
                                    val errColor = MaterialTheme.colorScheme.onSurfaceVariant
                                    Text(
                                        text = "[${log.level}] ${log.message}",
                                        style = TextStyle(
                                            fontFamily = FontFamily.Monospace,
                                            fontSize = 11.sp,
                                            color = if (log.level == "ERROR") windowColors.danger else errColor
                                        ),
                                        maxLines = 3,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.padding(vertical = 2.dp)
                                    )
                                }
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                }

                // Action Buttons Row
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = onReload,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = windowColors.primary,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(42.dp)
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(L.common.reload, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }

                    OutlinedButton(
                        onClick = onSearchGoogle,
                        shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.weight(1f).height(42.dp),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(L.common.search, fontSize = 13.sp)
                    }
                }

                Spacer(modifier = Modifier.height(6.dp))

                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(L.common.dismiss, fontSize = 12.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}

/**
 * Covers an AI-controlled Flow tab with an invisible touch blocker and a small see-through status pill near the
 * top, so the user can still watch the page. While the AI is working it only shows that; when the tab is locked
 * it offers a temporary unlock.
 */
@Composable
private fun BrowserAiLockOverlay(busy: Boolean, onScreen: Boolean, onUnlock: () -> Unit) {
    val windowColors = LocalWindowColors.current
    val keyboardController = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    // Only while this tab is on screen: the browser stays composed behind chat/Jarvis, and hide()/clearFocus act on
    // the whole app, so a plugin starting in the background would close the keyboard the user is typing with
    androidx.compose.runtime.LaunchedEffect(onScreen) {
        if (onScreen) {
            keyboardController?.hide()
            focusManager.clearFocus(force = true)
        }
    }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent().changes.forEach { it.consume() }
                    }
                }
            },
        contentAlignment = Alignment.TopCenter
    ) {
        Surface(
            shape = RoundedCornerShape(50),
            color = Color.Black.copy(alpha = 0.40f),
            modifier = Modifier.padding(top = 10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 12.dp, end = if (busy) 14.dp else 4.dp, top = 6.dp, bottom = 6.dp)
            ) {
                if (!busy) {
                    Icon(
                        imageVector = Icons.Outlined.Lock,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(15.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                }
                Text(
                    text = if (busy) L.browser.screen.aiIsWorking else L.browser.screen.controlledByAi,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color.White,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                )
                if (!busy) {
                    Spacer(modifier = Modifier.width(4.dp))
                    TextButton(
                        onClick = onUnlock,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                        modifier = Modifier.height(28.dp)
                    ) {
                        Text(L.browser.screen.unlock, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = windowColors.warning)
                    }
                }
            }
        }
    }
}
