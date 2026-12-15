package ai.antigem.ui.cloud

import android.content.Context
import android.os.Build
import java.io.File
import java.util.Collections
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONArray
import org.json.JSONObject

/** One saved colab-cli session: its runtime URL, proxy token and accelerator. */
data class ColabSessionInfo(
    val name: String,
    val url: String,
    val token: String,
    val gpu: String,
    val endpoint: String = "",
    val machineShape: String = ""
)

/** The VNC tunnel boot wrote for a session: websockify URL, its token and owning endpoint. */
data class ColabTunnelInfo(
    val url: String,
    val token: String,
    val endpoint: String
)

/** Which Colab-side files exist and whether the saved tunnel belongs to the active VM. */
data class ColabDiagnostics(
    val loginExists: Boolean,
    val sessionsFileExists: Boolean,
    val tunnelFileExists: Boolean,
    val tunnelMatchesSession: Boolean,
    val bootScriptExists: Boolean,
    val cliExists: Boolean,
    val tunnelFileName: String,
    val activeEndpoint: String?
)

/** Everything the Colab tab needs to render: login state, session, balance and any error. */
data class ColabStatusSnapshot(
    val loggedIn: Boolean,
    val session: ColabSessionInfo?,
    val balanceText: String?,
    val error: String?,
    val diagnostics: ColabDiagnostics
)

/**
 * Bridges Kirino's Termux-side colab-cli install to the Cloud Desktop viewer: reads the
 * login and sessions colab-cli saved under its home, boots/stops the XFCE VM, and builds
 * the authenticated websockify backend [CloudDesktopServer] serves the viewer from.
 *
 * Session tokens are only ever held in memory and sent as the proxy query/header; they are
 * never logged and never put in an exception or UI string.
 */
object ColabDesktopBridge {

    private fun homeDir(context: Context): File = File(context.filesDir, "home")
    private fun prefixDir(context: Context): File = File(context.filesDir, "usr")
    private fun colabBin(context: Context): File = File(homeDir(context), ".local/bin/colab")

    fun hasLogin(context: Context): Boolean {
        val loginVault = File(homeDir(context), ".local/share/colab-cli/.login")
        return loginVault.isFile && loginVault.length() > 0
    }

