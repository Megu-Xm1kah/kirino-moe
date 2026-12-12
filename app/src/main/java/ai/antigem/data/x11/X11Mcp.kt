package ai.antigem.data.x11

import android.content.Context
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * x11_mcp: the XFCE/LXQt desktop on Termux:X11. It reads and controls the desktop through
 * [X11DesktopManager], launches Chromium with a DevTools port or any other desktop program on display :0,
 * applies Termux:X11 display preferences, and holds the AI lock overlay ([X11AiLockOverlay]).
 *
 * Served by AndroidLocalBridgeServer at /x11, included in the aggregated Kirino Ultra Max endpoint, and never
 * reachable from a mini app.
 */
object X11Mcp {

    const val INSTRUCTIONS = "The X11 desktop (XFCE or LXQt on Termux:X11, display :0). x11_status reads it; " +
        "x11_start/x11_stop/x11_restart control it; x11_open_display brings Termux:X11 to the front; " +
        "x11_launch_chrome starts Chromium (optionally with a CDP port) or Firefox; x11_launch_app runs any desktop " +
        "program on display :0; x11_prefs applies Termux:X11 display preferences; x11_lock shows the AI-control " +
        "overlay (a glowing border and a 'Take control' pill) while you work, and x11_unlock releases it."

    private const val LOG_TAIL = 20
    private const val CDP_TIMEOUT_MS = 1_000L
    private const val CDP_WAIT_MS = 6_000L

