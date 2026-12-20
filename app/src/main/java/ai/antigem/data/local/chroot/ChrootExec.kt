package ai.antigem.data.local.chroot

import ai.antigem.data.local.destroyForciblyCompat
import ai.antigem.data.local.isAliveCompat
import ai.antigem.data.local.waitForCompat
import ai.antigem.data.preferences.AuthPreferences
import ai.antigem.i18n.L
import android.content.Context
import android.net.ConnectivityManager
import android.util.Base64
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.util.Collections
import java.util.concurrent.TimeUnit

/**
 * The root side of the Ubuntu chroot runtime: the `su -c` execution, the chrootctl.sh line protocol and the parsing
 * of its answers (status, usage, probe, scan).
 *
 * It owns the runtime observations ([status], [usage], [probe]) and keeps the chroot's DNS following the phone's
 * network. The install registry is [ChrootRegistry]; the public API stays on [ChrootManager].
 */
object ChrootExec {
    private const val TAG = "ChrootManager"
    private const val CTL_ASSET = "chroot/chrootctl.sh"
    private const val LINUX_BRIDGE_ASSET = "bin/agy_ide_bridge_linux.xz"
    private const val KEY_BRIDGE_UNPACKED = "linux_bridge_unpacked_for"

    private val _status = MutableStateFlow<ChrootStatus?>(null)
    val status: StateFlow<ChrootStatus?> = _status.asStateFlow()

    private val _usage = MutableStateFlow<ChrootUsage?>(null)
    val usage: StateFlow<ChrootUsage?> = _usage.asStateFlow()

    private val _probe = MutableStateFlow<ChrootProbe?>(null)
    val probe: StateFlow<ChrootProbe?> = _probe.asStateFlow()

    fun b64(text: String): String = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    /** chrootctl.sh in the app's files (rewritten when the APK's copy changed). */
    @Synchronized
    fun ctlFile(context: Context): File {
        val dir = File(context.applicationContext.filesDir, "chroot").apply { mkdirs() }
        val file = File(dir, "chrootctl.sh")
        val bytes = context.assets.open(CTL_ASSET).use { it.readBytes() }
        if (!file.exists() || !file.readBytes().contentEquals(bytes)) {
            val tmp = File(dir, "chrootctl.sh.tmp")
            tmp.writeBytes(bytes)
            tmp.setReadable(true, false)
            tmp.renameTo(file)
        }
        return file
    }

    /** The shell line su runs. Every argument is a checked path / name / number or base64: nothing to quote. */
    fun ctlLine(context: Context, args: List<String>): String {
        args.forEach { a -> require(a.none { it == '\'' || it == '"' || it == '\\' || it == '$' || it == '`' || it.isWhitespace() || it == ';' || it == '&' || it == '|' }) { "unsafe argument: $a" } }
        return "sh ${ctlFile(context).absolutePath} ${args.joinToString(" ")}"
    }

