package ai.antigem.ui.cloud

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.DesktopWindows
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Keyboard
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.StopCircle
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.UnfoldMore
import androidx.compose.material.icons.outlined.ViewSidebar
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import ai.antigem.theme.GeminiTheme
import ai.antigem.ui.components.ChatWebViewCache
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Cloud Desktop: a secure window on a cloud machine's desktop.
 *
 * The app starts [CloudDesktopServer] on this phone (a local page plus a WebSocket tunnel to the
 * machine) and shows it in a locked-down WebView: only the server's own origin is reachable, there
 * is no JavaScript bridge, no file access, no autofill and no console logging.
 *
 * The private key is entered here and kept encrypted by [CloudDesktopPrefs] (Android Keystore);
 * it is never put in a saved state bundle, an intent, a log or the page. The viewer's own settings
 * (speed, resolution, reconnect, keepRail, keepQuick, scrollStrip, quick) travel in the URL fragment because
 * the changing port/ticket makes the page's localStorage useless.
 */
class CloudDesktopActivity : ComponentActivity() {

    companion object {
        const val EXTRA_TAB = "cloud.tab"
        const val TAB_INSTABOX = 0
        const val TAB_COLAB = 1

        /** The Cloud Desktop setup window (the launcher and app tools open it). */
        fun intent(context: Context): Intent =
            Intent(context, CloudDesktopActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /** Opens setup on [tab] ([TAB_INSTABOX] or [TAB_COLAB]), bringing its window forward. */
        fun openSetup(context: Context, tab: Int) {
            val launch = intent(context)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_TAB, tab)
            context.startActivity(launch)
        }
    }

    private fun Intent.tabExtra(): Int = getIntExtra(EXTRA_TAB, -1)

    /** Tab requested by the launching intent (viewer Disconnect/Setup links); -1 = none. */
    private var requestedTab by mutableStateOf(-1)
    private var requestedTabNonce by mutableStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This window is always the portrait setup/hub; the desktop itself lives in
        // CloudDesktopViewerActivity, a separate landscape Recents window that shares
        // CloudDesktopSessionManager in this process.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // never over the lock screen, even if the manifest asked for it
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        WebView.setWebContentsDebuggingEnabled(false)