    private val http by lazy {
        OkHttpClient.Builder()
            .connectTimeout(CDP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(CDP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
    }

    private fun prop(type: String, description: String, enum: List<String>? = null) = JSONObject().apply {
        put("type", type); put("description", description)
        enum?.let { put("enum", JSONArray(it)) }
    }

    private fun tool(
        name: String, description: String, readOnly: Boolean, required: List<String> = emptyList(),
        vararg props: Pair<String, JSONObject>
    ) = JSONObject().apply {
        put("name", name)
        put("description", description)
        put("inputSchema", JSONObject().apply {
            put("type", "object")
            put("properties", JSONObject().apply { props.forEach { (k, v) -> put(k, v) } })
            if (required.isNotEmpty()) put("required", JSONArray(required))
            put("additionalProperties", false)
        })
        put("annotations", JSONObject().put("readOnlyHint", readOnly))
    }

    fun tools(): JSONArray = ai.antigem.data.remote.KirinoMcpAccess.annotate(JSONArray().apply {
        put(tool("x11_status",
            "The X11 desktop now: running, runtime (chroot or termux), desktop, installed desktops, browser, " +
                "installed browsers, Termux:X11 installed, Chromium's CDP on :9222 ready, display, AI lock and " +
                "overlay state, the last message and the end of the log.",
            true))
        put(tool("x11_start",
            "Starts the X11 desktop (XFCE by default) and opens Termux:X11 when it is up. Returns the status and, " +
                "on failure, the message and the end of the X server's log.",
            false, emptyList(),
            "desktop" to prop("string", "Which desktop to start.", listOf("xfce", "lxqt")),
            "open_display" to prop("boolean", "Also bring Termux:X11 to the front (it opens on a successful start anyway)."),
            "timeout_seconds" to prop("number", "How long to wait for the start (default 45, at most 180).")))
        put(tool("x11_stop",
            "Stops the X11 desktop, releases the AI lock overlay, and waits until it has stopped.",
            false))
        put(tool("x11_restart",
            "Stops the X11 desktop, then starts it again.",
            false, emptyList(),
            "desktop" to prop("string", "Which desktop to start.", listOf("xfce", "lxqt")),
            "open_display" to prop("boolean", "Bring Termux:X11 to the front after the restart."),
            "timeout_seconds" to prop("number", "How long to wait for the start (default 45, at most 180).")))
        put(tool("x11_open_display",
            "Brings Termux:X11 (the X11 display) to the foreground.",
            false))
        put(tool("x11_launch_chrome",
            "Launches Chromium (or Firefox) on display :0 in the active runtime. For Chromium it can open a CDP " +
                "port (9222 by default) and waits briefly until it answers.",
            false, emptyList(),
            "browser" to prop("string", "Which browser (default: the one chosen in Settings → X11 Desktop).", listOf("chromium", "firefox")),
            "url" to prop("string", "The page to open (shell-escaped)."),
            "cdp_port" to prop("number", "Chromium's remote debugging port (default 9222; 0 turns it off)."),
            "fullscreen" to prop("boolean", "Start fullscreen."),
            "maximized" to prop("boolean", "Start maximized (default true, unless fullscreen)."),
            "auto_start" to prop("boolean", "Start X11 first when it is not running (default true)."),
            "open_display" to prop("boolean", "Bring Termux:X11 to the front first.")))
        put(tool("x11_launch_app",
            "Runs a program on the X11 desktop (display :0), detached, in the active runtime (the Ubuntu chroot as " +
                "its user, or the terminal). program and every arg are passed as separate, shell-quoted words.",
            false, emptyList(),
            "program" to prop("string", "The executable to run (a name or a path), e.g. xfce4-terminal."),
            "args" to JSONObject().apply {
                put("type", "array")
                put("description", "Its arguments, each one passed as a single word.")
                put("items", JSONObject().put("type", "string"))
            },
            "command" to prop("string", "Backwards-compatible alias for program: one program name only, never a shell command line."),
            "auto_start" to prop("boolean", "Start X11 first when it is not running (default false)."),
            "open_display" to prop("boolean", "Bring Termux:X11 to the front first.")))
        put(tool("x11_prefs",
            "Applies Termux:X11 display preferences: fullscreen, hide cutout, the additional keyboard, resolution " +
                "mode and scale, touch mode, keep screen on and clipboard.",
            false, emptyList(),
            "fullscreen" to prop("boolean", "Fullscreen."),
            "hide_cutout" to prop("boolean", "Hide the display cutout."),
            "show_additional_kbd" to prop("boolean", "Show the additional keyboard."),
            "display_resolution_mode" to prop("string", "Resolution mode.", listOf("native", "scaled", "exact")),
            "display_scale" to prop("number", "Scale percent for scaled/exact (clamped 50..300)."),
            "touch_mode" to prop("string", "Touch mode.", listOf("trackpad", "direct", "simulatedTouchpad")),
            "keep_screen_on" to prop("boolean", "Keep the screen on."),
            "clipboard_enable" to prop("boolean", "Enable clipboard sharing.")))
        put(tool("x11_lock",
            "Shows the AI lock over the X11 desktop: a glowing border and a pill with the label and a 'Take " +
                "control' button (the user can always take the screen back), and blocks touches outside the pill " +
                "unless block_touches is false. Without the overlay permission the lock is still tracked but not drawn.",
            false, emptyList(),
            "label" to prop("string", "The pill's text (default \"AI controlling X11\")."),
            "block_touches" to prop("boolean", "Keep the user's touches out while the agent works (default true)."),
            "open_display" to prop("boolean", "Bring Termux:X11 to the front first.")))
        put(tool("x11_unlock",
            "Releases the AI lock overlay from the X11 desktop.",
            false))
    })

    suspend fun call(context: Context, name: String, args: JSONObject): JSONObject {
        X11DesktopManager.init(context)
        return when (name) {
            "x11_status" -> json(status())
            "x11_start" -> start(context, args)
            "x11_stop" -> stop(context)
            "x11_restart" -> restart(context, args)
            "x11_open_display" -> openDisplay(context)
            "x11_launch_chrome" -> launchChrome(context, args)
            "x11_launch_app" -> launchApp(context, args)
            "x11_prefs" -> prefs(context, args)
            "x11_lock" -> lock(context, args)
            "x11_unlock" -> unlock()
            else -> error("Unknown x11 tool \"$name\".")
        }
    }

    // ------------------------------------------------------------------ status

    private fun baseStatus(): JSONObject {
        val s = X11DesktopManager.state.value
        val lock = X11AiLockOverlay.state.value
        return JSONObject().apply {
            put("running", s.running)
            put("runtime", if (s.chroot) "chroot" else "termux")
            put("desktop", s.desktop.name.lowercase())
            put("installed_desktops", JSONArray(s.installedDesktops.map { it.name.lowercase() }))
            put("browser", s.browser.name.lowercase())
            put("installed_browsers", JSONArray(s.installedBrowsers.map { it.name.lowercase() }))
            put("app_installed", s.app != null)
            put("display", X11DesktopManager.DISPLAY)
            put("ai_locked", lock.locked)
            put("overlay_visible", X11AiLockOverlay.overlayVisible)
            s.message?.takeIf { it.isNotBlank() }?.let { put("last_message", it) }
            put("log_tail", JSONArray(s.log.takeLast(LOG_TAIL)))
        }
    }

    private suspend fun status(): JSONObject {
        X11DesktopManager.refreshNow()
        val cdpReady = cdpVersion(9222) != null
        return baseStatus().apply { put("cdp_9222_ready", cdpReady) }
    }

    // ------------------------------------------------------------------ start / stop

    private fun applyDesktop(args: JSONObject): String? {
        val name = args.optString("desktop").trim()
        if (name.isBlank()) return null
        val desktop = X11DesktopManager.Desktop.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return "desktop must be xfce or lxqt"
        X11DesktopManager.setDesktop(desktop)
        return null
    }

    /** Waits until the manager's start settles: its task is done and it runs (or left a message). */
    private suspend fun awaitTask(timeoutSeconds: Int): Boolean {
        val until = System.currentTimeMillis() + timeoutSeconds * 1000L
        val began = System.currentTimeMillis()
        while (System.currentTimeMillis() < until) {
            val s = X11DesktopManager.state.value
            // after 2 s without a task, there is nothing to wait for anymore
            if (s.task == null && (s.running || s.message != null || System.currentTimeMillis() - began > 2_000)) return true
            delay(200)
        }
        return X11DesktopManager.state.value.task == null
    }

    private suspend fun awaitStopped(timeoutMs: Long): Boolean {
        val until = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < until) {
            if (!X11DesktopManager.state.value.running) return true
            delay(250)
        }
        return !X11DesktopManager.state.value.running
    }

    private suspend fun start(context: Context, args: JSONObject): JSONObject {
        applyDesktop(args)?.let { return error(it) }
        X11DesktopManager.refreshNow()
        val timeout = args.optInt("timeout_seconds", 45).coerceIn(5, 180)
        val already = X11DesktopManager.state.value.running
        if (!already) {
            if (X11DesktopManager.state.value.task == null) X11DesktopManager.clearMessage()
            X11DesktopManager.start(context)
        }
        val settled = awaitTask(timeout)
        if (settled && X11DesktopManager.state.value.running && args.optBoolean("open_display", false)) {
            openDisplay(context)
        }
        val s = X11DesktopManager.state.value
        val status = baseStatus().apply {
            put("ok", settled && s.running)
            put("already_running", already)
            put("started", !already && s.running)
            if (!settled) put("timed_out", true)
            s.message?.takeIf { it.isNotBlank() }?.let { put("message", it) }
        }
        return if (settled && s.running) json(status) else error(status.toString(2))
    }

    private suspend fun stop(context: Context): JSONObject {
        X11AiLockOverlay.unlock()
        X11DesktopManager.stop(context)
        awaitStopped(25_000L)
        X11DesktopManager.refreshNow()
        val stopped = !X11DesktopManager.state.value.running
        val status = baseStatus().apply { put("stopped", stopped) }
        return if (stopped) json(status) else error(status.toString(2))
    }

    private suspend fun restart(context: Context, args: JSONObject): JSONObject {
        stop(context)
        return start(context, args)
    }

    private suspend fun openDisplay(context: Context): JSONObject {
        if (context.packageManager.getLaunchIntentForPackage(X11DesktopManager.X11_PACKAGE) == null) {
            return error("Termux:X11 is not installed.")
        }
        withContext(Dispatchers.Main) { X11DesktopManager.open(context) }
        return json(JSONObject().put("opened", true))
    }

    // ------------------------------------------------------------------ apps

    /** Null when the desktop runs; otherwise the failure result (or an error when auto_start is off). */
    private suspend fun ensureRunning(context: Context, autoStart: Boolean, timeoutSeconds: Int = 60): JSONObject? {
        X11DesktopManager.refreshNow()
        if (X11DesktopManager.state.value.running) return null
        if (!autoStart) return error("X11 is not running. Start it first (x11_start) or pass auto_start=true.")
        if (X11DesktopManager.state.value.task == null) X11DesktopManager.clearMessage()
        X11DesktopManager.start(context)
        val settled = awaitTask(timeoutSeconds)
        if (settled && X11DesktopManager.state.value.running) return null
        val s = X11DesktopManager.state.value
        val status = baseStatus().apply {
            put("ok", false)
            s.message?.takeIf { it.isNotBlank() }?.let { put("message", it) }
        }
        return error(status.toString(2))
    }

    private suspend fun launchChrome(context: Context, args: JSONObject): JSONObject {
        ensureRunning(context, args.optBoolean("auto_start", true))?.let { return it }
        if (args.optBoolean("open_display", false)) openDisplay(context)
        val name = args.optString("browser").trim()
            .ifBlank { X11DesktopManager.state.value.browser.name.lowercase() }
        val browser = X11DesktopManager.Browser.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }
            ?: return error("browser must be chromium or firefox.")
        val cdpPort = args.optInt("cdp_port", 9222).coerceIn(0, 65535)
        val url = args.optString("url").trim()
        val fullscreen = args.optBoolean("fullscreen", false)
        val maximized = args.optBoolean("maximized", true)
        val parts = mutableListOf(browser.binaryName)
        if (browser == X11DesktopManager.Browser.CHROMIUM) {
            // Android has no setuid sandbox for desktop Chromium
            parts += "--no-sandbox"
            if (cdpPort > 0) parts += "--remote-debugging-port=$cdpPort"
            if (fullscreen) parts += "--start-fullscreen" else if (maximized) parts += "--start-maximized"
        } else if (fullscreen) {
            parts += "--kiosk"
        }
        if (url.isNotBlank()) parts += url
        val command = parts.joinToString(" ") { shQuote(it) }
        val result = X11DesktopManager.runOnDisplay(parts, detached = true)
        if (!result.ok) return error("Could not launch ${browser.label}: ${result.output.ifBlank { "exit ${result.exitCode}" }}")
        val cdpReady = browser == X11DesktopManager.Browser.CHROMIUM && cdpPort > 0 && waitForCdp(cdpPort)
        return json(JSONObject().apply {
            put("launched", true)
            put("browser", browser.name.lowercase())
            put("command", command)
            put("cdp_port", cdpPort)
            put("cdp_ready", cdpReady)
            put("runtime", if (X11DesktopManager.state.value.chroot) "chroot" else "termux")
            put("display", X11DesktopManager.DISPLAY)
        })
    }

