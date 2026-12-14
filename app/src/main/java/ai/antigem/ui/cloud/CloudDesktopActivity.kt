package ai.antigem.ui.cloud

import android.annotation.SuppressLint
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.autofill.AutofillManager
import android.webkit.ConsoleMessage
import android.webkit.GeolocationPermissions
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import ai.antigem.theme.GeminiTheme
import ai.antigem.ui.components.ChatWebViewCache
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/**
 * Cloud Desktop: a secure window on a cloud machine's desktop.
 *
 * The app starts [CloudDesktopServer] on this phone (a local page plus a WebSocket tunnel to the
 * machine) and shows it in a locked-down WebView: only the server's own origin is reachable, there
 * is no JavaScript bridge, no file access, no autofill and no console logging.
 *
 * The private key is entered here and kept encrypted by [CloudDesktopPrefs] (Android Keystore);
 * it is never put in a saved state bundle, an intent, a log or the page. The viewer's own settings
 * (speed, resolution, reconnect) travel in the URL fragment because the changing port/ticket makes
 * the page's localStorage useless.
 */
class CloudDesktopActivity : ComponentActivity() {

    companion object {
        private const val KEY_VIEWER = "viewer"

        /** How long a hidden window keeps its session (and WebView) before it is released. */
        private const val HIDDEN_GRACE_MS = 60_000L

        /** The Cloud Desktop window (the launcher and app tools open it). */
        fun intent(context: Context): Intent =
            Intent(context, CloudDesktopActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    }

    private val session: CloudDesktopSessionViewModel by lazy {
        ViewModelProvider(this)[CloudDesktopSessionViewModel::class.java]
    }

    /** Whether the viewer (not setup) is on screen; kept across a rotation. */
    private var showingViewer = false

    private val hiddenHandler = Handler(Looper.getMainLooper())

    /** Runs after [HIDDEN_GRACE_MS] in the background: closes the tunnel and the local server. */
    private val releaseHidden = Runnable { session.stop() }
    private val screenOff = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == Intent.ACTION_SCREEN_OFF) {
                hiddenHandler.removeCallbacks(releaseHidden)
                session.stop()
            }
        }
    }

    /** Setup is portrait; the remote desktop is landscape only. */
    private fun applyOrientation(viewer: Boolean) {
        requestedOrientation = if (viewer) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Keep listening through the grace period, even after onStop.
        registerReceiver(screenOff, IntentFilter(Intent.ACTION_SCREEN_OFF))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // never over the lock screen, even if the manifest asked for it
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        WebView.setWebContentsDebuggingEnabled(false)

        // Autofill apps (password managers, the system's autofill service) never see the key field
        // or the remote desktop.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        showingViewer = savedInstanceState?.getBoolean(KEY_VIEWER) == true
        val startInViewer =
            showingViewer || (savedInstanceState == null && CloudDesktopPrefs.hasKey(this))
        showingViewer = startInViewer
        // Before the first frame, so setup never flashes in landscape (and the viewer never in portrait).
        applyOrientation(startInViewer)

        setContent {
            GeminiTheme(darkTheme = true) {
                var viewer by rememberSaveable { mutableStateOf(startInViewer) }

                // No secret of this screen is saveable: the key field is a plain remember, and
                // only which page is open goes into the bundle.
                LaunchedEffect(viewer) {
                    showingViewer = viewer
                    applyOrientation(viewer)
                }

                BackHandler(enabled = viewer) {
                    viewer = false
                    showingViewer = false
                    session.stop()
                }
                BackHandler(enabled = !viewer) { finish() }

                if (viewer) {
                    ViewerScreen(
                        session = session,
                        onLeave = {
                            viewer = false
                            showingViewer = false
                            session.stop()
                        }
                    )
                } else {
                    SetupScreen(
                        session = session,
                        onConnect = {
                            viewer = true
                            showingViewer = true
                        },
                        onClose = { finish() }
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        // Visible again (a quick app switch, Recents or the lock screen): keep what was running
        // instead of releasing it. The WebView and the viewer's zoom stay exactly as they were.
        hiddenHandler.removeCallbacks(releaseHidden)
    }

    override fun onResume() {
        super.onResume()
        // Start only in the foreground. A session kept through the hidden grace is a no-op, and
        // nothing is started or renewed while the window is hidden.
        if (showingViewer) session.start(this)
    }

    override fun onPause() {
        super.onPause()
        // The lock screen can cover the window without a rotation: end the session right away.
        if (getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true) {
            hiddenHandler.removeCallbacks(releaseHidden)
            session.stop()
        }
    }

    override fun onStop() {
        // Recents, Home or another app: keep the session (and the live WebView) for a short
        // grace period so a quick switch back does not reload the desktop or lose its zoom.
        // After that the tunnel and server are closed; a rotation is not a leave at all.
        if (!isChangingConfigurations) {
            hiddenHandler.removeCallbacks(releaseHidden)
            hiddenHandler.postDelayed(releaseHidden, HIDDEN_GRACE_MS)
        }
        super.onStop()
    }

    override fun onDestroy() {
        unregisterReceiver(screenOff)
        hiddenHandler.removeCallbacks(releaseHidden)
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_VIEWER, showingViewer)
        super.onSaveInstanceState(outState)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    private fun hideSystemBars() {
        WindowInsetsControllerCompat(window, window.decorView).apply {
            systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
    }
}

// ------------------------------------------------------------------------------------ setup

@Composable
private fun SetupScreen(
    session: CloudDesktopSessionViewModel,
    onConnect: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val localView = LocalView.current
    var machine by rememberSaveable { mutableStateOf(CloudDesktopPrefs.machine(context)) }
    var speed by rememberSaveable { mutableStateOf(CloudDesktopPrefs.speed(context)) }
    var resolution by rememberSaveable { mutableStateOf(CloudDesktopPrefs.resolution(context)) }
    var reconnect by rememberSaveable { mutableStateOf(CloudDesktopPrefs.reconnect(context)) }
    var key by remember { mutableStateOf("") }
    var keyVisible by remember { mutableStateOf(false) }
    /** [key] came from the encrypted saved key (not typed): hide it again when the app leaves. */
    var revealedSaved by remember { mutableStateOf(false) }
    var hasKey by remember { mutableStateOf(CloudDesktopPrefs.hasKey(context)) }
    var confirmForget by remember { mutableStateOf(false) }
    var setupError by remember { mutableStateOf<String?>(null) }
    val sessionError = session.error.takeIf { session.state == CloudViewerState.Failed }
    val typedKey = key.trim()
    val keyInvalid = typedKey.isNotEmpty() && !validCloudKey(typedKey)

    // The saved key is only decrypted for an explicit reveal. Backgrounding the app masks it
    // again and drops the plaintext from memory.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) {
                keyVisible = false
                if (revealedSaved) {
                    key = ""
                    revealedSaved = false
                }
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // The key field and the desktop are outside Android's autofill.
    DisposableEffect(localView) {
        val before = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) localView.importantForAutofill else 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            localView.importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        onDispose {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) localView.importantForAutofill = before
        }
    }

    // Surface, not a bare Column: it supplies the theme's content colour (light text on the dark
    // background) instead of Compose's default black.
    Surface(
        Modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background
    ) {
    Column(
        Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 12.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onClose) {
                Icon(Icons.AutoMirrored.Outlined.ArrowBack, "Close")
            }
            Icon(Icons.Outlined.Cloud, null, tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.width(8.dp))
            Text("Cloud Desktop", style = MaterialTheme.typography.headlineSmall)
        }
        Text(
            "A secure remote desktop window on your cloud machine.",
            fontSize = 13.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f),
            modifier = Modifier.padding(start = 4.dp, top = 2.dp, bottom = 18.dp)
        )

        OutlinedTextField(
            value = machine,
            onValueChange = { machine = it },
            label = { Text("Machine name") },
            singleLine = true,
            supportingText = { Text("The InstaBox machine to connect to (default ${CloudDesktopPrefs.DEFAULT_MACHINE}).") },
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(10.dp))
        OutlinedTextField(
            value = key,
            onValueChange = {
                key = it
                // An edit is a replacement, not the revealed saved key any more.
                revealedSaved = false
            },
            label = { Text("Private key") },
            placeholder = {
                Text(if (hasKey) "Saved · tap the eye to reveal, or type a new key" else "InstaBox API key")
            },
            visualTransformation =
                if (keyVisible) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
                autoCorrectEnabled = false
            ),
            singleLine = true,
            isError = keyInvalid,
            trailingIcon = {
                IconButton(onClick = {
                    when {
                        keyVisible -> {
                            keyVisible = false
                            // Do not keep the decrypted saved key around after it is masked.
                            if (revealedSaved) {
                                key = ""
                                revealedSaved = false
                            }
                        }
                        key.isEmpty() && hasKey -> {
                            // Explicit tap: decrypt the saved key just for this view.
                            val saved = CloudDesktopPrefs.loadKey(context)
                            if (saved != null) {
                                key = saved
                                revealedSaved = true
                                keyVisible = true
                            } else {
                                hasKey = false
                                setupError = "The saved key can't be read. Enter it again."
                            }
                        }
                        else -> keyVisible = true
                    }
                }) {
                    Icon(
                        if (keyVisible) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                        if (keyVisible) "Hide key" else "Show saved key"
                    )
                }
            },
            supportingText = {
                Text(
                    when {
                        keyInvalid -> "The key starts with ibk_ and uses only letters, digits, _ and -."
                        revealedSaved -> "The saved key, shown only until you leave this screen. Edits replace it."
                        hasKey -> "Stored encrypted in Android Keystore. Tap the eye to reveal it."
                        else -> "Stored encrypted in Android Keystore, never in plain text."
                    }
                )
            },
            modifier = Modifier.fillMaxWidth()
        )
        if (hasKey || typedKey.isNotEmpty()) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                if (typedKey.isNotEmpty() && !keyInvalid) {
                    TextButton(onClick = {
                        setupError = null
                        runCatching { CloudDesktopPrefs.saveKey(context, typedKey) }
                            .onSuccess {
                                key = ""
                                keyVisible = false
                                revealedSaved = false
                                hasKey = true
                            }
                            .onFailure {
                                setupError = "The private key could not be saved securely."
                            }
                    }) { Text("Save key") }
                }
                if (hasKey) {
                    TextButton(onClick = { confirmForget = true }) { Text("Forget saved key") }
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Text("Cursor speed · ${speedLabel(speed)}", style = MaterialTheme.typography.titleSmall)
        Slider(
            value = speed,
            onValueChange = { speed = (it * 10).roundToInt() / 10f },
            valueRange = 0.5f..3f,
            steps = 24
        )

        Text("Desktop resolution", style = MaterialTheme.typography.titleSmall)
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CloudDesktopPrefs.RESOLUTIONS.forEach { option ->
                FilterChip(
                    selected = resolution == option,
                    onClick = { resolution = option },
                    label = { Text(resolutionLabel(option)) }
                )
            }
        }

        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Reconnect automatically", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Retry when the connection drops.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(checked = reconnect, onCheckedChange = { reconnect = it })
        }

        val error = setupError ?: sessionError
        if (error != null) {
            Spacer(Modifier.height(10.dp))
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
        }

        Spacer(Modifier.height(18.dp))
        Button(
            enabled = machine.isNotBlank() && (hasKey || validCloudKey(typedKey)),
            onClick = {
                setupError = null
                val value = key.trim()
                if (value.isNotEmpty() && !validCloudKey(value)) {
                    setupError = "The key starts with ibk_ and uses only letters, digits, _ and -."
                } else {
                    runCatching {
                        CloudDesktopPrefs.save(
                            context = context,
                            machine = machine,
                            speed = speed,
                            resolution = resolution,
                            reconnect = reconnect,
                            key = value.takeIf { it.isNotEmpty() }
                        )
                    }.onSuccess {
                        key = ""
                        keyVisible = false
                        revealedSaved = false
                        hasKey = CloudDesktopPrefs.hasKey(context)
                        onConnect()
                    }.onFailure {
                        setupError = "The private key could not be saved securely."
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
        ) {
            Text(if (session.state == CloudViewerState.Starting) "Connecting…" else "Connect")
        }
        Spacer(Modifier.height(24.dp))
    }
    }

    if (confirmForget) {
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget the private key?") },
            text = { Text("The saved key and the Keystore key that wraps it are deleted. The desktop disconnects and the key cannot be recovered.") },
            confirmButton = {
                TextButton(onClick = {
                    CloudDesktopPrefs.forgetKey(context)
                    hasKey = false
                    key = ""
                    keyVisible = false
                    revealedSaved = false
                    confirmForget = false
                    session.stop()
                }) { Text("Forget") }
            },
            dismissButton = {
                TextButton(onClick = { confirmForget = false }) { Text("Cancel") }
            }
        )
    }
}

