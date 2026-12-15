package ai.antigem.ui.cloud

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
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