        // Autofill apps (password managers, the system's autofill service) never see the key field.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        requestedTab = intent.tabExtra()
        if (requestedTab in TAB_INSTABOX..TAB_COLAB) requestedTabNonce++
        setContent {
            GeminiTheme(darkTheme = true) {
                BackHandler { finish() }
                SetupScreen(
                    initialTab = requestedTab,
                    tabRequestNonce = requestedTabNonce,
                    onClose = { finish() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val tab = intent.tabExtra()
        if (tab in TAB_INSTABOX..TAB_COLAB) {
            requestedTab = tab
            requestedTabNonce++
        }
    }
}

/**
 * The desktop window: always landscape, in its own Recents task alongside setup. Leaving it
 * (Back, or the viewer's `./setup` link) opens setup without stopping the session, so the
 * desktop stays alive in Recents; its Disconnect link (`./disconnect`) stops the session and
 * finishes this window.
 */
class CloudDesktopViewerActivity : ComponentActivity() {

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, CloudDesktopViewerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private val finishViewer: () -> Unit = { finishAndRemoveTask() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // never over the lock screen, even if the manifest asked for it
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        WebView.setWebContentsDebuggingEnabled(false)

        // Autofill apps never see the remote desktop.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        CloudDesktopSessionManager.registerViewer(finishViewer)
        setContent {
            GeminiTheme(darkTheme = true) {
                BackHandler { openSetup() }
                ViewerScreen(
                    session = CloudDesktopSessionManager,
                    connectingLabel = "InstaBox (${CloudDesktopPrefs.machine(this)})",
                    onOpenSetup = { openSetup() },
                    onDisconnect = {
                        CloudDesktopSessionManager.stop()
                        CloudDesktopActivity.openSetup(
                            this@CloudDesktopViewerActivity, CloudDesktopActivity.TAB_INSTABOX
                        )
                        finishAndRemoveTask()
                    }
                )
            }
        }
    }

    private fun openSetup() {
        CloudDesktopActivity.openSetup(this, CloudDesktopActivity.TAB_INSTABOX)
    }

    override fun onResume() {
        super.onResume()
        // No-op when already Ready; recovers if stopped. The session and WebView are kept
        // alive across Recents/background and screen-off until explicit teardown.
        CloudDesktopSessionManager.start(this)
    }

    override fun onDestroy() {
        CloudDesktopSessionManager.unregisterViewer(finishViewer)
        super.onDestroy()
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

/**
 * The Colab desktop window: its own landscape Recents task alongside setup and the InstaBox
 * viewer, sharing the `:clouddesktop` process but not its session. Leaving it (Back, or the
 * viewer's `./setup` link) opens setup without stopping the Colab session; Disconnect stops it.
 */
class ColabDesktopViewerActivity : ComponentActivity() {

    companion object {
        fun intent(context: Context): Intent =
            Intent(context, ColabDesktopViewerActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private val finishViewer: () -> Unit = { finishAndRemoveTask() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // never over the lock screen, even if the manifest asked for it
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        enableEdgeToEdge()
        WindowCompat.setDecorFitsSystemWindows(window, false)
        hideSystemBars()
        WebView.setWebContentsDebuggingEnabled(false)

        // Autofill apps never see the remote desktop.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        ColabDesktopSessionManager.registerViewer(finishViewer)
        setContent {
            GeminiTheme(darkTheme = true) {
                BackHandler { openSetup() }
                ViewerScreen(
                    session = ColabDesktopSessionManager,
                    connectingLabel = "Colab (${CloudDesktopPrefs.colabSession(this)})",
                    onOpenSetup = { openSetup() },
                    onDisconnect = {
                        ColabDesktopSessionManager.stop()
                        CloudDesktopActivity.openSetup(
                            this@ColabDesktopViewerActivity, CloudDesktopActivity.TAB_COLAB
                        )
                        finishAndRemoveTask()
                    }
                )
            }
        }
    }

    private fun openSetup() {
        CloudDesktopActivity.openSetup(this, CloudDesktopActivity.TAB_COLAB)
    }

    override fun onResume() {
        super.onResume()
        // No-op when already Ready; recovers if stopped. The session and WebView are kept
        // alive across Recents/background and screen-off until explicit teardown.
        ColabDesktopSessionManager.start(this)
    }

    override fun onDestroy() {
        ColabDesktopSessionManager.unregisterViewer(finishViewer)
        super.onDestroy()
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

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SetupScreen(
    initialTab: Int = -1,
    tabRequestNonce: Int = 0,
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
    val sessionError = CloudDesktopSessionManager.error
        .takeIf { CloudDesktopSessionManager.state == CloudViewerState.Failed }
    val typedKey = key.trim()
    val keyInvalid = typedKey.isNotEmpty() && !validCloudKey(typedKey)

    // Provider tab: 0 = InstaBox, 1 = Colab. A viewer can request one via the intent.
    var tab by rememberSaveable { mutableStateOf(if (initialTab in 0..1) initialTab else 0) }
    LaunchedEffect(initialTab, tabRequestNonce) {
        if (initialTab in 0..1 && tab != initialTab) tab = initialTab
    }
    var keepRailOpen by remember { mutableStateOf(CloudDesktopPrefs.keepRailOpen(context)) }
    var keepQuickOpen by remember { mutableStateOf(CloudDesktopPrefs.keepQuickOpen(context)) }
    var showScrollStrip by remember { mutableStateOf(CloudDesktopPrefs.showScrollStrip(context)) }
    var quickKeys by remember { mutableStateOf(CloudDesktopPrefs.quickKeys(context)) }

    // Live InstaBox server status (fetched off the main thread; the state text is shown as-is).
    var serverStatus by remember { mutableStateOf<String?>(null) }
    var statusLoading by remember { mutableStateOf(false) }
    var suspending by remember { mutableStateOf(false) }
    var confirmSuspendMachine by remember { mutableStateOf<String?>(null) }
    // Monotonic id of the newest status fetch/suspend: older in-flight results are dropped.
    var statusRequestId by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()

    // Colab tab: configuration, live status, boot/stop progress and errors.
    var colabSessionName by rememberSaveable { mutableStateOf(CloudDesktopPrefs.colabSession(context)) }
    var colabGpu by rememberSaveable { mutableStateOf(CloudDesktopPrefs.colabGpu(context)) }
    var colabHighMem by remember { mutableStateOf(CloudDesktopPrefs.colabHighMem(context)) }
    var colabResolution by remember { mutableStateOf(CloudDesktopPrefs.colabResolution(context)) }
    var colabCustomResMode by remember {
        mutableStateOf(colabResolution !in CloudDesktopPrefs.COLAB_RESOLUTION_PRESETS)
    }
    val parsedInitialRes = CloudDesktopPrefs.parseColabResolution(colabResolution) ?: (1600 to 900)
    var colabCustomWidth by remember { mutableStateOf(parsedInitialRes.first.toString()) }
    var colabCustomHeight by remember { mutableStateOf(parsedInitialRes.second.toString()) }
    var colabPortText by rememberSaveable { mutableStateOf(CloudDesktopPrefs.colabPort(context).toString()) }
    var colabCustomUrl by remember { mutableStateOf(CloudDesktopPrefs.colabCustomUrl(context)) }
    var colabStatus by remember { mutableStateOf<ColabStatusSnapshot?>(null) }
    var colabStatusLoading by remember { mutableStateOf(false) }
    var colabBooting by remember { mutableStateOf(false) }
    var colabStopping by remember { mutableStateOf(false) }
    var colabRepairing by remember { mutableStateOf(false) }
    var colabConnecting by remember { mutableStateOf(false) }
    var colabProgress by remember { mutableStateOf<String?>(null) }
    // Boot/stop busy derives from its own flags; repair/connect are tracked separately
    // above so settle/resume effects can never clear a manual repair mid-flight.
    val colabBusy = colabBooting || colabStopping
    val colabAnyBusy = colabBusy || colabRepairing || colabConnecting
    var colabBootStatus by remember { mutableStateOf<String?>(null) }
    var colabError by remember { mutableStateOf<String?>(null) }
    var confirmStopColabVm by remember { mutableStateOf<String?>(null) }
    // Monotonic id of the newest Colab status fetch: older in-flight results are dropped.
    var colabStatusRequestId by remember { mutableIntStateOf(0) }

    fun persistQuickKeys(next: List<QuickKeyItem>) {
        quickKeys = next
        CloudDesktopPrefs.setQuickKeys(context, next)
    }

    fun refreshServerStatus() {
        val reqId = ++statusRequestId
        // Read key state directly (not the composed typedKey val): the lifecycle observer
        // below may hold an older instance of this function.
        val effectiveKey = key.trim().takeIf { validCloudKey(it) }
            ?: CloudDesktopPrefs.loadKey(context)
        if (effectiveKey == null) {
            serverStatus = "No key"
            statusLoading = false
            return
        }
        if (machine.isBlank()) {
            serverStatus = "No machine"
            statusLoading = false
            return
        }
        statusLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    CloudDesktopServer.fetchMachineStatus(machine.trim(), effectiveKey)
                }
            }
            // A newer refresh/suspend superseded this one: never let it overwrite.
            if (reqId != statusRequestId) return@launch
            statusLoading = false
            serverStatus = result.fold({ it.state }, { "Couldn't check" })
        }
    }

    fun saveColabPrefs(): Boolean {
        // Shared viewer prefs ride along so Colab Connect/Boot matches the InstaBox panel state.
        CloudDesktopPrefs.setSpeed(context, speed)
        CloudDesktopPrefs.setResolution(context, resolution)
        CloudDesktopPrefs.setReconnect(context, reconnect)
        CloudDesktopPrefs.setColabSession(context, colabSessionName.trim())
        CloudDesktopPrefs.setColabGpu(context, colabGpu)
        CloudDesktopPrefs.setColabHighMem(context, colabHighMem)
        CloudDesktopPrefs.setColabResolution(context, colabResolution)
        CloudDesktopPrefs.setColabPort(
            context,
            colabPortText.toIntOrNull() ?: CloudDesktopPrefs.DEFAULT_COLAB_PORT
        )
        return try {
            CloudDesktopPrefs.setColabCustomUrl(context, colabCustomUrl.trim())
            true
        } catch (e: IllegalArgumentException) {
            colabError = e.message ?: "Invalid custom VNC WebSocket URL."
            false
        }
    }

    fun refreshColabStatus() {
        val reqId = ++colabStatusRequestId
        val target = colabSessionName.trim().ifBlank { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        colabStatusLoading = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { ColabDesktopBridge.fetchStatus(context, target) }
            }
            // A newer refresh superseded this one: never let it overwrite.
            if (reqId != colabStatusRequestId) return@launch
            colabStatusLoading = false
            result
                .onSuccess { fresh -> colabStatus = fresh }
                .onFailure { e -> colabError = e.message ?: "Couldn't check Colab status." }
        }
    }

    fun bootColabDesktop() {
        if (!saveColabPrefs()) return
        colabError = null
        colabBooting = true
        colabBootStatus = "Starting Colab\u2026"
        val target = colabSessionName.trim().ifBlank { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val gpu = colabGpu
        val resolution = colabResolution
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ColabDesktopBridge.bootDesktop(
                        context, target, gpu, highMem = colabHighMem, resolution = resolution
                    ) { line ->
                        colabBootStatus = line
                    }
                }
            }
            colabBooting = false
            result
                .onSuccess {
                    colabBootStatus = null
                    refreshColabStatus()
                    context.startActivity(ColabDesktopViewerActivity.intent(context))
                }
                .onFailure { e ->
                    colabBootStatus = null
                    colabError = e.message ?: "Could not boot the Colab desktop."
                    refreshColabStatus()
                }
        }
    }

    fun repairColabTunnel() {
        if (!saveColabPrefs()) return
        colabError = null
        colabRepairing = true
        colabProgress = "Repairing VNC tunnel..."
        val target = colabSessionName.trim().ifBlank { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    ColabDesktopBridge.repairTunnel(context, target) { msg ->
                        scope.launch { colabProgress = msg }
                    }
                }
            }
            colabRepairing = false
            colabProgress = null
            result
                .onSuccess {
                    // Repair rotated the tunnel token/URL: tear down any running viewer
                    // backend so the next start rebuilds with the fresh credentials.
                    if (ColabDesktopSessionManager.state != CloudViewerState.Idle) {
                        ColabDesktopSessionManager.stop()
                    }
                    refreshColabStatus()
                }
                .onFailure { e ->
                    colabError = e.message ?: "Tunnel repair failed."
                    refreshColabStatus()
                }
        }
    }

    // Fetch the server status when a tab opens (and on first composition).
    LaunchedEffect(tab) {
        if (tab == 0 && hasKey) refreshServerStatus()
    }
    // Debounced Colab status: a session-name edit restarts this, so the check that lands
    // always belongs to the current name (and never to the previous session).
    LaunchedEffect(tab, colabSessionName) {
        if (tab == 1) {
            delay(300)
            refreshColabStatus()
        }
    }

    // The saved key is only decrypted for an explicit reveal. Backgrounding the app masks it
    // again and drops the plaintext from memory.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                // The viewer may have changed these in its panel while setup was away.
                reconnect = CloudDesktopPrefs.reconnect(context)
                keepRailOpen = CloudDesktopPrefs.keepRailOpen(context)
                keepQuickOpen = CloudDesktopPrefs.keepQuickOpen(context)
                showScrollStrip = CloudDesktopPrefs.showScrollStrip(context)
                quickKeys = CloudDesktopPrefs.quickKeys(context)
                hasKey = CloudDesktopPrefs.hasKey(context)
                if (hasKey && machine.isNotBlank()) refreshServerStatus()
                colabSessionName = CloudDesktopPrefs.colabSession(context)
                colabGpu = CloudDesktopPrefs.colabGpu(context)
                colabHighMem = CloudDesktopPrefs.colabHighMem(context)
                colabResolution = CloudDesktopPrefs.colabResolution(context)
                colabCustomResMode =
                    colabResolution !in CloudDesktopPrefs.COLAB_RESOLUTION_PRESETS
                CloudDesktopPrefs.parseColabResolution(colabResolution)?.let { (w, h) ->
                    colabCustomWidth = w.toString()
                    colabCustomHeight = h.toString()
                }
                colabPortText = CloudDesktopPrefs.colabPort(context).toString()
                colabCustomUrl = CloudDesktopPrefs.colabCustomUrl(context)
                // A connect finished (or was abandoned) while setup was away. Manual
                // repair is never cleared here — it ends only when its own call returns.
                if (ColabDesktopSessionManager.state != CloudViewerState.Starting) {
                    colabConnecting = false
                    if (!colabRepairing) colabProgress = null
                }
                if (tab == 1) refreshColabStatus()
            }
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