    /** The per-session VNC tunnel file; the session name is sanitized so it cannot traverse. */
    private fun tunnelFile(context: Context, sessionName: String): File {
        val cleaned = sessionName.trim()
            .ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
            .map { c ->
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' ||
                    c == '_' || c == '.' || c == '-'
                ) {
                    c
                } else {
                    '_'
                }
            }
            .joinToString("")
        val safe = cleaned.trim('.').ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val dir = File(homeDir(context), ".config/colab-cli")
        return File(dir, "vnc-$safe.json")
    }

    /** The saved VNC tunnel for a session, or null when missing/invalid/not a ws URL. */
    fun readTunnel(context: Context, sessionName: String): ColabTunnelInfo? {
        val file = tunnelFile(context, sessionName)
        if (!file.isFile) return null
        val entry = try {
            JSONObject(file.readText())
        } catch (_: Throwable) {
            return null
        }
        val url = entry.optString("url").trim()
        val token = entry.optString("token").trim()
        if (url.isEmpty() || token.isEmpty()) return null
        // wss only: the tunnel token must never travel over plaintext ws://.
        if (!url.startsWith("wss://")) return null
        return ColabTunnelInfo(
            url = url,
            token = token,
            endpoint = entry.optString("endpoint").trim()
        )
    }

    /**
     * The session called [sessionName] (the default session when blank), or null when the
     * sessions file is missing/invalid or the entry has no usable url/token.
     */
    fun readSession(context: Context, sessionName: String): ColabSessionInfo? {
        val sessionsFile = File(homeDir(context), ".config/colab-cli/sessions.json")
        if (!sessionsFile.isFile) return null
        val root = try {
            JSONObject(sessionsFile.readText())
        } catch (_: Throwable) {
            return null
        }
        val requested = sessionName.trim()
        val name = requested.ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val entries = parseSessions(root)
        val selected: Map.Entry<String, JSONObject> =
            entries.entries.firstOrNull { it.key == name }
                ?: (if (requested.isEmpty()) entries.entries.firstOrNull() else null)
                ?: return null
        val entry = selected.value
        val url = entry.optString("url").trim()
        val token = entry.optString("token").trim()
        if (url.isEmpty() || token.isEmpty()) return null
        val gpu = entry.optString("gpu").ifBlank { entry.optString("accelerator") }.trim()
        return ColabSessionInfo(
            name = entry.optString("name").ifBlank { selected.key },
            url = url,
            token = token,
            gpu = gpu,
            endpoint = entry.optString("endpoint").trim(),
            machineShape = entry.optString("machine_shape").trim()
        )
    }

    /**
     * Flattens the shapes colab-cli may write sessions.json in (a name→session object map,
     * a "sessions" object/array, or a bare session object) into name→entry form.
     */
    private fun parseSessions(root: JSONObject): Map<String, JSONObject> {
        val out = LinkedHashMap<String, JSONObject>()
        when (val sessions = root.opt("sessions")) {
            is JSONObject -> for (key in sessions.keys()) {
                sessions.optJSONObject(key)?.let { out[key] = it }
            }
            is JSONArray -> for (i in 0 until sessions.length()) {
                val entry = sessions.optJSONObject(i) ?: continue
                val name = entry.optString("name").trim()
                if (name.isNotEmpty()) out[name] = entry
            }
            else -> {
                for (key in root.keys()) {
                    root.optJSONObject(key)?.let { out[key] = it }
                }
                if (out.isEmpty() && root.optString("url").isNotBlank()) {
                    out[root.optString("name").ifBlank { "default" }] = root
                }
            }
        }
        return out
    }

    /**
     * The websockify backend for a Colab session: the VNC tunnel boot saved for it, with its
     * token sent as a header. A custom URL wins; a tunnel from an older VM is refused.
     */
    fun buildBackend(
        context: Context,
        sessionName: String,
        port: Int,
        customUrl: String,
        autoRepairTunnel: Boolean = true,
        onProgress: (String) -> Unit = {}
    ): CloudDesktopBackend.DirectWebSocket {
        val custom = customUrl.trim()
        if (custom.isNotEmpty()) {
            if (!custom.startsWith("http://") && !custom.startsWith("https://") &&
                !custom.startsWith("ws://") && !custom.startsWith("wss://")
            ) {
                throw CloudException("Invalid custom VNC URL.")
            }
            if (!CloudDesktopPrefs.isSafeColabCustomUrl(custom)) {
                throw CloudException("Custom URL must not include embedded credentials or tokens.")
            }
            return CloudDesktopBackend.DirectWebSocket(custom)
        }
        val app = context.applicationContext
        // Refresh expired proxy tokens / prune dead sessions before reading the file;
        // the no-session error below propagates when nothing valid remains.
        if (colabBin(app).isFile) refreshSessionsViaCli(app)
        val name = sessionName.trim().ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val session = readSession(app, sessionName)
            ?: throw CloudException(
                "No active Colab session '$name'. Boot a Colab VM first or enter a custom VNC URL."
            )
        var tunnel = readTunnel(app, name)
        val stale = tunnel != null && session.endpoint.isNotBlank() &&
            tunnel.endpoint != session.endpoint
        if ((tunnel == null || stale) && autoRepairTunnel) {
            onProgress("Repairing VNC tunnel...")
            repairTunnel(app, name, onProgress)
            tunnel = readTunnel(app, name)
        }
        val currentTunnel = tunnel
            ?: throw CloudException(
                "No VNC tunnel found for '$name'. Reboot the Colab VM to create one, or enter a custom VNC URL."
            )
        if (session.endpoint.isNotBlank() && currentTunnel.endpoint != session.endpoint) {
            throw CloudException(
                "Saved VNC tunnel is from an older Colab VM. Reboot the Colab VM or enter a custom VNC URL."
            )
        }
        return CloudDesktopBackend.DirectWebSocket(
            currentTunnel.url,
            mapOf("X-Kirino-Vnc-Token" to currentTunnel.token)
        )
    }

    /**
     * Asks colab-cli to refresh its saved sessions (new runtime proxy tokens, dead sessions
     * pruned) before [readSession] runs. Best-effort: returns the result, or null when the
     * CLI is missing or could not be run; callers decide how softly to treat a failure.
     */
    private fun refreshSessionsViaCli(context: Context): CommandResult? {
        val bin = colabBin(context)
        if (!bin.isFile) return null
        return try {
            runCommand(context, listOf(bin.absolutePath, "sessions"), timeoutSec = 20)
        } catch (_: Throwable) {
            null
        }
    }

    /** Login + session + compute-unit balance for the setup status card. Blocking; call off-main. */
    fun fetchStatus(context: Context, sessionName: String): ColabStatusSnapshot {
        val app = context.applicationContext
        val loggedIn = hasLogin(app)
        val bin = colabBin(app)
        // Run `colab usage` on a daemon thread concurrently with the sessions refresh
        // below: both CLI calls take seconds, so serializing them doubled the latency.
        val usageResult = AtomicReference<CommandResult?>(null)
        val usageFailed = AtomicBoolean(false)
        var usageThread: Thread? = null
        if (loggedIn && bin.isFile) {
            val binPath = bin.absolutePath
            usageThread = Thread({
                try {
                    usageResult.set(runCommand(app, listOf(binPath, "usage"), timeoutSec = 25))
                } catch (_: Throwable) {
                    usageFailed.set(true)
                }
            }, "colab-usage").apply {
                isDaemon = true
                start()
            }
            // Soft refresh: a stale/failed refresh here still falls back to the saved session.
            refreshSessionsViaCli(app)
        }
        val session = readSession(app, sessionName)
        val tunnel = readTunnel(app, sessionName)
        val tFile = tunnelFile(app, sessionName)
        val diagnostics = ColabDiagnostics(
            loginExists = loggedIn,
            sessionsFileExists = File(homeDir(app), ".config/colab-cli/sessions.json").isFile,
            tunnelFileExists = tFile.isFile,
            tunnelMatchesSession = tunnel != null && session != null &&
                tunnel.endpoint.isNotBlank() && session.endpoint.isNotBlank() &&
                tunnel.endpoint == session.endpoint,
            bootScriptExists = File(homeDir(app), "projects/shots/boot_xfce.py").isFile,
            cliExists = colabBin(app).isFile,
            tunnelFileName = tFile.name,
            activeEndpoint = session?.endpoint?.ifBlank { null }
        )
        if (!loggedIn) {
            return ColabStatusSnapshot(
                false, session, null, "Not signed in to Colab.", diagnostics = diagnostics
            )
        }
        if (!bin.isFile) {
            return ColabStatusSnapshot(
                true, session, null, "colab-cli not found.", diagnostics = diagnostics
            )
        }
        // Collect the concurrent usage run (its own 25s timeout bounds it from within).
        try {
            usageThread?.join(27_000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        if (usageFailed.get()) {
            return ColabStatusSnapshot(
                true, session, null, "Couldn't read Colab usage.", diagnostics = diagnostics
            )
        }
        val result = usageResult.get() ?: return ColabStatusSnapshot(
            true, session, null, "Couldn't read Colab usage.", diagnostics = diagnostics
        )
        if (result.timedOut || result.exitCode != 0) {
            return ColabStatusSnapshot(
                true, session, null, "Couldn't read Colab usage.", diagnostics = diagnostics
            )
        }
        return ColabStatusSnapshot(
            true, session, extractBalance(result.lines), null, diagnostics = diagnostics
        )
    }

    /** One concise balance line from `colab usage` output, or null when none is recognisable. */
    private fun extractBalance(lines: List<String>): String? {
        val match = lines.firstOrNull { line ->
            val lower = stripAnsi(line).lowercase()
            "compute" in lower || "balance" in lower || "credit" in lower || "unit" in lower
        } ?: return null
        return stripAnsi(match).replace(Regex("\\s+"), " ").trim().take(60)
    }

    private fun stripAnsi(text: String): String =
        text.replace(Regex("\u001B\\[[0-9;]*[A-Za-z]"), "").replace("\u001B", "")

    /** Diagnostic prefixes boot_xfce.py / colab-launch-all.sh print that are safe to surface. */
    private val BOOT_ERROR_PREFIXES = listOf(
        "FAILED rc=",
        "missing local file:",
        "install timed out",
        "launch script did not finish",
        "PORTS_NOT_LISTENING=",
        "VNC_TOKEN_GATE_NOT_LISTENING",
        "VNC_TUNNEL_URL_NOT_FOUND",
        "boot_xfce.py: error:",
        "[colab]"
    )

    /** Milestone markers boot_xfce.py / colab-launch-all.sh print on the happy path. */
    private val BOOT_PROGRESS_MARKERS = listOf(
        "XFCE_APT_DONE",
        "PLAYWRIGHT_",
        "CLOUDFLARED_DONE",
        "INSTALL_ALL_DONE",
        "VNC_PORTS_OK",
        "VNC_TOKEN_GATE_OK",
        "LAUNCH_ALL_DONE"
    )

    /**
     * True when a line smells like a credential: a secret keyword (token/key/secret/password/
     * bearer/auth/ya29/ibk_) or a long token-shaped run. Blacklists miss shapes like
     * `password=`, `ibk_...` or a bare OAuth token, so anything matching never reaches the
     * UI — only allowlisted diagnostic/milestone lines without markers pass.
     */
    private fun containsSecretMarker(line: String): Boolean {
        val lower = line.lowercase()
        return "token" in lower || "key" in lower || "secret" in lower ||
            "password" in lower || "bearer" in lower || "auth" in lower ||
            "ya29" in lower || "ibk_" in lower ||
            Regex("[A-Za-z0-9_-]{32,}").containsMatchIn(line)
    }

    /** Allowlisted boot diagnostic prefix and free of secret markers. */
    private fun isSafeBootDiagnostic(line: String): Boolean =
        BOOT_ERROR_PREFIXES.any { line.startsWith(it, ignoreCase = true) } &&
            !containsSecretMarker(line)

    /**
     * The shared boot/tunnel progress callback: only allowlisted milestone lines reach
     * [onProgress], and tunnel milestones are reworded to fixed strings so a tunnel URL
     * (on the VNC_TUNNEL_OK line) can never leak into the UI.
     */
    private fun allowlistedProgress(onProgress: (String) -> Unit): (String) -> Unit = { line ->
        val clean = stripAnsi(line).trim()
        when {
            "VNC_TUNNEL_CF_RETRY" in clean -> onProgress("Retrying Cloudflare tunnel...")
            "VNC_TUNNEL_FALLBACK" in clean -> onProgress("Switching to fallback tunnel...")
            "VNC_TUNNEL_OK" in clean -> onProgress("VNC tunnel ready")
            "TUNNEL_ONLY_DONE" in clean -> onProgress("Tunnel ready")
            clean.startsWith("==") || BOOT_PROGRESS_MARKERS.any { it in clean } -> {
                if (!containsSecretMarker(clean)) onProgress(clean)
            }
        }
    }

    /** Last allowlisted boot diagnostic in [lines] (secret-free), or null when none is safe. */
    private fun bootErrorDetail(lines: List<String>): String? =
        lines.asReversed()
            .firstNotNullOfOrNull { raw ->
                val clean = stripAnsi(raw).replace(Regex("\\s+"), " ").trim()
                clean.takeIf { it.isNotBlank() && isSafeBootDiagnostic(it) }
            }
            ?.take(140)

    /**
     * Boots the Colab XFCE desktop (Kirino's boot_xfce.py) and returns the session it saved.
     * Milestone lines are forwarded to [onProgress]. Blocking; call off-main.
     */
    fun bootDesktop(
        context: Context,
        sessionName: String,
        gpu: String,
        highMem: Boolean = false,
        resolution: String = CloudDesktopPrefs.DEFAULT_COLAB_RESOLUTION,
        onProgress: (String) -> Unit
    ): ColabSessionInfo {
        val app = context.applicationContext
        if (!hasLogin(app)) {
            throw CloudException("Sign in to Colab first in Kirino Terminal (run: colab sessions).")
        }
        val bootScript = File(homeDir(app), "projects/shots/boot_xfce.py")
        if (!bootScript.isFile) {
            throw CloudException("Missing ~/projects/shots/boot_xfce.py.")
        }
        val name = sessionName.trim().ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val python = File(prefixDir(app), "bin/python3")
        val args = mutableListOf(python.absolutePath, bootScript.absolutePath, "-s", name)
        val trimmedAccel = gpu.trim()
        if (trimmedAccel.startsWith("TPU:", ignoreCase = true)) {
            val tpu = trimmedAccel.substringAfter(':').trim()
            if (tpu.isNotEmpty()) args += listOf("--tpu", tpu)
        } else if (trimmedAccel.isNotEmpty()) {
            args += listOf("--gpu", trimmedAccel)
        }
        if (highMem && CloudDesktopPrefs.colabSupportsHighMem(trimmedAccel)) {
            args += "--high-mem"
        }
        val normalizedRes = CloudDesktopPrefs.parseColabResolution(resolution)
            ?.let { "${it.first}x${it.second}" }
            ?: CloudDesktopPrefs.DEFAULT_COLAB_RESOLUTION
        args += listOf("--resolution", normalizedRes)
        val result = try {
            runCommand(app, args, timeoutSec = 1020, onLine = allowlistedProgress(onProgress))
        } catch (_: Throwable) {
            throw CloudException("Colab boot failed to start.")
        }
        if (result.timedOut) throw CloudException("Colab boot timed out.")
        if (result.exitCode != 0) {
            // Strict allowlist: only known boot_xfce.py / colab-launch-all.sh diagnostic
            // lines (last one wins), still secret-free, may reach the UI; anything else
            // falls back to the generic message so no credential can leak through.
            val detail = bootErrorDetail(result.lines)
            if (detail.isNullOrBlank()) {
                throw CloudException("Colab boot failed (exit ${result.exitCode}).")
            }
            throw CloudException("Colab boot failed (exit ${result.exitCode}): $detail")
        }
        return readSession(app, name)
            ?: throw CloudException(
                "Colab boot finished but no session was saved. Check colab sessions in Terminal."
            )
    }

    /**
     * Recreates only the VNC tunnel for [sessionName] (`boot_xfce.py --tunnel-only`): the VM
     * itself is not rebooted. Milestone lines are forwarded reworded (see
     * [allowlistedProgress]); the tunnel URL/token never reach [onProgress] or an exception.
     * Blocking; call off-main.
     */
    fun repairTunnel(
        context: Context,
        sessionName: String,
        onProgress: (String) -> Unit = {}
    ) {
        val app = context.applicationContext
        val bootScript = File(homeDir(app), "projects/shots/boot_xfce.py")
        if (!bootScript.isFile) {
            throw CloudException("Missing ~/projects/shots/boot_xfce.py.")
        }
        val python = File(prefixDir(app), "bin/python3")
        if (!python.isFile) {
            throw CloudException("Missing python3 in Kirino's Termux prefix.")
        }
        val name = sessionName.trim().ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val result = try {
            runCommand(
                app,
                listOf(python.absolutePath, bootScript.absolutePath, "--tunnel-only", "-s", name),
                timeoutSec = 450,
                onLine = allowlistedProgress(onProgress)
            )
        } catch (_: Throwable) {
            throw CloudException("Colab tunnel repair failed to start.")
        }
        if (result.timedOut) throw CloudException("Colab tunnel repair timed out.")
        if (result.exitCode != 0) {
            // Same strict allowlist as bootDesktop: only known diagnostic lines
            // (last one wins), still secret-free, may reach the UI.
            val detail = bootErrorDetail(result.lines)
            if (detail.isNullOrBlank()) {
                throw CloudException("Colab tunnel repair failed (exit ${result.exitCode}).")
            }
            throw CloudException("Colab tunnel repair failed (exit ${result.exitCode}): $detail")
        }
    }

    /** Stops the VM behind [sessionName] (`colab stop`). Blocking; call off-main. */
    fun stopVm(context: Context, sessionName: String) {
        val app = context.applicationContext
        val name = sessionName.trim().ifEmpty { CloudDesktopPrefs.DEFAULT_COLAB_SESSION }
        val bin = colabBin(app)
        val result = try {
            runCommand(app, listOf(bin.absolutePath, "stop", "-s", name), timeoutSec = 60)
        } catch (_: Throwable) {
            throw CloudException("Could not stop the Colab VM.")
        }
        if (result.timedOut) throw CloudException("Could not stop the Colab VM (timed out).")
        if (result.exitCode != 0) {
            throw CloudException("Could not stop the Colab VM (exit ${result.exitCode}).")
        }
        // Best-effort: a stopped VM's tunnel is stale by definition.
        try {
            tunnelFile(app, name).delete()
        } catch (_: Throwable) { /* cleanup only */ }
    }

    private data class CommandResult(
        val exitCode: Int,
        val lines: List<String>,
        val timedOut: Boolean
    )

    /**
     * Runs a Termux-side command with Kirino's HOME/PREFIX environment, merging stderr into
     * stdout, streaming lines to [onLine] and enforcing [timeoutSec]. Output is held only in
     * memory; nothing here is logged.
     */
    private fun runCommand(
        context: Context,
        args: List<String>,
        timeoutSec: Long,
        onLine: ((String) -> Unit)? = null
    ): CommandResult {
        val home = homeDir(context)
        val prefix = prefixDir(context)
        val tmpDir = File(prefix, "tmp").apply { mkdirs() }
        val process = ProcessBuilder(args).apply {
            redirectErrorStream(true)
            environment().apply {
                put("HOME", home.absolutePath)
                put("PREFIX", prefix.absolutePath)
                put("TMPDIR", tmpDir.absolutePath)
                put("PATH", "${prefix.absolutePath}/bin:${home.absolutePath}/.local/bin:/system/bin")
                put("LD_LIBRARY_PATH", File(prefix, "lib").absolutePath)
                put("PYTHONUTF8", "1")
                put("LANG", "C.UTF-8")
                val certFile = File(prefix, "etc/tls/cert.pem")
                if (certFile.isFile) put("SSL_CERT_FILE", certFile.absolutePath)
            }
        }.start()

        val lines = Collections.synchronizedList(mutableListOf<String>())
        val reader = Thread({
            try {
                process.inputStream.bufferedReader().use { reader ->
                    reader.forEachLine { line ->
                        lines.add(line)
                        try {
                            onLine?.invoke(line)
                        } catch (_: Throwable) { /* progress is best-effort */ }
                    }
                }
            } catch (_: Throwable) { /* stream closed when the process dies */ }
        }, "colab-bridge").apply {
            isDaemon = true
            start()
        }

        var exitCode = -1
        var timedOut = false
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(timeoutSec)
        while (true) {
            try {
                exitCode = process.exitValue()
                break
            } catch (_: IllegalThreadStateException) {
                if (System.nanoTime() >= deadline) {
                    timedOut = true
                    try {
                        process.destroy()
                    } catch (_: Throwable) { /* already gone */ }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        try {
                            process.destroyForcibly()
                        } catch (_: Throwable) { /* already gone */ }
                    }
                    break
                }
                Thread.sleep(100)
            }
        }
        if (timedOut) {
            // Reap briefly so the reader drains what the process already wrote.
            val reapDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(2)
            while (System.nanoTime() < reapDeadline) {
                try {
                    exitCode = process.exitValue()
                    break
                } catch (_: IllegalThreadStateException) {
                    Thread.sleep(50)
                }
            }
        }
        try {
            reader.join(2000)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        return CommandResult(exitCode, lines.toList(), timedOut)
    }
}
