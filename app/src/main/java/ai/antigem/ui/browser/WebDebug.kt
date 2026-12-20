package ai.antigem.ui.browser

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import java.util.concurrent.ConcurrentHashMap

/**
 * WebView debugging (DevTools) only while something of AntiGem uses it. While it is on, the shell user (adb, Wireless
 * debugging, every app allowed in Shizuku) and root can attach to every WebView of the app: chat, Google sign-in, mini
 * apps. Holders: "cdp" (browser_mcp's DevTools sessions), "cdp-endpoint" (the Automation endpoint). It goes off
 * [IDLE_OFF_MS] after the last holder let go, and stays off while a tab shows a sign-in page ([setSignIn]) whatever
 * the holders: Google's checks there must never see an attached debugger.
 */
object WebDebug {
    private const val IDLE_OFF_MS = 15_000L
    private val holders = ConcurrentHashMap.newKeySet<String>()
    private val signInTabs = ConcurrentHashMap.newKeySet<String>()
    private val main = Handler(Looper.getMainLooper())
    private val off = Runnable { if (holders.isEmpty()) apply() }

    /** [who] needs DevTools now: on at once (on the main thread when called from it, else posted first thing). */
    fun hold(who: String) {
        holders.add(who)
        main.removeCallbacks(off)
        apply()
    }

    fun drop(who: String) {
        holders.remove(who)
        if (holders.isEmpty()) {
            main.removeCallbacks(off)
            main.postDelayed(off, IDLE_OFF_MS)
        }
    }

    fun set(who: String, on: Boolean) = if (on) hold(who) else drop(who)

    /** A tab is showing (or left) a sign-in page: no WebView is debuggable while any is, holders or not. */
    fun setSignIn(tabId: String, on: Boolean) {
        val changed = if (on) signInTabs.add(tabId) else signInTabs.remove(tabId)
        if (changed) apply()
    }

    fun forgetSignIn(tabId: String) {
        if (signInTabs.remove(tabId)) apply()
    }

    private fun apply() {
        val want = holders.isNotEmpty() && signInTabs.isEmpty()
        val run = Runnable { runCatching { WebView.setWebContentsDebuggingEnabled(want) } }
        if (Looper.myLooper() == Looper.getMainLooper()) run.run() else main.postAtFrontOfQueue(run)
    }
}
