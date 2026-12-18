package ai.antigem.ui.cloud

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import android.view.autofill.AutofillManager
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import ai.antigem.data.box.BoxRegistry
import ai.antigem.theme.GeminiTheme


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
        const val EXTRA_BOX_ID = "cloud.box"
        const val TAB_INSTABOX = 0
        const val TAB_COLAB = 1

        /** The Cloud Desktop setup window (the launcher and app tools open it). */
        fun intent(context: Context): Intent =
            Intent(context, CloudDesktopActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

        /**
         * Opens setup on [tab] ([TAB_INSTABOX] or [TAB_COLAB]), bringing its window forward.
         * [boxId] selects the box setup shows (a viewer link passes its own); null keeps the active one.
         */
        fun openSetup(context: Context, tab: Int, boxId: String? = null) {
            val launch = intent(context)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra(EXTRA_TAB, tab)
            if (!boxId.isNullOrBlank()) launch.putExtra(EXTRA_BOX_ID, boxId.trim())
            context.startActivity(launch)
        }
    }

    private fun Intent.tabExtra(): Int = getIntExtra(EXTRA_TAB, -1)

    /** Tab requested by the launching intent (viewer Disconnect/Setup links); -1 = none. */
    private var requestedTab by mutableStateOf(-1)
    private var requestedTabNonce by mutableStateOf(0)

    /** Makes [intent]'s box (if it carries one) the active box; nothing about the registry is cached. */
    private fun adoptRequestedBox(intent: Intent) {
        val requested = intent.getStringExtra(EXTRA_BOX_ID)?.trim()?.takeIf { it.isNotEmpty() } ?: return
        BoxRegistry.of(this).setActive(requested)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // This window is always the portrait setup/hub; the desktop itself lives in
        // CloudDesktopViewerActivity, a separate landscape Recents window (one per box)
        // that shares the InstaBox session holders in this process.
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            // never over the lock screen, even if the manifest asked for it
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        }
        // Autofill apps (password managers, the system's autofill service) never see the key field.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        requestedTab = intent.tabExtra()
        if (requestedTab in TAB_INSTABOX..TAB_COLAB) requestedTabNonce++
        adoptRequestedBox(intent)
        CloudDesktopSessionManager.bind(this)
        setContent {
            GeminiTheme(darkTheme = true) {
                // The registry is the live source (never a cached list): setup follows its active box.
                val activeBoxId by BoxRegistry.of(this@CloudDesktopActivity)
                    .activeId.collectAsState()
                BackHandler { finish() }
                // A box switch (the selector or a viewer link) rebuilds setup so every field reads
                // the new box; rememberSaveable state must not survive it.
                key(activeBoxId) {
                    SetupScreen(
                        initialTab = requestedTab,
                        tabRequestNonce = requestedTabNonce,
                        onClose = { finish() }
                    )
                }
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
        adoptRequestedBox(intent)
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
        const val EXTRA_BOX_ID = "cloud.box"

        /**
         * Opens [boxId]'s desktop (the active box's when null) in its own Recents task. The
         * manifest's document launch mode keeps one task per box, keyed by the data URI on
         * older Androids and by the identifier on Android 10+.
         */
        fun intent(context: Context, boxId: String? = null): Intent {
            val id = boxId?.trim()?.takeIf { it.isNotEmpty() }
                ?: BoxRegistry.of(context).activeId.value
            return Intent(context, CloudDesktopViewerActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                putExtra(EXTRA_BOX_ID, id)
                data = Uri.parse("antigem-box://clouddesktop/${Uri.encode(id)}")
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) setIdentifier(id)
            }
        }
    }

    /** The box this window shows; the launching intent's, else the active one. */
    private val boxId: String by lazy {
        getIntent().getStringExtra(EXTRA_BOX_ID)?.trim()?.takeIf { it.isNotEmpty() }
            ?: BoxRegistry.of(this).activeId.value
    }

    /** This box's session for its current machine; replaced when the box points at another machine. */
    private var session by mutableStateOf<CloudDesktopSessionHolder?>(null)

    private val finishViewer: () -> Unit = { finishAndRemoveTask() }

    /** The holder for the box's current machine, re-registering this window when it changed. */
    private fun resolveSession(): CloudDesktopSessionHolder {
        val next = CloudDesktopSessions.holder(this, boxId)
        val current = session
        if (current !== next) {
            current?.unregisterViewer(finishViewer)
            next.registerViewer(finishViewer)
            session = next
        }
        return next
    }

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

        // Autofill apps never see the remote desktop.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        resolveSession()
        val boxName = BoxRegistry.of(this).boxes.value.firstOrNull { it.id == boxId }?.name ?: boxId
        setContent {
            GeminiTheme(darkTheme = true) {
                val active = session
                if (active != null) {
                    // WebView debugging is process-wide: re-assert it off when a page loads too,
                    // not only on resume (WebDebug may enable it for the browser in between).
                    val baseUrl = active.baseUrl
                    LaunchedEffect(baseUrl) {
                        if (baseUrl != null) WebView.setWebContentsDebuggingEnabled(false)
                    }
                    BackHandler { openSetup() }
                    ViewerScreen(
                        session = active,
                        connectingLabel = "InstaBox ($boxName)",
                        onOpenSetup = { openSetup() },
                        onDisconnect = {
                            active.stop()
                            CloudDesktopActivity.openSetup(
                                this@CloudDesktopViewerActivity, CloudDesktopActivity.TAB_INSTABOX, boxId
                            )
                            finishAndRemoveTask()
                        }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
    }

    private fun openSetup() {
        CloudDesktopActivity.openSetup(this, CloudDesktopActivity.TAB_INSTABOX, boxId)
    }

    override fun onResume() {
        super.onResume()
        // Re-asserted every resume (WebDebug can turn process-wide debugging back on); the
        // remote desktop must never be inspectable. WebDebug is never touched here.
        // Accepted tradeoff: the debugging flag is process-wide. While browser DevTools
        // automation holds it on, this WebView is inspectable too (WebDebug already exposes
        // every app WebView, chat and sign-in included); a desktop session can also turn it
        // off for the browser. The desktop itself never enables it.
        WebView.setWebContentsDebuggingEnabled(false)
        // The box may now point at another machine: follow it instead of the old connected session.
        resolveSession().start(this)
    }

    override fun onDestroy() {
        session?.unregisterViewer(finishViewer)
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
 * viewer, sharing the app process but not its session. Leaving it (Back, or the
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

        // Autofill apps never see the remote desktop.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(AutofillManager::class.java)?.cancel()
            window.decorView.importantForAutofill =
                View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        }

        ColabDesktopSessionManager.registerViewer(finishViewer)
        setContent {
            GeminiTheme(darkTheme = true) {
                // WebView debugging is process-wide: re-assert it off when a page loads too,
                // not only on resume (WebDebug may enable it for the browser in between).
                val baseUrl = ColabDesktopSessionManager.baseUrl
                LaunchedEffect(baseUrl) {
                    if (baseUrl != null) WebView.setWebContentsDebuggingEnabled(false)
                }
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
        // Re-asserted every resume (WebDebug can turn process-wide debugging back on); the
        // remote desktop must never be inspectable. WebDebug is never touched here.
        // Accepted tradeoff: the debugging flag is process-wide. While browser DevTools
        // automation holds it on, this WebView is inspectable too (WebDebug already exposes
        // every app WebView, chat and sign-in included); a desktop session can also turn it
        // off for the browser. The desktop itself never enables it.
        WebView.setWebContentsDebuggingEnabled(false)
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