    // Backend build/repair progress from the session worker thread lands here.
    DisposableEffect(Unit) {
        val callback: (String) -> Unit = { msg ->
            colabProgress = msg
            colabConnecting = true
        }
        ColabDesktopSessionManager.backendProgressCallback = callback
        onDispose {
            if (ColabDesktopSessionManager.backendProgressCallback === callback) {
                ColabDesktopSessionManager.backendProgressCallback = null
            }
        }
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

        // Provider tabs: a segmented pill. Each provider runs in its own viewer window.
        Surface(
            shape = RoundedCornerShape(50.dp),
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                Modifier.padding(4.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    Modifier
                        .weight(1f)
                        .background(
                            if (tab == 0) MaterialTheme.colorScheme.primary else Color.Transparent,
                            RoundedCornerShape(50.dp)
                        )
                        .clickable { tab = 0 }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "InstaBox",
                        color = if (tab == 0) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                        fontSize = 14.sp
                    )
                }
                Box(
                    Modifier
                        .weight(1f)
                        .background(
                            if (tab == 1) MaterialTheme.colorScheme.primary else Color.Transparent,
                            RoundedCornerShape(50.dp)
                        )
                        .clickable { tab = 1 }
                        .padding(vertical = 10.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        "Colab",
                        color = if (tab == 1) MaterialTheme.colorScheme.onPrimary
                        else MaterialTheme.colorScheme.onSurface,
                        fontSize = 14.sp
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))

        if (tab == 1) {
            val colabDesktopState = ColabDesktopSessionManager.state
            val colabDesktopRunning = colabDesktopState == CloudViewerState.Ready ||
                colabDesktopState == CloudViewerState.Starting
            val colabMuted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            val snapshot = colabStatus
            val colabSessionInfo = snapshot?.session
            // Auto-connect busy ends when the desktop settles; refresh so a repaired
            // tunnel shows Ready in Files & Info right away. Manual repair is separate
            // and is never cleared by this effect.
            LaunchedEffect(colabDesktopState) {
                if (colabConnecting && colabDesktopState != CloudViewerState.Starting) {
                    colabConnecting = false
                    if (!colabRepairing) colabProgress = null
                    refreshColabStatus()
                }
            }
            val colabRuntimeText = when {
                colabStatusLoading && snapshot == null -> "Checking\u2026"
                snapshot == null -> "Not checked"
                colabSessionInfo != null -> "Active \u00b7 ${colabSessionInfo.name}"
                !snapshot.loggedIn -> "Not signed in"
                else -> "No active VM"
            }
            val colabRuntimeColor = when {
                colabSessionInfo != null -> StatusGreen
                colabStatusLoading && snapshot == null -> StatusAmber
                snapshot != null && !snapshot.loggedIn -> StatusRed
                snapshot == null -> colabMuted
                else -> StatusAmber
            }
            KirinoCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.DesktopWindows, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Kirino Desktop", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        StatusPill(
                            text = when (colabDesktopState) {
                                CloudViewerState.Ready -> "Running"
                                CloudViewerState.Starting -> "Starting\u2026"
                                else -> "Stopped"
                            },
                            color = when (colabDesktopState) {
                                CloudViewerState.Ready -> StatusGreen
                                CloudViewerState.Starting -> StatusAmber
                                else -> colabMuted
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Outlined.Dns, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text("Colab Runtime", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        StatusPill(colabRuntimeText, colabRuntimeColor)
                        IconButton(
                            onClick = { refreshColabStatus() },
                            enabled = !colabStatusLoading && !colabBooting && !colabStopping,
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(Icons.Outlined.Refresh, "Refresh Colab status", Modifier.size(18.dp))
                        }
                    }
                    snapshot?.balanceText?.let { balance ->
                        Spacer(Modifier.height(4.dp))
                        Text(
                            balance,
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
                            modifier = Modifier.padding(start = 30.dp)
                        )
                    }
                    if (colabBooting || colabProgress != null) {
                        Spacer(Modifier.height(10.dp))
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(10.dp))
                            Text(
                                colabProgress ?: colabBootStatus ?: "Booting Colab\u2026",
                                fontSize = 12.5.sp,
                                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                    Button(
                        enabled = when {
                            colabDesktopRunning -> !colabAnyBusy
                            colabSessionInfo != null || colabCustomUrl.isNotBlank() ->
                                !colabAnyBusy
                            else -> snapshot?.loggedIn == true && !colabAnyBusy
                        },
                        onClick = {
                            colabError = null
                            when {
                                colabDesktopRunning -> {
                                    context.startActivity(ColabDesktopViewerActivity.intent(context))
                                }
                                colabSessionInfo != null || colabCustomUrl.isNotBlank() -> {
                                    if (saveColabPrefs()) {
                                        // The viewer's backend build auto-repairs the tunnel
                                        // off-main; its progress lands in colabProgress.
                                        colabConnecting = true
                                        colabProgress = "Connecting\u2026"
                                        context.startActivity(ColabDesktopViewerActivity.intent(context))
                                    }
                                }
                                else -> bootColabDesktop()
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(50.dp)
                    ) {
                        Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(
                            when {
                                colabDesktopRunning -> "Return to Colab Desktop"
                                colabSessionInfo != null || colabCustomUrl.isNotBlank() -> "Connect"
                                colabBooting -> "Booting\u2026"
                                else -> "Boot Colab Desktop"
                            }
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(
                            onClick = { ColabDesktopSessionManager.stopAndCloseViewer() },
                            enabled = colabDesktopState != CloudViewerState.Idle,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(Icons.Outlined.StopCircle, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("End desktop")
                        }
                        val stopVmEnabled = colabSessionInfo != null && !colabAnyBusy
                        OutlinedButton(
                            onClick = {
                                confirmStopColabVm = colabSessionInfo?.name
                                    ?: colabSessionName.trim()
                                        .ifBlank { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
                            },
                            enabled = stopVmEnabled,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                Icons.Outlined.PowerSettingsNew,
                                null,
                                tint = if (stopVmEnabled) StatusRed else colabMuted,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (colabStopping) "Stopping\u2026" else "Stop Colab VM")
                        }
                    }
                    if (colabSessionInfo != null) {
                        Spacer(Modifier.height(8.dp))
                        OutlinedButton(
                            onClick = { repairColabTunnel() },
                            enabled = !colabAnyBusy,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Icon(Icons.Outlined.Build, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("Repair tunnel")
                        }
                    }
                }
            }
            val colabStatusError = colabError ?: ColabDesktopSessionManager.error
                .takeIf { ColabDesktopSessionManager.state == CloudViewerState.Failed }
            if (colabStatusError != null) {
                Spacer(Modifier.height(10.dp))
                Text(colabStatusError, color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
            }
            Spacer(Modifier.height(14.dp))

            KirinoCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    KirinoSectionHeader(Icons.Outlined.Cloud, "Colab Runtime")
                    Spacer(Modifier.height(12.dp))
                    OutlinedTextField(
                        value = colabSessionName,
                        onValueChange = {
                            colabSessionName = it
                            CloudDesktopPrefs.setColabSession(context, it)
                            // Previous session's status must never drive Connect/Boot: clear it,
                            // surface no stale error, and invalidate any in-flight refresh. The
                            // debounced effect above re-checks the new name ~300ms after typing.
                            colabStatus = null
                            colabError = null
                            colabStatusRequestId++
                        },
                        label = { Text("Session name") },
                        singleLine = true,
                        supportingText = { Text("Default ${CloudDesktopPrefs.DEFAULT_COLAB_SESSION}. Boot and sessions use this name.") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Runtime", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    val runtimeLocked = colabSessionInfo != null || colabBooting || colabAnyBusy
                    // Normalize the running VM's accelerator onto a chip key (null = unknown).
                    val activeAccelKey: String? = colabSessionInfo?.let { info ->
                        val g = info.gpu.trim()
                        when {
                            g.isBlank() || g.equals("NONE", ignoreCase = true) -> ""
                            g.contains("v5e1", ignoreCase = true) -> "TPU:V5E1"
                            g.contains("v6e1", ignoreCase = true) -> "TPU:V6E1"
                            else -> listOf("T4", "L4", "G4", "A100", "H100")
                                .firstOrNull { g.equals(it, ignoreCase = true) }
                        }
                    }
                    val accelOptions = listOf(
                        "" to "CPU (~0.08 CU/hr)",
                        "T4" to "T4 GPU (~1.32 CU/hr)",
                        "L4" to "L4 GPU",
                        "G4" to "G4 GPU",
                        "A100" to "A100 GPU",
                        "H100" to "H100 GPU",
                        "TPU:V5E1" to "v5e-1 TPU",
                        "TPU:V6E1" to "v6e-1 TPU"
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        accelOptions.forEach { (key, label) ->
                            FilterChip(
                                selected = if (colabSessionInfo != null) {
                                    activeAccelKey == key
                                } else {
                                    colabGpu == key
                                },
                                enabled = !runtimeLocked,
                                onClick = {
                                    colabGpu = key
                                    CloudDesktopPrefs.setColabGpu(context, key)
                                },
                                label = { Text(label) }
                            )
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    Text("Memory shape", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    val effectiveAccel = if (colabSessionInfo != null) {
                        activeAccelKey ?: ""
                    } else {
                        colabGpu
                    }
                    val highMemSupported = CloudDesktopPrefs.colabSupportsHighMem(effectiveAccel)
                    val effectiveHighMem = if (colabSessionInfo != null) {
                        colabSessionInfo.machineShape.contains("HIGH", ignoreCase = true)
                    } else {
                        colabHighMem && highMemSupported
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(
                            selected = !effectiveHighMem,
                            enabled = !runtimeLocked && highMemSupported,
                            onClick = {
                                colabHighMem = false
                                CloudDesktopPrefs.setColabHighMem(context, false)
                            },
                            label = { Text("Standard RAM") }
                        )
                        FilterChip(
                            selected = effectiveHighMem,
                            enabled = !runtimeLocked && highMemSupported,
                            onClick = {
                                colabHighMem = true
                                CloudDesktopPrefs.setColabHighMem(context, true)
                            },
                            label = { Text("High-RAM") }
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        when {
                            runtimeLocked ->
                                "Runtime and memory cannot be changed while the VM is running. Stop Colab VM to switch."
                            !highMemSupported ->
                                "This accelerator only offers a single memory shape."
                            else -> "High-RAM requires Colab Pro or Pro+."
                        },
                        fontSize = 12.sp,
                        color = colabMuted
                    )
                    Spacer(Modifier.height(12.dp))
                    Text("Resolution", style = MaterialTheme.typography.titleSmall)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        CloudDesktopPrefs.COLAB_RESOLUTION_PRESETS.forEach { preset ->
                            FilterChip(
                                selected = !colabCustomResMode && colabResolution == preset,
                                onClick = {
                                    colabCustomResMode = false
                                    colabResolution = preset
                                    CloudDesktopPrefs.parseColabResolution(preset)?.let { (w, h) ->
                                        colabCustomWidth = w.toString()
                                        colabCustomHeight = h.toString()
                                    }
                                    CloudDesktopPrefs.setColabResolution(context, preset)
                                },
                                label = { Text(preset.replace("x", "\u00d7")) }
                            )
                        }
                        FilterChip(
                            selected = colabCustomResMode,
                            onClick = { colabCustomResMode = true },
                            label = { Text("Custom") }
                        )
                    }
                    if (colabCustomResMode) {
                        Spacer(Modifier.height(8.dp))
                        val customW = colabCustomWidth.toIntOrNull()
                        val customH = colabCustomHeight.toIntOrNull()
                        val widthInvalid = customW == null || customW !in 640..3840
                        val heightInvalid = customH == null || customH !in 480..2160
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = colabCustomWidth,
                                onValueChange = { v ->
                                    colabCustomWidth = v.filter { it.isDigit() }
                                    val w = colabCustomWidth.toIntOrNull()
                                    val h = colabCustomHeight.toIntOrNull()
                                    if (w != null && h != null && w in 640..3840 && h in 480..2160) {
                                        colabResolution = "${w}x${h}"
                                        CloudDesktopPrefs.setColabResolution(
                                            context, colabResolution
                                        )
                                    }
                                },
                                label = { Text("Width") },
                                singleLine = true,
                                isError = widthInvalid,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = colabCustomHeight,
                                onValueChange = { v ->
                                    colabCustomHeight = v.filter { it.isDigit() }
                                    val w = colabCustomWidth.toIntOrNull()
                                    val h = colabCustomHeight.toIntOrNull()
                                    if (w != null && h != null && w in 640..3840 && h in 480..2160) {
                                        colabResolution = "${w}x${h}"
                                        CloudDesktopPrefs.setColabResolution(
                                            context, colabResolution
                                        )
                                    }
                                },
                                label = { Text("Height") },
                                singleLine = true,
                                isError = heightInvalid,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Applies on next boot (Colab Xvfb uses a fixed screen size).",
                        fontSize = 12.sp,
                        color = colabMuted
                    )
                    Spacer(Modifier.height(10.dp))
                    OutlinedTextField(
                        value = colabPortText,
                        onValueChange = {
                            colabPortText = it.filter { c -> c.isDigit() }
                            colabPortText.toIntOrNull()?.let { port ->
                                CloudDesktopPrefs.setColabPort(context, port)
                            }
                        },
                        label = { Text("VNC Port") },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        supportingText = { Text("Default ${CloudDesktopPrefs.DEFAULT_COLAB_PORT}.") },
                        modifier = Modifier.fillMaxWidth()
                    )
                    Spacer(Modifier.height(10.dp))
                    val colabCustomUrlInvalid = colabCustomUrl.isNotBlank() &&
                        !CloudDesktopPrefs.isSafeColabCustomUrl(colabCustomUrl.trim())
                    OutlinedTextField(
                        value = colabCustomUrl,
                        onValueChange = {
                            colabCustomUrl = it
                            try {
                                CloudDesktopPrefs.setColabCustomUrl(context, it)
                            } catch (e: IllegalArgumentException) {
                                colabError = e.message ?: "Invalid custom VNC WebSocket URL."
                            }
                        },
                        label = { Text("Custom VNC WebSocket URL") },
                        placeholder = { Text("Optional wss://... override") },
                        singleLine = true,
                        isError = colabCustomUrlInvalid,
                        supportingText = {
                            Text(
                                if (colabCustomUrlInvalid) {
                                    "Invalid or unsafe URL: use a plain wss:// URL with no embedded credentials."
                                } else {
                                    "Blank uses the token-protected VNC tunnel created on boot."
                                }
                            )
                        },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
            Spacer(Modifier.height(14.dp))
        } else {
        // Live status: Kirino's own session plus the InstaBox machine, with the actions.
        val desktopState = CloudDesktopSessionManager.state
        val desktopRunning = desktopState == CloudViewerState.Ready ||
            desktopState == CloudViewerState.Starting
        val mutedStatus = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
        val serverText = when {
            statusLoading -> "Checking…"
            !hasKey && typedKey.isEmpty() -> "No key"
            serverStatus != null -> serverStatus!!.replaceFirstChar { it.uppercase() }
            else -> "Not checked"
        }
        val serverColor = when {
            statusLoading -> StatusAmber
            !hasKey && typedKey.isEmpty() -> mutedStatus
            serverStatus.equals("running", ignoreCase = true) -> StatusGreen
            serverStatus.equals("suspended", ignoreCase = true) -> StatusAmber
            serverStatus.equals("starting", ignoreCase = true) -> StatusAmber
            serverStatus.equals("resuming", ignoreCase = true) -> StatusAmber
            serverStatus.equals("pending", ignoreCase = true) -> StatusAmber
            serverStatus == null -> mutedStatus
            else -> StatusRed
        }
        val powerEnabled = hasKey && machine.isNotBlank() && !suspending
        KirinoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.DesktopWindows, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("Kirino Desktop", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusPill(
                        text = when (desktopState) {
                            CloudViewerState.Ready -> "Running"
                            CloudViewerState.Starting -> "Starting…"
                            else -> "Stopped"
                        },
                        color = when (desktopState) {
                            CloudViewerState.Ready -> StatusGreen
                            CloudViewerState.Starting -> StatusAmber
                            else -> mutedStatus
                        }
                    )
                }
                Spacer(Modifier.height(8.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Outlined.Dns, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("InstaBox Server", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                    StatusPill(serverText, serverColor)
                    IconButton(
                        onClick = { refreshServerStatus() },
                        enabled = (hasKey || validCloudKey(typedKey)) && machine.isNotBlank() && !statusLoading,
                        modifier = Modifier.size(36.dp)
                    ) {
                        Icon(Icons.Outlined.Refresh, "Refresh server status", Modifier.size(18.dp))
                    }
                }
                Spacer(Modifier.height(14.dp))
                Button(
                    enabled = desktopRunning || (machine.isNotBlank() && (hasKey || validCloudKey(typedKey))),
                    onClick = {
                        setupError = null
                        if (desktopRunning) {
                            // Already running: just bring the viewer window forward.
                            context.startActivity(CloudDesktopViewerActivity.intent(context))
                        } else {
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
                                    context.startActivity(CloudDesktopViewerActivity.intent(context))
                                }.onFailure {
                                    setupError = "The private key could not be saved securely."
                                }
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp)
                ) {
                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(if (desktopRunning) "Return to Desktop" else "Connect")
                }
                Spacer(Modifier.height(8.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(
                        onClick = { CloudDesktopSessionManager.stopAndCloseViewer() },
                        enabled = desktopState != CloudViewerState.Idle,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(Icons.Outlined.StopCircle, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("End desktop")
                    }
                    OutlinedButton(
                        onClick = { confirmSuspendMachine = machine.trim() },
                        enabled = powerEnabled,
                        modifier = Modifier.weight(1f)
                    ) {
                        Icon(
                            Icons.Outlined.PowerSettingsNew,
                            null,
                            tint = if (powerEnabled) StatusRed else mutedStatus,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(if (suspending) "Powering off…" else "Power off server")
                    }
                }
            }
        }
        val statusError = setupError ?: sessionError
        if (statusError != null) {
            Spacer(Modifier.height(10.dp))
            Text(statusError, color = MaterialTheme.colorScheme.error, fontSize = 12.5.sp)
        }
        Spacer(Modifier.height(14.dp))

        KirinoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                KirinoSectionHeader(Icons.Outlined.Key, "Connection")
                Spacer(Modifier.height(12.dp))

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
            }
        }
        } // InstaBox tab
        Spacer(Modifier.height(14.dp))

        KirinoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                KirinoSectionHeader(Icons.Outlined.Tune, "Viewer & Controls")
                Spacer(Modifier.height(12.dp))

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

        Spacer(Modifier.height(12.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Refresh, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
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

        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.ViewSidebar, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Keep side controls open", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Disable auto-hide on the main control rail.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(
                checked = keepRailOpen,
                onCheckedChange = {
                    keepRailOpen = it
                    CloudDesktopPrefs.setKeepRailOpen(context, it)
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.Keyboard, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Keep quick keys open", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Disable auto-hide on the opposite-side quick keys bar.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(
                checked = keepQuickOpen,
                onCheckedChange = {
                    keepQuickOpen = it
                    CloudDesktopPrefs.setKeepQuickOpen(context, it)
                }
            )
        }
        Spacer(Modifier.height(10.dp))
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Outlined.UnfoldMore, null, tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f), modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Show scroll strip", style = MaterialTheme.typography.titleSmall)
                Text(
                    "Dedicated upper-left vertical scroll pad.",
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                )
            }
            Switch(
                checked = showScrollStrip,
                onCheckedChange = {
                    showScrollStrip = it
                    CloudDesktopPrefs.setShowScrollStrip(context, it)
                }
            )
        }
            }
        }
        Spacer(Modifier.height(14.dp))

        KirinoCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                KirinoSectionHeader(Icons.Outlined.Bolt, "Quick Keys & Combos")
        Text(
            "Buttons in the viewer's quick-keys bar. Changes save immediately and apply on the next connect.",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f),
            modifier = Modifier.padding(top = 2.dp, bottom = 8.dp)
        )
        if (quickKeys.isEmpty()) {
            Text(
                "No quick keys yet. Add one below.",
                fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
        quickKeys.forEachIndexed { index, item ->
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(item.label, fontSize = 14.sp, modifier = Modifier.weight(1f))
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                ) {
                    Text(
                        item.combo,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
                Spacer(Modifier.width(4.dp))
                IconButton(
                    onClick = {
                        val next = quickKeys.toMutableList()
                        val moved = next.removeAt(index)
                        next.add(index - 1, moved)
                        persistQuickKeys(next)
                    },
                    enabled = index > 0,
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Outlined.KeyboardArrowUp, "Move up", Modifier.size(18.dp)) }
                IconButton(
                    onClick = {
                        val next = quickKeys.toMutableList()
                        val moved = next.removeAt(index)
                        next.add(index + 1, moved)
                        persistQuickKeys(next)
                    },
                    enabled = index < quickKeys.lastIndex,
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Outlined.KeyboardArrowDown, "Move down", Modifier.size(18.dp)) }
                IconButton(
                    onClick = {
                        val next = quickKeys.toMutableList()
                        next.removeAt(index)
                        persistQuickKeys(next)
                    },
                    modifier = Modifier.size(36.dp)
                ) { Icon(Icons.Outlined.Close, "Remove ${item.label}", Modifier.size(18.dp)) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Presets", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f))
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            QUICK_KEY_PRESETS.forEach { preset ->
                FilterChip(
                    selected = preset in quickKeys,
                    enabled = preset !in quickKeys,
                    onClick = { persistQuickKeys(quickKeys + preset) },
                    label = { Text("${preset.label} (${preset.combo})") }
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        var newLabel by remember { mutableStateOf("") }
        var newCombo by remember { mutableStateOf("") }
        var autoLabel by remember { mutableStateOf(true) }
        var keyCategory by remember { mutableStateOf(0) }

        // Tap-to-build: modifiers toggle and always sort before the key; a non-modifier
        // tap replaces any existing trailing key, so combos stay one-key clean.
        fun insertDesktopKey(chip: DesktopKeyChip) {
            val tokens = newCombo.split('+')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
                .toMutableList()
            val token = chip.token
            if (token in DESKTOP_MODIFIERS) {
                if (token in tokens) {
                    tokens.remove(token)
                } else {
                    val insertAt = tokens.indexOfFirst { it !in DESKTOP_MODIFIERS }
                        .takeIf { it >= 0 } ?: tokens.size
                    tokens.add(insertAt, token)
                }
            } else {
                val lastNonModifier = tokens.indexOfLast { it !in DESKTOP_MODIFIERS }
                if (lastNonModifier >= 0) tokens[lastNonModifier] = token else tokens.add(token)
            }
            newCombo = tokens.joinToString("+")
            if (autoLabel || newLabel.isBlank()) {
                newLabel = tokens.joinToString("+") { desktopKeyLabel(it) }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = newLabel,
                onValueChange = {
                    newLabel = it
                    autoLabel = it.isBlank()
                },
                label = { Text("Label") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            OutlinedTextField(
                value = newCombo,
                onValueChange = { newCombo = it },
                label = { Text("Combo") },
                placeholder = { Text("ctrl+shift+t") },
                singleLine = true,
                trailingIcon = if (newCombo.isNotEmpty()) {
                    {
                        IconButton(onClick = {
                            newCombo = ""
                            if (autoLabel) newLabel = ""
                        }) {
                            Icon(Icons.Outlined.Close, "Clear combo", Modifier.size(18.dp))
                        }
                    }
                } else null,
                modifier = Modifier.weight(1f)
            )
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Insert key",
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
        )
        Spacer(Modifier.height(4.dp))
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DESKTOP_KEY_CATEGORIES.forEachIndexed { index, category ->
                FilterChip(
                    selected = keyCategory == index,
                    onClick = { keyCategory = index },
                    label = { Text(category.first) }
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            val tokensNow = newCombo.split('+')
                .map { it.trim().lowercase() }
                .filter { it.isNotEmpty() }
            DESKTOP_KEY_CATEGORIES[keyCategory].second.forEach { chip ->
                FilterChip(
                    selected = chip.token in tokensNow,
                    onClick = { insertDesktopKey(chip) },
                    label = { Text(chip.label) }
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                onClick = {
                    val item = QuickKeyItem(newLabel.trim(), newCombo.trim())
                    persistQuickKeys(quickKeys + item)
                    newLabel = ""
                    newCombo = ""
                    autoLabel = true
                },
                enabled = newLabel.isNotBlank() && newCombo.isNotBlank(),
                modifier = Modifier.weight(1f)
            ) { Text("Add") }
            OutlinedButton(
                onClick = { persistQuickKeys(CloudDesktopPrefs.DEFAULT_QUICK_KEYS) },
                modifier = Modifier.weight(1f)
            ) { Text("Reset defaults") }
        }
            }
        }

        if (tab == 1) {
            Spacer(Modifier.height(14.dp))
            val diag = colabStatus?.diagnostics
            val activeSession = colabStatus?.session
            val diagMuted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            KirinoCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    KirinoSectionHeader(Icons.Outlined.Info, "Colab Files & Info")
                    Spacer(Modifier.height(8.dp))
                    ColabFileRow(
                        label = "Login vault",
                        path = "~/.local/share/colab-cli/.login",
                        status = when (diag?.loginExists) {
                            true -> "Found"
                            false -> "Missing"
                            null -> "Not checked"
                        },
                        color = when (diag?.loginExists) {
                            true -> StatusGreen
                            false -> StatusRed
                            null -> diagMuted
                        }
                    )
                    ColabFileRow(
                        label = "Sessions file",
                        path = "~/.config/colab-cli/sessions.json",
                        status = when (diag?.sessionsFileExists) {
                            true -> "Found"
                            false -> "Missing"
                            null -> "Not checked"
                        },
                        color = when (diag?.sessionsFileExists) {
                            true -> StatusGreen
                            false -> StatusRed
                            null -> diagMuted
                        }
                    )
                    ColabFileRow(
                        label = "VNC tunnel",
                        path = "~/.config/colab-cli/${diag?.tunnelFileName ?: "vnc-<session>.json"}",
                        status = when {
                            diag?.tunnelFileExists == true && diag.tunnelMatchesSession -> "Ready"
                            diag?.tunnelFileExists == true && activeSession != null -> "Stale"
                            colabBooting -> "Pending"
                            activeSession == null -> "None"
                            else -> "Missing"
                        },
                        color = when {
                            diag?.tunnelFileExists == true && diag.tunnelMatchesSession -> StatusGreen
                            diag?.tunnelFileExists == true && activeSession != null -> StatusAmber
                            colabBooting -> StatusAmber
                            activeSession == null -> diagMuted
                            else -> StatusRed
                        }
                    )
                    ColabFileRow(
                        label = "Boot script",
                        path = "~/projects/shots/boot_xfce.py",
                        status = when (diag?.bootScriptExists) {
                            true -> "Found"
                            false -> "Missing"
                            null -> "Not checked"
                        },
                        color = when (diag?.bootScriptExists) {
                            true -> StatusGreen
                            false -> StatusRed
                            null -> diagMuted
                        }
                    )
                    ColabFileRow(
                        label = "Colab CLI",
                        path = "~/.local/bin/colab",
                        status = when (diag?.cliExists) {
                            true -> "Found"
                            false -> "Missing"
                            null -> "Not checked"
                        },
                        color = when (diag?.cliExists) {
                            true -> StatusGreen
                            false -> StatusRed
                            null -> diagMuted
                        }
                    )
                    diag?.activeEndpoint?.let { endpoint ->
                        val accel = activeSession?.gpu
                            ?.takeIf { it.isNotBlank() && !it.equals("NONE", ignoreCase = true) }
                            ?: "CPU"
                        val shape = activeSession?.machineShape?.trim().orEmpty()
                        ColabFileRow(
                            label = "Active VM",
                            path = endpoint,
                            status = if (shape.isNotEmpty()) "$accel · $shape" else accel,
                            color = StatusGreen
                        )
                    }
                    Spacer(Modifier.height(10.dp))
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f))
                    Spacer(Modifier.height(10.dp))
                    Text(
                        "Colab VMs are ephemeral — stopping terminates the VM. Boot scripts in " +
                            "~/projects/shots/ reinstall XFCE, Chromium, and the VNC tunnel each boot.",
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                    )
                }
            }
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
                    CloudDesktopSessionManager.stopAndCloseViewer()
                }) { Text("Forget") }
            },
            dismissButton = {
                TextButton(onClick = { confirmForget = false }) { Text("Cancel") }
            }
        )
    }

    confirmSuspendMachine?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmSuspendMachine = null },
            title = { Text("Power off server?") },
            text = { Text("Power off (suspend) $target? This suspends the cloud machine and disconnects Kirino's desktop.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmSuspendMachine = null
                    CloudDesktopSessionManager.stopAndCloseViewer()
                    val effectiveKey = typedKey.takeIf { validCloudKey(it) }
                        ?: CloudDesktopPrefs.loadKey(context)
                    if (effectiveKey != null && target.isNotBlank()) {
                        suspending = true
                        val reqId = ++statusRequestId
                        scope.launch {
                            val result = withContext(Dispatchers.IO) {
                                runCatching {
                                    CloudDesktopServer.suspendMachine(target, effectiveKey)
                                }
                            }
                            suspending = false
                            if (reqId == statusRequestId) {
                                serverStatus = result.fold({ it.state }, { "Couldn't power off" })
                            }
                        }
                    }
                }) { Text("Power off") }
            },
            dismissButton = {
                TextButton(onClick = { confirmSuspendMachine = null }) { Text("Cancel") }
            }
        )
    }

    confirmStopColabVm?.let { target ->
        AlertDialog(
            onDismissRequest = { confirmStopColabVm = null },
            title = { Text("Stop Colab VM?") },
            text = { Text("Stop (terminate) Colab VM '$target'? Colab VMs are ephemeral; stopping terminates the VM and stops compute-unit billing.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmStopColabVm = null
                    ColabDesktopSessionManager.stopAndCloseViewer()
                    colabError = null
                    colabStopping = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching { ColabDesktopBridge.stopVm(context, target) }
                        }
                        colabStopping = false
                        result.onFailure { e ->
                            colabError = e.message ?: "Could not stop the Colab VM."
                        }
                        refreshColabStatus()
                    }
                }) { Text("Stop Colab VM") }
            },
            dismissButton = {
                TextButton(onClick = { confirmStopColabVm = null }) { Text("Cancel") }
            }
        )
    }
}

// ------------------------------------------------------------------------------------ viewer

@Composable
private fun ViewerScreen(
    session: CloudDesktopSessionHolder,
    connectingLabel: String,
    onOpenSetup: () -> Unit,
    onDisconnect: () -> Unit
) {
    val context = LocalContext.current
    val state = session.state
    val baseUrl = session.baseUrl
    val error = session.error

    // Preferences are read when the viewer opens; changing them happens on the setup screen,
    // which reopens the viewer (and this composable) afterwards.
    val speed = remember { CloudDesktopPrefs.speed(context) }
    val resolution = remember { CloudDesktopPrefs.resolution(context) }
    val keepRailOpen = remember { CloudDesktopPrefs.keepRailOpen(context) }
    val keepQuickOpen = remember { CloudDesktopPrefs.keepQuickOpen(context) }
    val showScrollStrip = remember { CloudDesktopPrefs.showScrollStrip(context) }
    val quickKeys = remember { CloudDesktopPrefs.quickKeys(context) }
    // The viewer can change it (its checkbox updates the fragment): the renewal follows, but the
    // loaded URL must not change with it (that would reload the page).
    var reconnect by remember { mutableStateOf(CloudDesktopPrefs.reconnect(context)) }
    val pageUrl = remember(baseUrl) {
        baseUrl?.let {
            viewerUrl(it, speed, resolution, reconnect, keepRailOpen, keepQuickOpen, showScrollStrip, quickKeys)
        }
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
                            // the viewer's ./setup link reopens setup without stopping the session
                            onOpenSetup = onOpenSetup,
                            // the viewer's Disconnect is a navigation to ./disconnect
                            onDisconnect = onDisconnect,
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
                onSettings = onOpenSetup
            )
            state == CloudViewerState.Starting && base == null -> ViewerMessage(
                title = "Connecting…",
                detail = "Starting the secure local tunnel to $connectingLabel.",
                busy = true,
                onRetry = null,
                onSettings = onOpenSetup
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
@SuppressLint("SetJavaScriptEnabled", "ClickableViewAccessibility")
private fun createViewerWebView(
    context: Context,
    allowed: Uri,
    onRendererGone: () -> Unit,
    onPageError: (String?) -> Unit,
    onOpenSetup: () -> Unit,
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
        // finger slides belong to the page (trackpad gestures), never to a parent scroller
        setOnTouchListener { v, _ ->
            v.parent?.requestDisallowInterceptTouchEvent(true)
            false
        }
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
            onOpenSetup,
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
    private val onOpenSetup: () -> Unit,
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
        // The viewer's explicit Setup link reopens the setup window; the session stays alive.
        if (allowed(uri) && uri.encodedPath == pathPrefix + "setup") {
            onOpenSetup()
            return true
        }
        // The viewer's explicit Disconnect is a link back to the native side, not a page.
        if (allowed(uri) && uri.encodedPath == pathPrefix + "disconnect") {
            onDisconnect()
            return true
        }
        return !allowed(uri)
    }

    /**
     * The viewer rewrites its own fragment with history.replaceState when its settings change
     * (speed, resolution, reconnect, keepRail, keepQuick, scrollStrip). Reconnect decides whether the 30
     * minute link is renewed or the user is asked; the keep-open/scroll-strip flags persist for next time.
     * None of this reloads the page.
     */
    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        if (url == null || isReload) return
        val uri = Uri.parse(url)
        if (!allowed(uri)) return
        // Encoded form: a percent-encoded "&keepRail=0&" inside a quick-key label stays
        // one value and cannot spoof the real flags parsed below.
        val fragment = uri.encodedFragment ?: return
        val params = fragment.split('&').mapNotNull { part ->
            val name = part.substringBefore('=', "")
            if (name.isEmpty()) null else name to part.substringAfter('=', "")
        }.toMap()
        fun flag(name: String): Boolean? = when (params[name]) {
            "1" -> true
            "0" -> false
            else -> null
        }
        flag("reconnect")?.let(onReconnectChanged)
        flag("keepRail")?.let { CloudDesktopPrefs.setKeepRailOpen(view.context, it) }
        flag("keepQuick")?.let { CloudDesktopPrefs.setKeepQuickOpen(view.context, it) }
        flag("scrollStrip")?.let { CloudDesktopPrefs.setShowScrollStrip(view.context, it) }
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
 * Owns one provider's local server for as long as its session runs, shared in-process by the
 * setup and viewer windows (all activities run in the `:clouddesktop` process). InstaBox and
 * Colab each get their own holder singleton below, so both desktops can run side by side in
 * separate Recents windows. Opening runs on a background thread; closing is immediate (the
 * server's close only closes sockets and workers, it does not wait for a start). The UI only
 * sees [state], [baseUrl] and [error]. [stop] alone never closes the viewer window (the
 * viewer's own ticket renewal stops and restarts); [stopAndCloseViewer] also finishes it via
 * the callback registered with [registerViewer].
 */
open class CloudDesktopSessionHolder(
    private val threadName: String,
    private val buildServer: (Context) -> CloudDesktopServer
) {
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
        Thread(runnable, threadName).apply { isDaemon = true }
    }
    private var generation = 0
    private var server: CloudDesktopServer? = null
    private val viewerFinishes = mutableSetOf<() -> Unit>()

    /** Registers the viewer window's finish callback; unregistered in its onDestroy. */
    fun registerViewer(finish: () -> Unit) {
        synchronized(lock) { viewerFinishes.add(finish) }
    }

    fun unregisterViewer(finish: () -> Unit) {
        synchronized(lock) { viewerFinishes.remove(finish) }
    }

    /** Optional setup-side sink for backend build/repair progress (worker → main thread). */
    @Volatile
    var backendProgressCallback: ((String) -> Unit)? = null

    fun currentGeneration(): Int = synchronized(lock) { generation }

    /**
     * Forwards one backend progress line captured during connection [generation] to the UI,
     * but only while that generation is still current — checked both before posting and
     * again inside the main-thread callback, so late progress from a stopped/superseded
     * connection can never resurrect connecting/busy state in setup.
     */
    fun publishBackendProgress(generation: Int, message: String) {
        if (!isCurrent(generation)) return
        val callback = backendProgressCallback ?: return
        main.post {
            if (!isCurrent(generation)) return@post
            runCatching { callback(message) }
        }
    }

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
        val created = runCatching { buildServer(app) }.getOrElse { e ->
            publish(generation) {
                error = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not start the desktop connection."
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
        } catch (e: Throwable) {
            synchronized(lock) { if (server === created) server = null }
            runCatching { created.close() }
            publish(generation) {
                error = e.message?.takeIf { it.isNotBlank() }
                    ?: "Could not start the desktop connection."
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

    /** Stops the session and finishes the viewer window if it is open (End desktop, Power off). */
    fun stopAndCloseViewer() {
        stop()
        val finishes = synchronized(lock) { viewerFinishes.toList() }
        finishes.forEach { runCatching { it() } }
    }

    private fun publish(generation: Int, block: () -> Unit) {
        main.post {
            val current = synchronized(lock) { this.generation == generation }
            if (current) block()
        }
    }
}

/** The InstaBox session: the holder behaviour above with the saved machine + Keystore key. */
object CloudDesktopSessionManager : CloudDesktopSessionHolder("cloud-desktop-instabox", { app ->
    val machine = CloudDesktopPrefs.machine(app)
    val key = CloudDesktopPrefs.loadKey(app)
        ?: throw IllegalStateException("The saved private key can't be read. Enter it again in Settings.")
    CloudDesktopServer(app, CloudDesktopBackend.InstaBox(machine, key))
})

/** The Colab session: the same holder behaviour with Colab's authenticated VNC proxy backend. */
object ColabDesktopSessionManager : CloudDesktopSessionHolder("cloud-desktop-colab", { app ->
    val gen = ColabDesktopSessionManager.currentGeneration()
    CloudDesktopServer(
        app,
        ColabDesktopBridge.buildBackend(
            app,
            CloudDesktopPrefs.colabSession(app),
            CloudDesktopPrefs.colabPort(app),
            CloudDesktopPrefs.colabCustomUrl(app),
            autoRepairTunnel = true,
            onProgress = { msg -> ColabDesktopSessionManager.publishBackendProgress(gen, msg) }
        )
    )
})

// ------------------------------------------------------------------------------------ helpers

private val ViewerBackground = Color(0xFF100F17)

private val StatusGreen = Color(0xFF4ADE80)
private val StatusAmber = Color(0xFFFBBF24)
private val StatusRed = Color(0xFFF87171)

/** A grouped Kirino-style card: rounded elevated surface with a subtle outline. */
@Composable
private fun KirinoCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)),
        modifier = modifier
    ) { content() }
}

@Composable
private fun KirinoSectionHeader(icon: ImageVector, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(title, style = MaterialTheme.typography.titleSmall)
    }
}

/** A small color-coded status badge with an indicator dot. */
@Composable
private fun StatusPill(text: String, color: Color) {
    Surface(shape = RoundedCornerShape(50.dp), color = color.copy(alpha = 0.16f)) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(Modifier.size(8.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** One diagnostics row in the Colab Files & Info card: dot, label + path, status word. */
@Composable
private fun ColabFileRow(label: String, path: String, status: String, color: Color) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.size(8.dp).background(color, CircleShape))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(label, fontSize = 13.sp)
            Text(
                path,
                fontSize = 11.sp,
                fontFamily = FontFamily.Monospace,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            )
        }
        Text(status, color = color, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}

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

/** One-tap quick keys offered in the setup editor's preset row. */
private val QUICK_KEY_PRESETS = listOf(
    QuickKeyItem("Shot", "print"),
    QuickKeyItem("XFCE", "alt+f11"),
    QuickKeyItem("Full", "f11"),
    QuickKeyItem("Ctrl", "ctrl"),
    QuickKeyItem("Alt", "alt"),
    QuickKeyItem("Shift", "shift"),
    QuickKeyItem("Copy", "ctrl+c"),
    QuickKeyItem("Paste", "ctrl+v"),
    QuickKeyItem("Close", "ctrl+w"),
    QuickKeyItem("Alt+Tab", "alt+tab"),
    QuickKeyItem("Esc", "esc")
)

/** One insertable desktop key in the combo builder's picker: display label + combo token. */
private data class DesktopKeyChip(val label: String, val token: String)

private val DESKTOP_MODIFIERS = setOf("ctrl", "alt", "shift", "super")

/** Categorized keys that Android keyboards rarely offer, for the combo builder's picker. */
private val DESKTOP_KEY_CATEGORIES: List<Pair<String, List<DesktopKeyChip>>> = listOf(
    "Modifiers" to listOf(
        DesktopKeyChip("Ctrl", "ctrl"),
        DesktopKeyChip("Alt", "alt"),
        DesktopKeyChip("Shift", "shift"),
        DesktopKeyChip("Super", "super")
    ),
    "Arrows & Nav" to listOf(
        DesktopKeyChip("↑", "up"),
        DesktopKeyChip("↓", "down"),
        DesktopKeyChip("←", "left"),
        DesktopKeyChip("→", "right"),
        DesktopKeyChip("Home", "home"),
        DesktopKeyChip("End", "end"),
        DesktopKeyChip("PgUp", "pageup"),
        DesktopKeyChip("PgDn", "pagedown"),
        DesktopKeyChip("Tab", "tab"),
        DesktopKeyChip("Esc", "esc"),
        DesktopKeyChip("Enter", "enter"),
        DesktopKeyChip("Bksp", "backspace"),
        DesktopKeyChip("Del", "delete"),
        DesktopKeyChip("Ins", "insert"),
        DesktopKeyChip("Space", "space")
    ),
    "Function" to (1..12).map { DesktopKeyChip("F$it", "f$it") },
    "System" to listOf(
        DesktopKeyChip("PrtSc", "print"),
        DesktopKeyChip("Menu", "menu"),
        DesktopKeyChip("Caps", "capslock"),
        DesktopKeyChip("Pause", "pause"),
        DesktopKeyChip("Plus", "plus"),
        DesktopKeyChip("Minus", "minus"),
        DesktopKeyChip("Vol+", "volup"),
        DesktopKeyChip("Vol-", "voldown"),
        DesktopKeyChip("Mute", "mute")
    )
)

/** Human-friendly name for one combo token, used to auto-label picker-built combos. */
private fun desktopKeyLabel(token: String): String = when (token) {
    "ctrl" -> "Ctrl"
    "alt" -> "Alt"
    "shift" -> "Shift"
    "super" -> "Super"
    "up" -> "↑"
    "down" -> "↓"
    "left" -> "←"
    "right" -> "→"
    "home" -> "Home"
    "end" -> "End"
    "pageup" -> "PgUp"
    "pagedown" -> "PgDn"
    "tab" -> "Tab"
    "esc" -> "Esc"
    "enter" -> "Enter"
    "backspace" -> "Bksp"
    "delete" -> "Del"
    "insert" -> "Ins"
    "space" -> "Space"
    "print" -> "PrtSc"
    "menu" -> "Menu"
    "capslock" -> "Caps"
    "pause" -> "Pause"
    "plus" -> "Plus"
    "minus" -> "Minus"
    "volup" -> "Vol+"
    "voldown" -> "Vol-"
    "mute" -> "Mute"
    else -> if (token.length > 1 && token[0] == 'f' && token.drop(1).all { it.isDigit() }) {
        token.uppercase()
    } else {
        token.replaceFirstChar { it.uppercase() }
    }
}

/** The fragment the viewer reads: native settings, since the page's localStorage is per origin. */
private fun viewerUrl(
    base: String,
    speed: Float,
    resolution: String,
    reconnect: Boolean,
    keepRailOpen: Boolean,
    keepQuickOpen: Boolean,
    showScrollStrip: Boolean,
    quickKeys: List<QuickKeyItem>
): String {
    val clean = base.substringBefore('#')
    val speedText = String.format(Locale.US, "%.1f", speed.coerceIn(0.5f, 3f))
    val res = resolution.takeIf { it in CloudDesktopPrefs.RESOLUTIONS }
        ?: CloudDesktopPrefs.RESOLUTION_AUTO
    val quick = Uri.encode(CloudDesktopPrefs.encodeQuickKeysParam(quickKeys))
    return "$clean#speed=$speedText&resolution=$res&reconnect=${if (reconnect) 1 else 0}" +
        "&keepRail=${if (keepRailOpen) 1 else 0}&keepQuick=${if (keepQuickOpen) 1 else 0}" +
        "&scrollStrip=${if (showScrollStrip) 1 else 0}&quick=$quick"
}

private fun speedLabel(speed: Float): String =
    String.format(Locale.US, "%.1f×", speed.coerceIn(0.5f, 3f))

private fun resolutionLabel(value: String): String = when (value) {
    CloudDesktopPrefs.RESOLUTION_720 -> "1280×720"
    CloudDesktopPrefs.RESOLUTION_1080 -> "1920×1080"
    CloudDesktopPrefs.RESOLUTION_KEEP -> "Keep session"
    else -> "Auto"
}