// ------------------------------------------------------------------------------------ viewer

@Composable
private fun ViewerScreen(session: CloudDesktopSessionViewModel, onLeave: () -> Unit) {
    val context = LocalContext.current
    val state = session.state
    val baseUrl = session.baseUrl
    val error = session.error

    // Preferences are read when the viewer opens; changing them happens on the setup screen,
    // which reopens the viewer (and this composable) afterwards.
    val speed = remember { CloudDesktopPrefs.speed(context) }
    val resolution = remember { CloudDesktopPrefs.resolution(context) }
    // The viewer can change it (its checkbox updates the fragment): the renewal follows, but the
    // loaded URL must not change with it (that would reload the page).
    var reconnect by remember { mutableStateOf(CloudDesktopPrefs.reconnect(context)) }
    val pageUrl = remember(baseUrl) {
        baseUrl?.let { viewerUrl(it, speed, resolution, reconnect) }
    }

    var rendererKey by remember { mutableIntStateOf(0) }
    var pageError by remember { mutableStateOf<String?>(null) }
    /** The local server's 30 minutes ran out (only shown when reconnect is off). */
    var expired by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) { session.start(context) }

    // The server's ticket lives 30 minutes. Renew it before then, instead of letting the
    // viewer retry a dead link; with reconnect off, say it expired and wait for the user.
    // Only while the desktop is in front: a background stop resets startedAtElapsed.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val startedAt = session.startedAtElapsed
    LaunchedEffect(startedAt, reconnect) {
        if (startedAt == 0L) return@LaunchedEffect
        val deadline = startedAt + if (reconnect) RENEW_AFTER_MS else EXPIRE_AFTER_MS
        val wait = deadline - SystemClock.elapsedRealtime()
        if (wait > 0) delay(wait)
        // Only while the desktop is in front (paused or stopped waits here).
        while (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) delay(250)
        // A stop/start while this waited (background, manual disconnect) is not ours to renew.
        if (session.startedAtElapsed != startedAt) return@LaunchedEffect
        if (reconnect) {
            expired = false
            pageError = null
            session.stop()
            session.start(context)
        } else {
            expired = true
            pageError = "The secure link expired. Renew it to continue."
        }
    }

    val localView = LocalView.current
    DisposableEffect(localView) {
        val window = (localView.context as? android.app.Activity)?.window
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        onDispose { window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(ViewerBackground)
            // the IME takes its space; the settings screen and the viewer both resize with it
            .imePadding()
    ) {
        val base = baseUrl
        val startUrl = pageUrl
        if (base != null && startUrl != null) {
            // a new ticket or a rebuilt renderer is a new WebView (its origin rules match it)
            key(rendererKey, startUrl) {
                AndroidView(
                    modifier = Modifier.fillMaxSize(),
                    factory = { ctx ->
                        createViewerWebView(
                            context = ctx,
                            allowed = Uri.parse(base),
                            onRendererGone = {
                                rendererKey++
                                pageError = "The web viewer stopped. Retry to open it again."
                            },
                            onPageError = { pageError = it },
                            // the viewer's Disconnect is a navigation to ./disconnect
                            onDisconnect = onLeave,
                            // its reconnect checkbox rewrites the fragment: follow the renewal
                            onReconnectChanged = { enabled ->
                                if (reconnect != enabled) {
                                    reconnect = enabled
                                    CloudDesktopPrefs.setReconnect(context, enabled)
                                }
                            }
                        ).apply { loadUrl(startUrl) }
                    },
                    onRelease = { ChatWebViewCache.destroyView(it) }
                )
            }
        }

        val failure = when {
            state == CloudViewerState.Failed -> error ?: "The desktop could not start."
            pageError != null -> pageError
            else -> null
        }
        when {
            failure != null -> ViewerMessage(
                title = when {
                    state == CloudViewerState.Failed -> "Could not connect"
                    expired -> "The secure link expired"
                    else -> "The desktop page failed"
                },
                detail = failure,
                busy = false,
                onRetry = {
                    pageError = null
                    if (expired) {
                        expired = false
                        session.stop()
                        session.start(context)
                    } else if (state == CloudViewerState.Ready && base != null) {
                        rendererKey++
                    } else {
                        session.stop()
                        session.start(context)
                    }
                },
                onSettings = onLeave
            )
            state == CloudViewerState.Starting && base == null -> ViewerMessage(
                title = "Connecting…",
                detail = "Starting the secure local tunnel to ${CloudDesktopPrefs.machine(context)}.",
                busy = true,
                onRetry = null,
                onSettings = onLeave
            )
        }
    }
}