    private suspend fun launchApp(context: Context, args: JSONObject): JSONObject {
        // program, or the old command name treated as one program (never a shell command line)
        val program = args.optString("program").trim().ifBlank { args.optString("command").trim() }
        if (program.isBlank()) return error("Pass program: the executable to run (its arguments go in args).")
        val argv = mutableListOf(program)
        args.optJSONArray("args")?.let { list ->
            for (i in 0 until list.length()) argv += list.optString(i)
        }
        ensureRunning(context, args.optBoolean("auto_start", false))?.let { return it }
        if (args.optBoolean("open_display", false)) openDisplay(context)
        val commandLine = argv.joinToString(" ") { shQuote(it) }
        val result = X11DesktopManager.runOnDisplay(argv, detached = true)
        if (!result.ok) return error("Could not launch $commandLine: ${result.output.ifBlank { "exit ${result.exitCode}" }}")
        return json(JSONObject().apply {
            put("launched", true)
            put("program", program)
            put("args", JSONArray(argv.drop(1)))
            put("command", commandLine)
            put("runtime", if (X11DesktopManager.state.value.chroot) "chroot" else "termux")
            put("display", X11DesktopManager.DISPLAY)
        })
    }

    // ------------------------------------------------------------------ Termux:X11 preferences

    private fun prefs(context: Context, args: JSONObject): JSONObject {
        val intent = Intent("com.termux.x11.CHANGE_PREFERENCE").setPackage(X11DesktopManager.X11_PACKAGE)
        val applied = JSONObject()
        var invalid: String? = null

        fun putBool(arg: String, extra: String) {
            if (!args.has(arg)) return
            val value = args.optBoolean(arg)
            intent.putExtra(extra, value)
            applied.put(arg, value)
        }

        fun putChoice(arg: String, extra: String, allowed: Set<String>) {
            if (!args.has(arg)) return
            val value = args.optString(arg).trim()
            if (value !in allowed) {
                invalid = "$arg must be one of ${allowed.joinToString()}"
                return
            }
            intent.putExtra(extra, value)
            applied.put(arg, value)
        }

        putBool("fullscreen", "fullscreen")
        putBool("hide_cutout", "hideCutout")
        putBool("show_additional_kbd", "showAdditionalKbd")
        putChoice("display_resolution_mode", "displayResolutionMode", setOf("native", "scaled", "exact"))
        if (args.has("display_scale")) {
            val scale = args.optInt("display_scale").coerceIn(50, 300)
            intent.putExtra("displayScale", scale)
            applied.put("display_scale", scale)
        }
        putChoice("touch_mode", "touchMode", setOf("trackpad", "direct", "simulatedTouchpad"))
        putBool("keep_screen_on", "keepScreenOn")
        putBool("clipboard_enable", "clipboardEnable")

        invalid?.let { return error(it) }
        if (applied.length() == 0) {
            return error("Pass at least one preference: fullscreen, hide_cutout, show_additional_kbd, " +
                "display_resolution_mode, display_scale, touch_mode, keep_screen_on, clipboard_enable.")
        }
        val sent = runCatching { context.sendBroadcast(intent) }.isSuccess
        if (!sent) return error("Could not send the preference change to Termux:X11.")
        return json(JSONObject().put("sent", true).put("applied", applied))
    }

