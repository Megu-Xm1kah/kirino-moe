package ai.antigem.ui.browser.mcp

import android.content.Context
import ai.antigem.data.preferences.SecretAtRest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.security.MessageDigest
import java.security.SecureRandom
import kotlin.concurrent.thread

/**
 * AntiGem's DevTools endpoint for Playwright, Puppeteer and other CDP clients (browser ⋮ menu → Automation endpoint):
 * http://127.0.0.1:9222/<token>/. It is served by the loopback DevTools bridge ([CdpBridge]); this object
 * keeps the user's choice (on or off, remembered across restarts) and the token every client must send (any app on
 * the phone can reach a loopback port). The token is also accepted as `Authorization: Bearer <token>`, for clients
 * that do not put it in the URL; it is kept encrypted at rest ([SecretAtRest]).
 *
 * Cost while on and unused: one thread waiting for connections. The WebView's DevTools, which also lets adb and the
 * shell user inspect the app's WebViews, is switched on only while a client is connected.
 */
object CdpEndpoint {
    const val HOLDER = "cdp"
    private const val PREFS = "browser_cdp_endpoint"
    private const val KEY_ON = "enabled"
    private const val KEY_TOKEN = "token"

    data class State(val enabled: Boolean = false, val token: String = "")

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile private var loaded = false
    @Volatile private var restored = false

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Synchronized
    fun load(context: Context) {
        if (loaded) return
        val prefs = prefs(context)
        var token = SecretAtRest.read(prefs, KEY_TOKEN)
        if (!TOKEN.matches(token)) {
            token = newTokenValue()
            prefs.edit().putString(KEY_TOKEN, SecretAtRest.encrypt(token)).apply()
        }
        _state.value = State(prefs.getBoolean(KEY_ON, false), token)
        loaded = true
    }

    /** At app start: listens again when the user left the endpoint on. Cheap and idempotent (the app calls it more than once). */
    fun restore(context: Context) {
        if (restored) return
        restored = true
        val app = context.applicationContext
        thread(name = "cdp-endpoint-restore", isDaemon = true) {
            load(app)
            if (_state.value.enabled && !CdpBridge.isHeldBy(HOLDER)) CdpBridge.open(app, HOLDER)
        }
    }

    /** Turns the endpoint on or off (and remembers it). Off also ends every connected client. */
    fun setEnabled(context: Context, on: Boolean) {
        val app = context.applicationContext
        load(app)
        prefs(app).edit().putBoolean(KEY_ON, on).apply()
        _state.update { it.copy(enabled = on) }
        thread(name = "cdp-endpoint-switch", isDaemon = true) {
            if (on) CdpBridge.open(app, HOLDER) else CdpBridge.close(HOLDER)
        }
    }

    /** A new token: clients that used the old one are disconnected and must copy the endpoint again. */
    fun newToken(context: Context) {
        val app = context.applicationContext
        load(app)
        val token = newTokenValue()
        prefs(app).edit().putString(KEY_TOKEN, SecretAtRest.encrypt(token)).apply()
        _state.update { it.copy(token = token) }
        thread(name = "cdp-endpoint-token", isDaemon = true) { CdpBridge.closeTokenClients() }
    }

    /** Whether a client's token is the current one (constant-time compare); never true while the endpoint is off. */
    fun tokenMatches(candidate: String?): Boolean {
        val st = _state.value
        if (!st.enabled || candidate == null || st.token.isEmpty()) return false
        return MessageDigest.isEqual(candidate.toByteArray(Charsets.UTF_8), st.token.toByteArray(Charsets.UTF_8))
    }

    /** For Playwright's connectOverCDP (and any client that reads /json/version). */
    fun httpUrl(port: Int, token: String = _state.value.token) = "http://127.0.0.1:$port/$token/"

    /** For puppeteer.connect({ browserWSEndpoint }) and plain WebSocket clients. */
    fun wsUrl(port: Int, token: String = _state.value.token) = "ws://127.0.0.1:$port/$token/devtools/browser"

    val TOKEN = Regex("[0-9a-f]{32}")

    private fun newTokenValue(): String {
        val bytes = ByteArray(16).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
}