@Composable
private fun ViewerMessage(
    title: String,
    detail: String,
    busy: Boolean,
    onRetry: (() -> Unit)?,
    onSettings: () -> Unit
) {
    Box(
        Modifier
            .fillMaxSize()
            .background(ViewerBackground.copy(alpha = 0.9f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(18.dp),
            tonalElevation = 3.dp,
            modifier = Modifier
                .padding(24.dp)
                .widthIn(max = 460.dp)
        ) {
            Column(
                Modifier.padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (busy) {
                    CircularProgressIndicator(Modifier.size(34.dp), strokeWidth = 3.dp)
                } else {
                    Icon(
                        Icons.Outlined.Cloud,
                        null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(30.dp)
                    )
                }
                Spacer(Modifier.height(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                if (detail.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        detail,
                        fontSize = 12.5.sp,
                        textAlign = TextAlign.Center,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (onRetry != null) Button(onClick = onRetry) { Text("Retry") }
                    OutlinedButton(onClick = onSettings) { Text("Settings") }
                }
            }
        }
    }
}

/**
 * The locked-down viewer. It may only reach the server's own origin (the exact host, port and
 * ticket prefix it was started with); every other request is refused, there is no bridge, and
 * files, autofill, zooming and console output are off.
 */
@SuppressLint("SetJavaScriptEnabled")
private fun createViewerWebView(
    context: Context,
    allowed: Uri,
    onRendererGone: () -> Unit,
    onPageError: (String?) -> Unit,
    onDisconnect: () -> Unit,
    onReconnectChanged: (Boolean) -> Unit
): WebView {
    val host = allowed.host ?: "127.0.0.1"
    val port = allowed.port
    val path = allowed.encodedPath.orEmpty()
    val prefix = if (path.endsWith("/")) path else path.substringBeforeLast('/', "") + "/"

    return WebView(context).apply {
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        setBackgroundColor(0xFF100F17.toInt())
        overScrollMode = View.OVER_SCROLL_NEVER
        isHorizontalScrollBarEnabled = false
        isVerticalScrollBarEnabled = false
        isFocusableInTouchMode = true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }
        settings.apply {
            javaScriptEnabled = true
            // noVNC may use localStorage; the changing port/ticket makes it start empty each time,
            // which is why the native settings travel in the fragment instead.
            domStorageEnabled = true
            @Suppress("DEPRECATION")
            databaseEnabled = false
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportZoom(false)
            builtInZoomControls = false
            displayZoomControls = false
            textZoom = 100
            useWideViewPort = true
            loadWithOverviewMode = false
            mediaPlaybackRequiresUserGesture = true
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
            saveFormData = false
            savePassword = false
            setGeolocationEnabled(false)
            cacheMode = WebSettings.LOAD_NO_CACHE
            setNeedInitialFocus(false)
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.SAFE_BROWSING_ENABLE)) {
            WebSettingsCompat.setSafeBrowsingEnabled(settings, false)
        }
        webViewClient = CloudViewerClient(
            host,
            port,
            prefix,
            onRendererGone,
            onPageError,
            onDisconnect,
            onReconnectChanged
        )
        webChromeClient = CloudViewerChrome()
    }
}

/** Refuses every navigation and subresource outside the server's own origin. */
private class CloudViewerClient(
    private val host: String,
    private val port: Int,
    private val pathPrefix: String,
    private val onRendererGone: () -> Unit,
    private val onPageError: (String?) -> Unit,
    private val onDisconnect: () -> Unit,
    private val onReconnectChanged: (Boolean) -> Unit
) : WebViewClient() {

    private fun allowed(uri: Uri): Boolean =
        uri.scheme == "http" &&
            uri.host == host &&
            uri.port == port &&
            (uri.encodedPath ?: "/").startsWith(pathPrefix)

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val uri = request.url
        // The viewer's explicit Disconnect is a link back to the native side, not a page.
        if (allowed(uri) && uri.encodedPath == pathPrefix + "disconnect") {
            onDisconnect()
            return true
        }
        return !allowed(uri)
    }

    /**
     * The viewer rewrites its own fragment with history.replaceState when its settings change
     * (speed, resolution, reconnect). Only the reconnect choice matters here: it decides whether
     * the 30 minute link is renewed or the user is asked. The page is not reloaded.
     */
    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (url == null || isReload) return
        val uri = Uri.parse(url)
        if (!allowed(uri)) return
        val fragment = uri.fragment ?: return
        val reconnect = fragment.split('&').firstNotNullOfOrNull { part ->
            if (!part.startsWith("reconnect=")) return@firstNotNullOfOrNull null
            when (part.removePrefix("reconnect=")) {
                "1" -> true
                "0" -> false
                else -> null
            }
        } ?: return
        onReconnectChanged(reconnect)
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest
    ): WebResourceResponse? {
        val uri = request.url
        if (uri.scheme != "http" && uri.scheme != "https") return null
        if (allowed(uri)) return null
        return WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Forbidden",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0))
        )
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        onPageError(null)
    }

    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceError
    ) {
        // never the technical detail (net::… codes, hosts): a plain sentence and the actions.
        if (request.isForMainFrame) onPageError("The desktop page could not load.")
    }

    override fun onReceivedHttpError(
        view: WebView,
        request: WebResourceRequest,
        errorResponse: WebResourceResponse
    ) {
        if (request.isForMainFrame) onPageError("The desktop page could not load.")
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        // The view cannot be used again: take it away, destroy it, and let Compose build a new one.
        ChatWebViewCache.onRendererGone(view)
        onRendererGone()
        return true
    }
}