    /**
     * Runs chrootctl as root. [stdin] writes the process' input (closed afterwards); [onLine] gets every output line
     * (stdout and stderr) as it comes.
     */
    suspend fun runCtl(
        context: Context,
        args: List<String>,
        stdin: ((OutputStream) -> Unit)? = null,
        onLine: ((String) -> Unit)? = null,
        timeoutMs: Long = 120_000L
    ): ChrootManager.SuResult = withContext(Dispatchers.IO) {
        val line = try {
            ctlLine(context, args)
        } catch (e: Exception) {
            return@withContext ChrootManager.SuResult(-1, emptyList(), e.message ?: "bad argument")
        }
        val process = try {
            ProcessBuilder("su", "-c", line).start()
        } catch (e: IOException) {
            return@withContext ChrootManager.SuResult(-1, emptyList(), "su is not available: this phone is not rooted, or Kirino has no root access")
        }
        val out = Collections.synchronizedList(mutableListOf<String>())
        val err = StringBuffer()
        val tOut = Thread {
            try {
                process.inputStream.bufferedReader().forEachLine { out.add(it); onLine?.invoke(it) }
            } catch (_: IOException) {
            }
        }.apply { start() }
        val tErr = Thread {
            try {
                process.errorStream.bufferedReader().forEachLine { err.append(it).append('\n'); onLine?.invoke(it) }
            } catch (_: IOException) {
            }
        }.apply { start() }
        var stdinError: String? = null
        try {
            if (stdin != null) process.outputStream.use { stdin(it) } else process.outputStream.close()
        } catch (e: IOException) {
            stdinError = e.message
        }
        val finished = process.waitForCompat(timeoutMs, TimeUnit.MILLISECONDS)
        if (!finished) {
            // TERM may be ignored (su and chrootctl often do): force it, then close the pipes so the reader
            // threads see EOF instead of being left on a live process
            process.destroyForciblyCompat()
            runCatching { process.inputStream.close() }
            runCatching { process.errorStream.close() }
            runCatching { process.outputStream.close() }
            tOut.join(3000); tErr.join(3000)
            return@withContext ChrootManager.SuResult(-2, out.toList(), (err.toString() + "\ntimed out").trim())
        }
        tOut.join(3000); tErr.join(3000)
        val code = process.exitValue()
        val errText = err.toString().trim().ifEmpty { if (code != 0 && stdinError != null) "input closed: $stdinError" else "" }
        ChrootManager.SuResult(code, out.toList(), errText)
    }

