package ai.antigem.ui.cloud

import android.os.Build
import android.view.View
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
import ai.antigem.ui.drawer.FocusAlertDialog as AlertDialog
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
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import ai.antigem.data.box.BoxRegistry
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Setup/hub screen (provider tabs, status cards, settings, Quick Keys) and its Kirino UI helpers. */


@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SetupScreen(
    initialTab: Int = -1,
    tabRequestNonce: Int = 0,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val localView = LocalView.current
    // The boxes this app can talk to; the active one is what every card below works on.
    val boxRegistry = remember { BoxRegistry.of(context) }
    val boxes by boxRegistry.boxes.collectAsState()
    val activeBoxId by boxRegistry.activeId.collectAsState()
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
    var resCustomMode by remember {
        mutableStateOf(resolution !in CloudDesktopPrefs.RESOLUTION_PRESETS)
    }
    val parsedInitialRes = CloudDesktopPrefs.parseResolution(resolution) ?: (1600 to 900)
    var resCustomWidth by remember { mutableStateOf(parsedInitialRes.first.toString()) }
    var resCustomHeight by remember { mutableStateOf(parsedInitialRes.second.toString()) }
    var showColabAdvanced by remember { mutableStateOf(false) }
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

    // Switches the active box; the machine, key and status below all follow it.
    fun selectBox(id: String) {
        if (id == activeBoxId) return
        // Keep the machine name edited on the box being left.
        if (machine != CloudDesktopPrefs.machine(context)) CloudDesktopPrefs.setMachine(context, machine)
        boxRegistry.setActive(id)
        machine = CloudDesktopPrefs.machine(context)
        key = ""
        keyVisible = false
        revealedSaved = false
        hasKey = CloudDesktopPrefs.hasKey(context)
        setupError = null
        serverStatus = null
        // Drop any in-flight status fetch (and its loading state): a keyless box starts no
        // new fetch, so it would otherwise stay on "Checking…" forever.
        statusRequestId++
        statusLoading = false
        if (hasKey && machine.isNotBlank()) refreshServerStatus()
    }

    fun saveColabPrefs(): Boolean {
        // Shared viewer prefs ride along so Colab Connect/Boot matches the InstaBox panel state.
        CloudDesktopPrefs.setSpeed(context, speed)
        CloudDesktopPrefs.setResolution(context, resolution)
        CloudDesktopPrefs.setReconnect(context, reconnect)
        CloudDesktopPrefs.setColabSession(context, colabSessionName.trim())
        CloudDesktopPrefs.setColabGpu(context, colabGpu)
        CloudDesktopPrefs.setColabHighMem(context, colabHighMem)
        CloudDesktopPrefs.setColabPort(context, CloudDesktopPrefs.DEFAULT_COLAB_PORT)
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
                resolution = CloudDesktopPrefs.resolution(context)
                resCustomMode = resolution !in CloudDesktopPrefs.RESOLUTION_PRESETS
                CloudDesktopPrefs.parseResolution(resolution)?.let { (w, h) ->
                    resCustomWidth = w.toString()
                    resCustomHeight = h.toString()
                }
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
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showColabAdvanced = !showColabAdvanced }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Advanced", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                        Text(
                            "Session: $colabSessionName",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
                        )
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            if (showColabAdvanced) Icons.Outlined.KeyboardArrowUp
                            else Icons.Outlined.KeyboardArrowDown,
                            if (showColabAdvanced) "Collapse advanced" else "Expand advanced",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (showColabAdvanced) {
                    Spacer(Modifier.height(8.dp))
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
                    Spacer(Modifier.height(12.dp))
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
                }
            }
            Spacer(Modifier.height(14.dp))
        } else {
        // Box selector: every machine the app knows; the active one drives the card below.
        var showAddBoxDialog by remember { mutableStateOf(false) }
        if (boxes.isNotEmpty()) {
            Text("Machines", style = MaterialTheme.typography.titleSmall)
            Spacer(Modifier.height(6.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                boxes.forEach { box ->
                    FilterChip(
                        selected = box.id == activeBoxId,
                        onClick = { selectBox(box.id) },
                        label = { Text(box.name) }
                    )
                }
                FilterChip(
                    selected = false,
                    onClick = { showAddBoxDialog = true },
                    label = { Text("+ Add") }
                )
            }
            Spacer(Modifier.height(14.dp))
        }
        if (showAddBoxDialog) {
            var newName by remember { mutableStateOf("") }
            var newKey by remember { mutableStateOf("") }
            AlertDialog(
                onDismissRequest = { showAddBoxDialog = false },
                title = { Text("Add InstaBox machine") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = newName,
                            onValueChange = { newName = it },
                            label = { Text("Machine name") },
                            placeholder = { Text("windy-canyon-0745") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = newKey,
                            onValueChange = { newKey = it },
                            label = { Text("InstaBox API key") },
                            placeholder = { Text("ibk_...") },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                },
                confirmButton = {
                    TextButton(
                        enabled = newName.trim().isNotEmpty(),
                        onClick = {
                            val trimmedName = newName.trim()
                            val slug = trimmedName.lowercase().replace(Regex("[^a-z0-9_-]"), "-").trim('-').ifBlank { "box-${System.currentTimeMillis()}" }
                            boxRegistry.upsert(
                                ai.antigem.data.box.Box(
                                    id = slug,
                                    name = trimmedName,
                                    instaboxMachine = trimmedName,
                                    dshUrl = "",
                                    dshToken = ""
                                )
                            )
                            val trimmedKey = newKey.trim()
                            if (trimmedKey.isNotEmpty()) boxRegistry.saveInstaBoxKey(slug, trimmedKey)
                            selectBox(slug)
                            showAddBoxDialog = false
                        }
                    ) { Text("Add") }
                },
                dismissButton = {
                    TextButton(onClick = { showAddBoxDialog = false }) { Text("Cancel") }
                }
            )
        }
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
        Spacer(Modifier.height(6.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            CloudDesktopPrefs.RESOLUTION_PRESETS.forEach { preset ->
                FilterChip(
                    selected = !resCustomMode && resolution == preset,
                    onClick = {
                        resCustomMode = false
                        resolution = preset
                        CloudDesktopPrefs.parseResolution(preset)?.let { (w, h) ->
                            resCustomWidth = w.toString()
                            resCustomHeight = h.toString()
                        }
                        CloudDesktopPrefs.setResolution(context, preset)
                    },
                    label = { Text(preset.replace("x", "\u00d7")) }
                )
            }
            FilterChip(
                selected = resCustomMode,
                onClick = { resCustomMode = true },
                label = { Text("Custom") }
            )
        }
        if (resCustomMode) {
            Spacer(Modifier.height(8.dp))
            val customW = resCustomWidth.toIntOrNull()
            val customH = resCustomHeight.toIntOrNull()
            val widthInvalid = customW == null || customW !in 640..3840
            val heightInvalid = customH == null || customH !in 480..2160
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = resCustomWidth,
                    onValueChange = { v ->
                        resCustomWidth = v.filter { it.isDigit() }
                        val w = resCustomWidth.toIntOrNull()
                        val h = resCustomHeight.toIntOrNull()
                        if (w != null && h != null && w in 640..3840 && h in 480..2160) {
                            resolution = "${w}x${h}"
                            CloudDesktopPrefs.setResolution(context, resolution)
                        }
                    },
                    label = { Text("Width") },
                    singleLine = true,
                    isError = widthInvalid,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.weight(1f)
                )
                OutlinedTextField(
                    value = resCustomHeight,
                    onValueChange = { v ->
                        resCustomHeight = v.filter { it.isDigit() }
                        val w = resCustomWidth.toIntOrNull()
                        val h = resCustomHeight.toIntOrNull()
                        if (w != null && h != null && w in 640..3840 && h in 480..2160) {
                            resolution = "${w}x${h}"
                            CloudDesktopPrefs.setResolution(context, resolution)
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
            Switch(checked = reconnect, onCheckedChange = {
                reconnect = it
                CloudDesktopPrefs.setReconnect(context, it)
            })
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
        var showQuickKeyAdder by remember { mutableStateOf(false) }
        TextButton(onClick = { showQuickKeyAdder = !showQuickKeyAdder }) {
            Text(if (showQuickKeyAdder) "Hide quick key editor" else "+ Add quick key")
            Spacer(Modifier.width(6.dp))
            Icon(
                if (showQuickKeyAdder) Icons.Outlined.KeyboardArrowUp
                else Icons.Outlined.KeyboardArrowDown,
                null,
                Modifier.size(18.dp)
            )
        }
        if (showQuickKeyAdder) {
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
        }

        if (tab == 1) {
            Spacer(Modifier.height(14.dp))
            val diag = colabStatus?.diagnostics
            val activeSession = colabStatus?.session
            val diagMuted = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f)
            var showColabDiag by remember { mutableStateOf(false) }
            val tunnelPillText = when {
                diag?.tunnelFileExists == true && diag.tunnelMatchesSession -> "Ready"
                colabBooting -> "Pending"
                activeSession != null -> "Tunnel missing"
                else -> "Idle"
            }
            val tunnelPillColor = when {
                diag?.tunnelFileExists == true && diag.tunnelMatchesSession -> StatusGreen
                colabBooting -> StatusAmber
                activeSession != null -> StatusRed
                else -> diagMuted
            }
            KirinoCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .clickable { showColabDiag = !showColabDiag }
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(Icons.Outlined.Info, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
                        Spacer(Modifier.width(10.dp))
                        Text(
                            "Colab Files & Info",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        StatusPill(tunnelPillText, tunnelPillColor)
                        Spacer(Modifier.width(8.dp))
                        Icon(
                            if (showColabDiag) Icons.Outlined.KeyboardArrowUp
                            else Icons.Outlined.KeyboardArrowDown,
                            if (showColabDiag) "Collapse diagnostics" else "Expand diagnostics",
                            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f),
                            modifier = Modifier.size(18.dp)
                        )
                    }
                    if (showColabDiag) {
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

private fun speedLabel(speed: Float): String =
    String.format(Locale.US, "%.1f×", speed.coerceIn(0.5f, 3f))