/** Denies everything a page could ask the app for; nothing is logged. */
private class CloudViewerChrome : WebChromeClient() {
    override fun onPermissionRequest(request: PermissionRequest) = request.deny()

    override fun onGeolocationPermissionsShowPrompt(
        origin: String?,
        callback: GeolocationPermissions.Callback?
    ) {
        callback?.invoke(origin, false, false)
    }

    override fun onShowFileChooser(
        webView: WebView?,
        filePathCallback: ValueCallback<Array<Uri>>?,
        fileChooserParams: FileChooserParams?
    ): Boolean {
        filePathCallback?.onReceiveValue(null)
        return true
    }

    override fun onCreateWindow(
        view: WebView?,
        isDialog: Boolean,
        isUserGesture: Boolean,
        resultMsg: Message?
    ): Boolean = false

    // The page can carry the ticket in a console line: keep it out of logcat.
    override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean = true
}

// ------------------------------------------------------------------------------------ session

enum class CloudViewerState { Idle, Starting, Ready, Failed }

/**
 * Owns the local server for as long as the window (or a rotation of it) lives. Opening runs on
 * a background thread; closing is immediate (the server's close only closes sockets and
 * workers, it does not wait for a start). The UI only sees [state], [baseUrl] and [error].
 */
class CloudDesktopSessionViewModel : ViewModel() {
    var state by mutableStateOf(CloudViewerState.Idle)
        private set
    var baseUrl by mutableStateOf<String?>(null)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** SystemClock.elapsedRealtime() when the current server became ready; 0 while none runs. */
    var startedAtElapsed by mutableStateOf(0L)
        private set