    /** [runCtl] with the process' stdout (binary) handed to [consume]; its stderr lines go to [onLine]. */
    internal suspend fun runCtlStreaming(
        context: Context,
        args: List<String>,
        onLine: ((String) -> Unit)?,
        consume: (java.io.InputStream) -> Unit
    ): ChrootManager.SuResult = withContext(Dispatchers.IO) {
        val line = try { ctlLine(context, args) } catch (e: Exception) { return@withContext ChrootManager.SuResult(-1, emptyList(), e.message ?: "bad argument") }
        val process = try { ProcessBuilder("su", "-c", line).start() } catch (e: IOException) {
            return@withContext ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.suIsNotAvailable)
        }
        process.outputStream.close()
        val err = StringBuffer()
        val tErr = Thread {
            try { process.errorStream.bufferedReader().forEachLine { err.append(it).append('\n'); onLine?.invoke(it) } } catch (_: IOException) {}
        }.apply { start() }
        var failure: String? = null
        try { consume(process.inputStream) } catch (e: Exception) { failure = e.message ?: e.toString(); process.destroy() }
        process.waitFor()
        tErr.join(3000)
        ChrootManager.SuResult(if (failure != null) -3 else process.exitValue(), emptyList(), (err.toString() + (failure?.let { "\n$it" } ?: "")).trim())
    }

    /** Asks the root manager (the first time it shows its prompt). */
    suspend fun checkRoot(): Boolean = withContext(Dispatchers.IO) {
        val p = try {
            ProcessBuilder("su", "-c", "id -u").redirectErrorStream(true).start()
        } catch (_: Exception) {
            return@withContext false
        }
        try {
            // su has nothing to read: closing its input also lets a stuck prompt exit
            runCatching { p.outputStream.close() }
            // the stream is closed even when the timeout wins (a cancelled read alone leaves it open)
            val text = p.inputStream.bufferedReader().use { r ->
                withTimeoutOrNull(60_000L) { r.readText() }
            }
            // a su stuck on the root prompt never exits: kill it instead of leaving it alive
            if (!p.waitForCompat(5, TimeUnit.SECONDS) || text == null) p.destroyForciblyCompat()
            text?.trim()?.lines()?.lastOrNull()?.trim() == "0"
        } catch (_: Exception) {
            p.destroyForciblyCompat()
            false
        } finally {
            if (p.isAliveCompat) p.destroyForciblyCompat()
        }
    }

    suspend fun probe(context: Context): ChrootProbe {
        if (!checkRoot()) {
            return ChrootProbe(false, null, null, false, null, null, null,
                L.local.chrootManager.noRootAccessARootedPhone).also { _probe.value = it }
        }
        val r = runCtl(context, listOf("probe"), timeoutMs = 30_000L)
        val v = r.values()
        return ChrootProbe(
            rootOk = r.ok,
            rootManager = v["root"],
            busybox = v["busybox"]?.takeIf { it.isNotBlank() },
            canPrivateNs = !v["unshare"].isNullOrBlank() && !v["nsenter"].isNullOrBlank(),
            selinux = v["selinux"],
            kernel = v["kernel"],
            machine = v["machine"],
            error = if (r.ok) null else r.message()
        ).also { _probe.value = it }
    }

    /** `chrootctl scan`: the rootfs folders on the phone (the caller publishes the result). */
    suspend fun scan(context: Context, extraPath: String? = null): List<ChrootFound> {
        val args = mutableListOf("scan")
        if (extraPath != null && ChrootManager.validateRootPath(extraPath) == null) args += listOf("--extra", extraPath.trimEnd('/'))
        val r = runCtl(context, args, timeoutMs = 60_000L)
        val found = mutableListOf<ChrootFound>()
        var path: String? = null
        var os = ""
        var arch = ""
        var legacyUser: String? = null
        var running = false
        var mounted = false
        var procs = 0
        var hasConf = false
        val manifest = mutableMapOf<String, String>()
        for (line in r.out) {
            val i = line.indexOf('=')
            if (line == "END") {
                path?.let { found += ChrootFound(it, os, arch.ifBlank { ChrootManager.defaultArch() }, manifest.toMap(), legacyUser, running, mounted || running, procs, hasConf) }
                path = null; os = ""; arch = ""; legacyUser = null; running = false; mounted = false; procs = 0; hasConf = false; manifest.clear()
                continue
            }
            if (i <= 0) continue
            val k = line.substring(0, i)
            val v = line.substring(i + 1)
            when {
                k == "ROOTFS" -> path = v
                k == "OS" -> os = v
                k == "ARCH" -> arch = v
                k == "LEGACY_USER" -> legacyUser = v.trim().takeIf { ChrootManager.isUserName(it) }
                k == "RUNNING" -> running = v == "1"
                k == "MOUNTED" -> mounted = v == "1"
                k == "PROCS" -> procs = v.toIntOrNull() ?: 0
                k == "CONF" -> hasConf = v == "1"
                k.startsWith("M_") -> manifest[k.removePrefix("M_")] = v
            }
        }
        return found
    }

    /**
     * Takes over a rootfs that has no AntiGem manifest (the first chroot version's /data/local/ubuntu, or another
     * tool's): writes the manifest and the settings, registers it and moves its user to AntiGem's uid.
     */
    suspend fun adopt(context: Context, found: ChrootFound, user: String, onLine: ((String) -> Unit)? = null): Result<ChrootInstall> {
        ChrootRegistry.init(context)
        if (!ChrootManager.isUserName(user)) return Result.failure(IllegalArgumentException("Invalid user name: $user"))
        val base = found.toInstall()
        val install = base.copy(user = user, uid = android.os.Process.myUid(), legacy = false,
            name = base.name.takeIf { ChrootManager.isInstallName(it) } ?: "ubuntu",
            source = if (found.hasManifest) base.source else "adopted",
            createdAt = if (base.createdAt > 0) base.createdAt else System.currentTimeMillis())
        // its processes run as the old uid: stop them before the user moves
        stop(context, install)
        writeMeta(context, install.path, "manifest", install.toManifest()).let { if (!it.ok) return Result.failure(IOException(it.message())) }
        if (!found.hasManifest) {
            val conf = writeMeta(context, install.path, "chroot.conf", ChrootConfig().toConf())
            if (!conf.ok) return Result.failure(IOException(conf.message()))
        }
        runCtl(context, listOf("register", "--root", install.path))
        val script = ChrootScripts.userScript(install.user, install.uid, password = "", sudoNoPassword = true, keepSudoers = true)
        val r = execAsRoot(context, install.path, script, onLine)
        if (!r.ok) return Result.failure(IOException("Could not set up user ${install.user}: ${r.message()}"))
        ChrootRegistry.addOrUpdate(context, install)
        return Result.success(install)
    }

    /**
     * Mounts the chroot (when not mounted), writes its DNS and time zone, and with [withBridge] puts this app
     * version's bridge into it. Moves the user to AntiGem's uid first when the app's uid changed (reinstall).
     */
    suspend fun start(context: Context, install: ChrootInstall?, withBridge: Boolean = false,
                      onLine: ((String) -> Unit)? = null): ChrootManager.StartResult {
        install ?: return ChrootManager.StartResult(false, L.local.chrootManager.noUbuntuChrootIsInstalled, false, null)
        val myUid = android.os.Process.myUid()
        if (!install.legacy && install.uid != myUid && install.uid >= 0) {
            // AntiGem was reinstalled with a new uid: the chroot's user follows it (its processes must be stopped)
            stop(context, install)
            val r = execAsRoot(context, install.path,
                ChrootScripts.userScript(install.user, myUid, password = "", sudoNoPassword = true, keepSudoers = true), onLine)
            if (r.ok) {
                val moved = install.copy(uid = myUid)
                writeMeta(context, moved.path, "manifest", moved.toManifest())
                ChrootRegistry.addOrUpdate(context, moved)
            } else {
                Log.w(TAG, "uid migration failed: ${r.message()}")
            }
        }
        watchDns(context)
        val dns = dnsArg(context)
        val args = mutableListOf("start", "--root", install.path, "--dns", dns)
        tzArg()?.let { args += listOf("--tz", it) }
        if (withBridge) {
            val bridge = linuxBridgeFile(context) ?: return ChrootManager.StartResult(false,
                if (ai.antigem.BuildConfig.HAS_CHROOT) L.local.chrootManager.thisAppHasNoLinuxBridge
                else L.local.chrootManager.thisIsTheNormalBuildOf, false, null)
            args += listOf("--bridge", bridge.absolutePath)
        }
        val r = runCtl(context, args, onLine = onLine, timeoutMs = 60_000L)
        if (r.ok) dnsWritten = "${install.path}|$dns"
        val v = r.values()
        return ChrootManager.StartResult(r.ok, if (r.ok) "started" else r.message(), v["bridge"] == "updated", v["bridge_pid"]?.toIntOrNull())
    }

    /** Stops every process of the chroot and unmounts it. */
    suspend fun stop(context: Context, install: ChrootInstall?): ChrootManager.SuResult {
        install ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.noUbuntuChrootIsInstalled)
        return runCtl(context, listOf("stop", "--root", install.path), timeoutMs = 60_000L).also { refreshStatus(context, install) }
    }

    suspend fun refreshStatus(context: Context, install: ChrootInstall?): ChrootStatus? {
        install ?: return null.also { _status.value = null }
        val r = runCtl(context, listOf("status", "--root", install.path), timeoutMs = 30_000L)
        if (!r.ok) {
            val s = ChrootStatus(false, ChrootNsMode.PRIVATE, null, null, null, 0, emptyList(), emptyList(), ChrootConfig(), emptyMap(), r.message(), install.path)
            _status.value = s
            return s
        }
        val v = r.values()
        val mounts = r.out.filter { it.startsWith("MOUNT|") }.mapNotNull { line ->
            val p = line.split('|')
            if (p.size >= 5) ChrootMount(p[1], p[2], p[3], p[4]) else null
        }
        val procs = r.out.filter { it.startsWith("PROC|") }.mapNotNull { line ->
            val p = line.split('|', limit = 4)
            if (p.size == 4) ChrootProcess(p[1].toIntOrNull() ?: return@mapNotNull null, p[2].toIntOrNull() ?: -1, p[3]) else null
        }
        val conf = v.filterKeys { it.startsWith("C_") }.mapKeys { it.key.removePrefix("C_") }
        val manifest = v.filterKeys { it.startsWith("M_") }.mapKeys { it.key.removePrefix("M_") }
        val holder = v["holder"]?.toIntOrNull()
        val s = ChrootStatus(
            running = holder != null || mounts.isNotEmpty(),
            nsMode = ChrootNsMode.of(v["ns_mode"]),
            holderPid = holder,
            sinceEpochSec = v["since"]?.toLongOrNull(),
            bridgePid = v["bridge"]?.toIntOrNull(),
            processCount = v["procs"]?.toIntOrNull() ?: procs.size,
            mounts = mounts,
            processes = procs,
            config = ChrootConfig.parse(conf),
            manifest = manifest,
            path = install.path
        )
        _status.value = s
        return s
    }

    suspend fun refreshUsage(context: Context, install: ChrootInstall?): ChrootUsage? {
        install ?: return null
        val r = runCtl(context, listOf("du", "--root", install.path), timeoutMs = 300_000L)
        if (!r.ok) return null
        val v = r.values()
        val u = ChrootUsage(v["total"]?.toLongOrNull() ?: 0L,
            v.filterKeys { it.startsWith("du_") }.mapKeys { it.key.removePrefix("du_") }.mapValues { it.value.toLongOrNull() ?: 0L })
        _usage.value = u
        return u
    }

    suspend fun unmount(context: Context, mountPoint: String, install: ChrootInstall?): ChrootManager.SuResult {
        install ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.noChroot)
        return runCtl(context, listOf("umount", "--root", install.path, "--path", mountPoint)).also { refreshStatus(context, install) }
    }

    /** Every mount under [install] in every mount namespace on the phone (what Delete unmounts first): pid to mount point. */
    suspend fun mountsEverywhere(context: Context, install: ChrootInstall): Result<List<Pair<Int, String>>> {
        val r = runCtl(context, listOf("mounts-all", "--root", install.path), timeoutMs = 120_000L)
        if (!r.ok) return Result.failure(IOException(r.message()))
        return Result.success(r.out.filter { it.startsWith("MOUNTANY|") }.mapNotNull { line ->
            val p = line.split('|', limit = 3)
            if (p.size == 3) (p[1].toIntOrNull() ?: 0) to p[2] else null
        })
    }

    suspend fun killProcess(context: Context, pid: Int, install: ChrootInstall?): ChrootManager.SuResult {
        install ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.noChroot)
        return runCtl(context, listOf("kill", "--root", install.path, "--pid", pid.toString())).also { refreshStatus(context, install) }
    }

    /** Deletes the rootfs (chrootctl refuses while anything inside it is mounted, in any namespace). */
    suspend fun delete(context: Context, install: ChrootInstall, onLine: ((String) -> Unit)? = null): ChrootManager.SuResult {
        val r = runCtl(context, listOf("delete", "--root", install.path), onLine = onLine, timeoutMs = 30 * 60_000L)
        if (r.ok) {
            ChrootRegistry.forget(context, install.path)
            if (AuthPreferences(context).isChrootModeSync() && ChrootRegistry.activeInstall(context) == null) {
                ChrootRegistry.useTermux(context)
                // the chroot marked the phone's environment as installed: without AntiGem's own one it is not
                if (!ai.antigem.data.local.LocalEnvironmentManager.isTermuxInstalled(context)) AuthPreferences(context).setLocalToolsInstalled(false)
            }
            _status.value = null
            _usage.value = null
        }
        return r
    }

    suspend fun writeMeta(context: Context, root: String, name: String, content: String): ChrootManager.SuResult =
        runCtl(context, listOf("put-meta", "--root", root, "--name", name), stdin = { it.write(content.toByteArray()) })

    suspend fun saveConfig(context: Context, install: ChrootInstall, config: ChrootConfig): ChrootManager.SuResult =
        writeMeta(context, install.path, "chroot.conf", config.toConf()).also { refreshStatus(context, install) }

    /** Runs [script] as root inside the chroot (mounting it first); [onLine] gets its output. */
    suspend fun execAsRoot(context: Context, root: String, script: String, onLine: ((String) -> Unit)? = null,
                           timeoutMs: Long = 60 * 60_000L): ChrootManager.SuResult =
        runCtl(context, listOf("exec", "--root", root, "--as-root", "--term", "dumb", "--cmd", b64(script)), onLine = onLine, timeoutMs = timeoutMs)

    /**
     * Copies the file [path] of the chroot (read as root) to [dest] in the app's own storage, e.g. an APK built in the
     * chroot for Android's installer: the app cannot read the rootfs itself.
     */
    suspend fun copyOut(context: Context, install: ChrootInstall, path: String, dest: File): ChrootManager.SuResult {
        val quoted = "'" + path.replace("'", "'\\''") + "'"
        dest.parentFile?.mkdirs()
        val r = runCtlStreaming(context, listOf("exec", "--root", install.path, "--as-root", "--term", "dumb", "--cmd", b64("exec cat -- $quoted")), null) { input ->
            dest.outputStream().use { input.copyTo(it) }
        }
        if (!r.ok) dest.delete()
        return r
    }

    /** Runs [script] as root in the chroot and hands its (binary) output to [consume], e.g. a tar of a folder. */
    suspend fun streamAsRoot(context: Context, install: ChrootInstall, script: String, consume: (java.io.InputStream) -> Unit): ChrootManager.SuResult =
        runCtlStreaming(context, listOf("exec", "--root", install.path, "--as-root", "--term", "dumb", "--cmd", b64(script)), null, consume)

    /** This app's Linux build of the bridge (a static binary; the Termux one needs Android's linker), unpacked once per app version. */
    @Synchronized
    fun linuxBridgeFile(context: Context): File? {
        val dir = File(context.applicationContext.filesDir, "chroot").apply { mkdirs() }
        val file = File(dir, "agy_ide_bridge_linux")
        val stamp = try {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime.toString()
        } catch (_: Exception) {
            ai.antigem.BuildConfig.VERSION_NAME
        }
        val p = chrootPrefs(context)
        if (file.exists() && p.getString(KEY_BRIDGE_UNPACKED, null) == stamp) return file
        return try {
            val tmp = File(dir, "agy_ide_bridge_linux.tmp")
            context.assets.open(LINUX_BRIDGE_ASSET).use { raw ->
                org.tukaani.xz.XZInputStream(java.io.BufferedInputStream(raw, 64 * 1024)).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
            }
            tmp.setReadable(true, false)
            tmp.setExecutable(true, false)
            if (!tmp.renameTo(file)) throw IOException("rename failed")
            p.edit().putString(KEY_BRIDGE_UNPACKED, stamp).apply()
            file
        } catch (e: Exception) {
            Log.e(TAG, "Linux bridge unpack failed", e)
            null
        }
    }

    /** Starts the bridge in the chroot as its user, detached (it outlives the app when the exit setting keeps it). */
    suspend fun startBridge(context: Context, command: String, install: ChrootInstall?): ChrootManager.SuResult {
        install ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.noUbuntuChrootIsInstalled)
        return runCtl(context, listOf("bridge-start", "--root", install.path, "--user", install.user, "--cmd", b64(command)), timeoutMs = 60_000L)
    }

    suspend fun stopBridge(context: Context, install: ChrootInstall?): ChrootManager.SuResult {
        install ?: return ChrootManager.SuResult(-1, emptyList(), L.local.chrootManager.noChroot)
        return runCtl(context, listOf("bridge-stop", "--root", install.path), timeoutMs = 30_000L)
    }

    /**
     * Arguments of a terminal session (/system/bin/sh) that runs [command] in the chroot as its user, or a login
     * shell when there is none. [cwd] is a folder inside the chroot.
     */
    fun terminalArgs(context: Context, cwd: String?, command: String?, execShellAfterCommand: Boolean, term: String = "xterm-256color"): Array<String> {
        val install = ChrootRegistry.activeInstall(context) ?: error("No Ubuntu chroot is installed")
        val args = mutableListOf("exec", "--root", install.path, "--user", install.user, "--term", term)
        if (!cwd.isNullOrBlank()) args += listOf("--cwd", b64(cwd))
        if (!command.isNullOrBlank()) {
            val full = if (execShellAfterCommand) "$command\nexec \"\${SHELL:-/bin/bash}\" -l" else command
            args += listOf("--cmd", b64(full))
        }
        return arrayOf("sh", "-c", "exec su -c '${ctlLine(context, args)}'")
    }

    /** A terminal that follows the bridge's log (the Server Runner session while the bridge runs detached). */
    fun bridgeLogArgs(context: Context): Array<String> {
        val install = ChrootRegistry.activeInstall(context) ?: error("No Ubuntu chroot is installed")
        return arrayOf("sh", "-c", "exec su -c '${ctlLine(context, listOf("bridge-log", "--root", install.path))}'")
    }

    // ------------------------------------------------------------------ DNS that follows the phone's network

    /** The phone's DNS servers (written to the chroot's resolv.conf when its DNS is automatic). */
    fun androidDns(context: Context): List<String> = try {
        val cm = context.getSystemService(ConnectivityManager::class.java)
        val lp = cm?.getLinkProperties(cm.activeNetwork)
        lp?.dnsServers.orEmpty().mapNotNull { it.hostAddress?.substringBefore('%') }
            .filter { ChrootManager.isDnsServer(it) && !it.startsWith("fe80", ignoreCase = true) }
    } catch (_: Exception) {
        emptyList()
    }

    /** glibc reads only the first 3 nameserver lines: at most 2 of the phone's, so a public one always stays. */
    internal fun dnsArg(context: Context): String =
        (androidDns(context).take(2) + listOf("1.1.1.1", "8.8.8.8")).distinct().take(3).joinToString(",")

    private fun tzArg(): String? = java.util.TimeZone.getDefault().id.takeIf { Regex("^[A-Za-z0-9_+/-]{1,64}$").matches(it) }

    /** "<rootfs>|<servers>" last written to resolv.conf (by start or a network change). */
    @Volatile
    private var dnsWritten: String? = null
    private var dnsWatch: ConnectivityManager.NetworkCallback? = null
    private var dnsJob: Job? = null
    /** Its own lock: ChrootManager's (held by linuxBridgeFile while it unpacks) must not stall the network thread. */
    private val dnsLock = Any()

    /**
     * Rewrites the chroot's resolv.conf when the phone's default network changes (Wi-Fi, mobile data, a VPN), so a
     * running chroot does not keep asking the last network's DNS servers until it is restarted. Registered once.
     */
    fun watchDns(context: Context) {
        synchronized(dnsLock) {
            if (dnsWatch != null) return
            val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java) ?: return
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: android.net.Network) = scheduleDnsRefresh(context.applicationContext)
                override fun onLinkPropertiesChanged(network: android.net.Network, lp: android.net.LinkProperties) =
                    scheduleDnsRefresh(context.applicationContext)
            }
            if (runCatching { cm.registerDefaultNetworkCallback(cb) }.isSuccess) dnsWatch = cb
        }
    }

    /** A network switch sends several callbacks: one rewrite a second after the last. */
    private fun scheduleDnsRefresh(context: Context) {
        synchronized(dnsLock) {
            dnsJob?.cancel()
            dnsJob = ChrootManager.scope.launch {
                kotlinx.coroutines.delay(1_000L)
                refreshDns(context)
            }
        }
    }

    /**
     * Writes the phone's current DNS servers into the active chroot's resolv.conf, only when they changed since the
     * last write (no root call otherwise). A custom DNS (chroot.conf) is left alone by chrootctl.
     */
    suspend fun refreshDns(context: Context) {
        if (!ChrootRegistry.isActive(context)) return
        val install = ChrootRegistry.activeInstall(context) ?: return
        val dns = dnsArg(context)
        val key = "${install.path}|$dns"
        if (key == dnsWritten) return
        val r = runCtl(context, listOf("dns", "--root", install.path, "--dns", dns), timeoutMs = 20_000L)
        if (r.ok) dnsWritten = key else Log.w(TAG, "DNS refresh failed: ${r.message()}")
    }
}
