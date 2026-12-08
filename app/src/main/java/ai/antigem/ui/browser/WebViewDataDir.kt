package ai.antigem.ui.browser

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.webkit.WebView
import android.widget.Toast
import ai.antigem.i18n.L
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/**
 * Picks the folder WebView keeps its data in (cookies, sign-ins, site storage) for this process before anything can
 * start WebView, so WebView never fails with "Using WebView from more than one process at once with the same data
 * directory is not supported ... lock owner ai.antigem (pid …) is a zombie".
 *
 * WebView locks `app_webview/webview_data.lock` while a process uses the folder. When Android kills AntiGem and starts
 * it again, the old process can still hold that lock: it is being shut down, but one of its threads is stuck in the
 * kernel, and (Chromium's own notes) such a process often stays until the phone restarts. WebView then waits 1.5 s,
 * throws, keeps that error and throws it again on every later WebView use (chat pages, Browser, mini apps, plugins,
 * browser_mcp, REA, sign-in pages), so catching it at any one call doesn't help. Android 9+ only: older versions just
 * log it, and they can't pick another folder either.
 *
 * Main process: the normal folder when its lock is free (waiting up to [WAIT_MS] for an old copy that is still
 * closing), else the first free spare folder (`app_webview_spare1` …) for as long as the old copy holds the normal one,
 * normally until the phone restarts. The normal folder isn't touched meanwhile, so nothing in it is lost. Ignoring the
 * stuck lock isn't safe: WebView's databases in the folder have locks of their own, which the stuck process still
 * holds (WebView can hang or crash on them later). Every other process (today only the crash screen) gets a folder of
 * its own, so it can never hold the main process's lock.
 *
 * [choose] runs in Application.attachBaseContext: nothing of the app runs before it. Later is too late in two ways:
 * the folder can't change once WebView started, and opening and closing the lock file after WebView took it would
 * drop WebView's lock (Linux drops all of a process's locks on a file when it closes any handle to that file).
 */
object WebViewDataDir {
    private const val TAG = "WebViewDataDir"
    private const val LOCK_FILE = "webview_data.lock"

    /** How long to wait for an old copy that is still closing (WebView itself then waits 1.5 s more). */
    private const val WAIT_MS = 1_500L
    private const val POLL_MS = 50L

    /** Spare folders tried in order; a free one is always found long before (each needs its own stuck old process). */
    private const val MAX_SPARES = 100

    /** The folder WebView uses in this process: `app_webview` or `app_webview_<suffix>` (shown in crash reports). */
    @Volatile
    var folder: String = "app_webview"
        private set

    @Volatile
    private var noticePending = false

    /** Call first thing in Application.attachBaseContext (in every process). Never throws. */
    fun choose(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        try {
            val process = Application.getProcessName()
            if (process != context.packageName) {
                use(process.substringAfterLast(':').replace(Regex("[^A-Za-z0-9_]"), "_").ifEmpty { "other" })
                return
            }
            val dataDir = File(context.applicationInfo.dataDir)
            if (isFree(File(dataDir, "app_webview/$LOCK_FILE"), WAIT_MS)) return
            val spare = (1..MAX_SPARES).asSequence().map { "spare$it" }
                .firstOrNull { isFree(File(dataDir, "app_webview_$it/$LOCK_FILE"), 0) }
            if (spare == null) {
                Log.e(TAG, "app_webview and every spare folder are locked")
                return
            }
            Log.w(TAG, "app_webview is locked by an old Kirino process that is stuck closing: using app_webview_$spare")
            use(spare)
            noticePending = true
        } catch (t: Throwable) {
            Log.e(TAG, "could not check the WebView folder", t)
        }
    }

    /** Once, when the app's screen opens: web data is in a spare folder until the stuck old copy is gone. */
    fun noticeIfSpare(context: Context) {
        if (!noticePending) return
        noticePending = false
        runCatching {
            Toast.makeText(context.applicationContext, L.browser.webViewDataDir.spareFolderInUse, Toast.LENGTH_LONG).show()
        }
    }

    private fun use(suffix: String) {
        WebView.setDataDirectorySuffix(suffix)
        folder = "app_webview_$suffix"
    }

    /**
     * True when no other process holds the WebView lock [lock] (waiting up to [waitMs] for it to be let go). Taking and
     * letting go of it here is safe only because WebView hasn't started in this process yet. A lock file that can't be
     * opened counts as taken (WebView would fail on it too).
     */
    private fun isFree(lock: File, waitMs: Long): Boolean {
        if (!lock.exists()) return true
        return try {
            RandomAccessFile(lock, "rw").use { file ->
                val until = SystemClock.uptimeMillis() + waitMs
                var free = false
                while (!free) {
                    // older Android versions throw IOException instead of returning null when another process holds it
                    val got = try {
                        file.channel.tryLock()
                    } catch (_: IOException) {
                        null
                    }
                    if (got != null) {
                        got.release()
                        free = true
                    } else if (SystemClock.uptimeMillis() >= until) {
                        break
                    } else {
                        SystemClock.sleep(POLL_MS)
                    }
                }
                free
            }
        } catch (t: Throwable) {
            Log.w(TAG, "could not check $lock", t)
            false
        }
    }
}