    private val lock = Any()
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "cloud-desktop").apply { isDaemon = true }
    }
    private var generation = 0
    private var server: CloudDesktopServer? = null

    fun start(context: Context) {
        if (state == CloudViewerState.Starting || state == CloudViewerState.Ready) return
        val app = context.applicationContext
        val generation = synchronized(lock) { ++this.generation }
        state = CloudViewerState.Starting
        error = null
        baseUrl = null
        startedAtElapsed = 0L
        worker.execute { open(app, generation) }
    }

    private fun isCurrent(generation: Int): Boolean =
        synchronized(lock) { this.generation == generation }

    private fun open(app: Context, generation: Int) {
        // stop() may have cancelled this before it started: do not even build a server.
        if (!isCurrent(generation)) return
        val machine = CloudDesktopPrefs.machine(app)
        val key = CloudDesktopPrefs.loadKey(app)
        if (key == null) {
            publish(generation) {
                error = "The saved private key can't be read. Enter it again in Settings."
                state = CloudViewerState.Failed
            }
            return
        }
        val created = runCatching { CloudDesktopServer(app, machine, key) }.getOrElse {
            publish(generation) {
                error = "Could not start the desktop connection. Check the machine name and key."
                state = CloudViewerState.Failed
            }
            return
        }

        val kept = synchronized(lock) {
            if (this.generation == generation) {
                server = created
                true
            } else {
                false
            }
        }
        if (!kept || !isCurrent(generation)) {
            runCatching { created.close() }
            return
        }

        try {
            val url = created.start()
            publish(generation) {
                baseUrl = url
                startedAtElapsed = SystemClock.elapsedRealtime()
                state = CloudViewerState.Ready
            }
        } catch (_: Throwable) {
            synchronized(lock) { if (server === created) server = null }
            runCatching { created.close() }
            publish(generation) {
                error = "Could not start the desktop connection. Check the machine name and key."
                state = CloudViewerState.Failed
            }
        }
    }

    /**
     * Ends the session. The server is closed right here (its close only closes sockets and
     * workers, it does not wait for a start); the UI thread is not blocked by it.
     */
    fun stop() {
        val running = synchronized(lock) {
            generation++
            server.also { server = null }
        }
        baseUrl = null
        error = null
        startedAtElapsed = 0L
        state = CloudViewerState.Idle
        runCatching { running?.close() }
    }

    private fun publish(generation: Int, block: () -> Unit) {
        main.post {
            val current = synchronized(lock) { this.generation == generation }
            if (current) block()
        }
    }

    override fun onCleared() {
        stop()
        worker.shutdown()
    }
}

