package ai.antigem.data.netcap

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The Network Interceptor's on/off switch for the whole app (Settings → Network Interceptor, off by default).
 *
 * - [on]: the user's switch. Only while it is on can the engine be downloaded or started.
 * - [active]: on AND the engine is on the phone (downloaded, or packed into a debug build). Only then does the feature
 *   show anywhere else: the Network page in the switcher and the page overview, the agents' MCP presets, a working
 *   `/network` MCP, the capture bubble, the "Interceptor" home-screen icon.
 *
 * Turning it off stops a capture and the engine and hides all of that again; the downloaded engine, sessions, rules,
 * scripts and the certificate stay, so turning it on again is instant.
 */
object NetcapFeature {
    private const val TAG = "NetcapFeature"
    private const val PREFS = "netcap_prefs"
    private const val KEY_ON = "feature_on"
    /** Set when the switch is turned on: the page joins the switcher once it is ready (MainActivity does it). */
    private const val KEY_ADD_TO_SWITCHER = "add_to_switcher"
    /** The engine was on the phone at least once (downloaded or bundled). */
    private const val KEY_READY_ONCE = "engine_ready_once"

    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on.asStateFlow()

    private val _active = MutableStateFlow(false)
    val active: StateFlow<Boolean> = _active.asStateFlow()

    @Volatile private var app: Context? = null

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Reads the switch (once per process; cheap after that). */
    fun init(context: Context) {
        if (app != null) return
        val a = context.applicationContext
        app = a
        _on.value = prefs(a).getBoolean(KEY_ON, false)
        refresh(a)
        // a root capture that didn't end cleanly (its watchdog was killed too): remove its rules once
        NetcapRootCapture.cleanupIfStale(a)
    }

    /** Synchronous check for places without a flow (the MCP proxy, intents). */
    fun isActive(context: Context): Boolean {
        init(context)
        return _active.value
    }

    fun isOn(context: Context): Boolean {
        init(context)
        return _on.value
    }

    /**
     * Re-checks whether the engine is on the phone (after a download). Once it was downloaded, the feature stays shown
     * when an app update pins a newer engine: that one downloads by itself at the next start, as before.
     */
    fun refresh(context: Context) {
        val a = context.applicationContext
        val p = prefs(a)
        val installed = NetcapManager.engineInstalled(a)
        if (installed && !p.getBoolean(KEY_READY_ONCE, false)) p.edit().putBoolean(KEY_READY_ONCE, true).apply()
        val ready = _on.value && (installed || p.getBoolean(KEY_READY_ONCE, false))
        _active.value = ready
        if (!ready) InterceptorLauncher.setEnabled(a, false)
        // the Quick Settings tile exists only while the feature is on
        NetcapTileService.setAvailable(a, ready)
    }

    fun setOn(context: Context, value: Boolean) {
        init(context)
        val a = context.applicationContext
        val p = prefs(a).edit().putBoolean(KEY_ON, value)
        if (value) p.putBoolean(KEY_ADD_TO_SWITCHER, true)
        p.apply()
        _on.value = value
        if (!value) {
            NetcapVpnService.stop(a)
            NetcapManager.shutdown()
        }
        refresh(a)
    }

    /** MainActivity: true once after the feature became active from the switch (the page then joins the switcher). */
    fun takeAddToSwitcher(context: Context): Boolean {
        val p = prefs(context)
        if (!_active.value || !p.getBoolean(KEY_ADD_TO_SWITCHER, false)) return false
        p.edit().putBoolean(KEY_ADD_TO_SWITCHER, false).apply()
        return true
    }

    /** For the MCP proxy: an MCP server with no tools while the feature is off (agents that added it see nothing). */
    fun offMcpAnswer(body: String): Triple<Int, String, String>? {
        val req = runCatching { org.json.JSONObject(body) }.getOrNull() ?: return null
        val id = req.opt("id")
        val method = req.optString("method")
        if (id == null || id == org.json.JSONObject.NULL) return Triple(202, "application/json", "")
        val out = org.json.JSONObject().put("jsonrpc", "2.0").put("id", id)
        when (method) {
            "initialize" -> out.put("result", org.json.JSONObject()
                .put("protocolVersion", req.optJSONObject("params")?.optString("protocolVersion")?.takeIf { it.isNotEmpty() } ?: "2025-06-18")
                .put("capabilities", org.json.JSONObject().put("tools", org.json.JSONObject()))
                .put("serverInfo", org.json.JSONObject().put("name", "network_mcp").put("version", "off"))
                .put("instructions", "The Network Interceptor is turned off in Kirino (Settings → Network Interceptor)."))
            "tools/list" -> out.put("result", org.json.JSONObject().put("tools", org.json.JSONArray()))
            "ping" -> out.put("result", org.json.JSONObject())
            else -> out.put("error", org.json.JSONObject().put("code", -32601)
                .put("message", "The Network Interceptor is turned off. The user can turn it on in Kirino: Settings → Network Interceptor."))
        }
        return Triple(200, "application/json", out.toString())
    }
}

/** The separate "Interceptor" icon on the home screen (an activity-alias, off by default, like the terminal's). */
object InterceptorLauncher {
    private const val TAG = "InterceptorLauncher"

    private fun alias(c: Context) = ComponentName(c.packageName, "ai.antigem.InterceptorAlias")

    fun isEnabled(context: Context): Boolean = runCatching {
        context.packageManager.getComponentEnabledSetting(alias(context)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        if (isEnabled(context) == enabled) return
        runCatching {
            context.packageManager.setComponentEnabledSetting(
                alias(context),
                if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
                PackageManager.DONT_KILL_APP
            )
        }.onFailure { Log.w(TAG, "could not change the Interceptor icon: ${it.message}") }
    }
}