    // ------------------------------------------------------------------ AI lock

    private suspend fun lock(context: Context, args: JSONObject): JSONObject {
        if (args.optBoolean("open_display", false)) openDisplay(context)
        val label = args.optString("label").trim().ifBlank { "AI controlling X11" }
        X11AiLockOverlay.lock(context, label, args.optBoolean("block_touches", true))
        val s = X11AiLockOverlay.state.value
        return json(JSONObject().apply {
            put("locked", s.locked)
            put("overlay_visible", X11AiLockOverlay.overlayVisible)
            put("needs_overlay_permission", !s.hasOverlayPermission)
            put("user_unlocked", s.userUnlocked)
        })
    }

    private suspend fun unlock(): JSONObject {
        X11AiLockOverlay.unlock()
        return json(JSONObject().put("locked", false))
    }

    // ------------------------------------------------------------------ CDP and shell helpers

    private suspend fun waitForCdp(port: Int): Boolean {
        val until = System.currentTimeMillis() + CDP_WAIT_MS
        while (System.currentTimeMillis() < until) {
            if (cdpVersion(port) != null) return true
            delay(300)
        }
        return false
    }

    /** Chromium's /json/version answer, or null when nothing listens on [port] yet. */
    private suspend fun cdpVersion(port: Int): JSONObject? = withContext(Dispatchers.IO) {
        runCatching {
            http.newCall(Request.Builder().url("http://127.0.0.1:$port/json/version").build()).execute().use { response ->
                if (response.isSuccessful) JSONObject(response.body?.string().orEmpty()) else null
            }
        }.getOrNull()
    }

    /** One shell word, single-quoted, so a URL or argument can never inject a command. */
    private fun shQuote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    // ------------------------------------------------------------------ results

    private fun json(o: JSONObject) = text(o.toString(2))

    private fun text(message: String) =
        JSONObject().put("content", JSONArray().put(JSONObject().put("type", "text").put("text", message)))

    private fun error(message: String) = text(message).put("isError", true)
}