// ------------------------------------------------------------------------------------ helpers

private val ViewerBackground = Color(0xFF100F17)

/** An InstaBox key: ibk_ and then only ASCII letters, digits, _ and -. */
private fun validCloudKey(key: String): Boolean {
    if (!key.startsWith("ibk_")) return false
    val rest = key.substring(4)
    return rest.isNotEmpty() && rest.all { c ->
        c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-'
    }
}

/** The server's ticket lasts 30 minutes; renew it 5 minutes early so no request hits a dead link. */
private const val SERVER_LIFETIME_MS = 30 * 60_000L
private const val RENEW_MARGIN_MS = 5 * 60_000L
private const val RENEW_AFTER_MS = SERVER_LIFETIME_MS - RENEW_MARGIN_MS
private const val EXPIRE_AFTER_MS = SERVER_LIFETIME_MS + 5_000L

/** The fragment the viewer reads: native settings, since the page's localStorage is per origin. */
private fun viewerUrl(base: String, speed: Float, resolution: String, reconnect: Boolean): String {
    val clean = base.substringBefore('#')
    val speedText = String.format(Locale.US, "%.1f", speed.coerceIn(0.5f, 3f))
    val res = resolution.takeIf { it in CloudDesktopPrefs.RESOLUTIONS }
        ?: CloudDesktopPrefs.RESOLUTION_AUTO
    return "$clean#speed=$speedText&resolution=$res&reconnect=${if (reconnect) 1 else 0}"
}

private fun speedLabel(speed: Float): String =
    String.format(Locale.US, "%.1f×", speed.coerceIn(0.5f, 3f))

private fun resolutionLabel(value: String): String = when (value) {
    CloudDesktopPrefs.RESOLUTION_720 -> "1280×720"
    CloudDesktopPrefs.RESOLUTION_1080 -> "1920×1080"
    CloudDesktopPrefs.RESOLUTION_KEEP -> "Keep session"
    else -> "Auto"
}
